package com.duko.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.UUID;

/**
 * 督客 Duko 手机本地 SQLite 存储（Local-First）：
 * 聊天会话与记录、Todo、番茄钟、简略记忆与永久记忆全部存储在用户设备本地，不上传远程服务器。
 */
public final class LocalStore extends SQLiteOpenHelper {
    private static final String DB_NAME = "duko_local_v2.db";
    private static final int DB_VERSION = 2;
    private static final String PREF_NAME = "duko_store_prefs";
    private static final String KEY_ACTIVE_SESSION = "active_session_id";
    public static final String DEFAULT_SESSION_TITLE = "新会话";

    private final SharedPreferences prefs;

    public LocalStore(Context ctx) {
        super(ctx.getApplicationContext(), DB_NAME, null, DB_VERSION);
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS chat_sessions (" +
            "id TEXT PRIMARY KEY, title TEXT NOT NULL, ai_titled INTEGER DEFAULT 0, " +
            "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS chat_messages (" +
            "id TEXT PRIMARY KEY, session_id TEXT NOT NULL DEFAULT 'default', " +
            "role TEXT NOT NULL, content TEXT NOT NULL, created_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tasks (" +
            "id TEXT PRIMARY KEY, parent_task_id TEXT, title TEXT NOT NULL, estimated_pomodoros INTEGER DEFAULT 1, " +
            "agent_status TEXT DEFAULT 'DRAFT', created_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS memories (" +
            "id TEXT PRIMARY KEY, memory_type TEXT NOT NULL, content TEXT NOT NULL, updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS pomodoros (" +
            "id TEXT PRIMARY KEY, task_id TEXT, duration_minutes INTEGER, end_timestamp INTEGER, status TEXT, created_at INTEGER NOT NULL)");

        // 默认写入一条欢迎记忆示例
        ContentValues mv = new ContentValues();
        mv.put("id", "mem-" + UUID.randomUUID().toString().substring(0, 8));
        mv.put("memory_type", "permanent");
        mv.put("content", "偏好 25 分钟标准番茄钟节奏，所有对话与工具执行优先在本地完成。");
        mv.put("updated_at", System.currentTimeMillis());
        db.insert("memories", null, mv);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS chat_sessions (" +
                "id TEXT PRIMARY KEY, title TEXT NOT NULL, ai_titled INTEGER DEFAULT 0, " +
                "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
            try {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN session_id TEXT NOT NULL DEFAULT 'default'");
            } catch (Exception ignored) {}
        }
    }

