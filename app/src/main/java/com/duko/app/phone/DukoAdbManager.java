package com.duko.app.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import com.duko.app.DukoLogger;
import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbPairingRequiredException;
import io.github.muntashirakon.adb.AdbStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/**
 * 督客内置 Android 11+ ADB 无线调试管理器（免 Shizuku / 免 Root）：
 * 1. 生成并持久化 10 年有效期的 RSA-2048 私钥与 X.509 v3 证书（一次配对长期复用）
 * 2. 基于 libadb-android + Conscrypt 实现完整 TLS 1.3 + SPAKE2 无线配对与自动重连
 * 3. 通过 ADB `exec:` 8-bit 原始管道支持单条命令执行与长驻二进制进程（如 VdHost）
 */
public final class DukoAdbManager extends AbsAdbConnectionManager {
    private static final String PREFS_NAME = "duko_adb_wireless";
    private static final String KEY_PAIRED = "adb_paired";
    private static final String KEY_LAST_HOST = "adb_last_host";
    private static final String KEY_LAST_PORT = "adb_last_port";
    private static final String KEY_FILE_NAME = "duko_adb_key.pk8";
    private static final String CERT_FILE_NAME = "duko_adb_cert.der";
    private static final String RC_MARKER = "__DUKO_RC__";
    public static final String VD_HOST_LOG_PATH = "/data/local/tmp/duko_vd_host.log";

    private static volatile DukoAdbManager instance = null;
    private static final Set<Runnable> stateListeners = new CopyOnWriteArraySet<>();

    private final Context appCtx;
    private final SharedPreferences prefs;
    private final Object connectLock = new Object();
    private final PrivateKey privateKey;
    private final Certificate certificate;

    public static DukoAdbManager getInstance(Context ctx) throws Exception {
        if (instance == null) {
            synchronized (DukoAdbManager.class) {
                if (instance == null) {
                    instance = new DukoAdbManager(ctx.getApplicationContext());
                }
            }
        }
        return instance;
    }

    public static DukoAdbManager getIfInitialized() {
        return instance;
    }

    public static void addStateListener(Runnable listener) {
        if (listener != null) stateListeners.add(listener);
    }

    public static void removeStateListener(Runnable listener) {
        if (listener != null) stateListeners.remove(listener);
    }

    public static void notifyStateChanged() {
        for (Runnable r : stateListeners) {
            try { r.run(); } catch (Exception ignored) {}
        }
    }

    private DukoAdbManager(Context ctx) throws Exception {
        this.appCtx = ctx;
        this.prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        setApi(Build.VERSION.SDK_INT);
        setTimeout(8, TimeUnit.SECONDS);
        setThrowOnUnauthorised(true);

        Object[] loaded = loadOrCreateKeyPair(ctx);
        this.privateKey = (PrivateKey) loaded[0];
        this.certificate = (Certificate) loaded[1];
    }

