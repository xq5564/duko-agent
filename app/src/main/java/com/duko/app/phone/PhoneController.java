package com.duko.app.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import com.duko.app.DukoApi;
import com.duko.app.DukoLogger;
import java.io.File;
import java.io.FileOutputStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 统一手机操控执行控制器（Phase 1：L0 系统动作 + L1 无障碍前屏操控 + SafetyGate + ControlOverlay）：
 * 权限不足时返回标准 PERMISSION_REQUIRED 引导，保持上层工具 Schema 静态固定。
 */
public final class PhoneController {
    private final Context ctx;
    private final DukoApi api;
    private final PhoneSkillStore skillStore;
    private final VirtualDisplayDriver virtualDisplay;
    private volatile Boolean runVirtualDisplayOverride = null;
    private volatile String lastFgImageDataUrl = null;

    public PhoneController(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.api = new DukoApi(this.ctx);
        this.skillStore = new PhoneSkillStore(this.ctx);
        this.virtualDisplay = new VirtualDisplayDriver(this.ctx);
    }

    public String consumeLastScreenImageDataUrl() {
        String vd = virtualDisplay.consumeLastImageDataUrl();
        if (vd != null) {
            lastFgImageDataUrl = null;
            return vd;
        }
        String fg = lastFgImageDataUrl;
        lastFgImageDataUrl = null;
        return fg;
    }

    public void setRunVirtualDisplayOverride(Boolean forceVirtualDisplay) {
        this.runVirtualDisplayOverride = forceVirtualDisplay;
    }

    public boolean isVirtualDisplayMode() {
        Boolean ov = runVirtualDisplayOverride;
        if (ov != null) return ov;
        return "virtual_display".equals(api.getPhoneControlMode());
    }

    public PhoneSkillStore getSkillStore() {
        return skillStore;
    }

    public String listApps(String query) {
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
        String q = query == null ? "" : query.trim().toLowerCase();
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (ResolveInfo ri : list) {
            String label = ri.loadLabel(pm) != null ? ri.loadLabel(pm).toString() : "";
            String pkg = ri.activityInfo != null ? ri.activityInfo.packageName : "";
            if (!q.isEmpty() && !label.toLowerCase().contains(q) && !pkg.toLowerCase().contains(q)) {
                continue;
            }
            sb.append("- ").append(label).append(" (").append(pkg).append(")\n");
            count++;
            if (count >= 40) break;
        }
        return count == 0 ? "未找到匹配的应用" : ("已找到 " + count + " 个应用：\n" + sb.toString().trim());
    }

    public String openApp(String packageOrName, Runnable onEmergencyStop) {
        if (packageOrName == null || packageOrName.trim().isEmpty()) {
            return "缺少 package 或 app_name 参数";
        }
        String target = packageOrName.trim();
        PackageManager pm = ctx.getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage(target);
        String resolvedPkg = target;

        if (launch == null) {
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
            String q = target.toLowerCase();
            for (ResolveInfo ri : list) {
                String label = ri.loadLabel(pm) != null ? ri.loadLabel(pm).toString() : "";
                String pkg = ri.activityInfo != null ? ri.activityInfo.packageName : "";
                if (label.toLowerCase().contains(q) || pkg.toLowerCase().contains(q)) {
                    resolvedPkg = pkg;
                    launch = pm.getLaunchIntentForPackage(pkg);
                    if (launch != null) break;
                }
            }
        }
        if (launch == null) {
            return "未找到可启动的应用：" + target + "（可先调用 phone_apps 查询精确包名）";
        }

        SafetyGate.CheckResult sec = SafetyGate.evaluate(ctx, resolvedPkg, null, "open", target);
        if (sec.decision == SafetyGate.Decision.BLOCK_HANDOFF) {
            return "[SAFETY_BLOCKED] " + sec.reason;
        }

        if (isVirtualDisplayMode()) {
            String res = virtualDisplay.openApp(resolvedPkg, onEmergencyStop);
            if (!res.startsWith("[PERMISSION_REQUIRED]") && !res.contains("失败")) {
                virtualDisplay.showOrUpdateOverlay("已打开 " + target, onEmergencyStop);
                skillStore.recordStep("open", target, 0, 0, resolvedPkg);
            }
            return res;
        }

        ControlOverlay.showOrUpdate(ctx, "正在打开 " + target, onEmergencyStop);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(launch);
        DukoA11yService.sleepQuiet(650);
        skillStore.recordStep("open", target, 0, 0, resolvedPkg);
        DukoLogger.log("PHONE", "openApp -> " + resolvedPkg);
        return "已打开应用：" + resolvedPkg;
    }

