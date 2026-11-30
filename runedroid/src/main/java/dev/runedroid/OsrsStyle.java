package dev.runedroid;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.res.ResourcesCompat;

/**
 * The Old School look for things drawn in code (on-screen buttons, keyboard, joystick):
 * dark stone with a black edge and a bevel, pixel font with a hard black shadow.
 * Drawn from scratch; no Jagex artwork.
 */
final class OsrsStyle {
    static final int STONE = 0xFF3E3529;
    static final int STONE_PRESSED = 0xFF2B241C;
    static final int EDGE = 0xFF0E0C0A;
    static final int HI = 0xFF6B604F;
    static final int LO = 0xFF1E1A15;
    static final int ACTIVE = 0xFF7A2A1A; // like a selected side-panel tab
    static final int YELLOW = 0xFFFFFF00;
    static final int ORANGE = 0xFFFF981F;
    static final int TEXT = 0xFFFFE9B5;

    private static Typeface font, digits;

    private OsrsStyle() {}

    static Typeface font(Context c) {
        if (font == null) {
            try {
                font = ResourcesCompat.getFont(c, R.font.rd_pixel);
            } catch (Exception e) {
                font = Typeface.DEFAULT_BOLD;
            }
        }
        return font;
    }

    /** Pixel digits that can't be mistaken for letters (the main pixel font's 5 looks like S). */
    static Typeface digits(Context c) {
        if (digits == null) {
            try {
                digits = ResourcesCompat.getFont(c, R.font.rd_digits);
            } catch (Exception e) {
                digits = Typeface.DEFAULT_BOLD;
            }
        }
        return digits;
    }

    static boolean isDigit(CharSequence s) {
        return s.length() == 1 && Character.isDigit(s.charAt(0));
    }

    /** Pixel font + hard drop shadow, the way game text looks. */
    static void text(TextView t, int color) {
        Context c = t.getContext();
        t.setTypeface(font(c));
        t.setTextColor(color);
        float d = c.getResources().getDisplayMetrics().density;
        t.setShadowLayer(0.01f, d, d, 0xFF000000);
    }

    /** Stone with a black edge and bevel. Oval for the round buttons (like the minimap orbs). */
    static final class Bevel extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final boolean oval;
        private final float px; // one "game pixel" on screen
        private int fill = STONE;
        private boolean sunken;
        private int alpha = 255;

        Bevel(Context c, boolean oval) {
            this.oval = oval;
            this.px = Math.max(1f, c.getResources().getDisplayMetrics().density * 1.5f);
        }

        void set(int fill, boolean sunken) {
            if (this.fill == fill && this.sunken == sunken) return;
            this.fill = fill;
            this.sunken = sunken;
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas c) {
            r.set(getBounds());
            if (r.width() <= 0 || r.height() <= 0) return;
            p.setAlpha(alpha);
            p.setShader(null);
            shape(c, EDGE);
            r.inset(px, px);
            int a = sunken ? LO : HI, b = sunken ? HI : LO;
            p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    new int[]{a, a, b, b}, new float[]{0f, 0.45f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            shape(c, 0xFFFFFFFF);
            p.setShader(null);
            r.inset(px, px);
            shape(c, fill);
        }

        private void shape(Canvas c, int color) {
            p.setColor(color);
            p.setAlpha(alpha * Color.alpha(color) / 255);
            if (oval) c.drawOval(r, p);
            else c.drawRoundRect(r, px, px, p);
        }

        @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * A chunky 3D keycap: a darker body with the lighter top face sitting on it. The face
     * sinks when pressed. Our own take on a themed mechanical keyboard.
     */
    static final class Keycap extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final float d;
        private final int face, side;
        private int onFace, onSide;
        private boolean pressed, latched;

        Keycap(float density, int face, int side) {
            this.d = density;
            this.face = face;
            this.side = side;
        }

        void setPressed(boolean pressed) {
            if (this.pressed != pressed) { this.pressed = pressed; invalidateSelf(); }
        }

        void setLatched(boolean on, int onFace, int onSide) {
            this.latched = on;
            this.onFace = onFace;
            this.onSide = onSide;
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas c) {
            int f = latched ? onFace : face, s = latched ? onSide : side;
            boolean down = pressed || latched;
            r.set(getBounds());
            r.inset(1.5f * d, 1.5f * d);
            if (r.width() <= 0 || r.height() <= 0) return;
            p.setShader(null);
            p.setColor(0xFF120905); // gap / outline
            c.drawRoundRect(r, 5 * d, 5 * d, p);
            r.inset(d, d);
            p.setColor(s); // keycap sides
            c.drawRoundRect(r, 4.5f * d, 4.5f * d, p);
            // the top face: inset from the sides, higher up when not pressed
            float top = r.top + (down ? 2.5f : 1f) * d, bottom = r.bottom - (down ? 2f : 4.5f) * d;
            r.set(r.left + 2.5f * d, top, r.right - 2.5f * d, bottom);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, lighten(f, down ? 0.06f : 0.16f), f, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, 3.5f * d, 3.5f * d, p);
            p.setShader(null);
            p.setColor(lighten(f, 0.3f)); // a thin highlight along the top edge
            p.setAlpha(down ? 60 : 140);
            c.drawRect(r.left + 3 * d, r.top + 0.5f * d, r.right - 3 * d, r.top + 1.5f * d, p);
            p.setAlpha(255);
        }

        private static int lighten(int c, float t) {
            int a = c >>> 24, rr = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            rr += (int) ((255 - rr) * t);
            g += (int) ((255 - g) * t);
            b += (int) ((255 - b) * t);
            return (a << 24) | (rr << 16) | (g << 8) | b;
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class Color {
        static int alpha(int c) { return c >>> 24; }
    }
}
