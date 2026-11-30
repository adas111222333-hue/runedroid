package dev.runedroid;

import android.annotation.SuppressLint;
import android.graphics.drawable.GradientDrawable;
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

    private static final String[] NUMBER_ROW = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "=", "Backspace"};
    private static final String[] FN_ROW = {"F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12", "Backspace"};
    private static final String[][] ROWS = {
            NUMBER_ROW,
            {"Tab", "q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l", ";", "'", "Enter"},
            // Arrows like a laptop: ↑ sits right above ↓. These two rows add up to the same width
            // (14.5 key widths) so they line up.
            {"Shift", "z", "x", "c", "v", "b", "n", "m", ",", ".", "/", "_", "Up", "_"},
            {"Fn", "Esc", "Ctrl", "Hide", "Space", "Left", "Down", "Right"},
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
        kb.setBackgroundColor(0xF0151515);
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
        k.setTextColor(0xFFFFFFFF);
        k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * (name.startsWith("F") && name.length() > 1 && !name.equals("Fn") ? 0.34f : 0.42f));
        k.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(6 * density);
        bg.setColor(0xFF2A2A2A);
        k.setBackground(bg);

        float weight = 1f;
        switch (name) {
            // Bottom row: Fn 1.2 + Esc 1.5 + Ctrl 1.5 + Hide 1.2 + Space 6.1 + 3 arrows = 14.5
            case "Space": weight = 6.1f; break;
            case "Enter": case "Backspace": case "Shift": case "Ctrl": case "Esc": case "Tab": weight = 1.5f; break;
            case "Hide": case "Fn": weight = 1.2f; break;
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, keyH, weight);
        int m = Math.round(2 * density);
        lp.setMargins(m, 0, m, 0);
        k.setLayoutParams(lp);

        if (name.equals("_")) { // empty gap next to ↑
            k.setBackground(null);
            return k;
        }
        if (name.equals("Hide")) {
            k.setText("⌨↓"); // ⌨↓
            k.setOnClickListener(v -> host.hide());
            return k;
        }
        if (name.equals("Fn")) {
            k.setText("Fn");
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
                        ((GradientDrawable) v.getBackground()).setColor(0xFF555555);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, keyCode, false);
                        ((GradientDrawable) v.getBackground()).setColor(0xFF2A2A2A);
                        return true;
                }
                return true;
            });
        }
        return k;
    }

    static void paintLatched(View k, boolean on) {
        ((GradientDrawable) k.getBackground()).setColor(on ? 0xFFFFB300 : 0xFF2A2A2A);
        ((TextView) k).setTextColor(on ? 0xFF000000 : 0xFFFFFFFF);
    }
}
