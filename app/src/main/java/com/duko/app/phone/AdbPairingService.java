package com.duko.app.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import com.duko.app.DukoLogger;
import com.duko.app.MainActivity;
import io.github.muntashirakon.adb.android.AdbMdns;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 督客内置 ADB 无线调试通知栏配对服务（AdbPairingService）：
 * - 用户选择「ADB 虚拟屏」后立即常驻前台并弹出带 RemoteInput 输入框的通知
 * - 后台通过 mDNS 自动监听 `_adb-tls-pairing._tcp` 配对端口与 `_adb-tls-connect._tcp` 连接端口
 * - 用户在「开发者选项 → 无线调试 → 使用配对码配对设备」页面无需切回督客，
 *   直接下拉通知栏点击「输入配对码」在通知内提交 6 位配对码即可完成 SPAKE2/TLS 配对并自动连接
 */
public final class AdbPairingService extends Service {
    public static final String ACTION_START = "com.duko.app.action.ADB_PAIR_START";
    public static final String ACTION_SUBMIT_CODE = "com.duko.app.action.ADB_PAIR_SUBMIT";
    public static final String ACTION_CANCEL = "com.duko.app.action.ADB_PAIR_CANCEL";

    private static final String CHANNEL_ID = "duko_adb_pairing";
    private static final int NOTIF_ID = 41021;
    private static final String KEY_PAIRING_CODE = "key_adb_pairing_code";
    private static final long AUTO_STOP_MS = 10 * 60 * 1000L;

    private static final Pattern HOST_PORT_CODE = Pattern.compile(
        "^(?:([0-9]{1,3}(?:\\.[0-9]{1,3}){3})[:\\s]+)?([0-9]{4,5})[:\\s,]+([0-9]{6})$"
    );

    private static volatile boolean running = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable timeoutStopTask = this::stopPairingAndCancelNotif;

    private NotificationManager nm;
    private WifiManager.MulticastLock multicastLock;
    private AdbMdns pairingMdns;
    private AdbMdns connectMdns;

    private volatile String discoveredPairingHost = null;
    private volatile int discoveredPairingPort = -1;
    private volatile String discoveredConnectHost = null;
    private volatile int discoveredConnectPort = -1;
    private volatile boolean pairingInFlight = false;

    public static boolean isRunning() {
        return running;
    }

