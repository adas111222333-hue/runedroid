package dev.runedroid;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import com.termux.x11.LorieView;

/**
 * Camera joystick: a thumb circle like the movement stick in Android games. Pushing it holds the
 * arrow keys for that direction (diagonals hold two), letting go releases them. It never touches
 * the mouse, so the cursor stays where it is. Same as holding the arrow keys yourself.
 */
final class CameraStick extends View {
    /** Each direction: which key, and the stick position along its axis that presses it. */
    private static final int[] KEYS = {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN};
    /** How far (0..1 of the radius) the knob must go before a key is pressed. */
    private static final float DEAD_ZONE = 0.35f;

    private final LorieView lorie;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean[] held = new boolean[4];
    private float knobX, knobY; // offset from the centre, px
    private boolean touching;
    private final boolean haptics;

    CameraStick(Context ctx, LorieView lorie, boolean haptics) {
        super(ctx);
        this.lorie = lorie;
        this.haptics = haptics;
        ring.setColor(0x66000000);
        knob.setColor(0xCCFFFFFF);
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy);
        ring.setStyle(Paint.Style.FILL);
        ring.setColor(0x55000000);
        c.drawCircle(cx, cy, r - 2, ring);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(2f, r / 30f));
        ring.setColor(0xAAFFFFFF);
        c.drawCircle(cx, cy, r - ring.getStrokeWidth(), ring);
        knob.setAlpha(touching ? 230 : 160);
        c.drawCircle(cx + knobX, cy + knobY, r * 0.38f, knob);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE: {
                touching = true;
                float dx = e.getX() - cx, dy = e.getY() - cy;
                float len = (float) Math.hypot(dx, dy), max = r * 0.62f;
                if (len > max) { // the knob stays on the ring when the thumb goes past it
                    dx = dx / len * max;
                    dy = dy / len * max;
                }
                knobX = dx;
                knobY = dy;
                float nx = dx / max, ny = dy / max;
                update(new boolean[]{nx < -DEAD_ZONE, nx > DEAD_ZONE, ny < -DEAD_ZONE, ny > DEAD_ZONE});
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
        }
        return true;
    }

    /** Presses / releases keys so exactly the wanted directions are held. */
    private void update(boolean[] want) {
        boolean changed = false;
        for (int i = 0; i < 4; i++) {
            if (want[i] == held[i]) continue;
            held[i] = want[i];
            lorie.sendKeyEvent(0, KEYS[i], want[i]);
            changed |= want[i];
        }
        if (changed && haptics) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    /** Lets go of everything (finger up, game window paused or the overlay rebuilt). */
    void releaseAll() {
        update(new boolean[4]);
        touching = false;
        knobX = knobY = 0;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseAll();
        super.onDetachedFromWindow();
    }
}
