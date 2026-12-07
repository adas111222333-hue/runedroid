package dev.runedroid;

import java.io.File;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/** Preference keys and typed getters. Keys without the rd_ prefix belong to Termux:X11. */
public final class Settings {
    public static final String TOUCH_MODE = "touchMode";          // Termux:X11: "1" trackpad, "2" simulated touchscreen
    public static final String SHOW_CAMERA = "rd_show_camera";
    public static final String SHOW_SCROLL = "rd_show_scroll";
    public static final String SHOW_KEYBOARD = "rd_show_keyboard_button";
    public static final String BUTTON_SIZE = "rd_button_size";
    public static final String BUTTON_OPACITY = "rd_button_opacity";
    public static final String CAMERA_SPEED = "rd_camera_speed";
    public static final String CAMERA_STYLE = "rd_camera_style";
    public static final String LONGPRESS_RIGHT = "rd_longpress_right";
    public static final String LONGPRESS_MS = "rd_longpress_ms";
    /** How far a finger may move during a tap and still count as one, mm. */
    public static final String TAP_WIGGLE = "rd_tap_wiggle";
    /** Long-press menu: slide to an option and lift to pick it. */
    public static final String MENU_SLIDE = "rd_menu_slide_pick"; // was rd_menu_slide (on by default)
    public static final String SHOW_RIGHT_BUTTON = "rd_show_right_button";
    public static final String SHOW_SHIFT = "rd_show_shift";
    public static final String PINCH_ZOOM = "rd_pinch_zoom";
    public static final String PINCH_INVERT = "rd_pinch_invert";
    public static final String TWO_FINGER_ROTATE = "rd_two_finger_rotate";
    /** Two-finger camera drag holds arrow keys (like the camera stick) instead of the mouse. */
    public static final String TWO_FINGER_KEYS = "rd_two_finger_keys";
    /** Touch-to-click: a quick one-finger drag on the game world turns the camera. */
    public static final String WORLD_DRAG_CAMERA = "rd_world_drag_camera";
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
    public static final String BATTERY_SAVER = "rd_battery_saver";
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
    private final Context ctx;

    public Settings(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        p = PreferenceManager.getDefaultSharedPreferences(ctx);
    }

    /** Two RuneLite clients side by side (a second character), placed by RuneDroid. */
    public static final String DUAL = "rd_dual_clients";
    public boolean dualClients() { return p.getBoolean(DUAL, false); }
    /** Two clients will actually start: switched on and a second character is logged in. */
    /** Small FPS / battery / temperature readout while playing (quick settings). */
    public static final String SHOW_STATS = "rd_show_stats";
    public boolean showStats() { return p.getBoolean(SHOW_STATS, false); }

    /** AFK screen: light up again before the game's 5-minute AFK logout. */
    public static final String AFK_WAKE = "rd_afk_wake";
    public boolean afkWake() { return p.getBoolean(AFK_WAKE, true); }
    /** AFK screen by itself after this many minutes without input (0 = never). */
    public static final String AUTO_AFK = "rd_auto_afk";
    public int autoAfkMinutes() {
        try { return Math.max(0, Integer.parseInt(p.getString(AUTO_AFK, "0"))); } catch (NumberFormatException e) { return 0; }
    }
    /** Split screen: background frame rate while the other app is the one being used. */
    public static final String SPLIT_SAVER = "rd_split_saver";
    public boolean splitSaver() { return p.getBoolean(SPLIT_SAVER, false); }
    /** Links from the game (wiki lookups…) open beside it, starting split screen if needed. */
    public static final String LINKS_BESIDE = "rd_links_beside";
    /** Quick settings → Beside the game: the apps picked there (package names, comma-separated). */
    public static final String BESIDE_APPS = "rd_beside_apps";
    public boolean linksBeside() { return p.getBoolean(LINKS_BESIDE, true); }

    /** Android's own game mode (Game Dashboard) is set to battery saving for this app. */
    static volatile boolean androidBatteryMode;

    /** Two clients on screen: side by side, one above the other, or whatever fits best — per orientation. */
    public static final String TWO_LAYOUT_LAND = "rd_two_layout_land", TWO_LAYOUT_PORT = "rd_two_layout_port";
    public static final String LAYOUT_SIDE = "side", LAYOUT_STACK = "stack", LAYOUT_AUTO = "auto";
    public String twoLayout(boolean portrait) {
        return portrait ? p.getString(TWO_LAYOUT_PORT, LAYOUT_STACK) : p.getString(TWO_LAYOUT_LAND, LAYOUT_SIDE);
    }
    public void setTwoLayout(boolean portrait, String v) {
        p.edit().putString(portrait ? TWO_LAYOUT_PORT : TWO_LAYOUT_LAND, v).apply();
    }

