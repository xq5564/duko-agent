package com.duko.app.mistake;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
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
import com.duko.app.UbuntuSandboxManager;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 错题 4 步主动回忆复习闭环弹窗：
 * Step 1: 遮蔽原题（仅展示题干 + 裁剪图示，支持渐进式 3 步提示）
 * Step 2: 主动回忆（可开关手写草稿板 SketchPadView + 文字思路输入）
 * Step 3: 对比反思（揭晓答案/解析、Hypercorrection 高自信纠偏横幅、查看完整原图、一键切变式验真 + 变式"题目有误/跳过"零惩罚）
 * Step 4: FSRS-5 四档评分（实时展示 previewIntervals 预测间隔并事务写库）
 */
public class MistakeReviewDialog {
    public interface Listener {
        void onReviewCommitted(MistakeModels.MistakeCard updatedCard);
        void onDismissed();
    }

    private final Activity activity;
    private final MistakeModels.MistakeCard card;
    private final MistakeDbHelper db;
    private final FsrsEngine fsrs;
    private final MistakeAiService aiService;
    private final UbuntuSandboxManager ubuntu;
    private final double targetRetention;
    private final String modeBadge;
    private final Listener listener;
    private final long openTimeMs = System.currentTimeMillis();

    private FrameLayout overlay;
    private FrameLayout photoOverlay;
    private KatexRendererView questionView;
    private KatexRendererView answerView;
    private KatexRendererView variantQuestionView;
    private KatexRendererView variantAnswerView;
    private LinearLayout hintListBox;
    private Button hintBtn;
    private LinearLayout step2Container;
    private LinearLayout sketchWrap;
    private SketchPadView sketchPad;
    private EditText recallNoteEt;
    private Button revealBtn;
    private LinearLayout step3Container;
    private LinearLayout variantPanel;
    private Button variantBtn;
    private TextView variantStatusTv;
    private LinearLayout step4Container;

    private int nextHintStep = 1;
    private boolean isRevealed = false;
    private boolean inVariantMode = false;
    private MistakeModels.MistakeVariant activeVariant = null;
    private boolean usedVariantSuccessfully = false;
    private String usedVariantId = null;

    public MistakeReviewDialog(
        Activity activity,
        MistakeModels.MistakeCard card,
        MistakeDbHelper db,
        FsrsEngine fsrs,
        MistakeAiService aiService,
        UbuntuSandboxManager ubuntu,
        double targetRetention,
        String modeBadge,
        Listener listener
    ) {
        this.activity = activity;
        this.card = card;
        this.db = db;
        this.fsrs = fsrs;
        this.aiService = aiService;
        this.ubuntu = ubuntu;
        this.targetRetention = targetRetention > 0.5 && targetRetention < 0.99 ? targetRetention : 0.90;
        this.modeBadge = modeBadge != null ? modeBadge : "常规穿插复习";
        this.listener = listener;
    }

    public boolean isShowing() {
        return overlay != null && overlay.getParent() != null;
    }

    public void dismiss() {
        if (photoOverlay != null && photoOverlay.getParent() != null) {
            ((FrameLayout) photoOverlay.getParent()).removeView(photoOverlay);
            photoOverlay = null;
            return;
        }
        destroyWebViews();
        if (overlay != null && overlay.getParent() != null) {
            ((FrameLayout) overlay.getParent()).removeView(overlay);
        }
        overlay = null;
        if (listener != null) listener.onDismissed();
    }

    private void destroyWebViews() {
        if (questionView != null) { questionView.destroyView(); questionView = null; }
        if (answerView != null) { answerView.destroyView(); answerView = null; }
        if (variantQuestionView != null) { variantQuestionView.destroyView(); variantQuestionView = null; }
        if (variantAnswerView != null) { variantAnswerView.destroyView(); variantAnswerView = null; }
    }

