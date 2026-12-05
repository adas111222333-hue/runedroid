package dev.runedroid;

import android.view.Choreographer;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import com.termux.x11.LorieView;
import com.termux.x11.MainActivity;
import com.termux.x11.input.InputStub;

/**
 * Game controllers (Bluetooth or built into a handheld). Every press is one input, held as long
 * as the button is held; nothing repeats or plays by itself.
 *
 *   left stick     moves the cursor (like dragging on the trackpad, faster the further you push)
 *   right stick    camera (holds the arrow keys)      D-pad  arrow keys too
 *   A              left click (hold to drag)          B      right click
 *   L1 / R1        zoom in / out (one notch per press)
 *   L3 (press the left stick)  middle mouse button: hold it and move the left stick to turn the camera
 *   Start          quick settings                     Select keyboard
 *   X, Y, L2, R2, R3           your choice in Settings (Space, Esc, Shift…)
 */
final class Gamepad implements MainActivity.RdInputHook {
    /** What the overlay does for Start / Select and the "keyboard" / "quick settings" choices. */
    interface Actions {
        void quickSettings();
        void keyboard();
    }

    private final MainActivity a;
    private final Settings s;
    private final Actions actions;

    private float lx, ly;           // left stick
    private float rx, ry;           // right stick
    private float hatX, hatY;       // D-pad reported as a hat
    private final boolean[] dpad = new boolean[4], stick = new boolean[4], hat = new boolean[4], sent = new boolean[4];
    private static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3;
    private static final int[] ARROW = {KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT};
    private boolean l2Axis, r2Axis;  // triggers reported as axes
    private float carryX, carryY;
    private long lastFrame;
    private boolean moving;

    private final GyroAim gyro;

    Gamepad(MainActivity a, Settings s, Actions actions) {
        this.a = a;
        this.s = s;
        this.actions = actions;
        this.gyro = new GyroAim(a, s);
    }

    /** Gyro aiming is set to "while holding" this button (it does only that then). */
    private boolean isGyroButton(String which) {
        return GyroAim.HOLD.equals(s.gyroMode()) && which.equals(s.gyroButton());
    }

