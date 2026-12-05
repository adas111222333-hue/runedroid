// Copyright 2013 The Chromium Authors
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.

package com.termux.x11.input;

import static android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC;
import static android.view.KeyEvent.KEYCODE_BACK;
import static android.view.KeyEvent.KEYCODE_VOLUME_DOWN;
import static android.view.KeyEvent.KEYCODE_VOLUME_UP;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.GestureDetector;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.IntDef;
import androidx.core.app.NotificationCompat;
import androidx.core.math.MathUtils;

import com.termux.x11.CmdEntryPoint;
import com.termux.x11.LoriePreferences;
import com.termux.x11.LorieView;
import com.termux.x11.MainActivity;
import com.termux.x11.Prefs;
import com.termux.x11.utils.SamsungDexUtils;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * This class is responsible for handling Touch input from the user.  Touch events which manipulate
 * the local canvas are handled in this class and any input which should be sent to the remote host
 * are passed to the InputStrategyInterface implementation set by the DesktopView.
 */
public class TouchInputHandler {
    // ---- RuneDroid hooks (set by the host app) ----
    /** Long-press = right click: 0 off, 1 only in touchscreen (tap) mode, 2 in every mode. */
    public static volatile int rdLongPressRightMode = 0;
    /** One-shot: the next one-finger tap is sent as a right click. */
    public static volatile boolean rdNextTapRight = false;
    /** Called (on the UI thread) after rdNextTapRight was used up, so the host can update its button. */
    public static volatile Runnable rdOnNextTapRightUsed = null;
    /** Set after a long-press right click until the finger lifts, so the rest of that touch does nothing. */
    private boolean mRdSwallowUntilUp;
    /** Pinch = mouse wheel (game zoom) instead of zooming the Android view. */
    public static volatile boolean rdPinchToWheel = false;
    public static volatile boolean rdPinchInvert = false;
    /** Pinch zoom speed multiplier (1 = default). */
    public static volatile float rdPinchSpeed = 1f;
    private float mRdPinchVel;
    /** Touchscreen mode: press the left button the moment a finger lands (no wait for lift). */
    public static volatile boolean rdInstantTap = false;
    /**
     * RuneDroid: how far (px) a finger may move during a tap or long-press and still count as one
     * (0 = Android's touch slop). Past it, a touch becomes a drag.
     */
    public static volatile float rdTapSlopPx = 0;

    /** The tap wiggle room in px, or fallback (Android's touch slop) if it isn't set. */
    static float rdTapSlop(float fallback) {
        float s = rdTapSlopPx;
        return s > 0 ? s : fallback;
    }

    /**
     * RuneDroid, touch-to-click mode: after a long-press opens the right-click menu, keep the
     * finger down, slide to an option and lift to pick it (one left click where it lifts).
     * Lifting where it started picks nothing and leaves the menu open.
     */
    public static volatile boolean rdMenuSlide = false;
    /** A long-press menu is open and this touch can slide to pick from it. */
    private boolean mRdMenuSlide;
    /** ...and the finger has moved beyond the tap wiggle room since. */
    private boolean mRdMenuMoved;
    private float mRdMenuX, mRdMenuY;
    private boolean mRdInstantPressed;
    /** Interface zones the player marked: where a touch lands, in game-view coordinates. */
    public interface RdZones { int at(float x, float y); }
    /** WORLD: the game world (in the game area, in no zone). */
    public static final int RD_ZONE_NONE = 0, RD_ZONE_PANEL = 1, RD_ZONE_SCROLL = 2, RD_ZONE_WORLD = 3;
    /**
     * RuneDroid, touch-to-click mode: a one-finger drag that starts on the game world turns the
     * camera (like the two-finger drag, mouse or arrow keys); drags that start in a zone work as
     * before. Holding still for RD_HOLD_TO_DRAG_MS first drags as before (bank items, world map).
     */
    public static volatile boolean rdWorldDragCamera = false;
    public static final long RD_HOLD_TO_DRAG_MS = 200;
    /** RuneDroid: vibration for touch feedback is on (Settings → haptics). */
    public static volatile boolean rdHaptics = true;
    /** A tick once a finger held still on the world long enough to drag (not turn the camera);
     *  made on first use (mActivity is only set in the constructor). */
    private Runnable mRdHoldTick;

    /** RuneDroid: a touch on the game world with one-finger camera on: tick when it can drag. */
    public void rdArmHoldTick() {
        View v = mActivity.getLorieView();
        if (mRdHoldTick == null)
            mRdHoldTick = () -> {
                if (rdHaptics) mActivity.getLorieView().performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            };
        v.removeCallbacks(mRdHoldTick);
        v.postDelayed(mRdHoldTick, RD_HOLD_TO_DRAG_MS);
    }

    /** RuneDroid: the touch moved, lifted or became something else before the tick. */
    public void rdDisarmHoldTick() {
        if (mRdHoldTick != null) mActivity.getLorieView().removeCallbacks(mRdHoldTick);
    }
    public static volatile RdZones rdZones = null;
    /** Finger pixels per mouse-wheel notch when a one-finger drag scrolls (set from the density). */
    public static volatile float rdScrollPxPerNotch = 96f;

    /** RuneDroid: a stylus works as a mouse (hover moves the cursor, touch clicks, pen button right-clicks). */
    public static volatile boolean rdStylusMouse = false;

    /**
     * RuneDroid: what a real mouse's side buttons do (Back = button 4, Forward = button 5). An
     * Android key code (held while the button is held, like a key), or one of these.
     */
    public static final int RD_MB_OFF = -1, RD_MB_RIGHT = -2, RD_MB_MIDDLE = -3;
    public static volatile int rdMouseBack = KeyEvent.KEYCODE_SPACE, rdMouseForward = KeyEvent.KEYCODE_SHIFT_LEFT;

    /** One side-button press or release = that key or button going down or up, nothing more. */
    private void rdMouseSideButton(int action, boolean down) {
        LorieView lv = mActivity.getLorieView();
        if (lv == null || action == RD_MB_OFF) return;
        if (action == RD_MB_RIGHT) lv.sendMouseEvent(-1, -1, InputStub.BUTTON_RIGHT, down, true);
        else if (action == RD_MB_MIDDLE) lv.sendMouseEvent(-1, -1, InputStub.BUTTON_MIDDLE, down, true);
        else if (action > 0) lv.sendKeyEvent(0, action, down);
    }

    /** RuneDroid, two clients side by side: true if a touch here (fractions of the X screen)
     *  should only pick that client. */
    public interface RdTapGate { boolean pickOnly(float x, float y); }
    public static volatile RdTapGate rdTapGate = null;

    static int rdZoneAt(float x, float y) {
        RdZones z = rdZones;
        return z == null ? RD_ZONE_NONE : z.at(x, y);
    }

    /** Two-finger drag = middle-button drag (camera rotation) instead of scrolling. */
    public static volatile boolean rdTwoFingerRotate = false;
    /** Finger pixels → X pixels multiplier for camera rotation (render scale × user speed). */
    public static volatile float rdCameraFactor = 1f;
    private boolean mRdRotating;
    /**
     * Two-finger camera drag holds the arrow keys instead, like the camera stick: drag away from
     * where the fingers started and the camera keeps turning until you come back or let go.
     * Never touches the mouse.
     */
    public static volatile boolean rdTwoFingerKeys = false;
    /** The drag in progress uses the arrow keys (picked when it starts). */
    private boolean mRdRotateKeys;
    /** Finger travel since the arrow-key drag started (px; right / down positive). */
    private float mRdKeyDx, mRdKeyDy;
    /** Arrow keys held: left, right, up, down. */
    private final boolean[] mRdKeysHeld = new boolean[4];
    private static final int[] RD_ARROWS = {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN};
    /** Near a diagonal (within this share of the distance) both directions are held, as on the stick. */
    private static final float RD_DIAGONAL_BAND = 0.25f;
    /** Cursor mode: while one finger moves the cursor, a quick tap with a second finger right-clicks. */
    private int mRdSecondId = -1;
    private long mRdSecondDownAt;
    private float mRdSecondX, mRdSecondY;
    private boolean mRdSecondTapUsed;
    private boolean mRdSecondMoved;

    /** A second finger is down and hasn't moved: hold off pinch / camera / scroll until it does. */
    private boolean rdSecondFingerPending() {
        return mRdSecondId != -1 && !mRdSecondMoved;
    }

