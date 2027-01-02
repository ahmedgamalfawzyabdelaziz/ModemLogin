package com.ahmed.modemlogin;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves exactly one verified update APK from the app's private files directory to the
 * system installer, read only. The file name is a strict whitelist shape and the
 * canonical path must stay inside filesDir/update; nothing else is reachable here.
 */
public class UpdateFileProvider extends ContentProvider {

    static final String AUTHORITY = "com.ahmed.modemlogin.update";
    static final String DIR = "update";
    static final String MIME = "application/vnd.android.package-archive";

    static Uri uriFor(String name) {
        return Uri.parse("content://" + AUTHORITY + "/" + name);
    }

    static boolean validName(String name) {
        if (name == null) return false;
        // ModemLogin-<digits.dots>-no-pagepack.apk and nothing else.
        if (!name.startsWith("ModemLogin-") || !name.endsWith("-no-pagepack.apk")) return false;
        String version = name.substring("ModemLogin-".length(),
                name.length() - "-no-pagepack.apk".length());
        return UpdaterCore.parseVersion(version) != null
                && version.equals(UpdaterCore.versionText(version));
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!validName(name) || getContext() == null) {
            throw new FileNotFoundException("not an update file");
        }
        File dir = new File(getContext().getFilesDir(), DIR);
        File file = new File(dir, name);
        try {
            String dirPath = dir.getCanonicalPath();
            String filePath = file.getCanonicalPath();
            if (!filePath.startsWith(dirPath + File.separator)) {
                throw new FileNotFoundException("outside update directory");
            }
        } catch (java.io.IOException e) {
            throw new FileNotFoundException("update path");
        }
        return file;
    }

    @Override
    public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !"r".equals(mode) && !"rt".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return validName(uri.getLastPathSegment()) ? MIME : null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        try {
            File file = fileFor(uri);
            MatrixCursor cursor = new MatrixCursor(
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            cursor.addRow(new Object[]{file.getName(), file.length()});
            return cursor;
        } catch (FileNotFoundException e) {
            return null;
        }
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