    /** Two clients: start every client at the size that fits next to the other (no reopening needed). */
    public static final String KEEP_ROOM = "rd_two_keep_room";
    public boolean keepRoomForSecond() { return p.getBoolean(KEEP_ROOM, true); }

    public boolean dualActive() { return dualClients() && new Paths(ctx).credentials2().isFile(); }

    /**
     * The part of a w×h game screen one RuneLite may get: all of it, or with two clients half
     * (side by side when it's wider than tall, one above the other otherwise). The UI scale is
     * picked for this at the start, so a second client can be opened later and still fit.
     */
    int[] clientArea(int w, int h) {
        return clientArea(w, h, dualActive());
    }

    /** dual: as one of two side by side / stacked, otherwise the whole screen. */
    static int[] clientArea(int w, int h, boolean dual) {
        if (!dual) return new int[]{w, h};
        return w >= h ? new int[]{w / 2, h} : new int[]{w, h / 2};
    }

    public SharedPreferences raw() { return p; }

    /** What you hear (quick settings → Sound): the client you're using, client 1, client 2, both, or nothing. */
    public static final String SOUND_FROM = "rd_sound_from";
    public static final String SOUND_FOLLOW = "follow", SOUND_BOTH = "both", SOUND_OFF = "off";
    public String soundFrom() { return p.getString(SOUND_FROM, SOUND_FOLLOW); }
    public void setSoundFrom(String v) {
        SharedPreferences.Editor e = p.edit().putString(SOUND_FROM, v);
        if (!SOUND_OFF.equals(v)) e.putString(SOUND_FROM + "_last", v); // what "on" goes back to
        e.apply();
        AudioBridge.from = v;
    }
    public String soundFromLast() { return p.getString(SOUND_FROM + "_last", SOUND_FOLLOW); }

    // ------------------------------------------------------------ controller, stylus, extras

    /** Controller: left-stick cursor speed (%). */
    /** Gyro aiming with a controller: off, hold (while a button is held), always. */
    public static final String GYRO = "rd_gyro", GYRO_SPEED = "rd_gyro_speed", GYRO_BUTTON = "rd_gyro_button";
    public String gyroMode() { return p.getString(GYRO, GyroAim.OFF); }
    public int gyroSpeed() { return p.getInt(GYRO_SPEED, 100); }
    public String gyroButton() { return p.getString(GYRO_BUTTON, "r2"); }

    public static final String PAD_SPEED = "rd_pad_speed";
    public int padSpeed() { return p.getInt(PAD_SPEED, 100); }
    /** Controller: what X, Y, L2, R2 and R3 do ("space", "esc", "shift", "f1", "middle", "keyboard"…). */
    public String padButton(String which) {
        String def;
        switch (which) {
            case "x": def = "space"; break;
            case "y": def = "esc"; break;
            case "l2": def = "shift"; break;
            case "r2": def = "ctrl"; break;
            case "r3": def = "enter"; break;
            default: def = "none";
        }
        return p.getString("rd_pad_" + which, def);
    }

    /** A stylus works as a mouse: hover moves the cursor, touching clicks, the pen button right-clicks. */
    public static final String STYLUS_MOUSE = "rd_stylus_mouse";
    public boolean stylusMouse() { return p.getBoolean(STYLUS_MOUSE, true); }

    /** On-screen buttons fade when you haven't touched them for a few seconds. */
    public static final String FADE_IDLE = "rd_fade_idle";
    public boolean fadeIdle() { return p.getBoolean(FADE_IDLE, true); }

    /** Game volume per client (%), on top of the device volume. */
    public int gameVolume(int client) { return p.getInt("rd_volume_" + client, 100); }
    public void setGameVolume(int client, int percent) {
        p.edit().putInt("rd_volume_" + client, percent).apply();
        AudioBridge.setVolume(client, percent / 100f);
    }

    /** Battery mode: below 20% and not charging, the render resolution drops to save power. */
    public static final String LOW_BATTERY = "rd_low_battery";
    public boolean lowBatteryMode() { return p.getBoolean(LOW_BATTERY, true); }
    /** Battery mode is on right now (kept up to date while the game runs). */
    public static volatile boolean lowBatteryNow;

