package com.duko.app;

import com.duko.app.mistake.KatexRendererView;
import com.duko.app.mistake.MistakeDbHelper;
import com.duko.app.mistake.MistakeModels;
import com.duko.app.mistake.MistakeScheduler;
import com.duko.app.phone.AndroidShellController;
import com.duko.app.phone.ControlOverlay;
import com.duko.app.phone.PhoneController;
import com.duko.app.phone.SafetyGate;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 100% 端侧本地运行的督客 Duko Pi Agent 引擎：
 * - 手机直连用户配置的模型 Base URL + API Key（不经过远程服务器）
 * - 工具调用（bash / read / write / edit / todo_add / memory_add）直接在手机本地 PRoot Ubuntu 沙箱与本地 SQLite 执行
 * - 完整支持 4 档控制策略（请求审查 / 默认 / 自动判断 / 极速）实时挂起与放行续跑
 */
public final class LocalAgentEngine {
    private static final Pattern READONLY_BASH = Pattern.compile(
        "^(ls|ll|pwd|cat|head|tail|wc|uname|whoami|id|date|df|free|ps|env|echo|grep|find|which|stat|python3?\\s+--version|node\\s+-v|go\\s+version|java\\s+-version|cargo\\s+--version)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HIGH_RISK_BASH = Pattern.compile(
        "\\b(rm\\s+-rf|mkfs|dd\\s+if=|shutdown|reboot|chmod\\s+-R\\s+777\\s+/)\\b",
        Pattern.CASE_INSENSITIVE
    );

    public interface ApprovalResponder {
        void respond(boolean approved);
    }

    public interface ToolStopper {
        void stopCommand();
    }

    public interface Callbacks {
        void onThinkDelta(String delta);
        void onTextDelta(String delta);
        void onToolStart(String tool, String input, ToolStopper stopper);
        void onToolOutput(String line);
        void onToolEnd(String tool, String input, String output, boolean ok, boolean stoppedByUser);
        void onApprovalRequired(String tool, String summary, ApprovalResponder responder);
        default void onSuggestions(List<String> suggestions) {}
        void onDone(String finalReply, double tokensPerSec, List<File> producedFiles);
        void onError(String message);
    }

    public interface DigestCallback {
        void onReady(String summaryMessage, List<String> suggestions);
    }

    public static final class RunHandle {
        private volatile HttpURLConnection activeConn;
        private volatile boolean cancelled = false;
        private volatile CountDownLatch pendingLatch;
        private volatile UbuntuSandboxManager.ProcessControl activeProc;

        void attach(HttpURLConnection c) { this.activeConn = c; }
        void attachLatch(CountDownLatch l) { this.pendingLatch = l; }
        void attachProc(UbuntuSandboxManager.ProcessControl p) { this.activeProc = p; }

        public void cancel() {
            cancelled = true;
            CountDownLatch l = pendingLatch;
            if (l != null) l.countDown();
            UbuntuSandboxManager.ProcessControl p = activeProc;
            if (p != null) p.stop();
            HttpURLConnection c = activeConn;
            if (c != null) {
                new Thread(() -> { try { c.disconnect(); } catch (Exception ignored) {} }).start();
            }
        }
        public boolean isCancelled() { return cancelled; }
    }

    private final DukoApi api;
    private final LocalStore store;
    private final UbuntuSandboxManager ubuntu;
    private final SkillManager skillManager;
    private final PhoneController phone;

    public LocalAgentEngine(DukoApi api, LocalStore store, UbuntuSandboxManager ubuntu) {
        this.api = api;
        this.store = store;
        this.ubuntu = ubuntu;
        this.skillManager = new SkillManager(ubuntu.getContext());
        this.phone = new PhoneController(ubuntu.getContext());
    }

    public RunHandle runChat(String userPrompt, Callbacks cb) {
        return runChat(userPrompt, null, null, cb);
    }

    public RunHandle runChat(String userPrompt, String imageDataUrl, String savedFilePath, Callbacks cb) {
        RunHandle handle = new RunHandle();
        DukoLogger.log("CHAT", "User prompt: " + (userPrompt.length() > 120 ? userPrompt.substring(0, 120) + "…" : userPrompt)
            + (imageDataUrl != null ? " [hasImage]" : "")
            + (savedFilePath != null ? (" [file=" + savedFilePath + "]") : ""));
        store.addChatMessage("user", userPrompt);
        phone.getSkillStore().beginTurn();
        boolean promptAsksVirtualDisplay = userPrompt != null && (
            userPrompt.contains("虚拟屏") || userPrompt.contains("后台屏") || userPrompt.contains("离屏")
        );
        phone.setRunVirtualDisplayOverride(promptAsksVirtualDisplay ? Boolean.TRUE : null);

        new Thread(() -> {
            long startedAt = System.currentTimeMillis();
            int totalChars = 0;
            try {
                String apiKey = api.getAiApiKey().trim();
                String baseUrl = api.getAiBaseUrl().trim().replaceAll("/+$", "");
                String model = api.getAiModel().trim();
                String env = api.getEnvironment();
                String controlMode = api.getControlMode();
                String thinkingLevel = api.getThinkingLevel();

                if (apiKey.isEmpty() || baseUrl.isEmpty() || model.isEmpty()) {
                    String tip = "尚未配置模型或 API Key，请前往「设置 → 模型配置」填入 API Key 并从云端拉取模型。";
                    cb.onTextDelta(tip);
                    store.addChatMessage("assistant", tip);
                    cb.onDone(tip, 0, new ArrayList<>());
                    return;
                }

                // 方案 B：若用户选择了「官方原版 Pi CLI」，则直接通过手机 Ubuntu 沙箱运行 @mariozechner/pi-coding-agent
                if ("pi_cli".equals(api.getAgentEngineMode())) {
                    runOfficialPiCli(userPrompt, savedFilePath, baseUrl, apiKey, model, handle, startedAt, cb);
                    return;
                }
                // 方案 C：若用户选择了「DeepSeek Harness (dsh)」，则通过沙箱运行 @deepseek-ai/dsh
                if ("dsh".equals(api.getAgentEngineMode())) {
                    runDeepSeekHarness(userPrompt, savedFilePath, baseUrl, apiKey, model, handle, startedAt, cb);
                    return;
                }

                boolean modelSupportsVision = api.isModelCapEnabled(model, "vision");
                boolean modelSupportsTools = api.isModelCapEnabled(model, "tools");
                boolean webSearchOn = api.isWebSearchEnabled();

                Map<String, Long> beforeSnapshot = snapshotRootHome();
                JSONArray messages = buildInitialMessages(env, controlMode, thinkingLevel, imageDataUrl, savedFilePath, modelSupportsVision);
                boolean enableTools = modelSupportsTools && (!"none".equals(env) || webSearchOn);

                // 若当前模型未开启 Function Calling（如纯推理模型），但用户开启了联网搜索且提问需要实时检索，自动执行前置联网检索并注入参考结果
                if (!modelSupportsTools && webSearchOn && shouldPreSearchForNoToolModel(userPrompt)) {
                    String q = userPrompt.trim();
                    cb.onToolStart("web_search", q, null);
                    String searchOut = WebSearchEngine.searchFormatted(api, q, 6, "any");
                    boolean ok = !searchOut.startsWith("未检索到") && !searchOut.startsWith("搜索关键词");
                    cb.onToolEnd("web_search", q, searchOut, ok, false);
                    if (ok) {
                        messages.put(new JSONObject()
                            .put("role", "system")
                            .put("content", "以下为实时联网搜索参考结果，请结合这些最新信息准确回答用户问题，并用 Markdown 链接标注关键来源：\n\n" + searchOut));
                    }
                }

                int configuredTurns = api.getAgentMaxTurns(); // 0 = 无上限
                StringBuilder finalVisibleReply = new StringBuilder();
                boolean wroteMemoryThisRun = false;
                boolean usedPhoneTool = false;

                for (int turn = 0; !handle.isCancelled(); turn++) {
                    if (configuredTurns > 0) {
                        int effectiveLimit = usedPhoneTool ? Math.max(configuredTurns, 28) : configuredTurns;
                        if (turn >= effectiveLimit) break;
                    }
                    TurnResult tr = streamOneTurn(baseUrl, apiKey, model, env, messages, enableTools, handle, cb);
                    totalChars += tr.charCount;
                    if (handle.isCancelled()) return;

                    String cleanTurnText = stripModelArtifacts(tr.text);
                    if (!cleanTurnText.isEmpty()) {
                        if (finalVisibleReply.length() > 0) finalVisibleReply.append("\n\n");
                        finalVisibleReply.append(cleanTurnText);
                    }

                    List<ToolCall> calls = tr.toolCalls;
                    if (calls.isEmpty() && (tr.text.contains("<tool_call>") || tr.text.contains("<todo_add>") || tr.text.contains("<bash>"))) {
                        calls = parseXmlToolCalls(tr.text);
                    }

                    if (calls.isEmpty()) {
                        String rawOut = finalVisibleReply.toString().trim();
                        if (rawOut.isEmpty()) rawOut = "已完成。";
                        List<String> suggestions = extractSuggestions(rawOut, userPrompt);
                        String out = stripSuggestionsLine(rawOut);
                        String sessionId = store.getActiveSessionId();
                        store.addChatMessage("assistant", out);
                        maybeSummarizeSessionTitle(sessionId, userPrompt, out, baseUrl, apiKey, model);
                        List<File> produced = detectProducedFiles(beforeSnapshot, out);
                        if (!wroteMemoryThisRun && api.isAgentToolEnabled("memory")) {
                            autoDistillShortMemory(userPrompt, out, produced);
                        }
                        double sec = Math.max(0.2, (System.currentTimeMillis() - startedAt) / 1000.0);
                        double tps = Math.round((Math.max(8, totalChars * 0.7) / sec) * 10.0) / 10.0;
                        api.saveModelSpeed(model, tps);
                        cb.onSuggestions(suggestions);
                        cb.onDone(out, tps, produced);
                        return;
                    }

                    // 记录本轮 assistant tool_calls
                    JSONObject assistantMsg = new JSONObject().put("role", "assistant");
                    if (!tr.text.isEmpty()) assistantMsg.put("content", tr.text);
                    JSONArray tcArr = new JSONArray();
                    for (ToolCall tc : calls) {
                        tcArr.put(new JSONObject()
                            .put("id", tc.id)
                            .put("type", "function")
                            .put("function", new JSONObject().put("name", tc.name).put("arguments", tc.argsJson)));
                    }
                    assistantMsg.put("tool_calls", tcArr);
                    messages.put(assistantMsg);

                    // 逐个在手机本地执行工具（支持单条命令独立停止并通知 Agent）
                    for (ToolCall tc : calls) {
                        if (handle.isCancelled()) return;
                        JSONObject args;
                        try { args = new JSONObject(tc.argsJson); } catch (Exception e) { args = new JSONObject(); }
                        String inputPreview;
                        if ("bash".equals(tc.name)) inputPreview = args.optString("command");
                        else if ("web_search".equals(tc.name)) inputPreview = args.optString("query");
                        else if ("web_fetch".equals(tc.name)) inputPreview = args.optString("url");
                        else inputPreview = args.toString();

                        if (tc.name.startsWith("phone_")) {
                            usedPhoneTool = true;
                        }
                        boolean allowed = true;
                        if (needsApproval(tc.name, args, controlMode)) {
                            AtomicBoolean decision = new AtomicBoolean(false);
                            AtomicBoolean responded = new AtomicBoolean(false);
                            CountDownLatch latch = new CountDownLatch(1);
                            handle.attachLatch(latch);
                            String summary = "bash".equals(tc.name)
                                ? ("bash: " + args.optString("command"))
                                : (tc.name + ": " + args.optString("path", inputPreview));
                            ApprovalResponder responder = approved -> {
                                if (responded.compareAndSet(false, true)) {
                                    decision.set(approved);
                                    ControlOverlay.dismissApprovalOverlay();
                                    latch.countDown();
                                }
                            };
                            // 非极速模式操作手机时，直接在悬浮窗弹出审批卡片，无需切回督可
                            if (tc.name.startsWith("phone_")) {
                                ControlOverlay.showApprovalOverlay(
                                    ubuntu.getContext(),
                                    summary,
                                    () -> responder.respond(true),
                                    () -> responder.respond(false)
                                );
                            }
                            cb.onApprovalRequired(tc.name, summary, responder);
                            latch.await();
                            ControlOverlay.dismissApprovalOverlay();
                            handle.attachLatch(null);
                            if (handle.isCancelled()) return;
                            allowed = decision.get();
                        }

                        UbuntuSandboxManager.ProcessControl procCtrl = new UbuntuSandboxManager.ProcessControl();
                        handle.attachProc(procCtrl);
                        DukoLogger.log("TOOL", "Start " + tc.name + " input=" + (inputPreview.length() > 140 ? inputPreview.substring(0, 140) + "…" : inputPreview));
                        cb.onToolStart(tc.name, inputPreview, "bash".equals(tc.name) ? procCtrl::stop : null);
                        ToolExecResult execRes = allowed
                            ? executeToolLocally(tc.name, args, env, procCtrl, cb, modelSupportsVision)
                            : new ToolExecResult(false, false, "用户已拒绝执行该操作");
                        handle.attachProc(null);
                        DukoLogger.log("TOOL", "End " + tc.name + " ok=" + execRes.ok + " stopped=" + execRes.stoppedByUser);
                        cb.onToolEnd(tc.name, inputPreview, execRes.output, execRes.ok, execRes.stoppedByUser);

                        if ("memory_add".equals(tc.name) && execRes.ok) {
                            wroteMemoryThisRun = true;
                        }
                        String toolOutForLlm = ("web_search".equals(tc.name) || "web_fetch".equals(tc.name))
                            ? execRes.output
                            : PrivacyMasker.get(ubuntu.getContext()).maskForLlm(execRes.output);
                        messages.put(new JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", tc.id)
                            .put("content", toolOutForLlm));
                    }

                    // 所有 tool 结果提交完毕后，如本轮捕获了 SoM 标注屏幕画面且模型支持视觉，直接注入多模态图片给模型
                    String screenImgUrl = phone.consumeLastScreenImageDataUrl();
                    if (modelSupportsVision && screenImgUrl != null && !screenImgUrl.isEmpty()) {
                        pruneOldScreenFrames(messages);
                        JSONArray parts = new JSONArray();
                        parts.put(new JSONObject()
                            .put("type", "text")
                            .put("text", "[SCREEN_FRAME] 这是刚刚 phone_screen 捕获的带 SoM 编号框与像素刻度网的实时画面（红色/蓝色 #编号 对应控件树 node_id，边缘刻度为真实像素坐标），请直接据此精准点击或决策。"));
                        parts.put(new JSONObject()
                            .put("type", "image_url")
                            .put("image_url", new JSONObject().put("url", screenImgUrl)));
                        messages.put(new JSONObject()
                            .put("role", "user")
                            .put("content", parts));
                    }
                }

                String rawOut = finalVisibleReply.length() > 0
                    ? (finalVisibleReply.toString().trim() + "\n\n（已达到本轮最大执行步数上限，回复「继续」即可接着执行剩余步骤）")
                    : "已完成多步本地执行（已达本轮步数上限，回复「继续」可接着执行）。";
                List<String> suggestions = extractSuggestions(rawOut, userPrompt);
                String out = stripSuggestionsLine(rawOut);
                String sessionId = store.getActiveSessionId();
                store.addChatMessage("assistant", out);
                maybeSummarizeSessionTitle(sessionId, userPrompt, out, baseUrl, apiKey, model);
                List<File> produced = detectProducedFiles(beforeSnapshot, out);
                if (!wroteMemoryThisRun && api.isAgentToolEnabled("memory")) {
                    autoDistillShortMemory(userPrompt, out, produced);
                }
                double sec = Math.max(0.2, (System.currentTimeMillis() - startedAt) / 1000.0);
                double tps = Math.round((Math.max(8, totalChars * 0.7) / sec) * 10.0) / 10.0;
                api.saveModelSpeed(model, tps);
                cb.onSuggestions(suggestions);
                cb.onDone(out, tps, produced);
            } catch (Exception e) {
                DukoLogger.log("AGENT_ERR", e.getMessage());
                if (!handle.isCancelled()) {
                    cb.onError(e.getMessage() != null ? e.getMessage() : "本地 Agent 执行异常");
                }
            } finally {
                phone.setRunVirtualDisplayOverride(null);
                ControlOverlay.hide();
            }
        }).start();
        return handle;
    }

