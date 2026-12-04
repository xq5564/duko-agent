package com.duko.app.mistake;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.duko.app.UiKit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 错题极速录入弹窗（~3 秒极速闭环）：
 * - 支持拍照 / 相册选图 / 手动输入题干兜底
 * - 内置可拖拽 RectF 框选裁剪器，仅框选干净题干区域，彻底隔绝手写红笔答案剧透
 * - 一键选择错因（ErrorReason）、初始自信度（Confidence，选高自信自动标记 Hypercorrection）、学科与考试目标
 * - 立即以 PENDING 状态落库并回调触发后台 MistakeAiService.ingestAsync
 */
public class MistakeCaptureDialog {
    public interface Host {
        void onRequestCameraCapture();
        void onRequestGalleryPick();
        void onCardSaved(MistakeModels.MistakeCard pendingCard);
    }

    private final Activity activity;
    private final MistakeDbHelper db;
    private final Host host;
    private final List<MistakeModels.ExamGoal> examGoals;

    private FrameLayout overlay;
    private Button camBtn;
    private Button galBtn;
    private HorizontalScrollView thumbScroll;
    private LinearLayout thumbRow;
    private CropPreviewView cropView;
    private TextView cropHintTv;
    private EditText manualQuestionEt;
    private EditText myThoughtEt;
    private LinearLayout subjectRow;
    private LinearLayout reasonRow;
    private LinearLayout confidenceRow;
    private LinearLayout goalRow;
    private TextView hyperBannerTv;

    private final List<Bitmap> pickedBitmaps = new ArrayList<>();
    private final List<RectF> pickedCropRects = new ArrayList<>();
    private int activePhotoIndex = 0;
    private String selectedSubject = "自动归类";
    private MistakeModels.ErrorReason selectedReason = MistakeModels.ErrorReason.CONCEPT_GAP;
    private MistakeModels.Confidence selectedConfidence = MistakeModels.Confidence.MEDIUM;
    private String selectedGoalId = null;

    private static final String PREF_NAME = "duko_mistake_prefs";
    private static final String KEY_CUSTOM_SUBJECTS = "custom_subjects";
    private static final String[] DEFAULT_SUBJECTS = {"自动归类", "数学", "物理", "英语", "化学", "计算机", "其他"};
    private final List<String> subjectOptions = new ArrayList<>();

    public MistakeCaptureDialog(Activity activity, MistakeDbHelper db, Host host) {
        this.activity = activity;
        this.db = db;
        this.host = host;
        this.examGoals = db.listExamGoals();
        if (!examGoals.isEmpty()) {
            this.selectedGoalId = examGoals.get(0).id;
        }
        loadSubjectOptions();
    }

    private void loadSubjectOptions() {
        subjectOptions.clear();
        LinkedHashSet<String> set = new LinkedHashSet<>(Arrays.asList(DEFAULT_SUBJECTS));
        SharedPreferences sp = activity.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        Set<String> custom = sp.getStringSet(KEY_CUSTOM_SUBJECTS, null);
        if (custom != null) {
            for (String s : custom) {
                if (s != null && !s.trim().isEmpty()) set.add(s.trim());
            }
        }
        subjectOptions.addAll(set);
    }

    private void saveCustomSubject(String name) {
        String clean = name != null ? name.trim() : "";
        if (clean.isEmpty()) return;
        SharedPreferences sp = activity.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        LinkedHashSet<String> next = new LinkedHashSet<>();
        Set<String> old = sp.getStringSet(KEY_CUSTOM_SUBJECTS, null);
        if (old != null) next.addAll(old);
        next.add(clean);
        sp.edit().putStringSet(KEY_CUSTOM_SUBJECTS, next).apply();
        if (!subjectOptions.contains(clean)) {
            subjectOptions.add(clean);
        }
        selectedSubject = clean;
        renderSubjectChips();
    }

    public boolean isShowing() {
        return overlay != null && overlay.getParent() != null;
    }

    public void dismiss() {
        if (overlay != null && overlay.getParent() != null) {
            ((FrameLayout) overlay.getParent()).removeView(overlay);
        }
        overlay = null;
    }

