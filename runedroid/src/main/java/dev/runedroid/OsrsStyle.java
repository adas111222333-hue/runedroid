package dev.runedroid;

import android.content.Context;
import android.graphics.Bitmap;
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
 * The Old School look for things drawn in code (on-screen buttons, panels, tiles, joystick):
 * the game's interface style. Stone fill, a thin dark outline with a one-line bevel (light
 * top-left, dark bottom-right; flipped when pressed), red for "on", pixel font with a hard
 * black shadow. Lines are 1 dp, like the game's 1-pixel lines.
 * Drawn from scratch; no Jagex artwork.
 */
final class OsrsStyle {
    static final int STONE = 0xFF3E3529;          // a button / tile
    static final int STONE_PRESSED = 0xFF332B21;
    static final int CARD = 0xFF2B241C;           // sunken areas
    static final int EDGE = 0xFF0E0C0A;           // outline
    static final int HI = 0xFF5F5545;             // bevel light
    static final int LO = 0xFF231D17;             // bevel shadow
    static final int ACTIVE = 0xFF7A2A1A;         // like a selected side-panel tab
    static final int ACTIVE_HI = 0xFFA4432C, ACTIVE_LO = 0xFF4A170D;
    static final int YELLOW = 0xFFFFFF00;
    static final int ORANGE = 0xFFFF981F;
    static final int TEXT = 0xFFFFE9B5;
    static final int DIM = 0xFFB5A27A;

    private static Bitmap stone;

    /** The panel stone texture (pixel speckles, tiles seamlessly). */
    static Bitmap stoneTexture(Context c) {
        if (stone == null) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inScaled = false;
            stone = android.graphics.BitmapFactory.decodeResource(c.getResources(), R.drawable.rd_stone_panel, o);
        }
        return stone;
    }

    /** One game pixel: 1 dp, at least one screen pixel. */
    static float line(Context c) {
        return Math.max(1f, Math.round(c.getResources().getDisplayMetrics().density));
    }

    /** A game interface panel: stone texture, thin outline and bevel, square corners. */
    static Drawable panel(Context c) {
        return new Panel(c);
    }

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

    /**
     * A game button / tile (or an orb, for the round buttons): thin dark outline, a one-line
     * bevel, flat fill. Pressed or "sunken" flips the bevel and darkens the fill.
     */
    static final class Bevel extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final boolean oval;
        private final float l;
        private float radius;
        private int fill = STONE;
        private boolean sunken, pressed;
        private int alpha = 255;

        Bevel(Context c, boolean oval) {
            this.oval = oval;
            this.l = line(c);
            this.radius = 3 * c.getResources().getDisplayMetrics().density;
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
            if (r.width() <= 2 * l || r.height() <= 2 * l) return;
            boolean red = fill == ACTIVE;
            boolean down = pressed || (sunken && !red);
            int hi = red ? ACTIVE_HI : HI, lo = red ? ACTIVE_LO : LO;
            int body = pressed ? shade(fill, -0.2f) : sunken && fill == STONE ? STONE_PRESSED : fill;
            float rad = oval ? 0 : Math.min(radius, Math.min(r.width(), r.height()) / 2f);
            shape(c, EDGE, rad);                                       // outline
            r.inset(l, l);
            rad = Math.max(0, rad - l);
            shape(c, down ? lo : hi, rad);                             // light (top-left)
            r.left += l;
            r.top += l;
            shape(c, down ? hi : lo, rad);                             // shadow (bottom-right)
            r.right -= l;
            r.bottom -= l;
            shape(c, body, Math.max(0, rad - l));                      // face
        }

        private void shape(Canvas c, int color, float rad) {
            p.setColor(color);
            p.setAlpha(alpha * (color >>> 24) / 255);
            if (oval) c.drawOval(r, p);
            else c.drawRoundRect(r, rad, rad, p);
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

    /** A game panel: stone texture inside a thin outline and bevel. */
    static final class Panel extends Drawable {
        private final Paint p = new Paint();
        private final Paint tex = new Paint();
        private final float l;

        Panel(Context c) {
            l = line(c);
            tex.setShader(new android.graphics.BitmapShader(stoneTexture(c),
                    Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        }

        @Override
        public void draw(@NonNull Canvas c) {
            android.graphics.Rect b = getBounds();
            p.setColor(EDGE);
            c.drawRect(b, p);
            p.setColor(HI);
            c.drawRect(b.left + l, b.top + l, b.right - l, b.bottom - l, p);
            p.setColor(LO);
            c.drawRect(b.left + 2 * l, b.top + 2 * l, b.right - l, b.bottom - l, p);
            c.drawRect(b.left + 2 * l, b.top + 2 * l, b.right - 2 * l, b.bottom - 2 * l, tex);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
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
        private String hint; // small legend in the top-right corner (the hold-for symbol)
        private Paint hp;

        Keycap(float density, int face, int side) {
            this.d = density;
            this.face = face;
            this.side = side;
        }

        void setPressed(boolean pressed) {
            if (this.pressed != pressed) { this.pressed = pressed; invalidateSelf(); }
        }

        void setHint(String text, int color, float size) {
            hint = text;
            if (hp == null) {
                hp = new Paint(Paint.ANTI_ALIAS_FLAG);
                hp.setTypeface(Typeface.DEFAULT_BOLD);
                hp.setTextAlign(Paint.Align.RIGHT);
            }
            hp.setColor(color);
            hp.setTextSize(size);
            invalidateSelf();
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
            if (hint != null)
                c.drawText(hint, r.right - 3f * d, r.top + 1.5f * d - hp.ascent(), hp);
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