    private static Object[] loadOrCreateKeyPair(Context ctx) throws Exception {
        File keyFile = new File(ctx.getFilesDir(), KEY_FILE_NAME);
        File certFile = new File(ctx.getFilesDir(), CERT_FILE_NAME);
        if (keyFile.exists() && certFile.exists() && keyFile.length() > 0 && certFile.length() > 0) {
            try {
                byte[] keyBytes = readFileBytes(keyFile);
                byte[] certBytes = readFileBytes(certFile);
                PrivateKey pk = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
                Certificate cert = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(certBytes));
                return new Object[]{pk, cert};
            } catch (Exception e) {
                DukoLogger.log("ADB", "Load saved ADB keypair failed, regenerating: " + e.getMessage());
            }
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        X500Name subject = new X500Name("CN=DukoAgent");
        BigInteger serial = new BigInteger(64, new SecureRandom()).abs();
        if (serial.equals(BigInteger.ZERO)) serial = BigInteger.ONE;
        Date notBefore = new Date(System.currentTimeMillis() - 86_400_000L);
        Date notAfter = new Date(System.currentTimeMillis() + 10L * 365L * 86_400_000L);

        JcaX509v3CertificateBuilder certBuilder = new JcaX509v3CertificateBuilder(
            subject, serial, notBefore, notAfter, subject, kp.getPublic()
        );
        JcaX509ExtensionUtils extUtils = new JcaX509ExtensionUtils();
        certBuilder.addExtension(Extension.subjectKeyIdentifier, false, extUtils.createSubjectKeyIdentifier(kp.getPublic()));

        ContentSigner signer = new JcaContentSignerBuilder("SHA512withRSA").build(kp.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(certBuilder.build(signer));

        writeFileBytes(keyFile, kp.getPrivate().getEncoded());
        writeFileBytes(certFile, cert.getEncoded());
        DukoLogger.log("ADB", "Generated persistent 10-year ADB RSA-2048 keypair & X.509 cert");
        return new Object[]{kp.getPrivate(), cert};
    }

    @Override
    protected PrivateKey getPrivateKey() {
        return privateKey;
    }

    @Override
    protected Certificate getCertificate() {
        return certificate;
    }

    @Override
    protected String getDeviceName() {
        return "DukoAgent";
    }

    public boolean isPaired() {
        return prefs.getBoolean(KEY_PAIRED, false);
    }

    public void setPaired(boolean paired) {
        prefs.edit().putBoolean(KEY_PAIRED, paired).apply();
        notifyStateChanged();
    }

    public String getLastHost() {
        return prefs.getString(KEY_LAST_HOST, "");
    }

    public int getLastPort() {
        return prefs.getInt(KEY_LAST_PORT, -1);
    }

    private void saveLastEndpoint(String host, int port) {
        SharedPreferences.Editor ed = prefs.edit().putBoolean(KEY_PAIRED, true);
        if (host != null && !host.isEmpty()) ed.putString(KEY_LAST_HOST, host);
        if (port > 0) ed.putInt(KEY_LAST_PORT, port);
        ed.apply();
    }

    public boolean pairWireless(String host, int port, String pairingCode) throws Exception {
        String h = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();
        String code = pairingCode == null ? "" : pairingCode.replaceAll("\\s+", "");
        DukoLogger.log("ADB", "Pairing wireless ADB at " + h + ":" + port);
        boolean ok = super.pair(h, port, code);
        if (ok) {
            prefs.edit().putBoolean(KEY_PAIRED, true).putString(KEY_LAST_HOST, h).apply();
            DukoLogger.log("ADB", "Wireless ADB pairing succeeded!");
            notifyStateChanged();
        }
        return ok;
    }

    public boolean connectDirect(String host, int port) throws Exception {
        synchronized (connectLock) {
            String h = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();
            disconnectQuietly();
            DukoLogger.log("ADB", "Connecting ADB directly to " + h + ":" + port);
            boolean ok = super.connect(h, port);
            if (ok) {
                saveLastEndpoint(h, port);
                DukoLogger.log("ADB", "ADB direct connect succeeded (" + h + ":" + port + ")");
                notifyStateChanged();
            }
            return ok;
        }
    }

    public boolean ensureConnected(long timeoutMs) {
        synchronized (connectLock) {
            if (isConnected()) return true;

            String lastHost = getLastHost();
            int lastPort = getLastPort();
            if (!lastHost.isEmpty() && lastPort > 0) {
                try {
                    if (super.connect(lastHost, lastPort)) {
                        saveLastEndpoint(lastHost, lastPort);
                        notifyStateChanged();
                        return true;
                    }
                } catch (AdbPairingRequiredException e) {
                    DukoLogger.log("ADB", "Saved endpoint requires pairing again");
                    setPaired(false);
                    return false;
                } catch (Exception e) {
                    DukoLogger.log("ADB", "Fast reconnect " + lastHost + ":" + lastPort + " failed: " + e.getMessage());
                    disconnectQuietly();
                }
            }

            WifiManager.MulticastLock mLock = acquireMulticastLock(appCtx);
            try {
                try {
                    if (super.connectTls(appCtx, Math.max(2500L, timeoutMs))) {
                        saveLastEndpoint(getHostAddress(), -1);
                        DukoLogger.log("ADB", "ADB TLS auto-connect succeeded host=" + getHostAddress());
                        notifyStateChanged();
                        return true;
                    }
                } catch (AdbPairingRequiredException e) {
                    DukoLogger.log("ADB", "TLS auto-connect requires pairing");
                    setPaired(false);
                    return false;
                } catch (Exception e) {
                    DukoLogger.log("ADB", "TLS auto-connect failed: " + e.getMessage());
                    disconnectQuietly();
                }

                try {
                    if (super.connectTcp(appCtx, Math.min(2000L, timeoutMs))) {
                        saveLastEndpoint(getHostAddress(), -1);
                        DukoLogger.log("ADB", "ADB TCP auto-connect succeeded host=" + getHostAddress());
                        notifyStateChanged();
                        return true;
                    }
                } catch (Exception e) {
                    DukoLogger.log("ADB", "TCP auto-connect failed: " + e.getMessage());
                    disconnectQuietly();
                }
            } finally {
                releaseMulticastLock(mLock);
            }
            return false;
        }
    }

    public void disconnectQuietly() {
        try {
            super.disconnect();
        } catch (Exception ignored) {}
    }

    public void resetPairing() {
        synchronized (connectLock) {
            disconnectQuietly();
            prefs.edit().putBoolean(KEY_PAIRED, false).remove(KEY_LAST_PORT).apply();
            notifyStateChanged();
        }
    }

    public PrivilegedChannel.ExecResult execCommand(String command, int timeoutSec) throws Exception {
        if (!ensureConnected(5000)) {
            return new PrivilegedChannel.ExecResult(1, "[PERMISSION_REQUIRED] 内置 ADB 无线调试尚未连接，请先开启无线调试并完成配对。", false);
        }
        try {
            return execCommandOnce(command, timeoutSec);
        } catch (IOException ioe) {
            DukoLogger.log("ADB", "ADB stream IO error, reconnecting once: " + ioe.getMessage());
            disconnectQuietly();
            if (!ensureConnected(5000)) {
                throw ioe;
            }
            return execCommandOnce(command, timeoutSec);
        }
    }

    private PrivilegedChannel.ExecResult execCommandOnce(String command, int timeoutSec) throws Exception {
        int safeTimeout = Math.max(1, Math.min(PrivilegedChannel.MAX_TIMEOUT_SEC,
            timeoutSec <= 0 ? PrivilegedChannel.DEFAULT_TIMEOUT_SEC : timeoutSec));
        String wrapped = "{ " + command + " ; } 2>&1; printf '\\n" + RC_MARKER + "%d\\n' $?";
        String service = "exec:sh -c " + shellSingleQuote(wrapped);
        DukoLogger.log("ANDROID_SHELL", "[adb-wireless] " + command);

        AdbStream stream = openStream(service);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        boolean[] truncated = {false};
        IOException[] readErr = {null};
        Thread reader = new Thread(() -> {
            try (InputStream is = stream.openInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    int remain = PrivilegedChannel.MAX_OUTPUT_BYTES - baos.size();
                    if (remain <= 0) {
                        truncated[0] = true;
                        break;
                    }
                    baos.write(buf, 0, Math.min(n, remain));
                }
            } catch (IOException e) {
                readErr[0] = e;
            }
        }, "DukoAdbExecReader");
        reader.setDaemon(true);
        reader.start();
        reader.join(safeTimeout * 1000L);

        boolean timedOut = reader.isAlive();
        try { stream.close(); } catch (Exception ignored) {}
        if (timedOut) {
            reader.join(400);
            String partial = new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
            return new PrivilegedChannel.ExecResult(124,
                partial + "\n[TIMEOUT] 命令超过 " + safeTimeout + " 秒已强制终止", true);
        }
        if (readErr[0] != null && baos.size() == 0) {
            throw readErr[0];
        }

        String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        int exitCode = 0;
        int markerIdx = raw.lastIndexOf(RC_MARKER);
        if (markerIdx >= 0) {
            String tail = raw.substring(markerIdx + RC_MARKER.length()).trim();
            raw = raw.substring(0, markerIdx);
            try {
                int nl = tail.indexOf('\n');
                exitCode = Integer.parseInt((nl >= 0 ? tail.substring(0, nl) : tail).trim());
            } catch (Exception ignored) {}
        }
        String out = raw.trim();
        if (truncated[0]) out += "\n...[输出已达 64KiB 安全上限并截断]";
        return new PrivilegedChannel.ExecResult(exitCode, out.isEmpty() ? "(无输出)" : out, truncated[0]);
    }

