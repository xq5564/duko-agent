package com.duko.app.phone;

import android.content.Context;
import com.duko.app.DukoLogger;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 渐进式特权通道探测与执行器（PrivilegedChannel — 免 Shizuku）：
 * 探测优先级：Root (UID 0) -> 内置 ADB 无线调试 (UID 2000) -> 仅 L1 无障碍。
 * 执行严格受限于长度上限 (2048B)、超时上限 (60s) 与输出截断 (64KiB)。
 */
public final class PrivilegedChannel {
    public enum ChannelType {
        ROOT,
        ADB_WIRELESS_READY,
        ADB_WIRELESS_PAIRED,
        L1_ONLY
    }

    public static final int MAX_CMD_BYTES = 2048;
    public static final int MAX_OUTPUT_BYTES = 64 * 1024;
    public static final int DEFAULT_TIMEOUT_SEC = 30;
    public static final int MAX_TIMEOUT_SEC = 60;

    private static volatile Context appCtx = null;
    private static volatile Boolean cachedRoot = null;
    private static volatile long cachedRootAt = 0L;

    public static final class ExecResult {
        public final int exitCode;
        public final String output;
        public final boolean truncated;

        public ExecResult(int exitCode, String output, boolean truncated) {
            this.exitCode = exitCode;
            this.output = output;
            this.truncated = truncated;
        }
    }

    public static void init(Context ctx) {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
    }

    public static ChannelType detect(Context ctx) {
        init(ctx);
        if (hasRootAccess()) return ChannelType.ROOT;
        if (isAdbWirelessConnected()) return ChannelType.ADB_WIRELESS_READY;
        if (isAdbWirelessPaired(ctx)) return ChannelType.ADB_WIRELESS_PAIRED;
        return ChannelType.L1_ONLY;
    }

    public static String describe(Context ctx) {
        ChannelType t = detect(ctx);
        switch (t) {
            case ROOT: return "Root (UID 0) 已就绪";
            case ADB_WIRELESS_READY: return "内置 ADB 无线调试 (UID 2000) 已连接";
            case ADB_WIRELESS_PAIRED: return "ADB 无线调试已配对（待连接无线调试）";
            default: return "未配对 ADB 无线调试（仅 L1 无障碍）";
        }
    }

    public static String shortChannelLabel(Context ctx) {
        ChannelType t = detect(ctx);
        switch (t) {
            case ROOT: return "Root 虚拟屏";
            case ADB_WIRELESS_READY:
            case ADB_WIRELESS_PAIRED:
                return "ADB 虚拟屏";
            default: return "后台虚拟屏";
        }
    }

    public static boolean hasPrivilegedShell() {
        return hasRootAccess() || isAdbWirelessConnected();
    }

