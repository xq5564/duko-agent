package com.duko.app.phone;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.util.Map;

/**
 * 视觉模型辅助标注器（ScreenAnnotator）：
 * 1. 在截屏上叠加 Set-of-Mark (SoM) 编号红框与轻量像素坐标刻度网，大幅提升视觉模型识别控件与坐标点击的命中率
 * 2. 提供低开销灰度指纹对比（computeFingerprint / diffFingerprints），用于点击后自动判断画面是否发生变化
 */
public final class ScreenAnnotator {
    private static final int FP_W = 18;
    private static final int FP_H = 40;

    private ScreenAnnotator() {}

    /**
     * 在原图副本上绘制坐标网格与 SoM 控件编号框，并编码为 JPEG 字节数组
     */
    public static byte[] annotateToJpeg(Bitmap src, Map<Integer, UiTreeCapture.NodeEntry> nodes, int quality) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return null;

        Bitmap canvasBmp = src.copy(Bitmap.Config.ARGB_8888, true);
        if (canvasBmp == null) return null;

        try {
            Canvas canvas = new Canvas(canvasBmp);
            drawCoordinateGrid(canvas, w, h);
            if (nodes != null && !nodes.isEmpty()) {
                drawSomBoxes(canvas, nodes, w, h);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
            canvasBmp.compress(Bitmap.CompressFormat.JPEG, Math.max(55, Math.min(92, quality)), baos);
            return baos.toByteArray();
        } finally {
            canvasBmp.recycle();
        }
    }

    public static String toDataUrl(byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length == 0) return null;
        return "data:image/jpeg;base64," + Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
    }

    private static void drawCoordinateGrid(Canvas canvas, int w, int h) {
        Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        linePaint.setColor(Color.argb(72, 0, 180, 216));
        linePaint.setStrokeWidth(1.2f);
        linePaint.setStyle(Paint.Style.STROKE);

        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(Color.argb(175, 15, 23, 42));
        bgPaint.setStyle(Paint.Style.FILL);

        Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        txtPaint.setColor(Color.WHITE);
        txtPaint.setTextSize(Math.max(15f, w * 0.022f));
        txtPaint.setTypeface(Typeface.MONOSPACE);

        int stepX = w >= 900 ? 180 : 120;
        int stepY = h >= 1800 ? 240 : 200;

        for (int x = stepX; x < w; x += stepX) {
            canvas.drawLine(x, 0, x, h, linePaint);
            String lbl = String.valueOf(x);
            float tw = txtPaint.measureText(lbl);
            RectF pill = new RectF(x - tw / 2f - 4, 2, x + tw / 2f + 4, txtPaint.getTextSize() + 8);
            canvas.drawRoundRect(pill, 4, 4, bgPaint);
            canvas.drawText(lbl, x - tw / 2f, txtPaint.getTextSize() + 4, txtPaint);
        }

        for (int y = stepY; y < h; y += stepY) {
            canvas.drawLine(0, y, w, y, linePaint);
            String lbl = String.valueOf(y);
            float tw = txtPaint.measureText(lbl);
            float th = txtPaint.getTextSize();
            RectF pill = new RectF(2, y - th / 2f - 3, tw + 10, y + th / 2f + 4);
            canvas.drawRoundRect(pill, 4, 4, bgPaint);
            canvas.drawText(lbl, 6, y + th * 0.35f, txtPaint);
        }
    }

    private static void drawSomBoxes(Canvas canvas, Map<Integer, UiTreeCapture.NodeEntry> nodes, int w, int h) {
        Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(2.2f);

        Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeBg.setStyle(Paint.Style.FILL);

        Paint badgeTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeTxt.setColor(Color.WHITE);
        badgeTxt.setTypeface(Typeface.DEFAULT_BOLD);
        badgeTxt.setTextSize(Math.max(16f, w * 0.024f));

        int drawn = 0;
        for (UiTreeCapture.NodeEntry e : nodes.values()) {
            if (e == null || e.bounds == null) continue;
            if (!e.clickable && !e.editable) continue;
            Rect r = e.bounds;
            if (r.width() < 12 || r.height() < 12) continue;
            // 跳过几乎占满整屏的背景容器，避免遮挡视线上方元素
            if (r.width() > w * 0.92f && r.height() > h * 0.75f) continue;

            int color = e.editable ? Color.argb(230, 37, 99, 235) : Color.argb(225, 220, 38, 38);
            boxPaint.setColor(color);
            badgeBg.setColor(color);

            RectF rf = new RectF(
                Math.max(1, r.left),
                Math.max(1, r.top),
                Math.min(w - 1, r.right),
                Math.min(h - 1, r.bottom)
            );
            canvas.drawRoundRect(rf, 6, 6, boxPaint);

            String tag = "#" + e.id;
            float tw = badgeTxt.measureText(tag);
            float th = badgeTxt.getTextSize();
            float bx = Math.max(2, Math.min(w - tw - 10, rf.left));
            float by = Math.max(2, Math.min(h - th - 8, rf.top));
            RectF pill = new RectF(bx, by, bx + tw + 8, by + th + 6);
            canvas.drawRoundRect(pill, 5, 5, badgeBg);
            canvas.drawText(tag, bx + 4, by + th + 1, badgeTxt);

            if (++drawn >= 60) break;
        }
    }

    /**
     * 计算极轻量 18x40 灰度采样指纹，用于动作前后快速检测画面是否变化（耗时 < 1ms）
     */
    public static byte[] computeFingerprint(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return null;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return null;
        byte[] fp = new byte[FP_W * FP_H];
        int idx = 0;
        for (int gy = 0; gy < FP_H; gy++) {
            int py = Math.min(h - 1, (gy * h) / FP_H + (h / (FP_H * 2)));
            for (int gx = 0; gx < FP_W; gx++) {
                int px = Math.min(w - 1, (gx * w) / FP_W + (w / (FP_W * 2)));
                int pxColor = bmp.getPixel(px, py);
                int luma = (((pxColor >> 16) & 0xFF) * 30 + ((pxColor >> 8) & 0xFF) * 59 + (pxColor & 0xFF) * 11) / 100;
                fp[idx++] = (byte) luma;
            }
        }
        return fp;
    }

    /**
     * 计算两个指纹的平均灰度绝对差值（0 ~ 255）；< 1.8 通常表示画面无实质变化
     */
    public static float diffFingerprints(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) return -1f;
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs((a[i] & 0xFF) - (b[i] & 0xFF));
        }
        return (float) sum / a.length;
    }
}