    private void rdSecondFingerTap(MotionEvent e) {
        if (!(mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)) return;
        float slop = android.view.ViewConfiguration.get(mActivity).getScaledTouchSlop() * 1.5f;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mRdSecondId = -1;
                mRdSecondTapUsed = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() == 2 && !mSuppressCursorMovement) {
                    int i = e.getActionIndex();
                    mRdSecondId = e.getPointerId(i);
                    mRdSecondMoved = false;
                    mRdSecondX = e.getX(i);
                    mRdSecondY = e.getY(i);
                } else mRdSecondId = -1;
                break;
            case MotionEvent.ACTION_MOVE:
                if (mRdSecondId != -1 && !mRdSecondMoved) {
                    int i = e.findPointerIndex(mRdSecondId);
                    if (i >= 0) {
                        float dx = e.getX(i) - mRdSecondX, dy = e.getY(i) - mRdSecondY;
                        if (dx * dx + dy * dy > slop * slop) mRdSecondMoved = true; // it's a pinch / camera drag
                    }
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                // Second finger lifted without moving: right click, however long it was down and
                // whatever the first finger did meanwhile.
                if (rdSecondFingerPending() && e.getPointerId(i) == mRdSecondId && e.getPointerCount() == 2) {
                    mInputStrategy.onTap(InputStub.BUTTON_RIGHT);
                    mRdSecondTapUsed = true;
                }
                mRdSecondId = -1;
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mRdSecondId = -1;
                break;
        }
    }

    /** RuneDroid: the game window's touchscreen handler, for the host app's on-screen buttons. */
    public static volatile TouchInputHandler rdMain;

    /** RuneDroid: puts the cursor under a point given in screen coordinates (no click). */
    public void rdMoveCursorToRaw(float rawX, float rawY) {
        int[] loc = new int[2];
        mActivity.getLorieView().getLocationOnScreen(loc);
        moveCursorToScreenPoint(rawX - loc[0], rawY - loc[1]);
    }

    private void rdEndRotate() {
        if (mRdRotating) {
            mRdRotating = false;
            if (mRdRotateKeys) rdHoldArrows(new boolean[4]);
            else rdFinishRotate();
        }
    }

    /**
     * RuneDroid, two-finger arrow-key camera: which arrows the fingers' travel from where they
     * started asks for. Same rules as the camera stick: a dead zone first (so a small wobble
     * does nothing), then the main direction, both near a diagonal.
     */
    private void rdArrowsFor(float dx, float dy) {
        float dead = 24 * mActivity.getResources().getDisplayMetrics().density;
        float ax = Math.abs(dx), ay = Math.abs(dy);
        boolean[] want = new boolean[4];
        if (ax > dead || ay > dead) {
            boolean diagonal = Math.abs(ax - ay) < RD_DIAGONAL_BAND * Math.max(ax, ay);
            boolean horizontal = ax >= ay || diagonal, vertical = ay >= ax || diagonal;
            if (horizontal) { want[0] = dx < 0; want[1] = dx > 0; }
            if (vertical) { want[2] = dy < 0; want[3] = dy > 0; }
        }
        rdHoldArrows(want);
    }

    /** Presses / releases arrow keys so exactly the wanted ones are held. */
    private void rdHoldArrows(boolean[] want) {
        LorieView lv = mActivity.getLorieView();
        for (int i = 0; i < 4; i++) {
            if (want[i] == mRdKeysHeld[i]) continue;
            mRdKeysHeld[i] = want[i];
            lv.sendKeyEvent(0, RD_ARROWS[i], want[i]);
        }
    }

    /**
     * RuneDroid: where a camera rotation starts, in fractions of the X screen. Gets the touch
     * that started it (fractions too, NaN for the 🎥 button) and writes the spot into out.
     */
    public interface RdRotateSpot { void at(float x, float y, float[] out); }
    public static volatile RdRotateSpot rdRotateSpot = null;
    /** Cursor position to go back to when the rotation / zoom ends (NaN = not known). */
    private final PointF mRdRotateFrom = new PointF(Float.NaN, Float.NaN);
    /** The cursor is away at the middle of the game window (rotation or zoom in progress). */
    private boolean mRdAway;
    /**
     * The game reads the mouse once per frame. A jump and a button press in the same frame read
     * as a drag across the whole jump (the camera snapped round), and a release and the jump back
     * likewise; so the button waits this long after the jump, and the jump back after the release.
     */
    private static final long RD_SETTLE_MS = 60;
    /** Middle-button press waiting for the cursor jump to settle; drag collected meanwhile. */
    private Runnable mRdPendingPress;
    private float mRdPendingDx, mRdPendingDy;
    private Runnable mRdPendingBack;

    /**
     * RuneDroid: puts the cursor at the middle of the game window, the game world in every layout
     * (the player stands there), not its interface or RuneLite's side panel. With two clients,
     * the one under the touch. No click goes with the move. viewX/viewY: the touch in this view
     * (NaN = none). Returns false if it didn't move (screen size not known yet).
     */
    private boolean rdGoToGame(float viewX, float viewY) {
        LorieView lv = mActivity.getLorieView();
        if (mRdPendingBack != null) {
            lv.removeCallbacks(mRdPendingBack); // still away from an earlier one: same way back
            mRdPendingBack = null;
        } else if (!mRdAway) {
            PointF c = mRenderData.getCursorPosition();
            mRdRotateFrom.set(c.x, c.y);
        }
        float w = mRenderData.screenWidth, h = mRenderData.screenHeight;
        if (w <= 0 || h <= 0) return false;
        float fx = Float.NaN, fy = Float.NaN;
        if (!Float.isNaN(viewX) && !Float.isNaN(viewY)) {
            mRenderData.mapScreenPoint(viewX, viewY, mappedPoint);
            fx = mappedPoint[0] / w;
            fy = mappedPoint[1] / h;
        }
        float[] spot = {0.5f, 0.5f};
        RdRotateSpot r = rdRotateSpot;
        if (r != null) r.at(fx, fy, spot);
        // Only the real cursor moves: the position kept here is where it goes back to.
        mInjector.sendCursorMove(spot[0] * w, spot[1] * h, false);
        mRdAway = true;
        return true;
    }

    /**
     * RuneDroid: rotation / zoom over. Cursor mode: the cursor goes back to where you put it, a
     * moment after the button is up (it would jump there on your next move anyway). Touch-to-click
     * mode: it stays, since the next tap puts it where you tap; no extra move.
     */
    private void rdLeaveGame() {
        if (!mRdAway) return;
        mRdAway = false;
        float x = mRdRotateFrom.x, y = mRdRotateFrom.y;
        if (!(mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)
                || Float.isNaN(x) || Float.isNaN(y)) {
            mRdRotateFrom.set(Float.NaN, Float.NaN);
            rdInvalidateCursor(); // the next tap sends its move, wherever it is
            return;
        }
        mRdAway = true; // until the move back has gone
        mRdPendingBack = () -> {
            mRdPendingBack = null;
            mRdAway = false;
            mRdRotateFrom.set(Float.NaN, Float.NaN);
            mRenderData.setCursorPosition(x, y);
            mInjector.sendCursorMove(x, y, false);
        };
        mActivity.getLorieView().postDelayed(mRdPendingBack, RD_SETTLE_MS);
    }

    /**
     * RuneDroid: starts a camera rotation (middle button held down). OSRS only rotates when the
     * middle button goes down over the game world, and it goes down wherever the cursor is, so
     * the cursor goes to the middle of the game window first (rdGoToGame) and the button follows
     * once the game has seen it there. viewX/viewY: the touch in this view (NaN = none).
     */
    public void rdBeginRotate(float viewX, float viewY) {
        LorieView lv = mActivity.getLorieView();
        if (mRdPendingPress != null) lv.removeCallbacks(mRdPendingPress);
        mRdPendingDx = mRdPendingDy = 0;
        if (!rdGoToGame(viewX, viewY)) {
            mRdPendingPress = null;
            lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, true, true);
            return;
        }
        mRdPendingPress = () -> {
            mRdPendingPress = null;
            lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, true, true);
            // The drag so far: with the button down, so it turns the camera like the rest.
            if (mRdPendingDx != 0 || mRdPendingDy != 0)
                lv.sendMouseEvent(mRdPendingDx, mRdPendingDy, InputStub.BUTTON_UNDEFINED, false, true);
            mRdPendingDx = mRdPendingDy = 0;
        };
        lv.postDelayed(mRdPendingPress, RD_SETTLE_MS);
    }

    /** RuneDroid: camera rotation drag (X pixels), while rdBeginRotate's button is held. */
    public void rdRotateBy(float dx, float dy) {
        if (mRdPendingPress != null) { // button not down yet: keep it for when it is
            mRdPendingDx += dx;
            mRdPendingDy += dy;
            return;
        }
        mActivity.getLorieView().sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
    }

    /** RuneDroid: ends a camera rotation: middle button up, then rdLeaveGame. */
    public void rdFinishRotate() {
        LorieView lv = mActivity.getLorieView();
        if (mRdPendingPress != null) { // let go before the button went down: nothing to release
            lv.removeCallbacks(mRdPendingPress);
            mRdPendingPress = null;
        } else {
            lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, false, true);
        }
        rdLeaveGame();
    }

    /** RuneDroid: the one-finger camera drag in progress uses the arrow keys (else the mouse). */
    private boolean mRdOneFingerKeys;
    private boolean mRdOneFingerCamera;
    private float mRdOneDx, mRdOneDy;

    /** RuneDroid: a one-finger camera drag starts at (viewX, viewY) in this view. */
    public void rdCameraDragBegin(float viewX, float viewY) {
        if (mRdOneFingerCamera) rdCameraDragEnd();
        mRdOneFingerCamera = true;
        mRdOneFingerKeys = rdTwoFingerKeys; // same camera style as the two-finger drag
        mRdOneDx = mRdOneDy = 0;
        if (!mRdOneFingerKeys) rdBeginRotate(viewX, viewY);
    }

    /** RuneDroid: the one-finger camera drag moved by (dx, dy) view pixels. */
    public void rdCameraDragBy(float dx, float dy) {
        if (!mRdOneFingerCamera) return;
        if (mRdOneFingerKeys) {
            mRdOneDx += dx;
            mRdOneDy += dy;
            rdArrowsFor(mRdOneDx, mRdOneDy);
        } else {
            rdRotateBy(dx * rdCameraFactor, dy * rdCameraFactor);
        }
    }

    /** RuneDroid: the one-finger camera drag ended (finger up, or a second finger). */
    public void rdCameraDragEnd() {
        if (!mRdOneFingerCamera) return;
        mRdOneFingerCamera = false;
        if (mRdOneFingerKeys) rdHoldArrows(new boolean[4]);
        else rdFinishRotate();
    }

    /** RuneDroid: pinch zoom (mouse wheel) in progress; the wheel goes where the cursor is. */
    private boolean mRdZooming;

    private void rdEndZoom() {
        if (!mRdZooming) return;
        mRdZooming = false;
        rdLeaveGame();
    }

    /**
     * RuneDroid: the cursor was moved with relative motion (two-finger or 🎥 camera drag). In tap
     * mode the next tap must then always send its move, even to the spot it last remembered.
     */
    public void rdInvalidateCursor() {
        if (mInputStrategy instanceof InputStrategyInterface.SimulatedTouchInputStrategy)
            mRenderData.rdForgetCursor();
    }

    /**
     * RuneDroid: the rest of a touch whose long-press opened the right-click menu. Past the tap
     * wiggle room the cursor follows the finger (no button: the game highlights the option under
     * it); lifting there clicks it once. Lifting back where it started, or never moving, picks
     * nothing (the menu stays open for a tap, as before). A second finger ends it without a
     * click. Returns true if the event was used.
     */
    private boolean rdMenuSlideEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: // a new touch: the last one ended without us seeing it
                mRdMenuSlide = false;
                return false;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - mRdMenuX, dy = e.getY() - mRdMenuY;
                float slop = rdTapSlop(ViewConfiguration.get(mActivity).getScaledTouchSlop());
                if (!mRdMenuMoved && dx * dx + dy * dy > slop * slop)
                    mRdMenuMoved = true;
                if (mRdMenuMoved && !screenPointLiesOutsideImageBoundary(e.getX(), e.getY()))
                    moveCursorToScreenPoint(e.getX(), e.getY());
                return true;
            }
            case MotionEvent.ACTION_UP: {
                mRdMenuSlide = false;
                float dx = e.getX() - mRdMenuX, dy = e.getY() - mRdMenuY;
                float slop = rdTapSlop(ViewConfiguration.get(mActivity).getScaledTouchSlop());
                boolean backHome = dx * dx + dy * dy <= slop * slop;
                if (mRdMenuMoved && !backHome && !screenPointLiesOutsideImageBoundary(e.getX(), e.getY())) {
                    moveCursorToScreenPoint(e.getX(), e.getY());
                    mInjector.sendMouseClick(InputStub.BUTTON_LEFT, false);
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                mRdMenuSlide = false;
                mRdSwallowUntilUp = true; // a second finger: not a pick, ignore the rest
                return true;
            case MotionEvent.ACTION_CANCEL:
                mRdMenuSlide = false;
                return true;
            default:
                return true;
        }
    }

    private static final float EPSILON = 0.001f;

    /** Whether a point in this view is outside the X screen's picture (used by the tap listener too). */
    private boolean screenPointLiesOutsideImageBoundary(float screenX, float screenY) {
        mRenderData.mapScreenPoint(screenX, screenY, mappedPoint);

        return mappedPoint[0] < -EPSILON || mappedPoint[0] > mRenderData.screenWidth + EPSILON ||
                mappedPoint[1] < -EPSILON || mappedPoint[1] > mRenderData.screenHeight + EPSILON;
    }

    /** Must match Renderer::panToCursor()'s edge fraction in renderer.cpp. */
    private static final float PAN_EDGE_FRACTION = 0.05f;

    public int mStylusInputHelperMode = 1; // 1 = Left Click, 2 Middle Click, 4 Right Click

    /** Used to set/store the selected input mode. */
    @SuppressWarnings("unused")
    @IntDef({InputMode.TRACKPAD, InputMode.SIMULATED_TOUCH, InputMode.TOUCH})
    @Retention(RetentionPolicy.SOURCE)
    public @interface InputMode {
        // Values are starting from 0 and don't have gaps.
        int TRACKPAD = 1;
        int SIMULATED_TOUCH = 2;
        int TOUCH = 3;
    }

    @IntDef({CapturedPointerTransformation.AUTO, CapturedPointerTransformation.NONE, CapturedPointerTransformation.COUNTER_CLOCKWISE, CapturedPointerTransformation.UPSIDE_DOWN, CapturedPointerTransformation.CLOCKWISE})
    @Retention(RetentionPolicy.SOURCE)
    public @interface CapturedPointerTransformation {
        // values correspond to transformation needed given getRotation(), e.g. getRotation() = 1 requires counter-clockwise transformation
        int AUTO = -1;
        int NONE = 0;
        int COUNTER_CLOCKWISE = 1;
        int UPSIDE_DOWN = 2;
        int CLOCKWISE = 3;
    }

    private final RenderData mRenderData;
    private final GestureDetector mScroller;
    private final ScaleGestureDetector mZoomer;
    private final TapGestureDetector mTapDetector;
    private final StylusListener mStylusListener = new StylusListener();
    private final HardwareMouseListener mHMListener = new HardwareMouseListener();
    private final DexListener mDexListener;
    private final TouchInputHandler mTouchpadHandler;

    /** Used to disambiguate a 2-finger gesture as a swipe or a pinch. */
    private final SwipeDetector mSwipePinchDetector;

    private InputStrategyInterface mInputStrategy;
    private final InputEventSender mInjector;
    private final MainActivity mActivity;
    private final InputManager.InputDeviceListener mInputDeviceListener;
    private final DisplayMetrics mMetrics = new DisplayMetrics();
    private final float[] mappedPoint = new float[2];
    private final float[] matrixValues = new float[9];

    private final BiConsumer<Integer, Boolean> noAction = (key, down) -> {};
    private BiConsumer<Integer, Boolean> swipeUpAction = noAction, swipeDownAction = noAction,
            volumeUpAction = noAction, volumeDownAction = noAction, backButtonAction = noAction,
            mediaKeysAction = noAction;

    private static final int KEY_BACK = 158;

    private boolean keyIntercepting = false;
    private boolean ignoreGamepadEvents = false;

    /**
     * Used for tracking swipe gestures. Only the Y-direction is needed for responding to swipe-up
     * or swipe-down.
     */
    private float mTotalMotionY;

    /**
     * Distance in pixels beyond which a motion gesture is considered to be a swipe. This is
     * initialized using the Context passed into the constructor.
     */
    private final float mSwipeThreshold;

    /**
     * Set to true to prevent any further movement of the cursor, for example, when showing the
     * keyboard to prevent the cursor wandering from the area where keystrokes should be sent.
     */
    private boolean mSuppressCursorMovement;

    /**
     * Set to true when 3-finger swipe gesture is complete, so that further movement doesn't
     * trigger more swipe actions.
     */
    private boolean mSwipeCompleted;

    /**
     * Set to true when a 1 finger pan gesture originates with a long-press.  This means the user
     * is performing a drag operation.
     */
    private boolean mIsDragging;
    private static DisplayManager mDisplayManager;
    private static int mDisplayRotation;
    private static final DisplayManager.DisplayListener mDisplayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
            mDisplayRotation = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY).getRotation() % 4;
        }

        @Override
        public void onDisplayRemoved(int displayId) {
            mDisplayRotation = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY).getRotation() % 4;
        }

        @Override
        public void onDisplayChanged(int displayId) {
            mDisplayRotation = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY).getRotation() % 4;
        }
    };

    @CapturedPointerTransformation static int capturedPointerTransformation = CapturedPointerTransformation.NONE;
    private final int[][] buttons = {
            {MotionEvent.BUTTON_PRIMARY, InputStub.BUTTON_LEFT},
            {MotionEvent.BUTTON_TERTIARY, InputStub.BUTTON_MIDDLE},
            {MotionEvent.BUTTON_SECONDARY, InputStub.BUTTON_RIGHT}
    };
    private int savedBS = 0;
    private int currentBS = 0;
    boolean isMouseButtonChanged(int mask) {
        return (savedBS & mask) != (currentBS & mask);
    }

    boolean mouseButtonDown(int mask) {
        return ((currentBS & mask) != 0);
    }

    private TouchInputHandler(MainActivity activity, RenderData renderData,
                              final InputEventSender injector, boolean isTouchpad) {
        if (injector == null)
            throw new NullPointerException();

        mRenderData = renderData != null ? renderData :new RenderData();
        mInjector = injector;
        mActivity = activity;
        if (mDisplayManager == null) {
            mDisplayManager = (DisplayManager) mActivity.getSystemService(Context.DISPLAY_SERVICE);
            mDisplayRotation = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY).getRotation() % 4;
            mDisplayManager.registerDisplayListener(mDisplayListener, null);
        }

        GestureListener listener = new GestureListener();
        if (!isTouchpad)
            activity.getLorieView().setSyncListener(listener::onCursorMoveSynced);
        mScroller = new GestureDetector(/*desktop*/ activity, listener, null, false);

        // If long-press is enabled, the gesture-detector will not emit any further onScroll
        // notifications after the onLongPress notification. Since onScroll is being used for
        // moving the cursor, it means that the cursor would become stuck if the finger were held
        // down too long.
        mScroller.setIsLongpressEnabled(false);

        mZoomer = new ScaleGestureDetector(/*desktop*/ activity, listener);
        // Quick-scale (double-tap-drag) would otherwise fight with our own double-tap-drag handling.
        mZoomer.setQuickScaleEnabled(false);

        mTapDetector = new TapGestureDetector(/*desktop*/ activity, listener);
        mSwipePinchDetector = new SwipeDetector(/*desktop*/ activity);

        // The threshold needs to be bigger than the ScaledTouchSlop used by the gesture-detectors,
        // so that a gesture cannot be both a tap and a swipe. It also needs to be small enough so
        // that intentional swipes are usually detected.
        float density = /*desktop*/ activity.getResources().getDisplayMetrics().density;
        mSwipeThreshold = 40 * density;

