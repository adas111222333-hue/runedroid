package dev.runedroid;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Opens links from RuneLite (wiki lookups, plugin pages, the RuneLite account login…) in the
 * Android browser. RuneLite runs xdg-open for links on Linux; the environment's xdg-open writes
 * the address into a folder we watch (see start-runelite.sh).
 */
final class LinkBridge {
    private static final String TAG = "RuneDroidLinks";

    private final Context ctx;
    private final File dir;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FileObserver observer;

    LinkBridge(Context ctx, File dir) {
        this.ctx = ctx.getApplicationContext();
        this.dir = dir;
    }

    @SuppressWarnings("deprecation") // FileObserver(String) is the one that exists on API 26-28
    void start() {
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File[] stale = dir.listFiles();
        if (stale != null) for (File f : stale) //noinspection ResultOfMethodCallIgnored
            f.delete();
        observer = new FileObserver(dir.getAbsolutePath(), FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
            @Override
            public void onEvent(int event, String name) {
                if (name == null || !name.endsWith(".txt")) return;
                handle(new File(dir, name));
            }
        };
        observer.startWatching();
    }

    private synchronized void handle(File f) {
        String url;
        try {
            url = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return; // already handled (MOVED_TO and CLOSE_WRITE can both fire)
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        // Only web links: nothing from inside the environment gets to fire arbitrary Android intents.
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (url.length() > 8192 || !(lower.startsWith("https://") || lower.startsWith("http://"))) return;
        final String link = url;
        ui.post(() -> {
            try {
                // In split screen: in the other half, without the game leaving its half.
                ControlOverlay.startFromGame(ctx, new Intent(Intent.ACTION_VIEW, Uri.parse(link))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), true);
            } catch (ActivityNotFoundException e) {
                Toast.makeText(ctx, R.string.rd_no_browser, Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Log.w(TAG, "open " + link, e);
            }
        });
    }

    void stop() {
        if (observer != null) observer.stopWatching();
    }
}
