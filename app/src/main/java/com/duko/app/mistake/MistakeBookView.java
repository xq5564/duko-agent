package com.duko.app.mistake;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.duko.app.DukoApi;
import com.duko.app.DukoFileProvider;
import com.duko.app.UbuntuSandboxManager;
import com.duko.app.UiKit;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 错题本主视图面板：
 * - 顶部统计摘要（今日到期、平均记忆留存率 R、总错题数）与「拍错题」主按钮
 * - 积压分流协商横幅（到期 > 50 题时一键切换「今日必救核心题」与「全部到期」）
 * - 双模式切换：「常规穿插复习」 vs 「考前冲刺预测」（含考试目标管理、倒计时与 R(exam_date) 风险榜）
 * - 疑似重复错题一键合并横幅、解析状态徽标（解析中/失败重试/就绪）、归档切换与点击复习
 */
public class MistakeBookView extends LinearLayout {
    public static final int REQ_MISTAKE_PICK_IMAGE = 3201;
    public static final int REQ_MISTAKE_CAMERA = 3202;

    public interface OnDueStatsListener {
        void onDueCountUpdated(int dueCount);
    }

    private final Activity activity;
    private final MistakeDbHelper db;
    private final FsrsEngine fsrs;
    private final MistakeAiService aiService;
    private final UbuntuSandboxManager ubuntu;
    private final OnDueStatsListener dueStatsListener;

    private final TextView dueCountTv;
    private final TextView avgRTv;
    private final TextView totalCountTv;
    private final LinearLayout modeSwitchRow;
    private final LinearLayout backlogBanner;
    private final LinearLayout duplicateBanner;
    private final LinearLayout examGoalBar;
    private final LinearLayout filterRow;
    private final LinearLayout cardListBox;

    private boolean examSprintMode = false;
    private boolean useCoreRescueOnly = true;
    private String listFilter = "due"; // due | all | archived
    private String selectedExamGoalId = null;
    private String pendingDupNewCardId = null;
    private MistakeModels.SimilarCardMatch pendingDupMatch = null;
    private DukoFileProvider.CameraOutput pendingCameraOutput = null;

    private MistakeCaptureDialog activeCaptureDialog = null;
    private MistakeReviewDialog activeReviewDialog = null;
    private FrameLayout activeGoalDialogOverlay = null;

