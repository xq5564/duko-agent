package com.duko.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 记忆中心（替代原 Todo Tab 位）：
 * 分两栏存储 Agent 的「简略记忆 (short_term)」与「永久记忆 (permanent)」，
 * 永久记忆与近期简略记忆会自动注入 Pi Agent 对话上下文。
 */
public class MemoryTabView extends LinearLayout {
    private final Activity activity;
    private final LocalStore store;
    private final TextView tabShort;
    private final TextView tabPerm;
    private final EditText inputEt;
    private final LinearLayout listBox;
    private String activeType = "short_term";
    private JSONArray allMemories = new JSONArray();

    public MemoryTabView(Activity activity, LocalStore store) {
        super(activity);
        this.activity = activity;
        this.store = store;

        setOrientation(VERTICAL);
        setBackgroundColor(UiKit.BG);
        setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 12));

        TextView sub = new TextView(activity);
        sub.setText("督可会在每次对话时自动读取你的简略记忆与永久记忆");
        sub.setTextSize(12);
        sub.setTextColor(UiKit.TEXT_SUB);
        sub.setPadding(0, 0, 0, UiKit.dp(activity, 12));
        addView(sub);

        // 分段切换：简略记忆 / 永久记忆
        LinearLayout seg = new LinearLayout(activity);
        seg.setOrientation(HORIZONTAL);
        seg.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
        seg.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));

        tabShort = new TextView(activity);
        tabShort.setText("简略记忆");
        tabShort.setGravity(Gravity.CENTER);
        tabShort.setTextSize(14);
        tabShort.setPadding(0, UiKit.dp(activity, 9), 0, UiKit.dp(activity, 9));
        tabShort.setOnClickListener(v -> { activeType = "short_term"; updateTabs(); renderList(); });
        seg.addView(tabShort, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        tabPerm = new TextView(activity);
        tabPerm.setText("永久记忆");
        tabPerm.setGravity(Gravity.CENTER);
        tabPerm.setTextSize(14);
        tabPerm.setPadding(0, UiKit.dp(activity, 9), 0, UiKit.dp(activity, 9));
        tabPerm.setOnClickListener(v -> { activeType = "permanent"; updateTabs(); renderList(); });
        seg.addView(tabPerm, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addView(seg, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 新增记忆输入行
        LinearLayout addRow = new LinearLayout(activity);
        addRow.setOrientation(HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams aLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        aLp.topMargin = UiKit.dp(activity, 12);
        aLp.bottomMargin = UiKit.dp(activity, 12);

        inputEt = UiKit.input(activity, "写一条让督可记住的事（目标、习惯、偏好）...");
        LayoutParams iLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        iLp.rightMargin = UiKit.dp(activity, 8);
        addRow.addView(inputEt, iLp);

        Button addBtn = UiKit.primaryButton(activity, "记住");
        addBtn.setOnClickListener(v -> {
            String txt = inputEt.getText().toString().trim();
            if (txt.isEmpty()) return;
            inputEt.setText("");
            store.addMemory(activeType, txt);
            refresh();
        });
        addRow.addView(addBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 44)));
        addView(addRow, aLp);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        listBox = new LinearLayout(activity);
        listBox.setOrientation(VERTICAL);
        scroll.addView(listBox);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        updateTabs();
        refresh();
    }

    private void updateTabs() {
        boolean isShort = "short_term".equals(activeType);
        tabShort.setBackground(isShort ? UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0) : null);
        tabShort.setTextColor(isShort ? UiKit.ACCENT : UiKit.TEXT_SUB);
        tabShort.setTypeface(isShort ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);

        tabPerm.setBackground(!isShort ? UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0) : null);
        tabPerm.setTextColor(!isShort ? UiKit.ACCENT : UiKit.TEXT_SUB);
        tabPerm.setTypeface(!isShort ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    public void refresh() {
        allMemories = store.listMemories();
        renderList();
    }

    private void renderList() {
        listBox.removeAllViews();
        int shown = 0;
        for (int i = 0; i < allMemories.length(); i++) {
            JSONObject m = allMemories.optJSONObject(i);
            if (m == null) continue;
            String type = m.optString("memory_type", "short_term");
            boolean isPerm = "permanent".equals(type) || "habit".equals(type) || "preference".equals(type);
            if ("permanent".equals(activeType) != isPerm) continue;

            shown++;
            String id = m.optString("id");
            String content = m.optString("content");

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(VERTICAL);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
            LayoutParams cLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiKit.dp(activity, 10);

            TextView tv = new TextView(activity);
            tv.setText(content);
            tv.setTextSize(14);
            tv.setTextColor(UiKit.TEXT);
            tv.setLineSpacing(UiKit.dp(activity, 2), 1.0f);
            card.addView(tv);

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            LayoutParams actLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            actLp.topMargin = UiKit.dp(activity, 10);

            actions.addView(UiKit.chip(activity, isPerm ? "永久记忆" : "简略记忆", isPerm ? UiKit.GOOD_SOFT : UiKit.ACCENT_SOFT, isPerm ? UiKit.GOOD : UiKit.ACCENT));
            actions.addView(new LinearLayout(activity), new LayoutParams(0, 1, 1f));

            Button moveBtn = UiKit.secondaryButton(activity, isPerm ? "转为简略" : "升级永久");
            moveBtn.setOnClickListener(v -> {
                store.updateMemoryType(id, isPerm ? "short_term" : "permanent");
                refresh();
            });
            LayoutParams mLp = new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 32));
            mLp.rightMargin = UiKit.dp(activity, 6);
            actions.addView(moveBtn, mLp);

            Button delBtn = UiKit.secondaryButton(activity, "删除");
            delBtn.setTextColor(UiKit.ACCENT);
            delBtn.setOnClickListener(v -> {
                store.deleteMemory(id);
                refresh();
            });
            actions.addView(delBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 32)));

            card.addView(actions, actLp);
            listBox.addView(card, cLp);
        }

        if (shown == 0) {
            TextView empty = new TextView(activity);
            empty.setText("permanent".equals(activeType)
                ? "暂无永久记忆。可以把你的长期备考目标、作息习惯存放在这里。"
                : "暂无简略记忆。记录近期阶段进展，督可会在对话中主动衔接。");
            empty.setTextSize(13);
            empty.setTextColor(UiKit.TEXT_MUTED);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18));
            listBox.addView(empty);
        }
    }
}
