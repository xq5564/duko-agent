package com.duko.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;

public class FocusTabView extends ScrollView {
    private final Activity activity;
    private final DukoApi api;
    private final PomodoroRingView ring;
    private final ImageView mascotIv;
    private final TextView timeTv;
    private final TextView taskTitleTv;
    private final TextView subTv;
    private final TextView nudgeTv;
    private final LinearLayout durationRow;
    private final Button mainBtn;
    private final Button skipBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int durationMinutes = 25;
    private String activeSessionId = null;
    private String currentTaskId = "";
    private String currentTaskTitle = "自由专注";
    private long endTimestamp = 0;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (activeSessionId == null || endTimestamp <= 0) return;
            long remMs = Math.max(0, endTimestamp - System.currentTimeMillis());
            long totalMs = durationMinutes * 60_000L;
            int sec = (int) Math.ceil(remMs / 1000.0);
            timeTv.setText(String.format("%02d:%02d", sec / 60, sec % 60));
            ring.setProgress(Math.min(1f, (float) (totalMs - remMs) / (float) totalMs));
            if (remMs > 0) {
                handler.postDelayed(this, 300);
            } else {
                completeSession();
            }
        }
    };

    public FocusTabView(Activity activity, DukoApi api) {
        super(activity);
        this.activity = activity;
        this.api = api;
        setBackgroundColor(UiKit.BG);
        setFillViewport(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 24), UiKit.dp(activity, 20), UiKit.dp(activity, 24));

        TextView pageTitle = new TextView(activity);
        pageTitle.setText("专注");
        pageTitle.setTextSize(22);
        pageTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pageTitle.setTextColor(UiKit.TEXT);
        LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ptLp.bottomMargin = UiKit.dp(activity, 18);
        root.addView(pageTitle, ptLp);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 22, UiKit.BORDER));
        card.setPadding(UiKit.dp(activity, 24), UiKit.dp(activity, 28), UiKit.dp(activity, 24), UiKit.dp(activity, 28));
        root.addView(card, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout dialBox = new FrameLayout(activity);
        int dialSize = UiKit.dp(activity, 224);
        ring = new PomodoroRingView(activity);
        dialBox.addView(ring, new FrameLayout.LayoutParams(dialSize, dialSize));

        mascotIv = new ImageView(activity);
        mascotIv.setImageResource(R.drawable.mascot_focus_reminder);
        FrameLayout.LayoutParams mLp = new FrameLayout.LayoutParams(UiKit.dp(activity, 132), UiKit.dp(activity, 132));
        mLp.gravity = Gravity.CENTER;
        dialBox.addView(mascotIv, mLp);

        timeTv = new TextView(activity);
        timeTv.setText("25:00");
        timeTv.setTextSize(42);
        timeTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        timeTv.setTextColor(UiKit.TEXT);
        timeTv.setVisibility(View.GONE);
        FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        tLp.gravity = Gravity.CENTER;
        dialBox.addView(timeTv, tLp);
        card.addView(dialBox, new LinearLayout.LayoutParams(dialSize, dialSize));

        taskTitleTv = new TextView(activity);
        taskTitleTv.setText(currentTaskTitle);
        taskTitleTv.setTextSize(17);
        taskTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        taskTitleTv.setTextColor(UiKit.TEXT);
        taskTitleTv.setGravity(Gravity.CENTER);
        taskTitleTv.setPadding(0, UiKit.dp(activity, 16), 0, UiKit.dp(activity, 4));
        card.addView(taskTitleTv);

        subTv = new TextView(activity);
        subTv.setText("25 分钟一轮 · 云端同步倒计时");
        subTv.setTextSize(13);
        subTv.setTextColor(UiKit.TEXT_MUTED);
        card.addView(subTv);

        nudgeTv = new TextView(activity);
        nudgeTv.setTextSize(13);
        nudgeTv.setTextColor(UiKit.ACCENT);
        nudgeTv.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 12, 0));
        nudgeTv.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 10));
        nudgeTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        nLp.topMargin = UiKit.dp(activity, 14);
        card.addView(nudgeTv, nLp);

        durationRow = new LinearLayout(activity);
        durationRow.setOrientation(LinearLayout.HORIZONTAL);
        durationRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        dLp.topMargin = UiKit.dp(activity, 18);
        card.addView(durationRow, dLp);
        renderDurations();

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bRowLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bRowLp.topMargin = UiKit.dp(activity, 18);
        card.addView(btnRow, bRowLp);

        mainBtn = UiKit.primaryButton(activity, "开始专注");
        btnRow.addView(mainBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 46), 1f));

        skipBtn = UiKit.secondaryButton(activity, "跳过");
        skipBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 46));
        sLp.leftMargin = UiKit.dp(activity, 10);
        btnRow.addView(skipBtn, sLp);

        mainBtn.setOnClickListener(v -> {
            if (activeSessionId == null) startSession(currentTaskId, currentTaskTitle);
            else completeSession();
        });
        skipBtn.setOnClickListener(v -> skipSession());

        addView(root);
    }

    private void renderDurations() {
        durationRow.removeAllViews();
        int[] opts = {25, 15, 5};
        for (int m : opts) {
            boolean sel = (m == durationMinutes);
            TextView chip = UiKit.chip(activity, m + " 分钟", sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, sel ? UiKit.ACCENT : UiKit.TEXT_SUB);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.setMargins(UiKit.dp(activity, 6), 0, UiKit.dp(activity, 6), 0);
            chip.setOnClickListener(v -> {
                durationMinutes = m;
                subTv.setText(m + " 分钟一轮 · 云端同步倒计时");
                renderDurations();
            });
            durationRow.addView(chip, lp);
        }
    }

    public void startSession(String taskId, String title) {
        currentTaskId = taskId == null ? "" : taskId;
        currentTaskTitle = (title == null || title.isEmpty()) ? "专注一轮" : title;
        taskTitleTv.setText(currentTaskTitle);
        mainBtn.setEnabled(false);
        new Thread(() -> {
            try {
                JSONObject res = api.startPomodoro(currentTaskId, durationMinutes);
                activeSessionId = res.optString("session_id");
                endTimestamp = res.optLong("end_timestamp");
                activity.runOnUiThread(() -> {
                    mainBtn.setEnabled(true);
                    mainBtn.setText("完成本轮");
                    skipBtn.setVisibility(View.VISIBLE);
                    durationRow.setVisibility(View.GONE);
                    mascotIv.setVisibility(View.GONE);
                    timeTv.setVisibility(View.VISIBLE);
                    nudgeTv.setVisibility(View.GONE);
                    subTv.setText("督可正在陪你专注");
                    handler.removeCallbacks(ticker);
                    handler.post(ticker);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    mainBtn.setEnabled(true);
                    Toast.makeText(activity, e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        }).start();
    }

    private void completeSession() {
        String id = activeSessionId;
        activeSessionId = null;
        handler.removeCallbacks(ticker);
        if (id != null) {
            new Thread(() -> { try { api.completePomodoro(id); } catch (Exception ignored) {} }).start();
        }
        ring.setProgress(1f);
        mascotIv.setImageResource(R.drawable.mascot_focus_complete);
        mascotIv.setVisibility(View.VISIBLE);
        timeTv.setVisibility(View.GONE);
        durationRow.setVisibility(View.VISIBLE);
        skipBtn.setVisibility(View.GONE);
        mainBtn.setText("再来一轮");
        subTv.setText("这一轮完成了，休息 5 分钟再继续");
    }

    private void skipSession() {
        String id = activeSessionId;
        activeSessionId = null;
        handler.removeCallbacks(ticker);
        ring.setProgress(0f);
        mascotIv.setImageResource(R.drawable.mascot_focus_overdue);
        mascotIv.setVisibility(View.VISIBLE);
        timeTv.setVisibility(View.GONE);
        durationRow.setVisibility(View.VISIBLE);
        skipBtn.setVisibility(View.GONE);
        mainBtn.setText("重新开始");
        subTv.setText("已跳过本轮");
        if (id != null) {
            new Thread(() -> {
                try {
                    JSONObject res = api.skipPomodoro(id);
                    JSONObject nudge = res.optJSONObject("nudge");
                    if (nudge != null) {
                        String msg = nudge.optString("message");
                        activity.runOnUiThread(() -> {
                            nudgeTv.setText("督可提醒：" + msg);
                            nudgeTv.setVisibility(View.VISIBLE);
                        });
                    }
                } catch (Exception ignored) {}
            }).start();
        }
    }
}
