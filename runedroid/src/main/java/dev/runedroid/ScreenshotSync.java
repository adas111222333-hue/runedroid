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
    private final File[] roots;
    private final long since = System.currentTimeMillis() - 5_000;
    private final Set<String> copied = new HashSet<>();
    private final Map<String, Long> lastSize = new HashMap<>();
    private volatile boolean running;
    private Thread thread;

    /** roots: the first client's screenshots folder, and the second client's if it has its own. */
    ScreenshotSync(Context ctx, File... roots) {
        this.ctx = ctx.getApplicationContext();
        this.roots = roots;
    }

    void start() {
        if (Build.VERSION.SDK_INT < 29) return; // MediaStore without storage permission needs Android 10+
        running = true;
        thread = new Thread(() -> {
            while (running) {
                scanAll(false);
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            }
        }, "runedroid-screenshots");
        thread.start();
    }

    /** One last look a moment after the game stops, so a screenshot from its last seconds isn't left behind. */
    void stop() {
        if (!running) return;
        running = false;
        Thread t = thread;
        if (t != null) t.interrupt();
        new Thread(() -> {
            try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
            scanAll(true);
        }, "runedroid-screenshots-last").start();
    }

    private synchronized void scanAll(boolean last) {
        for (File r : roots) {
            // A second client's folder that's just a link to the first one's is the same pictures.
            if (r == null || java.nio.file.Files.isSymbolicLink(r.toPath())) continue;
            try {
                scan(r, last);
            } catch (Exception e) {
                Log.w(TAG, "scan", e);
            }
        }
    }

    private void scan(File dir, boolean last) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                scan(f, last);
                continue;
            }
            String path = f.getAbsolutePath();
            if (!f.getName().toLowerCase().endsWith(".png") || f.lastModified() < since || copied.contains(path))
                continue;
            // Only copy once the file stopped growing (RuneLite may still be writing it).
            Long prev = lastSize.put(path, f.length());
            boolean settled = prev != null && prev == f.length()
                    || last && System.currentTimeMillis() - f.lastModified() > 1000; // the game is gone: nobody writes now
            if (!settled || f.length() == 0)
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
