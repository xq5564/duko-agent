package com.duko.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.Locale;

/**
 * 零依赖本地沙箱文件 ContentProvider：
 * - 将手机 Ubuntu 沙箱 /root 目录下的产出文件安全映射为 content:// URI
 * - 自动返回标准 DISPLAY_NAME / SIZE 与精确 MIME 类型，支持 WPS / Word / PDF / 微信 / QQ 等第三方 App 直接打开
 */
public class DukoFileProvider extends ContentProvider {

    public static Uri buildUri(Context ctx, File rootHomeDir, File targetFile) throws Exception {
        String targetPath = targetFile.getCanonicalPath();
        File shareDir = new File(UbuntuSandboxManager.SHARE_DIR_PATH);
        String sharePath = shareDir.getCanonicalPath();
        if (targetPath.startsWith(sharePath)) {
            String rel = targetPath.substring(sharePath.length()).replaceFirst("^/+", "");
            Uri.Builder b = new Uri.Builder()
                .scheme("content")
                .authority(ctx.getPackageName() + ".fileprovider")
                .appendPath("share");
            for (String seg : rel.split("/")) {
                if (!seg.isEmpty()) b.appendPath(seg);
            }
            return b.build();
        }
        String rootPath = rootHomeDir.getCanonicalPath();
        if (!targetPath.startsWith(rootPath)) {
            throw new SecurityException("仅允许打开沙箱 /root 或 DukoShare 目录下的文件");
        }
        String rel = targetPath.substring(rootPath.length()).replaceFirst("^/+", "");
        Uri.Builder b = new Uri.Builder()
            .scheme("content")
            .authority(ctx.getPackageName() + ".fileprovider")
            .appendPath("root");
        for (String seg : rel.split("/")) {
            if (!seg.isEmpty()) b.appendPath(seg);
        }
        return b.build();
    }

    /**
     * 相机拍照输出目标封装：Android 10+ 优先走 MediaStore（兼容 ColorOS/HyperOS 等多进程相机服务），
     * 低版本或降级场景走 DukoFileProvider cache/camera。
     */
    public static final class CameraOutput {
        public final Uri uri;
        public final File file;
        public final boolean isMediaStore;
        public final String displayName;

        public CameraOutput(Uri uri, File file, boolean isMediaStore, String displayName) {
            this.uri = uri;
            this.file = file;
            this.isMediaStore = isMediaStore;
            this.displayName = displayName;
        }

        public void cleanup(Context ctx) {
            if (isMediaStore && uri != null && ctx != null) {
                try { ctx.getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
            }
            if (file != null) {
                try { file.delete(); } catch (Exception ignored) {}
            }
        }
    }

