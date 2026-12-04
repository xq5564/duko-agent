package com.duko.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * 督客 Duko 首次使用引导流：
 * Step 0：基础权限申请（内部存储、图片、日程、闹钟、日历、短信，逐项说明用途）
 * Step 1：可选权限（悬浮窗、无障碍全自动操作、获取屏幕内容）
 * Step 2：配置模型 API
 * Step 3：初始化本地沙箱（Direct 版）
 * Step 4：督可欢迎界面 -> 进入主界面并主动发送欢迎语 + 日历/短信摘要
 */
public class OnboardingActivity extends Activity {
    private static final int REQ_CORE_PERMS = 4101;
    private static final int REQ_SCREEN_CAPTURE = 4102;

    private DukoApi api;
    private UbuntuSandboxManager ubuntu;
    private FrameLayout contentHost;
    private int currentStep = 0; // 0=基础权限, 1=可选权限, 2=配置模型, 3=初始化沙箱, 4=欢迎界面
    private boolean screenCaptureGranted = false;
    private boolean sandboxInitStarted = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiKit.syncTheme(this);
        setTheme(UiKit.isDark() ? R.style.Theme_Duko_Dark : R.style.Theme_Duko_Light);
        super.onCreate(savedInstanceState);
        api = new DukoApi(this);
        ubuntu = new UbuntuSandboxManager(this);
        UiKit.applyActivityTheme(this, false);

