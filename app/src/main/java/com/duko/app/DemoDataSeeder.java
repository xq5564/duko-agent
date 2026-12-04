package com.duko.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import com.duko.app.mistake.MistakeDbHelper;
import com.duko.app.mistake.MistakeModels;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 开发者选项：一键注入全模块演示示例数据 & 一键清空本地业务数据（保留账号登录态与模型 API Key）。
 */
public final class DemoDataSeeder {
    private DemoDataSeeder() {}

    public static String seedAll(Context ctx, LocalStore store) {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            // 1. 聊天多会话与富文本 Markdown 对话
            insertSession(db, "demo-sess-1", "65W 氮化镓充电器联网比价", now - 600_000L, now - 120_000L);
            insertMsg(db, "demo-sess-1", "user",
                "帮我联网搜索对比一下主流 65W 氮化镓三口充电器的价格、重量与体积，给出选购建议并整理成表格。",
                now - 580_000L);
            insertMsg(db, "demo-sess-1", "assistant",
                "已完成实时联网检索与参数横向对比，核心汇总如下：\n\n"
                + "| 型号 | 参考价 | 重量 | 接口配置 | 核心亮点 |\n"
                + "|---|---|---|---|---|\n"
                + "| 酷态科 6 号 65W | ¥69 | 83g | 2C | 饼干超薄机身，差旅首选 |\n"
                + "| 绿联闪充湃 65W | ¥89 | 130g | 2C1A | 温控稳定，协议兼容广 |\n"
                + "| 安克 Nano II 65W | ¥149 | 112g | 2C1A | 做工扎实，折叠插脚 |\n\n"
                + "### 选购建议\n"
                + "- **极致轻便放口袋**：优先选 `酷态科 6 号`，厚度仅 14.3mm。\n"
                + "- **桌面多设备同充**：选 `2C1A` 三口款，兼顾笔记本 PD 快充与旧款 USB-A 线材。",
                now - 540_000L);

            insertSession(db, "demo-sess-2", "后台虚拟屏自动签到与日程整理", now - 3_600_000L, now - 1_800_000L);
            insertMsg(db, "demo-sess-2", "user",
                "用 ADB 后台虚拟屏帮我检查今日课程表，并根据待办安排今晚的复习番茄钟。",
                now - 3_500_000L);
            insertMsg(db, "demo-sess-2", "assistant",
                "已在**内置无线调试虚拟屏**静默读取今日日程（未打断主屏）：\n\n"
                + "1. **14:00 - 15:35** 计算机网络实验（信院 B302）\n"
                + "2. **19:00 - 20:30** 已为你创建 3 个 `25 分钟` 番茄专注待办：高数曲率极值错题复盘 + TCP 拥塞控制整理。",
                now - 3_420_000L);

            // 设为当前激活会话，打开聊天页即可直观演示
            store.switchSession("demo-sess-1");

            // 2. 分层 Todo 待办与已完成记录 + 番茄专注历史
            db.delete("tasks", "id LIKE 'demo-%'", null);
            db.delete("pomodoros", "id LIKE 'demo-%'", null);
            insertTask(db, "demo-tsk-1", null, "完成移动端 AI 智能体答辩 PPT 与演示录屏 45分钟", 2, "DRAFT", now - 7_200_000L);
            insertTask(db, "demo-tsk-1a", "demo-tsk-1", "梳理本地沙箱与免 Shizuku 虚拟屏架构图", 1, "DONE", now - 7_100_000L);
            insertTask(db, "demo-tsk-1b", "demo-tsk-1", "录制暗夜暖曜/温润浅色双主题交互演示", 1, "DRAFT", now - 7_000_000L);
            insertTask(db, "demo-tsk-2", null, "编写 Python 数据清洗脚本并导出至 DukoShare 25分钟", 1, "DRAFT", now - 5_400_000L);
            insertTask(db, "demo-tsk-3", null, "阅读 FSRS v4 间隔重复论文并校验参数", 1, "DONE", now - 86_400_000L);

            insertPomodoro(db, "demo-pom-1", "demo-tsk-1a", 25, now - 5_000_000L, "completed");
            insertPomodoro(db, "demo-pom-2", "demo-tsk-3", 25, now - 82_000_000L, "completed");

            // 3. 长期偏好记忆与短期上下文记忆
            db.delete("memories", "id LIKE 'demo-%'", null);
            insertMemory(db, "demo-mem-1", "permanent", "计算机专业本科生，备考期末与算法竞赛，偏好简洁结构化的 Markdown 表格结论。", now - 400_000L);
            insertMemory(db, "demo-mem-2", "permanent", "手机操控默认使用内置 ADB 无线调试后台虚拟屏，涉及支付页面一律拦截确认。", now - 300_000L);
            insertMemory(db, "demo-mem-3", "short_term", "本周重点冲刺：高等数学多元极值、计算机网络 TCP 拥塞控制与项目汇报。", now - 100_000L);

            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }

