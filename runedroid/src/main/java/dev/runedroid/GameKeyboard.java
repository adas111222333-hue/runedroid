package dev.runedroid;

import android.annotation.SuppressLint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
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
        /** Start moving the on-screen buttons (from the Fn menu). */
        void moveButtons();
        /** Hold Fn: show the keyboard menu over the game. */
        void menu();
    }

    /** Number row shows F1–F12 (survives the keyboard being rebuilt). */
    static boolean fnMode;
    /** ?123 page: the letter keys show symbols instead (back to letters when the keyboard closes). */
    static boolean symMode;
    /** Resize / move mode (from holding Fn): the handle bar is only shown then. */
    static boolean adjusting;
    /** Keyboard Shift, phone-style: 0 off, 1 = just the next key, 2 = caps lock (double-tap). */
    static int shiftMode;
    private static long lastShiftTap;
    private static boolean previewOn;
    private static android.widget.PopupWindow preview;

    // Keys are "name" or "name:width" (in key widths; plain keys are 1). "gap" is empty space.
    // Every row of a layout adds up to the same width, so keys line up (↑ exactly above ↓).
    private static final String[][] FULL = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "="},
            // Phone-style letters: same-width keys, each row stepping right (q, then half a key in).
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "Backspace"},
            {"gap:0.5", "a", "s", "d", "f", "g", "h", "j", "k", "l", "Enter:1.5"},
            {"Shift", "z", "x", "c", "v", "b", "n", "m", ",", "Up", "."},
            {"Fn", "?123", "Tab", "/", "'", "Space:3", "Left", "Down", "Right"},
    };
    /** Split: a left half and a right half, six keys wide each, for two thumbs. */
    private static final String[][] SPLIT_LEFT = {
            {"1", "2", "3", "4", "5", "6"},
            {"Tab", "q", "w", "e", "r", "t"},
            {"gap:1", "a", "s", "d", "f", "g"},
            {"Shift:1.5", "z", "x", "c", "v", "gap:0.5"},
            {"Fn", "?123", "/", "Space:3"},
    };
    private static final String[][] SPLIT_RIGHT = {
            {"7", "8", "9", "0", "-", "="},
            {"y", "u", "i", "o", "p", "Backspace"},
            {"h", "j", "k", "l", "Enter:2"},
            {"b", "n", "m", ",", "Up", "."},
            {"Space:2", "'", "Left", "Down", "Right"},
    };
    private static final String FN_FROM = "1234567890-=";
    /**
     * The ?123 page and hold-for-symbol use the same spots: q is ! (under the 1), a is ~, z is |,
     * and so on. Holding a letter types what that key shows on the ?123 page; holding / types ?.
     * On the ?123 page, Shift's spot is ?. Together with the number row (- =) and the / , . keys
     * that's every symbol on a PC keyboard.
     */
    private static final String SYM_FROM = "qwertyuiopasdfghjklzxcvbnm/";
    private static final String SYM_TO = "!@#$%^&*()~`_+[]{}\\|;:'\"<>?";
    /** How long to hold a letter for its symbol (Gboard's default). */
    private static final int HOLD_MS = 300;

    /** The symbol on this key's spot of the ?123 page (or held), or null. */
    static String symbolFor(String name) {
        if (name.length() != 1) return null;
        int i = SYM_FROM.indexOf(Character.toLowerCase(name.charAt(0)));
        return i < 0 ? null : String.valueOf(SYM_TO.charAt(i));
    }

    private GameKeyboard() {}

    // Keycap colours: warm brown letters, dark chocolate modifiers, gold legends.
    // Set per build from the keyboard colour setting (brown, or dark charcoal).
    private static int ALPHA_FACE, ALPHA_SIDE, MOD_FACE, MOD_SIDE, CASE, CASE_LIP, GRIP;
    private static final int ON_FACE = 0xFFD9A23A, ON_SIDE = 0xFF86601E; // latched Shift / Fn
    private static final int LEGEND = 0xFFFFD54A, LEGEND_ON = 0xFF2A1408;

    private static void applyTheme(MainActivity a, Settings s) {
        String t = s.kbTheme();
        boolean dark = "dark".equals(t) || ("auto".equals(t)
                && (a.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES);
        if (dark) {
            ALPHA_FACE = 0xFF3B3631; ALPHA_SIDE = 0xFF1D1A17;
            MOD_FACE = 0xFF27231F; MOD_SIDE = 0xFF121010;
            CASE = 0xFF0F0D0C; CASE_LIP = 0xFF2E2A26; GRIP = 0xFF8A7A5C;
        } else {
            ALPHA_FACE = 0xFF8E5E45; ALPHA_SIDE = 0xFF5B3828;
            MOD_FACE = 0xFF4A2C22; MOD_SIDE = 0xFF2A1812;
            CASE = 0xFF24160F; CASE_LIP = 0xFF5A3A2A; GRIP = 0xFFB08A50;
        }
    }

    /** What Shift turns each key into, so the keycaps show what you'll actually type. */
    private static final String SHIFT_FROM = "1234567890-=,./'";
    private static final String SHIFT_TO = "!@#$%^&*()_+<>?\"";

    private static final float MIN_SCALE = 0.6f, MAX_SCALE = 1.8f;

    /**
     * Builds the keyboard for the chosen style. The returned view carries its own layout params
     * for the overlay's FrameLayout; outHeight[0] is how much room to take from the bottom of the
     * game (0 for the floating keyboard, which sits on top of the game instead).
     */
    public static View build(MainActivity a, Settings s, Host host, int rootW, int rootH, int[] outHeight) {
        float d = a.getResources().getDisplayMetrics().density;
        if (rootW <= 0 || rootH <= 0) {
            rootW = a.getResources().getDisplayMetrics().widthPixels;
            rootH = a.getResources().getDisplayMetrics().heightPixels;
        }
        boolean portrait = rootH > rootW;
        String orient = portrait ? "port" : "land";
        String style = s.kbStyle();
        applyTheme(a, s);
        previewOn = s.kbPreview();
        hidePreview();
        float scale = clamp(s.kbScale(orient), MIN_SCALE, MAX_SCALE);
        int keyH = Math.round(baseKey(portrait) * scale * d);
        // Bar on top: the full handle bar while adjusting; a slim grip on the floating keyboard
        // so it can always be dragged around; nothing otherwise.
        int barH = adjusting ? Math.round((portrait ? 30 : 26) * d)
                : "float".equals(style) ? Math.round(18 * d) : 0;
        int pad = Math.round(4 * d);
        int panelH = barH + FULL.length * keyH + pad;
        boolean shift = host.isLatched(KeyEvent.KEYCODE_SHIFT_LEFT);
        Ctx c = new Ctx(a, s, host, orient, style, d, keyH, barH, rootW, rootH);

        FrameLayout box = new FrameLayout(a);
        if ("float".equals(style)) {
            int w = Math.round(rootW * clamp(s.kbWidth(orient, style), 0.3f, 1f));
            LinearLayout panel = panel(c, FULL, true, true, shift);
            panel.setAlpha(s.kbFloatOpacity() / 100f);
            box.addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, panelH, Gravity.TOP | Gravity.START);
            float fx = s.kbFloatX(orient), fy = s.kbFloatY(orient);
            lp.leftMargin = Math.round((fx < 0 ? 0.5f : fx) * Math.max(0, rootW - w));
            lp.topMargin = Math.round((fy < 0 ? 1f : fy) * Math.max(0, rootH - panelH));
            box.setLayoutParams(lp);
            box.setTag(R.id.rd_kb_dock, 0);
            outHeight[0] = 0;
        } else {
            box.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelH, Gravity.BOTTOM));
            box.setBackground(new KeyboardCase(d)); // the empty part of the band matches the keyboard
            if ("split".equals(style)) {
                int w = Math.round(rootW * clamp(s.kbWidth(orient, style), 0.25f, 0.5f));
                box.addView(panel(c, SPLIT_LEFT, true, true, shift),
                        new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
                box.addView(panel(c, SPLIT_RIGHT, false, false, shift),
                        new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
            } else if ("one".equals(style)) {
                int w = Math.round(rootW * clamp(s.kbWidth(orient, style), 0.3f, 1f));
                boolean left = s.kbLeft();
                box.addView(panel(c, FULL, left, true, shift),
                        new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, left ? Gravity.START : Gravity.END));
            } else {
                box.addView(panel(c, FULL, true, true, shift),
                        new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            box.setTag(R.id.rd_kb_dock, panelH);
            outHeight[0] = panelH;
        }
        box.setClickable(true); // touches on the keyboard never reach the game
        return box;
    }

    private static int baseKey(boolean portrait) {
        return portrait ? 50 : 36;
    }

    /** How much room the keyboard takes from the bottom of the game (0 when floating). */
    public static int dockHeight(View kb) {
        Object t = kb == null ? null : kb.getTag(R.id.rd_kb_dock);
        return t instanceof Integer ? (Integer) t : 0;
    }

    private static final class Ctx {
        final MainActivity a; final Settings s; final Host host;
        final String orient, style;
        final float d;
        final int keyH, barH, rootW, rootH;
        final boolean holdSymbols;

        Ctx(MainActivity a, Settings s, Host host, String orient, String style, float d, int keyH, int barH, int rootW, int rootH) {
            this.a = a; this.s = s; this.host = host; this.orient = orient; this.style = style;
            this.d = d; this.keyH = keyH; this.barH = barH; this.rootW = rootW; this.rootH = rootH;
            this.holdSymbols = s.kbHoldSymbols();
        }

        boolean portrait() { return rootH > rootW; }
    }

    /**
     * One block of keys with its top bar. handleRight = the resize handle goes on the right end of
     * the bar (the side facing the middle of the screen); withStyle = this bar has the Done button.
     */
    private static LinearLayout panel(Ctx c, String[][] rows, boolean handleRight, boolean withStyle, boolean shift) {
        LinearLayout kb = new LinearLayout(c.a);
        kb.setOrientation(LinearLayout.VERTICAL);
        kb.setBackground(new KeyboardCase(c.d));
        int pad = Math.round(4 * c.d);
        kb.setPadding(pad, 0, pad, pad);
        kb.setClickable(true);
        if (adjusting)
            kb.addView(bar(c, handleRight, withStyle), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.barH));
        else if ("float".equals(c.style))
            kb.addView(grip(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.barH));
        else
            kb.setPadding(pad, pad, pad, pad);
        for (int ri = 0; ri < rows.length; ri++) {
            LinearLayout r = new LinearLayout(c.a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER);
            for (String spec : rows[ri]) {
                String name = spec;
                float weight = 1f;
                int colon = spec.indexOf(':');
                if (colon > 0) {
                    name = spec.substring(0, colon);
                    weight = Float.parseFloat(spec.substring(colon + 1));
                }
                boolean letter = name.length() == 1 && Character.isLetter(name.charAt(0));
                if (ri == 0 && fnMode && name.length() == 1 && FN_FROM.indexOf(name.charAt(0)) >= 0)
                    name = "F" + (FN_FROM.indexOf(name.charAt(0)) + 1);
                else if (symMode && letter)
                    name = symbolFor(name);
                else if (symMode && "Shift".equals(name))
                    name = "?";
                else if (fnMode && ("c".equals(name) || "v".equals(name) || "x".equals(name)))
                    name = "c".equals(name) ? "Copy" : "v".equals(name) ? "Paste" : "Cut"; // the usual Ctrl+C / V / X
                // Hold for a symbol: letters and / (not on the ?123 page, not on Copy / Paste / Cut).
                String holdSym = c.holdSymbols && !symMode && (letter || "/".equals(name)) && name.length() == 1
                        ? symbolFor(name) : null;
                r.addView(key(c.a, c.host, name, c.keyH, c.d, shift, weight, holdSym));
            }
            // Rows share the height, so they stretch live while you drag the resize handle.
            kb.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        return kb;
    }

    // ------------------------------------------------------------------ top bar: style, move, resize

    @SuppressLint("ClickableViewAccessibility")
    private static View bar(Ctx c, boolean handleRight, boolean withStyle) {
        LinearLayout bar = new LinearLayout(c.a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        boolean floating = "float".equals(c.style);

        TextView handle = chip(c, "⤡");
        handle.setTextSize(TypedValue.COMPLEX_UNIT_PX, c.barH * 0.75f);
        handle.setOnTouchListener(resizer(c, handleRight));
        if (!handleRight) bar.addView(handle, chipLp());

        // The middle of the bar: a hint, and on the floating keyboard the grip you drag to move it.
        TextView grip = new TextView(c.a);
        grip.setGravity(Gravity.CENTER);
        grip.setSingleLine(true);
        grip.setText(floating ? "• • •  drag here to move  • • •" : "drag ⤡ to resize");
        OsrsStyle.text(grip, GRIP);
        grip.setTextSize(TypedValue.COMPLEX_UNIT_PX, c.barH * 0.44f);
        if (floating) grip.setOnTouchListener(mover(c));
        bar.addView(grip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        if (withStyle) {
            TextView done = chip(c, "Done");
            done.setTextColor(0xFF2A1408);
            done.setShadowLayer(0, 0, 0, 0);
            done.setBackground(new OsrsStyle.Keycap(c.d, ON_FACE, ON_SIDE));
            done.setOnClickListener(v -> {
                adjusting = false;
                c.host.refresh();
            });
            bar.addView(done, chipLp());
        }

        if (handleRight) bar.addView(handle, chipLp());
        return bar;
    }

    /** The floating keyboard's always-there grip: drag it to move the keyboard. */
    @SuppressLint("ClickableViewAccessibility")
    private static View grip(Ctx c) {
        TextView g = new TextView(c.a);
        g.setGravity(Gravity.CENTER);
        g.setText("• • • • •");
        g.setIncludeFontPadding(false);
        g.setTextColor(GRIP);
        g.setTextSize(TypedValue.COMPLEX_UNIT_PX, c.barH * 0.6f);
        g.setOnTouchListener(mover(c));
        return g;
    }

    static final String MENU_TAG = "rd_kb_menu";

    /**
     * Hold Fn: the keyboard menu, an Old School panel over the game (like quick settings):
     * style, resize / move, key colours, key pop-up, side, move the on-screen buttons, and all
     * keyboard settings. Tapping outside closes it.
     */
    static View menuPanel(MainActivity a, Host host, int viewW, Runnable close) {
        Settings s = new Settings(a);
        GamePanel m = new GamePanel(a, MENU_TAG, a.getString(R.string.rd_kb_menu_title), viewW, 4, close);
        // Style: four tiles, the one in use is red.
        for (String st : Settings.KB_STYLES)
            m.tile(styleName(st), st.equals(s.kbStyle()), () -> {
                s.setKbStyle(st);
                close.run();
                host.refresh();
            });
        m.newRow();
        m.tile(a.getString(R.string.rd_kb_menu_resize), false, () -> {
            adjusting = true;
            close.run();
            host.refresh();
        });
        boolean darkNow = MOD_FACE == 0xFF27231F; // what's showing now ("auto" follows dark mode)
        m.tile(a.getString(R.string.rd_kb_menu_dark), darkNow, () -> {
            s.setKbTheme(darkNow ? "brown" : "dark");
            close.run();
            host.refresh();
        });
        boolean preview = s.kbPreview();
        m.tile(a.getString(R.string.rd_kb_menu_preview), preview, () -> {
            s.raw().edit().putBoolean(Settings.KB_PREVIEW, !preview).apply();
            close.run();
            host.refresh();
        });
        if ("one".equals(s.kbStyle()))
            m.tile(a.getString(s.kbLeft() ? R.string.rd_kb_menu_right : R.string.rd_kb_menu_left), false, () -> {
                s.setKbLeft(!s.kbLeft());
                close.run();
                host.refresh();
            });
        m.newRow();
        m.tile(a.getString(R.string.rd_kb_menu_buttons), false, () -> {
            close.run();
            host.moveButtons();
        });
        boolean holdSyms = s.kbHoldSymbols();
        m.tile(a.getString(R.string.rd_kb_menu_hold_symbols), holdSyms, () -> {
            s.raw().edit().putBoolean(Settings.KB_HOLD_SYMBOLS, !holdSyms).apply();
            close.run();
            host.refresh();
        });
        m.tile(a.getString(R.string.rd_kb_menu_settings), false, () -> {
            close.run();
            ControlOverlay.startFromGame(a, SettingsActivity.fromGame(a).putExtra(SettingsActivity.EXTRA_SCROLL_TO, Settings.KB_STYLE), false);
        });
        return m.scrim;
    }

    private static String styleName(String style) {
        switch (style) {
            case "split": return "Split";
            case "one": return "One-handed";
            case "float": return "Floating";
            default: return "Full width";
        }
    }

    private static TextView chip(Ctx c, String text) {
        TextView t = new TextView(c.a);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        OsrsStyle.text(t, LEGEND);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, c.barH * 0.52f);
        int ph = Math.round(12 * c.d);
        t.setPadding(ph, 0, ph, 0);
        return t;
    }

    private static LinearLayout.LayoutParams chipLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** The keyboard's outer view (what the overlay holds), from any view inside it. */
    private static View box(View v) {
        View p = v;
        while (p.getTag(R.id.rd_kb_dock) == null && p.getParent() instanceof View)
            p = (View) p.getParent();
        return p;
    }

    /**
     * ⤡: drag up/down for taller/shorter keys, sideways for wider/narrower (not on full width).
     * The keyboard stretches live; it's rebuilt with the new size when you let go.
     */
    @SuppressLint("ClickableViewAccessibility")
    private static View.OnTouchListener resizer(Ctx c, boolean handleRight) {
        final float[] start = new float[2];
        final int[] startSize = new int[4]; // box w, box h, panel w, box top
        return (v, e) -> {
            View box = box(v);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
            boolean floating = "float".equals(c.style), full = "full".equals(c.style);
            boolean split = "split".equals(c.style);
            float base = FULL.length * baseKey(c.portrait()) * c.d;
            int fixed = c.barH + Math.round(4 * c.d);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    startSize[0] = box.getWidth();
                    startSize[1] = box.getHeight();
                    startSize[2] = ((ViewGroup) box).getChildAt(0).getWidth();
                    startSize[3] = lp.topMargin;
                    v.setAlpha(0.6f);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    int minH = fixed + Math.round(base * MIN_SCALE);
                    int maxH = Math.max(minH, Math.min(Math.round(c.rootH * 0.7f), fixed + Math.round(base * MAX_SCALE)));
                    int h = Math.round(clamp(startSize[1] - dy, minH, maxH)); // drag up = taller
                    lp.height = h;
                    if (floating) lp.topMargin = Math.max(0, startSize[3] + startSize[1] - h); // bottom stays put
                    if (!full) {
                        float minW = split ? 0.25f : 0.3f, maxW = split ? 0.5f : 1f;
                        int w = Math.round(clamp(startSize[2] + (handleRight ? dx : -dx), c.rootW * minW, c.rootW * maxW));
                        if (floating) {
                            lp.width = w;
                        } else {
                            ViewGroup g = (ViewGroup) box;
                            for (int i = 0; i < g.getChildCount(); i++) g.getChildAt(i).getLayoutParams().width = w;
                        }
                    }
                    box.setLayoutParams(lp);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    v.setAlpha(1f);
                    float scale = clamp((lp.height - fixed) / base, MIN_SCALE, MAX_SCALE);
                    View panel = ((ViewGroup) box).getChildAt(0);
                    float width = full ? 1f : (floating ? lp.width : panel.getLayoutParams().width) / (float) c.rootW;
                    c.s.setKbSize(c.orient, c.style, scale, width);
                    if (floating) saveFloatPos(c, lp);
                    box.post(c.host::refresh); // rebuild with the new size (key labels sized to match)
                    return true;
                }
            }
            return true;
        };
    }

    /** The floating keyboard's grip: drag to move it anywhere on the game. */
    @SuppressLint("ClickableViewAccessibility")
    private static View.OnTouchListener mover(Ctx c) {
        final float[] off = new float[2];
        return (v, e) -> {
            View box = box(v);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    off[0] = lp.leftMargin - e.getRawX();
                    off[1] = lp.topMargin - e.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    lp.leftMargin = Math.round(clamp(e.getRawX() + off[0], 0, Math.max(0, c.rootW - box.getWidth())));
                    lp.topMargin = Math.round(clamp(e.getRawY() + off[1], 0, Math.max(0, c.rootH - box.getHeight())));
                    box.setLayoutParams(lp);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    saveFloatPos(c, lp);
                    return true;
            }
            return true;
        };
    }

    private static void saveFloatPos(Ctx c, FrameLayout.LayoutParams lp) {
        int freeX = c.rootW - lp.width, freeY = c.rootH - lp.height;
        c.s.setKbFloatPos(c.orient, freeX > 0 ? lp.leftMargin / (float) freeX : 0f, freeY > 0 ? lp.topMargin / (float) freeY : 0f);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** A modifier was latched or let go (from here or an on-screen button): update the keyboard. */
    public static void sync(View kb, int keyCode, boolean down) {
        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT && !down) shiftMode = 0;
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
            Object h = t.getTag(R.id.rd_key_code);
            setLegend(t, legend(name, shift), h instanceof Integer ? (Integer) h : t.getHeight());
        }
    }

    private static String legend(String name, boolean shift) {
        if ("shift".equalsIgnoreCase(name)) return shiftMode == 2 ? "⇪" : "⇧"; // ⇪ = caps lock
        String label = Keys.label(name);
        if (label.length() != 1) return label;
        char c = label.charAt(0);
        if (Character.isLetter(c)) return shift ? label.toUpperCase() : label.toLowerCase();
        int i = SHIFT_FROM.indexOf(c);
        return shift && i >= 0 ? String.valueOf(SHIFT_TO.charAt(i)) : label;
    }

    private static boolean isModifier(String name) {
        switch (name) {
            case "Shift": case "Fn": case "?123": case "Tab": case "Backspace": case "Enter": case "Space":
            case "Up": case "Down": case "Left": case "Right":
                return true;
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    private static TextView key(MainActivity a, Host host, String name, int keyH, float density, boolean shift, float weight,
                                String holdSym) {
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

        k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight));
        k.setTag(R.id.rd_key_code, keyH); // legend sizes are worked out from the key height

        if (name.equals("gap")) { // empty space (e.g. the half-key step in front of "a")
            k.setBackground(null);
            return k;
        }
        if (name.equals("Fn")) {
            // "Fn ⚙": the little gear says holding it opens the keyboard menu.
            android.text.SpannableString fn = new android.text.SpannableString("Fn ⚙");
            fn.setSpan(new android.text.style.RelativeSizeSpan(0.75f), 3, 4, 0);
            k.setText(fn);
            k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * 0.32f);
            paintLatched(k, fnMode);
            // Tap: number row ⇄ F1–F12. Hold (half a second): the keyboard menu. Timed here rather
            // than with Android's long-press, so nothing else on screen can get in its way.
            final Runnable[] hold = new Runnable[1];
            final boolean[] held = new boolean[1];
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        held[0] = false;
                        shape(v).setPressed(true);
                        hold[0] = () -> {
                            held[0] = true;
                            shape(v).setPressed(false);
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                            host.menu();
                        };
                        v.postDelayed(hold[0], 450);
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.removeCallbacks(hold[0]);
                        shape(v).setPressed(false);
                        if (!held[0]) {
                            fnMode = !fnMode;
                            host.refresh();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.removeCallbacks(hold[0]);
                        shape(v).setPressed(false);
                        return true;
                    default:
                        return true;
                }
            });
            return k;
        }

        if (name.equals("?123")) {
            // Tap: letters ⇄ symbols, like a phone keyboard.
            setLegend(k, symMode ? "ABC" : "?123", keyH);
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        shape(v).setPressed(true);
                        return true;
                    case MotionEvent.ACTION_UP:
                        shape(v).setPressed(false);
                        symMode = !symMode;
                        // The keyboard's own Shift goes off (the ?123 page has no Shift key to undo it).
                        if (symMode && shiftMode != 0 && host.isLatched(KeyEvent.KEYCODE_SHIFT_LEFT)) {
                            shiftMode = 0;
                            host.toggleLatch(KeyEvent.KEYCODE_SHIFT_LEFT);
                        }
                        host.refresh();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        shape(v).setPressed(false);
                        return true;
                }
                return true;
            });
            return k;
        }

        // Symbol keys type exactly what they show, whatever Shift is doing: ! is Shift+1, [ is [
        // even with Shift held. Every key on the ?123 page works this way.
        final int[] lit = symMode || Keys.code(name) < 0 ? Keys.literal(name) : null;
        if (lit != null) {
            setLegend(k, name, keyH);
            final boolean[] flipped = new boolean[1];
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        flipped[0] = literalDown(a.getLorieView(), host, lit);
                        shape(v).setPressed(true);
                        liftLegend((TextView) v, true, density);
                        showPreview((TextView) v);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        literalUp(a.getLorieView(), lit, flipped[0]);
                        shape(v).setPressed(false);
                        liftLegend((TextView) v, false, density);
                        hidePreview();
                        return true;
                }
                return true;
            });
            return k;
        }

        final int shortcut = Keys.shortcut(name);
        if (shortcut >= 0) { // Copy / Paste / Cut: one tap = that one shortcut
            setLegend(k, name, keyH);
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        shape(v).setPressed(true);
                        return true;
                    case MotionEvent.ACTION_UP:
                        Keys.sendShortcut(a.getLorieView(), shortcut);
                        // fall through
                    case MotionEvent.ACTION_CANCEL:
                        shape(v).setPressed(false);
                        return true;
                }
                return true;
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
                if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT) {
                    tapShift(host, v);
                    return;
                }
                host.toggleLatch(keyCode);
                paintLatched(k, host.isLatched(keyCode));
            });
        } else if (holdSym != null) {
            // Tap = the letter (typed when you let go, since it can't be taken back), hold = its
            // symbol, typed once at the moment the buzz says so. Letting go after that types nothing.
            final int[] holdLit = Keys.literal(holdSym);
            cap.setHint(holdSym, (LEGEND & 0x00FFFFFF) | 0xB0000000, keyH * 0.22f);
            final Runnable[] timer = new Runnable[1];
            final boolean[] held = new boolean[1];
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        held[0] = false;
                        shape(v).setPressed(true);
                        liftLegend((TextView) v, true, density);
                        showPreview((TextView) v);
                        timer[0] = () -> {
                            held[0] = true;
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                            com.termux.x11.LorieView lv = a.getLorieView();
                            literalUp(lv, holdLit, literalDown(lv, host, holdLit));
                            showPreview((TextView) v, holdSym);
                            releaseOneShotShift(host);
                        };
                        v.postDelayed(timer[0], HOLD_MS);
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.removeCallbacks(timer[0]);
                        if (!held[0]) {
                            a.getLorieView().sendKeyEvent(0, keyCode, true);
                            a.getLorieView().sendKeyEvent(0, keyCode, false);
                            releaseOneShotShift(host);
                        }
                        // fall through
                    case MotionEvent.ACTION_CANCEL:
                        v.removeCallbacks(timer[0]);
                        shape(v).setPressed(false);
                        liftLegend((TextView) v, false, density);
                        hidePreview();
                        return true;
                }
                return true;
            });
        } else {
            k.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        a.getLorieView().sendKeyEvent(0, keyCode, true);
                        shape(v).setPressed(true);
                        liftLegend((TextView) v, true, density);
                        showPreview((TextView) v);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, keyCode, false);
                        shape(v).setPressed(false);
                        liftLegend((TextView) v, false, density);
                        hidePreview();
                        releaseOneShotShift(host);
                        return true;
                }
                return true;
            });
        }
        return k;
    }

    /** One-shot Shift lets go after one key, like a phone keyboard. */
    private static void releaseOneShotShift(Host host) {
        if (shiftMode == 1 && host.isLatched(KeyEvent.KEYCODE_SHIFT_LEFT)) {
            shiftMode = 0;
            host.toggleLatch(KeyEvent.KEYCODE_SHIFT_LEFT);
        }
    }

    /**
     * Presses a symbol the way a keyboard types it: Shift goes down for ! @ # …, or briefly up for
     * [ ; ' … if Shift happens to be held. Returns whether Shift was flipped (for literalUp).
     */
    private static boolean literalDown(com.termux.x11.LorieView lv, Host host, int[] lit) {
        if (lv == null) return false;
        boolean needShift = lit[1] != 0;
        boolean flip = needShift != host.isLatched(KeyEvent.KEYCODE_SHIFT_LEFT);
        if (flip) lv.sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, needShift);
        lv.sendKeyEvent(0, lit[0], true);
        return flip;
    }

    private static void literalUp(com.termux.x11.LorieView lv, int[] lit, boolean flipped) {
        if (lv == null) return;
        lv.sendKeyEvent(0, lit[0], false);
        if (flipped) lv.sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, lit[1] == 0);
    }

    /**
     * Keyboard Shift works like a phone's: tap = the next key only, double-tap = caps lock (⇪),
     * tap again to turn it off. (The on-screen ⇧ button still just holds Shift, for dropping.)
     */
    private static void tapShift(Host host, View key) {
        long now = android.os.SystemClock.uptimeMillis();
        boolean latched = host.isLatched(KeyEvent.KEYCODE_SHIFT_LEFT);
        if (latched && shiftMode == 1 && now - lastShiftTap < 400) {
            shiftMode = 2; // double-tap: stay on
            relabel(box(key), true);
        } else if (latched) {
            shiftMode = 0;
            host.toggleLatch(KeyEvent.KEYCODE_SHIFT_LEFT);
        } else {
            shiftMode = 1;
            host.toggleLatch(KeyEvent.KEYCODE_SHIFT_LEFT);
        }
        lastShiftTap = now;
    }

    /** A big copy of the key above your finger, so you can see what you're pressing. */
    private static void showPreview(TextView k) {
        showPreview(k, k.getText());
    }

    private static void showPreview(TextView k, CharSequence t) {
        if (!previewOn || t.length() != 1 || "▲▼◀▶⌫⇧⇪".contains(t)) return;
        hidePreview();
        float d = k.getResources().getDisplayMetrics().density;
        int w = Math.round(Math.max(k.getWidth() * 1.3f, 44 * d)), h = Math.round(k.getHeight() * 1.5f);
        TextView big = new TextView(k.getContext());
        big.setText(t);
        big.setGravity(Gravity.CENTER);
        big.setIncludeFontPadding(false);
        big.setTypeface(Character.isLetterOrDigit(t.charAt(0)) ? k.getTypeface() : android.graphics.Typeface.DEFAULT_BOLD);
        big.setTextColor(LEGEND);
        big.setShadowLayer(0.01f, 2 * d, 2 * d, 0xFF1A0C05);
        big.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.5f);
        big.setPadding(0, 0, 0, Math.round(3 * d));
        big.setBackground(new OsrsStyle.Keycap(d, ALPHA_FACE, ALPHA_SIDE));
        preview = new android.widget.PopupWindow(big, w, h, false);
        preview.setTouchable(false);
        preview.setAnimationStyle(0);
        int[] at = new int[2];
        k.getLocationInWindow(at);
        try {
            preview.showAtLocation(k, Gravity.NO_GRAVITY, at[0] + (k.getWidth() - w) / 2, at[1] - h - Math.round(4 * d));
        } catch (Exception e) {
            preview = null;
        }
    }

    private static void hidePreview() {
        if (preview != null) {
            try { preview.dismiss(); } catch (Exception ignored) {}
            preview = null;
        }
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
        boolean digit = alnum && Character.isDigit(text.charAt(0));
        k.setTypeface(digit ? OsrsStyle.digits(k.getContext())
                : word || alnum ? boldPixel(k.getContext()) : android.graphics.Typeface.DEFAULT_BOLD);
        k.setTextSize(TypedValue.COMPLEX_UNIT_PX, keyH * (word ? 0.32f : digit ? 0.4f : alnum ? 0.5f : arrow ? 0.36f : 0.48f));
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
            // Plain, with a little light along the top instead of edge lines.
            p.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.top + 24 * d,
                    OsrsStyle.shade(CASE, 0.06f), CASE, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(b, p);
            p.setShader(null);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
}
