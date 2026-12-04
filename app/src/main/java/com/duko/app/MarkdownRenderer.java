package com.duko.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.URLSpan;
import android.view.Gravity;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import android.widget.Toast;
import com.duko.app.mistake.KatexRendererView;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 原生 Markdown 渲染引擎：
 * 支持加粗 (**text**)、标题 (#/##/###)、无序/有序列表、行内代码 (`code`)、代码块 (```) 与 Markdown 表格 (|...|)
 */
public final class MarkdownRenderer {
    private static final Pattern INLINE_TOKEN = Pattern.compile("\\*\\*([^*]+?)\\*\\*|`([^`]+?)`|\\[([^\\]]+?)\\]\\((https?://[^\\s)]+)\\)");

    public static void renderInto(Context ctx, LinearLayout container, String markdown) {
        container.removeAllViews();
        if (markdown == null || markdown.trim().isEmpty()) return;

        String[] lines = markdown.replace("\r\n", "\n").split("\n", -1);
        int i = 0;
        StringBuilder paraBuf = new StringBuilder();

        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            // 1. 代码块 ```
            if (trimmed.startsWith("```")) {
                flushParagraph(ctx, container, paraBuf);
                String lang = trimmed.substring(3).trim();
                StringBuilder codeBuf = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    if (codeBuf.length() > 0) codeBuf.append("\n");
                    codeBuf.append(lines[i]);
                    i++;
                }
                if (i < lines.length) i++;
                addCodeBlock(ctx, container, lang, codeBuf.toString());
                continue;
            }

            // 2. Markdown 表格 (当前行含 | 且下一行是 |---| 分隔线)
            if (trimmed.startsWith("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1].trim())) {
                flushParagraph(ctx, container, paraBuf);
                List<String[]> rows = new ArrayList<>();
                rows.add(splitTableRow(trimmed));
                i += 2; // 跳过表头与分隔行
                while (i < lines.length && lines[i].trim().startsWith("|")) {
                    rows.add(splitTableRow(lines[i].trim()));
                    i++;
                }
                addTableView(ctx, container, rows);
                continue;
            }

            if (paraBuf.length() > 0) paraBuf.append("\n");
            paraBuf.append(line);
            i++;
        }
        flushParagraph(ctx, container, paraBuf);
    }

    private static boolean isTableSeparator(String line) {
        if (!line.startsWith("|")) return false;
        String stripped = line.replace("|", "").replace("-", "").replace(":", "").replace(" ", "");
        return stripped.isEmpty() && line.contains("-");
    }

    private static String[] splitTableRow(String line) {
        String s = line.trim();
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
        String[] raw = s.split("\\|", -1);
        for (int i = 0; i < raw.length; i++) raw[i] = raw[i].trim();
        return raw;
    }

    private static final Pattern LATEX_DETECT = Pattern.compile(
        "\\$\\$[\\s\\S]+?\\$\\$|\\\\\\[[\\s\\S]+?\\\\\\]|\\\\\\([^\\n]+?\\\\\\)|(?<!\\\\)\\$(?:[^\\$\\n]+?|[\\s\\S]{1,400}?\\\\[a-zA-Z]+[\\s\\S]{0,400}?)\\$"
    );

    private static boolean containsLatexMath(String text) {
        if (text == null || text.isEmpty()) return false;
        if (!text.contains("$") && !text.contains("\\(") && !text.contains("\\[")) return false;
        return LATEX_DETECT.matcher(text).find();
    }

    private static void flushParagraph(Context ctx, LinearLayout container, StringBuilder buf) {
        String text = buf.toString().trim();
        buf.setLength(0);
        if (text.isEmpty()) return;

        if (containsLatexMath(text)) {
            KatexRendererView kv = new KatexRendererView(ctx);
            kv.setCardBackgroundColor(android.graphics.Color.TRANSPARENT);
            kv.setContent(text);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.bottomMargin = UiKit.dp(ctx, 4);
            container.addView(kv, lp);
            return;
        }

        SpannableStringBuilder formatted = formatInlineMarkdown(text);
        TextView tv = new TextView(ctx);
        tv.setText(formatted);
        tv.setTextSize(15);
        tv.setTextColor(UiKit.TEXT);
        tv.setLinkTextColor(UiKit.ACCENT);
        tv.setLineSpacing(UiKit.dp(ctx, 3), 1.0f);
        tv.setTextIsSelectable(true);
        if (formatted.getSpans(0, formatted.length(), URLSpan.class).length > 0) {
            tv.setMovementMethod(LinkMovementMethod.getInstance());
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = UiKit.dp(ctx, 4);
        container.addView(tv, lp);
    }

    public static SpannableStringBuilder formatInlineMarkdown(String text) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        String[] lines = text.split("\n", -1);
        for (int idx = 0; idx < lines.length; idx++) {
            if (idx > 0) out.append("\n");
            String line = lines[idx];
            int lineStart = out.length();

            float headingScale = 1.0f;
            boolean isHeading = false;
            String content = line;
            if (line.startsWith("### ")) {
                content = line.substring(4);
                headingScale = 1.08f;
                isHeading = true;
            } else if (line.startsWith("## ")) {
                content = line.substring(3);
                headingScale = 1.15f;
                isHeading = true;
            } else if (line.startsWith("# ")) {
                content = line.substring(2);
                headingScale = 1.22f;
                isHeading = true;
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                content = "• " + line.substring(2);
            }

            Matcher m = INLINE_TOKEN.matcher(content);
            int last = 0;
            while (m.find()) {
                out.append(content.substring(last, m.start()));
                if (m.group(1) != null) {
                    int s = out.length();
                    out.append(m.group(1).trim());
                    out.setSpan(new StyleSpan(Typeface.BOLD), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else if (m.group(2) != null) {
                    int s = out.length();
                    out.append(" ").append(m.group(2)).append(" ");
                    out.setSpan(new TypefaceSpan("monospace"), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(UiKit.ACCENT_SOFT), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else if (m.group(3) != null && m.group(4) != null) {
                    int s = out.length();
                    out.append(m.group(3).trim());
                    out.setSpan(new URLSpan(m.group(4).trim()), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(UiKit.ACCENT), s, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                last = m.end();
            }
            out.append(content.substring(last));

            if (isHeading) {
                out.setSpan(new StyleSpan(Typeface.BOLD), lineStart, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new RelativeSizeSpan(headingScale), lineStart, out.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return out;
    }

    private static void addCodeBlock(Context ctx, LinearLayout container, String lang, String code) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundBg(ctx, UiKit.TERM_BG, 12, 0));
        card.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 8), UiKit.dp(ctx, 12), UiKit.dp(ctx, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = UiKit.dp(ctx, 6);
        lp.bottomMargin = UiKit.dp(ctx, 8);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView langTv = new TextView(ctx);
        langTv.setText(lang.isEmpty() ? "code" : lang);
        langTv.setTextSize(11);
        langTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        langTv.setTextColor(UiKit.TERM_PROMPT);
        top.addView(langTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView copyTv = new TextView(ctx);
        copyTv.setText("复制代码");
        copyTv.setTextSize(11);
        copyTv.setTextColor(UiKit.TEXT_MUTED);
        copyTv.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("duko_code", code));
            Toast.makeText(ctx, "已复制代码", Toast.LENGTH_SHORT).show();
        });
        top.addView(copyTv);
        card.addView(top);

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        TextView codeTv = new TextView(ctx);
        codeTv.setText(code);
        codeTv.setTypeface(Typeface.MONOSPACE);
        codeTv.setTextSize(12);
        codeTv.setTextColor(UiKit.TERM_TEXT);
        codeTv.setPadding(0, UiKit.dp(ctx, 6), 0, 0);
        hsv.addView(codeTv);
        card.addView(hsv);

        container.addView(card, lp);
    }

    private static void addTableView(Context ctx, LinearLayout container, List<String[]> rows) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(true);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        hLp.topMargin = UiKit.dp(ctx, 8);
        hLp.bottomMargin = UiKit.dp(ctx, 10);

        TableLayout table = new TableLayout(ctx);
        table.setBackground(UiKit.roundBg(ctx, UiKit.SURFACE_SOFT, 10, UiKit.BORDER));
        int padH = UiKit.dp(ctx, 10);
        int padV = UiKit.dp(ctx, 8);

        for (int r = 0; r < rows.size(); r++) {
            String[] cols = rows.get(r);
            TableRow tr = new TableRow(ctx);
            boolean isHeader = (r == 0);
            if (isHeader) tr.setBackgroundColor(UiKit.ACCENT_SOFT);
            for (String cell : cols) {
                TextView tv = new TextView(ctx);
                tv.setText(formatInlineMarkdown(cell));
                tv.setTextSize(13);
                tv.setTextColor(isHeader ? UiKit.ACCENT : UiKit.TEXT);
                if (isHeader) tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setPadding(padH, padV, padH, padV);
                tv.setMaxWidth(UiKit.dp(ctx, 180));
                tr.addView(tv);
            }
            table.addView(tr);
        }
        hsv.addView(table);
        container.addView(hsv, hLp);
    }
}
