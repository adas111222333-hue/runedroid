package dev.runedroid;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Window;
import android.view.WindowManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.LorieView;
import com.termux.x11.MainActivity;
import com.termux.x11.input.InputStub;
import com.termux.x11.input.TapGestureDetector;
import com.termux.x11.input.TouchInputHandler;

import java.util.HashSet;
import java.util.Set;

/**
 * On-screen buttons drawn over the game window (Termux:X11's MainActivity):
 *
 *   ⚙     quick settings  sound, controls, keyboard, sharpness, two clients… (QuickSettings)
 *   🖱/👆  control mode   tap = switch cursor / tap-to-click, long-press = quick settings too
 *   ⌨     keyboard        tap = show/hide the soft keyboard
 *   R     right click     tap to arm: the next tap on the game is a right click
 *   ⇧     shift           tap to latch Shift (shift-click drop), tap again to release
 *   key bar               collapsible strip of keys chosen in settings (Esc, Space, 1-5, F-keys…)
 *   (long-press on the game itself can also right-click, see settings)
 *   🎥    camera          hold = middle mouse button; drag your thumb off it to rotate the camera,
 *                         or keep holding it and move another finger anywhere on screen
 *   ↕     scroll          hold + drag = mouse wheel (bank, RuneLite panels), or hold it and drag
 *                         another finger (optional, off by default)
 * While a finger holds any other button (an arrow key, a key on the bar or keyboard), a second
 * finger on the game still reaches the game: the overlay passes it on (see Root).
 *
 * "Move buttons" in quick settings lets you drag them anywhere; positions are saved as screen fractions.
 */
