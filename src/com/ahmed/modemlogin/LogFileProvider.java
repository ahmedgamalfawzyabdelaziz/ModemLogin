package com.ahmed.modemlogin;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.provider.OpenableColumns;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves exactly one kind of thing: a log .txt the app wrote into its own cache directory, read
 * only, and only for the share sheet. There is no support library here, so this is the smallest
 * provider that gives the share target a readable stream.
 */
public class LogFileProvider extends ContentProvider {

    static final String AUTHORITY = "com.ahmed.modemlogin.logs";
    static final String DIR = "logshare";

    static Uri uriFor(String name) {
        return Uri.parse("content://" + AUTHORITY + "/" + name);
    }

    @Override
    public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || name.length() == 0 || name.indexOf('/') >= 0 || name.indexOf("..") >= 0
                || !name.endsWith(".txt")) {
            throw new FileNotFoundException("not a log file");
        }
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        File dir = new File(getContext().getCacheDir(), DIR);
        File f = new File(dir, name);
        try {
            String dirPath = dir.getCanonicalPath();
            String filePath = f.getCanonicalPath();
            if (!filePath.startsWith(dirPath + File.separator))
                throw new FileNotFoundException("not a log file");
        } catch (java.io.IOException e) {
            throw new FileNotFoundException("not a log file");
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) { return "text/plain"; }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
            String sortOrder) {
        String name = uri.getLastPathSegment();
        if (name == null || name.indexOf('/') >= 0 || name.indexOf("..") >= 0
                || !name.endsWith(".txt")) return null;
        File f = new File(new File(getContext().getCacheDir(), DIR), name);
        MatrixCursor cursor = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        cursor.addRow(new Object[]{name, f.isFile() ? f.length() : 0L});
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