        contentHost = new FrameLayout(this);
        contentHost.setBackgroundColor(UiKit.BG);
        if (Build.VERSION.SDK_INT >= 30) {
            contentHost.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets sys = insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
                Insets nav = insets.getInsets(WindowInsets.Type.navigationBars());
                v.setPadding(sys.left, sys.top, sys.right, nav.bottom);
                return insets;
            });
        } else {
            contentHost.setFitsSystemWindows(true);
        }
        setContentView(contentHost);
        renderStep(0, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (currentStep == 0 || currentStep == 1) {
            renderStep(currentStep, false);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CORE_PERMS) {
            renderStep(currentStep, false);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SCREEN_CAPTURE) {
            if (resultCode == RESULT_OK) {
                screenCaptureGranted = true;
                Toast.makeText(this, "已获取屏幕内容权限 ✓", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "未开启屏幕内容权限，后续可随时开启", Toast.LENGTH_SHORT).show();
            }
            renderStep(currentStep, false);
        }
    }

    private void renderStep(int step, boolean animate) {
        if (step == 3 && !BuildConfig.ENABLE_UBUNTU_SANDBOX) {
            step = 4;
        }
        currentStep = step;
        contentHost.removeAllViews();

        View page;
        if (step == 0) page = buildCorePermissionsPage();
        else if (step == 1) page = buildOptionalPermissionsPage();
        else if (step == 2) page = buildModelSetupPage();
        else if (step == 3) page = buildSandboxInitPage();
        else page = buildWelcomePage();

        contentHost.addView(page, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        if (animate) {
            page.setAlpha(0f);
            page.setTranslationX(UiKit.dp(this, 36));
            page.animate().alpha(1f).translationX(0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private View buildStepIndicator(int activeIdx) {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = BuildConfig.ENABLE_UBUNTU_SANDBOX
            ? new String[]{"1. 基础权限", "2. 可选权限", "3. 模型 API", "4. 沙箱", "5. 欢迎"}
            : new String[]{"1. 基础权限", "2. 可选权限", "3. 模型 API", "4. 欢迎"};
        int mappedIdx = (!BuildConfig.ENABLE_UBUNTU_SANDBOX && activeIdx >= 4) ? 3 : activeIdx;
        for (int i = 0; i < names.length; i++) {
            boolean active = (i == mappedIdx);
            boolean done = (i < mappedIdx);
            TextView chip = UiKit.chip(
                this,
                (done ? "✓ " : "") + names[i],
                active ? UiKit.ACCENT_SOFT : (done ? UiKit.GOOD_SOFT : UiKit.SURFACE_SOFT),
                active ? UiKit.ACCENT : (done ? UiKit.GOOD : UiKit.TEXT_MUTED)
            );
            chip.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            if (i < names.length - 1) lp.rightMargin = UiKit.dp(this, 6);
            row.addView(chip, lp);
        }
        hsv.addView(row);
        return hsv;
    }

    // ==================== Step 0: 基础权限申请 ====================
    private View buildCorePermissionsPage() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 16));

        body.addView(buildStepIndicator(0));

        TextView title = new TextView(this);
        title.setText("申请基础权限");
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        title.setPadding(0, UiKit.dp(this, 16), 0, UiKit.dp(this, 4));
        body.addView(title);

        TextView sub = new TextView(this);
        sub.setText("用于日常日程提醒、本地内容分析与文件存取，所有数据仅在你的手机本地处理。");
        sub.setTextSize(13);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setPadding(0, 0, 0, UiKit.dp(this, 16));
        body.addView(sub);

        // 1. 内部存储权限
        body.addView(permissionCard(
            "📁", "内部存储权限",
            "用于读写共享目录 DukoShare 中的文档、表格、图片与生成文件，方便与手机文件管理器互通。",
            hasStoragePermission(),
            this::requestStoragePermission
        ));

        // 2. 图片权限
        body.addView(permissionCard(
            "🖼️", "图片与相册权限",
            "用于在聊天中读取相册图片、识图解析题目与文档截图，辅助分析内容。",
            hasImagePermission(),
            () -> requestRuntimePerms(getImagePerm())
        ));

        // 3. 日程权限
        body.addView(permissionCard(
            "📋", "日程权限",
            "用于分析你的日常安排与待办计划，结合番茄专注自动给出合理的日程提示。",
            hasCalendarPermission(),
            () -> requestRuntimePerms(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        ));

        // 4. 闹钟权限
        body.addView(permissionCard(
            "⏰", "闹钟与提醒权限",
            "用于番茄钟计时结束、重要日程到期与定时提醒的准时触发与通知提示。",
            hasAlarmAndNotifyPermission(),
            this::requestAlarmAndNotifyPermission
        ));

        // 5. 日历权限
        body.addView(permissionCard(
            "📅", "日历权限",
            "用于同步读取与写入系统日历事件，帮助你检测日程冲突并提前提醒。",
            hasCalendarPermission(),
            () -> requestRuntimePerms(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        ));

        // 6. 短信权限
        body.addView(permissionCard(
            "💬", "短信权限",
            "用于在本地自动识别行程通知、取件码、账单与提醒类短信内容，辅助生成日程提示（绝不上传）。",
            hasSmsPermission(),
            () -> requestRuntimePerms(Manifest.permission.READ_SMS)
        ));

        scroll.addView(body);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // 底部固定操作栏
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(UiKit.SURFACE);
        bottomBar.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 12), UiKit.dp(this, 20), UiKit.dp(this, 16));

        Button batchBtn = UiKit.primaryButton(this, "一键申请以上基础权限");
        batchBtn.setOnClickListener(v -> requestAllCorePermissions());
        bottomBar.addView(batchBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 44)
        ));

        Button nextBtn = UiKit.secondaryButton(this, "下一步：可选权限 →");
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 42)
        );
        nLp.topMargin = UiKit.dp(this, 8);
        nextBtn.setOnClickListener(v -> renderStep(1, true));
        bottomBar.addView(nextBtn, nLp);

        outer.addView(bottomBar, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        return outer;
    }

    // ==================== Step 1: 可选权限 ====================
    private View buildOptionalPermissionsPage() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 16));

        body.addView(buildStepIndicator(1));

        TextView title = new TextView(this);
        title.setText("可选进阶权限");
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        title.setPadding(0, UiKit.dp(this, 16), 0, UiKit.dp(this, 4));
        body.addView(title);

        TextView sub = new TextView(this);
        sub.setText("以下为可选能力，用于解锁全自动操作与跨应用智能辅助；暂不开启也不影响正常使用。");
        sub.setTextSize(13);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setPadding(0, 0, 0, UiKit.dp(this, 16));
        body.addView(sub);

        // 1. 悬浮窗权限
        body.addView(permissionCard(
            "🪟", "悬浮窗权限（可选）",
            "允许督可在其他应用上方显示快捷悬浮入口与番茄专注计时，随时一键唤起助手。",
            hasOverlayPermission(),
            this::requestOverlayPermission
        ));

        // 2. 无障碍权限（全自动操作）
        body.addView(permissionCard(
            "🤖", "无障碍权限 · 全自动操作（可选）",
            "开启后允许督可模拟点击、滑动与输入，帮你跨应用自动完成重复性操作流程。",
            isAccessibilityEnabled(),
            this::openAccessibilitySettings
        ));

        // 3. 获取屏幕内容权限
        body.addView(permissionCard(
            "📱", "获取屏幕内容权限（可选）",
            "允许督可实时理解当前屏幕界面内容，帮你提炼页面重点、识别信息并给出操作建议。",
            screenCaptureGranted,
            this::requestScreenCapturePermission
        ));

        scroll.addView(body);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(UiKit.SURFACE);
        bottomBar.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 12), UiKit.dp(this, 20), UiKit.dp(this, 16));

        Button nextBtn = UiKit.primaryButton(this, "下一步：配置模型 API →");
        nextBtn.setOnClickListener(v -> renderStep(2, true));
        bottomBar.addView(nextBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 46)
        ));

        TextView backTv = new TextView(this);
        backTv.setText("← 返回上一步");
        backTv.setTextSize(13);
        backTv.setTextColor(UiKit.TEXT_MUTED);
        backTv.setGravity(Gravity.CENTER);
        backTv.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 2));
        backTv.setOnClickListener(v -> renderStep(0, true));
        bottomBar.addView(backTv);

        outer.addView(bottomBar, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        return outer;
    }

    // ==================== Step 2: 配置模型 API ====================
    private View buildModelSetupPage() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 16));

        body.addView(buildStepIndicator(2));

        TextView title = new TextView(this);
        title.setText("配置模型 API");
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        title.setPadding(0, UiKit.dp(this, 16), 0, UiKit.dp(this, 4));
        body.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机直连你的大模型 API（密钥仅存在本机），让督可拥有强大的理解与日程分析能力。");
        sub.setTextSize(13);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setPadding(0, 0, 0, UiKit.dp(this, 16));
        body.addView(sub);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackground(UiKit.roundBg(this, UiKit.SURFACE, 18, UiKit.BORDER));
        form.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 16), UiKit.dp(this, 16), UiKit.dp(this, 16));

        final String[] providerHolder = {api.getAiProvider()};
        EditText keyEt = UiKit.input(this, "输入 API Key (sk-...)");
        keyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyEt.setText(api.getAiApiKey());

        EditText urlEt = UiKit.input(this, "https://api.deepseek.com/v1");
        urlEt.setText(api.getAiBaseUrl());

        EditText modelEt = UiKit.input(this, "如 deepseek-chat / gpt-4o");
        modelEt.setText(api.getAiModel());

        // 快捷厂商预设
        HorizontalScrollView presetScroll = new HorizontalScrollView(this);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] presets = {
            {"deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"},
            {"openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"},
            {"siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-72B-Instruct"},
            {"custom", "自定义", "", ""}
        };
        for (String[] p : presets) {
            TextView chip = UiKit.chip(this, p[1], UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
            chip.setOnClickListener(v -> {
                providerHolder[0] = p[0];
                if (!p[2].isEmpty()) urlEt.setText(p[2]);
                if (!p[3].isEmpty()) modelEt.setText(p[3]);
                Toast.makeText(this, "已填入 " + p[1] + " 预设", Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.rightMargin = UiKit.dp(this, 8);
            presetRow.addView(chip, lp);
        }
        presetScroll.addView(presetRow);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        psLp.bottomMargin = UiKit.dp(this, 12);
        form.addView(presetScroll, psLp);

        form.addView(fieldLabel("API Key"));
        form.addView(keyEt, fieldParams());

        form.addView(fieldLabel("Base URL"));
        form.addView(urlEt, fieldParams());

        form.addView(fieldLabel("模型名称"));
        LinearLayout modelRow = new LinearLayout(this);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mEtLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mEtLp.rightMargin = UiKit.dp(this, 8);
        modelRow.addView(modelEt, mEtLp);

        Button fetchBtn = UiKit.secondaryButton(this, "拉取模型");
        fetchBtn.setOnClickListener(v -> {
            String k = keyEt.getText().toString().trim();
            String u = urlEt.getText().toString().trim();
            if (k.isEmpty() || u.isEmpty()) {
                Toast.makeText(this, "请先填写 API Key 与 Base URL", Toast.LENGTH_SHORT).show();
                return;
            }
            fetchBtn.setEnabled(false);
            fetchBtn.setText("拉取中...");
            new Thread(() -> {
                try {
                    List<String> models = api.fetchRemoteModels(u, k);
                    runOnUiThread(() -> {
                        fetchBtn.setEnabled(true);
                        fetchBtn.setText("拉取模型");
                        if (models.isEmpty()) {
                            Toast.makeText(this, "未拉取到可用模型，请手动填写名称", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String[] arr = models.toArray(new String[0]);
                        new AlertDialog.Builder(this)
                            .setTitle("选择模型（共 " + arr.length + " 个）")
                            .setItems(arr, (d, which) -> modelEt.setText(arr[which]))
                            .show();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        fetchBtn.setEnabled(true);
                        fetchBtn.setText("拉取模型");
                        Toast.makeText(this, "拉取失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }).start();
        });
        modelRow.addView(fetchBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 42)));
        form.addView(modelRow);

        body.addView(form);
        scroll.addView(body);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(UiKit.SURFACE);
        bottomBar.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 12), UiKit.dp(this, 20), UiKit.dp(this, 16));

        Button saveNextBtn = UiKit.primaryButton(this, BuildConfig.ENABLE_UBUNTU_SANDBOX ? "保存配置并初始化沙箱 →" : "保存配置并进入欢迎页 →");
        saveNextBtn.setOnClickListener(v -> {
            String k = keyEt.getText().toString().trim();
            String u = urlEt.getText().toString().trim();
            String m = modelEt.getText().toString().trim();
            if (!k.isEmpty() && !u.isEmpty() && !m.isEmpty()) {
                api.saveLocalAiConfig(providerHolder[0], k, u, m);
                Toast.makeText(this, "模型配置已保存 ✓", Toast.LENGTH_SHORT).show();
            }
            renderStep(3, true);
        });
        bottomBar.addView(saveNextBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 46)
        ));

        TextView skipTv = new TextView(this);
        skipTv.setText("稍后在设置中配置，先跳过 →");
        skipTv.setTextSize(13);
        skipTv.setTextColor(UiKit.TEXT_MUTED);
        skipTv.setGravity(Gravity.CENTER);
        skipTv.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 2));
        skipTv.setOnClickListener(v -> renderStep(3, true));
        bottomBar.addView(skipTv);

        outer.addView(bottomBar, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        return outer;
    }

    // ==================== Step 3: 初始化沙箱界面 ====================
    private View buildSandboxInitPage() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20), UiKit.dp(this, 20));

        outer.addView(buildStepIndicator(3));

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        center.setPadding(0, UiKit.dp(this, 28), 0, UiKit.dp(this, 16));

        ImageView mascot = new ImageView(this);
        mascot.setImageResource(R.drawable.mascot_welcome);
        mascot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        center.addView(mascot, new LinearLayout.LayoutParams(UiKit.dp(this, 128), UiKit.dp(this, 128)));

        boolean alreadyDeployed = ubuntu.isDeployed();
        TextView titleTv = new TextView(this);
        titleTv.setText(alreadyDeployed ? "本地沙箱已就绪 ✓" : "沙箱正在初始化...");
        titleTv.setTextSize(22);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(alreadyDeployed ? UiKit.GOOD : UiKit.TEXT);
        titleTv.setPadding(0, UiKit.dp(this, 14), 0, UiKit.dp(this, 6));
        center.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText(alreadyDeployed
            ? "Ubuntu 24.04 ARM64 本地运行环境已准备完毕，点击下方即可进入欢迎界面。"
            : "正在为你自动部署手机本地 Ubuntu 24.04 运行环境（约 29MB），首次初始化约需 15～30 秒...");
        subTv.setTextSize(13);
        subTv.setTextColor(UiKit.TEXT_SUB);
        subTv.setGravity(Gravity.CENTER);
        center.addView(subTv);
        outer.addView(center);

        ScrollView logScroll = new ScrollView(this);
        logScroll.setBackground(UiKit.roundBg(this, UiKit.TERM_BG, 14, 0));
        logScroll.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 10));
        TextView logTv = new TextView(this);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(11.5f);
        logTv.setTextColor(UiKit.TERM_TEXT);
        logTv.setText(alreadyDeployed ? "[OK] 检测到本地 Ubuntu 24.04 沙箱已就绪！" : "[Duko] 正在准备下载与解压本地沙箱...");
        logScroll.addView(logTv);
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lsLp.bottomMargin = UiKit.dp(this, 16);
        outer.addView(logScroll, lsLp);

        Button nextBtn = UiKit.primaryButton(this, alreadyDeployed ? "下一步：进入欢迎界面 →" : "后台初始化，先进入欢迎界面 →");
        nextBtn.setOnClickListener(v -> renderStep(4, true));
        outer.addView(nextBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 46)
        ));

        if (!alreadyDeployed && !sandboxInitStarted) {
            sandboxInitStarted = true;
            StringBuilder buf = new StringBuilder();
            UbuntuSandboxManager.LineLogger logger = line -> runOnUiThread(() -> {
                buf.append(line).append("\n");
                if (buf.length() > 12000) buf.delete(0, buf.length() - 9000);
                logTv.setText(buf.toString());
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            });
            new Thread(() -> {
                try {
                    String url = UbuntuSandboxManager.DEFAULT_ROOTFS_URL;
                    try {
                        JSONObject rel = api.getRootfsManifest();
                        if (!rel.optString("download_url").isEmpty()) url = rel.optString("download_url");
                    } catch (Exception ignored) {}
                    ubuntu.deployUbuntu(url, logger);
                    runOnUiThread(() -> {
                        if (currentStep == 3) {
                            titleTv.setText("本地沙箱初始化完成 ✓");
                            titleTv.setTextColor(UiKit.GOOD);
                            subTv.setText("Ubuntu 24.04 本地沙箱已就绪，即将进入欢迎界面！");
                            nextBtn.setText("下一步：进入欢迎界面 →");
                            nextBtn.postDelayed(() -> {
                                if (currentStep == 3 && !isFinishing()) renderStep(4, true);
                            }, 900);
                        }
                    });
                } catch (Exception e) {
                    logger.onLine("[Warn] 初始化未完成: " + e.getMessage());
                    runOnUiThread(() -> {
                        if (currentStep == 3) {
                            titleTv.setText("初始化暂未完成");
                            subTv.setText("你可先进入欢迎界面，后续随时可在「设置 → 本地沙箱」一键重试。");
                        }
                    });
                }
            }).start();
        }
        return outer;
    }

    private TextView fieldLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(UiKit.TEXT_SUB);
        tv.setPadding(UiKit.dp(this, 2), UiKit.dp(this, 8), 0, UiKit.dp(this, 4));
        return tv;
    }

    private LinearLayout.LayoutParams fieldParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = UiKit.dp(this, 6);
        return lp;
    }

    // ==================== Step 4: 欢迎界面 ====================
    private View buildWelcomePage() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        outer.setPadding(UiKit.dp(this, 24), UiKit.dp(this, 28), UiKit.dp(this, 24), UiKit.dp(this, 28));

        outer.addView(buildStepIndicator(4));

        outer.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 0.5f));

        ImageView mascot = new ImageView(this);
        mascot.setImageResource(R.drawable.mascot_welcome);
        mascot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        outer.addView(mascot, new LinearLayout.LayoutParams(UiKit.dp(this, 164), UiKit.dp(this, 164)));
        mascot.setScaleX(0.82f);
        mascot.setScaleY(0.82f);
        mascot.animate().scaleX(1f).scaleY(1f).setDuration(480).setInterpolator(new OvershootInterpolator(1.1f)).start();

        TextView title = new TextView(this);
        title.setText("欢迎使用 Duko Agent");
        title.setTextSize(25);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, UiKit.dp(this, 18), 0, UiKit.dp(this, 6));
        outer.addView(title);

        TextView sub = new TextView(this);
        sub.setText("嗨，我是督可！一切已经准备就绪，\n现在就开始你的高效智能日常吧。");
        sub.setTextSize(14);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(UiKit.dp(this, 3), 1f);
        sub.setPadding(0, 0, 0, UiKit.dp(this, 24));
        outer.addView(sub);

        LinearLayout featCard = new LinearLayout(this);
        featCard.setOrientation(LinearLayout.VERTICAL);
        featCard.setBackground(UiKit.roundBg(this, UiKit.SURFACE, 18, UiKit.BORDER));
        featCard.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 16), UiKit.dp(this, 18), UiKit.dp(this, 16));
        String[][] feats = {
            {"💬  智能对话与多会话管理", "手机直连大模型，支持拍照识图、文档分析与会话摘要"},
            {"🍅  专注番茄钟与日程待办", "一键拆分学习工作任务，结合日程提醒帮你稳步推进"},
            {"🌐  一句话生成专属工具站", "随时让督可制作背单词、刷题或效率小网页，离线可用"}
        };
        for (int i = 0; i < feats.length; i++) {
            TextView ft = new TextView(this);
            ft.setText(feats[i][0]);
            ft.setTextSize(14);
            ft.setTypeface(Typeface.DEFAULT_BOLD);
            ft.setTextColor(UiKit.TEXT);
            if (i > 0) ft.setPadding(0, UiKit.dp(this, 10), 0, 0);
            featCard.addView(ft);

            TextView fd = new TextView(this);
            fd.setText(feats[i][1]);
            fd.setTextSize(12);
            fd.setTextColor(UiKit.TEXT_SUB);
            fd.setPadding(UiKit.dp(this, 2), UiKit.dp(this, 2), 0, 0);
            featCard.addView(fd);
        }
        outer.addView(featCard, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        outer.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        Button startBtn = UiKit.primaryButton(this, "开启督可之旅 →");
        startBtn.setOnClickListener(v -> {
            api.setOnboardingDone(true);
            api.setPendingFirstGreeting(true);
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
            finish();
        });
        outer.addView(startBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 48)
        ));
        return outer;
    }

    private LinearLayout permissionCard(String icon, String name, String purpose, boolean granted, Runnable onGrant) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.roundBg(
            this,
            granted ? UiKit.GOOD_SOFT : UiKit.SURFACE,
            16,
            granted ? UiKit.GOOD : UiKit.BORDER
        ));
        card.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 12), UiKit.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = UiKit.dp(this, 10);
        card.setLayoutParams(lp);

        TextView ic = new TextView(this);
        ic.setText(icon);
        ic.setTextSize(20);
        ic.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(UiKit.dp(this, 34), UiKit.dp(this, 34));
        icLp.rightMargin = UiKit.dp(this, 10);
        card.addView(ic, icLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(name);
        t1.setTextSize(14.5f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(UiKit.TEXT);
        col.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(purpose);
        t2.setTextSize(11.8f);
        t2.setTextColor(UiKit.TEXT_SUB);
        t2.setPadding(0, UiKit.dp(this, 3), UiKit.dp(this, 8), 0);
        col.addView(t2);
        card.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView actionChip = UiKit.chip(
            this,
            granted ? "✓ 已授权" : "去授权",
            granted ? UiKit.GOOD : UiKit.ACCENT_SOFT,
            granted ? Color.WHITE : UiKit.ACCENT
        );
        actionChip.setTypeface(Typeface.DEFAULT_BOLD);
        if (!granted) {
            actionChip.setOnClickListener(v -> onGrant.run());
        }
        card.addView(actionChip);
        return card;
    }

    // ==================== 权限检查与申请辅助 ====================
    private String getImagePerm() {
        return Build.VERSION.SDK_INT >= 33
            ? Manifest.permission.READ_MEDIA_IMAGES
            : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager() || BuildConfig.DUKO_FLAVOR.equals("store");
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasImagePermission() {
        return checkSelfPermission(getImagePerm()) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasCalendarPermission() {
        return checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasSmsPermission() {
        return checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasAlarmAndNotifyPermission() {
        boolean notifyOk = Build.VERSION.SDK_INT < 33
            || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean alarmOk = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            alarmOk = (am == null || am.canScheduleExactAlarms());
        }
        return notifyOk && alarmOk;
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
    }

    private boolean isAccessibilityEnabled() {
        try {
            int enabled = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (enabled != 1) return false;
            String services = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return !TextUtils.isEmpty(services) && services.contains(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private void requestRuntimePerms(String... perms) {
        List<String> needed = new ArrayList<>();
        for (String p : perms) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                needed.add(p);
            }
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), REQ_CORE_PERMS);
        }
    }

    private void requestAllCorePermissions() {
        List<String> batch = new ArrayList<>();
        String imgPerm = getImagePerm();
        if (checkSelfPermission(imgPerm) != PackageManager.PERMISSION_GRANTED) batch.add(imgPerm);
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) batch.add(Manifest.permission.READ_CALENDAR);
        if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) batch.add(Manifest.permission.WRITE_CALENDAR);
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) batch.add(Manifest.permission.READ_SMS);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            batch.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!batch.isEmpty()) {
            requestPermissions(batch.toArray(new String[0]), REQ_CORE_PERMS);
        } else if (!hasStoragePermission()) {
            requestStoragePermission();
        } else if (!hasAlarmAndNotifyPermission()) {
            requestAlarmAndNotifyPermission();
        } else {
            Toast.makeText(this, "基础权限均已授权 ✓", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && BuildConfig.ENABLE_UBUNTU_SANDBOX) {
            UbuntuSandboxManager.requestStoragePermission(this);
        } else {
            requestRuntimePerms(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
    }

    private void requestAlarmAndNotifyPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestRuntimePerms(Manifest.permission.POST_NOTIFICATIONS);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(this, "请在系统设置中开启精确闹钟权限", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(this, "无法打开悬浮窗设置页面", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, "请在无障碍设置中按需开启辅助服务", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "无法打开系统无障碍设置", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestScreenCapturePermission() {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm != null) {
                startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN_CAPTURE);
            }
        } catch (Exception e) {
            Toast.makeText(this, "当前设备不支持屏幕内容捕获授权", Toast.LENGTH_SHORT).show();
        }
    }
}