    /** Temperatures in: "auto" (the device's region), "c" or "f". */
    public static final String TEMP_UNIT = "rd_temp_unit";
    public boolean fahrenheit() {
        String u = p.getString(TEMP_UNIT, "auto");
        if ("c".equals(u)) return false;
        if ("f".equals(u)) return true;
        String country = java.util.Locale.getDefault().getCountry();
        return "US".equals(country) || "LR".equals(country) || "MM".equals(country);
    }

    /** A one-time "How to play" card was shown. */
    public static final String HOWTO_SEEN = "rd_howto_seen";

    /** The ⚙ quick settings button on the game screen (long-press 🖱 opens them too). */
    public static final String SHOW_QUICK = "rd_show_quick";
    public boolean showQuickButton() { return p.getBoolean(SHOW_QUICK, true); }
    /** Which clients Play starts with two characters logged in: "1", "2" or "12". */
    public static final String START_CLIENTS = "rd_start_clients";
    public String startClients() {
        String v = p.getString(START_CLIENTS, "12");
        return "1".equals(v) || "2".equals(v) ? v : "12";
    }
    public void setStartClients(String v) { p.edit().putString(START_CLIENTS, v).commit(); }
    public void setSound(boolean on) { p.edit().putBoolean(SOUND, on).apply(); }
    public void setBool(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }
    public void setString(String key, String v) { p.edit().putString(key, v).apply(); }
    public void setInt(String key, int v) { p.edit().putInt(key, v).apply(); }

    public String touchMode() { return p.getString(TOUCH_MODE, MODE_CURSOR); }
    public void setTouchMode(String mode) { p.edit().putString(TOUCH_MODE, mode).apply(); }
    public boolean showCameraButton() { return p.getBoolean(SHOW_CAMERA, true); }
    public boolean showScrollButton() { return p.getBoolean(SHOW_SCROLL, false); }
    public static final String SHOW_AFK = "rd_show_afk";
    /** The one-finger camera on / off button. */
    public static final String SHOW_WORLD_CAM = "rd_show_world_cam";
    /** Own on-screen key buttons, same names as the quick-key bar, comma separated ("" = none). */
    public static final String KEY_BUTTONS = "rd_key_buttons";
    public String keyButtons() { String v = p.getString(KEY_BUTTONS, ""); return v == null ? "" : v; }
    public boolean showAfkButton() { return p.getBoolean(SHOW_AFK, false); }
    public boolean showKeyboardButton() { return p.getBoolean(SHOW_KEYBOARD, true); }
    public int buttonSize() { return p.getInt(BUTTON_SIZE, 48); }
    public int buttonOpacity() { return p.getInt(BUTTON_OPACITY, 55); }
    public int cameraSpeed() { return p.getInt(CAMERA_SPEED, 100); }
    /** Camera button as a joystick that holds the arrow keys (instead of the middle mouse button). */
    public boolean cameraStick() { return "stick".equals(p.getString(CAMERA_STYLE, "mouse")); }
    /** 0 off, 1 tap mode only, 2 both modes. */
    public int longPressRightMode() {
        switch (p.getString(LONGPRESS_RIGHT, "tap")) {
            case "off": return 0;
            case "both": return 2;
            default: return 1;
        }
    }
    public int longPressMs() { return p.getInt(LONGPRESS_MS, 450); }
    public int tapWiggleMm() { return Math.max(1, Math.min(5, p.getInt(TAP_WIGGLE, 2))); }
    public boolean menuSlide() { return p.getBoolean(MENU_SLIDE, false); }
    /** The tap wiggle room in screen px (1 mm = 160/25.4 dp). */
    public float tapWigglePx(android.content.Context ctx) {
        return tapWiggleMm() * 160f / 25.4f * ctx.getResources().getDisplayMetrics().density;
    }
    public boolean showRightButton() { return p.getBoolean(SHOW_RIGHT_BUTTON, true); }
    public boolean showShift() { return p.getBoolean(SHOW_SHIFT, true); }
    public boolean pinchZoom() { return p.getBoolean(PINCH_ZOOM, true); }
    public boolean pinchInvert() { return p.getBoolean(PINCH_INVERT, false); }
    public boolean twoFingerRotate() { return p.getBoolean(TWO_FINGER_ROTATE, true); }
    public boolean twoFingerKeys() { return p.getBoolean(TWO_FINGER_KEYS, false); }
    public boolean worldDragCamera() { return p.getBoolean(WORLD_DRAG_CAMERA, false); }
    public boolean showKeybar() { return p.getBoolean(SHOW_KEYBAR, true); }
    public String keybarKeys() {
        String k = p.getString(KEYBAR_KEYS, DEFAULT_KEYBAR).trim();
        return k.isEmpty() ? DEFAULT_KEYBAR : k;
    }
    public int pinchSpeed() { return p.getInt(PINCH_SPEED, 100); }
    public boolean instantTap() { return p.getBoolean(INSTANT_TAP, false); }
    /** "system" = Android keyboard (game shrinks if "Reseed" is on), "builtin" = RuneDroid's docked keyboard. */
    public boolean builtinKeyboard() { return "builtin".equals(p.getString(KEYBOARD_MODE, "system")); }
    // Built-in keyboard layout: style, plus size/width/position per orientation ("port"/"land").
    public static final String KB_STYLE = "rd_kb_style";
    public static final String KB_SIDE = "rd_kb_side";
    public static final String KB_FLOAT_OPACITY = "rd_kb_float_opacity";
    public static final String[] KB_STYLES = {"full", "split", "one", "float"};
    public static final String FAST_START = "rd_fast_start";
    public static final String GL_THREAD = "rd_glthread";
    public static final String SUSTAINED = "rd_sustained";
    public boolean fastStart() { return p.getBoolean(FAST_START, true); }
    public boolean glThread() { return p.getBoolean(GL_THREAD, false); }
    public boolean sustained() { return p.getBoolean(SUSTAINED, false); }
    public static final String STICK_DEAD_ZONE = "rd_stick_dead_zone";
    /** Joystick centre square (does nothing), as % of the radius. */
    public int stickDeadZone() { return p.getInt(STICK_DEAD_ZONE, 35); }
    public static final String KB_THEME = "rd_kb_theme";
    public static final String KB_PREVIEW = "rd_kb_preview";
    public static final String HIDE_WITH_PERIPHERALS = "rd_hide_with_peripherals";
    public boolean kbPreview() { return p.getBoolean(KB_PREVIEW, true); }
    public static final String KB_HOLD_SYMBOLS = "rd_kb_hold_symbols";
    public boolean kbHoldSymbols() { return p.getBoolean(KB_HOLD_SYMBOLS, true); }
    public boolean hideWithPeripherals() { return p.getBoolean(HIDE_WITH_PERIPHERALS, true); }

