package com.duko.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * 督客 Duko 原生主界面（兼容 Android 15/16 Edge-to-Edge 与软键盘自动抬起）：
 * - 官网极客版 (direct): 聊天 | 专注(含Todo) | 终端 | 记忆 | 设置
 * - 应用商店版 (store) : 聊天 | 专注(含Todo) | 记忆 | 设置（隐藏「终端」按钮）
 */
public class MainActivity extends Activity {
    private static final class TabItem {
        final String key;
        final String label;
        final View view;
        TextView btn;

        TabItem(String key, String label, View view) {
            this.key = key;
            this.label = label;
            this.view = view;
        }
    }

    private DukoApi api;
    private LocalStore store;
    private UbuntuSandboxManager ubuntu;
    private LocalAgentEngine agentEngine;
    private FrameLayout contentBox;
    private LinearLayout navBar;
    private View divider;
    private final List<TabItem> tabs = new ArrayList<>();
    private ChatTabView chatTab;
    private FocusTodoTabView focusTodoTab;
    private TerminalTabView terminalTab;
    private HarnessTabView harnessTab;
    private SitesTabView sitesTab;
    private SettingsTabView settingsTab;
    private String activeTabKey = "";
    private OnBackInvokedCallback predictiveBackCb = null;
    private static String pendingTabOnRecreate = null;
    private static String pendingSettingsPageOnRecreate = null;

