package com.duko.app;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 督客 Duko 端侧统一隐私脱敏引擎（PrivacyMasker）：
 * - 在文本发往大模型前、屏幕无障碍抓取/截屏打码时、开发者日志写入时自动拦截并脱敏敏感信息
 * - 支持 3 种脱敏模式（首尾保留 / 语义占位 / 全星号）、7 项内置规则与用户自定义敏感词
 */
public final class PrivacyMasker {
    private static final String PREF = "duko_privacy_mask";

    public static final String MODE_PARTIAL = "partial";
    public static final String MODE_TAG = "tag";
    public static final String MODE_FULL = "full";

    public static final String SCOPE_LLM = "scope_llm";
    public static final String SCOPE_SCREEN = "scope_screen";
    public static final String SCOPE_LOG = "scope_log";

    public static final String RULE_PHONE = "rule_phone";
    public static final String RULE_ID_CARD = "rule_id_card";
    public static final String RULE_BANK_CARD = "rule_bank_card";
    public static final String RULE_OTP = "rule_otp";
    public static final String RULE_EMAIL = "rule_email";
    public static final String RULE_API_KEY = "rule_api_key";
    public static final String RULE_IP = "rule_ip";

    private static final Pattern P_PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern P_ID_CARD = Pattern.compile("(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)");
    private static final Pattern P_BANK_CARD = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");
    private static final Pattern P_OTP = Pattern.compile("(验证码|校验码|动态码|口令)([^\\d\\n]{0,6})(\\d{4,8})");
    private static final Pattern P_EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern P_API_KEY = Pattern.compile("(?:sk-[A-Za-z0-9_-]{12,}|AIza[0-9A-Za-z_-]{20,}|ghp_[0-9A-Za-z]{20,}|Bearer\\s+[A-Za-z0-9._-]{16,})");
    private static final Pattern P_IP = Pattern.compile("(?<!\\d)(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?!\\d)");

    public static final class RuleSpec {
        public final String key;
        public final String title;
        public final String desc;
        public final boolean defaultOn;

        public RuleSpec(String key, String title, String desc, boolean defaultOn) {
            this.key = key;
            this.title = title;
            this.desc = desc;
            this.defaultOn = defaultOn;
        }
    }

    public static final RuleSpec[] BUILTIN_RULES = {
        new RuleSpec(RULE_PHONE, "手机号", "识别中国大陆 11 位手机号，如 138****8888", true),
        new RuleSpec(RULE_ID_CARD, "身份证号", "识别 18 位公民身份证号码", true),
        new RuleSpec(RULE_BANK_CARD, "银行卡号", "识别 16~19 位银行卡号", true),
        new RuleSpec(RULE_OTP, "短信验证码", "识别验证码 / 校验码 / 动态码数字", true),
        new RuleSpec(RULE_EMAIL, "电子邮箱", "识别常见邮箱地址，如 u***@example.com", true),
        new RuleSpec(RULE_API_KEY, "API Key 与令牌", "识别 sk- / AIza / ghp_ / Bearer 等密钥", true),
        new RuleSpec(RULE_IP, "IPv4 地址", "识别网络 IP 地址（开发调试时可按需开启）", false)
    };

    public static final class PreviewResult {
        public final String maskedText;
        public final int hitCount;
        public final List<String> hitCategories;

        public PreviewResult(String maskedText, int hitCount, List<String> hitCategories) {
            this.maskedText = maskedText;
            this.hitCount = hitCount;
            this.hitCategories = hitCategories;
        }
    }

    private static volatile PrivacyMasker instance;
    private final SharedPreferences prefs;

