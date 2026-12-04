package com.duko.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 模块化设置中心：
 * 主菜单 -> 账号管理 / 模型配置 / 本地沙箱(仅Direct版) / 执行环境与权限
 */
public class SettingsTabView extends FrameLayout {
    public static final String PAGE_HOME = "home";
    public static final String PAGE_ACCOUNT = "account";
    public static final String PAGE_MODEL = "model";
    public static final String PAGE_SANDBOX = "sandbox";
    public static final String PAGE_AGENT = "agent";
    public static final String PAGE_MEMORY = "memory";
    public static final String PAGE_PRIVACY = "privacy";
    public static final String PAGE_ENV = "env";
    public static final String PAGE_DEV = "dev";

    private final Activity activity;
    private final DukoApi api;
    private final LocalStore store;
    private final UbuntuSandboxManager ubuntu;
    private final SkillManager skillManager;
    private final Runnable onConfigSaved;
    private String currentPage = PAGE_HOME;
    private int agentSubTab = 0; // 0=核心, 1=Skills, 2=已装插件, 3=插件市场
    private volatile boolean sandboxBusy = false;
    private boolean pendingForceRepairAfterNotifPerm = false;
    private final Runnable adbStateListener = () -> post(this::refreshIfAgentPage);

    public SettingsTabView(Activity activity, DukoApi api, LocalStore store, UbuntuSandboxManager ubuntu, Runnable onConfigSaved) {
        super(activity);
        this.activity = activity;
        this.api = api;
        this.store = store;
        this.ubuntu = ubuntu;
        this.skillManager = new SkillManager(activity);
        this.onConfigSaved = onConfigSaved;
        setBackgroundColor(UiKit.BG);
        renderPage(PAGE_HOME, false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        com.duko.app.phone.DukoAdbManager.addStateListener(adbStateListener);
    }

    @Override
    protected void onDetachedFromWindow() {
        com.duko.app.phone.DukoAdbManager.removeStateListener(adbStateListener);
        super.onDetachedFromWindow();
    }

    public String getCurrentPage() {
        return currentPage;
    }

    public void openSubPage(String page) {
        renderPage(page, true);
    }

    public void openSubPageImmediate(String page) {
        renderPage(page, false);
    }

    public void refreshIfSandboxPage() {
        if (PAGE_SANDBOX.equals(currentPage) && !sandboxBusy) {
            renderPage(PAGE_SANDBOX, false);
        }
    }

    public void refreshIfAgentPage() {
        if (PAGE_AGENT.equals(currentPage)) {
            renderPage(PAGE_AGENT, false);
        }
    }

    public void onNotificationsPermissionGranted() {
        boolean force = pendingForceRepairAfterNotifPerm;
        pendingForceRepairAfterNotifPerm = false;
        startAdbWirelessPairingFlow(force);
    }

    public void refreshHomeIfVisible() {
        if (PAGE_HOME.equals(currentPage)) {
            renderPage(PAGE_HOME, false);
        } else if (PAGE_MEMORY.equals(currentPage)) {
            renderPage(PAGE_MEMORY, false);
        } else if (PAGE_PRIVACY.equals(currentPage)) {
            renderPage(PAGE_PRIVACY, false);
        }
    }

    public boolean handleBack() {
        if (!PAGE_HOME.equals(currentPage)) {
            renderPage(PAGE_HOME, true);
            return true;
        }
        return false;
    }

    private void renderPage(String page) {
        renderPage(page, !page.equals(currentPage));
    }

    private void renderPage(String page, boolean animate) {
        DukoLogger.log("SETTINGS", "Navigate -> " + page);
        if (!PAGE_SANDBOX.equals(page)) {
            UbuntuSandboxManager.setTaskListener(null);
        }
        boolean goingBack = PAGE_HOME.equals(page) && !PAGE_HOME.equals(currentPage);
        currentPage = page;
        removeAllViews();

        View pageRoot;
        if (PAGE_MEMORY.equals(page)) {
            LinearLayout wrap = new LinearLayout(activity);
            wrap.setOrientation(LinearLayout.VERTICAL);
            LinearLayout headWrap = new LinearLayout(activity);
            headWrap.setOrientation(LinearLayout.VERTICAL);
            headWrap.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18), 0);
            addHeader(headWrap, "记忆管理", true);
            wrap.addView(headWrap, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            MemoryTabView memView = new MemoryTabView(activity, store);
            memView.setPadding(UiKit.dp(activity, 18), 0, UiKit.dp(activity, 18), UiKit.dp(activity, 12));
            wrap.addView(memView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
            pageRoot = wrap;
        } else if (PAGE_PRIVACY.equals(page)) {
            pageRoot = new PrivacyMaskPageView(activity, () -> renderPage(PAGE_HOME));
        } else {
            ScrollView sv = new ScrollView(activity);
            sv.setFillViewport(true);
            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 28));
            sv.addView(root);

            if (PAGE_HOME.equals(page)) buildHome(root);
            else if (PAGE_ACCOUNT.equals(page)) buildAccountPage(root);
            else if (PAGE_MODEL.equals(page)) buildModelPage(root);
            else if (PAGE_SANDBOX.equals(page)) buildSandboxPage(root);
            else if (PAGE_AGENT.equals(page)) buildAgentPage(root);
            else if (PAGE_ENV.equals(page)) buildEnvPage(root);
            else if (PAGE_DEV.equals(page)) buildDevPage(root);
            if (animate) {
                UiKit.animateChildrenStaggered(root);
            }
            pageRoot = sv;
        }

        addView(pageRoot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (animate) {
            pageRoot.setAlpha(0f);
            pageRoot.setTranslationX(UiKit.dp(activity, goingBack ? -32 : 42));
            pageRoot.animate()
                .alpha(1f)
                .translationX(0)
                .setDuration(200)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        }
    }

