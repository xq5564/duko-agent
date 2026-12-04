package com.duko.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import com.duko.app.mistake.ImageCropHelper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ChatTabView extends FrameLayout {
    public static final int REQ_VOICE = 3101;
    public static final int REQ_PICK_IMAGE = 3102;
    public static final int REQ_CAMERA = 3103;
    public static final int REQ_PICK_FILE = 3104;

    private final Activity activity;
    private final DukoApi api;
    private final LocalStore store;
    private final LocalAgentEngine agentEngine;
    private final Runnable onLocalDataChanged;
    private final ScrollView scrollView;
    private final LinearLayout msgList;
    private final EditText inputEt;
    private final TextView attachmentChip;
    private final LinearLayout quoteBar;
    private final TextView quotePreviewTv;
    private final HorizontalScrollView modeStripScroll;
    private final TextView modelPill;
    private final TextView webSearchPill;
    private final TextView envPill;
    private final TextView thinkBtn;
    private final TextView actionCircleBtn;
    private final TextView topEnvBadge;

    private String pendingAttachment = "";
    private String pendingQuoteText = "";
    private String pendingImageDataUrl = null;
    private String pendingSavedFilePath = null;
    private Bitmap pendingThumbBitmap = null;
    private DukoFileProvider.CameraOutput pendingCameraOutput = null;
    private String lastUserPrompt = "";
    private boolean isSending = false;
    private LocalAgentEngine.RunHandle activeStream = null;
    private FrameLayout activeSheetOverlay = null;
    private FrameLayout activeDrawerOverlay = null;

    public ChatTabView(Activity activity, DukoApi api, LocalStore store, LocalAgentEngine agentEngine, Runnable onLocalDataChanged) {
        super(activity);
        this.activity = activity;
        this.api = api;
        this.store = store;
        this.agentEngine = agentEngine;
        this.onLocalDataChanged = onLocalDataChanged;
        setBackgroundColor(UiKit.BG);

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        addView(container, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 顶部栏：左上角侧边栏按钮 + 居中悬浮「督可」角色胶囊（已避让状态栏与挖孔安全区）
        FrameLayout topWrap = new FrameLayout(activity);
        topWrap.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 8), UiKit.dp(activity, 12), UiKit.dp(activity, 8));
        container.addView(topWrap, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView menuBtn = new TextView(activity);
        menuBtn.setText("☰");
        menuBtn.setTextSize(17);
        menuBtn.setTypeface(Typeface.DEFAULT_BOLD);
        menuBtn.setTextColor(UiKit.TEXT);
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE, 20, UiKit.BORDER, false));
        menuBtn.setElevation(UiKit.dp(activity, 2));
        UiKit.attachPressAnim(menuBtn, 0.90f);
        menuBtn.setOnClickListener(v -> showSessionsDrawer());
        FrameLayout.LayoutParams menuLp = new FrameLayout.LayoutParams(UiKit.dp(activity, 40), UiKit.dp(activity, 40));
        menuLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        topWrap.addView(menuBtn, menuLp);

        LinearLayout pill = new LinearLayout(activity);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 24, UiKit.BORDER));
        pill.setElevation(UiKit.dp(activity, 2));
        pill.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 5), UiKit.dp(activity, 12), UiKit.dp(activity, 5));

        ImageView avatar = new ImageView(activity);
        avatar.setImageResource(R.drawable.mascot_bot_avatar);
        pill.addView(avatar, new LinearLayout.LayoutParams(UiKit.dp(activity, 30), UiKit.dp(activity, 30)));

        TextView nameTv = new TextView(activity);
        nameTv.setText("督可");
        nameTv.setTextSize(15);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setTextColor(UiKit.TEXT);
        nameTv.setPadding(UiKit.dp(activity, 8), 0, UiKit.dp(activity, 8), 0);
        pill.addView(nameTv);

        topEnvBadge = UiKit.chip(activity, "", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        topEnvBadge.setOnClickListener(v -> showEnvAndControlDialog());
        pill.addView(topEnvBadge);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.CENTER;
        topWrap.addView(pill, pillLp);

        // 消息流
        scrollView = new ScrollView(activity);
        scrollView.setFillViewport(true);
        msgList = new LinearLayout(activity);
        msgList.setOrientation(LinearLayout.VERTICAL);
        msgList.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 6), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        scrollView.addView(msgList);
        container.addView(scrollView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // 快捷模式胶囊条（独立全宽排布在输入框上方：模型 / 联网 / 环境 / 思考，彻底避免窄屏截断）
        modeStripScroll = new HorizontalScrollView(activity);
        modeStripScroll.setHorizontalScrollBarEnabled(false);
        modeStripScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        modeStripScroll.setHorizontalFadingEdgeEnabled(true);
        modeStripScroll.setFadingEdgeLength(UiKit.dp(activity, 14));
        LinearLayout modeStrip = new LinearLayout(activity);
        modeStrip.setOrientation(LinearLayout.HORIZONTAL);
        modeStrip.setGravity(Gravity.CENTER_VERTICAL);
        modeStrip.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 2), UiKit.dp(activity, 12), UiKit.dp(activity, 2));

        modelPill = new TextView(activity);
        modelPill.setTextSize(11.5f);
        modelPill.setTextColor(UiKit.TEXT);
        modelPill.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE, 14, UiKit.BORDER, false));
        modelPill.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5), UiKit.dp(activity, 10), UiKit.dp(activity, 5));
        modelPill.setSingleLine(true);
        modelPill.setMaxWidth(UiKit.dp(activity, 128));
        modelPill.setEllipsize(TextUtils.TruncateAt.END);
        UiKit.attachPressAnim(modelPill, 0.93f);
        modelPill.setOnClickListener(v -> showModelPickerDialog());
        modeStrip.addView(modelPill);

        webSearchPill = new TextView(activity);
        webSearchPill.setTextSize(11.5f);
        webSearchPill.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 5), UiKit.dp(activity, 10), UiKit.dp(activity, 5));
        webSearchPill.setSingleLine(true);
        UiKit.attachPressAnim(webSearchPill, 0.93f);
        webSearchPill.setOnClickListener(v -> {
            boolean next = !api.isWebSearchEnabled();
            api.setWebSearchEnabled(next);
            updateWebSearchPill();
            UiKit.pulsePop(webSearchPill, true);
            Toast.makeText(activity, next ? "已开启联网搜索" : "已关闭联网搜索", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        webLp.leftMargin = UiKit.dp(activity, 6);
        modeStrip.addView(webSearchPill, webLp);

        envPill = new TextView(activity);
        envPill.setTextSize(11.5f);
        envPill.setTextColor(UiKit.TEXT_SUB);
        envPill.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE, 14, UiKit.BORDER, false));
        envPill.setPadding(UiKit.dp(activity, 9), UiKit.dp(activity, 5), UiKit.dp(activity, 9), UiKit.dp(activity, 5));
        envPill.setSingleLine(true);
        UiKit.attachPressAnim(envPill, 0.93f);
        envPill.setOnClickListener(v -> showEnvAndControlDialog());
        LinearLayout.LayoutParams envLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        envLp.leftMargin = UiKit.dp(activity, 6);
        modeStrip.addView(envPill, envLp);

        thinkBtn = new TextView(activity);
        thinkBtn.setTextSize(11.5f);
        thinkBtn.setTextColor(UiKit.TEXT_SUB);
        thinkBtn.setGravity(Gravity.CENTER);
        thinkBtn.setSingleLine(true);
        thinkBtn.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE, 14, UiKit.BORDER, false));
        thinkBtn.setPadding(UiKit.dp(activity, 9), UiKit.dp(activity, 5), UiKit.dp(activity, 9), UiKit.dp(activity, 5));
        UiKit.attachPressAnim(thinkBtn, 0.93f);
        thinkBtn.setOnClickListener(v -> showThinkingDialog());
        LinearLayout.LayoutParams thinkLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        thinkLp.leftMargin = UiKit.dp(activity, 6);
        modeStrip.addView(thinkBtn, thinkLp);

        modeStripScroll.addView(modeStrip, new FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL
        ));
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        msLp.topMargin = UiKit.dp(activity, 2);
        msLp.bottomMargin = UiKit.dp(activity, 6);
        container.addView(modeStripScroll, msLp);

        // 底部纯白圆角输入卡片（+ 附件 | 输入框 | 全屏 | 语音·发·■，多行输入自动向上扩展）
        LinearLayout composer = new LinearLayout(activity);
        composer.setOrientation(LinearLayout.VERTICAL);
        composer.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 22, UiKit.BORDER));
        composer.setElevation(UiKit.dp(activity, 4));
        composer.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 8), UiKit.dp(activity, 10), UiKit.dp(activity, 8));
        LinearLayout.LayoutParams compLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        compLp.setMargins(UiKit.dp(activity, 12), 0, UiKit.dp(activity, 12), UiKit.dp(activity, 8));

        // 附件预览芯片
        attachmentChip = UiKit.chip(activity, "", UiKit.ACCENT_SOFT, UiKit.ACCENT);
        attachmentChip.setVisibility(View.GONE);
        attachmentChip.setOnClickListener(v -> {
            pendingAttachment = "";
            attachmentChip.setVisibility(View.GONE);
        });
        LinearLayout.LayoutParams attLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        attLp.bottomMargin = UiKit.dp(activity, 6);
        composer.addView(attachmentChip, attLp);

        // 追问引用条（长按消息点击「追问」后显示）
        quoteBar = new LinearLayout(activity);
        quoteBar.setOrientation(LinearLayout.HORIZONTAL);
        quoteBar.setGravity(Gravity.CENTER_VERTICAL);
        quoteBar.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        quoteBar.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 6), UiKit.dp(activity, 8), UiKit.dp(activity, 6));
        quoteBar.setVisibility(View.GONE);

        quotePreviewTv = new TextView(activity);
        quotePreviewTv.setTextSize(12.5f);
        quotePreviewTv.setTextColor(UiKit.TEXT_SUB);
        quotePreviewTv.setSingleLine(true);
        quotePreviewTv.setEllipsize(TextUtils.TruncateAt.END);
        quoteBar.addView(quotePreviewTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView quoteClearBtn = new TextView(activity);
        quoteClearBtn.setText("✕");
        quoteClearBtn.setTextSize(13f);
        quoteClearBtn.setTextColor(UiKit.TEXT_MUTED);
        quoteClearBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 2), UiKit.dp(activity, 4), UiKit.dp(activity, 2));
        quoteClearBtn.setOnClickListener(v -> clearPendingQuote());
        quoteBar.addView(quoteClearBtn);

        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        qLp.bottomMargin = UiKit.dp(activity, 6);
        composer.addView(quoteBar, qLp);

        // 输入行：左侧 + 附件按钮，中间自适应多行输入框，右侧全屏按钮与 语音/发送/停止 按钮
        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.BOTTOM);

        TextView plusBtn = new TextView(activity);
        plusBtn.setText("+");
        plusBtn.setTextSize(18);
        plusBtn.setTextColor(UiKit.TEXT);
        plusBtn.setGravity(Gravity.CENTER);
        plusBtn.setBackground(UiKit.interactiveBg(activity, UiKit.SURFACE_SOFT, 16, UiKit.BORDER, false));
        LinearLayout.LayoutParams plusLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 32), UiKit.dp(activity, 32));
        plusLp.rightMargin = UiKit.dp(activity, 6);
        UiKit.attachPressAnim(plusBtn, 0.88f);
        plusBtn.setOnClickListener(v -> showAttachDialog());
        inputRow.addView(plusBtn, plusLp);

        inputEt = new EditText(activity);
        inputEt.setHint("请输入您的问题...");
        inputEt.setHintTextColor(UiKit.TEXT_MUTED);
        inputEt.setTextColor(UiKit.TEXT);
        inputEt.setTextSize(15);
        inputEt.setBackground(null);
        inputEt.setMaxLines(4);
        inputEt.setMinHeight(UiKit.dp(activity, 32));
        inputEt.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        inputEt.setPadding(UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));
        inputRow.addView(inputEt, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView fullBtn = new TextView(activity);
        fullBtn.setText("⛶");
        fullBtn.setTextSize(16.5f);
        fullBtn.setTextColor(UiKit.TEXT_MUTED);
        fullBtn.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams fullLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 30), UiKit.dp(activity, 32));
        fullLp.rightMargin = UiKit.dp(activity, 2);
        UiKit.attachPressAnim(fullBtn, 0.88f);
        fullBtn.setOnClickListener(v -> openFullscreenInput());
        inputRow.addView(fullBtn, fullLp);

        actionCircleBtn = new TextView(activity);
        actionCircleBtn.setGravity(Gravity.CENTER);
        actionCircleBtn.setTextSize(12);
        actionCircleBtn.setSingleLine(true);
        actionCircleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 44), UiKit.dp(activity, 32));
        actLp.leftMargin = UiKit.dp(activity, 2);
        UiKit.attachPressAnim(actionCircleBtn, 0.90f);
        actionCircleBtn.setOnClickListener(v -> {
            if (isSending) {
                if (activeStream != null) activeStream.cancel();
                activeStream = null;
                isSending = false;
                updateActionBtn();
                Toast.makeText(activity, "已停止生成", Toast.LENGTH_SHORT).show();
                return;
            }
            String txt = inputEt.getText().toString().trim();
            if (txt.isEmpty() && pendingAttachment.isEmpty()) {
                startVoiceInput();
            } else {
                sendMessage(txt);
            }
        });
        inputRow.addView(actionCircleBtn, actLp);

        composer.addView(inputRow, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        container.addView(composer, compLp);

        inputEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateActionBtn(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        refresh();
        maybeRunFirstGreeting();
    }

    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    public void scrollToBottom() {
        scrollView.post(() -> {
            View child = scrollView.getChildAt(0);
            if (child != null) {
                int targetY = Math.max(0, child.getBottom() - scrollView.getHeight() + scrollView.getPaddingBottom());
                scrollView.scrollTo(0, targetY);
            }
        });
    }

    private void scrollToBottomIfNear() {
        View child = scrollView.getChildAt(0);
        if (child == null) return;
        int targetY = Math.max(0, child.getBottom() - scrollView.getHeight() + scrollView.getPaddingBottom());
        if (targetY - scrollView.getScrollY() < UiKit.dp(activity, 180)) {
            scrollView.scrollTo(0, targetY);
        }
    }

    private int lastActionBtnMode = -1;

    private void updateActionBtn() {
        boolean hasText = !inputEt.getText().toString().trim().isEmpty() || !pendingAttachment.isEmpty();
        int mode = isSending ? 2 : (hasText ? 1 : 0);
        if (isSending) {
            actionCircleBtn.setText("■");
            actionCircleBtn.setTextColor(UiKit.isDark() ? UiKit.BG : Color.WHITE);
            actionCircleBtn.setBackground(UiKit.interactiveBg(activity, UiKit.TEXT, 18, 0, !UiKit.isDark()));
        } else if (hasText) {
            actionCircleBtn.setText("发");
            actionCircleBtn.setTextColor(Color.WHITE);
            actionCircleBtn.setBackground(UiKit.interactiveBg(activity, UiKit.ACCENT, 18, 0, true));
        } else {
            actionCircleBtn.setText("语音");
            actionCircleBtn.setTextColor(UiKit.ACCENT);
            actionCircleBtn.setBackground(UiKit.interactiveBg(activity, UiKit.ACCENT_SOFT, 18, 0, false));
        }
        if (lastActionBtnMode != -1 && lastActionBtnMode != mode) {
            UiKit.pulsePop(actionCircleBtn, false);
        }
        lastActionBtnMode = mode;
    }

    private void updateWebSearchPill() {
        boolean on = api.isWebSearchEnabled();
        webSearchPill.setText(on ? "● 联网" : "联网");
        webSearchPill.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        webSearchPill.setTextColor(on ? UiKit.ACCENT : UiKit.TEXT_SUB);
        webSearchPill.setBackground(UiKit.interactiveBg(
            activity,
            on ? UiKit.ACCENT_SOFT : UiKit.SURFACE,
            14,
            on ? UiKit.ACCENT_BORDER : UiKit.BORDER,
            false
        ));
    }

    public void refresh() {
        JSONArray saved = api.getSavedModels();
        String m = saved.length() == 0 ? "未配置模型" : api.getAiModel();
        if (m.isEmpty()) m = "未配置模型";
        if (m.length() > 18) m = m.substring(0, 18) + "…";
        modelPill.setText(m + "▾");
        updateWebSearchPill();
        boolean geekMode = api.isGeekMode();
        envPill.setText(envLabel(api.getEnvironment()) + "▾");
        envPill.setVisibility(geekMode ? View.VISIBLE : View.GONE);
        topEnvBadge.setText(envLabel(api.getEnvironment()) + " · " + controlLabel(api.getControlMode()));
        topEnvBadge.setVisibility(geekMode ? View.VISIBLE : View.GONE);
        String thinkLv = api.getThinkingLevel();
        boolean thinkOn = thinkLv != null && !thinkLv.isEmpty() && !"off".equalsIgnoreCase(thinkLv);
        thinkBtn.setText("思:" + thinkLabel(thinkLv));
        thinkBtn.setTypeface(thinkOn ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        thinkBtn.setTextColor(thinkOn ? UiKit.ACCENT : UiKit.TEXT_SUB);
        thinkBtn.setBackground(UiKit.interactiveBg(
            activity,
            thinkOn ? UiKit.ACCENT_SOFT : UiKit.SURFACE,
            14,
            thinkOn ? UiKit.ACCENT_BORDER : UiKit.BORDER,
            false
        ));
        modeStripScroll.post(() -> modeStripScroll.scrollTo(0, 0));
        updateActionBtn();

        renderMessages(store.listChatMessages(40));
    }

    public void sendPromptFromExternal(String prompt) {
        if (prompt == null || prompt.trim().isEmpty() || isSending) return;
        sendMessage(prompt.trim());
    }

    public boolean dismissSheetIfOpen() {
        if (dismissDrawerIfOpen()) {
            return true;
        }
        if (activeSheetOverlay != null) {
            FrameLayout closing = activeSheetOverlay;
            activeSheetOverlay = null;
            View child = closing.getChildCount() > 0 ? closing.getChildAt(0) : null;
            if (child != null) {
                child.animate().translationY(UiKit.dp(activity, 260)).setDuration(160).start();
            }
            closing.animate().alpha(0f).setDuration(160).withEndAction(() -> removeView(closing)).start();
            return true;
        }
        return false;
    }

    private boolean dismissDrawerIfOpen() {
        if (activeDrawerOverlay != null) {
            FrameLayout closing = activeDrawerOverlay;
            activeDrawerOverlay = null;
            View drawer = closing.getChildCount() > 0 ? closing.getChildAt(0) : null;
            if (drawer != null) {
                drawer.animate().translationX(-UiKit.dp(activity, 310)).setDuration(180).start();
            }
            closing.animate().alpha(0f).setDuration(180).withEndAction(() -> removeView(closing)).start();
            return true;
        }
        return false;
    }

    /**
     * 左侧滑出会话侧边栏：显示所有会话（标题为会话摘要）、支持新建会话、切换与删除
     */
    private void showSessionsDrawer() {
        dismissSheetIfOpen();
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(UiKit.SCRIM);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismissDrawerIfOpen());

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int drawerW = Math.min(UiKit.dp(activity, 300), (int) (screenW * 0.80f));

        LinearLayout drawer = new LinearLayout(activity);
        drawer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable dbg = new GradientDrawable();
        dbg.setColor(UiKit.BG);
        float r = UiKit.dp(activity, 20);
        dbg.setCornerRadii(new float[]{0, 0, r, r, r, r, 0, 0});
        drawer.setBackground(dbg);
        drawer.setElevation(UiKit.dp(activity, 12));
        drawer.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 18), UiKit.dp(activity, 16), UiKit.dp(activity, 16));
        drawer.setClickable(true);

        // 顶部标题与关闭按钮
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = new TextView(activity);
        titleTv.setText("会话历史");
        titleTv.setTextSize(17);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(UiKit.TEXT);
        head.addView(titleTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(activity);
        closeBtn.setText("×");
        closeBtn.setTextSize(22);
        closeBtn.setTextColor(UiKit.TEXT_MUTED);
        closeBtn.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 2), UiKit.dp(activity, 4), UiKit.dp(activity, 2));
        closeBtn.setOnClickListener(v -> dismissDrawerIfOpen());
        head.addView(closeBtn);
        drawer.addView(head, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 醒目「＋ 新建会话」主按钮
        Button newBtn = UiKit.primaryButton(activity, "＋  新建会话");
        newBtn.setOnClickListener(v -> {
            if (isSending && activeStream != null) {
                activeStream.cancel();
                isSending = false;
                activeStream = null;
            }
            store.createSession();
            dismissDrawerIfOpen();
            refresh();
        });
        LinearLayout.LayoutParams newLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 44));
        newLp.topMargin = UiKit.dp(activity, 14);
        newLp.bottomMargin = UiKit.dp(activity, 14);
        drawer.addView(newBtn, newLp);

        // 会话列表容器
        ScrollView listScroll = new ScrollView(activity);
        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listBox);
        drawer.addView(listScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        Runnable populateList = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                String activeId = store.getActiveSessionId();
                JSONArray sessions = store.listSessions();
                for (int i = 0; i < sessions.length(); i++) {
                    JSONObject s = sessions.optJSONObject(i);
                    if (s == null) continue;
                    String sid = s.optString("id");
                    String title = s.optString("title", LocalStore.DEFAULT_SESSION_TITLE);
                    int count = s.optInt("msg_count", 0);
                    long updatedAt = s.optLong("updated_at", 0L);
                    boolean active = sid.equals(activeId);

                    LinearLayout row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(UiKit.roundBg(
                        activity,
                        active ? UiKit.ACCENT_SOFT : UiKit.SURFACE,
                        14,
                        active ? UiKit.ACCENT : UiKit.BORDER
                    ));
                    row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 11), UiKit.dp(activity, 8), UiKit.dp(activity, 11));
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = UiKit.dp(activity, 8);

                    LinearLayout textCol = new LinearLayout(activity);
                    textCol.setOrientation(LinearLayout.VERTICAL);

                    TextView tTv = new TextView(activity);
                    tTv.setText(title);
                    tTv.setTextSize(14);
                    tTv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    tTv.setTextColor(active ? UiKit.ACCENT : UiKit.TEXT);
                    tTv.setSingleLine(true);
                    tTv.setEllipsize(TextUtils.TruncateAt.END);
                    textCol.addView(tTv);

                    TextView subTv = new TextView(activity);
                    subTv.setText((count > 0 ? (count + " 条消息") : "暂无消息") + " · " + formatSessionTime(updatedAt));
                    subTv.setTextSize(11.5f);
                    subTv.setTextColor(UiKit.TEXT_MUTED);
                    subTv.setPadding(0, UiKit.dp(activity, 3), 0, 0);
                    textCol.addView(subTv);

                    row.addView(textCol, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

                    // 删除单个会话按钮
                    TextView delBtn = new TextView(activity);
                    delBtn.setText("×");
                    delBtn.setTextSize(17);
                    delBtn.setTextColor(UiKit.TEXT_MUTED);
                    delBtn.setGravity(Gravity.CENTER);
                    delBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 6), UiKit.dp(activity, 4));
                    delBtn.setOnClickListener(v -> {
                        if (active && isSending && activeStream != null) {
                            activeStream.cancel();
                            isSending = false;
                            activeStream = null;
                        }
                        store.deleteSession(sid);
                        this.run();
                        refresh();
                    });
                    row.addView(delBtn);

                    row.setOnClickListener(v -> {
                        if (!active) {
                            if (isSending && activeStream != null) {
                                activeStream.cancel();
                                isSending = false;
                                activeStream = null;
                            }
                            store.switchSession(sid);
                            refresh();
                        }
                        dismissDrawerIfOpen();
                    });
                    listBox.addView(row, rLp);
                }
            }
        };
        populateList.run();

        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(drawerW, LayoutParams.MATCH_PARENT);
        dLp.gravity = Gravity.START;
        overlay.addView(drawer, dLp);

        activeDrawerOverlay = overlay;
        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        overlay.setAlpha(0f);
        drawer.setTranslationX(-drawerW);
        overlay.animate().alpha(1f).setDuration(200).start();
        drawer.animate().translationX(0f).setDuration(220).start();
    }

    private String formatSessionTime(long ts) {
        if (ts <= 0) return "";
        long diff = Math.max(0L, System.currentTimeMillis() - ts);
        long min = diff / 60_000L;
        if (min < 1) return "刚刚";
        if (min < 60) return min + "分钟前";
        long hrs = min / 60L;
        if (hrs < 24) return hrs + "小时前";
        long days = hrs / 24L;
        if (days < 7) return days + "天前";
        return new java.text.SimpleDateFormat("MM-dd", Locale.getDefault()).format(new java.util.Date(ts));
    }

    /**
     * 每次问答结束或首次问候后，展示 3 个单独占一行的可点击建议选项按钮
     */
    private void addSuggestionButtons(LinearLayout parent, List<String> suggestions) {
        if (parent == null || suggestions == null || suggestions.isEmpty()) return;
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        wLp.topMargin = UiKit.dp(activity, 8);
        wLp.bottomMargin = UiKit.dp(activity, 6);

        int count = Math.min(3, suggestions.size());
        for (int i = 0; i < count; i++) {
            final String sug = suggestions.get(i).trim();
            if (sug.isEmpty()) continue;

            LinearLayout btnRow = new LinearLayout(activity);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            btnRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 14, UiKit.BORDER));
            btnRow.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 11), UiKit.dp(activity, 12), UiKit.dp(activity, 11));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            if (i < count - 1) bLp.bottomMargin = UiKit.dp(activity, 7);

            TextView tv = new TextView(activity);
            tv.setText(sug);
            tv.setTextSize(13.5f);
            tv.setTextColor(UiKit.TEXT);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            btnRow.addView(tv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView arrow = new TextView(activity);
            arrow.setText("›");
            arrow.setTextSize(16);
            arrow.setTextColor(UiKit.ACCENT);
            arrow.setPadding(UiKit.dp(activity, 8), 0, 0, 0);
            btnRow.addView(arrow);

            btnRow.setOnClickListener(v -> {
                if (!isSending) {
                    sendMessage(sug);
                }
            });
            wrap.addView(btnRow, bLp);
        }
        parent.addView(wrap, wLp);
    }

    /**
     * 首次引导完成后主动发送问候语 + 自我介绍 + 读取日历/短信摘要写入记忆 + 3 条建议按钮
     */
    private void maybeRunFirstGreeting() {
        if (!api.isPendingFirstGreeting()) return;
        api.setPendingFirstGreeting(false);

        String rawName = api.getDisplayName();
        String userName = (rawName == null || rawName.trim().isEmpty() || "督客用户".equals(rawName.trim()))
            ? "朋友" : rawName.trim();

        String msg1 = "你好呀，" + userName + "！我是督可，你的专属智能个人助理，很高兴认识你！";
        String msg2 = "工作和生活中的大小事都可以交给我——我会主动跟进你的日程安排、重要提醒和专注计划，也会慢慢记住你的习惯，帮你把每一天都打理得井井有条。";

        store.addChatMessage("assistant", msg1);
        store.addChatMessage("assistant", msg2);

        // 气泡 1、气泡 2 错峰柔和弹出，还原自然对话节奏
        uiHandler.postDelayed(() -> {
            renderAssistantRichMessage(msgList, msg1);
            scrollToBottom();
        }, 180);

        uiHandler.postDelayed(() -> {
            renderAssistantRichMessage(msgList, msg2);
            scrollToBottom();
        }, 620);

        // 后台主动读取本地日历日程与短信 -> 提炼摘要写入记忆 -> 发出第 3 条消息 + 3 个建议按钮
        new Thread(() -> {
            DeviceContextReader.DeviceDigest digest = DeviceContextReader.readLocalDigest(activity);
            agentEngine.summarizeDeviceDigestAsync(digest, userName, (summaryMsg, suggestions) -> {
                store.addChatMessage("assistant", summaryMsg);
                uiHandler.postDelayed(() -> {
                    renderAssistantRichMessage(msgList, summaryMsg);
                    addSuggestionButtons(msgList, suggestions);
                    onLocalDataChanged.run();
                    scrollToBottom();
                }, 1100);
            });
        }).start();
    }

    /**
     * 底部平滑抬起抽屉列表（替代居中 AlertDialog 弹窗）
     */
    private void showBottomSheet(String title, View bodyView) {
        dismissSheetIfOpen();
        FrameLayout overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(UiKit.SCRIM);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismissSheetIfOpen());

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(UiKit.SURFACE);
        float r = UiKit.dp(activity, 22);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        sheet.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 10), UiKit.dp(activity, 18), UiKit.dp(activity, 20));
        sheet.setClickable(true);

        // 顶部拖拽指示条
        View handle = new View(activity);
        handle.setBackground(UiKit.roundBg(activity, UiKit.BORDER, 4, 0));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 40), UiKit.dp(activity, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = UiKit.dp(activity, 12);
        sheet.addView(handle, hLp);

        LinearLayout headRow = new LinearLayout(activity);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = new TextView(activity);
        titleTv.setText(title);
        titleTv.setTextSize(16);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(UiKit.TEXT);
        headRow.addView(titleTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeTv = new TextView(activity);
        closeTv.setText("关闭");
        closeTv.setTextSize(13);
        closeTv.setTextColor(UiKit.TEXT_MUTED);
        closeTv.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 4), UiKit.dp(activity, 4));
        closeTv.setOnClickListener(v -> dismissSheetIfOpen());
        headRow.addView(closeTv);
        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hrLp.bottomMargin = UiKit.dp(activity, 12);
        sheet.addView(headRow, hrLp);

        ScrollView sc = new ScrollView(activity);
        sc.addView(bodyView);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sheet.addView(sc, scLp);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.gravity = Gravity.BOTTOM;
        overlay.addView(sheet, sLp);

        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        activeSheetOverlay = overlay;

        sheet.setTranslationY(UiKit.dp(activity, 260));
        sheet.animate().translationY(0).setDuration(200).start();
    }

    private void openFullscreenInput() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText bigEt = UiKit.input(activity, "在此输入完整问题或长段背景资料...");
        bigEt.setText(inputEt.getText().toString());
        bigEt.setMinLines(7);
        bigEt.setGravity(Gravity.TOP | Gravity.START);
        box.addView(bigEt, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(activity, 12);

        Button fillBtn = UiKit.secondaryButton(activity, "回填输入框");
        fillBtn.setOnClickListener(v -> { inputEt.setText(bigEt.getText().toString()); dismissSheetIfOpen(); });
        Button sendNow = UiKit.primaryButton(activity, "直接发送");
        sendNow.setOnClickListener(v -> {
            String txt = bigEt.getText().toString().trim();
            dismissSheetIfOpen();
            if (!txt.isEmpty()) sendMessage(txt);
        });
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f);
        fLp.rightMargin = UiKit.dp(activity, 8);
        btns.addView(fillBtn, fLp);
        btns.addView(sendNow, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f));
        box.addView(btns, bLp);
        showBottomSheet("全屏输入", box);
    }

    private void showModelPickerDialog() {
        JSONArray models = api.getSavedModels();
        if (models.length() == 0) {
            Toast.makeText(activity, "暂无已配置模型，请前往「设置 -> 模型配置」拉取模型", Toast.LENGTH_LONG).show();
            return;
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        String cur = api.getAiModel();
        for (int i = 0; i < models.length(); i++) {
            JSONObject obj = models.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name");
            double measured = api.getModelSpeed(name);
            String spdText = measured > 0 ? String.format(Locale.US, "%.1f tok/s", measured) : "待测速";
            boolean selected = name.equals(cur);

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(activity, selected ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, 12, selected ? UiKit.ACCENT : UiKit.BORDER));
            row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(activity, 8);

            TextView speedTv = UiKit.chip(activity, spdText, measured > 0 ? UiKit.GOOD_SOFT : UiKit.SURFACE, measured > 0 ? UiKit.GOOD : UiKit.TEXT_MUTED);
            speedTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            row.addView(speedTv);

            TextView nameTv = new TextView(activity);
            nameTv.setText(name + (selected ? "  ✓" : ""));
            nameTv.setTextSize(14);
            nameTv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            nameTv.setTextColor(UiKit.TEXT);
            nameTv.setPadding(UiKit.dp(activity, 10), 0, 0, 0);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> {
                api.saveLocalAiConfig(
                    obj.optString("provider", api.getAiProvider()),
                    obj.optString("api_key", api.getAiApiKey()),
                    obj.optString("base_url", api.getAiBaseUrl()),
                    name
                );
                dismissSheetIfOpen();
                refresh();
            });
            box.addView(row, rLp);
        }
        showBottomSheet("切换模型", box);
    }

    private void showEnvAndControlDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView h1 = new TextView(activity);
        h1.setText("选择执行环境");
        h1.setTextSize(13);
        h1.setTypeface(Typeface.DEFAULT_BOLD);
        h1.setTextColor(UiKit.TEXT_SUB);
        h1.setPadding(0, 0, 0, UiKit.dp(activity, 8));
        box.addView(h1);

        String[][] envs = BuildConfig.ENABLE_UBUNTU_SANDBOX
            ? new String[][]{
                {"cloud_vm", "云电脑", "按需唤醒云端桌面与浏览器沙箱"},
                {"remote_host", "远程主机", "通过 SSH 连接 " + api.getRemoteHost()},
                {"local_sandbox", "本地沙箱", "在手机本地 Ubuntu 沙箱运行脚本"},
                {"none", "无环境", "仅纯对话，不调用任何执行节点"}
            }
            : new String[][]{
                {"cloud_vm", "云电脑", "按需唤醒云端桌面与浏览器沙箱"},
                {"remote_host", "远程主机", "通过 SSH 连接 " + api.getRemoteHost()},
                {"none", "无环境", "仅纯对话，不调用任何执行节点"}
            };

        String curEnv = api.getEnvironment();
        for (String[] e : envs) {
            LinearLayout row = optionRow(e[1], e[2], e[0].equals(curEnv));
            row.setOnClickListener(v -> {
                api.setEnvironment(e[0]);
                dismissSheetIfOpen();
                refresh();
            });
            box.addView(row);
        }

        TextView h2 = new TextView(activity);
        h2.setText("当前对话 · Agent 对环境的控制");
        h2.setTextSize(13);
        h2.setTypeface(Typeface.DEFAULT_BOLD);
        h2.setTextColor(UiKit.TEXT_SUB);
        h2.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 8));
        box.addView(h2);

        String[][] modes = {
            {"review", "请求审查", "每个命令都需要审批。"},
            {"default", "默认（推荐）", "执行敏感操作前询问。"},
            {"auto", "自动判断", "自动决定是否运行命令。"},
            {"turbo", "极速", "无限制运行所有命令。"}
        };
        String curMode = api.getControlMode();
        for (String[] m : modes) {
            LinearLayout row = optionRow(m[1], m[2], m[0].equals(curMode));
            row.setOnClickListener(v -> {
                api.setControlMode(m[0]);
                dismissSheetIfOpen();
                refresh();
            });
            box.addView(row);
        }
        showBottomSheet("执行环境与 Agent 控制", box);
    }

    private LinearLayout optionRow(String title, String desc, boolean selected) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(UiKit.interactiveBg(activity, selected ? UiKit.ACCENT_SOFT : UiKit.SURFACE_SOFT, 12, selected ? UiKit.ACCENT : UiKit.BORDER, false));
        row.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 8);
        row.setLayoutParams(lp);
        UiKit.attachPressAnim(row, 0.975f);

        TextView t = new TextView(activity);
        t.setText(title + (selected ? "  ✓" : ""));
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(selected ? UiKit.ACCENT : UiKit.TEXT);
        row.addView(t);

        TextView d = new TextView(activity);
        d.setText(desc);
        d.setTextSize(12);
        d.setTextColor(UiKit.TEXT_SUB);
        row.addView(d);
        return row;
    }

    private void showThinkingDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        String[][] levels = {
            {"off", "关闭思考", "跳过推理过程，响应最快"},
            {"low", "低档思考", "简短推理，适合常规问答"},
            {"medium", "中档思考（默认）", "平衡深度与速度"},
            {"high", "高档深度思考", "复杂规划与代码调试推荐"}
        };
        String cur = api.getThinkingLevel();
        for (String[] lv : levels) {
            LinearLayout row = optionRow(lv[1], lv[2], lv[0].equals(cur));
            row.setOnClickListener(v -> {
                api.setThinkingLevel(lv[0]);
                dismissSheetIfOpen();
                refresh();
            });
            box.addView(row);
        }
        showBottomSheet("调节模型思考挡位", box);
    }

    private void showAttachDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        String[][] items = {
            {"photo", "上传照片", "从相册选择图片发送给督可"},
            {"camera", "拍照", "调用相机拍摄题目或笔记"},
            {"file", "上传文件", "选择文档、PDF 或代码文件"}
        };
        for (String[] it : items) {
            LinearLayout row = optionRow(it[1], it[2], false);
            row.setOnClickListener(v -> {
                dismissSheetIfOpen();
                try {
                    if ("photo".equals(it[0])) {
                        Intent pick;
                        if (Build.VERSION.SDK_INT >= 33) {
                            pick = new Intent(MediaStore.ACTION_PICK_IMAGES);
                            pick.setType("image/*");
                        } else {
                            pick = new Intent(Intent.ACTION_GET_CONTENT);
                            pick.addCategory(Intent.CATEGORY_OPENABLE);
                            pick.setType("image/*");
                        }
                        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        activity.startActivityForResult(pick, REQ_PICK_IMAGE);
                    } else if ("camera".equals(it[0])) {
                        Intent camIntent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                        try {
                            DukoFileProvider.CameraOutput out = DukoFileProvider.createCameraOutput(activity, "chat_cam");
                            pendingCameraOutput = out;
                            DukoFileProvider.attachCameraOutput(activity, camIntent, out.uri);
                        } catch (Exception ignored) {
                            pendingCameraOutput = null;
                        }
                        activity.startActivityForResult(camIntent, REQ_CAMERA);
                    } else {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        activity.startActivityForResult(i, REQ_PICK_FILE);
                    }
                } catch (Exception e) {
                    Toast.makeText(activity, "无法打开系统选择器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
            box.addView(row);
        }
        showBottomSheet("添加附件", box);
    }

    private void startVoiceInput() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINA.toString());
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "请对督可说出你的问题...");
            activity.startActivityForResult(intent, REQ_VOICE);
        } catch (Exception e) {
            Toast.makeText(activity, "当前设备未安装系统语音识别服务", Toast.LENGTH_SHORT).show();
        }
    }

    public void handleActivityResult(int requestCode, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK) return;
        if (requestCode == REQ_VOICE && data != null) {
            ArrayList<String> res = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (res != null && !res.isEmpty()) {
                String existing = inputEt.getText().toString();
                inputEt.setText((existing.isEmpty() ? "" : existing + " ") + res.get(0));
                inputEt.setSelection(inputEt.getText().length());
            }
        } else if (requestCode == REQ_CAMERA) {
            try {
                DukoFileProvider.CameraOutput camOut = pendingCameraOutput;
                pendingCameraOutput = null;
                Bitmap fullBmp = null;
                String name = "camera_" + System.currentTimeMillis() + ".jpg";
                if (camOut != null) {
                    if (camOut.displayName != null && !camOut.displayName.isEmpty()) {
                        name = camOut.displayName;
                    }
                    if (camOut.isMediaStore && camOut.uri != null) {
                        fullBmp = ImageCropHelper.decodeBitmapFromUri(activity, camOut.uri, 1600);
                    } else if (camOut.file != null && camOut.file.exists() && camOut.file.length() > 0) {
                        fullBmp = ImageCropHelper.decodeBitmapFromFile(camOut.file, 1600);
                    }
                    camOut.cleanup(activity);
                }
                if (fullBmp == null && data != null && data.getData() != null) {
                    fullBmp = ImageCropHelper.decodeBitmapFromUri(activity, data.getData(), 1600);
                }
                if (fullBmp == null && data != null && data.getExtras() != null && data.getExtras().get("data") instanceof Bitmap) {
                    fullBmp = (Bitmap) data.getExtras().get("data");
                }
                if (fullBmp != null) {
                    processAttachedBitmap(fullBmp, name);
                } else {
                    Toast.makeText(activity, "未能获取相机图像，请重试", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(activity, "处理拍照图片失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_PICK_IMAGE && data != null && data.getData() != null) {
            try {
                Bitmap bmp = ImageCropHelper.decodeBitmapFromUri(activity, data.getData(), 1600);
                if (bmp != null) {
                    String name = queryDisplayName(data.getData(), "photo_" + System.currentTimeMillis() + ".jpg");
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".jpg") && !name.toLowerCase(Locale.ROOT).endsWith(".png")) {
                        name = name + ".jpg";
                    }
                    processAttachedBitmap(bmp, name);
                } else {
                    Toast.makeText(activity, "无法解码所选图片", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(activity, "读取图片失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_PICK_FILE && data != null && data.getData() != null) {
            try {
                Uri uri = data.getData();
                String name = queryDisplayName(uri, "upload_" + System.currentTimeMillis());
                File dest = resolveUploadTargetFile("其他", name);
                try (InputStream is = activity.getContentResolver().openInputStream(uri);
                     FileOutputStream fos = new FileOutputStream(dest)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                }
                pendingImageDataUrl = null;
                pendingThumbBitmap = null;
                pendingSavedFilePath = toSandboxDisplayPath(dest);
                pendingAttachment = "[文件] " + name;
                attachmentChip.setText(pendingAttachment + "  ×");
                attachmentChip.setVisibility(View.VISIBLE);
                updateActionBtn();
            } catch (Exception e) {
                Toast.makeText(activity, "读取文件失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void processAttachedBitmap(Bitmap src, String fileName) throws Exception {
        int maxSide = 2048;
        int w = src.getWidth();
        int h = src.getHeight();
        Bitmap scaled = src;
        if (Math.max(w, h) > maxSide) {
            float ratio = (float) maxSide / Math.max(w, h);
            scaled = Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * ratio)), Math.max(1, Math.round(h * ratio)), true);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, 90, baos);
        byte[] jpegBytes = baos.toByteArray();

        File dest = resolveUploadTargetFile("图片", fileName);
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            fos.write(jpegBytes);
        }
        pendingImageDataUrl = "data:image/jpeg;base64," + Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
        pendingSavedFilePath = toSandboxDisplayPath(dest);
        pendingThumbBitmap = scaled;
        pendingAttachment = "[图片] " + fileName;
        attachmentChip.setText(pendingAttachment + " (" + DukoFileProvider.formatFileSize(jpegBytes.length) + ")  ×");
        attachmentChip.setVisibility(View.VISIBLE);
        updateActionBtn();
    }

    private File resolveUploadTargetFile(String category, String fileName) {
        String safeName = fileName.replaceAll("[/\\\\:*?\"<>|]", "_");
        File shareCat = new File(UbuntuSandboxManager.SHARE_DIR_PATH, category);
        if ((shareCat.exists() || shareCat.mkdirs()) && shareCat.canWrite()) {
            return new File(shareCat, safeName);
        }
        File fallback = new File(activity.getFilesDir(), "ubuntu-rootfs/root/uploads");
        fallback.mkdirs();
        return new File(fallback, safeName);
    }

    private String toSandboxDisplayPath(File f) {
        try {
            String shareP = new File(UbuntuSandboxManager.SHARE_DIR_PATH).getCanonicalPath();
            String rootP = new File(activity.getFilesDir(), "ubuntu-rootfs/root").getCanonicalPath();
            String fp = f.getCanonicalPath();
            if (fp.startsWith(shareP)) return "/storage/emulated/0/DukoShare" + fp.substring(shareP.length());
            if (fp.startsWith(rootP)) return "/root" + fp.substring(rootP.length());
        } catch (Exception ignored) {}
        return f.getAbsolutePath();
    }

    private String queryDisplayName(Uri uri, String fallback) {
        try (Cursor c = activity.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Exception ignored) {}
        String seg = uri.getLastPathSegment();
        return (seg != null && !seg.isEmpty()) ? seg : fallback;
    }

    private void renderMessages(JSONArray msgs) {
        msgList.removeAllViews();
        if (msgs == null || msgs.length() == 0) {
            LinearLayout empty = new LinearLayout(activity);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setPadding(0, UiKit.dp(activity, 28), 0, UiKit.dp(activity, 16));

            ImageView iv = new ImageView(activity);
            iv.setImageResource(R.drawable.empty_bot_history);
            empty.addView(iv, new LinearLayout.LayoutParams(UiKit.dp(activity, 128), UiKit.dp(activity, 128)));

            TextView tv = new TextView(activity);
            tv.setText("嗨，我是督可，今天想先推进哪件事？");
            tv.setTextSize(15);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(UiKit.TEXT);
            tv.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 14));
            empty.addView(tv);

            String[] presets = {"给我制定本周数学复习规划", "把今天要写的周报拆成 25 分钟一步", "我现在很想拖延，督促我立刻开始"};
            for (String p : presets) {
                TextView chip = UiKit.chip(activity, p, UiKit.SURFACE, UiKit.TEXT);
                chip.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                lp.topMargin = UiKit.dp(activity, 8);
                chip.setOnClickListener(v -> sendMessage(p));
                empty.addView(chip, lp);
            }
            msgList.addView(empty);
            return;
        }
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject m = msgs.optJSONObject(i);
            if (m != null) addBubble("user".equals(m.optString("role")), m.optString("content"), m.optString("id", ""));
        }
        scrollToBottom();
    }

    private void addUserBubbleWithImage(String content, Bitmap thumb) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = UiKit.dp(activity, 12);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(UiKit.roundBg(activity, UiKit.ACCENT, 18, 0));
        box.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10), UiKit.dp(activity, 10));

        ImageView iv = new ImageView(activity);
        iv.setImageBitmap(thumb);
        iv.setAdjustViewBounds(true);
        iv.setMaxHeight(UiKit.dp(activity, 180));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 180), LayoutParams.WRAP_CONTENT);
        ivLp.bottomMargin = UiKit.dp(activity, 6);
        box.addView(iv, ivLp);

        TextView tv = new TextView(activity);
        tv.setText(content);
        tv.setTextSize(14.5f);
        tv.setTextColor(Color.WHITE);
        tv.setLineSpacing(UiKit.dp(activity, 2), 1f);
        box.addView(tv);
        attachMessageLongPress(box, true, content, null);

        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = UiKit.dp(activity, 48);
        row.addView(box, bLp);
        msgList.addView(row, rowLp);
    }

    private void addBubble(boolean isUser, String content) {
        addBubble(isUser, content, null);
    }

    private void addBubble(boolean isUser, String content, String msgId) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(isUser ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = UiKit.dp(activity, 12);

        TextView bubble = new TextView(activity);
        bubble.setText(content);
        bubble.setTextSize(15);
        bubble.setLineSpacing(UiKit.dp(activity, 3), 1.0f);
        if (isUser) {
            bubble.setTextColor(Color.WHITE);
            bubble.setBackground(UiKit.roundBg(activity, UiKit.ACCENT, 20, 0));
            bubble.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 11), UiKit.dp(activity, 16), UiKit.dp(activity, 11));
            attachMessageLongPress(bubble, true, content, msgId);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = UiKit.dp(activity, 48);
            row.addView(bubble, bLp);
        } else {
            renderAssistantRichMessage(row, content, msgId);
            appendMentionedFilesIfExist(row, content);
        }
        msgList.addView(row, rowLp);
    }

    private void renderAssistantRichMessage(LinearLayout parent, String rawContent) {
        renderAssistantRichMessage(parent, rawContent, null);
    }

    private void renderAssistantRichMessage(LinearLayout parent, String rawContent, String msgId) {
        // 1. 解析 <tool_call>...</tool_call> 与 <todo_add>...</todo_add>
        Pattern pat = Pattern.compile("<tool_call>([\\s\\S]*?)</tool_call>", Pattern.CASE_INSENSITIVE);
        Matcher matcher = pat.matcher(rawContent);
        StringBuffer step1 = new StringBuffer();
        ArrayList<String> toolBlocks = new ArrayList<>();
        while (matcher.find()) {
            toolBlocks.add(matcher.group(1).trim());
            matcher.appendReplacement(step1, "");
        }
        matcher.appendTail(step1);

        Pattern todoPat = Pattern.compile("<todo_add>([\\s\\S]*?)</todo_add>", Pattern.CASE_INSENSITIVE);
        Matcher todoM = todoPat.matcher(step1.toString());
        StringBuffer step2 = new StringBuffer();
        JSONArray xmlTodos = new JSONArray();
        while (todoM.find()) {
            String inner = todoM.group(1).trim();
            Matcher cM = Pattern.compile("<content>([\\s\\S]*?)</content>", Pattern.CASE_INSENSITIVE).matcher(inner);
            String title = (cM.find() ? cM.group(1) : inner).replaceAll("<[^>]+>", "").trim();
            if (!title.isEmpty()) {
                try { xmlTodos.put(new JSONObject().put("content", title)); } catch (Exception ignored) {}
            }
            todoM.appendReplacement(step2, "");
        }
        todoM.appendTail(step2);
        if (xmlTodos.length() > 0) {
            try {
                toolBlocks.add(0, "todo_add\n" + new JSONObject().put("todos", xmlTodos).toString());
            } catch (Exception ignored) {}
        }

        String plainText = step2.toString().trim();

        for (String block : toolBlocks) {
            View card = buildToolCallCard(block);
            if (card != null) {
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                cLp.bottomMargin = UiKit.dp(activity, 8);
                cLp.rightMargin = UiKit.dp(activity, 10);
                parent.addView(card, cLp);
            }
        }

        if (!plainText.isEmpty() || toolBlocks.isEmpty()) {
            String displayContent = plainText.isEmpty() ? rawContent : plainText;
            LinearLayout mdBubble = new LinearLayout(activity);
            mdBubble.setOrientation(LinearLayout.VERTICAL);
            mdBubble.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
            mdBubble.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
            MarkdownRenderer.renderInto(activity, mdBubble, displayContent);
            attachMessageLongPress(mdBubble, false, displayContent, msgId);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            bLp.rightMargin = UiKit.dp(activity, 10);
            parent.addView(mdBubble, bLp);
        }
    }

    private void setPendingQuote(String content) {
        if (content == null || content.trim().isEmpty()) return;
        pendingQuoteText = content.trim();
        String oneLine = pendingQuoteText.replaceAll("\\s+", " ");
        if (oneLine.length() > 60) oneLine = oneLine.substring(0, 60) + "…";
        quotePreviewTv.setText("❝ 追问：" + oneLine);
        quoteBar.setVisibility(View.VISIBLE);
        inputEt.requestFocus();
        inputEt.setSelection(inputEt.getText().length());
        try {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(inputEt, InputMethodManager.SHOW_IMPLICIT);
        } catch (Exception ignored) {}
    }

    private void clearPendingQuote() {
        pendingQuoteText = "";
        quoteBar.setVisibility(View.GONE);
    }

    private void attachMessageLongPress(View target, boolean isUser, String content, String msgId) {
        if (target == null || content == null || content.trim().isEmpty()) return;
        View.OnLongClickListener listener = v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showMessageActionMenu(target, isUser, content, msgId);
            return true;
        };
        bindLongPressRecursive(target, listener);
    }

    private void bindLongPressRecursive(View v, View.OnLongClickListener listener) {
        if (v == null) return;
        if (v instanceof TextView) {
            ((TextView) v).setTextIsSelectable(false);
        }
        v.setLongClickable(true);
        v.setOnLongClickListener(listener);
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child != null && !(child instanceof Button)) {
                    bindLongPressRecursive(child, listener);
                }
            }
        }
    }

    private void showMessageActionMenu(View anchor, boolean isUser, String content, String msgId) {
        LinearLayout menu = new LinearLayout(activity);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        menu.setElevation(UiKit.dp(activity, 12));
        int vPad = UiKit.dp(activity, 4);
        menu.setPadding(0, vPad, 0, vPad);

        int menuWidth = UiKit.dp(activity, 200);
        PopupWindow popup = new PopupWindow(menu, menuWidth, LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(UiKit.dp(activity, 12));

        addMessageMenuRow(menu, "❝", "追问", true, () -> {
            popup.dismiss();
            setPendingQuote(content);
        });
        addMessageMenuRow(menu, "❐", "复制", true, () -> {
            popup.dismiss();
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("duko_msg", content));
            Toast.makeText(activity, "已复制消息内容", Toast.LENGTH_SHORT).show();
        });
        addMessageMenuRow(menu, "✎", "修改", true, () -> {
            popup.dismiss();
            openEditMessageSheet(isUser, content, msgId);
        });
        addMessageMenuRow(menu, "⊞", "选取文字", true, () -> {
            popup.dismiss();
            openSelectTextSheet(content);
        });
        addMessageMenuRow(menu, "↗", "分享", false, () -> {
            popup.dismiss();
            shareMessageText(content);
        });

        int[] loc = new int[2];
        anchor.getLocationInWindow(loc);
        menu.measure(
            MeasureSpec.makeMeasureSpec(menuWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        );
        int menuH = menu.getMeasuredHeight();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;

        int x = isUser
            ? Math.max(UiKit.dp(activity, 14), loc[0] + anchor.getWidth() - menuWidth)
            : Math.min(screenW - menuWidth - UiKit.dp(activity, 14), loc[0] + UiKit.dp(activity, 24));
        int preferY = loc[1] + Math.min(anchor.getHeight() / 2, UiKit.dp(activity, 120));
        if (preferY + menuH > screenH - UiKit.dp(activity, 96)) {
            preferY = Math.max(UiKit.dp(activity, 64), loc[1] - menuH - UiKit.dp(activity, 8));
        }
        popup.showAtLocation(this, Gravity.NO_GRAVITY, x, preferY);
        menu.setAlpha(0f);
        menu.setScaleX(0.92f);
        menu.setScaleY(0.92f);
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private void addMessageMenuRow(LinearLayout menu, String icon, String label, boolean divider, Runnable onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.interactiveBg(activity, Color.TRANSPARENT, 12, 0, false));
        row.setPadding(UiKit.dp(activity, 18), UiKit.dp(activity, 13), UiKit.dp(activity, 18), UiKit.dp(activity, 13));
        UiKit.attachPressAnim(row, 0.97f);
        row.setOnClickListener(v -> onClick.run());

        TextView iconTv = new TextView(activity);
        iconTv.setText(icon);
        iconTv.setTextSize(16f);
        iconTv.setTextColor(UiKit.TEXT);
        iconTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 24), LayoutParams.WRAP_CONTENT);
        iLp.rightMargin = UiKit.dp(activity, 12);
        row.addView(iconTv, iLp);

        TextView labelTv = new TextView(activity);
        labelTv.setText(label);
        labelTv.setTextSize(15f);
        labelTv.setTextColor(UiKit.TEXT);
        row.addView(labelTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        menu.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        if (divider) {
            View line = new View(activity);
            line.setBackgroundColor(UiKit.BORDER);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(activity, 1) / 2));
            lLp.leftMargin = UiKit.dp(activity, 16);
            lLp.rightMargin = UiKit.dp(activity, 16);
            menu.addView(line, lLp);
        }
    }

    private void openEditMessageSheet(boolean isUser, String oldContent, String msgId) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        EditText et = UiKit.input(activity, "修改消息内容...");
        et.setText(oldContent);
        et.setMinLines(5);
        et.setMaxLines(12);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setSelection(et.getText().length());
        box.addView(et, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(activity, 12);

        if (isUser) {
            Button fillBtn = UiKit.secondaryButton(activity, "填入输入框");
            fillBtn.setOnClickListener(v -> {
                inputEt.setText(et.getText().toString());
                inputEt.setSelection(inputEt.getText().length());
                dismissSheetIfOpen();
            });
            Button resendBtn = UiKit.primaryButton(activity, "修改并重发");
            resendBtn.setOnClickListener(v -> {
                String revised = et.getText().toString().trim();
                dismissSheetIfOpen();
                if (!revised.isEmpty() && !isSending) {
                    sendMessage(revised);
                }
            });
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f);
            fLp.rightMargin = UiKit.dp(activity, 8);
            btns.addView(fillBtn, fLp);
            btns.addView(resendBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f));
        } else {
            Button cancelBtn = UiKit.secondaryButton(activity, "取消");
            cancelBtn.setOnClickListener(v -> dismissSheetIfOpen());
            Button saveBtn = UiKit.primaryButton(activity, "保存修改");
            saveBtn.setOnClickListener(v -> {
                String revised = et.getText().toString().trim();
                dismissSheetIfOpen();
                if (!revised.isEmpty()) {
                    store.updateChatMessageContent(msgId, oldContent, revised);
                    renderMessages(store.listChatMessages(60));
                    Toast.makeText(activity, "已保存修改", Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f);
            cLp.rightMargin = UiKit.dp(activity, 8);
            btns.addView(cancelBtn, cLp);
            btns.addView(saveBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 42), 1f));
        }

        box.addView(btns, bLp);
        showBottomSheet(isUser ? "修改消息" : "修改回复内容", box);
    }

    private void openSelectTextSheet(String content) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView hint = new TextView(activity);
        hint.setText("长按下方文字即可自由拖动选取局部内容");
        hint.setTextSize(12f);
        hint.setTextColor(UiKit.TEXT_MUTED);
        hint.setPadding(0, 0, 0, UiKit.dp(activity, 8));
        box.addView(hint);

        TextView selectableTv = new TextView(activity);
        selectableTv.setText(content);
        selectableTv.setTextSize(15.5f);
        selectableTv.setTextColor(UiKit.TEXT);
        selectableTv.setLineSpacing(UiKit.dp(activity, 4), 1.0f);
        selectableTv.setTextIsSelectable(true);
        selectableTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 14, UiKit.BORDER));
        selectableTv.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        box.addView(selectableTv, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        Button copyAllBtn = UiKit.primaryButton(activity, "复制全部文字");
        copyAllBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("duko_msg", content));
            Toast.makeText(activity, "已复制全部文字", Toast.LENGTH_SHORT).show();
            dismissSheetIfOpen();
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 42));
        bLp.topMargin = UiKit.dp(activity, 12);
        box.addView(copyAllBtn, bLp);

        showBottomSheet("选取文字", box);
    }

    private void shareMessageText(String content) {
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("text/plain");
            share.putExtra(Intent.EXTRA_TEXT, content);
            activity.startActivity(Intent.createChooser(share, "分享消息"));
        } catch (Exception e) {
            Toast.makeText(activity, "无法打开系统分享：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 为 <tool_call> 渲染独立原生卡片：
     * - todo_add（单条或 todos 批量数组）-> 「督可任务计划卡」（带日期/时长徽标与一键全部加入 Todo）
     * - 其他工具（bash/read/write/edit）-> 暗色工具执行卡片
     */
    private View buildToolCallCard(String block) {
        String toolName = "";
        JSONObject argsObj = null;
        try {
            if (block.startsWith("{")) {
                JSONObject obj = new JSONObject(block);
                toolName = obj.optString("name", obj.optString("tool", ""));
                argsObj = obj.optJSONObject("arguments");
                if (argsObj == null) argsObj = obj.optJSONObject("args");
                if (argsObj == null) argsObj = obj;
            } else {
                int brace = block.indexOf('{');
                if (brace > 0) {
                    toolName = block.substring(0, brace).trim();
                    argsObj = new JSONObject(block.substring(brace).trim());
                }
            }
        } catch (Exception ignored) {}

        if ("todo_add".equalsIgnoreCase(toolName) && argsObj != null) {
            ArrayList<JSONObject> todoItems = new ArrayList<>();
            JSONArray arr = argsObj.optJSONArray("todos");
            if (arr != null && arr.length() > 0) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject it = arr.optJSONObject(i);
                    if (it != null) todoItems.add(it);
                }
            } else {
                todoItems.add(argsObj);
            }

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.ACCENT));
            card.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));

            LinearLayout headRow = new LinearLayout(activity);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView badge = UiKit.chip(activity, "待办计划 · " + todoItems.size() + " 项", UiKit.ACCENT_SOFT, UiKit.ACCENT);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            headRow.addView(badge);
            card.addView(headRow);

            ArrayList<String> titlesToCreate = new ArrayList<>();
            for (JSONObject it : todoItems) {
                String content = it.optString("content", it.optString("title", "未命名任务")).trim();
                String due = it.optString("due", "").trim();
                String dur = it.optString("duration", "").trim();
                String combined = (due.isEmpty() ? "" : "[" + due + "] ") + content + (dur.isEmpty() ? "" : " (" + dur + ")");
                titlesToCreate.add(combined);

                LinearLayout itemRow = new LinearLayout(activity);
                itemRow.setOrientation(LinearLayout.VERTICAL);
                itemRow.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
                itemRow.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 9), UiKit.dp(activity, 12), UiKit.dp(activity, 9));
                LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                iLp.topMargin = UiKit.dp(activity, 8);

                TextView tTv = new TextView(activity);
                tTv.setText("○  " + content);
                tTv.setTextSize(14);
                tTv.setTypeface(Typeface.DEFAULT_BOLD);
                tTv.setTextColor(UiKit.TEXT);
                itemRow.addView(tTv);

                if (!due.isEmpty() || !dur.isEmpty()) {
                    LinearLayout metaRow = new LinearLayout(activity);
                    metaRow.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    mLp.topMargin = UiKit.dp(activity, 5);
                    if (!due.isEmpty()) {
                        TextView dChip = UiKit.chip(activity, due, UiKit.ACCENT_SOFT, UiKit.ACCENT);
                        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                        dlp.rightMargin = UiKit.dp(activity, 6);
                        metaRow.addView(dChip, dlp);
                    }
                    if (!dur.isEmpty()) {
                        metaRow.addView(UiKit.chip(activity, dur, UiKit.GOOD_SOFT, UiKit.GOOD));
                    }
                    itemRow.addView(metaRow, mLp);
                }
                card.addView(itemRow, iLp);
            }

            Button importBtn = UiKit.primaryButton(activity, "一键全部加入 Todo (" + titlesToCreate.size() + ")");
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(activity, 40));
            btnLp.topMargin = UiKit.dp(activity, 12);
            importBtn.setOnClickListener(v -> {
                importBtn.setEnabled(false);
                int okCount = 0;
                for (String t : titlesToCreate) {
                    store.createTask(t, null, 1);
                    okCount++;
                }
                importBtn.setText("✓ 已加入本地 Todo (" + okCount + " 项)");
                Toast.makeText(activity, "已将 " + okCount + " 项计划加入本地 Todo", Toast.LENGTH_SHORT).show();
                onLocalDataChanged.run();
            });
            card.addView(importBtn, btnLp);
            return card;
        }

        // 其他工具调用渲染为暗色工具卡
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
        card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 10));

        TextView head = new TextView(activity);
        head.setText("⚡ 工具调用 · " + (toolName.isEmpty() ? "tool_call" : toolName));
        head.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        head.setTextSize(12);
        head.setTextColor(UiKit.TERM_PROMPT);
        card.addView(head);

        TextView body = new TextView(activity);
        String preview = argsObj != null ? argsObj.toString() : block;
        if (preview.length() > 260) preview = preview.substring(0, 260) + "...";
        body.setText(preview);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextSize(11.5f);
        body.setTextColor(UiKit.TERM_TEXT);
        body.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        card.addView(body);
        return card;
    }

    private void sendMessage(String text) {
        String quoteCtx = pendingQuoteText;
        clearPendingQuote();
        String textWithQuote = text;
        if (!quoteCtx.isEmpty()) {
            String snippet = quoteCtx.length() > 260 ? quoteCtx.substring(0, 260) + "…" : quoteCtx;
            textWithQuote = "「追问引用」\n> " + snippet.replace("\n", "\n> ") + "\n\n" + text;
        }
        String fullText = pendingAttachment.isEmpty() ? textWithQuote : (pendingAttachment + "\n" + textWithQuote).trim();
        String imgDataUrl = pendingImageDataUrl;
        String savedPath = pendingSavedFilePath;
        Bitmap thumbBmp = pendingThumbBitmap;
        pendingAttachment = "";
        pendingImageDataUrl = null;
        pendingSavedFilePath = null;
        pendingThumbBitmap = null;
        attachmentChip.setVisibility(View.GONE);
        inputEt.setText("");
        lastUserPrompt = fullText;

        if (msgList.getChildCount() == 1 && msgList.getChildAt(0) instanceof LinearLayout) {
            msgList.removeAllViews();
        }
        if (thumbBmp != null) {
            addUserBubbleWithImage(fullText, thumbBmp);
        } else {
            addBubble(true, fullText);
        }
        scrollToBottom();
        isSending = true;
        updateActionBtn();

        // 督客流式 Agent 容器（思考折叠卡 + 时间线交错工具卡与正文 + 底部操作栏）
        LinearLayout agentWrap = new LinearLayout(activity);
        agentWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        wrapLp.topMargin = UiKit.dp(activity, 12);
        wrapLp.rightMargin = UiKit.dp(activity, 10);
        msgList.addView(agentWrap, wrapLp);

        // 1. 可折叠「思考过程」卡片（默认折叠，需用户单击展开查看）
        LinearLayout thinkCard = new LinearLayout(activity);
        thinkCard.setOrientation(LinearLayout.VERTICAL);
        thinkCard.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 14, UiKit.BORDER));
        thinkCard.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        thinkCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tcLp.bottomMargin = UiKit.dp(activity, 8);

        TextView thinkHead = new TextView(activity);
        thinkHead.setText("正在思考... · 点击展开 ▾");
        thinkHead.setTextSize(12.5f);
        thinkHead.setTypeface(Typeface.DEFAULT_BOLD);
        thinkHead.setTextColor(UiKit.TEXT_SUB);
        thinkCard.addView(thinkHead);

        TextView thinkBody = new TextView(activity);
        thinkBody.setTextSize(12.5f);
        thinkBody.setTextColor(UiKit.TEXT_MUTED);
        thinkBody.setLineSpacing(UiKit.dp(activity, 2), 1.0f);
        thinkBody.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        thinkBody.setVisibility(View.GONE);
        thinkCard.addView(thinkBody);

        final boolean[] thinkExpanded = {false};
        thinkCard.setOnClickListener(v -> {
            thinkExpanded[0] = !thinkExpanded[0];
            thinkBody.setVisibility(thinkExpanded[0] ? View.VISIBLE : View.GONE);
        });
        agentWrap.addView(thinkCard, tcLp);

        // 2. 时间线交错容器（按真实发生顺序依次排布：Agent 发言 -> 工具执行卡 -> Agent 分析 -> ...）
        LinearLayout timelineBox = new LinearLayout(activity);
        timelineBox.setOrientation(LinearLayout.VERTICAL);
        agentWrap.addView(timelineBox, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 初始等待占位气泡（收到首个文本或工具事件后自动隐藏）
        TextView waitingTv = new TextView(activity);
        waitingTv.setText("督可正在思考...");
        waitingTv.setTextSize(15);
        waitingTv.setTextColor(UiKit.TEXT_MUTED);
        waitingTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
        waitingTv.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 12), UiKit.dp(activity, 16), UiKit.dp(activity, 12));
        timelineBox.addView(waitingTv, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 3. 底部消息操作栏（横向可滚，永不截断）
        HorizontalScrollView footerScroll = new HorizontalScrollView(activity);
        footerScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout footerRow = new LinearLayout(activity);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        footerRow.setGravity(Gravity.CENTER_VERTICAL);
        footerRow.setVisibility(View.GONE);
        footerScroll.addView(footerRow);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        fLp.topMargin = UiKit.dp(activity, 6);
        agentWrap.addView(footerScroll, fLp);

        final Object streamLock = new Object();
        final StringBuilder thinkBuf = new StringBuilder();
        final StringBuilder activeSegBuf = new StringBuilder();
        final StringBuilder allCopyBuf = new StringBuilder();
        final long startMs = System.currentTimeMillis();
        final TextView[] activeSegTv = {null};
        final TextView[] activeToolTitle = {null};
        final TextView[] activeToolOut = {null};
        final TextView[] activeStopBtn = {null};
        final StringBuilder activeToolLiveBuf = new StringBuilder();
        final AtomicBoolean uiFlushQueued = new AtomicBoolean(false);
        final boolean[] thinkDirty = {false};
        final boolean[] textDirty = {false};
        final boolean[] toolDirty = {false};

        // 60ms 节流刷新：彻底消除高频 SSE token 导致的界面闪烁与跳动
        final Runnable flushStreamingUiNow = () -> {
            uiFlushQueued.set(false);
            String thSnap = null;
            String segSnap = null;
            String toolSnap = null;
            synchronized (streamLock) {
                if (thinkDirty[0]) { thSnap = thinkBuf.toString(); thinkDirty[0] = false; }
                if (textDirty[0]) { segSnap = activeSegBuf.toString(); textDirty[0] = false; }
                if (toolDirty[0]) { toolSnap = activeToolLiveBuf.toString(); toolDirty[0] = false; }
            }
            if (thSnap != null) {
                thinkCard.setVisibility(View.VISIBLE);
                double sec = (System.currentTimeMillis() - startMs) / 1000.0;
                thinkHead.setText(String.format(Locale.US, "正在思考... (%.1fs) ▾", sec));
                thinkBody.setText(thSnap);
            }
            if (segSnap != null && !segSnap.isEmpty()) {
                if (waitingTv.getVisibility() == View.VISIBLE) waitingTv.setVisibility(View.GONE);
                if (thinkBuf.length() > 0 && thinkHead.getText().toString().startsWith("正在思考")) {
                    double sec = (System.currentTimeMillis() - startMs) / 1000.0;
                    thinkHead.setText(String.format(Locale.US, "已完成思考 (%.1fs) · 点击折叠 ▾", sec));
                }
                if (activeSegTv[0] == null) {
                    TextView segTv = new TextView(activity);
                    segTv.setTextSize(15);
                    segTv.setLineSpacing(UiKit.dp(activity, 3), 1.0f);
                    segTv.setTextColor(UiKit.TEXT);
                    segTv.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 18, UiKit.BORDER));
                    segTv.setPadding(UiKit.dp(activity, 16), UiKit.dp(activity, 14), UiKit.dp(activity, 16), UiKit.dp(activity, 14));
                    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    sLp.bottomMargin = UiKit.dp(activity, 8);
                    timelineBox.addView(segTv, sLp);
                    activeSegTv[0] = segTv;
                }
                activeSegTv[0].setText(segSnap);
            }
            if (toolSnap != null && activeToolOut[0] != null) {
                activeToolOut[0].setText(toolSnap);
            }
            scrollToBottomIfNear();
        };

        final Runnable scheduleUiFlush = () -> {
            if (uiFlushQueued.compareAndSet(false, true)) {
                uiHandler.postDelayed(flushStreamingUiNow, 60);
            }
        };

        // 将当前流式文本段固化为 Markdown 富文本气泡
        final Runnable flushActiveTextSegment = () -> {
            uiHandler.removeCallbacks(flushStreamingUiNow);
            flushStreamingUiNow.run();
            if (activeSegTv[0] != null) {
                String segText;
                synchronized (streamLock) {
                    segText = activeSegBuf.toString().trim();
                    activeSegBuf.setLength(0);
                    textDirty[0] = false;
                }
                int idx = timelineBox.indexOfChild(activeSegTv[0]);
                timelineBox.removeView(activeSegTv[0]);
                activeSegTv[0] = null;
                segText = LocalAgentEngine.stripSuggestionsLine(segText);
                if (!segText.isEmpty()) {
                    if (allCopyBuf.length() > 0) allCopyBuf.append("\n\n");
                    allCopyBuf.append(segText);
                    LinearLayout richWrap = new LinearLayout(activity);
                    richWrap.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = UiKit.dp(activity, 8);
                    renderAssistantRichMessage(richWrap, segText);
                    timelineBox.addView(richWrap, idx >= 0 ? idx : timelineBox.getChildCount(), rLp);
                }
            }
        };

        final List<String> turnSuggestions = new ArrayList<>();
        activeStream = agentEngine.runChat(fullText, imgDataUrl, savedPath, new LocalAgentEngine.Callbacks() {
            @Override
            public void onSuggestions(List<String> suggestions) {
                if (suggestions != null) {
                    turnSuggestions.clear();
                    turnSuggestions.addAll(suggestions);
                }
            }

            @Override
            public void onThinkDelta(String delta) {
                synchronized (streamLock) {
                    thinkBuf.append(delta);
                    thinkDirty[0] = true;
                }
                scheduleUiFlush.run();
            }

            @Override
            public void onTextDelta(String delta) {
                synchronized (streamLock) {
                    activeSegBuf.append(delta);
                    textDirty[0] = true;
                }
                scheduleUiFlush.run();
            }

            @Override
            public void onToolStart(String tool, String input, LocalAgentEngine.ToolStopper stopper) {
                activity.runOnUiThread(() -> {
                    if (waitingTv.getVisibility() == View.VISIBLE) waitingTv.setVisibility(View.GONE);
                    // 先把工具前的 Agent 发言气泡固化，再把工具卡片按时间线追加在下方
                    flushActiveTextSegment.run();

                    LinearLayout tCard = new LinearLayout(activity);
                    tCard.setOrientation(LinearLayout.VERTICAL);
                    tCard.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
                    tCard.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    lp.bottomMargin = UiKit.dp(activity, 8);

                    // 卡片顶部栏：左上角「■ 停止」按钮 + 命令状态标题（点击卡片展开/收起实时输出）
                    LinearLayout topRow = new LinearLayout(activity);
                    topRow.setOrientation(LinearLayout.HORIZONTAL);
                    topRow.setGravity(Gravity.CENTER_VERTICAL);

                    TextView stopBtn = new TextView(activity);
                    stopBtn.setText("■ 停止");
                    stopBtn.setTextSize(11.5f);
                    stopBtn.setTypeface(Typeface.DEFAULT_BOLD);
                    stopBtn.setTextColor(Color.WHITE);
                    stopBtn.setBackground(UiKit.roundBg(activity, UiKit.ACCENT, 8, 0));
                    stopBtn.setPadding(UiKit.dp(activity, 8), UiKit.dp(activity, 4), UiKit.dp(activity, 8), UiKit.dp(activity, 4));
                    LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    stLp.rightMargin = UiKit.dp(activity, 8);
                    if (stopper != null) {
                        stopBtn.setOnClickListener(v -> {
                            stopBtn.setEnabled(false);
                            stopBtn.setText("停止中…");
                            stopper.stopCommand();
                        });
                        topRow.addView(stopBtn, stLp);
                    } else {
                        stopBtn.setVisibility(View.GONE);
                    }

                    TextView head = new TextView(activity);
                    String shortIn = input.length() > 38 ? input.substring(0, 38) + "…" : input;
                    head.setText("● " + tool + " 命令执行中: " + shortIn);
                    head.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    head.setTextSize(12);
                    head.setTextColor(UiKit.TERM_PROMPT);
                    topRow.addView(head, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
                    tCard.addView(topRow);

                    TextView outTv = new TextView(activity);
                    outTv.setTypeface(Typeface.MONOSPACE);
                    outTv.setTextSize(11.5f);
                    outTv.setTextColor(UiKit.TERM_TEXT);
                    outTv.setPadding(0, UiKit.dp(activity, 8), 0, 0);
                    outTv.setText("(命令执行中，实时输出将显示在此处...)");
                    outTv.setVisibility(View.GONE);
                    tCard.addView(outTv);

                    // 单击卡片展开/折叠查看结果
                    tCard.setOnClickListener(v -> outTv.setVisibility(outTv.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
                    timelineBox.addView(tCard, lp);
                    activeToolTitle[0] = head;
                    activeToolOut[0] = outTv;
                    activeStopBtn[0] = stopBtn;
                    synchronized (streamLock) {
                        activeToolLiveBuf.setLength(0);
                        toolDirty[0] = false;
                    }
                    scrollToBottom();
                });
            }

            @Override
            public void onToolOutput(String line) {
                synchronized (streamLock) {
                    if (activeToolLiveBuf.length() < 3000) {
                        activeToolLiveBuf.append(line).append("\n");
                        toolDirty[0] = true;
                    }
                }
                scheduleUiFlush.run();
            }

            @Override
            public void onToolEnd(String tool, String input, String output, boolean ok, boolean stoppedByUser) {
                activity.runOnUiThread(() -> {
                    if (activeStopBtn[0] != null) {
                        activeStopBtn[0].setVisibility(View.GONE);
                    }
                    if (activeToolTitle[0] != null) {
                        String shortIn = input.length() > 36 ? input.substring(0, 36) + "…" : input;
                        if (stoppedByUser) {
                            activeToolTitle[0].setText("■ 已停止 " + tool + ": " + shortIn + " · 查看输出 ▾");
                            activeToolTitle[0].setTextColor(Color.parseColor("#FFB74D"));
                        } else if (ok) {
                            activeToolTitle[0].setText("✓ " + tool + ": " + shortIn + " · 查看结果 ▾");
                            activeToolTitle[0].setTextColor(UiKit.TERM_PROMPT);
                        } else {
                            activeToolTitle[0].setText("✗ " + tool + ": " + shortIn + " · 查看详情 ▾");
                            activeToolTitle[0].setTextColor(Color.parseColor("#FF8A80"));
                        }
                    }
                    if (activeToolOut[0] != null) {
                        String trimmed = output.length() > 1600 ? output.substring(0, 1600) + "\n..." : output;
                        activeToolOut[0].setText(trimmed);
                    }
                    if ("todo_add".equals(tool) || "memory_add".equals(tool)) {
                        onLocalDataChanged.run();
                    }
                    scrollToBottom();
                });
            }

            @Override
            public void onApprovalRequired(String tool, String summary, LocalAgentEngine.ApprovalResponder responder) {
                activity.runOnUiThread(() -> {
                    if (waitingTv.getVisibility() == View.VISIBLE) waitingTv.setVisibility(View.GONE);
                    flushActiveTextSegment.run();
                    addLocalApprovalCard(timelineBox, summary, responder);
                    scrollToBottom();
                });
            }

            @Override
            public void onDone(String finalReply, double tokensPerSec, List<File> producedFiles) {
                activity.runOnUiThread(() -> {
                    isSending = false;
                    activeStream = null;
                    updateActionBtn();
                    if (waitingTv.getVisibility() == View.VISIBLE) waitingTv.setVisibility(View.GONE);
                    if (thinkBuf.length() > 0) {
                        double sec = (System.currentTimeMillis() - startMs) / 1000.0;
                        thinkHead.setText(String.format(Locale.US, "已完成思考 (%.1fs) · 点击展开/折叠 ▾", sec));
                        thinkExpanded[0] = false;
                        thinkBody.setVisibility(View.GONE);
                    }
                    flushActiveTextSegment.run();
                    String copyText = allCopyBuf.length() > 0
                        ? allCopyBuf.toString().trim()
                        : (finalReply != null ? finalReply.trim() : "");
                    if (copyText.isEmpty() && timelineBox.getChildCount() <= 1) {
                        LinearLayout fallbackWrap = new LinearLayout(activity);
                        fallbackWrap.setOrientation(LinearLayout.VERTICAL);
                        renderAssistantRichMessage(fallbackWrap, "已完成。");
                        timelineBox.addView(fallbackWrap);
                        copyText = "已完成。";
                    }
                    // 对话末尾追加产出文件卡片（带「打开」第三方应用按钮与「分享」按钮）
                    if (producedFiles != null && !producedFiles.isEmpty()) {
                        for (File pf : producedFiles) {
                            if (pf != null && pf.exists() && pf.isFile()) {
                                LinearLayout.LayoutParams fCardLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                                fCardLp.topMargin = UiKit.dp(activity, 4);
                                fCardLp.bottomMargin = UiKit.dp(activity, 6);
                                timelineBox.addView(buildProducedFileCard(pf), fCardLp);
                            }
                        }
                    }
                    buildFooterBar(footerRow, copyText, tokensPerSec);
                    footerRow.setVisibility(View.VISIBLE);
                    List<String> sugs = turnSuggestions.isEmpty()
                        ? LocalAgentEngine.extractSuggestions(finalReply, lastUserPrompt)
                        : turnSuggestions;
                    addSuggestionButtons(msgList, sugs);
                    onLocalDataChanged.run();
                    scrollToBottom();
                });
            }

            @Override
            public void onError(String message) {
                activity.runOnUiThread(() -> {
                    isSending = false;
                    activeStream = null;
                    updateActionBtn();
                    if (waitingTv.getVisibility() == View.VISIBLE) waitingTv.setVisibility(View.GONE);
                    flushActiveTextSegment.run();
                    TextView errTv = new TextView(activity);
                    errTv.setText("执行异常：" + message);
                    errTv.setTextSize(14);
                    errTv.setTextColor(UiKit.ACCENT);
                    errTv.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 14, UiKit.ACCENT));
                    errTv.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 10), UiKit.dp(activity, 14), UiKit.dp(activity, 10));
                    timelineBox.addView(errTv);
                    scrollToBottom();
                });
            }
        });
    }

    private void appendMentionedFilesIfExist(LinearLayout parent, String content) {
        if (content == null || content.isEmpty()) return;
        File rootHome = new File(activity.getFilesDir(), "ubuntu-rootfs/root");
        File shareDir = new File(UbuntuSandboxManager.SHARE_DIR_PATH);
        Map<String, File> found = new LinkedHashMap<>();

        if (shareDir.exists()) {
            Matcher sm = Pattern.compile("/storage/emulated/0/DukoShare/([^\\s`\"'<>()（）【】]+\\.[A-Za-z0-9]{1,8})").matcher(content);
            while (sm.find()) {
                try {
                    File f = new File(shareDir, sm.group(1)).getCanonicalFile();
                    if (f.getPath().startsWith(shareDir.getCanonicalPath()) && f.exists() && f.isFile()) {
                        found.put(f.getCanonicalPath(), f);
                    }
                } catch (Exception ignored) {}
            }
        }
        if (rootHome.exists()) {
            Matcher m = Pattern.compile("/root/([^\\s`\"'<>()（）【】]+\\.[A-Za-z0-9]{1,8})").matcher(content);
            while (m.find()) {
                String rel = m.group(1);
                try {
                    File f;
                    if (rel.startsWith("DukoShare/") && shareDir.exists()) {
                        f = new File(shareDir, rel.substring("DukoShare/".length())).getCanonicalFile();
                        if (!f.getPath().startsWith(shareDir.getCanonicalPath())) continue;
                    } else {
                        File rootCanon = rootHome.getCanonicalFile();
                        f = new File(rootCanon, rel).getCanonicalFile();
                        if (!f.getPath().startsWith(rootCanon.getPath())) continue;
                    }
                    if (f.exists() && f.isFile()) found.put(f.getCanonicalPath(), f);
                } catch (Exception ignored) {}
            }
        }
        for (File pf : found.values()) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lp.topMargin = UiKit.dp(activity, 8);
            lp.rightMargin = UiKit.dp(activity, 10);
            parent.addView(buildProducedFileCard(pf), lp);
        }
    }

    /**
     * 产出文件独立卡片：显示文件类型徽标、文件名、沙箱/共享路径与体积，提供「打开」(调用系统第三方软件选择器) 与「分享」按钮
     */
    private View buildProducedFileCard(File file) {
        File rootHome = new File(activity.getFilesDir(), "ubuntu-rootfs/root");
        File shareDir = new File(UbuntuSandboxManager.SHARE_DIR_PATH);
        String fileName = file.getName();
        String ext = "FILE";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < fileName.length()) {
            ext = fileName.substring(dot + 1).toUpperCase(Locale.ROOT);
            if (ext.length() > 5) ext = ext.substring(0, 5);
        }
        String relPath = "/root/" + fileName;
        try {
            String shareP = shareDir.getCanonicalPath();
            String rootP = rootHome.getCanonicalPath();
            String fp = file.getCanonicalPath();
            if (fp.startsWith(shareP)) {
                relPath = "/storage/emulated/0/DukoShare" + fp.substring(shareP.length());
            } else if (fp.startsWith(rootP)) {
                relPath = "/root" + fp.substring(rootP.length());
            }
        } catch (Exception ignored) {}

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.SURFACE, 16, UiKit.ACCENT));
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12), UiKit.dp(activity, 12));

        TextView extBadge = new TextView(activity);
        extBadge.setText(ext);
        extBadge.setGravity(Gravity.CENTER);
        extBadge.setTextSize(11);
        extBadge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        extBadge.setTextColor(UiKit.ACCENT);
        extBadge.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 10, 0));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(UiKit.dp(activity, 46), UiKit.dp(activity, 42));
        bLp.rightMargin = UiKit.dp(activity, 10);
        card.addView(extBadge, bLp);

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);

        TextView nameTv = new TextView(activity);
        nameTv.setText(fileName);
        nameTv.setTextSize(14);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setTextColor(UiKit.TEXT);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(nameTv);

        TextView metaTv = new TextView(activity);
        metaTv.setText(relPath + " · " + DukoFileProvider.formatFileSize(file.length()));
        metaTv.setTextSize(11.5f);
        metaTv.setTextColor(UiKit.TEXT_MUTED);
        metaTv.setSingleLine(true);
        metaTv.setEllipsize(TextUtils.TruncateAt.START);
        metaTv.setPadding(0, UiKit.dp(activity, 2), 0, 0);
        info.addView(metaTv);

        card.addView(info, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView shareBtn = new TextView(activity);
        shareBtn.setText("分享");
        shareBtn.setTextSize(12.5f);
        shareBtn.setTextColor(UiKit.TEXT_SUB);
        shareBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 10, UiKit.BORDER));
        shareBtn.setPadding(UiKit.dp(activity, 10), UiKit.dp(activity, 7), UiKit.dp(activity, 10), UiKit.dp(activity, 7));
        shareBtn.setOnClickListener(v -> DukoFileProvider.shareFile(activity, rootHome, file));
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        shLp.leftMargin = UiKit.dp(activity, 6);
        card.addView(shareBtn, shLp);

        TextView openBtn = new TextView(activity);
        openBtn.setText("打开");
        openBtn.setTextSize(12.5f);
        openBtn.setTypeface(Typeface.DEFAULT_BOLD);
        openBtn.setTextColor(Color.WHITE);
        openBtn.setBackground(UiKit.roundBg(activity, UiKit.ACCENT, 10, 0));
        openBtn.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 7), UiKit.dp(activity, 12), UiKit.dp(activity, 7));
        openBtn.setOnClickListener(v -> DukoFileProvider.openWithThirdPartyApp(activity, rootHome, file));
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        oLp.leftMargin = UiKit.dp(activity, 6);
        card.addView(openBtn, oLp);

        card.setOnClickListener(v -> DukoFileProvider.openWithThirdPartyApp(activity, rootHome, file));
        return card;
    }

    private void addLocalApprovalCard(LinearLayout parent, String summary, LocalAgentEngine.ApprovalResponder responder) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 14, UiKit.ACCENT));
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(activity, 8);

        TextView title = new TextView(activity);
        title.setText("督可请求在本地沙箱执行操作");
        title.setTextSize(13.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.ACCENT);
        card.addView(title);

        TextView cmdTv = new TextView(activity);
        cmdTv.setText(summary);
        cmdTv.setTypeface(Typeface.MONOSPACE);
        cmdTv.setTextSize(12);
        cmdTv.setTextColor(UiKit.TEXT);
        cmdTv.setPadding(0, UiKit.dp(activity, 6), 0, UiKit.dp(activity, 10));
        card.addView(cmdTv);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button denyBtn = UiKit.secondaryButton(activity, "拒绝");
        Button allowBtn = UiKit.primaryButton(activity, "允许执行");
        View.OnClickListener h = v -> {
            boolean allow = (v == allowBtn);
            denyBtn.setEnabled(false);
            allowBtn.setEnabled(false);
            allowBtn.setText(allow ? "✓ 已允许" : "✗ 已拒绝");
            responder.respond(allow);
        };
        denyBtn.setOnClickListener(h);
        allowBtn.setOnClickListener(h);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f);
        dLp.rightMargin = UiKit.dp(activity, 8);
        btnRow.addView(denyBtn, dLp);
        btnRow.addView(allowBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 36), 1f));
        card.addView(btnRow);
        parent.addView(card, lp);
    }

    private void buildFooterBar(LinearLayout row, String content, double tokPerSec) {
        row.removeAllViews();
        TextView copyBtn = UiKit.chip(activity, "复制", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        copyBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("duko_reply", content));
            Toast.makeText(activity, "已复制回复", Toast.LENGTH_SHORT).show();
        });
        row.addView(copyBtn);

        TextView regenBtn = UiKit.chip(activity, "重新生成", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        regenBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = UiKit.dp(activity, 6);
        regenBtn.setOnClickListener(v -> {
            if (!lastUserPrompt.isEmpty() && !isSending) sendMessage(lastUserPrompt);
        });
        row.addView(regenBtn, rLp);

        TextView todoBtn = UiKit.chip(activity, "+ Todo", UiKit.SURFACE_SOFT, UiKit.TEXT_SUB);
        todoBtn.setBackground(UiKit.roundBg(activity, UiKit.SURFACE_SOFT, 12, UiKit.BORDER));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = UiKit.dp(activity, 6);
        todoBtn.setOnClickListener(v -> {
            String title = content.replace("\n", " ");
            if (title.length() > 36) title = title.substring(0, 36);
            store.createTask(title, null, 1);
            Toast.makeText(activity, "已加入本地 Todo", Toast.LENGTH_SHORT).show();
            onLocalDataChanged.run();
        });
        row.addView(todoBtn, tLp);

        if (tokPerSec > 0) {
            TextView spd = UiKit.chip(activity, String.format(Locale.US, "%.1f tok/s", tokPerSec), UiKit.GOOD_SOFT, UiKit.GOOD);
            spd.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            sLp.leftMargin = UiKit.dp(activity, 6);
            row.addView(spd, sLp);
        }
    }

    private void handleAgentResponse(JSONObject res) {
        isSending = false;
        updateActionBtn();

        JSONArray steps = res.optJSONArray("tool_steps");
        if (steps != null && steps.length() > 0) {
            addToolStepsCard(steps);
        }

        JSONObject pending = res.optJSONObject("pending_approval");
        if (pending != null) {
            addApprovalCard(pending);
            scrollToBottom();
            return;
        }

        JSONObject reply = res.optJSONObject("reply");
        String replyText = reply != null ? reply.optString("content", "收到") : "收到";
        addBubble(false, replyText);
        scrollToBottom();
    }

    private void addToolStepsCard(JSONArray steps) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.TERM_BG, 14, 0));
        card.setPadding(UiKit.dp(activity, 12), UiKit.dp(activity, 10), UiKit.dp(activity, 12), UiKit.dp(activity, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(activity, 10);
        lp.rightMargin = UiKit.dp(activity, 12);

        TextView head = new TextView(activity);
        head.setText("Pi Agent 已执行 " + steps.length() + " 步工具调用");
        head.setTextSize(12);
        head.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        head.setTextColor(UiKit.TERM_PROMPT);
        card.addView(head);

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < steps.length(); i++) {
            JSONObject s = steps.optJSONObject(i);
            if (s == null) continue;
            sb.append("\n$ ").append(s.optString("tool")).append(" ").append(s.optString("input")).append("\n");
            String out = s.optString("output");
            if (out.length() > 360) out = out.substring(0, 360) + "...";
            sb.append(out).append("\n");
        }
        TextView body = new TextView(activity);
        body.setText(sb.toString().trim());
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextSize(11.5f);
        body.setTextColor(UiKit.TERM_TEXT);
        body.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        card.addView(body);
        msgList.addView(card, lp);
    }

    private void addApprovalCard(JSONObject pending) {
        String approvalId = pending.optString("approval_id");
        String summary = pending.optString("summary");

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(activity, UiKit.ACCENT_SOFT, 16, UiKit.ACCENT));
        card.setPadding(UiKit.dp(activity, 14), UiKit.dp(activity, 12), UiKit.dp(activity, 14), UiKit.dp(activity, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(activity, 10);

        TextView title = new TextView(activity);
        title.setText("Pi Agent 请求执行确认");
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(UiKit.ACCENT);
        card.addView(title);

        TextView cmdTv = new TextView(activity);
        cmdTv.setText(summary);
        cmdTv.setTypeface(Typeface.MONOSPACE);
        cmdTv.setTextSize(12);
        cmdTv.setTextColor(UiKit.TEXT);
        cmdTv.setPadding(0, UiKit.dp(activity, 6), 0, UiKit.dp(activity, 10));
        card.addView(cmdTv);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button denyBtn = UiKit.secondaryButton(activity, "拒绝");
        Button allowBtn = UiKit.primaryButton(activity, "允许执行");

        View.OnClickListener handler = v -> {
            boolean allow = (v == allowBtn);
            denyBtn.setEnabled(false);
            allowBtn.setEnabled(false);
            allowBtn.setText(allow ? "执行中..." : "已拒绝");
            new Thread(() -> {
                try {
                    JSONObject r = api.approveChatTool(approvalId, allow);
                    activity.runOnUiThread(() -> handleAgentResponse(r));
                } catch (Exception e) {
                    activity.runOnUiThread(() -> Toast.makeText(activity, e.getMessage(), Toast.LENGTH_SHORT).show());
                }
            }).start();
        };
        denyBtn.setOnClickListener(handler);
        allowBtn.setOnClickListener(handler);

        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1f);
        dLp.rightMargin = UiKit.dp(activity, 8);
        btnRow.addView(denyBtn, dLp);
        btnRow.addView(allowBtn, new LinearLayout.LayoutParams(0, UiKit.dp(activity, 38), 1f));
        card.addView(btnRow);
        msgList.addView(card, lp);
    }

    private String envLabel(String env) {
        switch (env) {
            case "cloud_vm": return "云电脑";
            case "remote_host": return "远程主机";
            case "local_sandbox": return "本地沙箱";
            default: return "无环境";
        }
    }

    private String controlLabel(String mode) {
        switch (mode) {
            case "review": return "请求审查";
            case "auto": return "自动判断";
            case "turbo": return "极速";
            default: return "默认";
        }
    }

    private String thinkLabel(String lv) {
        switch (lv) {
            case "off": return "关";
            case "low": return "低";
            case "high": return "高";
            default: return "中";
        }
    }
}
