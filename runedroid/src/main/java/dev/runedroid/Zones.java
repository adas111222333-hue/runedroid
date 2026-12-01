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

    /** Where the zone is in a game view of this size (view coordinates). */
    RectF rect(String orient, String id, int viewW, int viewH) {
        float[] d = defaults(id, viewW, viewH);
        float w = p.getFloat(key(orient, id, "w"), d[0]);
        float h = fullHeight(id) ? viewH : p.getFloat(key(orient, id, "h"), d[1]);
        float ax = p.getFloat(key(orient, id, "ax"), 0f); // distance from its left/right edge
        float ay = fullHeight(id) ? 0f : p.getFloat(key(orient, id, "ay"), 0f); // from its top/bottom edge
        float left = anchoredRight(id) ? viewW - ax - w : ax;
        float top = anchoredBottom(id) ? viewH - ay - h : ay;
        return new RectF(left, top, left + w, top + h);
    }

    /** Saves a zone from where its box was left (view coordinates). */
    void save(String orient, String id, RectF r, int viewW, int viewH) {
        float ax = anchoredRight(id) ? viewW - r.right : r.left;
        float ay = anchoredBottom(id) ? viewH - r.bottom : r.top;
        p.edit()
                .putFloat(key(orient, id, "w"), r.width())
                .putFloat(key(orient, id, "h"), r.height())
                .putFloat(key(orient, id, "ax"), Math.max(0f, ax))
                .putFloat(key(orient, id, "ay"), Math.max(0f, ay))
                .apply();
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

    /** Which kind of zone (if any) a touch at (x, y) in a game view of this size lands in. */
    int at(String orient, float x, float y, int viewW, int viewH) {
        for (String id : IDS)
            if (enabled(orient, id) && rect(orient, id, viewW, viewH).contains(x, y))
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
