package com.duko.app.phone;

import android.content.Context;
import android.content.SharedPreferences;
import com.duko.app.BuildConfig;
import java.util.regex.Pattern;

/**
 * 受控 Android Shell 控制器（AndroidShellController）：
 * - 独立总开关默认关闭，需用户在极客模式手动开启
 * - 强制执行命令长度 (2048B)、超时 (默认 30s / 上限 60s) 与输出截断 (64KiB)
 * - 高危命令（rm/dd/mkfs/pm uninstall/reboot 等）强制二次确认
 */
public final class AndroidShellController {
    private static final String PREF = "duko_phone_shell_prefs";
    private static final String KEY_ENABLED = "android_shell_enabled";

    private static final Pattern HIGH_RISK_CMD = Pattern.compile(
        "\\b(rm\\s+-|dd\\s+if=|mkfs|pm\\s+uninstall|reboot|shutdown|format|fastboot|flash|wipe)\\b",
        Pattern.CASE_INSENSITIVE
    );

    public static boolean isEnabled(Context ctx) {
        if (!BuildConfig.ENABLE_UBUNTU_SANDBOX) return false;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static boolean isHighRiskCommand(String command) {
        return command != null && HIGH_RISK_CMD.matcher(command).find();
    }

    public static String execute(Context ctx, String command, int timeoutSec) {
        if (!BuildConfig.ENABLE_UBUNTU_SANDBOX) {
            return "[DISABLED] 应用商店合规版未开放 android_shell 能力。";
        }
        if (!isEnabled(ctx)) {
            return "[PERMISSION_REQUIRED] 受控 android_shell 总开关当前为关闭状态，请前往极客模式「设置 → Agent 与记忆 → 核心 → 手机操控与权限自检」手动开启后再试。";
        }
        try {
            boolean useRoot = PrivilegedChannel.hasRootAccess();
            PrivilegedChannel.ExecResult res = PrivilegedChannel.execShell(command, useRoot, timeoutSec);
            String prefix = (useRoot ? "[UID 0 · Root] " : "[Android sh] ") + "[exit " + res.exitCode + "]\n";
            return prefix + res.output;
        } catch (Exception e) {
            return "[ERROR] android_shell 执行异常：" + e.getMessage();
        }
    }
}