        seedMistakes(ctx, now);
        seedSites(ctx, now);
        return "已注入演示数据：2 组对话、5 项待办、3 条记忆、3 道公式错题与本地演示站点";
    }

    private static void seedMistakes(Context ctx, long now) {
        MistakeDbHelper mdb = MistakeDbHelper.getInstance(ctx);
        long examTs = now + 28L * 86_400_000L;
        mdb.upsertExamGoal(new MistakeModels.ExamGoal(
            "demo-goal-1", "高等数学", "期末高分冲刺", examTs, 0.90, now - 86_400_000L
        ));

        mdb.insertCard(new MistakeModels.MistakeCard(
            "demo-card-1", "demo-goal-1", "高等数学", Arrays.asList("洛必达法则", "等价无穷小"), "计算题",
            "求极限：$$\\lim_{x \\to 0} \\frac{\\tan x - \\sin x}{x^3}$$",
            "$$\\frac{1}{2}$$",
            "利用三角恒等变形：$\\tan x - \\sin x = \\tan x (1 - \\cos x)$，当 $x \\to 0$ 时 $\\tan x \\sim x$ 且 $1 - \\cos x \\sim \\frac{1}{2}x^2$，故原式 $= \\lim_{x \\to 0} \\frac{x \\cdot \\frac{1}{2}x^2}{x^3} = \\frac{1}{2}$。注意加减项中不可直接局部替换低阶等价无穷小。",
            null, null, MistakeModels.ParseStatus.READY, null,
            MistakeModels.ErrorReason.CONCEPT_GAP, MistakeModels.Confidence.HIGH, true,
            MistakeModels.FsrsState.REVIEW, 2.4, 6.2, 3.0, 2.0, 2, 1,
            now - 3_600_000L, now - 3L * 86_400_000L, false, null, now - 5L * 86_400_000L,
            "误把 tan x 和 sin x 直接都换成 x 算出了 0"
        ));
        mdb.insertVariant(new MistakeModels.MistakeVariant(
            "demo-var-1", "demo-card-1",
            "求极限：$$\\lim_{x \\to 0} \\frac{x - \\sin x}{x^3}$$",
            "$$\\frac{1}{6}$$",
            "由泰勒展开 $\\sin x = x - \\frac{x^3}{6} + o(x^3)$，代入立得 $\\frac{1}{6}$。",
            true, false, false, now - 3_000_000L
        ));

        mdb.insertCard(new MistakeModels.MistakeCard(
            "demo-card-2", "demo-goal-1", "数据结构", Arrays.asList("红黑树", "AVL树", "复杂度"), "选择题",
            "在含 $n$ 个节点的平衡二叉搜索树（红黑树）中，最坏情况下的查找与插入旋转次数分别为多少？",
            "查找时间复杂度 $O(\\log n)$，插入最多只需 **2 次旋转** 即可恢复红黑性质。",
            "AVL 树严格要求高度差 $\\le 1$，删除时可能一路向上旋转 $O(\\log n)$ 次；而红黑树通过黑高约束将插入调整旋转上界控制在常数 2 次（删除最多 3 次），工程写多场景更优。",
            null, null, MistakeModels.ParseStatus.READY, null,
            MistakeModels.ErrorReason.LOGIC_STUCK, MistakeModels.Confidence.MEDIUM, false,
            MistakeModels.FsrsState.LEARNING, 1.2, 5.4, 1.0, 1.0, 1, 0,
            now - 1_800_000L, now - 86_400_000L, false, null, now - 2L * 86_400_000L, ""
        ));

        mdb.insertCard(new MistakeModels.MistakeCard(
            "demo-card-3", null, "计算机网络", Arrays.asList("TCP", "拥塞控制", "快重传"), "简答题",
            "收到 3 个重复 ACK 触发快重传时，TCP Reno 的慢开始门限 `ssthresh` 与拥塞窗口 `cwnd` 如何更新？",
            "`ssthresh = cwnd / 2`，随后执行快恢复令 `cwnd = ssthresh`（部分实现加 3 个 MSS），线性增窗而非直接降回 1。",
            "注意区分**超时重传**（`cwnd` 直接置 `1`，重新慢启动）与 **3 个重复 ACK 快恢复**（网络仍有交付能力，乘法减小后直接进入拥塞避免）。",
            null, null, MistakeModels.ParseStatus.READY, null,
            MistakeModels.ErrorReason.MISREAD, MistakeModels.Confidence.LOW, false,
            MistakeModels.FsrsState.REVIEW, 6.8, 4.5, 2.0, 6.0, 3, 0,
            now + 4L * 86_400_000L, now - 2L * 86_400_000L, false, null, now - 8L * 86_400_000L, ""
        ));
    }

    private static void seedSites(Context ctx, long now) {
        try {
            File demoDir = new File(ctx.getFilesDir(), "demo_sites");
            if (!demoDir.exists()) demoDir.mkdirs();
            File htmlFile = new File(demoDir, "duko_sprint_board.html");
            String html = "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>督客学习冲刺周报看板</title><style>body{font-family:system-ui,sans-serif;background:#F7F2EC;color:#2F201D;margin:0;padding:18px}"
                + ".card{background:#fff;border-radius:16px;padding:16px;margin-bottom:12px;border:1px solid rgba(58,38,34,.12)}"
                + ".num{font-size:26px;font-weight:700;color:#CF3E31}.bar{height:8px;border-radius:4px;background:#FBE9E6;overflow:hidden;margin-top:8px}"
                + ".fill{height:100%;background:#CF3E31}</style></head><body>"
                + "<h2>督客本地学习冲刺看板</h2><div class='card'><div>本周番茄专注完成率</div><div class='num'>92% · 14 个番茄</div>"
                + "<div class='bar'><div class='fill' style='width:92%'></div></div></div>"
                + "<div class='card'><div>FSRS 错题目标记忆保留率</div><div class='num'>90.4%</div><p style='color:#7A635C;font-size:13px'>高数极限与计算机网络模块检索稳定度持续上升</p></div></body></html>";
            try (FileOutputStream fos = new FileOutputStream(htmlFile)) {
                fos.write(html.getBytes(StandardCharsets.UTF_8));
            }

            SharedPreferences sp = ctx.getSharedPreferences("duko_sites", Context.MODE_PRIVATE);
            JSONArray cur = new JSONArray(sp.getString("custom_sites", "[]"));
            String fileUrl = android.net.Uri.fromFile(htmlFile).toString();
            JSONArray next = new JSONArray();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o != null && !o.optString("url").contains("duko_sprint_board.html")) next.put(o);
            }
            next.put(new JSONObject().put("title", "督客学习冲刺周报看板（本地演示）").put("url", fileUrl).put("created_at", now));
            sp.edit().putString("custom_sites", next.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static String clearAll(Context ctx, LocalStore store) {
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("chat_messages", null, null);
            db.delete("chat_sessions", null, null);
            db.delete("tasks", null, null);
            db.delete("pomodoros", null, null);
            db.delete("memories", null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        ctx.getSharedPreferences("duko_store_prefs", Context.MODE_PRIVATE).edit().remove("active_session_id").apply();
        store.getActiveSessionId();

        SQLiteDatabase mdb = MistakeDbHelper.getInstance(ctx).getWritableDatabase();
        mdb.beginTransaction();
        try {
            mdb.delete("mistake_review_logs", null, null);
            mdb.delete("mistake_variants", null, null);
            mdb.delete("mistake_cards", null, null);
            mdb.delete("exam_goals", null, null);
            mdb.setTransactionSuccessful();
        } finally {
            mdb.endTransaction();
        }

        ctx.getSharedPreferences("duko_sites", Context.MODE_PRIVATE).edit().putString("custom_sites", "[]").apply();
        File demoHtml = new File(new File(ctx.getFilesDir(), "demo_sites"), "duko_sprint_board.html");
        if (demoHtml.exists()) demoHtml.delete();
        return "已清空全部对话、待办、番茄记录、记忆、错题与自定义站点（账号与模型配置已保留）";
    }

    private static void insertSession(SQLiteDatabase db, String id, String title, long created, long updated) {
        ContentValues cv = new ContentValues();
        cv.put("id", id); cv.put("title", title); cv.put("ai_titled", 1);
        cv.put("created_at", created); cv.put("updated_at", updated);
        db.insertWithOnConflict("chat_sessions", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        db.delete("chat_messages", "session_id = ?", new String[]{id});
    }

    private static void insertMsg(SQLiteDatabase db, String sid, String role, String content, long ts) {
        ContentValues cv = new ContentValues();
        cv.put("id", "demo-msg-" + Math.abs((sid + ts + role).hashCode()));
        cv.put("session_id", sid); cv.put("role", role); cv.put("content", content); cv.put("created_at", ts);
        db.insertWithOnConflict("chat_messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void insertTask(SQLiteDatabase db, String id, String pid, String title, int est, String status, long ts) {
        ContentValues cv = new ContentValues();
        cv.put("id", id);
        if (pid != null) cv.put("parent_task_id", pid);
        cv.put("title", title); cv.put("estimated_pomodoros", est); cv.put("agent_status", status); cv.put("created_at", ts);
        db.insertWithOnConflict("tasks", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void insertPomodoro(SQLiteDatabase db, String id, String tid, int mins, long ts, String status) {
        ContentValues cv = new ContentValues();
        cv.put("id", id); cv.put("task_id", tid); cv.put("duration_minutes", mins);
        cv.put("end_timestamp", ts + mins * 60_000L); cv.put("status", status); cv.put("created_at", ts);
        db.insertWithOnConflict("pomodoros", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void insertMemory(SQLiteDatabase db, String id, String type, String content, long ts) {
        ContentValues cv = new ContentValues();
        cv.put("id", id); cv.put("memory_type", type); cv.put("content", content); cv.put("updated_at", ts);
        db.insertWithOnConflict("memories", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }
}