    private PrivacyMasker(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static void init(Context ctx) {
        if (instance == null && ctx != null) {
            synchronized (PrivacyMasker.class) {
                if (instance == null) {
                    instance = new PrivacyMasker(ctx);
                }
            }
        }
    }

    public static PrivacyMasker get(Context ctx) {
        if (instance == null && ctx != null) {
            init(ctx);
        }
        return instance;
    }

    public static PrivacyMasker getIfReady() {
        return instance;
    }

    public boolean isEnabled() {
        return prefs.getBoolean("master_enabled", true);
    }

    public void setEnabled(boolean enabled) {
        prefs.edit().putBoolean("master_enabled", enabled).apply();
    }

    public String getMode() {
        return prefs.getString("mask_mode", MODE_PARTIAL);
    }

    public void setMode(String mode) {
        prefs.edit().putString("mask_mode", mode).apply();
    }

    public boolean isScopeEnabled(String scopeKey) {
        return prefs.getBoolean(scopeKey, true);
    }

    public void setScopeEnabled(String scopeKey, boolean enabled) {
        prefs.edit().putBoolean(scopeKey, enabled).apply();
    }

    public boolean isRuleEnabled(String ruleKey) {
        for (RuleSpec r : BUILTIN_RULES) {
            if (r.key.equals(ruleKey)) {
                return prefs.getBoolean(ruleKey, r.defaultOn);
            }
        }
        return prefs.getBoolean(ruleKey, true);
    }

    public void setRuleEnabled(String ruleKey, boolean enabled) {
        prefs.edit().putBoolean(ruleKey, enabled).apply();
    }

    public int getEnabledRuleCount() {
        int c = 0;
        for (RuleSpec r : BUILTIN_RULES) {
            if (isRuleEnabled(r.key)) c++;
        }
        return c;
    }

    public List<String> getCustomKeywords() {
        List<String> list = new ArrayList<>();
        String raw = prefs.getString("custom_keywords_json", "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String w = arr.optString(i, "").trim();
                if (!w.isEmpty()) list.add(w);
            }
        } catch (Exception ignored) {}
        return list;
    }

    public boolean addCustomKeyword(String word) {
        String clean = word != null ? word.trim() : "";
        if (clean.isEmpty()) return false;
        List<String> list = getCustomKeywords();
        for (String existing : list) {
            if (existing.equalsIgnoreCase(clean)) return false;
        }
        list.add(clean);
        saveCustomKeywords(list);
        return true;
    }

    public void removeCustomKeyword(String word) {
        List<String> list = getCustomKeywords();
        List<String> next = new ArrayList<>();
        for (String item : list) {
            if (!item.equals(word)) next.add(item);
        }
        saveCustomKeywords(next);
    }

    private void saveCustomKeywords(List<String> list) {
        JSONArray arr = new JSONArray();
        for (String w : list) arr.put(w);
        prefs.edit().putString("custom_keywords_json", arr.toString()).apply();
    }

    public static final String[] STAT_CATEGORIES = {
        "手机号", "身份证", "银行卡", "验证码", "邮箱", "密钥", "IP地址", "敏感词", "密码框", "截屏区域"
    };

    public long getTotalMaskedCount() {
        return prefs.getLong("total_masked_count", 0L);
    }

    public long getTodayMaskedCount() {
        String today = currentDayKey();
        if (!today.equals(prefs.getString("stats_day_key", ""))) {
            return 0L;
        }
        return prefs.getLong("today_masked_count", 0L);
    }

    public long getScopeMaskedCount(String scopeKey) {
        return prefs.getLong("count_" + scopeKey, 0L);
    }

    public long getLastMaskedTimeMs() {
        return prefs.getLong("last_masked_at", 0L);
    }

