package dev.runedroid;

import android.content.SharedPreferences;
import android.graphics.RectF;

import com.termux.x11.input.TouchInputHandler;

/**
 * Areas of the game window the player marks by hand (nothing reads the game): the inventory,
 * minimap, chat and RuneLite's sidebar. Touches there act like the interface instead of turning
 * the camera (mobile style), and up-down drags on the chat / sidebar scroll them (tap modes).
 *
 * Each screen layout keeps its own zones: a layout is the app window's size (portrait,
 * landscape, each split-screen size), the game's screen size (render resolution) and whether two
 * clients share the screen. Marked once for a layout (drag the boxes, Done saves them all), they
 * come back whenever that layout does. In a layout not marked yet: the zones of the same window
 * marked at another render resolution (a keyboard can change it), else a first guess from the
 * panels' sizes, which the Zones panel says.
 *
 * Within a layout a zone is pinned to the edges the game pins that panel to (inventory: bottom
 * right, minimap: top right, chat: bottom left), measured from the game area (the game's own
 * window inside RuneLite's, XTiler.games) when it's known, so RuneLite's side panel opening or
 * closing doesn't move them off. The sidebar zone is simply everything right of the game area.
 */
final class Zones {
    static final String[] IDS = {"inventory", "minimap", "chat", "sidebar"};

    /** Where the zones apply: the RuneLite window, its game area (null if not known) and a
     *  rough size of a game pixel there (0 if not known; only for first guesses), in view pixels. */
    static final class Space {
        final RectF frame, game;
        final float unit;

        Space(RectF frame, RectF game, float unit) {
            this.frame = frame;
            this.game = game;
            this.unit = unit;
        }

        /** A first guess from the panels' sizes can be made here. */
        boolean exact() { return game != null && unit > 0; }
    }

    private final SharedPreferences p;

    Zones(SharedPreferences p) {
        this.p = p;
    }

    static boolean anchoredRight(String id) { return !"chat".equals(id); }
    static boolean anchoredBottom(String id) { return "inventory".equals(id) || "chat".equals(id); }
    static boolean fullHeight(String id) { return "sidebar".equals(id); }
    static int kind(String id) {
        return "chat".equals(id) || "sidebar".equals(id) ? TouchInputHandler.RD_ZONE_SCROLL : TouchInputHandler.RD_ZONE_PANEL;
    }

    /** The sidebar zone is worked out from the game area (nothing to set by hand). */
    static boolean automatic(String id, RectF game) { return "sidebar".equals(id) && game != null; }

    // ------------------------------------------------------------------ layouts

    /**
     * The layout zones are saved for: app window w × h, game screen sw × sh (0 = not known yet)
     * and two clients sharing it or not.
     */
    static String layout(int w, int h, int sw, int sh, boolean two) {
        return w + "x" + h + "_" + (sw > 0 && sh > 0 ? sw + "x" + sh : "0") + (two ? "_two" : "");
    }

    /** The window part of a layout (the same window at another render resolution shares it). */
    private static String window(String layout) {
        int a = layout.indexOf('_');
        if (a < 0) return layout;
        return layout.substring(0, a) + (layout.endsWith("_two") ? "_two" : "");
    }

    private static String key(String layout, String id, String field) {
        return "rd_zone_at_" + layout + "_" + id + "_" + field;
    }

    /** The layout of that window this zone was last saved in. */
    private static String lastKey(String layout, String id) {
        return "rd_zone_last_" + window(layout) + "_" + id;
    }

    /** On / off: one setting for every layout. */
    private static String onKey(String id) {
        return "rd_zone_game_" + id + "_on";
    }

    boolean enabled(String layout, String id) {
        String k = onKey(id);
        if (p.contains(k)) return p.getBoolean(k, false);
        // From before: on if it was on in either orientation.
        return p.getBoolean("rd_zone_land_" + id + "_on", false) || p.getBoolean("rd_zone_port_" + id + "_on", false);
    }

    void setEnabled(String layout, String id, boolean on) {
        p.edit().putBoolean(onKey(id), on).apply();
    }

    /** All four on (one-finger camera needs them to know where the game world is). */
    void enableAll() {
        SharedPreferences.Editor e = p.edit();
        for (String id : IDS) e.putBoolean(onKey(id), true);
        e.apply();
    }

