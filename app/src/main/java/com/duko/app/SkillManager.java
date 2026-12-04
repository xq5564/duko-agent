package com.duko.app;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 标准 Agent Skills (SKILL.md) 管理器：
 * - 自动扫描 /storage/emulated/0/DukoShare/skills/<name>/SKILL.md 与 /root/.pi/skills/<name>/SKILL.md
 * - 解析 YAML Frontmatter (name / description)
 * - 支持按需读取全文、枚举 scripts/ 与 references/、开关启用状态、一键创建标准 Skill
 */
public final class SkillManager {
    public static final class SkillInfo {
        public final String name;
        public final String description;
        public final File skillDir;
        public final File skillMdFile;
        public final String displayPath;
        public final boolean hasScripts;
        public final boolean hasReferences;
        public final boolean enabled;

        SkillInfo(String name, String description, File skillDir, File skillMdFile,
                  String displayPath, boolean hasScripts, boolean hasReferences, boolean enabled) {
            this.name = name;
            this.description = description;
            this.skillDir = skillDir;
            this.skillMdFile = skillMdFile;
            this.displayPath = displayPath;
            this.hasScripts = hasScripts;
            this.hasReferences = hasReferences;
            this.enabled = enabled;
        }
    }

    private static final Pattern FM_PATTERN = Pattern.compile("^---\\s*\\r?\\n([\\s\\S]*?)\\r?\\n---");

    private final Context ctx;
    private final SharedPreferences prefs;

    public SkillManager(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = this.ctx.getSharedPreferences("duko_skills", Context.MODE_PRIVATE);
    }

    public File getPrimarySkillsDir() {
        File shareSkills = new File(UbuntuSandboxManager.SHARE_DIR_PATH, "skills");
        if ((shareSkills.exists() || shareSkills.mkdirs()) && shareSkills.canWrite()) {
            return shareSkills;
        }
        File rootSkills = new File(ctx.getFilesDir(), "ubuntu-rootfs/root/.pi/skills");
        rootSkills.mkdirs();
        return rootSkills;
    }

    public List<SkillInfo> listSkills() {
        Set<String> disabled = getDisabledSet();
        Map<String, SkillInfo> map = new LinkedHashMap<>();

        // 1. 优先扫描共享目录 /storage/emulated/0/DukoShare/skills/
        scanSkillsRoot(new File(UbuntuSandboxManager.SHARE_DIR_PATH, "skills"), "/storage/emulated/0/DukoShare/skills", disabled, map);
        // 2. 扫描沙箱 /root/.pi/skills/ 与 /root/.agents/skills/
        scanSkillsRoot(new File(ctx.getFilesDir(), "ubuntu-rootfs/root/.pi/skills"), "/root/.pi/skills", disabled, map);
        scanSkillsRoot(new File(ctx.getFilesDir(), "ubuntu-rootfs/root/.agents/skills"), "/root/.agents/skills", disabled, map);

        return new ArrayList<>(map.values());
    }

    private void scanSkillsRoot(File rootDir, String displayBase, Set<String> disabled, Map<String, SkillInfo> out) {
        if (rootDir == null || !rootDir.exists() || !rootDir.isDirectory()) return;
        File[] dirs = rootDir.listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            if (!d.isDirectory() || d.getName().startsWith(".")) continue;
            File md = new File(d, "SKILL.md");
            if (!md.exists() || !md.isFile()) continue;
            String raw = readText(md, 4096);
            String name = d.getName();
            String desc = "自定义 SKILL.md 技能";
            Matcher m = FM_PATTERN.matcher(raw);
            if (m.find()) {
                String fm = m.group(1);
                for (String line : fm.split("\\r?\\n")) {
                    int idx = line.indexOf(':');
                    if (idx <= 0) continue;
                    String k = line.substring(0, idx).trim().toLowerCase(java.util.Locale.ROOT);
                    String v = line.substring(idx + 1).trim().replaceAll("^['\"]|['\"]$", "");
                    if ("name".equals(k) && !v.isEmpty()) name = v;
                    else if ("description".equals(k) && !v.isEmpty()) desc = v;
                }
            }
            if (!out.containsKey(name)) {
                boolean hasScripts = new File(d, "scripts").isDirectory();
                boolean hasRefs = new File(d, "references").isDirectory();
                out.put(name, new SkillInfo(
                    name, desc, d, md,
                    displayBase + "/" + d.getName() + "/SKILL.md",
                    hasScripts, hasRefs, !disabled.contains(name)
                ));
            }
        }
    }

    public String readFullSkill(String skillName) {
        for (SkillInfo s : listSkills()) {
            if (s.name.equalsIgnoreCase(skillName) || s.skillDir.getName().equalsIgnoreCase(skillName)) {
                StringBuilder sb = new StringBuilder();
                sb.append("# Skill: ").append(s.name).append("\n");
                sb.append("Path: ").append(s.displayPath).append("\n\n");
                sb.append(readText(s.skillMdFile, 24000));
                if (s.hasScripts) {
                    sb.append("\n\n## Available scripts/\n");
                    File[] sc = new File(s.skillDir, "scripts").listFiles();
                    if (sc != null) {
                        for (File f : sc) sb.append("- ").append(f.getName()).append("\n");
                    }
                }
                if (s.hasReferences) {
                    sb.append("\n\n## Available references/\n");
                    File[] rf = new File(s.skillDir, "references").listFiles();
                    if (rf != null) {
                        for (File f : rf) sb.append("- ").append(f.getName()).append("\n");
                    }
                }
                return sb.toString();
            }
        }
        return null;
    }

    public boolean createSkill(String slug, String description, String bodyInstructions) {
        try {
            String cleanSlug = slug.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9\\-_\\u4e00-\\u9fa5]", "-");
            if (cleanSlug.isEmpty()) cleanSlug = "skill-" + System.currentTimeMillis();
            File dir = new File(getPrimarySkillsDir(), cleanSlug);
            dir.mkdirs();
            String md = "---\nname: " + cleanSlug + "\ndescription: " + description.replace("\n", " ").trim() + "\n---\n\n" + bodyInstructions.trim() + "\n";
            try (FileOutputStream fos = new FileOutputStream(new File(dir, "SKILL.md"))) {
                fos.write(md.getBytes(StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void deleteSkill(SkillInfo info) {
        if (info == null || info.skillDir == null) return;
        deleteRecursive(info.skillDir);
    }

    public void setSkillEnabled(String skillName, boolean enabled) {
        Set<String> disabled = getDisabledSet();
        if (enabled) disabled.remove(skillName);
        else disabled.add(skillName);
        JSONArray arr = new JSONArray();
        for (String s : disabled) arr.put(s);
        prefs.edit().putString("disabled_skills", arr.toString()).apply();
    }

    private Set<String> getDisabledSet() {
        Set<String> set = new HashSet<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("disabled_skills", "[]"));
            for (int i = 0; i < arr.length(); i++) set.add(arr.optString(i));
        } catch (Exception ignored) {}
        return set;
    }

    private static String readText(File f, int maxBytes) {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(maxBytes, f.length())];
            int n = fis.read(buf);
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
