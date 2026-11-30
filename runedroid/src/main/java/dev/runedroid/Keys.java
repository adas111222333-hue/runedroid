package dev.runedroid;

import android.view.KeyEvent;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Names you can put in the quick-key bar setting → Android key codes Termux:X11 understands. */
public final class Keys {
    private static final Map<String, Integer> CODES = new HashMap<>();
    private static final Map<String, String> LABELS = new HashMap<>();

    static {
        put("esc", KeyEvent.KEYCODE_ESCAPE, "Esc");
        put("escape", KeyEvent.KEYCODE_ESCAPE, "Esc");
        put("space", KeyEvent.KEYCODE_SPACE, "Space");
        put("enter", KeyEvent.KEYCODE_ENTER, "Enter");
        put("tab", KeyEvent.KEYCODE_TAB, "Tab");
        put("backspace", KeyEvent.KEYCODE_DEL, "⌫");
        put("ctrl", KeyEvent.KEYCODE_CTRL_LEFT, "Ctrl");
        put("alt", KeyEvent.KEYCODE_ALT_LEFT, "Alt");
        put("shift", KeyEvent.KEYCODE_SHIFT_LEFT, "⇧");
        put("up", KeyEvent.KEYCODE_DPAD_UP, "▲");
        put("down", KeyEvent.KEYCODE_DPAD_DOWN, "▼");
        put("left", KeyEvent.KEYCODE_DPAD_LEFT, "◀");
        put("right", KeyEvent.KEYCODE_DPAD_RIGHT, "▶");
        put("pgup", KeyEvent.KEYCODE_PAGE_UP, "PgUp");
        put("pgdn", KeyEvent.KEYCODE_PAGE_DOWN, "PgDn");
        put("home", KeyEvent.KEYCODE_MOVE_HOME, "Home");
        put("end", KeyEvent.KEYCODE_MOVE_END, "End");
        put("delete", KeyEvent.KEYCODE_FORWARD_DEL, "Del");
        put("insert", KeyEvent.KEYCODE_INSERT, "Ins");
        put("-", KeyEvent.KEYCODE_MINUS, "-");
        put("=", KeyEvent.KEYCODE_EQUALS, "=");
        put("[", KeyEvent.KEYCODE_LEFT_BRACKET, "[");
        put("]", KeyEvent.KEYCODE_RIGHT_BRACKET, "]");
        put(";", KeyEvent.KEYCODE_SEMICOLON, ";");
        put("'", KeyEvent.KEYCODE_APOSTROPHE, "'");
        put(",", KeyEvent.KEYCODE_COMMA, ",");
        put(".", KeyEvent.KEYCODE_PERIOD, ".");
        put("/", KeyEvent.KEYCODE_SLASH, "/");
        put("\\", KeyEvent.KEYCODE_BACKSLASH, "\\");
        put("`", KeyEvent.KEYCODE_GRAVE, "`");
        for (int i = 0; i <= 9; i++)
            put(String.valueOf(i), KeyEvent.KEYCODE_0 + i, String.valueOf(i));
        for (int i = 1; i <= 12; i++)
            put("f" + i, KeyEvent.KEYCODE_F1 + i - 1, "F" + i);
        for (char c = 'a'; c <= 'z'; c++)
            put(String.valueOf(c), KeyEvent.KEYCODE_A + (c - 'a'), String.valueOf(Character.toUpperCase(c)));
    }

    private static void put(String name, int code, String label) {
        CODES.put(name, code);
        LABELS.put(name, label);
    }

    private Keys() {}

    /** Key code for a name like "Esc", "F5", "Space", "1", or -1 if unknown. */
    public static int code(String name) {
        Integer c = CODES.get(name.trim().toLowerCase(Locale.ROOT));
        return c == null ? -1 : c;
    }

    public static String label(String name) {
        String l = LABELS.get(name.trim().toLowerCase(Locale.ROOT));
        return l == null ? name.trim() : l;
    }

    /** Modifiers latch on tap (like holding them on a real keyboard) instead of press-and-release. */
    public static boolean isSticky(int code) {
        return code == KeyEvent.KEYCODE_CTRL_LEFT || code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_SHIFT_LEFT;
    }
}
