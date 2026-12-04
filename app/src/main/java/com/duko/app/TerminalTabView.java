package com.duko.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 仅官网极客版（direct）显示：
 * - 未初始化沙箱时：清晰提示「你还未初始化沙箱，请去设置 → 本地沙箱 → 一键部署沙箱」并提供一键跳转按钮
 * - 已初始化后：持久化真实 PTY 交互式 Ubuntu 24.04 终端（支持 pi / vim / python3 / ssh）
 *   + 完整虚拟功能键栏（ESC / TAB / CTRL / ALT / 方向键 / HOME / END / PGUP / PGDN / ^C / ^D / ^L 等）
 */
public class TerminalTabView extends FrameLayout {
    private final Activity activity;
    private final UbuntuSandboxManager ubuntu;
    private final Runnable onGoSandboxSettings;

    private final LinearLayout uninitView;
    private final LinearLayout termView;
    private final TextView consoleTv;
    private final ScrollView consoleScroll;
    private final EditText cmdEt;
    private final TextView ctrlKeyTv;
    private final TextView altKeyTv;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Object bufLock = new Object();
    private final StringBuilder outputBuf = new StringBuilder();
    private final AtomicBoolean flushQueued = new AtomicBoolean(false);

    private volatile Process shellProc = null;
    private volatile OutputStream shellIn = null;
    private boolean ctrlLatched = false;
    private boolean altLatched = false;

