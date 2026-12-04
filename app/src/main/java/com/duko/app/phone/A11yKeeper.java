package com.duko.app.phone;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import com.duko.app.DukoLogger;

/**
 * 无障碍自动保活器（A11yKeeper）：
 * 针对国产 ROM 后台静默关闭无障碍服务的问题，在拥有 WRITE_SECURE_SETTINGS 或 Root 通道时
 * 自动将 DukoA11yService 重新写入 ENABLED_ACCESSIBILITY_SERVICES 并拉活。
 */
public final class A11yKeeper {
    public static String tryRevive(Context ctx) {
        if (DukoA11yService.isConnected()) {
            return "无障碍服务当前运行正常，无需拉活 ✓";
        }
        String component = new ComponentName(ctx, DukoA11yService.class).flattenToString();

        // 1. 优先尝试直接通过 WRITE_SECURE_SETTINGS 写入（无需 Root）
        if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED) {
            try {
                String existing = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                String next = (existing == null || existing.isEmpty())
                    ? component
                    : (existing.contains(component) ? existing : (existing + ":" + component));
                Settings.Secure.putString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
                Settings.Secure.putInt(ctx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                DukoLogger.log("A11Y_KEEPER", "Revived via WRITE_SECURE_SETTINGS");
                return "已通过安全设置通道重新拉活无障碍服务 ✓";
            } catch (Exception e) {
                DukoLogger.log("A11Y_KEEPER", "WRITE_SECURE_SETTINGS failed: " + e.getMessage());
            }
        }

        // 2. 尝试通过 Root 或 Shizuku 通道自动授权并拉活
        if (PrivilegedChannel.hasPrivilegedShell()) {
            try {
                String pkg = ctx.getPackageName();
                String cmd = "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS && " +
                    "CUR=$(settings get secure enabled_accessibility_services); " +
                    "if [ -z \"$CUR\" ] || [ \"$CUR\" = \"null\" ]; then NEW=\"" + component + "\"; " +
                    "elif echo \"$CUR\" | grep -q \"" + component + "\"; then NEW=\"$CUR\"; " +
                    "else NEW=\"$CUR:" + component + "\"; fi; " +
                    "settings put secure enabled_accessibility_services \"$NEW\" && " +
                    "settings put secure accessibility_enabled 1";
                PrivilegedChannel.ExecResult r = PrivilegedChannel.execPrivileged(cmd, 10);
                if (r.exitCode == 0) {
                    DukoLogger.log("A11Y_KEEPER", "Revived via privileged shell");
                    return "已通过特权通道自动授权并拉活无障碍服务 ✓";
                }
                return "特权通道拉活返回异常 (exit " + r.exitCode + "): " + r.output;
            } catch (Exception e) {
                return "特权通道拉活失败：" + e.getMessage();
            }
        }

        return "当前未授予 WRITE_SECURE_SETTINGS 且无 Root，请前往系统「无障碍」手动开启督客 Duko（或通过电脑执行 adb shell pm grant " + ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS）。";
    }
}
