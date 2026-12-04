package com.duko.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.CalendarContract;
import android.provider.Telephony;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 端侧本地日历日程与短信信息读取器（仅在手机本地读取与摘要，绝不上传至远程服务器）：
 * 用于首次进入聊天时主动分析用户近期日程与重要短信，提炼摘要并写入本地记忆。
 */
public final class DeviceContextReader {
    public static final class DeviceDigest {
        public final List<String> calendarItems = new ArrayList<>();
        public final List<String> smsItems = new ArrayList<>();

        public boolean hasAnyData() {
            return !calendarItems.isEmpty() || !smsItems.isEmpty();
        }

        public String toMemorySummary() {
            StringBuilder sb = new StringBuilder();
            if (!calendarItems.isEmpty()) {
                sb.append("近期日程（").append(calendarItems.size()).append("条）：");
                for (int i = 0; i < Math.min(5, calendarItems.size()); i++) {
                    if (i > 0) sb.append("；");
                    sb.append(calendarItems.get(i));
                }
            }
            if (!smsItems.isEmpty()) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("近期重要短信（").append(smsItems.size()).append("条）：");
                for (int i = 0; i < Math.min(5, smsItems.size()); i++) {
                    if (i > 0) sb.append("；");
                    sb.append(smsItems.get(i));
                }
            }
            return sb.toString().trim();
        }

        public String toPromptContext() {
            StringBuilder sb = new StringBuilder();
            if (!calendarItems.isEmpty()) {
                sb.append("【手机日历与近期日程】\n");
                for (String item : calendarItems) sb.append("- ").append(item).append("\n");
            }
            if (!smsItems.isEmpty()) {
                sb.append("【手机近期短信摘录】\n");
                for (String item : smsItems) sb.append("- ").append(item).append("\n");
            }
            return sb.toString().trim();
        }
    }

    public static DeviceDigest readLocalDigest(Context ctx) {
        DeviceDigest digest = new DeviceDigest();
        readCalendarEvents(ctx, digest);
        readRecentSms(ctx, digest);
        return digest;
    }

    private static void readCalendarEvents(Context ctx, DeviceDigest out) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        long now = System.currentTimeMillis();
        long start = now - 12L * 3600_000L; // 今天稍早到现在起未来 7 天
        long end = now + 7L * 24L * 3600_000L;
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        try (Cursor c = ctx.getContentResolver().query(
            CalendarContract.Events.CONTENT_URI,
            new String[]{
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.EVENT_LOCATION
            },
            CalendarContract.Events.DTSTART + " >= ? AND " + CalendarContract.Events.DTSTART + " <= ? AND " + CalendarContract.Events.DELETED + " = 0",
            new String[]{String.valueOf(start), String.valueOf(end)},
            CalendarContract.Events.DTSTART + " ASC"
        )) {
            if (c == null) return;
            int count = 0;
            while (c.moveToNext() && count < 10) {
                String title = c.getString(0);
                long dt = c.getLong(1);
                String loc = c.getString(2);
                if (title == null || title.trim().isEmpty()) continue;
                StringBuilder line = new StringBuilder();
                line.append(fmt.format(new Date(dt))).append(" ").append(title.trim());
                if (loc != null && !loc.trim().isEmpty()) {
                    line.append("（").append(loc.trim()).append("）");
                }
                out.calendarItems.add(line.toString());
                count++;
            }
        } catch (Exception e) {
            DukoLogger.log("DIGEST", "Calendar read skipped: " + e.getMessage());
        }
    }

    private static void readRecentSms(Context ctx, DeviceDigest out) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        try (Cursor c = ctx.getContentResolver().query(
            Telephony.Sms.Inbox.CONTENT_URI,
            new String[]{
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE
            },
            null,
            null,
            Telephony.Sms.DATE + " DESC"
        )) {
            if (c == null) return;
            int scanned = 0;
            while (c.moveToNext() && scanned < 30 && out.smsItems.size() < 8) {
                scanned++;
                String body = c.getString(1);
                long ts = c.getLong(2);
                if (body == null) continue;
                String clean = body.replaceAll("\\s+", " ").trim();
                if (clean.length() < 6) continue;
                // 过滤纯营销退订垃圾短信，优先保留日程、快递、出行、账单、预约、提醒类短信
                if ((clean.contains("退订") || clean.contains("回T")) && !isActionableSms(clean)) {
                    continue;
                }
                if (clean.length() > 68) clean = clean.substring(0, 68) + "…";
                out.smsItems.add(fmt.format(new Date(ts)) + " " + clean);
            }
        } catch (Exception e) {
            DukoLogger.log("DIGEST", "SMS read skipped: " + e.getMessage());
        }
    }

    private static boolean isActionableSms(String text) {
        String[] keys = {"取件", "快递", "驿站", "航班", "列车", "高铁", "车次", "会议", "面试", "预约", "账单", "还款", "到期", "缴费", "就诊", "挂号", "提醒", "订单", "验证码"};
        for (String k : keys) {
            if (text.contains(k)) return true;
        }
        return false;
    }
}
