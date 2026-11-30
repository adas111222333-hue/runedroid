package dev.runedroid;

import android.annotation.SuppressLint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.termux.x11.MainActivity;

/**
 * Keyboard drawn by RuneDroid and docked under the game: the game area shrinks to sit above it
 * instead of being covered. Every key sends exactly that key (Shift/Ctrl latch like the ⇧ button).
 * Fn turns the number row into F1–F12 (OSRS uses them to switch tabs).
 */
public final class GameKeyboard {
    public interface Host {
        void toggleLatch(int keyCode);
        boolean isLatched(int keyCode);
        void onLockChanged(boolean locked);
        void hide();
        /** Fn was tapped: rebuild the keyboard (fnMode has changed). */
        void refresh();
    }

    /** Number row shows F1–F12 (survives the keyboard being rebuilt). */
    static boolean fnMode;

    private static final String[] NUMBER_ROW = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "="};
    private static final String[] FN_ROW = {"F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"};
    private static final String[][] ROWS = {
            NUMBER_ROW,
            // Phone-style letters: every letter key is the same width and the rows step right
            // (q, then a half a key in, then z a whole key in). All four rows are 11 keys wide and
            // keys have no margins (the gaps are drawn), so ↑ sits exactly above ↓.
            // Esc / Ctrl / hiding the keyboard are on the on-screen buttons already.
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "Backspace"},
            {"half", "a", "s", "d", "f", "g", "h", "j", "k", "l", "Enter"},
            {"Shift", "z", "x", "c", "v", "b", "n", "m", ",", "Up", "."},
            {"Fn", "Tab", "/", "'", "Space", "Left", "Down", "Right"},
    };

    private GameKeyboard() {}

    // Keycap colours: warm brown letters, dark chocolate modifiers, gold legends.
    private static final int ALPHA_FACE = 0xFF8E5E45, ALPHA_SIDE = 0xFF5B3828;
    private static final int MOD_FACE = 0xFF4A2C22, MOD_SIDE = 0xFF2A1812;
    private static final int ON_FACE = 0xFFD9A23A, ON_SIDE = 0xFF86601E; // latched Shift / Fn
    private static final int LEGEND = 0xFFFFD54A, LEGEND_ON = 0xFF2A1408;

    /** What Shift turns each key into, so the keycaps show what you'll actually type. */
    private static final String SHIFT_FROM = "1234567890-=,./'";
    private static final String SHIFT_TO = "!@#$%^&*()_+<>?\"";

    /** Builds the keyboard; its height in px is returned through outHeight[0]. */
    public static LinearLayout build(MainActivity a, Settings s, Host host, int[] outHeight) {
        float density = a.getResources().getDisplayMetrics().density;
        boolean portrait = a.getResources().getDisplayMetrics().heightPixels > a.getResources().getDisplayMetrics().widthPixels;
        int keyH = Math.round((portrait ? 50 : 36) * density);
        int pad = Math.round(4 * density);
        boolean shift = host.isLatched(KeyEvent.KEYCODE_SHIFT_LEFT);

        LinearLayout kb = new LinearLayout(a);
        kb.setOrientation(LinearLayout.VERTICAL);
        kb.setBackground(new KeyboardCase(density));
        kb.setPadding(pad, Math.round(6 * density), pad, pad);
        kb.setClickable(true); // touches on the keyboard background never reach the game

        for (String[] row : ROWS) {
            if (row == NUMBER_ROW && fnMode) row = FN_ROW;
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER);
            for (String name : row)
                r.addView(key(a, host, name, keyH, density, shift));
            kb.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keyH));
        }
        outHeight[0] = ROWS.length * keyH + Math.round(6 * density) + pad;
        return kb;
    }

    /** A modifier was latched or let go (from here or an on-screen button): update the keyboard. */
    public static void sync(View kb, int keyCode, boolean down) {
        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT) relabel(kb, down);
        paintSticky(kb, keyCode, down);
    }

    private static void paintSticky(View v, int keyCode, boolean down) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) paintSticky(g.getChildAt(i), keyCode, down);
        } else if (Integer.valueOf(keyCode).equals(v.getTag())) {
            paintLatched(v, down);
        }
    }

    /** Shift was latched or let go: switch the keycaps between a/A, 1/!, ,/< and so on. */
    public static void relabel(View kb, boolean shift) {
        if (kb instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) kb;
            for (int i = 0; i < g.getChildCount(); i++) relabel(g.getChildAt(i), shift);
        } else if (kb instanceof TextView && kb.getTag(R.id.rd_key_name) instanceof String) {
            String name = (String) kb.getTag(R.id.rd_key_name);
            TextView t = (TextView) kb;
            setLegend(t, legend(name, shift), t.getLayoutParams().height);
        }
    }

    private static String legend(String name, boolean shift) {
        String label = Keys.label(name);
        if (label.length() != 1) return label;
        char c = label.charAt(0);
        if (Character.isLetter(c)) return shift ? label.toUpperCase() : label.toLowerCase();
        int i = SHIFT_FROM.indexOf(c);
        return shift && i >= 0 ? String.valueOf(SHIFT_TO.charAt(i)) : label;
    }

    private static boolean isModifier(String name) {
        switch (name) {
            case "Shift": case "Fn": case "Tab": case "Backspace": case "Enter": case "Space":
            case "Up": case "Down": case "Left": case "Right":
                return true;
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    private static TextView key(MainActivity a, Host host, String name, int keyH, float density, boolean shift) {
        TextView k = new TextView(a);
        k.setGravity(Gravity.CENTER);
        k.setSingleLine(true);
        k.setIncludeFontPadding(false);
        k.setTypeface(boldPixel(a));
        k.setTextColor(LEGEND);
        k.setShadowLayer(0.01f, 1.5f * density, 1.5f * density, 0xFF1A0C05);
        boolean mod = isModifier(name);
        OsrsStyle.Keycap cap = new OsrsStyle.Keycap(density, mod ? MOD_FACE : ALPHA_FACE, mod ? MOD_SIDE : ALPHA_SIDE);
        k.setTag(R.id.rd_key_shape, cap);
        k.setBackground(cap);
        liftLegend(k, false, density);

        float weight = 1f;
        switch (name) {
            // Letter rows add up to 11: half-key gap 0.5 + 9 + Enter 1.5; Fn+Tab+/+' 4 + Space 4 + 3 arrows.
            case "Space": weight = 4f; break;
            case "half": weight = 0.5f; break;
            case "Enter": weight = 1.5f; break;
        }
        k.setLayoutParams(new LinearLayout.LayoutParams(0, keyH, weight));

        if (name.equals("half")) { // the half-key step in front of "a"
            k.setBackground(null);
            return k;
        }
        if (name.equals("Fn")) {
            k.setText("Fn");
            k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * 0.34f);
            paintLatched(k, fnMode);
            k.setOnClickListener(v -> {
                fnMode = !fnMode;
                host.refresh();
            });
            return k;
        }

        final int keyCode = Keys.code(name);
        if (keyCode < 0) return k;
        String label = Keys.label(name);
        if (label.length() == 1) k.setTag(R.id.rd_key_name, name); // changes with Shift
        setLegend(k, legend(name, shift), keyH);
        if (Keys.isSticky(keyCode)) {
            k.setTag(keyCode); // so the ⇧ on-screen button can light this key up too
            paintLatched(k, host.isLatched(keyCode));
            k.setOnClickListener(v -> {
                host.toggleLatch(keyCode);
                paintLatched(k, host.isLatched(keyCode));
            });
        } else {
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        a.getLorieView().sendKeyEvent(0, keyCode, true);
                        shape(v).setPressed(true);
                        liftLegend((TextView) v, true, density);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, keyCode, false);
                        shape(v).setPressed(false);
                        liftLegend((TextView) v, false, density);
                        return true;
                }
                return true;
            });
        }
        return k;
    }

    /**
     * Letters and numbers big in the pixel font; words (Enter, F10) smaller so they fit;
     * symbols (, . ' ^ * @) in a bold plain font, since they're tiny in the pixel one.
     */
    private static void setLegend(TextView k, String text, int keyH) {
        k.setText(text);
        boolean word = text.length() > 1;
        boolean alnum = !word && Character.isLetterOrDigit(text.charAt(0));
        boolean arrow = "▲▼◀▶⌫⇧".contains(text);
        k.setTypeface(word || alnum ? boldPixel(k.getContext()) : android.graphics.Typeface.DEFAULT_BOLD);
        k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * (word ? 0.32f : alnum ? 0.5f : arrow ? 0.36f : 0.48f));
    }

    /** Keeps the legend centred on the keycap's top, which sinks when pressed. */
    private static void liftLegend(TextView k, boolean pressed, float density) {
        int down = Math.round((pressed ? 1f : -1.5f) * density);
        k.setPadding(0, Math.max(0, down), 0, Math.max(0, -down) + Math.round(2 * density));
    }

    private static android.graphics.Typeface bold;

    private static android.graphics.Typeface boldPixel(android.content.Context a) {
        if (bold == null) {
            android.graphics.Typeface base = OsrsStyle.font(a);
            bold = android.os.Build.VERSION.SDK_INT >= 28
                    ? android.graphics.Typeface.create(base, 700, false)
                    : android.graphics.Typeface.create(base, android.graphics.Typeface.BOLD);
        }
        return bold;
    }

    private static OsrsStyle.Keycap shape(View k) {
        return (OsrsStyle.Keycap) k.getTag(R.id.rd_key_shape);
    }

    static void paintLatched(View k, boolean on) {
        OsrsStyle.Keycap cap = shape(k);
        if (cap == null) return;
        cap.setLatched(on, ON_FACE, ON_SIDE);
        TextView t = (TextView) k;
        t.setTextColor(on ? LEGEND_ON : LEGEND);
        float d = k.getResources().getDisplayMetrics().density;
        t.setShadowLayer(0.01f, on ? 0 : 1.5f * d, on ? 0 : 1.5f * d, on ? 0 : 0xFF1A0C05);
    }

    /** The keyboard's body: dark brown with a lighter lip along the top edge. */
    private static final class KeyboardCase extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint p = new android.graphics.Paint();
        private final float d;

        KeyboardCase(float density) { d = density; }

        @Override
        public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            p.setColor(0xFF24160F);
            c.drawRect(b, p);
            p.setColor(0xFF5A3A2A);
            c.drawRect(b.left, b.top, b.right, b.top + 2 * d, p);
            p.setColor(0xFF0E0805);
            c.drawRect(b.left, b.top + 2 * d, b.right, b.top + 3 * d, p);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
}
