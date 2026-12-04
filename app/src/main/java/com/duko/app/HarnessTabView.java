package com.duko.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DeepSeek Harness (`dsh web`) 专属控制面板与交互式 WebView：
 * - 安装 `@deepseek-ai/dsh` 后自动出现在底部导航栏「终端」右侧
 * - 一键拉起本地 `dsh web` (http://127.0.0.1:3080) 并自动加载完整 Harness Web UI
 */
public class HarnessTabView extends LinearLayout {
    private static final int DSH_PORT = 3080;
    private static final String DSH_URL = "http://127.0.0.1:" + DSH_PORT;

    private final Activity activity;
    private final DukoApi api;
    private final UbuntuSandboxManager ubuntu;
    private final TextView statusChip;
    private final TextView logToggleBtn;
    private final WebView webView;
    private final ScrollView logScroll;
    private final TextView logTv;
    private final StringBuilder logBuf = new StringBuilder();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private volatile Process dshProc = null;
    private volatile boolean serverReady = false;
    private volatile boolean polling = false;
    private volatile String detectedUrl = null;
    private boolean showLogs = true;

    private static final Pattern LOCAL_URL_PATTERN =
        Pattern.compile("https?://(?:127\\.0\\.0\\.1|localhost):\\d+[^\\s\"'<>\\]\\)]*");

    @SuppressLint("SetJavaScriptEnabled")
    public HarnessTabView(Activity activity, DukoApi api, UbuntuSandboxManager ubuntu) {
        super(activity);
        this.activity = activity;
        this.api = api;
        this.ubuntu = ubuntu;
        setOrientation(VERTICAL);
        setBackgroundColor(UiKit.BG);

        // 顶部状态控制栏
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(UiKit.SURFACE);
        topBar.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

        TextView titleTv = new TextView(activity);
        titleTv.setText("Harness");
        titleTv.setTextSize(17);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(UiKit.TEXT);
        topBar.addView(titleTv);

        statusChip = UiKit.chip(activity, "○ 未启动", UiKit.SURFACE_SOFT, UiKit.TEXT_MUTED);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sLp.leftMargin = UiKit.dp(activity, 8);
        topBar.addView(statusChip, sLp);

        topBar.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        logToggleBtn = UiKit.chip(activity, "隐藏日志", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        logToggleBtn.setOnClickListener(v -> {
            showLogs = !showLogs;
            updateBodyVisibility();
        });
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lLp.rightMargin = UiKit.dp(activity, 6);
        topBar.addView(logToggleBtn, lLp);

        TextView restartBtn = UiKit.chip(activity, "启动/重启", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        restartBtn.setTypeface(Typeface.DEFAULT_BOLD);
        restartBtn.setOnClickListener(v -> restartServer());
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.rightMargin = UiKit.dp(activity, 6);
        topBar.addView(restartBtn, rLp);

        TextView stopBtn = UiKit.chip(activity, "停止", UiKit.SURFACE_SOFT, UiKit.TEXT_MUTED);
        stopBtn.setOnClickListener(v -> stopServer());
        topBar.addView(stopBtn);

        addView(topBar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        View div = new View(activity);
        div.setBackgroundColor(UiKit.BORDER);
        addView(div, new LayoutParams(LayoutParams.MATCH_PARENT, 1));

        // 主体容器：WebView + 启动/运行日志控制台
        FrameLayout body = new FrameLayout(activity);

        webView = new WebView(activity);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        try {
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        } catch (Exception ignored) {}
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        body.addView(webView, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        logScroll = new ScrollView(activity);
        logScroll.setBackgroundColor(UiKit.TERM_BG);
        logScroll.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12));
        logScroll.setFillViewport(true);
        logTv = new TextView(activity);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(12f);
        logTv.setTextColor(UiKit.TERM_TEXT);
        logTv.setText("[DeepSeek Harness] 准备启动本地 dsh web (127.0.0.1:3080)...\n首次运行会自动初始化 DSH_HOME 插件运行时，请稍候。");
        logScroll.addView(logTv);
        body.addView(logScroll, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        updateBodyVisibility();
    }

    public boolean handleBack() {
        if (!showLogs && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    public void onTabOpened() {
        if (!isProcAlive() && !serverReady) {
            startServer();
        }
    }

    public void destroy() {
        stopServer();
        try { webView.destroy(); } catch (Exception ignored) {}
    }

    private void updateBodyVisibility() {
        logScroll.setVisibility(showLogs ? View.VISIBLE : View.GONE);
        webView.setVisibility(showLogs ? View.GONE : View.VISIBLE);
        logToggleBtn.setText(showLogs ? "看界面" : "看日志");
    }

    private boolean isProcAlive() {
        Process p = dshProc;
        if (p == null) return false;
        try { p.exitValue(); return false; } catch (IllegalThreadStateException alive) { return true; }
    }

    private void appendLog(String line) {
        DukoLogger.log("DSH_WEB", line);
        handler.post(() -> {
            logBuf.append(line).append("\n");
            if (logBuf.length() > 16000) logBuf.delete(0, logBuf.length() - 12000);
            logTv.setText(logBuf.toString());
            logScroll.post(() -> {
                View c = logScroll.getChildAt(0);
                if (c != null) logScroll.scrollTo(0, Math.max(0, c.getBottom() - logScroll.getHeight()));
            });
        });
    }

    private void setStatus(String text, int bg, int fg) {
        handler.post(() -> {
            statusChip.setText(text);
            statusChip.setBackground(UiKit.roundBg(activity, bg, 10, 0));
            statusChip.setTextColor(fg);
        });
    }

    private void restartServer() {
        stopServer();
        logBuf.setLength(0);
        showLogs = true;
        updateBodyVisibility();
        startServer();
    }

    private void stopServer() {
        polling = false;
        serverReady = false;
        Process p = dshProc;
        dshProc = null;
        if (p != null) {
            try { p.destroyForcibly(); } catch (Exception ignored) {}
        }
        setStatus("○ 已停止", UiKit.SURFACE_SOFT, UiKit.TEXT_MUTED);
    }

    private void startServer() {
        if (isProcAlive()) return;
        serverReady = false;
        detectedUrl = null;
        setStatus("● 启动中...", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        appendLog("[Duko] 正在检查 Node.js (>=24.9.0) 并拉起 DeepSeek Harness (dsh web --host 127.0.0.1 --port " + DSH_PORT + ")...");

        new Thread(() -> {
            try {
                String safeKey = api.getAiApiKey().trim().replace("'", "'\\''");
                String rawUrl = api.getAiBaseUrl().trim().replaceAll("/+$", "");
                String safeUrl = rawUrl.replace("'", "'\\''");
                // DeepSeek Harness 内置适配器走 Messages 协议，默认根地址为 https://api.deepseek.com/anthropic；
                // 切勿将 OpenAI 协议的 https://api.deepseek.com/v1 注入 DEEPSEEK_BASE_URL，否则会请求 /v1/messages 报 HTTP 404！
                String dshBaseEnv = (rawUrl.isEmpty() || rawUrl.contains("api.deepseek.com"))
                    ? "unset DEEPSEEK_BASE_URL; "
                    : (rawUrl.contains("/anthropic") ? ("export DEEPSEEK_BASE_URL='" + safeUrl + "'; ") : "unset DEEPSEEK_BASE_URL; ");
                String cmd = "set -e; " + UbuntuSandboxManager.getEnsureNode24Script() + "; " +
                    dshBaseEnv +
                    "export DSH_HOME=/root/.dsh HOST=127.0.0.1 PORT=" + DSH_PORT + " BROWSER=none CI=1 " +
                    "DEEPSEEK_API_KEY='" + safeKey + "' OPENAI_API_KEY='" + safeKey + "' " +
                    "OPENAI_BASE_URL='" + safeUrl + "' " +
                    "npm_config_registry=https://registry.npmmirror.com && " +
                    "mkdir -p /root/.dsh && " +
                    "(pkill -f 'dsh web' 2>/dev/null || true) && " +
                    "echo \"[Duko] 启动 dsh $(dsh --version 2>/dev/null || true) on Node $(node -v)...\" && " +
                    "dsh web --host 127.0.0.1 --port " + DSH_PORT;
                Process p = ubuntu.startBackgroundCommand(cmd);
                dshProc = p;
                startPortPolling();

                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String clean = line.replaceAll("\\u001B\\[[;\\d]*[ -/]*[@-~]", "");
                        appendLog(clean);
                        Matcher m = LOCAL_URL_PATTERN.matcher(clean);
                        if (m.find()) {
                            String found = m.group(0).replaceAll("[.,;]+$", "");
                            boolean hasToken = found.contains("token=") || found.contains("#") || found.contains("?");
                            detectedUrl = found;
                            if (!serverReady || hasToken) {
                                openHarnessUrl(found, hasToken);
                            }
                        }
                    }
                }
                int code = p.waitFor();
                polling = false;
                serverReady = false;
                appendLog("[Duko] dsh web 已退出 (exit " + code + ")");
                setStatus("○ 已退出", UiKit.SURFACE_SOFT, UiKit.TEXT_MUTED);
            } catch (Exception e) {
                polling = false;
                appendLog("[Error] 启动失败: " + e.getMessage());
                setStatus("✗ 异常", UiKit.ACCENT_SOFT, UiKit.ACCENT);
            }
        }).start();
    }

    private void openHarnessUrl(String url, boolean forceReload) {
        if (serverReady && !forceReload) return;
        serverReady = true;
        polling = false;
        setStatus("● 运行中 :" + DSH_PORT, UiKit.GOOD_SOFT, UiKit.GOOD);
        appendLog("[OK] DeepSeek Harness Web UI 已就绪：" + url);
        handler.post(() -> {
            showLogs = false;
            updateBodyVisibility();
            webView.loadUrl(url);
        });
    }

    private void startPortPolling() {
        polling = true;
        new Thread(() -> {
            for (int i = 0; i < 240 && polling; i++) {
                try {
                    // 优先等待 stdout 打印出带 token 的鉴权 URL，避免对裸地址 401 误判为就绪
                    if (detectedUrl != null) {
                        openHarnessUrl(detectedUrl, true);
                        return;
                    }
                    HttpURLConnection c = (HttpURLConnection) new URL(DSH_URL).openConnection();
                    c.setConnectTimeout(500);
                    c.setReadTimeout(500);
                    int code = c.getResponseCode();
                    c.disconnect();
                    if (code >= 200 && code < 400) {
                        if (!serverReady) {
                            openHarnessUrl(detectedUrl != null ? detectedUrl : DSH_URL, false);
                        }
                        return;
                    }
                } catch (Exception ignored) {}
                try { Thread.sleep(600); } catch (InterruptedException ignored) { return; }
            }
        }).start();
    }
}
