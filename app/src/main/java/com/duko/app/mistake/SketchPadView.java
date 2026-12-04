package com.duko.app.mistake;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import com.duko.app.UiKit;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻量级主动回忆草稿画板（Step 2 Active Recall）：
 * - 平滑二次贝塞尔手写曲线
 * - 支持 3 种笔色、撤销上一笔、清空画布
 * - 触摸绘制时自动阻止外层 ScrollView 拦截手势
 */
public class SketchPadView extends View {
    public static final int INK_DARK = Color.parseColor("#2F201D");
    public static final int INK_CRIMSON = Color.parseColor("#CF3E31");
    public static final int INK_BLUE = Color.parseColor("#2563EB");

    public interface OnStrokeChangedListener {
        void onStrokeChanged(int strokeCount);
    }

    private static final class Stroke {
        final Path path;
        final int color;
        final float widthPx;

        Stroke(Path path, int color, float widthPx) {
            this.path = path;
            this.color = color;
            this.widthPx = widthPx;
        }
    }

    private final List<Stroke> strokes = new ArrayList<>();
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Path currentPath;
    private float lastX;
    private float lastY;
    private int inkColor = INK_DARK;
    private float strokeWidthPx;
    private float dotSpacingPx;
    private OnStrokeChangedListener listener;

    public SketchPadView(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        this.strokeWidthPx = 2.6f * density;
        this.dotSpacingPx = 18f * density;

        this.inkColor = UiKit.TEXT;
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        dotPaint.setColor(UiKit.BORDER);
        dotPaint.setStyle(Paint.Style.FILL);

        hintPaint.setColor(UiKit.TEXT_MUTED);
        hintPaint.setTextSize(13f * density);
        hintPaint.setTextAlign(Paint.Align.CENTER);

        setBackgroundColor(UiKit.SURFACE_SOFT);
    }

    public void setOnStrokeChangedListener(OnStrokeChangedListener listener) {
        this.listener = listener;
    }

    public void setInkColor(int color) {
        this.inkColor = color;
    }

    public int getInkColor() {
        return inkColor;
    }

    public void setStrokeWidthDp(float widthDp) {
        float density = getResources().getDisplayMetrics().density;
        this.strokeWidthPx = Math.max(1f, widthDp) * density;
    }

    public boolean canUndo() {
        return !strokes.isEmpty();
    }

    public boolean hasStrokes() {
        return !strokes.isEmpty();
    }

    public void undo() {
        if (!strokes.isEmpty()) {
            strokes.remove(strokes.size() - 1);
            invalidate();
            notifyListener();
        }
    }

    public void clear() {
        if (!strokes.isEmpty() || currentPath != null) {
            strokes.clear();
            currentPath = null;
            invalidate();
            notifyListener();
        }
    }

    private void notifyListener() {
        if (listener != null) {
            listener.onStrokeChanged(strokes.size());
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        // 淡点阵草稿纸背景
        int w = getWidth();
        int h = getHeight();
        float r = Math.max(1f, getResources().getDisplayMetrics().density * 0.9f);
        for (float y = dotSpacingPx; y < h; y += dotSpacingPx) {
            for (float x = dotSpacingPx; x < w; x += dotSpacingPx) {
                canvas.drawCircle(x, y, r, dotPaint);
            }
        }

        if (strokes.isEmpty() && currentPath == null) {
            canvas.drawText("在此手写推导步骤或画辅助线…", w / 2f, h / 2f + hintPaint.getTextSize() / 3f, hintPaint);
        }

        for (Stroke s : strokes) {
            strokePaint.setColor(s.color);
            strokePaint.setStrokeWidth(s.widthPx);
            canvas.drawPath(s.path, strokePaint);
        }
        if (currentPath != null) {
            strokePaint.setColor(inkColor);
            strokePaint.setStrokeWidth(strokeWidthPx);
            canvas.drawPath(currentPath, strokePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        ViewParent parent = getParent();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                currentPath = new Path();
                currentPath.moveTo(x, y);
                currentPath.lineTo(x + 0.1f, y + 0.1f);
                lastX = x;
                lastY = y;
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (currentPath != null) {
                    float midX = (lastX + x) / 2f;
                    float midY = (lastY + y) / 2f;
                    currentPath.quadTo(lastX, lastY, midX, midY);
                    lastX = x;
                    lastY = y;
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
                if (currentPath != null) {
                    currentPath.lineTo(x, y);
                    strokes.add(new Stroke(currentPath, inkColor, strokeWidthPx));
                    currentPath = null;
                    invalidate();
                    notifyListener();
                }
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }
}
