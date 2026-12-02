package dev.runedroid;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import com.termux.x11.LorieView;

/**
 * Camera joystick: a stone circle split into four sections (up, right, down, left) around a
 * square dead zone in the middle. The section under your thumb holds that arrow key; right next
 * to a dividing line both neighbours are held (a diagonal). Letting go releases them. It never
 * touches the mouse. Same as holding the arrow keys yourself.
 */
final class CameraStick extends View {
    // Order: left, right, up, down (same order as the "held" flags).
    private static final int[] KEYS = {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN};
    /** Near a dividing line (within this share of the distance) both sections count: diagonal. */
    private static final float DIAGONAL_BAND = 0.25f;

    private final LorieView lorie;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();
    private final boolean[] held = new boolean[4];
    private final boolean haptics;
    private final float deadZone; // half the centre square, as a share of the radius
    private float touchX, touchY; // offset from the centre, px
    private boolean touching;

    CameraStick(Context ctx, LorieView lorie, boolean haptics, int deadZonePercent) {
        super(ctx);
        this.lorie = lorie;
        this.haptics = haptics;
        this.deadZone = Math.max(0.12f, Math.min(0.6f, deadZonePercent / 100f));
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float px = Math.max(1f, getResources().getDisplayMetrics().density * 1.5f); // one "game pixel"
        float r = Math.min(cx, cy) - px;
        float s = r * deadZone;
        p.setStyle(Paint.Style.FILL);

        // No rim: the four sections are the joystick, with thin gaps between them.
        float ri = r;
        oval.set(cx - ri, cy - ri, cx + ri, cy + ri);

        // Drawn on their own layer, so the gaps cut below only cut the joystick.
        int layer = c.saveLayer(0, 0, getWidth(), getHeight(), null);
        // The four sections: up (225°..315°), right, down, left. Android angles: 0° = right, clockwise.
        int[] sectionKey = {2, 1, 3, 0};
        float[][] corners = {{-s, -s, s, -s}, {s, -s, s, s}, {s, s, -s, s}, {-s, s, -s, -s}};
        float[] endAngle = {315, 45, 135, 225};
        for (int i = 0; i < 4; i++) {
            float[] k = corners[i];
            path.reset();
            path.moveTo(cx + k[0], cy + k[1]);
            path.lineTo(cx + k[2], cy + k[3]);
            double a = Math.toRadians(endAngle[i]);
            path.lineTo(cx + (float) Math.cos(a) * ri, cy + (float) Math.sin(a) * ri);
            path.arcTo(oval, endAngle[i], -90);
            path.close();
            boolean on = held[sectionKey[i]];
            p.setStyle(Paint.Style.FILL);
            p.setShader(new android.graphics.RadialGradient(cx, cy - ri * 0.4f, ri * 1.4f,
                    OsrsStyle.shade(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, 0.1f),
                    OsrsStyle.shade(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, -0.08f), android.graphics.Shader.TileMode.CLAMP));
            c.drawPath(path, p);
            p.setShader(null);
        }

        // Thin gaps from the square's corners out to the edge (cut out, so the game shows through).
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(px * 1.2f);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        float d = (float) (ri / Math.sqrt(2));
        c.drawLine(cx - s, cy - s, cx - d, cy - d, p);
        c.drawLine(cx + s, cy - s, cx + d, cy - d, p);
        c.drawLine(cx + s, cy + s, cx + d, cy + d, p);
        c.drawLine(cx - s, cy + s, cx - d, cy + d, p);
        p.setXfermode(null);
        c.restoreToCount(layer);

        // The dead zone: a darker rounded square in the middle.
        p.setStyle(Paint.Style.FILL);
        p.setColor(OsrsStyle.CARD);
        float g = px * 0.8f, rr = px * 2f;
        c.drawRoundRect(cx - s + g, cy - s + g, cx + s - g, cy + s - g, rr, rr, p);

        // A small arrow in each section.
        float mid = (s + ri) / 2f, t = Math.max(3 * px, (ri - s) * 0.18f);
        arrow(c, cx, cy - mid, 0, -1, t, held[2]);
        arrow(c, cx + mid, cy, 1, 0, t, held[1]);
        arrow(c, cx, cy + mid, 0, 1, t, held[3]);
        arrow(c, cx - mid, cy, -1, 0, t, held[0]);

        // Where your thumb is.
        if (touching) {
            float len = (float) Math.hypot(touchX, touchY), max = ri - t;
            float tx = len > max ? touchX / len * max : touchX, ty = len > max ? touchY / len * max : touchY;
            p.setColor(0x66000000);
            c.drawCircle(cx + tx, cy + ty, t * 1.3f, p);
            p.setColor(0xAAFFE9B5);
            c.drawCircle(cx + tx, cy + ty, t * 0.9f, p);
        }
    }

    /** A little triangle pointing (dx, dy): gold, brighter while that way is held. */
    private void arrow(Canvas c, float x, float y, int dx, int dy, float t, boolean on) {
        path.reset();
        float px = -dy, py = dx; // perpendicular
        path.moveTo(x + dx * t, y + dy * t);
        path.lineTo(x - dx * t * 0.6f + px * t, y - dy * t * 0.6f + py * t);
        path.lineTo(x - dx * t * 0.6f - px * t, y - dy * t * 0.6f - py * t);
        path.close();
        p.setStyle(Paint.Style.FILL);
        float sh = Math.max(1f, getResources().getDisplayMetrics().density * 1.2f);
        c.save();
        c.translate(sh, sh);
        p.setColor(0xFF000000);
        c.drawPath(path, p);
        c.restore();
        p.setColor(on ? OsrsStyle.YELLOW : OsrsStyle.ORANGE);
        c.drawPath(path, p);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE: {
                touching = true;
                touchX = e.getX() - cx;
                touchY = e.getY() - cy;
                float s = r * deadZone;
                float ax = Math.abs(touchX), ay = Math.abs(touchY);
                boolean[] want = new boolean[4];
                if (ax > s || ay > s) { // outside the square: which section(s)?
                    boolean diagonal = Math.abs(ax - ay) < DIAGONAL_BAND * Math.max(ax, ay);
                    boolean horizontal = ax >= ay || diagonal, vertical = ay >= ax || diagonal;
                    if (horizontal) { want[0] = touchX < 0; want[1] = touchX > 0; }
                    if (vertical) { want[2] = touchY < 0; want[3] = touchY > 0; }
                }
                update(want);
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
        touchX = touchY = 0;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseAll();
        super.onDetachedFromWindow();
    }
}