    private static String buttonName(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_L1: return "l1";
            case KeyEvent.KEYCODE_BUTTON_R1: return "r1";
            case KeyEvent.KEYCODE_BUTTON_L2: return "l2";
            case KeyEvent.KEYCODE_BUTTON_R2: return "r2";
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return "l3";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return "r3";
            default: return "";
        }
    }

    static boolean fromPad(int source) {
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /** A controller is connected (for hiding the on-screen buttons). */
    static boolean connected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && fromPad(d.getSources())) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ buttons

    @Override
    public boolean onKey(KeyEvent e) {
        if (ControlOverlay.afk) {
            int c = e.getKeyCode();
            // Back shows the unlock button, volume stays volume. (A mouse's side button also
            // arrives as Back, but it's a game key now, so it wakes the screen like any key.)
            boolean mouseSide = e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                    || e.isFromSource(android.view.InputDevice.SOURCE_MOUSE_RELATIVE);
            if ((c == KeyEvent.KEYCODE_BACK && !mouseSide) || c == KeyEvent.KEYCODE_VOLUME_UP || c == KeyEvent.KEYCODE_VOLUME_DOWN
                    || c == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
            // A key or controller button press wakes the AFK screen; that press doesn't reach the game.
            if (e.getAction() == KeyEvent.ACTION_DOWN) ControlOverlay.wakeFromAfk(false);
            return true;
        }
        int code = e.getKeyCode();
        boolean padKey = KeyEvent.isGamepadButton(code) || (fromPad(e.getSource()) && isDpad(code));
        if (!padKey) return false;
        if (e.getAction() == KeyEvent.ACTION_MULTIPLE) return true;
        if (e.getRepeatCount() > 0) return true; // held: still one press
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        gyro.padActive(e.getDevice());
        if (isGyroButton(buttonName(code))) {
            gyro.hold(down, e.getDevice());
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: mouse(InputStub.BUTTON_LEFT, down); break;
            case KeyEvent.KEYCODE_BUTTON_B: mouse(InputStub.BUTTON_RIGHT, down); break;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: mouse(InputStub.BUTTON_MIDDLE, down); break;
            case KeyEvent.KEYCODE_BUTTON_L1: if (down) wheel(-120); break; // zoom in
            case KeyEvent.KEYCODE_BUTTON_R1: if (down) wheel(120); break;  // zoom out
            case KeyEvent.KEYCODE_BUTTON_START: if (down) actions.quickSettings(); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: if (down) actions.keyboard(); break;
            case KeyEvent.KEYCODE_BUTTON_X: mapped(s.padButton("x"), down); break;
            case KeyEvent.KEYCODE_BUTTON_Y: mapped(s.padButton("y"), down); break;
            case KeyEvent.KEYCODE_BUTTON_L2: if (!l2Axis) mapped(s.padButton("l2"), down); break;
            case KeyEvent.KEYCODE_BUTTON_R2: if (!r2Axis) mapped(s.padButton("r2"), down); break;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: mapped(s.padButton("r3"), down); break;
            case KeyEvent.KEYCODE_DPAD_UP: dpad[UP] = down; arrows(); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: dpad[DOWN] = down; arrows(); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: dpad[LEFT] = down; arrows(); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: dpad[RIGHT] = down; arrows(); break;
            default: break; // other controller buttons: nothing
        }
        return true;
    }

    private static boolean isDpad(int code) {
        return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_CENTER;
    }

    /** A button set in Settings: a key (held while the button is), a mouse button, or an action. */
    private void mapped(String what, boolean down) {
        if (what == null || what.isEmpty() || "none".equals(what)) return;
        switch (what) {
            case "middle": mouse(InputStub.BUTTON_MIDDLE, down); return;
            case "keyboard": if (down) actions.keyboard(); return;
            case "quick": if (down) actions.quickSettings(); return;
            default:
                int code = keyCode(what);
                if (code != 0) key(code, down);
        }
    }

    static int keyCode(String what) {
        switch (what) {
            case "space": return KeyEvent.KEYCODE_SPACE;
            case "esc": return KeyEvent.KEYCODE_ESCAPE;
            case "enter": return KeyEvent.KEYCODE_ENTER;
            case "tab": return KeyEvent.KEYCODE_TAB;
            case "shift": return KeyEvent.KEYCODE_SHIFT_LEFT;
            case "ctrl": return KeyEvent.KEYCODE_CTRL_LEFT;
            case "alt": return KeyEvent.KEYCODE_ALT_LEFT;
            case "backspace": return KeyEvent.KEYCODE_DEL;
            default:
                if (what.length() == 1 && what.charAt(0) >= '0' && what.charAt(0) <= '9')
                    return KeyEvent.KEYCODE_0 + (what.charAt(0) - '0');
                if (what.startsWith("f")) {
                    try {
                        int n = Integer.parseInt(what.substring(1));
                        if (n >= 1 && n <= 12) return KeyEvent.KEYCODE_F1 + n - 1;
                    } catch (NumberFormatException ignored) {}
                }
                return 0;
        }
    }

    // ------------------------------------------------------------------ sticks, D-pad hat, triggers

    @Override
    public boolean onMotion(MotionEvent e) {
        if (ControlOverlay.afk) return true; // sticks and mouse moves don't wake it (bumps, drift); nothing reaches the game
        if (!fromPad(e.getSource()) || e.getAction() != MotionEvent.ACTION_MOVE) return false;
        InputDevice d = e.getDevice();
        lx = axis(e, d, MotionEvent.AXIS_X);
        ly = axis(e, d, MotionEvent.AXIS_Y);
        rx = axis(e, d, MotionEvent.AXIS_Z);
        ry = axis(e, d, MotionEvent.AXIS_RZ);
        hatX = e.getAxisValue(MotionEvent.AXIS_HAT_X);
        hatY = e.getAxisValue(MotionEvent.AXIS_HAT_Y);

        // Right stick → arrow keys, with a gap between press and release so it doesn't flicker.
        stick[LEFT] = rx < (stick[LEFT] ? -0.35f : -0.5f);
        stick[RIGHT] = rx > (stick[RIGHT] ? 0.35f : 0.5f);
        stick[UP] = ry < (stick[UP] ? -0.35f : -0.5f);
        stick[DOWN] = ry > (stick[DOWN] ? 0.35f : 0.5f);
        hat[LEFT] = hatX < -0.5f;
        hat[RIGHT] = hatX > 0.5f;
        hat[UP] = hatY < -0.5f;
        hat[DOWN] = hatY > 0.5f;
        arrows();

        // Triggers on controllers that report them as axes.
        float lt = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
        float rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
        boolean l2 = lt > (l2Axis ? 0.3f : 0.5f), r2 = rt > (r2Axis ? 0.3f : 0.5f);
        gyro.padActive(d);
        if (l2 != l2Axis) {
            l2Axis = l2;
            if (isGyroButton("l2")) gyro.hold(l2, d); else mapped(s.padButton("l2"), l2);
        }
        if (r2 != r2Axis) {
            r2Axis = r2;
            if (isGyroButton("r2")) gyro.hold(r2, d); else mapped(s.padButton("r2"), r2);
        }

        if ((lx != 0 || ly != 0) && !moving) {
            moving = true;
            lastFrame = 0;
            Choreographer.getInstance().postFrameCallback(this::frame);
        }
        return true;
    }

    /** Stick position with its dead zone taken out (0 inside it, then smoothly up to ±1). */
    private static float axis(MotionEvent e, InputDevice d, int which) {
        float v = e.getAxisValue(which);
        float flat = 0.12f;
        if (d != null) {
            InputDevice.MotionRange r = d.getMotionRange(which, e.getSource());
            if (r != null) flat = Math.max(flat, r.getFlat());
        }
        if (Math.abs(v) <= flat) return 0;
        return Math.signum(v) * (Math.abs(v) - flat) / (1 - flat);
    }

    /** Moves the cursor once per screen frame while the left stick is pushed. */
    private void frame(long nanos) {
        if (lx == 0 && ly == 0) {
            moving = false;
            carryX = carryY = 0;
            return;
        }
        float dt = lastFrame == 0 ? 1 / 60f : Math.min(0.05f, (nanos - lastFrame) / 1e9f);
        lastFrame = nanos;
        // Full push crosses about the screen's width in a second at 100% speed; a gentle push is
        // much slower, for aiming at small things.
        float density = a.getResources().getDisplayMetrics().density;
        float speed = 900 * density * s.padSpeed() / 100f;
        float k = xPixelsPerScreenPixel();
        float dx = curve(lx) * speed * dt * k + carryX, dy = curve(ly) * speed * dt * k + carryY;
        int mx = (int) dx, my = (int) dy;
        carryX = dx - mx;
        carryY = dy - my;
        LorieView lv = a.getLorieView();
        if (lv != null && (mx != 0 || my != 0)) lv.sendMouseEvent(mx, my, InputStub.BUTTON_UNDEFINED, false, true);
        Choreographer.getInstance().postFrameCallback(this::frame);
    }

    private static float curve(float v) {
        return Math.signum(v) * (float) Math.pow(Math.abs(v), 1.7);
    }

    private float xPixelsPerScreenPixel() {
        return xPixelsPerScreenPixel(s);
    }

    /** X screen pixels per screen pixel (below 1 when the render resolution is lowered). */
    static float xPixelsPerScreenPixel(Settings s) {
        android.content.SharedPreferences p = s.raw();
        boolean scaled = "scaled".equals(p.getString("displayResolutionMode", "native"));
        return scaled ? 100f / Math.max(100, p.getInt("displayScale", 100)) : 1f;
    }

    /** The arrow keys are held while the D-pad, its hat or the right stick points that way. */
    private void arrows() {
        for (int i = 0; i < 4; i++) {
            boolean want = dpad[i] || stick[i] || hat[i];
            if (want != sent[i]) {
                sent[i] = want;
                key(ARROW[i], want);
            }
        }
    }

    // ------------------------------------------------------------------ sending

    /** Keys and mouse buttons held down right now, so release() can let go of them all. */
    private final java.util.Set<Integer> heldKeys = new java.util.HashSet<>(), heldButtons = new java.util.HashSet<>();

    private void key(int code, boolean down) {
        if (down) heldKeys.add(code); else heldKeys.remove(code);
        LorieView lv = a.getLorieView();
        if (lv != null) lv.sendKeyEvent(0, code, down);
    }

    private void mouse(int button, boolean down) {
        if (down) heldButtons.add(button); else heldButtons.remove(button);
        LorieView lv = a.getLorieView();
        if (lv != null) lv.sendMouseEvent(0, 0, button, down, true);
    }

    private void wheel(float units) {
        LorieView lv = a.getLorieView();
        if (lv != null) lv.sendMouseWheelEvent(0, units);
    }

    /** Lets go of everything (the game went to the background). */
    void release() {
        gyro.stop();
        lx = ly = rx = ry = hatX = hatY = 0;
        for (int i = 0; i < 4; i++) dpad[i] = stick[i] = hat[i] = false;
        arrows();
        if (l2Axis) { l2Axis = false; mapped(s.padButton("l2"), false); }
        if (r2Axis) { r2Axis = false; mapped(s.padButton("r2"), false); }
        for (Integer k : new java.util.ArrayList<>(heldKeys)) key(k, false);
        for (Integer b : new java.util.ArrayList<>(heldButtons)) mouse(b, false);
    }
}
