package dev.runedroid;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/** Preference keys and typed getters. Keys without the rd_ prefix belong to Termux:X11. */
public final class Settings {
    public static final String TOUCH_MODE = "touchMode";          // Termux:X11: "1" trackpad, "2" simulated touchscreen
    public static final String SHOW_ARROWS = "rd_show_arrows";
    public static final String SHOW_CAMERA = "rd_show_camera";
    public static final String SHOW_KEYBOARD = "rd_show_keyboard_button";
    public static final String BUTTON_SIZE = "rd_button_size";
    public static final String BUTTON_OPACITY = "rd_button_opacity";
    public static final String CAMERA_SPEED = "rd_camera_speed";
    public static final String LONGPRESS_RIGHT = "rd_longpress_right";
    public static final String LONGPRESS_MS = "rd_longpress_ms";
    public static final String SHOW_RIGHT_BUTTON = "rd_show_right_button";
    public static final String SHOW_SHIFT = "rd_show_shift";
    public static final String PINCH_ZOOM = "rd_pinch_zoom";
    public static final String PINCH_INVERT = "rd_pinch_invert";
    public static final String TWO_FINGER_ROTATE = "rd_two_finger_rotate";
    public static final String SHOW_KEYBAR = "rd_show_keybar";
    public static final String KEYBAR_KEYS = "rd_keybar_keys";
    public static final String KEYBAR_COLLAPSED = "rd_keybar_collapsed";
    public static final String PINCH_SPEED = "rd_pinch_speed";
    public static final String INSTANT_TAP = "rd_instant_tap";
    public static final String KEYBOARD_MODE = "rd_keyboard_mode";
    public static final String KEYBOARD_LOCKED = "rd_keyboard_locked";
    public static final String SOUND = "rd_sound";
    public static final String SHRINK_FOR_KEYBOARD = "rd_shrink_for_keyboard";
    public static final String NOTIFY = "rd_notify";
    public static final String NOTIFY_PLAYING = "rd_notify_playing";
    public static final String BACKGROUND = "rd_background";
    public static final String SCREENSHOTS = "rd_screenshots";
    public static final String HAPTICS = "rd_haptics";
    public static final String UPDATE_CHECK = "rd_update_check";
    public static final String DEFAULT_KEYBAR = "Esc, Space, 1, 2, 3, 4, 5, Ctrl";
    public static final String RENDERER = "rd_renderer";
    public static final String PRESENT = "rd_present";
    public static final String RENDER_SCALE = "rd_render_scale";
    public static final String RENDER_SCALE_PORTRAIT = "rd_render_scale_portrait";
    public static final String UI_SCALE = "rd_ui_scale";
    public static final String HEAP = "rd_heap";
    public static final String ROOTFS_URL = "rd_rootfs_url";
    public static final String EXTRA_JVM = "rd_extra_jvm";
    public static final String EXTRA_ENV = "rd_extra_env";
    public static final String LEGACY_DRAWING = "rd_legacy_drawing";
    public static final String DEBUG_LOG = "rd_debug_log";

    public static final String MODE_CURSOR = "1";
    public static final String MODE_TAP = "2";

    private final SharedPreferences p;

    public Settings(Context ctx) {
        p = PreferenceManager.getDefaultSharedPreferences(ctx);
    }

    public SharedPreferences raw() { return p; }

    public String touchMode() { return p.getString(TOUCH_MODE, MODE_CURSOR); }
    public void setTouchMode(String mode) { p.edit().putString(TOUCH_MODE, mode).apply(); }
    public boolean showArrows() { return p.getBoolean(SHOW_ARROWS, false); }
    public boolean showCameraButton() { return p.getBoolean(SHOW_CAMERA, true); }
    public boolean showKeyboardButton() { return p.getBoolean(SHOW_KEYBOARD, true); }
    public int buttonSize() { return p.getInt(BUTTON_SIZE, 48); }
    public int buttonOpacity() { return p.getInt(BUTTON_OPACITY, 55); }
    public int cameraSpeed() { return p.getInt(CAMERA_SPEED, 100); }
    /** 0 off, 1 tap mode only, 2 both modes. */
    public int longPressRightMode() {
        switch (p.getString(LONGPRESS_RIGHT, "tap")) {
            case "off": return 0;
            case "both": return 2;
            default: return 1;
        }
    }
    public int longPressMs() { return p.getInt(LONGPRESS_MS, 450); }
    public boolean showRightButton() { return p.getBoolean(SHOW_RIGHT_BUTTON, true); }
    public boolean showShift() { return p.getBoolean(SHOW_SHIFT, true); }
    public boolean pinchZoom() { return p.getBoolean(PINCH_ZOOM, true); }
    public boolean pinchInvert() { return p.getBoolean(PINCH_INVERT, false); }
    public boolean twoFingerRotate() { return p.getBoolean(TWO_FINGER_ROTATE, true); }
    public boolean showKeybar() { return p.getBoolean(SHOW_KEYBAR, true); }
    public String keybarKeys() {
        String k = p.getString(KEYBAR_KEYS, DEFAULT_KEYBAR).trim();
        return k.isEmpty() ? DEFAULT_KEYBAR : k;
    }
    public int pinchSpeed() { return p.getInt(PINCH_SPEED, 100); }
    public boolean instantTap() { return p.getBoolean(INSTANT_TAP, false); }
    /** "system" = Android keyboard (game shrinks if "Reseed" is on), "builtin" = RuneDroid's docked keyboard. */
    public boolean builtinKeyboard() { return "builtin".equals(p.getString(KEYBOARD_MODE, "system")); }
    public boolean keyboardLocked() { return p.getBoolean(KEYBOARD_LOCKED, false); }
    public void setKeyboardLocked(boolean l) { p.edit().putBoolean(KEYBOARD_LOCKED, l).apply(); }
    public boolean notifications() { return p.getBoolean(NOTIFY, true); }
    public boolean notifyWhilePlaying() { return p.getBoolean(NOTIFY_PLAYING, false); }
    public boolean keepRunning() { return p.getBoolean(BACKGROUND, true); }
    public boolean screenshotsToGallery() { return p.getBoolean(SCREENSHOTS, true); }
    public boolean haptics() { return p.getBoolean(HAPTICS, true); }
    public boolean updateCheck() { return p.getBoolean(UPDATE_CHECK, true); }
    public boolean shrinkForKeyboard() { return p.getBoolean(SHRINK_FOR_KEYBOARD, true); }
    public boolean sound() { return p.getBoolean(SOUND, true); }
    public boolean keybarCollapsed() { return p.getBoolean(KEYBAR_COLLAPSED, false); }
    public void setKeybarCollapsed(boolean c) { p.edit().putBoolean(KEYBAR_COLLAPSED, c).apply(); }
    public String renderer() { return p.getString(RENDERER, "gpu"); }
    public String present() { return p.getString(PRESENT, "compat"); }
    public String uiScale() { return p.getString(UI_SCALE, "1"); }
    public String heap() { return p.getString(HEAP, "1024m"); }
    public String extraJvm() { return p.getString(EXTRA_JVM, "").trim(); }
    public String extraEnv() { return p.getString(EXTRA_ENV, ""); }
    public boolean legacyDrawing() { return p.getBoolean(LEGACY_DRAWING, false); }
    public boolean debugLog() { return p.getBoolean(DEBUG_LOG, false); }

