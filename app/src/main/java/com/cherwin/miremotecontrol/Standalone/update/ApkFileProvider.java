package com.cherwin.miremotecontrol.Standalone.update;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 自实现的文件 Provider（纯 Java 工程无 AndroidX，无法用 androidx FileProvider）。
 *
 * 只暴露 cacheDir/updates/ 下的单个文件（下载好的更新 APK），
 * URI 形如 content://<包名>.fileprovider/updates/<文件名>.apk。
 * Manifest 中 exported=false + grantUriPermissions=true，安装 Intent 靠
 * FLAG_GRANT_READ_URI_PERMISSION 临时授权给系统安装器读取。
 */
public class ApkFileProvider extends ContentProvider {

    public static final String APK_MIME = "application/vnd.android.package-archive";

    /** 与 AndroidManifest.xml 中 provider 的 authorities 保持一致（包名 + .fileprovider）。 */
    public static String authority(Context ctx) {
        return ctx.getPackageName() + ".fileprovider";
    }

    /** 为 cacheDir/updates/ 下的文件生成 content URI。 */
    public static Uri uriFor(Context ctx, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(authority(ctx))
                .appendPath("updates")
                .appendPath(file.getName())
                .build();
    }

    @Override public boolean onCreate() {
        return true;
    }

    /** 把 URI 解析为 cacheDir/updates/ 下的真实文件，拒绝任何越界路径。 */
    private File resolve(Uri uri) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null) throw new FileNotFoundException("no context");
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty()
                || name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new FileNotFoundException("bad name: " + name);
        }
        try {
            File dir = new File(ctx.getCacheDir(), "updates").getCanonicalFile();
            File file = new File(dir, name).getCanonicalFile();
            if (!dir.equals(file.getParentFile())) {
                throw new FileNotFoundException("outside updates dir: " + name);
            }
            return file;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException(String.valueOf(e));
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (mode != null && !mode.startsWith("r")) {
            throw new FileNotFoundException("read-only provider, mode=" + mode);
        }
        File file = resolve(uri);
        if (!file.isFile()) throw new FileNotFoundException(file.getAbsolutePath());
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name != null && name.toLowerCase().endsWith(".apk")) return APK_MIME;
        return "application/octet-stream";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File file = resolve(uri);
            if (file.isFile()) {
                cursor.addRow(new Object[]{file.getName(), file.length()});
            }
        } catch (FileNotFoundException ignored) {
            // 返回空 cursor
        }
        return cursor;
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read-only provider");
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only provider");
    }

    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only provider");
    }
}