    // --- Chat Sessions ---
    public synchronized String getActiveSessionId() {
        String id = prefs.getString(KEY_ACTIVE_SESSION, "");
        SQLiteDatabase db = getWritableDatabase();
        if (!id.isEmpty()) {
            try (Cursor c = db.rawQuery("SELECT id FROM chat_sessions WHERE id = ?", new String[]{id})) {
                if (c.moveToFirst()) return id;
            } catch (Exception ignored) {}
        }
        // 检查是否已有历史会话
        try (Cursor c = db.rawQuery("SELECT id FROM chat_sessions ORDER BY updated_at DESC LIMIT 1", null)) {
            if (c.moveToFirst()) {
                String existing = c.getString(0);
                prefs.edit().putString(KEY_ACTIVE_SESSION, existing).apply();
                return existing;
            }
        } catch (Exception ignored) {}

        // 首次升级或全新启动：为历史消息（或空白状态）创建默认会话
        long now = System.currentTimeMillis();
        String initTitle = DEFAULT_SESSION_TITLE;
        long initUpdated = now;
        try (Cursor c = db.rawQuery(
            "SELECT content, created_at FROM chat_messages WHERE session_id = 'default' AND role = 'user' ORDER BY created_at ASC, rowid ASC LIMIT 1",
            null
        )) {
            if (c.moveToFirst()) {
                initTitle = makeQuickSummary(c.getString(0));
            }
        } catch (Exception ignored) {}
        try (Cursor c = db.rawQuery(
            "SELECT MAX(created_at) FROM chat_messages WHERE session_id = 'default'",
            null
        )) {
            if (c.moveToFirst() && !c.isNull(0)) {
                initUpdated = c.getLong(0);
            }
        } catch (Exception ignored) {}

        ContentValues cv = new ContentValues();
        cv.put("id", "default");
        cv.put("title", initTitle);
        cv.put("ai_titled", 0);
        cv.put("created_at", initUpdated);
        cv.put("updated_at", initUpdated);
        db.insertWithOnConflict("chat_sessions", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
        prefs.edit().putString(KEY_ACTIVE_SESSION, "default").apply();
        return "default";
    }

    public synchronized String createSession() {
        String id = "sess-" + UUID.randomUUID().toString().substring(0, 8);
        long now = System.currentTimeMillis();
        ContentValues cv = new ContentValues();
        cv.put("id", id);
        cv.put("title", DEFAULT_SESSION_TITLE);
        cv.put("ai_titled", 0);
        cv.put("created_at", now);
        cv.put("updated_at", now);
        getWritableDatabase().insert("chat_sessions", null, cv);
        prefs.edit().putString(KEY_ACTIVE_SESSION, id).apply();
        return id;
    }

    public synchronized void switchSession(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return;
        prefs.edit().putString(KEY_ACTIVE_SESSION, sessionId).apply();
    }

    public synchronized void updateSessionTitle(String sessionId, String title, boolean aiTitled) {
        if (sessionId == null || sessionId.isEmpty() || title == null || title.trim().isEmpty()) return;
        ContentValues cv = new ContentValues();
        cv.put("title", title.trim());
        if (aiTitled) cv.put("ai_titled", 1);
        getWritableDatabase().update("chat_sessions", cv, "id = ?", new String[]{sessionId});
    }

    public synchronized boolean needsAiTitle(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return false;
        try (Cursor c = getReadableDatabase().rawQuery(
            "SELECT ai_titled FROM chat_sessions WHERE id = ?", new String[]{sessionId}
        )) {
            if (c.moveToFirst()) return c.getInt(0) == 0;
        } catch (Exception ignored) {}
        return false;
    }

    public synchronized void deleteSession(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.delete("chat_messages", "session_id = ?", new String[]{sessionId});
        db.delete("chat_sessions", "id = ?", new String[]{sessionId});
        if (sessionId.equals(prefs.getString(KEY_ACTIVE_SESSION, ""))) {
            prefs.edit().remove(KEY_ACTIVE_SESSION).apply();
            getActiveSessionId();
        }
    }

    public synchronized JSONArray listSessions() {
        getActiveSessionId();
        JSONArray arr = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
            "SELECT s.id, s.title, s.ai_titled, s.updated_at, " +
            "(SELECT COUNT(*) FROM chat_messages m WHERE m.session_id = s.id) AS msg_count " +
            "FROM chat_sessions s ORDER BY s.updated_at DESC",
            null
        )) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getString(0));
                o.put("title", c.getString(1));
                o.put("ai_titled", c.getInt(2) == 1);
                o.put("updated_at", c.getLong(3));
                o.put("msg_count", c.getInt(4));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public static String makeQuickSummary(String raw) {
        if (raw == null) return DEFAULT_SESSION_TITLE;
        String clean = raw
            .replaceAll("\\[附件:[^\\]]*\\]", "")
            .replaceAll("\\s+", " ")
            .trim();
        clean = clean.replaceFirst("^(请帮我|帮我|请问|麻烦你|能不能|可以帮我|我想让你)", "").trim();
        if (clean.isEmpty()) return DEFAULT_SESSION_TITLE;
        if (clean.length() > 18) return clean.substring(0, 18) + "…";
        return clean;
    }

    // --- Chat Messages ---
    public JSONArray listChatMessages(int limit) {
        String sid = getActiveSessionId();
        JSONArray arr = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
            "SELECT id, role, content, created_at FROM (" +
            "SELECT * FROM chat_messages WHERE session_id = ? ORDER BY created_at DESC, rowid DESC LIMIT ?" +
            ") ORDER BY created_at ASC, rowid ASC",
            new String[]{sid, String.valueOf(limit)}
        )) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getString(0));
                o.put("role", c.getString(1));
                o.put("content", c.getString(2));
                o.put("created_at", c.getLong(3));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public String addChatMessage(String role, String content) {
        String sid = getActiveSessionId();
        long now = System.currentTimeMillis();
        String id = "msg-" + UUID.randomUUID().toString().substring(0, 8);
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("id", id);
        cv.put("session_id", sid);
        cv.put("role", role);
        cv.put("content", content);
        cv.put("created_at", now);
        db.insert("chat_messages", null, cv);

        ContentValues sv = new ContentValues();
        sv.put("updated_at", now);
        if ("user".equals(role)) {
            try (Cursor c = db.rawQuery("SELECT title FROM chat_sessions WHERE id = ?", new String[]{sid})) {
                if (c.moveToFirst() && DEFAULT_SESSION_TITLE.equals(c.getString(0))) {
                    sv.put("title", makeQuickSummary(content));
                }
            } catch (Exception ignored) {}
        }
        db.update("chat_sessions", sv, "id = ?", new String[]{sid});
        return id;
    }

    public synchronized boolean updateChatMessageContent(String msgId, String oldContent, String newContent) {
        if (newContent == null) return false;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("content", newContent);
        if (msgId != null && !msgId.isEmpty()) {
            int rows = db.update("chat_messages", cv, "id = ?", new String[]{msgId});
            if (rows > 0) return true;
        }
        if (oldContent != null) {
            String sid = getActiveSessionId();
            try (Cursor c = db.rawQuery(
                "SELECT id FROM chat_messages WHERE session_id = ? AND content = ? ORDER BY created_at DESC, rowid DESC LIMIT 1",
                new String[]{sid, oldContent}
            )) {
                if (c.moveToFirst()) {
                    String foundId = c.getString(0);
                    return db.update("chat_messages", cv, "id = ?", new String[]{foundId}) > 0;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    public void clearChat() {
        String sid = getActiveSessionId();
        SQLiteDatabase db = getWritableDatabase();
        db.delete("chat_messages", "session_id = ?", new String[]{sid});
        ContentValues sv = new ContentValues();
        sv.put("title", DEFAULT_SESSION_TITLE);
        sv.put("ai_titled", 0);
        sv.put("updated_at", System.currentTimeMillis());
        db.update("chat_sessions", sv, "id = ?", new String[]{sid});
    }

    // --- Tasks (Todo) ---
    public JSONArray listTasks() {
        JSONArray arr = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
            "SELECT id, parent_task_id, title, estimated_pomodoros, agent_status, created_at FROM tasks " +
            "ORDER BY CASE WHEN agent_status = 'DONE' THEN 1 ELSE 0 END ASC, created_at ASC, rowid ASC",
            null
        )) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getString(0));
                o.put("parent_task_id", c.isNull(1) ? JSONObject.NULL : c.getString(1));
                o.put("title", c.getString(2));
                o.put("estimated_pomodoros", c.getInt(3));
                o.put("agent_status", c.getString(4));
                o.put("created_at", c.getLong(5));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public String createTask(String title, String parentId, int est) {
        String id = "tsk-" + UUID.randomUUID().toString().substring(0, 8);
        ContentValues cv = new ContentValues();
        cv.put("id", id);
        if (parentId != null && !parentId.isEmpty()) cv.put("parent_task_id", parentId);
        cv.put("title", title);
        cv.put("estimated_pomodoros", Math.max(1, est));
        cv.put("agent_status", "DRAFT");
        cv.put("created_at", System.currentTimeMillis());
        getWritableDatabase().insert("tasks", null, cv);
        return id;
    }

    public void decomposeTask(String parentId, String title) {
        String clean = title.length() > 28 ? title.substring(0, 28) : title;
        createTask("梳理范围与要点：" + clean, parentId, 1);
        createTask("核心深度执行：" + clean, parentId, 1);
        createTask("复盘核验与归档：" + clean, parentId, 1);
    }

    public void updateTaskStatus(String id, String status) {
        if (id == null || id.isEmpty()) return;
        ContentValues cv = new ContentValues();
        cv.put("agent_status", status);
        getWritableDatabase().update("tasks", cv, "id = ?", new String[]{id});
    }

    public void updateTaskTitle(String id, String title) {
        if (id == null || id.isEmpty() || title == null || title.trim().isEmpty()) return;
        ContentValues cv = new ContentValues();
        cv.put("title", title.trim());
        getWritableDatabase().update("tasks", cv, "id = ?", new String[]{id});
    }

    public void clearCompletedTasks() {
        getWritableDatabase().delete("tasks", "agent_status = 'DONE'", null);
    }

    public void deleteTask(String id) {
        getWritableDatabase().delete("tasks", "id = ? OR parent_task_id = ?", new String[]{id, id});
    }

    // --- Pomodoros ---
    public JSONObject startPomodoro(String taskId, int durationMinutes) {
        String id = "pom-" + UUID.randomUUID().toString().substring(0, 8);
        long now = System.currentTimeMillis();
        long endTs = now + durationMinutes * 60_000L;
        ContentValues cv = new ContentValues();
        cv.put("id", id);
        cv.put("task_id", taskId == null ? "" : taskId);
        cv.put("duration_minutes", durationMinutes);
        cv.put("end_timestamp", endTs);
        cv.put("status", "running");
        cv.put("created_at", now);
        getWritableDatabase().insert("pomodoros", null, cv);
        if (taskId != null && !taskId.isEmpty()) updateTaskStatus(taskId, "IN_POMODORO");
        JSONObject o = new JSONObject();
        try {
            o.put("session_id", id);
            o.put("end_timestamp", endTs);
        } catch (Exception ignored) {}
        return o;
    }

    public void finishPomodoro(String sessionId, String taskId, boolean completed) {
        ContentValues cv = new ContentValues();
        cv.put("status", completed ? "completed" : "skipped");
        getWritableDatabase().update("pomodoros", cv, "id = ?", new String[]{sessionId});
        if (taskId != null && !taskId.isEmpty()) {
            updateTaskStatus(taskId, completed ? "DONE" : "OVERDUE_RESCHEDULED");
        }
    }

    // --- Memories (short_term / permanent) ---
    public JSONArray listMemories() {
        JSONArray arr = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
            "SELECT id, memory_type, content, updated_at FROM memories ORDER BY updated_at DESC",
            null
        )) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getString(0));
                o.put("memory_type", c.getString(1));
                o.put("content", c.getString(2));
                o.put("updated_at", c.getLong(3));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    public String addMemory(String memoryType, String content) {
        String id = "mem-" + UUID.randomUUID().toString().substring(0, 8);
        ContentValues cv = new ContentValues();
        cv.put("id", id);
        cv.put("memory_type", "permanent".equals(memoryType) ? "permanent" : "short_term");
        cv.put("content", content.trim());
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().insert("memories", null, cv);
        return id;
    }

    public void updateMemoryType(String id, String memoryType) {
        ContentValues cv = new ContentValues();
        cv.put("memory_type", "permanent".equals(memoryType) ? "permanent" : "short_term");
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("memories", cv, "id = ?", new String[]{id});
    }

    public void deleteMemory(String id) {
        getWritableDatabase().delete("memories", "id = ?", new String[]{id});
    }
}