public class ControlOverlay implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "runedroid_overlay";

    /** Modifier keys currently latched down by the ⇧ button or the key bar. */
    static final Set<Integer> latched = new HashSet<>();
    /** Built-in keyboard currently open (survives the overlay being rebuilt). */
    static boolean builtinKeyboardShown;
    /** Quick settings → "On-screen buttons: Hidden": everything but ⚙ (or 🖱 without it) steps aside. */
    static boolean buttonsHidden;

    /** True while the game window is on screen (used to skip notifications you'd see anyway). */
    static volatile boolean gameVisible;
    /** Set from Settings → "Move buttons": open the game straight into move mode. */
    public static volatile boolean editRequested;
    /** Set from Settings → "Interface zones": open move mode with the zones list showing. */
    public static volatile boolean zonesRequested;

    @Override
    public void onActivityResumed(Activity activity) {
        if (activity instanceof MainActivity) {
            gameVisible = true;
            fahrenheit = new Settings(activity).fahrenheit();
            applySustained(activity);
            AudioBridge.from = new Settings(activity).soundFrom(); // may have changed in the full settings
            if (android.os.Build.VERSION.SDK_INT >= 31) { // Android's game mode (Game Dashboard)
                android.app.GameManager gm = activity.getSystemService(android.app.GameManager.class);
                Settings.androidBatteryMode = gm != null && gm.getGameMode() == android.app.GameManager.GAME_MODE_BATTERY;
            }
            Overlay o = new Overlay((MainActivity) activity);
            current = o;
            watchDevices(activity);
            watchBattery(activity);
            o.attach();
            if (editRequested) {
                editRequested = false;
                boolean zones = zonesRequested;
                zonesRequested = false;
                o.root.post(() -> {
                    o.startEditing();
                    if (zones) o.root.post(o::showZonesMenu);
                });
            }
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        // Never leave Shift/Ctrl stuck down in the game while we're not looking.
        if (activity instanceof MainActivity) {
            Overlay cur = current;
            if (afk && cur != null) cur.wakeAfk(false); // leaving the game ends the AFK screen
            gameVisible = false;
            Gamepad g = gamepad;
            if (g != null) g.release(); // nothing stays held while we're away
            for (int code : latched)
                ((MainActivity) activity).getLorieView().sendKeyEvent(0, code, false);
            latched.clear();
        }
    }

    /** Settings → Steady performance: ask for sustained clocks while the game is on screen. */
    private static void applySustained(Activity a) {
        android.os.PowerManager pm = a.getSystemService(android.os.PowerManager.class);
        if (pm == null || !pm.isSustainedPerformanceModeSupported()) return;
        a.getWindow().setSustainedPerformanceMode(new Settings(a).sustained());
    }

    /** The overlay on screen now (for the plugged-in mouse/keyboard watcher). */
    private static Overlay current;

    /** The AFK screen is up (black, or the game small in the middle). */
    static volatile boolean afk;

    /** Light the screen up again (a RuneLite alert, or a key / controller / mouse). */
    /**
     * Where a camera rotation starts (fractions of the X screen): the middle of a game window,
     * which is the game world (the player stands there) in every layout, not the interface or
     * RuneLite's side panel. With two clients on screen, the one under the touch, else the one
     * you're using. x/y: the touch, or NaN.
     */
    static void rotateSpot(float x, float y, float[] out) {
        float[][] rects = XTiler.rects;
        float[] r = null;
        if (XTiler.active) {
            if (!Float.isNaN(x) && !Float.isNaN(y))
                for (int n = 1; n <= 2 && r == null; n++) {
                    float[] q = rects[n];
                    if (q != null && x >= q[0] && x < q[0] + q[2] && y >= q[1] && y < q[1] + q[3]) r = q;
                }
            int f = XTiler.focusedClient;
            if (r == null && f >= 1 && f <= 2) r = rects[f];
        }
        if (r != null) {
            out[0] = r[0] + r[2] / 2;
            out[1] = r[1] + r[3] / 2;
        } else {
            out[0] = 0.5f;
            out[1] = 0.5f;
        }
    }

    /**
     * Where the zones apply, in a view of w × h showing the whole screen: the RuneLite window
     * under the point (fractions of the screen; NaN = the client you're using), its game area and
     * the size of a game pixel (that client's UI scale × view pixels per screen pixel). Whole view,
     * nothing else known, if no window is.
     */
    static Zones.Space zoneSpace(float fx, float fy, float w, float h) {
        float[][] fr = XTiler.frames, gm = XTiler.games;
        int n = 0;
        if (!Float.isNaN(fx) && !Float.isNaN(fy))
            for (int i = 1; i <= 2 && n == 0; i++) {
                float[] q = fr[i];
                if (q != null && fx >= q[0] && fx < q[0] + q[2] && fy >= q[1] && fy < q[1] + q[3]) n = i;
            }
        if (n == 0) {
            int f = XTiler.focusedClient;
            n = f >= 1 && f <= 2 && fr[f] != null ? f : fr[1] != null ? 1 : fr[2] != null ? 2 : 0;
        }
        android.graphics.RectF frame = n > 0 ? scaled(fr[n], w, h) : new android.graphics.RectF(0, 0, w, h);
        android.graphics.RectF game = n > 0 && gm[n] != null ? scaled(gm[n], w, h) : null;
        int sw = XTiler.screenW;
        float scale = n > 0 ? XTiler.clientScale[n] : 0;
        float px = sw > 0 ? w / sw : 0; // the view shows the whole game screen in w × h
        float unit = game != null && scale > 0 ? scale * px : 0;
        return new Zones.Space(frame, game, unit, px);
    }

    private static android.graphics.RectF scaled(float[] q, float w, float h) {
        return new android.graphics.RectF(q[0] * w, q[1] * h, (q[0] + q[2]) * w, (q[1] + q[3]) * h);
    }

    static void wakeFromAfk(boolean alert) {
        Overlay o = current;
        if (afk && o != null && o.root != null) o.root.post(() -> o.wakeAfk(alert));
    }

    /** The game window while it's on screen, or null. */
    static MainActivity gameActivity() {
        Overlay o = current;
        return o != null && gameVisible ? o.a : null;
    }

    /**
     * Opens something from inside the game (a wiki link, settings, the main screen). In split
     * screen it must not count as leaving the game: that would shrink the game into
     * picture-in-picture (if that's on) and end the split. besideGame: open it in the other half
     * (a browser already there just gets the link).
     */
    /**
     * Opens an app or page next to the game, whatever the "links beside" setting says: in the
     * other half of a split, or (Android 12L+) starting split screen from full screen.
     */
    static void openBeside(android.content.Context fallback, Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MainActivity a = gameActivity();
        if (a == null) {
            fallback.startActivity(i);
            return;
        }
        if (!a.isInPictureInPictureMode() && (a.isInMultiWindowMode() || android.os.Build.VERSION.SDK_INT >= 32))
            i.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        a.startActivity(i);
    }

    static void startFromGame(android.content.Context fallback, Intent i, boolean besideGame) {
        MainActivity a = gameActivity();
        if (a == null) {
            fallback.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        if (a.isInMultiWindowMode() && !a.isInPictureInPictureMode()) {
            i.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION);
            if (besideGame) i.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK);
        } else if (besideGame && android.os.Build.VERSION.SDK_INT >= 32 && !a.isInPictureInPictureMode()
                && new Settings(a).linksBeside()) {
            // Android 12L+: launching "adjacent" from full screen starts split screen with it, so a
            // wiki lookup opens next to the game instead of covering it (and isn't "leaving" it).
            i.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        a.startActivity(i);
    }
    private static boolean watchingDevices;

    /** A mouse or keyboard plugged in / unplugged: show or hide the on-screen buttons. */
    private static void watchDevices(Activity a) {
        if (watchingDevices) return;
        watchingDevices = true;
        android.hardware.input.InputManager im = a.getApplicationContext().getSystemService(android.hardware.input.InputManager.class);
        if (im == null) return;
        im.registerInputDeviceListener(new android.hardware.input.InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id) { changed(); }
            @Override public void onInputDeviceRemoved(int id) { changed(); }
            @Override public void onInputDeviceChanged(int id) { changed(); }
            void changed() {
                Overlay o = current;
                if (o != null && o.root != null) o.root.post(o::applyVisibility);
            }
        }, null);
    }

    /** Told this game that two clients don't quite fit (RuneLite's minimum size). */
    static boolean toldTooSmall;
    /** The window size when RuneDroid switched to one client at a time because they didn't fit. */
    static int autoSoloW, autoSoloH;

    /** The controller handler of the overlay on screen. */
    private static Gamepad gamepad;

    // ------------------------------------------------------------------ battery and heat

    /** Battery level (%), charging, temperature (°C), as last reported. */
    static volatile int batteryLevel = -1;
    static volatile boolean charging;
    static volatile float temperature = Float.NaN;
    private static boolean watchingBattery;
    private static long lastHotWarning;

    /** Keeps battery and temperature up to date for quick settings, battery mode and the heat warning. */
    private static void watchBattery(Activity a) {
        if (watchingBattery) return;
        watchingBattery = true;
        android.content.Context app = a.getApplicationContext();
        app.registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context c, android.content.Intent i) {
                int level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                int status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
                int temp = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                batteryLevel = level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
                charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                        || status == android.os.BatteryManager.BATTERY_STATUS_FULL;
                temperature = temp == Integer.MIN_VALUE ? Float.NaN : temp / 10f;
                batteryChanged(c);
            }
        }, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
    }

    private static void batteryChanged(android.content.Context c) {
        if (!GameService.running) return;
        Settings s = new Settings(c);
        // Battery mode: on at 20% and below while not charging, off when charging or back at 25%.
        boolean low = Settings.lowBatteryNow;
        if (!low && !charging && batteryLevel >= 0 && batteryLevel <= 20) low = true;
        else if (low && (charging || batteryLevel >= 25)) low = false;
        if (low != Settings.lowBatteryNow) {
            Settings.lowBatteryNow = low;
            final boolean nowLow = low;
            Overlay o = current;
            if (s.lowBatteryMode() && o != null && o.root != null) {
                o.root.post(() -> {
                    o.applyScale();
                    TouchInputHandler.rdCameraFactor = o.cameraFactor();
                    Toast.makeText(o.a, nowLow ? R.string.rd_battery_mode_on : R.string.rd_battery_mode_off, Toast.LENGTH_LONG).show();
                });
            }
        }
        // Getting hot: a heads-up at most every 10 minutes while you're playing.
        boolean hot = temperature >= 45f;
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.os.PowerManager pm = c.getSystemService(android.os.PowerManager.class);
            if (pm != null && pm.getCurrentThermalStatus() >= android.os.PowerManager.THERMAL_STATUS_SEVERE) hot = true;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (hot && gameVisible && now - lastHotWarning > 10 * 60_000L) {
            lastHotWarning = now;
            Overlay o = current;
            if (o != null && o.root != null)
                o.root.post(() -> Toast.makeText(o.a, o.a.getString(R.string.rd_hot_warning, formatTemp(temperature)), Toast.LENGTH_LONG).show());
        }
    }

    /** Temperatures in Fahrenheit (Settings → Temperature in; Auto follows the device's region). */
    static volatile boolean fahrenheit;

    /** "38°C" or "100°F". */
    static String formatTemp(float c) {
        if (Float.isNaN(c)) return "?";
        if (fahrenheit) return Math.round(c * 9 / 5 + 32) + "\u00B0F";
        return Math.round(c) + "\u00B0C";
    }

    /**
     * The device's own temperature, where Android lets apps read it: the skin / case sensor if
     * there is one, otherwise the hottest CPU sensor. {label, °C}, or null if none is readable.
     */
    static Object[] deviceTemperature() {
        java.io.File[] zones = new java.io.File("/sys/class/thermal").listFiles();
        if (zones == null) return null;
        float skin = Float.NaN, cpu = Float.NaN;
        for (java.io.File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) continue;
            String type = readLine(new java.io.File(z, "type"));
            String raw = readLine(new java.io.File(z, "temp"));
            if (type == null || raw == null) continue;
            float t;
            try { t = Float.parseFloat(raw.trim()); } catch (NumberFormatException e) { continue; }
            if (Math.abs(t) > 1000) t /= 1000f; // most report millidegrees
            if (t <= 0 || t > 150) continue;
            type = type.toLowerCase(java.util.Locale.ROOT);
            if (type.contains("skin") || type.contains("shell") || type.contains("case") || type.contains("quiet-therm"))
                skin = Float.isNaN(skin) ? t : Math.max(skin, t);
            else if (type.contains("cpu") || type.contains("tsens") || type.contains("soc"))
                cpu = Float.isNaN(cpu) ? t : Math.max(cpu, t);
        }
        if (!Float.isNaN(skin)) return new Object[]{"device", skin};
        if (!Float.isNaN(cpu)) return new Object[]{"cpu", cpu};
        return null;
    }

    private static String readLine(java.io.File f) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            return r.readLine();
        } catch (Exception e) {
            return null; // not allowed or not there
        }
    }

    /** A real (not on-screen) alphabetic keyboard or game controller is connected. */
    static boolean keyboardConnected() {
        if (Gamepad.connected()) return true;
        for (android.view.InputDevice d : externalDevices())
            if (d.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true;
        return false;
    }

    /** A real mouse is connected. */
    static boolean mouseConnected() {
        for (android.view.InputDevice d : externalDevices())
            if ((d.getSources() & android.view.InputDevice.SOURCE_MOUSE) == android.view.InputDevice.SOURCE_MOUSE) return true;
        return false;
    }

    private static java.util.List<android.view.InputDevice> externalDevices() {
        java.util.List<android.view.InputDevice> out = new java.util.ArrayList<>();
        for (int id : android.view.InputDevice.getDeviceIds()) {
            android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            if (android.os.Build.VERSION.SDK_INT >= 29 && !d.isExternal()) continue;
            out.add(d);
        }
        return out;
    }

    /** With only a mouse connected, these buttons step aside: the mouse already does what they do. */
    private static final java.util.Set<String> MOUSE_DOES = new java.util.HashSet<>(
            java.util.Arrays.asList("cam", "right", "scroll", "worldcam"));

    private static final class Overlay {
        final MainActivity a;
        final Settings s;
        final SharedPreferences p;
        final float density;
        FrameLayout root;
        TextView modeBtn, kbdBtn, camBtn, rightBtn, shiftBtn, scrollBtn, quickBtn;
        LinearLayout keybar;
        TextView doneChip, zonesChip;
        LinearLayout editBar;
        boolean editing;
        boolean cameraHeld, scrollHeld;
        boolean builtinWasActive;
        /** Two clients: last seen state, to react only to real changes. */
        boolean lastSplit;
        int lastRunning = -1, lastStarting = -1;
        /** The window / game area sizes the zone boxes were last drawn for. */
        float[][] lastFrames, lastGames;
        final android.graphics.Paint framePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        /** The frame shows clearly for a moment after you switch clients, then fades to faint. */
        int frameAlpha = FRAME_REST, lastFocused;
        android.animation.ValueAnimator frameFade;
        /** Buttons dimmed after a few seconds without being touched. */
        boolean faded;
        final Runnable fadeTask = this::fadeOut;

        Overlay(MainActivity a) {
            this.a = a;
            this.s = new Settings(a);
            this.p = s.raw();
            this.density = a.getResources().getDisplayMetrics().density;
        }

        void attach() {
            View old = a.getWindow().getDecorView().findViewWithTag(TAG);
            if (old != null)
                ((ViewGroup) old.getParent()).removeView(old);
            XTiler.poke(); // rotated / resized: measure the game area again soon, not in up to 0.4 s

            // A plain FrameLayout isn't clickable, so touches that miss our buttons fall through to the game.
            root = new Root();
            root.setTag(TAG);
            a.addContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.postDelayed(autoAfkTick, 10_000);

            // Right-click behaviour lives in Termux:X11's touch handler; hand it our settings.
            TouchInputHandler.rdLongPressRightMode = s.longPressRightMode();
            TapGestureDetector.longPressTimeoutOverride = s.longPressMs();
            TouchInputHandler.rdTapSlopPx = s.tapWigglePx(a);
            TouchInputHandler.rdMenuSlide = s.menuSlide();
            TouchInputHandler.rdNextTapRight = false;
            TouchInputHandler.rdOnNextTapRightUsed = null;
            TouchInputHandler.rdPinchToWheel = s.pinchZoom();
            TouchInputHandler.rdPinchInvert = s.pinchInvert();
            TouchInputHandler.rdTwoFingerRotate = s.twoFingerRotate();
            TouchInputHandler.rdTwoFingerKeys = s.twoFingerKeys();
            TouchInputHandler.rdWorldDragCamera = s.worldDragCamera();
            TouchInputHandler.rdHaptics = s.haptics();
            TouchInputHandler.rdCameraFactor = cameraFactor();
            TouchInputHandler.rdPinchSpeed = s.pinchSpeed() / 100f;
            applyControlHooks();
            XTiler.onChange = () -> { FrameLayout r = root; if (r != null) r.post(this::tilerChanged); };
            lastFocused = XTiler.focusedClient;
            // The game picture moves / shrinks when a keyboard opens or closes: the frame follows it.
            LorieView.rdOnViewport = () -> { FrameLayout rt = root; if (rt != null) rt.postInvalidate(); };

            TouchInputHandler.rdStylusMouse = s.stylusMouse();
            TouchInputHandler.rdMouseBack = s.mouseBack();
            TouchInputHandler.rdMouseForward = s.mouseForward();
            if (gamepad != null) gamepad.release(); // the old one lets go of anything it held
            gamepad = new Gamepad(a, s, new Gamepad.Actions() {
                @Override public void quickSettings() { if (quickHost.isOpen()) closeQuick(); else showQuick(); }
                @Override public void keyboard() { toggleKeyboard(); }
            });
            MainActivity.rdGamepad = gamepad;
            XTiler.onClientLost = n -> { FrameLayout r = root; if (r != null) r.post(() -> showClientLost(n)); };
            faded = false;

            int size = dp(s.buttonSize());

            modeBtn = button(modeLabel(), size);
            modeBtn.setOnClickListener(v -> toggleMode());
            modeBtn.setOnLongClickListener(v -> { showQuick(); return true; });
            add(modeBtn, "mode", 0.03f, 0.38f);

            quickBtn = null;
            if (s.showQuickButton()) {
                quickBtn = button("\u2699", size); // ⚙
                quickBtn.setOnClickListener(v -> { if (!editing) showQuick(); });
                add(quickBtn, "quick", 0.03f, 0.14f);
            }
            if (!p.getBoolean(Settings.HOWTO_SEEN, false)) {
                // First game: the controls on one card (also in quick settings → How to play).
                p.edit().putBoolean(Settings.HOWTO_SEEN, true).putBoolean("rd_qs_tip", true).apply();
                root.post(this::showHowTo);
            }

            if (s.showKeyboardButton()) {
                kbdBtn = button("⌨", size); // ⌨
                kbdBtn.setOnClickListener(v -> { if (!editing) toggleKeyboard(); });
                add(kbdBtn, "kbd", 0.03f, 0.50f);
            }

            if (s.showRightButton()) {
                rightBtn = button("R", size);
                rightBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                rightBtn.setOnClickListener(v -> {
                    if (editing) return;
                    setRightArmed(!TouchInputHandler.rdNextTapRight);
                });
                TouchInputHandler.rdOnNextTapRightUsed = () -> setRightArmed(false);
                add(rightBtn, "right", 0.03f, 0.62f);
            }

            if (s.showShift()) {
                shiftBtn = button("\u21E7", size); // ⇧
                shiftBtn.setTag(R.id.rd_key_code, KeyEvent.KEYCODE_SHIFT_LEFT);
                shiftBtn.setOnClickListener(v -> {
                    if (!editing) toggleLatch(KeyEvent.KEYCODE_SHIFT_LEFT);
                });
                add(shiftBtn, "shift", 0.03f, 0.74f);
            }

            if (s.showKeybar()) {
                keybar = buildKeybar(size);
                add(keybar, "keybar", 0.5f, 0.0f);
            }

            if (s.showCameraButton() && s.cameraStick()) {
                // Joystick: holds the arrow keys, never moves the mouse.
                CameraStick stick = new CameraStick(a, a.getLorieView(), s.haptics(), s.stickDeadZone());
                int js = Math.round(size * 2f);
                stick.setLayoutParams(new FrameLayout.LayoutParams(js, js));
                stick.setAlpha(Math.max(0.5f, s.buttonOpacity() / 100f));
                add(stick, "cam", 0.03f, 0.88f);
            } else if (s.showCameraButton()) {
                camBtn = button("🎥", size); // 🎥
                setupCamera(camBtn);
                add(camBtn, "cam", 0.03f, 0.88f);
            }

            if (s.showScrollButton()) {
                scrollBtn = button("↕", size); // ↕
                setupScroll(scrollBtn);
                add(scrollBtn, "scroll", 0.03f, 0.26f);
            }

            addKeyButtons(size);

            if (s.showAfkButton()) {
                TextView afkBtn = button("\u263E", size); // ☾  tap: black screen, hold: small game
                afkBtn.setOnClickListener(v -> { if (!editing) startAfk(false); });
                afkBtn.setOnLongClickListener(v -> {
                    if (editing) return false;
                    startAfk(true);
                    return true;
                });
                add(afkBtn, "afk", 0.97f, 0.40f);
            }

            if (p.getBoolean(Settings.SHOW_WORLD_CAM, false)) {
                // One-finger camera on / off: off for a while in the bank or on the world map,
                // where a quick drag should drag (holding still first does too).
                TextView wc = button("\u21BB", size); // ↻
                styleWorldCam(wc);
                wc.setOnClickListener(v -> {
                    if (editing) return;
                    boolean on = !s.worldDragCamera();
                    s.setBool(Settings.WORLD_DRAG_CAMERA, on);
                    if (on) new Zones(p).enableAll();
                    TouchInputHandler.rdWorldDragCamera = on;
                    styleWorldCam(wc);
                    Toast.makeText(a, on ? R.string.rd_world_cam_on : R.string.rd_world_cam_off, Toast.LENGTH_SHORT).show();
                });
                add(wc, "worldcam", 0.97f, 0.52f);
            }

            // Volume keys always set the game's volume, even in a quiet moment.
            a.setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);

            refreshLatchedViews();

            // Keyboards. Termux:X11's own "Reseed" overestimates the keyboard height, so we reserve
            // the space ourselves using Android's exact keyboard inset.
            builtinWasActive = builtinActive();
            // Back: closes an open panel first (quick settings, keyboard menu, how to play, zones,
            // move mode), and only then opens / closes the keyboard.
            MainActivity.rdKeyboardToggleOverride = () -> { if (!closeTopPanel()) toggleKeyboard(); };
            if (builtinWasActive) {
                MainActivity.rdOnImeChanged = null;
                if (a.rdImeHeight() > 0) { // just switched from the Android keyboard: put it away
                    android.view.inputmethod.InputMethodManager im = a.getSystemService(android.view.inputmethod.InputMethodManager.class);
                    if (im != null) im.hideSoftInputFromWindow(a.getWindow().getDecorView().getWindowToken(), 0);
                }
                if (builtinKeyboardShown || s.keyboardLocked()) showBuiltinKeyboard();
                else setBottomInset(0);
            } else {
                MainActivity.rdOnImeChanged = () -> root.post(this::fitAboveSystemKeyboard);
                fitAboveSystemKeyboard();
            }

            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol || b - t != ob - ot) {
                    // Rotated / resized: the keyboard is rebuilt for the new shape (each orientation
                    // has its own size and spot), then everything is placed around it.
                    boolean turned = (r - l > b - t) != (or - ol > ob - ot) || r - l != or - ol;
                    if (turned && builtinKeyboardShown && builtinWasActive && !a.isInPictureInPictureMode())
                        root.post(this::showBuiltinKeyboard);
                    placeAll();
                    // Portrait needs more pixels than landscape for RuneLite to fit, so each
                    // orientation has its own render resolution.
                    // Picture-in-picture is view-only: hide our buttons there, and keep the game's
                    // resolution (Termux:X11 just scales the picture down).
                    boolean pip = a.isInPictureInPictureMode();
                    if (!pip) s.applyRenderScaleFor(r - l, b - t, MainActivity.rdExtraBottomInset);
                    // Shown one at a time only because they didn't fit this window: a new window
                    // size (out of split screen, divider moved, rotated) may fit both, so try again.
                    if (!pip && XTiler.autoSolo && (r - l != autoSoloW || b - t != autoSoloH)) {
                        XTiler.autoSolo = false;
                        XTiler.solo = false;
                        XTiler.refit = true;
                        XTiler.poke();
                    }
                    // Went into / out of split screen or a floating window: switch keyboards.
                    if (!pip && builtinActive() != builtinWasActive) {
                        root.post(this::attach);
                        return;
                    }
                    applyVisibility();
                    TouchInputHandler.rdCameraFactor = cameraFactor();
                    if (quickHost.isOpen()) root.post(this::showQuick); // redrawn for the new shape
                }
            });
            root.post(() -> {
                applyVisibility();
                placeAll();
                scheduleFade();
                // Settings or the running UI scale may have changed while we were away.
                applyScale();
                TouchInputHandler.rdCameraFactor = cameraFactor();
                showStats();
            });
        }

        // ---- Stats corner: battery and temperature (quick settings; RuneLite's FPS plugin shows FPS) ----

        TextView stats;
        final Runnable statsTick = new Runnable() {
            @Override public void run() {
                if (stats == null || !stats.isAttachedToWindow()) return;
                updateStats();
                root.postDelayed(this, 5000);
            }
        };

        void showStats() {
            if (root == null) return;
            root.removeCallbacks(statsTick);
            if (stats != null) root.removeView(stats);
            stats = null;
            if (!s.showStats() || afk) return;
            stats = new TextView(a);
            stats.setTag("rd_stats");
            OsrsStyle.text(stats, OsrsStyle.YELLOW);
            stats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            stats.setBackgroundColor(0x99000000);
            stats.setPadding(dp(6), dp(1), dp(6), dp(1));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(2);
            root.addView(stats, lp); // not clickable: touches go through to the game
            updateStats();
            root.postDelayed(statsTick, 5000);
        }

        void updateStats() {
            StringBuilder b = new StringBuilder();
            if (batteryLevel >= 0) b.append(batteryLevel).append('%');
            if (!Float.isNaN(temperature)) b.append(b.length() > 0 ? "  ·  " : "").append(formatTemp(temperature));
            stats.setText(b);
            stats.setVisibility(b.length() == 0 || a.isInPictureInPictureMode() ? View.GONE : View.VISIBLE);
        }

        // ---- AFK screen: black (or the game small in the middle) while the game keeps running ----

        View afkView, afkControls;
        boolean afkMini, keepOnBefore;
        final java.util.List<View> hiddenForAfk = new java.util.ArrayList<>();
        int lvOldW, lvOldH, lvOldGravity, lvOldLeft, lvOldTop;
        final java.util.Random drift = new java.util.Random();

        /** Every 10 s: wake up before the game's 5-minute AFK logout; nudge the small game around. */
        final Runnable afkTick = new Runnable() {
            @Override public void run() {
                if (!afk) return;
                long last = LorieView.getLastInputTimestamp();
                if (s.afkWake() && last > 0 && SystemClock.uptimeMillis() - last >= 270_000) {
                    wakeAfk(true);
                    Toast.makeText(a, R.string.rd_afk_logout_soon, Toast.LENGTH_LONG).show();
                    return;
                }
                if (afkMini && SystemClock.uptimeMillis() / 10_000 % 9 == 0) placeMini(true); // every ~90 s
                root.postDelayed(this, 10_000);
            }
        };

        // ---- split screen: the game slows down while the other app is the one in use ----

        boolean splitBlurred;

        void splitFocusChanged(boolean focused) {
            boolean want = !focused && s.splitSaver() && a.isInMultiWindowMode() && !a.isInPictureInPictureMode()
                    && !afk && GameService.running;
            if (want == splitBlurred) return;
            splitBlurred = want;
            if (afk) return; // the AFK screen looks after the focus itself
            // Like the battery saver: RuneLite thinks its window is in the background, so FPS
            // Control's background frame rate applies until you tap the game again.
            XTiler.gameVisible = !want;
            if (want) XFocus.blur(xSocket(a));
            else XFocus.restore(xSocket(a));
        }

        // ---- AFK screen by itself after a while without input (never sends the game anything) ----

        /** The last input already counted for an automatic AFK screen (one per quiet spell). */
        long autoAfkSeenInput;

        final Runnable autoAfkTick = new Runnable() {
            @Override public void run() {
                FrameLayout r = root;
                if (r == null) return;
                int min = s.autoAfkMinutes();
                long last = LorieView.getLastInputTimestamp();
                if (min > 0 && last > autoAfkSeenInput && !afk && !editing && gameVisible && GameService.running
                        && a.hasWindowFocus() && !a.isInPictureInPictureMode() && !quickHost.isOpen()
                        && !builtinKeyboardShown && SystemClock.uptimeMillis() - last >= min * 60_000L) {
                    autoAfkSeenInput = last; // a wake-up without new input doesn't start it again
                    startAfk(false);
                    Toast.makeText(a, a.getString(R.string.rd_auto_afk_started, min), Toast.LENGTH_SHORT).show();
                }
                r.postDelayed(this, 10_000);
            }
        };

        void startAfk(boolean mini) {
            if (afk || root == null) return;
            afk = true;
            afkMini = mini;
            hiddenForAfk.clear();
            for (int i = 0; i < root.getChildCount(); i++) { // our buttons go away meanwhile
                View c = root.getChildAt(i);
                if (c.getVisibility() == View.VISIBLE) {
                    c.setVisibility(View.INVISIBLE);
                    hiddenForAfk.add(c);
                }
            }
            FrameLayout cover = new FrameLayout(a);
            cover.setBackgroundColor(mini ? 0 : 0xFF000000); // small game: the black is behind it
            cover.setClickable(true); // a tap shows the unlock button (and doesn't reach the game)
            cover.setOnClickListener(v -> showAfkControls());

            LinearLayout controls = new LinearLayout(a);
            controls.setOrientation(LinearLayout.VERTICAL);
            controls.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView hint = new TextView(a);
            hint.setText(R.string.rd_afk_hint);
            hint.setGravity(Gravity.CENTER);
            OsrsStyle.text(hint, OsrsStyle.DIM);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.bottomMargin = dp(12);
            controls.addView(hint, hlp);
            UnlockSlider slider = new UnlockSlider(a, a.getString(R.string.rd_afk_slide), new UnlockSlider.Listener() {
                @Override public void touched() { showAfkControls(); }
                @Override public void unlocked() { wakeAfk(false); }
            });
            controls.addView(slider, new LinearLayout.LayoutParams(Math.min(dp(300), Math.max(dp(200), root.getWidth() - dp(48))), dp(56)));
            FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            cl.bottomMargin = dp(24);
            cover.addView(controls, cl);
            afkControls = controls;
            afkView = cover;
            root.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            Window w = a.getWindow();
            keepOnBefore = (w.getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0;
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // stays on, just dark
            showAfkControls(); // lit for a few seconds, then dark

            if (mini) shrinkGame(true);
            // RuneLite goes to the background: FPS Control's unfocused limit, and its alerts fire.
            XTiler.gameVisible = false;
            XFocus.blur(xSocket(a));
            root.removeCallbacks(afkTick);
            root.postDelayed(afkTick, 10_000);
        }

        /** The hint and the unlock button light up for a few seconds, then it all goes dark again. */
        void showAfkControls() {
            if (!afk || afkControls == null || root == null) return;
            afkControls.animate().cancel();
            afkControls.setAlpha(1f);
            afkControls.setVisibility(View.VISIBLE);
            setAfkBrightness(0.35f); // readable even in the dark
            root.removeCallbacks(afkFade);
            root.postDelayed(afkFade, 5000);
        }

        final Runnable afkFade = () -> {
            View c = afkControls;
            if (!afk || c == null) return;
            c.animate().alpha(0f).setDuration(800).withEndAction(() -> {
                if (!afk || afkControls != c) return;
                c.setVisibility(View.INVISIBLE); // hidden: a touch there just shows it again
                setAfkBrightness(afkMini ? 0.1f : 0.01f);
            }).start();
        };

        void setAfkBrightness(float b) {
            Window w = a.getWindow();
            WindowManager.LayoutParams at = w.getAttributes();
            at.screenBrightness = b;
            w.setAttributes(at);
        }

        /** alert: lit up by itself (a RuneLite alert, the logout warning), so it buzzes too. */
        void wakeAfk(boolean alert) {
            if (!afk) return;
            afk = false;
            if (root != null) {
                root.removeCallbacks(afkTick);
                root.removeCallbacks(afkFade);
            }
            if (afkControls != null) afkControls.animate().cancel();
            afkControls = null;
            if (afkMini) shrinkGame(false);
            Window w = a.getWindow();
            WindowManager.LayoutParams at = w.getAttributes();
            at.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            w.setAttributes(at);
            if (!keepOnBefore) w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (afkView != null && root != null) root.removeView(afkView);
            afkView = null;
            for (View c : hiddenForAfk) c.setVisibility(View.VISIBLE);
            hiddenForAfk.clear();
            XTiler.gameVisible = true;
            XFocus.restore(xSocket(a));
            if (alert) buzz();
            wake();
            showStats();
        }

        void buzz() {
            android.os.Vibrator v = a.getSystemService(android.os.Vibrator.class);
            if (v == null || !v.hasVibrator()) return;
            try {
                v.vibrate(android.os.VibrationEffect.createWaveform(new long[]{0, 180, 120, 180}, -1));
            } catch (RuntimeException ignored) {
                // no permission on some builds: the light is enough
            }
        }

        /** Small game: the picture shrinks into the middle (the game keeps its size, like picture-in-picture). */
        void shrinkGame(boolean small) {
            LorieView lv = a.getLorieView();
            if (lv == null || !(lv.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lv.getLayoutParams();
            if (small) {
                lvOldW = lp.width;
                lvOldH = lp.height;
                lvOldGravity = lp.gravity;
                lvOldLeft = lp.leftMargin;
                lvOldTop = lp.topMargin;
                lv.freezeDimensions(true);
                placeMini(false);
            } else {
                lp.width = lvOldW;
                lp.height = lvOldH;
                lp.gravity = lvOldGravity;
                lp.leftMargin = lvOldLeft;
                lp.topMargin = lvOldTop;
                lv.setLayoutParams(lp);
                lv.freezeDimensions(false); // full size first, then the X screen may follow the view again
            }
        }

        /** About a fifth of the screen, in the middle; moved a little now and then (no burn-in). */
        void placeMini(boolean nudge) {
            LorieView lv = a.getLorieView();
            if (lv == null || !(lv.getLayoutParams() instanceof FrameLayout.LayoutParams) || root.getWidth() == 0) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lv.getLayoutParams();
            int w = Math.round(root.getWidth() * 0.45f), h = Math.round(root.getHeight() * 0.45f);
            int freeX = root.getWidth() - w, freeY = root.getHeight() - h;
            int x = freeX / 2, y = freeY / 2;
            if (nudge) {
                x += Math.round((drift.nextFloat() - 0.5f) * freeX * 0.5f);
                y += Math.round((drift.nextFloat() - 0.5f) * freeY * 0.5f);
            }
            lp.width = w;
            lp.height = h;
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.leftMargin = Math.max(0, Math.min(freeX, x));
            lp.topMargin = Math.max(0, Math.min(freeY, y));
            lv.setLayoutParams(lp);
        }

        /**
         * Picture-in-picture is view-only: everything hidden. With a real keyboard or controller
         * plugged in (and the setting on), the on-screen buttons step aside; 🖱 and ⚙ stay. With
         * just a mouse, only the buttons a mouse already does step aside (keys stay for questing).
         * Quick settings can hide them all, except ⚙ (or 🖱 if ⚙ is turned off) to bring them back.
         */
        void applyVisibility() {
            if (root == null) return;
            boolean pip = a.isInPictureInPictureMode();
            boolean aside = !editing && s.hideWithPeripherals();
            boolean hide = aside && keyboardConnected();
            boolean mouseOnly = aside && !hide && mouseConnected();
            boolean hideAll = !editing && buttonsHidden;
            String keep = quickBtn != null ? "quick" : "mode";
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                Object id = v.getTag(R.id.rd_overlay_id);
                boolean gone = pip || (id != null && !keep.equals(id)
                        && (hideAll || (hide && !"mode".equals(id) && !"quick".equals(id))
                            || (mouseOnly && MOUSE_DOES.contains(id))));
                v.setVisibility(gone ? (pip ? View.INVISIBLE : View.GONE) : View.VISIBLE);
            }
        }

        /**
         * The overlay covers the whole screen. Android hands every extra finger to it once a finger
         * is on one of its buttons, so it sorts them out itself:
         *  - while 🎥 or ↕ is held, other fingers rotate the camera / scroll;
         *  - otherwise a finger that lands on the game goes on to the game, so you can hold an
         *    arrow key and still click.
         */
        final class Root extends FrameLayout {
            /** This gesture started on one of our buttons (so the game has no finger yet). */
            boolean ownGesture;
            /** Fingers driving the camera / scroll while 🎥 or ↕ is held: id → last x, y. */
            final java.util.Map<Integer, float[]> helpers = new java.util.HashMap<>();
            /** Fingers passed on to the game, in the order they came down. */
            final java.util.List<Integer> gameIds = new java.util.ArrayList<>();
            long gameDownTime;

            Root() {
                super(a);
                setWillNotDraw(false); // draws the two-clients frame
            }

            /** Two clients side by side: a thin yellow frame around the one you're using. */
            @Override
            protected void dispatchDraw(android.graphics.Canvas c) {
                float[] r = XTiler.split && !a.isInPictureInPictureMode() && !afk ? XTiler.rects[XTiler.focusedClient > 0 ? XTiler.focusedClient : 1] : null;
                LorieView lv = a.getLorieView();
                android.graphics.Rect vp = lv != null ? lv.rdViewport() : null;
                if (r != null && vp != null && vp.width() > 0 && vp.height() > 0) {
                    // Where the game picture is drawn (above the keyboard when one is open).
                    int[] from = new int[2], to = new int[2];
                    getLocationInWindow(from);
                    lv.getLocationInWindow(to);
                    float ox = to[0] - from[0] + vp.left, oy = to[1] - from[1] + vp.top, w = vp.width(), h = vp.height();
                    float sw = Math.max(1f, 1.2f * density), half = sw / 2f;
                    framePaint.setStyle(android.graphics.Paint.Style.STROKE);
                    framePaint.setStrokeWidth(sw);
                    framePaint.setColor(frameAlpha << 24 | 0xFFD54A); // soft gold
                    c.drawRect(ox + r[0] * w + half, oy + r[1] * h + half,
                            ox + (r[0] + r[2]) * w - half, oy + (r[1] + r[3]) * h - half, framePaint);
                }
                super.dispatchDraw(c); // buttons on top
            }

            @Override
            public boolean dispatchTouchEvent(MotionEvent e) {
                int act = e.getActionMasked();
                if (s.haptics() && (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN)) {
                    int i = e.getActionIndex();
                    // Fingers get a tap on our buttons; a mouse click doesn't buzz the phone.
                    if (e.getToolType(i) != MotionEvent.TOOL_TYPE_MOUSE && hitsControl(e.getX(i), e.getY(i)))
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                }
                if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN) {
                    int i = e.getActionIndex();
                    if (nearControl(e.getX(i), e.getY(i))) wake(); // faded buttons come back
                }
                if (editing) return super.dispatchTouchEvent(e);

                switch (act) {
                    case MotionEvent.ACTION_DOWN:
                        // A real first finger has downTime == eventTime; a finger that joins a gesture
                        // the game already has arrives here split off, with the older downTime.
                        ownGesture = e.getDownTime() == e.getEventTime();
                        helpers.clear();
                        gameIds.clear();
                        break;
                    case MotionEvent.ACTION_POINTER_DOWN: {
                        int i = e.getActionIndex();
                        int id = e.getPointerId(i);
                        if (childAt(e.getX(i), e.getY(i)) == null) {
                            if (cameraHeld || scrollHeld) {
                                helpers.put(id, new float[]{e.getX(i), e.getY(i)});
                                // Tap mode: scroll whatever this finger is on.
                                if (scrollHeld && !Settings.MODE_CURSOR.equals(s.touchMode()) && TouchInputHandler.rdMain != null)
                                    TouchInputHandler.rdMain.rdMoveCursorToRaw(e.getX(i) + rawOffsetX(e), e.getY(i) + rawOffsetY(e));
                                return true;
                            }
                            if (ownGesture) {
                                gameIds.add(id);
                                forwardToGame(e, gameIds.size() == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN, id);
                                return true;
                            }
                        }
                        break;
                    }
                    case MotionEvent.ACTION_MOVE:
                        for (java.util.Map.Entry<Integer, float[]> h : helpers.entrySet()) {
                            int i = e.findPointerIndex(h.getKey());
                            if (i < 0) continue;
                            float[] last = h.getValue();
                            float dx = e.getX(i) - last[0], dy = e.getY(i) - last[1];
                            last[0] = e.getX(i);
                            last[1] = e.getY(i);
                            if (cameraHeld) {
                                float k = cameraFactor();
                                if (dx != 0 || dy != 0) {
                                    TouchInputHandler mh = TouchInputHandler.rdMain;
                                    if (mh != null) mh.rdRotateBy(dx * k, dy * k);
                                    else a.getLorieView().sendMouseEvent(dx * k, dy * k, InputStub.BUTTON_UNDEFINED, false, true);
                                }
                            } else if (scrollHeld) {
                                wheelBy(-dy); // the page follows the finger, like scrolling on a phone
                            }
                        }
                        if (!gameIds.isEmpty()) forwardToGame(e, MotionEvent.ACTION_MOVE, -1);
                        break;
                    case MotionEvent.ACTION_POINTER_UP:
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        int id = e.getPointerId(e.getActionIndex());
                        if (act == MotionEvent.ACTION_CANCEL) {
                            if (!gameIds.isEmpty()) forwardToGame(e, MotionEvent.ACTION_CANCEL, -1);
                            gameIds.clear();
                            helpers.clear();
                            break;
                        }
                        if (helpers.remove(id) != null && act == MotionEvent.ACTION_POINTER_UP)
                            return true;
                        if (gameIds.contains(id)) {
                            forwardToGame(e, gameIds.size() == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP, id);
                            gameIds.remove((Integer) id);
                            if (act == MotionEvent.ACTION_POINTER_UP) return true;
                        }
                        break;
                    }
                }
                return super.dispatchTouchEvent(e);
            }

            /** Split screen: the game's half lost or got back the focus (the other app is in use). */
            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                splitFocusChanged(hasWindowFocus);
            }

            // ---------------------------------------------------------- a real mouse over our things

            private android.view.PointerIcon hand, arrow;

            /** Our button, keyboard or menu under the mouse (not the see-through FPS line), or null. */
            View pointedAt(float x, float y) {
                for (int i = getChildCount() - 1; i >= 0; i--) {
                    View v = getChildAt(i);
                    if (v.getVisibility() != View.VISIBLE || !inside(v, x, y, 0)) continue;
                    if (v.isClickable() || v.getTag(R.id.rd_overlay_id) != null) return v;
                }
                return null;
            }

            /**
             * The game draws its cursor under our buttons and menus, and Termux:X11 hides the
             * phone's pointer over the game, so the mouse used to vanish over them. Over them the
             * phone's pointer shows: a hand on the buttons, an arrow on the keyboard and menus.
             * Anywhere else this says nothing and the game view decides.
             */
            @Override
            public android.view.PointerIcon onResolvePointerIcon(MotionEvent e, int i) {
                View v = pointedAt(e.getX(i), e.getY(i));
                if (v == null) return null;
                if (hand == null) {
                    hand = android.view.PointerIcon.getSystemIcon(getContext(), android.view.PointerIcon.TYPE_HAND);
                    arrow = android.view.PointerIcon.getSystemIcon(getContext(), android.view.PointerIcon.TYPE_ARROW);
                }
                return v.getTag(R.id.rd_overlay_id) != null ? hand : arrow;
            }

            /**
             * A button takes the mouse's hover, which used to stop the game's cursor until the
             * mouse left it (it looked like lag). The floating buttons now let the hover through as
             * well, so the game's cursor keeps up underneath. Hovering near faded buttons wakes them.
             */
            @Override
            public boolean dispatchHoverEvent(MotionEvent e) {
                boolean handled = super.dispatchHoverEvent(e);
                if (editing) return handled;
                int act = e.getActionMasked();
                if (faded && (act == MotionEvent.ACTION_HOVER_MOVE || act == MotionEvent.ACTION_HOVER_ENTER)
                        && nearControl(e.getX(), e.getY()))
                    wake();
                View v = pointedAt(e.getX(), e.getY());
                if (v != null && v.getTag(R.id.rd_overlay_id) != null) return false;
                return handled;
            }

            /** The wheel over a menu or the keyboard stays there (no zooming the game behind it). */
            @Override
            public boolean dispatchGenericMotionEvent(MotionEvent e) {
                if (super.dispatchGenericMotionEvent(e)) return true;
                if (e.getActionMasked() == MotionEvent.ACTION_SCROLL
                        && e.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)) {
                    View v = pointedAt(e.getX(), e.getY());
                    return v != null && v.getTag(R.id.rd_overlay_id) == null;
                }
                return false;
            }

            /** The game window's view (the one Termux:X11 reads touches from). */
            View gameView() {
                return (View) a.getLorieView().getParent();
            }

            float rawOffsetX(MotionEvent e) { return e.getRawX() - e.getX(); }
            float rawOffsetY(MotionEvent e) { return e.getRawY() - e.getY(); }

            /** Sends the game the fingers in gameIds as their own touch, in the game view's coordinates. */
            void forwardToGame(MotionEvent e, int action, int changedId) {
                View target = gameView();
                int n = gameIds.size();
                if (n == 0) return;
                int[] from = new int[2], to = new int[2];
                getLocationOnScreen(from);
                target.getLocationOnScreen(to);
                float ox = from[0] - to[0], oy = from[1] - to[1];
                MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[n];
                MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[n];
                int changedIndex = 0;
                for (int k = 0; k < n; k++) {
                    int id = gameIds.get(k);
                    int i = e.findPointerIndex(id);
                    props[k] = new MotionEvent.PointerProperties();
                    props[k].id = id;
                    props[k].toolType = i >= 0 ? e.getToolType(i) : MotionEvent.TOOL_TYPE_FINGER;
                    coords[k] = new MotionEvent.PointerCoords();
                    if (i >= 0) e.getPointerCoords(i, coords[k]);
                    coords[k].x += ox;
                    coords[k].y += oy;
                    if (id == changedId) changedIndex = k;
                }
                if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
                    action |= changedIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
                if (action == MotionEvent.ACTION_DOWN) gameDownTime = e.getEventTime();
                MotionEvent ev = MotionEvent.obtain(gameDownTime, e.getEventTime(), action, n, props, coords,
                        e.getMetaState(), e.getButtonState(), e.getXPrecision(), e.getYPrecision(),
                        e.getDeviceId(), e.getEdgeFlags(), e.getSource(), e.getFlags());
                target.dispatchTouchEvent(ev);
                ev.recycle();
            }
        }

        /** Our visible child under (x, y) in overlay coordinates, or null. */
        View childAt(float x, float y) {
            for (int i = root.getChildCount() - 1; i >= 0; i--) {
                View v = root.getChildAt(i);
                if (v.getVisibility() != View.VISIBLE) continue;
                if (inside(v, x, y, 0))
                    return v;
            }
            return null;
        }

        // ------------------------------------------------------------------ buttons

        TextView button(String label, int size) {
            TextView b = new TextView(a);
            b.setText(label);
            b.setGravity(Gravity.CENTER);
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.42f);
            OsrsStyle.text(b, OsrsStyle.ORANGE);
            b.setAlpha(s.buttonOpacity() / 100f);
            b.setBackground(new OsrsStyle.Bevel(a, true)); // round, like the minimap orbs
            b.setLayoutParams(new FrameLayout.LayoutParams(size, size));
            return b;
        }

        void add(View v, String id, float defX, float defY) {
            v.setTag(R.id.rd_base_alpha, v.getAlpha());
            v.setTag(R.id.rd_overlay_id, id);
            v.setTag(R.id.rd_overlay_default, new float[]{defX, defY});
            root.addView(v);
        }

        @SuppressLint("ClickableViewAccessibility")
        void setupCamera(TextView b) {
            final float[] last = new float[2];
            b.setOnTouchListener((v, e) -> {
                if (editing) return false;
                LorieView lv = a.getLorieView();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        last[0] = e.getRawX();
                        last[1] = e.getRawY();
                        // From the middle of the game window, so it rotates wherever the cursor was.
                        TouchInputHandler h = TouchInputHandler.rdMain;
                        if (h != null) h.rdBeginRotate(Float.NaN, Float.NaN);
                        else lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, true, true);
                        cameraHeld = true;
                        v.setPressed(true);
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        // Finger pixels → X screen pixels (render resolution can be below native), times user speed.
                        float k = cameraFactor();
                        float dx = (e.getRawX() - last[0]) * k, dy = (e.getRawY() - last[1]) * k;
                        last[0] = e.getRawX();
                        last[1] = e.getRawY();
                        if (dx != 0 || dy != 0) {
                            TouchInputHandler mh = TouchInputHandler.rdMain;
                            if (mh != null) mh.rdRotateBy(dx, dy);
                            else lv.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        cameraHeld = false;
                        TouchInputHandler th = TouchInputHandler.rdMain;
                        if (th != null) th.rdFinishRotate(); // cursor back where it was
                        else lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, false, true);
                        v.setPressed(false);
                        v.setAlpha(s.buttonOpacity() / 100f);
                        return true;
                }
                return false;
            });
        }

        /** ↕: drag on it = mouse wheel where the cursor is (drag down = scroll down, like a scrollbar). */
        @SuppressLint("ClickableViewAccessibility")
        void setupScroll(TextView b) {
            final float[] last = new float[1];
            b.setOnTouchListener((v, e) -> {
                if (editing) return false;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        last[0] = e.getRawY();
                        scrollHeld = true;
                        v.setPressed(true);
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dy = e.getRawY() - last[0];
                        last[0] = e.getRawY();
                        wheelBy(dy);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        scrollHeld = false;
                        v.setPressed(false);
                        v.setAlpha(s.buttonOpacity() / 100f);
                        return true;
                }
                return false;
            });
        }

        /** Mouse wheel, positive = down. One wheel notch per ~15 dp of finger travel. */
        void wheelBy(float fingerPx) {
            if (fingerPx != 0)
                a.getLorieView().sendMouseWheelEvent(0, fingerPx / density * 8f);
        }

        float cameraFactor() {
            int displayScale = p.getInt("displayScale", 100);
            boolean scaled = "scaled".equals(p.getString("displayResolutionMode", "native"));
            return (scaled ? 100f / displayScale : 1f) * s.cameraSpeed() / 100f;
        }

        // ------------------------------------------------------------------ fading when idle

        /** (Re)starts the countdown to dimming the buttons. */
        void scheduleFade() {
            if (root == null) return;
            root.removeCallbacks(fadeTask);
            if (s.fadeIdle() && !editing) root.postDelayed(fadeTask, 5000);
        }

        void fadeOut() {
            if (editing || !s.fadeIdle() || root == null) return;
            faded = true;
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                Object base = v.getTag(R.id.rd_base_alpha);
                // Held, latched (⇧ on) or armed (R) buttons stay bright: you need to see they're on.
                if (v.getTag(R.id.rd_overlay_id) != null && base instanceof Float && !isOn(v))
                    v.animate().alpha((Float) base * 0.3f).setDuration(600).start();
            }
        }

        /** A button that's showing it's on: held down, a latched key, or R armed. */
        boolean isOn(View v) {
            if (v.isPressed()) return true;
            Object code = v.getTag(R.id.rd_key_code);
            if (code instanceof Integer && Keys.isSticky((Integer) code) && latched.contains(code)) return true;
            return v == rightBtn && TouchInputHandler.rdNextTapRight;
        }

        /** A touch on or near a button: all of them back to full, and the countdown starts again. */
        void wake() {
            if (root == null) return;
            if (faded) {
                faded = false;
                // Straight back (no animation): a press on a button sets its own brightness right
                // after this, and a running animation would undo it.
                for (int i = 0; i < root.getChildCount(); i++) {
                    View v = root.getChildAt(i);
                    Object base = v.getTag(R.id.rd_base_alpha);
                    if (v.getTag(R.id.rd_overlay_id) != null && base instanceof Float) {
                        v.animate().cancel();
                        v.setAlpha(isOn(v) ? 1f : (Float) base);
                    }
                }
            }
            scheduleFade();
        }

        /** On a button or within a thumb's width of one. */
        boolean nearControl(float x, float y) {
            float m = dp(32);
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getVisibility() != View.VISIBLE || v.getTag(R.id.rd_overlay_id) == null) continue;
                if (inside(v, x, y, m))
                    return true;
            }
            return false;
        }

        // ------------------------------------------------------------------ how to play, lost client

        void showHowTo() {
            if (root == null) return;
            View old = root.findViewWithTag(HowToPlay.TAG);
            if (old != null) root.removeView(old);
            root.addView(HowToPlay.build(a, s, root.getWidth(), root.getHeight(), () -> {
                View v = root.findViewWithTag(HowToPlay.TAG);
                if (v != null) root.removeView(v);
            }));
        }

        /** Two clients: one closed by itself (not from quick settings): offer to open it again. */
        void showClientLost(int n) {
            if (root == null) return;
            View old = root.findViewWithTag("rd_lost");
            if (old != null) root.removeView(old);
            Paths paths = new Paths(a);
            String name = LauncherActivity.displayName(n == 1 ? paths.credentials() : paths.credentials2());
            if (name == null || "?".equals(name)) name = a.getString(n == 1 ? R.string.rd_qs_client1 : R.string.rd_qs_client2);

            LinearLayout bar = new LinearLayout(a);
            bar.setTag("rd_lost");
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setBackground(OsrsStyle.panel(a));
            bar.setPadding(dp(14), dp(8), dp(8), dp(8));
            bar.setClickable(true);
            TextView t = new TextView(a);
            t.setText(a.getString(R.string.rd_client_lost, name));
            OsrsStyle.text(t, OsrsStyle.ORANGE);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView reopen = new TextView(a);
            reopen.setText(R.string.rd_reopen);
            reopen.setGravity(Gravity.CENTER);
            OsrsStyle.text(reopen, OsrsStyle.YELLOW);
            reopen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            OsrsStyle.Bevel rb = new OsrsStyle.Bevel(a, false);
            rb.set(OsrsStyle.ACTIVE, false);
            reopen.setBackground(rb);
            reopen.setPadding(dp(16), dp(8), dp(16), dp(8));
            final String who = name;
            reopen.setOnClickListener(v -> {
                String want = XTiler.wanted();
                String other = String.valueOf(3 - n);
                XTiler.setWanted(want.contains(other) || (XTiler.running & 1 << (3 - n)) != 0 ? "12" : String.valueOf(n));
                Toast.makeText(a, a.getString(R.string.rd_qs_client_opening, who), Toast.LENGTH_SHORT).show();
                root.removeView(bar);
            });
            bar.addView(reopen);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.min(root.getWidth() - dp(24), dp(520)),
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(16);
            root.addView(bar, lp);
            root.postDelayed(() -> { if (bar.getParent() != null) root.removeView(bar); }, 15000);
        }

        /** True if (x, y) in overlay coordinates is on one of our buttons/bars/keyboard. */
        boolean hitsControl(float x, float y) {
            for (int i = root.getChildCount() - 1; i >= 0; i--) { // topmost first
                View v = root.getChildAt(i);
                if (v.getVisibility() != View.VISIBLE) continue;
                if (inside(v, x, y, 0))
                    return v.getTag(R.id.rd_overlay_id) != null || "rd_builtin_kb".equals(v.getTag());
            }
            return false;
        }

        // ------------------------------------------------------------------ keyboards

        /**
         * The built-in keyboard only makes sense with room to spare: in split screen, floating
         * windows or very short windows the Android keyboard (which overlaps instead of taking
         * the game's space) is used even if the built-in one is selected.
         */
        boolean builtinActive() {
            return s.builtinKeyboard() && !a.isInMultiWindowMode()
                    && a.getResources().getConfiguration().screenHeightDp >= 480;
        }

        void toggleKeyboard() {
            if (!builtinActive()) {
                a.rdToggleSystemKeyboard();
                return;
            }
            if (root.findViewWithTag("rd_builtin_kb") != null) hideBuiltinKeyboard();
            else showBuiltinKeyboard();
        }

        void showBuiltinKeyboard() {
            View old = root.findViewWithTag("rd_builtin_kb");
            if (old != null) root.removeView(old);
            int[] h = new int[1];
            View kb = GameKeyboard.build(a, s, new GameKeyboard.Host() {
                @Override public void toggleLatch(int code) { Overlay.this.toggleLatch(code); }
                @Override public boolean isLatched(int code) { return latched.contains(code); }
                @Override public void onLockChanged(boolean locked) {}
                @Override public void hide() { hideBuiltinKeyboard(); }
                @Override public void refresh() { showBuiltinKeyboard(); }
                @Override public void moveButtons() { if (!editing) startEditing(); }
                @Override public void menu() { showKeyboardMenu(this); }
            }, root.getWidth(), root.getHeight(), h);
            kb.setTag("rd_builtin_kb");
            root.addView(kb); // carries its own layout params (docked band, or floating spot)
            builtinKeyboardShown = true;
            setBottomInset(h[0]); // the game shrinks to sit above the keyboard (not when floating)
            if (!p.getBoolean("rd_kb_fn_tip", false)) {
                p.edit().putBoolean("rd_kb_fn_tip", true).apply();
                Toast.makeText(a, R.string.rd_kb_fn_tip, Toast.LENGTH_LONG).show();
            }
            root.post(this::placeAll);
        }

        /** Closes the topmost panel over the game; false if none was open. */
        boolean closeTopPanel() {
            if (root == null) return false;
            if (afk) { // Back doesn't unlock it, it shows the unlock button
                showAfkControls();
                return true;
            }
            for (String tag : new String[]{"rd_zones_menu", GameKeyboard.MENU_TAG, QuickSettings.TAG, HowToPlay.TAG}) {
                View v = root.findViewWithTag(tag);
                if (v != null) {
                    root.removeView(v);
                    return true;
                }
            }
            if (editing) {
                stopEditing();
                return true;
            }
            return false;
        }

        /** Hold Fn: the keyboard menu over the game. */
        void showKeyboardMenu(GameKeyboard.Host host) {
            closeKeyboardMenu();
            View m = GameKeyboard.menuPanel(a, host, root.getWidth(), this::closeKeyboardMenu);
            root.addView(m, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void closeKeyboardMenu() {
            View m = root == null ? null : root.findViewWithTag(GameKeyboard.MENU_TAG);
            if (m != null) root.removeView(m);
        }

        void hideBuiltinKeyboard() {
            closeKeyboardMenu();
            GameKeyboard.symMode = false; // opens on letters next time, like a phone keyboard
            View kb = root.findViewWithTag("rd_builtin_kb");
            if (kb != null) root.removeView(kb);
            builtinKeyboardShown = false;
            setBottomInset(0);
            root.post(this::placeAll);
        }

        /** Android keyboard: shrink the game to end exactly where the keyboard starts. */
        void fitAboveSystemKeyboard() {
            // The same height Termux:X11 measured (the navigation bar under the keyboard is
            // already left out), so the game ends exactly where the keyboard starts, no black gap.
            setBottomInset(s.shrinkForKeyboard() ? a.rdImeHeight() : 0);
        }

        void setBottomInset(int px) {
            // Never leave the game less than ~160dp tall (small split-screen / floating windows).
            if (root.getHeight() > 0)
                px = Math.max(0, Math.min(px, root.getHeight() - dp(160)));
            if (MainActivity.rdExtraBottomInset != px) {
                MainActivity.rdExtraBottomInset = px;
                applyScale(); // RuneLite has less height now: sharper if it wouldn't fit otherwise
                a.rdRefreshInsets();
            }
        }

        /** Render resolution for the room the game has now (minus a keyboard docked under it). */
        void applyScale() {
            if (root == null || a.isInPictureInPictureMode()) return;
            s.applyRenderScaleFor(root.getWidth(), root.getHeight(), MainActivity.rdExtraBottomInset);
            TouchInputHandler.rdCameraFactor = cameraFactor(); // follows the render resolution
        }

        // ------------------------------------------------------------------ keys

        /** Tap = latch / unlatch a modifier, like holding it on a keyboard. One tap, one key state. */
        void toggleLatch(int code) {
            boolean down = !latched.contains(code);
            if (down) latched.add(code); else latched.remove(code);
            a.getLorieView().sendKeyEvent(0, code, down);
            refreshLatchedViews();
            View kb = root.findViewWithTag("rd_builtin_kb"); // capitals / symbols while Shift is held
            if (kb != null) GameKeyboard.sync(kb, code, down);
        }

        void refreshLatchedViews() {
            for (int i = 0; i < root.getChildCount(); i++)
                refreshLatched(root.getChildAt(i));
        }

        void refreshLatched(View v) {
            Object code = v.getTag(R.id.rd_key_code);
            if (code instanceof Integer && Keys.isSticky((Integer) code)) {
                boolean on = latched.contains(code);
                paintActive((TextView) v, on);
                v.setAlpha(on ? 1f : s.buttonOpacity() / 100f);
            }
            if (v instanceof ViewGroup)
                for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++)
                    refreshLatched(((ViewGroup) v).getChildAt(i));
        }

        /** Collapsible strip of keys picked in settings. Each tap sends exactly that key. */
        LinearLayout buildKeybar(int size) {
            int h = Math.round(size * 0.8f);
            LinearLayout bar = new LinearLayout(a);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h));

            TextView handle = keyView(s.keybarCollapsed() ? "\u2328 \u25B8" : "\u25C2", h); // ⌨ ▸ / ◂
            handle.setOnClickListener(v -> {
                if (editing) return;
                s.setKeybarCollapsed(!s.keybarCollapsed());
                attach();
            });
            bar.addView(handle);
            if (s.keybarCollapsed())
                return bar;

            for (String name : s.keybarKeys().split(",")) {
                if (name.trim().isEmpty()) continue;
                int sc = Keys.shortcut(name);
                if (sc >= 0) { // Copy / Paste / Cut
                    TextView k = keyView(Keys.shortcutLabel(name), h);
                    bindShortcut(k, sc);
                    bar.addView(k);
                    continue;
                }
                int code = Keys.code(name);
                if (code < 0) continue; // unknown names are skipped (settings explains the format)
                TextView k = keyView(Keys.label(name), h);
                bindKey(k, code);
                bar.addView(k);
            }
            return bar;
        }

        /** A key on screen: down while the finger is down, exactly like the physical key. Ctrl/Alt/Shift latch. */
        @SuppressLint("ClickableViewAccessibility")
        void bindKey(TextView k, int code) {
            k.setTag(R.id.rd_key_code, code);
            if (Keys.isSticky(code)) {
                k.setOnClickListener(v -> { if (!editing) toggleLatch(code); });
                return;
            }
            k.setOnTouchListener((v, e) -> {
                if (editing) return false;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        a.getLorieView().sendKeyEvent(0, code, true);
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, code, false);
                        v.setAlpha(s.buttonOpacity() / 100f);
                        return true;
                }
                return true;
            });
        }

        /** Copy / Paste / Cut: one tap sends that one Ctrl shortcut. */
        void bindShortcut(TextView k, int key) {
            k.setOnClickListener(v -> { if (!editing) Keys.sendShortcut(a.getLorieView(), key); });
        }

        /** Key buttons from settings: one movable, resizable button per key. */
        void addKeyButtons(int size) {
            java.util.Map<String, Integer> seen = new java.util.HashMap<>();
            int i = 0;
            String[] list = s.keyButtons().split(",");
            for (int at = 0; at < list.length; at++) {
                String name = list[at].trim();
                int code = Keys.code(name), sc = Keys.shortcut(name);
                if (name.isEmpty() || (code < 0 && sc < 0)) continue; // unknown names are skipped (settings explains the format)
                String base = "key_" + name.toLowerCase(java.util.Locale.ROOT);
                int n = seen.merge(base, 1, Integer::sum);
                String label = sc >= 0 ? Keys.shortcutLabel(name) : Keys.label(name);
                TextView k = button(label, size);
                if (label.length() > 4) k.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.24f);
                else if (label.length() > 2) k.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.30f);
                else if (OsrsStyle.isDigit(label)) k.setTypeface(OsrsStyle.digits(a));
                if (sc >= 0) bindShortcut(k, sc);
                else bindKey(k, code);
                k.setTag(R.id.rd_key_index, at); // its place in the list, to take it out (move mode's bin)
                // Fresh ones line up along the top, left of the middle; move them where you like.
                add(k, n == 1 ? base : base + "_" + n, Math.min(0.92f, 0.22f + 0.07f * i), 0.16f);
                i++;
            }
        }

        TextView keyView(String label, int h) {
            TextView k = new TextView(a);
            k.setText(label);
            k.setGravity(Gravity.CENTER);
            OsrsStyle.text(k, OsrsStyle.ORANGE);
            if (OsrsStyle.isDigit(label)) k.setTypeface(OsrsStyle.digits(a));
            k.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.38f);
            k.setMinWidth(h);
            k.setPadding(dp(8), 0, dp(8), 0);
            k.setAlpha(s.buttonOpacity() / 100f);
            k.setBackground(new OsrsStyle.Bevel(a, false));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h);
            lp.setMargins(dp(2), 0, dp(2), 0);
            k.setLayoutParams(lp);
            return k;
        }

        /** On = red "selected tab" stone with yellow text; off = plain stone, orange text. */
        void paintActive(TextView v, boolean on) {
            if (v.getBackground() instanceof OsrsStyle.Bevel)
                ((OsrsStyle.Bevel) v.getBackground()).set(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, on);
            v.setTextColor(on ? OsrsStyle.YELLOW : OsrsStyle.ORANGE);
        }

        /** R button: armed = the next tap on the game is a right click (one-shot). */
        void setRightArmed(boolean armed) {
            TouchInputHandler.rdNextTapRight = armed;
            if (rightBtn == null) return;
            paintActive(rightBtn, armed);
            rightBtn.setAlpha(armed ? 1f : s.buttonOpacity() / 100f);
        }

        // ------------------------------------------------------------------ mode + menu

        String modeLabel() {
            return Settings.MODE_CURSOR.equals(s.touchMode()) ? "🖱" : "👆"; // 🖱 / 👆
        }

        void toggleMode() {
            if (editing) return;
            String next = Settings.MODE_CURSOR.equals(s.touchMode()) ? Settings.MODE_TAP : Settings.MODE_CURSOR;
            s.setTouchMode(next); // Termux:X11 reloads input when this pref changes
            modeBtn.setText(modeLabel());
            Toast.makeText(a, Settings.MODE_CURSOR.equals(next) ? R.string.rd_mode_cursor : R.string.rd_mode_tap,
                    Toast.LENGTH_SHORT).show();
        }

        /** Hands the control settings and the marked zones to Termux:X11's touch handler. */
        void applyControlHooks() {
            TouchInputHandler.rdLongPressRightMode = s.longPressRightMode();
            TouchInputHandler.rdInstantTap = s.instantTap();
            TouchInputHandler.rdTapSlopPx = s.tapWigglePx(a);
            TouchInputHandler.rdMenuSlide = s.menuSlide();
            TouchInputHandler.rdScrollPxPerNotch = dp(36); // finger travel per mouse-wheel notch
            final Zones zones = new Zones(p);
            TouchInputHandler.rdTapGate = XTiler::pickOnly; // only acts with two clients side by side
            TouchInputHandler.rdRotateSpot = ControlOverlay::rotateSpot;
            TouchInputHandler.rdZones = (x, y) -> {
                android.graphics.Rect vp = a.getLorieView().rdViewport(); // the game picture (above a keyboard)
                if (vp.width() <= 0 || vp.height() <= 0) return TouchInputHandler.RD_ZONE_NONE;
                float lx = x - vp.left, ly = y - vp.top;
                String layout = zoneLayout();
                if (layout == null) return TouchInputHandler.RD_ZONE_NONE;
                return zones.at(layout, lx, ly, zoneSpace(lx / vp.width(), ly / vp.height(), vp.width(), vp.height()));
            };
        }

        /**
         * Two clients: something changed (opened / closed, side by side or not, the one you're
         * using). The frame moves; side by side or not changes the resolution each one needs;
         * open quick settings show the new state.
         */
        void tilerChanged() {
            if (root == null) return;
            if (XTiler.tooSmall) {
                XTiler.tooSmall = false; // dealt with; set again if it happens again
                // One started alone with the whole screen's (bigger) UI scale before the other was
                // opened: they can't share this window, so show one at a time instead of
                // overlapping. Only for this window size: when the window grows again (out of
                // split screen, rotated), both come back by themselves.
                int big = XTiler.clientScale[1] > XTiler.clientScale[2] + 0.01f ? 1
                        : XTiler.clientScale[2] > XTiler.clientScale[1] + 0.01f ? 2 : 0;
                if (big != 0 && XTiler.clientScale[3 - big] > 0 && !XTiler.solo) {
                    XTiler.solo = true;
                    XTiler.autoSolo = true;
                    autoSoloW = root.getWidth();
                    autoSoloH = root.getHeight();
                    XTiler.poke();
                    if (!toldTooSmall) Toast.makeText(a, a.getString(R.string.rd_two_one_bigger, big), Toast.LENGTH_LONG).show();
                } else if (!toldTooSmall) {
                    Toast.makeText(a, R.string.rd_two_too_small, Toast.LENGTH_LONG).show();
                }
                toldTooSmall = true; // the explanation once per game
            }
            if (XTiler.split && XTiler.focusedClient != lastFocused) flashFrame();
            lastFocused = XTiler.focusedClient;
            root.invalidate();
            if (XTiler.split != lastSplit) {
                lastSplit = XTiler.split;
                applyScale();
                TouchInputHandler.rdCameraFactor = cameraFactor();
            }
            // RuneLite's side panel opened / closed (the game area changed): the zone boxes follow.
            float[][] fr = XTiler.frames, gm = XTiler.games;
            if (fr != lastFrames || gm != lastGames) {
                lastFrames = fr;
                lastGames = gm;
                if (editing) {
                    for (String id : Zones.IDS) {
                        View old = root.findViewWithTag("rd_zone_" + id);
                        if (old != null) root.removeView(old);
                    }
                    showZoneBoxes();
                }
            }
            if (XTiler.running != lastRunning || XTiler.starting != lastStarting) {
                boolean first = lastRunning < 0;
                lastRunning = XTiler.running;
                lastStarting = XTiler.starting;
                if (!first && quickHost.isOpen()) showQuick();
            }
        }

        /** Switched clients: the frame lights up, then fades back to barely there. */
        void flashFrame() {
            if (frameFade != null) frameFade.cancel();
            frameFade = android.animation.ValueAnimator.ofInt(FRAME_FLASH, FRAME_REST);
            frameFade.setStartDelay(500);
            frameFade.setDuration(900);
            frameFade.addUpdateListener(an -> {
                frameAlpha = (Integer) an.getAnimatedValue();
                if (root != null) root.invalidate();
            });
            frameAlpha = FRAME_FLASH;
            frameFade.start();
        }

        // ------------------------------------------------------------------ quick settings

        /** Opens quick settings; if they're already open, redraws them where you were scrolled to. */
        void showQuick() {
            showQuick(quickScroll());
        }

        void showQuick(int scrollY) {
            if (editing || root == null) return;
            a.setCapturingEnabled(false); // a locked mouse is freed so it can use the menu
            closeQuick();
            View panel = QuickSettings.build(a, s, quickHost, root.getWidth(), root.getHeight());
            root.addView(panel);
            View sv = panel.findViewWithTag(QuickSettings.SCROLL_TAG);
            if (sv != null && scrollY > 0) {
                // Before the first frame, so it never shows the top first.
                sv.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        sv.getViewTreeObserver().removeOnPreDrawListener(this);
                        sv.scrollTo(0, scrollY);
                        return true;
                    }
                });
            }
        }

        /** How far the open quick settings are scrolled (0 if closed). */
        int quickScroll() {
            View old = root == null ? null : root.findViewWithTag(QuickSettings.TAG);
            View sv = old == null ? null : old.findViewWithTag(QuickSettings.SCROLL_TAG);
            return sv == null ? 0 : sv.getScrollY();
        }

        void closeQuick() {
            View old = root.findViewWithTag(QuickSettings.TAG);
            if (old != null) root.removeView(old);
        }

        final QuickSettings.Host quickHost = new QuickSettings.Host() {
            @Override public void close() { closeQuick(); }
            @Override public boolean isOpen() { return root != null && root.findViewWithTag(QuickSettings.TAG) != null; }
            @Override public void reopen() { showQuick(); }
            @Override public void rebuildButtons() {
                int y = quickScroll();
                attach();
                root.post(() -> showQuick(y)); // once the new layout has its size
            }
            @Override public void touchModeChanged() { if (modeBtn != null) modeBtn.setText(modeLabel()); }
            @Override public void toggleKeyboard() { Overlay.this.toggleKeyboard(); }
            @Override public void moveButtons() { startEditing(); }
            @Override public void runeliteSidebar() {
                // RuneLite's own "Sidebar toggle key" (default Ctrl+F11), to the client in use.
                Keys.sendShortcut(a.getLorieView(), android.view.KeyEvent.KEYCODE_F11);
            }
            @Override public void editZones() {
                closeQuick();
                if (!editing) startEditing();
                FrameLayout r = root;
                if (r != null) r.post(Overlay.this::showZonesMenu);
            }
            @Override public void applyVisibility() { Overlay.this.applyVisibility(); }
            @Override public void applyDisplay() {
                applyScale();
                TouchInputHandler.rdCameraFactor = cameraFactor();
            }
            @Override public void applySustained() { ControlOverlay.applySustained(a); }
            @Override public void howTo() { closeQuick(); showHowTo(); }
            @Override public void toggleStats() { showStats(); }
            @Override public void startAfk(boolean mini) { closeQuick(); Overlay.this.startAfk(mini); }
        };

        // ------------------------------------------------------------------ moving buttons

        @SuppressLint("ClickableViewAccessibility")
        void startEditing() {
            startEditing(false);
        }

        /** quiet: coming back after the buttons were rebuilt (added / removed / undone), no hint again. */
        void startEditing(boolean quiet) {
            wake();
            root.removeCallbacks(fadeTask);
            editing = true; // the built-in keyboard stays open: buttons are placed above it
            applyVisibility(); // hidden buttons (mouse plugged in) come back while moving
            // Top of the screen: "Zones" (mark the inventory / minimap / chat / sidebar), "+ Add", "Undo", "Done".
            editBar = new LinearLayout(a);
            editBar.setOrientation(LinearLayout.HORIZONTAL);
            zonesChip = editChip(a.getString(R.string.rd_zones_title));
            zonesChip.setOnClickListener(v -> showZonesMenu());
            TextView addChip = editChip(a.getString(R.string.rd_move_add));
            addChip.setOnClickListener(v -> showAddMenu());
            undoChip = editChip(a.getString(R.string.rd_move_undo));
            undoChip.setOnClickListener(v -> undoLast());
            doneChip = editChip(a.getString(R.string.rd_move_done));
            doneChip.setOnClickListener(v -> stopEditing());
            for (TextView chip : new TextView[]{zonesChip, addChip, undoChip, doneChip}) {
                LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (chip != doneChip) gap.setMarginEnd(dp(8));
                editBar.addView(chip, gap);
            }
            updateUndoChip();
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(16);
            root.addView(editBar, lp);
            if (!quiet)
                Toast.makeText(a, a.getString(R.string.rd_move_hint,
                        a.getString("port".equals(layoutName()) ? R.string.rd_portrait : R.string.rd_landscape)), Toast.LENGTH_LONG).show();

            guides = new Guides(a, dp(1.5f));
            root.addView(guides, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            addBin();

            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getTag(R.id.rd_overlay_id) == null) continue;
                armForMoving(v);
            }
            showZoneBoxes(); // marked panels, to adjust
        }

        @SuppressLint("ClickableViewAccessibility")
        void armForMoving(View v) {
            v.setAlpha(1f);
            if (v instanceof ViewGroup) disarmChildren((ViewGroup) v); // let drags reach the group
            final float[] off = new float[2];
            // Pinch: one finger on the button, a second anywhere (buttons are too small for two).
            final float[] pinch = new float[2]; // distance and scale when the second finger came down
            final long[] lastTap = new long[1];
            final float[] down = new float[2];
            final boolean[] dragging = new boolean[1];
            final UndoStep[] before = new UndoStep[1];
            v.setOnTouchListener((view, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        before[0] = snapshot(false, posKeys(view)); // what Undo goes back to
                        off[0] = view.getX() - e.getRawX();
                        off[1] = view.getY() - e.getRawY();
                        down[0] = e.getRawX();
                        down[1] = e.getRawY();
                        pinch[0] = 0;
                        dragging[0] = false;
                        collectSnapLines(view);
                        long now = android.os.SystemClock.uptimeMillis();
                        if (now - lastTap[0] < 300) { // double-tap: back to the normal size
                            setButtonScale(view, 1f);
                            saveScale(view);
                            savePosition(view);
                            lastTap[0] = 0;
                        } else {
                            lastTap[0] = now;
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_POINTER_DOWN:
                        if (e.getPointerCount() == 2) {
                            pinch[0] = Math.max(1f, spread(e));
                            pinch[1] = view.getScaleX();
                            lastTap[0] = 0;
                            endDrag(view);
                            dragging[0] = false;
                        }
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (pinch[0] > 0 && e.getPointerCount() >= 2) {
                            setButtonScale(view, pinch[1] * spread(e) / pinch[0]);
                            return true;
                        }
                        if (pinch[0] > 0) return true;
                        // With the built-in keyboard open, buttons can't go under it.
                        int bottom = root.getHeight() - GameKeyboard.dockHeight(builtinKeyboardView());
                        float w = visualW(view), h = visualH(view);
                        float maxX = Math.max(0, root.getWidth() - w), maxY = Math.max(0, bottom - h);
                        float[] sx = snap(clamp(e.getRawX() + off[0], 0, maxX), w, snapX, maxX);
                        float[] sy = snap(clamp(e.getRawY() + off[1], 0, maxY), h, snapY, maxY);
                        view.setX(sx[0]);
                        view.setY(sy[0]);
                        if (Math.abs(e.getRawX() - down[0]) + Math.abs(e.getRawY() - down[1]) > dp(10)) {
                            lastTap[0] = 0; // a drag, not a tap
                            if (!dragging[0]) {
                                dragging[0] = true;
                                view.bringToFront(); // over the bin and the lines
                                if (bin != null) bin.setVisibility(View.VISIBLE);
                            }
                        }
                        if (guides != null) guides.show(sx[1], sy[1]);
                        if (dragging[0]) hoverBin(overBin(view));
                        return true;
                    }
                    case MotionEvent.ACTION_POINTER_UP:
                        if (pinch[0] > 0 && e.getPointerCount() == 2) {
                            pinch[0] = 0;
                            saveScale(view);
                            savePosition(view);
                            // Dragging carries on with the finger that's left, without a jump.
                            int keep = e.getActionIndex() == 0 ? 1 : 0;
                            float rx = e.getRawX() + (e.getX(keep) - e.getX(e.getActionIndex()));
                            float ry = e.getRawY() + (e.getY(keep) - e.getY(e.getActionIndex()));
                            off[0] = view.getX() - rx;
                            off[1] = view.getY() - ry;
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        boolean binned = dragging[0] && e.getActionMasked() == MotionEvent.ACTION_UP && overBin(view);
                        endDrag(view);
                        dragging[0] = false;
                        if (binned) {
                            root.post(() -> throwAway(view)); // after this touch is done: it rebuilds the buttons
                            return true;
                        }
                        if (pinch[0] > 0) saveScale(view);
                        pinch[0] = 0;
                        savePosition(view);
                        if (before[0] != null && before[0].changed(p)) pushUndo(before[0]);
                        before[0] = null;
                        return true;
                    }
                }
                return true;
            });
        }

        void disarmChildren(ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                c.setOnTouchListener(null);
                c.setOnClickListener(null);
                c.setClickable(false);
                c.setLongClickable(false);
                if (c instanceof ViewGroup) disarmChildren((ViewGroup) c);
            }
        }

        void stopEditing() {
            // Done: every zone box is saved for this layout as it is now, moved or not, so the
            // whole layout is marked in one go and comes back whenever this layout does.
            for (String id : Zones.IDS) {
                View box = root.findViewWithTag("rd_zone_" + id);
                if (box != null) saveZoneBox(id, box);
            }
            editing = false;
            undo.clear();
            root.removeView(editBar);
            attach(); // rebuild with normal touch handling (zone boxes go with the old layout)
        }

        /** Buttons were added or taken away: build them all again and stay in move mode. */
        void rebuildEditing() {
            editing = false;
            attach();
            FrameLayout r = root;
            r.post(() -> { if (root == r && !editing) startEditing(true); });
        }

        // ---- Move mode: snapping ----

        TextView undoChip;
        Guides guides;
        TextView bin;
        float[] snapX = new float[0], snapY = new float[0];

        /** Lines a button can line up with: the middle of the screen, and the edges and middles of the others. */
        void collectSnapLines(View moving) {
            java.util.List<Float> xs = new java.util.ArrayList<>(), ys = new java.util.ArrayList<>();
            xs.add(0f);
            xs.add(root.getWidth() / 2f);
            xs.add((float) root.getWidth());
            ys.add(0f);
            ys.add(root.getHeight() / 2f);
            ys.add((float) (root.getHeight() - GameKeyboard.dockHeight(builtinKeyboardView())));
            for (int i = 0; i < root.getChildCount(); i++) {
                View o = root.getChildAt(i);
                if (o == moving || o.getVisibility() != View.VISIBLE || o.getTag(R.id.rd_overlay_id) == null) continue;
                float w = visualW(o), h = visualH(o);
                xs.add(o.getX());
                xs.add(o.getX() + w / 2f);
                xs.add(o.getX() + w);
                ys.add(o.getY());
                ys.add(o.getY() + h / 2f);
                ys.add(o.getY() + h);
            }
            snapX = toArray(xs);
            snapY = toArray(ys);
        }

        static float[] toArray(java.util.List<Float> l) {
            float[] out = new float[l.size()];
            for (int i = 0; i < out.length; i++) out[i] = l.get(i);
            return out;
        }

        /**
         * pos is the button's left (or top), len its size: if its start, middle or end comes within a few
         * dp of a line, it moves onto it. Returns {position, line it sits on or NaN}.
         */
        float[] snap(float pos, float len, float[] lines, float max) {
            float reach = dp(8), best = Float.NaN, line = Float.NaN;
            for (float l : lines)
                for (float own : new float[]{pos, pos + len / 2f, pos + len}) {
                    float d = l - own;
                    if (Math.abs(d) <= reach && (Float.isNaN(best) || Math.abs(d) < Math.abs(best))) {
                        best = d;
                        line = l;
                    }
                }
            if (Float.isNaN(best) || pos + best < 0 || pos + best > max) return new float[]{pos, Float.NaN};
            return new float[]{pos + best, line};
        }

        // ---- Move mode: the bin ----

        void addBin() {
            bin = new TextView(a);
            bin.setText("\uD83D\uDDD1"); // 🗑
            bin.setGravity(Gravity.CENTER);
            bin.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            bin.setBackground(new OsrsStyle.Bevel(a, true));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(20) + GameKeyboard.dockHeight(builtinKeyboardView());
            bin.setVisibility(View.INVISIBLE); // laid out already, shown while a button is dragged
            root.addView(bin, lp);
        }

        boolean overBin(View v) {
            if (bin == null || bin.getVisibility() != View.VISIBLE) return false;
            float cx = v.getX() + visualW(v) / 2f, cy = v.getY() + visualH(v) / 2f, m = dp(10);
            return cx >= bin.getLeft() - m && cx <= bin.getRight() + m && cy >= bin.getTop() - m && cy <= bin.getBottom() + m;
        }

        void hoverBin(boolean on) {
            if (bin == null) return;
            paintActive(bin, on);
            bin.setScaleX(on ? 1.15f : 1f);
            bin.setScaleY(on ? 1.15f : 1f);
        }

        void endDrag(View v) {
            if (guides != null) guides.show(Float.NaN, Float.NaN);
            if (bin != null) {
                hoverBin(false);
                bin.setVisibility(View.INVISIBLE);
            }
        }

        /** The one-finger camera button: bright when it's on, dim when off. */
        void styleWorldCam(TextView b) {
            boolean on = s.worldDragCamera();
            OsrsStyle.text(b, on ? OsrsStyle.YELLOW : OsrsStyle.DIM);
            b.setContentDescription(a.getString(on ? R.string.rd_world_cam_on : R.string.rd_world_cam_off));
        }

        /** Which setting shows each built-in button (the 🖱 / 👆 button always stays). */
        String showPref(String id) {
            switch (id) {
                case "quick": return Settings.SHOW_QUICK;
                case "kbd": return "rd_show_keyboard_button";
                case "right": return "rd_show_right_button";
                case "shift": return "rd_show_shift";
                case "scroll": return Settings.SHOW_SCROLL;
                case "cam": return "rd_show_camera";
                case "keybar": return "rd_show_keybar";
                case "afk": return Settings.SHOW_AFK;
                case "worldcam": return Settings.SHOW_WORLD_CAM;
                default: return null;
            }
        }

        /** Dropped on the bin: the button goes (Undo, "+ Add" or settings bring it back). */
        void throwAway(View v) {
            String id = (String) v.getTag(R.id.rd_overlay_id);
            Object at = v.getTag(R.id.rd_key_index);
            if (id != null && id.startsWith("key_") && at instanceof Integer) {
                String[] list = s.keyButtons().split(",");
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < list.length; i++) {
                    if (i == (Integer) at || list[i].trim().isEmpty()) continue;
                    if (b.length() > 0) b.append(", ");
                    b.append(list[i].trim());
                }
                pushUndo(snapshot(true, Settings.KEY_BUTTONS));
                p.edit().putString(Settings.KEY_BUTTONS, b.toString()).apply();
            } else {
                String pref = id == null ? null : showPref(id);
                if (pref == null) { // the touch mode button: it's also the way to quick settings
                    Toast.makeText(a, R.string.rd_move_keep_mode, Toast.LENGTH_SHORT).show();
                    placeAll(); // back where it was
                    return;
                }
                pushUndo(snapshot(true, pref));
                p.edit().putBoolean(pref, false).apply();
            }
            Toast.makeText(a, R.string.rd_move_thrown, Toast.LENGTH_SHORT).show();
            rebuildEditing();
        }

        // ---- Move mode: "+ Add" ----

        static final String[][] ADD_KEYS = {
                {"Esc", "Space", "Enter", "Tab", "Backspace", "Delete", "Ctrl", "Alt", "Shift", "Up", "Down", "Left",
                        "Right", "PgUp", "PgDn", "Home", "End", "Insert", "Paste", "Copy"},
                {"F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"},
                {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
                {"A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M", "N", "O", "P", "Q", "R", "S",
                        "T", "U", "V", "W", "X", "Y", "Z"},
                {"-", "=", "[", "]", ";", "'", ".", "/", "\\", "`"},
        };
        static final int[] ADD_KEY_SECTIONS = {R.string.rd_move_add_keys, R.string.rd_move_add_fkeys,
                R.string.rd_move_add_numbers, R.string.rd_move_add_letters, R.string.rd_move_add_symbols};

        /** Built-in buttons that are switched off come back from here; any key becomes its own button. */
        void showAddMenu() {
            if (!editing || root == null) return;
            Runnable close = () -> { View m = root.findViewWithTag("rd_add_menu"); if (m != null) root.removeView(m); };
            close.run();
            GamePanel m = new GamePanel(a, "rd_add_menu", a.getString(R.string.rd_move_add_title), root.getWidth(), 6, close);
            String[][] builtIn = {
                    {"quick", a.getString(R.string.rd_move_add_quick)}, {"kbd", a.getString(R.string.rd_move_add_kbd)},
                    {"right", a.getString(R.string.rd_move_add_right)}, {"shift", a.getString(R.string.rd_move_add_shift)},
                    {"scroll", a.getString(R.string.rd_move_add_scroll)}, {"cam", a.getString(R.string.rd_move_add_cam)},
                    {"keybar", a.getString(R.string.rd_move_add_keybar)}, {"afk", a.getString(R.string.rd_move_add_afk)},
                    {"worldcam", a.getString(R.string.rd_move_add_worldcam)}};
            boolean header = false;
            for (String[] b : builtIn) {
                String pref = showPref(b[0]);
                boolean defaultOn = !Settings.SHOW_SCROLL.equals(pref) && !Settings.SHOW_AFK.equals(pref)
                        && !Settings.SHOW_WORLD_CAM.equals(pref);
                if (p.getBoolean(pref, defaultOn)) continue;
                if (!header) {
                    m.section(a.getString(R.string.rd_move_add_buttons));
                    header = true;
                }
                m.tile(b[1], false, () -> {
                    close.run();
                    pushUndo(snapshot(true, pref));
                    p.edit().putBoolean(pref, true).apply();
                    rebuildEditing();
                });
            }
            for (int sec = 0; sec < ADD_KEYS.length; sec++) {
                m.section(a.getString(ADD_KEY_SECTIONS[sec]));
                for (String name : ADD_KEYS[sec])
                    m.tile(Keys.shortcut(name) >= 0 ? name : Keys.label(name), false, () -> { close.run(); addKeyButton(name); });
            }
            m.hint(a.getString(R.string.rd_move_add_hint));
            root.addView(m.scrim);
        }

        /** A new key button, in the middle of the screen to drag where you want it. */
        void addKeyButton(String name) {
            String list = s.keyButtons().trim();
            String next = list.isEmpty() ? name : list + ", " + name;
            // Its id, the same way addKeyButtons() counts: the n-th button for this key.
            String base = "key_" + name.toLowerCase(java.util.Locale.ROOT);
            int n = 0;
            for (String k : next.split(","))
                if ((Keys.code(k.trim()) >= 0 || Keys.shortcut(k.trim()) >= 0)
                        && ("key_" + k.trim().toLowerCase(java.util.Locale.ROOT)).equals(base)) n++;
            String pos = "rd_pos_" + layoutName() + "_" + (n == 1 ? base : base + "_" + n);
            pushUndo(snapshot(true, Settings.KEY_BUTTONS, pos + "_x", pos + "_y", pos + "_s"));
            p.edit().putString(Settings.KEY_BUTTONS, next)
                    .putFloat(pos + "_x", 0.5f).putFloat(pos + "_y", 0.5f).putFloat(pos + "_s", 1f).apply();
            rebuildEditing();
        }

        // ---- Move mode: undo ----

        /** Settings as they were before one change (null = wasn't set); rebuild: buttons came or went. */
        static final class UndoStep {
            final String[] keys;
            final Object[] values;
            final boolean rebuild;

            UndoStep(String[] keys, Object[] values, boolean rebuild) {
                this.keys = keys;
                this.values = values;
                this.rebuild = rebuild;
            }

            boolean changed(SharedPreferences p) {
                java.util.Map<String, ?> now = p.getAll();
                for (int i = 0; i < keys.length; i++)
                    if (!java.util.Objects.equals(values[i], now.get(keys[i]))) return true;
                return false;
            }
        }

        /** Kept while move mode is open (also across rebuilds), cleared by Done. */
        final java.util.ArrayDeque<UndoStep> undo = new java.util.ArrayDeque<>();

        UndoStep snapshot(boolean rebuild, String... keys) {
            java.util.Map<String, ?> all = p.getAll();
            Object[] v = new Object[keys.length];
            for (int i = 0; i < keys.length; i++) v[i] = all.get(keys[i]);
            return new UndoStep(keys, v, rebuild);
        }

        String[] posKeys(View v) {
            String key = "rd_pos_" + layoutName() + "_" + v.getTag(R.id.rd_overlay_id);
            return new String[]{key + "_x", key + "_y", key + "_s"};
        }

        void pushUndo(UndoStep u) {
            undo.addLast(u);
            while (undo.size() > 50) undo.removeFirst();
            updateUndoChip();
        }

        void updateUndoChip() {
            if (undoChip != null) undoChip.setAlpha(undo.isEmpty() ? 0.45f : 1f);
        }

        void undoLast() {
            UndoStep u = undo.pollLast();
            if (u == null) {
                Toast.makeText(a, R.string.rd_move_nothing_to_undo, Toast.LENGTH_SHORT).show();
                return;
            }
            SharedPreferences.Editor e = p.edit();
            for (int i = 0; i < u.keys.length; i++) {
                Object o = u.values[i];
                String k = u.keys[i];
                if (o == null) e.remove(k);
                else if (o instanceof Boolean) e.putBoolean(k, (Boolean) o);
                else if (o instanceof Float) e.putFloat(k, (Float) o);
                else if (o instanceof Integer) e.putInt(k, (Integer) o);
                else if (o instanceof String) e.putString(k, (String) o);
            }
            e.apply();
            if (u.rebuild) {
                rebuildEditing();
                return;
            }
            placeAll(); // everything from the saved spots, the undone one included
            updateUndoChip();
        }

        TextView editChip(String text) {
            TextView t = new TextView(a);
            t.setText(text);
            OsrsStyle.text(t, OsrsStyle.YELLOW);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            t.setPadding(dp(14), dp(9), dp(14), dp(9));
            t.setBackground(new OsrsStyle.Bevel(a, false));
            return t;
        }

        // ------------------------------------------------------------------ interface zones

        static final int[] ZONE_COLORS = {0xFF4FC3F7, 0xFF81C784, 0xFFFFB74D, 0xFFBA68C8};

        String zoneName(String id) {
            switch (id) {
                case "inventory": return a.getString(R.string.rd_zone_inventory);
                case "minimap": return a.getString(R.string.rd_zone_minimap);
                case "chat": return a.getString(R.string.rd_zone_chat);
                default: return a.getString(R.string.rd_zone_sidebar);
            }
        }

        /** The game picture's spot inside the overlay: x, y, width, height. */
        int[] gameRect() {
            LorieView lv = a.getLorieView();
            int[] l = new int[2], r = new int[2];
            lv.getLocationInWindow(l);
            root.getLocationInWindow(r);
            // The game picture itself (above a keyboard, without letterboxing), the same area the
            // touch handler measures zones in.
            android.graphics.Rect vp = lv.rdViewport();
            if (vp.width() > 0 && vp.height() > 0)
                return new int[]{l[0] - r[0] + vp.left, l[1] - r[1] + vp.top, vp.width(), vp.height()};
            return new int[]{l[0] - r[0], l[1] - r[1], lv.getWidth(), lv.getHeight()};
        }

        /** "Zones" in move mode: tick the panels to mark; each shows a box to drag and resize. */
        void showZonesMenu() {
            if (!editing || root == null) return;
            Zones zones = new Zones(p);
            String orient = zoneLayout();
            if (orient == null) {
                Toast.makeText(a, R.string.rd_zones_wait, Toast.LENGTH_SHORT).show();
                return;
            }
            Runnable close = () -> { View m = root.findViewWithTag("rd_zones_menu"); if (m != null) root.removeView(m); };
            close.run();
            GamePanel m = new GamePanel(a, "rd_zones_menu", a.getString(R.string.rd_zones_title), root.getWidth(), 2, close);
            // Whether they fit every layout here, or why not (the old way: screen spots per orientation).
            // Whether this layout (this window size, render resolution, one or two clients) has its
            // own zones saved yet.
            boolean mapped = false;
            for (String id : Zones.IDS) if (zones.enabled(orient, id) && zones.saved(orient, id)) mapped = true;
            m.hint(a.getString(mapped ? R.string.rd_zones_layout_saved : R.string.rd_zones_layout_new));
            for (String id : Zones.IDS) {
                final TextView[] tile = new TextView[1];
                tile[0] = m.tile(zoneName(id), zones.enabled(orient, id), () -> {
                    boolean on = !zones.enabled(orient, id);
                    zones.setEnabled(orient, id, on);
                    GamePanel.paint(tile[0], on);
                    View old = root.findViewWithTag("rd_zone_" + id);
                    if (old != null) root.removeView(old);
                    if (on) {
                        addZoneBox(id);
                        View menu = root.findViewWithTag("rd_zones_menu"); // the list stays on top
                        if (menu != null) menu.bringToFront();
                    }
                });
            }
            root.addView(m.scrim);
        }

        void showZoneBoxes() {
            Zones zones = new Zones(p);
            String layout = zoneLayout();
            if (layout == null) return;
            for (String id : Zones.IDS)
                if (zones.enabled(layout, id)) addZoneBox(id);
        }

        /**
         * A see-through box over one panel: drag it to move, drag ◢ to resize. The sidebar box
         * always runs the full height. Saved when you let go.
         */
        @SuppressLint("ClickableViewAccessibility")
        void addZoneBox(String id) {
            Zones zones = new Zones(p);
            String orient = zoneLayout();
            if (orient == null) return;
            int[] g = gameRect();
            if (g[2] <= 0 || g[3] <= 0) return;
            Zones.Space sp = zoneSpace(Float.NaN, Float.NaN, g[2], g[3]);
            android.graphics.RectF r = zones.rect(orient, id, sp);
            boolean auto = Zones.automatic(id, sp.game);
            if (r.width() < 1 || r.height() < 1) return; // the sidebar with RuneLite's panel hidden altogether
            int color = ZONE_COLORS[java.util.Arrays.asList(Zones.IDS).indexOf(id)];

            FrameLayout box = new FrameLayout(a);
            box.setTag("rd_zone_" + id);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor((color & 0x00FFFFFF) | 0x40000000);
            bg.setStroke(dp(2), color, dp(8), dp(5));
            box.setBackground(bg);

            TextView label = new TextView(a);
            // The sidebar follows RuneLite's panel by itself; too narrow for its name when closed.
            label.setText(auto ? (r.width() > dp(120) ? a.getString(R.string.rd_zone_sidebar_auto) : "") : zoneName(id));
            label.setGravity(Gravity.CENTER);
            OsrsStyle.text(label, 0xFFFFFFFF);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            box.addView(label, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView handle = new TextView(a);
            handle.setText("◢");
            handle.setGravity(Gravity.CENTER);
            handle.setTextColor(color);
            handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            if (!auto) box.addView(handle, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.END));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(r.width()), Math.round(r.height()));
            box.setLayoutParams(lp);
            box.setX(g[0] + r.left);
            box.setY(g[1] + r.top);
            root.addView(box);
            if (auto) return; // nothing to move or resize

            boolean full = Zones.fullHeight(id);
            int min = dp(48);
            final float[] start = new float[6];
            box.setOnTouchListener((v, e) -> { // drag to move
                int[] gr = gameRect();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        start[0] = v.getX() - e.getRawX();
                        start[1] = v.getY() - e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        v.setX(clamp(e.getRawX() + start[0], gr[0], gr[0] + gr[2] - v.getWidth()));
                        if (!full) v.setY(clamp(e.getRawY() + start[1], gr[1], gr[1] + gr[3] - v.getHeight()));
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveZoneBox(id, v);
                        return true;
                }
                return true;
            });
            handle.setOnTouchListener((v, e) -> { // drag ◢ to resize
                int[] gr = gameRect();
                FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) box.getLayoutParams();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        start[2] = e.getRawX();
                        start[3] = e.getRawY();
                        start[4] = box.getWidth();
                        start[5] = box.getHeight();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        blp.width = Math.round(clamp(start[4] + e.getRawX() - start[2], min, gr[0] + gr[2] - box.getX()));
                        if (!full) blp.height = Math.round(clamp(start[5] + e.getRawY() - start[3], min, gr[1] + gr[3] - box.getY()));
                        box.setLayoutParams(blp);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        box.post(() -> saveZoneBox(id, box));
                        return true;
                }
                return true;
            });
        }

        void saveZoneBox(String id, View box) {
            int[] g = gameRect();
            if (g[2] <= 0 || g[3] <= 0) return;
            float left = box.getX() - g[0], top = box.getY() - g[1];
            String layout = zoneLayout();
            if (layout == null) return;
            new Zones(p).save(layout, id,
                    new android.graphics.RectF(left, top, left + box.getWidth(), top + box.getHeight()),
                    zoneSpace(Float.NaN, Float.NaN, g[2], g[3]));
        }

        /** Portrait and landscape each keep their own button layout: "port" or "land". */
        /**
         * The screen layout zones are saved for: the game's screen size in pixels (different for
         * each orientation, split-screen size, render resolution and keyboard that changes it) and
         * one or two clients. Null until the screen size is known.
         */
        String zoneLayout() {
            return Zones.layout(XTiler.screenW, XTiler.screenH, XTiler.split);
        }

        String layoutName() {
            return root.getHeight() > root.getWidth() ? "port" : "land";
        }

        /** Each button's own size on top of the button size setting (pinch in move mode), 0.5–2.5×. */
        static final float MIN_SCALE = 0.5f, MAX_SCALE = 2.5f;

        float savedScale(View v) {
            String key = "rd_pos_" + layoutName() + "_" + v.getTag(R.id.rd_overlay_id);
            return clamp(p.getFloat(key + "_s", 1f), MIN_SCALE, MAX_SCALE);
        }

        void saveScale(View v) {
            String key = "rd_pos_" + layoutName() + "_" + v.getTag(R.id.rd_overlay_id);
            p.edit().putFloat(key + "_s", v.getScaleX()).apply();
        }

        /** Resizes a button around its middle, kept on screen. */
        void setButtonScale(View v, float scale) {
            scale = clamp(scale, MIN_SCALE, MAX_SCALE);
            float cx = v.getX() + visualW(v) / 2f, cy = v.getY() + visualH(v) / 2f;
            v.setPivotX(0);
            v.setPivotY(0);
            v.setScaleX(scale);
            v.setScaleY(scale);
            v.setX(clamp(cx - visualW(v) / 2f, 0, Math.max(0, root.getWidth() - visualW(v))));
            v.setY(clamp(cy - visualH(v) / 2f, 0, Math.max(0, root.getHeight() - visualH(v))));
        }

        /** Size on screen (scaled from the top-left corner). */
        float visualW(View v) { return widthOf(v) * v.getScaleX(); }
        float visualH(View v) { return heightOf(v) * v.getScaleY(); }

        /** (x, y) within m of the button as drawn. */
        boolean inside(View v, float x, float y, float m) {
            return x >= v.getX() - m && x < v.getX() + visualW(v) + m && y >= v.getY() - m && y < v.getY() + visualH(v) + m;
        }

        static float spread(MotionEvent e) {
            float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
            return (float) Math.sqrt(dx * dx + dy * dy);
        }

        void savePosition(View v) {
            String id = (String) v.getTag(R.id.rd_overlay_id);
            float w = visualW(v), h = visualH(v);
            float fx = root.getWidth() > w ? v.getX() / (root.getWidth() - w) : 0;
            float fy = root.getHeight() > h ? v.getY() / (root.getHeight() - h) : 0;
            String key = "rd_pos_" + layoutName() + "_" + id;
            p.edit().putFloat(key + "_x", fx).putFloat(key + "_y", fy).apply();
        }

        View builtinKeyboardView() {
            return root.findViewWithTag("rd_builtin_kb");
        }

        /** Everything goes where you put it. With the built-in keyboard open, anything it would
         *  cover is lifted just above it (same left/right spot), and drops back when it closes. */
        void placeAll() {
            View kb = builtinKeyboardView();
            int dock = GameKeyboard.dockHeight(kb); // the floating keyboard doesn't push anything
            int kbTop = dock > 0 ? root.getHeight() - dock : Integer.MAX_VALUE;
            int m = dp(6);
            java.util.List<View> fine = new java.util.ArrayList<>(), covered = new java.util.ArrayList<>();
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getTag(R.id.rd_overlay_id) == null) continue;
                placeSaved(v);
                (v.getY() + visualH(v) > kbTop - m ? covered : fine).add(v);
            }
            // Lowest first, each one goes right above the keyboard, or above whatever it would land on.
            covered.sort((v1, v2) -> Float.compare(v2.getY(), v1.getY()));
            for (View v : covered) {
                float y = kbTop - visualH(v) - m;
                boolean moved = true;
                while (moved && y > 0) {
                    moved = false;
                    for (View o : fine)
                        if (v.getX() < o.getX() + visualW(o) && o.getX() < v.getX() + visualW(v)
                                && y < o.getY() + visualH(o) && o.getY() < y + visualH(v)) {
                            y = o.getY() - visualH(v) - m;
                            moved = true;
                        }
                }
                v.setY(Math.max(0, y));
                fine.add(v);
            }
        }

        int widthOf(View v) { return v.getWidth() > 0 ? v.getWidth() : v.getLayoutParams().width; }
        int heightOf(View v) { return v.getHeight() > 0 ? v.getHeight() : v.getLayoutParams().height; }

        View childWithId(String id) {
            for (int i = 0; i < root.getChildCount(); i++)
                if (id.equals(root.getChildAt(i).getTag(R.id.rd_overlay_id))) return root.getChildAt(i);
            return null;
        }

        void placeSaved(View v) {
            {
                Object id = v.getTag(R.id.rd_overlay_id);
                float[] def = (float[]) v.getTag(R.id.rd_overlay_default);
                // Positions saved before portrait and landscape had separate layouts count for both.
                String key = "rd_pos_" + layoutName() + "_" + id;
                float fx = p.getFloat(key + "_x", p.getFloat("rd_pos_" + id + "_x", def[0]));
                float fy = p.getFloat(key + "_y", p.getFloat("rd_pos_" + id + "_y", def[1]));
                float sc = savedScale(v);
                v.setPivotX(0);
                v.setPivotY(0);
                v.setScaleX(sc);
                v.setScaleY(sc);
                float w = visualW(v), h = visualH(v);
                v.setX(clamp(fx * (root.getWidth() - w), 0, Math.max(0, root.getWidth() - w)));
                v.setY(clamp(fy * (root.getHeight() - h), 0, Math.max(0, root.getHeight() - h)));
            }
        }

        static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

        int dp(float v) { return Math.round(v * density); }
    }

    /** Move mode: the line a dragged button just lined up with (vertical, horizontal or both). */
    static final class Guides extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float gx = Float.NaN, gy = Float.NaN;

        Guides(android.content.Context c, float width) {
            super(c);
            paint.setColor(0xCCFFFF00);
            paint.setStrokeWidth(width);
            paint.setPathEffect(new android.graphics.DashPathEffect(new float[]{width * 6, width * 4}, 0));
            setWillNotDraw(false);
        }

        void show(float x, float y) {
            if (Float.compare(x, gx) == 0 && Float.compare(y, gy) == 0) return;
            gx = x;
            gy = y;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            // The screen's own edges need no line.
            if (!Float.isNaN(gx) && gx > 1 && gx < getWidth() - 1) c.drawLine(gx, 0, gx, getHeight(), paint);
            if (!Float.isNaN(gy) && gy > 1 && gy < getHeight() - 1) c.drawLine(0, gy, getWidth(), gy, paint);
        }
    }

    /** Two clients frame: alpha while resting, and right after switching. */
    static final int FRAME_REST = 0x48, FRAME_FLASH = 0xC0;

    /** Called from settings: forget saved button positions. */
    public static void resetPositions(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_pos_")) e.remove(k);
        e.apply();
    }

    /** Game window back on screen: RuneLite gets its focus back (if the battery saver took it). */
    @Override
    public void onActivityStarted(Activity a) {
        if (a instanceof MainActivity) {
            XTiler.gameVisible = true;
            XFocus.restore(xSocket(a));
        }
    }

    /**
     * Game window fully off screen (home, another app, screen off; not picture-in-picture or split
     * screen): RuneLite is told it's in the background, so FPS Control's unfocused limit kicks in.
     */
    @Override
    public void onActivityStopped(Activity a) {
        if (a instanceof MainActivity) XTiler.gameVisible = false;
        if (a instanceof MainActivity && GameService.running && new Settings(a).batterySaver())
            XFocus.blur(xSocket(a));
    }

    private static java.io.File xSocket(Activity a) {
        return new java.io.File(new Paths(a).tmp, ".X11-unix/X0");
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}
}