    /**
     * 通过 ADB `exec:` 8-bit 原始管道启动长驻特权进程（如 VdHost），
     * stderr 重定向至日志文件以保证 stdout 二进制帧流绝对纯净。
     */
    public Process startProcess(String command) throws Exception {
        if (!ensureConnected(5000)) {
            return null;
        }
        String full = command + " 2>" + VD_HOST_LOG_PATH;
        String service = "exec:sh -c " + shellSingleQuote(full);
        DukoLogger.log("ANDROID_SHELL", "[adb-proc] " + command);
        try {
            AdbStream stream = openStream(service);
            return new AdbProcess(stream);
        } catch (IOException ioe) {
            disconnectQuietly();
            if (!ensureConnected(5000)) throw ioe;
            AdbStream stream = openStream(service);
            return new AdbProcess(stream);
        }
    }

    public String readVdHostLogTail() {
        try {
            PrivilegedChannel.ExecResult r = execCommand("tail -n 25 " + VD_HOST_LOG_PATH + " 2>/dev/null", 4);
            return r.output != null ? r.output.trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    public static WifiManager.MulticastLock acquireMulticastLock(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiManager.MulticastLock lock = wm.createMulticastLock("duko_adb_mdns");
                lock.setReferenceCounted(false);
                lock.acquire();
                return lock;
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static void releaseMulticastLock(WifiManager.MulticastLock lock) {
        try {
            if (lock != null && lock.isHeld()) lock.release();
        } catch (Exception ignored) {}
    }

    private static String shellSingleQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    private static byte[] readFileBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) baos.write(buf, 0, n);
            return baos.toByteArray();
        }
    }

    private static void writeFileBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }

    private static final class AdbProcess extends Process {
        private final AdbStream stream;
        private final InputStream in;
        private final OutputStream out;
        private final InputStream err = new ByteArrayInputStream(new byte[0]);

        AdbProcess(AdbStream stream) {
            this.stream = stream;
            this.in = stream.openInputStream();
            this.out = stream.openOutputStream();
        }

        @Override public OutputStream getOutputStream() { return out; }
        @Override public InputStream getInputStream() { return in; }
        @Override public InputStream getErrorStream() { return err; }
        @Override public boolean isAlive() { return !stream.isClosed(); }

        @Override
        public int waitFor() throws InterruptedException {
            while (!stream.isClosed()) {
                Thread.sleep(100);
            }
            return 0;
        }

        @Override
        public int exitValue() {
            if (!stream.isClosed()) throw new IllegalThreadStateException("ADB stream still open");
            return 0;
        }

        @Override
        public void destroy() {
            try { out.close(); } catch (Exception ignored) {}
            try { stream.close(); } catch (Exception ignored) {}
        }

        @Override
        public Process destroyForcibly() {
            destroy();
            return this;
        }
    }
}