    public void recreateSmoothForTheme() {
        pendingTabOnRecreate = activeTabKey;
        pendingSettingsPageOnRecreate = settingsTab != null ? settingsTab.getCurrentPage() : null;
        recreate();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiKit.syncTheme(this);
        setTheme(UiKit.isDark() ? R.style.Theme_Duko_Dark : R.style.Theme_Duko_Light);
        super.onCreate(savedInstanceState);
        DukoLogger.init(this);
        PrivacyMasker.init(this);
        com.duko.app.phone.PrivilegedChannel.init(this);
        DukoLogger.log("APP", "MainActivity onCreate (flavor=" + BuildConfig.DUKO_FLAVOR + ", ver=" + BuildConfig.VERSION_NAME + ")");
        api = new DukoApi(this);

        if (!api.isLoggedIn()) {
            startActivity(new Intent(this, AuthActivity.class));
            finish();
            return;
        }

        store = new LocalStore(this);
        ubuntu = new UbuntuSandboxManager(this);
        agentEngine = new LocalAgentEngine(api, store, ubuntu);
        UiKit.applyActivityTheme(this, true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);

        contentBox = new FrameLayout(this);
        root.addView(contentBox, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        focusTodoTab = new FocusTodoTabView(this, api, store, BuildConfig.ENABLE_UBUNTU_SANDBOX ? ubuntu : null);
        chatTab = new ChatTabView(this, api, store, agentEngine, () -> {
            focusTodoTab.refreshTasks();
            if (sitesTab != null) sitesTab.refresh();
            if (settingsTab != null) settingsTab.refreshHomeIfVisible();
        });
        sitesTab = new SitesTabView(this, prompt -> {
            selectTab("chat");
            chatTab.sendPromptFromExternal(prompt);
        });
        settingsTab = new SettingsTabView(this, api, store, ubuntu, () -> {
            chatTab.refresh();
            if (focusTodoTab != null) focusTodoTab.refreshTasks();
            if (sitesTab != null) sitesTab.refresh();
            if (terminalTab != null) terminalTab.refreshState();
            rebuildBottomNavTabs();
        });

        if (BuildConfig.ENABLE_UBUNTU_SANDBOX) {
            terminalTab = new TerminalTabView(this, ubuntu, () -> {
                selectTab("settings");
                settingsTab.openSubPage(SettingsTabView.PAGE_SANDBOX);
            });
            harnessTab = new HarnessTabView(this, api, ubuntu);
        }

        divider = new View(this);
        divider.setBackgroundColor(UiKit.BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 1)));

        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(UiKit.SURFACE);
        navBar.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 6), UiKit.dp(this, 4), UiKit.dp(this, 10));
        rebuildBottomNavTabs();

        root.addView(navBar, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets topSafe = insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
                Insets nav = insets.getInsets(WindowInsets.Type.navigationBars());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                boolean imeOpen = ime.bottom > 0;
                v.setPadding(topSafe.left, topSafe.top, topSafe.right, Math.max(nav.bottom, ime.bottom));
                navBar.setVisibility(imeOpen ? View.GONE : View.VISIBLE);
                divider.setVisibility(imeOpen ? View.GONE : View.VISIBLE);
                if (imeOpen && chatTab != null) {
                    chatTab.scrollToBottom();
                }
                return insets;
            });
        } else {
            root.setFitsSystemWindows(true);
        }

        setContentView(root);
        String initTab = pendingTabOnRecreate;
        String initSettingsPage = pendingSettingsPageOnRecreate;
        pendingTabOnRecreate = null;
        pendingSettingsPageOnRecreate = null;
        if ((initTab == null || initTab.isEmpty()) && savedInstanceState != null) {
            initTab = savedInstanceState.getString("active_tab", "chat");
            initSettingsPage = savedInstanceState.getString("settings_page", null);
        }
        selectTab(initTab != null && !initTab.isEmpty() ? initTab : "chat");
        if (initSettingsPage != null && !initSettingsPage.isEmpty()
                && !SettingsTabView.PAGE_HOME.equals(initSettingsPage) && settingsTab != null) {
            settingsTab.openSubPageImmediate(initSettingsPage);
        }
        registerPredictiveBackIfSupported();

        if (BuildConfig.ENABLE_UBUNTU_SANDBOX) {
            if (ubuntu.hasStoragePermission()) {
                ubuntu.ensureShareDirs();
            } else {
                showStoragePermissionSheet();
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("active_tab", activeTabKey);
        if (settingsTab != null) {
            outState.putString("settings_page", settingsTab.getCurrentPage());
        }
    }

    private void showStoragePermissionSheet() {
        FrameLayout decor = (FrameLayout) getWindow().getDecorView();
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(UiKit.SCRIM);
        overlay.setAlpha(0f);
        overlay.animate().alpha(1f).setDuration(180).start();
        overlay.setClickable(true);
        Runnable dismiss = () -> overlay.animate().alpha(0f).setDuration(150).withEndAction(() -> decor.removeView(overlay)).start();
        overlay.setOnClickListener(v -> dismiss.run());

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(UiKit.SURFACE);
        float r = UiKit.dp(this, 24);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        sheet.setPadding(UiKit.dp(this, 22), UiKit.dp(this, 12), UiKit.dp(this, 22), UiKit.dp(this, 28));
        sheet.setClickable(true);

        View handle = new View(this);
        handle.setBackground(UiKit.roundBg(this, UiKit.BORDER, 4, 0));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(UiKit.dp(this, 40), UiKit.dp(this, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = UiKit.dp(this, 16);
        sheet.addView(handle, hLp);

        TextView badge = UiKit.chip(this, "共享目录挂载", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.bottomMargin = UiKit.dp(this, 10);
        sheet.addView(badge, bLp);

        TextView titleTv = new TextView(this);
        titleTv.setText("开启手机共享文件夹");
        titleTv.setTextSize(19);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(UiKit.TEXT);
        sheet.addView(titleTv);

        TextView descTv = new TextView(this);
        descTv.setText("授予「所有文件访问权限」后，督客将自动在手机内部存储创建 /storage/emulated/0/DukoShare（含文档、表格、图片、代码等分类）并挂载到 Ubuntu 沙箱，与手机文件管理器实时双向互通。");
        descTv.setTextSize(13.5f);
        descTv.setLineSpacing(UiKit.dp(this, 4), 1f);
        descTv.setTextColor(UiKit.TEXT_SUB);
        descTv.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 18));
        sheet.addView(descTv);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button laterBtn = UiKit.secondaryButton(this, "稍后再说");
        laterBtn.setOnClickListener(v -> dismiss.run());
        Button allowBtn = UiKit.primaryButton(this, "立即授权");
        allowBtn.setOnClickListener(v -> {
            dismiss.run();
            UbuntuSandboxManager.requestStoragePermission(this);
        });
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, UiKit.dp(this, 44), 1f);
        lLp.rightMargin = UiKit.dp(this, 10);
        btnRow.addView(laterBtn, lLp);
        btnRow.addView(allowBtn, new LinearLayout.LayoutParams(0, UiKit.dp(this, 44), 1.3f));
        sheet.addView(btnRow);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        sLp.gravity = Gravity.BOTTOM;
        overlay.addView(sheet, sLp);
        decor.addView(overlay, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        sheet.setTranslationY(UiKit.dp(this, 280));
        sheet.animate().translationY(0).setDuration(220).start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (focusTodoTab != null && focusTodoTab.handleActivityResult(requestCode, resultCode, data)) {
            return;
        }
        if (chatTab != null) {
            chatTab.handleActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (BuildConfig.ENABLE_UBUNTU_SANDBOX && ubuntu != null) {
            ubuntu.ensureShareDirs();
        }
        if (settingsTab != null) {
            settingsTab.refreshIfSandboxPage();
            settingsTab.refreshIfAgentPage();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 2101) {
            boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (granted) {
                if (settingsTab != null) settingsTab.onNotificationsPermissionGranted();
            } else {
                android.widget.Toast.makeText(
                    this,
                    "未授予通知权限，无法在通知栏直接输入无线调试配对码",
                    android.widget.Toast.LENGTH_LONG
                ).show();
            }
        }
    }

    private void registerPredictiveBackIfSupported() {
        if (Build.VERSION.SDK_INT >= 33) {
            predictiveBackCb = this::handleBackNavigation;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                predictiveBackCb
            );
        }
    }

    private void handleBackNavigation() {
        if (chatTab != null && chatTab.dismissSheetIfOpen()) {
            return;
        }
        if ("focus".equals(activeTabKey) && focusTodoTab != null && focusTodoTab.dismissOverlayIfOpen()) {
            return;
        }
        if ("sites".equals(activeTabKey) && sitesTab != null && sitesTab.handleBack()) {
            return;
        }
        if ("harness".equals(activeTabKey) && harnessTab != null && harnessTab.handleBack()) {
            return;
        }
        if ("settings".equals(activeTabKey) && settingsTab != null && settingsTab.handleBack()) {
            return;
        }
        if (!"chat".equals(activeTabKey)) {
            selectTab("chat");
            return;
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        if (harnessTab != null) harnessTab.destroy();
        if (Build.VERSION.SDK_INT >= 33 && predictiveBackCb != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(predictiveBackCb); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        handleBackNavigation();
    }

    private void rebuildBottomNavTabs() {
        tabs.clear();
        navBar.removeAllViews();
        tabs.add(new TabItem("chat", "聊天", chatTab));
        tabs.add(new TabItem("focus", "专注", focusTodoTab));
        if (BuildConfig.ENABLE_UBUNTU_SANDBOX && api.isGeekMode() && terminalTab != null) {
            tabs.add(new TabItem("terminal", "终端", terminalTab));
            if (ubuntu.isToolInstalled("dsh") && harnessTab != null) {
                tabs.add(new TabItem("harness", "Harness", harnessTab));
            }
        }
        tabs.add(new TabItem("sites", "站点", sitesTab));
        tabs.add(new TabItem("settings", "设置", settingsTab));

        boolean compact = tabs.size() >= 6;
        for (TabItem item : tabs) {
            TextView tv = new TextView(this);
            tv.setText(item.label);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(compact ? 11.5f : 13f);
            tv.setSingleLine(true);
            tv.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 10));
            UiKit.attachPressAnim(tv, 0.91f);
            tv.setOnClickListener(v -> {
                UiKit.pulsePop(v, !item.key.equals(activeTabKey));
                selectTab(item.key);
            });
            item.btn = tv;
            LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            navLp.leftMargin = UiKit.dp(this, 2);
            navLp.rightMargin = UiKit.dp(this, 2);
            navBar.addView(tv, navLp);
        }
        if (!activeTabKey.isEmpty()) {
            updateTabHighlightOnly(activeTabKey);
        }
    }

    private void updateTabHighlightOnly(String key) {
        for (TabItem item : tabs) {
            boolean active = item.key.equals(key);
            if (active) {
                item.btn.setTextColor(UiKit.ACCENT);
                item.btn.setTypeface(Typeface.DEFAULT_BOLD);
                item.btn.setBackground(UiKit.interactiveBg(this, UiKit.ACCENT_SOFT, 14, 0, false));
            } else {
                item.btn.setTextColor(UiKit.TEXT_SUB);
                item.btn.setTypeface(Typeface.DEFAULT);
                item.btn.setBackgroundColor(Color.TRANSPARENT);
            }
        }
    }

    private int indexOfTab(String key) {
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).key.equals(key)) return i;
        }
        return 0;
    }

    private void selectTab(String key) {
        boolean changed = !key.equals(activeTabKey);
        int oldIdx = activeTabKey.isEmpty() ? -1 : indexOfTab(activeTabKey);
        int newIdx = indexOfTab(key);
        if (changed) DukoLogger.log("TAB", "Switch tab -> " + key);
        activeTabKey = key;
        contentBox.removeAllViews();
        for (TabItem item : tabs) {
            boolean active = item.key.equals(key);
            if (active) {
                contentBox.addView(item.view, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                ));
                if (changed && oldIdx >= 0) {
                    int dir = newIdx >= oldIdx ? 1 : -1;
                    item.view.setAlpha(0f);
                    item.view.setTranslationX(UiKit.dp(this, 16 * dir));
                    item.view.setTranslationY(0f);
                    item.view.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(190)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
                }
                item.btn.setTextColor(UiKit.ACCENT);
                item.btn.setTypeface(Typeface.DEFAULT_BOLD);
                item.btn.setBackground(UiKit.interactiveBg(this, UiKit.ACCENT_SOFT, 14, 0, false));
                if ("focus".equals(key)) focusTodoTab.refreshTasks();
                if ("sites".equals(key)) sitesTab.refresh();
                if ("harness".equals(key) && harnessTab != null) harnessTab.onTabOpened();
                if ("settings".equals(key)) settingsTab.refreshHomeIfVisible();
                if ("terminal".equals(key) && terminalTab != null) terminalTab.refreshState();
            } else {
                item.btn.setTextColor(UiKit.TEXT_SUB);
                item.btn.setTypeface(Typeface.DEFAULT);
                item.btn.setBackgroundColor(Color.TRANSPARENT);
            }
        }
    }
}
