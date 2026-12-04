package com.duko.app.phone;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import com.duko.app.DukoLogger;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 后台虚拟屏驱动（VirtualDisplayDriver — 支持 Shizuku 无线调试与 Root）：
 * 1. 通过特权进程 VdHost (app_process, UID 2000/0) 创建真正受信的 TRUSTED + SUPPORTS_TOUCH VirtualDisplay，
 *    彻底避免普通 App 非受信虚拟屏导致 `am start --display` 被系统回退到主屏 (Display 0)
 * 2. 实时接收 VdHost 推流的虚拟屏画面并显示在 VirtualDisplayOverlay 悬浮窗中（支持最小化为督可悬浮球与单击/滑动干涉）
 * 3. 启动新应用前清理主屏残留 singleTask 实例，防止京东等 singleTask 应用被拉起到主屏
 * 4. 中文/Unicode 输入自动走剪贴板 + `input -d <id> keyevent 279` (KEYCODE_PASTE)
 */
public final class VirtualDisplayDriver {
    public static final int VD_WIDTH = 720;
    public static final int VD_HEIGHT = 1600;
    public static final int VD_DPI = 320;

    private static final Pattern NODE_TAG = Pattern.compile("<node\\s+([^>]+)/?>");
    private static final Pattern BOUNDS_PAT = Pattern.compile("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");

    private final Context ctx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object frameLock = new Object();
    private Process hostProcess = null;
    private volatile int displayId = -1;
    private volatile String currentPackage = "";
    private volatile Map<Integer, UiTreeCapture.NodeEntry> lastVdNodes = new LinkedHashMap<>();
    private volatile UiTreeCapture.UiSnapshot lastVdSnapshot = null;
    private volatile byte[] latestJpeg = null;
    private volatile Bitmap latestFrame = null;
    private volatile long latestJpegSeq = 0L;
    private volatile long decodedFrameSeq = 0L;
    private volatile String lastCapturedImageDataUrl = null;

    public VirtualDisplayDriver(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        PrivilegedChannel.init(this.ctx);
    }

    public String consumeLastImageDataUrl() {
        String url = lastCapturedImageDataUrl;
        lastCapturedImageDataUrl = null;
        return url;
    }

    private byte[] captureCurrentFingerprint() {
        Bitmap bmp = getCurrentBitmapSnapshot();
        return bmp != null ? ScreenAnnotator.computeFingerprint(bmp) : null;
    }

    private Bitmap getCurrentBitmapSnapshot() {
        byte[] jpgToDecode;
        long seqToDecode;
        synchronized (frameLock) {
            if (latestFrame != null && !latestFrame.isRecycled() && decodedFrameSeq == latestJpegSeq) {
                return latestFrame;
            }
            jpgToDecode = latestJpeg;
            seqToDecode = latestJpegSeq;
        }
        if (jpgToDecode != null && jpgToDecode.length > 0) {
            try {
                Bitmap decoded = BitmapFactory.decodeByteArray(jpgToDecode, 0, jpgToDecode.length);
                if (decoded != null) {
                    synchronized (frameLock) {
                        if (seqToDecode >= decodedFrameSeq) {
                            latestFrame = decoded;
                            decodedFrameSeq = seqToDecode;
                        }
                    }
                    VirtualDisplayOverlay.updateFrame(decoded);
                    return decoded;
                }
            } catch (Exception ignored) {}
        }
        synchronized (frameLock) {
            return (latestFrame != null && !latestFrame.isRecycled()) ? latestFrame : null;
        }
    }

    private void refreshOverlayFrame() {
        Bitmap fresh = getCurrentBitmapSnapshot();
        if (fresh != null) {
            VirtualDisplayOverlay.updateFrame(fresh);
        }
    }

    public synchronized boolean isReady() {
        return hostProcess != null && hostProcess.isAlive() && displayId > 0;
    }

    public int getDisplayId() {
        return displayId;
    }

    public String getCurrentPackage() {
        return currentPackage;
    }

    public UiTreeCapture.UiSnapshot getLastSnapshot() {
        return lastVdSnapshot;
    }

    public UiTreeCapture.NodeEntry getCachedNode(int nodeId) {
        return lastVdNodes.get(nodeId);
    }

    public String getChannelBadge() {
        String base = PrivilegedChannel.shortChannelLabel(ctx);
        int id = displayId;
        return id > 0 ? (base + " · #" + id) : base;
    }

