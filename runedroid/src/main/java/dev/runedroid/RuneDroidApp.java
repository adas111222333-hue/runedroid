package dev.runedroid;

import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.termux.x11.LorieApp;

/**
 * Extends Termux:X11's Application (its code casts getApplicationContext() to LorieApp),
 * sets up game-friendly defaults and hooks the in-game control-mode button.
 */
public class RuneDroidApp extends LorieApp {
    private static final String DEFAULTS_VERSION_KEY = "rd_defaults_version";
    private static final int DEFAULTS_VERSION = 3;

    @Override
    public void onCreate() {
        installCrashRecorder();
        super.onCreate();
        applyDefaults();
        installConnectionLog();
        registerActivityLifecycleCallbacks(new ControlOverlay());
    }

    /** Termux:X11's connection events (connect / disconnect / stalls) go to logs/conn.log for Share log. */
    private void installConnectionLog() {
        java.io.File f = new java.io.File(new Paths(this).logs, "conn.log");
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US);
        com.termux.x11.MainActivity.rdLog = msg -> {
            synchronized (RuneDroidApp.class) {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    f.getParentFile().mkdirs();
                    boolean append = f.length() < 200_000;
                    try (java.io.FileWriter w = new java.io.FileWriter(f, append)) {
                        w.write(fmt.format(new java.util.Date()) + " " + msg + "\n");
                    }
                } catch (java.io.IOException ignored) {}
            }
        };
    }

    /** Saves the stack trace of an app crash to logs/crash.txt so "Share log" can include it. */
    private void installCrashRecorder() {
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 20_000) // StackOverflowError traces are huge; keep head and tail
                    trace = trace.substring(0, 10_000) + "\n   ... (cut) ...\n" + trace.substring(trace.length() - 8_000);
                sw = new java.io.StringWriter();
                sw.write(trace);
                java.io.File f = new java.io.File(new Paths(this).logs, "crash.txt");
                RootfsInstaller.writeText(f, "RuneDroid " + BuildConfig.VERSION_NAME + " " + BuildConfig.GIT_SHA
                        + "\n" + new java.util.Date() + " on thread " + thread.getName() + "\n\n" + sw);
            } catch (Throwable ignored) {}
            if (previous != null) previous.uncaughtException(thread, e);
        });
    }

    private void applyDefaults() {
        PreferenceManager.setDefaultValues(this, R.xml.runedroid_prefs, true);

        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(this);
        int have = p.getInt(DEFAULTS_VERSION_KEY, 0);
        if (have >= DEFAULTS_VERSION)
            return;
        if (have >= 1) {
            // v2: no 300 ms wait after taps in cursor mode.
            // v3: RuneDroid fits the game above the keyboard itself (Termux:X11's Reseed left a gap),
            //     and Termux:X11's extra-keys bar is off (the quick-key bar replaces it).
            p.edit().putBoolean("tapToMove", false).putBoolean("Reseed", false)
                    .putBoolean("showAdditionalKbd", false)
                    .putInt(DEFAULTS_VERSION_KEY, DEFAULTS_VERSION).apply();
            return;
        }

        // Termux:X11 display/input settings that make sense for a game instead of a desktop.
        p.edit()
                .putBoolean("fullscreen", true)
                .putBoolean("hideCutout", true)
                .putString("forceOrientation", "landscape")
                .putString("screenIdleTimeout", "never")
                .putString("touchMode", "1")                 // 1 = trackpad cursor, 2 = tap to click
                .putBoolean("additionalKbdVisible", false)   // extra-keys bar hidden until swiped down
                .putBoolean("clipboardEnable", true)
                .putBoolean("tapToMove", false)   // tapToMove waits ~300 ms after every tap for a double-tap
                .putBoolean("Reseed", false)      // RuneDroid fits the game above the keyboard itself
                .putBoolean("showAdditionalKbd", false) // quick-key bar replaces Termux:X11's extra keys
                .putInt(DEFAULTS_VERSION_KEY, DEFAULTS_VERSION)
                .apply();
    }
}
