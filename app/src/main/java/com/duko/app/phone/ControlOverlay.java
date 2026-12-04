package com.duko.app.phone;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.duko.app.R;
import com.duko.app.UiKit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 顶部悬浮执行态胶囊（使用督可操作手机形象）+ 一键急停 + 悬浮审批卡片（非极速模式无需切回督可即可直接审批）：
 */
public final class ControlOverlay {
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static WindowManager wm = null;
    private static LinearLayout capsuleView = null;
    private static TextView statusTv = null;
    private static LinearLayout approvalView = null;
    private static Runnable approvalTimeoutTask = null;
    private static volatile Runnable stopCallback = null;

    public static boolean canDraw(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx);
    }

    public static void showOrUpdate(Context ctx, String actionText, Runnable onEmergencyStop) {
        if (!canDraw(ctx)) return;
        stopCallback = onEmergencyStop;
        Context appCtx = ctx.getApplicationContext();
        mainHandler.post(() -> {
            try {
                if (capsuleView == null) {
                    wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return;

                    LinearLayout bar = new LinearLayout(appCtx);
                    bar.setOrientation(LinearLayout.HORIZONTAL);
                    bar.setGravity(Gravity.CENTER_VERTICAL);
                    bar.setBackground(UiKit.roundBg(appCtx, Color.parseColor("#EB1C1917"), 24, Color.parseColor("#FF5C38")));
                    bar.setPadding(UiKit.dp(appCtx, 8), UiKit.dp(appCtx, 6), UiKit.dp(appCtx, 10), UiKit.dp(appCtx, 6));

                    ImageView mascotIv = new ImageView(appCtx);
                    mascotIv.setImageResource(R.drawable.mascot_phone_op);
                    mascotIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(UiKit.dp(appCtx, 32), UiKit.dp(appCtx, 32));
                    mLp.rightMargin = UiKit.dp(appCtx, 8);
                    bar.addView(mascotIv, mLp);

                    statusTv = new TextView(appCtx);
                    statusTv.setTextColor(Color.WHITE);
                    statusTv.setTextSize(12.5f);
                    statusTv.setSingleLine(true);
                    statusTv.setMaxWidth(UiKit.dp(appCtx, 190));
                    bar.addView(statusTv);

                    TextView stopBtn = new TextView(appCtx);
                    stopBtn.setText("■ 急停");
                    stopBtn.setTextSize(12f);
                    stopBtn.setTypeface(Typeface.DEFAULT_BOLD);
                    stopBtn.setTextColor(Color.WHITE);
                    stopBtn.setBackground(UiKit.roundBg(appCtx, Color.parseColor("#DC2626"), 14, 0));
                    stopBtn.setPadding(UiKit.dp(appCtx, 10), UiKit.dp(appCtx, 4), UiKit.dp(appCtx, 10), UiKit.dp(appCtx, 4));
                    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    );
                    sLp.leftMargin = UiKit.dp(appCtx, 10);
                    stopBtn.setOnClickListener(v -> {
                        Runnable cb = stopCallback;
                        hide();
                        if (cb != null) cb.run();
                    });
                    bar.addView(stopBtn, sLp);

                    WindowManager.LayoutParams lp = createOverlayParams(appCtx, WindowManager.LayoutParams.WRAP_CONTENT, 40);
                    wm.addView(bar, lp);
                    capsuleView = bar;
                }
                if (statusTv != null) {
                    statusTv.setText(actionText);
                }
            } catch (Exception ignored) {}
        });
    }

    /**
     * 非极速模式下，直接在当前目标 App 上方弹出悬浮审批卡片（无需切回督可，避免页面重排与坐标失效）
     */
    public static boolean showApprovalOverlay(Context ctx, String summary, Runnable onApprove, Runnable onDeny) {
        if (!canDraw(ctx)) return false;
        Context appCtx = ctx.getApplicationContext();
        AtomicBoolean handled = new AtomicBoolean(false);
        mainHandler.post(() -> {
            dismissApprovalOverlayInternal();
            try {
                wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
                if (wm == null) return;

                LinearLayout card = new LinearLayout(appCtx);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(UiKit.roundBg(appCtx, UiKit.SURFACE, 20, UiKit.ACCENT));
                card.setElevation(UiKit.dp(appCtx, 10));
                card.setPadding(UiKit.dp(appCtx, 14), UiKit.dp(appCtx, 12), UiKit.dp(appCtx, 14), UiKit.dp(appCtx, 12));

                LinearLayout head = new LinearLayout(appCtx);
                head.setOrientation(LinearLayout.HORIZONTAL);
                head.setGravity(Gravity.CENTER_VERTICAL);

                ImageView iv = new ImageView(appCtx);
                iv.setImageResource(R.drawable.mascot_phone_op);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(appCtx, 36), UiKit.dp(appCtx, 36));
                iLp.rightMargin = UiKit.dp(appCtx, 10);
                head.addView(iv, iLp);

                LinearLayout textCol = new LinearLayout(appCtx);
                textCol.setOrientation(LinearLayout.VERTICAL);
                TextView t1 = new TextView(appCtx);
                t1.setText("督可请求执行操作");
                t1.setTextSize(14f);
                t1.setTypeface(Typeface.DEFAULT_BOLD);
                t1.setTextColor(UiKit.ACCENT);
                textCol.addView(t1);

                TextView t2 = new TextView(appCtx);
                t2.setText(summary != null ? summary : "确认执行该操作？");
                t2.setTextSize(12.5f);
                t2.setTextColor(UiKit.TEXT);
                t2.setMaxLines(3);
                t2.setPadding(0, UiKit.dp(appCtx, 2), 0, 0);
                textCol.addView(t2);
                head.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                card.addView(head);

                LinearLayout btnRow = new LinearLayout(appCtx);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                );
                brLp.topMargin = UiKit.dp(appCtx, 12);

                TextView denyBtn = new TextView(appCtx);
                denyBtn.setText("拒绝");
                denyBtn.setGravity(Gravity.CENTER);
                denyBtn.setTextSize(13.5f);
                denyBtn.setTypeface(Typeface.DEFAULT_BOLD);
                denyBtn.setTextColor(UiKit.TEXT_SUB);
                denyBtn.setBackground(UiKit.roundBg(appCtx, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
                denyBtn.setPadding(0, UiKit.dp(appCtx, 9), 0, UiKit.dp(appCtx, 9));
                denyBtn.setOnClickListener(v -> {
                    if (handled.compareAndSet(false, true)) {
                        dismissApprovalOverlayInternal();
                        if (onDeny != null) onDeny.run();
                    }
                });

                TextView allowBtn = new TextView(appCtx);
                allowBtn.setText("允许执行");
                allowBtn.setGravity(Gravity.CENTER);
                allowBtn.setTextSize(13.5f);
                allowBtn.setTypeface(Typeface.DEFAULT_BOLD);
                allowBtn.setTextColor(Color.WHITE);
                allowBtn.setBackground(UiKit.roundBg(appCtx, UiKit.ACCENT, 12, 0));
                allowBtn.setPadding(0, UiKit.dp(appCtx, 9), 0, UiKit.dp(appCtx, 9));
                allowBtn.setOnClickListener(v -> {
                    if (handled.compareAndSet(false, true)) {
                        dismissApprovalOverlayInternal();
                        if (onApprove != null) onApprove.run();
                    }
                });

                LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                b1.rightMargin = UiKit.dp(appCtx, 10);
                btnRow.addView(denyBtn, b1);
                btnRow.addView(allowBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                card.addView(btnRow, brLp);

                int cardW = Math.min(appCtx.getResources().getDisplayMetrics().widthPixels - UiKit.dp(appCtx, 28), UiKit.dp(appCtx, 360));
                WindowManager.LayoutParams lp = createOverlayParams(appCtx, cardW, 92);
                wm.addView(card, lp);
                approvalView = card;

                approvalTimeoutTask = () -> {
                    if (handled.compareAndSet(false, true)) {
                        dismissApprovalOverlayInternal();
                        if (onDeny != null) onDeny.run();
                    }
                };
                mainHandler.postDelayed(approvalTimeoutTask, 30_000L);
            } catch (Exception ignored) {}
        });
        return true;
    }

    public static void dismissApprovalOverlay() {
        mainHandler.post(ControlOverlay::dismissApprovalOverlayInternal);
    }

    private static void dismissApprovalOverlayInternal() {
        if (approvalTimeoutTask != null) {
            mainHandler.removeCallbacks(approvalTimeoutTask);
            approvalTimeoutTask = null;
        }
        try {
            if (wm != null && approvalView != null) {
                wm.removeViewImmediate(approvalView);
            }
        } catch (Exception ignored) {
        } finally {
            approvalView = null;
        }
    }

    public static void showHandoffBanner(Context ctx, String reason) {
        showOrUpdate(ctx, "请接管：" + (reason == null || reason.isEmpty() ? "请手动完成当前步骤" : reason), ControlOverlay::hide);
    }

    public static void hide() {
        stopCallback = null;
        VirtualDisplayOverlay.hide();
        mainHandler.post(() -> {
            dismissApprovalOverlayInternal();
            try {
                if (wm != null && capsuleView != null) {
                    wm.removeViewImmediate(capsuleView);
                }
            } catch (Exception ignored) {
            } finally {
                capsuleView = null;
                statusTv = null;
            }
        });
    }

    private static WindowManager.LayoutParams createOverlayParams(Context ctx, int width, int topDp) {
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = UiKit.dp(ctx, topDp);
        return lp;
    }
}