    public void setPickedBitmap(Bitmap bitmap) {
        addPickedBitmap(bitmap);
    }

    public void addPickedBitmap(Bitmap bitmap) {
        if (bitmap == null) return;
        saveCurrentCropRect();
        pickedBitmaps.add(bitmap);
        pickedCropRects.add(new RectF(0.05f, 0.05f, 0.95f, 0.95f));
        activePhotoIndex = pickedBitmaps.size() - 1;
        refreshPhotoPreviewUi();
    }

    public void addPickedBitmaps(List<Bitmap> bitmaps) {
        if (bitmaps == null || bitmaps.isEmpty()) return;
        saveCurrentCropRect();
        for (Bitmap bmp : bitmaps) {
            if (bmp != null) {
                pickedBitmaps.add(bmp);
                pickedCropRects.add(new RectF(0.05f, 0.05f, 0.95f, 0.95f));
            }
        }
        if (!pickedBitmaps.isEmpty()) {
            activePhotoIndex = pickedBitmaps.size() - 1;
        }
        refreshPhotoPreviewUi();
    }

    private void saveCurrentCropRect() {
        if (cropView != null && activePhotoIndex >= 0 && activePhotoIndex < pickedCropRects.size()
            && !pickedBitmaps.isEmpty()) {
            pickedCropRects.set(activePhotoIndex, cropView.getNormalizedCropRect());
        }
    }