    public TerminalTabView(Activity activity, UbuntuSandboxManager ubuntu, Runnable onGoSandboxSettings) {
        super(activity);
        this.activity = activity;
        this.ubuntu = ubuntu;
        this.onGoSandboxSettings = onGoSandboxSettings;
        setBackgroundColor(UiKit.BG);

        // 1. 未初始化提示视图
        uninitView = new LinearLayout(activity);
        uninitView.setOrientation(LinearLayout.VERTICAL);
        uninitView.setGravity(Gravity.CENTER);
        uninitView.setPadding(UiKit.dp(activity, 28), UiKit.dp(activity, 32), UiKit.dp(activity, 28), UiKit.dp(activity, 32));

        LinearLayout guideCard = new LinearLayout(activity);
        guideCard.setOrientation(LinearLayout.VERTICAL);
        guideCard.setGravity(Gravity.CENTER_HORIZONTAL);
        guideCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 22, UiKit.BORDER));
        guideCard.setPadding(UiKit.dp(activity, 24), UiKit.dp(activity, 28), UiKit.dp(activity, 24), UiKit.dp(activity, 28));

        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.device_android_sandbox);
        guideCard.addView(icon, new LinearLayout.LayoutParams(UiKit.dp(activity, 112), UiKit.dp(activity, 112)));

        TextView title = new TextView(activity);
        title.setText("你还未初始化沙箱");
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        title.setPadding(0, UiKit.dp(activity, 14), 0, UiKit.dp(activity, 8));
        guideCard.addView(title);

        TextView desc = new TextView(activity);
        desc.setText("请去 设置 → 本地沙箱 → 一键部署沙箱\n部署完成后即可在此使用 Ubuntu 24.04 交互式 PTY 终端（支持 pi / vim / python3）。");
        desc.setTextSize(13.5f);
        desc.setLineSpacing(UiKit.dp(activity, 3), 1f);
        desc.setTextColor(UiKit.TEXT_SUB);
        desc.setGravity(Gravity.CENTER);
        guideCard.addView(desc);

        Button goBtn = UiKit.primaryButton(activity, "去设置 → 本地沙箱");
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 44));
        gLp.topMargin = UiKit.dp(activity, 20);
        goBtn.setOnClickListener(v -> onGoSandboxSettings.run());
        guideCard.addView(goBtn, gLp);

        uninitView.addView(guideCard, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(uninitView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 2. 已初始化交互式终端视图
        termView = new LinearLayout(activity);
        termView.setOrientation(LinearLayout.VERTICAL);
        termView.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 12), UiKit.dp(activity, 8));

        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView tHead = new TextView(activity);
        tHead.setText("Ubuntu 24.04 PTY 终端");
        tHead.setTextSize(17);
        tHead.setTypeface(Typeface.DEFAULT_BOLD);
        tHead.setTextColor(UiKit.TEXT);
        topBar.addView(tHead, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView restartBtn = UiKit.chip(activity, "重启会话", UiKit.SURFACE, UiKit.TEXT_SUB);
        restartBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
        restartBtn.setOnClickListener(v -> restartShell());
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.rightMargin = UiKit.dp(activity, 6);
        topBar.addView(restartBtn, rLp);

        TextView mgrBtn = UiKit.chip(activity, "沙箱设置", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        mgrBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mgrBtn.setOnClickListener(v -> onGoSandboxSettings.run());
        topBar.addView(mgrBtn);
        termView.addView(topBar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 快捷命令条
        HorizontalScrollView quickScroll = new HorizontalScrollView(activity);
        quickScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout quickRow = new LinearLayout(activity);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setPadding(0, UiKit.dp(activity, 6), 0, UiKit.dp(activity, 6));
        for (String c : new String[]{"pi", "ls -la", "cd /root/DukoShare", "node -v", "python3 --version", "clear"}) {
            TextView chip = UiKit.chip(activity, c, UiKit.SURFACE, UiKit.TEXT);
            chip.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
            chip.setTypeface(Typeface.MONOSPACE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = UiKit.dp(activity, 6);
            chip.setOnClickListener(v -> {
                if ("clear".equals(c)) {
                    clearConsole();
                    sendRawBytes("\u000C");
                } else {
                    sendLine(c);
                }
            });
            quickRow.addView(chip, lp);
        }
        quickScroll.addView(quickRow);
        termView.addView(quickScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 暗色控制台输出区
        consoleScroll = new ScrollView(activity);
        consoleScroll.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
        consoleScroll.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        consoleScroll.setFillViewport(true);

        consoleTv = new TextView(activity);
        consoleTv.setTypeface(Typeface.MONOSPACE);
        consoleTv.setTextSize(12f);
        consoleTv.setLineSpacing(UiKit.dp(activity, 1), 1f);
        consoleTv.setTextColor(UiKit.TERM_TEXT);
        consoleTv.setTextIsSelectable(true);
        consoleScroll.addView(consoleTv);
        termView.addView(consoleScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // 终端虚拟功能按键栏（2行：Row1 控制键 + Row2 方向与符号键）
        LinearLayout extraKeysWrap = new LinearLayout(activity);
        extraKeysWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ekLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ekLp.topMargin = UiKit.dp(activity, 6);

        // Row 1: ESC, TAB, CTRL, ALT, ^C, ^D, ^Z, ^L, ⌫
        HorizontalScrollView row1Scroll = new HorizontalScrollView(activity);
        row1Scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);

        row1.addView(makeKeyBtn("ESC", () -> sendRawBytes("\u001B")));
        row1.addView(makeKeyBtn("TAB", () -> sendRawBytes("\t")));

        ctrlKeyTv = makeKeyBtn("CTRL", null);
        ctrlKeyTv.setOnClickListener(v -> {
            ctrlLatched = !ctrlLatched;
            updateModifierKeyStyles();
        });
        row1.addView(ctrlKeyTv);

        altKeyTv = makeKeyBtn("ALT", null);
        altKeyTv.setOnClickListener(v -> {
            altLatched = !altLatched;
            updateModifierKeyStyles();
        });
        row1.addView(altKeyTv);

        row1.addView(makeKeyBtn("^C", () -> sendRawBytes("\u0003")));
        row1.addView(makeKeyBtn("^D", () -> sendRawBytes("\u0004")));
        row1.addView(makeKeyBtn("^Z", () -> sendRawBytes("\u001A")));
        row1.addView(makeKeyBtn("^L", () -> { clearConsole(); sendRawBytes("\u000C"); }));
        row1.addView(makeKeyBtn("⌫", () -> sendRawBytes("\u007F")));
        row1Scroll.addView(row1);
        extraKeysWrap.addView(row1Scroll);

        // Row 2: ↑, ↓, ←, →, HOME, END, PGUP, PGDN, /, -, |, ~, ↵
        HorizontalScrollView row2Scroll = new HorizontalScrollView(activity);
        row2Scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = UiKit.dp(activity, 5);

        row2.addView(makeKeyBtn("↑", () -> sendRawBytes("\u001B[A")));
        row2.addView(makeKeyBtn("↓", () -> sendRawBytes("\u001B[B")));
        row2.addView(makeKeyBtn("←", () -> sendRawBytes("\u001B[D")));
        row2.addView(makeKeyBtn("→", () -> sendRawBytes("\u001B[C")));
        row2.addView(makeKeyBtn("HOME", () -> sendRawBytes("\u001B[H")));
        row2.addView(makeKeyBtn("END", () -> sendRawBytes("\u001B[F")));
        row2.addView(makeKeyBtn("PGUP", () -> sendRawBytes("\u001B[5~")));
        row2.addView(makeKeyBtn("PGDN", () -> sendRawBytes("\u001B[6~")));
        row2.addView(makeKeyBtn("/", () -> insertOrSendChar("/")));
        row2.addView(makeKeyBtn("-", () -> insertOrSendChar("-")));
        row2.addView(makeKeyBtn("|", () -> insertOrSendChar("|")));
        row2.addView(makeKeyBtn("~", () -> insertOrSendChar("~")));
        row2.addView(makeKeyBtn("↵", () -> sendRawBytes("\r")));
        row2Scroll.addView(row2);
        extraKeysWrap.addView(row2Scroll, r2Lp);

        termView.addView(extraKeysWrap, ekLp);

        // 底部命令输入行
        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
        inputRow.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5), UiKit.dp(activity, 6), UiKit.dp(activity, 5));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        inLp.topMargin = UiKit.dp(activity, 6);

        TextView prompt = new TextView(activity);
        prompt.setText("$ ");
        prompt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        prompt.setTextSize(13);
        prompt.setTextColor(UiKit.TERM_PROMPT);
        inputRow.addView(prompt);

        cmdEt = new EditText(activity);
        cmdEt.setHint("输入命令或按键，回车发送至 PTY...");
        cmdEt.setHintTextColor(Color.parseColor("#6E6D68"));
        cmdEt.setTextColor(UiKit.TERM_TEXT);
        cmdEt.setTypeface(Typeface.MONOSPACE);
        cmdEt.setTextSize(13);
        cmdEt.setBackground(null);
        cmdEt.setSingleLine(true);
        cmdEt.setImeOptions(EditorInfo.IME_ACTION_SEND);
        cmdEt.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submitInputBox();
                return true;
            }
            return false;
        });
        inputRow.addView(cmdEt, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        Button sendBtn = UiKit.primaryButton(activity, "发送");
        sendBtn.setOnClickListener(v -> submitInputBox());
        inputRow.addView(sendBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 34)));
        termView.addView(inputRow, inLp);
        addView(termView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        refreshState();
    }

    private TextView makeKeyBtn(String label, Runnable onClick) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setTextColor(UiKit.TERM_TEXT);
        tv.setBackground(UiKit.roundBg(activity, Color.parseColor("#2A2926"), 8, Color.parseColor("#44423C")));
        tv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 10), UiKit.dp(activity, 7));
        tv.setMinWidth(UiKit.dp(activity, 38));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.rightMargin = UiKit.dp(activity, 5);
        tv.setLayoutParams(lp);
        if (onClick != null) tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private void updateModifierKeyStyles() {
        ctrlKeyTv.setBackground(UiKit.roundBg(activity, ctrlLatched ? UiKit.ACCENT : Color.parseColor("#2A2926"), 8, ctrlLatched ? UiKit.ACCENT : Color.parseColor("#44423C")));
        ctrlKeyTv.setTextColor(ctrlLatched ? Color.WHITE : UiKit.TERM_TEXT);
        altKeyTv.setBackground(UiKit.roundBg(activity, altLatched ? UiKit.ACCENT : Color.parseColor("#2A2926"), 8, altLatched ? UiKit.ACCENT : Color.parseColor("#44423C")));
        altKeyTv.setTextColor(altLatched ? Color.WHITE : UiKit.TERM_TEXT);
    }

    private void insertOrSendChar(String ch) {
        if (cmdEt.hasFocus()) {
            int pos = Math.max(0, cmdEt.getSelectionStart());
            cmdEt.getText().insert(pos, ch);
        } else {
            sendRawBytes(ch);
        }
    }

    private void submitInputBox() {
        String text = cmdEt.getText().toString();
        cmdEt.setText("");
        if (ctrlLatched && text.length() == 1) {
            char c = Character.toUpperCase(text.charAt(0));
            ctrlLatched = false;
            updateModifierKeyStyles();
            if (c >= '@' && c <= '_') {
                sendRawBytes(String.valueOf((char) (c - '@')));
                return;
            }
        }
        if (altLatched && !text.isEmpty()) {
            altLatched = false;
            updateModifierKeyStyles();
            sendRawBytes("\u001B" + text);
            return;
        }
        sendLine(text);
    }

    public void refreshState() {
        boolean ready = ubuntu.isDeployed();
        uninitView.setVisibility(ready ? View.GONE : View.VISIBLE);
        termView.setVisibility(ready ? View.VISIBLE : View.GONE);
        if (ready && (shellProc == null || !isShellAlive())) {
            startShell();
        }
    }

    private boolean isShellAlive() {
        Process p = shellProc;
        if (p == null) return false;
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException alive) {
            return true;
        }
    }

    private void restartShell() {
        stopShell();
        clearConsole();
        startShell();
    }

    private void stopShell() {
        Process p = shellProc;
        shellProc = null;
        shellIn = null;
        if (p != null) {
            try { p.destroyForcibly(); } catch (Exception ignored) {}
        }
    }

    /**
     * 同步督客当前模型配置到 /root/.pi/agent/models.json 与 settings.json，确保终端直接输入 `pi` 即可用
     */
    private void syncPiConfigForTerminal() {
        try {
            DukoApi api = new DukoApi(activity);
            String baseUrl = api.getAiBaseUrl().trim().replaceAll("/+$", "");
            String apiKey = api.getAiApiKey().trim();
            String model = api.getAiModel().trim();
            if (baseUrl.isEmpty() || apiKey.isEmpty() || model.isEmpty()) return;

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
            JSONObject settingsCfg = new JSONObject()
                .put("defaultProvider", "duko")
                .put("defaultModel", model);
            try (FileOutputStream fos = new FileOutputStream(new File(piAgentDir, "settings.json"))) {
                fos.write(settingsCfg.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    private void startShell() {
        appendText("正在启动 Ubuntu 24.04 PTY 交互终端...\n");
        new Thread(() -> {
            try {
                syncPiConfigForTerminal();
                Process p = ubuntu.startInteractivePtySession();
                shellProc = p;
                shellIn = p.getOutputStream();
                InputStream is = p.getInputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    String chunk = new String(buf, 0, n, StandardCharsets.UTF_8);
                    String clean = stripAnsi(chunk);
                    if (!clean.isEmpty()) {
                        DukoLogger.log("TERM_OUT", clean.replace("\n", " "));
                        appendText(clean);
                    }
                }
                int code = p.waitFor();
                appendText("\n[终端会话已结束 exit " + code + "，点击右上角「重启会话」可重新打开]\n");
            } catch (Exception e) {
                DukoLogger.log("TERM_ERR", e.getMessage());
                appendText("\n[终端启动失败: " + e.getMessage() + "]\n");
            }
        }).start();
    }

    private void sendLine(String cmd) {
        if (!isShellAlive()) startShell();
        DukoLogger.log("TERM_IN", cmd);
        sendRawBytes(cmd + "\r");
    }

    private void sendRawBytes(String raw) {
        if (!isShellAlive()) return;
        new Thread(() -> {
            try {
                OutputStream os = shellIn;
                if (os != null) {
                    os.write(raw.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } catch (Exception e) {
                DukoLogger.log("TERM_ERR", "write failed: " + e.getMessage());
            }
        }).start();
    }

    private void clearConsole() {
        synchronized (bufLock) {
            outputBuf.setLength(0);
        }
        uiHandler.post(() -> consoleTv.setText(""));
    }

    private void appendText(String text) {
        synchronized (bufLock) {
            outputBuf.append(text);
            if (outputBuf.length() > 24000) {
                outputBuf.delete(0, outputBuf.length() - 20000);
            }
        }
        if (flushQueued.compareAndSet(false, true)) {
            uiHandler.postDelayed(() -> {
                flushQueued.set(false);
                String snap;
                synchronized (bufLock) {
                    snap = outputBuf.toString();
                }
                consoleTv.setText(snap);
                View child = consoleScroll.getChildAt(0);
                if (child != null) {
                    int targetY = Math.max(0, child.getBottom() - consoleScroll.getHeight() + consoleScroll.getPaddingBottom());
                    consoleScroll.scrollTo(0, targetY);
                }
            }, 60);
        }
    }

    private static String stripAnsi(String s) {
        if (s == null) return "";
        return s
            .replaceAll("\\u001B\\][^\\u0007\\u001B]*(\\u0007|\\u001B\\\\)", "")
            .replaceAll("\\u001B\\[[0-9;?]*[ -/]*[@-~]", "")
            .replace("\r\n", "\n")
            .replace("\r", "\n");
    }
}
