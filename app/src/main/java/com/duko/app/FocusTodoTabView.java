package com.duko.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.duko.app.mistake.MistakeBookView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 专注与 Todo 一体化页面（v2.5 深度重设计）：
 * - 紧凑高效番茄钟卡片：支持 5/15/25/45/60 分钟切换、暂停/继续、提前完成、重置、自动识别任务时长
 * - 自然顺序 Todo 清单：支持一键勾选完成、待办/已完成/全部筛选、清已完成、点击标题编辑、绝不裁切的紧凑操作栏
 */
public class FocusTodoTabView extends ScrollView {
    private static final Pattern MIN_PATTERN = Pattern.compile("(\\d{1,3})\\s*(分钟|分|min|m\\b)", Pattern.CASE_INSENSITIVE);
    private static final String MISTAKE_TODO_PREFIX = "📚 今日到期错题";

    private final Activity activity;
    private final LocalStore store;
    private final TextView pageTitleTv;
    private final TextView subTabFocusBtn;
    private final TextView subTabMistakeBtn;
    private final LinearLayout focusTodoContainer;
    private final LinearLayout mistakeContainer;
    private final MistakeBookView mistakeBookView;
    private final PomodoroRingView ring;
    private final ImageView mascotIv;
    private final TextView timeTv;
    private final TextView taskTitleTv;
    private final TextView statusBadgeTv;
    private final LinearLayout durationRow;
    private final LinearLayout timerBtnRow;
    private final EditText todoInputEt;
    private final TextView todoStatsTv;
    private final TextView clearDoneBtn;
    private final LinearLayout filterRow;
    private final LinearLayout todoListBox;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private String activeSubTab = "focus"; // focus | mistake
    private int latestMistakeDueCount = 0;
    private int durationMinutes = 25;
    private String activeSessionId = null;
    private String currentTaskId = "";
    private String currentTaskTitle = "自由专注";
    private long endTimestamp = 0;
    private long pausedRemainingMs = 0;
    private boolean isPaused = false;
    private String activeFilter = "pending"; // pending | done | all

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (activeSessionId == null || isPaused || endTimestamp <= 0) return;
            long remMs = Math.max(0, endTimestamp - System.currentTimeMillis());
            long totalMs = Math.max(1000L, durationMinutes * 60_000L);
            updateTimerDisplay(remMs, totalMs);
            if (remMs > 0) handler.postDelayed(this, 250);
            else completeSession();
        }
    };

    public FocusTodoTabView(Activity activity, LocalStore store) {
        this(activity, null, store, null);
    }

    public FocusTodoTabView(Activity activity, DukoApi api, LocalStore store, UbuntuSandboxManager ubuntu) {
        super(activity);
        this.activity = activity;
        this.store = store;
        setBackgroundColor(UiKit.BG);
        setFillViewport(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 28));

        // 顶部标题行
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiKit.dp(activity, 10);

        pageTitleTv = new TextView(activity);
        pageTitleTv.setText("专注与 Todo");
        pageTitleTv.setTextSize(21);
        pageTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        pageTitleTv.setTextColor(UiKit.TEXT);
        header.addView(pageTitleTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        todoStatsTv = UiKit.chip(activity, "0 / 0 完成", UiKit.SURFACE, UiKit.TEXT_SUB);
        todoStatsTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
        header.addView(todoStatsTv);
        root.addView(header, hLp);

        // 顶部子标签切换条：专注 & Todo | 错题本
        LinearLayout subTabBar = new LinearLayout(activity);
        subTabBar.setOrientation(LinearLayout.HORIZONTAL);
        subTabBar.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
        subTabBar.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));
        LinearLayout.LayoutParams stBarLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        stBarLp.bottomMargin = UiKit.dp(activity, 12);

        subTabFocusBtn = new TextView(activity);
        subTabFocusBtn.setText("专注 & Todo");
        subTabFocusBtn.setGravity(Gravity.CENTER);
        subTabFocusBtn.setTextSize(13.5f);
        subTabFocusBtn.setPadding(0, UiKit.dp(activity, 8), 0, UiKit.dp(activity, 8));
        UiKit.attachPressAnim(subTabFocusBtn, 0.94f);
        subTabFocusBtn.setOnClickListener(v -> {
            UiKit.pulsePop(v, !"focus".equals(activeSubTab));
            selectSubTab("focus");
        });
        subTabBar.addView(subTabFocusBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        subTabMistakeBtn = new TextView(activity);
        subTabMistakeBtn.setText("错题本");
        subTabMistakeBtn.setGravity(Gravity.CENTER);
        subTabMistakeBtn.setTextSize(13.5f);
        subTabMistakeBtn.setPadding(0, UiKit.dp(activity, 8), 0, UiKit.dp(activity, 8));
        UiKit.attachPressAnim(subTabMistakeBtn, 0.94f);
        subTabMistakeBtn.setOnClickListener(v -> {
            UiKit.pulsePop(v, !"mistake".equals(activeSubTab));
            selectSubTab("mistake");
        });
        subTabBar.addView(subTabMistakeBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        root.addView(subTabBar, stBarLp);

        focusTodoContainer = new LinearLayout(activity);
        focusTodoContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(focusTodoContainer, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        mistakeContainer = new LinearLayout(activity);
        mistakeContainer.setOrientation(LinearLayout.VERTICAL);
        mistakeContainer.setVisibility(View.GONE);
        root.addView(mistakeContainer, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 1. 紧凑番茄钟主卡（左圆环 + 右倒计时与任务 + 底部时长档位与控制按钮）
        LinearLayout timerCard = new LinearLayout(activity);
        timerCard.setOrientation(LinearLayout.VERTICAL);
        timerCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 20, UiKit.BORDER));
        timerCard.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        focusTodoContainer.addView(timerCard, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout topHero = new LinearLayout(activity);
        topHero.setOrientation(LinearLayout.HORIZONTAL);
        topHero.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout dialBox = new FrameLayout(activity);
        int dialSize = UiKit.dp(activity, 94);
        ring = new PomodoroRingView(activity);
        dialBox.addView(ring, new FrameLayout.LayoutParams(dialSize, dialSize));

        mascotIv = new ImageView(activity);
        mascotIv.setImageResource(R.drawable.mascot_focus_reminder);
        FrameLayout.LayoutParams mLp = new FrameLayout.LayoutParams(UiKit.dp(activity, 62), UiKit.dp(activity, 62));
        mLp.gravity = Gravity.CENTER;
        dialBox.addView(mascotIv, mLp);
        LinearLayout.LayoutParams dBoxLp = new LinearLayout.LayoutParams(dialSize, dialSize);
        dBoxLp.rightMargin = UiKit.dp(activity, 16);
        topHero.addView(dialBox, dBoxLp);

        LinearLayout rightInfo = new LinearLayout(activity);
        rightInfo.setOrientation(LinearLayout.VERTICAL);

        LinearLayout timeLine = new LinearLayout(activity);
        timeLine.setOrientation(LinearLayout.HORIZONTAL);
        timeLine.setGravity(Gravity.CENTER_VERTICAL);

        timeTv = new TextView(activity);
        timeTv.setText("25:00");
        timeTv.setTextSize(34);
        timeTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        timeTv.setTextColor(UiKit.TEXT);
        timeLine.addView(timeTv);

        statusBadgeTv = UiKit.chip(activity, "准备就绪", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = UiKit.dp(activity, 10);
        timeLine.addView(statusBadgeTv, sbLp);
        rightInfo.addView(timeLine);

        taskTitleTv = new TextView(activity);
        taskTitleTv.setText(currentTaskTitle);
        taskTitleTv.setTextSize(14);
        taskTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        taskTitleTv.setTextColor(UiKit.TEXT_SUB);
        taskTitleTv.setMaxLines(2);
        taskTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        taskTitleTv.setPadding(0, UiKit.dp(activity, 4), 0, 0);
        rightInfo.addView(taskTitleTv);

        topHero.addView(rightInfo, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        timerCard.addView(topHero);

        // 时长档位条（5 / 15 / 25 / 45 / 60 分）
        durationRow = new LinearLayout(activity);
        durationRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        drLp.topMargin = UiKit.dp(activity, 14);
        timerCard.addView(durationRow, drLp);
        renderDurations();

        // 控制按钮栏（开始专注 / 暂停·继续 / 提前完成 / 重置）
        timerBtnRow = new LinearLayout(activity);
        timerBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tbLp.topMargin = UiKit.dp(activity, 12);
        timerCard.addView(timerBtnRow, tbLp);
        renderTimerButtons();

        // 2. 下半区：快速添加 Todo + 筛选栏 + 任务卡片列表
        LinearLayout addRow = new LinearLayout(activity);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        addLp.topMargin = UiKit.dp(activity, 16);
        addLp.bottomMargin = UiKit.dp(activity, 12);

        todoInputEt = UiKit.input(activity, "写一条新待办（支持含「15分钟」自动定番茄）...");
        todoInputEt.setSingleLine(true);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 44), 1f);
        inLp.rightMargin = UiKit.dp(activity, 8);
        addRow.addView(todoInputEt, inLp);

        TextView addBtn = new TextView(activity);
        addBtn.setText("添加");
        addBtn.setGravity(Gravity.CENTER);
        addBtn.setTextSize(14);
        addBtn.setTypeface(Typeface.DEFAULT_BOLD);
        addBtn.setTextColor(Color.WHITE);
        addBtn.setBackground(UiKit.roundBg(activity, UiKit.ACCENT, 12, 0));
        addBtn.setPadding(UiKit.dp(activity, 16), 0, UiKit.dp(activity, 16), 0);
        addBtn.setOnClickListener(v -> {
            String t = todoInputEt.getText().toString().trim();
            if (t.isEmpty()) return;
            todoInputEt.setText("");
            store.createTask(t, null, 1);
            activeFilter = "pending";
            refreshTasks();
        });
        addRow.addView(addBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(activity, 44)));
        focusTodoContainer.addView(addRow, addLp);

        // 筛选栏：待办 / 已完成 / 全部 + 清已完成
        LinearLayout filterWrap = new LinearLayout(activity);
        filterWrap.setOrientation(LinearLayout.HORIZONTAL);
        filterWrap.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fwLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        fwLp.bottomMargin = UiKit.dp(activity, 10);

        filterRow = new LinearLayout(activity);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterWrap.addView(filterRow, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        clearDoneBtn = new TextView(activity);
        clearDoneBtn.setText("清已完成");
        clearDoneBtn.setTextSize(12);
        clearDoneBtn.setTextColor(UiKit.TEXT_MUTED);
        clearDoneBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));
        clearDoneBtn.setVisibility(View.GONE);
        clearDoneBtn.setOnClickListener(v -> {
            store.clearCompletedTasks();
            Toast.makeText(activity, "已清理全部已完成任务", Toast.LENGTH_SHORT).show();
            refreshTasks();
        });
        filterWrap.addView(clearDoneBtn);
        focusTodoContainer.addView(filterWrap, fwLp);

        todoListBox = new LinearLayout(activity);
        todoListBox.setOrientation(LinearLayout.VERTICAL);
        focusTodoContainer.addView(todoListBox, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 3. 错题本子页面
        mistakeBookView = new MistakeBookView(activity, api, ubuntu, dueCount -> {
            latestMistakeDueCount = dueCount;
            updateSubTabStyles();
            syncDailyMistakeTodo(dueCount);
        });
        mistakeContainer.addView(mistakeBookView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        addView(root);
        selectSubTab("focus");
        refreshTasks();
    }

    public void selectSubTab(String subTab) {
        this.activeSubTab = "mistake".equals(subTab) ? "mistake" : "focus";
        boolean isMistake = "mistake".equals(this.activeSubTab);
        focusTodoContainer.setVisibility(isMistake ? View.GONE : View.VISIBLE);
        mistakeContainer.setVisibility(isMistake ? View.VISIBLE : View.GONE);
        pageTitleTv.setText(isMistake ? "AI 错题本" : "专注与 Todo");
        todoStatsTv.setVisibility(isMistake ? View.GONE : View.VISIBLE);
        updateSubTabStyles();
        if (isMistake) {
            mistakeBookView.refresh();
        } else {
            refreshTasks();
        }
    }

    private void updateSubTabStyles() {
        boolean isMistake = "mistake".equals(activeSubTab);
        subTabFocusBtn.setTextColor(!isMistake ? UiKit.ACCENT : UiKit.TEXT_SUB);
        subTabFocusBtn.setTypeface(!isMistake ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        subTabFocusBtn.setBackground(!isMistake ? UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0) : null);

        subTabMistakeBtn.setText(latestMistakeDueCount > 0 ? ("错题本 (" + latestMistakeDueCount + ")") : "错题本");
        subTabMistakeBtn.setTextColor(isMistake ? UiKit.ACCENT : UiKit.TEXT_SUB);
        subTabMistakeBtn.setTypeface(isMistake ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        subTabMistakeBtn.setBackground(isMistake ? UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0) : null);
    }

    private void syncDailyMistakeTodo(int dueCount) {
        JSONArray tasks = store.listTasks();
        String existingId = null;
        String existingTitle = null;
        String existingStatus = null;
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null) continue;
            String title = t.optString("title", "");
            if (title.startsWith(MISTAKE_TODO_PREFIX)) {
                existingId = t.optString("id");
                existingTitle = title;
                existingStatus = t.optString("agent_status", "DRAFT");
                break;
            }
        }
        if (dueCount > 0) {
            int estPomodoros = Math.max(1, (int) Math.ceil(dueCount / 5.0));
            String targetTitle = MISTAKE_TODO_PREFIX + " " + dueCount + " 题 · 预计 " + estPomodoros + " 个番茄钟";
            if (existingId == null) {
                store.createTask(targetTitle, null, estPomodoros);
            } else {
                if (!targetTitle.equals(existingTitle)) {
                    store.updateTaskTitle(existingId, targetTitle);
                }
                if ("DONE".equals(existingStatus)) {
                    store.updateTaskStatus(existingId, "DRAFT");
                }
            }
        } else if (existingId != null && !"DONE".equals(existingStatus)) {
            store.updateTaskStatus(existingId, "DONE");
        }
        if ("focus".equals(activeSubTab)) {
            renderTasks(store.listTasks());
        }
    }

    public boolean handleActivityResult(int requestCode, int resultCode, Intent data) {
        return mistakeBookView != null && mistakeBookView.handleActivityResult(requestCode, resultCode, data);
    }

    public boolean dismissOverlayIfOpen() {
        return mistakeBookView != null && mistakeBookView.dismissDialogIfOpen();
    }

    private void renderDurations() {
        durationRow.removeAllViews();
        int[] mins = {5, 15, 25, 45, 60};
        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            boolean sel = (m == durationMinutes);
            TextView chip = new TextView(activity);
            chip.setText(m + "分");
            chip.setGravity(Gravity.CENTER);
            chip.setTextSize(12.5f);
            chip.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            chip.setTextColor(sel ? UiKit.ACCENT : UiKit.TEXT_SUB);
            chip.setBackground(UiKit.roundBg(activity, sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, 10, sel ? UiKit.ACCENT : UiKit.BORDER));
            chip.setPadding(0, UiKit.dp(activity, 7), 0, UiKit.dp(activity, 7));
            chip.setOnClickListener(v -> {
                if (activeSessionId != null) {
                    Toast.makeText(activity, "请先重置当前专注再切换时长", Toast.LENGTH_SHORT).show();
                    return;
                }
                durationMinutes = m;
                timeTv.setText(String.format(Locale.US, "%02d:00", m));
                renderDurations();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i < mins.length - 1) lp.rightMargin = UiKit.dp(activity, 6);
            durationRow.addView(chip, lp);
        }
    }

    private void renderTimerButtons() {
        timerBtnRow.removeAllViews();
        if (activeSessionId == null) {
            Button startBtn = UiKit.primaryButton(activity, "开始专注 (" + durationMinutes + " 分钟)");
            startBtn.setOnClickListener(v -> startSession(currentTaskId, currentTaskTitle, durationMinutes));
            timerBtnRow.addView(startBtn, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42)));
        } else {
            Button pauseBtn = UiKit.secondaryButton(activity, isPaused ? "继续" : "暂停");
            pauseBtn.setOnClickListener(v -> togglePause());
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f);
            pLp.rightMargin = UiKit.dp(activity, 8);
            timerBtnRow.addView(pauseBtn, pLp);

            Button doneBtn = UiKit.primaryButton(activity, "提前完成");
            doneBtn.setOnClickListener(v -> completeSession());
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1.2f);
            dLp.rightMargin = UiKit.dp(activity, 8);
            timerBtnRow.addView(doneBtn, dLp);

            Button resetBtn = UiKit.secondaryButton(activity, "重置");
            resetBtn.setTextColor(UiKit.ACCENT);
            resetBtn.setOnClickListener(v -> resetSession());
            timerBtnRow.addView(resetBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 0.8f));
        }
    }

    private void updateTimerDisplay(long remMs, long totalMs) {
        int sec = (int) Math.ceil(remMs / 1000.0);
        timeTv.setText(String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60));
        ring.setProgress(Math.min(1f, Math.max(0f, (float) (totalMs - remMs) / (float) totalMs)));
    }

    private int detectMinutesFromTitle(String title) {
        if (title == null) return durationMinutes;
        Matcher m = MIN_PATTERN.matcher(title);
        if (m.find()) {
            try {
                int v = Integer.parseInt(m.group(1));
                if (v >= 1 && v <= 180) return v;
            } catch (Exception ignored) {}
        }
        return durationMinutes;
    }

    public void startSession(String taskId, String title, int minutes) {
        handler.removeCallbacks(ticker);
        this.currentTaskId = taskId != null ? taskId : "";
        this.currentTaskTitle = (title != null && !title.isEmpty()) ? cleanTitle(title) : "自由专注";
        this.durationMinutes = Math.max(1, Math.min(180, minutes));
        this.isPaused = false;
        this.pausedRemainingMs = 0;

        JSONObject res = store.startPomodoro(this.currentTaskId, this.durationMinutes);
        this.activeSessionId = res.optString("session_id");
        this.endTimestamp = res.optLong("end_timestamp", System.currentTimeMillis() + this.durationMinutes * 60_000L);

        taskTitleTv.setText(this.currentTaskTitle);
        statusBadgeTv.setText("专注中");
        statusBadgeTv.setTextColor(UiKit.ACCENT);
        statusBadgeTv.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0));
        mascotIv.setImageResource(R.drawable.mascot_focus_reminder);
        renderDurations();
        renderTimerButtons();
        handler.post(ticker);
        refreshTasks();
    }

    private void togglePause() {
        if (activeSessionId == null) return;
        if (!isPaused) {
            isPaused = true;
            pausedRemainingMs = Math.max(0, endTimestamp - System.currentTimeMillis());
            handler.removeCallbacks(ticker);
            statusBadgeTv.setText("已暂停");
            statusBadgeTv.setTextColor(UiKit.TEXT_SUB);
            statusBadgeTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, 0));
        } else {
            isPaused = false;
            endTimestamp = System.currentTimeMillis() + pausedRemainingMs;
            statusBadgeTv.setText("专注中");
            statusBadgeTv.setTextColor(UiKit.ACCENT);
            statusBadgeTv.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0));
            handler.post(ticker);
        }
        renderTimerButtons();
    }

    private void completeSession() {
        handler.removeCallbacks(ticker);
        if (activeSessionId != null) {
            store.finishPomodoro(activeSessionId, currentTaskId, true);
        }
        activeSessionId = null;
        isPaused = false;
        endTimestamp = 0;
        ring.setProgress(1f);
        timeTv.setText("00:00");
        statusBadgeTv.setText("✓ 已完成");
        statusBadgeTv.setTextColor(UiKit.GOOD);
        statusBadgeTv.setBackground(UiKit.roundBg(activity, UiKit.GOOD_SOFT, 10, 0));
        mascotIv.setImageResource(R.drawable.mascot_focus_complete);
        renderTimerButtons();
        Toast.makeText(activity, "完成一轮专注：" + currentTaskTitle, Toast.LENGTH_SHORT).show();
        refreshTasks();
    }

    private void resetSession() {
        handler.removeCallbacks(ticker);
        if (activeSessionId != null) {
            store.finishPomodoro(activeSessionId, currentTaskId, false);
        }
        activeSessionId = null;
        isPaused = false;
        endTimestamp = 0;
        ring.setProgress(0f);
        timeTv.setText(String.format(Locale.US, "%02d:00", durationMinutes));
        statusBadgeTv.setText("准备就绪");
        statusBadgeTv.setTextColor(UiKit.TEXT_SUB);
        statusBadgeTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, 0));
        mascotIv.setImageResource(R.drawable.mascot_focus_reminder);
        renderTimerButtons();
        refreshTasks();
    }

    public void refreshTasks() {
        if (mistakeBookView != null) {
            mistakeBookView.refresh();
            latestMistakeDueCount = mistakeBookView.getDueCountNow();
            updateSubTabStyles();
            syncDailyMistakeTodo(latestMistakeDueCount);
        }
        renderTasks(store.listTasks());
    }

    private String cleanTitle(String raw) {
        if (raw == null) return "";
        return raw.replace("**", "").trim();
    }

    private void renderTasks(JSONArray tasks) {
        todoListBox.removeAllViews();
        int total = tasks != null ? tasks.length() : 0;
        int doneCount = 0;
        for (int i = 0; i < total; i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t != null && "DONE".equals(t.optString("agent_status"))) doneCount++;
        }
        int pendingCount = total - doneCount;
        todoStatsTv.setText(doneCount + " / " + total + " 完成");
        clearDoneBtn.setVisibility(doneCount > 0 ? View.VISIBLE : View.GONE);

        // 渲染筛选标签：待办 / 已完成 / 全部
        filterRow.removeAllViews();
        String[][] filters = {
            {"pending", "待办 (" + pendingCount + ")"},
            {"done", "已完成 (" + doneCount + ")"},
            {"all", "全部 (" + total + ")"}
        };
        for (String[] f : filters) {
            boolean sel = f[0].equals(activeFilter);
            TextView pill = UiKit.chip(activity, f[1], sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE, sel ? UiKit.ACCENT : UiKit.TEXT_SUB);
            if (!sel) pill.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
            pill.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            pill.setOnClickListener(v -> {
                activeFilter = f[0];
                refreshTasks();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = UiKit.dp(activity, 6);
            filterRow.addView(pill, lp);
        }

        int shown = 0;
        for (int i = 0; i < total; i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null) continue;
            String id = t.optString("id");
            String title = cleanTitle(t.optString("title"));
            String status = t.optString("agent_status", "DRAFT");
            boolean isDone = "DONE".equals(status);
            boolean isRunning = "IN_POMODORO".equals(status) && id.equals(currentTaskId) && activeSessionId != null;
            boolean isSub = !t.isNull("parent_task_id") && !t.optString("parent_task_id").isEmpty();

            if ("pending".equals(activeFilter) && isDone) continue;
            if ("done".equals(activeFilter) && !isDone) continue;
            shown++;

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.TOP);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, isRunning ? UiKit.ACCENT : UiKit.BORDER));
            card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiKit.dp(activity, 8);
            if (isSub) cLp.leftMargin = UiKit.dp(activity, 18);

            // 左侧一键勾选圆圈（完成/取消完成）
            TextView checkBtn = new TextView(activity);
            checkBtn.setText(isDone ? "✓" : "");
            checkBtn.setGravity(Gravity.CENTER);
            checkBtn.setTextSize(14);
            checkBtn.setTypeface(Typeface.DEFAULT_BOLD);
            checkBtn.setTextColor(Color.WHITE);
            checkBtn.setBackground(UiKit.interactiveBg(activity, isDone ? UiKit.GOOD : UiKit.SURFACE_SOFT, 13, isDone ? UiKit.GOOD : UiKit.BORDER, isDone));
            UiKit.attachPressAnim(checkBtn, 0.85f);
            checkBtn.setOnClickListener(v -> {
                UiKit.pulsePop(v, true);
                store.updateTaskStatus(id, isDone ? "DRAFT" : "DONE");
                refreshTasks();
            });
            LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 26), UiKit.dp(activity, 26));
            ckLp.rightMargin = UiKit.dp(activity, 10);
            ckLp.topMargin = UiKit.dp(activity, 1);
            card.addView(checkBtn, ckLp);

            // 右侧正文与紧凑操作行（永不裁切）
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(activity);
            titleTv.setText(title);
            titleTv.setTextSize(14.5f);
            titleTv.setLineSpacing(UiKit.dp(activity, 2), 1f);
            titleTv.setTypeface(isDone ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
            titleTv.setTextColor(isDone ? UiKit.TEXT_MUTED : UiKit.TEXT);
            if (isDone) titleTv.setPaintFlags(titleTv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            titleTv.setOnClickListener(v -> showEditTaskDialog(id, title));
            body.addView(titleTv);

            LinearLayout actRow = new LinearLayout(activity);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            actRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            aLp.topMargin = UiKit.dp(activity, 8);

            int parsedMin = detectMinutesFromTitle(title);
            String stateText = isDone ? "已完成" : (isRunning ? "专注中" : (parsedMin + "分"));
            TextView stChip = UiKit.chip(activity, stateText,
                isDone ? UiKit.GOOD_SOFT : (isRunning ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT),
                isDone ? UiKit.GOOD : (isRunning ? UiKit.ACCENT : UiKit.TEXT_MUTED));
            actRow.addView(stChip);
            actRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

            if (!isDone) {
                boolean isMistakeTodo = title.startsWith(MISTAKE_TODO_PREFIX);
                TextView focusPill = compactActionPill(isMistakeTodo ? "▶ 刷错题" : "▶ 专注", true);
                focusPill.setOnClickListener(v -> {
                    smoothScrollTo(0, 0);
                    startSession(id, title, isMistakeTodo ? 25 : parsedMin);
                    if (isMistakeTodo) {
                        selectSubTab("mistake");
                        mistakeBookView.startNextDueReview();
                    }
                });
                actRow.addView(focusPill);

                if (!isSub) {
                    TextView splitPill = compactActionPill("拆解", false);
                    splitPill.setOnClickListener(v -> {
                        store.decomposeTask(id, title);
                        refreshTasks();
                    });
                    actRow.addView(splitPill);
                }
            }

            TextView delPill = new TextView(activity);
            delPill.setText("删除");
            delPill.setTextSize(12);
            delPill.setTextColor(UiKit.TEXT_MUTED);
            delPill.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 5), UiKit.dp(activity, 4), UiKit.dp(activity, 5));
            delPill.setOnClickListener(v -> {
                store.deleteTask(id);
                refreshTasks();
            });
            actRow.addView(delPill);

            body.addView(actRow, aLp);
            card.addView(body, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            todoListBox.addView(card, cLp);
        }

        if (shown == 0) {
            LinearLayout empty = new LinearLayout(activity);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 22), UiKit.dp(activity, 20), UiKit.dp(activity, 22));
            ImageView iv = new ImageView(activity);
            iv.setImageResource(R.drawable.empty_tasks);
            empty.addView(iv, new LinearLayout.LayoutParams(UiKit.dp(activity, 88), UiKit.dp(activity, 88)));
            TextView tv = new TextView(activity);
            tv.setText("done".equals(activeFilter) ? "还没有已完成的任务，先勾选完成第一项吧" : "当前没有待办，写下一件或让督可帮你生成计划");
            tv.setTextColor(UiKit.TEXT_SUB);
            tv.setTextSize(13);
            tv.setPadding(0, UiKit.dp(activity, 8), 0, 0);
            empty.addView(tv);
            todoListBox.addView(empty);
        }
    }

    private TextView compactActionPill(String label, boolean primary) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setTypeface(primary ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setTextColor(primary ? Color.WHITE : UiKit.TEXT_SUB);
        tv.setBackground(UiKit.interactiveBg(activity, primary ? UiKit.ACCENT : UiKit.SURFACE_SOFT, 10, primary ? 0 : UiKit.BORDER, primary));
        tv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5), UiKit.dp(activity, 10), UiKit.dp(activity, 5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.rightMargin = UiKit.dp(activity, 6);
        tv.setLayoutParams(lp);
        UiKit.attachPressAnim(tv, 0.93f);
        return tv;
    }

    private void showEditTaskDialog(String id, String currentTitle) {
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(UiKit.SCRIM);
        overlay.setAlpha(0f);
        overlay.animate().alpha(1f).setDuration(160).start();
        overlay.setClickable(true);
        Runnable dismiss = () -> overlay.animate().alpha(0f).setDuration(140).withEndAction(() -> decor.removeView(overlay)).start();
        overlay.setOnClickListener(v -> dismiss.run());

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 20, UiKit.BORDER));
        sheet.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 18));
        sheet.setClickable(true);

        TextView t = new TextView(activity);
        t.setText("编辑待办");
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(UiKit.TEXT);
        t.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        sheet.addView(t);

        EditText et = UiKit.input(activity, "输入任务内容...");
        et.setText(currentTitle);
        et.setSelection(currentTitle.length());
        sheet.addView(et);

        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(activity, 12);

        Button cancel = UiKit.secondaryButton(activity, "取消");
        cancel.setOnClickListener(v -> dismiss.run());
        Button save = UiKit.primaryButton(activity, "保存");
        save.setOnClickListener(v -> {
            String next = et.getText().toString().trim();
            if (!next.isEmpty()) {
                store.updateTaskTitle(id, next);
                refreshTasks();
            }
            dismiss.run();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f);
        cLp.rightMargin = UiKit.dp(activity, 8);
        btns.addView(cancel, cLp);
        btns.addView(save, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f));
        sheet.addView(btns, bLp);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.gravity = Gravity.CENTER;
        sLp.setMargins(UiKit.dp(activity, 24), 0, UiKit.dp(activity, 24), 0);
        overlay.addView(sheet, sLp);
        decor.addView(overlay, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }
}
