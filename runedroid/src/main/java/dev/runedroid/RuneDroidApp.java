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
    private static final int DEFAULTS_VERSION = 2;

    @Override
    public void onCreate() {
        super.onCreate();
        applyDefaults();
        registerActivityLifecycleCallbacks(new ControlOverlay());
    }

    private void applyDefaults() {
        PreferenceManager.setDefaultValues(this, R.xml.runedroid_prefs, true);

        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(this);
        int have = p.getInt(DEFAULTS_VERSION_KEY, 0);
        if (have >= DEFAULTS_VERSION)
            return;
        if (have == 1) {
            // v2: no 300 ms wait after taps in cursor mode, and the game shrinks above the keyboard.
            p.edit().putBoolean("tapToMove", false).putBoolean("Reseed", true)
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
                .putBoolean("Reseed", true)       // shrink the game above the soft keyboard
                .putInt(DEFAULTS_VERSION_KEY, DEFAULTS_VERSION)
                .apply();
        Settings.applyRenderScale(p, p.getString(Settings.RENDER_SCALE, "200"));
    }
}
