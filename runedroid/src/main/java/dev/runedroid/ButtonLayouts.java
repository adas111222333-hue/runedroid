package dev.runedroid;

import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/**
 * Button layouts (quick settings → Button layouts): three slots, each with its own on-screen
 * buttons (which ones show, size, opacity, camera style, quick-key bar keys) and where they sit
 * in portrait and landscape. Switching saves the one you were using and loads the other.
 */
final class ButtonLayouts {
    static final int SLOTS = 3;
    private static final String ACTIVE = "rd_layout_active", DATA = "rd_layout_slot_", NAME = "rd_layout_name_";

    /** What a layout holds besides the positions (rd_pos_*). */
    private static final String[] BOOLS = {"rd_show_quick", "rd_show_keyboard_button", "rd_show_right_button",
            "rd_show_shift", "rd_show_scroll", "rd_show_camera", "rd_show_keybar", "rd_show_afk", "rd_show_world_cam"};
    private static final String[] INTS = {"rd_button_size", "rd_button_opacity", "rd_stick_dead_zone"};
    private static final String[] STRINGS = {"rd_camera_style", "rd_keybar_keys", "rd_key_buttons"};

    private ButtonLayouts() {}

    static int active(SharedPreferences p) {
        int a = p.getInt(ACTIVE, 1);
        return a >= 1 && a <= SLOTS ? a : 1;
    }

    static String name(SharedPreferences p, int slot, String fallback) {
        String n = p.getString(NAME + slot, "").trim();
        return n.isEmpty() ? fallback : n;
    }

    static void rename(SharedPreferences p, int slot, String name) {
        p.edit().putString(NAME + slot, name.trim()).apply();
    }

    /** Saves the buttons as they are now into the active slot, then switches to {@code slot}. */
    static void switchTo(SharedPreferences p, int slot) {
        int from = active(p);
        if (slot == from) return;
        SharedPreferences.Editor e = p.edit();
        e.putString(DATA + from, snapshot(p).toString());
        String saved = p.getString(DATA + slot, null);
        if (saved != null) {
            try {
                load(p, e, new JSONObject(saved));
            } catch (JSONException ignored) {
                // a broken slot: keep the current buttons as its start
            }
        }
        // An empty slot starts as a copy of the buttons you have now.
        e.putInt(ACTIVE, slot);
        e.commit();
    }

    private static JSONObject snapshot(SharedPreferences p) {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, ?> en : p.getAll().entrySet())
                if (en.getKey().startsWith("rd_pos_") && en.getValue() instanceof Float)
                    o.put(en.getKey(), ((Float) en.getValue()).doubleValue());
            for (String k : BOOLS) if (p.contains(k)) o.put(k, p.getBoolean(k, true));
            for (String k : INTS) if (p.contains(k)) o.put(k, p.getInt(k, 0));
            for (String k : STRINGS) if (p.contains(k)) o.put(k, p.getString(k, ""));
        } catch (JSONException | ClassCastException ignored) {
            // skip anything of an unexpected type
        }
        return o;
    }

    private static void load(SharedPreferences p, SharedPreferences.Editor e, JSONObject o) {
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_pos_")) e.remove(k);
        for (String k : BOOLS) e.remove(k);
        for (String k : INTS) e.remove(k);
        for (String k : STRINGS) e.remove(k);
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            try {
                if (k.startsWith("rd_pos_")) e.putFloat(k, (float) o.getDouble(k));
                else if (contains(BOOLS, k)) e.putBoolean(k, o.getBoolean(k));
                else if (contains(INTS, k)) e.putInt(k, o.getInt(k));
                else if (contains(STRINGS, k)) e.putString(k, o.getString(k));
            } catch (JSONException ignored) {
                // skip
            }
        }
    }

    private static boolean contains(String[] a, String k) {
        for (String x : a) if (x.equals(k)) return true;
        return false;
    }
}
