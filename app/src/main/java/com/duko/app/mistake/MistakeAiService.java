package com.duko.app.mistake;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.duko.app.BuildConfig;
import com.duko.app.DukoApi;
import com.duko.app.DukoLogger;
import com.duko.app.UbuntuSandboxManager;
import com.duko.app.mistake.MistakeModels.MistakeCard;
import com.duko.app.mistake.MistakeModels.MistakeVariant;
import com.duko.app.mistake.MistakeModels.ParseStatus;
import com.duko.app.mistake.MistakeModels.SimilarCardMatch;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Async AI pipeline for Duko Mistake Book:
 * 1. Multimodal image/text ingestion -> JSON extraction + local duplicate check
 * 2. Progressive 3-step Socratic hints without spoiling final answer
 * 3. Two-stage anti-poison AI variant generation (+ optional Ubuntu sandbox Python check)
 */
public final class MistakeAiService {
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 90_000;
    private static final long SANDBOX_VERIFY_TIMEOUT_MS = 15_000L;
    private static final Pattern THINK_BLOCK = Pattern.compile("<think>[\\s\\S]*?</think>", Pattern.CASE_INSENSITIVE);

    public interface IngestCallback {
        default void onStatusChanged(String cardId, ParseStatus status) {}
        void onSuccess(MistakeCard updatedCard, List<SimilarCardMatch> suspectedDuplicates);
        void onError(String cardId, String errorMessage);
    }

    public interface HintCallback {
        void onSuccess(int stepIndex, String hintMd);
        void onError(int stepIndex, String errorMessage);
    }

    public interface VariantCallback {
        default void onProgress(String stageMessage) {}
        void onSuccess(MistakeVariant variant);
        void onError(String errorMessage);
    }

    private final Context appContext;
    private final DukoApi api;
    private final MistakeDbHelper db;
    private final ExecutorService executor;
    private final Handler mainHandler;

    public MistakeAiService(Context context) {
        this(context, new DukoApi(context), MistakeDbHelper.getInstance(context));
    }

