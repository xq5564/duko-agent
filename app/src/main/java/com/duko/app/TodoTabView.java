package com.duko.app;

import android.app.Activity;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

public class TodoTabView extends LinearLayout {
    public interface OnFocusTask {
        void onFocus(String taskId, String title);
    }

    private final Activity activity;
    private final DukoApi api;
    private final OnFocusTask onFocusTask;
    private final LinearLayout listBox;
    private final EditText inputEt;
    private final TextView countTv;

    public TodoTabView(Activity activity, DukoApi api, OnFocusTask onFocusTask) {
        super(activity);
        this.activity = activity;
        this.api = api;
        this.onFocusTask = onFocusTask;

        setOrientation(VERTICAL);
        setBackgroundColor(UiKit.BG);
        setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 20), UiKit.dp(activity, 18), UiKit.dp(activity, 12));

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("Todo");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.TEXT);
        topRow.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        countTv = new TextView(activity);
        countTv.setTextSize(12);
        countTv.setTextColor(UiKit.TEXT_MUTED);
        topRow.addView(countTv);
        addView(topRow);

        LinearLayout addRow = new LinearLayout(activity);
        addRow.setOrientation(HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams addLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        addLp.topMargin = UiKit.dp(activity, 14);
        addLp.bottomMargin = UiKit.dp(activity, 14);

        inputEt = UiKit.input(activity, "写下一件事，督可帮你拆成 25 分钟一步");
        LayoutParams inLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        inLp.rightMargin = UiKit.dp(activity, 8);
        addRow.addView(inputEt, inLp);

        Button addBtn = UiKit.primaryButton(activity, "添加");
        addBtn.setOnClickListener(v -> {
            String t = inputEt.getText().toString().trim();
            if (t.isEmpty()) return;
            inputEt.setText("");
            new Thread(() -> {
                try {
                    api.createTask(t);
                    refresh();
                } catch (Exception e) {
                    activity.runOnUiThread(() -> Toast.makeText(activity, e.getMessage(), Toast.LENGTH_SHORT).show());
                }
            }).start();
        });
        addRow.addView(addBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 44)));
        addView(addRow, addLp);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        listBox = new LinearLayout(activity);
        listBox.setOrientation(VERTICAL);
        scroll.addView(listBox);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        refresh();
    }

    public void refresh() {
        new Thread(() -> {
            try {
                JSONArray tasks = api.listTasks();
                activity.runOnUiThread(() -> renderTasks(tasks));
            } catch (Exception ignored) {
                activity.runOnUiThread(() -> renderTasks(null));
            }
        }).start();
    }

    private void renderTasks(JSONArray tasks) {
        listBox.removeAllViews();
        if (tasks == null || tasks.length() == 0) {
            countTv.setText("0 项");
            LinearLayout empty = new LinearLayout(activity);
            empty.setOrientation(VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 24), UiKit.dp(activity, 32), UiKit.dp(activity, 24), UiKit.dp(activity, 32));

            ImageView iv = new ImageView(activity);
            iv.setImageResource(R.drawable.empty_tasks);
            empty.addView(iv, new LayoutParams(UiKit.dp(activity, 132), UiKit.dp(activity, 132)));

            TextView tv = new TextView(activity);
            tv.setText("今天还是空的，先写下第一件事");
            tv.setTextColor(UiKit.TEXT_SUB);
            tv.setTextSize(14);
            tv.setPadding(0, UiKit.dp(activity, 10), 0, 0);
            empty.addView(tv);
            listBox.addView(empty);
            return;
        }

        int doneCount = 0;
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null) continue;
            if ("DONE".equals(t.optString("agent_status"))) doneCount++;
        }
        countTv.setText(doneCount + " / " + tasks.length() + " 完成");

        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null) continue;
            String id = t.optString("id");
            String title = t.optString("title");
            String status = t.optString("agent_status", "DRAFT");
            boolean isDone = "DONE".equals(status);
            boolean isSub = !t.isNull("parent_task_id") && !t.optString("parent_task_id").isEmpty();

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(VERTICAL);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
            card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
            LayoutParams cLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiKit.dp(activity, 10);
            if (isSub) cLp.leftMargin = UiKit.dp(activity, 18);

            TextView tv = new TextView(activity);
            tv.setText(title);
            tv.setTextSize(15);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(isDone ? UiKit.TEXT_MUTED : UiKit.TEXT);
            if (isDone) tv.setPaintFlags(tv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            card.addView(tv);

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            LayoutParams aLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            aLp.topMargin = UiKit.dp(activity, 10);

            TextView badge = UiKit.chip(activity, statusLabel(status), isDone ? UiKit.GOOD_SOFT : UiKit.SURFACE_SOFT, isDone ? UiKit.GOOD : UiKit.TEXT_SUB);
            actions.addView(badge);

            LinearLayout spacer = new LinearLayout(activity);
            actions.addView(spacer, new LayoutParams(0, 1, 1f));

            if (!isDone && !isSub) {
                Button splitBtn = UiKit.secondaryButton(activity, "拆解");
                splitBtn.setOnClickListener(v -> new Thread(() -> {
                    try {
                        api.decomposeTask(id, title);
                        refresh();
                    } catch (Exception e) {
                        activity.runOnUiThread(() -> Toast.makeText(activity, e.getMessage(), Toast.LENGTH_SHORT).show());
                    }
                }).start());
                LayoutParams sLp = new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 34));
                sLp.rightMargin = UiKit.dp(activity, 6);
                actions.addView(splitBtn, sLp);
            }

            if (!isDone) {
                Button focusBtn = UiKit.primaryButton(activity, "专注");
                focusBtn.setOnClickListener(v -> onFocusTask.onFocus(id, title));
                LayoutParams fLp = new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 34));
                fLp.rightMargin = UiKit.dp(activity, 6);
                actions.addView(focusBtn, fLp);
            }

            Button delBtn = UiKit.secondaryButton(activity, "删除");
            delBtn.setOnClickListener(v -> new Thread(() -> {
                try {
                    api.deleteTask(id);
                    refresh();
                } catch (Exception ignored) {}
            }).start());
            actions.addView(delBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 34)));

            card.addView(actions, aLp);
            listBox.addView(card, cLp);
        }
    }

    private String statusLabel(String s) {
        switch (s) {
            case "AI_PREPPING": return "督可准备中";
            case "READY_TO_FOCUS": return "可以开始";
            case "IN_POMODORO": return "专注中";
            case "DONE": return "已完成";
            case "OVERDUE_RESCHEDULED": return "已重排";
            default: return "待开始";
        }
    }
}
