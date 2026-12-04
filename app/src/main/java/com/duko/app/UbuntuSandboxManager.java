package com.duko.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.system.Os;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 真实 ARM64 PRoot + Ubuntu 24.04.5 Base RootFS 管理器（无需 Root，兼容 Android 10-16）
 * 已完整打包 libproot.so + libproot-loader.so + libtalloc.so + libandroid-shmem.so
 */
public final class UbuntuSandboxManager {
    public interface LineLogger {
        void onLine(String line);
    }

    public static final class ToolTaskState {
        public final String key;
        public final String displayName;
        public final boolean uninstalling;
        public volatile int progress;
        public volatile boolean running;
        public volatile int exitCode;

        public ToolTaskState(String key, String displayName, boolean uninstalling) {
            this.key = key;
            this.displayName = displayName;
            this.uninstalling = uninstalling;
            this.progress = 3;
            this.running = true;
            this.exitCode = -1;
        }
    }

    public interface TaskListener {
        void onTaskProgress(String key, ToolTaskState state);
        void onTaskLog(String key, String line);
        void onTaskFinished(String key, ToolTaskState state);
    }

    private static final String PREF_NAME = "duko_sandbox_prefs";
    private static final String KEY_SHARE_MOUNT_ENABLED = "share_mount_enabled";
    private static final ConcurrentHashMap<String, ToolTaskState> ACTIVE_TASKS = new ConcurrentHashMap<>();
    private static final StringBuilder RECENT_LOG_BUF = new StringBuilder();
    private static final Pattern PCT_PATTERN = Pattern.compile("(\\d{1,3})(?:\\.\\d+)?%");
    private static volatile TaskListener taskListener = null;

    public static void setTaskListener(TaskListener listener) {
        taskListener = listener;
    }

    public static ToolTaskState getActiveTask(String key) {
        ToolTaskState s = ACTIVE_TASKS.get(key);
        return (s != null && s.running) ? s : null;
    }

    public static boolean hasActiveTasks() {
        for (ToolTaskState s : ACTIVE_TASKS.values()) {
            if (s.running) return true;
        }
        return false;
    }

    public static String getRecentTaskLogs() {
        synchronized (RECENT_LOG_BUF) {
            return RECENT_LOG_BUF.toString();
        }
    }

    private static void appendRecentLog(String line) {
        synchronized (RECENT_LOG_BUF) {
            RECENT_LOG_BUF.append(line).append("\n");
            if (RECENT_LOG_BUF.length() > 16000) {
                RECENT_LOG_BUF.delete(0, RECENT_LOG_BUF.length() - 12000);
            }
        }
    }

    public boolean startToolTask(String key, String displayName, boolean uninstalling, String cmd) {
        ToolTaskState existing = ACTIVE_TASKS.get(key);
        if (existing != null && existing.running) return false;

        ToolTaskState state = new ToolTaskState(key, displayName, uninstalling);
        ACTIVE_TASKS.put(key, state);

        String startLine = "[Duko] 开始" + (uninstalling ? "卸载 " : "安装 ") + displayName + " ...";
        appendRecentLog(startLine);
        TaskListener l0 = taskListener;
        if (l0 != null) {
            l0.onTaskLog(key, startLine);
            l0.onTaskProgress(key, state);
        }

        new Thread(() -> {
            int code = -1;
            try {
                code = execInUbuntu(cmd, line -> {
                    String clean = line.replaceAll("\\u001B\\[[;\\d]*[ -/]*[@-~]", "").trim();
                    if (clean.isEmpty()) return;
                    String tagged = "[" + key + "] " + clean;
                    appendRecentLog(tagged);
                    int next = estimateProgress(state.progress, clean, uninstalling);
                    if (next > state.progress) state.progress = next;
                    TaskListener l = taskListener;
                    if (l != null) {
                        l.onTaskLog(key, tagged);
                        l.onTaskProgress(key, state);
                    }
                });
            } catch (Exception e) {
                String err = "[" + key + "] [Error] " + e.getMessage();
                appendRecentLog(err);
                TaskListener l = taskListener;
                if (l != null) l.onTaskLog(key, err);
            } finally {
                state.exitCode = code;
                state.progress = 100;
                state.running = false;
                ACTIVE_TASKS.remove(key);
                String endLine = "[Duko] " + displayName + (uninstalling ? " 卸载" : " 安装") +
                    (code == 0 ? "完成 ✓" : ("结束 (exit " + code + ")"));
                appendRecentLog(endLine);
                TaskListener l = taskListener;
                if (l != null) {
                    l.onTaskLog(key, endLine);
                    l.onTaskFinished(key, state);
                }
            }
        }).start();
        return true;
    }

