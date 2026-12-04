package com.duko.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 督客 Duko 全局开发者日志记录器：
 * - 开启后自动记录软件所有界面操作、模型请求、工具调用、沙箱命令及完整输出
 * - 优先写入 /storage/emulated/0/DukoShare/logs/duko_yyyyMMdd.log（无存储权限时回退至应用私有目录）
 */
public final class DukoLogger {
    private static volatile DukoLogger instance;
    private static final Object FILE_LOCK = new Object();

    private final Context ctx;
    private final SharedPreferences prefs;

    private DukoLogger(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = this.ctx.getSharedPreferences("duko_dev_prefs", Context.MODE_PRIVATE);
    }

    public static void init(Context ctx) {
        if (instance == null) {
            synchronized (DukoLogger.class) {
                if (instance == null) instance = new DukoLogger(ctx);
            }
        }
    }

    public static DukoLogger get(Context ctx) {
        if (instance == null && ctx != null) init(ctx);
        return instance;
    }

    public static void log(String tag, String message) {
        DukoLogger inst = instance;
        if (inst == null || !inst.isEnabled()) return;
        inst.writeLine(tag, message);
    }

    public boolean isEnabled() {
        return prefs.getBoolean("dev_log_enabled", false);
    }

    public void setEnabled(boolean enabled) {
        prefs.edit().putBoolean("dev_log_enabled", enabled).apply();
        if (enabled) {
            writeLine("DEV", "===== 开发者日志记录已开启 (Duko v" + BuildConfig.VERSION_NAME + ") =====");
        }
    }

    public File getLogFile() {
        String day = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        String name = "duko_" + day + ".log";
        File shareLogs = new File(UbuntuSandboxManager.SHARE_DIR_PATH, "logs");
        if ((shareLogs.exists() || shareLogs.mkdirs()) && shareLogs.canWrite()) {
            return new File(shareLogs, name);
        }
        File privLogs = new File(ctx.getFilesDir(), "ubuntu-rootfs/root/logs");
        privLogs.mkdirs();
        return new File(privLogs, name);
    }

    private void writeLine(String tag, String message) {
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        String clean = message != null ? message.replace("\r", "") : "";
        PrivacyMasker masker = PrivacyMasker.get(ctx);
        if (masker != null && masker.shouldMaskLog()) {
            clean = masker.maskForLog(clean);
        }
        String line = "[" + ts + "] [" + tag + "] " + clean + "\n";
        synchronized (FILE_LOCK) {
            try {
                File f = getLogFile();
                if (f.getParentFile() != null) f.getParentFile().mkdirs();
                // 单文件超过 4MB 时自动截断保留后半段，防止占满空间
                if (f.exists() && f.length() > 4 * 1024 * 1024) {
                    String tail = readTailInternal(f, 512 * 1024);
                    try (FileOutputStream fos = new FileOutputStream(f, false)) {
                        fos.write(tail.getBytes(StandardCharsets.UTF_8));
                    }
                }
                try (FileOutputStream fos = new FileOutputStream(f, true)) {
                    fos.write(line.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {}
        }
    }

    public String readRecentLogs(int maxChars) {
        synchronized (FILE_LOCK) {
            File f = getLogFile();
            if (!f.exists() || f.length() == 0) return "(当前暂无日志记录)";
            return readTailInternal(f, maxChars);
        }
    }

    private String readTailInternal(File f, int maxChars) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String l;
            while ((l = br.readLine()) != null) {
                sb.append(l).append("\n");
                if (sb.length() > maxChars + 4096) {
                    sb.delete(0, sb.length() - maxChars);
                }
            }
        } catch (Exception e) {
            return "(读取日志失败: " + e.getMessage() + ")";
        }
        if (sb.length() > maxChars) {
            return sb.substring(sb.length() - maxChars);
        }
        return sb.toString();
    }

    public void clearLogs() {
        synchronized (FILE_LOCK) {
            File f = getLogFile();
            if (f.exists()) f.delete();
        }
    }
}