    public void showOrUpdateOverlay(String statusText, Runnable onEmergencyStop) {
        VirtualDisplayOverlay.setInterventionListener(new VirtualDisplayOverlay.InterventionListener() {
            @Override
            public void onUserTap(int vdX, int vdY) {
                injectUserTap(vdX, vdY);
            }

            @Override
            public void onUserSwipe(int x1, int y1, int x2, int y2, int durationMs) {
                injectUserSwipe(x1, y1, x2, y2, durationMs);
            }
        });
        VirtualDisplayOverlay.setExpandListener(this::refreshOverlayFrame);
        VirtualDisplayOverlay.showOrUpdate(ctx, statusText, getChannelBadge(), onEmergencyStop);
        if (VirtualDisplayOverlay.isExpanded()) {
            Bitmap cached = getCurrentBitmapSnapshot();
            if (cached != null) {
                VirtualDisplayOverlay.updateFrame(cached);
            }
        }
    }

    private void injectUserTap(int x, int y) {
        int id = displayId;
        if (id <= 0 || !PrivilegedChannel.hasPrivilegedShell()) return;
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged("input -d " + id + " tap " + x + " " + y, 5);
            DukoLogger.log("PHONE_VD", "User intervene tap (" + x + "," + y + ") on display=" + id + " -> exit " + r.exitCode);
        } catch (Exception e) {
            DukoLogger.log("PHONE_VD", "User intervene tap error: " + e.getMessage());
        }
    }

    private void injectUserSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        int id = displayId;
        if (id <= 0 || !PrivilegedChannel.hasPrivilegedShell()) return;
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                "input -d " + id + " swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + Math.max(100, durationMs), 6
            );
            DukoLogger.log("PHONE_VD", "User intervene swipe (" + x1 + "," + y1 + ")->(" + x2 + "," + y2 + ") on display=" + id + " -> exit " + r.exitCode);
        } catch (Exception e) {
            DukoLogger.log("PHONE_VD", "User intervene swipe error: " + e.getMessage());
        }
    }

    public synchronized String ensureCreated() {
        PrivilegedChannel.ChannelType ch = PrivilegedChannel.detect(ctx);
        if (ch == PrivilegedChannel.ChannelType.ADB_WIRELESS_PAIRED) {
            if (PrivilegedChannel.tryConnectAdbWireless(ctx, 6000)) {
                ch = PrivilegedChannel.detect(ctx);
            }
        }
        if (ch == PrivilegedChannel.ChannelType.L1_ONLY) {
            AdbPairingService.start(ctx);
            return "[PERMISSION_REQUIRED] 虚拟屏需要内置 ADB 无线调试配对（免 Shizuku）。已为你弹出配对通知：请打开「开发者选项 → 无线调试 → 使用配对码配对设备」，直接在通知栏点击「输入配对码」完成配对后再试（或切换为前台无障碍模式）。";
        }
        if (ch == PrivilegedChannel.ChannelType.ADB_WIRELESS_PAIRED) {
            AdbPairingService.start(ctx);
            return "[PERMISSION_REQUIRED] ADB 无线调试已配对但当前未能自动连接，请先在系统「开发者选项 → 无线调试」中开启无线调试开关（若已重置配对，可直接通过通知栏重新输入配对码）。";
        }
        if (hostProcess != null && hostProcess.isAlive() && displayId > 0) {
            return null;
        }

        release();
        try {
            // 确保系统允许在副屏/虚拟屏自由启动第三方应用
            try {
                PrivilegedChannel.execPrivileged(
                    "settings put global enable_freeform_support 1; settings put global force_resizable_activities 1",
                    4
                );
            } catch (Exception ignored) {}

            String apkPath = ctx.getApplicationInfo().sourceDir;
            String cmd = "CLASSPATH='" + apkPath + "' app_process /system/bin "
                + VdHost.class.getName() + " " + VD_WIDTH + " " + VD_HEIGHT + " " + VD_DPI;
            Process proc = PrivilegedChannel.startPrivilegedProcess(cmd);
            if (proc == null) {
                return "[PERMISSION_REQUIRED] 无法启动特权虚拟屏宿主，请确认内置 ADB 无线调试或 Root 通道已连接。";
            }
            hostProcess = proc;

            CountDownLatch readyLatch = new CountDownLatch(1);
            AtomicReference<String> initError = new AtomicReference<>(null);
            StringBuilder stderrTail = new StringBuilder();

            Thread errThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        DukoLogger.log("VD_HOST", line);
                        if (stderrTail.length() < 600) {
                            stderrTail.append(line).append("\n");
                        }
                    }
                } catch (Exception ignored) {}
            }, "VdHostStderr");
            errThread.setDaemon(true);
            errThread.start();

            Thread frameThread = new Thread(() -> {
                try (DataInputStream dis = new DataInputStream(new BufferedInputStream(proc.getInputStream(), 32 * 1024))) {
                    while (true) {
                        int magic = dis.readInt();
                        if (magic != VdHost.MAGIC) {
                            continue;
                        }
                        int type = dis.readInt();
                        if (type == VdHost.TYPE_READY) {
                            displayId = dis.readInt();
                            DukoLogger.log("PHONE_VD", "Trusted VirtualDisplay ready displayId=" + displayId);
                            readyLatch.countDown();
                        } else if (type == VdHost.TYPE_FRAME) {
                            int len = dis.readInt();
                            if (len <= 0 || len > 8 * 1024 * 1024) break;
                            byte[] jpeg = new byte[len];
                            dis.readFully(jpeg);
                            long seq;
                            boolean needDecodeNow;
                            synchronized (frameLock) {
                                latestJpeg = jpeg;
                                seq = ++latestJpegSeq;
                                needDecodeNow = VirtualDisplayOverlay.isExpanded() || latestFrame == null;
                            }
                            if (needDecodeNow) {
                                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                                if (bmp != null) {
                                    synchronized (frameLock) {
                                        if (seq >= decodedFrameSeq) {
                                            latestFrame = bmp;
                                            decodedFrameSeq = seq;
                                        }
                                    }
                                    VirtualDisplayOverlay.updateFrame(bmp);
                                }
                            }
                        } else if (type == VdHost.TYPE_ERROR) {
                            int len = dis.readInt();
                            if (len > 0 && len < 65536) {
                                byte[] msgBytes = new byte[len];
                                dis.readFully(msgBytes);
                                initError.set(new String(msgBytes, StandardCharsets.UTF_8));
                            } else {
                                initError.set("VdHost 返回未知错误");
                            }
                            readyLatch.countDown();
                            break;
                        }
                    }
                } catch (EOFException eof) {
                    DukoLogger.log("PHONE_VD", "VdHost stream closed");
                } catch (Exception e) {
                    DukoLogger.log("PHONE_VD", "VdHost stream error: " + e.getMessage());
                } finally {
                    readyLatch.countDown();
                }
            }, "VdHostFrames");
            frameThread.setDaemon(true);
            frameThread.start();

            boolean ok = readyLatch.await(8, TimeUnit.SECONDS);
            if (!ok || displayId <= 0) {
                String err = initError.get();
                if (err == null || err.isEmpty()) {
                    err = stderrTail.length() > 0 ? stderrTail.toString().trim() : PrivilegedChannel.readVdHostLogTail();
                    if (err == null || err.isEmpty()) err = "等待受信虚拟屏创建超时";
                }
                release();
                return "创建受信后台虚拟屏失败：" + err;
            }
            return null;
        } catch (Exception e) {
            release();
            return "创建后台虚拟屏异常：" + e.getMessage();
        }
    }

    public synchronized void release() {
        Process p = hostProcess;
        hostProcess = null;
        if (p != null) {
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            try { p.destroyForcibly(); } catch (Exception ignored) {}
        }
        displayId = -1;
        currentPackage = "";
        synchronized (frameLock) {
            latestJpeg = null;
            latestFrame = null;
            latestJpegSeq = 0L;
            decodedFrameSeq = 0L;
        }
        lastVdNodes = new LinkedHashMap<>();
        lastVdSnapshot = null;
        VirtualDisplayOverlay.hide();
    }

    public String openApp(String packageName, Runnable onEmergencyStop) {
        String err = ensureCreated();
        if (err != null) return err;

        if (!PrivilegedChannel.hasPrivilegedShell()) {
            return "[PERMISSION_REQUIRED] 后台虚拟屏拉起应用需要 内置 ADB 无线调试或 Root 权限。";
        }
        showOrUpdateOverlay("打开 " + packageName, onEmergencyStop);

        String component = resolveLauncherComponent(packageName);
        if (component == null) {
            component = resolveLauncherComponentViaShell(packageName);
        }
        if (component == null) {
            return "未找到应用 " + packageName + " 的可启动入口（已拦截主屏回退，避免误在主屏打开）";
        }

        try {
            // 关键防串屏保护：若该应用（如京东 singleTask）先前在主屏后台存活，直接 am start --display 会被系统拉回主屏；
            // 先 force-stop 清理主屏旧任务，再指定 --display 独立冷启动到后台虚拟屏！
            if (!packageName.equals(currentPackage)) {
                PrivilegedChannel.execPrivileged("am force-stop " + packageName, 5);
                DukoA11yService.sleepQuiet(250);
            }

            String cmd = "am start --display " + displayId
                + " -f 0x10008000"
                + " -a android.intent.action.MAIN"
                + " -c android.intent.category.LAUNCHER"
                + " -n " + component;
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(cmd, 10);
            DukoA11yService.sleepQuiet(1500);

            String out = r.output != null ? r.output : "";
            boolean hasErr = r.exitCode != 0
                || out.contains("Error:")
                || out.contains("Exception")
                || out.contains("SecurityException");
            if (!hasErr) {
                currentPackage = packageName;
                return "已在后台虚拟屏 (displayId=" + displayId + ", " + VD_WIDTH + "x" + VD_HEIGHT + ") 启动应用：" + packageName + "（不打断主屏）";
            }
            return "虚拟屏启动应用失败 (exit " + r.exitCode + "): " + out;
        } catch (Exception e) {
            return "虚拟屏启动应用异常：" + e.getMessage();
        }
    }

    public String triggerIntent(String action, String uriStr, Runnable onEmergencyStop) {
        String err = ensureCreated();
        if (err != null) return err;
        if (!PrivilegedChannel.hasPrivilegedShell()) {
            return "[PERMISSION_REQUIRED] 虚拟屏触发 Intent 需要 内置 ADB 无线调试或 Root 权限。";
        }
        showOrUpdateOverlay("虚拟屏跳转 Intent", onEmergencyStop);
        try {
            String safeAction = action.trim().replace("'", "");
            StringBuilder cmd = new StringBuilder();
            cmd.append("am start --display ").append(displayId)
               .append(" -f 0x10000000 -a '").append(safeAction).append("'");
            if (uriStr != null && !uriStr.trim().isEmpty()) {
                cmd.append(" -d '").append(uriStr.trim().replace("'", "")).append("'");
            }
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(cmd.toString(), 8);
            DukoA11yService.sleepQuiet(800);
            if (r.exitCode == 0 && (r.output == null || !r.output.contains("Error:"))) {
                return "已在后台虚拟屏 (displayId=" + displayId + ") 触发 Intent：" + safeAction;
            }
            return "虚拟屏触发 Intent 失败：" + r.output;
        } catch (Exception e) {
            return "虚拟屏触发 Intent 异常：" + e.getMessage();
        }
    }

    public String captureScreen(boolean withImage, File rootHomeDir, Runnable onEmergencyStop) {
        return captureScreen(withImage, rootHomeDir, onEmergencyStop, false);
    }

    public String captureScreen(boolean withImage, File rootHomeDir, Runnable onEmergencyStop, boolean visionEnabled) {
        String err = ensureCreated();
        if (err != null) return err;
        showOrUpdateOverlay("读取虚拟屏画面", onEmergencyStop);
        lastCapturedImageDataUrl = null;

        String tree = null;
        // 1. 优先通过无障碍多窗口接口读取指定 displayId 的 UI 节点树
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc != null) {
            UiTreeCapture.UiSnapshot snap = svc.captureUiTreeForDisplay(displayId, currentPackage, VD_WIDTH, VD_HEIGHT, VD_DPI / 160f, VD_DPI);
            if (snap != null && !snap.nodes.isEmpty()) {
                lastVdNodes = new LinkedHashMap<>(snap.nodes);
                lastVdSnapshot = snap;
                if (snap.packageName != null && !snap.packageName.isEmpty()) {
                    currentPackage = snap.packageName;
                }
                tree = "[后台虚拟屏 displayId=" + displayId + "]\n" + snap.formattedTree;
            }
        }

        // 2. 无障碍未开启或未抓到时，通过 Shizuku/Root uiautomator dump 抓取虚拟屏 XML 节点树
        if (tree == null && PrivilegedChannel.hasPrivilegedShell()) {
            tree = dumpVirtualDisplayTreeViaPrivileged();
        }

        // 3. 如需截图，或在视觉模型可用且控件树过少时，自动生成带 SoM 编号框与像素刻度网的标注截图直传视觉模型
        boolean shouldAttachImage = withImage || (visionEnabled && (tree == null || lastVdNodes.size() < 5));
        String imgNote = "";
        if (shouldAttachImage) {
            Bitmap snapBmp = getCurrentBitmapSnapshot();
            byte[] annotated = snapBmp != null
                ? ScreenAnnotator.annotateToJpeg(snapBmp, lastVdNodes, 78)
                : latestJpeg;
            if (annotated != null && annotated.length > 0) {
                lastCapturedImageDataUrl = ScreenAnnotator.toDataUrl(annotated);
                if (rootHomeDir != null) {
                    File out = new File(rootHomeDir, ".duko_vd_screen.jpg");
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(annotated);
                    } catch (Exception ignored) {}
                }
                imgNote = "\n\n[已附带虚拟屏 SoM 标注画面] (" + (annotated.length / 1024) + " KB, " + VD_WIDTH + "x" + VD_HEIGHT
                    + "，红框 #编号 对应控件树，边缘刻度为真实像素坐标)";
            } else if (withImage) {
                imgNote = "\n\n(虚拟屏当前暂无新渲染帧，可先执行一次点击或滑动触发重绘)";
            }
        }

        if (tree != null) return tree + imgNote;
        return "[后台虚拟屏 displayId=" + displayId + " · " + VD_WIDTH + "x" + VD_HEIGHT + "]\n[当前应用] " + currentPackage
            + "\n(暂未获取到控件树，请直接参考附带截图中的像素刻度坐标执行 phone_tap_xy)" + imgNote;
    }

    private String dumpVirtualDisplayTreeViaPrivileged() {
        try {
            String tmp = "/data/local/tmp/duko_vd_ui.xml";
            // 注意：绝不回退到无 --display-id 的 dump，防止误读主屏控件树！
            String cmd = "rm -f " + tmp + " && uiautomator dump --display-id " + displayId + " " + tmp + " 2>/dev/null && cat " + tmp;
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(cmd, 10);
            if (r.exitCode != 0 || r.output == null || !r.output.contains("<node")) {
                return null;
            }
            Map<Integer, UiTreeCapture.NodeEntry> parsed = new LinkedHashMap<>();
            StringBuilder sb = new StringBuilder();
            sb.append("[后台虚拟屏 displayId=").append(displayId).append(" · UI树]\n");
            sb.append("[当前应用] ").append(currentPackage).append("\n");
            sb.append("[屏幕分辨率] ").append(VD_WIDTH).append("x").append(VD_HEIGHT).append(" (").append(VD_DPI).append("dpi)\n");

            Matcher nm = NODE_TAG.matcher(r.output);
            int nextId = 1;
            int outOfBoundsCount = 0;
            boolean hasPasswordField = false;
            while (nm.find() && nextId <= 120) {
                String attrs = nm.group(1);
                String text = xmlAttr(attrs, "text");
                String desc = xmlAttr(attrs, "content-desc");
                String resId = xmlAttr(attrs, "resource-id");
                String cls = xmlAttr(attrs, "class");
                String boundsStr = xmlAttr(attrs, "bounds");
                boolean clickable = "true".equals(xmlAttr(attrs, "clickable"));
                boolean editable = cls.contains("EditText");
                boolean scrollable = "true".equals(xmlAttr(attrs, "scrollable"));
                boolean password = "true".equals(xmlAttr(attrs, "password"));
                if (password) hasPasswordField = true;

                Matcher bm = BOUNDS_PAT.matcher(boundsStr);
                if (!bm.find()) continue;
                int l = Integer.parseInt(bm.group(1));
                int t = Integer.parseInt(bm.group(2));
                int ri = Integer.parseInt(bm.group(3));
                int b = Integer.parseInt(bm.group(4));
                if (ri <= l || b <= t) continue;
                // 防串屏校验：部分 ROM 的 uiautomator dump 会忽略 --display-id 而导出主屏（如 1080x2376），直接丢弃
                if (ri > VD_WIDTH + 24 || b > VD_HEIGHT + 24) {
                    outOfBoundsCount++;
                    if (outOfBoundsCount >= 2) {
                        DukoLogger.log("PHONE_VD", "Discarded uiautomator dump: bounds exceeded VD size (" + ri + "x" + b + "), likely Display 0");
                        return null;
                    }
                    continue;
                }
                if (!clickable && !editable && text.isEmpty() && desc.isEmpty()) continue;

                int slash = resId.lastIndexOf('/');
                String shortId = (slash >= 0 && slash + 1 < resId.length()) ? resId.substring(slash + 1) : resId;
                int dot = cls.lastIndexOf('.');
                String shortCls = (dot >= 0 && dot + 1 < cls.length()) ? cls.substring(dot + 1) : (cls.isEmpty() ? "View" : cls);
                if (password) text = "******";

                String display = !text.isEmpty() ? text : desc;
                if (display.length() > 48) display = display.substring(0, 48) + "…";

                Rect rect = new Rect(l, t, ri, b);
                int id = nextId++;
                parsed.put(id, new UiTreeCapture.NodeEntry(id, shortCls, shortId, text, desc, rect, clickable, editable, scrollable, password));

                sb.append("[#").append(id).append("] ").append(shortCls);
                if (!display.isEmpty()) sb.append(" \"").append(display).append("\"");
                StringBuilder flags = new StringBuilder();
                if (clickable) flags.append("clickable,");
                if (editable) flags.append("editable,");
                if (scrollable) flags.append("scrollable,");
                if (password) flags.append("password,");
                if (flags.length() > 0) {
                    flags.setLength(flags.length() - 1);
                    sb.append(" (").append(flags).append(")");
                }
                if (!shortId.isEmpty()) sb.append(" id=").append(shortId);
                sb.append(" bounds=[").append(l).append(",").append(t).append(",").append(ri).append(",").append(b).append("]")
                  .append(" center=(").append(rect.centerX()).append(",").append(rect.centerY()).append(")\n");
            }
            if (parsed.isEmpty()) return null;
            String formatted = sb.toString().trim();
            lastVdNodes = parsed;
            lastVdSnapshot = new UiTreeCapture.UiSnapshot(currentPackage, VD_WIDTH, VD_HEIGHT, parsed, formatted, hasPasswordField);
            return formatted;
        } catch (Exception e) {
            DukoLogger.log("PHONE_VD", "Privileged uiautomator dump failed: " + e.getMessage());
            return null;
        }
    }

    private static String xmlAttr(String attrs, String key) {
        String marker = key + "=\"";
        int idx = attrs.indexOf(marker);
        if (idx < 0) return "";
        int start = idx + marker.length();
        int end = attrs.indexOf('"', start);
        if (end < 0) return "";
        return attrs.substring(start, end)
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replaceAll("\\s+", " ").trim();
    }

    private boolean saveLatestFrameToJpg(File destJpg) {
        byte[] jpeg = latestJpeg;
        if (jpeg != null && jpeg.length > 0) {
            try (FileOutputStream fos = new FileOutputStream(destJpg)) {
                fos.write(jpeg);
                return destJpg.exists() && destJpg.length() > 0;
            } catch (Exception e) {
                DukoLogger.log("PHONE_VD", "Write vd jpeg error: " + e.getMessage());
            }
        }
        Bitmap target = latestFrame;
        if (target == null || target.isRecycled()) return false;
        try (FileOutputStream fos = new FileOutputStream(destJpg)) {
            target.compress(Bitmap.CompressFormat.JPEG, 80, fos);
            return destJpg.exists() && destJpg.length() > 0;
        } catch (Exception e) {
            DukoLogger.log("PHONE_VD", "Save vd frame error: " + e.getMessage());
            return false;
        }
    }

    public String tapXY(int x, int y, Runnable onEmergencyStop) {
        String err = ensureCreated();
        if (err != null) return err;
        if (!PrivilegedChannel.hasPrivilegedShell()) {
            return "[PERMISSION_REQUIRED] 虚拟屏离屏输入需要 内置 ADB 无线调试或 Root 权限。";
        }
        showOrUpdateOverlay("点击 (" + x + "," + y + ")", onEmergencyStop);
        byte[] beforeFp = captureCurrentFingerprint();
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged("input -d " + displayId + " tap " + x + " " + y, 6);
            DukoA11yService.sleepQuiet(450);
            if (r.exitCode != 0) {
                return "虚拟屏点击失败：" + r.output;
            }
            byte[] afterFp = captureCurrentFingerprint();
            float diff = ScreenAnnotator.diffFingerprints(beforeFp, afterFp);
            String diffNote = (diff >= 0 && diff < 1.8f)
                ? "\n[画面检测] 点击后画面几乎无变化，可能未命中有效控件或被弹窗遮挡，建议调用 phone_screen(with_image=true) 核对坐标。"
                : (diff >= 1.8f ? "（画面已更新）" : "");
            return "已在虚拟屏 (displayId=" + displayId + ") 点击坐标 (" + x + "," + y + ")" + diffNote;
        } catch (Exception e) {
            return "虚拟屏点击异常：" + e.getMessage();
        }
    }

    public String scroll(String direction, Runnable onEmergencyStop) {
        String err = ensureCreated();
        if (err != null) return err;
        if (!PrivilegedChannel.hasPrivilegedShell()) {
            return "[PERMISSION_REQUIRED] 虚拟屏离屏滑动需要 内置 ADB 无线调试或 Root 权限。";
        }
        String dir = (direction == null || direction.trim().isEmpty()) ? "down" : direction.toLowerCase().trim();
        showOrUpdateOverlay("滚动页面 (" + dir + ")", onEmergencyStop);
        byte[] beforeFp = captureCurrentFingerprint();
        int x1 = VD_WIDTH / 2, y1 = VD_HEIGHT / 2, x2 = VD_WIDTH / 2, y2 = VD_HEIGHT / 2;
        String actionDesc;
        // 统一采用「页面内容滚动方向」语义，符合大模型直觉，避免 down 误触发下拉刷新：
        // down = 向下翻页查看更多下方内容（手指从下往上滑）
        // up   = 向上滚动回到上方/下拉刷新（手指从上往下滑）
        switch (dir) {
            case "up":
                y1 = (int) (VD_HEIGHT * 0.28f);
                y2 = (int) (VD_HEIGHT * 0.76f);
                actionDesc = "向上滚动页面";
                break;
            case "left":
                x1 = (int) (VD_WIDTH * 0.20f);
                x2 = (int) (VD_WIDTH * 0.80f);
                actionDesc = "向左滚动页面";
                break;
            case "right":
                x1 = (int) (VD_WIDTH * 0.80f);
                x2 = (int) (VD_WIDTH * 0.20f);
                actionDesc = "向右滚动页面";
                break;
            default: // down: 向下浏览更多商品/列表内容
                y1 = (int) (VD_HEIGHT * 0.78f);
                y2 = (int) (VD_HEIGHT * 0.26f);
                actionDesc = "向下翻页查看更多内容";
                break;
        }
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                "input -d " + displayId + " swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " 360", 6
            );
            DukoA11yService.sleepQuiet(450);
            if (r.exitCode != 0) return "虚拟屏滑动失败：" + r.output;
            byte[] afterFp = captureCurrentFingerprint();
            float diff = ScreenAnnotator.diffFingerprints(beforeFp, afterFp);
            String diffNote = (diff >= 0 && diff < 1.5f) ? "（画面未明显变化，可能已滑到底部或顶部）" : "（画面已滚动）";
            return "已在虚拟屏" + actionDesc + diffNote;
        } catch (Exception e) {
            return "虚拟屏滑动异常：" + e.getMessage();
        }
    }

    public String typeText(String text, Runnable onEmergencyStop) {
        return typeText(text, false, onEmergencyStop);
    }

    public String typeText(String text, boolean submit, Runnable onEmergencyStop) {
        String err = ensureCreated();
        if (err != null) return err;
        if (!PrivilegedChannel.hasPrivilegedShell()) {
            return "[PERMISSION_REQUIRED] 虚拟屏离屏输入需要 内置 ADB 无线调试或 Root 权限。";
        }
        showOrUpdateOverlay("输入文本中…", onEmergencyStop);
        String val = text == null ? "" : text;
        boolean asciiOnly = true;
        for (int i = 0; i < val.length(); i++) {
            char c = val.charAt(i);
            if (c < 32 || c > 126 || c == '\'' || c == '"' || c == '\\' || c == '&' || c == ';') {
                asciiOnly = false;
                break;
            }
        }
        try {
            boolean typedOk = false;
            String msg;
            if (asciiOnly && !val.isEmpty()) {
                String safe = val.replace(" ", "%s");
                PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                    "input -d " + displayId + " text '" + safe + "'", 6
                );
                if (r.exitCode == 0) {
                    typedOk = true;
                    msg = "已在虚拟屏输入文本";
                } else {
                    msg = "虚拟屏输入失败：" + r.output;
                }
            } else {
                // 中文/Unicode 文本：写入系统剪贴板 + 向虚拟屏发送 KEYCODE_PASTE (279)
                CountDownLatch latch = new CountDownLatch(1);
                mainHandler.post(() -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("duko_vd", val));
                    } finally {
                        latch.countDown();
                    }
                });
                latch.await(1500, TimeUnit.MILLISECONDS);
                DukoA11yService.sleepQuiet(150);
                PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                    "input -d " + displayId + " keyevent 279", 6
                );
                typedOk = (r.exitCode == 0);
                msg = typedOk ? "已通过剪贴板粘贴向虚拟屏输入文本（支持中文）" : ("虚拟屏粘贴输入失败：" + r.output);
            }
            if (typedOk && submit) {
                DukoA11yService.sleepQuiet(180);
                PrivilegedChannel.execPrivileged("input -d " + displayId + " keyevent 66", 5);
                DukoA11yService.sleepQuiet(400);
                msg += "并已提交回车搜索";
            }
            return msg;
        } catch (Exception e) {
            return "虚拟屏输入异常：" + e.getMessage();
        }
    }

    public String pressKey(String code, Runnable onEmergencyStop) {
        String err = ensureCreated();
        if (err != null) return err;
        if (!PrivilegedChannel.hasPrivilegedShell()) {
            return "[PERMISSION_REQUIRED] 虚拟屏按键注入需要 内置 ADB 无线调试或 Root 权限。";
        }
        String c = code == null ? "" : code.toLowerCase().trim();

        // 关键防串屏修复：
        // 1. 严禁对虚拟屏发送全局 KEYCODE_HOME (3)，否则 ColorOS/MIUI/AOSP 的 PhoneWindowManager 会把主屏拉回桌面！
        //    改用 CATEGORY_SECONDARY_HOME 仅在虚拟屏 displayId 回到副屏桌面（失败则仅结束虚拟屏当前应用），完全不干扰主屏。
        if ("home".equals(c)) {
            showOrUpdateOverlay("虚拟屏返回桌面", onEmergencyStop);
            try {
                PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                    "am start --display " + displayId
                        + " -f 0x10000000"
                        + " -a android.intent.action.MAIN"
                        + " -c android.intent.category.SECONDARY_HOME",
                    6
                );
                String out = r.output != null ? r.output : "";
                boolean secHomeOk = r.exitCode == 0 && !out.contains("Error:") && !out.contains("unable to resolve");
                if (!secHomeOk && currentPackage != null && !currentPackage.isEmpty()) {
                    PrivilegedChannel.execPrivileged("am force-stop " + currentPackage, 5);
                }
                currentPackage = "";
                DukoA11yService.sleepQuiet(350);
                return "已在虚拟屏返回副屏桌面（不影响主屏）";
            } catch (Exception e) {
                return "虚拟屏返回桌面异常：" + e.getMessage();
            }
        }

        // 2. 严禁对虚拟屏发送全局 KEYCODE_APP_SWITCH (187)，否则会弹出主屏的最近任务界面
        if ("recents".equals(c)) {
            return "虚拟屏模式下已拦截 recents 键（避免触发主屏最近任务）；如需切换应用请直接调用 phone_open 打开目标应用。";
        }

        int kc = -1;
        switch (c) {
            case "back": kc = 4; break;
            case "enter": kc = 66; break;
            default: break;
        }
        if (kc < 0) return "不支持的虚拟屏按键：" + code;
        showOrUpdateOverlay("按键 " + c, onEmergencyStop);
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                "input -d " + displayId + " keyevent " + kc, 6
            );
            DukoA11yService.sleepQuiet(300);
            return r.exitCode == 0 ? ("已在虚拟屏按下 " + c) : ("虚拟屏按键失败：" + r.output);
        } catch (Exception e) {
            return "虚拟屏按键异常：" + e.getMessage();
        }
    }

    private String resolveLauncherComponent(String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            intent.setPackage(pkg);
            ResolveInfo ri = pm.resolveActivity(intent, 0);
            if (ri != null && ri.activityInfo != null) {
                return ri.activityInfo.packageName + "/" + ri.activityInfo.name;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private String resolveLauncherComponentViaShell(String pkg) {
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(
                "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + pkg, 5
            );
            if (r.exitCode == 0 && r.output != null) {
                String[] lines = r.output.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String line = lines[i].trim();
                    if (line.contains("/") && !line.contains(" ")) {
                        return line;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }
}