    public String rootfsUrl() {
        String url = p.getString(ROOTFS_URL, "").trim();
        return url.isEmpty() ? BuildConfig.DEFAULT_ROOTFS_URL : url;
    }

    /** Smallest game screen (in X pixels) RuneLite fits in: game area + sidebar. */
    static final int MIN_GAME_W = 1040, MIN_GAME_H = 560;

    /** UI scale the running game was started with (may be lowered from the setting so RuneLite fits). */
    public static volatile float runningUiScale = 0;

    public float uiScaleValue() {
        try { return Math.max(1f, Float.parseFloat(uiScale())); } catch (NumberFormatException e) { return 1f; }
    }

    /** Biggest UI scale that still lets RuneLite fit on a w×h screen (at full resolution). */
    public static float maxUiScaleFor(int w, int h) {
        float m = Math.min(w / (float) MIN_GAME_W, h / (float) MIN_GAME_H);
        return Math.max(1f, (float) Math.floor(m * 4) / 4f); // in 0.25 steps
    }

    /** The UI scale to start the game with: the setting, lowered if the screen is too small for it. */
    public float launchUiScale(int screenW, int screenH) {
        String o = p.getString("forceOrientation", "landscape");
        int big = Math.max(screenW, screenH), small = Math.min(screenW, screenH);
        float max;
        if ("landscape".equals(o) || "reverse landscape".equals(o)) max = maxUiScaleFor(big, small);
        else if ("portrait".equals(o) || "reverse portrait".equals(o)) max = maxUiScaleFor(small, big);
        else max = Math.min(maxUiScaleFor(big, small), maxUiScaleFor(small, big));
        return Math.min(uiScaleValue(), max);
    }

    /**
     * Picks the render resolution for the current window. The setting for the orientation is the
     * preferred one ("auto" = 50%); if that would make the game screen too small for RuneLite
     * (portrait, split screen, floating windows) it goes sharper until RuneLite fits.
     */
    public void applyRenderScaleFor(int viewW, int viewH) {
        if (viewW <= 0 || viewH <= 0) return;
        boolean portrait = viewH > viewW;
        String v = portrait ? p.getString(RENDER_SCALE_PORTRAIT, "auto") : p.getString(RENDER_SCALE, "200");
        int preferred;
        try { preferred = Integer.parseInt(v); } catch (NumberFormatException e) { preferred = 200; }
        // The UI scale makes RuneLite need that many more pixels.
        float u = runningUiScale > 0 ? runningUiScale : uiScaleValue();
        int fit = (int) Math.min(viewW * 100 / (MIN_GAME_W * u), viewH * 100 / (MIN_GAME_H * u));
        int scale = Math.max(100, Math.min(preferred, fit));
        String mode = scale == 100 ? "native" : "scaled";
        if (p.getInt("displayScale", -1) != scale || !mode.equals(p.getString("displayResolutionMode", "")))
            applyRenderScale(p, String.valueOf(scale));
    }

    /**
     * Render scale is our own friendlier setting on top of Termux:X11's resolution options.
     * "100" = native screen resolution, "200" = half, etc. (Termux:X11 divides by scale/100).
     */
    public static void applyRenderScale(SharedPreferences p, String value) {
        int scale;
        try { scale = Integer.parseInt(value); } catch (NumberFormatException e) { scale = 200; }
        p.edit()
                .putString("displayResolutionMode", scale == 100 ? "native" : "scaled")
                .putInt("displayScale", scale)
                .apply();
    }
}