    private void addHeader(LinearLayout root, String title, boolean showBack) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, 0, UiKit.dp(activity, 18));

        if (showBack) {
            TextView back = new TextView(activity);
            back.setText("← 返回");
            back.setTextSize(14);
            back.setTextColor(UiKit.ACCENT);
            back.setPadding(0, UiKit.dp(activity, 4), UiKit.dp(activity, 14), UiKit.dp(activity, 4));
            UiKit.attachPressAnim(back, 0.92f);
            back.setOnClickListener(v -> renderPage(PAGE_HOME));
            row.addView(back);
        }

        TextView tv = new TextView(activity);
        tv.setText(title);
        tv.setTextSize(showBack ? 18 : 22);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(UiKit.TEXT);
        row.addView(tv);
        root.addView(row);
    }

    private void buildHome(LinearLayout root) {
        addHeader(root, "设置", false);
        boolean geekMode = api.isGeekMode();

        root.addView(buildThemeCard());

        if (geekMode) {
            root.addView(sectionTitle("基础设置"));
        }

        root.addView(menuCard(
            "账号管理",
            api.getEmail() + " · 仅云端账号鉴权，其余全本地运行",
            () -> renderPage(PAGE_ACCOUNT)
        ));

        JSONArray saved = api.getSavedModels();
        String keyState = saved.length() == 0 ? "未配置模型" : (api.getAiModel() + " · 共 " + saved.length() + " 个本地模型");
        root.addView(menuCard(
            "模型配置",
            keyState + " · 手机直连拉取与管理 API Key",
            () -> renderPage(PAGE_MODEL)
        ));

        root.addView(menuCard(
            "隐私脱敏",
            PrivacyMasker.get(activity).buildSummary(),
            () -> renderPage(PAGE_PRIVACY)
        ));

        if (geekMode) {
            root.addView(sectionTitle("极客与智能体"));

            int memCount = store.listMemories().length();
            int pluginCount = api.getInstalledPlugins().length();
            int skillCount = skillManager.listSkills().size();
            root.addView(menuCard(
                "Agent 与记忆",
                "核心引擎 · " + memCount + " 条记忆 · " + skillCount + " Skills · " + pluginCount + " 插件",
                () -> renderPage(PAGE_AGENT)
            ));

            if (BuildConfig.ENABLE_UBUNTU_SANDBOX) {
                String sbState = ubuntu.isDeployed()
                    ? "Ubuntu 24.04 已就绪 · 开发环境并行管理 & 远程 SSH"
                    : "未初始化 · 一键部署本地沙箱 & 远程 SSH";
                root.addView(menuCard(
                    "本地沙箱与运行环境",
                    sbState,
                    () -> renderPage(PAGE_SANDBOX)
                ));
            } else {
                root.addView(menuCard(
                    "运行环境与远程主机",
                    "远程主机 SSH · " + api.getRemoteHost(),
                    () -> renderPage(PAGE_ENV)
                ));
            }

            root.addView(sectionTitle("系统与调试"));
        }

        boolean logOn = DukoLogger.get(activity).isEnabled();
        root.addView(menuCard(
            "开发者选项",
            (geekMode ? "极客模式" : "用户模式") + " · " + (logOn ? "日志已开启" : "日志未开启"),
            () -> renderPage(PAGE_DEV)
        ));

        LinearLayout verCard = new LinearLayout(activity);
        verCard.setOrientation(LinearLayout.VERTICAL);
        verCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
        verCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        vLp.topMargin = UiKit.dp(activity, 10);
        TextView vt = new TextView(activity);
        String edition = BuildConfig.ENABLE_UBUNTU_SANDBOX ? "官网极客版 (Local-First)" : "应用商店合规版 (Local-First)";
        vt.setText("督客 Duko v" + BuildConfig.VERSION_NAME + " · " + edition + "\n账号服务：" + BuildConfig.DUKO_SERVER_URL);
        vt.setTextSize(12);
        vt.setLineSpacing(UiKit.dp(activity, 3), 1f);
        vt.setTextColor(UiKit.TEXT_MUTED);
        verCard.addView(vt);
        root.addView(verCard, vLp);
    }

    private LinearLayout buildThemeCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = UiKit.dp(activity, 12);
        card.setLayoutParams(cLp);

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("外观主题");
        title.setTextSize(15.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        topRow.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView curBadge = new TextView(activity);
        curBadge.setText(UiKit.isDark() ? "当前：暗夜暖曜" : "当前：温润浅色");
        curBadge.setTextSize(11.5f);
        curBadge.setTextColor(UiKit.TEXT_MUTED);
        topRow.addView(curBadge);
        card.addView(topRow);

        LinearLayout segRow = new LinearLayout(activity);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        segRow.setPadding(UiKit.dp(activity, 3), UiKit.dp(activity, 3), UiKit.dp(activity, 3), UiKit.dp(activity, 3));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(activity, 10);

        String curMode = UiKit.getThemeMode(activity);
        String[][] opts = {
            {UiKit.THEME_SYSTEM, "跟随系统"},
            {UiKit.THEME_LIGHT, "浅色"},
            {UiKit.THEME_DARK, "暗色"}
        };
        for (String[] opt : opts) {
            boolean active = opt[0].equals(curMode);
            TextView btn = new TextView(activity);
            btn.setText(opt[1]);
            btn.setGravity(Gravity.CENTER);
            btn.setTextSize(12.5f);
            btn.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            btn.setTextColor(active ? Color.WHITE : UiKit.TEXT_SUB);
            btn.setBackground(active ? UiKit.interactiveBg(activity, UiKit.ACCENT, 9, 0, true) : null);
            btn.setPadding(0, UiKit.dp(activity, 8), 0, UiKit.dp(activity, 8));
            UiKit.attachPressAnim(btn, 0.93f);
            btn.setOnClickListener(v -> {
                if (opt[0].equals(UiKit.getThemeMode(activity))) return;
                UiKit.pulsePop(v, true);
                UiKit.setThemeMode(activity, opt[0]);
                if (activity instanceof MainActivity) {
                    ((MainActivity) activity).recreateSmoothForTheme();
                } else {
                    activity.recreate();
                }
            });
            segRow.addView(btn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        }
        card.addView(segRow, sLp);
        return card;
    }

    private LinearLayout menuCard(String title, String sub, Runnable onClick) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE, 16, UiKit.BORDER, false));
        card.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 12);
        card.setLayoutParams(lp);

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(UiKit.TEXT);
        left.addView(t);

        TextView s = new TextView(activity);
        s.setText(sub);
        s.setTextSize(12);
        s.setTextColor(UiKit.TEXT_SUB);
        s.setPadding(0, UiKit.dp(activity, 4), 0, 0);
        left.addView(s);
        card.addView(left, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(activity);
        arrow.setText("›");
        arrow.setTextSize(22);
        arrow.setTextColor(UiKit.TEXT_MUTED);
        card.addView(arrow);

        UiKit.attachPressAnim(card, 0.975f);
        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    private void buildAccountPage(LinearLayout root) {
        addHeader(root, "账号管理", true);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18));

        TextView info = new TextView(activity);
        info.setText(
            "绑定邮箱：" + api.getEmail() + "\n" +
            "用户昵称：" + api.getDisplayName() + "\n" +
            "数据架构：纯本地存储（聊天 / Todo / 记忆 / API Key 仅存本机）\n" +
            "账号鉴权服务器：" + BuildConfig.DUKO_SERVER_URL
        );
        info.setTextSize(14);
        info.setLineSpacing(UiKit.dp(activity, 6), 1f);
        info.setTextColor(UiKit.TEXT);
        card.addView(info);

        Button logoutBtn = UiKit.secondaryButton(activity, "退出登录并切换账号");
        logoutBtn.setTextColor(UiKit.ACCENT);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 44));
        lLp.topMargin = UiKit.dp(activity, 20);
        logoutBtn.setOnClickListener(v -> {
            api.logout();
            Intent intent = new Intent(activity, AuthActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            activity.startActivity(intent);
            activity.finish();
        });
        card.addView(logoutBtn, lLp);
        root.addView(card);
    }

    /**
     * 本地沙箱子页：一键部署沙箱、重置终端环境、安装 Python/Node.js/SSH/Java/Go/Rust（已安装显示「工具已安装」）
     */
    private void buildSandboxPage(LinearLayout root) {
        addHeader(root, "本地沙箱", true);

        boolean deployed = ubuntu.isDeployed();

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        TextView stateTv = new TextView(activity);
        stateTv.setText(deployed
            ? "● Ubuntu 24.04 ARM64 PRoot 沙箱已就绪"
            : "○ 沙箱未初始化，点击下方「一键部署沙箱」下载 29MB Ubuntu RootFS");
        stateTv.setTextSize(13.5f);
        stateTv.setTypeface(Typeface.DEFAULT_BOLD);
        stateTv.setTextColor(deployed ? UiKit.GOOD : UiKit.ACCENT);
        stateTv.setPadding(0, 0, 0, UiKit.dp(activity, 12));
        card.addView(stateTv);

        // 手机内部存储共享目录挂载卡片（支持用户自由开启/关闭，默认开启）
        boolean mountEnabled = ubuntu.isShareMountEnabled();
        boolean shareReady = mountEnabled && ubuntu.ensureShareDirs();
        LinearLayout shareBox = new LinearLayout(activity);
        shareBox.setOrientation(LinearLayout.VERTICAL);
        int shBg = !mountEnabled ? UiKit.SURFACE_SOFT : (shareReady ? UiKit.GOOD_SOFT : UiKit.ACCENT_SOFT);
        int shBd = !mountEnabled ? UiKit.BORDER : (shareReady ? UiKit.GOOD : UiKit.ACCENT);
        shareBox.setBackground(UiKit.roundBg(activity, shBg, 14, shBd));
        shareBox.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        LinearLayout.LayoutParams shBoxLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        shBoxLp.bottomMargin = UiKit.dp(activity, 12);

        LinearLayout shHead = new LinearLayout(activity);
        shHead.setOrientation(LinearLayout.HORIZONTAL);
        shHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView shTitle = new TextView(activity);
        shTitle.setText(!mountEnabled
            ? "○ 共享目录挂载已关闭"
            : (shareReady ? "✓ 共享目录已挂载：DukoShare" : "共享目录未授权：DukoShare"));
        shTitle.setTextSize(13);
        shTitle.setTypeface(Typeface.DEFAULT_BOLD);
        shTitle.setTextColor(!mountEnabled ? UiKit.TEXT_SUB : (shareReady ? UiKit.GOOD : UiKit.ACCENT));
        shHead.addView(shTitle, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView mountToggle = UiKit.chip(
            activity,
            mountEnabled ? "已开启" : "已关闭",
            mountEnabled ? UiKit.GOOD : UiKit.SURFACE,
            mountEnabled ? Color.WHITE : UiKit.TEXT_MUTED
        );
        mountToggle.setTypeface(Typeface.DEFAULT_BOLD);
        mountToggle.setOnClickListener(v -> {
            ubuntu.setShareMountEnabled(!mountEnabled);
            onConfigSaved.run();
            renderPage(PAGE_SANDBOX, false);
        });
        shHead.addView(mountToggle);
        shareBox.addView(shHead);

        TextView shSub = new TextView(activity);
        shSub.setText(!mountEnabled
            ? "已关闭挂载，沙箱内仅使用独立 /root 目录，不访问手机内部存储。点击右上角开关可随时重新开启。"
            : (shareReady
                ? "已挂载 /storage/emulated/0/DukoShare（文档 / 表格 / 图片 / 代码 / 站点 / skills 等），沙箱与手机双向互通。"
                : "授予「所有文件访问权限」后，Duko 将在内部存储创建 DukoShare/类别 并自动挂载进 Ubuntu 沙箱。"));
        shSub.setTextSize(11.5f);
        shSub.setTextColor(UiKit.TEXT_SUB);
        shSub.setPadding(0, UiKit.dp(activity, 4), 0, (mountEnabled && !shareReady) ? UiKit.dp(activity, 8) : 0);
        shareBox.addView(shSub);

        if (mountEnabled && !shareReady) {
            Button grantBtn = UiKit.primaryButton(activity, "一键授权并挂载 DukoShare");
            grantBtn.setOnClickListener(v -> {
                UbuntuSandboxManager.requestStoragePermission(activity);
                Toast.makeText(activity, "开启权限后返回即可自动创建并挂载 DukoShare", Toast.LENGTH_LONG).show();
            });
            shareBox.addView(grantBtn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 38)));
        }
        card.addView(shareBox, shBoxLp);

        // 实时部署/安装日志框（退出再返回自动恢复最近日志）
        ScrollView logScroll = new ScrollView(activity);
        logScroll.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
        logScroll.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        TextView logTv = new TextView(activity);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(11.5f);
        logTv.setTextColor(UiKit.TERM_TEXT);
        String recentLogs = UbuntuSandboxManager.getRecentTaskLogs();
        logTv.setText(!recentLogs.isEmpty()
            ? recentLogs
            : (deployed ? "[Ready] Ubuntu 24.04 沙箱已部署，支持下方多环境并行安装与一键卸载。" : "[Info] 等待初始化沙箱..."));
        logScroll.addView(logTv);

        StringBuilder logBuf = new StringBuilder(recentLogs);
        UbuntuSandboxManager.LineLogger logger = line -> activity.runOnUiThread(() -> {
            logBuf.append(line).append("\n");
            if (logBuf.length() > 16000) logBuf.delete(0, logBuf.length() - 12000);
            logTv.setText(logBuf.toString());
            logScroll.post(() -> {
                View c = logScroll.getChildAt(0);
                if (c != null) logScroll.scrollTo(0, Math.max(0, c.getBottom() - logScroll.getHeight()));
            });
        });

        // 顶部单按钮：一键部署沙箱（已移除重置终端环境按钮）
        Button deployBtn = deployed
            ? UiKit.secondaryButton(activity, "✓ 沙箱已部署（重装）")
            : UiKit.primaryButton(activity, "一键部署沙箱");
        if (deployed) deployBtn.setTextColor(UiKit.GOOD);

        deployBtn.setOnClickListener(v -> {
            if (sandboxBusy) return;
            sandboxBusy = true;
            logBuf.setLength(0);
            stateTv.setText("正在下载并部署 Ubuntu 24.04...");
            new Thread(() -> {
                try {
                    String url = UbuntuSandboxManager.DEFAULT_ROOTFS_URL;
                    try {
                        JSONObject rel = api.getRootfsManifest();
                        if (!rel.optString("download_url").isEmpty()) url = rel.optString("download_url");
                    } catch (Exception ignored) {}
                    ubuntu.deployUbuntu(url, logger);
                } catch (Exception e) {
                    logger.onLine("[Error] " + e.getMessage());
                } finally {
                    sandboxBusy = false;
                    activity.runOnUiThread(() -> {
                        onConfigSaved.run();
                        renderPage(PAGE_SANDBOX, false);
                    });
                }
            }).start();
        });
        card.addView(deployBtn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42)));

        // 开发环境列表：支持并行安装、实时百分比进度条、安装完毕切换卸载按钮
        TextView envHead = label("开发环境安装（支持多环境并行安装 · 实时进度）");
        envHead.setPadding(0, UiKit.dp(activity, 16), 0, UiKit.dp(activity, 8));
        card.addView(envHead);

        String aptOpt = "-o DPkg::Lock::Timeout=300";
        // {key, display, installCmd, uninstallCmd}
        String[][] tools = {
            {"python", "Python 3",
                "apt-get " + aptOpt + " update && apt-get " + aptOpt + " install -y python3 python3-pip && python3 --version",
                "apt-get " + aptOpt + " purge -y python3-pip python3 && apt-get " + aptOpt + " autoremove -y"},
            {"nodejs", "Node.js & npm",
                "set -e; " + UbuntuSandboxManager.getEnsureNode24Script() + "; node -v && npm -v",
                "rm -rf /usr/local/node /usr/local/bin/node /usr/local/bin/npm /usr/local/bin/npx && (apt-get " + aptOpt + " purge -y nodejs npm || true)"},
            {"ssh", "SSH 工具",
                "apt-get " + aptOpt + " update && apt-get " + aptOpt + " install -y openssh-client && ssh -V",
                "apt-get " + aptOpt + " purge -y openssh-client && apt-get " + aptOpt + " autoremove -y"},
            {"java", "Java (JDK 17)",
                "apt-get " + aptOpt + " update && apt-get " + aptOpt + " install -y openjdk-17-jdk-headless && java -version",
                "apt-get " + aptOpt + " purge -y openjdk-17-jdk-headless && apt-get " + aptOpt + " autoremove -y"},
            {"go", "Go 语言",
                "apt-get " + aptOpt + " update && apt-get " + aptOpt + " install -y golang-go && go version",
                "apt-get " + aptOpt + " purge -y golang-go && apt-get " + aptOpt + " autoremove -y"},
            {"rust", "Rust (Cargo)",
                "apt-get " + aptOpt + " update && apt-get " + aptOpt + " install -y cargo rustc && cargo --version",
                "apt-get " + aptOpt + " purge -y cargo rustc && apt-get " + aptOpt + " autoremove -y"},
            {"pi", "官方 Pi Agent CLI",
                "set -e; echo '[1/3] 检查 Node.js 版本...'; " +
                UbuntuSandboxManager.getEnsureNode24Script() + "; " +
                "echo '[2/3] Node='$(node -v)'，正在通过 npmmirror 安装 @mariozechner/pi-coding-agent...'; " +
                "export npm_config_registry=https://registry.npmmirror.com npm_config_cache=/tmp/npm-cache npm_config_prefix=/usr/local; " +
                "mkdir -p /tmp/npm-cache; " +
                "rm -rf /usr/local/lib/node_modules/@mariozechner /usr/local/node/lib/node_modules/@mariozechner /usr/local/bin/pi; " +
                "(npm install -g @mariozechner/pi-coding-agent --loglevel=info --no-audit --no-fund --no-progress || " +
                " (echo '[Warn] 重试前清理残留目录并切换 --omit=optional...' && rm -rf /usr/local/lib/node_modules/@mariozechner /usr/local/node/lib/node_modules/@mariozechner && npm install -g @mariozechner/pi-coding-agent --omit=optional --loglevel=info --no-audit --no-fund --no-progress)); " +
                "if [ -f /usr/local/node/bin/pi ]; then ln -sf /usr/local/node/bin/pi /usr/local/bin/pi; fi; " +
                "echo '[3/3] 验证安装结果:'; which pi && pi --version",
                "rm -rf /usr/local/lib/node_modules/@mariozechner /usr/local/node/lib/node_modules/@mariozechner /usr/local/bin/pi /usr/local/node/bin/pi && echo '[OK] 已卸载 Pi Agent CLI'"},
            {"dsh", "DeepSeek Harness (dsh)",
                "set -e; echo '[1/3] 检查 Node.js 版本 (需 >=24.9.0)...'; " +
                UbuntuSandboxManager.getEnsureNode24Script() + "; " +
                "echo '[2/3] Node='$(node -v)'，清理残留并通过 npmmirror 安装 @deepseek-ai/dsh@latest...'; " +
                "export npm_config_registry=https://registry.npmmirror.com npm_config_cache=/tmp/npm-cache npm_config_prefix=/usr/local; " +
                "mkdir -p /tmp/npm-cache; " +
                "rm -rf /usr/local/lib/node_modules/@deepseek-ai /usr/local/node/lib/node_modules/@deepseek-ai /usr/local/bin/dsh; " +
                "(npm install -g @deepseek-ai/dsh@latest --loglevel=info --no-audit --no-fund --no-progress || " +
                " (echo '[Warn] 重试前清理残留并切换 --omit=optional...' && rm -rf /usr/local/lib/node_modules/@deepseek-ai /usr/local/node/lib/node_modules/@deepseek-ai && npm install -g @deepseek-ai/dsh@latest --omit=optional --loglevel=info --no-audit --no-fund --no-progress)); " +
                "if [ -f /usr/local/node/bin/dsh ]; then ln -sf /usr/local/node/bin/dsh /usr/local/bin/dsh; fi; " +
                "echo '[3/3] 验证安装结果:'; which dsh && dsh --version",
                "rm -rf /usr/local/lib/node_modules/@deepseek-ai /usr/local/node/lib/node_modules/@deepseek-ai /usr/local/bin/dsh /usr/local/node/bin/dsh && echo '[OK] 已卸载 DeepSeek Harness'"}
        };

        Map<String, Runnable> slotUpdaters = new HashMap<>();
        int slotW = UiKit.dp(activity, 112);
        int slotH = UiKit.dp(activity, 34);

        for (String[] t : tools) {
            String key = t[0];
            String display = t[1];
            String installCmd = t[2];
            String uninstallCmd = t[3];

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 8);

            TextView nameTv = new TextView(activity);
            nameTv.setText(display);
            nameTv.setTextSize(14);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            nameTv.setTextColor(UiKit.TEXT);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            FrameLayout actionSlot = new FrameLayout(activity);
            Runnable updater = () -> {
                actionSlot.removeAllViews();
                UbuntuSandboxManager.ToolTaskState task = UbuntuSandboxManager.getActiveTask(key);
                if (task != null) {
                    // 实时百分比进度条
                    FrameLayout bar = new FrameLayout(activity);
                    bar.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, UiKit.ACCENT));
                    int pct = Math.max(2, Math.min(100, task.progress));
                    View fill = new View(activity);
                    fill.setBackground(UiKit.roundBg(activity, UiKit.ACCENT, 9, 0));
                    int fillW = Math.max(UiKit.dp(activity, 10), (slotW * pct) / 100);
                    bar.addView(fill, new FrameLayout.LayoutParams(fillW, LayoutParams.MATCH_PARENT, Gravity.START));

                    TextView pctTv = new TextView(activity);
                    pctTv.setText((task.uninstalling ? "卸载 " : "安装 ") + pct + "%");
                    pctTv.setTextSize(12);
                    pctTv.setTypeface(Typeface.DEFAULT_BOLD);
                    pctTv.setTextColor(pct >= 52 ? Color.WHITE : UiKit.ACCENT);
                    pctTv.setGravity(Gravity.CENTER);
                    bar.addView(pctTv, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                    actionSlot.addView(bar, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                } else if (ubuntu.isToolInstalled(key)) {
                    Button unBtn = UiKit.secondaryButton(activity, "卸载");
                    unBtn.setTextColor(UiKit.ACCENT);
                    unBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 10, UiKit.ACCENT));
                    unBtn.setOnClickListener(v -> {
                        if (!ubuntu.isDeployed()) return;
                        ubuntu.startToolTask(key, display, true, uninstallCmd);
                    });
                    actionSlot.addView(unBtn, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                } else {
                    Button inBtn = UiKit.primaryButton(activity, "安装");
                    inBtn.setOnClickListener(v -> {
                        if (!ubuntu.isDeployed()) {
                            Toast.makeText(activity, "请先点击「一键部署沙箱」初始化 Ubuntu", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        ubuntu.startToolTask(key, display, false, installCmd);
                    });
                    actionSlot.addView(inBtn, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                }
            };
            updater.run();
            slotUpdaters.put(key, updater);

            row.addView(actionSlot, new LinearLayout.LayoutParams(slotW, slotH));
            card.addView(row, rLp);
        }

        // 绑定实时进度监听（退出再返回时自动接管仍在后台运行的安装/卸载任务）
        UbuntuSandboxManager.setTaskListener(new UbuntuSandboxManager.TaskListener() {
            @Override
            public void onTaskProgress(String key, UbuntuSandboxManager.ToolTaskState state) {
                Runnable r = slotUpdaters.get(key);
                if (r != null) activity.runOnUiThread(r);
            }

            @Override
            public void onTaskLog(String key, String line) {
                logger.onLine(line);
            }

            @Override
            public void onTaskFinished(String key, UbuntuSandboxManager.ToolTaskState state) {
                activity.runOnUiThread(() -> {
                    Runnable r = slotUpdaters.get(key);
                    if (r != null) r.run();
                    onConfigSaved.run();
                });
            }
        });

        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 180));
        logLp.topMargin = UiKit.dp(activity, 10);
        card.addView(logScroll, logLp);
        root.addView(card);

        // 合并「远程主机 SSH」配置卡片至本地沙箱与运行环境页
        LinearLayout sshCard = new LinearLayout(activity);
        sshCard.setOrientation(LinearLayout.VERTICAL);
        sshCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        sshCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        LinearLayout.LayoutParams sshLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sshLp.topMargin = UiKit.dp(activity, 14);

        TextView sshTitle = new TextView(activity);
        sshTitle.setText("远程主机（SSH）");
        sshTitle.setTextSize(14.5f);
        sshTitle.setTypeface(Typeface.DEFAULT_BOLD);
        sshTitle.setTextColor(UiKit.TEXT);
        sshTitle.setPadding(0, 0, 0, UiKit.dp(activity, 8));
        sshCard.addView(sshTitle);

        EditText hostEt = UiKit.input(activity, "root@your-server-ip");
        hostEt.setText(api.getRemoteHost());
        sshCard.addView(hostEt);

        Button saveHost = UiKit.secondaryButton(activity, "保存远程主机配置");
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 40));
        sLp.topMargin = UiKit.dp(activity, 10);
        saveHost.setOnClickListener(v -> {
            api.setRemoteHost(hostEt.getText().toString().trim());
            Toast.makeText(activity, "远程主机已更新", Toast.LENGTH_SHORT).show();
            onConfigSaved.run();
        });
        sshCard.addView(saveHost, sLp);
        root.addView(sshCard, sshLp);
    }

    private void buildModelPage(LinearLayout root) {
        addHeader(root, "模型配置", true);

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        form.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18));

        final String[] providerHolder = {api.getAiProvider()};
        EditText keyEt = UiKit.input(activity, "sk-xxxxxxxxxxxxxxxx");
        keyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyEt.setText(api.getAiApiKey());

        EditText urlEt = UiKit.input(activity, "Base URL");
        urlEt.setText(api.getAiBaseUrl());

        EditText modelEt = UiKit.input(activity, "模型名称，如 deepseek-chat");
        modelEt.setText(api.getAiModel());

        HorizontalScrollView hsv = new HorizontalScrollView(activity);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout presetsRow = new LinearLayout(activity);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] presets = {
            {"DeepSeek", "deepseek", "https://api.deepseek.com/v1", "deepseek-chat"},
            {"通义千问", "qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"},
            {"OpenAI", "openai", "https://api.openai.com/v1", "gpt-4o-mini"},
            {"豆包", "doubao", "https://ark.cn-beijing.volces.com/api/v3", "doubao-pro-32k"}
        };
        for (String[] p : presets) {
            TextView chip = UiKit.chip(activity, p[0], UiKit.SURFACE_SOFT, UiKit.TEXT);
            chip.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 14, UiKit.BORDER));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = UiKit.dp(activity, 8);
            chip.setOnClickListener(v -> {
                providerHolder[0] = p[1];
                urlEt.setText(p[2]);
                modelEt.setText(p[3]);
            });
            presetsRow.addView(chip, lp);
        }
        hsv.addView(presetsRow);
        form.addView(hsv);

        form.addView(label("API Key（仅保存在手机本地，直连模型厂商）"));
        form.addView(keyEt);
        form.addView(label("接口地址 (Base URL)"));
        form.addView(urlEt);
        form.addView(label("模型名称 (Model)"));
        form.addView(modelEt);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 44));
        sLp.topMargin = UiKit.dp(activity, 16);

        Button fetchBtn = UiKit.secondaryButton(activity, "从云端拉取模型");
        Button saveBtn = UiKit.primaryButton(activity, "保存当前模型");

        fetchBtn.setOnClickListener(v -> {
            String key = keyEt.getText().toString().trim();
            String url = urlEt.getText().toString().trim();
            if (key.isEmpty() || url.isEmpty()) {
                Toast.makeText(activity, "请先填写 API Key 和 Base URL", Toast.LENGTH_SHORT).show();
                return;
            }
            fetchBtn.setEnabled(false);
            fetchBtn.setText("直连拉取中...");
            new Thread(() -> {
                try {
                    List<String> remote = api.fetchRemoteModels(url, key);
                    activity.runOnUiThread(() -> {
                        fetchBtn.setEnabled(true);
                        fetchBtn.setText("从云端拉取模型");
                        if (remote.isEmpty()) {
                            Toast.makeText(activity, "未返回可用模型列表", Toast.LENGTH_LONG).show();
                            return;
                        }
                        String[] items = remote.toArray(new String[0]);
                        boolean[] checked = new boolean[items.length];
                        new AlertDialog.Builder(activity)
                            .setTitle("选择要拉取到本地的模型（共 " + items.length + " 个）")
                            .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                            .setNeutralButton("全部导入", (d, w) -> {
                                for (String id : items) api.upsertSavedModel(id, providerHolder[0], url, key);
                                api.saveLocalAiConfig(providerHolder[0], key, url, items[0]);
                                Toast.makeText(activity, "已导入全部 " + items.length + " 个模型到本地", Toast.LENGTH_SHORT).show();
                                onConfigSaved.run();
                                renderPage(PAGE_MODEL);
                            })
                            .setPositiveButton("导入所选", (d, w) -> {
                                int count = 0;
                                String firstPicked = null;
                                for (int i = 0; i < items.length; i++) {
                                    if (checked[i]) {
                                        api.upsertSavedModel(items[i], providerHolder[0], url, key);
                                        if (firstPicked == null) firstPicked = items[i];
                                        count++;
                                    }
                                }
                                if (count == 0) return;
                                api.saveLocalAiConfig(providerHolder[0], key, url, firstPicked);
                                Toast.makeText(activity, "已拉取 " + count + " 个模型到本地", Toast.LENGTH_SHORT).show();
                                onConfigSaved.run();
                                renderPage(PAGE_MODEL);
                            })
                            .setNegativeButton("取消", null)
                            .show();
                    });
                } catch (Exception e) {
                    activity.runOnUiThread(() -> {
                        fetchBtn.setEnabled(true);
                        fetchBtn.setText("从云端拉取模型");
                        Toast.makeText(activity, "拉取失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }).start();
        });

        saveBtn.setOnClickListener(v -> {
            String key = keyEt.getText().toString().trim();
            String url = urlEt.getText().toString().trim();
            String model = modelEt.getText().toString().trim();
            if (key.isEmpty() || model.isEmpty()) {
                Toast.makeText(activity, "请填写 API Key 和模型名称", Toast.LENGTH_SHORT).show();
                return;
            }
            api.saveLocalAiConfig(providerHolder[0], key, url, model);
            Toast.makeText(activity, "已保存模型 " + model + " 到本地", Toast.LENGTH_SHORT).show();
            onConfigSaved.run();
            renderPage(PAGE_MODEL);
        });

        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        fLp.rightMargin = UiKit.dp(activity, 8);
        actionRow.addView(fetchBtn, fLp);
        actionRow.addView(saveBtn, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        form.addView(actionRow, sLp);
        root.addView(form);

        JSONArray arr = api.getSavedModels();
        TextView listHead = label("已拉取到本地的模型（" + arr.length() + " 个）");
        listHead.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 18), 0, UiKit.dp(activity, 8));
        root.addView(listHead);

        if (arr.length() == 0) {
            TextView emptyTv = new TextView(activity);
            emptyTv.setText("暂无已配置模型。请先填入 API Key 与 Base URL，点击「从云端拉取模型」或手动保存。");
            emptyTv.setTextSize(13);
            emptyTv.setTextColor(UiKit.TEXT_MUTED);
            emptyTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
            emptyTv.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 14), UiKit.dp(activity, 14), UiKit.dp(activity, 14));
            root.addView(emptyTv);
        }

        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m == null) continue;
            String name = m.optString("name");
            double measured = api.getModelSpeed(name);
            String spdText = measured > 0 ? String.format(Locale.US, "%.1f tok/s", measured) : "待测速";
            boolean active = name.equals(api.getAiModel());

            LinearLayout itemCard = new LinearLayout(activity);
            itemCard.setOrientation(LinearLayout.VERTICAL);
            itemCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, active ? UiKit.ACCENT : UiKit.BORDER));
            itemCard.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 10);

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            TextView sp = UiKit.chip(activity, spdText, measured > 0 ? UiKit.GOOD_SOFT : UiKit.SURFACE_SOFT, measured > 0 ? UiKit.GOOD : UiKit.TEXT_MUTED);
            sp.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            row.addView(sp);

            TextView nt = new TextView(activity);
            nt.setText(name + (active ? "  (当前)" : ""));
            nt.setTextSize(13.5f);
            nt.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            nt.setTextColor(UiKit.TEXT);
            nt.setPadding(UiKit.dp(activity, 10), 0, UiKit.dp(activity, 6), 0);
            row.addView(nt, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            Button delBtn = UiKit.secondaryButton(activity, "删除");
            delBtn.setTextColor(UiKit.ACCENT);
            delBtn.setOnClickListener(v -> {
                api.deleteSavedModel(name);
                onConfigSaved.run();
                renderPage(PAGE_MODEL);
            });
            row.addView(delBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 32)));
            itemCard.addView(row);

            // 模型能力标签开关：视觉识图 / 工具调用 / 深度思考
            LinearLayout capRow = new LinearLayout(activity);
            capRow.setOrientation(LinearLayout.HORIZONTAL);
            capRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            capLp.topMargin = UiKit.dp(activity, 8);

            String[][] caps = {
                {"vision", "视觉识图"},
                {"tools", "工具调用"},
                {"reasoning", "深度思考"}
            };
            for (String[] cap : caps) {
                boolean enabled = api.isModelCapEnabled(name, cap[0]);
                TextView pill = UiKit.chip(
                    activity,
                    (enabled ? "✓ " : "○ ") + cap[1],
                    enabled ? UiKit.GOOD_SOFT : UiKit.SURFACE_SOFT,
                    enabled ? UiKit.GOOD : UiKit.TEXT_MUTED
                );
                pill.setOnClickListener(v -> {
                    api.setModelCapEnabled(name, cap[0], !enabled);
                    onConfigSaved.run();
                    renderPage(PAGE_MODEL);
                });
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                plp.rightMargin = UiKit.dp(activity, 6);
                capRow.addView(pill, plp);
            }
            itemCard.addView(capRow, capLp);

            itemCard.setOnClickListener(v -> {
                api.saveLocalAiConfig(m.optString("provider", "custom"), m.optString("api_key", ""), m.optString("base_url", ""), name);
                onConfigSaved.run();
                renderPage(PAGE_MODEL);
            });
            root.addView(itemCard, rLp);
        }
    }

    private void buildAgentPage(LinearLayout root) {
        addHeader(root, "Agent 与记忆", true);

        // 顶部四段切换栏：核心 / 记忆 / Skills / 插件与市场
        LinearLayout tabRow = new LinearLayout(activity);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tLp.bottomMargin = UiKit.dp(activity, 14);

        int memCount = store.listMemories().length();
        String[] tabNames = {
            "核心",
            "记忆 (" + memCount + ")",
            "Skills (" + skillManager.listSkills().size() + ")",
            "插件 (" + api.getInstalledPlugins().length() + ")"
        };
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            boolean active = (agentSubTab == i);
            TextView pill = new TextView(activity);
            pill.setText(tabNames[i]);
            pill.setGravity(Gravity.CENTER);
            pill.setTextSize(12f);
            pill.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            pill.setTextColor(active ? Color.WHITE : UiKit.TEXT_SUB);
            pill.setBackground(UiKit.roundBg(activity, active ? UiKit.ACCENT : UiKit.SURFACE, 12, active ? UiKit.ACCENT : UiKit.BORDER));
            pill.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 9), UiKit.dp(activity, 4), UiKit.dp(activity, 9));
            pill.setOnClickListener(v -> {
                agentSubTab = idx;
                renderPage(PAGE_AGENT, false);
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i < tabNames.length - 1) pLp.rightMargin = UiKit.dp(activity, 6);
            tabRow.addView(pill, pLp);
        }
        root.addView(tabRow, tLp);

        if (agentSubTab == 0) {
            buildAgentCoreTab(root);
        } else if (agentSubTab == 1) {
            MemoryTabView memView = new MemoryTabView(activity, store);
            root.addView(memView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 560)));
        } else if (agentSubTab == 2) {
            buildAgentSkillsTab(root);
        } else {
            buildAgentInstalledPluginsTab(root);
            View sep = new View(activity);
            sep.setBackgroundColor(UiKit.BORDER);
            LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 1);
            sepLp.topMargin = UiKit.dp(activity, 12);
            sepLp.bottomMargin = UiKit.dp(activity, 12);
            root.addView(sep, sepLp);
            buildAgentMarketplaceTab(root);
        }
    }

    private void buildAgentCoreTab(LinearLayout root) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        // 引擎模式切换：原生极速引擎 / 官方 Pi CLI / DeepSeek Harness
        TextView engTitle = new TextView(activity);
        engTitle.setText("Agent 执行引擎（多核心自由切换）");
        engTitle.setTextSize(14);
        engTitle.setTypeface(Typeface.DEFAULT_BOLD);
        engTitle.setTextColor(UiKit.TEXT);
        card.addView(engTitle);

        String curEngine = api.getAgentEngineMode();
        boolean piInstalled = ubuntu.isToolInstalled("pi");
        boolean dshInstalled = ubuntu.isToolInstalled("dsh");
        String[][] engines = {
            {"native", "原生极速引擎 (推荐)", "端侧直连 · 毫秒启动 · 支持标准 SKILL.md、多模态识图与自动压缩"},
            {"pi_cli", "官方原版 Pi CLI" + (piInstalled ? " ✓" : " (需安装)"), "沙箱内运行官方 @mariozechner/pi-coding-agent 完整生态"},
            {"dsh", "DeepSeek Harness (dsh)" + (dshInstalled ? " ✓" : " (需安装)"), "DeepSeek 官方 Cordis 插件化运行时 · 安装后底部新增 Harness 按钮"}
        };
        LinearLayout engWrap = new LinearLayout(activity);
        engWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ewLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ewLp.topMargin = UiKit.dp(activity, 8);
        ewLp.bottomMargin = UiKit.dp(activity, 14);
        for (String[] eng : engines) {
            boolean sel = eng[0].equals(curEngine);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(UiKit.roundBg(activity, sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, 12, sel ? UiKit.ACCENT : UiKit.BORDER));
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 8);
            TextView nt = new TextView(activity);
            nt.setText(eng[1] + (sel ? "  (当前)" : ""));
            nt.setTextSize(13.5f);
            nt.setTypeface(Typeface.DEFAULT_BOLD);
            nt.setTextColor(sel ? UiKit.ACCENT : UiKit.TEXT);
            row.addView(nt);
            TextView dt = new TextView(activity);
            dt.setText(eng[2]);
            dt.setTextSize(11.5f);
            dt.setTextColor(UiKit.TEXT_SUB);
            row.addView(dt);
            row.setOnClickListener(v -> {
                api.setAgentEngineMode(eng[0]);
                renderPage(PAGE_AGENT, false);
                if ("pi_cli".equals(eng[0]) && !piInstalled) {
                    Toast.makeText(activity, "请前往「设置 → 本地沙箱」安装官方 Pi Agent CLI", Toast.LENGTH_LONG).show();
                } else if ("dsh".equals(eng[0]) && !dshInstalled) {
                    Toast.makeText(activity, "请前往「设置 → 本地沙箱」安装 DeepSeek Harness (dsh)", Toast.LENGTH_LONG).show();
                }
            });
            engWrap.addView(row, rLp);
        }
        card.addView(engWrap, ewLp);

        TextView t1 = new TextView(activity);
        t1.setText("Duko Agent 单次最大连续工具步数");
        t1.setTextSize(14);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(UiKit.TEXT);
        card.addView(t1);

        LinearLayout stepsGrid = new LinearLayout(activity);
        stepsGrid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        srLp.topMargin = UiKit.dp(activity, 8);
        srLp.bottomMargin = UiKit.dp(activity, 14);
        int curMax = api.getAgentMaxTurns();
        int[][] rowsChoices = {{4, 8, 10}, {15, 20, 0}};
        for (int r = 0; r < rowsChoices.length; r++) {
            LinearLayout stepsRow = new LinearLayout(activity);
            stepsRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            if (r > 0) rowLp.topMargin = UiKit.dp(activity, 6);
            int[] rowVals = rowsChoices[r];
            for (int i = 0; i < rowVals.length; i++) {
                int val = rowVals[i];
                boolean sel = (val == curMax);
                TextView chip = new TextView(activity);
                chip.setText(val == 0 ? "无上限" : (val + "步"));
                chip.setGravity(Gravity.CENTER);
                chip.setTextSize(12.5f);
                chip.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                chip.setTextColor(sel ? UiKit.ACCENT : UiKit.TEXT_SUB);
                chip.setBackground(UiKit.roundBg(activity, sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, 10, sel ? UiKit.ACCENT : UiKit.BORDER));
                chip.setPadding(UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8));
                chip.setOnClickListener(v -> {
                    api.setAgentMaxTurns(val);
                    renderPage(PAGE_AGENT, false);
                });
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                if (i < rowVals.length - 1) cLp.rightMargin = UiKit.dp(activity, 6);
                stepsRow.addView(chip, cLp);
            }
            stepsGrid.addView(stepsRow, rowLp);
        }
        card.addView(stepsGrid, srLp);

        TextView t2 = new TextView(activity);
        t2.setText("内置工具能力开关");
        t2.setTextSize(14);
        t2.setTypeface(Typeface.DEFAULT_BOLD);
        t2.setTextColor(UiKit.TEXT);
        t2.setPadding(0, 0, 0, UiKit.dp(activity, 8));
        card.addView(t2);

        String[][] toolRows = {
            {"web_search", "联网搜索与网页读取 (web_search/web_fetch)", "允许 Agent 实时联网检索最新信息并提取网页正文"},
            {"bash", "本地沙箱命令 (bash)", "允许在手机 Ubuntu 24.04 沙箱中执行 Shell 命令"},
            {"fs", "文件读写编辑 (read/write/edit)", "允许在沙箱 /root 工作区读取、创建与修改文件"},
            {"todo", "待办清单写入 (todo_add)", "允许 Agent 直接向本地 Todo 写入计划与任务"},
            {"memory", "记忆沉淀写入 (memory_add)", "允许 Agent 自动记录简略记忆与永久记忆"}
        };
        for (String[] tr : toolRows) {
            boolean on = api.isAgentToolEnabled(tr[0]);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 8);

            LinearLayout info = new LinearLayout(activity);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = new TextView(activity);
            nameTv.setText(tr[1]);
            nameTv.setTextSize(13.5f);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            nameTv.setTextColor(UiKit.TEXT);
            info.addView(nameTv);
            TextView subTv = new TextView(activity);
            subTv.setText(tr[2]);
            subTv.setTextSize(11.5f);
            subTv.setTextColor(UiKit.TEXT_MUTED);
            info.addView(subTv);
            row.addView(info, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView toggle = UiKit.chip(activity, on ? "已开启" : "已关闭", on ? UiKit.GOOD_SOFT : UiKit.SURFACE, on ? UiKit.GOOD : UiKit.TEXT_MUTED);
            toggle.setTypeface(Typeface.DEFAULT_BOLD);
            toggle.setOnClickListener(v -> {
                api.setAgentToolEnabled(tr[0], !on);
                onConfigSaved.run();
                renderPage(PAGE_AGENT);
            });
            row.addView(toggle);
            card.addView(row, rLp);
        }

        card.addView(label("自定义 Agent 附加指令（追加注入 System Prompt）"));
        EditText promptEt = UiKit.input(activity, "例如：回答尽量简洁，优先使用 Python 脚本解决问题...");
        promptEt.setMinLines(3);
        promptEt.setGravity(Gravity.TOP | Gravity.START);
        promptEt.setText(api.getAgentCustomPrompt());
        card.addView(promptEt);

        Button saveBtn = UiKit.primaryButton(activity, "保存 Agent 核心配置");
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42));
        sLp.topMargin = UiKit.dp(activity, 12);
        saveBtn.setOnClickListener(v -> {
            api.setAgentCustomPrompt(promptEt.getText().toString().trim());
            Toast.makeText(activity, "Pi Agent 配置已保存", Toast.LENGTH_SHORT).show();
            onConfigSaved.run();
        });
        card.addView(saveBtn, sLp);
        root.addView(card);

        // 联网搜索引擎配置卡片（默认免费直连开箱即用，支持可选升级专业搜索 API）
        LinearLayout searchCard = new LinearLayout(activity);
        searchCard.setOrientation(LinearLayout.VERTICAL);
        searchCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        searchCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        scLp.topMargin = UiKit.dp(activity, 14);

        TextView scTitle = new TextView(activity);
        scTitle.setText("联网搜索引擎配置");
        scTitle.setTextSize(14.5f);
        scTitle.setTypeface(Typeface.DEFAULT_BOLD);
        scTitle.setTextColor(UiKit.TEXT);
        searchCard.addView(scTitle);

        TextView scSub = new TextView(activity);
        scSub.setText("默认内置必应实时搜索 + DuckDuckGo 兜底（免 Key 开箱即用）；也可配置博查/Tavily/Serper/SearXNG 获得更强检索质量。");
        scSub.setTextSize(12f);
        scSub.setTextColor(UiKit.TEXT_MUTED);
        scSub.setPadding(0, UiKit.dp(activity, 4), 0, UiKit.dp(activity, 10));
        searchCard.addView(scSub);

        String curProvider = api.getWebSearchProvider();
        String[][][] providerRows = {
            {{"auto", "免费直连 (免Key)"}, {"bocha", "博查 Bocha"}, {"tavily", "Tavily"}},
            {{"serper", "Serper Google"}, {"searxng", "自建 SearXNG"}}
        };
        for (String[][] prow : providerRows) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 6);
            for (int i = 0; i < prow.length; i++) {
                String pKey = prow[i][0];
                String pLabel = prow[i][1];
                boolean sel = pKey.equals(curProvider);
                TextView chip = new TextView(activity);
                chip.setText(pLabel);
                chip.setGravity(Gravity.CENTER);
                chip.setTextSize(12f);
                chip.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                chip.setTextColor(sel ? UiKit.ACCENT : UiKit.TEXT_SUB);
                chip.setBackground(UiKit.roundBg(activity, sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, 10, sel ? UiKit.ACCENT : UiKit.BORDER));
                chip.setPadding(UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8));
                chip.setOnClickListener(v -> {
                    api.setWebSearchProvider(pKey);
                    renderPage(PAGE_AGENT, false);
                });
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                if (i < prow.length - 1) cLp.rightMargin = UiKit.dp(activity, 6);
                row.addView(chip, cLp);
            }
            searchCard.addView(row, rLp);
        }

        final EditText[] keyEtHolder = {null};
        final EditText[] urlEtHolder = {null};
        if ("searxng".equals(curProvider)) {
            searchCard.addView(label("SearXNG 实例地址（例如 https://search.example.com）"));
            EditText urlEt = UiKit.input(activity, "https://your-searxng-host");
            urlEt.setSingleLine(true);
            urlEt.setText(api.getWebSearchBaseUrl());
            searchCard.addView(urlEt);
            urlEtHolder[0] = urlEt;
        } else if (!"auto".equals(curProvider)) {
            searchCard.addView(label(curProvider.toUpperCase(java.util.Locale.US) + " API Key（留空将自动回退免费直连）"));
            EditText keyEt = UiKit.input(activity, "粘贴对应平台的 Search API Key");
            keyEt.setSingleLine(true);
            keyEt.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            keyEt.setText(api.getWebSearchApiKey());
            searchCard.addView(keyEt);
            keyEtHolder[0] = keyEt;
        }

        LinearLayout searchBtnRow = new LinearLayout(activity);
        searchBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sbrLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sbrLp.topMargin = UiKit.dp(activity, 10);

        Button testSearchBtn = UiKit.secondaryButton(activity, "测试联网搜索");
        testSearchBtn.setOnClickListener(v -> {
            if (keyEtHolder[0] != null) api.setWebSearchApiKey(keyEtHolder[0].getText().toString().trim());
            if (urlEtHolder[0] != null) api.setWebSearchBaseUrl(urlEtHolder[0].getText().toString().trim());
            testSearchBtn.setEnabled(false);
            testSearchBtn.setText("检索测试中…");
            new Thread(() -> {
                WebSearchEngine.SearchResult r = WebSearchEngine.search(api, "今日科技新闻", 3, "day");
                String msg = (r != null && !r.items.isEmpty())
                    ? ("联网正常（" + r.engine + "，命中 " + r.items.size() + " 条：" + r.items.get(0).title + "）")
                    : "联网测试未返回结果，请检查网络连接或 API Key";
                activity.runOnUiThread(() -> {
                    testSearchBtn.setEnabled(true);
                    testSearchBtn.setText("测试联网搜索");
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                });
            }).start();
        });

        if (!"auto".equals(curProvider)) {
            Button saveSearchBtn = UiKit.primaryButton(activity, "保存搜索配置");
            saveSearchBtn.setOnClickListener(v -> {
                if (keyEtHolder[0] != null) api.setWebSearchApiKey(keyEtHolder[0].getText().toString().trim());
                if (urlEtHolder[0] != null) api.setWebSearchBaseUrl(urlEtHolder[0].getText().toString().trim());
                Toast.makeText(activity, "联网搜索配置已保存", Toast.LENGTH_SHORT).show();
                onConfigSaved.run();
            });
            LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f);
            b1.rightMargin = UiKit.dp(activity, 8);
            searchBtnRow.addView(testSearchBtn, b1);
            searchBtnRow.addView(saveSearchBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f));
        } else {
            searchBtnRow.addView(testSearchBtn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 40)));
        }
        searchCard.addView(searchBtnRow, sbrLp);
        root.addView(searchCard, scLp);

        // 手机操控与权限自检面板（Phase 2 Self-Check）
        LinearLayout checkCard = new LinearLayout(activity);
        checkCard.setOrientation(LinearLayout.VERTICAL);
        checkCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        checkCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ccLp.topMargin = UiKit.dp(activity, 14);

        TextView ccTitle = new TextView(activity);
        ccTitle.setText("手机操控模式与权限自检");
        ccTitle.setTextSize(14.5f);
        ccTitle.setTypeface(Typeface.DEFAULT_BOLD);
        ccTitle.setTextColor(UiKit.TEXT);
        checkCard.addView(ccTitle);

        // 两种操控类型切换：前台操作（无障碍） / ADB 虚拟屏（内置无线调试，免 Shizuku）
        boolean vdMode = "virtual_display".equals(api.getPhoneControlMode());
        LinearLayout pmRow = new LinearLayout(activity);
        pmRow.setOrientation(LinearLayout.HORIZONTAL);
        pmRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        pmRow.setPadding(UiKit.dp(activity, 3), UiKit.dp(activity, 3), UiKit.dp(activity, 3), UiKit.dp(activity, 3));
        LinearLayout.LayoutParams pmLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        pmLp.topMargin = UiKit.dp(activity, 10);
        pmLp.bottomMargin = UiKit.dp(activity, 6);

        TextView fgBtn = new TextView(activity);
        fgBtn.setText("前台操作（无障碍）");
        fgBtn.setGravity(Gravity.CENTER);
        fgBtn.setTextSize(12.5f);
        fgBtn.setTypeface(!vdMode ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        fgBtn.setTextColor(!vdMode ? Color.WHITE : UiKit.TEXT_SUB);
        fgBtn.setBackground(!vdMode ? UiKit.roundBg(activity, UiKit.ACCENT, 10, 0) : null);
        fgBtn.setPadding(0, UiKit.dp(activity, 9), 0, UiKit.dp(activity, 9));
        fgBtn.setOnClickListener(v -> {
            api.setPhoneControlMode("foreground");
            onConfigSaved.run();
            renderPage(PAGE_AGENT, false);
        });

        TextView vdBtn = new TextView(activity);
        vdBtn.setText("ADB 虚拟屏（无线调试）");
        vdBtn.setGravity(Gravity.CENTER);
        vdBtn.setTextSize(12.5f);
        vdBtn.setTypeface(vdMode ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        vdBtn.setTextColor(vdMode ? Color.WHITE : UiKit.TEXT_SUB);
        vdBtn.setBackground(vdMode ? UiKit.roundBg(activity, UiKit.ACCENT, 10, 0) : null);
        vdBtn.setPadding(0, UiKit.dp(activity, 9), 0, UiKit.dp(activity, 9));
        vdBtn.setOnClickListener(v -> {
            api.setPhoneControlMode("virtual_display");
            onConfigSaved.run();
            renderPage(PAGE_AGENT, false);
            startAdbWirelessPairingFlow(false);
        });

        pmRow.addView(fgBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        pmRow.addView(vdBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        checkCard.addView(pmRow, pmLp);

        TextView ccSub = new TextView(activity);
        ccSub.setText(vdMode
            ? "当前：ADB 虚拟屏离屏操作（内置无线调试，免 Shizuku/免 Root，不打断主屏）· 金融/密码页默认拦截"
            : "当前：前台主屏操作（直观可见），需开启无障碍服务与悬浮窗 · 金融/密码页默认拦截");
        ccSub.setTextSize(11.5f);
        ccSub.setTextColor(UiKit.TEXT_SUB);
        ccSub.setPadding(0, UiKit.dp(activity, 2), 0, UiKit.dp(activity, 10));
        checkCard.addView(ccSub);

        boolean a11yOk = com.duko.app.phone.DukoA11yService.isConnected();
        boolean overlayOk = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M
            || android.provider.Settings.canDrawOverlays(activity);
        boolean batteryOk = true;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            android.os.PowerManager pm = (android.os.PowerManager) activity.getSystemService(Context.POWER_SERVICE);
            batteryOk = (pm == null || pm.isIgnoringBatteryOptimizations(activity.getPackageName()));
        }

        addSelfCheckRow(checkCard, "无障碍服务（L1 读屏与操控）", a11yOk, () -> {
            try { activity.startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (Exception ignored) {}
        });
        addSelfCheckRow(checkCard, "悬浮窗权限（虚拟屏预览窗与督可悬浮球）", overlayOk, () -> {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                try {
                    activity.startActivity(new Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + activity.getPackageName())
                    ));
                } catch (Exception ignored) {}
            }
        });
        boolean privOk = com.duko.app.phone.PrivilegedChannel.hasPrivilegedShell();
        addSelfCheckRow(checkCard, "内置 ADB 无线调试（免 Shizuku · 虚拟屏）", privOk, () -> {
            startAdbWirelessPairingFlow(false);
        });
        addSelfCheckRow(checkCard, "电池优化白名单（后台保活）", batteryOk, () -> {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                try {
                    activity.startActivity(new Intent(
                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + activity.getPackageName())
                    ));
                } catch (Exception ignored) {}
            }
        });

        // Phase 3: 特权通道探测 + 无线调试通知栏配对快捷入口 + 受控 android_shell
        TextView privTv = new TextView(activity);
        privTv.setText("特权通道：" + com.duko.app.phone.PrivilegedChannel.describe(activity));
        privTv.setTextSize(12);
        privTv.setTextColor(UiKit.TEXT_SUB);
        privTv.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 4), 0, UiKit.dp(activity, 8));
        checkCard.addView(privTv);

        if (vdMode) {
            LinearLayout adbBtnRow = new LinearLayout(activity);
            adbBtnRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            abLp.bottomMargin = UiKit.dp(activity, 8);

            Button pairBtn = UiKit.primaryButton(activity, privOk ? "重新配对无线调试" : "通知栏输入配对码");
            pairBtn.setTextSize(12.5f);
            pairBtn.setOnClickListener(v -> startAdbWirelessPairingFlow(true));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1f);
            pLp.rightMargin = UiKit.dp(activity, 8);
            adbBtnRow.addView(pairBtn, pLp);

            Button devBtn = UiKit.secondaryButton(activity, "打开开发者选项");
            devBtn.setTextSize(12.5f);
            devBtn.setOnClickListener(v -> openDeveloperOptions());
            adbBtnRow.addView(devBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1f));
            checkCard.addView(adbBtnRow, abLp);
        }

        if (BuildConfig.ENABLE_UBUNTU_SANDBOX) {
            boolean shellOn = com.duko.app.phone.AndroidShellController.isEnabled(activity);
            LinearLayout shRow = new LinearLayout(activity);
            shRow.setOrientation(LinearLayout.HORIZONTAL);
            shRow.setGravity(Gravity.CENTER_VERTICAL);
            shRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
            shRow.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
            LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            shLp.bottomMargin = UiKit.dp(activity, 8);

            TextView shName = new TextView(activity);
            shName.setText("受控 android_shell（高危命令强制确认）");
            shName.setTextSize(13);
            shName.setTextColor(UiKit.TEXT);
            shRow.addView(shName, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView shChip = UiKit.chip(
                activity,
                shellOn ? "已开启" : "已关闭",
                shellOn ? UiKit.GOOD_SOFT : UiKit.SURFACE,
                shellOn ? UiKit.GOOD : UiKit.TEXT_MUTED
            );
            shChip.setTypeface(Typeface.DEFAULT_BOLD);
            shChip.setOnClickListener(v -> {
                com.duko.app.phone.AndroidShellController.setEnabled(activity, !shellOn);
                renderPage(PAGE_AGENT, false);
            });
            shRow.addView(shChip);
            checkCard.addView(shRow, shLp);

            Button reviveBtn = UiKit.secondaryButton(activity, "一键拉活无障碍服务 (A11yKeeper)");
            reviveBtn.setOnClickListener(v -> {
                reviveBtn.setEnabled(false);
                new Thread(() -> {
                    String msg = com.duko.app.phone.A11yKeeper.tryRevive(activity);
                    activity.runOnUiThread(() -> {
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                        renderPage(PAGE_AGENT, false);
                    });
                }).start();
            });
            checkCard.addView(reviveBtn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 38)));
        }

        root.addView(checkCard, ccLp);
    }

    private void addSelfCheckRow(LinearLayout parent, String title, boolean ok, Runnable onFix) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 8);

        TextView tv = new TextView(activity);
        tv.setText(title);
        tv.setTextSize(13);
        tv.setTextColor(UiKit.TEXT);
        row.addView(tv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView chip = UiKit.chip(
            activity,
            ok ? "✓ 已就绪" : "去开启",
            ok ? UiKit.GOOD_SOFT : UiKit.ACCENT_SOFT,
            ok ? UiKit.GOOD : UiKit.ACCENT
        );
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        if (!ok) chip.setOnClickListener(v -> onFix.run());
        row.addView(chip);
        parent.addView(row, lp);
    }

    private void startAdbWirelessPairingFlow(boolean forceRepair) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R
                && !com.duko.app.phone.PrivilegedChannel.hasPrivilegedShell()) {
            Toast.makeText(activity, "内置无线调试配对需 Android 11 及以上系统（或 Root 权限）", Toast.LENGTH_LONG).show();
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingForceRepairAfterNotifPerm = forceRepair;
            Toast.makeText(activity, "请允许通知权限，用于在通知栏直接输入无线调试配对码", Toast.LENGTH_LONG).show();
            activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2101);
            return;
        }
        android.app.NotificationManager nm = (android.app.NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && !nm.areNotificationsEnabled()) {
            new AlertDialog.Builder(activity)
                .setTitle("需要开启通知权限")
                .setMessage("无线调试配对码需要直接在通知栏输入（不能切回 App）。请先为督客开启系统通知。")
                .setPositiveButton("去开启通知", (d, w) -> {
                    try {
                        Intent intent = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                        intent.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                        activity.startActivity(intent);
                    } catch (Exception ignored) {}
                })
                .setNegativeButton("取消", null)
                .show();
            return;
        }
        if (!forceRepair && com.duko.app.phone.PrivilegedChannel.hasPrivilegedShell()) {
            Toast.makeText(activity, "内置 ADB 无线调试已就绪，可直接使用后台虚拟屏", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!forceRepair && com.duko.app.phone.PrivilegedChannel.isAdbWirelessPaired(activity)) {
            Toast.makeText(activity, "正在连接已配对的内置 ADB 无线调试…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                boolean ok = com.duko.app.phone.PrivilegedChannel.tryConnectAdbWireless(activity, 3500);
                activity.runOnUiThread(() -> {
                    if (ok) {
                        Toast.makeText(activity, "已连接内置 ADB 无线调试，后台虚拟屏可用！", Toast.LENGTH_SHORT).show();
                        renderPage(PAGE_AGENT, false);
                    } else {
                        com.duko.app.phone.AdbPairingService.start(activity);
                        showAdbPairingGuideDialog();
                    }
                });
            }).start();
            return;
        }
        com.duko.app.phone.AdbPairingService.start(activity);
        showAdbPairingGuideDialog();
    }

    private void showAdbPairingGuideDialog() {
        new AlertDialog.Builder(activity)
            .setTitle("通知栏输入无线调试配对码")
            .setMessage(
                "督客已在通知栏弹出「等待无线调试配对码」通知（免 Shizuku）：\n\n"
                + "1. 点击下方「前往开发者选项」，开启「无线调试」\n"
                + "2. 点进「无线调试」→ 选择「使用配对码配对设备」\n"
                + "3. 看到 6 位配对码后，切勿切回督客 App！\n"
                + "4. 直接下拉通知栏，点击通知上的「输入配对码」，在通知栏内输入 6 位数字并发送，即可自动配对并连接。\n\n"
                + "提示：若个别机型未自动识别端口，可在通知内输入「端口 配对码」（例如 37821 482910）。"
            )
            .setPositiveButton("前往开发者选项", (d, w) -> openDeveloperOptions())
            .setNegativeButton("我知道了", null)
            .show();
    }

    private void openDeveloperOptions() {
        try {
            activity.startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            return;
        } catch (Exception ignored) {}
        try {
            activity.startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
            Toast.makeText(activity, "请在系统设置中开启并进入「开发者选项 → 无线调试」", Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {}
    }

    private void buildAgentSkillsTab(LinearLayout root) {
        TextView tip = new TextView(activity);
        tip.setText("标准 SKILL.md 技能目录：/storage/emulated/0/DukoShare/skills/ 与 /root/.pi/skills/（原生引擎与官方 Pi CLI 共用）。");
        tip.setTextSize(12);
        tip.setLineSpacing(UiKit.dp(activity, 2), 1f);
        tip.setTextColor(UiKit.TEXT_SUB);
        tip.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        root.addView(tip);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        brLp.bottomMargin = UiKit.dp(activity, 12);

        Button newSkillBtn = UiKit.primaryButton(activity, "+ 新建 SKILL.md");
        newSkillBtn.setOnClickListener(v -> showCreateSkillDialog());
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f);
        nLp.rightMargin = UiKit.dp(activity, 8);
        btnRow.addView(newSkillBtn, nLp);

        Button starterBtn = UiKit.secondaryButton(activity, "装 3 个标准示例");
        starterBtn.setOnClickListener(v -> {
            skillManager.createSkill(
                "web-app-builder",
                "生成精美交互式单文件 HTML 网站（背单词/高数复习/刷题工具）并保存到 DukoShare/站点/",
                "# Web App Builder Skill\n\n当用户要求制作学习网站或互动小工具时：\n1. 生成自包含单文件 HTML（内联现代 CSS + JS，支持移动端触控与 localStorage 本地保存进度）。\n2. 保存到 `/storage/emulated/0/DukoShare/站点/<名称>.html`（未挂载时保存到 `/root/sites/<名称>.html`）。\n3. 完成后提醒用户直接在底部「站点」选项卡打开体验。"
            );
            skillManager.createSkill(
                "doc-studio",
                "使用沙箱 python3/pandoc 高质量生成 Word(.docx)/PDF/Excel(.xlsx) 并保存到 DukoShare/文档/",
                "# Doc Studio Skill\n\n处理办公文档产出时：\n1. 优先使用 pandoc 或 python3 (python-docx / openpyxl) 生成标准可打开文件。\n2. 产物保存到 `/storage/emulated/0/DukoShare/文档/` 或 `/storage/emulated/0/DukoShare/表格/`。\n3. 生成后务必用 unzip 或 python 校验文件非空且结构完整。"
            );
            skillManager.createSkill(
                "study-coach",
                "制定科学番茄复习计划、写入本地 Todo 并把薄弱环节沉淀到记忆",
                "# Study Coach Skill\n\n制定学习计划时：\n1. 按 25 分钟番茄工作法拆分可执行步骤，并调用 `todo_add` 写入本地 Todo。\n2. 把用户的薄弱章节与偏好调用 `memory_add` 记录到记忆中心。"
            );
            Toast.makeText(activity, "已创建 3 个标准 SKILL.md 技能包", Toast.LENGTH_SHORT).show();
            renderPage(PAGE_AGENT, false);
        });
        btnRow.addView(starterBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f));
        root.addView(btnRow, brLp);

        List<SkillManager.SkillInfo> skills = skillManager.listSkills();
        if (skills.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("暂未发现 SKILL.md 技能。\n你可以把任意通用 Skill 文件夹复制到 /storage/emulated/0/DukoShare/skills/<技能名>/SKILL.md，或点击上方「装 3 个标准示例」。");
            empty.setTextSize(13);
            empty.setLineSpacing(UiKit.dp(activity, 3), 1f);
            empty.setTextColor(UiKit.TEXT_MUTED);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18));
            root.addView(empty);
            return;
        }

        for (SkillManager.SkillInfo s : skills) {
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, s.enabled ? UiKit.GOOD : UiKit.BORDER));
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiKit.dp(activity, 10);

            LinearLayout head = new LinearLayout(activity);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView nameTv = new TextView(activity);
            nameTv.setText(s.name);
            nameTv.setTextSize(15);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            nameTv.setTextColor(UiKit.TEXT);
            head.addView(nameTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            head.addView(UiKit.chip(activity, s.hasScripts ? "SKILL + scripts" : "SKILL.md", UiKit.ACCENT_SOFT, UiKit.ACCENT));
            card.addView(head);

            TextView descTv = new TextView(activity);
            descTv.setText(s.description);
            descTv.setTextSize(12.5f);
            descTv.setTextColor(UiKit.TEXT_SUB);
            descTv.setPadding(0, UiKit.dp(activity, 5), 0, UiKit.dp(activity, 4));
            card.addView(descTv);

            TextView pathTv = new TextView(activity);
            pathTv.setText(s.displayPath);
            pathTv.setTypeface(Typeface.MONOSPACE);
            pathTv.setTextSize(11);
            pathTv.setTextColor(UiKit.TEXT_MUTED);
            pathTv.setPadding(0, 0, 0, UiKit.dp(activity, 10));
            card.addView(pathTv);

            LinearLayout actRow = new LinearLayout(activity);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            Button togBtn = s.enabled ? UiKit.primaryButton(activity, "已启用 · 停用") : UiKit.secondaryButton(activity, "已停用 · 启用");
            togBtn.setOnClickListener(v -> {
                skillManager.setSkillEnabled(s.name, !s.enabled);
                renderPage(PAGE_AGENT, false);
            });
            LinearLayout.LayoutParams tlLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f);
            tlLp.rightMargin = UiKit.dp(activity, 8);
            actRow.addView(togBtn, tlLp);

            Button delBtn = UiKit.secondaryButton(activity, "删除");
            delBtn.setTextColor(UiKit.ACCENT);
            delBtn.setOnClickListener(v -> {
                skillManager.deleteSkill(s);
                renderPage(PAGE_AGENT, false);
            });
            actRow.addView(delBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 36)));
            card.addView(actRow);
            root.addView(card, cLp);
        }
    }

    private void showCreateSkillDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 6));

        EditText nameEt = UiKit.input(activity, "技能英文/中文标识（如：essay-polisher）");
        EditText descEt = UiKit.input(activity, "触发条件与一句话描述（YAML description）");
        EditText bodyEt = UiKit.input(activity, "完整 Markdown 技能执行步骤...");
        bodyEt.setMinLines(4);
        bodyEt.setGravity(Gravity.TOP | Gravity.START);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 10);
        box.addView(nameEt, lp);
        box.addView(descEt, lp);
        box.addView(bodyEt, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(activity)
            .setTitle("新建标准 SKILL.md 技能")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("创建", (d, w) -> {
                String n = nameEt.getText().toString().trim();
                String desc = descEt.getText().toString().trim();
                String body = bodyEt.getText().toString().trim();
                if (n.isEmpty() || body.isEmpty()) {
                    Toast.makeText(activity, "请填写技能名称与执行指令", Toast.LENGTH_SHORT).show();
                    return;
                }
                skillManager.createSkill(n, desc.isEmpty() ? n : desc, body);
                Toast.makeText(activity, "已写入 SKILL.md：" + n, Toast.LENGTH_SHORT).show();
                renderPage(PAGE_AGENT, false);
            })
            .show();
    }

    private void buildAgentInstalledPluginsTab(LinearLayout root) {
        Button addCustomBtn = UiKit.secondaryButton(activity, "+ 新建自定义 Pi Agent 插件");
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42));
        aLp.bottomMargin = UiKit.dp(activity, 12);
        addCustomBtn.setOnClickListener(v -> showCustomPluginDialog());
        root.addView(addCustomBtn, aLp);

        JSONArray plugins = api.getInstalledPlugins();
        if (plugins.length() == 0) {
            TextView empty = new TextView(activity);
            empty.setText("还没有安装任何 Pi Agent 插件。\n可点击上方「插件市场」一键安装，或新建自定义技能插件。");
            empty.setTextSize(13.5f);
            empty.setLineSpacing(UiKit.dp(activity, 3), 1f);
            empty.setTextColor(UiKit.TEXT_MUTED);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18));
            root.addView(empty);
            return;
        }

        for (int i = 0; i < plugins.length(); i++) {
            JSONObject p = plugins.optJSONObject(i);
            if (p == null) continue;
            String id = p.optString("id");
            String name = p.optString("name");
            String desc = p.optString("desc");
            String cat = p.optString("category", "自定义");
            boolean enabled = p.optBoolean("enabled", true);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, enabled ? UiKit.ACCENT : UiKit.BORDER));
            card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiKit.dp(activity, 10);

            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView nTv = new TextView(activity);
            nTv.setText(name);
            nTv.setTextSize(15);
            nTv.setTypeface(Typeface.DEFAULT_BOLD);
            nTv.setTextColor(UiKit.TEXT);
            top.addView(nTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            top.addView(UiKit.chip(activity, cat, UiKit.ACCENT_SOFT, UiKit.ACCENT));
            card.addView(top);

            TextView dTv = new TextView(activity);
            dTv.setText(desc);
            dTv.setTextSize(12.5f);
            dTv.setTextColor(UiKit.TEXT_SUB);
            dTv.setPadding(0, UiKit.dp(activity, 6), 0, UiKit.dp(activity, 10));
            card.addView(dTv);

            LinearLayout actRow = new LinearLayout(activity);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            Button togBtn = enabled ? UiKit.primaryButton(activity, "已启用 · 点击停用") : UiKit.secondaryButton(activity, "已停用 · 点击启用");
            togBtn.setOnClickListener(v -> {
                api.setPluginEnabled(id, !enabled);
                renderPage(PAGE_AGENT);
            });
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f);
            tLp.rightMargin = UiKit.dp(activity, 8);
            actRow.addView(togBtn, tLp);

            Button delBtn = UiKit.secondaryButton(activity, "卸载");
            delBtn.setTextColor(UiKit.ACCENT);
            delBtn.setOnClickListener(v -> {
                api.uninstallPlugin(id);
                Toast.makeText(activity, "已卸载插件：" + name, Toast.LENGTH_SHORT).show();
                renderPage(PAGE_AGENT);
            });
            actRow.addView(delBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 36)));
            card.addView(actRow);
            root.addView(card, cLp);
        }
    }

    private void buildAgentMarketplaceTab(LinearLayout root) {
        TextView tip = new TextView(activity);
        tip.setText("Pi Agent 官方精选插件市场 · 安装后立即注入本地 Agent 技能栈，与手机 Ubuntu 沙箱无缝联动。");
        tip.setTextSize(12.5f);
        tip.setTextColor(UiKit.TEXT_SUB);
        tip.setPadding(0, 0, 0, UiKit.dp(activity, 12));
        root.addView(tip);

        // {id, name, category, desc, promptRule}
        String[][] catalog = {
            {
                "office-suite", "轻办公文档套件", "办公效率",
                "支持使用沙箱内 python3 / pandoc / poppler-utils 处理 PDF、Word(.docx)、Excel(.xlsx) 与 Markdown 转换整理。",
                "用户需要处理文档/表格/PDF时，优先探测并利用沙箱内 python3(python-docx/openpyxl/pypdf) 或 pandoc/pdftotext 在 /root 下生成可交付文件。"
            },
            {
                "python-data", "Python 数据分析助手", "数据科学",
                "自动编写 Python 脚本清洗 CSV/JSON 数据、统计指标并输出结构化 Markdown 表格报告。",
                "遇到数据统计或文本批量处理任务时，主动编写简洁 Python 脚本在沙箱运行验证，再以 Markdown 表格呈现结果。"
            },
            {
                "git-reviewer", "Git & 代码审查专家", "研发提效",
                "自动执行 git status/diff/log 检查代码变更，输出潜在 Bug、安全隐患与规范提交信息。",
                "执行代码审查时，先用 bash 读取 git diff/status，再按严重程度分条给出修复建议和可直接复制的改动。"
            },
            {
                "web-scraper", "网页抓取与摘要", "信息检索",
                "利用 curl / python3 抓取指定网页正文，过滤噪声并提炼核心要点与待办。",
                "当用户提供 URL 时，可使用沙箱 curl 或 python3 urllib 获取网页内容，去除 HTML 标签后提炼关键事实。"
            },
            {
                "sys-ops", "Linux 巡检与排障", "系统运维",
                "一键排查磁盘、内存、APT 依赖冲突、dpkg 中断与端口占用，并给出安全修复命令。",
                "系统排障时先做只读体检（df/free/dpkg --audit），定位根因后再执行最小化修复命令。"
            },
            {
                "study-coach", "理科刷题与错题教练", "学习督导",
                "自动拆解每日复习任务到 Todo，并将薄弱知识点沉淀到永久记忆定期复盘。",
                "制定学习/复习计划时，主动调用 todo_add 拆分具体可执行番茄任务，并调用 memory_add 记录用户薄弱环节。"
            },
            {
                "api-tester", "HTTP / API 调试助手", "研发提效",
                "通过 curl 与 jq 快速测试 REST API、校验状态码与 JSON 字段结构。",
                "接口调试时优先用 curl -sS -i 与 jq 格式化输出响应头与 JSON 体，清晰指出异常字段。"
            },
            {
                "shell-automator", "Shell 自动化脚本工厂", "自动化",
                "将多步命令行操作自动封装为 /root/scripts/*.sh 可复用脚本并赋予执行权限。",
                "对于重复性运维或构建步骤，主动使用 write 将其整理成带注释的 /root/scripts/*.sh 并 chmod +x 方便复用。"
            }
        };

        for (String[] item : catalog) {
            boolean installed = api.isPluginInstalled(item[0]);
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, installed ? UiKit.GOOD : UiKit.BORDER));
            card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiKit.dp(activity, 10);

            LinearLayout head = new LinearLayout(activity);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView titleTv = new TextView(activity);
            titleTv.setText(item[1]);
            titleTv.setTextSize(15);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setTextColor(UiKit.TEXT);
            head.addView(titleTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            head.addView(UiKit.chip(activity, item[2], UiKit.SURFACE_SOFT, UiKit.TEXT_SUB));
            card.addView(head);

            TextView descTv = new TextView(activity);
            descTv.setText(item[3]);
            descTv.setTextSize(12.5f);
            descTv.setLineSpacing(UiKit.dp(activity, 2), 1f);
            descTv.setTextColor(UiKit.TEXT_SUB);
            descTv.setPadding(0, UiKit.dp(activity, 6), 0, UiKit.dp(activity, 10));
            card.addView(descTv);

            Button btn = installed ? UiKit.secondaryButton(activity, "✓ 已安装 · 去管理") : UiKit.primaryButton(activity, "安装插件");
            if (installed) {
                btn.setTextColor(UiKit.GOOD);
                btn.setBackground(UiKit.roundBg(activity, UiKit.GOOD_SOFT, 12, UiKit.GOOD));
            }
            btn.setOnClickListener(v -> {
                if (installed) {
                    agentSubTab = 1;
                    renderPage(PAGE_AGENT);
                } else {
                    api.installPlugin(item[0], item[1], item[3], item[2], item[4]);
                    Toast.makeText(activity, "已安装插件：" + item[1], Toast.LENGTH_SHORT).show();
                    renderPage(PAGE_AGENT);
                }
            });
            card.addView(btn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 38)));
            root.addView(card, cLp);
        }
    }

    private void showCustomPluginDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 6));

        EditText nameEt = UiKit.input(activity, "插件名称（例如：周报生成助手）");
        EditText descEt = UiKit.input(activity, "一句话简介");
        EditText ruleEt = UiKit.input(activity, "插件技能指令 / Prompt 规则...");
        ruleEt.setMinLines(3);
        ruleEt.setGravity(Gravity.TOP | Gravity.START);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 10);
        box.addView(nameEt, lp);
        box.addView(descEt, lp);
        box.addView(ruleEt, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(activity)
            .setTitle("新建自定义 Pi Agent 插件")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("安装", (d, w) -> {
                String n = nameEt.getText().toString().trim();
                String r = ruleEt.getText().toString().trim();
                if (n.isEmpty() || r.isEmpty()) {
                    Toast.makeText(activity, "请填写插件名称与技能指令", Toast.LENGTH_SHORT).show();
                    return;
                }
                String desc = descEt.getText().toString().trim();
                api.installPlugin("custom-" + System.currentTimeMillis(), n, desc.isEmpty() ? "自定义本地技能插件" : desc, "自定义", r);
                Toast.makeText(activity, "已安装自定义插件：" + n, Toast.LENGTH_SHORT).show();
                renderPage(PAGE_AGENT);
            })
            .show();
    }

    private void buildEnvPage(LinearLayout root) {
        addHeader(root, "执行环境与 Agent 权限", true);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18));

        card.addView(label("远程主机地址（SSH）"));
        EditText hostEt = UiKit.input(activity, "root@your-server-ip");
        hostEt.setText(api.getRemoteHost());
        card.addView(hostEt);

        Button saveHost = UiKit.primaryButton(activity, "保存远程主机配置");
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42));
        sLp.topMargin = UiKit.dp(activity, 12);
        saveHost.setOnClickListener(v -> {
            api.setRemoteHost(hostEt.getText().toString().trim());
            Toast.makeText(activity, "远程主机已更新", Toast.LENGTH_SHORT).show();
            onConfigSaved.run();
        });
        card.addView(saveHost, sLp);
        root.addView(card);
    }

    private void buildDevPage(LinearLayout root) {
        addHeader(root, "开发者选项", true);

        // 模式切换卡片：用户模式 / 极客模式
        boolean geekMode = api.isGeekMode();
        LinearLayout modeCard = new LinearLayout(activity);
        modeCard.setOrientation(LinearLayout.VERTICAL);
        modeCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        modeCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        mcLp.bottomMargin = UiKit.dp(activity, 14);

        TextView modeTitle = new TextView(activity);
        modeTitle.setText("界面与功能模式");
        modeTitle.setTextSize(15);
        modeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        modeTitle.setTextColor(UiKit.TEXT);
        modeCard.addView(modeTitle);

        TextView modeDesc = new TextView(activity);
        modeDesc.setText(geekMode
            ? "当前为「极客模式」：面向计算机专业用户，开放终端、Harness、本地沙箱、记忆管理与 Agent 完整高级功能。"
            : "当前为「用户模式」：面向日常普通用户，界面简洁清爽，自动隐藏终端、本地沙箱、记忆管理等专业入口。");
        modeDesc.setTextSize(12);
        modeDesc.setTextColor(UiKit.TEXT_SUB);
        modeDesc.setPadding(0, UiKit.dp(activity, 4), 0, UiKit.dp(activity, 12));
        modeCard.addView(modeDesc);

        LinearLayout segRow = new LinearLayout(activity);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 14, UiKit.BORDER));
        segRow.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));

        TextView userModeBtn = new TextView(activity);
        userModeBtn.setText("用户模式");
        userModeBtn.setGravity(Gravity.CENTER);
        userModeBtn.setTextSize(13.5f);
        userModeBtn.setTypeface(!geekMode ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        userModeBtn.setTextColor(!geekMode ? Color.WHITE : UiKit.TEXT_SUB);
        userModeBtn.setBackground(!geekMode ? UiKit.roundBg(activity, UiKit.ACCENT, 11, 0) : null);
        userModeBtn.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 10));
        userModeBtn.setOnClickListener(v -> {
            if (geekMode) {
                api.setGeekMode(false);
                onConfigSaved.run();
                Toast.makeText(activity, "已切换为用户模式", Toast.LENGTH_SHORT).show();
                renderPage(PAGE_DEV, false);
            }
        });

        TextView geekModeBtn = new TextView(activity);
        geekModeBtn.setText("极客模式");
        geekModeBtn.setGravity(Gravity.CENTER);
        geekModeBtn.setTextSize(13.5f);
        geekModeBtn.setTypeface(geekMode ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        geekModeBtn.setTextColor(geekMode ? Color.WHITE : UiKit.TEXT_SUB);
        geekModeBtn.setBackground(geekMode ? UiKit.roundBg(activity, UiKit.ACCENT, 11, 0) : null);
        geekModeBtn.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 10));
        geekModeBtn.setOnClickListener(v -> {
            if (!geekMode) {
                api.setGeekMode(true);
                onConfigSaved.run();
                Toast.makeText(activity, "已切换为极客模式，已解锁全部专业功能", Toast.LENGTH_SHORT).show();
                renderPage(PAGE_DEV, false);
            }
        });

        segRow.addView(userModeBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        segRow.addView(geekModeBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        modeCard.addView(segRow);
        root.addView(modeCard, mcLp);

        // 演示示例数据与清空本地数据卡片
        LinearLayout demoCard = new LinearLayout(activity);
        demoCard.setOrientation(LinearLayout.VERTICAL);
        demoCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        demoCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        LinearLayout.LayoutParams dcLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        dcLp.bottomMargin = UiKit.dp(activity, 14);

        TextView demoTitle = new TextView(activity);
        demoTitle.setText("演示与本地数据管理");
        demoTitle.setTextSize(15);
        demoTitle.setTypeface(Typeface.DEFAULT_BOLD);
        demoTitle.setTextColor(UiKit.TEXT);
        demoCard.addView(demoTitle);

        int sessCnt = store.listSessions().length();
        int taskCnt = store.listTasks().length();
        int memCnt = store.listMemories().length();
        int cardCnt = com.duko.app.mistake.MistakeDbHelper.getInstance(activity).getAllActiveCards().size();
        TextView demoDesc = new TextView(activity);
        demoDesc.setText("当前本地数据：" + sessCnt + " 个会话 · " + taskCnt + " 项待办 · " + memCnt + " 条记忆 · " + cardCnt + " 道错题\n"
            + "用于答辩展示或快速体验：一键写入多模块示例数据，或一键清空全部本地记录（保留登录账号与模型 API Key）。");
        demoDesc.setTextSize(12);
        demoDesc.setLineSpacing(UiKit.dp(activity, 2), 1f);
        demoDesc.setTextColor(UiKit.TEXT_SUB);
        demoDesc.setPadding(0, UiKit.dp(activity, 4), 0, UiKit.dp(activity, 12));
        demoCard.addView(demoDesc);

        LinearLayout demoBtnRow = new LinearLayout(activity);
        demoBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button seedBtn = UiKit.primaryButton(activity, "一键插入演示数据");
        seedBtn.setTextSize(13f);
        seedBtn.setOnClickListener(v -> {
            UiKit.pulsePop(v, true);
            String msg = DemoDataSeeder.seedAll(activity, store);
            onConfigSaved.run();
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
            renderPage(PAGE_DEV, false);
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1.25f);
        sbLp.rightMargin = UiKit.dp(activity, 8);
        demoBtnRow.addView(seedBtn, sbLp);

        Button wipeBtn = UiKit.secondaryButton(activity, "清空数据");
        wipeBtn.setTextSize(13f);
        wipeBtn.setTextColor(UiKit.ACCENT);
        wipeBtn.setOnClickListener(v -> {
            new AlertDialog.Builder(activity)
                .setTitle("确认清空本地数据？")
                .setMessage("将清空所有聊天会话、待办与番茄钟记录、记忆、FSRS 错题本及自定义站点。\n\n（账号登录状态与已配置的模型 API Key 会安全保留）")
                .setPositiveButton("确认清空", (d, w) -> {
                    String msg = DemoDataSeeder.clearAll(activity, store);
                    onConfigSaved.run();
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                    renderPage(PAGE_DEV, false);
                })
                .setNegativeButton("取消", null)
                .show();
        });
        demoBtnRow.addView(wipeBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 0.9f));
        demoCard.addView(demoBtnRow);
        root.addView(demoCard, dcLp);

        DukoLogger logger = DukoLogger.get(activity);
        boolean enabled = logger.isEnabled();
        File logFile = logger.getLogFile();

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        LinearLayout toggleRow = new LinearLayout(activity);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(activity);
        t1.setText("全量操作与沙箱日志记录");
        t1.setTextSize(15);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(UiKit.TEXT);
        info.addView(t1);

        TextView t2 = new TextView(activity);
        t2.setText("开启后自动保存软件内所有交互操作、模型请求、工具调用及沙箱终端完整输出");
        t2.setTextSize(12);
        t2.setTextColor(UiKit.TEXT_SUB);
        t2.setPadding(0, UiKit.dp(activity, 3), UiKit.dp(activity, 8), 0);
        info.addView(t2);
        toggleRow.addView(info, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView switchChip = UiKit.chip(activity, enabled ? "● 已开启" : "○ 已关闭",
            enabled ? UiKit.GOOD_SOFT : UiKit.SURFACE_SOFT,
            enabled ? UiKit.GOOD : UiKit.TEXT_MUTED);
        switchChip.setTypeface(Typeface.DEFAULT_BOLD);
        switchChip.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 12), UiKit.dp(activity, 8));
        switchChip.setOnClickListener(v -> {
            logger.setEnabled(!enabled);
            Toast.makeText(activity, !enabled ? "已开启开发者日志记录" : "已关闭开发者日志记录", Toast.LENGTH_SHORT).show();
            renderPage(PAGE_DEV, false);
        });
        toggleRow.addView(switchChip);
        card.addView(toggleRow);

        TextView pathTv = new TextView(activity);
        String sizeStr = logFile.exists() ? DukoFileProvider.formatFileSize(logFile.length()) : "0 B";
        pathTv.setText("日志文件：" + logFile.getAbsolutePath() + " (" + sizeStr + ")");
        pathTv.setTypeface(Typeface.MONOSPACE);
        pathTv.setTextSize(11);
        pathTv.setTextColor(UiKit.TEXT_MUTED);
        pathTv.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 12));
        card.addView(pathTv);

        // 操作按钮栏：刷新 / 复制 / 导出打开 / 清空
        LinearLayout actRow = new LinearLayout(activity);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        aLp.bottomMargin = UiKit.dp(activity, 10);

        Button refreshBtn = UiKit.secondaryButton(activity, "刷新");
        Button copyBtn = UiKit.secondaryButton(activity, "复制");
        Button exportBtn = UiKit.primaryButton(activity, "打开/导出");
        Button clearBtn = UiKit.secondaryButton(activity, "清空");
        clearBtn.setTextColor(UiKit.ACCENT);

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f);
        b1.rightMargin = UiKit.dp(activity, 6);
        actRow.addView(refreshBtn, b1);
        actRow.addView(copyBtn, b1);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1.3f);
        b2.rightMargin = UiKit.dp(activity, 6);
        actRow.addView(exportBtn, b2);
        actRow.addView(clearBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f));
        card.addView(actRow, aLp);

        Button diagBtn = UiKit.secondaryButton(activity, "一键写入沙箱与环境诊断信息");
        LinearLayout.LayoutParams dgLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 38));
        dgLp.bottomMargin = UiKit.dp(activity, 12);
        card.addView(diagBtn, dgLp);

        // 暗色实时日志框
        ScrollView logScroll = new ScrollView(activity);
        logScroll.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
        logScroll.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        TextView logTv = new TextView(activity);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(11f);
        logTv.setTextColor(UiKit.TERM_TEXT);
        logTv.setText(logger.readRecentLogs(24000));
        logScroll.addView(logTv);
        card.addView(logScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 320)));
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));

        refreshBtn.setOnClickListener(v -> renderPage(PAGE_DEV, false));
        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("duko_logs", logger.readRecentLogs(48000)));
            Toast.makeText(activity, "已复制最近日志", Toast.LENGTH_SHORT).show();
        });
        exportBtn.setOnClickListener(v -> {
            if (!logFile.exists()) {
                Toast.makeText(activity, "当前还没有日志文件，请先开启日志记录", Toast.LENGTH_SHORT).show();
                return;
            }
            DukoFileProvider.shareFile(activity, ubuntu.getRootHomeDir(), logFile);
        });
        clearBtn.setOnClickListener(v -> {
            logger.clearLogs();
            Toast.makeText(activity, "日志已清空", Toast.LENGTH_SHORT).show();
            renderPage(PAGE_DEV, false);
        });
        diagBtn.setOnClickListener(v -> {
            if (!logger.isEnabled()) logger.setEnabled(true);
            DukoLogger.log("DIAG", "Version=" + BuildConfig.VERSION_NAME + " Flavor=" + BuildConfig.DUKO_FLAVOR
                + " SDK=" + android.os.Build.VERSION.SDK_INT
                + " Deployed=" + ubuntu.isDeployed()
                + " ProotLibs=" + ubuntu.hasProotBinary()
                + " StoragePerm=" + ubuntu.hasStoragePermission()
                + " PiInstalled=" + ubuntu.isToolInstalled("pi")
                + " Engine=" + api.getAgentEngineMode());
            renderPage(PAGE_DEV, false);
        });

        root.addView(card);
    }

    private TextView sectionTitle(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(UiKit.TEXT_MUTED);
        tv.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 10), 0, UiKit.dp(activity, 6));
        return tv;
    }

    private TextView label(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTextColor(UiKit.TEXT_SUB);
        tv.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 12), 0, UiKit.dp(activity, 4));
        return tv;
    }
}