    public MistakeBookView(
        Activity activity,
        DukoApi api,
        UbuntuSandboxManager ubuntu,
        OnDueStatsListener dueStatsListener
    ) {
        super(activity);
        this.activity = activity;
        this.db = MistakeDbHelper.getInstance(activity);
        this.fsrs = new FsrsEngine();
        this.aiService = new MistakeAiService(activity, api, db);
        this.ubuntu = ubuntu;
        this.dueStatsListener = dueStatsListener;

        setOrientation(VERTICAL);

        // 1. 顶部统计卡片 + 「拍错题」按钮
        LinearLayout statsCard = new LinearLayout(activity);
        statsCard.setOrientation(VERTICAL);
        statsCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        statsCard.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 14), UiKit.dp(activity, 14), UiKit.dp(activity, 14));

        LinearLayout metricRow = new LinearLayout(activity);
        metricRow.setOrientation(HORIZONTAL);

        dueCountTv = addMetricCell(metricRow, "今日到期", UiKit.ACCENT);
        avgRTv = addMetricCell(metricRow, "平均留存 R", UiKit.GOOD);
        totalCountTv = addMetricCell(metricRow, "总错题", UiKit.TEXT);
        statsCard.addView(metricRow);

        LinearLayout ctaRow = new LinearLayout(activity);
        ctaRow.setOrientation(HORIZONTAL);
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ctaLp.topMargin = UiKit.dp(activity, 12);

        Button captureBtn = UiKit.primaryButton(activity, "📷 拍错题");
        captureBtn.setSingleLine(true);
        captureBtn.setEllipsize(TextUtils.TruncateAt.END);
        captureBtn.setOnClickListener(v -> openCaptureDialog());
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1.15f);
        c1.rightMargin = UiKit.dp(activity, 8);
        ctaRow.addView(captureBtn, c1);

        Button quickReviewBtn = UiKit.secondaryButton(activity, "▶ 开始复习");
        quickReviewBtn.setSingleLine(true);
        quickReviewBtn.setEllipsize(TextUtils.TruncateAt.END);
        quickReviewBtn.setTextColor(UiKit.ACCENT);
        quickReviewBtn.setOnClickListener(v -> startNextDueReview());
        ctaRow.addView(quickReviewBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f));
        statsCard.addView(ctaRow, ctaLp);

        addView(statsCard, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 2. 积压协商横幅 (>50 题时显示)
        backlogBanner = new LinearLayout(activity);
        backlogBanner.setOrientation(VERTICAL);
        backlogBanner.setBackground(UiKit.roundBg(activity, UiKit.WARN_SOFT, 14, UiKit.WARN_BORDER));
        backlogBanner.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        backlogBanner.setVisibility(GONE);
        LayoutParams blLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        blLp.topMargin = UiKit.dp(activity, 10);
        addView(backlogBanner, blLp);

        // 3. 疑似重复合并横幅
        duplicateBanner = new LinearLayout(activity);
        duplicateBanner.setOrientation(VERTICAL);
        duplicateBanner.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 14, UiKit.ACCENT));
        duplicateBanner.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        duplicateBanner.setVisibility(GONE);
        LayoutParams dpLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        dpLp.topMargin = UiKit.dp(activity, 10);
        addView(duplicateBanner, dpLp);

        // 4. 模式切换条（常规穿插复习 vs 考前冲刺预测）
        modeSwitchRow = new LinearLayout(activity);
        modeSwitchRow.setOrientation(HORIZONTAL);
        LayoutParams msLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        msLp.topMargin = UiKit.dp(activity, 12);
        addView(modeSwitchRow, msLp);

        // 5. 考前冲刺考试目标栏
        examGoalBar = new LinearLayout(activity);
        examGoalBar.setOrientation(VERTICAL);
        examGoalBar.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
        examGoalBar.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        examGoalBar.setVisibility(GONE);
        LayoutParams egLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        egLp.topMargin = UiKit.dp(activity, 8);
        addView(examGoalBar, egLp);

        // 6. 列表筛选栏（常规模式：待复习 / 全部 / 已归档）
        filterRow = new LinearLayout(activity);
        filterRow.setOrientation(HORIZONTAL);
        LayoutParams frLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        frLp.topMargin = UiKit.dp(activity, 10);
        frLp.bottomMargin = UiKit.dp(activity, 8);
        addView(filterRow, frLp);

        // 7. 错题卡片列表
        cardListBox = new LinearLayout(activity);
        cardListBox.setOrientation(VERTICAL);
        addView(cardListBox, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        refresh();
    }

    private TextView addMetricCell(LinearLayout parent, String label, int valueColor) {
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(VERTICAL);
        cell.setGravity(Gravity.CENTER);
        TextView val = new TextView(activity);
        val.setText("0");
        val.setTextSize(20);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setTextColor(valueColor);
        cell.addView(val);

        TextView cap = new TextView(activity);
        cap.setText(label);
        cap.setTextSize(11.5f);
        cap.setTextColor(UiKit.TEXT_MUTED);
        cell.addView(cap);

        parent.addView(cell, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        return val;
    }

    public boolean dismissDialogIfOpen() {
        if (activeReviewDialog != null && activeReviewDialog.isShowing()) {
            activeReviewDialog.dismiss();
            return true;
        }
        if (activeCaptureDialog != null && activeCaptureDialog.isShowing()) {
            activeCaptureDialog.dismiss();
            return true;
        }
        if (activeGoalDialogOverlay != null && activeGoalDialogOverlay.getParent() != null) {
            ((FrameLayout) activeGoalDialogOverlay.getParent()).removeView(activeGoalDialogOverlay);
            activeGoalDialogOverlay = null;
            return true;
        }
        return false;
    }

    public int getDueCountNow() {
        return db.getDueCards(System.currentTimeMillis()).size();
    }

    public void openCaptureDialog() {
        activeCaptureDialog = new MistakeCaptureDialog(activity, db, new MistakeCaptureDialog.Host() {
            @Override
            public void onRequestCameraCapture() {
                launchCameraIntent();
            }

            @Override
            public void onRequestGalleryPick() {
                launchGalleryIntent();
            }

            @Override
            public void onCardSaved(MistakeModels.MistakeCard pendingCard) {
                refresh();
                triggerBackgroundIngest(pendingCard);
            }
        });
        activeCaptureDialog.show();
    }

    private void launchGalleryIntent() {
        try {
            Intent pick;
            if (Build.VERSION.SDK_INT >= 33) {
                pick = new Intent(MediaStore.ACTION_PICK_IMAGES);
                pick.setType("image/*");
                pick.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 9);
            } else {
                pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("image/*");
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivityForResult(pick, REQ_MISTAKE_PICK_IMAGE);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivityForResult(fallback, REQ_MISTAKE_PICK_IMAGE);
            } catch (Exception e2) {
                Toast.makeText(activity, "无法打开相册：" + e2.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void launchCameraIntent() {
        try {
            Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            try {
                DukoFileProvider.CameraOutput out = DukoFileProvider.createCameraOutput(activity, "mistake_cam");
                pendingCameraOutput = out;
                DukoFileProvider.attachCameraOutput(activity, cam, out.uri);
            } catch (Exception ignored) {
                pendingCameraOutput = null;
            }
            activity.startActivityForResult(cam, REQ_MISTAKE_CAMERA);
        } catch (Exception e) {
            Toast.makeText(activity, "无法打开相机：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public boolean handleActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_MISTAKE_PICK_IMAGE && requestCode != REQ_MISTAKE_CAMERA) {
            return false;
        }
        if (resultCode != Activity.RESULT_OK) {
            if (pendingCameraOutput != null) {
                pendingCameraOutput.cleanup(activity);
                pendingCameraOutput = null;
            }
            return true;
        }
        List<Bitmap> picked = new ArrayList<>();
        try {
            if (requestCode == REQ_MISTAKE_CAMERA) {
                Bitmap bmp = null;
                DukoFileProvider.CameraOutput camOut = pendingCameraOutput;
                pendingCameraOutput = null;
                if (camOut != null) {
                    if (camOut.isMediaStore && camOut.uri != null) {
                        bmp = ImageCropHelper.decodeBitmapFromUri(activity, camOut.uri, 1600);
                    } else if (camOut.file != null && camOut.file.exists() && camOut.file.length() > 0) {
                        bmp = ImageCropHelper.decodeBitmapFromFile(camOut.file, 1600);
                    }
                    camOut.cleanup(activity);
                }
                if (bmp == null && data != null && data.getData() != null) {
                    bmp = ImageCropHelper.decodeBitmapFromUri(activity, data.getData(), 1600);
                }
                if (bmp == null && data != null && data.getExtras() != null && data.getExtras().get("data") instanceof Bitmap) {
                    bmp = (Bitmap) data.getExtras().get("data");
                }
                if (bmp != null) picked.add(bmp);
            } else if (data != null) {
                if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    int n = Math.min(9, data.getClipData().getItemCount());
                    for (int i = 0; i < n; i++) {
                        Uri u = data.getClipData().getItemAt(i).getUri();
                        if (u != null) {
                            Bitmap b = ImageCropHelper.decodeBitmapFromUri(activity, u, 1600);
                            if (b != null) picked.add(b);
                        }
                    }
                } else if (data.getData() != null) {
                    Bitmap b = ImageCropHelper.decodeBitmapFromUri(activity, data.getData(), 1600);
                    if (b != null) picked.add(b);
                }
            }
        } catch (Exception e) {
            Toast.makeText(activity, "读取图片失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
        if (!picked.isEmpty() && activeCaptureDialog != null && activeCaptureDialog.isShowing()) {
            activeCaptureDialog.addPickedBitmaps(picked);
        } else if (picked.isEmpty()) {
            Toast.makeText(activity, "未能获取有效图片，请重试", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private void triggerBackgroundIngest(MistakeModels.MistakeCard card) {
        aiService.ingestAsync(card, new MistakeAiService.IngestCallback() {
            @Override
            public void onStatusChanged(String cardId, MistakeModels.ParseStatus status) {
                refresh();
            }

            @Override
            public void onSuccess(MistakeModels.MistakeCard updatedCard, List<MistakeModels.SimilarCardMatch> suspectedDuplicates) {
                if (suspectedDuplicates != null && !suspectedDuplicates.isEmpty()) {
                    pendingDupNewCardId = updatedCard.id;
                    pendingDupMatch = suspectedDuplicates.get(0);
                }
                refresh();
            }

            @Override
            public void onError(String cardId, String errorMessage) {
                refresh();
            }
        });
    }

    public void startNextDueReview() {
        long now = System.currentTimeMillis();
        List<MistakeModels.MistakeCard> due = db.getDueCards(now);
        if (due.isEmpty()) {
            Toast.makeText(activity, "今日到期错题已全部清空！", Toast.LENGTH_SHORT).show();
            return;
        }
        MistakeModels.BacklogSplit split = MistakeScheduler.splitBacklog(due, fsrs, now);
        List<MistakeModels.MistakeCard> queue = (split.isOverloaded && useCoreRescueOnly)
            ? MistakeScheduler.interleave(split.coreRescueCards)
            : MistakeScheduler.interleave(due);
        if (!queue.isEmpty()) {
            openReviewDialog(queue.get(0), 0.90, "常规穿插复习");
        }
    }

    public void refresh() {
        long now = System.currentTimeMillis();
        MistakeModels.MistakeStats stats = db.getStats(now);
        dueCountTv.setText(String.valueOf(stats.dueCount));
        avgRTv.setText(String.format(Locale.US, "%.0f%%", stats.avgRetrievability * 100.0));
        totalCountTv.setText(String.valueOf(stats.totalCount));

        if (dueStatsListener != null) {
            dueStatsListener.onDueCountUpdated(stats.dueCount);
        }

        renderModeSwitch();
        renderDuplicateBanner();

        List<MistakeModels.MistakeCard> dueCards = db.getDueCards(now);
        MistakeModels.BacklogSplit split = MistakeScheduler.splitBacklog(dueCards, fsrs, now);
        renderBacklogBanner(split);

        if (examSprintMode) {
            filterRow.setVisibility(GONE);
            examGoalBar.setVisibility(VISIBLE);
            renderExamSprint(now);
        } else {
            examGoalBar.setVisibility(GONE);
            filterRow.setVisibility(VISIBLE);
            renderNormalMode(now, dueCards, split);
        }
    }

    private void renderModeSwitch() {
        modeSwitchRow.removeAllViews();
        TextView normalBtn = makeModePill("常规穿插复习", !examSprintMode);
        normalBtn.setOnClickListener(v -> {
            examSprintMode = false;
            refresh();
        });
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        l1.rightMargin = UiKit.dp(activity, 8);
        modeSwitchRow.addView(normalBtn, l1);

        TextView sprintBtn = makeModePill("🔥 考前冲刺预测", examSprintMode);
        sprintBtn.setOnClickListener(v -> {
            examSprintMode = true;
            refresh();
        });
        modeSwitchRow.addView(sprintBtn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
    }

    private TextView makeModePill(String text, boolean active) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(13);
        tv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setTextColor(active ? UiKit.ACCENT : UiKit.TEXT_SUB);
        tv.setBackground(UiKit.roundBg(
            activity,
            active ? UiKit.ACCENT_SOFT : UiKit.SURFACE,
            12,
            active ? UiKit.ACCENT : UiKit.BORDER
        ));
        tv.setPadding(0, UiKit.dp(activity, 9), 0, UiKit.dp(activity, 9));
        return tv;
    }

    private void renderBacklogBanner(MistakeModels.BacklogSplit split) {
        backlogBanner.removeAllViews();
        if (examSprintMode || !split.isOverloaded) {
            backlogBanner.setVisibility(GONE);
            return;
        }
        backlogBanner.setVisibility(VISIBLE);
        TextView tip = new TextView(activity);
        tip.setText(String.format(
            Locale.US,
            "📦 检测到积压 %d 题（>50）：建议先抢救高风险核心 %d 题，减轻压力",
            split.totalDue,
            split.coreRescueCards.size()
        ));
        tip.setTextSize(12.5f);
        tip.setTypeface(Typeface.DEFAULT_BOLD);
        tip.setTextColor(UiKit.WARN);
        backlogBanner.addView(tip);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(activity, 8);

        TextView corePill = UiKit.chip(
            activity,
            "今日必救核心题 (" + split.coreRescueCards.size() + ")",
            useCoreRescueOnly ? UiKit.ACCENT : UiKit.SURFACE,
            useCoreRescueOnly ? Color.WHITE : UiKit.TEXT_SUB
        );
        corePill.setOnClickListener(v -> {
            useCoreRescueOnly = true;
            refresh();
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        p1.rightMargin = UiKit.dp(activity, 6);
        row.addView(corePill, p1);

        TextView allPill = UiKit.chip(
            activity,
            "全部到期 (" + split.totalDue + ")",
            !useCoreRescueOnly ? UiKit.ACCENT : UiKit.SURFACE,
            !useCoreRescueOnly ? Color.WHITE : UiKit.TEXT_SUB
        );
        allPill.setOnClickListener(v -> {
            useCoreRescueOnly = false;
            refresh();
        });
        row.addView(allPill, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        backlogBanner.addView(row, rLp);
    }

    private void renderDuplicateBanner() {
        duplicateBanner.removeAllViews();
        if (pendingDupNewCardId == null || pendingDupMatch == null) {
            duplicateBanner.setVisibility(GONE);
            return;
        }
        duplicateBanner.setVisibility(VISIBLE);
        TextView tip = new TextView(activity);
        tip.setText(String.format(
            Locale.US,
            "🔍 检测到疑似重复错题（相似度 %.0f%%）：%s",
            pendingDupMatch.similarity * 100.0,
            shorten(formatMathPreview(pendingDupMatch.card.questionMd), 32)
        ));
        tip.setTextSize(12.5f);
        tip.setTextColor(UiKit.ACCENT);
        duplicateBanner.addView(tip);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(activity, 8);

        Button mergeBtn = UiKit.primaryButton(activity, "一键合并去重");
        mergeBtn.setOnClickListener(v -> {
            db.mergeDuplicateCard(pendingDupNewCardId, pendingDupMatch.card.id);
            pendingDupNewCardId = null;
            pendingDupMatch = null;
            Toast.makeText(activity, "已合并至原错题", Toast.LENGTH_SHORT).show();
            refresh();
        });
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1.2f);
        mLp.rightMargin = UiKit.dp(activity, 8);
        row.addView(mergeBtn, mLp);

        Button ignoreBtn = UiKit.secondaryButton(activity, "保留为新题");
        ignoreBtn.setOnClickListener(v -> {
            pendingDupNewCardId = null;
            pendingDupMatch = null;
            refresh();
        });
        row.addView(ignoreBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f));
        duplicateBanner.addView(row, rLp);
    }

    private void renderNormalMode(long now, List<MistakeModels.MistakeCard> dueCards, MistakeModels.BacklogSplit split) {
        List<MistakeModels.MistakeCard> allCards = db.getAllCards(true);
        int activeCount = 0;
        int archivedCount = 0;
        for (MistakeModels.MistakeCard c : allCards) {
            if (c.isArchived) archivedCount++;
            else activeCount++;
        }

        filterRow.removeAllViews();
        String[][] tabs = {
            {"due", "待复习 (" + dueCards.size() + ")"},
            {"all", "全部 (" + activeCount + ")"},
            {"archived", "已归档 (" + archivedCount + ")"}
        };
        for (String[] t : tabs) {
            boolean sel = t[0].equals(listFilter);
            TextView pill = UiKit.chip(activity, t[1], sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE, sel ? UiKit.ACCENT : UiKit.TEXT_SUB);
            if (!sel) pill.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
            pill.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            pill.setOnClickListener(v -> {
                listFilter = t[0];
                refresh();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = UiKit.dp(activity, 6);
            filterRow.addView(pill, lp);
        }

        List<MistakeModels.MistakeCard> display = new ArrayList<>();
        if ("due".equals(listFilter)) {
            List<MistakeModels.MistakeCard> src = (split.isOverloaded && useCoreRescueOnly)
                ? split.coreRescueCards
                : dueCards;
            display.addAll(MistakeScheduler.interleave(src));
        } else if ("archived".equals(listFilter)) {
            for (MistakeModels.MistakeCard c : allCards) {
                if (c.isArchived) display.add(c);
            }
        } else {
            for (MistakeModels.MistakeCard c : allCards) {
                if (!c.isArchived) display.add(c);
            }
        }
        renderCardList(display, null, now, 0.90, "常规穿插复习");
    }

    private void renderExamSprint(long now) {
        examGoalBar.removeAllViews();
        List<MistakeModels.ExamGoal> goals = db.listExamGoals();

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView head = new TextView(activity);
        head.setText("🎯 考前冲刺预测（动态算 R(exam_date)，不破坏原计划）");
        head.setTextSize(12);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextColor(UiKit.TEXT);
        top.addView(head, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView addGoalBtn = UiKit.chip(activity, "+ 考试目标", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        addGoalBtn.setTypeface(Typeface.DEFAULT_BOLD);
        addGoalBtn.setOnClickListener(v -> showExamGoalDialog(null));
        top.addView(addGoalBtn);
        examGoalBar.addView(top);

        if (goals.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("还没有考试目标。点击右上角「+ 考试目标」设置考试日期，即可预测考前遗忘风险榜。");
            empty.setTextSize(12.5f);
            empty.setTextColor(UiKit.TEXT_SUB);
            empty.setPadding(0, UiKit.dp(activity, 8), 0, 0);
            examGoalBar.addView(empty);
            renderCardList(new ArrayList<>(), null, now, 0.85, "考前冲刺预测");
            return;
        }

        MistakeModels.ExamGoal activeGoal = goals.get(0);
        for (MistakeModels.ExamGoal g : goals) {
            if (g.id.equals(selectedExamGoalId)) {
                activeGoal = g;
                break;
            }
        }
        selectedExamGoalId = activeGoal.id;

        HorizontalScrollView gScroll = new HorizontalScrollView(activity);
        gScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout gRow = new LinearLayout(activity);
        gRow.setOrientation(HORIZONTAL);
        for (MistakeModels.ExamGoal g : goals) {
            boolean sel = g.id.equals(activeGoal.id);
            long daysLeft = Math.max(0L, (g.examDateMillis - now + 86_399_999L) / 86_400_000L);
            TextView pill = UiKit.chip(
                activity,
                g.examName + " · 剩" + daysLeft + "天",
                sel ? UiKit.ACCENT : UiKit.SURFACE_SOFT,
                sel ? Color.WHITE : UiKit.TEXT_SUB
            );
            pill.setOnClickListener(v -> {
                selectedExamGoalId = g.id;
                refresh();
            });
            pill.setOnLongClickListener(v -> {
                showExamGoalDialog(g);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = UiKit.dp(activity, 6);
            gRow.addView(pill, lp);
        }
        gScroll.addView(gRow);
        LayoutParams gsLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        gsLp.topMargin = UiKit.dp(activity, 8);
        examGoalBar.addView(gScroll, gsLp);

        String dateStr = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(activeGoal.examDateMillis));
        TextView meta = new TextView(activity);
        meta.setText(String.format(
            Locale.US,
            "目标：%s（%s）· 考试日 %s · 预警阈值 R < %.0f%%（长按目标可编辑）",
            activeGoal.examName,
            activeGoal.subject,
            dateStr,
            activeGoal.targetRetention * 100.0
        ));
        meta.setTextSize(11.5f);
        meta.setTextColor(UiKit.TEXT_MUTED);
        meta.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        examGoalBar.addView(meta);

        List<MistakeModels.MistakeCard> activeCards = db.getAllActiveCards();
        List<MistakeModels.ExamRiskItem> riskItems = MistakeScheduler.buildExamSprintQueue(activeCards, activeGoal, fsrs, 30);
        List<MistakeModels.MistakeCard> sprintCards = new ArrayList<>();
        Map<String, Double> predictedRMap = new HashMap<>();
        for (MistakeModels.ExamRiskItem item : riskItems) {
            sprintCards.add(item.card);
            predictedRMap.put(item.card.id, item.predictedRetrievability);
        }
        renderCardList(sprintCards, predictedRMap, now, activeGoal.targetRetention, "考前冲刺：" + activeGoal.examName);
    }

    private void renderCardList(
        List<MistakeModels.MistakeCard> cards,
        Map<String, Double> predictedRMap,
        long now,
        double targetRetention,
        String modeLabel
    ) {
        cardListBox.removeAllViews();
        if (cards == null || cards.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(examSprintMode
                ? "当前考试目标下暂无高风险遗忘错题，稳住了！"
                : "当前列表暂无错题，点击上方「📷 拍错题」3 秒录入第一道吧");
            empty.setGravity(Gravity.CENTER);
            empty.setTextSize(13);
            empty.setTextColor(UiKit.TEXT_SUB);
            empty.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
            empty.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 26), UiKit.dp(activity, 18), UiKit.dp(activity, 26));
            cardListBox.addView(empty);
            return;
        }

        for (MistakeModels.MistakeCard card : cards) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(VERTICAL);
            row.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, card.hypercorrectionFlag ? UiKit.ACCENT : UiKit.BORDER));
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 11), UiKit.dp(activity, 12), UiKit.dp(activity, 11));
            LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 8);

            // 顶部标签行：学科 + 解析状态 + Hypercorrection + R%
            LinearLayout topRow = new LinearLayout(activity);
            topRow.setOrientation(HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView subChip = UiKit.chip(activity, card.subject, UiKit.SURFACE_SOFT, UiKit.TEXT);
            topRow.addView(subChip);

            TextView statusChip = buildParseStatusChip(card);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            stLp.leftMargin = UiKit.dp(activity, 6);
            topRow.addView(statusChip, stLp);

            if (card.hypercorrectionFlag) {
                TextView hc = UiKit.chip(activity, "高自信误区", UiKit.ACCENT_SOFT, UiKit.ACCENT);
                LinearLayout.LayoutParams hcLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                hcLp.leftMargin = UiKit.dp(activity, 6);
                topRow.addView(hc, hcLp);
            }

            topRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

            double rVal = (predictedRMap != null && predictedRMap.containsKey(card.id))
                ? predictedRMap.get(card.id)
                : fsrs.predictRetrievabilityAt(card, now);
            String rPrefix = predictedRMap != null ? "考前R " : "R ";
            TextView rTv = new TextView(activity);
            rTv.setText(String.format(Locale.US, "%s%.0f%%", rPrefix, rVal * 100.0));
            rTv.setTextSize(12);
            rTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            rTv.setTextColor(rVal < 0.70 ? UiKit.ACCENT : UiKit.GOOD);
            topRow.addView(rTv);
            row.addView(topRow);

            // 题干摘要（轻量美化 LaTeX 预览）
            TextView qTv = new TextView(activity);
            String qPreview = (card.questionMd != null && !card.questionMd.trim().isEmpty())
                ? formatMathPreview(card.questionMd)
                : "（已拍图，等待文字解析）";
            qTv.setText(shorten(qPreview, 72));
            qTv.setTextSize(14);
            qTv.setTextColor(UiKit.TEXT);
            qTv.setMaxLines(2);
            qTv.setEllipsize(TextUtils.TruncateAt.END);
            qTv.setPadding(0, UiKit.dp(activity, 7), 0, UiKit.dp(activity, 7));
            row.addView(qTv);

            if (card.parseStatus == MistakeModels.ParseStatus.FAILED && card.parseError != null && !card.parseError.trim().isEmpty()) {
                TextView errTv = new TextView(activity);
                errTv.setText("解析失败：" + shorten(card.parseError.trim(), 90));
                errTv.setTextSize(11.5f);
                errTv.setTextColor(UiKit.ACCENT);
                errTv.setPadding(0, 0, 0, UiKit.dp(activity, 6));
                row.addView(errTv);
            }

            // 底部操作行：错因 + 归档/恢复 + 开始复习
            LinearLayout botRow = new LinearLayout(activity);
            botRow.setOrientation(HORIZONTAL);
            botRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView reasonTv = new TextView(activity);
            reasonTv.setText("错因：" + card.errorReason.getLabel());
            reasonTv.setTextSize(11.5f);
            reasonTv.setTextColor(UiKit.TEXT_MUTED);
            botRow.addView(reasonTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView archBtn = new TextView(activity);
            archBtn.setText(card.isArchived ? "恢复" : "归档");
            archBtn.setTextSize(12);
            archBtn.setTextColor(UiKit.TEXT_MUTED);
            archBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 8), UiKit.dp(activity, 4));
            archBtn.setOnClickListener(v -> {
                db.setCardArchived(card.id, !card.isArchived);
                refresh();
            });
            botRow.addView(archBtn);

            TextView revBtn = UiKit.chip(activity, "复习 ›", UiKit.ACCENT_SOFT, UiKit.ACCENT);
            revBtn.setTypeface(Typeface.DEFAULT_BOLD);
            revBtn.setOnClickListener(v -> openReviewDialog(card, targetRetention, modeLabel));
            botRow.addView(revBtn);
            row.addView(botRow);

            UiKit.attachPressAnim(row, 0.98f);
            row.setOnClickListener(v -> openReviewDialog(card, targetRetention, modeLabel));
            cardListBox.addView(row, rLp);
        }
    }

    private TextView buildParseStatusChip(MistakeModels.MistakeCard card) {
        if (card.parseStatus == MistakeModels.ParseStatus.PENDING || card.parseStatus == MistakeModels.ParseStatus.PARSING) {
            return UiKit.chip(activity, "解析中...", UiKit.WARN_SOFT, UiKit.WARN);
        }
        if (card.parseStatus == MistakeModels.ParseStatus.FAILED) {
            TextView retry = UiKit.chip(activity, "失败重试", UiKit.ACCENT_SOFT, UiKit.ACCENT);
            retry.setOnClickListener(v -> {
                Toast.makeText(activity, "正在重新解析…", Toast.LENGTH_SHORT).show();
                triggerBackgroundIngest(card);
            });
            return retry;
        }
        return UiKit.chip(activity, "就绪", UiKit.GOOD_SOFT, UiKit.GOOD);
    }

    private void openReviewDialog(MistakeModels.MistakeCard card, double targetRetention, String modeLabel) {
        activeReviewDialog = new MistakeReviewDialog(
            activity,
            card,
            db,
            fsrs,
            aiService,
            ubuntu,
            targetRetention,
            modeLabel,
            new MistakeReviewDialog.Listener() {
                @Override
                public void onReviewCommitted(MistakeModels.MistakeCard updatedCard) {
                    refresh();
                }

                @Override
                public void onDismissed() {
                    activeReviewDialog = null;
                }
            }
        );
        activeReviewDialog.show();
    }

    private void showExamGoalDialog(MistakeModels.ExamGoal existing) {
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(UiKit.SCRIM);
        overlay.setClickable(true);
        Runnable dismiss = () -> {
            decor.removeView(overlay);
            activeGoalDialogOverlay = null;
        };
        overlay.setOnClickListener(v -> dismiss.run());
        activeGoalDialogOverlay = overlay;

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(VERTICAL);
        sheet.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 20, UiKit.BORDER));
        sheet.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 18));
        sheet.setClickable(true);

        TextView t = new TextView(activity);
        t.setText(existing == null ? "新增考试目标" : "编辑考试目标");
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(UiKit.TEXT);
        t.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        sheet.addView(t);

        EditText nameEt = UiKit.input(activity, "考试名称（如：期中数学 / 考研数学一）");
        if (existing != null) nameEt.setText(existing.examName);
        sheet.addView(nameEt);

        EditText subEt = UiKit.input(activity, "学科（留空表示全部学科，如：数学）");
        if (existing != null) subEt.setText(existing.subject);
        LayoutParams sLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(activity, 8);
        sheet.addView(subEt, sLp);

        EditText daysEt = UiKit.input(activity, "距今多少天后考试（例如 14）");
        daysEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (existing != null) {
            long d = Math.max(1L, (existing.examDateMillis - System.currentTimeMillis()) / 86_400_000L);
            daysEt.setText(String.valueOf(d));
        } else {
            daysEt.setText("14");
        }
        sheet.addView(daysEt, sLp);

        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(HORIZONTAL);
        LayoutParams bLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(activity, 14);

        if (existing != null) {
            Button del = UiKit.secondaryButton(activity, "删除");
            del.setTextColor(UiKit.ACCENT);
            del.setOnClickListener(v -> {
                db.deleteExamGoal(existing.id);
                dismiss.run();
                refresh();
            });
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 0.8f);
            dlp.rightMargin = UiKit.dp(activity, 8);
            btns.addView(del, dlp);
        }

        Button cancel = UiKit.secondaryButton(activity, "取消");
        cancel.setOnClickListener(v -> dismiss.run());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f);
        clp.rightMargin = UiKit.dp(activity, 8);
        btns.addView(cancel, clp);

        Button save = UiKit.primaryButton(activity, "保存");
        save.setOnClickListener(v -> {
            String name = nameEt.getText().toString().trim();
            if (name.isEmpty()) {
                Toast.makeText(activity, "请输入考试名称", Toast.LENGTH_SHORT).show();
                return;
            }
            String sub = subEt.getText().toString().trim();
            int days = 14;
            try { days = Math.max(1, Integer.parseInt(daysEt.getText().toString().trim())); } catch (Exception ignored) {}
            long now = System.currentTimeMillis();
            long examDate = now + days * 86_400_000L;
            String id = existing != null ? existing.id : ("goal-" + UUID.randomUUID().toString().substring(0, 8));
            MistakeModels.ExamGoal goal = new MistakeModels.ExamGoal(id, sub, name, examDate, 0.85, now);
            db.upsertExamGoal(goal);
            selectedExamGoalId = id;
            dismiss.run();
            refresh();
        });
        btns.addView(save, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 40), 1f));
        sheet.addView(btns, bLp);

        FrameLayout.LayoutParams shLp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        shLp.gravity = Gravity.CENTER;
        shLp.setMargins(UiKit.dp(activity, 20), 0, UiKit.dp(activity, 20), 0);
        overlay.addView(sheet, shLp);
        decor.addView(overlay, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private static String formatMathPreview(String raw) {
        if (raw == null) return "";
        String s = KatexRendererView.sanitizeCorruptedLatex(raw)
            .replace("\r", " ").replace("\n", " ");
        s = s.replace("$$", " ").replace("$", "");
        s = s.replace("\\(", "").replace("\\)", "").replace("\\[", "").replace("\\]", "");
        // 迭代展开最多两层嵌套 \frac{a}{b}
        for (int pass = 0; pass < 2; pass++) {
            s = s.replaceAll("\\\\d?t?frac\\{([^{}]+)\\}\\{([^{}]+)\\}", "($1)/($2)");
        }
        s = s.replace("\\to", "→").replace("\\rightarrow", "→").replace("\\infty", "∞")
            .replace("\\le", "≤").replace("\\leq", "≤").replace("\\ge", "≥").replace("\\geq", "≥")
            .replace("\\ne", "≠").replace("\\neq", "≠").replace("\\pm", "±")
            .replace("\\times", "×").replace("\\cdot", "·").replace("\\div", "÷")
            .replace("\\pi", "π").replace("\\alpha", "α").replace("\\beta", "β").replace("\\theta", "θ")
            .replace("\\int", "∫").replace("\\sum", "∑").replace("\\sqrt", "√");
        s = s.replaceAll("\\\\(lim|sin|cos|tan|cot|ln|log|exp|max|min)", "$1");
        s = s.replaceAll("\\\\[a-zA-Z]+", " ");
        s = s.replace("lim_{", "lim(").replace("lim_", "lim");
        s = s.replace("^2", "²").replace("^3", "³").replace("^4", "⁴").replace("^n", "ⁿ").replace("^x", "ˣ");
        s = s.replace("{", "(").replace("}", ")");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String shorten(String s, int maxLen) {
        if (s == null) return "";
        String trimmed = s.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen) + "…";
    }
}
