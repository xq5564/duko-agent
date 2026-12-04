package com.duko.app.phone;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.duko.app.DukoLogger;
import com.duko.app.R;
import com.duko.app.UiKit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 后台虚拟屏悬浮预览窗与督可悬浮球（VirtualDisplayOverlay）：
 * - 通过 Shizuku 无线调试或 Root 在后台虚拟屏操作应用时，自动弹出可拖拽悬浮窗实时显示虚拟屏画面
 * - 支持直接单击/滑动虚拟屏预览画面进行人工干涉，坐标自动映射并注入后台虚拟屏
 * - 顶部栏提供拖拽移动、「最小化 (−)」收起为督可悬浮球与「急停 (■)」按钮
 * - 点击督可悬浮球可随时重新展开虚拟屏实时画面
 */
public final class VirtualDisplayOverlay {
    public interface InterventionListener {
        void onUserTap(int vdX, int vdY);
        void onUserSwipe(int x1, int y1, int x2, int y2, int durationMs);
    }

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final ExecutorService interventionExec = Executors.newSingleThreadExecutor();

    private static WindowManager wm = null;
    private static Context appCtx = null;

    private static View expandedView = null;
    private static WindowManager.LayoutParams expandedLp = null;
    private static ImageView previewIv = null;
    private static View placeholderView = null;
    private static TextView statusTv = null;
    private static TextView channelTv = null;

    private static View ballView = null;
    private static WindowManager.LayoutParams ballLp = null;

    private static volatile boolean showing = false;
    private static volatile boolean minimized = false;
    private static volatile Bitmap latestFrame = null;
    private static volatile String lastStatus = "虚拟屏运行中";
    private static volatile String lastChannel = "后台虚拟屏";
    private static volatile Runnable stopCallback = null;
    private static volatile InterventionListener interventionListener = null;
    private static volatile Runnable expandListener = null;

    // 记忆本次会话内悬浮窗与悬浮球的位置
    private static int savedWindowX = Integer.MIN_VALUE;
    private static int savedWindowY = Integer.MIN_VALUE;
    private static int savedBallX = Integer.MIN_VALUE;
    private static int savedBallY = Integer.MIN_VALUE;

    private VirtualDisplayOverlay() {}

    public static void setInterventionListener(InterventionListener listener) {
        interventionListener = listener;
    }

    public static void setExpandListener(Runnable listener) {
        expandListener = listener;
    }