    // A real mouse. Lock and speed are Termux:X11's own settings (same names), read live by its
    // input handler: locked, the mouse goes straight to the game and its speed can be set.
    public static final String MOUSE_LOCK = "pointerCapture";
    public static final String MOUSE_SPEED = "capturedPointerSpeedFactor"; // percent
    public static final String MOUSE_BACK = "rd_mouse_back", MOUSE_FORWARD = "rd_mouse_forward";
    public boolean mouseLock() { return p.getBoolean(MOUSE_LOCK, false); }
    public int mouseSpeed() { return p.getInt(MOUSE_SPEED, 100); }
    public String mouseBackName() { return p.getString(MOUSE_BACK, "space"); }
    public String mouseForwardName() { return p.getString(MOUSE_FORWARD, "shift"); }
    public int mouseBack() { return mouseAction(mouseBackName()); }
    public int mouseForward() { return mouseAction(mouseForwardName()); }

    /** A side-button setting → what TouchInputHandler does with it (a key code, or a mouse button). */
    static int mouseAction(String v) {
        switch (v) {
            case "off": return com.termux.x11.input.TouchInputHandler.RD_MB_OFF;
            case "right": return com.termux.x11.input.TouchInputHandler.RD_MB_RIGHT;
            case "middle": return com.termux.x11.input.TouchInputHandler.RD_MB_MIDDLE;
            default:
                int c = Keys.code(v);
                return c < 0 ? com.termux.x11.input.TouchInputHandler.RD_MB_OFF : c;
        }
    }
    /** "brown", "dark", or "auto" (follows the phone's dark mode). */
    public String kbTheme() { return p.getString(KB_THEME, "brown"); }
    public void setKbTheme(String v) { p.edit().putString(KB_THEME, v).apply(); }
    public String kbStyle() { return p.getString(KB_STYLE, "full"); }
    public void setKbStyle(String v) { p.edit().putString(KB_STYLE, v).apply(); }
    public boolean kbLeft() { return "left".equals(p.getString(KB_SIDE, "right")); }
    public void setKbLeft(boolean left) { p.edit().putString(KB_SIDE, left ? "left" : "right").apply(); }
    public int kbFloatOpacity() { return p.getInt(KB_FLOAT_OPACITY, 92); }
    /** Key height multiplier (dragging the ⤡ handle). */
    public float kbScale(String orient) { return p.getFloat("rd_kb_scale_" + orient, 1f); }
    /** Keyboard width as a share of the screen (a half, for split). */
    public float kbWidth(String orient, String style) {
        boolean port = "port".equals(orient);
        float def;
        switch (style) {
            case "split": def = port ? 0.49f : 0.34f; break;
            case "one": def = port ? 0.82f : 0.48f; break;
            case "float": def = port ? 0.92f : 0.55f; break;
            default: def = 1f;
        }
        return p.getFloat("rd_kb_w_" + orient + "_" + style, def);
    }
    public void setKbSize(String orient, String style, float scale, float width) {
        p.edit().putFloat("rd_kb_scale_" + orient, scale).putFloat("rd_kb_w_" + orient + "_" + style, width).apply();
    }
    /** Floating keyboard spot, as fractions of the free space (-1 = not placed yet). */
    public float kbFloatX(String orient) { return p.getFloat("rd_kb_fx_" + orient, -1f); }
    public float kbFloatY(String orient) { return p.getFloat("rd_kb_fy_" + orient, -1f); }
    public void setKbFloatPos(String orient, float fx, float fy) {
        p.edit().putFloat("rd_kb_fx_" + orient, fx).putFloat("rd_kb_fy_" + orient, fy).apply();
    }
    public void resetKbLayout() {
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_kb_scale_") || k.startsWith("rd_kb_w_") || k.startsWith("rd_kb_f")) e.remove(k);
        e.apply();
    }