    private static int estimateProgress(int cur, String line, boolean uninstalling) {
        int next = cur;
        String lower = line.toLowerCase();
        if (uninstalling) {
            if (lower.contains("reading") || lower.contains("building")) next = Math.max(next, 18);
            else if (lower.contains("removing") || lower.contains("purging")) next = Math.max(next, Math.min(86, cur + 12));
            else if (lower.contains("processing triggers") || lower.contains("autoremove")) next = Math.max(next, 92);
            else next = Math.max(next, Math.min(94, cur + 6));
            return Math.min(98, next);
        }

        Matcher m = PCT_PATTERN.matcher(line);
        if (m.find()) {
            try {
                int pct = Integer.parseInt(m.group(1));
                if (pct >= 0 && pct <= 100) {
                    if (line.contains("#") || lower.contains("node")) {
                        // curl 下载 Node 阶段占总进度 10%..36%
                        next = Math.max(next, 10 + (pct * 26) / 100);
                    } else {
                        next = Math.max(next, Math.min(95, pct));
                    }
                }
            } catch (Exception ignored) {}
        }

        if (line.contains("[1/3]")) next = Math.max(next, 10);
        else if (line.contains("[2/3]")) next = Math.max(next, 38);
        else if (line.contains("[3/3]")) next = Math.max(next, 96);
        else if (lower.startsWith("hit:") || lower.startsWith("ign:")) next = Math.max(next, Math.min(20, cur + 2));
        else if (lower.contains("reading package lists") || lower.contains("building dependency")) next = Math.max(next, 24);
        else if (lower.startsWith("get:")) next = Math.max(next, Math.min(54, cur + 3));
        else if (lower.startsWith("fetched ")) next = Math.max(next, 58);
        else if (lower.contains("unpacking ")) next = Math.max(next, Math.min(78, cur + 3));
        else if (lower.contains("setting up ")) next = Math.max(next, Math.min(94, cur + 3));
        else if (lower.contains("processing triggers")) next = Math.max(next, 96);
        else if (lower.contains("npm http") || lower.contains("reify:")) next = Math.max(next, Math.min(88, cur + 1));
        else if (lower.startsWith("added ") && lower.contains("package")) next = Math.max(next, 94);
        else if (cur < 90) next = Math.max(next, cur + 1);

        return Math.min(98, next);
    }

    public static final class ProcessControl {
        private volatile Process proc;
        private volatile boolean stoppedByUser = false;

        void attach(Process p) {
            this.proc = p;
            if (stoppedByUser && p != null) {
                try { p.destroy(); } catch (Exception ignored) {}
                try { p.destroyForcibly(); } catch (Exception ignored) {}
            }
        }

        public void stop() {
            stoppedByUser = true;
            Process p = proc;
            if (p != null) {
                new Thread(() -> {
                    try { p.destroy(); } catch (Exception ignored) {}
                    try { p.destroyForcibly(); } catch (Exception ignored) {}
                }).start();
            }
        }

        public boolean isStoppedByUser() {
            return stoppedByUser;
        }
    }

    public static final String NODE24_VERSION = "v24.22.3";
    public static final String NODE24_URL =
        "https://npmmirror.com/mirrors/node/v24.22.3/node-v24.22.3-linux-arm64.tar.xz";

