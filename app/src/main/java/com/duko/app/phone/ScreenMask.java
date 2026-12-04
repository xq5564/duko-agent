package com.duko.app.phone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import com.duko.app.PrivacyMasker;
import java.io.ByteArrayOutputStream;
import java.util.regex.Pattern;

/**
 * 端侧截屏隐私脱敏与压缩（ScreenMask）：
 * 在截图送入模型前，基于 UI 节点坐标自动将密码框以及命中 PrivacyMasker 规则/自定义敏感词的区域涂黑，
 * 并缩放至短边 <= 720px 后压缩输出。
 */
public final class ScreenMask {
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern PHONE_CN = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern OTP_CODE = Pattern.compile("(验证码|校验码|动态码|口令)[^\\d]{0,6}\\d{4,8}");

    public static byte[] maskAndCompress(Bitmap src, UiTreeCapture.UiSnapshot snapshot) {
        return maskAndCompress(null, src, snapshot);
    }

    public static byte[] maskAndCompress(Context ctx, Bitmap src, UiTreeCapture.UiSnapshot snapshot) {
        if (src == null) return null;
        Bitmap mutable = src.copy(Bitmap.Config.ARGB_8888, true);
        if (mutable == null) return null;

        PrivacyMasker masker = ctx != null ? PrivacyMasker.get(ctx) : PrivacyMasker.getIfReady();
        if (snapshot != null && !snapshot.nodes.isEmpty()) {
            Canvas canvas = new Canvas(mutable);
            Paint paint = new Paint();
            paint.setColor(Color.BLACK);
            paint.setStyle(Paint.Style.FILL);
            int maskedRegions = 0;
            int passwordRegions = 0;
            for (UiTreeCapture.NodeEntry entry : snapshot.nodes.values()) {
                if (isSensitiveNode(entry, masker)) {
                    Rect r = entry.bounds;
                    if (r != null && r.width() > 0 && r.height() > 0) {
                        canvas.drawRect(r, paint);
                        maskedRegions++;
                        if (entry.password) passwordRegions++;
                    }
                }
            }
            if (masker != null && maskedRegions > 0) {
                masker.recordScreenMaskHits(maskedRegions, passwordRegions);
            }
        }

        Bitmap scaled = scaleShortSide(mutable, 720);
        if (scaled != mutable) {
            try { mutable.recycle(); } catch (Exception ignored) {}
        }

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, 76, bos);
        try { scaled.recycle(); } catch (Exception ignored) {}
        return bos.toByteArray();
    }

    private static boolean isSensitiveNode(UiTreeCapture.NodeEntry entry, PrivacyMasker masker) {
        if (entry == null) return false;
        if (entry.password) return true;
        String text = (entry.text != null ? entry.text : "") + " " + (entry.desc != null ? entry.desc : "");
        if (text.trim().isEmpty()) return false;
        if (masker != null) {
            return masker.isSensitiveText(text);
        }
        return BANK_CARD.matcher(text).find()
            || ID_CARD.matcher(text).find()
            || PHONE_CN.matcher(text).find()
            || OTP_CODE.matcher(text).find();
    }

    private static Bitmap scaleShortSide(Bitmap bmp, int maxShort) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int shortSide = Math.min(w, h);
        if (shortSide <= maxShort || shortSide <= 0) return bmp;
        float ratio = (float) maxShort / (float) shortSide;
        int nw = Math.max(1, Math.round(w * ratio));
        int nh = Math.max(1, Math.round(h * ratio));
        return Bitmap.createScaledBitmap(bmp, nw, nh, true);
    }
}
