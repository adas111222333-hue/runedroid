package dev.runedroid;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Copies screenshots RuneLite takes during a session (level ups, drops, clues…) from
 * ~/.runelite/screenshots into the phone's gallery under Pictures/RuneDroid.
 */
final class ScreenshotSync {
    private static final String TAG = "RuneDroidShots";

    private final Context ctx;
    private final File root;
    private final long since = System.currentTimeMillis() - 5_000;
    private final Set<String> copied = new HashSet<>();
    private final Map<String, Long> lastSize = new HashMap<>();
    private volatile boolean running;

    ScreenshotSync(Context ctx, File root) {
        this.ctx = ctx.getApplicationContext();
        this.root = root;
    }

    void start() {
        if (Build.VERSION.SDK_INT < 29) return; // MediaStore without storage permission needs Android 10+
        running = true;
        new Thread(() -> {
            while (running) {
                try {
                    scan(root);
                } catch (Exception e) {
                    Log.w(TAG, "scan", e);
                }
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            }
        }, "runedroid-screenshots").start();
    }

    void stop() {
        running = false;
    }

    private void scan(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                scan(f);
                continue;
            }
            String path = f.getAbsolutePath();
            if (!f.getName().toLowerCase().endsWith(".png") || f.lastModified() < since || copied.contains(path))
                continue;
            // Only copy once the file stopped growing (RuneLite may still be writing it).
            Long prev = lastSize.put(path, f.length());
            if (prev == null || prev != f.length() || f.length() == 0)
                continue;
            if (copy(f)) copied.add(path);
        }
    }

    private boolean copy(File f) {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, f.getName());
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RuneDroid");
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) return false;
        try (InputStream in = new FileInputStream(f); OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) throw new java.io.IOException("no output stream");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            cr.delete(uri, null, null);
            Log.w(TAG, "copy " + f, e);
            return false;
        }
        v.clear();
        v.put(MediaStore.Images.Media.IS_PENDING, 0);
        cr.update(uri, v, null, null);
        return true;
    }
}
