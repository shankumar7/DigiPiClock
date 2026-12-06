package dev.digipiclock.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Hands files fetched for sharing to the app the user picked, and to nobody else: the provider is not
 * exported, so another app can read only the addresses it was granted, and only read them.
 */
public class Share extends ContentProvider {
    static final String AUTHORITY = "dev.digipiclock.app.share";

    static File root(android.content.Context context) {
        return new File(context.getCacheDir(), "share");
    }

    static Uri address(File file) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath(file.getParentFile().getName()).appendPath(file.getName()).build();
    }

    /** Copies from earlier shares, once whoever received them has had a day to read them. */
    static void sweep(android.content.Context context) {
        File[] batches = root(context).listFiles();
        if (batches == null) return;
        for (File batch : batches) {
            if (System.currentTimeMillis() - batch.lastModified() < 24 * 60 * 60 * 1000L) continue;
            File[] files = batch.listFiles();
            if (files != null) for (File f : files) f.delete();
            batch.delete();
        }
    }

    static String type(String name) {
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    private File file(Uri uri) throws FileNotFoundException {
        List<String> parts = uri.getPathSegments();
        if (parts.size() == 2) {
            try {
                File root = root(getContext()).getCanonicalFile();
                File f = new File(new File(root, parts.get(0)), parts.get(1)).getCanonicalFile();
                if (f.getPath().startsWith(root.getPath() + "/") && f.isFile()) return f;
            } catch (IOException ignored) {
                // not found, below
            }
        }
        throw new FileNotFoundException();
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] wanted, String selection, String[] args, String order) {
        String[] columns = wanted != null ? wanted : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns);
        try {
            File f = file(uri);
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = f.getName();
                else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = f.length();
            }
            cursor.addRow(row);
        } catch (FileNotFoundException ignored) {
            // an empty answer
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        String last = uri.getLastPathSegment();
        return last == null ? null : type(last);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