    public static boolean isAdbWirelessConnected() {
        try {
            DukoAdbManager mgr = DukoAdbManager.getIfInitialized();
            if (mgr == null && appCtx != null) {
                mgr = DukoAdbManager.getInstance(appCtx);
            }
            return mgr != null && mgr.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isAdbWirelessPaired(Context ctx) {
        init(ctx);
        if (appCtx == null) return false;
        try {
            return DukoAdbManager.getInstance(appCtx).isPaired();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean tryConnectAdbWireless(Context ctx, long timeoutMs) {
        init(ctx);
        if (appCtx == null) return false;
        try {
            return DukoAdbManager.getInstance(appCtx).ensureConnected(timeoutMs);
        } catch (Throwable t) {
            DukoLogger.log("ADB", "tryConnectAdbWireless failed: " + t.getMessage());
            return false;
        }
    }

    public static String readVdHostLogTail() {
        if (appCtx == null) return "";
        try {
            return DukoAdbManager.getInstance(appCtx).readVdHostLogTail();
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean hasRootAccess() {
        long now = System.currentTimeMillis();
        Boolean cached = cachedRoot;
        if (cached != null && (now - cachedRootAt) < 30_000L) {
            return cached;
        }
        Process p = null;
        boolean ok = false;
        try {
            p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            if (p.waitFor(2, TimeUnit.SECONDS)) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line = br.readLine();
                    ok = line != null && line.contains("uid=0");
                }
            } else {
                p.destroyForcibly();
            }
        } catch (Exception ignored) {
            ok = false;
        } finally {
            if (p != null) {
                try { p.destroyForcibly(); } catch (Exception ignored) {}
            }
        }
        cachedRoot = ok;
        cachedRootAt = now;
        return ok;
    }

    /**
     * 启动一个长驻特权进程（Root 或内置 ADB 无线调试），保持 stdout 二进制帧流纯净（用于 VdHost）
     */
    public static Process startPrivilegedProcess(String command) throws Exception {
        if (hasRootAccess()) {
            DukoLogger.log("ANDROID_SHELL", "[root-proc] " + command);
            ProcessBuilder pb = new ProcessBuilder("su", "-c", command);
            pb.redirectErrorStream(false);
            return pb.start();
        }
        if (appCtx != null) {
            DukoAdbManager mgr = DukoAdbManager.getInstance(appCtx);
            if (mgr.isConnected() || mgr.isPaired()) {
                return mgr.startProcess(command);
            }
        }
        return null;
    }

    /**
     * 优先通过 Root (UID 0) 或内置 ADB 无线调试 (UID 2000) 执行特权 Shell 命令
     */
    public static ExecResult execPrivileged(String command, int timeoutSec) throws Exception {
        if (command == null || command.trim().isEmpty()) {
            return new ExecResult(1, "命令不能为空", false);
        }
        byte[] cmdBytes = command.getBytes(StandardCharsets.UTF_8);
        if (cmdBytes.length > MAX_CMD_BYTES) {
            return new ExecResult(1, "安全拦截：命令长度超过上限 (" + MAX_CMD_BYTES + " bytes)", false);
        }
        if (hasRootAccess()) {
            return execShell(command, true, timeoutSec);
        }
        if (appCtx != null) {
            DukoAdbManager mgr = DukoAdbManager.getInstance(appCtx);
            if (mgr.isConnected() || mgr.isPaired()) {
                return mgr.execCommand(command, timeoutSec);
            }
        }
        return new ExecResult(1, "[PERMISSION_REQUIRED] 尚未连接内置 ADB 无线调试，请前往「设置 → Agent 与记忆 → 手机操控与权限自检」切换 ADB 虚拟屏并在通知栏完成配对。", false);
    }

    /**
     * 在受控配额内执行 Android Shell 命令（优先 su / 内置 ADB 无线调试，否则回退普通 sh）
     */
    public static ExecResult execShell(String command, boolean useRoot, int timeoutSec) throws Exception {
        if (command == null || command.trim().isEmpty()) {
            return new ExecResult(1, "命令不能为空", false);
        }
        byte[] cmdBytes = command.getBytes(StandardCharsets.UTF_8);
        if (cmdBytes.length > MAX_CMD_BYTES) {
            return new ExecResult(1, "安全拦截：命令长度超过上限 (" + MAX_CMD_BYTES + " bytes)", false);
        }
        int safeTimeout = Math.max(1, Math.min(MAX_TIMEOUT_SEC, timeoutSec <= 0 ? DEFAULT_TIMEOUT_SEC : timeoutSec));

        if (useRoot && !hasRootAccess() && appCtx != null) {
            DukoAdbManager mgr = DukoAdbManager.getInstance(appCtx);
            if (mgr.isConnected() || mgr.isPaired()) {
                return mgr.execCommand(command, safeTimeout);
            }
        }

        ProcessBuilder pb = useRoot
            ? new ProcessBuilder("su", "-c", command)
            : new ProcessBuilder("/system/bin/sh", "-c", command);
        pb.redirectErrorStream(true);

        DukoLogger.log("ANDROID_SHELL", (useRoot ? "[root] " : "[sh] ") + command);
        Process proc = pb.start();
        return collectProcessOutput(proc, safeTimeout);
    }

    private static ExecResult collectProcessOutput(Process proc, int safeTimeout) throws Exception {
        try { proc.getOutputStream().close(); } catch (Exception ignored) {}

        StringBuilder sb = new StringBuilder();
        boolean[] truncated = {false};
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() + line.length() + 1 > MAX_OUTPUT_BYTES) {
                        truncated[0] = true;
                        break;
                    }
                    sb.append(line).append("\n");
                }
            } catch (Exception ignored) {}
        });
        reader.start();

        boolean finished = proc.waitFor(safeTimeout, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            reader.join(500);
            return new ExecResult(124, sb.toString().trim() + "\n[TIMEOUT] 命令超过 " + safeTimeout + " 秒已强制终止", true);
        }
        reader.join(1000);
        int code = proc.exitValue();
        String out = sb.toString().trim();
        if (truncated[0]) out += "\n...[输出已达 64KiB 安全上限并截断]";
        return new ExecResult(code, out.isEmpty() ? "(无输出)" : out, truncated[0]);
    }
}
