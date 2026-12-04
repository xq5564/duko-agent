package com.duko.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class AuthActivity extends Activity {
    private DukoApi api;
    private CountDownTimer timer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiKit.syncTheme(this);
        setTheme(UiKit.isDark() ? R.style.Theme_Duko_Dark : R.style.Theme_Duko_Light);
        super.onCreate(savedInstanceState);
        api = new DukoApi(this);
        UiKit.applyActivityTheme(this, false);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiKit.BG);
        scroll.setFillViewport(true);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(
                    android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.displayCutout()
                );
                android.graphics.Insets nav = insets.getInsets(android.view.WindowInsets.Type.navigationBars());
                android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
                v.setPadding(sys.left, sys.top, sys.right, Math.max(nav.bottom, ime.bottom));
                return insets;
            });
        } else {
            scroll.setFitsSystemWindows(true);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(UiKit.dp(this, 24), UiKit.dp(this, 44), UiKit.dp(this, 24), UiKit.dp(this, 32));

        ImageView mascot = new ImageView(this);
        mascot.setImageResource(R.drawable.mascot_welcome);
        LinearLayout.LayoutParams imgLp = new LinearLayout.LayoutParams(UiKit.dp(this, 152), UiKit.dp(this, 152));
        root.addView(mascot, imgLp);

        TextView title = new TextView(this);
        title.setText("欢迎来到督客 Duko");
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        title.setPadding(0, UiKit.dp(this, 12), 0, UiKit.dp(this, 4));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("首次使用请通过邮箱验证注册或登录账号");
        sub.setTextSize(13);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setPadding(0, 0, 0, UiKit.dp(this, 24));
        root.addView(sub);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(this, UiKit.SURFACE, 20, UiKit.BORDER));
        card.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 22), UiKit.dp(this, 20), UiKit.dp(this, 22));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        root.addView(card, cardLp);

        EditText emailEt = UiKit.input(this, "输入你的邮箱地址");
        emailEt.setInputType(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        card.addView(emailEt, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout codeRow = new LinearLayout(this);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams codeRowLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        codeRowLp.topMargin = UiKit.dp(this, 12);
        card.addView(codeRow, codeRowLp);

        EditText codeEt = UiKit.input(this, "6 位邮箱验证码");
        codeEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        codeLp.rightMargin = UiKit.dp(this, 10);
        codeRow.addView(codeEt, codeLp);

        Button sendBtn = UiKit.secondaryButton(this, "获取验证码");
        codeRow.addView(sendBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 44)));

        EditText nameEt = UiKit.input(this, "你的昵称（新用户选填）");
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nameLp.topMargin = UiKit.dp(this, 12);
        card.addView(nameEt, nameLp);

        TextView hintTv = new TextView(this);
        hintTv.setText("验证码将发送至你的邮箱，5 分钟内有效");
        hintTv.setTextSize(12);
        hintTv.setTextColor(UiKit.TEXT_MUTED);
        hintTv.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 10), 0, UiKit.dp(this, 12));
        card.addView(hintTv);

        // 隐私政策与用户协议勾选栏（注册/登录前必选）
        LinearLayout privacyRow = new LinearLayout(this);
        privacyRow.setOrientation(LinearLayout.HORIZONTAL);
        privacyRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        prLp.bottomMargin = UiKit.dp(this, 14);

        CheckBox privacyCb = new CheckBox(this);
        privacyCb.setChecked(api.isPrivacyAgreed());
        privacyRow.addView(privacyCb);

        TextView privacyTv = new TextView(this);
        privacyTv.setText("我已阅读并同意《督客 Duko 隐私政策》与《用户服务协议》");
        privacyTv.setTextSize(12.5f);
        privacyTv.setTextColor(UiKit.TEXT_SUB);
        privacyTv.setOnClickListener(v -> showPrivacyDialog(privacyCb));
        privacyRow.addView(privacyTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(privacyRow, prLp);

        Button submitBtn = UiKit.primaryButton(this, "验证并进入督客");
        card.addView(submitBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 46)));

        sendBtn.setOnClickListener(v -> {
            if (!privacyCb.isChecked()) {
                privacyRow.animate().translationX(UiKit.dp(this, 6)).setDuration(60)
                    .withEndAction(() -> privacyRow.animate().translationX(0f).setDuration(60).start()).start();
                Toast.makeText(this, "请先阅读并勾选同意隐私政策与用户服务协议", Toast.LENGTH_SHORT).show();
                return;
            }
            String email = emailEt.getText().toString().trim();
            if (!email.contains("@") || !email.contains(".")) {
                Toast.makeText(this, "请输入正确的邮箱地址", Toast.LENGTH_SHORT).show();
                return;
            }
            sendBtn.setEnabled(false);
            sendBtn.setText("发送中...");
            new Thread(() -> {
                try {
                    api.sendEmailCode(email);
                    runOnUiThread(() -> {
                        Toast.makeText(this, "验证码已发送，请查收邮箱", Toast.LENGTH_SHORT).show();
                        startCooldown(sendBtn);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        sendBtn.setEnabled(true);
                        sendBtn.setText("获取验证码");
                        Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }).start();
        });

        submitBtn.setOnClickListener(v -> {
            if (!privacyCb.isChecked()) {
                privacyRow.animate().translationX(UiKit.dp(this, 6)).setDuration(60)
                    .withEndAction(() -> privacyRow.animate().translationX(0f).setDuration(60).start()).start();
                Toast.makeText(this, "请先阅读并勾选同意隐私政策与用户服务协议", Toast.LENGTH_SHORT).show();
                return;
            }
            String email = emailEt.getText().toString().trim();
            String code = codeEt.getText().toString().trim();
            String nick = nameEt.getText().toString().trim();
            if (email.isEmpty() || code.length() < 6) {
                Toast.makeText(this, "请填写邮箱和 6 位验证码", Toast.LENGTH_SHORT).show();
                return;
            }
            submitBtn.setEnabled(false);
            submitBtn.setText("验证中...");
            new Thread(() -> {
                try {
                    api.verifyEmailLogin(email, code, nick);
                    api.setPrivacyAgreed(true);
                    runOnUiThread(() -> {
                        Class<?> target = api.isOnboardingDone() ? MainActivity.class : OnboardingActivity.class;
                        Intent intent = new Intent(this, target);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                        startActivity(intent);
                        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                        finish();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        submitBtn.setEnabled(true);
                        submitBtn.setText("验证并进入督客");
                        Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }).start();
        });

        scroll.addView(root);
        setContentView(scroll);
    }

    private void showPrivacyDialog(CheckBox cb) {
        String content =
            "欢迎使用督客 Duko（Duko Agent）！我们非常重视您的隐私与个人数据安全：\n\n" +
            "1. 本地优先架构（Local-First）：您的聊天记录、待办日程、番茄钟、记忆沉淀与本地文件全部存储在您的手机本地，不会上传至督客服务器。\n\n" +
            "2. 账号验证：云端仅用于通过邮箱验证码完成注册与登录鉴权。\n\n" +
            "3. 权限最小化与透明用途：\n" +
            "• 内部存储与图片权限：用于读写 DukoShare 共享目录及聊天拍照识图。\n" +
            "• 日程、日历、闹钟与短信权限：仅在手机本地分析日程通知、取件码与提醒内容，为您提供准时日程提醒。\n" +
            "• 悬浮窗、无障碍与屏幕内容权限（均为可选）：仅在您主动授权后用于悬浮球与跨应用辅助操作。\n\n" +
            "您可随时在系统设置中管理或撤回任意权限。";
        new AlertDialog.Builder(this)
            .setTitle("督客 Duko 隐私政策与用户服务协议")
            .setMessage(content)
            .setPositiveButton("同意并继续", (d, which) -> cb.setChecked(true))
            .setNegativeButton("暂不同意", (d, which) -> cb.setChecked(false))
            .show();
    }

    private void startCooldown(Button btn) {
        if (timer != null) timer.cancel();
        timer = new CountDownTimer(60000, 1000) {
            @Override
            public void onTick(long ms) {
                btn.setText((ms / 1000) + "s 后重发");
            }
            @Override
            public void onFinish() {
                btn.setEnabled(true);
                btn.setText("获取验证码");
            }
        }.start();
    }

    @Override
    protected void onDestroy() {
        if (timer != null) timer.cancel();
        super.onDestroy();
    }
}
