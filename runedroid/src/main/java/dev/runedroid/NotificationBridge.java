package dev.runedroid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.FileObserver;
import android.util.Log;

import com.termux.x11.MainActivity;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Turns RuneLite's desktop notifications (idle, low HP, inventory full…) into Android ones.
 * The environment's notify-send writes one small file per notification into a folder we watch.
 */
final class NotificationBridge {
    private static final String CHANNEL = "runedroid_alerts";
    private static final String TAG = "RuneDroidNotify";

    private final Context ctx;
    private final File dir;
    private final Settings settings;
    private FileObserver observer;
    private int nextId = 1000;

    NotificationBridge(Context ctx, File dir) {
        this.ctx = ctx.getApplicationContext();
        this.dir = dir;
        this.settings = new Settings(ctx);
    }

    @SuppressWarnings("deprecation") // FileObserver(String) is the one that exists on API 26-28
    void start() {
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File[] stale = dir.listFiles();
        if (stale != null) for (File f : stale) //noinspection ResultOfMethodCallIgnored
            f.delete();

        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, ctx.getString(R.string.rd_alerts_channel),
                NotificationManager.IMPORTANCE_HIGH);
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);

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
        String text;
        try {
            text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return; // already handled (MOVED_TO and CLOSE_WRITE can both fire)
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        boolean wasAfk = ControlOverlay.afk;
        if (wasAfk) ControlOverlay.wakeFromAfk(true); // a RuneLite alert lights the AFK screen up
        if (!settings.notifications()) return;
        if (ControlOverlay.gameVisible && !wasAfk && !settings.notifyWhilePlaying()) return;

        int nl = text.indexOf('\n');
        String title = nl >= 0 ? text.substring(0, nl) : "RuneLite";
        String body = nl >= 0 ? text.substring(nl + 1) : text;

        PendingIntent open = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.rd_notification)
                .setContentTitle(title.isEmpty() ? "RuneLite" : title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build();
        try {
            ctx.getSystemService(NotificationManager.class).notify(nextId++, n);
        } catch (Exception e) {
            Log.w(TAG, "notify failed", e);
        }
    }

    void stop() {
        if (observer != null) observer.stopWatching();
    }
}