    private void refreshPhotoPreviewUi() {
        int count = pickedBitmaps.size();
        if (camBtn != null) {
            camBtn.setText(count > 0 ? "📷 继续拍照 (" + count + ")" : "📷 拍照录题");
        }
        if (galBtn != null) {
            galBtn.setText(count > 0 ? "🖼️ 相册多选 (" + count + ")" : "🖼️ 相册多选");
        }
        if (count == 0) {
            if (thumbScroll != null) thumbScroll.setVisibility(View.GONE);
            if (cropHintTv != null) cropHintTv.setVisibility(View.GONE);
            if (cropView != null) cropView.setVisibility(View.GONE);
            return;
        }
        if (activePhotoIndex >= count) activePhotoIndex = count - 1;
        if (thumbScroll != null && thumbRow != null) {
            thumbScroll.setVisibility(View.VISIBLE);
            thumbRow.removeAllViews();
            for (int i = 0; i < count; i++) {
                final int idx = i;
                boolean sel = (i == activePhotoIndex);
                FrameLayout cell = new FrameLayout(activity);
                cell.setPadding(UiKit.dp(activity, 2), UiKit.dp(activity, 2), UiKit.dp(activity, 2), UiKit.dp(activity, 2));
                cell.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, sel ? UiKit.ACCENT : UiKit.BORDER));

                ImageView iv = new ImageView(activity);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(pickedBitmaps.get(i));
                iv.setOnClickListener(v -> {
                    saveCurrentCropRect();
                    activePhotoIndex = idx;
                    refreshPhotoPreviewUi();
                });
                cell.addView(iv, new FrameLayout.LayoutParams(UiKit.dp(activity, 56), UiKit.dp(activity, 56)));

                TextView del = new TextView(activity);
                del.setText("×");
                del.setTextSize(11);
                del.setTextColor(Color.WHITE);
                del.setGravity(Gravity.CENTER);
                del.setBackground(UiKit.roundBg(activity, Color.parseColor("#CCCF3E31"), 9, 0));
                del.setOnClickListener(v -> {
                    pickedBitmaps.remove(idx);
                    pickedCropRects.remove(idx);
                    if (activePhotoIndex >= pickedBitmaps.size()) {
                        activePhotoIndex = Math.max(0, pickedBitmaps.size() - 1);
                    }
                    refreshPhotoPreviewUi();
                });
                FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(UiKit.dp(activity, 18), UiKit.dp(activity, 18));
                dLp.gravity = Gravity.TOP | Gravity.END;
                cell.addView(del, dLp);

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                );
                cLp.rightMargin = UiKit.dp(activity, 8);
                thumbRow.addView(cell, cLp);
            }
        }
        if (cropHintTv != null) {
            cropHintTv.setText(count > 1
                ? "已选 " + count + " 张照片（点击缩略图切换），拖动红框仅框选干净题干"
                : "拖动红框四角：仅框选「干净题干」，避开红笔订正与答案防剧透");
            cropHintTv.setVisibility(View.VISIBLE);
        }
        if (cropView != null) {
            cropView.setImageBitmap(pickedBitmaps.get(activePhotoIndex));
            cropView.setVisibility(View.VISIBLE);
        }
    }

    public void show() {
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(Color.parseColor("#66000000"));
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismiss());

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 22, UiKit.BORDER));
        sheet.setClickable(true);
        sheet.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 16));

        // 顶部标题栏
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = new TextView(activity);
        titleTv.setText("拍错题 · 极速录入");
        titleTv.setTextSize(18);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(UiKit.TEXT);
        topBar.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeTv = new TextView(activity);
        closeTv.setText("×");
        closeTv.setTextSize(22);
        closeTv.setTextColor(UiKit.TEXT_SUB);
        closeTv.setPadding(UiKit.dp(activity, 10), 0, UiKit.dp(activity, 4), 0);
        closeTv.setOnClickListener(v -> dismiss());
        topBar.addView(closeTv);
        sheet.addView(topBar);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 10));

        // 拍照 / 相册按钮行（支持连续多张拍照与相册多选）
        LinearLayout photoRow = new LinearLayout(activity);
        photoRow.setOrientation(LinearLayout.HORIZONTAL);
        camBtn = UiKit.primaryButton(activity, "📷 拍照录题");
        camBtn.setOnClickListener(v -> {
            if (host != null) host.onRequestCameraCapture();
        });
        galBtn = UiKit.secondaryButton(activity, "🖼️ 相册多选");
        galBtn.setOnClickListener(v -> {
            if (host != null) host.onRequestGalleryPick();
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f);
        p1.rightMargin = UiKit.dp(activity, 8);
        photoRow.addView(camBtn, p1);
        photoRow.addView(galBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f));
        body.addView(photoRow);

        // 多图缩略图切换条
        thumbScroll = new HorizontalScrollView(activity);
        thumbScroll.setHorizontalScrollBarEnabled(false);
        thumbScroll.setVisibility(View.GONE);
        thumbRow = new LinearLayout(activity);
        thumbRow.setOrientation(LinearLayout.HORIZONTAL);
        thumbScroll.addView(thumbRow);
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        tsLp.topMargin = UiKit.dp(activity, 8);
        body.addView(thumbScroll, tsLp);

        // 可拖拽题干框选区
        cropHintTv = new TextView(activity);
        cropHintTv.setText("拖动红框四角：仅框选「干净题干」，避开红笔订正与答案防剧透");
        cropHintTv.setTextSize(12);
        cropHintTv.setTextColor(UiKit.ACCENT);
        cropHintTv.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 6));
        cropHintTv.setVisibility(View.GONE);
        body.addView(cropHintTv);

        cropView = new CropPreviewView(activity);
        cropView.setVisibility(View.GONE);
        LinearLayout.LayoutParams cropLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 210)
        );
        cropLp.bottomMargin = UiKit.dp(activity, 8);
        body.addView(cropView, cropLp);

        // 手动文本输入兜底
        body.addView(sectionLabel("题干文字（拍照可留空，AI 后台自动识别；也可直接手动输入）"));
        manualQuestionEt = UiKit.input(activity, "可选：直接输入或补充题目文字 / 公式（支持 $x^2$）...");
        manualQuestionEt.setMinLines(2);
        manualQuestionEt.setMaxLines(4);
        manualQuestionEt.setGravity(Gravity.TOP | Gravity.START);
        body.addView(manualQuestionEt);

        // 学科选择
        body.addView(sectionLabel("学科"));
        HorizontalScrollView subScroll = new HorizontalScrollView(activity);
        subScroll.setHorizontalScrollBarEnabled(false);
        subjectRow = new LinearLayout(activity);
        subjectRow.setOrientation(LinearLayout.HORIZONTAL);
        subScroll.addView(subjectRow);
        body.addView(subScroll);
        renderSubjectChips();

        // 错因 1-tap 选择
        body.addView(sectionLabel("错因标签（1-tap）"));
        HorizontalScrollView reasonScroll = new HorizontalScrollView(activity);
        reasonScroll.setHorizontalScrollBarEnabled(false);
        reasonRow = new LinearLayout(activity);
        reasonRow.setOrientation(LinearLayout.HORIZONTAL);
        reasonScroll.addView(reasonRow);
        body.addView(reasonScroll);
        renderReasonChips();

        // 初始自信度 1-tap 选择
        body.addView(sectionLabel("做题时的自信度（Hypercorrection 检测）"));
        confidenceRow = new LinearLayout(activity);
        confidenceRow.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(confidenceRow);

        hyperBannerTv = new TextView(activity);
        hyperBannerTv.setText("⚡ 高自信答错：已自动开启 Hypercorrection 强化，首次复习间隔缩短以彻底纠偏");
        hyperBannerTv.setTextSize(12);
        hyperBannerTv.setTextColor(UiKit.ACCENT);
        hyperBannerTv.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, UiKit.ACCENT));
        hyperBannerTv.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 10), UiKit.dp(activity, 7));
        LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        hbLp.topMargin = UiKit.dp(activity, 8);
        body.addView(hyperBannerTv, hbLp);
        renderConfidenceChips();

        // 我当时的解题思路文本框
        body.addView(sectionLabel("我当时的解题思路（可选）"));
        myThoughtEt = UiKit.input(activity, "记录当时卡在哪一步、误用了什么公式或想法，AI 将精准定位你的思维误区...");
        myThoughtEt.setMinLines(2);
        myThoughtEt.setMaxLines(4);
        myThoughtEt.setGravity(Gravity.TOP | Gravity.START);
        body.addView(myThoughtEt);

        // 可选考试目标
        if (!examGoals.isEmpty()) {
            body.addView(sectionLabel("关联考试目标（可选）"));
            HorizontalScrollView goalScroll = new HorizontalScrollView(activity);
            goalScroll.setHorizontalScrollBarEnabled(false);
            goalRow = new LinearLayout(activity);
            goalRow.setOrientation(LinearLayout.HORIZONTAL);
            goalScroll.addView(goalRow);
            body.addView(goalScroll);
            renderGoalChips();
        }

        scroll.addView(body);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        );
        sheet.addView(scroll, scLp);

        // 底部保存按钮
        Button saveBtn = UiKit.primaryButton(activity, "⚡ 立即保存并后台 AI 解析");
        saveBtn.setOnClickListener(v -> handleSave());
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 44)
        );
        svLp.topMargin = UiKit.dp(activity, 8);
        sheet.addView(saveBtn, svLp);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.86f)
        );
        sLp.gravity = Gravity.CENTER;
        sLp.setMargins(UiKit.dp(activity, 14), 0, UiKit.dp(activity, 14), 0);
        overlay.addView(sheet, sLp);
        decor.addView(overlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));
    }

    private TextView sectionLabel(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(UiKit.TEXT_SUB);
        tv.setPadding(0, UiKit.dp(activity, 12), 0, UiKit.dp(activity, 6));
        return tv;
    }

    private void renderSubjectChips() {
        subjectRow.removeAllViews();
        for (String sub : subjectOptions) {
            boolean sel = sub.equals(selectedSubject);
            TextView c = makeSelectableChip(sub, sel);
            c.setOnClickListener(v -> {
                selectedSubject = sub;
                renderSubjectChips();
            });
            subjectRow.addView(c);
        }
        TextView addBtn = UiKit.chip(activity, "+ 自定义", UiKit.SURFACE_SOFT, UiKit.ACCENT);
        addBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.ACCENT));
        addBtn.setTypeface(Typeface.DEFAULT_BOLD);
        addBtn.setOnClickListener(v -> showAddCustomSubjectDialog());
        subjectRow.addView(addBtn);
    }

    private void showAddCustomSubjectDialog() {
        EditText et = UiKit.input(activity, "例如：高等数学 / 数据结构 / 考研政治");
        et.setSingleLine(true);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12), UiKit.dp(activity, 20), UiKit.dp(activity, 4));
        box.addView(et);
        new AlertDialog.Builder(activity)
            .setTitle("添加自定义学科")
            .setView(box)
            .setPositiveButton("确定", (d, w) -> {
                String name = et.getText().toString().trim();
                if (!name.isEmpty()) {
                    saveCustomSubject(name);
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void renderReasonChips() {
        reasonRow.removeAllViews();
        for (MistakeModels.ErrorReason r : MistakeModels.ErrorReason.values()) {
            boolean sel = (r == selectedReason);
            TextView c = makeSelectableChip(r.getLabel(), sel);
            c.setOnClickListener(v -> {
                selectedReason = r;
                renderReasonChips();
            });
            reasonRow.addView(c);
        }
    }

    private void renderConfidenceChips() {
        confidenceRow.removeAllViews();
        MistakeModels.Confidence[] vals = MistakeModels.Confidence.values();
        for (int i = 0; i < vals.length; i++) {
            final MistakeModels.Confidence conf = vals[i];
            boolean sel = (conf == selectedConfidence);
            TextView c = UiKit.chip(
                activity,
                conf.getLabel(),
                sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT,
                sel ? UiKit.ACCENT : UiKit.TEXT_SUB
            );
            c.setBackground(UiKit.roundBg(
                activity,
                sel ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT,
                12,
                sel ? UiKit.ACCENT : UiKit.BORDER
            ));
            c.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            c.setOnClickListener(v -> {
                selectedConfidence = conf;
                renderConfidenceChips();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < vals.length - 1) lp.rightMargin = UiKit.dp(activity, 8);
            confidenceRow.addView(c, lp);
        }
        hyperBannerTv.setVisibility(selectedConfidence == MistakeModels.Confidence.HIGH ? View.VISIBLE : View.GONE);
    }

    private void renderGoalChips() {
        if (goalRow == null) return;
        goalRow.removeAllViews();
        TextView noneChip = makeSelectableChip("暂不关联", selectedGoalId == null);
        noneChip.setOnClickListener(v -> {
            selectedGoalId = null;
            renderGoalChips();
        });
        goalRow.addView(noneChip);

        for (MistakeModels.ExamGoal g : examGoals) {
            boolean sel = g.id.equals(selectedGoalId);
            TextView c = makeSelectableChip(g.examName + " (" + g.subject + ")", sel);
            c.setOnClickListener(v -> {
                selectedGoalId = g.id;
                renderGoalChips();
            });
            goalRow.addView(c);
        }
    }

    private TextView makeSelectableChip(String label, boolean selected) {
        TextView tv = UiKit.chip(
            activity,
            label,
            selected ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT,
            selected ? UiKit.ACCENT : UiKit.TEXT_SUB
        );
        tv.setBackground(UiKit.roundBg(
            activity,
            selected ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT,
            12,
            selected ? UiKit.ACCENT : UiKit.BORDER
        ));
        tv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.rightMargin = UiKit.dp(activity, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void handleSave() {
        String manualText = manualQuestionEt != null ? manualQuestionEt.getText().toString().trim() : "";
        if (pickedBitmaps.isEmpty() && manualText.isEmpty()) {
            Toast.makeText(activity, "请先拍照/选图，或输入题目文字", Toast.LENGTH_SHORT).show();
            return;
        }
        saveCurrentCropRect();

        String cardId = "mc-" + UUID.randomUUID().toString().substring(0, 8);
        StringBuilder sourcePaths = new StringBuilder();
        StringBuilder questionImgPaths = new StringBuilder();
        try {
            for (int i = 0; i < pickedBitmaps.size(); i++) {
                String suffixId = (i == 0) ? cardId : (cardId + "_" + i);
                Bitmap bmp = pickedBitmaps.get(i);
                RectF rect = (i < pickedCropRects.size()) ? pickedCropRects.get(i) : new RectF(0f, 0f, 1f, 1f);
                String sp = ImageCropHelper.saveSourceBitmap(activity, suffixId, bmp);
                String qp = ImageCropHelper.cropAndSaveQuestion(activity, suffixId, bmp, rect);
                if (sourcePaths.length() > 0) sourcePaths.append("|");
                sourcePaths.append(sp);
                if (questionImgPaths.length() > 0) questionImgPaths.append("|");
                questionImgPaths.append(qp);
            }
        } catch (Exception e) {
            Toast.makeText(activity, "保存图片失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            return;
        }
        String sourcePath = sourcePaths.toString();
        String questionImgPath = questionImgPaths.toString();

        long now = System.currentTimeMillis();
        String myThought = myThoughtEt != null ? myThoughtEt.getText().toString().trim() : "";
        MistakeModels.MistakeCard pending = MistakeModels.MistakeCard.createPending(
            cardId,
            selectedGoalId,
            selectedSubject,
            manualText,
            questionImgPath,
            sourcePath,
            selectedReason,
            selectedConfidence,
            now
        ).toBuilder().myThought(myThought).build();
        db.insertCard(pending);
        dismiss();
        Toast.makeText(activity, "已极速保存，督可正在后台解析题干与解析…", Toast.LENGTH_SHORT).show();
        if (host != null) {
            host.onCardSaved(pending);
        }
    }

    /**
     * 轻量级可拖拽 RectF 框选裁剪视图：支持拖动 4 个角点或整体平移裁剪框。
     */
    private static final class CropPreviewView extends View {
        private Bitmap bitmap;
        private final RectF imageBounds = new RectF();
        private final RectF cropRect = new RectF();
        private final Paint shadePaint = new Paint();
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int dragMode = 0; // 0=none, 1=TL, 2=TR, 3=BL, 4=BR, 5=MOVE
        private float lastX, lastY;
        private final float handleRadius;

        CropPreviewView(android.content.Context ctx) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            handleRadius = 16f * d;
            shadePaint.setColor(Color.parseColor("#66000000"));
            borderPaint.setColor(UiKit.ACCENT);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(2.2f * d);
            handlePaint.setColor(UiKit.ACCENT);
            handlePaint.setStyle(Paint.Style.FILL);
            setBackground(UiKit.roundBg(ctx, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        }

        void setImageBitmap(Bitmap bmp) {
            this.bitmap = bmp;
            computeBounds();
            invalidate();
        }

        RectF getNormalizedCropRect() {
            if (imageBounds.width() <= 1f || imageBounds.height() <= 1f) {
                return new RectF(0f, 0f, 1f, 1f);
            }
            float l = clamp((cropRect.left - imageBounds.left) / imageBounds.width(), 0f, 1f);
            float t = clamp((cropRect.top - imageBounds.top) / imageBounds.height(), 0f, 1f);
            float r = clamp((cropRect.right - imageBounds.left) / imageBounds.width(), 0f, 1f);
            float b = clamp((cropRect.bottom - imageBounds.top) / imageBounds.height(), 0f, 1f);
            if (r - l < 0.05f || b - t < 0.05f) return new RectF(0f, 0f, 1f, 1f);
            return new RectF(l, t, r, b);
        }

        private void computeBounds() {
            if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
            float vw = getWidth();
            float vh = getHeight();
            float bw = bitmap.getWidth();
            float bh = bitmap.getHeight();
            float scale = Math.min(vw / bw, vh / bh);
            float dw = bw * scale;
            float dh = bh * scale;
            float left = (vw - dw) / 2f;
            float top = (vh - dh) / 2f;
            imageBounds.set(left, top, left + dw, top + dh);
            // 默认框选上半/核心 80% 题干区
            cropRect.set(
                left + dw * 0.06f,
                top + dh * 0.06f,
                left + dw * 0.94f,
                top + dh * 0.80f
            );
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            computeBounds();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap == null) return;
            if (imageBounds.isEmpty()) computeBounds();
            canvas.drawBitmap(bitmap, null, imageBounds, null);

            // 遮罩外部区域
            canvas.drawRect(imageBounds.left, imageBounds.top, imageBounds.right, cropRect.top, shadePaint);
            canvas.drawRect(imageBounds.left, cropRect.bottom, imageBounds.right, imageBounds.bottom, shadePaint);
            canvas.drawRect(imageBounds.left, cropRect.top, cropRect.left, cropRect.bottom, shadePaint);
            canvas.drawRect(cropRect.right, cropRect.top, imageBounds.right, cropRect.bottom, shadePaint);

            canvas.drawRect(cropRect, borderPaint);
            float r = handleRadius * 0.42f;
            canvas.drawCircle(cropRect.left, cropRect.top, r, handlePaint);
            canvas.drawCircle(cropRect.right, cropRect.top, r, handlePaint);
            canvas.drawCircle(cropRect.left, cropRect.bottom, r, handlePaint);
            canvas.drawCircle(cropRect.right, cropRect.bottom, r, handlePaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (bitmap == null) return false;
            float x = e.getX();
            float y = e.getY();
            ViewParent p = getParent();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (p != null) p.requestDisallowInterceptTouchEvent(true);
                    dragMode = hitTest(x, y);
                    lastX = x;
                    lastY = y;
                    return dragMode != 0;
                case MotionEvent.ACTION_MOVE:
                    float dx = x - lastX;
                    float dy = y - lastY;
                    lastX = x;
                    lastY = y;
                    applyDrag(dx, dy);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (p != null) p.requestDisallowInterceptTouchEvent(false);
                    dragMode = 0;
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        private int hitTest(float x, float y) {
            if (dist(x, y, cropRect.left, cropRect.top) <= handleRadius) return 1;
            if (dist(x, y, cropRect.right, cropRect.top) <= handleRadius) return 2;
            if (dist(x, y, cropRect.left, cropRect.bottom) <= handleRadius) return 3;
            if (dist(x, y, cropRect.right, cropRect.bottom) <= handleRadius) return 4;
            if (cropRect.contains(x, y)) return 5;
            return 0;
        }

        private void applyDrag(float dx, float dy) {
            float minSize = handleRadius * 2f;
            if (dragMode == 1) {
                cropRect.left = clamp(cropRect.left + dx, imageBounds.left, cropRect.right - minSize);
                cropRect.top = clamp(cropRect.top + dy, imageBounds.top, cropRect.bottom - minSize);
            } else if (dragMode == 2) {
                cropRect.right = clamp(cropRect.right + dx, cropRect.left + minSize, imageBounds.right);
                cropRect.top = clamp(cropRect.top + dy, imageBounds.top, cropRect.bottom - minSize);
            } else if (dragMode == 3) {
                cropRect.left = clamp(cropRect.left + dx, imageBounds.left, cropRect.right - minSize);
                cropRect.bottom = clamp(cropRect.bottom + dy, cropRect.top + minSize, imageBounds.bottom);
            } else if (dragMode == 4) {
                cropRect.right = clamp(cropRect.right + dx, cropRect.left + minSize, imageBounds.right);
                cropRect.bottom = clamp(cropRect.bottom + dy, cropRect.top + minSize, imageBounds.bottom);
            } else if (dragMode == 5) {
                float w = cropRect.width();
                float h = cropRect.height();
                float nl = clamp(cropRect.left + dx, imageBounds.left, imageBounds.right - w);
                float nt = clamp(cropRect.top + dy, imageBounds.top, imageBounds.bottom - h);
                cropRect.set(nl, nt, nl + w, nt + h);
            }
        }

        private static float dist(float x1, float y1, float x2, float y2) {
            float dx = x1 - x2, dy = y1 - y2;
            return (float) Math.sqrt(dx * dx + dy * dy);
        }

        private static float clamp(float v, float min, float max) {
            return Math.max(min, Math.min(max, v));
        }
    }
}
