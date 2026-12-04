package com.duko.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「站点」选项卡：
 * - 自动扫描督可在手机沙箱 (/root) 与共享目录 (/storage/emulated/0/DukoShare/站点) 生成的所有交互式 HTML 网站
 * - 支持手动收藏本地开发服务或外部网址（如 http://127.0.0.1:8000）
 * - 内置全屏交互式 WebView 容器（支持 JS / localStorage / 平滑滑入滑出与预测性返回）
 */
public class SitesTabView extends FrameLayout {
    public interface OnQuickPromptListener {
        void onSendPrompt(String prompt);
    }

    private static final class SiteEntry {
        final String title;
        final String subtitle;
        final String url;
        final File localFile; // null if remote URL
        final long modifiedAt;
        final boolean isCustomUrl;

        SiteEntry(String title, String subtitle, String url, File localFile, long modifiedAt, boolean isCustomUrl) {
            this.title = title;
            this.subtitle = subtitle;
            this.url = url;
            this.localFile = localFile;
            this.modifiedAt = modifiedAt;
            this.isCustomUrl = isCustomUrl;
        }
    }

    private static final Pattern HTML_TITLE = Pattern.compile("<title[^>]*>([\\s\\S]*?)</title>", Pattern.CASE_INSENSITIVE);

    private final Activity activity;
    private final OnQuickPromptListener onQuickPrompt;
    private final SharedPreferences prefs;
    private final LinearLayout listBox;
    private final TextView countChip;
    private LinearLayout webOverlay = null;
    private WebView activeWebView = null;