    public static CameraOutput createCameraOutput(Context ctx, String prefix) throws Exception {
        String name = prefix + "_" + System.currentTimeMillis() + ".jpg";
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DukoTemp");
                Uri mediaUri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (mediaUri != null) {
                    return new CameraOutput(mediaUri, null, true, name);
                }
            } catch (Exception ignored) {}
        }
        File outFile = createCameraTempFile(ctx, prefix);
        Uri outUri = buildCameraUri(ctx, outFile);
        return new CameraOutput(outUri, outFile, false, outFile.getName());
    }

    /**
     * 为系统相机拍照创建专属可写临时文件与 content:// URI（不依赖 Ubuntu 沙箱目录，双渠道通用），
     * 并预创建空文件避免部分 OEM 相机先以只读探测时抛 FileNotFoundException。
     */
    public static File createCameraTempFile(Context ctx, String prefix) throws Exception {
        File camDir = new File(ctx.getCacheDir(), "camera");
        if (!camDir.exists()) camDir.mkdirs();
        File outFile = new File(camDir, prefix + "_" + System.currentTimeMillis() + ".jpg");
        if (!outFile.exists()) outFile.createNewFile();
        return outFile;
    }

    public static Uri buildCameraUri(Context ctx, File camFile) throws Exception {
        File camDir = new File(ctx.getCacheDir(), "camera").getCanonicalFile();
        File target = camFile.getCanonicalFile();
        if (!target.getPath().startsWith(camDir.getPath())) {
            throw new SecurityException("仅允许 cache/camera 目录下的拍照临时文件");
        }
        String rel = target.getPath().substring(camDir.getPath().length()).replaceFirst("^/+", "");
        Uri.Builder b = new Uri.Builder()
            .scheme("content")
            .authority(ctx.getPackageName() + ".fileprovider")
            .appendPath("cache");
        for (String seg : rel.split("/")) {
            if (!seg.isEmpty()) b.appendPath(seg);
        }
        return b.build();
    }

    /**
     * 正确配置 EXTRA_OUTPUT + ClipData + 显式 grantUriPermission，兼容 Android 11–16 各 OEM 系统相机。
     */
    public static void attachCameraOutput(Context ctx, Intent camIntent, Uri outUri) {
        camIntent.putExtra(MediaStore.EXTRA_OUTPUT, outUri);
        camIntent.setClipData(ClipData.newRawUri("output", outUri));
        int perms = Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION;
        camIntent.addFlags(perms);
        try {
            List<ResolveInfo> resList = ctx.getPackageManager()
                .queryIntentActivities(camIntent, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo ri : resList) {
                if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    ctx.grantUriPermission(ri.activityInfo.packageName, outUri, perms);
                }
            }
        } catch (Exception ignored) {}
    }

    public static String guessMimeType(String fileName) {
        String lower = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lower.endsWith(".doc")) return "application/msword";
        if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (lower.endsWith(".xls")) return "application/vnd.ms-excel";
        if (lower.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (lower.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".md") || lower.endsWith(".txt") || lower.endsWith(".log")) return "text/plain";
        if (lower.endsWith(".csv")) return "text/csv";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".mp4")) return "video/mp4";
        int dot = lower.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < lower.length()) {
            String ext = lower.substring(dot + 1);
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (m != null && !m.isEmpty()) return m;
        }
        return "*/*";
    }

    public static void openWithThirdPartyApp(Activity activity, File rootHomeDir, File targetFile) {
        try {
            if (!targetFile.exists()) {
                Toast.makeText(activity, "文件不存在：" + targetFile.getName(), Toast.LENGTH_SHORT).show();
                return;
            }
            Uri uri = buildUri(activity, rootHomeDir, targetFile);
            String mime = guessMimeType(targetFile.getName());
            Intent viewIntent = new Intent(Intent.ACTION_VIEW);
            viewIntent.setDataAndType(uri, mime);
            viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(viewIntent, "选择第三方软件打开 " + targetFile.getName());
            activity.startActivity(chooser);
        } catch (Exception e) {
            Toast.makeText(activity, "无法打开文件：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    public static void shareFile(Activity activity, File rootHomeDir, File targetFile) {
        try {
            if (!targetFile.exists()) {
                Toast.makeText(activity, "文件不存在：" + targetFile.getName(), Toast.LENGTH_SHORT).show();
                return;
            }
            Uri uri = buildUri(activity, rootHomeDir, targetFile);
            String mime = guessMimeType(targetFile.getName());
            Intent sendIntent = new Intent(Intent.ACTION_SEND);
            sendIntent.setType(mime);
            sendIntent.putExtra(Intent.EXTRA_STREAM, uri);
            sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(sendIntent, "分享或导出 " + targetFile.getName()));
        } catch (Exception e) {
            Toast.makeText(activity, "分享失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    public static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        return String.format(Locale.US, "%.2f MB", kb / 1024.0);
    }

    private File resolveFile(Uri uri, boolean mustExist) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null) throw new FileNotFoundException("No context");
        java.util.List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() < 2) {
            throw new FileNotFoundException("Invalid path: " + uri);
        }
        String rootKey = segs.get(0);
        File baseDir;
        if ("root".equals(rootKey)) {
            baseDir = new File(ctx.getFilesDir(), "ubuntu-rootfs/root");
        } else if ("share".equals(rootKey)) {
            baseDir = new File(UbuntuSandboxManager.SHARE_DIR_PATH);
        } else if ("cache".equals(rootKey)) {
            baseDir = new File(ctx.getCacheDir(), "camera");
        } else {
            throw new FileNotFoundException("Invalid root: " + rootKey);
        }
        StringBuilder rel = new StringBuilder();
        for (int i = 1; i < segs.size(); i++) {
            if (i > 1) rel.append("/");
            rel.append(segs.get(i));
        }
        try {
            File baseCanon = baseDir.getCanonicalFile();
            File target = new File(baseCanon, rel.toString()).getCanonicalFile();
            if (!target.getPath().startsWith(baseCanon.getPath())) {
                throw new FileNotFoundException("Forbidden path");
            }
            if (mustExist && (!target.exists() || !target.isFile())) {
                throw new FileNotFoundException("File not found: " + target.getName());
            }
            if (!mustExist && target.getParentFile() != null) {
                target.getParentFile().mkdirs();
            }
            return target;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    @Override
    public boolean onCreate() { return true; }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolveFile(uri, true);
            String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor cursor = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
                else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
                else row[i] = null;
            }
            cursor.addRow(row);
            return cursor;
        } catch (Exception e) {
            return new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, 0);
        }
    }

    @Override
    public String getType(Uri uri) {
        try {
            return guessMimeType(resolveFile(uri, false).getName());
        } catch (Exception e) {
            return "*/*";
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        boolean write = mode != null && (mode.contains("w") || mode.contains("t"));
        File f = resolveFile(uri, !write);
        int flags = write
            ? (ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE | ParcelFileDescriptor.MODE_READ_WRITE)
            : ParcelFileDescriptor.MODE_READ_ONLY;
        return ParcelFileDescriptor.open(f, flags);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
