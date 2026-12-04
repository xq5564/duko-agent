package com.duko.app.phone;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;

/**
 * 运行在 Shizuku (UID 2000) 或 Root (UID 0) 特权进程中的独立虚拟屏宿主（app_process 启动）：
 * 1. 创建带有 TRUSTED + SUPPORTS_TOUCH + OWN_DISPLAY_GROUP 标志的真正可交互虚拟屏，
 *    彻底解决普通 App 创建的非受信 VirtualDisplay 导致 `am start --display` 被系统重定向回主屏 (Display 0) 的问题
 * 2. 通过 ImageReader 实时采集离屏渲染帧，压缩为 JPEG 经由二进制 stdout 管道回传给主 App 悬浮窗实时预览
 */
public final class VdHost {
    public static final int MAGIC = 0x44554B4F; // "DUKO"
    public static final int TYPE_READY = 1;
    public static final int TYPE_FRAME = 2;
    public static final int TYPE_ERROR = 3;

    private static final int FLAG_PUBLIC = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC;
    private static final int FLAG_OWN_CONTENT_ONLY = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 << 9;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;

    private static final long MIN_FRAME_INTERVAL_MS = 80L; // ~12.5 fps

    private static DataOutputStream protoOut;
    private static final Object writeLock = new Object();
    private static int width = VirtualDisplayDriver.VD_WIDTH;
    private static int height = VirtualDisplayDriver.VD_HEIGHT;
    private static int dpi = VirtualDisplayDriver.VD_DPI;
    private static volatile long lastFrameAt = 0L;
    private static VirtualDisplay virtualDisplay;
    private static ImageReader imageReader;

    public static void main(String[] args) {
        // 先保留真实 stdout 用于二进制协议帧输出，把 System.out 重定向到 stderr 防止框架日志污染流
        protoOut = new DataOutputStream(new FileOutputStream(FileDescriptor.out));
        System.setOut(System.err);

        try {
            if (args != null && args.length >= 3) {
                width = Integer.parseInt(args[0]);
                height = Integer.parseInt(args[1]);
                dpi = Integer.parseInt(args[2]);
            }
        } catch (Exception ignored) {}

        // 监听 stdin：父进程断开或销毁时立即释放虚拟屏并退出
        Thread parentWatcher = new Thread(() -> {
            try {
                while (System.in.read() != -1) {
                    // keep alive
                }
            } catch (Exception ignored) {
            } finally {
                cleanup();
                System.exit(0);
            }
        }, "VdHostParentWatcher");
        parentWatcher.setDaemon(true);
        parentWatcher.start();

        try {
            Looper.prepareMainLooper();
            Context hostCtx = createHostContext();

            HandlerThread readerThread = new HandlerThread("VdHostReader");
            readerThread.start();
            Handler readerHandler = new Handler(readerThread.getLooper());

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
            imageReader.setOnImageAvailableListener(VdHost::onImageAvailable, readerHandler);

            virtualDisplay = createTrustedVirtualDisplay(hostCtx, imageReader.getSurface(), width, height, dpi);
            if (virtualDisplay == null || virtualDisplay.getDisplay() == null) {
                sendError("特权进程创建受信 VirtualDisplay 失败");
                cleanup();
                System.exit(1);
                return;
            }

            int displayId = virtualDisplay.getDisplay().getDisplayId();
            System.err.println("[VdHost] Created trusted VirtualDisplay displayId=" + displayId + " uid=" + Process.myUid());
            sendReady(displayId);

            Looper.loop();
        } catch (Throwable t) {
            String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
            System.err.println("[VdHost] Fatal: " + msg);
            t.printStackTrace(System.err);
            sendError(msg);
            cleanup();
            System.exit(1);
        }
    }

