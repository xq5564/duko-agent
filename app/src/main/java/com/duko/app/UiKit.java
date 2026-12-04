package com.duko.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

public final class UiKit {
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";
    private static final String PREF_THEME = "duko_ui_theme";
    private static final String KEY_MODE = "theme_mode";

    private static boolean darkActive = false;

    public static int BG = Color.parseColor("#F7F2EC");
    public static int SURFACE = Color.parseColor("#FFFFFF");
    public static int SURFACE_SOFT = Color.parseColor("#FBF8F4");
    public static int BORDER = Color.parseColor("#1E3A2622");
    public static int TEXT = Color.parseColor("#2F201D");
    public static int TEXT_SUB = Color.parseColor("#7A635C");
    public static int TEXT_MUTED = Color.parseColor("#A8958D");
    public static int ACCENT = Color.parseColor("#CF3E31");
    public static int ACCENT_SOFT = Color.parseColor("#FBE9E6");
    public static int ACCENT_BORDER = Color.parseColor("#44CF3E31");
    public static int GOOD = Color.parseColor("#3F8F5F");
    public static int GOOD_SOFT = Color.parseColor("#E6F4EC");
    public static int WARN = Color.parseColor("#B45309");
    public static int WARN_SOFT = Color.parseColor("#FEF3C7");
    public static int WARN_BORDER = Color.parseColor("#66F59E0B");
    public static int INFO = Color.parseColor("#0369A1");
    public static int INFO_SOFT = Color.parseColor("#E0F2FE");
    public static int SCRIM = Color.parseColor("#55000000");
    public static final int TERM_BG = Color.parseColor("#151517");
    public static final int TERM_TEXT = Color.parseColor("#E8E6E1");
    public static final int TERM_PROMPT = Color.parseColor("#6EE7B7");

    public static String getThemeMode(Context ctx) {
        if (ctx == null) return THEME_SYSTEM;
        SharedPreferences sp = ctx.getSharedPreferences(PREF_THEME, Context.MODE_PRIVATE);
        String m = sp.getString(KEY_MODE, THEME_SYSTEM);
        if (THEME_LIGHT.equals(m) || THEME_DARK.equals(m)) return m;
        return THEME_SYSTEM;
    }

    public static void setThemeMode(Context ctx, String mode) {
        if (ctx == null) return;
        String clean = (THEME_LIGHT.equals(mode) || THEME_DARK.equals(mode)) ? mode : THEME_SYSTEM;
        ctx.getSharedPreferences(PREF_THEME, Context.MODE_PRIVATE).edit().putString(KEY_MODE, clean).apply();
        syncTheme(ctx);
    }

    public static boolean isDark() {
        return darkActive;
    }

    public static boolean resolveDark(Context ctx) {
        String mode = getThemeMode(ctx);
        if (THEME_DARK.equals(mode)) return true;
        if (THEME_LIGHT.equals(mode)) return false;
        if (ctx == null) return false;
        int ui = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return ui == Configuration.UI_MODE_NIGHT_YES;
    }

    public static void syncTheme(Context ctx) {
        darkActive = resolveDark(ctx);
        if (darkActive) {
            BG = Color.parseColor("#131211");
            SURFACE = Color.parseColor("#1D1B19");
            SURFACE_SOFT = Color.parseColor("#272421");
            BORDER = Color.parseColor("#24F3EDE7");
            TEXT = Color.parseColor("#F3EDE7");
            TEXT_SUB = Color.parseColor("#B0A39B");
            TEXT_MUTED = Color.parseColor("#786D66");
            ACCENT = Color.parseColor("#E25A4B");
            ACCENT_SOFT = Color.parseColor("#36201D");
            ACCENT_BORDER = Color.parseColor("#66E25A4B");
            GOOD = Color.parseColor("#55B97E");
            GOOD_SOFT = Color.parseColor("#1A3124");
            WARN = Color.parseColor("#FBBF24");
            WARN_SOFT = Color.parseColor("#332711");
            WARN_BORDER = Color.parseColor("#66F59E0B");
            INFO = Color.parseColor("#38BDF8");
            INFO_SOFT = Color.parseColor("#132A38");
            SCRIM = Color.parseColor("#78000000");
        } else {
            BG = Color.parseColor("#F7F2EC");
            SURFACE = Color.parseColor("#FFFFFF");
            SURFACE_SOFT = Color.parseColor("#FBF8F4");
            BORDER = Color.parseColor("#1E3A2622");
            TEXT = Color.parseColor("#2F201D");
            TEXT_SUB = Color.parseColor("#7A635C");
            TEXT_MUTED = Color.parseColor("#A8958D");
            ACCENT = Color.parseColor("#CF3E31");
            ACCENT_SOFT = Color.parseColor("#FBE9E6");
            ACCENT_BORDER = Color.parseColor("#44CF3E31");
            GOOD = Color.parseColor("#3F8F5F");
            GOOD_SOFT = Color.parseColor("#E6F4EC");
            WARN = Color.parseColor("#B45309");
            WARN_SOFT = Color.parseColor("#FEF3C7");
            WARN_BORDER = Color.parseColor("#66F59E0B");
            INFO = Color.parseColor("#0369A1");
            INFO_SOFT = Color.parseColor("#E0F2FE");
            SCRIM = Color.parseColor("#55000000");
        }
    }