    public SitesTabView(Activity activity, OnQuickPromptListener onQuickPrompt) {
        super(activity);
        this.activity = activity;
        this.onQuickPrompt = onQuickPrompt;
        this.prefs = activity.getSharedPreferences("duko_sites", Context.MODE_PRIVATE);
        setBackgroundColor(UiKit.BG);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 28));

        // 顶部标题栏
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiKit.dp(activity, 6);

        TextView title = new TextView(activity);
        title.setText("站点");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        countChip = UiKit.chip(activity, "0 个站点", UiKit.SURFACE, UiKit.TEXT_SUB);
        countChip.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ccLp.rightMargin = UiKit.dp(activity, 6);
        header.addView(countChip, ccLp);

        TextView addUrlBtn = UiKit.chip(activity, "+ 网址", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        addUrlBtn.setTypeface(Typeface.DEFAULT_BOLD);
        addUrlBtn.setOnClickListener(v -> showAddUrlSheet());
        LinearLayout.LayoutParams auLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        auLp.rightMargin = UiKit.dp(activity, 6);
        header.addView(addUrlBtn, auLp);

        TextView refreshBtn = UiKit.chip(activity, "刷新", UiKit.SURFACE, UiKit.TEXT_SUB);
        refreshBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
        refreshBtn.setOnClickListener(v -> {
            refresh();
            Toast.makeText(activity, "已重新扫描站点目录", Toast.LENGTH_SHORT).show();
        });
        header.addView(refreshBtn);
        root.addView(header, hLp);

        TextView sub = new TextView(activity);
        sub.setText("督可为你生成的互动网页（背单词、高数复习、刷题工具等）会自动收录在此，单击即开。");
        sub.setTextSize(12.5f);
        sub.setLineSpacing(UiKit.dp(activity, 2), 1f);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setPadding(0, 0, 0, UiKit.dp(activity, 12));
        root.addView(sub);

        // 快捷生成模板条（一键让督可生成网站）
        HorizontalScrollView quickScroll = new HorizontalScrollView(activity);
        quickScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout quickRow = new LinearLayout(activity);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] templates = {
            {"+ 四级背单词站", "请帮我制作一个精美的「四级高频背单词」交互式单文件 HTML 网站（带卡片翻转、认识/不认识筛选、本地进度保存），保存到 /storage/emulated/0/DukoShare/站点/cet4_words.html"},
            {"+ 高数公式刷题站", "请帮我制作一个「高等数学核心公式与自测刷题」交互式单文件 HTML 网站（带微积分/线代分类、解析展开与错题标记），保存到 /storage/emulated/0/DukoShare/站点/gaoshu_review.html"},
            {"+ 错题本工作台", "请帮我制作一个「个人错题本与艾宾浩斯复习提醒」单文件 HTML 网站，保存到 /storage/emulated/0/DukoShare/站点/wrongbook.html"}
        };
        for (String[] tpl : templates) {
            TextView chip = UiKit.chip(activity, tpl[0], UiKit.SURFACE, UiKit.ACCENT);
            chip.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 12), UiKit.dp(activity, 8));
            chip.setOnClickListener(v -> {
                if (onQuickPrompt != null) onQuickPrompt.onSendPrompt(tpl[1]);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = UiKit.dp(activity, 8);
            quickRow.addView(chip, lp);
        }
        quickScroll.addView(quickRow);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        qLp.bottomMargin = UiKit.dp(activity, 14);
        root.addView(quickScroll, qLp);

        listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        scroll.addView(root);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        refresh();
    }

    public boolean isViewerOpen() {
        return webOverlay != null;
    }

    public boolean handleBack() {
        if (webOverlay != null) {
            if (activeWebView != null && activeWebView.canGoBack()) {
                activeWebView.goBack();
                return true;
            }
            closeViewer();
            return true;
        }
        return false;
    }

    public void refresh() {
        listBox.removeAllViews();
        List<SiteEntry> sites = collectSites();
        countChip.setText(sites.size() + " 个站点");

        if (sites.isEmpty()) {
            LinearLayout empty = new LinearLayout(activity);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 26), UiKit.dp(activity, 20), UiKit.dp(activity, 26));

            TextView badge = UiKit.chip(activity, "HTML · 交互式微应用", UiKit.ACCENT_SOFT, UiKit.ACCENT);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            empty.addView(badge);

            TextView tip = new TextView(activity);
            tip.setText("还没有发现生成的网站\n点上方快捷模板，或在聊天里对督可说：\n「帮我做一个背单词/复习高数的网站」");
            tip.setGravity(Gravity.CENTER);
            tip.setTextSize(13.5f);
            tip.setLineSpacing(UiKit.dp(activity, 4), 1f);
            tip.setTextColor(UiKit.TEXT_SUB);
            tip.setPadding(0, UiKit.dp(activity, 12), 0, 0);
            empty.addView(tip);
            listBox.addView(empty);
            return;
        }

        for (SiteEntry site : sites) {
            listBox.addView(buildSiteCard(site));
        }
    }

    private View buildSiteCard(SiteEntry site) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE, 16, UiKit.BORDER, false));
        card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 10);
        card.setLayoutParams(lp);
        UiKit.attachPressAnim(card, 0.975f);

        TextView icon = new TextView(activity);
        icon.setText(site.isCustomUrl ? "URL" : "WEB");
        icon.setGravity(Gravity.CENTER);
        icon.setTextSize(11);
        icon.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        icon.setTextColor(site.isCustomUrl ? UiKit.GOOD : UiKit.ACCENT);
        icon.setBackground(UiKit.roundBg(activity, site.isCustomUrl ? UiKit.GOOD_SOFT : UiKit.ACCENT_SOFT, 12, 0));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 44), UiKit.dp(activity, 44));
        iLp.rightMargin = UiKit.dp(activity, 12);
        card.addView(icon, iLp);

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);

        TextView tTv = new TextView(activity);
        tTv.setText(site.title);
        tTv.setTextSize(15);
        tTv.setTypeface(Typeface.DEFAULT_BOLD);
        tTv.setTextColor(UiKit.TEXT);
        tTv.setSingleLine(true);
        tTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(tTv);

        TextView sTv = new TextView(activity);
        sTv.setText(site.subtitle);
        sTv.setTextSize(11.5f);
        sTv.setTextColor(UiKit.TEXT_MUTED);
        sTv.setSingleLine(true);
        sTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        sTv.setPadding(0, UiKit.dp(activity, 3), 0, 0);
        info.addView(sTv);

        card.addView(info, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView delBtn = new TextView(activity);
        delBtn.setText("删");
        delBtn.setTextSize(12);
        delBtn.setTextColor(UiKit.TEXT_MUTED);
        delBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 8), UiKit.dp(activity, 8), UiKit.dp(activity, 8));
        delBtn.setOnClickListener(v -> {
            if (site.isCustomUrl) {
                removeCustomUrl(site.url);
            } else if (site.localFile != null && site.localFile.exists()) {
                site.localFile.delete();
            }
            refresh();
        });
        card.addView(delBtn);

        TextView openBtn = new TextView(activity);
        openBtn.setText("打开");
        openBtn.setTextSize(12.5f);
        openBtn.setTypeface(Typeface.DEFAULT_BOLD);
        openBtn.setTextColor(Color.WHITE);
        openBtn.setBackground(UiKit.interactiveBg(activity, UiKit.ACCENT, 10, 0, true));
        openBtn.setPadding(UiKit.dp(activity, 13), UiKit.dp(activity, 7), UiKit.dp(activity, 13), UiKit.dp(activity, 7));
        UiKit.attachPressAnim(openBtn, 0.93f);
        openBtn.setOnClickListener(v -> openSiteViewer(site));
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        oLp.leftMargin = UiKit.dp(activity, 4);
        card.addView(openBtn, oLp);

        card.setOnClickListener(v -> openSiteViewer(site));
        return card;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openSiteViewer(SiteEntry site) {
        closeViewerImmediate();
        LinearLayout overlay = new LinearLayout(activity);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setBackgroundColor(UiKit.BG);
        overlay.setClickable(true);

        // 顶部站点控制栏
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(UiKit.SURFACE);
        topBar.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));

        TextView backBtn = new TextView(activity);
        backBtn.setText("← 返回");
        backBtn.setTextSize(14);
        backBtn.setTypeface(Typeface.DEFAULT_BOLD);
        backBtn.setTextColor(UiKit.ACCENT);
        backBtn.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 12), UiKit.dp(activity, 4));
        backBtn.setOnClickListener(v -> closeViewer());
        topBar.addView(backBtn);

        TextView titleTv = new TextView(activity);
        titleTv.setText(site.title);
        titleTv.setTextSize(15);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(UiKit.TEXT);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(titleTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView reloadBtn = UiKit.chip(activity, "刷新", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.rightMargin = UiKit.dp(activity, 6);
        topBar.addView(reloadBtn, rLp);

        TextView extBtn = UiKit.chip(activity, "浏览器", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        extBtn.setOnClickListener(v -> {
            if (site.localFile != null) {
                File rootHome = new File(activity.getFilesDir(), "ubuntu-rootfs/root");
                DukoFileProvider.openWithThirdPartyApp(activity, rootHome, site.localFile);
            } else {
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(site.url)));
                } catch (Exception e) {
                    Toast.makeText(activity, "无法调起浏览器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });
        topBar.addView(extBtn);
        overlay.addView(topBar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        View div = new View(activity);
        div.setBackgroundColor(UiKit.BORDER);
        overlay.addView(div, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 1));

        WebView wv = new WebView(activity);
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        wv.setWebViewClient(new WebViewClient());
        wv.setWebChromeClient(new WebChromeClient());
        reloadBtn.setOnClickListener(v -> wv.reload());
        wv.loadUrl(site.url);

        overlay.addView(wv, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        webOverlay = overlay;
        activeWebView = wv;

        // 平滑滑入过渡动画
        overlay.setTranslationX(UiKit.dp(activity, 120));
        overlay.setAlpha(0f);
        overlay.animate()
            .translationX(0)
            .alpha(1f)
            .setDuration(220)
            .setInterpolator(new DecelerateInterpolator())
            .start();
    }

    private void closeViewer() {
        if (webOverlay == null) return;
        LinearLayout closing = webOverlay;
        WebView closingWv = activeWebView;
        webOverlay = null;
        activeWebView = null;
        closing.animate()
            .translationX(UiKit.dp(activity, 120))
            .alpha(0f)
            .setDuration(180)
            .setInterpolator(new DecelerateInterpolator())
            .withEndAction(() -> {
                if (closingWv != null) {
                    try { closingWv.destroy(); } catch (Exception ignored) {}
                }
                removeView(closing);
            })
            .start();
    }

    private void closeViewerImmediate() {
        if (activeWebView != null) {
            try { activeWebView.destroy(); } catch (Exception ignored) {}
            activeWebView = null;
        }
        if (webOverlay != null) {
            removeView(webOverlay);
            webOverlay = null;
        }
    }

    private List<SiteEntry> collectSites() {
        Map<String, SiteEntry> unique = new LinkedHashMap<>();

        // 1. 扫描手机共享目录 /storage/emulated/0/DukoShare（优先 /站点 子目录）
        File shareDir = new File(UbuntuSandboxManager.SHARE_DIR_PATH);
        if (shareDir.exists()) {
            scanHtmlFiles(shareDir, "/storage/emulated/0/DukoShare", 0, unique);
        }
        // 2. 扫描沙箱 /root 目录
        File rootHome = new File(activity.getFilesDir(), "ubuntu-rootfs/root");
        if (rootHome.exists()) {
            scanHtmlFiles(rootHome, "/root", 0, unique);
        }

        List<SiteEntry> list = new ArrayList<>(unique.values());
        Collections.sort(list, (a, b) -> Long.compare(b.modifiedAt, a.modifiedAt));

        // 3. 加入用户手动收藏的网址
        JSONArray custom = getCustomUrls();
        for (int i = 0; i < custom.length(); i++) {
            JSONObject o = custom.optJSONObject(i);
            if (o == null) continue;
            list.add(new SiteEntry(
                o.optString("title", "自定义站点"),
                o.optString("url"),
                o.optString("url"),
                null,
                o.optLong("created_at", 0),
                true
            ));
        }
        return list;
    }

    private void scanHtmlFiles(File dir, String displayPrefix, int depth, Map<String, SiteEntry> out) {
        if (dir == null || !dir.exists() || depth > 4 || out.size() > 80) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            String name = c.getName();
            if (name.startsWith(".") || "node_modules".equals(name) || "__pycache__".equals(name)) continue;
            if (c.isDirectory()) {
                if ("DukoShare".equals(name) && "/root".equals(displayPrefix)) continue;
                scanHtmlFiles(c, displayPrefix + "/" + name, depth + 1, out);
            } else if (c.isFile()) {
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                    try {
                        String key = c.getCanonicalPath();
                        if (!out.containsKey(key)) {
                            String title = readHtmlTitle(c, name);
                            String sub = displayPrefix + "/" + name + " · " + DukoFileProvider.formatFileSize(c.length());
                            out.put(key, new SiteEntry(title, sub, Uri.fromFile(c).toString(), c, c.lastModified(), false));
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
    }

    private String readHtmlTitle(File f, String fallback) {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(4096, f.length())];
            int n = fis.read(buf);
            if (n > 0) {
                String head = new String(buf, 0, n, StandardCharsets.UTF_8);
                Matcher m = HTML_TITLE.matcher(head);
                if (m.find()) {
                    String t = m.group(1).replaceAll("\\s+", " ").trim();
                    if (!t.isEmpty()) return t;
                }
            }
        } catch (Exception ignored) {}
        return fallback.replaceFirst("(?i)\\.html?$", "");
    }

    private JSONArray getCustomUrls() {
        try { return new JSONArray(prefs.getString("custom_sites", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    private void addCustomUrl(String title, String url) {
        try {
            JSONArray cur = getCustomUrls();
            cur.put(new JSONObject().put("title", title).put("url", url).put("created_at", System.currentTimeMillis()));
            prefs.edit().putString("custom_sites", cur.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void removeCustomUrl(String url) {
        JSONArray cur = getCustomUrls();
        JSONArray next = new JSONArray();
        for (int i = 0; i < cur.length(); i++) {
            JSONObject o = cur.optJSONObject(i);
            if (o != null && !url.equals(o.optString("url"))) next.put(o);
        }
        prefs.edit().putString("custom_sites", next.toString()).apply();
    }

    private void showAddUrlSheet() {
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(UiKit.SCRIM);
        overlay.setAlpha(0f);
        overlay.animate().alpha(1f).setDuration(160).start();
        overlay.setClickable(true);
        Runnable dismiss = () -> overlay.animate().alpha(0f).setDuration(140).withEndAction(() -> decor.removeView(overlay)).start();
        overlay.setOnClickListener(v -> dismiss.run());

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 20, UiKit.BORDER));
        sheet.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 18));
        sheet.setClickable(true);

        TextView head = new TextView(activity);
        head.setText("添加本地服务或网页站点");
        head.setTextSize(16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(UiKit.TEXT);
        head.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        sheet.addView(head);

        EditText titleEt = UiKit.input(activity, "站点名称（如：背单词本地服务）");
        EditText urlEt = UiKit.input(activity, "http://127.0.0.1:8000 或 https://...");
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        iLp.bottomMargin = UiKit.dp(activity, 10);
        sheet.addView(titleEt, iLp);
        sheet.addView(urlEt, iLp);

        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = UiKit.secondaryButton(activity, "取消");
        cancel.setOnClickListener(v -> dismiss.run());
        Button save = UiKit.primaryButton(activity, "添加");
        save.setOnClickListener(v -> {
            String u = urlEt.getText().toString().trim();
            if (u.isEmpty()) return;
            if (!u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("file://")) u = "http://" + u;
            String t = titleEt.getText().toString().trim();
            addCustomUrl(t.isEmpty() ? u : t, u);
            dismiss.run();
            refresh();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f);
        cLp.rightMargin = UiKit.dp(activity, 8);
        btns.addView(cancel, cLp);
        btns.addView(save, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f));
        sheet.addView(btns);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.gravity = Gravity.CENTER;
        sLp.setMargins(UiKit.dp(activity, 24), 0, UiKit.dp(activity, 24), 0);
        overlay.addView(sheet, sLp);
        decor.addView(overlay, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }
}