    public MistakeAiService(Context context, DukoApi api, MistakeDbHelper db) {
        this.appContext = context.getApplicationContext();
        this.api = api != null ? api : new DukoApi(this.appContext);
        this.db = db != null ? db : MistakeDbHelper.getInstance(this.appContext);
        this.executor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "duko-mistake-ai");
            t.setDaemon(true);
            return t;
        });
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    public boolean isAiConfigured() {
        return !api.getAiApiKey().trim().isEmpty()
            && !api.getAiBaseUrl().trim().isEmpty()
            && !api.getAiModel().trim().isEmpty();
    }

    /**
     * Async multimodal ingest:
     * Card is already persisted as PENDING; immediately transitions to PARSING,
     * calls multimodal LLM (or graceful offline fallback when unconfigured),
     * updates DB to READY (or FAILED), and runs local duplicate detection.
     */
    public void ingestAsync(MistakeCard initialCard, IngestCallback callback) {
        if (initialCard == null) {
            post(() -> {
                if (callback != null) callback.onError("", "错题卡片为空");
            });
            return;
        }
        final String cardId = initialCard.id;
        db.updateParseStatus(cardId, ParseStatus.PARSING, null);
        post(() -> {
            if (callback != null) callback.onStatusChanged(cardId, ParseStatus.PARSING);
        });

        executor.execute(() -> {
            try {
                if (!isAiConfigured()) {
                    handleOfflineIngestFallback(initialCard, callback);
                    return;
                }

                String apiKey = api.getAiApiKey().trim();
                String baseUrl = api.getAiBaseUrl().trim().replaceAll("/+$", "");
                String model = api.getAiModel().trim();

                List<String> targetImagePaths = chooseIngestImagePaths(initialCard);
                List<String> imageDataUrls = new ArrayList<>();
                for (String p : targetImagePaths) {
                    String dataUrl = ImageCropHelper.encodeImageToBase64DataUrl(p);
                    if (dataUrl != null && !dataUrl.isEmpty()) {
                        imageDataUrls.add(dataUrl);
                    }
                }

                JSONArray messages = buildIngestMessages(initialCard, imageDataUrls);
                String rawReply = callChatCompletion(baseUrl, apiKey, model, messages, 0.2);
                JSONObject parsed = extractJsonObject(rawReply);

                boolean isAutoSubject = isBlank(initialCard.subject) || "自动归类".equals(initialCard.subject.trim());
                String subject = isAutoSubject
                    ? firstNonBlank(parsed.optString("subject", ""), "", "综合")
                    : initialCard.subject.trim();
                List<String> tags = parseStringList(parsed.optJSONArray("knowledge_tags"));
                if (tags.isEmpty() && initialCard.knowledgeTags != null) {
                    tags = new ArrayList<>(initialCard.knowledgeTags);
                }
                String questionType = firstNonBlank(parsed.optString("question_type", ""), initialCard.questionType, "解答题");
                String questionMd = KatexRendererView.sanitizeCorruptedLatex(
                    firstNonBlank(parsed.optString("question_md", ""), initialCard.questionMd, "（图片错题，请结合题干图复习）")
                );
                String answerMd = KatexRendererView.sanitizeCorruptedLatex(parsed.optString("answer_md", "").trim());
                String analysisMd = KatexRendererView.sanitizeCorruptedLatex(parsed.optString("analysis_md", "").trim());
                if (answerMd.isEmpty()) {
                    answerMd = "请结合原图核对参考答案。";
                }
                if (analysisMd.isEmpty()) {
                    analysisMd = "AI 未返回详细解析，可点击「原图」对照订正。";
                }

                db.updateParseResult(
                    cardId, subject, tags, questionType,
                    questionMd, answerMd, analysisMd,
                    ParseStatus.READY, null
                );
                MistakeCard updated = db.getCardById(cardId);
                if (updated == null) {
                    updated = initialCard.toBuilder()
                        .subject(subject).knowledgeTags(tags).questionType(questionType)
                        .questionMd(questionMd).answerMd(answerMd).analysisMd(analysisMd)
                        .parseStatus(ParseStatus.READY).parseError(null)
                        .build();
                }

                List<SimilarCardMatch> duplicates = findDuplicatesExcludingSelf(updated);
                final MistakeCard finalCard = updated;
                post(() -> {
                    if (callback != null) {
                        callback.onStatusChanged(cardId, ParseStatus.READY);
                        callback.onSuccess(finalCard, duplicates);
                    }
                });
            } catch (Exception e) {
                String msg = e.getMessage() != null && !e.getMessage().trim().isEmpty()
                    ? e.getMessage().trim()
                    : "AI 解析失败，请检查网络或模型配置后重试";
                DukoLogger.log("MISTAKE_AI", "ingestAsync failed cardId=" + cardId + " err=" + msg);
                failIngest(cardId, msg, callback);
            }
        });
    }

    /**
     * Progressive Socratic hint (step 1 = core concept, step 2 = key formula/setup,
     * step 3 = next deduction step) without revealing the final answer.
     */
    public void requestStepHintAsync(MistakeCard card, int stepIndex, HintCallback callback) {
        final int step = Math.max(1, Math.min(3, stepIndex));
        if (card == null) {
            post(() -> {
                if (callback != null) callback.onError(step, "错题卡片为空");
            });
            return;
        }
        executor.execute(() -> {
            try {
                if (!isAiConfigured()) {
                    String fallback = buildOfflineHint(card, step);
                    post(() -> {
                        if (callback != null) callback.onSuccess(step, fallback);
                    });
                    return;
                }

                String apiKey = api.getAiApiKey().trim();
                String baseUrl = api.getAiBaseUrl().trim().replaceAll("/+$", "");
                String model = api.getAiModel().trim();

                JSONArray messages = buildHintMessages(card, step);
                String reply = callChatCompletion(baseUrl, apiKey, model, messages, 0.3);
                String clean = stripThinkBlocks(reply).trim();
                if (clean.isEmpty()) {
                    clean = buildOfflineHint(card, step);
                }
                final String finalHint = clean;
                post(() -> {
                    if (callback != null) callback.onSuccess(step, finalHint);
                });
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "获取分步提示失败";
                DukoLogger.log("MISTAKE_AI", "requestStepHintAsync failed step=" + step + " err=" + msg);
                post(() -> {
                    if (callback != null) callback.onError(step, msg);
                });
            }
        });
    }

    /**
     * AI Variant Generation with Anti-Poison Verification:
     * - Stage 1: Generate same-concept variant (+ optional Python verification script for STEM).
     * - Stage 2: Independent LLM solve & consistency check; AND on direct flavor when
     *   BuildConfig.ENABLE_UBUNTU_SANDBOX is true & ubuntu is deployed & Python script exists,
     *   execute it inside Ubuntu sandbox to confirm validity (verifiedBySandbox = true).
     *   Rejects and retries once if inconsistent. Persists verified variant via db.insertVariant.
     */
    public void generateVariantAsync(
        MistakeCard card,
        UbuntuSandboxManager ubuntu,
        VariantCallback callback
    ) {
        if (card == null) {
            post(() -> {
                if (callback != null) callback.onError("错题卡片为空");
            });
            return;
        }
        executor.execute(() -> {
            if (!isAiConfigured()) {
                post(() -> {
                    if (callback != null) {
                        callback.onError("尚未配置 AI 模型 API Key，请前往「设置 → 模型配置」配置后再生成变式题");
                    }
                });
                return;
            }

            String apiKey = api.getAiApiKey().trim();
            String baseUrl = api.getAiBaseUrl().trim().replaceAll("/+$", "");
            String model = api.getAiModel().trim();
            String rejectFeedback = null;

            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    final String stage1Msg = (attempt == 0)
                        ? "正在生成同考点变式题..."
                        : "首次验真发现偏差，正在重新生成变式题...";
                    post(() -> {
                        if (callback != null) callback.onProgress(stage1Msg);
                    });

                    // Stage 1: Generate variant
                    JSONArray genMsgs = buildVariantGenMessages(card, rejectFeedback);
                    String genReply = callChatCompletion(baseUrl, apiKey, model, genMsgs, attempt == 0 ? 0.45 : 0.25);
                    JSONObject genJson = extractJsonObject(genReply);

                    String varQ = genJson.optString("variant_question_md", "").trim();
                    String varA = genJson.optString("variant_answer_md", "").trim();
                    String varAnalysis = genJson.optString("variant_analysis_md", "").trim();
                    String pyScript = genJson.optString("verification_python", "").trim();

                    if (varQ.isEmpty() || varA.isEmpty()) {
                        rejectFeedback = "生成的变式题题干或答案为空，请完整输出 JSON 字段。";
                        continue;
                    }

                    // Stage 2A: Independent LLM anti-poison verification
                    post(() -> {
                        if (callback != null) callback.onProgress("正在进行独立反投毒验真...");
                    });
                    JSONArray verifyMsgs = buildVariantVerifyMessages(varQ, varA, card.subject);
                    String verifyReply = callChatCompletion(baseUrl, apiKey, model, verifyMsgs, 0.1);
                    JSONObject verifyJson = extractJsonObject(verifyReply);

                    boolean llmConsistent = verifyJson.optBoolean("is_consistent", false);
                    String verifyReason = verifyJson.optString("reason", "").trim();
                    if (!llmConsistent) {
                        DukoLogger.log("MISTAKE_AI", "Variant rejected by LLM verifier (attempt " + attempt + "): " + verifyReason);
                        rejectFeedback = "独立验算认为答案不一致：" + verifyReason;
                        continue;
                    }

                    // Stage 2B: Optional Ubuntu sandbox Python verification (direct flavor only)
                    boolean verifiedBySandbox = false;
                    if (BuildConfig.ENABLE_UBUNTU_SANDBOX
                        && ubuntu != null
                        && ubuntu.isDeployed()
                        && !pyScript.isEmpty()) {
                        post(() -> {
                            if (callback != null) callback.onProgress("正在 Ubuntu 沙箱运行 Python 数值/符号验算...");
                        });
                        SandboxCheckResult sbRes = runPythonVerificationInSandbox(ubuntu, pyScript);
                        if (sbRes.outcome == SandboxOutcome.VERIFIED) {
                            verifiedBySandbox = true;
                        } else if (sbRes.outcome == SandboxOutcome.FAILED_MATH) {
                            DukoLogger.log("MISTAKE_AI", "Variant rejected by sandbox Python check (attempt " + attempt + "): " + sbRes.detail);
                            rejectFeedback = "Ubuntu 沙箱 Python 验算失败：" + sbRes.detail;
                            continue;
                        }
                        // SandboxOutcome.SKIPPED (e.g. python3/sympy missing or timeout): keep verifiedBySandbox=false, trust Pass 2A
                    }

                    MistakeVariant variant = new MistakeVariant(
                        "var-" + UUID.randomUUID().toString().substring(0, 8),
                        card.id,
                        varQ,
                        varA,
                        varAnalysis.isEmpty() ? "参考独立验算步骤核对。" : varAnalysis,
                        verifiedBySandbox,
                        false,
                        false,
                        System.currentTimeMillis()
                    );
                    db.insertVariant(variant);

                    final MistakeVariant finalVariant = variant;
                    post(() -> {
                        if (callback != null) callback.onSuccess(finalVariant);
                    });
                    return;
                } catch (Exception e) {
                    DukoLogger.log("MISTAKE_AI", "generateVariantAsync attempt=" + attempt + " err=" + e.getMessage());
                    rejectFeedback = "上次生成解析异常：" + e.getMessage();
                    if (attempt == 1) {
                        String msg = e.getMessage() != null ? e.getMessage() : "变式题生成异常，请稍后重试";
                        post(() -> {
                            if (callback != null) callback.onError(msg);
                        });
                        return;
                    }
                }
            }

            post(() -> {
                if (callback != null) {
                    callback.onError("变式题二次反投毒验真未通过（为避免误导已自动拦截），请稍后重试");
                }
            });
        });
    }

    private enum SandboxOutcome { VERIFIED, FAILED_MATH, SKIPPED }

    private static final class SandboxCheckResult {
        final SandboxOutcome outcome;
        final String detail;
        SandboxCheckResult(SandboxOutcome outcome, String detail) {
            this.outcome = outcome;
            this.detail = detail;
        }
    }

    private SandboxCheckResult runPythonVerificationInSandbox(UbuntuSandboxManager ubuntu, String pyScript) {
        String b64 = Base64.encodeToString(pyScript.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String tmpFile = "/tmp/duko_v_" + UUID.randomUUID().toString().substring(0, 8) + ".py";
        String cmd = "command -v python3 >/dev/null 2>&1 || { echo 'NO_PYTHON3'; exit 127; }; "
            + "printf '%s' '" + b64 + "' | base64 -d > " + tmpFile + " && "
            + "python3 " + tmpFile + "; EC=$?; rm -f " + tmpFile + "; exit $EC";

        UbuntuSandboxManager.ProcessControl ctrl = new UbuntuSandboxManager.ProcessControl();
        StringBuilder out = new StringBuilder();
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(SANDBOX_VERIFY_TIMEOUT_MS);
                ctrl.stop();
            } catch (InterruptedException ignored) {}
        }, "duko-sandbox-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        try {
            int exitCode = ubuntu.execInUbuntu(cmd, line -> {
                if (out.length() < 2000) {
                    out.append(line).append("\n");
                }
            }, ctrl);
            watchdog.interrupt();

            String output = out.toString().trim();
            if (ctrl.isStoppedByUser()) {
                return new SandboxCheckResult(SandboxOutcome.SKIPPED, "sandbox timeout");
            }
            if (exitCode == 127 || output.contains("NO_PYTHON3") || output.contains("ModuleNotFoundError")) {
                return new SandboxCheckResult(SandboxOutcome.SKIPPED, "python3 or optional module unavailable");
            }
            if (exitCode == 0) {
                return new SandboxCheckResult(SandboxOutcome.VERIFIED, output);
            }
            if (output.contains("AssertionError") || output.contains("VERIFIED_FAIL")) {
                return new SandboxCheckResult(SandboxOutcome.FAILED_MATH, trimForLog(output));
            }
            // SyntaxError or runtime edge case in generated check script: treat as skipped unless explicit math failure
            return new SandboxCheckResult(SandboxOutcome.SKIPPED, trimForLog(output));
        } catch (Exception e) {
            watchdog.interrupt();
            return new SandboxCheckResult(SandboxOutcome.SKIPPED, e.getMessage());
        }
    }

    private void handleOfflineIngestFallback(MistakeCard initialCard, IngestCallback callback) {
        String subject = firstNonBlank(initialCard.subject, "未分类", "未分类");
        List<String> tags = initialCard.knowledgeTags != null && !initialCard.knowledgeTags.isEmpty()
            ? new ArrayList<>(initialCard.knowledgeTags)
            : Collections.singletonList("待AI解析");
        String qType = firstNonBlank(initialCard.questionType, "错题", "错题");
        String qMd = firstNonBlank(
            initialCard.questionMd,
            "（离线模式：已保存题干图，请结合上方图片主动回忆作答）",
            "（离线模式：已保存题干图，请结合上方图片主动回忆作答）"
        );
        String aMd = "尚未配置 AI 模型 API Key，暂未自动提取参考答案。请点击「原图」对照答案，或前往「设置 → 模型配置」配置后点击重试解析。";
        String analysisMd = "提示：配置支持视觉识图的模型后，系统将自动提取 LaTeX 公式、知识点标签与详细分步解析。";

        db.updateParseResult(
            initialCard.id, subject, tags, qType,
            qMd, aMd, analysisMd,
            ParseStatus.READY, null
        );
        MistakeCard updated = db.getCardById(initialCard.id);
        if (updated == null) {
            updated = initialCard.toBuilder()
                .subject(subject).knowledgeTags(tags).questionType(qType)
                .questionMd(qMd).answerMd(aMd).analysisMd(analysisMd)
                .parseStatus(ParseStatus.READY).parseError(null)
                .build();
        }
        List<SimilarCardMatch> duplicates = findDuplicatesExcludingSelf(updated);
        final MistakeCard finalCard = updated;
        post(() -> {
            if (callback != null) {
                callback.onStatusChanged(initialCard.id, ParseStatus.READY);
                callback.onSuccess(finalCard, duplicates);
            }
        });
    }

    private void failIngest(String cardId, String errorMsg, IngestCallback callback) {
        db.updateParseStatus(cardId, ParseStatus.FAILED, errorMsg);
        post(() -> {
            if (callback != null) {
                callback.onStatusChanged(cardId, ParseStatus.FAILED);
                callback.onError(cardId, errorMsg);
            }
        });
    }

    private List<SimilarCardMatch> findDuplicatesExcludingSelf(MistakeCard target) {
        if (target == null || isBlank(target.questionMd)) {
            return Collections.emptyList();
        }
        List<MistakeCard> allActive = db.getAllActiveCards();
        List<MistakeCard> candidates = new ArrayList<>(allActive.size());
        for (MistakeCard c : allActive) {
            if (c != null && !target.id.equals(c.id)) {
                candidates.add(c);
            }
        }
        return MistakeScheduler.findSimilarCards(target.questionMd, target.subject, candidates, 3);
    }

    private List<String> chooseIngestImagePaths(MistakeCard card) {
        List<String> out = new ArrayList<>();
        String raw = !isBlank(card.questionImagePath) ? card.questionImagePath : card.sourceImagePath;
        if (isBlank(raw)) return out;
        for (String seg : raw.split("\\|")) {
            String p = seg.trim();
            if (!p.isEmpty() && new File(p).exists()) {
                out.add(p);
            }
        }
        if (out.isEmpty() && !isBlank(card.sourceImagePath) && !card.sourceImagePath.equals(raw)) {
            for (String seg : card.sourceImagePath.split("\\|")) {
                String p = seg.trim();
                if (!p.isEmpty() && new File(p).exists()) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    private JSONArray buildIngestMessages(MistakeCard card, List<String> imageDataUrls) throws Exception {
        String sys = "你是高精度学科错题结构化提取专家。请严格只输出一个合法 JSON 对象，不要输出任何额外说明或 Markdown 围栏。\n"
            + "JSON 字段要求：\n"
            + "{\n"
            + "  \"subject\": \"学科名称，如 数学/物理/化学/英语/计算机/生物\",\n"
            + "  \"knowledge_tags\": [\"知识点1\", \"知识点2\"],\n"
            + "  \"question_type\": \"题型，如 选择题/填空题/解答题/证明题/计算题\",\n"
            + "  \"question_md\": \"干净完整的题干 Markdown，所有行内数学公式用 $...$，独立公式用 $$...$$，不要包含手写答案\",\n"
            + "  \"answer_md\": \"标准参考答案（含公式用 $...$ / $$...$$）\",\n"
            + "  \"analysis_md\": \"分步骤详细解析与易错点提醒（含公式用 $...$ / $$...$$）\"\n"
            + "}\n"
            + "重要：JSON 字符串中的 LaTeX 反斜杠必须双写转义（例如 \\\\frac{1}{2}、\\\\sqrt{x}）。";

        StringBuilder userText = new StringBuilder();
        userText.append("请识别并解析这道错题，输出上述 JSON。");
        if (!isBlank(card.subject) && !"自动归类".equals(card.subject.trim())) {
            userText.append("\n用户已指定学科：").append(card.subject);
        } else {
            userText.append("\n学科为「自动归类」，请根据题目内容自动准确判断最合适的学科名称。");
        }
        if (card.errorReason != null) {
            userText.append("\n用户标记错因：").append(card.errorReason.getLabel());
        }
        if (!isBlank(card.myThought)) {
            userText.append("\n用户当时的解题思路：\n").append(card.myThought)
                .append("\n请在 analysis_md 中专门指出用户当时思路的误区或卡点，并给出正确纠偏方法。");
        }
        if (!isBlank(card.questionMd)) {
            userText.append("\n用户补充题干文字：\n").append(card.questionMd);
        }

        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sys));
        if (imageDataUrls != null && !imageDataUrls.isEmpty()) {
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("type", "text").put("text", userText.toString()));
            for (String dataUrl : imageDataUrls) {
                parts.put(new JSONObject()
                    .put("type", "image_url")
                    .put("image_url", new JSONObject().put("url", dataUrl)));
            }
            msgs.put(new JSONObject().put("role", "user").put("content", parts));
        } else {
            msgs.put(new JSONObject().put("role", "user").put("content", userText.toString()));
        }
        return msgs;
    }

    private JSONArray buildHintMessages(MistakeCard card, int step) throws Exception {
        String stepGoal;
        if (step == 1) {
            stepGoal = "第 1 步提示：只帮助学生识别本题的核心考点、隐藏条件或审题关键，绝对不要给出公式展开或最终答案。";
        } else if (step == 2) {
            stepGoal = "第 2 步提示：给出解题所需的关键公式、定理或建模切入点，绝对不要代入算出最终答案。";
        } else {
            stepGoal = "第 3 步提示：推进到下一步关键推导或变形方向，留出最后一步计算让学生自己完成，严禁直接说出最终答案！";
        }
        String sys = "你是苏格拉底式错题辅导老师「督可」。" + stepGoal
            + "\n要求：中文简洁输出（2-4 句话以内），数学公式使用 $...$ 或 $$...$$，不要泄露最终答案。";

        StringBuilder prompt = new StringBuilder();
        prompt.append("学科：").append(firstNonBlank(card.subject, "综合", "综合")).append("\n");
        if (card.knowledgeTags != null && !card.knowledgeTags.isEmpty()) {
            prompt.append("知识点：").append(String.join("、", card.knowledgeTags)).append("\n");
        }
        prompt.append("题干：\n").append(card.questionMd).append("\n");
        if (!isBlank(card.analysisMd)) {
            prompt.append("（仅供你参考把控方向，严禁直接剧透）参考解析：\n").append(card.analysisMd);
        }

        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sys));
        msgs.put(new JSONObject().put("role", "user").put("content", prompt.toString()));
        return msgs;
    }

    private String buildOfflineHint(MistakeCard card, int step) {
        String tags = (card.knowledgeTags != null && !card.knowledgeTags.isEmpty())
            ? String.join("、", card.knowledgeTags)
            : firstNonBlank(card.subject, "核心概念", "核心概念");
        String reason = card.errorReason != null ? card.errorReason.getLabel() : "思路卡壳";
        if (step == 1) {
            return "【提示 1 · 锁定考点】先圈出题干已知条件与未知量，回忆「" + tags + "」的基本定义，注意规避你上次的「" + reason + "」。";
        }
        if (step == 2) {
            return "【提示 2 · 建立关系】尝试在草稿纸上列出连接已知量与目标量的核心公式/定理或画出示意图，先不急着代入数字。";
        }
        return "【提示 3 · 推进推导】检查边界条件、正负号与单位是否一致，把式子化简一步后再核对答案。";
    }

    private JSONArray buildVariantGenMessages(MistakeCard card, String rejectFeedback) throws Exception {
        String sys = "你是严谨的学科命题专家。请根据原错题的核心考点，设计一道「同考点、换数值/换情境」的全新变式题，严格只输出一个合法 JSON 对象：\n"
            + "{\n"
            + "  \"variant_question_md\": \"全新变式题题干 Markdown（公式用 $...$ / $$...$$）\",\n"
            + "  \"variant_answer_md\": \"变式题的精确最终答案（公式用 $...$）\",\n"
            + "  \"variant_analysis_md\": \"变式题的分步解析（公式用 $...$ / $$...$$）\",\n"
            + "  \"verification_python\": \"若为数学/物理/化学计算或逻辑题，给一段仅用 Python3 标准库(math/fractions等)自检答案的短脚本，断言正确后 print('VERIFIED_OK')；非理科计算题留空字符串\"\n"
            + "}\n"
            + "注意：JSON 中 LaTeX 反斜杠必须双写转义（如 \\\\frac{1}{2}）。务必确保题目条件无矛盾且答案精确无误。";

        StringBuilder user = new StringBuilder();
        user.append("原题学科：").append(firstNonBlank(card.subject, "综合", "综合")).append("\n");
        if (card.knowledgeTags != null && !card.knowledgeTags.isEmpty()) {
            user.append("核心考点：").append(String.join("、", card.knowledgeTags)).append("\n");
        }
        user.append("原题题干：\n").append(card.questionMd).append("\n");
        if (!isBlank(card.answerMd)) {
            user.append("原题答案：\n").append(card.answerMd).append("\n");
        }
        if (!isBlank(rejectFeedback)) {
            user.append("\n【重要修正要求】上一次生成的变式题未通过验真：").append(rejectFeedback)
                .append("\n请重新出一道条件清晰、计算完全自洽的变式题。");
        }

        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sys));
        msgs.put(new JSONObject().put("role", "user").put("content", user.toString()));
        return msgs;
    }

    private JSONArray buildVariantVerifyMessages(String varQ, String candidateAnswer, String subject) throws Exception {
        String sys = "你是独立的学科题目反投毒审校员。请先独立从零求解下面的题目，得出你自己的答案，再与「候选答案」严格比对（数学等价即可视为一致）。\n"
            + "严格只输出一个合法 JSON 对象：\n"
            + "{\n"
            + "  \"independent_answer\": \"你独立求出的答案\",\n"
            + "  \"is_consistent\": true,\n"
            + "  \"reason\": \"简短说明一致或不一致的原因；若题目条件矛盾/无解/缺条件，is_consistent 必须为 false\"\n"
            + "}";

        String user = "学科：" + firstNonBlank(subject, "综合", "综合") + "\n"
            + "题目：\n" + varQ + "\n\n"
            + "候选答案：\n" + candidateAnswer;

        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", sys));
        msgs.put(new JSONObject().put("role", "user").put("content", user));
        return msgs;
    }

    private String callChatCompletion(
        String baseUrl,
        String apiKey,
        String model,
        JSONArray messages,
        double temperature
    ) throws Exception {
        JSONObject payload = new JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", temperature)
            .put("stream", false);

        String endpoint = baseUrl.endsWith("/chat/completions") ? baseUrl : (baseUrl + "/chat/completions");
        URL url = new URL(endpoint);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        conn.setDoOutput(true);

        try {
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String body = readAll(is);
            if (code < 200 || code >= 300) {
                String lower = body != null ? body.toLowerCase() : "";
                if ((code == 400 || code == 422) && (lower.contains("image") || lower.contains("vision") || lower.contains("multimodal"))) {
                    throw new Exception("当前模型(" + model + ")不支持识图，请在设置中切换多模态模型");
                }
                throw new Exception("模型接口异常 (" + code + "): " + trimForLog(body));
            }
            JSONObject root = new JSONObject(body);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                throw new Exception("模型返回为空");
            }
            JSONObject msg = choices.optJSONObject(0).optJSONObject("message");
            if (msg == null) {
                throw new Exception("模型返回缺少 message");
            }
            String content = msg.optString("content", "");
            if (content.trim().isEmpty()) {
                throw new Exception("模型返回内容为空");
            }
            return content;
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject extractJsonObject(String raw) throws Exception {
        String cleaned = stripThinkBlocks(raw).trim();
        // Strip markdown code fences if present
        if (cleaned.startsWith("```")) {
            int firstNl = cleaned.indexOf('\n');
            if (firstNl >= 0) {
                cleaned = cleaned.substring(firstNl + 1);
            }
            int lastFence = cleaned.lastIndexOf("```");
            if (lastFence >= 0) {
                cleaned = cleaned.substring(0, lastFence);
            }
            cleaned = cleaned.trim();
        }
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new Exception("模型未返回有效 JSON 格式");
        }
        String candidate = cleaned.substring(start, end + 1);
        // 优先修复未双写转义的 LaTeX 反斜杠（尤其是 \frac / \to / \times / \beta / \right 等会与 \f \t \b \r 冲突的命令）
        String preRepaired = repairUnescapedLatexBackslashes(candidate);
        try {
            return new JSONObject(preRepaired);
        } catch (Exception firstErr) {
            return new JSONObject(candidate);
        }
    }

    /**
     * Repairs single backslashes inside JSON strings that are not valid JSON escapes
     * OR are LaTeX commands starting with f/t/b/r/n (e.g. \frac, \to, \times, \theta, \beta, \right, \neq).
     */
    private static String repairUnescapedLatexBackslashes(String json) {
        StringBuilder sb = new StringBuilder(json.length() + 32);
        boolean inString = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') {
                inString = !inString;
                sb.append(c);
                continue;
            }
            if (inString && c == '\\') {
                if (i + 1 < json.length()) {
                    char next = json.charAt(i + 1);
                    if (next == '"' || next == '\\' || next == '/') {
                        sb.append(c).append(next);
                        i++;
                        continue;
                    }
                    if (next == 'u' && i + 5 < json.length() && isHex4(json, i + 2)) {
                        sb.append(json, i, i + 6);
                        i += 5;
                        continue;
                    }
                    if (next == 'n' || next == 'r' || next == 't' || next == 'f' || next == 'b') {
                        if (!looksLikeLatexCommand(json, i + 1)) {
                            sb.append(c).append(next);
                            i++;
                            continue;
                        }
                    }
                }
                sb.append("\\\\");
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean looksLikeLatexCommand(String s, int cmdStart) {
        int end = cmdStart;
        while (end < s.length() && Character.isLetter(s.charAt(end))) {
            end++;
        }
        int len = end - cmdStart;
        if (len < 2) return false;
        String word = s.substring(cmdStart, end);
        return word.equals("frac") || word.equals("forall") || word.equals("flat")
            || word.equals("to") || word.equals("times") || word.equals("theta") || word.equals("text")
            || word.equals("tan") || word.equals("tfrac") || word.equals("tau") || word.equals("triangle")
            || word.equals("therefore") || word.equals("top")
            || word.equals("beta") || word.equals("bar") || word.equals("begin") || word.equals("bm")
            || word.equals("binom") || word.equals("big") || word.equals("bullet") || word.equals("because")
            || word.equals("boldsymbol")
            || word.equals("right") || word.equals("rightarrow") || word.equals("rho") || word.equals("rm")
            || word.equals("neq") || word.equals("ne") || word.equals("nabla") || word.equals("nu") || word.equals("notin");
    }

    private static boolean isHex4(String s, int offset) {
        for (int i = offset; i < offset + 4; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    private static String stripThinkBlocks(String text) {
        if (text == null) return "";
        return THINK_BLOCK.matcher(text).replaceAll("");
    }

    private static List<String> parseStringList(JSONArray arr) {
        List<String> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            String item = arr.optString(i, "").trim();
            if (!item.isEmpty() && !list.contains(item)) {
                list.add(item);
            }
        }
        return list;
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append("\n");
            }
        }
        return sb.toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String firstNonBlank(String a, String b, String fallback) {
        if (!isBlank(a)) return a.trim();
        if (!isBlank(b)) return b.trim();
        return fallback;
    }

    private static String trimForLog(String s) {
        if (s == null) return "";
        String oneLine = s.replace("\r", " ").replace("\n", " ").trim();
        return oneLine.length() > 180 ? oneLine.substring(0, 180) + "…" : oneLine;
    }

    private void post(Runnable r) {
        mainHandler.post(r);
    }
}
