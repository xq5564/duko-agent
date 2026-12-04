package com.duko.app.mistake;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Pure Android helper for mistake photo persistence, clean question-region cropping,
 * and multimodal LLM image downscaling + base64 JPEG encoding.
 */
public final class ImageCropHelper {
    public static final String MISTAKES_DIR_NAME = "mistakes";
    public static final int DEFAULT_LLM_MAX_DIM = 1280;
    public static final int DEFAULT_LLM_JPEG_QUALITY = 82;
    private static final int MAX_SOURCE_DIM = 2560;
    private static final int SOURCE_JPEG_QUALITY = 88;
    private static final int QUESTION_JPEG_QUALITY = 88;

    private ImageCropHelper() {}

    /** Returns (and creates if needed) app-private filesDir/mistakes directory. */
    public static File getMistakesDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), MISTAKES_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * Saves a full source photo bitmap to app-private {@code filesDir/mistakes/src_<id>.jpg}.
     * Downscales only if larger than 2560px to prevent OOM while keeping handwriting legible.
     */
    public static String saveSourceBitmap(Context ctx, String cardId, Bitmap source) throws IOException {
        if (source == null) {
            throw new IllegalArgumentException("source bitmap is null");
        }
        String safeId = sanitizeId(cardId);
        File outFile = new File(getMistakesDir(ctx), "src_" + safeId + ".jpg");
        Bitmap scaled = scaleDownIfNeeded(source, MAX_SOURCE_DIM);
        try {
            writeJpeg(scaled, outFile, SOURCE_JPEG_QUALITY);
            return outFile.getAbsolutePath();
        } finally {
            if (scaled != source && !scaled.isRecycled()) {
                scaled.recycle();
            }
        }
    }

    /**
     * Reads an image from a content/file Uri (applying EXIF rotation), and saves it
     * to {@code filesDir/mistakes/src_<id>.jpg}.
     */
    public static String saveSourceFromUri(Context ctx, String cardId, Uri uri) throws IOException {
        if (uri == null) {
            throw new IllegalArgumentException("uri is null");
        }
        Context appCtx = ctx.getApplicationContext();
        int rotation = readExifRotation(appCtx, uri);
        Bitmap decoded = decodeScaledFromUri(appCtx, uri, MAX_SOURCE_DIM);
        if (decoded == null) {
            throw new IOException("无法解码所选图片");
        }
        Bitmap oriented = applyRotationIfNeeded(decoded, rotation);
        try {
            return saveSourceBitmap(appCtx, cardId, oriented);
        } finally {
            if (oriented != decoded && !oriented.isRecycled()) {
                oriented.recycle();
            }
            if (!decoded.isRecycled()) {
                decoded.recycle();
            }
        }
    }

    /**
     * Reads an image from a local file (applying EXIF rotation), and saves it
     * to {@code filesDir/mistakes/src_<id>.jpg}.
     */
    public static String saveSourceFromFile(Context ctx, String cardId, File inputFile) throws IOException {
        if (inputFile == null || !inputFile.exists()) {
            throw new IOException("源图片文件不存在");
        }
        int rotation = readExifRotation(inputFile.getAbsolutePath());
        Bitmap decoded = loadScaledBitmap(inputFile.getAbsolutePath(), MAX_SOURCE_DIM);
        if (decoded == null) {
            throw new IOException("无法解码图片文件: " + inputFile.getName());
        }
        Bitmap oriented = applyRotationIfNeeded(decoded, rotation);
        try {
            return saveSourceBitmap(ctx, cardId, oriented);
        } finally {
            if (oriented != decoded && !oriented.isRecycled()) {
                oriented.recycle();
            }
            if (!decoded.isRecycled()) {
                decoded.recycle();
            }
        }
    }

    /**
     * Crops the user-selected clean question region (normalized 0..1 {@link RectF}) from
     * {@code sourceImagePath} and saves it to {@code filesDir/mistakes/q_<id>.jpg}.
     * This ensures Step 1 masked recall never leaks handwritten red-pen answers.
     */
    public static String cropAndSaveQuestion(
        Context ctx,
        String cardId,
        String sourceImagePath,
        RectF normalizedRect
    ) throws IOException {
        if (sourceImagePath == null || sourceImagePath.trim().isEmpty()) {
            throw new IllegalArgumentException("sourceImagePath is empty");
        }
        Bitmap source = loadScaledBitmap(sourceImagePath, MAX_SOURCE_DIM);
        if (source == null) {
            throw new IOException("无法读取原图进行裁剪: " + sourceImagePath);
        }
        try {
            return cropAndSaveQuestion(ctx, cardId, source, normalizedRect);
        } finally {
            if (!source.isRecycled()) {
                source.recycle();
            }
        }
    }

    /**
     * Crops the user-selected clean question region (normalized 0..1 {@link RectF}) from
     * an in-memory {@link Bitmap} and saves it to {@code filesDir/mistakes/q_<id>.jpg}.
     */
    public static String cropAndSaveQuestion(
        Context ctx,
        String cardId,
        Bitmap source,
        RectF normalizedRect
    ) throws IOException {
        if (source == null) {
            throw new IllegalArgumentException("source bitmap is null");
        }
        String safeId = sanitizeId(cardId);
        File outFile = new File(getMistakesDir(ctx), "q_" + safeId + ".jpg");

        int w = source.getWidth();
        int h = source.getHeight();
        RectF norm = sanitizeNormalizedRect(normalizedRect);

        int left = Math.max(0, Math.min(w - 1, Math.round(norm.left * w)));
        int top = Math.max(0, Math.min(h - 1, Math.round(norm.top * h)));
        int right = Math.max(left + 1, Math.min(w, Math.round(norm.right * w)));
        int bottom = Math.max(top + 1, Math.min(h, Math.round(norm.bottom * h)));

        int cropW = Math.max(1, right - left);
        int cropH = Math.max(1, bottom - top);

        Bitmap cropped = Bitmap.createBitmap(source, left, top, cropW, cropH);
        try {
            writeJpeg(cropped, outFile, QUESTION_JPEG_QUALITY);
            return outFile.getAbsolutePath();
        } finally {
            if (cropped != source && !cropped.isRecycled()) {
                cropped.recycle();
            }
        }
    }

    /**
     * Downscales (max 1280px) and base64-encodes a JPEG image as a Data URL
     * ({@code data:image/jpeg;base64,...}) for multimodal LLM requests.
     */
    public static String encodeImageToBase64DataUrl(String imagePath) throws IOException {
        return encodeImageToBase64DataUrl(imagePath, DEFAULT_LLM_MAX_DIM, DEFAULT_LLM_JPEG_QUALITY);
    }

    /**
     * Downscales (max {@code maxDim}px) and base64-encodes a JPEG image as a Data URL
     * ({@code data:image/jpeg;base64,...}) for multimodal LLM requests.
     */
    public static String encodeImageToBase64DataUrl(String imagePath, int maxDim, int quality) throws IOException {
        if (imagePath == null || imagePath.trim().isEmpty()) {
            throw new IllegalArgumentException("imagePath is empty");
        }
        File f = new File(imagePath);
        if (!f.exists() || !f.isFile()) {
            throw new IOException("图片文件不存在: " + imagePath);
        }
        int targetMax = Math.max(256, maxDim);
        int targetQuality = Math.max(30, Math.min(95, quality));

        Bitmap bmp = loadScaledBitmap(imagePath, targetMax);
        if (bmp == null) {
            throw new IOException("无法解码图片: " + imagePath);
        }
        Bitmap scaled = scaleDownIfNeeded(bmp, targetMax);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, targetQuality, baos)) {
                throw new IOException("JPEG 编码失败");
            }
            String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
            return "data:image/jpeg;base64," + b64;
        } finally {
            if (scaled != bmp && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (!bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    /**
     * Memory-safe bitmap loader that sub-samples and downscales to at most {@code maxDim}px.
     */
    public static Bitmap loadScaledBitmap(String imagePath, int maxDim) {
        if (imagePath == null || imagePath.trim().isEmpty()) return null;
        File f = new File(imagePath);
        if (!f.exists() || !f.isFile()) return null;

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(imagePath, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeFile(imagePath, opts);
        if (decoded == null) return null;

        Bitmap scaled = scaleDownIfNeeded(decoded, maxDim);
        if (scaled != decoded && !decoded.isRecycled()) {
            decoded.recycle();
        }
        return scaled;
    }

    /** Deletes persisted source/question image files if they exist. */
    public static void deleteCardImages(String sourceImagePath, String questionImagePath) {
        deleteIfExists(sourceImagePath);
        deleteIfExists(questionImagePath);
    }

    /**
     * 兼容 Android 10–16（含 HEIF/HEIC/UltraHDR/50MP 超大图与 EXIF 方向）的健壮文件解码。
     */
    public static Bitmap decodeBitmapFromFile(File file, int maxDim) {
        if (file == null || !file.exists() || file.length() <= 0) return null;
        int limit = maxDim > 0 ? maxDim : 1600;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(file);
                return decodeWithImageDecoder(src, limit);
            } catch (Throwable ignored) {
                // 回退到两段式 BitmapFactory
            }
        }
        Bitmap raw = loadScaledBitmap(file.getAbsolutePath(), limit);
        if (raw == null) return null;
        int rot = readExifRotation(file.getAbsolutePath());
        Bitmap oriented = applyRotationIfNeeded(raw, rot);
        if (oriented != raw && !raw.isRecycled()) raw.recycle();
        return oriented;
    }

    /**
     * 兼容 Android 10–16（含系统 Photo Picker / 云相册 / HEIC / 非可重读流）的健壮 Uri 解码。
     */
    public static Bitmap decodeBitmapFromUri(Context ctx, Uri uri, int maxDim) {
        if (ctx == null || uri == null) return null;
        int limit = maxDim > 0 ? maxDim : 1600;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(ctx.getContentResolver(), uri);
                return decodeWithImageDecoder(src, limit);
            } catch (Throwable ignored) {
                // 部分 OEM 相册 URI 需先拷贝到临时文件再解码
            }
        }
        File tmp = null;
        try {
            tmp = File.createTempFile("duko_pick_", ".img", ctx.getCacheDir());
            try (InputStream is = ctx.getContentResolver().openInputStream(uri);
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                if (is == null) return null;
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                }
            }
            if (tmp.length() <= 0) return null;
            return decodeBitmapFromFile(tmp, limit);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (tmp != null) {
                try { tmp.delete(); } catch (Exception ignored) {}
            }
        }
    }

    private static Bitmap decodeWithImageDecoder(ImageDecoder.Source src, int maxDim) throws IOException {
        if (Build.VERSION.SDK_INT < 28) return null;
        return ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth();
            int h = info.getSize().getHeight();
            int longest = Math.max(w, h);
            if (maxDim > 0 && longest > maxDim && w > 0 && h > 0) {
                float ratio = (float) maxDim / (float) longest;
                int tw = Math.max(1, Math.round(w * ratio));
                int th = Math.max(1, Math.round(h * ratio));
                decoder.setTargetSize(tw, th);
            }
        });
    }

    private static void deleteIfExists(String path) {
        if (path == null || path.trim().isEmpty()) return;
        try {
            File f = new File(path);
            if (f.exists() && f.isFile()) {
                f.delete();
            }
        } catch (Exception ignored) {}
    }

    private static Bitmap decodeScaledFromUri(Context ctx, Uri uri, int maxDim) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IOException("无法打开图片流");
            BitmapFactory.decodeStream(is, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IOException("无法重新打开图片流");
            return BitmapFactory.decodeStream(is, null, opts);
        }
    }

    private static int readExifRotation(Context ctx, Uri uri) {
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return 0;
            ExifInterface exif = new ExifInterface(is);
            return orientationToDegrees(exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static int readExifRotation(String path) {
        try (FileInputStream fis = new FileInputStream(path)) {
            ExifInterface exif = new ExifInterface(fis);
            return orientationToDegrees(exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static int orientationToDegrees(int orientation) {
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: return 90;
            case ExifInterface.ORIENTATION_ROTATE_180: return 180;
            case ExifInterface.ORIENTATION_ROTATE_270: return 270;
            default: return 0;
        }
    }

    private static Bitmap applyRotationIfNeeded(Bitmap src, int degrees) {
        if (src == null || degrees == 0) return src;
        Matrix m = new Matrix();
        m.postRotate(degrees);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }

    private static int computeInSampleSize(int width, int height, int maxDim) {
        int longest = Math.max(width, height);
        int inSampleSize = 1;
        while (longest / (inSampleSize * 2) >= maxDim) {
            inSampleSize *= 2;
        }
        return Math.max(1, inSampleSize);
    }

    private static Bitmap scaleDownIfNeeded(Bitmap src, int maxDim) {
        if (src == null || maxDim <= 0) return src;
        int w = src.getWidth();
        int h = src.getHeight();
        int longest = Math.max(w, h);
        if (longest <= maxDim) return src;
        float ratio = (float) maxDim / (float) longest;
        int targetW = Math.max(1, Math.round(w * ratio));
        int targetH = Math.max(1, Math.round(h * ratio));
        return Bitmap.createScaledBitmap(src, targetW, targetH, true);
    }

    private static RectF sanitizeNormalizedRect(RectF rect) {
        if (rect == null) {
            return new RectF(0f, 0f, 1f, 1f);
        }
        float l = clamp01(Math.min(rect.left, rect.right));
        float r = clamp01(Math.max(rect.left, rect.right));
        float t = clamp01(Math.min(rect.top, rect.bottom));
        float b = clamp01(Math.max(rect.top, rect.bottom));
        if (r - l < 0.02f || b - t < 0.02f) {
            return new RectF(0f, 0f, 1f, 1f);
        }
        return new RectF(l, t, r, b);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }

    private static void writeJpeg(Bitmap bmp, File outFile, int quality) throws IOException {
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos)) {
                throw new IOException("写入 JPEG 失败: " + outFile.getAbsolutePath());
            }
            fos.flush();
        }
    }

    private static String sanitizeId(String id) {
        if (id == null || id.trim().isEmpty()) {
            return String.valueOf(System.currentTimeMillis());
        }
        String cleaned = id.trim().replaceAll("[^a-zA-Z0-9_-]", "_");
        return cleaned.isEmpty() ? String.valueOf(System.currentTimeMillis()) : cleaned;
    }
}
