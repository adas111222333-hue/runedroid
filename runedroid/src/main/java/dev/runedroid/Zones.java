package dev.runedroid;

import android.content.SharedPreferences;
import android.graphics.RectF;

import com.termux.x11.input.TouchInputHandler;

/**
 * Areas of the game window the player marks by hand (nothing reads the game): the inventory,
 * minimap, chat and RuneLite's sidebar. Touches there act like the interface instead of turning
 * the camera (mobile style), and up-down drags on the chat / sidebar scroll them (tap modes).
 *
 * Set up once, they fit everywhere: each zone is kept in the game's own interface pixels,
 * pinned to the edges of the game area that the game pins that panel to (inventory: bottom
 * right, minimap: top right, chat: bottom left). The game area is the game's own window inside
 * RuneLite's (XTiler.games: without RuneLite's side panel), and a game pixel is the client's UI
 * scale times the render resolution's share of the screen. So the zones stay on their panels
 * with two clients on screen, in portrait and landscape, at any UI scale or render resolution,
 * with the side panel open or closed, and with a keyboard taking part of the screen. The
 * sidebar zone is simply everything right of the game area.
 *
 * Until the game area and the UI scale are known (older environment, game still starting), zones
 * fall back to the old way: screen pixels from the window's edges, portrait and landscape apart.
 * Zones marked that way aren't converted (they were marked at some render resolution that
 * isn't known any more); the game-pixel ones start over their panels instead.
 */
final class Zones {
    static final String[] IDS = {"inventory", "minimap", "chat", "sidebar"};

    /** Where the zones apply: the RuneLite window, its game area (null if not known) and the
     *  size of a game pixel there (0 if not known), all in the view's pixels. */
    static final class Space {
        final RectF frame, game;
        final float unit;

        Space(RectF frame, RectF game, float unit) {
            this.frame = frame;
            this.game = game;
            this.unit = unit;
        }

        /** Zones can be kept in game pixels here. */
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

    // ------------------------------------------------------------------ storage

    /** Old (per orientation, screen pixels) keys. */
    private static String key(String orient, String id, String field) {
        return "rd_zone_" + orient + "_" + id + "_" + field;
    }

    /** Game-pixel keys, the same for every orientation and layout (gkey: on/off). */
    private static String gkey(String id, String field) {
        return "rd_zone_game_" + id + "_" + field;
    }

    /**
     * Where a zone is, in game pixels. New keys: the first version converted zones marked the
     * old way using the render resolution of the moment, which was wrong whenever it had been
     * changed since they were marked (zones came out too big and off their panels everywhere).
     * Zones now start right over their panels and are only ever set by dragging them.
     */
    private static String pkey(String id, String field) {
        return "rd_zone_px_" + id + "_" + field;
    }

    /**
     * The panels' own sizes in the game's resizable layout, in game pixels: {width, height}. A
     * zone switched on for the first time starts exactly over its panel.
     */
    private static float[] gameDefaults(String id) {
        switch (id) {
            case "inventory": return new float[]{241, 336}; // side panel with its two rows of tabs
            case "minimap": return new float[]{211, 172};   // minimap with the orbs
            default: return new float[]{519, 165};           // chat: messages, input line and tabs
        }
    }

    boolean enabled(String orient, String id) {
        String k = gkey(id, "on");
        if (p.contains(k)) return p.getBoolean(k, false);
        // From before zones fitted every layout: on if it was on in either orientation.
        return p.getBoolean(key("land", id, "on"), false) || p.getBoolean(key("port", id, "on"), false);
    }

    void setEnabled(String orient, String id, boolean on) {
        p.edit().putBoolean(gkey(id, "on"), on).apply();
    }

    /** All four on (one-finger camera needs them to know where the game world is). */
    void enableAll() {
        SharedPreferences.Editor e = p.edit();
        for (String id : IDS) e.putBoolean(gkey(id, "on"), true);
        e.apply();
    }

    // ------------------------------------------------------------------ where they are

    /** Where the zone is in a game view of this size (view coordinates), nothing else known. */
    RectF rect(String orient, String id, int viewW, int viewH) {
        return rect(orient, id, new Space(new RectF(0, 0, viewW, viewH), null, 0));
    }

    /** Where the zone is (view coordinates). */
    RectF rect(String orient, String id, Space sp) {
        RectF frame = sp.frame, game = sp.game;
        if (automatic(id, game)) {
            float left = Math.min(Math.max(game.right, frame.left), frame.right);
            return new RectF(left, frame.top, frame.right, frame.bottom);
        }
        if (sp.exact()) {
            float[] g = gameRect(orient, id, sp);
            float w = g[0] * sp.unit, h = g[1] * sp.unit, ax = g[2] * sp.unit, ay = g[3] * sp.unit;
            float left = anchoredRight(id) ? game.right - ax - w : game.left + ax;
            float top = anchoredBottom(id) ? game.bottom - ay - h : game.top + ay;
            return new RectF(left, top, left + w, top + h);
        }
        return oldRect(orient, id, frame, game);
    }