    public static void applyActivityTheme(Activity act, boolean surfaceNavBar) {
        syncTheme(act);
        try {
            Window w = act.getWindow();
            if (w == null) return;
            View decor = w.getDecorView();
            w.setStatusBarColor(BG);
            w.setNavigationBarColor(surfaceNavBar ? SURFACE : BG);
            int flags = decor.getSystemUiVisibility();
            if (darkActive) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ic = decor.getWindowInsetsController();
                if (ic != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ic.setSystemBarsAppearance(darkActive ? 0 : mask, mask);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    public static String hex(int color) {
        return String.format("#%06X", (0xFFFFFF & color));
    }

    public static GradientDrawable roundBg(Context ctx, int fillColor, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(dp(ctx, 1), strokeColor);
        }
        return gd;
    }

    public static Drawable interactiveBg(Context ctx, int fillColor, int radiusDp, int strokeColor, boolean onAccent) {
        GradientDrawable content = roundBg(ctx, fillColor, radiusDp, strokeColor);
        GradientDrawable mask = roundBg(ctx, Color.WHITE, radiusDp, 0);
        int rippleColor = onAccent
            ? Color.parseColor("#30FFFFFF")
            : Color.parseColor(darkActive ? "#22F3EDE7" : "#1CCF3E31");
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static void attachPressAnim(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            if (!view.isEnabled()) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate()
                    .scaleX(pressedScale).scaleY(pressedScale).alpha(0.88f)
                    .setDuration(85)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate()
                    .scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(195)
                    .setInterpolator(new OvershootInterpolator(1.35f))
                    .start();
            }
            return false;
        });
    }

    public static void pulsePop(View v, boolean haptic) {
        if (v == null) return;
        if (haptic) {
            try { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); } catch (Exception ignored) {}
        }
        v.animate().cancel();
        v.setScaleX(0.90f);
        v.setScaleY(0.90f);
        v.animate()
            .scaleX(1f).scaleY(1f)
            .setDuration(210)
            .setInterpolator(new OvershootInterpolator(1.65f))
            .start();
    }

    public static void animateChildrenStaggered(ViewGroup group) {
        if (group == null) return;
        int count = Math.min(group.getChildCount(), 10);
        int offsetPx = dp(group.getContext(), 10);
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            child.setAlpha(0f);
            child.setTranslationY(offsetPx);
            child.animate()
                .alpha(1f).translationY(0f)
                .setStartDelay(i * 22L)
                .setDuration(190)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        }
    }

    public static Button primaryButton(Context ctx, String label) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(interactiveBg(ctx, ACCENT, 12, 0, true));
        b.setStateListAnimator(null);
        b.setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10));
        attachPressAnim(b, 0.96f);
        return b;
    }

    public static Button secondaryButton(Context ctx, String label) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setTextSize(13);
        b.setBackground(interactiveBg(ctx, SURFACE, 10, BORDER, false));
        b.setStateListAnimator(null);
        b.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        attachPressAnim(b, 0.96f);
        return b;
    }

    public static EditText input(Context ctx, String hint) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(TEXT_MUTED);
        et.setTextColor(TEXT);
        et.setTextSize(14);
        et.setBackground(roundBg(ctx, SURFACE_SOFT, 12, BORDER));
        et.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        et.setOnFocusChangeListener((v, hasFocus) -> {
            GradientDrawable gd = roundBg(ctx, hasFocus ? SURFACE : SURFACE_SOFT, 12, hasFocus ? ACCENT : BORDER);
            if (hasFocus) gd.setStroke(dp(ctx, 2), ACCENT);
            v.setBackground(gd);
        });
        return et;
    }

    public static TextView chip(Context ctx, String label, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(interactiveBg(ctx, bgColor, 16, 0, false));
        tv.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        attachPressAnim(tv, 0.94f);
        return tv;
    }
}