    @SuppressLint("PrivateApi")
    private static Context createHostContext() {
        Context base = null;
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method sysMain = atCls.getDeclaredMethod("systemMain");
            sysMain.setAccessible(true);
            Object at = sysMain.invoke(null);
            if (at != null) {
                Method getSysCtx = atCls.getDeclaredMethod("getSystemContext");
                getSysCtx.setAccessible(true);
                base = (Context) getSysCtx.invoke(at);
            }
        } catch (Throwable t) {
            System.err.println("[VdHost] ActivityThread.systemMain fallback: " + t.getMessage());
        }
        final String pkg = (Process.myUid() == 0) ? "android" : "com.android.shell";
        return new ContextWrapper(base) {
            @Override
            public String getPackageName() {
                return pkg;
            }

            @Override
            public String getOpPackageName() {
                return pkg;
            }

            @Override
            public String getAttributionTag() {
                return null;
            }

            @Override
            public Context getApplicationContext() {
                return this;
            }
        };
    }

    @SuppressLint("PrivateApi")
    private static VirtualDisplay createTrustedVirtualDisplay(Context ctx, Surface surface, int w, int h, int density) throws Exception {
        Class<?> dmgCls = Class.forName("android.hardware.display.DisplayManagerGlobal");
        Method getInstance = dmgCls.getDeclaredMethod("getInstance");
        getInstance.setAccessible(true);
        Object dmg = getInstance.invoke(null);
        if (dmg == null) throw new IllegalStateException("DisplayManagerGlobal.getInstance() returned null");

        int[] flagCandidates = new int[]{
            FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT
                | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP,
            FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT
                | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS | FLAG_TRUSTED,
            FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED,
            FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH
        };

        Throwable lastErr = null;
        for (int flags : flagCandidates) {
            try {
                VirtualDisplay vd = tryCreateWithFlags(dmg, ctx, surface, w, h, density, flags);
                if (vd != null && vd.getDisplay() != null) {
                    System.err.println("[VdHost] VirtualDisplay created with flags=0x" + Integer.toHexString(flags));
                    return vd;
                }
            } catch (Throwable t) {
                lastErr = t.getCause() != null ? t.getCause() : t;
                System.err.println("[VdHost] flags=0x" + Integer.toHexString(flags) + " failed: " + lastErr.getMessage());
            }
        }
        if (lastErr instanceof Exception) throw (Exception) lastErr;
        throw new RuntimeException(lastErr != null ? lastErr : new IllegalStateException("All flag candidates failed"));
    }

    @SuppressLint("PrivateApi")
    private static VirtualDisplay tryCreateWithFlags(Object dmg, Context ctx, Surface surface, int w, int h, int density, int flags) throws Exception {
        // Android 11+ (API 30+): VirtualDisplayConfig.Builder
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Class<?> cfgCls = Class.forName("android.hardware.display.VirtualDisplayConfig");
                Class<?> builderCls = Class.forName("android.hardware.display.VirtualDisplayConfig$Builder");
                Constructor<?> ctor = builderCls.getConstructor(String.class, int.class, int.class, int.class);
                Object builder = ctor.newInstance("DukoVirtualDisplay", w, h, density);
                builderCls.getMethod("setSurface", Surface.class).invoke(builder, surface);
                builderCls.getMethod("setFlags", int.class).invoke(builder, flags);
                Object cfg = builderCls.getMethod("build").invoke(builder);

                for (Method m : dmg.getClass().getDeclaredMethods()) {
                    if (!"createVirtualDisplay".equals(m.getName())) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 5 && pts[2].equals(cfgCls)) {
                        m.setAccessible(true);
                        Object arg4 = Executor.class.isAssignableFrom(pts[4])
                            ? (Executor) Runnable::run
                            : new Handler(Looper.getMainLooper());
                        Object res = m.invoke(dmg, ctx, null, cfg, null, arg4);
                        if (res instanceof VirtualDisplay) return (VirtualDisplay) res;
                    } else if (pts.length == 4 && pts[1].equals(cfgCls)) {
                        m.setAccessible(true);
                        Object arg3 = Executor.class.isAssignableFrom(pts[3])
                            ? (Executor) Runnable::run
                            : new Handler(Looper.getMainLooper());
                        Object res = m.invoke(dmg, ctx, cfg, null, arg3);
                        if (res instanceof VirtualDisplay) return (VirtualDisplay) res;
                    } else if (pts.length == 3 && pts[0].equals(cfgCls)) {
                        m.setAccessible(true);
                        Object arg2 = Executor.class.isAssignableFrom(pts[2])
                            ? (Executor) Runnable::run
                            : new Handler(Looper.getMainLooper());
                        Object res = m.invoke(dmg, cfg, null, arg2);
                        if (res instanceof VirtualDisplay) return (VirtualDisplay) res;
                    }
                }
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                if (cause instanceof SecurityException) throw (SecurityException) cause;
                System.err.println("[VdHost] VirtualDisplayConfig path error: " + cause.getMessage());
            }
        }

        // Legacy fallback (Android 8~10)
        for (Method m : dmg.getClass().getDeclaredMethods()) {
            if (!"createVirtualDisplay".equals(m.getName())) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length >= 10 && pts[2].equals(String.class)) {
                m.setAccessible(true);
                Object[] invokeArgs = new Object[pts.length];
                invokeArgs[0] = ctx;
                invokeArgs[1] = null;
                invokeArgs[2] = "DukoVirtualDisplay";
                invokeArgs[3] = w;
                invokeArgs[4] = h;
                invokeArgs[5] = density;
                invokeArgs[6] = surface;
                invokeArgs[7] = flags;
                invokeArgs[8] = null;
                invokeArgs[9] = new Handler(Looper.getMainLooper());
                if (pts.length >= 11) invokeArgs[10] = null;
                Object res = m.invoke(dmg, invokeArgs);
                if (res instanceof VirtualDisplay) return (VirtualDisplay) res;
            }
        }
        return null;
    }

    private static void onImageAvailable(ImageReader reader) {
        Image img = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null) return;
            long now = SystemClock.uptimeMillis();
            if (lastFrameAt > 0 && (now - lastFrameAt) < MIN_FRAME_INTERVAL_MS) {
                return;
            }
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return;
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            if (pixelStride <= 0) return;
            int rowPadding = rowStride - pixelStride * width;
            Bitmap raw = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
            raw.copyPixelsFromBuffer(buffer);
            Bitmap frame = (raw.getWidth() == width && raw.getHeight() == height)
                ? raw
                : Bitmap.createBitmap(raw, 0, 0, width, height);
            if (frame != raw) raw.recycle();

            ByteArrayOutputStream baos = new ByteArrayOutputStream(32 * 1024);
            frame.compress(Bitmap.CompressFormat.JPEG, 70, baos);
            frame.recycle();

            lastFrameAt = now;
            sendFrame(baos.toByteArray());
        } catch (Throwable ignored) {
        } finally {
            if (img != null) {
                try { img.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static void sendReady(int displayId) {
        synchronized (writeLock) {
            try {
                protoOut.writeInt(MAGIC);
                protoOut.writeInt(TYPE_READY);
                protoOut.writeInt(displayId);
                protoOut.flush();
            } catch (Exception ignored) {}
        }
    }

    private static void sendFrame(byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return;
        synchronized (writeLock) {
            try {
                protoOut.writeInt(MAGIC);
                protoOut.writeInt(TYPE_FRAME);
                protoOut.writeInt(jpeg.length);
                protoOut.write(jpeg);
                protoOut.flush();
            } catch (Exception e) {
                cleanup();
                System.exit(0);
            }
        }
    }

    private static void sendError(String message) {
        synchronized (writeLock) {
            try {
                byte[] bytes = (message == null ? "unknown error" : message).getBytes("UTF-8");
                protoOut.writeInt(MAGIC);
                protoOut.writeInt(TYPE_ERROR);
                protoOut.writeInt(bytes.length);
                protoOut.write(bytes);
                protoOut.flush();
            } catch (Exception ignored) {}
        }
    }

    private static void cleanup() {
        try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) {}
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) {}
        imageReader = null;
        virtualDisplay = null;
    }
}