    public Map<String, Long> getCategoryCounts() {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String cat : STAT_CATEGORIES) {
            long c = prefs.getLong("cat_" + cat, 0L);
            if (c > 0) out.put(cat, c);
        }
        return out;
    }

    public void resetStats() {
        SharedPreferences.Editor ed = prefs.edit()
            .putLong("total_masked_count", 0L)
            .putLong("today_masked_count", 0L)
            .putLong("last_masked_at", 0L)
            .putLong("count_" + SCOPE_LLM, 0L)
            .putLong("count_" + SCOPE_SCREEN, 0L)
            .putLong("count_" + SCOPE_LOG, 0L);
        for (String cat : STAT_CATEGORIES) {
            ed.putLong("cat_" + cat, 0L);
        }
        ed.apply();
    }

    private String currentDayKey() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    private void recordStats(String scopeKey, int totalHits, Map<String, Integer> categoryHits) {
        if (totalHits <= 0) return;
        synchronized (this) {
            String today = currentDayKey();
            String savedDay = prefs.getString("stats_day_key", "");
            long todayCur = today.equals(savedDay) ? prefs.getLong("today_masked_count", 0L) : 0L;
            long totalCur = prefs.getLong("total_masked_count", 0L);
            long scopeCur = prefs.getLong("count_" + scopeKey, 0L);

            SharedPreferences.Editor ed = prefs.edit()
                .putString("stats_day_key", today)
                .putLong("today_masked_count", todayCur + totalHits)
                .putLong("total_masked_count", totalCur + totalHits)
                .putLong("count_" + scopeKey, scopeCur + totalHits)
                .putLong("last_masked_at", System.currentTimeMillis());

            if (categoryHits != null) {
                for (Map.Entry<String, Integer> e : categoryHits.entrySet()) {
                    if (e.getValue() != null && e.getValue() > 0) {
                        String k = "cat_" + e.getKey();
                        ed.putLong(k, prefs.getLong(k, 0L) + e.getValue());
                    }
                }
            }
            ed.apply();
        }
    }

    /**
     * 供 ScreenMask 截屏打码后上报本次涂黑的敏感区域数量
     */
    public void recordScreenMaskHits(int totalRegions, int passwordRegions) {
        if (totalRegions <= 0) return;
        Map<String, Integer> cats = new LinkedHashMap<>();
        if (passwordRegions > 0) cats.put("密码框", passwordRegions);
        int other = totalRegions - passwordRegions;
        if (other > 0) cats.put("截屏区域", other);
        recordStats(SCOPE_SCREEN, totalRegions, cats);
    }

    public boolean shouldMaskLlm() {
        return isEnabled() && isScopeEnabled(SCOPE_LLM);
    }

    public boolean shouldMaskScreen() {
        return isEnabled() && isScopeEnabled(SCOPE_SCREEN);
    }

    public boolean shouldMaskLog() {
        return isEnabled() && isScopeEnabled(SCOPE_LOG);
    }

    public String maskForLlm(String text) {
        if (text == null || text.isEmpty() || !shouldMaskLlm()) return text;
        PreviewResult r = runMask(text, SCOPE_LLM);
        return r.maskedText;
    }

    public String maskForScreen(String text) {
        if (text == null || text.isEmpty() || !shouldMaskScreen()) return text;
        PreviewResult r = runMask(text, SCOPE_SCREEN);
        return r.maskedText;
    }

    public String maskForLog(String text) {
        if (text == null || text.isEmpty() || !shouldMaskLog()) return text;
        PreviewResult r = runMask(text, SCOPE_LOG);
        return r.maskedText;
    }

    public static String maskScreenIfReady(String text) {
        PrivacyMasker m = instance;
        return m != null ? m.maskForScreen(text) : text;
    }

    public PreviewResult preview(String text) {
        if (text == null || text.isEmpty()) {
            return new PreviewResult("", 0, new ArrayList<>());
        }
        return runMask(text, null);
    }

    /**
     * 供 ScreenMask 截屏打码调用：判断控件文本是否命中任意已启用的敏感规则或自定义敏感词
     */
    public boolean isSensitiveText(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        if (!shouldMaskScreen()) return false;
        if (isRuleEnabled(RULE_API_KEY) && P_API_KEY.matcher(text).find()) return true;
        if (isRuleEnabled(RULE_ID_CARD) && P_ID_CARD.matcher(text).find()) return true;
        if (isRuleEnabled(RULE_BANK_CARD) && P_BANK_CARD.matcher(text).find()) return true;
        if (isRuleEnabled(RULE_PHONE) && P_PHONE.matcher(text).find()) return true;
        if (isRuleEnabled(RULE_OTP) && P_OTP.matcher(text).find()) return true;
        if (isRuleEnabled(RULE_EMAIL) && P_EMAIL.matcher(text).find()) return true;
        if (isRuleEnabled(RULE_IP) && P_IP.matcher(text).find()) return true;
        String lower = text.toLowerCase();
        for (String kw : getCustomKeywords()) {
            if (!kw.isEmpty() && lower.contains(kw.toLowerCase())) return true;
        }
        return false;
    }

    public String buildSummary() {
        if (!isEnabled()) {
            return "已关闭 · 累计已脱敏 " + getTotalMaskedCount() + " 次";
        }
        int rules = getEnabledRuleCount();
        long today = getTodayMaskedCount();
        long total = getTotalMaskedCount();
        return "已开启 · " + rules + " 项规则 · 今日 " + today + " 次 · 累计 " + total + " 次";
    }

    private PreviewResult runMask(String input, String scopeForStats) {
        String mode = getMode();
        String out = input;
        int[] hits = {0};
        Set<String> cats = new LinkedHashSet<>();
        Map<String, Integer> catHits = new LinkedHashMap<>();

        // 1. 先处理自定义敏感词（按长度降序，避免短词截断长词）
        List<String> kws = getCustomKeywords();
        kws.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String kw : kws) {
            if (kw.isEmpty()) continue;
            Pattern p = Pattern.compile(Pattern.quote(kw), Pattern.CASE_INSENSITIVE);
            out = replaceWith(out, p, "敏感词", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:敏感词]";
                if (MODE_FULL.equals(mode)) return "******";
                if (raw.length() <= 2) return "**";
                return raw.charAt(0) + "**" + raw.charAt(raw.length() - 1);
            });
        }

        // 2. API Key / Token（优先于普通数字/字母规则）
        if (isRuleEnabled(RULE_API_KEY)) {
            out = replaceWith(out, P_API_KEY, "密钥", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:密钥]";
                if (MODE_FULL.equals(mode)) return "******";
                if (raw.length() <= 10) return "******";
                return raw.substring(0, 6) + "****" + raw.substring(raw.length() - 4);
            });
        }

        // 3. 身份证号（18位，需在银行卡号前匹配）
        if (isRuleEnabled(RULE_ID_CARD)) {
            out = replaceWith(out, P_ID_CARD, "身份证", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:身份证]";
                if (MODE_FULL.equals(mode)) return "******************";
                return raw.substring(0, 4) + "**********" + raw.substring(raw.length() - 4);
            });
        }

        // 4. 银行卡号（16~19位）
        if (isRuleEnabled(RULE_BANK_CARD)) {
            out = replaceWith(out, P_BANK_CARD, "银行卡", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:银行卡]";
                if (MODE_FULL.equals(mode)) return "****************";
                return raw.substring(0, 4) + "********" + raw.substring(raw.length() - 4);
            });
        }

        // 5. 手机号（11位）
        if (isRuleEnabled(RULE_PHONE)) {
            out = replaceWith(out, P_PHONE, "手机号", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:手机号]";
                if (MODE_FULL.equals(mode)) return "***********";
                return raw.substring(0, 3) + "****" + raw.substring(raw.length() - 4);
            });
        }

        // 6. 验证码
        if (isRuleEnabled(RULE_OTP)) {
            Matcher m = P_OTP.matcher(out);
            StringBuffer sb = new StringBuffer();
            boolean matched = false;
            while (m.find()) {
                matched = true;
                hits[0]++;
                cats.add("验证码");
                catHits.put("验证码", catHits.getOrDefault("验证码", 0) + 1);
                String prefix = m.group(1) != null ? m.group(1) : "验证码";
                String sep = m.group(2) != null ? m.group(2) : "";
                String rep = MODE_TAG.equals(mode)
                    ? (prefix + sep + "[已脱敏:验证码]")
                    : (prefix + sep + "******");
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            if (matched) {
                m.appendTail(sb);
                out = sb.toString();
            }
        }

        // 7. 电子邮箱
        if (isRuleEnabled(RULE_EMAIL)) {
            out = replaceWith(out, P_EMAIL, "邮箱", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:邮箱]";
                if (MODE_FULL.equals(mode)) return "******";
                int at = raw.indexOf('@');
                if (at <= 1) return "***" + raw.substring(Math.max(0, at));
                return raw.charAt(0) + "***" + raw.substring(at);
            });
        }

        // 8. IPv4 地址
        if (isRuleEnabled(RULE_IP)) {
            out = replaceWith(out, P_IP, "IP地址", hits, cats, catHits, raw -> {
                if (MODE_TAG.equals(mode)) return "[已脱敏:IP]";
                if (MODE_FULL.equals(mode)) return "***.***.***.***";
                int firstDot = raw.indexOf('.');
                int lastDot = raw.lastIndexOf('.');
                if (firstDot > 0 && lastDot > firstDot) {
                    return raw.substring(0, firstDot) + ".*.*" + raw.substring(lastDot);
                }
                return "***.***.***.***";
            });
        }

        if (scopeForStats != null && hits[0] > 0) {
            recordStats(scopeForStats, hits[0], catHits);
        }
        return new PreviewResult(out, hits[0], new ArrayList<>(cats));
    }

    private interface Formatter {
        String format(String raw);
    }

    private String replaceWith(String input, Pattern pattern, String category,
                               int[] hits, Set<String> cats, Map<String, Integer> catHits, Formatter formatter) {
        Matcher m = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (m.find()) {
            found = true;
            hits[0]++;
            cats.add(category);
            catHits.put(category, catHits.getOrDefault(category, 0) + 1);
            String rep = formatter.format(m.group());
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        if (!found) return input;
        m.appendTail(sb);
        return sb.toString();
    }
}
