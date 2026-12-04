package com.duko.app;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 督客 Duko 启动动画页（使用督可形象 · Duko Agent）：
 * 每次冷启动播放流畅的督可入场动效，随后按首次引导状态路由至登录 / 权限引导 / 主界面。
 */
public class SplashActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean navigated = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiKit.syncTheme(this);
        setTheme(UiKit.isDark() ? R.style.Theme_Duko_Dark : R.style.Theme_Duko_Light);
        super.onCreate(savedInstanceState);
        DukoLogger.init(this);
        PrivacyMasker.init(this);
        UiKit.applyActivityTheme(this, false);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(UiKit.BG);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_HORIZONTAL);

        // 督可光环 + 形象容器
        FrameLayout avatarWrap = new FrameLayout(this);
        int haloSize = UiKit.dp(this, 196);

        View haloOuter = new View(this);
        GradientDrawable outerBg = new GradientDrawable();
        outerBg.setShape(GradientDrawable.OVAL);
        outerBg.setColor(UiKit.ACCENT_SOFT);
        haloOuter.setBackground(outerBg);
        haloOuter.setAlpha(0f);
        avatarWrap.addView(haloOuter, new FrameLayout.LayoutParams(haloSize, haloSize, Gravity.CENTER));

        View haloInner = new View(this);
        GradientDrawable innerBg = new GradientDrawable();
        innerBg.setShape(GradientDrawable.OVAL);
        innerBg.setColor(UiKit.SURFACE);
        innerBg.setStroke(UiKit.dp(this, 2), UiKit.BORDER);
        haloInner.setBackground(innerBg);
        int innerSize = UiKit.dp(this, 162);
        avatarWrap.addView(haloInner, new FrameLayout.LayoutParams(innerSize, innerSize, Gravity.CENTER));

        ImageView mascot = new ImageView(this);
        mascot.setImageResource(R.drawable.mascot_welcome);
        mascot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int mascotSize = UiKit.dp(this, 146);
        avatarWrap.addView(mascot, new FrameLayout.LayoutParams(mascotSize, mascotSize, Gravity.CENTER));

        center.addView(avatarWrap, new LinearLayout.LayoutParams(haloSize, haloSize));

        TextView brandTv = new TextView(this);
        brandTv.setText("Duko Agent");
        brandTv.setTextSize(28);
        brandTv.setTypeface(Typeface.DEFAULT_BOLD);
        brandTv.setTextColor(UiKit.TEXT);
        brandTv.setLetterSpacing(0.03f);
        brandTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        bLp.topMargin = UiKit.dp(this, 22);
        center.addView(brandTv, bLp);

        TextView subTv = new TextView(this);
        subTv.setText("督可 · 你的手机本地智能助手");
        subTv.setTextSize(14);
        subTv.setTextColor(UiKit.TEXT_SUB);
        subTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        sLp.topMargin = UiKit.dp(this, 6);
        center.addView(subTv, sLp);

        // 底部精致进度胶囊
        FrameLayout barTrack = new FrameLayout(this);
        barTrack.setBackground(UiKit.roundBg(this, UiKit.BORDER, 4, 0));
        View barFill = new View(this);
        barFill.setBackground(UiKit.roundBg(this, UiKit.ACCENT, 4, 0));
        barFill.setPivotX(0f);
        barFill.setScaleX(0.05f);
        barTrack.addView(barFill, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(UiKit.dp(this, 112), UiKit.dp(this, 5));
        barLp.topMargin = UiKit.dp(this, 28);
        center.addView(barTrack, barLp);

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        );
        cLp.bottomMargin = UiKit.dp(this, 24);
        root.addView(center, cLp);

        TextView footerTv = new TextView(this);
        footerTv.setText("督客 Duko · Local-First AI");
        footerTv.setTextSize(11.5f);
        footerTv.setTextColor(UiKit.TEXT_MUTED);
        FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        fLp.bottomMargin = UiKit.dp(this, 36);
        root.addView(footerTv, fLp);

        setContentView(root);

        // 启动入场动画
        mascot.setScaleX(0.68f);
        mascot.setScaleY(0.68f);
        mascot.setAlpha(0f);
        haloInner.setScaleX(0.76f);
        haloInner.setScaleY(0.76f);
        haloInner.setAlpha(0f);
        brandTv.setAlpha(0f);
        brandTv.setTranslationY(UiKit.dp(this, 18));
        subTv.setAlpha(0f);
        subTv.setTranslationY(UiKit.dp(this, 14));
        footerTv.setAlpha(0f);

        AnimatorSet avatarIn = new AnimatorSet();
        avatarIn.playTogether(
            ObjectAnimator.ofFloat(mascot, "scaleX", 0.68f, 1.0f),
            ObjectAnimator.ofFloat(mascot, "scaleY", 0.68f, 1.0f),
            ObjectAnimator.ofFloat(mascot, "alpha", 0f, 1f),
            ObjectAnimator.ofFloat(haloInner, "scaleX", 0.76f, 1.0f),
            ObjectAnimator.ofFloat(haloInner, "scaleY", 0.76f, 1.0f),
            ObjectAnimator.ofFloat(haloInner, "alpha", 0f, 1f)
        );
        avatarIn.setDuration(560);
        avatarIn.setInterpolator(new OvershootInterpolator(1.15f));
        avatarIn.start();

        haloOuter.animate().alpha(0.75f).scaleX(1.06f).scaleY(1.06f).setStartDelay(220).setDuration(750).start();
        brandTv.animate().alpha(1f).translationY(0f).setStartDelay(200).setDuration(420)
            .setInterpolator(new DecelerateInterpolator()).start();
        subTv.animate().alpha(1f).translationY(0f).setStartDelay(320).setDuration(420)
            .setInterpolator(new DecelerateInterpolator()).start();
        footerTv.animate().alpha(1f).setStartDelay(420).setDuration(400).start();
        barFill.animate().scaleX(1f).setStartDelay(180).setDuration(1150)
            .setInterpolator(new DecelerateInterpolator()).start();

        handler.postDelayed(this::proceedNext, 1450);
    }

    private void proceedNext() {
        if (navigated || isFinishing()) return;
        navigated = true;
        DukoApi api = new DukoApi(this);
        Intent next;
        if (!api.isLoggedIn()) {
            next = new Intent(this, AuthActivity.class);
        } else if (!api.isOnboardingDone()) {
            next = new Intent(this, OnboardingActivity.class);
        } else {
            next = new Intent(this, MainActivity.class);
        }
        startActivity(next);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