    public void show() {
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(Color.parseColor("#77000000"));
        overlay.setClickable(true);

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(UiKit.roundBg(activity, UiKit.BG, 22, UiKit.BORDER));
        sheet.setClickable(true);
        sheet.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 14));

        // 顶部栏
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView modeChip = UiKit.chip(activity, modeBadge, UiKit.ACCENT_SOFT, UiKit.ACCENT);
        modeChip.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(modeChip);

        TextView subChip = UiKit.chip(activity, card.subject, UiKit.SURFACE, UiKit.TEXT_SUB);
        subChip.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 12, UiKit.BORDER));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        scLp.leftMargin = UiKit.dp(activity, 6);
        topBar.addView(subChip, scLp);

        topBar.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView closeTv = new TextView(activity);
        closeTv.setText("×");
        closeTv.setTextSize(22);
        closeTv.setTextColor(UiKit.TEXT_SUB);
        closeTv.setPadding(UiKit.dp(activity, 10), 0, UiKit.dp(activity, 4), 0);
        closeTv.setOnClickListener(v -> dismiss());
        topBar.addView(closeTv);
        sheet.addView(topBar);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 16));

        buildStep1MaskedQuestion(body);
        buildStep2ActiveRecall(body);
        buildStep3CompareAndReflect(body);
        buildStep4FsrsRating(body);

        scroll.addView(body);
        sheet.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.90f)
        );
        sLp.gravity = Gravity.CENTER;
        sLp.setMargins(UiKit.dp(activity, 10), 0, UiKit.dp(activity, 10), 0);
        overlay.addView(sheet, sLp);
        decor.addView(overlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));
    }

    private void buildStep1MaskedQuestion(LinearLayout body) {
        LinearLayout cardBox = new LinearLayout(activity);
        cardBox.setOrientation(LinearLayout.VERTICAL);
        cardBox.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
        cardBox.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));

        TextView stepLabel = new TextView(activity);
        stepLabel.setText("Step 1 · 审题回忆（已遮蔽答案与解析）");
        stepLabel.setTextSize(12);
        stepLabel.setTypeface(Typeface.DEFAULT_BOLD);
        stepLabel.setTextColor(UiKit.ACCENT);
        cardBox.addView(stepLabel);

        if (card.knowledgeTags != null && !card.knowledgeTags.isEmpty()) {
            HorizontalScrollView tagScroll = new HorizontalScrollView(activity);
            tagScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout tagRow = new LinearLayout(activity);
            tagRow.setOrientation(LinearLayout.HORIZONTAL);
            for (String tag : card.knowledgeTags) {
                TextView t = UiKit.chip(activity, "#" + tag, UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                );
                lp.rightMargin = UiKit.dp(activity, 6);
                tagRow.addView(t, lp);
            }
            tagScroll.addView(tagRow);
            LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            tsLp.topMargin = UiKit.dp(activity, 6);
            cardBox.addView(tagScroll, tsLp);
        }

        questionView = new KatexRendererView(activity);
        questionView.setCardBackgroundColor(UiKit.SURFACE);
        String qText = (card.questionMd != null && !card.questionMd.trim().isEmpty())
            ? card.questionMd
            : "（正在等待文字解析，请参考上方裁剪题干图）";
        questionView.setContent(qText, card.questionImagePath);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        qLp.topMargin = UiKit.dp(activity, 8);
        cardBox.addView(questionView, qLp);

        hintListBox = new LinearLayout(activity);
        hintListBox.setOrientation(LinearLayout.VERTICAL);
        cardBox.addView(hintListBox);

        hintBtn = UiKit.secondaryButton(activity, "💡 让督可给一步提示 (1/3)");
        hintBtn.setOnClickListener(v -> requestNextHint());
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 38)
        );
        hLp.topMargin = UiKit.dp(activity, 10);
        cardBox.addView(hintBtn, hLp);

        body.addView(cardBox);
    }

    private void requestNextHint() {
        if (nextHintStep > 3) {
            Toast.makeText(activity, "已获取全部 3 步提示，试试自己推导吧", Toast.LENGTH_SHORT).show();
            return;
        }
        final int step = nextHintStep;
        hintBtn.setEnabled(false);
        hintBtn.setText("督可思考提示中...");
        aiService.requestStepHintAsync(card, step, new MistakeAiService.HintCallback() {
            @Override
            public void onSuccess(int stepIndex, String hintMd) {
                if (!isShowing()) return;
                KatexRendererView hintKv = new KatexRendererView(activity);
                hintKv.setCardBackgroundColor(UiKit.SURFACE_SOFT);
                hintKv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, UiKit.BORDER));
                hintKv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
                hintKv.setContent("**提示 " + stepIndex + "**：" + hintMd);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                );
                lp.topMargin = UiKit.dp(activity, 6);
                hintListBox.addView(hintKv, lp);

                nextHintStep = stepIndex + 1;
                if (nextHintStep <= 3) {
                    hintBtn.setEnabled(true);
                    hintBtn.setText("💡 让督可再给一步提示 (" + nextHintStep + "/3)");
                } else {
                    hintBtn.setEnabled(false);
                    hintBtn.setText("✓ 已展示全部 3 步提示");
                }
            }

            @Override
            public void onError(int stepIndex, String errorMessage) {
                if (!isShowing()) return;
                hintBtn.setEnabled(true);
                hintBtn.setText("💡 让督可给一步提示 (" + nextHintStep + "/3)");
                Toast.makeText(activity, "获取提示失败：" + errorMessage, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void buildStep2ActiveRecall(LinearLayout body) {
        step2Container = new LinearLayout(activity);
        step2Container.setOrientation(LinearLayout.VERTICAL);
        step2Container.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
        step2Container.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cLp.topMargin = UiKit.dp(activity, 10);

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(activity);
        label.setText("Step 2 · 主动回忆草稿");
        label.setTextSize(12);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(UiKit.TEXT_SUB);
        head.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView togglePadBtn = UiKit.chip(activity, "✏️ 展开草稿板", UiKit.SURFACE_SOFT, UiKit.ACCENT);
        head.addView(togglePadBtn);
        step2Container.addView(head);

        // 手写草稿板区域（默认折叠，一键展开）
        sketchWrap = new LinearLayout(activity);
        sketchWrap.setOrientation(LinearLayout.VERTICAL);
        sketchWrap.setVisibility(View.GONE);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        swLp.topMargin = UiKit.dp(activity, 8);

        LinearLayout padTools = new LinearLayout(activity);
        padTools.setOrientation(LinearLayout.HORIZONTAL);
        padTools.setGravity(Gravity.CENTER_VERTICAL);
        int[] inks = {UiKit.TEXT, SketchPadView.INK_CRIMSON, SketchPadView.INK_BLUE};
        String[] inkNames = {UiKit.isDark() ? "白" : "黑", "红", "蓝"};
        for (int i = 0; i < inks.length; i++) {
            final int col = inks[i];
            int fg = (i == 0 && UiKit.isDark()) ? UiKit.BG : Color.WHITE;
            TextView dot = UiKit.chip(activity, inkNames[i], col, fg);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            dLp.rightMargin = UiKit.dp(activity, 6);
            dot.setOnClickListener(v -> {
                if (sketchPad != null) sketchPad.setInkColor(col);
            });
            padTools.addView(dot, dLp);
        }
        padTools.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView undoTv = UiKit.chip(activity, "撤销", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        undoTv.setOnClickListener(v -> { if (sketchPad != null) sketchPad.undo(); });
        padTools.addView(undoTv);

        TextView clearTv = UiKit.chip(activity, "清空", UiKit.SURFACE_SOFT, UiKit.ACCENT);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        clLp.leftMargin = UiKit.dp(activity, 6);
        clearTv.setOnClickListener(v -> { if (sketchPad != null) sketchPad.clear(); });
        padTools.addView(clearTv, clLp);
        sketchWrap.addView(padTools);

        sketchPad = new SketchPadView(activity);
        sketchPad.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 170)
        );
        spLp.topMargin = UiKit.dp(activity, 6);
        sketchWrap.addView(sketchPad, spLp);
        step2Container.addView(sketchWrap, swLp);

        togglePadBtn.setOnClickListener(v -> {
            boolean show = sketchWrap.getVisibility() != View.VISIBLE;
            sketchWrap.setVisibility(show ? View.VISIBLE : View.GONE);
            togglePadBtn.setText(show ? "收起草稿板" : "✏️ 展开草稿板");
        });

        recallNoteEt = UiKit.input(activity, "可选：简写你的关键思路或最终答案...");
        recallNoteEt.setSingleLine(false);
        recallNoteEt.setMaxLines(3);
        LinearLayout.LayoutParams rnLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rnLp.topMargin = UiKit.dp(activity, 8);
        step2Container.addView(recallNoteEt, rnLp);

        revealBtn = UiKit.primaryButton(activity, "我想好了 · 揭晓解析");
        revealBtn.setOnClickListener(v -> revealAnswerAndRating());
        LinearLayout.LayoutParams rvLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42)
        );
        rvLp.topMargin = UiKit.dp(activity, 10);
        step2Container.addView(revealBtn, rvLp);

        body.addView(step2Container, cLp);
    }

    private void buildStep3CompareAndReflect(LinearLayout body) {
        step3Container = new LinearLayout(activity);
        step3Container.setOrientation(LinearLayout.VERTICAL);
        step3Container.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
        step3Container.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        step3Container.setVisibility(View.GONE);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cLp.topMargin = UiKit.dp(activity, 10);

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("Step 3 · 对比解析与反思");
        title.setTextSize(12);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.GOOD);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView reasonChip = UiKit.chip(activity, "原错因：" + card.errorReason.getLabel(), UiKit.ACCENT_SOFT, UiKit.ACCENT);
        head.addView(reasonChip);
        step3Container.addView(head);

        // Hypercorrection 高自信答错警示横幅
        if (card.hypercorrectionFlag) {
            TextView hyperBanner = new TextView(activity);
            hyperBanner.setText("⚠️ 当初高自信答错 · 重点对比误区（Hypercorrection）");
            hyperBanner.setTextSize(12.5f);
            hyperBanner.setTypeface(Typeface.DEFAULT_BOLD);
            hyperBanner.setTextColor(UiKit.ACCENT);
            hyperBanner.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, UiKit.ACCENT));
            hyperBanner.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
            LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            hbLp.topMargin = UiKit.dp(activity, 8);
            step3Container.addView(hyperBanner, hbLp);
        }

        if (card.myThought != null && !card.myThought.trim().isEmpty()) {
            TextView thoughtBox = new TextView(activity);
            thoughtBox.setText("💭 我当时的解题思路：\n" + card.myThought.trim());
            thoughtBox.setTextSize(12.5f);
            thoughtBox.setTextColor(UiKit.TEXT);
            thoughtBox.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, UiKit.BORDER));
            thoughtBox.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
            LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            tbLp.topMargin = UiKit.dp(activity, 8);
            step3Container.addView(thoughtBox, tbLp);
        }

        answerView = new KatexRendererView(activity);
        answerView.setCardBackgroundColor(UiKit.SURFACE);
        StringBuilder ansMd = new StringBuilder();
        if (card.answerMd != null && !card.answerMd.trim().isEmpty()) {
            ansMd.append("### 标准答案\n").append(card.answerMd.trim()).append("\n\n");
        }
        if (card.analysisMd != null && !card.analysisMd.trim().isEmpty()) {
            ansMd.append("### 深度解析\n").append(card.analysisMd.trim());
        }
        if (ansMd.length() == 0) {
            ansMd.append("暂无文字解析（可点击下方查看完整原图或重试 AI 解析）。");
        }
        answerView.setContent(ansMd.toString());
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        aLp.topMargin = UiKit.dp(activity, 8);
        step3Container.addView(answerView, aLp);

        // 操作栏：查看完整原图 + 一键切变式验真
        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        arLp.topMargin = UiKit.dp(activity, 10);

        if (card.sourceImagePath != null && !card.sourceImagePath.trim().isEmpty()) {
            Button srcBtn = UiKit.secondaryButton(activity, "🖼️ 查看原图");
            srcBtn.setOnClickListener(v -> showSourcePhotoPreview(card.sourceImagePath));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1f);
            sLp.rightMargin = UiKit.dp(activity, 8);
            actionRow.addView(srcBtn, sLp);
        }

        variantBtn = UiKit.secondaryButton(activity, "🔄 一键切变式验真");
        variantBtn.setTextColor(UiKit.ACCENT);
        variantBtn.setOnClickListener(v -> launchVariantVerification());
        actionRow.addView(variantBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1.3f));
        step3Container.addView(actionRow, arLp);

        variantStatusTv = new TextView(activity);
        variantStatusTv.setTextSize(12);
        variantStatusTv.setTextColor(UiKit.TEXT_SUB);
        variantStatusTv.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        variantStatusTv.setVisibility(View.GONE);
        step3Container.addView(variantStatusTv);

        // 变式验真面板（默认隐藏）
        variantPanel = new LinearLayout(activity);
        variantPanel.setOrientation(LinearLayout.VERTICAL);
        variantPanel.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 14, UiKit.ACCENT));
        variantPanel.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 12));
        variantPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        vpLp.topMargin = UiKit.dp(activity, 10);
        step3Container.addView(variantPanel, vpLp);

        body.addView(step3Container, cLp);
    }

    private void revealAnswerAndRating() {
        isRevealed = true;
        revealBtn.setVisibility(View.GONE);
        step3Container.setVisibility(View.VISIBLE);
        step4Container.setVisibility(View.VISIBLE);
    }

    private void launchVariantVerification() {
        if (inVariantMode && activeVariant != null) {
            variantPanel.setVisibility(variantPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            return;
        }
        // 优先加载本地缓存且未被举报的变式题
        List<MistakeModels.MistakeVariant> cached = db.listVariantsForCard(card.id);
        if (cached != null && !cached.isEmpty()) {
            showVariantInPanel(cached.get(0));
            return;
        }
        variantBtn.setEnabled(false);
        variantBtn.setText("变式生成与验算中...");
        variantStatusTv.setVisibility(View.VISIBLE);
        variantStatusTv.setText("正在生成同构变式题并进行独立防毒验算...");
        aiService.generateVariantAsync(card, ubuntu, new MistakeAiService.VariantCallback() {
            @Override
            public void onProgress(String stageMessage) {
                if (!isShowing()) return;
                variantStatusTv.setText(stageMessage);
            }

            @Override
            public void onSuccess(MistakeModels.MistakeVariant variant) {
                if (!isShowing()) return;
                variantBtn.setEnabled(true);
                variantBtn.setText("🔄 变式验真已就绪");
                variantStatusTv.setVisibility(View.GONE);
                showVariantInPanel(variant);
            }

            @Override
            public void onError(String errorMessage) {
                if (!isShowing()) return;
                variantBtn.setEnabled(true);
                variantBtn.setText("🔄 重试一键切变式验真");
                variantStatusTv.setText("生成失败：" + errorMessage);
                Toast.makeText(activity, "变式生成失败：" + errorMessage, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showVariantInPanel(MistakeModels.MistakeVariant variant) {
        this.activeVariant = variant;
        this.inVariantMode = true;
        this.usedVariantSuccessfully = true;
        this.usedVariantId = variant.id;
        db.markVariantUsed(variant.id);

        variantPanel.removeAllViews();
        variantPanel.setVisibility(View.VISIBLE);

        LinearLayout vHead = new LinearLayout(activity);
        vHead.setOrientation(LinearLayout.HORIZONTAL);
        vHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView vTitle = new TextView(activity);
        vTitle.setText("🧪 AI 同构变式验真");
        vTitle.setTextSize(13.5f);
        vTitle.setTypeface(Typeface.DEFAULT_BOLD);
        vTitle.setTextColor(UiKit.ACCENT);
        vHead.addView(vTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (variant.verifiedBySandbox) {
            TextView sbChip = UiKit.chip(activity, "✓ 沙箱验算通过", UiKit.GOOD_SOFT, UiKit.GOOD);
            vHead.addView(sbChip);
        }
        variantPanel.addView(vHead);

        if (variantQuestionView != null) variantQuestionView.destroyView();
        variantQuestionView = new KatexRendererView(activity);
        variantQuestionView.setCardBackgroundColor(UiKit.SURFACE_SOFT);
        variantQuestionView.setContent(variant.variantQuestionMd);
        LinearLayout.LayoutParams vqLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        vqLp.topMargin = UiKit.dp(activity, 8);
        variantPanel.addView(variantQuestionView, vqLp);

        if (variantAnswerView != null) variantAnswerView.destroyView();
        variantAnswerView = new KatexRendererView(activity);
        variantAnswerView.setCardBackgroundColor(UiKit.SURFACE_SOFT);
        String vAns = "**变式答案**：" + variant.variantAnswerMd + "\n\n**变式解析**：" + variant.variantAnalysisMd;
        variantAnswerView.setContent(vAns);
        variantAnswerView.setVisibility(View.GONE);
        LinearLayout.LayoutParams vaLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        vaLp.topMargin = UiKit.dp(activity, 8);
        variantPanel.addView(variantAnswerView, vaLp);

        LinearLayout vBtns = new LinearLayout(activity);
        vBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        vbLp.topMargin = UiKit.dp(activity, 10);

        Button showVAnsBtn = UiKit.primaryButton(activity, "揭晓变式答案");
        showVAnsBtn.setOnClickListener(v -> {
            variantAnswerView.setVisibility(View.VISIBLE);
            showVAnsBtn.setVisibility(View.GONE);
        });
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1.2f);
        b1Lp.rightMargin = UiKit.dp(activity, 8);
        vBtns.addView(showVAnsBtn, b1Lp);

        // 题目有误/跳过：标记为已举报，退出变式模式，绝不惩罚原题 FSRS 状态！
        Button reportBtn = UiKit.secondaryButton(activity, "题目有误/跳过");
        reportBtn.setTextColor(UiKit.TEXT_SUB);
        reportBtn.setOnClickListener(v -> {
            db.markVariantReported(variant.id);
            inVariantMode = false;
            activeVariant = null;
            usedVariantSuccessfully = false;
            usedVariantId = null;
            variantPanel.setVisibility(View.GONE);
            variantBtn.setText("🔄 重新生成变式验真");
            Toast.makeText(activity, "已标记变式有误并跳过（不影响原题记忆曲线）", Toast.LENGTH_SHORT).show();
        });
        vBtns.addView(reportBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1f));
        variantPanel.addView(vBtns, vbLp);
    }

    private void buildStep4FsrsRating(LinearLayout body) {
        step4Container = new LinearLayout(activity);
        step4Container.setOrientation(LinearLayout.VERTICAL);
        step4Container.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.BORDER));
        step4Container.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 14));
        step4Container.setVisibility(View.GONE);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cLp.topMargin = UiKit.dp(activity, 10);

        TextView label = new TextView(activity);
        label.setText("Step 4 · FSRS-5 记忆掌握评分（预测下次复习间隔）");
        label.setTextSize(12);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(UiKit.TEXT_SUB);
        label.setPadding(0, 0, 0, UiKit.dp(activity, 10));
        step4Container.addView(label);

        long now = System.currentTimeMillis();
        Map<MistakeModels.Rating, FsrsEngine.IntervalPreview> previews = fsrs.previewIntervals(card, now, targetRetention);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        MistakeModels.Rating[] ratings = {
            MistakeModels.Rating.AGAIN,
            MistakeModels.Rating.HARD,
            MistakeModels.Rating.GOOD,
            MistakeModels.Rating.EASY
        };
        String[] titles = {"Again\n忘了", "Hard\n勉强", "Good\n掌握", "Easy\n秒杀"};
        int[] bgColors = {
            UiKit.ACCENT_SOFT,
            UiKit.WARN_SOFT,
            UiKit.GOOD_SOFT,
            UiKit.INFO_SOFT
        };
        int[] txtColors = {
            UiKit.ACCENT,
            UiKit.WARN,
            UiKit.GOOD,
            UiKit.INFO
        };

        for (int i = 0; i < ratings.length; i++) {
            final MistakeModels.Rating r = ratings[i];
            FsrsEngine.IntervalPreview prev = previews.get(r);
            String ivLabel = prev != null ? prev.label : "-";

            LinearLayout btn = new LinearLayout(activity);
            btn.setOrientation(LinearLayout.VERTICAL);
            btn.setGravity(Gravity.CENTER);
            btn.setBackground(UiKit.interactiveBg(activity, bgColors[i], 12, 0, false));
            btn.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 10), UiKit.dp(activity, 4), UiKit.dp(activity, 10));
            UiKit.attachPressAnim(btn, 0.92f);

            TextView t1 = new TextView(activity);
            t1.setText(titles[i]);
            t1.setGravity(Gravity.CENTER);
            t1.setTextSize(12);
            t1.setTypeface(Typeface.DEFAULT_BOLD);
            t1.setTextColor(txtColors[i]);
            btn.addView(t1);

            TextView t2 = new TextView(activity);
            t2.setText(ivLabel);
            t2.setGravity(Gravity.CENTER);
            t2.setTextSize(11);
            t2.setTextColor(UiKit.TEXT_SUB);
            t2.setPadding(0, UiKit.dp(activity, 4), 0, 0);
            btn.addView(t2);

            btn.setOnClickListener(v -> commitRating(r));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < ratings.length - 1) lp.rightMargin = UiKit.dp(activity, 6);
            row.addView(btn, lp);
        }
        step4Container.addView(row);
        body.addView(step4Container, cLp);
    }

    private void commitRating(MistakeModels.Rating rating) {
        long now = System.currentTimeMillis();
        long durationMs = Math.max(0L, now - openTimeMs);
        FsrsEngine.ReviewResult res = fsrs.review(
            card,
            rating,
            now,
            targetRetention,
            usedVariantSuccessfully,
            usedVariantId,
            durationMs
        );
        db.updateCardFsrsAndInsertLog(res.updatedCard, res.reviewLog);
        Toast.makeText(
            activity,
            String.format(Locale.US, "已记录「%s」· 下次复习：%s", rating.getLabel(), res.intervalLabel),
            Toast.LENGTH_SHORT
        ).show();
        destroyWebViews();
        if (overlay != null && overlay.getParent() != null) {
            ((FrameLayout) overlay.getParent()).removeView(overlay);
        }
        overlay = null;
        if (listener != null) {
            listener.onReviewCommitted(res.updatedCard);
        }
    }

    private void showSourcePhotoPreview(String sourcePath) {
        java.util.List<Bitmap> bmps = new java.util.ArrayList<>();
        if (sourcePath != null) {
            for (String seg : sourcePath.split("\\|")) {
                String p = seg.trim();
                if (!p.isEmpty()) {
                    Bitmap b = ImageCropHelper.loadScaledBitmap(p, 1600);
                    if (b != null) bmps.add(b);
                }
            }
        }
        if (bmps.isEmpty()) {
            Toast.makeText(activity, "原图文件不存在或无法读取", Toast.LENGTH_SHORT).show();
            return;
        }
        FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
        photoOverlay = new FrameLayout(activity);
        photoOverlay.setBackgroundColor(Color.parseColor("#DD000000"));
        photoOverlay.setClickable(true);
        Runnable closePreview = () -> {
            if (photoOverlay != null && photoOverlay.getParent() != null) {
                ((FrameLayout) photoOverlay.getParent()).removeView(photoOverlay);
            }
            photoOverlay = null;
        };
        photoOverlay.setOnClickListener(v -> closePreview.run());

        ScrollView sv = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 56), UiKit.dp(activity, 16), UiKit.dp(activity, 56));
        box.setOnClickListener(v -> closePreview.run());
        for (Bitmap b : bmps) {
            ImageView iv = new ImageView(activity);
            iv.setImageBitmap(b);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setOnClickListener(v -> closePreview.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.bottomMargin = UiKit.dp(activity, 12);
            box.addView(iv, lp);
        }
        sv.addView(box);
        photoOverlay.addView(sv, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        TextView tip = new TextView(activity);
        tip.setText("点击任意处关闭原图");
        tip.setTextColor(Color.WHITE);
        tip.setTextSize(13);
        tip.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        );
        tLp.gravity = Gravity.BOTTOM;
        tLp.bottomMargin = UiKit.dp(activity, 24);
        photoOverlay.addView(tip, tLp);

        decor.addView(photoOverlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));
    }
}