    public boolean keyboardLocked() { return p.getBoolean(KEYBOARD_LOCKED, false); }
    public void setKeyboardLocked(boolean l) { p.edit().putBoolean(KEYBOARD_LOCKED, l).apply(); }
    public boolean notifications() { return p.getBoolean(NOTIFY, true); }
    public boolean notifyWhilePlaying() { return p.getBoolean(NOTIFY_PLAYING, false); }
    public boolean keepRunning() { return p.getBoolean(BACKGROUND, true); }
    /** Tell RuneLite it's in the background while the game isn't on screen (see XFocus). */
    public boolean batterySaver() { return p.getBoolean(BATTERY_SAVER, true); }
    public boolean screenshotsToGallery() { return p.getBoolean(SCREENSHOTS, true); }
    public boolean haptics() { return p.getBoolean(HAPTICS, true); }
    public boolean updateCheck() { return p.getBoolean(UPDATE_CHECK, true); }
    public boolean shrinkForKeyboard() { return p.getBoolean(SHRINK_FOR_KEYBOARD, true); }
    public boolean sound() { return p.getBoolean(SOUND, true); }
    public boolean keybarCollapsed() { return p.getBoolean(KEYBAR_COLLAPSED, false); }
    public void setKeybarCollapsed(boolean c) { p.edit().putBoolean(KEYBAR_COLLAPSED, c).apply(); }
    public String renderer() { return p.getString(RENDERER, "gpu"); }
    /** "The phone's own driver" (Venus through the GPU server), also on Adreno for testing. */
    public static final String RENDERER_PHONE = "phone";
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

    /** Smallest game screen (in X pixels) RuneLite fits in: game area + sidebar. The width has 8 px
     *  extra because the X server rounds its width down to a multiple of 8. */
    static final int MIN_GAME_W = 1048, MIN_GAME_H = 560;

    /** Where the UI scale of the running game is kept (Java can't change it while running). */
    static final String RUNNING_UI_SCALE = "rd_running_ui_scale", RUNNING_UI_SCALE_DUAL = "rd_running_ui_scale_dual";

    /** The UI scale a client gets when it starts alone on the screen. */
    public float soloUiScale() {
        float u = p.getFloat(RUNNING_UI_SCALE, 0f);
        return u > 0 ? u : uiScaleValue();
    }