    /**
     * The zone in game pixels, {width, height, from its side edge, from its top/bottom edge}:
     * where it was dragged to, else the panel's own size right in its corner.
     */
    private float[] gameRect(String orient, String id, Space sp) {
        if (!p.contains(pkey(id, "w"))) {
            float[] d = gameDefaults(id);
            return new float[]{d[0], d[1], 0, 0};
        }
        return new float[]{p.getFloat(pkey(id, "w"), 0), p.getFloat(pkey(id, "h"), 0),
                p.getFloat(pkey(id, "ax"), 0), p.getFloat(pkey(id, "ay"), 0)};
    }

    /** A box (view coordinates) in game pixels from the game area's edges. */
    private static float[] toGame(String id, RectF r, Space sp) {
        float ax = anchoredRight(id) ? sp.game.right - r.right : r.left - sp.game.left;
        float ay = anchoredBottom(id) ? sp.game.bottom - r.bottom : r.top - sp.game.top;
        return new float[]{r.width() / sp.unit, r.height() / sp.unit,
                Math.max(0f, ax / sp.unit), Math.max(0f, ay / sp.unit)};
    }

    /** The old way: screen pixels from the window's edges (inventory / minimap: from the game
     *  area's right edge once that was known), portrait and landscape apart. */
    private RectF oldRect(String orient, String id, RectF frame, RectF game) {
        float[] d = defaults(id, (int) frame.width(), (int) frame.height());
        float w = p.getFloat(key(orient, id, "w"), d[0]);
        float h = fullHeight(id) ? frame.height() : p.getFloat(key(orient, id, "h"), d[1]);
        float ay = fullHeight(id) ? 0f : p.getFloat(key(orient, id, "ay"), 0f);
        float left;
        String gx = key(orient, id, "gx");
        if (game != null && p.contains(gx)) {
            left = game.right - p.getFloat(gx, 0f) - w;
        } else {
            float ax = p.getFloat(key(orient, id, "ax"), 0f);
            left = anchoredRight(id) ? frame.right - ax - w : frame.left + ax;
        }
        float top = anchoredBottom(id) ? frame.bottom - ay - h : frame.top + ay;
        return new RectF(left, top, left + w, top + h);
    }

    /** Saves a zone from where its box was left (view coordinates). */
    void save(String orient, String id, RectF r, Space sp) {
        if (automatic(id, sp.game)) return;
        if (sp.exact()) {
            float[] g = toGame(id, r, sp);
            p.edit().putFloat(pkey(id, "w"), g[0]).putFloat(pkey(id, "h"), g[1])
                    .putFloat(pkey(id, "ax"), g[2]).putFloat(pkey(id, "ay"), g[3]).apply();
            return;
        }
        // Game area not known yet: the old way, for this orientation.
        RectF frame = sp.frame;
        float ax = anchoredRight(id) ? frame.right - r.right : r.left - frame.left;
        float ay = anchoredBottom(id) ? frame.bottom - r.bottom : r.top - frame.top;
        p.edit()
                .putFloat(key(orient, id, "w"), r.width())
                .putFloat(key(orient, id, "h"), r.height())
                .putFloat(key(orient, id, "ax"), Math.max(0f, ax))
                .putFloat(key(orient, id, "ay"), Math.max(0f, ay))
                .remove(key(orient, id, "gx"))
                .apply();
    }

    /** A first guess where each panel is (old way), for the player to adjust. */
    private static float[] defaults(String id, int viewW, int viewH) {
        switch (id) {
            case "inventory": return new float[]{viewW * 0.24f, viewH * 0.45f};
            case "minimap": return new float[]{viewW * 0.22f, viewH * 0.30f};
            case "chat": return new float[]{viewW * 0.42f, viewH * 0.28f};
            default: return new float[]{viewW * 0.20f, viewH}; // sidebar
        }
    }

    /**
     * What a touch at (x, y) lands on: a zone's kind, RD_ZONE_WORLD for the game world (inside
     * the game area, or the window if that isn't known, and in no zone), else RD_ZONE_NONE.
     */
    int at(String orient, float x, float y, Space sp) {
        if (!sp.frame.contains(x, y)) return TouchInputHandler.RD_ZONE_NONE;
        for (String id : IDS)
            if (enabled(orient, id) && rect(orient, id, sp).contains(x, y))
                return kind(id);
        RectF world = sp.game != null ? sp.game : sp.frame;
        return world.contains(x, y) ? TouchInputHandler.RD_ZONE_WORLD : TouchInputHandler.RD_ZONE_NONE;
    }

    static void reset(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_zone_")) e.remove(k);
        e.apply();
    }
}