    /**
     * 确保沙箱内 Node.js >= 24.9.0（@deepseek-ai/dsh 依赖 import.meta.main 与 Node >=24.9.0；
     * 若当前版本低于 24.9 则原地升级 /usr/local/node 到 v24.22.3 ARM64，保留已安装的全局 npm 包）。
     */
    public static String getEnsureNode24Script() {
        return
            "NODE_VER=$(node -v 2>/dev/null | sed 's/^v//' || echo 0.0.0); " +
            "NODE_MAJ=$(echo \"$NODE_VER\" | cut -d. -f1); " +
            "NODE_MIN=$(echo \"$NODE_VER\" | cut -d. -f2); " +
            "if [ \"${NODE_MAJ:-0}\" -lt 24 ] || { [ \"${NODE_MAJ:-0}\" -eq 24 ] && [ \"${NODE_MIN:-0}\" -lt 9 ]; }; then " +
            "  echo \"[Duko] 当前 Node=v$NODE_VER (DeepSeek Harness 需 >=24.9.0)，正在原地升级 Node.js " + NODE24_VERSION + " ARM64...\"; " +
            "  command -v curl >/dev/null || (apt-get update && apt-get install -y curl xz-utils ca-certificates); " +
            "  command -v xz >/dev/null || apt-get install -y xz-utils; " +
            "  curl -fL --progress-bar " + NODE24_URL + " -o /tmp/node24.tar.xz && " +
            "  rm -rf /usr/local/node && mkdir -p /usr/local/node && " +
            "  tar -xJf /tmp/node24.tar.xz -C /usr/local/node --strip-components=1 && rm -f /tmp/node24.tar.xz && " +
            "  ln -sf /usr/local/node/bin/node /usr/local/bin/node && " +
            "  ln -sf /usr/local/node/bin/npm /usr/local/bin/npm && " +
            "  ln -sf /usr/local/node/bin/npx /usr/local/bin/npx && " +
            "  echo \"[Duko] Node.js 升级完成: $(node -v)\"; " +
            "fi; " +
            "export PATH=/usr/local/node/bin:/usr/local/bin:$PATH";
    }

    public static final String DEFAULT_ROOTFS_URL =
        "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz";

    private static final String[] FALLBACK_URLS = {
        "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
        "https://mirrors.ustc.edu.cn/ubuntu-cdimage/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
        "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
    };

    private final Context ctx;
    private final File rootfsDir;
    private final File libShimDir;
    private final File cacheTmpDir;

    public UbuntuSandboxManager(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.rootfsDir = new File(this.ctx.getFilesDir(), "ubuntu-rootfs");
        this.libShimDir = new File(this.ctx.getFilesDir(), "proot-lib");
        this.cacheTmpDir = new File(this.ctx.getCacheDir(), "proot-tmp");
    }

    public Context getContext() { return ctx; }

    public File getRootfsDir() { return rootfsDir; }

    public boolean isDeployed() {
        return new File(rootfsDir, "usr/bin/bash").exists() || new File(rootfsDir, "bin/bash").exists();
    }

    public boolean isToolInstalled(String toolKey) {
        if (!isDeployed()) return false;
        switch (toolKey) {
            case "python":
                return existsInRootfs("usr/bin/python3", "usr/local/bin/python3");
            case "nodejs":
                return existsInRootfs("usr/bin/node", "usr/local/bin/node");
            case "ssh":
                return existsInRootfs("usr/bin/ssh", "usr/local/bin/ssh");
            case "java":
                return existsInRootfs("usr/bin/java", "usr/local/bin/java");
            case "go":
                return existsInRootfs("usr/bin/go", "usr/local/go/bin/go", "usr/local/bin/go");
            case "rust":
                return existsInRootfs("usr/bin/cargo", "root/.cargo/bin/cargo", "usr/local/bin/cargo");
            case "pi":
                return existsInRootfs("usr/local/bin/pi", "usr/bin/pi", "usr/local/node/bin/pi", "root/.npm-global/bin/pi");
            case "dsh":
                return existsInRootfs("usr/local/bin/dsh", "usr/bin/dsh", "usr/local/node/bin/dsh", "root/.npm-global/bin/dsh");
            default:
                return false;
        }
    }

    private boolean existsInRootfs(String... relPaths) {
        for (String rel : relPaths) {
            if (new File(rootfsDir, rel).exists()) return true;
        }
        return false;
    }

    public static final String SHARE_DIR_PATH = "/storage/emulated/0/DukoShare";
    private static final String[] SHARE_CATEGORIES = {"文档", "表格", "图片", "代码", "站点", "skills", "logs", "压缩包", "其他"};

    public File getRootHomeDir() {
        File home = new File(rootfsDir, "root");
        if (!home.exists()) home.mkdirs();
        return home;
    }

