package cn.chinesetv.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

public final class ApkFileProvider extends ContentProvider {
    static final String AUTHORITY = "cn.chinesetv.app.apkprovider";
    static final String UPDATE_FILE_NAME = "chinesetv-update.apk";
    private static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    private static final String DATA_COLUMN = "_data";

    static File getUpdateApkFile(Context context) {
        File extDir = context.getExternalCacheDir();
        if (isWritableDirectory(extDir)) {
            return new File(extDir, UPDATE_FILE_NAME);
        }
        File internalDir = context.getCacheDir();
        if (internalDir != null && !internalDir.exists()) {
            internalDir.mkdirs();
        }
        return new File(internalDir, UPDATE_FILE_NAME);
    }

    private static boolean isWritableDirectory(File dir) {
        if (dir == null) {
            return false;
        }
        if (!dir.exists() && !dir.mkdirs()) {
            return false;
        }
        return dir.isDirectory() && dir.canWrite();
    }

    static Uri getUpdateApkUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + UPDATE_FILE_NAME);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return APK_MIME_TYPE;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        Context context = getContext();
        if (context == null) {
            return null;
        }
        File file = getUpdateApkFile(context);
        String[] cols = projection != null && projection.length > 0
                ? projection
                : new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE };
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = UPDATE_FILE_NAME;
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = file.exists() ? file.length() : 0L;
            } else if (DATA_COLUMN.equals(cols[i])) {
                row[i] = file.getAbsolutePath();
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolveAuthorizedApkFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolveAuthorizedApkFile(uri);
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        return new AssetFileDescriptor(pfd, 0L, file.length());
    }

    private File resolveAuthorizedApkFile(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Context unavailable");
        }
        String path = uri != null ? uri.getPath() : null;
        if (path == null || !("/" + UPDATE_FILE_NAME).equals(path)) {
            throw new FileNotFoundException("Unsupported URI: " + uri);
        }
        File file = getUpdateApkFile(context);
        if (!file.exists() || file.length() <= 0L) {
            throw new FileNotFoundException("Update APK not found");
        }
        return file;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
