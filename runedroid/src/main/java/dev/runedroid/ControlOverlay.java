package dev.runedroid;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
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
 *   🖱/👆  control mode   tap = switch cursor / tap-to-click, long-press = menu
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
 *   ◀▲▼▶  arrow keys      hold = arrow key (camera rotation in OSRS), toggle from the menu
 *
 * "Move buttons" in the menu lets you drag them anywhere; positions are saved as screen fractions.
 */
public class ControlOverlay implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "runedroid_overlay";

    /** Modifier keys currently latched down by the ⇧ button or the key bar. */
    static final Set<Integer> latched = new HashSet<>();
    /** Built-in keyboard currently open (survives the overlay being rebuilt). */
    static boolean builtinKeyboardShown;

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
            Overlay o = new Overlay((MainActivity) activity);
            current = o;
            watchDevices(activity);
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
            gameVisible = false;
            for (int code : latched)
                ((MainActivity) activity).getLorieView().sendKeyEvent(0, code, false);
            latched.clear();
        }
    }

    /** The overlay on screen now (for the plugged-in mouse/keyboard watcher). */
    private static Overlay current;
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

    /** A real (not on-screen) mouse or alphabetic keyboard is connected. */
    static boolean peripheralConnected() {
        for (int id : android.view.InputDevice.getDeviceIds()) {
            android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            if (android.os.Build.VERSION.SDK_INT >= 29 && !d.isExternal()) continue;
            boolean mouse = (d.getSources() & android.view.InputDevice.SOURCE_MOUSE) == android.view.InputDevice.SOURCE_MOUSE;
            boolean keyboard = d.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC;
            if (mouse || keyboard) return true;
        }
        return false;
    }

    private static final class Overlay {
        final MainActivity a;
        final Settings s;
        final SharedPreferences p;
        final float density;
        FrameLayout root;
        TextView modeBtn, kbdBtn, camBtn, rightBtn, shiftBtn, scrollBtn;
        LinearLayout keybar;
        FrameLayout dpad;
        TextView doneChip, zonesChip;
        LinearLayout editBar;
        boolean editing;
        boolean cameraHeld, scrollHeld;
        boolean builtinWasActive;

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

            // A plain FrameLayout isn't clickable, so touches that miss our buttons fall through to the game.
            root = new Root();
            root.setTag(TAG);
            a.addContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Right-click behaviour lives in Termux:X11's touch handler; hand it our settings.
            TouchInputHandler.rdLongPressRightMode = s.longPressRightMode();
            TapGestureDetector.longPressTimeoutOverride = s.longPressMs();
            TouchInputHandler.rdNextTapRight = false;
            TouchInputHandler.rdOnNextTapRightUsed = null;
            TouchInputHandler.rdPinchToWheel = s.pinchZoom();
            TouchInputHandler.rdPinchInvert = s.pinchInvert();
            TouchInputHandler.rdTwoFingerRotate = s.twoFingerRotate();
            TouchInputHandler.rdCameraFactor = cameraFactor();
            TouchInputHandler.rdPinchSpeed = s.pinchSpeed() / 100f;
            applyControlHooks();

            int size = dp(s.buttonSize());

            modeBtn = button(modeLabel(), size);
            modeBtn.setOnClickListener(v -> toggleMode());
            modeBtn.setOnLongClickListener(v -> { showMenu(); return true; });
            add(modeBtn, "mode", 0.03f, 0.38f);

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

            if (s.showArrows()) {
                dpad = buildDpad(size);
                add(dpad, "dpad", 0.14f, 0.92f);
            }

            if (s.showScrollButton()) {
                scrollBtn = button("↕", size); // ↕
                setupScroll(scrollBtn);
                add(scrollBtn, "scroll", 0.03f, 0.26f);
            }

            // Volume keys always set the game's volume, even in a quiet moment.
            a.setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);

            refreshLatchedViews();

            // Keyboards. Termux:X11's own "Reseed" overestimates the keyboard height, so we reserve
            // the space ourselves using Android's exact keyboard inset.
            builtinWasActive = builtinActive();
            if (builtinWasActive) {
                MainActivity.rdKeyboardToggleOverride = this::toggleKeyboard; // Back toggles ours
                MainActivity.rdOnImeChanged = null;
                if (builtinKeyboardShown || s.keyboardLocked()) showBuiltinKeyboard();
                else setBottomInset(0);
            } else {
                MainActivity.rdKeyboardToggleOverride = null;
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
                    if (!pip) s.applyRenderScaleFor(r - l, b - t);
                    // Went into / out of split screen or a floating window: switch keyboards.
                    if (!pip && builtinActive() != builtinWasActive) {
                        root.post(this::attach);
                        return;
                    }
                    applyVisibility();
                    TouchInputHandler.rdCameraFactor = cameraFactor();
                }
            });
            root.post(() -> {
                applyVisibility();
                placeAll();
                if (s.mobileStyle() && !editing) maybeShowMobileTip(); // picked in Settings
                // Settings or the running UI scale may have changed while we were away.
                if (!a.isInPictureInPictureMode()) s.applyRenderScaleFor(root.getWidth(), root.getHeight());
                TouchInputHandler.rdCameraFactor = cameraFactor();
            });
        }

        /**
         * Picture-in-picture is view-only: everything hidden. With a real mouse or keyboard
         * plugged in (and the setting on), the on-screen buttons step aside; 🖱 stays for its menu.
         */
        void applyVisibility() {
            if (root == null) return;
            boolean pip = a.isInPictureInPictureMode();
            boolean peripheral = peripheralConnected();
            // Mobile style draws no cursor, like the mobile app; a real mouse brings it back.
            a.getLorieView().rdSetCursorHidden(s.mobileStyle() && !peripheral);
            boolean hide = !editing && s.hideWithPeripherals() && peripheral;
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                Object id = v.getTag(R.id.rd_overlay_id);
                boolean gone = pip || (hide && id != null && !"mode".equals(id));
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

            Root() { super(a); }

            @Override
            public boolean dispatchTouchEvent(MotionEvent e) {
                int act = e.getActionMasked();
                if (s.haptics() && (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN)) {
                    int i = e.getActionIndex();
                    if (hitsControl(e.getX(i), e.getY(i)))
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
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
                                    a.getLorieView().sendMouseEvent(dx * k, dy * k, InputStub.BUTTON_UNDEFINED, false, true);
                                    if (TouchInputHandler.rdMain != null) TouchInputHandler.rdMain.rdInvalidateCursor();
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
                if (x >= v.getX() && x < v.getX() + v.getWidth() && y >= v.getY() && y < v.getY() + v.getHeight())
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
                        lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, true, true);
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
                        if (dx != 0 || dy != 0)
                            lv.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        cameraHeld = false;
                        lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, false, true);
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

        FrameLayout buildDpad(int size) {
            int key = Math.round(size * 0.85f);
            FrameLayout pad = new FrameLayout(a);
            pad.setLayoutParams(new FrameLayout.LayoutParams(key * 3, key * 3));
            arrow(pad, "▲", KeyEvent.KEYCODE_DPAD_UP, key, 1, 0);    // ▲
            arrow(pad, "◀", KeyEvent.KEYCODE_DPAD_LEFT, key, 0, 1);  // ◀
            arrow(pad, "▶", KeyEvent.KEYCODE_DPAD_RIGHT, key, 2, 1); // ▶
            arrow(pad, "▼", KeyEvent.KEYCODE_DPAD_DOWN, key, 1, 2);  // ▼
            return pad;
        }

        @SuppressLint("ClickableViewAccessibility")
        void arrow(FrameLayout pad, String label, int keyCode, int key, int col, int row) {
            TextView b = button(label, key);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(key, key);
            lp.leftMargin = col * key;
            lp.topMargin = row * key;
            b.setLayoutParams(lp);
            b.setOnTouchListener((v, e) -> {
                if (editing) return false; // let the drag reach the pad
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        a.getLorieView().sendKeyEvent(0, keyCode, true);
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, keyCode, false);
                        v.setAlpha(s.buttonOpacity() / 100f);
                        return true;
                }
                return true;
            });
            pad.addView(b);
        }

        /** True if (x, y) in overlay coordinates is on one of our buttons/bars/keyboard. */
        boolean hitsControl(float x, float y) {
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getVisibility() != View.VISIBLE) continue;
                if (x >= v.getX() && x < v.getX() + v.getWidth() && y >= v.getY() && y < v.getY() + v.getHeight())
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

        void hideBuiltinKeyboard() {
            View kb = root.findViewWithTag("rd_builtin_kb");
            if (kb != null) root.removeView(kb);
            builtinKeyboardShown = false;
            setBottomInset(0);
            root.post(this::placeAll);
        }

        /** Android keyboard: shrink the game to end exactly where the keyboard starts. */
        void fitAboveSystemKeyboard() {
            int ime = 0;
            if (s.shrinkForKeyboard()) {
                View decor = a.getWindow().getDecorView();
                android.view.WindowInsets wi = decor.getRootWindowInsets();
                if (wi != null && android.os.Build.VERSION.SDK_INT >= 30)
                    ime = wi.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            }
            setBottomInset(ime);
        }

        void setBottomInset(int px) {
            // Never leave the game less than ~160dp tall (small split-screen / floating windows).
            if (root.getHeight() > 0)
                px = Math.max(0, Math.min(px, root.getHeight() - dp(160)));
            if (MainActivity.rdExtraBottomInset != px) {
                MainActivity.rdExtraBottomInset = px;
                a.rdRefreshInsets();
            }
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
                int code = Keys.code(name);
                if (code < 0) continue; // unknown names are skipped (settings explains the format)
                TextView k = keyView(Keys.label(name), h);
                k.setTag(R.id.rd_key_code, code);
                if (Keys.isSticky(code)) {
                    k.setOnClickListener(v -> { if (!editing) toggleLatch(code); });
                } else {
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
                bar.addView(k);
            }
            return bar;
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
            switch (s.controlMode()) {
                case "mobile": return "📱";
                case "tap": return "👆";
                default: return "🖱";
            }
        }

        /** Tap the mode button: mouse cursor → tap to click → mobile style → mouse cursor. */
        void toggleMode() {
            if (editing) return;
            String cur = s.controlMode();
            String next = "cursor".equals(cur) ? "tap" : "tap".equals(cur) ? "mobile" : "cursor";
            s.setControlMode(next); // Termux:X11 reloads its input mode when touchMode changes
            applyControlHooks();
            applyVisibility(); // cursor shown / hidden
            modeBtn.setText(modeLabel());
            Toast.makeText(a, "mobile".equals(next) ? R.string.rd_mode_mobile
                    : "tap".equals(next) ? R.string.rd_mode_tap : R.string.rd_mode_cursor, Toast.LENGTH_SHORT).show();
            if ("mobile".equals(next)) maybeShowMobileTip();
        }

        /** Hands the control settings to Termux:X11's touch handler (mobile style is ours). */
        void applyControlHooks() {
            boolean mobile = s.mobileStyle();
            TouchInputHandler.rdLongPressRightMode = mobile ? Math.max(1, s.longPressRightMode()) : s.longPressRightMode();
            // A press that lands at once would turn every swipe into a drag: off in mobile style.
            TouchInputHandler.rdInstantTap = s.instantTap() && !mobile;
            TouchInputHandler.rdMobileStyle = mobile;
            // "Hold, then drag" has to start before the long-press menu would open.
            TouchInputHandler.rdHoldDragMs = Math.max(120, Math.min(250, s.longPressMs() - 150));
            TouchInputHandler.rdCameraSpeed = s.cameraSpeed() / 100f;
            TouchInputHandler.rdScrollPxPerNotch = dp(36);
            final Zones zones = new Zones(p);
            TouchInputHandler.rdZones = (x, y) -> {
                View lv = a.getLorieView();
                return zones.at(layoutName(), x, y, lv.getWidth(), lv.getHeight());
            };
        }

        /** Once: what mobile style does, and that marking the panels makes it better. */
        void maybeShowMobileTip() {
            if (p.getBoolean("rd_mobile_tip_shown", false)) return;
            p.edit().putBoolean("rd_mobile_tip_shown", true).apply();
            new android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage(R.string.rd_mobile_tip)
                    .setPositiveButton(R.string.rd_zones_mark_now, (d, w) -> {
                        startEditing();
                        root.post(this::showZonesMenu);
                    })
                    .setNegativeButton(R.string.rd_later, null)
                    .show();
        }

        void showMenu() {
            if (editing) return;
            PopupMenu m = new PopupMenu(new android.view.ContextThemeWrapper(a, R.style.RD_GameMenu), modeBtn);
            m.getMenu().add(0, 1, 0, R.string.rd_menu_launcher);
            m.getMenu().add(0, 2, 1, R.string.rd_menu_keyboard);
            m.getMenu().add(0, 3, 2, s.showArrows() ? R.string.rd_menu_hide_arrows : R.string.rd_menu_show_arrows);
            m.getMenu().add(0, 4, 3, R.string.rd_menu_move);
            m.getMenu().add(0, 5, 4, R.string.rd_settings);
            m.getMenu().add(0, 6, 5, R.string.rd_menu_stop);
            m.setOnMenuItemClickListener(item -> {
                switch (item.getItemId()) {
                    case 1:
                        a.startActivity(new Intent(a, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        break;
                    case 2:
                        toggleKeyboard();
                        break;
                    case 3:
                        p.edit().putBoolean(Settings.SHOW_ARROWS, !s.showArrows()).apply();
                        attach();
                        break;
                    case 4:
                        startEditing();
                        break;
                    case 5:
                        a.startActivity(new Intent(a, SettingsActivity.class));
                        break;
                    case 6:
                        a.startService(new Intent(a, GameService.class).setAction(GameService.ACTION_STOP));
                        break;
                }
                return true;
            });
            m.show();
        }

        // ------------------------------------------------------------------ moving buttons

        @SuppressLint("ClickableViewAccessibility")
        void startEditing() {
            editing = true; // the built-in keyboard stays open: buttons are placed above it
            applyVisibility(); // hidden buttons (mouse plugged in) come back while moving
            // Top of the screen: "Zones" (mark the inventory / minimap / chat / sidebar) and "Done".
            editBar = new LinearLayout(a);
            editBar.setOrientation(LinearLayout.HORIZONTAL);
            zonesChip = editChip(a.getString(R.string.rd_zones_title));
            zonesChip.setOnClickListener(v -> showZonesMenu());
            doneChip = editChip(a.getString(R.string.rd_move_done));
            doneChip.setOnClickListener(v -> stopEditing());
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gap.setMarginEnd(dp(12));
            editBar.addView(zonesChip, gap);
            editBar.addView(doneChip);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(16);
            root.addView(editBar, lp);
            Toast.makeText(a, a.getString(R.string.rd_move_hint,
                    a.getString("port".equals(layoutName()) ? R.string.rd_portrait : R.string.rd_landscape)), Toast.LENGTH_LONG).show();

            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getTag(R.id.rd_overlay_id) == null) continue;
                v.setAlpha(1f);
                if (v instanceof ViewGroup) disarmChildren((ViewGroup) v); // let drags reach the group
                final float[] off = new float[2];
                v.setOnTouchListener((view, e) -> {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            off[0] = view.getX() - e.getRawX();
                            off[1] = view.getY() - e.getRawY();
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            // With the built-in keyboard open, buttons can't go under it.
                            int bottom = root.getHeight() - GameKeyboard.dockHeight(builtinKeyboardView());
                            view.setX(clamp(e.getRawX() + off[0], 0, root.getWidth() - view.getWidth()));
                            view.setY(clamp(e.getRawY() + off[1], 0, Math.max(0, bottom - view.getHeight())));
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                            savePosition(view);
                            return true;
                    }
                    return true;
                });
            }
            showZoneBoxes(); // marked panels, to adjust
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
            editing = false;
            root.removeView(editBar);
            attach(); // rebuild with normal touch handling (zone boxes go with the old layout)
        }

        TextView editChip(String text) {
            TextView t = new TextView(a);
            t.setText(text);
            OsrsStyle.text(t, OsrsStyle.YELLOW);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            t.setPadding(dp(22), dp(10), dp(22), dp(10));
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
            View lv = a.getLorieView();
            int[] l = new int[2], r = new int[2];
            lv.getLocationInWindow(l);
            root.getLocationInWindow(r);
            return new int[]{l[0] - r[0], l[1] - r[1], lv.getWidth(), lv.getHeight()};
        }

        /** "Zones" in move mode: tick the panels to mark; each shows a box to drag and resize. */
        void showZonesMenu() {
            if (!editing || zonesChip == null) return;
            Zones zones = new Zones(p);
            String orient = layoutName();
            PopupMenu m = new PopupMenu(new android.view.ContextThemeWrapper(a, R.style.RD_GameMenu), zonesChip);
            for (int i = 0; i < Zones.IDS.length; i++)
                m.getMenu().add(1, i, i, zoneName(Zones.IDS[i])).setCheckable(true).setChecked(zones.enabled(orient, Zones.IDS[i]));
            m.setOnMenuItemClickListener(item -> {
                String id = Zones.IDS[item.getItemId()];
                boolean on = !zones.enabled(orient, id);
                zones.setEnabled(orient, id, on);
                View old = root.findViewWithTag("rd_zone_" + id);
                if (old != null) root.removeView(old);
                if (on) addZoneBox(id);
                return true;
            });
            m.show();
        }

        void showZoneBoxes() {
            Zones zones = new Zones(p);
            for (String id : Zones.IDS)
                if (zones.enabled(layoutName(), id)) addZoneBox(id);
        }

        /**
         * A see-through box over one panel: drag it to move, drag ◢ to resize. The sidebar box
         * always runs the full height. Saved when you let go.
         */
        @SuppressLint("ClickableViewAccessibility")
        void addZoneBox(String id) {
            Zones zones = new Zones(p);
            String orient = layoutName();
            int[] g = gameRect();
            if (g[2] <= 0 || g[3] <= 0) return;
            android.graphics.RectF r = zones.rect(orient, id, g[2], g[3]);
            int color = ZONE_COLORS[java.util.Arrays.asList(Zones.IDS).indexOf(id)];

            FrameLayout box = new FrameLayout(a);
            box.setTag("rd_zone_" + id);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor((color & 0x00FFFFFF) | 0x40000000);
            bg.setStroke(dp(2), color, dp(8), dp(5));
            box.setBackground(bg);

            TextView label = new TextView(a);
            label.setText(zoneName(id));
            label.setGravity(Gravity.CENTER);
            OsrsStyle.text(label, 0xFFFFFFFF);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            box.addView(label, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView handle = new TextView(a);
            handle.setText("◢");
            handle.setGravity(Gravity.CENTER);
            handle.setTextColor(color);
            handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            box.addView(handle, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.END));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(r.width()), Math.round(r.height()));
            box.setLayoutParams(lp);
            box.setX(g[0] + r.left);
            box.setY(g[1] + r.top);
            root.addView(box);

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
            new Zones(p).save(layoutName(), id,
                    new android.graphics.RectF(left, top, left + box.getWidth(), top + box.getHeight()), g[2], g[3]);
        }

        /** Portrait and landscape each keep their own button layout: "port" or "land". */
        String layoutName() {
            return root.getHeight() > root.getWidth() ? "port" : "land";
        }

        void savePosition(View v) {
            String id = (String) v.getTag(R.id.rd_overlay_id);
            float fx = root.getWidth() > v.getWidth() ? v.getX() / (root.getWidth() - v.getWidth()) : 0;
            float fy = root.getHeight() > v.getHeight() ? v.getY() / (root.getHeight() - v.getHeight()) : 0;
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
                (v.getY() + heightOf(v) > kbTop - m ? covered : fine).add(v);
            }
            // Lowest first, each one goes right above the keyboard, or above whatever it would land on.
            covered.sort((v1, v2) -> Float.compare(v2.getY(), v1.getY()));
            for (View v : covered) {
                float y = kbTop - heightOf(v) - m;
                boolean moved = true;
                while (moved && y > 0) {
                    moved = false;
                    for (View o : fine)
                        if (v.getX() < o.getX() + widthOf(o) && o.getX() < v.getX() + widthOf(v)
                                && y < o.getY() + heightOf(o) && o.getY() < y + heightOf(v)) {
                            y = o.getY() - heightOf(v) - m;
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
                int w = v.getWidth() > 0 ? v.getWidth() : v.getLayoutParams().width;
                int h = v.getHeight() > 0 ? v.getHeight() : v.getLayoutParams().height;
                v.setX(clamp(fx * (root.getWidth() - w), 0, Math.max(0, root.getWidth() - w)));
                v.setY(clamp(fy * (root.getHeight() - h), 0, Math.max(0, root.getHeight() - h)));
            }
        }

        static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

        int dp(float v) { return Math.round(v * density); }
    }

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
        if (a instanceof MainActivity) XFocus.restore(xSocket(a));
    }

    /**
     * Game window fully off screen (home, another app, screen off; not picture-in-picture or split
     * screen): RuneLite is told it's in the background, so FPS Control's unfocused limit kicks in.
     */
    @Override
    public void onActivityStopped(Activity a) {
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