    /** Saved for exactly this layout (not borrowed from another render resolution or guessed). */
    boolean saved(String layout, String id) {
        return p.contains(key(layout, id, "w"));
    }

    /** The layout whose saved zone is used here, or null for a first guess. */
    private String source(String layout, String id) {
        if (saved(layout, id)) return layout;
        String other = p.getString(lastKey(layout, id), null);
        return other != null && p.contains(key(other, id, "w")) ? other : null;
    }

    // ------------------------------------------------------------------ where they are

    /** The edges the panels are pinned to: the game area's, else the window's. */
    private static RectF edges(Space sp) {
        return sp.game != null ? sp.game : sp.frame;
    }

    /** Where the zone is (view coordinates). */
    RectF rect(String layout, String id, Space sp) {
        RectF frame = sp.frame, game = sp.game;
        if (automatic(id, game)) {
            float left = Math.min(Math.max(game.right, frame.left), frame.right);
            return new RectF(left, frame.top, frame.right, frame.bottom);
        }
        RectF e = edges(sp);
        float w, h, ax, ay;
        String from = source(layout, id);
        if (from != null) {
            w = p.getFloat(key(from, id, "w"), 0);
            h = p.getFloat(key(from, id, "h"), 0);
            ax = p.getFloat(key(from, id, "ax"), 0);
            ay = p.getFloat(key(from, id, "ay"), 0);
        } else if (sp.exact() && !fullHeight(id)) {
            float[] d = gameDefaults(id); // the panel's own size, right in its corner
            w = d[0] * sp.unit;
            h = d[1] * sp.unit;
            ax = ay = 0;
        } else {
            float[] d = defaults(id, e.width(), e.height());
            w = d[0];
            h = d[1];
            ax = ay = 0;
        }
        if (fullHeight(id)) h = e.height();
        float left = anchoredRight(id) ? e.right - ax - w : e.left + ax;
        float top = fullHeight(id) ? e.top : anchoredBottom(id) ? e.bottom - ay - h : e.top + ay;
        return new RectF(left, top, left + w, top + h);
    }

    /** Saves a zone for this layout from where its box is (view coordinates). */
    void save(String layout, String id, RectF r, Space sp) {
        if (automatic(id, sp.game)) return;
        RectF e = edges(sp);
        float ax = anchoredRight(id) ? e.right - r.right : r.left - e.left;
        float ay = anchoredBottom(id) ? e.bottom - r.bottom : r.top - e.top;
        p.edit()
                .putFloat(key(layout, id, "w"), r.width())
                .putFloat(key(layout, id, "h"), r.height())
                .putFloat(key(layout, id, "ax"), Math.max(0f, ax))
                .putFloat(key(layout, id, "ay"), Math.max(0f, ay))
                .putString(lastKey(layout, id), layout)
                .apply();
    }

    /** The panels' sizes in game pixels in the resizable layout (first guess only). */
    private static float[] gameDefaults(String id) {
        switch (id) {
            case "inventory": return new float[]{241, 336};
            case "minimap": return new float[]{211, 172};
            default: return new float[]{519, 165}; // chat
        }
    }

    /** A rough first guess as shares of the game area. */
    private static float[] defaults(String id, float w, float h) {
        switch (id) {
            case "inventory": return new float[]{w * 0.24f, h * 0.45f};
            case "minimap": return new float[]{w * 0.22f, h * 0.30f};
            case "chat": return new float[]{w * 0.42f, h * 0.28f};
            default: return new float[]{w * 0.20f, h}; // sidebar
        }
    }

    /**
     * What a touch at (x, y) lands on: a zone's kind, RD_ZONE_WORLD for the game world (inside
     * the game area, or the window if that isn't known, and in no zone), else RD_ZONE_NONE.
     */
    int at(String layout, float x, float y, Space sp) {
        if (!sp.frame.contains(x, y)) return TouchInputHandler.RD_ZONE_NONE;
        for (String id : IDS)
            if (enabled(layout, id) && rect(layout, id, sp).contains(x, y))
                return kind(id);
        RectF world = edges(sp);
        return world.contains(x, y) ? TouchInputHandler.RD_ZONE_WORLD : TouchInputHandler.RD_ZONE_NONE;
    }

    static void reset(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_zone_")) e.remove(k);
        e.apply();
    }
}