    public String clipboard(String mode, String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return "剪贴板服务不可用";
        if ("write".equalsIgnoreCase(mode)) {
            cm.setPrimaryClip(ClipData.newPlainText("duko", text == null ? "" : text));
            return "已写入剪贴板";
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
            return clip.getItemAt(0).getText().toString();
        }
        return "(剪贴板为空)";
    }

    public String screen(boolean withImage, File rootHomeDir) {
        return screen(withImage, rootHomeDir, null, false);
    }

    public String screen(boolean withImage, File rootHomeDir, Runnable onEmergencyStop) {
        return screen(withImage, rootHomeDir, onEmergencyStop, false);
    }

    public String screen(boolean withImage, File rootHomeDir, Runnable onEmergencyStop, boolean visionEnabled) {
        lastFgImageDataUrl = null;
        if (isVirtualDisplayMode()) {
            return virtualDisplay.captureScreen(withImage, rootHomeDir, onEmergencyStop, visionEnabled);
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc == null) {
            return "[PERMISSION_REQUIRED] 当前为「前台操作模式」，尚未开启「督客 Duko 无障碍服务」，请前往手机「系统设置 → 无障碍 → 督客 Duko」开启后再试。";
        }
        UiTreeCapture.UiSnapshot snap = svc.captureUiTree();
        boolean shouldAttachImage = withImage || (visionEnabled && snap.nodes.size() < 5);
        if (!shouldAttachImage) {
            return snap.formattedTree;
        }
        byte[] maskedJpeg = svc.takeMaskedScreenshot(snap);
        if (maskedJpeg != null && maskedJpeg.length > 0) {
            byte[] finalJpeg = maskedJpeg;
            try {
                Bitmap bmp = BitmapFactory.decodeByteArray(maskedJpeg, 0, maskedJpeg.length);
                if (bmp != null) {
                    byte[] annotated = ScreenAnnotator.annotateToJpeg(bmp, snap.nodes, 78);
                    bmp.recycle();
                    if (annotated != null && annotated.length > 0) finalJpeg = annotated;
                }
            } catch (Exception ignored) {}
            lastFgImageDataUrl = ScreenAnnotator.toDataUrl(finalJpeg);
            if (rootHomeDir != null) {
                try {
                    File out = new File(rootHomeDir, ".duko_screen_masked.jpg");
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(finalJpeg);
                    }
                    return snap.formattedTree + "\n\n[已附带端侧脱敏 SoM 标注截图] /root/.duko_screen_masked.jpg (" + (finalJpeg.length / 1024) + " KB，红框 #编号 对应控件树)";
                } catch (Exception ignored) {}
            }
            return snap.formattedTree + "\n\n[已附带端侧脱敏 SoM 标注截图]";
        }
        return snap.formattedTree + "\n\n(当前系统暂未返回截屏图像，已提供完整 UI 节点树)";
    }

    public String collect(String direction, int maxPages, Runnable onEmergencyStop) {
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc == null) {
            return "[PERMISSION_REQUIRED] 尚未开启无障碍服务。";
        }
        int pages = Math.max(1, Math.min(5, maxPages));
        String dir = (direction == null || direction.trim().isEmpty()) ? "down" : direction.trim();
        Set<String> seen = new LinkedHashSet<>();
        ControlOverlay.showOrUpdate(ctx, "正在采集长列表 (共 " + pages + " 页)", onEmergencyStop);
        for (int p = 0; p < pages; p++) {
            UiTreeCapture.UiSnapshot snap = svc.captureUiTree();
            for (UiTreeCapture.NodeEntry e : snap.nodes.values()) {
                String lbl = e.label();
                if (!lbl.isEmpty() && !e.password) {
                    seen.add(lbl);
                }
            }
            if (p < pages - 1) {
                svc.swipe(dir);
                DukoA11yService.sleepQuiet(450);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("已翻页采集 ").append(pages).append(" 屏，去重后共 ").append(seen.size()).append(" 条文本：\n");
        int idx = 0;
        for (String s : seen) {
            sb.append("- ").append(s).append("\n");
            if (++idx >= 120) break;
        }
        return sb.toString().trim();
    }

    public String triggerIntent(String action, String uriStr) {
        return triggerIntent(action, uriStr, null);
    }

    public String triggerIntent(String action, String uriStr, Runnable onEmergencyStop) {
        if (action == null || action.trim().isEmpty()) {
            return "缺少 action 参数（如 android.intent.action.VIEW / android.intent.action.SET_ALARM）";
        }
        if (isVirtualDisplayMode()) {
            return virtualDisplay.triggerIntent(action, uriStr, onEmergencyStop);
        }
        try {
            Intent intent = new Intent(action.trim());
            if (uriStr != null && !uriStr.trim().isEmpty()) {
                Uri parsed = Uri.parse(uriStr.trim());
                intent.setData(parsed);
                // 兼容国产短信 App：smsto:号码?body=内容 同时自动填充 sms_body extra
                if ("smsto".equalsIgnoreCase(parsed.getScheme()) || "sms".equalsIgnoreCase(parsed.getScheme())) {
                    String qBody = parsed.getQueryParameter("body");
                    if (qBody != null && !qBody.isEmpty()) {
                        intent.putExtra("sms_body", qBody);
                    }
                }
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return "已触发系统 Intent：" + action.trim() + (uriStr != null && !uriStr.isEmpty() ? (" (" + uriStr + ")") : "");
        } catch (Exception e) {
            return "触发系统 Intent 失败：" + e.getMessage();
        }
    }

    public String notifyUser(String title, String body) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return "通知服务不可用";
            String chId = "duko_phone_agent";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(chId, "督可任务通知", NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, chId)
                : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title == null || title.isEmpty() ? "督可提醒" : title)
                .setContentText(body == null ? "" : body)
                .setAutoCancel(true);
            nm.notify((int) (System.currentTimeMillis() & 0x7FFF), b.build());
            return "已发送系统通知：" + (title == null ? "督可提醒" : title);
        } catch (Exception e) {
            return "发送通知失败：" + e.getMessage();
        }
    }

    public SafetyGate.CheckResult preCheckWrite(String action, Integer nodeId, String extraText) {
        if (isVirtualDisplayMode()) {
            String targetText = extraText != null ? extraText : "";
            if (nodeId != null && nodeId > 0) {
                UiTreeCapture.NodeEntry entry = virtualDisplay.getCachedNode(nodeId);
                if (entry != null && !entry.label().isEmpty()) {
                    targetText = entry.label();
                }
            }
            return SafetyGate.evaluate(ctx, virtualDisplay.getCurrentPackage(), virtualDisplay.getLastSnapshot(), action, targetText);
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc == null) {
            return new SafetyGate.CheckResult(SafetyGate.Decision.ALLOW, "");
        }
        String targetText = extraText != null ? extraText : "";
        if (nodeId != null && nodeId > 0) {
            UiTreeCapture.NodeEntry entry = svc.getCachedNode(nodeId);
            if (entry != null && !entry.label().isEmpty()) {
                targetText = entry.label();
            }
        }
        return SafetyGate.evaluate(ctx, svc.getCurrentPackage(), svc.getLastSnapshot(), action, targetText);
    }

    public String tapNode(int nodeId, Runnable onEmergencyStop) {
        if (isVirtualDisplayMode()) {
            UiTreeCapture.NodeEntry vdEntry = virtualDisplay.getCachedNode(nodeId);
            if (vdEntry == null) return "未找到虚拟屏节点 #" + nodeId + "，请先调用 phone_screen 刷新虚拟屏内容或使用 phone_tap_xy。";
            String label = !vdEntry.label().isEmpty() ? vdEntry.label() : ("#" + nodeId);
            virtualDisplay.showOrUpdateOverlay("点击「" + label + "」", onEmergencyStop);
            String res = virtualDisplay.tapXY(vdEntry.bounds.centerX(), vdEntry.bounds.centerY(), onEmergencyStop);
            if (!res.startsWith("[PERMISSION_REQUIRED]") && !res.contains("失败")) {
                skillStore.recordStep("tap", vdEntry.label(), vdEntry.bounds.centerX(), vdEntry.bounds.centerY(), "");
            }
            return res;
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        UiTreeCapture.NodeEntry entry = svc != null ? svc.getCachedNode(nodeId) : null;
        if (svc == null) return "[PERMISSION_REQUIRED] 当前为「前台操作模式」，尚未开启无障碍服务。";
        String label = (entry != null && !entry.label().isEmpty()) ? entry.label() : ("#" + nodeId);
        ControlOverlay.showOrUpdate(ctx, "点击「" + label + "」", onEmergencyStop);
        DukoA11yService.TapResult res = svc.tapNodeLive(nodeId);
        if (!res.ok && !res.foregroundChanged && res.tappedX > 0 && PrivilegedChannel.hasRootAccess()) {
            boolean rootOk = RootInputDriver.tapXY(res.tappedX, res.tappedY);
            if (rootOk) {
                skillStore.recordStep("tap", entry != null ? entry.label() : "", res.tappedX, res.tappedY, "");
                return "已通过 Root 注入点击 #" + nodeId + "「" + label + "」";
            }
        }
        if (res.ok) {
            skillStore.recordStep("tap", entry != null ? entry.label() : "", res.tappedX, res.tappedY, "");
        }
        return res.message;
    }

    public String tapByTextOrXY(String targetText, int fallbackX, int fallbackY, Runnable onEmergencyStop) {
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc == null) return "[PERMISSION_REQUIRED] 尚未开启无障碍服务。";
        UiTreeCapture.UiSnapshot snap = svc.captureUiTree();
        SafetyGate.CheckResult sec = SafetyGate.evaluate(ctx, svc.getCurrentPackage(), snap, "tap", targetText);
        if (sec.decision == SafetyGate.Decision.BLOCK_HANDOFF) {
            return "[SAFETY_BLOCKED] " + sec.reason;
        }
        if (targetText != null && !targetText.isEmpty()) {
            for (UiTreeCapture.NodeEntry e : snap.nodes.values()) {
                if (targetText.equals(e.label()) || (!e.label().isEmpty() && e.label().contains(targetText))) {
                    ControlOverlay.showOrUpdate(ctx, "回放点击「" + e.label() + "」", onEmergencyStop);
                    boolean ok = svc.tapXY(e.bounds.centerX(), e.bounds.centerY());
                    if (!ok && PrivilegedChannel.hasRootAccess()) {
                        ok = RootInputDriver.tapXY(e.bounds.centerX(), e.bounds.centerY());
                    }
                    return ok ? ("已按文本定位点击「" + e.label() + "」") : "点击失败";
                }
            }
        }
        if (fallbackX > 0 || fallbackY > 0) {
            return tapXY(fallbackX, fallbackY, onEmergencyStop);
        }
        return "未找到目标控件「" + targetText + "」";
    }

    public String tapXY(float x, float y, Runnable onEmergencyStop) {
        if (isVirtualDisplayMode()) {
            return virtualDisplay.tapXY((int) x, (int) y, onEmergencyStop);
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        ControlOverlay.showOrUpdate(ctx, "点击坐标 (" + (int) x + "," + (int) y + ")", onEmergencyStop);
        boolean ok = svc != null && svc.tapXY(x, y);
        if (!ok && PrivilegedChannel.hasRootAccess()) {
            ok = RootInputDriver.tapXY((int) x, (int) y);
        }
        if (!ok && svc == null) return "[PERMISSION_REQUIRED] 尚未开启无障碍服务。";
        if (ok) skillStore.recordStep("tap_xy", "", (int) x, (int) y, "");
        return ok ? ("已点击坐标 [" + (int) x + "," + (int) y + "]") : "点击坐标失败";
    }

    public String typeText(String text, Integer nodeId, Runnable onEmergencyStop) {
        return typeText(text, nodeId, false, onEmergencyStop);
    }

    public String typeText(String text, Integer nodeId, boolean submit, Runnable onEmergencyStop) {
        if (isVirtualDisplayMode()) {
            if (nodeId != null && nodeId > 0) tapNode(nodeId, onEmergencyStop);
            return virtualDisplay.typeText(text, submit, onEmergencyStop);
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc == null) return "[PERMISSION_REQUIRED] 尚未开启无障碍服务。";
        ControlOverlay.showOrUpdate(ctx, "输入文本中...", onEmergencyStop);
        boolean ok = svc.inputText(text == null ? "" : text, nodeId);
        if (ok) {
            skillStore.recordStep("type", "", 0, 0, text == null ? "" : text);
            if (submit) {
                DukoA11yService.sleepQuiet(150);
                svc.pressKey("enter");
            }
        }
        return ok ? (submit ? "已输入文本并提交" : "已输入文本") : "未找到可输入控件，请先用 phone_tap 点击输入框后再试";
    }

    public String scroll(String direction, Runnable onEmergencyStop) {
        if (isVirtualDisplayMode()) {
            return virtualDisplay.scroll(direction, onEmergencyStop);
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        if (svc == null) return "[PERMISSION_REQUIRED] 尚未开启无障碍服务。";
        ControlOverlay.showOrUpdate(ctx, "滑动屏幕 (" + direction + ")", onEmergencyStop);
        boolean ok = svc.swipe(direction);
        if (ok) skillStore.recordStep("scroll", "", 0, 0, direction == null ? "up" : direction);
        return ok ? ("已向 " + direction + " 滑动屏幕") : "滑动失败";
    }

    public String pressKey(String code, Runnable onEmergencyStop) {
        if (isVirtualDisplayMode()) {
            return virtualDisplay.pressKey(code, onEmergencyStop);
        }
        DukoA11yService svc = DukoA11yService.getInstance();
        ControlOverlay.showOrUpdate(ctx, "按键 " + code, onEmergencyStop);
        boolean ok = svc != null && svc.pressKey(code);
        if (!ok && PrivilegedChannel.hasRootAccess()) {
            ok = RootInputDriver.pressKey(code);
        }
        if (!ok && svc == null) return "[PERMISSION_REQUIRED] 尚未开启无障碍服务。";
        if (ok) skillStore.recordStep("key", "", 0, 0, code == null ? "back" : code);
        return ok ? ("已按下系统键：" + code) : ("不支持或执行失败的按键：" + code);
    }

    public String handoff(String reason) {
        ControlOverlay.showHandoffBanner(ctx, reason);
        return "[HANDOFF] 已暂停自动操控并交还给您：" + (reason == null || reason.isEmpty() ? "请您手动完成当前敏感步骤后告诉我继续。" : reason);
    }
}