    public static void start(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, AdbPairingService.class);
        i.setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Exception e) {
            DukoLogger.log("ADB_PAIR", "start service failed: " + e.getMessage());
        }
    }

    public static void stop(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, AdbPairingService.class);
        i.setAction(ACTION_CANCEL);
        try {
            app.startService(i);
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        PrivilegedChannel.init(this);
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        ensureChannel();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_CANCEL.equals(action)) {
            stopPairingAndCancelNotif();
            return START_NOT_STICKY;
        }
        if (ACTION_SUBMIT_CODE.equals(action)) {
            handleSubmittedCode(intent);
            return START_NOT_STICKY;
        }

        // ACTION_START：立即进入前台服务并开始监听无线调试 mDNS
        running = true;
        pairingInFlight = false;
        discoveredPairingHost = null;
        discoveredPairingPort = -1;
        discoveredConnectHost = null;
        discoveredConnectPort = -1;

        Notification initNotif = buildInputNotification(
            "等待无线调试配对码",
            "请前往「开发者选项 → 无线调试 → 使用配对码配对设备」，出现配对码后直接下拉通知栏点击「输入配对码」（切勿切回督客）",
            false
        );
        startForegroundCompat(initNotif);
        startMdnsDiscovery();
        mainHandler.removeCallbacks(timeoutStopTask);
        mainHandler.postDelayed(timeoutStopTask, AUTO_STOP_MS);
        return START_NOT_STICKY;
    }

    private void startMdnsDiscovery() {
        stopMdnsDiscovery();
        multicastLock = DukoAdbManager.acquireMulticastLock(this);
        try {
            pairingMdns = new AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_PAIRING, (hostAddress, port) -> {
                if (hostAddress != null && port > 0) {
                    String host = hostAddress.getHostAddress();
                    boolean isNew = (port != discoveredPairingPort) || !host.equals(discoveredPairingHost);
                    discoveredPairingHost = host;
                    discoveredPairingPort = port;
                    DukoLogger.log("ADB_PAIR", "Discovered pairing service " + host + ":" + port);
                    if (isNew && !pairingInFlight) {
                        updateNotification(buildInputNotification(
                            "已发现配对服务（端口 " + port + "）",
                            "请直接点击下方「输入配对码」输入 6 位数字并发送，无需切回督客 App",
                            true
                        ));
                    }
                } else if (port <= 0) {
                    discoveredPairingPort = -1;
                }
            });
            pairingMdns.start();
        } catch (Exception e) {
            DukoLogger.log("ADB_PAIR", "Start pairing mDNS failed: " + e.getMessage());
        }

        try {
            connectMdns = new AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_CONNECT, (hostAddress, port) -> {
                if (hostAddress != null && port > 0) {
                    discoveredConnectHost = hostAddress.getHostAddress();
                    discoveredConnectPort = port;
                    DukoLogger.log("ADB_PAIR", "Discovered connect service " + discoveredConnectHost + ":" + port);
                }
            });
            connectMdns.start();
        } catch (Exception e) {
            DukoLogger.log("ADB_PAIR", "Start connect mDNS failed: " + e.getMessage());
        }
    }

    private void stopMdnsDiscovery() {
        try { if (pairingMdns != null) pairingMdns.stop(); } catch (Exception ignored) {}
        try { if (connectMdns != null) connectMdns.stop(); } catch (Exception ignored) {}
        pairingMdns = null;
        connectMdns = null;
        DukoAdbManager.releaseMulticastLock(multicastLock);
        multicastLock = null;
    }

    private void handleSubmittedCode(Intent intent) {
        Bundle results = RemoteInput.getResultsFromIntent(intent);
        CharSequence rawSeq = results != null ? results.getCharSequence(KEY_PAIRING_CODE) : null;
        String raw = rawSeq != null ? rawSeq.toString().trim() : "";
        if (raw.isEmpty()) {
            updateNotification(buildInputNotification(
                "配对码不能为空",
                "请点击下方「输入配对码」直接输入 6 位数字（若未自动发现端口，可输入「端口 配对码」）",
                false
            ));
            return;
        }

        pairingInFlight = true;
        updateNotification(buildProgressNotification("正在配对 ADB 无线调试…", "正在与本机 adbd 完成加密握手，请稍候"));

        worker.execute(() -> {
            try {
                String targetHost = discoveredPairingHost;
                int targetPort = discoveredPairingPort;
                String pairingCode = "";

                Matcher m = HOST_PORT_CODE.matcher(raw);
                if (m.matches()) {
                    if (m.group(1) != null && !m.group(1).isEmpty()) targetHost = m.group(1);
                    targetPort = Integer.parseInt(m.group(2));
                    pairingCode = m.group(3);
                } else {
                    String digits = raw.replaceAll("[^0-9]", "");
                    if (digits.length() == 6) {
                        pairingCode = digits;
                    } else if (digits.length() >= 10 && digits.length() <= 11) {
                        // 容错：用户直接连输了 4~5 位端口 + 6 位配对码
                        int split = digits.length() - 6;
                        targetPort = Integer.parseInt(digits.substring(0, split));
                        pairingCode = digits.substring(split);
                    }
                }

                if (pairingCode.length() != 6) {
                    pairingInFlight = false;
                    updateNotification(buildInputNotification(
                        "配对码格式有误",
                        "请输入 6 位数字配对码（或「端口 配对码」，如 37845 123456）",
                        true
                    ));
                    return;
                }

                // 若 mDNS 尚未解析完配对端口，短暂等待 2.5s
                if (targetPort <= 0) {
                    long deadline = System.currentTimeMillis() + 2500L;
                    while (discoveredPairingPort <= 0 && System.currentTimeMillis() < deadline) {
                        Thread.sleep(150);
                    }
                    if (discoveredPairingPort > 0) {
                        targetHost = discoveredPairingHost;
                        targetPort = discoveredPairingPort;
                    }
                }

                if (targetPort <= 0) {
                    pairingInFlight = false;
                    updateNotification(buildInputNotification(
                        "未自动发现配对端口",
                        "请确认系统「使用配对码配对设备」弹窗仍处于打开状态；也可直接点下方输入「端口 配对码」（例如 37845 " + pairingCode + "）",
                        true
                    ));
                    return;
                }

                if (targetHost == null || targetHost.isEmpty()) targetHost = "127.0.0.1";
                DukoAdbManager mgr = DukoAdbManager.getInstance(this);
                boolean paired = mgr.pairWireless(targetHost, targetPort, pairingCode);
                if (!paired) {
                    pairingInFlight = false;
                    updateNotification(buildInputNotification(
                        "配对失败，请重试",
                        "配对码可能已过期或输入有误，请重新打开「使用配对码配对设备」后点击下方重新输入",
                        true
                    ));
                    return;
                }

                updateNotification(buildProgressNotification("配对成功，正在连接无线调试…", "即将激活督客后台虚拟屏通道"));
                boolean connected = connectAfterPairing(mgr);
                finishWithSuccess(connected);
            } catch (Exception e) {
                DukoLogger.log("ADB_PAIR", "Pair failed: " + e.getMessage());
                pairingInFlight = false;
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                updateNotification(buildInputNotification(
                    "配对未成功，请重新输入",
                    "原因：" + (msg.length() > 70 ? msg.substring(0, 70) + "…" : msg) + "。请保持配对码弹窗打开，点下方重新输入",
                    true
                ));
            }
        });
    }

    private boolean connectAfterPairing(DukoAdbManager mgr) {
        try {
            // 优先使用已发现的 connect 服务端口，否则等待 mDNS 最多 3 秒再走自动重连
            long deadline = System.currentTimeMillis() + 3000L;
            while (discoveredConnectPort <= 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(150);
            }
            boolean ok = false;
            if (discoveredConnectPort > 0) {
                String ch = (discoveredConnectHost != null && !discoveredConnectHost.isEmpty())
                    ? discoveredConnectHost : "127.0.0.1";
                try {
                    ok = mgr.connectDirect(ch, discoveredConnectPort);
                } catch (Exception e) {
                    DukoLogger.log("ADB_PAIR", "connectDirect after pair failed: " + e.getMessage());
                }
            }
            if (!ok) {
                ok = mgr.ensureConnected(7000);
            }
            if (ok) {
                try {
                    PrivilegedChannel.ExecResult r = mgr.execCommand("id", 5);
                    DukoLogger.log("ADB_PAIR", "ADB verified id -> exit=" + r.exitCode + " out=" + r.output);
                } catch (Exception ignored) {}
            }
            return ok;
        } catch (Exception e) {
            DukoLogger.log("ADB_PAIR", "connectAfterPairing err: " + e.getMessage());
            return false;
        }
    }

    private void finishWithSuccess(boolean connected) {
        running = false;
        pairingInFlight = false;
        mainHandler.removeCallbacks(timeoutStopTask);
        stopMdnsDiscovery();
        DukoAdbManager.notifyStateChanged();

        String title = connected ? "ADB 无线调试已就绪" : "ADB 无线调试配对成功";
        String body = connected
            ? "已完成配对并成功连接本机无线调试（免 Shizuku），点击返回督客即可使用后台虚拟屏！"
            : "配对已保存！请确认「无线调试」总开关已开启，返回督客使用虚拟屏时将自动连接。";
        Notification doneNotif = buildSuccessNotification(title, body);

        mainHandler.post(() -> {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_DETACH);
                } else {
                    stopForeground(true);
                }
                if (nm != null) nm.notify(NOTIF_ID, doneNotif);
            } catch (Exception ignored) {}
            stopSelf();
        });
    }

    private void stopPairingAndCancelNotif() {
        running = false;
        pairingInFlight = false;
        mainHandler.removeCallbacks(timeoutStopTask);
        stopMdnsDiscovery();
        mainHandler.post(() -> {
            try { stopForeground(true); } catch (Exception ignored) {}
            try { if (nm != null) nm.cancel(NOTIF_ID); } catch (Exception ignored) {}
            stopSelf();
        });
    }

    private Notification buildInputNotification(String title, String body, boolean alertNow) {
        String hint = discoveredPairingPort > 0
            ? ("输入 6 位配对码（端口 " + discoveredPairingPort + "）")
            : "输入 6 位配对码（或「端口 配对码」）";
        RemoteInput remoteInput = new RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel(hint)
            .build();

        Intent submitIntent = new Intent(this, AdbPairingService.class);
        submitIntent.setAction(ACTION_SUBMIT_CODE);
        int replyFlags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent replyPi = PendingIntent.getService(this, 101, submitIntent, replyFlags);

        Notification.Action.Builder replyAction = new Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_send),
            "输入配对码",
            replyPi
        ).addRemoteInput(remoteInput);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            replyAction.setAllowGeneratedReplies(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            replyAction.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY);
        }

        Intent cancelIntent = new Intent(this, AdbPairingService.class);
        cancelIntent.setAction(ACTION_CANCEL);
        int cancelFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent cancelPi = PendingIntent.getService(this, 102, cancelIntent, cancelFlags);
        Notification.Action cancelAction = new Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "取消",
            cancelPi
        ).build();

        // 注意：故意不设置跳转到 MainActivity 的 contentIntent，防止误点通知主体切回 App 导致系统关闭配对码弹窗
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(!alertNow)
            .addAction(replyAction.build())
            .addAction(cancelAction);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private Notification buildProgressNotification(String title, String body) {
        return new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build();
    }

    private Notification buildSuccessNotification(String title, String body) {
        Intent openApp = new Intent(this, MainActivity.class);
        openApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 103, openApp, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setOngoing(false)
            .build();
    }

    private void updateNotification(Notification notif) {
        mainHandler.post(() -> {
            try {
                if (nm != null) nm.notify(NOTIF_ID, notif);
            } catch (Exception ignored) {}
        });
    }

    private void startForegroundCompat(Notification notif) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void ensureChannel() {
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "ADB 无线调试配对",
                NotificationManager.IMPORTANCE_HIGH
            );
            ch.setDescription("用于在通知栏直接输入 Android 无线调试 6 位配对码，无需切回督客");
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        mainHandler.removeCallbacks(timeoutStopTask);
        stopMdnsDiscovery();
        worker.shutdownNow();
        super.onDestroy();
    }
}
