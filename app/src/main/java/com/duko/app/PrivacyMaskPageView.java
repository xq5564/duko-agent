package com.duko.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 设置 -> 隐私脱敏专属子界面：
 * 集中管理端侧脱敏总开关、生效范围（模型请求/截屏与控件树/开发者日志）、脱敏方式、
 * 内置敏感规则、自定义敏感词库以及实时脱敏测试台。
 */
public class PrivacyMaskPageView extends LinearLayout {
    private final Activity activity;
    private final PrivacyMasker masker;
    private final Runnable onBack;
    private final LinearLayout contentRoot;
    private String lastTestInput = "";

    public PrivacyMaskPageView(Activity activity, Runnable onBack) {
        super(activity);
        this.activity = activity;
        this.masker = PrivacyMasker.get(activity);
        this.onBack = onBack;

        setOrientation(VERTICAL);
        setBackgroundColor(UiKit.BG);

        ScrollView sv = new ScrollView(activity);
        sv.setFillViewport(true);
        contentRoot = new LinearLayout(activity);
        contentRoot.setOrientation(VERTICAL);
        contentRoot.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 18), UiKit.dp(activity, 28));
        sv.addView(contentRoot);
        addView(sv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        render();
    }

    public void render() {
        contentRoot.removeAllViews();
        addHeader();
        addMasterCard();
        addStatsCard();
        addScopeCard();
        addModeCard();
        addBuiltinRulesCard();
        addCustomKeywordsCard();
        addTestSandboxCard();
    }

    private void addHeader() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, 0, UiKit.dp(activity, 16));

        TextView back = new TextView(activity);
        back.setText("← 返回");
        back.setTextSize(14);
        back.setTextColor(UiKit.ACCENT);
        back.setPadding(0, UiKit.dp(activity, 4), UiKit.dp(activity, 14), UiKit.dp(activity, 4));
        back.setOnClickListener(v -> {
            if (onBack != null) onBack.run();
        });
        row.addView(back);

        TextView title = new TextView(activity);
        title.setText("隐私脱敏");
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        row.addView(title);

        contentRoot.addView(row);
    }

    private void addMasterCard() {
        boolean on = masker.isEnabled();
        LinearLayout card = makeCard();

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(VERTICAL);
        TextView t1 = new TextView(activity);
        t1.setText("端侧隐私自动脱敏");
        t1.setTextSize(16);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(UiKit.TEXT);
        left.addView(t1);

        TextView t2 = new TextView(activity);
        t2.setText("敏感信息仅在手机本地拦截替换，不会以明文发送给远端模型或写入日志");
        t2.setTextSize(12);
        t2.setTextColor(UiKit.TEXT_SUB);
        t2.setPadding(0, UiKit.dp(activity, 4), UiKit.dp(activity, 10), 0);
        left.addView(t2);
        topRow.addView(left, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView chip = makeSwitchChip(on, () -> {
            masker.setEnabled(!on);
            Toast.makeText(activity, !on ? "已开启隐私脱敏保护" : "已关闭隐私脱敏保护", Toast.LENGTH_SHORT).show();
            render();
        });
        topRow.addView(chip);
        card.addView(topRow);
        contentRoot.addView(card);
    }

    private void addStatsCard() {
        contentRoot.addView(sectionTitle("脱敏统计"));
        LinearLayout card = makeCard();

        long total = masker.getTotalMaskedCount();
        long today = masker.getTodayMaskedCount();
        long llmCount = masker.getScopeMaskedCount(PrivacyMasker.SCOPE_LLM);
        long screenCount = masker.getScopeMaskedCount(PrivacyMasker.SCOPE_SCREEN);
        long logCount = masker.getScopeMaskedCount(PrivacyMasker.SCOPE_LOG);
        long lastTs = masker.getLastMaskedTimeMs();

        // 顶部 3 列核心指标：累计脱敏 / 今日脱敏 / 已启规则
        LinearLayout kpiRow = new LinearLayout(activity);
        kpiRow.setOrientation(HORIZONTAL);
        kpiRow.addView(makeKpiTile(String.valueOf(total), "累计脱敏", UiKit.ACCENT), makeKpiLp(true));
        kpiRow.addView(makeKpiTile(String.valueOf(today), "今日脱敏", UiKit.GOOD), makeKpiLp(true));
        kpiRow.addView(makeKpiTile(
            String.valueOf(masker.getEnabledRuleCount() + masker.getCustomKeywords().size()),
            "生效规则",
            UiKit.TEXT
        ), makeKpiLp(false));
        card.addView(kpiRow);

        // 按渠道分布
        LinearLayout scopeRow = new LinearLayout(activity);
        scopeRow.setOrientation(HORIZONTAL);
        scopeRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        scopeRow.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 9), UiKit.dp(activity, 10), UiKit.dp(activity, 9));
        LayoutParams srLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        srLp.topMargin = UiKit.dp(activity, 10);

        scopeRow.addView(makeScopeMetric("模型请求", llmCount), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        scopeRow.addView(makeScopeMetric("截屏/控件树", screenCount), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        scopeRow.addView(makeScopeMetric("日志脱敏", logCount), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        card.addView(scopeRow, srLp);

        // 按敏感类型分布
        Map<String, Long> cats = masker.getCategoryCounts();
        if (!cats.isEmpty()) {
            HorizontalScrollView hsv = new HorizontalScrollView(activity);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout chipRow = new LinearLayout(activity);
            chipRow.setOrientation(HORIZONTAL);
            for (Map.Entry<String, Long> e : cats.entrySet()) {
                TextView c = UiKit.chip(activity, e.getKey() + " · " + e.getValue() + "次", UiKit.ACCENT_SOFT, UiKit.ACCENT);
                c.setTextSize(11.5f);
                LayoutParams cLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                cLp.rightMargin = UiKit.dp(activity, 6);
                chipRow.addView(c, cLp);
            }
            hsv.addView(chipRow);
            LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            hLp.topMargin = UiKit.dp(activity, 10);
            card.addView(hsv, hLp);
        }

        // 底部状态栏：最近拦截时间 + 刷新/清零
        LinearLayout footRow = new LinearLayout(activity);
        footRow.setOrientation(HORIZONTAL);
        footRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams fLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        fLp.topMargin = UiKit.dp(activity, 10);

        TextView timeTv = new TextView(activity);
        if (lastTs > 0) {
            String fmt = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(lastTs));
            timeTv.setText("最近拦截：" + fmt);
        } else {
            timeTv.setText("尚未触发敏感信息拦截");
        }
        timeTv.setTextSize(11.5f);
        timeTv.setTextColor(UiKit.TEXT_MUTED);
        footRow.addView(timeTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView refreshTv = new TextView(activity);
        refreshTv.setText("刷新");
        refreshTv.setTextSize(12);
        refreshTv.setTextColor(UiKit.TEXT_SUB);
        refreshTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 2), UiKit.dp(activity, 8), UiKit.dp(activity, 2));
        refreshTv.setOnClickListener(v -> render());
        footRow.addView(refreshTv);

        if (total > 0) {
            TextView resetTv = new TextView(activity);
            resetTv.setText("清零统计");
            resetTv.setTextSize(12);
            resetTv.setTextColor(UiKit.ACCENT);
            resetTv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 2), UiKit.dp(activity, 2), UiKit.dp(activity, 2));
            resetTv.setOnClickListener(v -> {
                masker.resetStats();
                Toast.makeText(activity, "脱敏统计已清零", Toast.LENGTH_SHORT).show();
                render();
            });
            footRow.addView(resetTv);
        }

        card.addView(footRow, fLp);
        contentRoot.addView(card);
    }

    private LinearLayout makeKpiTile(String num, String label, int numColor) {
        LinearLayout tile = new LinearLayout(activity);
        tile.setOrientation(VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        tile.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 12));

        TextView n = new TextView(activity);
        n.setText(num);
        n.setTextSize(20);
        n.setTypeface(Typeface.DEFAULT_BOLD);
        n.setTextColor(numColor);
        tile.addView(n);

        TextView l = new TextView(activity);
        l.setText(label);
        l.setTextSize(11.5f);
        l.setTextColor(UiKit.TEXT_SUB);
        l.setPadding(0, UiKit.dp(activity, 3), 0, 0);
        tile.addView(l);
        return tile;
    }

    private LayoutParams makeKpiLp(boolean rightGap) {
        LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        if (rightGap) lp.rightMargin = UiKit.dp(activity, 8);
        return lp;
    }

    private LinearLayout makeScopeMetric(String title, long count) {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(VERTICAL);
        col.setGravity(Gravity.CENTER);

        TextView v = new TextView(activity);
        v.setText(count + " 次");
        v.setTextSize(13.5f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(UiKit.TEXT);
        col.addView(v);

        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextSize(11f);
        t.setTextColor(UiKit.TEXT_MUTED);
        t.setPadding(0, UiKit.dp(activity, 2), 0, 0);
        col.addView(t);
        return col;
    }

    private void addScopeCard() {
        contentRoot.addView(sectionTitle("生效范围"));
        LinearLayout card = makeCard();
        boolean master = masker.isEnabled();

        card.addView(makeToggleRow(
            "发往大模型前自动脱敏",
            "对话文本与沙箱/手机工具返回结果送入模型前实时替换（本地聊天记录仍保留原样）",
            masker.isScopeEnabled(PrivacyMasker.SCOPE_LLM),
            master,
            () -> {
                masker.setScopeEnabled(PrivacyMasker.SCOPE_LLM, !masker.isScopeEnabled(PrivacyMasker.SCOPE_LLM));
                render();
            }
        ));
        card.addView(makeDivider());

        card.addView(makeToggleRow(
            "截屏打码与控件树脱敏",
            "手机操控截屏自动涂黑敏感区域（含密码框），并对无障碍 UI 节点文本脱敏",
            masker.isScopeEnabled(PrivacyMasker.SCOPE_SCREEN),
            master,
            () -> {
                masker.setScopeEnabled(PrivacyMasker.SCOPE_SCREEN, !masker.isScopeEnabled(PrivacyMasker.SCOPE_SCREEN));
                render();
            }
        ));
        card.addView(makeDivider());

        card.addView(makeToggleRow(
            "开发者日志脱敏",
            "导出或查看调试日志时自动隐藏手机号、密钥与自定义敏感词",
            masker.isScopeEnabled(PrivacyMasker.SCOPE_LOG),
            master,
            () -> {
                masker.setScopeEnabled(PrivacyMasker.SCOPE_LOG, !masker.isScopeEnabled(PrivacyMasker.SCOPE_LOG));
                render();
            }
        ));

        contentRoot.addView(card);
    }

    private void addModeCard() {
        contentRoot.addView(sectionTitle("脱敏方式"));
        LinearLayout card = makeCard();
        String curMode = masker.getMode();

        LinearLayout seg = new LinearLayout(activity);
        seg.setOrientation(HORIZONTAL);
        seg.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        seg.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));

        seg.addView(makeModeTab("首尾保留", PrivacyMasker.MODE_PARTIAL, curMode), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        seg.addView(makeModeTab("语义占位", PrivacyMasker.MODE_TAG, curMode), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        seg.addView(makeModeTab("全星号", PrivacyMasker.MODE_FULL, curMode), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        card.addView(seg);

        TextView hint = new TextView(activity);
        String sample;
        if (PrivacyMasker.MODE_TAG.equals(curMode)) {
            sample = "示例：13812345678 → [已脱敏:手机号]，便于模型理解字段类型";
        } else if (PrivacyMasker.MODE_FULL.equals(curMode)) {
            sample = "示例：13812345678 → ***********，最高隐私强度";
        } else {
            sample = "示例：13812345678 → 138****5678，兼顾可读性与隐私保护";
        }
        hint.setText(sample);
        hint.setTextSize(12);
        hint.setTextColor(UiKit.TEXT_SUB);
        hint.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 10), 0, 0);
        card.addView(hint);

        contentRoot.addView(card);
    }

    private TextView makeModeTab(String label, String modeVal, String curMode) {
        boolean active = modeVal.equals(curMode);
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(13);
        tv.setPadding(0, UiKit.dp(activity, 9), 0, UiKit.dp(activity, 9));
        tv.setBackground(active ? UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 9, 0) : null);
        tv.setTextColor(active ? UiKit.ACCENT : UiKit.TEXT_SUB);
        tv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setOnClickListener(v -> {
            masker.setMode(modeVal);
            render();
        });
        return tv;
    }

    private void addBuiltinRulesCard() {
        contentRoot.addView(sectionTitle("内置脱敏规则"));
        LinearLayout card = makeCard();
        boolean master = masker.isEnabled();

        for (int i = 0; i < PrivacyMasker.BUILTIN_RULES.length; i++) {
            PrivacyMasker.RuleSpec r = PrivacyMasker.BUILTIN_RULES[i];
            if (i > 0) card.addView(makeDivider());
            card.addView(makeToggleRow(
                r.title,
                r.desc,
                masker.isRuleEnabled(r.key),
                master,
                () -> {
                    masker.setRuleEnabled(r.key, !masker.isRuleEnabled(r.key));
                    render();
                }
            ));
        }

        contentRoot.addView(card);
    }

    private void addCustomKeywordsCard() {
        contentRoot.addView(sectionTitle("自定义敏感词"));
        LinearLayout card = makeCard();

        TextView desc = new TextView(activity);
        desc.setText("添加你的真实姓名、学号、公司名或住址，命中后将自动脱敏并纳入截屏打码范围");
        desc.setTextSize(12);
        desc.setTextColor(UiKit.TEXT_SUB);
        desc.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        card.addView(desc);

        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setOrientation(HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);

        EditText kwEt = UiKit.input(activity, "输入敏感词（如：张三、某公司）");
        kwEt.setSingleLine(true);
        LayoutParams eLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        eLp.rightMargin = UiKit.dp(activity, 8);
        inputRow.addView(kwEt, eLp);

        Button addBtn = UiKit.primaryButton(activity, "添加");
        addBtn.setOnClickListener(v -> {
            String w = kwEt.getText().toString().trim();
            if (w.isEmpty()) {
                Toast.makeText(activity, "请输入要脱敏的敏感词", Toast.LENGTH_SHORT).show();
                return;
            }
            if (masker.addCustomKeyword(w)) {
                Toast.makeText(activity, "已添加敏感词：" + w, Toast.LENGTH_SHORT).show();
                render();
            } else {
                Toast.makeText(activity, "该敏感词已存在", Toast.LENGTH_SHORT).show();
            }
        });
        inputRow.addView(addBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 42)));
        card.addView(inputRow);

        List<String> keywords = masker.getCustomKeywords();
        if (keywords.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("暂未添加自定义敏感词");
            empty.setTextSize(12);
            empty.setTextColor(UiKit.TEXT_MUTED);
            empty.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 12), 0, 0);
            card.addView(empty);
        } else {
            LinearLayout listWrap = new LinearLayout(activity);
            listWrap.setOrientation(VERTICAL);
            LayoutParams lLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lLp.topMargin = UiKit.dp(activity, 10);

            for (String kw : keywords) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, UiKit.BORDER));
                row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
                LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = UiKit.dp(activity, 6);

                TextView kwTv = new TextView(activity);
                kwTv.setText(kw);
                kwTv.setTextSize(13.5f);
                kwTv.setTextColor(UiKit.TEXT);
                row.addView(kwTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

                TextView delBtn = new TextView(activity);
                delBtn.setText("移除");
                delBtn.setTextSize(12);
                delBtn.setTextColor(UiKit.ACCENT);
                delBtn.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));
                delBtn.setOnClickListener(v -> {
                    masker.removeCustomKeyword(kw);
                    render();
                });
                row.addView(delBtn);
                listWrap.addView(row, rLp);
            }
            card.addView(listWrap, lLp);
        }

        contentRoot.addView(card);
    }

    private void addTestSandboxCard() {
        contentRoot.addView(sectionTitle("实时脱敏测试台"));
        LinearLayout card = makeCard();

        TextView desc = new TextView(activity);
        desc.setText("在此输入任意文本，实时预览当前规则下的脱敏效果（不会发送网络请求）");
        desc.setTextSize(12);
        desc.setTextColor(UiKit.TEXT_SUB);
        desc.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        card.addView(desc);

        EditText testEt = UiKit.input(activity, "输入包含手机号、身份证、邮箱、API Key 或自定义敏感词的文本...");
        testEt.setMinLines(3);
        testEt.setGravity(Gravity.TOP | Gravity.START);
        if (!lastTestInput.isEmpty()) {
            testEt.setText(lastTestInput);
        }
        card.addView(testEt, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(HORIZONTAL);
        LayoutParams bLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(activity, 10);

        Button fillBtn = UiKit.secondaryButton(activity, "填入示例");
        Button runBtn = UiKit.primaryButton(activity, "测试脱敏效果");

        LayoutParams leftLp = new LayoutParams(0, UiKit.dp(activity, 40), 1f);
        leftLp.rightMargin = UiKit.dp(activity, 8);
        btnRow.addView(fillBtn, leftLp);
        btnRow.addView(runBtn, new LayoutParams(0, UiKit.dp(activity, 40), 1.4f));
        card.addView(btnRow, bLp);

        TextView resultMeta = new TextView(activity);
        resultMeta.setTextSize(12);
        resultMeta.setTextColor(UiKit.GOOD);
        resultMeta.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 10), 0, UiKit.dp(activity, 4));
        resultMeta.setVisibility(View.GONE);
        card.addView(resultMeta);

        TextView resultBox = new TextView(activity);
        resultBox.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 12, 0));
        resultBox.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        resultBox.setTextSize(12.5f);
        resultBox.setTypeface(Typeface.MONOSPACE);
        resultBox.setTextColor(UiKit.TERM_TEXT);
        resultBox.setText("点击「测试脱敏效果」查看脱敏结果");
        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(activity, 6);
        card.addView(resultBox, rLp);

        Runnable doTest = () -> {
            String raw = testEt.getText().toString();
            lastTestInput = raw;
            if (raw.trim().isEmpty()) {
                resultMeta.setVisibility(View.GONE);
                resultBox.setText("请先输入或填入测试文本");
                return;
            }
            if (!masker.isEnabled()) {
                resultMeta.setVisibility(View.VISIBLE);
                resultMeta.setTextColor(UiKit.ACCENT);
                resultMeta.setText("当前总开关已关闭，文本将原样透传");
                resultBox.setText(raw);
                return;
            }
            PrivacyMasker.PreviewResult pr = masker.preview(raw);
            resultMeta.setVisibility(View.VISIBLE);
            if (pr.hitCount > 0) {
                resultMeta.setTextColor(UiKit.GOOD);
                resultMeta.setText("● 已拦截 " + pr.hitCount + " 处敏感信息（" + String.join("、", pr.hitCategories) + "）");
            } else {
                resultMeta.setTextColor(UiKit.TEXT_SUB);
                resultMeta.setText("未命中已启用的敏感规则");
            }
            resultBox.setText(pr.maskedText);
        };

        fillBtn.setOnClickListener(v -> {
            String sample = "联系人手机号 13812345678，邮箱 demo.user@example.com，\n"
                + "身份证 310101199805121234，验证码：482910，\n"
                + "API Key: sk-proj-9a8b7c6d5e4f3g2h1i0j";
            List<String> kws = masker.getCustomKeywords();
            if (!kws.isEmpty()) {
                sample += "，自定义词：" + kws.get(0);
            }
            testEt.setText(sample);
            doTest.run();
        });
        runBtn.setOnClickListener(v -> doTest.run());

        if (!lastTestInput.isEmpty()) {
            doTest.run();
        }

        contentRoot.addView(card);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 12);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout makeToggleRow(String title, String desc, boolean on, boolean activeParent, Runnable onToggle) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, UiKit.dp(activity, 6), 0, UiKit.dp(activity, 6));
        row.setAlpha(activeParent ? 1f : 0.55f);

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(VERTICAL);
        TextView t1 = new TextView(activity);
        t1.setText(title);
        t1.setTextSize(14.5f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(UiKit.TEXT);
        left.addView(t1);

        TextView t2 = new TextView(activity);
        t2.setText(desc);
        t2.setTextSize(12);
        t2.setTextColor(UiKit.TEXT_SUB);
        t2.setPadding(0, UiKit.dp(activity, 2), UiKit.dp(activity, 10), 0);
        left.addView(t2);
        row.addView(left, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        row.addView(makeSwitchChip(on, onToggle));
        return row;
    }

    private TextView makeSwitchChip(boolean enabled, Runnable onClick) {
        TextView chip = UiKit.chip(
            activity,
            enabled ? "● 已开启" : "○ 已关闭",
            enabled ? UiKit.GOOD_SOFT : UiKit.SURFACE_SOFT,
            enabled ? UiKit.GOOD : UiKit.TEXT_MUTED
        );
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 7), UiKit.dp(activity, 12), UiKit.dp(activity, 7));
        chip.setOnClickListener(v -> onClick.run());
        return chip;
    }

    private View makeDivider() {
        View v = new View(activity);
        v.setBackgroundColor(UiKit.BORDER);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 1));
        lp.topMargin = UiKit.dp(activity, 6);
        lp.bottomMargin = UiKit.dp(activity, 6);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView sectionTitle(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(UiKit.TEXT_MUTED);
        tv.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 8), 0, UiKit.dp(activity, 6));
        return tv;
    }
}
