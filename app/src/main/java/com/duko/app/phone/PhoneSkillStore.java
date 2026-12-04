package com.duko.app.phone;

import android.content.Context;
import com.duko.app.DukoLogger;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 手机操控技能录制与本地回放引擎（Phase 4：SkillRecorder & SkillReplayer）：
 * - 自动记录本轮执行成功的操控轨迹（打开应用、按文本/坐标点击、输入、滑动、按键）
 * - 支持将成功轨迹沉淀为本地可复用技能（phone_skills.json）
 * - 回放时优先按控件文本重新定位（抗分辨率与小幅改版），失败时安全交回 Agent 接管
 */
public final class PhoneSkillStore {
    private final File storeFile;
    private final List<JSONObject> currentTrajectory = new ArrayList<>();

    public PhoneSkillStore(Context ctx) {
        this.storeFile = new File(ctx.getApplicationContext().getFilesDir(), "duko_phone_skills.json");
    }

    public synchronized void beginTurn() {
        currentTrajectory.clear();
    }

    public synchronized void recordStep(String action, String targetText, int x, int y, String value) {
        try {
            JSONObject step = new JSONObject();
            step.put("action", action);
            if (targetText != null && !targetText.isEmpty()) step.put("target_text", targetText);
            if (x > 0 || y > 0) {
                step.put("x", x);
                step.put("y", y);
            }
            if (value != null && !value.isEmpty()) step.put("value", value);
            currentTrajectory.add(step);
        } catch (Exception ignored) {}
    }

    public synchronized String saveCurrentAsSkill(String name, String description) {
        if (name == null || name.trim().isEmpty()) {
            return "请提供技能名称（如「每日打卡」「查快递」）";
        }
        if (currentTrajectory.isEmpty()) {
            return "当前对话暂无可录制的手机操控轨迹，请先完成至少一步操控动作后再保存。";
        }
        String cleanName = name.trim();
        try {
            JSONArray all = loadAll();
            JSONArray next = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o != null && !cleanName.equals(o.optString("name"))) {
                    next.put(o);
                }
            }
            JSONObject skill = new JSONObject();
            skill.put("name", cleanName);
            skill.put("description", description == null ? "" : description.trim());
            skill.put("updated_at", System.currentTimeMillis());
            JSONArray steps = new JSONArray();
            for (JSONObject s : currentTrajectory) steps.put(s);
            skill.put("steps", steps);
            next.put(skill);
            saveAll(next);
            DukoLogger.log("PHONE_SKILL", "Saved skill: " + cleanName + " (" + steps.length() + " steps)");
            return "已保存手机操控技能「" + cleanName + "」（共 " + steps.length() + " 步），下次可直接通过 phone_skill_replay 一键回放！";
        } catch (Exception e) {
            return "保存技能失败：" + e.getMessage();
        }
    }

    public synchronized String listSkillsFormatted() {
        JSONArray all = loadAll();
        if (all.length() == 0) {
            return "当前尚未录制任何手机操控技能。执行跨应用流程后可调用 phone_skill_save 沉淀为本地技能。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("已录制的手机操控技能（共 ").append(all.length()).append(" 个）：\n");
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null) continue;
            JSONArray steps = o.optJSONArray("steps");
            int n = steps != null ? steps.length() : 0;
            sb.append("- ").append(o.optString("name")).append("（").append(n).append(" 步）");
            String d = o.optString("description");
            if (!d.isEmpty()) sb.append("：").append(d);
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    public synchronized JSONArray listRawSkills() {
        return loadAll();
    }

    public synchronized void deleteSkill(String name) {
        if (name == null) return;
        JSONArray all = loadAll();
        JSONArray next = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && !name.equals(o.optString("name"))) {
                next.put(o);
            }
        }
        saveAll(next);
    }

    public String replaySkill(String name, PhoneController phone, Runnable onEmergencyStop) {
        if (name == null || name.trim().isEmpty()) return "请指定要回放的技能名称";
        JSONObject target = null;
        JSONArray all = loadAll();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && name.trim().equalsIgnoreCase(o.optString("name"))) {
                target = o;
                break;
            }
        }
        if (target == null) {
            return "未找到名为「" + name + "」的已录制技能（可先调用 phone_skill_list 查看）。";
        }
        JSONArray steps = target.optJSONArray("steps");
        if (steps == null || steps.length() == 0) return "该技能为空，无可回放步骤。";

        StringBuilder log = new StringBuilder();
        log.append("开始回放技能「").append(name).append("」（共 ").append(steps.length()).append(" 步）：\n");
        for (int i = 0; i < steps.length(); i++) {
            JSONObject s = steps.optJSONObject(i);
            if (s == null) continue;
            String action = s.optString("action");
            String targetText = s.optString("target_text", "");
            String value = s.optString("value", "");
            int x = s.optInt("x", 0);
            int y = s.optInt("y", 0);

            String stepRes;
            if ("open".equals(action)) {
                stepRes = phone.openApp(value, onEmergencyStop);
            } else if ("tap".equals(action)) {
                stepRes = phone.tapByTextOrXY(targetText, x, y, onEmergencyStop);
            } else if ("tap_xy".equals(action)) {
                stepRes = phone.tapXY(x, y, onEmergencyStop);
            } else if ("type".equals(action)) {
                stepRes = phone.typeText(value, null, onEmergencyStop);
            } else if ("scroll".equals(action)) {
                stepRes = phone.scroll(value.isEmpty() ? "up" : value, onEmergencyStop);
            } else if ("key".equals(action)) {
                stepRes = phone.pressKey(value.isEmpty() ? "back" : value, onEmergencyStop);
            } else {
                stepRes = "跳过未知步骤: " + action;
            }
            log.append(i + 1).append(". [").append(action).append("] ").append(stepRes).append("\n");
            if (stepRes.startsWith("[SAFETY_BLOCKED]") || stepRes.startsWith("[PERMISSION_REQUIRED]") || stepRes.contains("失败")) {
                log.append("回放在第 ").append(i + 1).append(" 步中止，请由 Agent 重新读屏接管。");
                break;
            }
            DukoA11yService.sleepQuiet(400);
        }
        return log.toString().trim();
    }

    private JSONArray loadAll() {
        if (!storeFile.exists()) return new JSONArray();
        try (FileInputStream fis = new FileInputStream(storeFile)) {
            byte[] buf = new byte[(int) Math.min(storeFile.length(), 512 * 1024)];
            int n = fis.read(buf);
            if (n <= 0) return new JSONArray();
            return new JSONArray(new String(buf, 0, n, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private void saveAll(JSONArray arr) {
        try (FileOutputStream fos = new FileOutputStream(storeFile)) {
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }
}