    public File getShareDir() {
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) return new File(ext, "DukoShare");
        } catch (Exception ignored) {}
        return new File(SHARE_DIR_PATH);
    }

    public boolean isShareMountEnabled() {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_SHARE_MOUNT_ENABLED, true);
    }

    public void setShareMountEnabled(boolean enabled) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit().putBoolean(KEY_SHARE_MOUNT_ENABLED, enabled).apply();
        DukoLogger.log("SANDBOX", "Share mount enabled -> " + enabled);
    }

    public boolean isShareMounted() {
        return isShareMountEnabled() && ensureShareDirs();
    }

    public boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }

    public static void requestStoragePermission(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
            } catch (Exception e) {
                Intent i = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                activity.startActivity(i);
            }
        }
    }

    public boolean ensureShareDirs() {
        if (!hasStoragePermission()) return false;
        try {
            File base = getShareDir();
            if (!base.exists()) base.mkdirs();
            for (String cat : SHARE_CATEGORIES) {
                File sub = new File(base, cat);
                if (!sub.exists()) sub.mkdirs();
            }
            return base.exists() && base.isDirectory();
        } catch (Exception e) {
            return false;
        }
    }

    public boolean hasProotBinary() {
        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        return new File(nativeDir, "libproot.so").exists()
            && new File(nativeDir, "libtalloc.so").exists()
            && new File(nativeDir, "libandroid-shmem.so").exists();
    }

    private void ensureLibTallocShim() throws Exception {
        if (!libShimDir.exists()) libShimDir.mkdirs();
        if (!cacheTmpDir.exists()) cacheTmpDir.mkdirs();
        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        File target = new File(nativeDir, "libtalloc.so");
        File link = new File(libShimDir, "libtalloc.so.2");
        try { Os.remove(link.getAbsolutePath()); } catch (Exception ignored) {}
        if (target.exists()) {
            try { Os.symlink(target.getAbsolutePath(), link.getAbsolutePath()); } catch (Exception ignored) {}
        }
    }

    public void reset(LineLogger log) {
        log.onLine("[Ubuntu] 正在清空旧 RootFS 目录...");
        deleteRecursive(rootfsDir);
        log.onLine("[OK] 终端环境已重置，点击「一键部署终端」可重新部署。");
    }

    public void deployUbuntu(String preferredUrl, LineLogger log) throws Exception {
        File archive = new File(ctx.getCacheDir(), "ubuntu-24.04-arm64.tar.gz");
        List<String> candidates = new ArrayList<>();
        if (preferredUrl != null && !preferredUrl.isEmpty()) candidates.add(preferredUrl);
        for (String u : FALLBACK_URLS) {
            if (!candidates.contains(u)) candidates.add(u);
        }

        Exception lastErr = null;
        boolean downloadedOk = false;
        for (String urlStr : candidates) {
            try {
                log.onLine("[1/3] 正在下载 Ubuntu 24.04.5 ARM64 RootFS...");
                log.onLine("镜像源: " + urlStr);
                downloadFile(urlStr, archive, log);
                downloadedOk = true;
                break;
            } catch (Exception e) {
                lastErr = e;
                log.onLine("[Warn] 当前镜像源下载失败 (" + e.getMessage() + ")，尝试切换备用源...");
            }
        }
        if (!downloadedOk) {
            throw new Exception("所有镜像源下载失败: " + (lastErr != null ? lastErr.getMessage() : "unknown"));
        }

        log.onLine("[2/3] 正在解压 Ubuntu RootFS（支持 usrmerge 符号链接与 PAX 扩展头）...");
        deleteRecursive(rootfsDir);
        rootfsDir.mkdirs();
        extractTarGz(archive, rootfsDir);
        archive.delete();

        log.onLine("[3/3] 正在配置 DNS 与清华 Ubuntu Ports APT 源...");
        writeText(new File(rootfsDir, "etc/resolv.conf"), "nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 8.8.8.8\n");
        String sources =
            "Types: deb\n" +
            "URIs: http://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports/\n" +
            "Suites: noble noble-updates noble-security\n" +
            "Components: main restricted universe multiverse\n" +
            "Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg\n";
        writeText(new File(rootfsDir, "etc/apt/sources.list.d/ubuntu.sources"), sources);
        new File(rootfsDir, "root").mkdirs();
        new File(rootfsDir, "tmp").mkdirs();

        ensureLibTallocShim();
        log.onLine("[OK] Ubuntu 24.04.5 ARM64 解压完成，正在启动 PRoot 自检...");
        int code = execInUbuntu("cat /etc/os-release | head -n 2 && uname -m", log);
        if (code == 0) {
            log.onLine("[OK] Ubuntu 24.04 PRoot 沙箱已完全就绪！");
        } else {
            log.onLine("[Warn] PRoot 自检退出码: " + code);
        }
    }

    private void downloadFile(String urlStr, File dest, LineLogger log) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; ARM64) Duko/1.6");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code);
        }
        long total = conn.getContentLengthLong();
        long downloaded = 0;
        long lastLoggedMb = -1;
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                downloaded += n;
                long mb = downloaded / (1024 * 1024);
                if (mb != lastLoggedMb && mb % 5 == 0) {
                    lastLoggedMb = mb;
                    String totStr = total > 0 ? (" / " + (total / (1024 * 1024)) + " MB") : "";
                    log.onLine("  下载进度: " + mb + " MB" + totStr);
                }
            }
        }
        if (downloaded < 5 * 1024 * 1024) {
            throw new Exception("下载文件体积异常 (" + downloaded + " bytes)");
        }
        log.onLine("[OK] 下载完成 (" + (downloaded / (1024 * 1024)) + " MB)");
    }

    public int execInUbuntu(String command, LineLogger log) throws Exception {
        return execInUbuntu(command, log, null);
    }

    public int execInUbuntu(String command, LineLogger log, ProcessControl ctrl) throws Exception {
        if (!isDeployed()) {
            throw new Exception("Ubuntu 沙箱尚未部署，请先去「设置 → 本地沙箱 → 一键部署沙箱」");
        }
        if (!hasProotBinary()) {
            throw new Exception("缺少 ARM64 PRoot 原生库（请确认安装的是 Direct 极客版且手机为 ARM64 架构）");
        }
        ensureLibTallocShim();

        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        File proot = new File(nativeDir, "libproot.so");

        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("--link2symlink");
        args.add("-0");
        args.add("-r");
        args.add(rootfsDir.getAbsolutePath());
        args.add("-b"); args.add("/dev");
        args.add("-b"); args.add("/proc");
        args.add("-b"); args.add("/sys");
        if (isShareMountEnabled() && ensureShareDirs()) {
            File m1 = new File(rootfsDir, "storage/emulated/0/DukoShare");
            File m2 = new File(rootfsDir, "sdcard/DukoShare");
            File m3 = new File(rootfsDir, "root/DukoShare");
            m1.mkdirs();
            m2.mkdirs();
            m3.mkdirs();
            String realShare = getShareDir().getAbsolutePath();
            new File(rootfsDir, "root/.pi/skills").mkdirs();
            args.add("-b"); args.add(realShare + ":" + SHARE_DIR_PATH);
            args.add("-b"); args.add(realShare + ":/sdcard/DukoShare");
            args.add("-b"); args.add(realShare + ":/root/DukoShare");
            args.add("-b"); args.add(realShare + "/skills:/root/.pi/skills");
        } else if (isShareMountEnabled()) {
            // 未授所有文件访问权限时，兜底挂载无需权限的应用外部共享目录
            File extFallback = ctx.getExternalFilesDir("DukoShare");
            if (extFallback != null) {
                for (String cat : SHARE_CATEGORIES) new File(extFallback, cat).mkdirs();
                new File(rootfsDir, "root/DukoShare").mkdirs();
                args.add("-b"); args.add(extFallback.getAbsolutePath() + ":/root/DukoShare");
            }
        }
        args.add("-w"); args.add("/root");
        args.add("/usr/bin/env");
        args.add("-i");
        args.add("HOME=/root");
        args.add("USER=root");
        args.add("TERM=xterm-256color");
        args.add("DEBIAN_FRONTEND=noninteractive");
        args.add("PATH=/usr/local/node/bin:/root/.npm-global/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        args.add("/usr/bin/bash");
        args.add("-c");
        args.add(command);

        DukoLogger.log("SANDBOX_CMD", "$ " + command);

        ProcessBuilder pb = new ProcessBuilder(args);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", nativeDir + ":" + libShimDir.getAbsolutePath());
        env.put("PROOT_TMP_DIR", cacheTmpDir.getAbsolutePath());
        env.put("PROOT_NO_SECCOMP", "1");
        File loader = new File(nativeDir, "libproot-loader.so");
        if (loader.exists()) env.put("PROOT_LOADER", loader.getAbsolutePath());
        File loader32 = new File(nativeDir, "libproot-loader32.so");
        if (loader32.exists()) env.put("PROOT_LOADER_32", loader32.getAbsolutePath());

        Process proc = pb.start();
        // 非交互命令立即关闭 stdin，防止 pi -p / cat / grep 等命令因等待 stdin EOF 而永久挂起
        try { proc.getOutputStream().close(); } catch (Exception ignored) {}
        if (ctrl != null) ctrl.attach(proc);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                DukoLogger.log("SANDBOX_OUT", line);
                log.onLine(line);
                if (ctrl != null && ctrl.isStoppedByUser()) break;
            }
        } catch (Exception e) {
            if (ctrl == null || !ctrl.isStoppedByUser()) {
                DukoLogger.log("SANDBOX_ERR", e.getMessage());
                throw e;
            }
        }
        if (ctrl != null && ctrl.isStoppedByUser()) {
            try { proc.destroyForcibly(); } catch (Exception ignored) {}
            DukoLogger.log("SANDBOX_CMD", "Process stopped by user (exit 130)");
            return 130;
        }
        int exitCode = proc.waitFor();
        DukoLogger.log("SANDBOX_CMD", "Command finished with exit " + exitCode);
        return exitCode;
    }

    /**
     * 启动持久化交互式 PTY Bash 会话（通过 script/python3 pty 分配真实伪终端，支持 pi / vim / python3 / ssh 等交互 TUI）
     */
    public Process startInteractivePtySession() throws Exception {
        if (!isDeployed()) {
            throw new Exception("Ubuntu 沙箱尚未部署");
        }
        if (!hasProotBinary()) {
            throw new Exception("缺少 ARM64 PRoot 原生库");
        }
        ensureLibTallocShim();

        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        File proot = new File(nativeDir, "libproot.so");

        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("--link2symlink");
        args.add("-0");
        args.add("-r");
        args.add(rootfsDir.getAbsolutePath());
        args.add("-b"); args.add("/dev");
        args.add("-b"); args.add("/proc");
        args.add("-b"); args.add("/sys");
        if (isShareMountEnabled() && ensureShareDirs()) {
            File m1 = new File(rootfsDir, "storage/emulated/0/DukoShare");
            File m2 = new File(rootfsDir, "sdcard/DukoShare");
            File m3 = new File(rootfsDir, "root/DukoShare");
            m1.mkdirs(); m2.mkdirs(); m3.mkdirs();
            String realShare = getShareDir().getAbsolutePath();
            new File(rootfsDir, "root/.pi/skills").mkdirs();
            args.add("-b"); args.add(realShare + ":" + SHARE_DIR_PATH);
            args.add("-b"); args.add(realShare + ":/sdcard/DukoShare");
            args.add("-b"); args.add(realShare + ":/root/DukoShare");
            args.add("-b"); args.add(realShare + "/skills:/root/.pi/skills");
        }
        args.add("-w"); args.add("/root");
        args.add("/usr/bin/env");
        args.add("-i");
        args.add("HOME=/root");
        args.add("USER=root");
        args.add("TERM=xterm-256color");
        args.add("COLORTERM=truecolor");
        args.add("COLUMNS=72");
        args.add("LINES=28");
        args.add("DEBIAN_FRONTEND=noninteractive");
        args.add("PATH=/usr/local/node/bin:/root/.npm-global/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        args.add("/usr/bin/bash");
        args.add("-c");
        args.add("if command -v script >/dev/null 2>&1; then exec script -qfc '/usr/bin/bash -i' /dev/null; " +
                 "elif command -v python3 >/dev/null 2>&1; then exec python3 -c 'import pty; pty.spawn([\"/usr/bin/bash\",\"-i\"])'; " +
                 "else exec /usr/bin/bash -i; fi");

        ProcessBuilder pb = new ProcessBuilder(args);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", nativeDir + ":" + libShimDir.getAbsolutePath());
        env.put("PROOT_TMP_DIR", cacheTmpDir.getAbsolutePath());
        env.put("PROOT_NO_SECCOMP", "1");
        File loader = new File(nativeDir, "libproot-loader.so");
        if (loader.exists()) env.put("PROOT_LOADER", loader.getAbsolutePath());
        File loader32 = new File(nativeDir, "libproot-loader32.so");
        if (loader32.exists()) env.put("PROOT_LOADER_32", loader32.getAbsolutePath());

        DukoLogger.log("TERM_PTY", "Starting interactive PTY bash session");
        return pb.start();
    }

    /**
     * 在 Ubuntu 沙箱内启动长驻后台命令（如 DeepSeek Harness Web UI: `dsh web`）
     */
    public Process startBackgroundCommand(String command) throws Exception {
        if (!isDeployed()) throw new Exception("Ubuntu 沙箱尚未部署");
        if (!hasProotBinary()) throw new Exception("缺少 ARM64 PRoot 原生库");
        ensureLibTallocShim();

        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        File proot = new File(nativeDir, "libproot.so");

        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("--link2symlink");
        args.add("-0");
        args.add("-r");
        args.add(rootfsDir.getAbsolutePath());
        args.add("-b"); args.add("/dev");
        args.add("-b"); args.add("/proc");
        args.add("-b"); args.add("/sys");
        if (isShareMountEnabled() && ensureShareDirs()) {
            File m1 = new File(rootfsDir, "storage/emulated/0/DukoShare");
            File m2 = new File(rootfsDir, "sdcard/DukoShare");
            File m3 = new File(rootfsDir, "root/DukoShare");
            m1.mkdirs(); m2.mkdirs(); m3.mkdirs();
            String realShare = getShareDir().getAbsolutePath();
            new File(rootfsDir, "root/.pi/skills").mkdirs();
            args.add("-b"); args.add(realShare + ":" + SHARE_DIR_PATH);
            args.add("-b"); args.add(realShare + ":/sdcard/DukoShare");
            args.add("-b"); args.add(realShare + ":/root/DukoShare");
            args.add("-b"); args.add(realShare + "/skills:/root/.pi/skills");
        }
        args.add("-w"); args.add("/root");
        args.add("/usr/bin/env");
        args.add("-i");
        args.add("HOME=/root");
        args.add("USER=root");
        args.add("TERM=xterm-256color");
        args.add("DEBIAN_FRONTEND=noninteractive");
        args.add("PATH=/usr/local/node/bin:/root/.npm-global/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        args.add("/usr/bin/bash");
        args.add("-c");
        args.add(command);

        ProcessBuilder pb = new ProcessBuilder(args);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", nativeDir + ":" + libShimDir.getAbsolutePath());
        env.put("PROOT_TMP_DIR", cacheTmpDir.getAbsolutePath());
        env.put("PROOT_NO_SECCOMP", "1");
        File loader = new File(nativeDir, "libproot-loader.so");
        if (loader.exists()) env.put("PROOT_LOADER", loader.getAbsolutePath());
        File loader32 = new File(nativeDir, "libproot-loader32.so");
        if (loader32.exists()) env.put("PROOT_LOADER_32", loader32.getAbsolutePath());

        DukoLogger.log("SANDBOX_BG", "$ " + command);
        Process p = pb.start();
        try { p.getOutputStream().close(); } catch (Exception ignored) {}
        return p;
    }

    private void writeText(File f, String text) throws Exception {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                try {
                    if (isSymlink(c)) c.delete();
                    else deleteRecursive(c);
                } catch (Exception ignored) {}
            }
        }
        f.delete();
    }

    private boolean isSymlink(File file) {
        try {
            return !file.getAbsolutePath().equals(file.getCanonicalPath());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 纯 Java POSIX/PAX tar.gz 解压器：兼容 Ubuntu 24.04 usrmerge 符号链接、PAX 扩展头与权限位
     */
    private void extractTarGz(File tarGz, File destDir) throws Exception {
        byte[] header = new byte[512];
        byte[] buf = new byte[32768];
        String longName = null;
        String longLink = null;
        String paxPath = null;
        String paxLink = null;

        try (GZIPInputStream gis = new GZIPInputStream(new BufferedInputStream(new FileInputStream(tarGz)))) {
            while (true) {
                int read = readFully(gis, header, 0, 512);
                if (read < 512 || isZeroBlock(header)) break;

                String name = parseString(header, 0, 100);
                String prefix = parseString(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                if (longName != null) { name = longName; longName = null; }
                if (paxPath != null) { name = paxPath; paxPath = null; }

                int mode = (int) parseOctal(header, 100, 8);
                long size = parseOctal(header, 124, 12);
                byte type = header[156];
                String linkName = parseString(header, 157, 100);
                if (longLink != null) { linkName = longLink; longLink = null; }
                if (paxLink != null) { linkName = paxLink; paxLink = null; }

                if (type == 'L' || type == 'K') {
                    byte[] meta = new byte[(int) size];
                    readFully(gis, meta, 0, meta.length);
                    skipPadding(gis, size);
                    String str = new String(meta, StandardCharsets.UTF_8).replace("\0", "");
                    if (type == 'L') longName = str; else longLink = str;
                    continue;
                }
                if (type == 'x' || type == 'g') {
                    byte[] meta = new byte[(int) size];
                    readFully(gis, meta, 0, meta.length);
                    skipPadding(gis, size);
                    if (type == 'x') {
                        String paxStr = new String(meta, StandardCharsets.UTF_8);
                        for (String line : paxStr.split("\n")) {
                            int sp = line.indexOf(' ');
                            if (sp <= 0) continue;
                            String kv = line.substring(sp + 1);
                            if (kv.startsWith("path=")) paxPath = kv.substring(5);
                            else if (kv.startsWith("linkpath=")) paxLink = kv.substring(9);
                        }
                    }
                    continue;
                }

                String clean = name.replaceFirst("^\\./", "").replaceFirst("^/+", "");
                if (clean.isEmpty() || clean.contains("..")) {
                    skipBytes(gis, size);
                    skipPadding(gis, size);
                    continue;
                }

                File out = new File(destDir, clean);
                if (type == '5') {
                    out.mkdirs();
                    try { Os.chmod(out.getAbsolutePath(), (mode & 0777) | 0700); } catch (Exception ignored) {}
                } else if (type == '2') {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    if (out.exists() || isSymlink(out)) out.delete();
                    try { Os.symlink(linkName, out.getAbsolutePath()); } catch (Exception ignored) {}
                } else if (type == '1') {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    String targetClean = linkName.replaceFirst("^\\./", "").replaceFirst("^/+", "");
                    File linkTarget = new File(destDir, targetClean);
                    if (out.exists() || isSymlink(out)) out.delete();
                    try { Os.link(linkTarget.getAbsolutePath(), out.getAbsolutePath()); } catch (Exception ignored) {}
                } else if (type == '0' || type == 0) {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    if (out.exists() || isSymlink(out)) out.delete();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        long rem = size;
                        while (rem > 0) {
                            int chunk = gis.read(buf, 0, (int) Math.min(buf.length, rem));
                            if (chunk <= 0) break;
                            fos.write(buf, 0, chunk);
                            rem -= chunk;
                        }
                    }
                    try { Os.chmod(out.getAbsolutePath(), (mode & 0777) | 0600); } catch (Exception ignored) {}
                } else {
                    skipBytes(gis, size);
                }
                skipPadding(gis, size);
            }
        }
    }

    private int readFully(InputStream in, byte[] b, int off, int len) throws Exception {
        int total = 0;
        while (total < len) {
            int n = in.read(b, off + total, len - total);
            if (n < 0) return total;
            total += n;
        }
        return total;
    }

    private void skipBytes(InputStream in, long count) throws Exception {
        long rem = count;
        byte[] tmp = new byte[4096];
        while (rem > 0) {
            int n = in.read(tmp, 0, (int) Math.min(tmp.length, rem));
            if (n <= 0) break;
            rem -= n;
        }
    }

    private void skipPadding(InputStream in, long size) throws Exception {
        long rem = size % 512;
        if (rem != 0) skipBytes(in, 512 - rem);
    }

    private boolean isZeroBlock(byte[] block) {
        for (byte b : block) if (b != 0) return false;
        return true;
    }

    private String parseString(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8).trim();
    }

    private long parseOctal(byte[] b, int off, int len) {
        String s = parseString(b, off, len);
        if (s.isEmpty()) return 0;
        try { return Long.parseLong(s, 8); } catch (Exception e) { return 0; }
    }
}
