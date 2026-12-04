package com.duko.app.phone;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.duko.app.DukoLogger;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Duko L1 无障碍前屏驱动服务（DukoA11yService）：
 * 提供 UI 树抓取、按节点 ID / 坐标点击、平滑滑动、文本输入（ACTION_SET_TEXT + 剪贴板回退）与系统按键。
 */
public class DukoA11yService extends AccessibilityService {
    private static volatile DukoA11yService instance = null;
    private volatile String currentPackage = "";
    private volatile UiTreeCapture.UiSnapshot lastSnapshot = null;

    public static DukoA11yService getInstance() {
        return instance;
    }

    public static boolean isConnected() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        DukoLogger.log("PHONE_A11Y", "DukoA11yService connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            currentPackage = event.getPackageName().toString();
        }
    }

    @Override
    public void onInterrupt() {
        DukoLogger.log("PHONE_A11Y", "DukoA11yService interrupted");
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        DukoLogger.log("PHONE_A11Y", "DukoA11yService destroyed");
        super.onDestroy();
    }

    public String getCurrentPackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            try {
                if (root.getPackageName() != null) {
                    currentPackage = root.getPackageName().toString();
                }
            } finally {
                try { root.recycle(); } catch (Exception ignored) {}
            }
        }
        return currentPackage;
    }

    public UiTreeCapture.UiSnapshot captureUiTree() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        try {
            UiTreeCapture.UiSnapshot snap = UiTreeCapture.capture(
                root, currentPackage, dm.widthPixels, dm.heightPixels, dm.density, dm.densityDpi
            );
            lastSnapshot = snap;
            return snap;
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * 抓取指定虚拟屏 displayId 的 UI 节点树（Android 11+ getWindowsOnAllDisplays）
     * 遍历该 displayId 下的所有窗口，优先选择匹配目标包名的 TYPE_APPLICATION 窗口，
     * 避免被 SystemUI / 装饰层等空窗口截胡导致返回空树。
     */
    public UiTreeCapture.UiSnapshot captureUiTreeForDisplay(int displayId, String fallbackPkg,
                                                            int w, int h, float density, int dpi) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                android.util.SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
                List<AccessibilityWindowInfo> wins = all != null ? all.get(displayId) : null;
                if (wins != null && !wins.isEmpty()) {
                    UiTreeCapture.UiSnapshot bestSnap = null;
                    int bestScore = -1;
                    for (AccessibilityWindowInfo win : wins) {
                        if (win == null) continue;
                        AccessibilityNodeInfo root = win.getRoot();
                        if (root == null) continue;
                        try {
                            String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                            UiTreeCapture.UiSnapshot snap = UiTreeCapture.capture(
                                root,
                                !pkg.isEmpty() ? pkg : fallbackPkg,
                                w, h, density, dpi
                            );
                            if (snap == null || snap.nodes.isEmpty()) continue;

                            int score = snap.nodes.size();
                            if (win.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                                score += 10_000;
                            }
                            if (fallbackPkg != null && !fallbackPkg.isEmpty() && fallbackPkg.equals(pkg)) {
                                score += 50_000;
                            }
                            if (win.isActive() || win.isFocused()) {
                                score += 1_000;
                            }
                            if (score > bestScore) {
                                bestScore = score;
                                bestSnap = snap;
                            }
                        } finally {
                            try { root.recycle(); } catch (Exception ignored) {}
                        }
                    }
                    if (bestSnap != null) {
                        DukoLogger.log("PHONE_A11Y", "displayId=" + displayId + " picked " + bestSnap.packageName + " nodes=" + bestSnap.nodes.size() + " (wins=" + wins.size() + ")");
                        return bestSnap;
                    }
                    DukoLogger.log("PHONE_A11Y", "displayId=" + displayId + " had " + wins.size() + " windows but 0 usable nodes");
                }
            } catch (Exception e) {
                DukoLogger.log("PHONE_A11Y", "captureUiTreeForDisplay err: " + e.getMessage());
            }
        }
        return null;
    }

    public UiTreeCapture.UiSnapshot getLastSnapshot() {
        return lastSnapshot;
    }

    public UiTreeCapture.NodeEntry getCachedNode(int nodeId) {
        UiTreeCapture.UiSnapshot snap = lastSnapshot;
        return snap != null ? snap.nodes.get(nodeId) : null;
    }

    /**
     * Android 11+ 无障碍截屏并自动经由 ScreenMask 端侧敏感信息打码与压缩
     */
    public byte[] takeMaskedScreenshot(UiTreeCapture.UiSnapshot snap) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<byte[]> outRef = new AtomicReference<>(null);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult screenshot) {
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(), screenshot.getColorSpace());
                        if (hw != null) {
                            byte[] jpeg = ScreenMask.maskAndCompress(DukoA11yService.this, hw, snap);
                            outRef.set(jpeg);
                            try { hw.recycle(); } catch (Exception ignored) {}
                        }
                    } catch (Exception e) {
                        DukoLogger.log("PHONE_A11Y", "Screenshot mask error: " + e.getMessage());
                    } finally {
                        try { screenshot.getHardwareBuffer().close(); } catch (Exception ignored) {}
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    DukoLogger.log("PHONE_A11Y", "takeScreenshot failed: " + errorCode);
                    latch.countDown();
                }
            });
            latch.await(3000, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            DukoLogger.log("PHONE_A11Y", "takeScreenshot exception: " + e.getMessage());
        }
        return outRef.get();
    }

    public boolean tapXY(float x, float y) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 55);
        return dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build());
    }

    public static final class TapResult {
        public final boolean ok;
        public final String message;
        public final int tappedX;
        public final int tappedY;
        public final boolean foregroundChanged;

        public TapResult(boolean ok, String message, int tappedX, int tappedY, boolean foregroundChanged) {
            this.ok = ok;
            this.message = message;
            this.tappedX = tappedX;
            this.tappedY = tappedY;
            this.foregroundChanged = foregroundChanged;
        }
    }

    public TapResult tapNodeLive(int nodeId) {
        UiTreeCapture.UiSnapshot prev = lastSnapshot;
        UiTreeCapture.NodeEntry entry = prev != null ? prev.nodes.get(nodeId) : null;
        if (entry == null) {
            return new TapResult(false, "未找到节点 #" + nodeId + "，请先调用 phone_screen 刷新当前屏幕控件树。", 0, 0, false);
        }

        // 1. 校验前台应用是否发生意外切换（如推广卡片跳转应用市场或切回督可）
        String curPkg = getCurrentPackage();
        if (prev.packageName != null && !prev.packageName.isEmpty()
            && curPkg != null && !curPkg.isEmpty() && !prev.packageName.equals(curPkg)) {
            return new TapResult(false,
                "[FOREGROUND_CHANGED] 当前前台应用已变为 " + curPkg + "（原抓取页面为 " + prev.packageName + "），已取消点击以防误触，请先重新 phone_screen 或 phone_open 切回目标应用。",
                0, 0, true);
        }

        // 2. 点击前实时重抓当前窗口并按 viewId + 文本 + 最近边界重定位，避免推理延迟导致列表重排坐标偏移
        UiTreeCapture.UiSnapshot fresh = captureUiTree();
        UiTreeCapture.NodeEntry matched = findBestLiveMatch(fresh, entry);
        Rect targetRect = matched != null ? matched.bounds : entry.bounds;
        int cx = targetRect.centerX();
        int cy = targetRect.centerY();
        String label = (matched != null && !matched.label().isEmpty()) ? matched.label()
            : (!entry.label().isEmpty() ? entry.label() : ("#" + nodeId));

        boolean ok = tapXY(cx, cy);
        String msg = ok
            ? ("已实时定位并点击 #" + nodeId + "「" + label + "」bounds=[" + targetRect.left + "," + targetRect.top + "," + targetRect.right + "," + targetRect.bottom + "]")
            : ("点击节点 #" + nodeId + " 失败");
        return new TapResult(ok, msg, cx, cy, false);
    }

    private UiTreeCapture.NodeEntry findBestLiveMatch(UiTreeCapture.UiSnapshot fresh, UiTreeCapture.NodeEntry old) {
        if (fresh == null || fresh.nodes.isEmpty()) return null;
        UiTreeCapture.NodeEntry best = null;
        int bestScore = -1;
        for (UiTreeCapture.NodeEntry cand : fresh.nodes.values()) {
            int score = 0;
            if (!old.viewId.isEmpty() && old.viewId.equals(cand.viewId)) score += 50;
            if (!old.label().isEmpty() && old.label().equals(cand.label())) score += 60;
            else if (!old.label().isEmpty() && !cand.label().isEmpty()
                && (cand.label().contains(old.label()) || old.label().contains(cand.label()))) score += 25;
            if (old.className.equals(cand.className)) score += 10;
            int dist = Math.abs(cand.bounds.centerX() - old.bounds.centerX())
                     + Math.abs(cand.bounds.centerY() - old.bounds.centerY());
            if (dist < 120) score += 20;
            else if (dist < 300) score += 10;
            if (score > bestScore && score >= 50) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    public boolean tapNode(int nodeId) {
        return tapNodeLive(nodeId).ok;
    }

    public boolean swipe(String direction) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float w = dm.widthPixels;
        float h = dm.heightPixels;
        float x1 = w * 0.5f, y1 = h * 0.5f, x2 = w * 0.5f, y2 = h * 0.5f;
        String dir = (direction == null || direction.trim().isEmpty()) ? "down" : direction.toLowerCase().trim();
        // 统一页面滚动语义：down=向下翻页查看更多（手指下->上），up=向上返回顶部（手指上->下）
        switch (dir) {
            case "up":
                y1 = h * 0.28f; y2 = h * 0.76f; break;
            case "left":
                x1 = w * 0.20f; x2 = w * 0.80f; break;
            case "right":
                x1 = w * 0.80f; x2 = w * 0.20f; break;
            default: // down: 向下翻页查看更多下方内容
                y1 = h * 0.78f; y2 = h * 0.26f; break;
        }
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 320);
        return dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build());
    }

    public boolean inputText(String text, Integer nodeId) {
        if (nodeId != null && nodeId > 0) {
            tapNode(nodeId);
            sleepQuiet(220);
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            AccessibilityNodeInfo target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (target == null) {
                target = findFirstEditable(root);
            }
            if (target == null) return false;
            try {
                Bundle args = new Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                if (!ok) {
                    // 回退：剪贴板粘贴
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("duko_input", text));
                        ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                    }
                }
                return ok;
            } finally {
                try { target.recycle(); } catch (Exception ignored) {}
            }
        } finally {
            try { root.recycle(); } catch (Exception ignored) {}
        }
    }

    private AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isEditable() && node.isVisibleToUser()) return AccessibilityNodeInfo.obtain(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo found = findFirstEditable(child);
                try { child.recycle(); } catch (Exception ignored) {}
                if (found != null) return found;
            }
        }
        return null;
    }

    public boolean pressKey(String code) {
        String c = code == null ? "" : code.toLowerCase().trim();
        switch (c) {
            case "back": return performGlobalAction(GLOBAL_ACTION_BACK);
            case "home": return performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents": return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications": return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            default: return false;
        }
    }

    private boolean dispatchGestureSync(GestureDescription gesture) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        boolean started = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gestureDescription) {
                ok.set(true);
                latch.countDown();
            }
            @Override public void onCancelled(GestureDescription gestureDescription) {
                ok.set(false);
                latch.countDown();
            }
        }, null);
        if (!started) return false;
        try { latch.await(2500, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        sleepQuiet(280);
        return ok.get();
    }

    public static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
