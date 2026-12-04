package com.duko.app.phone;

import com.duko.app.DukoLogger;

/**
 * L3 Root 底层输入注入驱动（RootInputDriver）：
 * 当设备具备 Root 权限且 L1 无障碍手势被风控页面/自绘界面拦截时，自动回退使用 UID 0 `input` 注入。
 */
public final class RootInputDriver {
    public static boolean tapXY(int x, int y) {
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execShell("input tap " + x + " " + y, true, 5);
            DukoLogger.log("ROOT_INPUT", "tap " + x + "," + y + " -> exit " + r.exitCode);
            return r.exitCode == 0;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean swipe(int x1, int y1, int x2, int y2, int durationMs) {
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execShell(
                "input swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + Math.max(120, durationMs), true, 6
            );
            return r.exitCode == 0;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean pressKey(String code) {
        int keyCode = -1;
        String c = code == null ? "" : code.toLowerCase().trim();
        switch (c) {
            case "back": keyCode = 4; break;
            case "home": keyCode = 3; break;
            case "recents": keyCode = 187; break;
            case "enter": keyCode = 66; break;
            default: break;
        }
        if (keyCode < 0) return false;
        try {
            PrivilegedChannel.ExecResult r = PrivilegedChannel.execShell("input keyevent " + keyCode, true, 5);
            return r.exitCode == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