    private JSONArray buildInitialMessages(String env, String controlMode, String thinkingLevel, String imageDataUrl, String savedFilePath, boolean visionEnabled) throws Exception {
        JSONArray mems = store.listMemories();
        StringBuilder perm = new StringBuilder();
        StringBuilder shortM = new StringBuilder();
        for (int i = 0; i < mems.length(); i++) {
            JSONObject m = mems.optJSONObject(i);
            if (m == null) continue;
            if ("permanent".equals(m.optString("memory_type"))) {
                perm.append("- ").append(m.optString("content")).append("\n");
            } else {
                shortM.append("- ").append(m.optString("content")).append("\n");
            }
        }
        boolean shareMounted = ubuntu.isShareMounted();
        String shareNote = shareMounted
            ? "手机内部存储共享目录已挂载到 /storage/emulated/0/DukoShare（同时映射为 /root/DukoShare），内置分类子目录：文档、表格、图片、代码、站点、压缩包、其他。产出给用户的文件请优先保存到 /storage/emulated/0/DukoShare/<类别>/<文件名>；若用户要求制作交互式网站/小工具（如背单词网站、高数复习网站、刷题网页等），请生成自包含单文件 HTML 保存到 /storage/emulated/0/DukoShare/站点/<名称>.html，用户可在底部「站点」选项卡直接打开体验！"
            : "共享目录 /storage/emulated/0/DukoShare 尚未授权挂载（可引导用户前往「设置 → 本地沙箱」一键开启所有文件访问权限），当前可先将产出文件保存在 /root/ 下；若生成交互式网站请保存为 /root/sites/<名称>.html，底部「站点」选项卡会自动扫描并打开。";
        String sandboxNote = ubuntu.isDeployed()
            ? ("手机本地 Ubuntu 24.04 ARM64 PRoot 沙箱已就绪，调用 bash 工具将直接在手机 Ubuntu 内真实执行，read/write/edit 直接操作 /root 目录。" + shareNote)
            : "手机本地 Ubuntu 沙箱尚未初始化，若用户要求操作终端请提示其前往「设置 → 本地沙箱 → 一键部署沙箱」。";

        StringBuilder pluginPrompt = new StringBuilder();
        JSONArray plugins = api.getInstalledPlugins();
        for (int i = 0; i < plugins.length(); i++) {
            JSONObject p = plugins.optJSONObject(i);
            if (p != null && p.optBoolean("enabled", true)) {
                pluginPrompt.append("- [插件: ").append(p.optString("name")).append("] ")
                    .append(p.optString("prompt")).append("\n");
            }
        }
        String customPrompt = api.getAgentCustomPrompt().trim();

        StringBuilder skillCatalog = new StringBuilder();
        List<SkillManager.SkillInfo> skills = skillManager.listSkills();
        for (SkillManager.SkillInfo s : skills) {
            if (s.enabled) {
                skillCatalog.append("- ").append(s.name).append(": ").append(s.description)
                    .append(" (路径: ").append(s.displayPath).append(")\n");
            }
        }

        String nowTimeStr = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm (EEEE)", java.util.Locale.CHINA).format(new java.util.Date());
        boolean webSearchOn = api.isWebSearchEnabled();
        String webSearchNote = webSearchOn
            ? "【实时联网搜索能力】你已具备 web_search（实时联网搜索）与 web_fetch（读取指定公开网页正文）工具。当用户询问实时新闻、天气、价格、最新软件/AI发布、近期事件、具体文档或需要核实的事实时，请主动先调用 web_search 检索（必要时再用 web_fetch 读取高相关网页全文），基于检索结果准确作答，并在回复中用 Markdown 链接 `[来源标题](URL)` 标注关键参考来源，绝不凭空编造未查证的事实。\n"
            : "";

        String sysPrompt =
            "你是「督可」，由督客 Duko 独立打造的手机本地个人执行官与 AI Agent（Pi Agent 架构）。\n" +
            "当前本地时间：" + nowTimeStr + "。\n" +
            "当前执行环境：" + env + "，权限策略：" + controlMode + "，思考挡位：" + thinkingLevel + "。\n" +
            sandboxNote + "\n" +
            webSearchNote +
            (perm.length() > 0 ? "【永久记忆】\n" + perm : "") +
            (shortM.length() > 0 ? "【简略记忆】\n" + shortM : "") +
            (skillCatalog.length() > 0
                ? "【可用标准 Skills (SKILL.md)】\n" + skillCatalog + "若用户任务匹配上述技能，请先调用 read_skill 工具读取完整 SKILL.md 规范后再执行。\n"
                : "") +
            (pluginPrompt.length() > 0 ? "【已启用的 Pi Agent 插件能力】\n" + pluginPrompt : "") +
            (!customPrompt.isEmpty() ? "【用户自定义指令】\n" + customPrompt + "\n" : "") +
            "【内置错题本技能】当用户表达想把当前讨论的题目、刚拍的题或上下文里的错题收入/导入错题本（如「加入错题本」「导入错题本」「记到错题本」「帮我整理这道错题」）时，主动结合完整对话上下文提取题干、标准答案、深度解析、精准学科分类、知识点标签及用户当时的解题思路，立即调用 mistake_import 工具完成入库，并告知用户已按学科归类。\n" +
            "交互节奏要求：在调用工具前先用简短一句话告知用户你准备执行什么命令；收到工具结果后再清晰分析并给出结论。若工具返回「用户手动停止了该命令」，请尊重用户决定，简要说明状态并询问下一步。绝不编造命令输出。\n" +
            "【后续建议格式要求】每次最终回复的最后一行必须附带 3 条简短、具体、可直接点击发送的下一步建议选项（每条 8~20 字），严格使用格式：[SUGGESTIONS] 建议1 | 建议2 | 建议3";

        PrivacyMasker masker = PrivacyMasker.get(ubuntu.getContext());
        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", masker.maskForLlm(sysPrompt)));

        // 自动上下文压缩（Compact）：超过 10 条历史时，将早期对话压缩为摘要，保留最近 8 条原样
        JSONArray hist = store.listChatMessages(20);
        int keepRecent = 8;
        if (hist.length() > keepRecent + 2) {
            StringBuilder compactBuf = new StringBuilder("【早期对话自动压缩摘要】\n");
            for (int i = 0; i < hist.length() - keepRecent; i++) {
                JSONObject h = hist.optJSONObject(i);
                if (h == null) continue;
                String r = "assistant".equals(h.optString("role")) ? "督可" : "用户";
                String c = masker.maskForLlm(h.optString("content").replaceAll("\\s+", " ").trim());
                if (c.length() > 80) c = c.substring(0, 80) + "…";
                compactBuf.append("- ").append(r).append(": ").append(c).append("\n");
            }
            msgs.put(new JSONObject().put("role", "system").put("content", compactBuf.toString()));
        }
        int startIdx = hist.length() > keepRecent + 2 ? (hist.length() - keepRecent) : 0;
        for (int i = startIdx; i < hist.length(); i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h == null) continue;
            String role = "assistant".equals(h.optString("role")) ? "assistant" : "user";
            String content = masker.maskForLlm(h.optString("content"));
            boolean isLatestUser = (i == hist.length() - 1) && "user".equals(role);
            if (isLatestUser && imageDataUrl != null && !imageDataUrl.isEmpty()) {
                String extraPathNote = (savedFilePath != null && !savedFilePath.isEmpty())
                    ? ("\n(该图片已同步保存至本地路径：" + savedFilePath + ")")
                    : "";
                if (visionEnabled) {
                    JSONArray parts = new JSONArray();
                    parts.put(new JSONObject().put("type", "text").put("text", content + extraPathNote));
                    parts.put(new JSONObject()
                        .put("type", "image_url")
                        .put("image_url", new JSONObject().put("url", imageDataUrl)));
                    msgs.put(new JSONObject().put("role", "user").put("content", parts));
                } else {
                    String warn = "\n[提示：当前模型未开启「视觉识图」能力，无法直接查看图片像素；图片文件已真实保存到 "
                        + (savedFilePath != null ? savedFilePath : "/root/uploads/")
                        + "。如需直接识图，请在「设置 → 模型配置」中开启该模型的视觉识图开关或切换多模态模型。]";
                    msgs.put(new JSONObject().put("role", "user").put("content", content + warn));
                }
            } else if (isLatestUser && savedFilePath != null && !savedFilePath.isEmpty()) {
                msgs.put(new JSONObject().put("role", "user").put("content", content + "\n(用户上传的附件已真实保存到：" + savedFilePath + ")"));
            } else {
                msgs.put(new JSONObject().put("role", role).put("content", content));
            }
        }
        return msgs;
    }

    private JSONArray buildToolsSchema(String env) throws Exception {
        JSONArray tools = new JSONArray();
        boolean sandboxMode = !"none".equals(env);
        if (api.isWebSearchEnabled()) {
            tools.put(fnTool("web_search", "实时联网搜索最新资讯、技术文档、天气、百科与公开网页，返回标题、链接与摘要",
                new JSONObject()
                    .put("query", new JSONObject().put("type", "string").put("description", "精炼准确的搜索关键词"))
                    .put("count", new JSONObject().put("type", "integer").put("description", "返回结果条数（1~10，默认 6）"))
                    .put("freshness", new JSONObject().put("type", "string").put("description", "时效过滤：day/week/month/any（可选）")),
                new String[]{"query"}));
            tools.put(fnTool("web_fetch", "抓取指定公开 http/https 网页并提取干净的可读正文（用于深入阅读搜索结果中的关键页面）",
                new JSONObject()
                    .put("url", new JSONObject().put("type", "string").put("description", "完整的 http:// 或 https:// 网页 URL"))
                    .put("max_chars", new JSONObject().put("type", "integer").put("description", "最多返回字符数（默认 6000，上限 12000）")),
                new String[]{"url"}));
        }
        if (sandboxMode && api.isAgentToolEnabled("bash")) {
            tools.put(fnTool("bash", "在手机本地 Ubuntu 24.04 沙箱中真实执行 Linux 命令并返回输出",
                new JSONObject().put("command", new JSONObject().put("type", "string")), new String[]{"command"}));
        }
        if (sandboxMode && api.isAgentToolEnabled("fs")) {
            tools.put(fnTool("read", "读取手机 Ubuntu 沙箱 /root 工作区中的文本文件",
                new JSONObject().put("path", new JSONObject().put("type", "string")), new String[]{"path"}));
            tools.put(fnTool("write", "在手机 Ubuntu 沙箱 /root 工作区创建或覆盖文件",
                new JSONObject().put("path", new JSONObject().put("type", "string")).put("content", new JSONObject().put("type", "string")),
                new String[]{"path", "content"}));
            tools.put(fnTool("edit", "精确替换沙箱工作区文件中的指定片段",
                new JSONObject().put("path", new JSONObject().put("type", "string"))
                    .put("old_text", new JSONObject().put("type", "string"))
                    .put("new_text", new JSONObject().put("type", "string")),
                new String[]{"path", "old_text", "new_text"}));
        }
        if (api.isAgentToolEnabled("todo")) {
            tools.put(fnTool("todo_add", "向用户本地 Todo 清单添加任务",
                new JSONObject().put("title", new JSONObject().put("type", "string"))
                    .put("estimated_pomodoros", new JSONObject().put("type", "integer")),
                new String[]{"title"}));
        }
        if (api.isAgentToolEnabled("memory")) {
            tools.put(fnTool("memory_add", "保存一条简略记忆(short_term)或永久记忆(permanent)",
                new JSONObject().put("memory_type", new JSONObject().put("type", "string"))
                    .put("content", new JSONObject().put("type", "string")),
                new String[]{"content"}));
        }
        tools.put(fnTool("mistake_import", "结合上下文将当前题目导入本地 AI 错题本并自动按学科分类（含题干、答案、解析、知识点、错因与用户思路）",
            new JSONObject()
                .put("subject", new JSONObject().put("type", "string").put("description", "精准学科名称，如 数学/高等数学/物理/英语/化学/计算机"))
                .put("question_md", new JSONObject().put("type", "string").put("description", "完整干净的题干 Markdown（公式用 $...$ / $$...$$）"))
                .put("answer_md", new JSONObject().put("type", "string").put("description", "标准答案 Markdown"))
                .put("analysis_md", new JSONObject().put("type", "string").put("description", "详细解析与易错点 Markdown"))
                .put("knowledge_tags", new JSONObject().put("type", "string").put("description", "逗号分隔的知识点标签，如 泰勒展开,洛必达法则"))
                .put("question_type", new JSONObject().put("type", "string").put("description", "题型，如 计算题/解答题/选择题/证明题"))
                .put("error_reason", new JSONObject().put("type", "string").put("description", "CONCEPT_GAP/LOGIC_STUCK/MISREAD/CARELESS"))
                .put("confidence", new JSONObject().put("type", "string").put("description", "HIGH/MEDIUM/LOW"))
                .put("my_thought", new JSONObject().put("type", "string").put("description", "用户当时的解题思路或错因自述（可选）")),
            new String[]{"subject", "question_md"}));
        if (!skillManager.listSkills().isEmpty()) {
            tools.put(fnTool("read_skill", "按需读取标准 SKILL.md 技能的完整指令与脚本列表",
                new JSONObject().put("skill_name", new JSONObject().put("type", "string")),
                new String[]{"skill_name"}));
        }
        if (!sandboxMode) {
            return tools;
        }
        // Phase 1 固定手机操控工具集（Cache-Friendly 静态 Schema，权限不足时执行期返回 PERMISSION_REQUIRED）
        tools.put(fnTool("phone_apps", "查询手机已安装的应用列表（返回应用名与包名）",
            new JSONObject().put("query", new JSONObject().put("type", "string")), new String[]{}));
        tools.put(fnTool("phone_open", "按包名或应用名称打开手机上的指定 App",
            new JSONObject().put("app", new JSONObject().put("type", "string")), new String[]{"app"}));
        tools.put(fnTool("phone_clipboard", "读取或写入手机剪贴板（mode 为 read 或 write）",
            new JSONObject().put("mode", new JSONObject().put("type", "string"))
                .put("text", new JSONObject().put("type", "string")), new String[]{"mode"}));
        tools.put(fnTool("phone_screen", "抓取当前手机屏幕的紧凑 UI 节点树（with_image=true 时附带带 SoM 编号红框与像素刻度网的视觉截图）",
            new JSONObject().put("with_image", new JSONObject().put("type", "boolean")), new String[]{}));
        tools.put(fnTool("phone_collect", "自动翻页采集长列表文本并去重（direction: up/down, max_pages: 1~5）",
            new JSONObject().put("direction", new JSONObject().put("type", "string"))
                .put("max_pages", new JSONObject().put("type", "integer")), new String[]{}));
        tools.put(fnTool("phone_intent", "直接触发系统 Intent（如打开网页、地图、拨号或系统闹钟）",
            new JSONObject().put("action", new JSONObject().put("type", "string"))
                .put("uri", new JSONObject().put("type", "string")), new String[]{"action"}));
        tools.put(fnTool("phone_notify", "向用户发送一条手机系统通知",
            new JSONObject().put("title", new JSONObject().put("type", "string"))
                .put("body", new JSONObject().put("type", "string")), new String[]{"title", "body"}));
        tools.put(fnTool("phone_tap", "首选点击方式：按 phone_screen 返回的 node_id 点击对应控件",
            new JSONObject().put("node_id", new JSONObject().put("type", "integer")), new String[]{"node_id"}));
        tools.put(fnTool("phone_tap_xy", "兜底点击方式：按屏幕像素坐标 (x, y) 点击",
            new JSONObject().put("x", new JSONObject().put("type", "number"))
                .put("y", new JSONObject().put("type", "number")), new String[]{"x", "y"}));
        tools.put(fnTool("phone_type", "向当前聚焦或指定 node_id 的输入框输入文本（submit=true 时输入后自动回车提交搜索）",
            new JSONObject().put("text", new JSONObject().put("type", "string"))
                .put("node_id", new JSONObject().put("type", "integer"))
                .put("submit", new JSONObject().put("type", "boolean")), new String[]{"text"}));
        tools.put(fnTool("phone_scroll", "滚动页面内容（页面滚动语义：down=向下翻页查看更多下方内容，up=向上返回顶部，right=向右查看更多，left=向左返回）",
            new JSONObject().put("direction", new JSONObject().put("type", "string")), new String[]{"direction"}));
        tools.put(fnTool("phone_key", "按下系统导航键（code: back/home/recents/notifications）",
            new JSONObject().put("code", new JSONObject().put("type", "string")), new String[]{"code"}));
        tools.put(fnTool("phone_handoff", "遇到登录、支付、图形验证码等敏感环节时暂停并交还用户手动操作",
            new JSONObject().put("reason", new JSONObject().put("type", "string")), new String[]{"reason"}));
        tools.put(fnTool("phone_android_shell", "在受控配额内执行 Android 原生 Shell 命令（需先在极客模式自检面板开启总开关，默认每条确认）",
            new JSONObject().put("command", new JSONObject().put("type", "string"))
                .put("timeout_sec", new JSONObject().put("type", "integer")), new String[]{"command"}));
        tools.put(fnTool("phone_skill_list", "列出已录制的本地手机操控技能（用于快速回放高频流程）",
            new JSONObject(), new String[]{}));
        tools.put(fnTool("phone_skill_save", "将本轮刚成功执行的手机操控轨迹保存为可复用技能",
            new JSONObject().put("name", new JSONObject().put("type", "string"))
                .put("description", new JSONObject().put("type", "string")), new String[]{"name"}));
        tools.put(fnTool("phone_skill_replay", "按名称一键回放已录制的本地手机操控技能（大幅省 Token 与提速）",
            new JSONObject().put("name", new JSONObject().put("type", "string")), new String[]{"name"}));
        return tools;
    }

    private JSONObject fnTool(String name, String desc, JSONObject props, String[] req) throws Exception {
        JSONArray r = new JSONArray();
        for (String s : req) r.put(s);
        return new JSONObject()
            .put("type", "function")
            .put("function", new JSONObject()
                .put("name", name)
                .put("description", desc)
                .put("parameters", new JSONObject().put("type", "object").put("properties", props).put("required", r)));
    }

    private TurnResult streamOneTurn(String baseUrl, String apiKey, String model, String env, JSONArray messages, boolean enableTools, RunHandle handle, Callbacks cb) throws Exception {
        JSONObject payload = new JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0.5)
            .put("stream", true);
        if (enableTools) {
            JSONArray tools = buildToolsSchema(env);
            if (tools.length() > 0) {
                payload.put("tools", tools);
                payload.put("tool_choice", "auto");
            }
        }

        HttpURLConnection conn = openChatConn(baseUrl, apiKey, payload);
        handle.attach(conn);
        int code = conn.getResponseCode();
        if (code == 400 && enableTools) {
            conn.disconnect();
            payload.remove("tools");
            payload.remove("tool_choice");
            conn = openChatConn(baseUrl, apiKey, payload);
            handle.attach(conn);
            code = conn.getResponseCode();
        }
        if (code < 200 || code >= 300) {
            String err = readAll(conn.getErrorStream());
            conn.disconnect();
            throw new Exception("模型接口异常 (" + code + "): " + (err.length() > 180 ? err.substring(0, 180) : err));
        }

        StringBuilder textBuf = new StringBuilder();
        Map<Integer, ToolCall> tcMap = new LinkedHashMap<>();
        boolean inThink = false;
        StringBuilder tagBuf = new StringBuilder();
        int charCount = 0;

        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (!handle.isCancelled() && (line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("data:")) continue;
                String dataStr = trimmed.substring(5).trim();
                if (dataStr.isEmpty() || "[DONE]".equals(dataStr)) continue;
                JSONObject chunk;
                try { chunk = new JSONObject(dataStr); } catch (Exception ignored) { continue; }
                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject delta = choices.optJSONObject(0).optJSONObject("delta");
                if (delta == null) continue;

                String rc = safeStr(delta, "reasoning_content");
                if (rc.isEmpty()) rc = safeStr(delta, "reasoning");
                if (!rc.isEmpty()) {
                    charCount += rc.length();
                    cb.onThinkDelta(rc);
                }
                String content = safeStr(delta, "content");
                if (!content.isEmpty()) {
                    charCount += content.length();
                    tagBuf.append(content);
                    while (tagBuf.length() > 0) {
                        String s = tagBuf.toString();
                        if (!inThink) {
                            int open = s.indexOf("<think>");
                            if (open >= 0) {
                                String before = s.substring(0, open);
                                if (!before.isEmpty()) { textBuf.append(before); cb.onTextDelta(before); }
                                tagBuf.delete(0, open + 7);
                                inThink = true;
                            } else if (isPartialTag(s, "<think>")) {
                                break;
                            } else {
                                textBuf.append(s);
                                cb.onTextDelta(s);
                                tagBuf.setLength(0);
                            }
                        } else {
                            int close = s.indexOf("</think>");
                            if (close >= 0) {
                                String th = s.substring(0, close);
                                if (!th.isEmpty()) cb.onThinkDelta(th);
                                tagBuf.delete(0, close + 8);
                                inThink = false;
                            } else if (isPartialTag(s, "</think>")) {
                                break;
                            } else {
                                cb.onThinkDelta(s);
                                tagBuf.setLength(0);
                            }
                        }
                    }
                }
                JSONArray tcs = delta.optJSONArray("tool_calls");
                if (tcs != null) {
                    for (int i = 0; i < tcs.length(); i++) {
                        JSONObject tc = tcs.optJSONObject(i);
                        if (tc == null) continue;
                        int idx = tc.optInt("index", 0);
                        ToolCall cur = tcMap.get(idx);
                        String tcId = safeStr(tc, "id");
                        if (cur == null) {
                            cur = new ToolCall(tcId.isEmpty() ? ("tc-" + idx) : tcId, "", "");
                            tcMap.put(idx, cur);
                        }
                        if (!tcId.isEmpty()) cur.id = tcId;
                        JSONObject fn = tc.optJSONObject("function");
                        if (fn != null) {
                            cur.name += safeStr(fn, "name");
                            cur.argsJson += safeStr(fn, "arguments");
                        }
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
        if (tagBuf.length() > 0) {
            if (inThink) cb.onThinkDelta(tagBuf.toString());
            else { textBuf.append(tagBuf); cb.onTextDelta(tagBuf.toString()); }
        }
        return new TurnResult(textBuf.toString(), new ArrayList<>(tcMap.values()), charCount);
    }

    private static String safeStr(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key)) return "";
        String v = obj.optString(key, "");
        return v != null ? v : "";
    }

    private HttpURLConnection openChatConn(String baseUrl, String apiKey, JSONObject payload) throws Exception {
        URL url = new URL(baseUrl + "/chat/completions");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(120000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        conn.setDoOutput(true);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        return conn;
    }

    private boolean isPartialTag(String s, String tag) {
        for (int len = 1; len < tag.length(); len++) {
            if (s.endsWith(tag.substring(0, len))) return true;
        }
        return false;
    }

    private static boolean shouldPreSearchForNoToolModel(String prompt) {
        if (prompt == null) return false;
        String p = prompt.trim();
        if (p.length() < 4 || p.length() > 300) return false;
        String lower = p.toLowerCase(java.util.Locale.US);
        String[] cues = {
            "搜索", "搜一下", "查一下", "联网", "最新", "今天", "今日", "现在", "最近", "新闻", "天气",
            "价格", "股价", "汇率", "比分", "发布", "官网", "版本", "2025", "2026", "2027",
            "search", "latest", "news", "weather", "price", "today"
        };
        for (String c : cues) {
            if (lower.contains(c)) return true;
        }
        return false;
    }

    private boolean needsApproval(String toolName, JSONObject args, String controlMode) {
        if ("read".equals(toolName) || "read_skill".equals(toolName) || "todo_add".equals(toolName) || "memory_add".equals(toolName)
            || "web_search".equals(toolName) || "web_fetch".equals(toolName)
            || "phone_apps".equals(toolName) || "phone_screen".equals(toolName) || "phone_collect".equals(toolName)
            || "phone_notify".equals(toolName) || "phone_handoff".equals(toolName)
            || "phone_skill_list".equals(toolName) || "phone_skill_save".equals(toolName)) {
            return false;
        }
        if ("phone_android_shell".equals(toolName)) {
            if (!AndroidShellController.isEnabled(ubuntu.getContext())) return false; // 未开总开关时直接返回引导
            String cmd = args.optString("command", "");
            if (AndroidShellController.isHighRiskCommand(cmd)) return true; // 高危指令强制二次确认（不可跳过）
            return !"turbo".equals(controlMode);
        }
        if ("turbo".equals(controlMode)) return false; // 极速模式直接放行（金融支付/密码硬性拦截仍在 executeToolLocally 生效）
        if (toolName.startsWith("phone_")) {
            Integer nid = args.has("node_id") ? args.optInt("node_id", -1) : null;
            SafetyGate.CheckResult sec = phone.preCheckWrite(toolName.substring(6), nid, args.optString("text", args.optString("app", "")));
            if (sec.decision == SafetyGate.Decision.REQUIRE_CONFIRM) return true;
            if (sec.decision == SafetyGate.Decision.BLOCK_HANDOFF) return false; // 交由 executeToolLocally 立即返回拦截结果
        }
        if ("review".equals(controlMode)) return true;
        if ("bash".equals(toolName)) {
            String cmd = args.optString("command").trim();
            if ("auto".equals(controlMode)) return HIGH_RISK_BASH.matcher(cmd).find();
            return !READONLY_BASH.matcher(cmd).find();
        }
        return "default".equals(controlMode);
    }

    private static void pruneOldScreenFrames(JSONArray messages) {
        if (messages == null) return;
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null || !"user".equals(m.optString("role"))) continue;
            JSONArray parts = m.optJSONArray("content");
            if (parts == null || parts.length() == 0) continue;
            JSONObject p0 = parts.optJSONObject(0);
            if (p0 != null && p0.optString("text", "").startsWith("[SCREEN_FRAME]")) {
                try {
                    m.put("content", "[历史屏幕画面已省略，仅保留最新帧]");
                } catch (Exception ignored) {}
            }
        }
    }

    private ToolExecResult executeToolLocally(String toolName, JSONObject args, String env, UbuntuSandboxManager.ProcessControl procCtrl, Callbacks cb, boolean modelSupportsVision) {
        try {
            if ("web_search".equals(toolName)) {
                String q = args.optString("query", "").trim();
                int count = args.optInt("count", 6);
                String freshness = args.optString("freshness", "any");
                String out = WebSearchEngine.searchFormatted(api, q, count, freshness);
                boolean ok = !out.startsWith("搜索关键词不能为空") && !out.startsWith("未检索到");
                return new ToolExecResult(ok, false, out);
            }

            if ("web_fetch".equals(toolName)) {
                String url = args.optString("url", "").trim();
                int maxChars = args.optInt("max_chars", 6000);
                String out = WebSearchEngine.fetchPage(url, maxChars);
                boolean ok = out.startsWith("[网页正文");
                return new ToolExecResult(ok, false, out);
            }

            if ("read_skill".equals(toolName)) {
                String sName = args.optString("skill_name", "").trim();
                String full = skillManager.readFullSkill(sName);
                if (full == null) return new ToolExecResult(false, false, "未找到名为 " + sName + " 的 SKILL.md 技能");
                return new ToolExecResult(true, false, full);
            }

            if (toolName.startsWith("phone_")) {
                Runnable emergencyStop = procCtrl != null ? procCtrl::stop : () -> {};
                if ("phone_apps".equals(toolName)) {
                    return new ToolExecResult(true, false, phone.listApps(args.optString("query", "")));
                }
                if ("phone_open".equals(toolName)) {
                    String app = args.optString("app", args.optString("package", args.optString("app_name", "")));
                    String res = phone.openApp(app, emergencyStop);
                    return new ToolExecResult(!res.startsWith("[SAFETY_BLOCKED]"), false, res);
                }
                if ("phone_clipboard".equals(toolName)) {
                    return new ToolExecResult(true, false, phone.clipboard(args.optString("mode", "read"), args.optString("text", "")));
                }
                if ("phone_screen".equals(toolName)) {
                    String res = phone.screen(args.optBoolean("with_image", false), ubuntu.getRootHomeDir(), emergencyStop, modelSupportsVision);
                    return new ToolExecResult(!res.startsWith("[PERMISSION_REQUIRED]"), false, res);
                }
                if ("phone_collect".equals(toolName)) {
                    String res = phone.collect(args.optString("direction", "up"), args.optInt("max_pages", 3), emergencyStop);
                    return new ToolExecResult(!res.startsWith("[PERMISSION_REQUIRED]"), false, res);
                }
                if ("phone_intent".equals(toolName)) {
                    String res = phone.triggerIntent(args.optString("action", ""), args.optString("uri", ""), emergencyStop);
                    return new ToolExecResult(res.startsWith("已触发") || res.startsWith("已在后台虚拟屏"), false, res);
                }
                if ("phone_notify".equals(toolName)) {
                    String res = phone.notifyUser(args.optString("title", "督可提醒"), args.optString("body", ""));
                    return new ToolExecResult(res.startsWith("已发送"), false, res);
                }
                if ("phone_handoff".equals(toolName)) {
                    return new ToolExecResult(true, false, phone.handoff(args.optString("reason", "")));
                }
                if ("phone_android_shell".equals(toolName)) {
                    String cmd = args.optString("command", "");
                    int timeoutSec = args.optInt("timeout_sec", 30);
                    String res = AndroidShellController.execute(ubuntu.getContext(), cmd, timeoutSec);
                    return new ToolExecResult(!res.startsWith("[PERMISSION_REQUIRED]") && !res.startsWith("[DISABLED]") && !res.startsWith("[ERROR]"), false, res);
                }
                if ("phone_skill_list".equals(toolName)) {
                    return new ToolExecResult(true, false, phone.getSkillStore().listSkillsFormatted());
                }
                if ("phone_skill_save".equals(toolName)) {
                    String res = phone.getSkillStore().saveCurrentAsSkill(args.optString("name", ""), args.optString("description", ""));
                    return new ToolExecResult(res.startsWith("已保存"), false, res);
                }
                if ("phone_skill_replay".equals(toolName)) {
                    String res = phone.getSkillStore().replaySkill(args.optString("name", ""), phone, emergencyStop);
                    return new ToolExecResult(!res.contains("未找到") && !res.contains("中止"), false, res);
                }

                // 写操作统一过 SafetyGate 硬性禁区检查
                Integer nid = args.has("node_id") ? args.optInt("node_id", -1) : null;
                SafetyGate.CheckResult sec = phone.preCheckWrite(toolName.substring(6), nid, args.optString("text", ""));
                if (sec.decision == SafetyGate.Decision.BLOCK_HANDOFF) {
                    ControlOverlay.hide();
                    return new ToolExecResult(false, false, "[SAFETY_BLOCKED] " + sec.reason);
                }

                if ("phone_tap".equals(toolName)) {
                    String res = phone.tapNode(args.optInt("node_id", -1), emergencyStop);
                    return new ToolExecResult(res.startsWith("已点击") || res.startsWith("已在虚拟屏") || res.startsWith("已通过"), false, res);
                }
                if ("phone_tap_xy".equals(toolName)) {
                    String res = phone.tapXY((float) args.optDouble("x", 0), (float) args.optDouble("y", 0), emergencyStop);
                    return new ToolExecResult(res.startsWith("已点击") || res.startsWith("已在虚拟屏"), false, res);
                }
                if ("phone_type".equals(toolName)) {
                    String res = phone.typeText(args.optString("text", ""), nid, args.optBoolean("submit", false), emergencyStop);
                    return new ToolExecResult(res.startsWith("已输入") || res.startsWith("已在虚拟屏") || res.startsWith("已通过剪贴板"), false, res);
                }
                if ("phone_scroll".equals(toolName)) {
                    String res = phone.scroll(args.optString("direction", "down"), emergencyStop);
                    return new ToolExecResult(res.startsWith("已向") || res.startsWith("已在虚拟屏"), false, res);
                }
                if ("phone_key".equals(toolName)) {
                    String res = phone.pressKey(args.optString("code", "back"), emergencyStop);
                    return new ToolExecResult(res.startsWith("已按下") || res.startsWith("已在虚拟屏"), false, res);
                }
            }

            if ("todo_add".equals(toolName)) {
                JSONArray arr = args.optJSONArray("todos");
                if (arr != null && arr.length() > 0) {
                    int n = 0;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject it = arr.optJSONObject(i);
                        if (it != null) {
                            store.createTask(it.optString("content", it.optString("title", "新任务")), null, 1);
                            n++;
                        }
                    }
                    return new ToolExecResult(true, false, "已批量添加 " + n + " 项到本地 Todo 清单");
                }
                String title = args.optString("title", args.optString("content", "新任务"));
                store.createTask(title, null, args.optInt("estimated_pomodoros", 1));
                return new ToolExecResult(true, false, "已添加到本地 Todo：" + title);
            }

            if ("memory_add".equals(toolName)) {
                String rawType = args.optString("memory_type", "short_term").trim();
                String type = "permanent".equalsIgnoreCase(rawType) ? "permanent" : "short_term";
                String content = args.optString("content", "").trim();
                if (!content.isEmpty()) {
                    store.addMemory(type, content);
                }
                return new ToolExecResult(true, false, "已写入本地「记忆 → " + ("permanent".equals(type) ? "永久记忆" : "简略记忆") + "」");
            }

            if ("mistake_import".equals(toolName)) {
                String subject = args.optString("subject", "综合").trim();
                if (subject.isEmpty() || "自动归类".equals(subject)) subject = "综合";
                String qMd = KatexRendererView.sanitizeCorruptedLatex(args.optString("question_md", "").trim());
                if (qMd.isEmpty()) {
                    return new ToolExecResult(false, false, "导入失败：缺少题干 question_md");
                }
                String aMd = KatexRendererView.sanitizeCorruptedLatex(args.optString("answer_md", "").trim());
                String anMd = KatexRendererView.sanitizeCorruptedLatex(args.optString("analysis_md", "").trim());
                String qType = args.optString("question_type", "解答题").trim();
                if (qType.isEmpty()) qType = "解答题";
                String myThought = args.optString("my_thought", "").trim();
                MistakeModels.ErrorReason reason = MistakeModels.ErrorReason.fromString(args.optString("error_reason", "CONCEPT_GAP"));
                MistakeModels.Confidence conf = MistakeModels.Confidence.fromString(args.optString("confidence", "MEDIUM"));

                List<String> tags = new ArrayList<>();
                JSONArray tagArr = args.optJSONArray("knowledge_tags");
                if (tagArr != null) {
                    for (int i = 0; i < tagArr.length(); i++) {
                        String t = tagArr.optString(i, "").trim();
                        if (!t.isEmpty()) tags.add(t);
                    }
                } else {
                    String tagStr = args.optString("knowledge_tags", "").trim();
                    if (!tagStr.isEmpty()) {
                        for (String t : tagStr.split("[,，、;；]")) {
                            String c = t.trim();
                            if (!c.isEmpty()) tags.add(c);
                        }
                    }
                }

                MistakeDbHelper mdb = MistakeDbHelper.getInstance(ubuntu.getContext());
                long now = System.currentTimeMillis();
                String cardId = "mc-" + java.util.UUID.randomUUID().toString().substring(0, 8);
                MistakeModels.MistakeCard card = MistakeModels.MistakeCard.createPending(
                    cardId, null, subject, qMd, null, null, reason, conf, now
                ).toBuilder()
                    .knowledgeTags(tags)
                    .questionType(qType)
                    .answerMd(aMd.isEmpty() ? "（待补充参考答案）" : aMd)
                    .analysisMd(anMd.isEmpty() ? "（来自对话导入，可随时补充解析）" : anMd)
                    .myThought(myThought)
                    .parseStatus(MistakeModels.ParseStatus.READY)
                    .build();

                List<MistakeModels.SimilarCardMatch> dups = MistakeScheduler.findSimilarCards(
                    qMd, subject, mdb.getAllActiveCards(), 1
                );
                mdb.insertCard(card);
                String dupNote = (!dups.isEmpty())
                    ? String.format(java.util.Locale.US, "（提示：题库中已有 %.0f%% 相似旧题）", dups.get(0).similarity * 100.0)
                    : "";
                String tagsDesc = tags.isEmpty() ? "未指定" : String.join("、", tags);
                return new ToolExecResult(true, false,
                    "已成功导入 AI 错题本！学科：「" + subject + "」，知识点：" + tagsDesc
                    + "，已加入 FSRS-5 今日待复习队列（可在「专注 → 错题本」查看）" + dupNote);
            }

            if ("read".equals(toolName)) {
                File f = safeHomeFile(args.optString("path"));
                if (!f.exists()) return new ToolExecResult(false, false, "文件不存在：" + args.optString("path"));
                String content = readAll(new FileInputStream(f));
                return new ToolExecResult(true, false, content.length() > 8000 ? content.substring(0, 8000) + "\n...[truncated]" : content);
            }

            if ("write".equals(toolName)) {
                File f = safeHomeFile(args.optString("path"));
                if (f.getParentFile() != null) f.getParentFile().mkdirs();
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(args.optString("content").getBytes(StandardCharsets.UTF_8));
                }
                return new ToolExecResult(true, false, "已写入本地沙箱文件：" + f.getName());
            }

            if ("edit".equals(toolName)) {
                File f = safeHomeFile(args.optString("path"));
                if (!f.exists()) return new ToolExecResult(false, false, "文件不存在：" + args.optString("path"));
                String cur = readAll(new FileInputStream(f));
                String oldTxt = args.optString("old_text");
                if (!cur.contains(oldTxt)) return new ToolExecResult(false, false, "未找到要替换的 old_text");
                String next = cur.replace(oldTxt, args.optString("new_text"));
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(next.getBytes(StandardCharsets.UTF_8));
                }
                return new ToolExecResult(true, false, "已修改文件：" + f.getName());
            }

            if ("bash".equals(toolName)) {
                String cmd = args.optString("command").trim();
                if (!ubuntu.isDeployed()) {
                    return new ToolExecResult(false, false, "手机本地 Ubuntu 沙箱尚未初始化，请先去「设置 → 本地沙箱 → 一键部署沙箱」");
                }
                StringBuilder out = new StringBuilder();
                int exitCode = ubuntu.execInUbuntu(cmd, line -> {
                    if (out.length() < 6000) out.append(line).append("\n");
                    cb.onToolOutput(line);
                }, procCtrl);
                String txt = out.toString().trim();
                if (procCtrl != null && procCtrl.isStoppedByUser()) {
                    String stoppedMsg = "[用户手动停止了该命令的执行]\n" + (txt.isEmpty() ? "(停止前无输出)" : "停止前已输出：\n" + txt);
                    return new ToolExecResult(false, true, stoppedMsg);
                }
                return new ToolExecResult(exitCode == 0, false, txt.isEmpty() ? ("[exit " + exitCode + "]") : txt);
            }
            return new ToolExecResult(false, false, "未知工具：" + toolName);
        } catch (Exception e) {
            return new ToolExecResult(false, false, "执行失败：" + e.getMessage());
        }
    }

    /**
     * 方案 B：直接桥接运行手机 Ubuntu 沙箱内安装的官方原版 @mariozechner/pi-coding-agent CLI
     */
    private void runOfficialPiCli(String userPrompt, String savedFilePath, String baseUrl, String apiKey, String model, RunHandle handle, long startedAt, Callbacks cb) {
        try {
            if (!ubuntu.isDeployed()) {
                String tip = "当前引擎为「官方原版 Pi CLI」，但本地 Ubuntu 沙箱尚未初始化。请前往「设置 → 本地沙箱 → 一键部署沙箱」，或切回「原生极速引擎」。";
                cb.onTextDelta(tip);
                store.addChatMessage("assistant", tip);
                cb.onDone(tip, 0, new ArrayList<>());
                return;
            }
            if (!ubuntu.isToolInstalled("pi")) {
                String tip = "尚未在沙箱内安装官方 Pi Agent CLI（`@mariozechner/pi-coding-agent`）。\n请前往「设置 → 本地沙箱」先安装 Node.js 再点击「安装官方 Pi Agent」，或前往「设置 → Agent 设置」切回原生极速引擎。";
                cb.onTextDelta(tip);
                store.addChatMessage("assistant", tip);
                cb.onDone(tip, 0, new ArrayList<>());
                return;
            }

            Map<String, Long> beforeSnapshot = snapshotRootHome();

            // 同步当前模型配置到 /root/.pi/agent/models.json
            File piAgentDir = new File(ubuntu.getRootHomeDir(), ".pi/agent");
            piAgentDir.mkdirs();
            JSONObject modelDef = new JSONObject()
                .put("id", model)
                .put("name", model)
                .put("reasoning", api.isModelCapEnabled(model, "reasoning"))
                .put("input", api.isModelCapEnabled(model, "vision")
                    ? new JSONArray().put("text").put("image")
                    : new JSONArray().put("text"))
                .put("contextWindow", 128000)
                .put("maxTokens", 8192);
            JSONObject providerObj = new JSONObject()
                .put("baseUrl", baseUrl)
                .put("apiKey", apiKey)
                .put("api", "openai-completions")
                .put("models", new JSONArray().put(modelDef));
            JSONObject modelsCfg = new JSONObject().put("providers", new JSONObject().put("duko", providerObj));
            try (FileOutputStream fos = new FileOutputStream(new File(piAgentDir, "models.json"))) {
                fos.write(modelsCfg.toString(2).getBytes(StandardCharsets.UTF_8));
            }

            String fullPrompt = (savedFilePath != null && !savedFilePath.isEmpty())
                ? (userPrompt + "\n(附件文件路径: " + savedFilePath + ")")
                : userPrompt;
            File promptFile = new File(ubuntu.getRootHomeDir(), ".pi/last_prompt.txt");
            try (FileOutputStream fos = new FileOutputStream(promptFile)) {
                fos.write(fullPrompt.getBytes(StandardCharsets.UTF_8));
            }

            String safeModel = model.replace("\"", "\\\"");
            String cliCmd = "export PATH=\"/usr/local/node/bin:$HOME/.npm-global/bin:/usr/local/bin:$PATH\" PI_OFFLINE=1 && " +
                "pi --offline --no-session --provider duko --model \"" + safeModel + "\" -p \"$(cat /root/.pi/last_prompt.txt)\" < /dev/null";

            UbuntuSandboxManager.ProcessControl procCtrl = new UbuntuSandboxManager.ProcessControl();
            handle.attachProc(procCtrl);
            cb.onToolStart("pi-cli", "pi --provider duko --model " + model, procCtrl::stop);

            StringBuilder outBuf = new StringBuilder();
            int exitCode = ubuntu.execInUbuntu(cliCmd, line -> {
                String clean = line.replaceAll("\\u001B\\[[;\\d]*[ -/]*[@-~]", "");
                outBuf.append(clean).append("\n");
                cb.onToolOutput(clean);
            }, procCtrl);
            handle.attachProc(null);

            String resultText = outBuf.toString().trim();
            boolean stopped = procCtrl.isStoppedByUser();
            cb.onToolEnd("pi-cli", "pi --model " + model, resultText.isEmpty() ? ("[exit " + exitCode + "]") : resultText, exitCode == 0 && !stopped, stopped);

            String reply = stopped
                ? ("已停止官方 Pi CLI 执行。\n\n" + (resultText.isEmpty() ? "" : resultText))
                : (resultText.isEmpty() ? ("官方 Pi CLI 执行结束（exit " + exitCode + "）。") : resultText);
            cb.onTextDelta(reply);
            String sessionId = store.getActiveSessionId();
            store.addChatMessage("assistant", reply);
            maybeSummarizeSessionTitle(sessionId, userPrompt, reply, baseUrl, apiKey, model);

            List<File> produced = detectProducedFiles(beforeSnapshot, reply);
            if (api.isAgentToolEnabled("memory")) {
                autoDistillShortMemory(userPrompt, reply, produced);
            }
            double sec = Math.max(0.2, (System.currentTimeMillis() - startedAt) / 1000.0);
            double tps = Math.round((Math.max(8, reply.length() * 0.7) / sec) * 10.0) / 10.0;
            cb.onSuggestions(extractSuggestions(reply, userPrompt));
            cb.onDone(stripSuggestionsLine(reply), tps, produced);
        } catch (Exception e) {
            if (!handle.isCancelled()) {
                cb.onError("官方 Pi CLI 启动异常：" + e.getMessage());
            }
        }
    }

    /**
     * 方案 C：桥接运行手机 Ubuntu 沙箱内安装的 DeepSeek Harness (@deepseek-ai/dsh)
     */
    private void runDeepSeekHarness(String userPrompt, String savedFilePath, String baseUrl, String apiKey, String model, RunHandle handle, long startedAt, Callbacks cb) {
        try {
            if (!ubuntu.isDeployed()) {
                String tip = "当前引擎为「DeepSeek Harness」，但本地 Ubuntu 沙箱尚未初始化。请前往「设置 → 本地沙箱 → 一键部署沙箱」。";
                cb.onTextDelta(tip);
                store.addChatMessage("assistant", tip);
                cb.onDone(tip, 0, new ArrayList<>());
                return;
            }
            if (!ubuntu.isToolInstalled("dsh")) {
                String tip = "尚未在沙箱内安装 DeepSeek Harness (`@deepseek-ai/dsh`)。\n请前往「设置 → 本地沙箱」点击安装「DeepSeek Harness (dsh)」，安装完成后底部终端右侧会自动出现「Harness」按钮。";
                cb.onTextDelta(tip);
                store.addChatMessage("assistant", tip);
                cb.onDone(tip, 0, new ArrayList<>());
                return;
            }

            Map<String, Long> beforeSnapshot = snapshotRootHome();
            String fullPrompt = (savedFilePath != null && !savedFilePath.isEmpty())
                ? (userPrompt + "\n(附件文件路径: " + savedFilePath + ")")
                : userPrompt;
            File dshDir = new File(ubuntu.getRootHomeDir(), ".dsh");
            dshDir.mkdirs();
            File promptFile = new File(dshDir, "last_prompt.txt");
            try (FileOutputStream fos = new FileOutputStream(promptFile)) {
                fos.write(fullPrompt.getBytes(StandardCharsets.UTF_8));
            }

            String safeKey = apiKey.replace("'", "'\\''");
            String rawUrl = baseUrl.trim().replaceAll("/+$", "");
            String safeUrl = rawUrl.replace("'", "'\\''");
            String dshBaseEnv = (rawUrl.isEmpty() || rawUrl.contains("api.deepseek.com"))
                ? "unset DEEPSEEK_BASE_URL; "
                : (rawUrl.contains("/anthropic") ? ("export DEEPSEEK_BASE_URL='" + safeUrl + "'; ") : "unset DEEPSEEK_BASE_URL; ");
            String cliCmd = "set -e; " + UbuntuSandboxManager.getEnsureNode24Script() + "; " +
                dshBaseEnv +
                "export DSH_HOME=/root/.dsh DEEPSEEK_API_KEY='" + safeKey + "' OPENAI_API_KEY='" + safeKey + "' " +
                "OPENAI_BASE_URL='" + safeUrl + "' " +
                "npm_config_registry=https://registry.npmmirror.com && " +
                "mkdir -p /root/.dsh && " +
                "dsh --profile headless \"$(cat /root/.dsh/last_prompt.txt)\" < /dev/null";

            UbuntuSandboxManager.ProcessControl procCtrl = new UbuntuSandboxManager.ProcessControl();
            handle.attachProc(procCtrl);
            cb.onToolStart("dsh", "DeepSeek Harness: " + model, procCtrl::stop);

            StringBuilder outBuf = new StringBuilder();
            int exitCode = ubuntu.execInUbuntu(cliCmd, line -> {
                String clean = line.replaceAll("\\u001B\\[[;\\d]*[ -/]*[@-~]", "");
                outBuf.append(clean).append("\n");
                cb.onToolOutput(clean);
            }, procCtrl);
            handle.attachProc(null);

            String resultText = outBuf.toString().trim();
            boolean stopped = procCtrl.isStoppedByUser();
            cb.onToolEnd("dsh", "dsh (" + model + ")", resultText.isEmpty() ? ("[exit " + exitCode + "]") : resultText, exitCode == 0 && !stopped, stopped);

            String reply = stopped
                ? ("已停止 DeepSeek Harness 执行。\n\n" + resultText)
                : (resultText.isEmpty() ? "DeepSeek Harness 执行完成，也可直接点击底部「Harness」进入完整 Web 控制台。" : resultText);
            cb.onTextDelta(reply);
            String sessionId = store.getActiveSessionId();
            store.addChatMessage("assistant", reply);
            maybeSummarizeSessionTitle(sessionId, userPrompt, reply, baseUrl, apiKey, model);

            List<File> produced = detectProducedFiles(beforeSnapshot, reply);
            if (api.isAgentToolEnabled("memory")) {
                autoDistillShortMemory(userPrompt, reply, produced);
            }
            double sec = Math.max(0.2, (System.currentTimeMillis() - startedAt) / 1000.0);
            double tps = Math.round((Math.max(8, reply.length() * 0.7) / sec) * 10.0) / 10.0;
            cb.onSuggestions(extractSuggestions(reply, userPrompt));
            cb.onDone(stripSuggestionsLine(reply), tps, produced);
        } catch (Exception e) {
            if (!handle.isCancelled()) {
                cb.onError("DeepSeek Harness 执行异常：" + e.getMessage());
            }
        }
    }

    public static String stripSuggestionsLine(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("(?m)^\\s*\\[SUGGESTIONS\\].*$", "").trim();
        return cleaned.isEmpty() ? raw.trim() : cleaned;
    }

    public static List<String> extractSuggestions(String raw, String userPrompt) {
        List<String> out = new ArrayList<>();
        if (raw != null) {
            Matcher m = Pattern.compile("(?m)^\\s*\\[SUGGESTIONS\\]\\s*(.+)$").matcher(raw);
            if (m.find()) {
                String[] parts = m.group(1).split("\\s*[\\|｜]\\s*");
                for (String p : parts) {
                    String s = p.replaceAll("^[\\d\\.、\\-•\\s]+", "").trim();
                    if (!s.isEmpty() && out.size() < 3) out.add(s);
                }
            }
        }
        String[] fallbacks = buildFallbackSuggestions(userPrompt);
        for (String fb : fallbacks) {
            if (out.size() >= 3) break;
            if (!out.contains(fb)) out.add(fb);
        }
        return out;
    }

    private static String[] buildFallbackSuggestions(String userPrompt) {
        String p = userPrompt == null ? "" : userPrompt;
        if (p.contains("日程") || p.contains("日历") || p.contains("计划") || p.contains("待办")) {
            return new String[]{
                "把这些事项拆成今天的番茄专注待办",
                "帮我安排今天最高效的时间表",
                "再帮我检查还有哪些容易遗漏的提醒"
            };
        }
        if (p.contains("短信") || p.contains("快递") || p.contains("取件") || p.contains("账单")) {
            return new String[]{
                "把重要提醒直接加入待办清单",
                "帮我按轻重缓急排个处理顺序",
                "帮我再看看近期日历有没有冲突"
            };
        }
        return new String[]{
            "帮我把刚才的结论拆成可执行待办",
            "再进一步展开讲讲关键细节",
            "给我一个可以直接上手的行动方案"
        };
    }

    /**
     * 首次引导进入聊天后，主动分析本地日历与短信摘要并写入记忆，生成自然问候与 3 条起始建议
     */
    public void summarizeDeviceDigestAsync(DeviceContextReader.DeviceDigest digest, String userName, DigestCallback cb) {
        new Thread(() -> {
            List<String> defaultSugs = new ArrayList<>();
            if (digest != null && digest.hasAnyData()) {
                String mem = digest.toMemorySummary();
                if (!mem.isEmpty()) {
                    store.addMemory("short_term", "【自动日程与短信摘要】" + mem);
                }
                String baseUrl = api.getAiBaseUrl().trim();
                String apiKey = api.getAiApiKey().trim();
                String model = api.getAiModel().trim();
                if (!baseUrl.isEmpty() && !apiKey.isEmpty() && !model.isEmpty()) {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("model", model);
                        body.put("temperature", 0.5);
                        body.put("max_tokens", 320);
                        JSONArray msgs = new JSONArray();
                        msgs.put(new JSONObject().put("role", "system").put("content",
                            "你是「督可」，温暖贴心的手机个人智能助理。请基于用户手机本地刚读取到的近期日历日程和短信，用亲切简洁的口吻（不超过 140 字）向用户汇报你发现的重点事项（说明已记住到本地记忆中），并结尾自然问一句「我们从哪一步开始呢？」。最后另起一行按格式输出 3 条具体可点击的下一步建议：[SUGGESTIONS] 建议1 | 建议2 | 建议3"));
                        msgs.put(new JSONObject().put("role", "user").put("content",
                            "用户姓名：" + userName + "\n" + digest.toPromptContext()));
                        body.put("messages", msgs);

                        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl.replaceAll("/+$", "") + "/chat/completions").openConnection();
                        conn.setRequestMethod("POST");
                        conn.setConnectTimeout(10000);
                        conn.setReadTimeout(15000);
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                        conn.setRequestProperty("Content-Type", "application/json");
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                        }
                        if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                            String raw = readAll(conn.getInputStream());
                            JSONObject obj = new JSONObject(raw);
                            JSONArray choices = obj.optJSONArray("choices");
                            if (choices != null && choices.length() > 0) {
                                JSONObject m = choices.getJSONObject(0).optJSONObject("message");
                                String content = m != null ? stripModelArtifacts(m.optString("content", "")) : "";
                                if (!content.isEmpty()) {
                                    List<String> sugs = extractSuggestions(content, "日程 短信");
                                    String clean = stripSuggestionsLine(content);
                                    conn.disconnect();
                                    cb.onReady(clean, sugs);
                                    return;
                                }
                            }
                        }
                        conn.disconnect();
                    } catch (Exception ignored) {}
                }

                // 离线或未配置模型时的本地高质量摘要兜底
                StringBuilder localMsg = new StringBuilder();
                localMsg.append("我刚刚在本地帮你看了一下最近的日历日程和短信，并已经帮你保存到记忆里啦：\n\n");
                if (!digest.calendarItems.isEmpty()) {
                    localMsg.append("📅 **近期日程**（").append(digest.calendarItems.size()).append("条）\n");
                    for (int i = 0; i < Math.min(3, digest.calendarItems.size()); i++) {
                        localMsg.append("• ").append(digest.calendarItems.get(i)).append("\n");
                    }
                    localMsg.append("\n");
                }
                if (!digest.smsItems.isEmpty()) {
                    localMsg.append("💬 **重要短信提醒**（").append(digest.smsItems.size()).append("条）\n");
                    for (int i = 0; i < Math.min(3, digest.smsItems.size()); i++) {
                        localMsg.append("• ").append(digest.smsItems.get(i)).append("\n");
                    }
                    localMsg.append("\n");
                }
                localMsg.append("我们从哪一步开始呢？");
                defaultSugs.add("帮我把这些日程和提醒整理成今天待办");
                defaultSugs.add("帮我规划今天最轻松高效的时间表");
                defaultSugs.add("先开启一个 25 分钟番茄专注");
                cb.onReady(localMsg.toString().trim(), defaultSugs);
            } else {
                defaultSugs.add("帮我规划今天的学习或工作待办");
                defaultSugs.add("帮我做一个背单词或复习小网页");
                defaultSugs.add("介绍一下你能帮我做哪些事");
                cb.onReady("我已经准备好随时帮你处理日程、专注计划与各种日常问题啦！我们从哪一步开始呢？", defaultSugs);
            }
        }).start();
    }

    /**
     * 后台异步为新会话生成精炼摘要标题（不阻塞主对话流程）
     */
    private void maybeSummarizeSessionTitle(String sessionId, String userPrompt, String reply, String baseUrl, String apiKey, String model) {
        if (!store.needsAiTitle(sessionId)) return;
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty() || model == null || model.isEmpty()) return;
        new Thread(() -> {
            try {
                String u = userPrompt == null ? "" : userPrompt.trim();
                String r = reply == null ? "" : reply.trim();
                if (u.length() > 180) u = u.substring(0, 180);
                if (r.length() > 220) r = r.substring(0, 220);

                JSONObject body = new JSONObject();
                body.put("model", model);
                body.put("temperature", 0.3);
                body.put("max_tokens", 32);
                JSONArray msgs = new JSONArray();
                msgs.put(new JSONObject().put("role", "system").put("content",
                    "你是会话标题摘要助手。请用 6 到 14 个中文字符精准概括下面对话的核心主题，只输出标题本身，不要引号、序号、书名号或句号。"));
                msgs.put(new JSONObject().put("role", "user").put("content", "用户：" + u + "\n助手：" + r));
                body.put("messages", msgs);

                HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl.replaceAll("/+$", "") + "/chat/completions").openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(12000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                    String raw = readAll(conn.getInputStream());
                    JSONObject obj = new JSONObject(raw);
                    JSONArray choices = obj.optJSONArray("choices");
                    if (choices != null && choices.length() > 0) {
                        JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
                        String title = msg != null ? msg.optString("content", "") : "";
                        title = stripModelArtifacts(title)
                            .replaceAll("[\\r\\n]+", " ")
                            .replaceAll("^[「『\"'《【\\-•\\d\\.\\s]+", "")
                            .replaceAll("[」』\"'》】。！？!?,，\\.\\s]+$", "")
                            .trim();
                        if (title.length() > 22) title = title.substring(0, 22);
                        if (!title.isEmpty()) {
                            store.updateSessionTitle(sessionId, title, true);
                        }
                    }
                }
                conn.disconnect();
            } catch (Exception ignored) {}
        }).start();
    }

    private static String stripModelArtifacts(String text) {
        if (text == null) return "";
        return text
            .replaceAll("<[\\|｜]+DSML[\\|｜]+[^>]*>", "")
            .replaceAll("</[\\|｜]+DSML[\\|｜]+[^>]*>", "")
            .trim();
    }

    private void autoDistillShortMemory(String userPrompt, String reply, List<File> produced) {
        try {
            String q = userPrompt != null ? userPrompt.replaceAll("\\s+", " ").trim() : "";
            if (q.length() < 4) return;
            if (q.length() > 42) q = q.substring(0, 42) + "…";
            String r = reply != null ? reply.replaceAll("[#*`\\r\\n]+", " ").replaceAll("\\s+", " ").trim() : "";
            if (r.length() > 64) r = r.substring(0, 64) + "…";
            StringBuilder sb = new StringBuilder();
            sb.append("对话沉淀：").append(q);
            if (!r.isEmpty()) sb.append(" → ").append(r);
            if (produced != null && !produced.isEmpty()) {
                sb.append(" [产出文件: ");
                for (int i = 0; i < Math.min(3, produced.size()); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(produced.get(i).getName());
                }
                sb.append("]");
            }
            store.addMemory("short_term", sb.toString());
        } catch (Exception ignored) {}
    }

    private Map<String, Long> snapshotRootHome() {
        Map<String, Long> map = new LinkedHashMap<>();
        if (ubuntu.isDeployed()) {
            scanDir(ubuntu.getRootHomeDir(), "root:", 0, map);
        }
        if (ubuntu.hasStoragePermission()) {
            File shareDir = ubuntu.getShareDir();
            if (shareDir.exists()) scanDir(shareDir, "share:", 0, map);
        }
        return map;
    }

    private void scanDir(File dir, String prefix, int depth, Map<String, Long> out) {
        if (dir == null || !dir.exists() || depth > 4 || out.size() > 800) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            String name = c.getName();
            if (name.startsWith(".") || "node_modules".equals(name) || "__pycache__".equals(name) || "DukoShare".equals(name) || "logs".equals(name) || "skills".equals(name)) continue;
            String rel = prefix.endsWith(":") ? (prefix + name) : (prefix + "/" + name);
            if (c.isDirectory()) {
                scanDir(c, rel, depth + 1, out);
            } else if (c.isFile()) {
                out.put(rel, c.lastModified());
            }
        }
    }

    private List<File> detectProducedFiles(Map<String, Long> before, String replyText) {
        Map<String, File> found = new LinkedHashMap<>();
        File home = ubuntu.getRootHomeDir();
        File shareDir = ubuntu.getShareDir();
        Map<String, Long> after = snapshotRootHome();
        for (Map.Entry<String, Long> e : after.entrySet()) {
            Long prev = before.get(e.getKey());
            if (prev == null || !prev.equals(e.getValue())) {
                String k = e.getKey();
                File f = k.startsWith("share:")
                    ? new File(shareDir, k.substring(6))
                    : new File(home, k.startsWith("root:") ? k.substring(5) : k);
                if (f.exists() && f.isFile() && f.length() > 0) {
                    try { found.put(f.getCanonicalPath(), f); } catch (Exception ignored) {}
                }
            }
        }
        // 同时从回复文本中提取显式提到的 /storage/emulated/0/DukoShare/... 与 /root/... 真实文件
        if (replyText != null && !replyText.isEmpty()) {
            Matcher sm = Pattern.compile("/storage/emulated/0/DukoShare/([^\\s`\"'<>()（）【】]+\\.[A-Za-z0-9]{1,8})").matcher(replyText);
            while (sm.find()) {
                try {
                    File f = new File(shareDir, sm.group(1)).getCanonicalFile();
                    if (f.getPath().startsWith(shareDir.getCanonicalPath()) && f.exists() && f.isFile()) {
                        found.put(f.getCanonicalPath(), f);
                    }
                } catch (Exception ignored) {}
            }
            Matcher rm = Pattern.compile("/root/([^\\s`\"'<>()（）【】]+\\.[A-Za-z0-9]{1,8})").matcher(replyText);
            while (rm.find()) {
                try {
                    String rel = rm.group(1);
                    File f = rel.startsWith("DukoShare/")
                        ? new File(shareDir, rel.substring("DukoShare/".length())).getCanonicalFile()
                        : safeHomeFile(rel);
                    if (f.exists() && f.isFile()) found.put(f.getCanonicalPath(), f);
                } catch (Exception ignored) {}
            }
        }
        return new ArrayList<>(found.values());
    }

    private File safeHomeFile(String rel) throws Exception {
        File root = ubuntu.getRootHomeDir().getCanonicalFile();
        File target = new File(root, rel.replaceFirst("^/+", "")).getCanonicalFile();
        if (!target.getPath().startsWith(root.getPath())) {
            throw new Exception("安全拦截：禁止访问沙箱 /root 以外的路径");
        }
        return target;
    }

    private List<ToolCall> parseXmlToolCalls(String text) {
        List<ToolCall> list = new ArrayList<>();
        Matcher m = Pattern.compile("<tool_call>([\\s\\S]*?)</tool_call>", Pattern.CASE_INSENSITIVE).matcher(text);
        int idx = 0;
        while (m.find()) {
            String inner = m.group(1).trim();
            try {
                if (inner.startsWith("{")) {
                    JSONObject o = new JSONObject(inner);
                    String name = o.optString("name", o.optString("tool"));
                    JSONObject a = o.optJSONObject("arguments");
                    if (a == null) a = o;
                    if (!name.isEmpty()) list.add(new ToolCall("xml-" + (idx++), name, a.toString()));
                } else {
                    int b = inner.indexOf('{');
                    if (b > 0) {
                        String name = inner.substring(0, b).trim();
                        String js = inner.substring(b).trim();
                        if (!name.isEmpty()) list.add(new ToolCall("xml-" + (idx++), name, js));
                    }
                }
            } catch (Exception ignored) {}
        }
        Matcher bm = Pattern.compile("<bash>([\\s\\S]*?)</bash>", Pattern.CASE_INSENSITIVE).matcher(text);
        while (bm.find()) {
            String cmd = bm.group(1).trim();
            if (!cmd.isEmpty()) {
                try {
                    list.add(new ToolCall("bash-" + (idx++), "bash", new JSONObject().put("command", cmd).toString()));
                } catch (Exception ignored) {}
            }
        }
        return list;
    }

    private String readAll(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append("\n");
        } catch (Exception ignored) {}
        return sb.toString().trim();
    }

    private static final class ToolCall {
        String id, name, argsJson;
        ToolCall(String id, String name, String argsJson) { this.id = id; this.name = name; this.argsJson = argsJson; }
    }

    private static final class TurnResult {
        final String text;
        final List<ToolCall> toolCalls;
        final int charCount;
        TurnResult(String text, List<ToolCall> toolCalls, int charCount) {
            this.text = text; this.toolCalls = toolCalls; this.charCount = charCount;
        }
    }

    private static final class ToolExecResult {
        final boolean ok;
        final boolean stoppedByUser;
        final String output;
        ToolExecResult(boolean ok, boolean stoppedByUser, String output) {
            this.ok = ok; this.stoppedByUser = stoppedByUser; this.output = output;
        }
    }
}