//        mEdgeSlopInPx = ViewConfiguration.get(/*desktop*/ ctx).getScaledEdgeSlop();

        setInputMode(InputMode.TRACKPAD);
        if (!isTouchpad) rdMain = this;
        mDexListener = new DexListener(activity);
        mTouchpadHandler = isTouchpad ? null : new TouchInputHandler(activity, mRenderData, injector, true);

        refreshInputDevices();
        mInputDeviceListener = new InputManager.InputDeviceListener() {
            @Override
            public void onInputDeviceAdded(int deviceId) {
                InputDevice dev = InputDevice.getDevice(deviceId);
                String name = dev != null ? dev.getName() : "null";
                android.util.Log.d("InputDeviceListener", "added " + name);
                refreshInputDevices();
            }

            @Override
            public void onInputDeviceRemoved(int deviceId) {
                android.util.Log.d("InputDeviceListener", "device removed");
                refreshInputDevices();
            }

            @Override
            public void onInputDeviceChanged(int deviceId) {
                InputDevice dev = InputDevice.getDevice(deviceId);
                String name = dev != null ? dev.getName() : "null";
                android.util.Log.d("InputDeviceListener", "changed " + name);
                refreshInputDevices();
            }
        };
        ((InputManager) mActivity.getSystemService(Context.INPUT_SERVICE)).registerInputDeviceListener(mInputDeviceListener, null);
    }

    public TouchInputHandler(MainActivity activity, final InputEventSender injector) {
        this(activity, null, injector, false);
    }

    public void onDestroy() {
        ((InputManager) mActivity.getSystemService(Context.INPUT_SERVICE)).unregisterInputDeviceListener(mInputDeviceListener);
        if (mTouchpadHandler != null)
            mTouchpadHandler.onDestroy();
    }

    public void refreshInputDevices() {
        AtomicBoolean stylusAvailable = new AtomicBoolean(false);
        AtomicBoolean externalKeyboardAvailable = new AtomicBoolean(false);
        android.util.Log.d("DEVICES", "external keyboard connected " + stylusAvailable.get());
        Arrays.stream(InputDevice.getDeviceIds())
                .mapToObj(InputDevice::getDevice)
                .filter(Objects::nonNull)
                .forEach((device) -> {
                    //noinspection DataFlowIssue
                    android.util.Log.d("DEVICES", "found device \"" + device.getName() + "\" " +
                            (device.supportsSource(InputDevice.SOURCE_STYLUS) ? ((isExternal(device) ? "external " : "") + "stylus ") : "") +
                            ((device.supportsSource(InputDevice.SOURCE_KEYBOARD) && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) ? ((isExternal(device) ? "external " : "") + "keyboard ") : "") +
                            "sources " + String.format("0x%08X", device.getSources()));

                    if (device.supportsSource(InputDevice.SOURCE_STYLUS))
                        stylusAvailable.set(true);

                    if (device.supportsSource(InputDevice.SOURCE_KEYBOARD) && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC && isExternal(device))
                        externalKeyboardAvailable.set(true);
                });
        android.util.Log.d("DEVICES", "requesting stylus " + stylusAvailable.get());
        android.util.Log.d("DEVICES", "external keyboard connected " + externalKeyboardAvailable.get());
        mActivity.getLorieView().requestStylusEnabled(stylusAvailable.get());
        mActivity.setExternalKeyboardConnected(externalKeyboardAvailable.get());
    }

    boolean isDexEvent(MotionEvent event) {
        // Besides Samsung DeX, several external pointing devices (e.g. some
        // Bluetooth keyboard+touchpad combos, see #1011) report their taps as
        // SOURCE_MOUSE + TOOL_TYPE_FINGER (but not SOURCE_TOUCHPAD). Match those
        // too so they go through the touchpad gesture path and tap-to-click /
        // multi-finger taps work, instead of the hardware-mouse path which only
        // forwards physical button state. Real mice use TOOL_TYPE_MOUSE and real
        // touchpads report SOURCE_TOUCHPAD, so neither is affected.
        int SOURCE_DEX = InputDevice.SOURCE_MOUSE;
        return ((event.getSource() & SOURCE_DEX) == SOURCE_DEX)
                && ((event.getSource() & InputDevice.SOURCE_TOUCHPAD) != InputDevice.SOURCE_TOUCHPAD)
                && (event.getToolType(event.getActionIndex()) == MotionEvent.TOOL_TYPE_FINGER);
    }

    private void sendScrollEvent(MotionEvent event) {
        float factor = mInjector.invertScrolling ? 100 : -100;
        mInjector.sendMouseWheelEvent(factor * event.getAxisValue(MotionEvent.AXIS_HSCROLL), factor * event.getAxisValue(MotionEvent.AXIS_VSCROLL));
    }

    public boolean handleTouchEvent(View view0, View view, MotionEvent event) {
        if (ignoreGamepadEvents && (event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_JOYSTICK)))
            return true;

        if (event.getDeviceId() >= 0) {
            mInjector.releaseStuckModifiers(event.getMetaState());
            mInjector.syncLockKeysState(event.getMetaState());
        }

        // Regular touchpads and Dex touchpad (in captured mode) send events as finger too,
        // but they should be handled as touchscreens with trackpad mode.
        if (mTouchpadHandler != null && ((event.getToolType(event.getActionIndex()) == MotionEvent.TOOL_TYPE_FINGER &&
                (event.getSource() & InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD) || isDexEvent(event)))
            return mTouchpadHandler.handleTouchEvent(view0, view, event);

        if (view0 != view) {
            int[] view0Location = new int[2];
            int[] viewLocation = new int[2];

            view0.getLocationInWindow(view0Location);
            view.getLocationInWindow(viewLocation);

            int offsetX = viewLocation[0] - view0Location[0];
            int offsetY = viewLocation[1] - view0Location[1];

            event.offsetLocation(-offsetX, -offsetY);
        }

        if (!view.isFocused() && event.getAction() == MotionEvent.ACTION_DOWN)
            view.requestFocus();

        if (event.getAction() == MotionEvent.ACTION_UP)
            setCapturingEnabled(true);

        if (event.getToolType(event.getActionIndex()) == MotionEvent.TOOL_TYPE_STYLUS
                || event.getToolType(event.getActionIndex()) == MotionEvent.TOOL_TYPE_ERASER)
            return mStylusListener.onTouch(event);

        if (!isDexEvent(event) && (event.getToolType(event.getActionIndex()) == MotionEvent.TOOL_TYPE_MOUSE
                || (event.getSource() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE)
                || (event.getSource() & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE)
            return mHMListener.onTouch(view, event);

        if (event.getToolType(event.getActionIndex()) == MotionEvent.TOOL_TYPE_FINGER) {
            // RuneDroid: slide to pick in a long-press menu (see rdMenuSlide).
            if (mRdMenuSlide && rdMenuSlideEvent(event))
                return true;

            // RuneDroid: after a long-press right click, ignore the rest of the touch (no drag, no tap).
            if (mRdSwallowUntilUp) {
                int a = event.getActionMasked();
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)
                    mRdSwallowUntilUp = false;
                if (a != MotionEvent.ACTION_DOWN)
                    return true;
                mRdSwallowUntilUp = false;
            }

            // RuneDroid: tap mode, two clients side by side: a touch on the one you're not using
            // only moves the cursor there (it gets the keyboard); nothing is clicked or dragged.
            RdTapGate gate = rdTapGate;
            if (gate != null && event.getActionMasked() == MotionEvent.ACTION_DOWN
                    && mInputStrategy instanceof InputStrategyInterface.SimulatedTouchInputStrategy
                    && mRenderData.screenWidth > 0 && mRenderData.screenHeight > 0) {
                float[] at = new float[2];
                mRenderData.mapScreenPoint(event.getX(), event.getY(), at);
                if (gate.pickOnly(at[0] / mRenderData.screenWidth, at[1] / mRenderData.screenHeight)) {
                    moveCursorToScreenPoint(event.getX(), event.getY());
                    mRdSwallowUntilUp = true;
                    return true;
                }
            }

            // Dex touchpad (in non-captured mode) sends events as finger, but it should be considered as a mouse.
            if (isDexEvent(event) && mDexListener.onTouch(view, event))
                return true;

            // Give the underlying input strategy a chance to observe the current motion event before
            // passing it to the gesture detectors.  This allows the input strategy to react to the
            // event or save the payload for use in recreating the gesture remotely.
            if (mInputStrategy instanceof InputStrategyInterface.NullInputStrategy)
                mInjector.sendTouchEvent(event, mRenderData);
            else
                mInputStrategy.onMotionEvent(event);

            // RuneDroid "instant click": in touchscreen mode press the left button as soon as the
            // finger lands; the strategy then drags with it and releases it on lift.
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                mRdInstantPressed = false;
                if (rdInstantTap && mInputStrategy instanceof InputStrategyInterface.SimulatedTouchInputStrategy) {
                    moveCursorToScreenPoint(event.getX(), event.getY());
                    mInputStrategy.onPressAndHold(InputStub.BUTTON_LEFT, false);
                    mRdInstantPressed = true;
                }
            }

            // RuneDroid: second-finger tap = right click (cursor mode). Runs before the detectors
            // so they can tell a still second finger from a pinch.
            rdSecondFingerTap(event);

            // Avoid short-circuit logic evaluation - ensure all gesture detectors see all events so
            // that they generate correct notifications.
            mScroller.onTouchEvent(event);
            // Direct touch mode forwards raw touch events to the X11 client; pinch-zoom would
            // fight over the same two fingers, so leave zooming to the extra-keys bar there.
            if (!(mInputStrategy instanceof InputStrategyInterface.NullInputStrategy))
                mZoomer.onTouchEvent(event);
            mTapDetector.onTouchEvent(event);
            mSwipePinchDetector.onTouchEvent(event);

            // RuneDroid: a two-finger camera drag ends when either finger lifts.
            int rdAction = event.getActionMasked();
            if (rdAction == MotionEvent.ACTION_POINTER_UP || rdAction == MotionEvent.ACTION_UP || rdAction == MotionEvent.ACTION_CANCEL) {
                rdEndRotate();
                rdEndZoom();
            }

            // For hardware touchpad in DeX (captured mode), handle physical click buttons
            if ((event.getSource() & InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD) {
                currentBS = event.getButtonState();
                for (int[] button: buttons)
                    if (isMouseButtonChanged(button[0]))
                        mInjector.sendMouseEvent(null, button[1], mouseButtonDown(button[0]), true);
                savedBS = currentBS;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mSuppressCursorMovement = false;
                    mSwipeCompleted = false;
                    mIsDragging = false;
                    break;

                case MotionEvent.ACTION_SCROLL:
                    sendScrollEvent(event);
                    return true;

                case MotionEvent.ACTION_POINTER_DOWN:
                    mTotalMotionY = 0;
                    break;

                default:
                    break;
            }
            return true;
        }

        return false;
    }

    public void handleInputTransformChanged(int screenWidth, int screenHeight, Matrix inputTransform) {
        inputTransform.getValues(matrixValues);
        mRenderData.scale.set(matrixValues[Matrix.MSCALE_X], matrixValues[Matrix.MSCALE_Y]);
        mRenderData.screenWidth = screenWidth;
        mRenderData.screenHeight = screenHeight;
        mRenderData.setInputTransform(inputTransform);
        mActivity.getRealMetrics(mMetrics);

        if (mTouchpadHandler != null)
            mTouchpadHandler.handleInputTransformChanged(screenWidth, screenHeight, inputTransform);
    }

    public void setInputMode(@InputMode int inputMode) {
        if (mTouchpadHandler == null)
            mInputStrategy = new InputStrategyInterface.TrackpadInputStrategy(mInjector);
        else if (inputMode == InputMode.TOUCH)
            mInputStrategy = new InputStrategyInterface.NullInputStrategy();
        else if (inputMode == InputMode.SIMULATED_TOUCH)
            mInputStrategy = new InputStrategyInterface.SimulatedTouchInputStrategy(mRenderData, mInjector, mActivity);
        else
            mInputStrategy = new InputStrategyInterface.TrackpadInputStrategy(mInjector);
    }

    private static boolean hasPointerCapture(View view) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && view.hasPointerCapture();
    }

    public void setCapturingEnabled(boolean enabled) {
        enabled &= mActivity.getLorieView().connected();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (mInjector.pointerCapture && enabled)
                mActivity.getLorieView().requestPointerCapture();
            else
                mActivity.getLorieView().releasePointerCapture();
        }

        if (mInjector.pauseKeyInterceptingWithEsc) {
            if (mInjector.dexMetaKeyCapture)
                SamsungDexUtils.dexMetaKeyCapture(mActivity, enabled);
            keyIntercepting = enabled;
        }
    }

    public static boolean isExternal(InputDevice d) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            return d.isExternal();

        try {
            // isExternal is a hidden method that is not accessible through the SDK_INT before Android Q
            //noinspection DataFlowIssue
            return (Boolean) InputDevice.class.getMethod("isExternal").invoke(d);
        } catch (NullPointerException | NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
            return false;
        }
    }

    public void reloadPreferences(Prefs p) {
        setInputMode(Integer.parseInt(p.touchMode.get()));
        mInjector.tapToMove = p.tapToMove.get();
        mInjector.invertScrolling = p.invertScrolling.get();
        mInjector.preferScancodes = p.preferScancodes.get();
        mInjector.pointerCapture = p.pointerCapture.get();
        mInjector.scaleTouchpad = p.scaleTouchpad.get() &&
                "1".equals(p.touchMode.get()) &&
                !"native".equals(p.displayResolutionMode.get());
        mInjector.capturedPointerSpeedFactor = ((float) p.capturedPointerSpeedFactor.get())/100;
        mInjector.dexMetaKeyCapture = p.dexMetaKeyCapture.get();
        mInjector.stylusIsMouse = p.stylusIsMouse.get();
        mInjector.stylusButtonContactModifierMode = p.stylusButtonContactModifierMode.get();
        mInjector.pauseKeyInterceptingWithEsc = p.pauseKeyInterceptingWithEsc.get();
        switch (p.transformCapturedPointer.get()) {
            case "c":
                capturedPointerTransformation = CapturedPointerTransformation.CLOCKWISE;
                break;
            case "cc":
                capturedPointerTransformation = CapturedPointerTransformation.COUNTER_CLOCKWISE;
                break;
            case "ud":
                capturedPointerTransformation = CapturedPointerTransformation.UPSIDE_DOWN;
                break;
            case "at":
                capturedPointerTransformation = CapturedPointerTransformation.AUTO;
                break;
            default:
                capturedPointerTransformation = CapturedPointerTransformation.NONE;
        }

        mActivity.getRealMetrics(mMetrics);

        if (!p.pointerCapture.get() && hasPointerCapture(mActivity.getLorieView()))
            mActivity.getLorieView().releasePointerCapture();

        keyIntercepting = !mInjector.pauseKeyInterceptingWithEsc || hasPointerCapture(mActivity.getLorieView());
        SamsungDexUtils.dexMetaKeyCapture(mActivity, mInjector.dexMetaKeyCapture && keyIntercepting);

        swipeUpAction = extractUserActionFromPreferences(p, "swipeUp");
        swipeDownAction = extractUserActionFromPreferences(p, "swipeDown");
        volumeUpAction = extractUserActionFromPreferences(p, "volumeUp");
        volumeDownAction = extractUserActionFromPreferences(p, "volumeDown");
        backButtonAction = extractUserActionFromPreferences(p, "backButton");
        mediaKeysAction = extractUserActionFromPreferences(p, "mediaKeys");

        ignoreGamepadEvents = p.ignoreGamepadEvents.get();

        if(mTouchpadHandler != null)
            mTouchpadHandler.reloadPreferences(p);
    }

    public BiConsumer<Integer, Boolean> extractUserActionFromPreferences(Prefs p, String name) {
        LoriePreferences.PrefsProto.Preference pref = p.keys.get(name + "Action");
        if (pref == null)
            return noAction;

        switch(pref.asList().get()) {
            case "toggle soft keyboard": return (key, down) -> { if (down) mActivity.toggleKeyboardVisibility(); };
            case "toggle additional key bar": return (key, down) -> { if (down) mActivity.toggleExtraKeys(); };
            case "open preferences": return (key, down) -> { if (down) mActivity.startActivity(new Intent(mActivity, LoriePreferences.class) {{ setAction(Intent.ACTION_MAIN); }}); };
            case "release pointer and keyboard capture": return (key, down) -> { if (down) setCapturingEnabled(false); };
            case "toggle fullscreen": return (key, down) -> { if (down) mActivity.prefs.fullscreen.put(!mActivity.prefs.fullscreen.get()); };
            case "exit": return (key, down) -> { if (down) mActivity.finish(); };
            case "send volume up": return (key, down) -> mActivity.getLorieView().sendKeyEvent(0, KEYCODE_VOLUME_UP, down);
            case "send volume down": return (key, down) -> mActivity.getLorieView().sendKeyEvent(0, KEYCODE_VOLUME_DOWN, down);
            case "send media action": return (key, down) -> mActivity.getLorieView().sendKeyEvent(0, key, down);
            default: return noAction;
        }
    }

    public static PendingIntent extractIntentFromPreferences(Context ctx, Prefs p, String name, int requestCode) {
        LoriePreferences.PrefsProto.Preference pref = p.keys.get(name + "Action");
        if (pref == null)
            return null;

        switch(pref.asList().get()) {
            case "open preferences":
                return PendingIntent.getActivity(ctx, requestCode, new Intent(ctx, LoriePreferences.class) {{
                    putExtra("key", "value");
                    setPackage(ctx.getPackageName());
                    setAction(Intent.ACTION_MAIN);
                }}, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            case "restart activity": {
                MainActivity activity = (MainActivity) ctx;
                return PendingIntent.getActivity(activity, requestCode,
                        Intent.makeRestartActivityTask(activity.getComponentName())
                                .setData(activity.getTag().isEmpty() ? null : Uri.parse(activity.getTag())),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
            case "exit":
            case "toggle soft keyboard":
            case "toggle additional key bar":
            case "release pointer and keyboard capture":
                return PendingIntent.getBroadcast(ctx, requestCode, new Intent(MainActivity.ACTION_CUSTOM) {{
                    putExtra("what", name);
                    putExtra(CmdEntryPoint.EXTRA_DOCUMENT_TAG, ((MainActivity) ctx).getTag());
                    setPackage(ctx.getPackageName());
                }}, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            default: return null;
        }
    }

    @SuppressLint("DiscouragedApi")
    public static String extractTitleFromPreferences(Context ctx, Prefs p, String name) {
        LoriePreferences.PrefsProto.Preference pref = p.keys.get(name + "Action");
        if (pref == null)
            return null;

        String key = pref.asList().get().replace(' ', '_');
        int id = ctx.getResources().getIdentifier("lorie_notification_" + key, "string", ctx.getPackageName());
        return id == 0 ? null : ctx.getResources().getString(id);
    }

    public static NotificationCompat.Builder setupNotification(Context ctx, Prefs prefs, NotificationCompat.Builder builder) {
        PendingIntent i;

        if ((i = extractIntentFromPreferences(ctx, prefs, "notificationTap", 0)) != null)
            builder.setContentIntent(i);

        if ((i = extractIntentFromPreferences(ctx, prefs, "notificationButton0", 1)) != null)
            builder.addAction(0, extractTitleFromPreferences(ctx, prefs, "notificationButton0"), i);

        if ((i = extractIntentFromPreferences(ctx, prefs, "notificationButton1", 2)) != null)
            builder.addAction(0, extractTitleFromPreferences(ctx, prefs, "notificationButton1"), i);

        return builder;
    }

    public boolean shouldInterceptKeys() {
        return !mInjector.pauseKeyInterceptingWithEsc || keyIntercepting;
    }

    private void moveCursorByOffset(float deltaX, float deltaY) {
        if (mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)
            mInjector.sendCursorMove(-deltaX, -deltaY, true);
        else if (mInputStrategy instanceof InputStrategyInterface.SimulatedTouchInputStrategy) {
            PointF cursorPos = mRenderData.getCursorPosition();
            cursorPos.offset(-deltaX, -deltaY);
            cursorPos.set(MathUtils.clamp(cursorPos.x, 0, mRenderData.screenWidth), MathUtils.clamp(cursorPos.y, 0, mRenderData.screenHeight));
            if (mRenderData.setCursorPosition(cursorPos.x, cursorPos.y))
                mInjector.sendCursorMove((int) cursorPos.x, (int) cursorPos.y, false);
        }
    }

    /** Moves the cursor to the specified position on the screen. */
    private void moveCursorToScreenPoint(float screenX, float screenY) {
        if (mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy || mInputStrategy instanceof InputStrategyInterface.SimulatedTouchInputStrategy) {
            mRenderData.mapScreenPoint(screenX, screenY, mappedPoint);
            if (mRenderData.setCursorPosition(mappedPoint[0], mappedPoint[1]))
                mInjector.sendCursorMove((int) mappedPoint[0], (int) mappedPoint[1], false);
        }
    }

    /** Processes a (multi-finger) swipe gesture. */
    private boolean onSwipe() {
        if (mTotalMotionY > mSwipeThreshold)
            swipeDownAction.accept(0, true);
        else if (mTotalMotionY < -mSwipeThreshold)
            swipeUpAction.accept(0, true);
        else
            return false;

        mSuppressCursorMovement = true;
        mSwipeCompleted = true;
        return true;
    }

    /** Responds to touch events filtered by the gesture detectors.
     * @noinspection NullableProblems */
    private class GestureListener extends GestureDetector.SimpleOnGestureListener
            implements ScaleGestureDetector.OnScaleGestureListener, TapGestureDetector.OnTapListener {
        /** Pan/zoom state tracked across a pinch gesture; see onScale(). Valid only while mPinchTracking. */
        private float mPinchPanLeft, mPinchPanTop, mPinchWidth, mPinchHeight;
        private float mPinchLastFracX, mPinchLastFracY;
        private boolean mPinchTracking;

        private int mNextCursorSyncSerial;
        private int mPendingCursorSyncSerial = -1;
        private static final long CURSOR_SYNC_TIMEOUT_MS = 300;
        private static final long CURSOR_SYNC_RELEASE_GRACE_MS = 50;
        private final Runnable mCursorSyncTimeout = () -> {
            mPendingCursorSyncSerial = -1;
            mActivity.getLorieView().clearPinchZoomFocus();
        };

        /** Fires once the X server confirms the post-pinch cursor correction has taken effect. */
        void onCursorMoveSynced(int serial) {
            if (serial != mPendingCursorSyncSerial)
                return; // stale reply for an already-timed-out or superseded correction
            mGestureListenerHandler.removeCallbacks(mCursorSyncTimeout);
            mPendingCursorSyncSerial = -1;
            // Small grace period on top of the server's own confirmation, as extra safety margin.
            mGestureListenerHandler.postDelayed(() -> mActivity.getLorieView().clearPinchZoomFocus(), CURSOR_SYNC_RELEASE_GRACE_MS);
        }

        private final Handler mGestureListenerHandler = new Handler(msg -> {
            if (msg.what == InputStub.BUTTON_LEFT)
                mInputStrategy.onTap(InputStub.BUTTON_LEFT);
            return true;
        });

        /**
         * Called when the user drags one or more fingers across the touchscreen.
         */
        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
            int pointerCount = e2.getPointerCount();

            // For captured touchpad pointer:
            // Automatic (for touchpad) mode is needed because touchpads ignore screen orientation and report physical X and Y
            if ((e2.getSource() & InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
                    && mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy) {
                float temp;
                int transform = capturedPointerTransformation == CapturedPointerTransformation.AUTO ?
                        mDisplayRotation : capturedPointerTransformation;
                switch (transform) {
                    case CapturedPointerTransformation.CLOCKWISE:
                        temp = distanceX; distanceX = -distanceY; distanceY = temp; break;
                    case CapturedPointerTransformation.COUNTER_CLOCKWISE:
                        temp = distanceX;
                        // noinspection SuspiciousNameCombination
                        distanceX = distanceY; distanceY = -temp; break;
                    case CapturedPointerTransformation.UPSIDE_DOWN:
                        distanceX = -distanceX; distanceY = -distanceY; break;
                    default:
                        break;
                }
                distanceX *= mInjector.capturedPointerSpeedFactor;
                distanceY *= mInjector.capturedPointerSpeedFactor;
            }


            if (pointerCount >= 3 && !mSwipeCompleted) {
                // Note that distance values are reversed. For example, dragging a finger in the
                // direction of increasing Y coordinate (downwards) results in distanceY being
                // negative.
                mTotalMotionY -= distanceY;
                return onSwipe();
            }

            if (pointerCount == 2 && rdSecondFingerPending())
                return true; // maybe a right-click tap: no camera / scroll yet

            if (pointerCount == 2 && mSwipePinchDetector.isSwiping() && rdTwoFingerRotate) {
                // RuneDroid: hold the middle button and move the mouse = rotate the OSRS camera.
                if (mRdRotating ? mRdRotateKeys : rdTwoFingerKeys) {
                    // Arrow keys, like the camera stick: held while the fingers are away from
                    // where they started.
                    if (!mRdRotating) {
                        mRdRotating = true;
                        mRdRotateKeys = true;
                        mRdKeyDx = mRdKeyDy = 0;
                    }
                    mRdKeyDx -= distanceX;
                    mRdKeyDy -= distanceY;
                    rdArrowsFor(mRdKeyDx, mRdKeyDy);
                    mSuppressCursorMovement = true;
                    return true;
                }
                LorieView lv = mActivity.getLorieView();
                if (!mRdRotating) {
                    mRdRotateKeys = false;
                    float mx = Float.NaN, my = Float.NaN;
                    if (e2 != null && e2.getPointerCount() >= 2) {
                        mx = (e2.getX(0) + e2.getX(1)) / 2;
                        my = (e2.getY(0) + e2.getY(1)) / 2;
                    }
                    rdBeginRotate(mx, my);
                    mRdRotating = true;
                }
                rdRotateBy(-distanceX * rdCameraFactor, -distanceY * rdCameraFactor);
                mSuppressCursorMovement = true;
                return true;
            }

            if (pointerCount == 2 && mSwipePinchDetector.isSwiping()) {
                mInputStrategy.onScroll(distanceX, distanceY);

                // Prevent the cursor being moved or flung by the gesture.
                mSuppressCursorMovement = true;
                return true;
            }

            if (pointerCount != 1 || mSuppressCursorMovement)
                return false;

            if (mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy) {
                if (mInjector.scaleTouchpad) {
                    distanceX *= mRenderData.scale.x;
                    distanceY *= mRenderData.scale.y;
                }
                moveCursorByOffset(distanceX, distanceY);
            }
            if (!(mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy) && mIsDragging) {
                // Ensure the cursor follows the user's finger when the user is dragging under
                // direct input mode.
                moveCursorToScreenPoint(e2.getX(), e2.getY());
            }
            return true;
        }

        /**
         * Pans and zooms the local view around the pinch focus. Pan/zoom state is tracked
         * incrementally in Java (mPinchPanLeft/Top/Width/Height) rather than re-derived each call
         * from LorieView's last-reported rect, since onScale() can fire faster than Renderer
         * reports frames back and re-deriving would drop everything but the latest call.
         * fracX/Y come from getInputViewport() (screen-space, layout-stable) rather than mapping
         * through the X11-space transform, which would reintroduce the same staleness.
         * The cursor is left alone here; onScaleEnd() clamps it once instead.
         */
        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            if (rdPinchToWheel) {
                // RuneDroid: pinch = scroll wheel = OSRS camera zoom; the Android view stays put.
                mPinchTracking = false;
                if (rdSecondFingerPending())
                    return true; // second finger hasn't moved: may be a right-click tap, not a pinch
                if (mSwipePinchDetector.isPinching()) {
                    if (!mRdZooming) {
                        // The wheel zooms only over the game world (over the chat or RuneLite's
                        // panel it scrolls those): the cursor goes to the middle of the game first.
                        mRdZooming = true;
                        rdGoToGame(detector.getFocusX(), detector.getFocusY());
                    }
                    // Spreading fingers = zoom in (wheel up), like maps/photos. Lightly smoothed so
                    // finger jitter doesn't produce uneven zoom steps.
                    float d = -(detector.getCurrentSpan() - detector.getPreviousSpan());
                    mRdPinchVel = mRdPinchVel * 0.5f + d * 0.5f;
                    float out = mRdPinchVel * 1.5f * rdPinchSpeed;
                    mInputStrategy.onScroll(0, rdPinchInvert ? -out : out);
                    mSuppressCursorMovement = true;
                }
                return true;
            }

            if (!mSwipePinchDetector.isPinching()) {
                mPinchTracking = false;
                return false;
            }

            LorieView view = mActivity.getLorieView();
            Rect viewport = view.getInputViewport();
            float focusX = detector.getFocusX(), focusY = detector.getFocusY();
            float fracX = viewport.width() > 0 ? (focusX - viewport.left) / (float) viewport.width() : 0.5f;
            float fracY = viewport.height() > 0 ? (focusY - viewport.top) / (float) viewport.height() : 0.5f;

            boolean justStarted = !mPinchTracking;
            if (justStarted) {
                RectF shown = view.getInputSourceRect();
                mPinchPanLeft = shown.left;
                mPinchPanTop = shown.top;
                mPinchWidth = shown.width();
                mPinchHeight = shown.height();
                mPinchLastFracX = fracX;
                mPinchLastFracY = fracY;
                mPinchTracking = true;
            }

            // The source point that was at mPinchLastFracX/Y a moment ago, under the pan/zoom
            // state as of that moment - this is what gets carried along to the current focus.
            float anchorX = mPinchPanLeft + mPinchLastFracX * mPinchWidth;
            float anchorY = mPinchPanTop + mPinchLastFracY * mPinchHeight;

            int zoomPercent = view.adjustRendererZoomByFactor(justStarted ? 1f : detector.getScaleFactor());
            mPinchWidth = mRenderData.screenWidth * 100f / zoomPercent;
            mPinchHeight = mRenderData.screenHeight * 100f / zoomPercent;
            mPinchPanLeft = MathUtils.clamp(anchorX - fracX * mPinchWidth, 0, mRenderData.screenWidth - mPinchWidth);
            mPinchPanTop = MathUtils.clamp(anchorY - fracY * mPinchHeight, 0, mRenderData.screenHeight - mPinchHeight);
            mPinchLastFracX = fracX;
            mPinchLastFracY = fracY;

            view.setPinchZoomFocus(anchorX, anchorY, fracX, fracY);

            mSuppressCursorMovement = true;
            return true;
        }

        /** Called when the user starts to zoom. Always accepts so onScale() can decide. */
        @Override
        public boolean onScaleBegin(ScaleGestureDetector detector) {
            mRdPinchVel = 0;
            return true;
        }

        /** Called when the user is done zooming. Resumes normal cursor-following pan. */
        @Override
        public void onScaleEnd(ScaleGestureDetector detector) {
            boolean hadPinch = mPinchTracking;
            mPinchTracking = false;
            if (!hadPinch) {
                // The gesture never got classified as a pinch (e.g. it was a swipe), so
                // mPinchPanLeft/Top/Width/Height hold stale data from an earlier pinch (or are
                // still zero) - nothing was ever set up to correct here.
                return;
            }

            LorieView view = mActivity.getLorieView();
            RectF shown = view.getInputSourceRect();
            float marginX = shown.width() * PAN_EDGE_FRACTION;
            float marginY = shown.height() * PAN_EDGE_FRACTION;
            PointF cursor = view.getRealCursorPosition();
            float clampedX = MathUtils.clamp(cursor.x, shown.left + marginX, shown.right - marginX);
            float clampedY = MathUtils.clamp(cursor.y, shown.top + marginY, shown.bottom - marginY);
            boolean moved = clampedX != cursor.x || clampedY != cursor.y;

            if (!moved) {
                view.clearPinchZoomFocus();
                return;
            }

            // Keep the anchor pinned until the X server confirms the correction took effect.
            mInjector.sendCursorMove(clampedX, clampedY, false);
            int serial = ++mNextCursorSyncSerial;
            mPendingCursorSyncSerial = serial;
            mGestureListenerHandler.removeCallbacks(mCursorSyncTimeout);
            mGestureListenerHandler.postDelayed(mCursorSyncTimeout, CURSOR_SYNC_TIMEOUT_MS);
            view.sendSync(serial);
        }

        /** Called whenever a gesture starts. Always accepts the gesture so it isn't ignored. */
        @Override
        public boolean onDown(MotionEvent e) {
            return true;
        }

        /**
         * Called when the user taps the screen with one or more fingers.
         */
        @Override
        public void onTap(int pointerCount, float x, float y) {
            int button = mouseButtonFromPointerCount(pointerCount);
            if (button == InputStub.BUTTON_UNDEFINED)
                return;
            if (button == InputStub.BUTTON_LEFT && mRdInstantPressed)
                return; // already clicked on touch-down
            if (pointerCount == 2 && mRdSecondTapUsed)
                return; // the second-finger tap already right-clicked

            if (button == InputStub.BUTTON_LEFT && rdNextTapRight) {
                rdNextTapRight = false;
                button = InputStub.BUTTON_RIGHT;
                Runnable r = rdOnNextTapRightUsed;
                if (r != null) mActivity.runOnUiThread(r);
                if (!(mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)) {
                    if (screenPointLiesOutsideImageBoundary(x, y))
                        return;
                    moveCursorToScreenPoint(x, y);
                }
                mInputStrategy.onTap(button); // no tap-to-move delay for a right click
                return;
            }

            if (!(mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)) {
                if (screenPointLiesOutsideImageBoundary(x, y))
                    return;

                moveCursorToScreenPoint(x, y);
            }

            if (button != InputStub.BUTTON_LEFT || !(mInjector.tapToMove && mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy))
                mInputStrategy.onTap(button);
            else
                mGestureListenerHandler.sendEmptyMessageDelayed(InputStub.BUTTON_LEFT, ViewConfiguration.getDoubleTapTimeout());
        }

        private float mLastFocusX;
        private float mLastFocusY;
        @Override
        public boolean onDoubleTapEvent(MotionEvent e) {
            if (e.getPointerCount() == 1) {
                switch(e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (mInjector.tapToMove && mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy) {
                            mGestureListenerHandler.removeMessages(InputStub.BUTTON_LEFT);
                            if (mInputStrategy.onPressAndHold(InputStub.BUTTON_LEFT, true))
                                mIsDragging = true;
                        }
                        break;
                    case MotionEvent.ACTION_MOVE:
                        onScroll(null, e, mLastFocusX - e.getX(), mLastFocusY - e.getY());
                        break;
                }

                mLastFocusX = e.getX();
                mLastFocusY = e.getY();
            }

            return true;
        }

        /** Called when a long-press is triggered for one or more fingers. */
        @Override
        public void onLongPress(int pointerCount, float x, float y) {
            int button = mouseButtonFromPointerCount(pointerCount);
            if (button == InputStub.BUTTON_UNDEFINED) {
                return;
            }

            if (pointerCount == 1 && mRdInstantPressed)
                return; // left button is already down (instant click); a long-press is just a hold
            if (pointerCount == 2 && mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)
                return; // cursor mode: a still second finger right-clicks when it lifts

            // RuneDroid: one-finger long-press opens the right-click menu, like the OSRS mobile app.
            boolean trackpad = mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy;
            int rdMode = rdLongPressRightMode;
            if (pointerCount == 1 && (rdMode == 2 || (rdMode == 1 && !trackpad))) {
                if (!trackpad) {
                    if (screenPointLiesOutsideImageBoundary(x, y))
                        return;
                    moveCursorToScreenPoint(x, y);
                }
                mInputStrategy.onTap(InputStub.BUTTON_RIGHT);
                mActivity.getLorieView().performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                if (rdMenuSlide && !trackpad) {
                    mRdMenuSlide = true; // the rest of this touch can pick from the menu
                    mRdMenuMoved = false;
                    mRdMenuX = x;
                    mRdMenuY = y;
                } else {
                    mRdSwallowUntilUp = true;
                }
                return;
            }

            if (!(mInputStrategy instanceof InputStrategyInterface.TrackpadInputStrategy)) {
                if (screenPointLiesOutsideImageBoundary(x, y))
                    return;
                moveCursorToScreenPoint(x, y);
            }

            if (mInputStrategy.onPressAndHold(button, false))
                mIsDragging = true;
        }

        /** Maps the number of fingers in a tap or long-press gesture to a mouse-button. */
        private int mouseButtonFromPointerCount(int pointerCount) {
            switch (pointerCount) {
                case 1:
                    return InputStub.BUTTON_LEFT;
                case 2:
                    return InputStub.BUTTON_RIGHT;
                case 3:
                    return InputStub.BUTTON_MIDDLE;
                default:
                    return InputStub.BUTTON_UNDEFINED;
            }
        }

        /** Determines whether the given screen point lies outside the desktop image. */
    }

    /**
     * It is a copy of {@link android.view.KeyEvent#isMediaSessionKey} to be used on Android 30 and below.
     * Returns whether this key will be sent to the
     * {@link android.media.session.MediaSession.Callback} if not handled.
     */
    public static boolean isMediaSessionKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_RECORD:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                return true;
        }
        return false;
    }

    public boolean sendKeyEvent(KeyEvent e) {
        if (ignoreGamepadEvents && (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)))
            return true;

        int k = e.getKeyCode();

        if (!mActivity.getLorieView().connected()) {
            if (e.getKeyCode() == KEYCODE_BACK)
                mActivity.finish();

            return false;
        }

        if (e.getDeviceId() >= 0)
            mInjector.releaseStuckModifiers(e.getMetaState());

        if (isMediaSessionKey(k)) {
            if (mediaKeysAction == noAction)
                return false;

            mediaKeysAction.accept(k, e.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }

        if (k == KEYCODE_VOLUME_DOWN) {
            if (volumeDownAction == noAction)
                return false;

            volumeDownAction.accept(k, e.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }

        if (k == KEYCODE_VOLUME_UP) {
            if (volumeUpAction == noAction)
                return false;

            volumeUpAction.accept(k, e.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }

        // RuneDroid: Android turns a mouse's side buttons into Back / Forward keys; they do what
        // Settings → Mouse say instead (Space and Shift unless changed).
        if ((k == KEYCODE_BACK || k == KeyEvent.KEYCODE_FORWARD)
                && (e.isFromSource(InputDevice.SOURCE_MOUSE) || e.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE))) {
            if (e.getRepeatCount() != 0) // ignore auto-repeat
                return true;
            if (e.getAction() == KeyEvent.ACTION_UP || e.getAction() == KeyEvent.ACTION_DOWN)
                rdMouseSideButton(k == KEYCODE_BACK ? rdMouseBack : rdMouseForward, e.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }

        if (k == KEYCODE_BACK) {

            if (e.getScanCode() == KEY_BACK && e.getDevice().getKeyboardType() != KEYBOARD_TYPE_ALPHABETIC || e.getScanCode() == 0) {
                backButtonAction.accept(k, e.getAction() == KeyEvent.ACTION_DOWN);
                return true;
            }
        }

        return mInjector.sendKeyEvent(e);
    }

    private class HardwareMouseListener {
        private int savedBS = 0;
        private int currentBS = 0;

        boolean isMouseButtonChanged(int mask) {
            return (savedBS & mask) != (currentBS & mask);
        }

        boolean mouseButtonDown(int mask) {
            return ((currentBS & mask) != 0);
        }

        private final int[][] buttons = {
                {MotionEvent.BUTTON_PRIMARY, InputStub.BUTTON_LEFT},
                {MotionEvent.BUTTON_TERTIARY, InputStub.BUTTON_MIDDLE},
                {MotionEvent.BUTTON_SECONDARY, InputStub.BUTTON_RIGHT}
        };

        /** @noinspection ReassignedVariable, SuspiciousNameCombination*/
        @SuppressLint("ClickableViewAccessibility")
        boolean onTouch(View v, MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_SCROLL) {
                sendScrollEvent(e);
                return true;
            }

            if (!hasPointerCapture(v)) {
                mRenderData.mapScreenPoint(e.getX(), e.getY(), mappedPoint);
                if (mRenderData.setCursorPosition(mappedPoint[0], mappedPoint[1]))
                    mInjector.sendCursorMove(mappedPoint[0], mappedPoint[1], false);
            } else if (e.getAction() == MotionEvent.ACTION_MOVE && e.getPointerCount() == 1) {
                boolean axis_relative_x = e.getDevice().getMotionRange(MotionEvent.AXIS_RELATIVE_X) != null;
                boolean mouse_relative = (e.getSource() & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE;
                if (axis_relative_x || mouse_relative) {
                    int axisX = axis_relative_x ? MotionEvent.AXIS_RELATIVE_X : MotionEvent.AXIS_X;
                    int axisY = axis_relative_x ? MotionEvent.AXIS_RELATIVE_Y : MotionEvent.AXIS_Y;
                    float x = e.getAxisValue(axisX);
                    float y = e.getAxisValue(axisY);
                    for (int h = 0; h < e.getHistorySize(); h++) {
                        x += e.getHistoricalAxisValue(axisX, h);
                        y += e.getHistoricalAxisValue(axisY, h);
                    }
                    float temp;

                    switch (capturedPointerTransformation) {
                        case CapturedPointerTransformation.CLOCKWISE:
                            temp = x; x = -y; y = temp; break;
                        case CapturedPointerTransformation.COUNTER_CLOCKWISE:
                            temp = x; x = y; y = -temp; break;
                        case CapturedPointerTransformation.UPSIDE_DOWN:
                            x = -x; y = -y; break;
                        default:
                            break;
                    }

                    x *= mInjector.capturedPointerSpeedFactor * mMetrics.density;
                    y *= mInjector.capturedPointerSpeedFactor * mMetrics.density;

                    mInjector.sendCursorMove(x, y, true);
                    if (axis_relative_x && mTouchpadHandler != null)
                        mTouchpadHandler.mTapDetector.onTouchEvent(e);
                }
            }

            currentBS = e.getButtonState();
            for (int[] button: buttons)
                if (isMouseButtonChanged(button[0]))
                    mInjector.sendMouseEvent(null, button[1], mouseButtonDown(button[0]), true);
            savedBS = currentBS;
            return true;
        }
    }

    private class StylusListener {
        private float x = 0, y = 0, pressure = 0, tilt = 0, orientation = 0;
        private int buttons = 0;

        private int convertOrientation(float value) {
            int newValue = (int) (((value * 180 / Math.PI) + 360) % 360);
            if (newValue > 180)
                newValue = (newValue - 360) % 360;
            return newValue;
        }

        private boolean hasButton(MotionEvent e, int button) {
            return (e.getButtonState() & button) == button;
        }

        int extractButtons(MotionEvent e) {
            if (rdStylusMouse) {
                // RuneDroid: the pen is a mouse. Touching = left button; the pen's button = right
                // (touching or hovering); its second button = middle.
                if (hasButton(e, MotionEvent.BUTTON_STYLUS_PRIMARY)) return (1 << 2);
                if (hasButton(e, MotionEvent.BUTTON_STYLUS_SECONDARY)) return (1 << 1);
                return e.getPressure() > 0 ? 1 : 0;
            }
            if (mInjector.stylusButtonContactModifierMode) {
                if (e.getPressure() > 0) {
                    if (hasButton(e, MotionEvent.BUTTON_STYLUS_SECONDARY))
                        return (1 << 1);
                    if (hasButton(e, MotionEvent.BUTTON_STYLUS_PRIMARY))
                        return (1 << 2);
                    else
                        return mStylusInputHelperMode;
                } else return 0;
            } else {
                int buttons = 0;
                if (e.getPressure() > 0)
                    buttons = mStylusInputHelperMode;
                if (hasButton(e, MotionEvent.BUTTON_STYLUS_SECONDARY))
                    buttons |= (1 << 1);
                if (hasButton(e, MotionEvent.BUTTON_STYLUS_PRIMARY))
                    buttons |= (1 << 2);

                return buttons;
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        boolean onTouch(MotionEvent e) {
            int action = e.getAction();
            int tiltX = 0, tiltY = 0;
            int newButtons = extractButtons(e);
            float newX = e.getX(e.getActionIndex()), newY = e.getY(e.getActionIndex());
            InputDevice dev = e.getDevice();
            InputDevice.MotionRange rangeX = dev.getMotionRange(MotionEvent.AXIS_X);
            InputDevice.MotionRange rangeY = dev.getMotionRange(MotionEvent.AXIS_Y);
            boolean hasTilt = e.getDevice().getMotionRange(MotionEvent.AXIS_TILT) != null;
            boolean hasOrientation = e.getDevice().getMotionRange(MotionEvent.AXIS_ORIENTATION) != null;

            if (hasPointerCapture(mActivity.getLorieView()) &&
                    isExternal(dev) && rangeX != null && rangeY != null) {
                newX *= (float) mMetrics.widthPixels / rangeX.getMax();
                newY *= (float) mMetrics.heightPixels / rangeY.getMax();
            }
            mRenderData.mapScreenPoint(newX, newY, mappedPoint);
            newX = mappedPoint[0];
            newY = mappedPoint[1];

            if (x == newX && y == newY && pressure == e.getPressure() && tilt == e.getAxisValue(MotionEvent.AXIS_TILT) &&
                    orientation == e.getAxisValue(MotionEvent.AXIS_ORIENTATION) && buttons == newButtons)
                return true;

            if (hasTilt && hasOrientation) {
                orientation = e.getAxisValue(MotionEvent.AXIS_ORIENTATION);
                tilt = e.getAxisValue(MotionEvent.AXIS_TILT);
                tiltX = (int) Math.round((float) Math.asin(-Math.sin(orientation) * Math.sin(tilt)) * 63.5 - 0.5);
                tiltY = (int) Math.round((float) Math.asin( Math.cos(orientation) * Math.sin(tilt)) * 63.5 - 0.5);
            }

            mInjector.sendStylusEvent(
                    x = newX,
                    y = newY,
                    (int) ((pressure = e.getPressure()) * 65535),
                    tiltX,
                    tiltY,
                    convertOrientation(orientation),
                    buttons = newButtons,
                    e.getToolType(e.getActionIndex()) == MotionEvent.TOOL_TYPE_ERASER,
                    mInjector.stylusIsMouse || rdStylusMouse);

            return true;
        }
    }

    /** @noinspection NullableProblems*/
    private class DexListener extends GestureDetector.SimpleOnGestureListener {
        private final GestureDetector mScroller;
        private int savedBS = 0;
        private int currentBS = 0;
        private boolean onTap = false;
        private boolean mIsDragging = false;
        private boolean mIsScrolling = false;
        DexListener(Context ctx) {
            mScroller = new GestureDetector(ctx, this, null, false);
        }
        private final Handler handler = new Handler();
        private final Runnable mouseDownRunnable = () -> mInjector.sendMouseEvent(mRenderData.getCursorPosition(), InputStub.BUTTON_LEFT, true, false);

        private final int[][] buttons = {
                {MotionEvent.BUTTON_PRIMARY, InputStub.BUTTON_LEFT},
                {MotionEvent.BUTTON_TERTIARY, InputStub.BUTTON_MIDDLE},
                {MotionEvent.BUTTON_SECONDARY, InputStub.BUTTON_RIGHT}
        };

        boolean isMouseButtonChanged(int mask) {
            return (savedBS & mask) != (currentBS & mask);
        }

        boolean mouseButtonDown(int mask) {
            return ((currentBS & mask) != 0);
        }

        boolean checkButtons(MotionEvent e) {
            boolean isHandled = false;
            currentBS = e.getButtonState();
            for (int[] button: buttons) {
                if (isMouseButtonChanged(button[0])) {
                    mInjector.sendMouseEvent(mRenderData.getCursorPosition(), button[1], mouseButtonDown(button[0]), false);
                    isHandled = true;
                }
            }
            savedBS = currentBS;
            return isHandled;
        }

        private boolean hasFlags(MotionEvent e, int flags) {
            return (e.getFlags() & flags) == flags;
        }

        @SuppressLint({"WrongConstant", "InlinedApi"})
        private boolean isScrollingEvent(MotionEvent e) {
            return hasFlags(e, 0x14000000) || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE);
        }

        boolean onTouch(@SuppressWarnings("unused") View v, MotionEvent e) {
            boolean isButtonHandled;
            switch(e.getActionMasked()) {
                case MotionEvent.ACTION_BUTTON_PRESS:
                case MotionEvent.ACTION_BUTTON_RELEASE:
                    mScroller.onGenericMotionEvent(e);
                    handler.removeCallbacks(mouseDownRunnable);
                    onTap = e.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS;
                    mIsDragging = false;

                    checkButtons(e);
                    return true;
                case MotionEvent.ACTION_HOVER_MOVE: {
                    mRenderData.mapScreenPoint(e.getX(), e.getY(), mappedPoint);
                    if (mRenderData.setCursorPosition(mappedPoint[0], mappedPoint[1]))
                        mInjector.sendCursorMove(mappedPoint[0], mappedPoint[1], false);
                    return true;
                }
                case MotionEvent.ACTION_DOWN:
                    isButtonHandled = checkButtons(e);
                    if (isScrollingEvent(e)) {
                        mIsScrolling = true;
                        mScroller.onTouchEvent(e);
                    } else if (hasFlags(e, 0x4000000)) {
                        mIsDragging = true;
                        handler.postDelayed(mouseDownRunnable, 0);
                    } else if (!isButtonHandled) {
                        onTap = true;
                        mInjector.sendMouseEvent(mRenderData.getCursorPosition(), InputStub.BUTTON_LEFT, true, false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    isButtonHandled = checkButtons(e);
                    if (isScrollingEvent(e)) {
                        mScroller.onTouchEvent(e);
                        mIsScrolling = false;
                    }
                    else if (hasFlags(e, 0x4000000)) {
                        mInjector.sendMouseEvent(mRenderData.getCursorPosition(), InputStub.BUTTON_LEFT, false, false);
                        mIsDragging = false;
                    } else if (!isButtonHandled && onTap) {
                        mInjector.sendMouseEvent(mRenderData.getCursorPosition(), InputStub.BUTTON_LEFT, false, false);
                        onTap = false;
                    }

                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (mIsScrolling && isScrollingEvent(e))
                        mScroller.onTouchEvent(e);
                    else if ((mIsDragging && hasFlags(e, 0x4000000)) || onTap) {
                        mRenderData.mapScreenPoint(e.getX(), e.getY(), mappedPoint);
                        if (mRenderData.setCursorPosition(mappedPoint[0], mappedPoint[1]))
                            mInjector.sendCursorMove(mappedPoint[0], mappedPoint[1], false);
                    }
                    return true;
                case MotionEvent.ACTION_HOVER_EXIT: // when the user removes their hand from the trackpad, all states should be reset
                case MotionEvent.ACTION_CANCEL:
                    onTap = false;
                    mIsScrolling = false;
                    mIsDragging = false;
                    return true;
            }
            return false;
        }

        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
            mInjector.sendMouseWheelEvent(distanceX, distanceY);
            return true;
        }

        @Override
        public boolean onDoubleTapEvent(MotionEvent e) {
            onSingleTapConfirmed(e);
            onSingleTapConfirmed(e);
            return true;
        }

        @Override
        public boolean onSingleTapConfirmed(MotionEvent e) {
            mInjector.sendMouseEvent(mRenderData.getCursorPosition(), InputStub.BUTTON_LEFT, true, false);
            mInjector.sendMouseEvent(mRenderData.getCursorPosition(), InputStub.BUTTON_LEFT, false, false);
            return true;
        }
    }
}