    /** The UI scale setting (what you asked for). */
    public float uiScaleValue() {
        try { return Math.max(1f, Float.parseFloat(uiScale())); } catch (NumberFormatException e) { return 1f; }
    }

    /** Biggest UI scale RuneLite fits at on a w×h screen at full resolution (0.05 steps, at least 1). */
    public static float maxUiScaleFor(int w, int h) {
        float m = Math.min(w / (float) MIN_GAME_W, h / (float) MIN_GAME_H);
        return Math.max(1f, (float) Math.floor(m * 20f + 0.001f) / 20f);
    }

    /**
     * The UI scale to start the game with: the setting, lowered if RuneLite wouldn't fit at full
     * resolution in an orientation the game can turn to. Whatever is missing is made up by the
     * render resolution (see applyRenderScaleFor), so it still looks as big as it can.
     */
    public float launchUiScale(int screenW, int screenH) {
        return launchUiScale(screenW, screenH, dualActive());
    }

    /** dual: for a client sharing the screen with the other one. */
    public float launchUiScale(int screenW, int screenH, boolean dual) {
        String o = p.getString("forceOrientation", "landscape");
        int big = Math.max(screenW, screenH), small = Math.min(screenW, screenH);
        float max;
        int[] land = clientArea(big, small, dual), port = clientArea(small, big, dual);
        if ("landscape".equals(o) || "reverse landscape".equals(o)) max = maxUiScaleFor(land[0], land[1]);
        else if ("portrait".equals(o) || "reverse portrait".equals(o)) max = maxUiScaleFor(port[0], port[1]);
        else max = Math.min(maxUiScaleFor(land[0], land[1]), maxUiScaleFor(port[0], port[1]));
        return Math.min(uiScaleValue(), max);
    }

    /** Works out and remembers the UI scale for the game that's about to start. */
    /** The screen the game window opens on (a monitor or TV, or the phone's own). */
    public static final String GAME_DISPLAY = "rd_game_display";

