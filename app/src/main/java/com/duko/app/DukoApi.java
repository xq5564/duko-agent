package com.duko.app;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class DukoApi {
    private static final String PREF = "duko_session";
    private final SharedPreferences prefs;

    public DukoApi(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public boolean isLoggedIn() {
        return !getToken().isEmpty();
    }

    public String getToken() {
        return prefs.getString("token", "");
    }

    public String getEmail() {
        return prefs.getString("email", "");
    }

    public String getDisplayName() {
        return prefs.getString("display_name", "督客用户");
    }

    public void saveSession(String token, String email, String displayName) {
        prefs.edit()
            .putString("token", token)
            .putString("email", email)
            .putString("display_name", displayName)
            .apply();
    }

    public void logout() {
        prefs.edit().remove("token").remove("email").remove("display_name").apply();
    }

    public String getAiProvider() { return prefs.getString("ai_provider", "deepseek"); }
    public String getAiApiKey() { return prefs.getString("ai_api_key", ""); }
    public String getAiBaseUrl() { return prefs.getString("ai_base_url", "https://api.deepseek.com/v1"); }
    public String getAiModel() { return prefs.getString("ai_model", "deepseek-chat"); }

    public String getThinkingLevel() { return prefs.getString("thinking_level", "medium"); }
    public void setThinkingLevel(String level) { prefs.edit().putString("thinking_level", level).apply(); }

    public String getEnvironment() {
        String def = BuildConfig.ENABLE_UBUNTU_SANDBOX ? "local_sandbox" : "cloud_vm";
        return prefs.getString("agent_env", def);
    }
    public void setEnvironment(String env) { prefs.edit().putString("agent_env", env).apply(); }

    public String getControlMode() { return prefs.getString("control_mode", "default"); }
    public void setControlMode(String mode) { prefs.edit().putString("control_mode", mode).apply(); }

    public String getRemoteHost() { return prefs.getString("remote_host", ""); }
    public void setRemoteHost(String host) { prefs.edit().putString("remote_host", host).apply(); }

    public double getModelSpeed(String modelName) {
        return Double.longBitsToDouble(prefs.getLong("tok_speed_" + modelName, Double.doubleToLongBits(0.0)));
    }
    public void saveModelSpeed(String modelName, double tokPerSec) {
        if (tokPerSec <= 0) return;
        prefs.edit().putLong("tok_speed_" + modelName, Double.doubleToLongBits(tokPerSec)).apply();
    }

    public JSONArray getSavedModels() {
        String raw = prefs.getString("saved_models_json", "");
        JSONArray clean = new JSONArray();
        try {
            if (!raw.isEmpty()) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    // 仅保留用户实际配置过（非空 API Key）的模型，自动清除未配置假模型
                    if (!o.optString("name", "").trim().isEmpty() && !o.optString("api_key", "").trim().isEmpty()) {
                        clean.put(o);
                    }
                }
                if (clean.length() != arr.length()) {
                    prefs.edit().putString("saved_models_json", clean.toString()).apply();
                }
            }
        } catch (Exception ignored) {}
        return clean;
    }

    public void deleteSavedModel(String name) {
        JSONArray arr = getSavedModels();
        JSONArray next = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !name.equals(o.optString("name"))) {
                next.put(o);
            }
        }
        prefs.edit().putString("saved_models_json", next.toString()).apply();
        if (name.equals(getAiModel())) {
            if (next.length() > 0) {
                JSONObject first = next.optJSONObject(0);
                if (first != null) {
                    prefs.edit()
                        .putString("ai_provider", first.optString("provider", "custom"))
                        .putString("ai_api_key", first.optString("api_key", ""))
                        .putString("ai_base_url", first.optString("base_url", ""))
                        .putString("ai_model", first.optString("name", ""))
                        .apply();
                }
            } else {
                prefs.edit().putString("ai_model", "").apply();
            }
        }
    }

    public static boolean inferVisionCapable(String modelName) {
        if (modelName == null) return false;
        String m = modelName.toLowerCase(java.util.Locale.ROOT);
        return m.contains("vision") || m.contains("-vl") || m.contains("vl-")
            || m.contains("gpt-4o") || m.contains("gpt-4.1") || m.contains("gpt-5")
            || m.contains("claude-3") || m.contains("claude-4") || m.contains("sonnet") || m.contains("opus")
            || m.contains("gemini") || m.contains("kimi") || m.contains("glm-4v") || m.contains("doubao")
            || m.contains("omni") || m.contains("multimodal") || m.contains("qwen2.5-vl") || m.contains("qwen-vl");
    }

    public boolean isModelCapEnabled(String modelName, String capKey) {
        JSONArray arr = getSavedModels();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && modelName.equals(o.optString("name"))) {
                if (o.has("cap_" + capKey)) return o.optBoolean("cap_" + capKey);
                break;
            }
        }
        if ("vision".equals(capKey)) return inferVisionCapable(modelName);
        return true; // tools / reasoning 默认开启
    }

    public void setModelCapEnabled(String modelName, String capKey, boolean enabled) {
        try {
            JSONArray cur = getSavedModels();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o != null && modelName.equals(o.optString("name"))) {
                    o.put("cap_" + capKey, enabled);
                }
            }
            prefs.edit().putString("saved_models_json", cur.toString()).apply();
        } catch (Exception ignored) {}
    }

    public boolean isGeekMode() {
        return prefs.getBoolean("geek_mode", false);
    }

    public void setGeekMode(boolean enabled) {
        prefs.edit().putBoolean("geek_mode", enabled).apply();
        DukoLogger.log("MODE", "App mode -> " + (enabled ? "geek" : "user"));
    }

    /**
     * 手机操控模式：
     * - "foreground"：前台操作（需要无障碍服务）
     * - "virtual_display"：虚拟屏操作（需要 Shizuku 或 Root）
     */
    public String getPhoneControlMode() {
        return prefs.getString("phone_control_mode", "foreground");
    }

    public void setPhoneControlMode(String mode) {
        String clean = "virtual_display".equals(mode) ? "virtual_display" : "foreground";
        prefs.edit().putString("phone_control_mode", clean).apply();
        DukoLogger.log("PHONE_MODE", "Phone control mode -> " + clean);
    }

    public boolean isPrivacyAgreed() {
        return prefs.getBoolean("privacy_agreed", false);
    }

    public void setPrivacyAgreed(boolean agreed) {
        prefs.edit().putBoolean("privacy_agreed", agreed).apply();
    }

    public boolean isOnboardingDone() {
        return prefs.getBoolean("onboarding_done", false);
    }

    public void setOnboardingDone(boolean done) {
        prefs.edit().putBoolean("onboarding_done", done).apply();
    }

    public boolean isPendingFirstGreeting() {
        return prefs.getBoolean("pending_first_greeting", false);
    }

    public void setPendingFirstGreeting(boolean pending) {
        prefs.edit().putBoolean("pending_first_greeting", pending).apply();
    }

    public void upsertSavedModel(String name, String provider, String baseUrl, String apiKey) {
        if (name == null || name.trim().isEmpty() || apiKey == null || apiKey.trim().isEmpty()) return;
        JSONArray arr = getSavedModels();
        JSONArray next = new JSONArray();
        boolean replaced = false;
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (name.equals(o.optString("name"))) {
                    o.put("provider", provider).put("base_url", baseUrl).put("api_key", apiKey);
                    replaced = true;
                }
                next.put(o);
            }
            if (!replaced) {
                next.put(new JSONObject().put("name", name).put("provider", provider).put("base_url", baseUrl).put("api_key", apiKey).put("speed", 0.0));
            }
            prefs.edit().putString("saved_models_json", next.toString()).apply();
        } catch (Exception ignored) {}
    }

    /**
     * 手机端直连模型厂商 /models 拉取模型列表（不经过远程服务器）
     */
    public java.util.List<String> fetchRemoteModels(String baseUrl, String apiKey) throws Exception {
        String cleanUrl = baseUrl.trim().replaceAll("/+$", "");
        URL url = new URL(cleanUrl + "/models");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(25000);
        conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        JSONObject res = sb.length() > 0 ? new JSONObject(sb.toString()) : new JSONObject();
        if (code < 200 || code >= 300) {
            JSONObject err = res.optJSONObject("error");
            throw new Exception(err != null ? err.optString("message", "HTTP " + code) : ("HTTP " + code));
        }
        JSONArray arr = res.optJSONArray("data");
        java.util.List<String> out = new java.util.ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                String id = item != null ? item.optString("id", "").trim() : "";
                if (!id.isEmpty()) out.add(id);
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    public void saveLocalAiConfig(String provider, String apiKey, String baseUrl, String model) {
        prefs.edit()
            .putString("ai_provider", provider)
            .putString("ai_api_key", apiKey)
            .putString("ai_base_url", baseUrl)
            .putString("ai_model", model)
            .apply();
        upsertSavedModel(model, provider, baseUrl, apiKey);
    }

    // ===== Pi Agent 核心配置与插件系统（100% 本地存储）=====
    public String getAgentEngineMode() { return prefs.getString("agent_engine_mode", "native"); }
    public void setAgentEngineMode(String mode) {
        String v = "pi_cli".equals(mode) ? "pi_cli" : ("dsh".equals(mode) ? "dsh" : "native");
        prefs.edit().putString("agent_engine_mode", v).apply();
    }

    /** 0 表示无上限 */
    public int getAgentMaxTurns() {
        int raw = prefs.getInt("agent_max_turns", 20);
        if (raw <= 0) return 0;
        return Math.max(2, Math.min(40, raw));
    }

    public void setAgentMaxTurns(int n) {
        int v = (n <= 0) ? 0 : Math.max(2, Math.min(40, n));
        prefs.edit().putInt("agent_max_turns", v).apply();
    }

    public boolean isAgentToolEnabled(String toolGroup) {
        return prefs.getBoolean("agent_tool_" + toolGroup, true);
    }
    public void setAgentToolEnabled(String toolGroup, boolean enabled) {
        prefs.edit().putBoolean("agent_tool_" + toolGroup, enabled).apply();
    }

    // ===== 联网搜索配置（默认免 Key 开箱即用，支持可选升级博查/Tavily/Serper/SearXNG）=====
    public boolean isWebSearchEnabled() {
        return isAgentToolEnabled("web_search");
    }
    public void setWebSearchEnabled(boolean enabled) {
        setAgentToolEnabled("web_search", enabled);
    }

    public String getWebSearchProvider() {
        return prefs.getString("web_search_provider", "auto");
    }
    public void setWebSearchProvider(String provider) {
        String p = provider == null ? "auto" : provider.trim().toLowerCase();
        if (!"tavily".equals(p) && !"bocha".equals(p) && !"serper".equals(p) && !"searxng".equals(p)) {
            p = "auto";
        }
        prefs.edit().putString("web_search_provider", p).apply();
    }

    public String getWebSearchApiKey() {
        return prefs.getString("web_search_api_key", "");
    }
    public void setWebSearchApiKey(String key) {
        prefs.edit().putString("web_search_api_key", key != null ? key.trim() : "").apply();
    }

    public String getWebSearchBaseUrl() {
        return prefs.getString("web_search_base_url", "");
    }
    public void setWebSearchBaseUrl(String url) {
        prefs.edit().putString("web_search_base_url", url != null ? url.trim() : "").apply();
    }

    public String getAgentCustomPrompt() { return prefs.getString("agent_custom_prompt", ""); }
    public void setAgentCustomPrompt(String prompt) { prefs.edit().putString("agent_custom_prompt", prompt != null ? prompt : "").apply(); }

    public JSONArray getInstalledPlugins() {
        String raw = prefs.getString("agent_plugins_json", "");
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try { return new JSONArray(raw); } catch (Exception e) { return new JSONArray(); }
    }

    public void saveInstalledPlugins(JSONArray arr) {
        prefs.edit().putString("agent_plugins_json", arr != null ? arr.toString() : "[]").apply();
    }

    public boolean isPluginInstalled(String pluginId) {
        JSONArray arr = getInstalledPlugins();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && pluginId.equals(o.optString("id"))) return true;
        }
        return false;
    }

    public void installPlugin(String id, String name, String desc, String category, String promptRule) {
        try {
            JSONArray cur = getInstalledPlugins();
            JSONArray next = new JSONArray();
            boolean updated = false;
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("id"))) {
                    o.put("name", name).put("desc", desc).put("category", category).put("prompt", promptRule).put("enabled", true);
                    updated = true;
                }
                next.put(o);
            }
            if (!updated) {
                next.put(new JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("desc", desc)
                    .put("category", category)
                    .put("prompt", promptRule)
                    .put("enabled", true));
            }
            saveInstalledPlugins(next);
        } catch (Exception ignored) {}
    }

    public void setPluginEnabled(String id, boolean enabled) {
        try {
            JSONArray cur = getInstalledPlugins();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) {
                    o.put("enabled", enabled);
                }
            }
            saveInstalledPlugins(cur);
        } catch (Exception ignored) {}
    }

    public void uninstallPlugin(String id) {
        JSONArray cur = getInstalledPlugins();
        JSONArray next = new JSONArray();
        for (int i = 0; i < cur.length(); i++) {
            JSONObject o = cur.optJSONObject(i);
            if (o != null && !id.equals(o.optString("id"))) next.put(o);
        }
        saveInstalledPlugins(next);
    }

    private JSONObject request(String method, String path, JSONObject body) throws Exception {
        URL url = new URL(BuildConfig.DUKO_SERVER_URL + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        String token = getToken();
        if (!token.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (body != null) {
            conn.setDoOutput(true);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        JSONObject json = sb.length() > 0 ? new JSONObject(sb.toString()) : new JSONObject();
        if (code < 200 || code >= 300) {
            throw new Exception(json.optString("error", "请求失败 (" + code + ")"));
        }
        return json;
    }

    public JSONObject sendEmailCode(String email) throws Exception {
        JSONObject b = new JSONObject().put("email", email);
        return request("POST", "/api/v1/auth/send-code", b);
    }

    public JSONObject verifyEmailLogin(String email, String code, String displayName) throws Exception {
        JSONObject b = new JSONObject()
            .put("email", email)
            .put("code", code)
            .put("display_name", displayName);
        JSONObject res = request("POST", "/api/v1/auth/verify-login", b);
        JSONObject user = res.optJSONObject("user_info");
        saveSession(
            res.optString("token", ""),
            user != null ? user.optString("phone_email", email) : email,
            user != null ? user.optString("display_name", displayName) : displayName
        );
        return res;
    }

    public JSONArray listChat() throws Exception {
        return request("GET", "/api/v1/chat", null).optJSONArray("messages");
    }

    public JSONObject sendChat(String message) throws Exception {
        JSONObject b = new JSONObject()
            .put("message", message)
            .put("api_key", getAiApiKey())
            .put("base_url", getAiBaseUrl())
            .put("model", getAiModel())
            .put("thinking_level", getThinkingLevel())
            .put("environment", getEnvironment())
            .put("control_mode", getControlMode());
        JSONObject res = request("POST", "/api/v1/chat", b);
        double spd = res.optDouble("tokens_per_sec", 0.0);
        if (spd > 0) saveModelSpeed(getAiModel(), spd);
        return res;
    }

    public interface StreamCallbacks {
        void onThinkDelta(String delta);
        void onTextDelta(String delta);
        void onToolStart(String tool, String input);
        void onToolEnd(String tool, String input, String output, boolean ok);
        void onApprovalRequired(JSONObject pending);
        void onDone(double tokensPerSec);
        void onError(String message);
    }

    public static final class StreamHandle {
        private volatile HttpURLConnection conn;
        private volatile boolean cancelled = false;
        void attach(HttpURLConnection c) { this.conn = c; }
        public void cancel() {
            cancelled = true;
            HttpURLConnection c = conn;
            if (c != null) {
                new Thread(() -> { try { c.disconnect(); } catch (Exception ignored) {} }).start();
            }
        }
        public boolean isCancelled() { return cancelled; }
    }

    public StreamHandle streamChat(String message, StreamCallbacks cb) {
        StreamHandle handle = new StreamHandle();
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(BuildConfig.DUKO_SERVER_URL + "/api/v1/chat/stream");
                conn = (HttpURLConnection) url.openConnection();
                handle.attach(conn);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(120000);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("Accept", "text/event-stream");
                String token = getToken();
                if (!token.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + token);

                JSONObject b = new JSONObject()
                    .put("message", message)
                    .put("api_key", getAiApiKey())
                    .put("base_url", getAiBaseUrl())
                    .put("model", getAiModel())
                    .put("thinking_level", getThinkingLevel())
                    .put("environment", getEnvironment())
                    .put("control_mode", getControlMode());
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(b.toString().getBytes(StandardCharsets.UTF_8));
                }

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    cb.onError("HTTP " + code);
                    return;
                }

                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    String curEvent = "message";
                    while (!handle.isCancelled() && (line = br.readLine()) != null) {
                        if (line.startsWith("event:")) {
                            curEvent = line.substring(6).trim();
                        } else if (line.startsWith("data:")) {
                            String jsonStr = line.substring(5).trim();
                            if (jsonStr.isEmpty()) continue;
                            JSONObject data = new JSONObject(jsonStr);
                            if ("think_delta".equals(curEvent)) {
                                cb.onThinkDelta(data.optString("delta"));
                            } else if ("text_delta".equals(curEvent)) {
                                cb.onTextDelta(data.optString("delta"));
                            } else if ("tool_start".equals(curEvent)) {
                                cb.onToolStart(data.optString("tool"), data.optString("input"));
                            } else if ("tool_end".equals(curEvent)) {
                                cb.onToolEnd(data.optString("tool"), data.optString("input"), data.optString("output"), data.optBoolean("ok", true));
                            } else if ("approval_required".equals(curEvent)) {
                                cb.onApprovalRequired(data);
                            } else if ("done".equals(curEvent)) {
                                double spd = data.optDouble("tokens_per_sec", 0.0);
                                if (spd > 0) saveModelSpeed(getAiModel(), spd);
                                cb.onDone(spd);
                            } else if ("error".equals(curEvent)) {
                                cb.onError(data.optString("message", "流式输出异常"));
                            }
                        }
                    }
                }
            } catch (Exception e) {
                if (!handle.isCancelled()) {
                    cb.onError(e.getMessage() != null ? e.getMessage() : "连接中断");
                }
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }).start();
        return handle;
    }

    public JSONObject approveChatTool(String approvalId, boolean approved) throws Exception {
        JSONObject b = new JSONObject()
            .put("approval_id", approvalId)
            .put("approved", approved);
        JSONObject res = request("POST", "/api/v1/chat/approve-tool", b);
        double spd = res.optDouble("tokens_per_sec", 0.0);
        if (spd > 0) saveModelSpeed(getAiModel(), spd);
        return res;
    }

    public JSONArray listTasks() throws Exception {
        return request("GET", "/api/v1/tasks", null).optJSONArray("tasks");
    }

    public JSONObject createTask(String title) throws Exception {
        return request("POST", "/api/v1/tasks", new JSONObject().put("title", title).put("estimated_pomodoros", 1));
    }

    public JSONObject decomposeTask(String id, String rawPrompt) throws Exception {
        return request("POST", "/api/v1/tasks/" + id + "/decompose", new JSONObject().put("raw_prompt", rawPrompt).put("source_client", "android"));
    }

    public JSONObject deleteTask(String id) throws Exception {
        return request("DELETE", "/api/v1/tasks/" + id, null);
    }

    public JSONObject startPomodoro(String taskId, int minutes) throws Exception {
        JSONObject b = new JSONObject()
            .put("task_id", taskId)
            .put("duration_minutes", minutes)
            .put("source_device", BuildConfig.ENABLE_UBUNTU_SANDBOX ? "android_direct" : "android_store");
        return request("POST", "/api/v1/pomodoros/start", b);
    }

    public JSONObject completePomodoro(String sessionId) throws Exception {
        return request("POST", "/api/v1/pomodoros/" + sessionId + "/complete", new JSONObject());
    }

    public JSONObject skipPomodoro(String sessionId) throws Exception {
        return request("POST", "/api/v1/pomodoros/" + sessionId + "/skip", new JSONObject());
    }

    public JSONObject getAiConfig() throws Exception {
        return request("GET", "/api/v1/users/ai-config", null).optJSONObject("ai_config");
    }

    public JSONObject saveAiConfig(String provider, String apiKey, String baseUrl, String model) throws Exception {
        saveLocalAiConfig(provider, apiKey, baseUrl, model);
        JSONObject b = new JSONObject()
            .put("provider", provider)
            .put("api_key", apiKey)
            .put("base_url", baseUrl)
            .put("model", model);
        return request("PUT", "/api/v1/users/ai-config", b);
    }

    public JSONArray listMemories() throws Exception {
        return request("GET", "/api/v1/memories", null).optJSONArray("memories");
    }

    public JSONObject addMemory(String memoryType, String content) throws Exception {
        return request("POST", "/api/v1/memories", new JSONObject().put("memory_type", memoryType).put("content", content));
    }

    public JSONObject updateMemoryType(String id, String memoryType) throws Exception {
        return request("PATCH", "/api/v1/memories/" + id, new JSONObject().put("memory_type", memoryType));
    }

    public JSONObject deleteMemory(String id) throws Exception {
        return request("DELETE", "/api/v1/memories/" + id, null);
    }

    public JSONObject getRootfsManifest() throws Exception {
        return request("GET", "/api/v1/releases/latest?channel=direct&platform=ubuntu_rootfs", null);
    }
}
