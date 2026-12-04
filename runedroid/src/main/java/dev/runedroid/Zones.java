package dev.runedroid;

import android.content.SharedPreferences;
import android.graphics.RectF;

import com.termux.x11.input.TouchInputHandler;

/**
 * Areas of the game window the player marks by hand (nothing reads the game): the inventory,
 * minimap, chat and RuneLite's sidebar. Touches there act like the interface instead of turning
 * the camera (mobile style), and up-down drags on the chat / sidebar scroll them (tap modes).
 *
 * Each zone is stored against the edges the game itself pins that panel to (inventory: bottom
 * right, minimap: top right, chat: bottom left, sidebar: the whole right edge), in pixels, so it
 * stays on the panel when the game area changes height (keyboard opening). Portrait and
 * landscape are kept separately.
 *
 * When the game area is known (the size of the game's own window inside RuneLite's, see
 * XTiler.games), the inventory and minimap are pinned to its right edge instead of the window's,
 * so they move with the game when RuneLite's side panel opens or closes, and the sidebar zone is
 * simply everything right of the game (just the icon strip when the panel is closed).
 */
final class Zones {
    static final String[] IDS = {"inventory", "minimap", "chat", "sidebar"};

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

    private static String key(String orient, String id, String field) {
        return "rd_zone_" + orient + "_" + id + "_" + field;
    }

    boolean enabled(String orient, String id) {
        return p.getBoolean(key(orient, id, "on"), false);
    }

    void setEnabled(String orient, String id, boolean on) {
        p.edit().putBoolean(key(orient, id, "on"), on).apply();
    }

    /** Pinned to the game area's right edge when it's known (not the sidebar: that's what's beside it). */
    static boolean followsGame(String id) { return "inventory".equals(id) || "minimap".equals(id); }

    /** The sidebar zone is worked out from the game area (nothing to set by hand). */
    static boolean automatic(String id, RectF game) { return "sidebar".equals(id) && game != null; }

    /** Where the zone is in a game view of this size (view coordinates), game area not known. */
    RectF rect(String orient, String id, int viewW, int viewH) {
        return rect(orient, id, new RectF(0, 0, viewW, viewH), null);
    }

    /**
     * Where the zone is. frame: the RuneLite window; game: its game area, or null if not known
     * (zones are pinned to the window's edges then, as they always were). View coordinates.
     */
    RectF rect(String orient, String id, RectF frame, RectF game) {
        if (automatic(id, game)) {
            float left = Math.min(Math.max(game.right, frame.left), frame.right);
            return new RectF(left, frame.top, frame.right, frame.bottom);
        }
        float[] d = defaults(id, (int) frame.width(), (int) frame.height());
        float w = p.getFloat(key(orient, id, "w"), d[0]);
        float h = fullHeight(id) ? frame.height() : p.getFloat(key(orient, id, "h"), d[1]);
        float ay = fullHeight(id) ? 0f : p.getFloat(key(orient, id, "ay"), 0f); // from its top/bottom edge
        float left;
        if (game != null && followsGame(id)) {
            String gx = key(orient, id, "gx"); // distance from the game area's right edge
            if (!p.contains(gx)) {
                // Marked before the game area was known (from the window's edge): the same spot now.
                float ax = p.getFloat(key(orient, id, "ax"), 0f);
                p.edit().putFloat(gx, Math.max(0f, ax - (frame.right - game.right))).apply();
            }
            left = game.right - p.getFloat(gx, 0f) - w;
        } else {
            float ax = p.getFloat(key(orient, id, "ax"), 0f); // distance from its left/right edge
            left = anchoredRight(id) ? frame.right - ax - w : frame.left + ax;
        }
        float top = anchoredBottom(id) ? frame.bottom - ay - h : frame.top + ay;
        return new RectF(left, top, left + w, top + h);
    }

    /** Saves a zone from where its box was left (view coordinates); game: as for rect(). */
    void save(String orient, String id, RectF r, RectF frame, RectF game) {
        if (automatic(id, game)) return;
        float ax = anchoredRight(id) ? frame.right - r.right : r.left - frame.left;
        float ay = anchoredBottom(id) ? frame.bottom - r.bottom : r.top - frame.top;
        SharedPreferences.Editor e = p.edit()
                .putFloat(key(orient, id, "w"), r.width())
                .putFloat(key(orient, id, "h"), r.height())
                .putFloat(key(orient, id, "ax"), Math.max(0f, ax))
                .putFloat(key(orient, id, "ay"), Math.max(0f, ay));
        if (game != null && followsGame(id))
            e.putFloat(key(orient, id, "gx"), Math.max(0f, game.right - r.right));
        else if (followsGame(id))
            e.remove(key(orient, id, "gx")); // worked out again from ax when the game area is known
        e.apply();
    }

    /** A first guess where each panel is, for the player to adjust. */
    private static float[] defaults(String id, int viewW, int viewH) {
        switch (id) {
            case "inventory": return new float[]{viewW * 0.24f, viewH * 0.45f};
            case "minimap": return new float[]{viewW * 0.22f, viewH * 0.30f};
            case "chat": return new float[]{viewW * 0.42f, viewH * 0.28f};
            default: return new float[]{viewW * 0.20f, viewH}; // sidebar
        }
    }

    /** Which kind of zone (if any) a touch at (x, y) lands in; frame / game as for rect(). */
    int at(String orient, float x, float y, RectF frame, RectF game) {
        if (!frame.contains(x, y)) return TouchInputHandler.RD_ZONE_NONE;
        for (String id : IDS)
            if (enabled(orient, id) && rect(orient, id, frame, game).contains(x, y))
                return kind(id);
        return TouchInputHandler.RD_ZONE_NONE;
    }

    static void reset(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_zone_")) e.remove(k);
        e.apply();
    }
}
