package dev.runedroid;

import android.annotation.SuppressLint;
import android.graphics.drawable.InsetDrawable;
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

    /** Builds the keyboard; its height in px is returned through outHeight[0]. */
    public static LinearLayout build(MainActivity a, Settings s, Host host, int[] outHeight) {
        float density = a.getResources().getDisplayMetrics().density;
        boolean portrait = a.getResources().getDisplayMetrics().heightPixels > a.getResources().getDisplayMetrics().widthPixels;
        int keyH = Math.round((portrait ? 46 : 34) * density);
        int pad = Math.round(3 * density);

        LinearLayout kb = new LinearLayout(a);
        kb.setOrientation(LinearLayout.VERTICAL);
        kb.setBackground(new OsrsStyle.Bevel(a, false)); // one stone panel, like a side panel
        kb.setPadding(pad, pad, pad, pad);
        kb.setClickable(true); // touches on the keyboard background never reach the game

        for (String[] row : ROWS) {
            if (row == NUMBER_ROW && fnMode) row = FN_ROW;
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER);
            for (String name : row)
                r.addView(key(a, host, name, keyH, density));
            kb.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keyH + pad));
        }
        outHeight[0] = ROWS.length * (keyH + pad) + 2 * pad;
        return kb;
    }

    @SuppressLint("ClickableViewAccessibility")
    private static TextView key(MainActivity a, Host host, String name, int keyH, float density) {
        TextView k = new TextView(a);
        k.setGravity(Gravity.CENTER);
        OsrsStyle.text(k, OsrsStyle.ORANGE);
        k.setSingleLine(true);
        OsrsStyle.Bevel bg = new OsrsStyle.Bevel(a, false);
        k.setTag(R.id.rd_key_shape, bg);
        int m = Math.round(1.5f * density);
        k.setBackground(new InsetDrawable(bg, m, m, m, m));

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
            k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * 0.3f);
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
        k.setText(label.length() == 1 ? label.toLowerCase() : label);
        // Words (Enter, Tab, F10) get smaller text so they fit on narrow phone keys.
        k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * (label.length() > 1 ? 0.3f : 0.42f));
        if (Keys.isSticky(keyCode)) {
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
                        shape(v).set(OsrsStyle.STONE_PRESSED, true);
                        ((TextView) v).setTextColor(OsrsStyle.YELLOW);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, keyCode, false);
                        shape(v).set(OsrsStyle.STONE, false);
                        ((TextView) v).setTextColor(OsrsStyle.ORANGE);
                        return true;
                }
                return true;
            });
        }
        return k;
    }

    private static OsrsStyle.Bevel shape(View k) {
        return (OsrsStyle.Bevel) k.getTag(R.id.rd_key_shape);
    }

    static void paintLatched(View k, boolean on) {
        shape(k).set(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, on);
        ((TextView) k).setTextColor(on ? OsrsStyle.YELLOW : OsrsStyle.ORANGE);
    }
}