    public float startUiScale(Context ctx) {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        android.view.Display d = null;
        int id = p.getInt(GAME_DISPLAY, android.view.Display.DEFAULT_DISPLAY);
        if (id != android.view.Display.DEFAULT_DISPLAY) {
            android.hardware.display.DisplayManager dms = ctx.getSystemService(android.hardware.display.DisplayManager.class);
            if (dms != null) d = dms.getDisplay(id); // sized for the TV, not the phone
        }
        if (d == null) d = ((android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
        d.getRealMetrics(dm);
        // Each client gets its UI scale when it starts: the whole screen's when it's alone, half
        // a screen's when the other one is open (or both start together).
        // Returns the one that fits either way (what an older environment uses for both).
        float dual = dualActive() ? launchUiScale(dm.widthPixels, dm.heightPixels, true)
                : launchUiScale(dm.widthPixels, dm.heightPixels, false);
        float solo = dualActive() && keepRoomForSecond() ? dual : launchUiScale(dm.widthPixels, dm.heightPixels, false);
        p.edit().putFloat(RUNNING_UI_SCALE, solo).putFloat(RUNNING_UI_SCALE_DUAL, dual).commit(); // the game window reads them right away
        writeClientScales(solo, dual);
        return dual;
    }

    /**
     * Settings changed while the game runs (UI scale, "Leave room for the second client"): the
     * next client that starts uses the new sizes. start-runelite.sh reads these files.
     */
    public void updateClientScales(Context ctx) {
        if (GameService.running) startUiScale(ctx);
    }

    private void writeClientScales(float solo, float dual) {
        File tmp = new File(new Paths(ctx).rootfs, "tmp");
        String[][] files = {{"rd-uiscale-solo", formatScale(solo)}, {"rd-uiscale-dual", formatScale(dual)}};
        for (String[] f : files) {
            try {
                java.nio.file.Files.write(new File(tmp, f[0]).toPath(), (f[1] + "\n").getBytes());
            } catch (java.io.IOException | RuntimeException ignored) {
                // no environment yet: the start script falls back to what it was started with
            }
        }
    }

    /** UI scale the running game was started with. */
    public float runningUiScale() {
        // The biggest one a running client actually got (each one picks it when it starts).
        float live = XTiler.biggestClientScale();
        if (live > 0) return live;
        // Not known yet (or an older environment, which starts every client with this one).
        float u = p.getFloat(RUNNING_UI_SCALE_DUAL, 0f);
        if (u <= 0) u = p.getFloat(RUNNING_UI_SCALE, 0f);
        return u > 0 ? u : uiScaleValue();
    }

    /** "1", "1.4", "2.25": how the scale is passed to Java. */
    public static String formatScale(float u) {
        String s = String.format(java.util.Locale.US, "%.2f", u);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /**
     * Picks the render resolution for the current window. The setting for the orientation is the
     * preferred one; if that would make the game screen too small for RuneLite (portrait, split
     * screen, floating windows, keyboard open) it goes sharper until RuneLite fits.
     * Only "Auto" may go blurrier than 50%: when the UI scale setting couldn't be used in full, Auto
     * makes the game as big as that setting asks. A picked resolution is kept as picked.
     */
    public void applyRenderScaleFor(int viewW, int viewH) {
        applyRenderScaleFor(viewW, viewH, 0);
    }

    /** keyboardH: a keyboard below the game takes that much height (the orientation stays the window's). */
    public void applyRenderScaleFor(int viewW, int fullH, int keyboardH) {
        if (viewW <= 0 || fullH <= 0) return;
        boolean portrait = fullH > viewW;
        int viewH = Math.max(1, fullH - Math.max(0, keyboardH));
        String v = portrait ? p.getString(RENDER_SCALE_PORTRAIT, "auto") : p.getString(RENDER_SCALE, "200");
        boolean auto = "auto".equals(v);
        int preferred;
        try { preferred = Integer.parseInt(v); } catch (NumberFormatException e) { preferred = 200; }
        float u = runningUiScale();
        // Two clients: side by side when the window is wider than tall, one above the other when
        // it's taller, unless RuneLite only fits the other way round (a short split-screen window
        // is wide but has no room for two RuneLites next to each other).
        // (Decided as if no keyboard were open, so the two don't swap places every time one opens.)
        float sideFitFull = Math.min((viewW / 2f) / (MIN_GAME_W * u), fullH / (MIN_GAME_H * u));
        float stackFitFull = Math.min(viewW / (MIN_GAME_W * u), (fullH / 2f) / (MIN_GAME_H * u));
        String layout = twoLayout(fullH > viewW); // your choice for this orientation, or "auto"
        boolean side = LAYOUT_SIDE.equals(layout) || (LAYOUT_AUTO.equals(layout) && (viewW >= fullH
                ? !(sideFitFull < 1f && stackFitFull > sideFitFull) : (stackFitFull < 1f && sideFitFull > stackFitFull)));
        // The way you picked has no room for both here even at full resolution (a split-screen
        // window is "landscape" but far too narrow for two RuneLites next to each other) while the
        // other way has: use that, instead of one client refusing to shrink and being hidden.
        if (side && sideFitFull < 1f && stackFitFull >= 1f) side = false;
        else if (!side && stackFitFull < 1f && sideFitFull >= 1f) side = true;
        XTiler.sideBySide = side ? 1 : 0;
        // Each gets half while both are on screen. One (or "only the one you're using"): all of it.
        int[] area = !XTiler.split ? new int[]{viewW, viewH}
                : side ? new int[]{viewW / 2, viewH} : new int[]{viewW, viewH / 2};
        // Largest render scale at which RuneLite still fits (the UI scale makes it need more pixels).
        int fit = (int) Math.floor(Math.min(area[0] * 100f / (MIN_GAME_W * u), area[1] * 100f / (MIN_GAME_H * u)));
        // Asked for a bigger UI scale than the game could start with: make up the difference here,
        // so the game is as big as fits in every orientation instead of stuck at the lowered scale.
        if (auto && uiScaleValue() > u + 0.01f) preferred = Math.max(preferred, fit);
        if ((lowBatteryNow && lowBatteryMode()) || androidBatteryMode) preferred = Math.max(preferred, 250); // battery mode: 40%
        int scale = Math.max(100, Math.min(preferred, fit));
        String mode = scale == 100 ? "native" : "scaled";
        if (p.getInt("displayScale", -1) != scale || !mode.equals(p.getString("displayResolutionMode", "")))
            applyRenderScale(p, String.valueOf(scale));
    }

    /** The render resolution in use right now, in percent of the screen's (100 = native). */
    public int currentRenderPercent() {
        int scale = "native".equals(p.getString("displayResolutionMode", "")) ? 100 : p.getInt("displayScale", 100);
        return Math.round(10000f / Math.max(100, scale));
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