    public static boolean canDraw(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx);
    }

    public static boolean isShowing() {
        return showing;
    }

    public static boolean isExpanded() {
        return showing && !minimized;
    }

    public static boolean isMinimized() {
        return showing && minimized;
    }

    /**
     * 显示或更新虚拟屏悬浮窗（若用户已手动最小化为督可悬浮球，则保持悬浮球形态仅更新状态）
     */
    public static void showOrUpdate(Context ctx, String statusText, String channelLabel, Runnable onEmergencyStop) {
        if (ctx == null || !canDraw(ctx)) return;
        appCtx = ctx.getApplicationContext();
        if (statusText != null && !statusText.trim().isEmpty()) {
            lastStatus = statusText.trim();
        }
        if (channelLabel != null && !channelLabel.trim().isEmpty()) {
            lastChannel = channelLabel.trim();
        }
        if (onEmergencyStop != null) {
            stopCallback = onEmergencyStop;
        }
        mainHandler.post(() -> {
            try {
                if (wm == null) {
                    wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
                }
                if (wm == null) return;
                if (!showing) {
                    showing = true;
                    minimized = false;
                    showExpandedInternal();
                } else if (!minimized) {
                    if (expandedView == null) {
                        showExpandedInternal();
                    } else {
                        updateHeaderTexts();
                    }
                } else {
                    if (ballView == null) {
                        showBallInternal();
                    }
                }
            } catch (Exception e) {
                DukoLogger.log("VD_OVERLAY", "showOrUpdate error: " + e.getMessage());
            }
        });
    }

    /**
     * 推送虚拟屏最新渲染帧（可从后台 ImageReader 线程安全调用）
     */
    public static void updateFrame(Bitmap frame) {
        if (frame == null) return;
        latestFrame = frame;
        if (!showing || minimized) return;
        mainHandler.post(() -> {
            if (!showing || minimized || previewIv == null) return;
            try {
                previewIv.setImageBitmap(frame);
                if (placeholderView != null && placeholderView.getVisibility() != View.GONE) {
                    placeholderView.setVisibility(View.GONE);
                }
            } catch (Exception ignored) {}
        });
    }

    /**
     * 最小化：隐藏虚拟屏预览悬浮窗，切换为督可悬浮球
     */
    public static void minimize() {
        if (!showing) return;
        mainHandler.post(() -> {
            if (!showing || appCtx == null) return;
            minimized = true;
            removeExpandedInternal();
            showBallInternal();
        });
    }

    /**
     * 展开：隐藏督可悬浮球，重新显示虚拟屏预览悬浮窗
     */
    public static void expand() {
        if (!showing) return;
        mainHandler.post(() -> {
            if (!showing || appCtx == null) return;
            minimized = false;
            removeBallInternal();
            showExpandedInternal();
            Runnable onExp = expandListener;
            if (onExp != null) {
                interventionExec.execute(onExp);
            }
        });
    }

    /**
     * 完全关闭虚拟屏悬浮窗与督可悬浮球
     */
    public static void hide() {
        showing = false;
        minimized = false;
        stopCallback = null;
        latestFrame = null;
        mainHandler.post(() -> {
            removeExpandedInternal();
            removeBallInternal();
        });
    }

    private static void showExpandedInternal() {
        if (wm == null || appCtx == null) return;
        if (expandedView != null) {
            updateHeaderTexts();
            return;
        }
        removeBallInternal();

        DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;

        int winW = Math.min((int) (screenW * 0.48f), UiKit.dp(appCtx, 194));
        winW = Math.max(winW, UiKit.dp(appCtx, 160));
        int innerW = winW - UiKit.dp(appCtx, 12);
        int maxViewportH = Math.min((int) (screenH * 0.48f), UiKit.dp(appCtx, 380));
        int viewportH = Math.min(maxViewportH, Math.round(innerW * ((float) VirtualDisplayDriver.VD_HEIGHT / VirtualDisplayDriver.VD_WIDTH)));

        LinearLayout root = new LinearLayout(appCtx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(UiKit.roundBg(appCtx, Color.parseColor("#F21C1917"), 18, Color.parseColor("#FF5C38")));
        root.setElevation(UiKit.dp(appCtx, 12));
        int pad = UiKit.dp(appCtx, 6);
        root.setPadding(pad, pad, pad, pad);

        // 顶部控制栏：督可头像 + 状态文案 + 最小化按钮 + 急停按钮
        LinearLayout header = new LinearLayout(appCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiKit.dp(appCtx, 2), UiKit.dp(appCtx, 2), UiKit.dp(appCtx, 2), UiKit.dp(appCtx, 6));

        ImageView mascotIv = new ImageView(appCtx);
        mascotIv.setImageResource(R.drawable.mascot_phone_op);
        mascotIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(UiKit.dp(appCtx, 24), UiKit.dp(appCtx, 24));
        mLp.rightMargin = UiKit.dp(appCtx, 6);
        header.addView(mascotIv, mLp);

        LinearLayout titleCol = new LinearLayout(appCtx);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        statusTv = new TextView(appCtx);
        statusTv.setText(lastStatus);
        statusTv.setTextColor(Color.WHITE);
        statusTv.setTextSize(11f);
        statusTv.setTypeface(Typeface.DEFAULT_BOLD);
        statusTv.setSingleLine(true);
        statusTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(statusTv);

        channelTv = new TextView(appCtx);
        channelTv.setText(lastChannel);
        channelTv.setTextColor(Color.parseColor("#B8B2AD"));
        channelTv.setTextSize(9.5f);
        channelTv.setSingleLine(true);
        channelTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(channelTv);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 最小化按钮 (−)：隐藏虚拟屏，变为督可悬浮球
        TextView minBtn = new TextView(appCtx);
        minBtn.setText("−");
        minBtn.setContentDescription("最小化为督可悬浮球");
        minBtn.setGravity(Gravity.CENTER);
        minBtn.setTextColor(Color.WHITE);
        minBtn.setTextSize(15f);
        minBtn.setTypeface(Typeface.DEFAULT_BOLD);
        minBtn.setBackground(UiKit.roundBg(appCtx, Color.parseColor("#38FFFFFF"), 12, 0));
        LinearLayout.LayoutParams minLp = new LinearLayout.LayoutParams(UiKit.dp(appCtx, 24), UiKit.dp(appCtx, 24));
        minLp.leftMargin = UiKit.dp(appCtx, 4);
        minBtn.setOnClickListener(v -> minimize());
        header.addView(minBtn, minLp);

        // 急停按钮 (■)
        TextView stopBtn = new TextView(appCtx);
        stopBtn.setText("■");
        stopBtn.setContentDescription("停止虚拟屏任务");
        stopBtn.setGravity(Gravity.CENTER);
        stopBtn.setTextColor(Color.WHITE);
        stopBtn.setTextSize(10f);
        stopBtn.setTypeface(Typeface.DEFAULT_BOLD);
        stopBtn.setBackground(UiKit.roundBg(appCtx, Color.parseColor("#DC2626"), 12, 0));
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(UiKit.dp(appCtx, 24), UiKit.dp(appCtx, 24));
        stopLp.leftMargin = UiKit.dp(appCtx, 4);
        stopBtn.setOnClickListener(v -> {
            Runnable cb = stopCallback;
            hide();
            ControlOverlay.hide();
            if (cb != null) cb.run();
        });
        header.addView(stopBtn, stopLp);

        root.addView(header, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        // 虚拟屏实时画面容器
        FrameLayout viewport = new FrameLayout(appCtx);
        viewport.setBackgroundColor(Color.parseColor("#0D0D0F"));
        int cornerPx = UiKit.dp(appCtx, 12);
        viewport.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerPx);
            }
        });
        viewport.setClipToOutline(true);

        previewIv = new ImageView(appCtx);
        previewIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        viewport.addView(previewIv, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // 首帧未到达前的占位提示
        LinearLayout placeholder = new LinearLayout(appCtx);
        placeholder.setOrientation(LinearLayout.VERTICAL);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setPadding(UiKit.dp(appCtx, 10), UiKit.dp(appCtx, 10), UiKit.dp(appCtx, 10), UiKit.dp(appCtx, 10));

        ImageView phIv = new ImageView(appCtx);
        phIv.setImageResource(R.drawable.mascot_phone_op);
        phIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        placeholder.addView(phIv, new LinearLayout.LayoutParams(UiKit.dp(appCtx, 48), UiKit.dp(appCtx, 48)));

        TextView phTv = new TextView(appCtx);
        phTv.setText("虚拟屏准备中…");
        phTv.setTextColor(Color.parseColor("#D6D3D1"));
        phTv.setTextSize(11f);
        phTv.setGravity(Gravity.CENTER);
        phTv.setPadding(0, UiKit.dp(appCtx, 8), 0, 0);
        placeholder.addView(phTv);

        viewport.addView(placeholder, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));
        placeholderView = placeholder;

        if (latestFrame != null) {
            previewIv.setImageBitmap(latestFrame);
            placeholderView.setVisibility(View.GONE);
        }

        root.addView(viewport, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, viewportH
        ));

        WindowManager.LayoutParams lp = createBaseParams(winW, WindowManager.LayoutParams.WRAP_CONTENT);
        if (savedWindowX == Integer.MIN_VALUE || savedWindowY == Integer.MIN_VALUE) {
            savedWindowX = Math.max(UiKit.dp(appCtx, 8), screenW - winW - UiKit.dp(appCtx, 12));
            savedWindowY = UiKit.dp(appCtx, 72);
        }
        lp.x = clamp(savedWindowX, 0, Math.max(0, screenW - winW));
        lp.y = clamp(savedWindowY, UiKit.dp(appCtx, 28), Math.max(UiKit.dp(appCtx, 28), screenH - viewportH - UiKit.dp(appCtx, 64)));

        View.OnTouchListener dragListener = createWindowDragListener(root, lp, winW);
        header.setOnTouchListener(dragListener);
        viewport.setOnTouchListener(createViewportTouchListener(viewport));

        try {
            wm.addView(root, lp);
            expandedView = root;
            expandedLp = lp;
        } catch (Exception e) {
            DukoLogger.log("VD_OVERLAY", "add expandedView failed: " + e.getMessage());
            expandedView = null;
            expandedLp = null;
        }
    }

    private static void showBallInternal() {
        if (wm == null || appCtx == null) return;
        if (ballView != null) return;

        DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        int outerSize = UiKit.dp(appCtx, 58);
        int ballSize = UiKit.dp(appCtx, 52);

        FrameLayout container = new FrameLayout(appCtx);
        container.setClipChildren(false);
        container.setClipToPadding(false);

        FrameLayout circle = new FrameLayout(appCtx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#F5FFF8F4"));
        bg.setStroke(UiKit.dp(appCtx, 2), UiKit.ACCENT);
        circle.setBackground(bg);
        circle.setElevation(UiKit.dp(appCtx, 8));

        ImageView mascot = new ImageView(appCtx);
        mascot.setImageResource(R.drawable.mascot_phone_op);
        mascot.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams mLp = new FrameLayout.LayoutParams(UiKit.dp(appCtx, 38), UiKit.dp(appCtx, 38));
        mLp.gravity = Gravity.CENTER;
        circle.addView(mascot, mLp);

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(ballSize, ballSize);
        cLp.gravity = Gravity.CENTER;
        container.addView(circle, cLp);

        // 右上角绿色运行态指示点
        View activeDot = new View(appCtx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(Color.parseColor("#22C55E"));
        dotBg.setStroke(UiKit.dp(appCtx, 2), Color.WHITE);
        activeDot.setBackground(dotBg);
        activeDot.setElevation(UiKit.dp(appCtx, 9));
        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(UiKit.dp(appCtx, 13), UiKit.dp(appCtx, 13));
        dLp.gravity = Gravity.TOP | Gravity.END;
        dLp.topMargin = UiKit.dp(appCtx, 2);
        dLp.rightMargin = UiKit.dp(appCtx, 2);
        container.addView(activeDot, dLp);
        container.setContentDescription("展开督可虚拟屏悬浮窗");

        WindowManager.LayoutParams lp = createBaseParams(outerSize, outerSize);
        int edgeMargin = UiKit.dp(appCtx, 10);
        if (savedBallX == Integer.MIN_VALUE || savedBallY == Integer.MIN_VALUE) {
            savedBallX = Math.max(edgeMargin, screenW - outerSize - edgeMargin);
            savedBallY = (int) (screenH * 0.36f);
        }
        lp.x = clamp(savedBallX, edgeMargin, Math.max(edgeMargin, screenW - outerSize - edgeMargin));
        lp.y = clamp(savedBallY, UiKit.dp(appCtx, 48), Math.max(UiKit.dp(appCtx, 48), screenH - outerSize - UiKit.dp(appCtx, 64)));

        final int touchSlop = Math.max(UiKit.dp(appCtx, 6), ViewConfiguration.get(appCtx).getScaledTouchSlop());
        container.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int startX, startY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(event.getRawX() - downRawX);
                        int dy = Math.round(event.getRawY() - downRawY);
                        if (!dragged && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                            dragged = true;
                        }
                        if (dragged && wm != null && ballView != null) {
                            DisplayMetrics m = appCtx.getResources().getDisplayMetrics();
                            lp.x = clamp(startX + dx, 0, Math.max(0, m.widthPixels - outerSize));
                            lp.y = clamp(startY + dy, UiKit.dp(appCtx, 28), Math.max(UiKit.dp(appCtx, 28), m.heightPixels - outerSize - UiKit.dp(appCtx, 36)));
                            savedBallX = lp.x;
                            savedBallY = lp.y;
                            try { wm.updateViewLayout(ballView, lp); } catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!dragged && event.getActionMasked() == MotionEvent.ACTION_UP) {
                            expand();
                        } else if (dragged) {
                            snapBallToEdge(outerSize, edgeMargin);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            wm.addView(container, lp);
            ballView = container;
            ballLp = lp;
        } catch (Exception e) {
            DukoLogger.log("VD_OVERLAY", "add ballView failed: " + e.getMessage());
            ballView = null;
            ballLp = null;
        }
    }

    private static void snapBallToEdge(int outerSize, int edgeMargin) {
        if (wm == null || ballView == null || ballLp == null || appCtx == null) return;
        DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int fromX = ballLp.x;
        int centerX = fromX + outerSize / 2;
        int targetX = centerX < dm.widthPixels / 2
            ? edgeMargin
            : Math.max(edgeMargin, dm.widthPixels - outerSize - edgeMargin);
        ValueAnimator anim = ValueAnimator.ofInt(fromX, targetX);
        anim.setDuration(180);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            if (wm == null || ballView == null || ballLp == null) return;
            ballLp.x = (Integer) a.getAnimatedValue();
            savedBallX = ballLp.x;
            try { wm.updateViewLayout(ballView, ballLp); } catch (Exception ignored) {}
        });
        anim.start();
    }

    private static View.OnTouchListener createViewportTouchListener(FrameLayout viewport) {
        final int touchSlop = Math.max(UiKit.dp(appCtx, 8), ViewConfiguration.get(appCtx).getScaledTouchSlop());
        return new View.OnTouchListener() {
            private float downX, downY;
            private long downTimeMs;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        downTimeMs = SystemClock.uptimeMillis();
                        return true;
                    case MotionEvent.ACTION_UP:
                        float upX = event.getX();
                        float upY = event.getY();
                        float dist = (float) Math.hypot(upX - downX, upY - downY);
                        int[] p1 = mapViewportToVirtualDisplay(viewport, downX, downY);
                        int[] p2 = mapViewportToVirtualDisplay(viewport, upX, upY);
                        if (p1 == null || p2 == null) return true;

                        InterventionListener listener = interventionListener;
                        if (dist <= touchSlop) {
                            showTapFeedback(viewport, upX, upY);
                            lastStatus = "人工点击 (" + p2[0] + "," + p2[1] + ")";
                            updateHeaderTexts();
                            if (listener != null) {
                                final int tx = p2[0], ty = p2[1];
                                interventionExec.execute(() -> listener.onUserTap(tx, ty));
                            }
                        } else {
                            showTapFeedback(viewport, upX, upY);
                            int dur = (int) clamp((int) (SystemClock.uptimeMillis() - downTimeMs), 120, 600);
                            lastStatus = "人工滑动虚拟屏";
                            updateHeaderTexts();
                            if (listener != null) {
                                final int sx1 = p1[0], sy1 = p1[1], sx2 = p2[0], sy2 = p2[1];
                                interventionExec.execute(() -> listener.onUserSwipe(sx1, sy1, sx2, sy2, dur));
                            }
                        }
                        return true;
                    default:
                        return true;
                }
            }
        };
    }

    /**
     * 将悬浮窗 viewport 局部坐标精确映射为后台虚拟屏 (VD_WIDTH x VD_HEIGHT) 坐标，兼容 FIT_CENTER 留边
     */
    private static int[] mapViewportToVirtualDisplay(View viewport, float vx, float vy) {
        int vw = viewport.getWidth();
        int vh = viewport.getHeight();
        if (vw <= 0 || vh <= 0) return null;

        float viewRatio = (float) vw / vh;
        float vdRatio = (float) VirtualDisplayDriver.VD_WIDTH / VirtualDisplayDriver.VD_HEIGHT;
        float contentW, contentH, offsetX, offsetY;
        if (viewRatio > vdRatio) {
            contentH = vh;
            contentW = vh * vdRatio;
            offsetX = (vw - contentW) / 2f;
            offsetY = 0f;
        } else {
            contentW = vw;
            contentH = vw / vdRatio;
            offsetX = 0f;
            offsetY = (vh - contentH) / 2f;
        }

        int vdX = clamp(Math.round(((vx - offsetX) / contentW) * VirtualDisplayDriver.VD_WIDTH), 0, VirtualDisplayDriver.VD_WIDTH - 1);
        int vdY = clamp(Math.round(((vy - offsetY) / contentH) * VirtualDisplayDriver.VD_HEIGHT), 0, VirtualDisplayDriver.VD_HEIGHT - 1);
        return new int[]{vdX, vdY};
    }

    /**
     * 在用户点击位置显示轻量橙白波纹反馈，确认人工干涉坐标命中
     */
    private static void showTapFeedback(FrameLayout viewport, float x, float y) {
        if (appCtx == null || viewport == null) return;
        int size = UiKit.dp(appCtx, 26);
        View ring = new View(appCtx);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(Color.parseColor("#55FF5C38"));
        gd.setStroke(UiKit.dp(appCtx, 2), Color.WHITE);
        ring.setBackground(gd);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.leftMargin = Math.round(x - size / 2f);
        lp.topMargin = Math.round(y - size / 2f);
        viewport.addView(ring, lp);

        ring.setScaleX(0.55f);
        ring.setScaleY(0.55f);
        ring.setAlpha(0.95f);
        ring.animate()
            .scaleX(1.45f)
            .scaleY(1.45f)
            .alpha(0f)
            .setDuration(260)
            .withEndAction(() -> {
                try { viewport.removeView(ring); } catch (Exception ignored) {}
            })
            .start();
    }

    private static View.OnTouchListener createWindowDragListener(View root, WindowManager.LayoutParams lp, int winW) {
        final int touchSlop = Math.max(UiKit.dp(appCtx, 5), ViewConfiguration.get(appCtx).getScaledTouchSlop());
        return new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int startX, startY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(event.getRawX() - downRawX);
                        int dy = Math.round(event.getRawY() - downRawY);
                        if (!dragged && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                            dragged = true;
                        }
                        if (dragged && wm != null && expandedView != null) {
                            DisplayMetrics m = appCtx.getResources().getDisplayMetrics();
                            int h = root.getHeight() > 0 ? root.getHeight() : UiKit.dp(appCtx, 320);
                            lp.x = clamp(startX + dx, 0, Math.max(0, m.widthPixels - winW));
                            lp.y = clamp(startY + dy, UiKit.dp(appCtx, 24), Math.max(UiKit.dp(appCtx, 24), m.heightPixels - h - UiKit.dp(appCtx, 24)));
                            savedWindowX = lp.x;
                            savedWindowY = lp.y;
                            try { wm.updateViewLayout(expandedView, lp); } catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        };
    }

    private static void updateHeaderTexts() {
        if (statusTv != null) statusTv.setText(lastStatus);
        if (channelTv != null) channelTv.setText(lastChannel);
    }

    private static void removeExpandedInternal() {
        try {
            if (wm != null && expandedView != null) {
                wm.removeViewImmediate(expandedView);
            }
        } catch (Exception ignored) {
        } finally {
            expandedView = null;
            expandedLp = null;
            previewIv = null;
            placeholderView = null;
            statusTv = null;
            channelTv = null;
        }
    }

    private static void removeBallInternal() {
        try {
            if (wm != null && ballView != null) {
                wm.removeViewImmediate(ballView);
            }
        } catch (Exception ignored) {
        } finally {
            ballView = null;
            ballLp = null;
        }
    }

    private static WindowManager.LayoutParams createBaseParams(int width, int height) {
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            width,
            height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
