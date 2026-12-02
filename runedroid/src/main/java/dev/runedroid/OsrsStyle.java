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
 * The Old School look for things drawn in code (on-screen buttons, keyboard, joystick, panels):
 * warm dark browns, Old School red for "on", pixel font with a hard black shadow. Clean shapes:
 * soft rounded corners and a gentle top light, no outlines or bevel lines.
 * Drawn from scratch; no Jagex artwork.
 */
final class OsrsStyle {
    static final int STONE = 0xFF3A3027;          // a button / tile
    static final int STONE_PRESSED = 0xFF2A221B;
    static final int CARD = 0xFF231C16;           // a panel behind tiles
    static final int EDGE = 0xFF0E0C0A;
    static final int HI = 0xFF6B604F;
    static final int LO = 0xFF1E1A15;
    static final int ACTIVE = 0xFF8E3020; // like a selected side-panel tab
    static final int YELLOW = 0xFFFFFF00;
    static final int ORANGE = 0xFFFF981F;
    static final int TEXT = 0xFFFFE9B5;
    static final int DIM = 0xFFB5A27A;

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

    /** A soft rounded tile (or a circle, for the round buttons) with a gentle light from above.
     *  Darker while pressed. No outline. */
    static final class Bevel extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final boolean oval;
        private float radius;
        private int fill = STONE;
        private boolean sunken, pressed;
        private int alpha = 255;

        Bevel(Context c, boolean oval) {
            this.oval = oval;
            this.radius = 12 * c.getResources().getDisplayMetrics().density;
        }

        /** Corner radius in pixels. */
        Bevel radius(float px) {
            radius = px;
            invalidateSelf();
            return this;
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
            int base = pressed ? shade(fill, -0.22f) : sunken && fill == STONE ? STONE_PRESSED : fill;
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom,
                    shade(base, pressed ? 0.02f : 0.09f), shade(base, -0.05f), Shader.TileMode.CLAMP));
            p.setAlpha(alpha);
            if (oval) c.drawOval(r, p);
            else {
                float rad = Math.min(radius, Math.min(r.width(), r.height()) / 2f);
                c.drawRoundRect(r, rad, rad, p);
            }
        }

        @Override public boolean isStateful() { return true; }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean pr = false;
            for (int st : state) if (st == android.R.attr.state_pressed) pr = true;
            if (pr == pressed) return false;
            pressed = pr;
            invalidateSelf();
            return true;
        }

        @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Lighter (t > 0) or darker (t < 0) version of a colour, alpha kept. */
    static int shade(int c, float t) {
        int a = c >>> 24, rr = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        if (t >= 0) {
            rr += (int) ((255 - rr) * t);
            g += (int) ((255 - g) * t);
            b += (int) ((255 - b) * t);
        } else {
            rr = (int) (rr * (1 + t));
            g = (int) (g * (1 + t));
            b = (int) (b * (1 + t));
        }
        return (a << 24) | (rr << 16) | (g << 8) | b;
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
            r.inset(2f * d, 2f * d); // the gap between keys shows the keyboard behind
            if (r.width() <= 0 || r.height() <= 0) return;
            float rad = 6f * d;
            // The key's depth: a darker lip showing under the face (thinner when pressed).
            p.setShader(null);
            p.setColor(s);
            c.drawRoundRect(r, rad, rad, p);
            float lip = down ? 1f * d : 3f * d;
            r.set(r.left, r.top + (down ? 2f * d : 0f), r.right, r.bottom - lip);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, lighten(f, down ? 0.05f : 0.14f), f, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, rad, rad, p);
            p.setShader(null);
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
