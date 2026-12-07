package dev.runedroid;

import android.app.Activity;
import android.content.Intent;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.input.TouchInputHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * The quick settings panel over the game (⚙ button, or long-press 🖱): the things you'd want to
 * change mid-game, each one tap, applied right away. Everything else is in the full settings.
 */
final class QuickSettings {
    static final String TAG = "rd_quick", SCROLL_TAG = "rd_quick_scroll";

    /** What the panel needs from the on-screen buttons. */
    interface Host {
        void close();
        boolean isOpen();
        /** Something changed: draw the panel again. */
        void reopen();
        /** The buttons changed (size, camera style, keyboard type): rebuild them, panel stays open. */
        void rebuildButtons();
        void touchModeChanged();
        void toggleKeyboard();
        void moveButtons();
        /** Move mode with the zones panel open, for this screen layout. */
        void editZones();
        /** Shows / hides RuneLite's sidebar (its Ctrl+F11 shortcut). */
        void runeliteSidebar();
        void applyVisibility();
        void applyDisplay();
        void applySustained();
        void howTo();
        /** The stats corner setting changed. */
        void toggleStats();
        /** AFK screen: black, or the game small in the middle. */
        void startAfk(boolean mini);
    }

    private final Activity a;
    private final Settings s;
    private final Host h;
    private final float d;
    private final int cols;

    /** "Stop game" asks for a second tap; this is when the first one was. */
    private static long stopArmedAt;

    private QuickSettings(Activity a, Settings s, Host h, int cols) {
        this.a = a;
        this.s = s;
        this.h = h;
        this.d = a.getResources().getDisplayMetrics().density;
        this.cols = cols;
    }

    /** The panel on a dimmed backdrop filling the overlay; tapping the backdrop closes it. */
    static View build(Activity a, Settings s, Host h, int viewW, int viewH) {
        float d = a.getResources().getDisplayMetrics().density;
        int pw = Math.min(viewW - Math.round(24 * d), Math.round(640 * d));
        int cols = pw >= 520 * d ? 4 : 3;
        return new QuickSettings(a, s, h, cols).backdrop(pw);
    }

    private View backdrop(int pw) {
        FrameLayout scrim = new FrameLayout(a);
        scrim.setTag(TAG);
        scrim.setBackgroundColor(0xA0000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> h.close());
        scrim.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // A game interface panel: stone, thin outline and bevel.
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(OsrsStyle.panel(a));
        panel.setClickable(true); // taps on the panel don't close it
        panel.setPadding(dp(14), dp(8), dp(14), dp(14));
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(pw, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        flp.setMargins(0, dp(12), 0, dp(12));
        scrim.addView(panel, flp);

        // Title bar: name on the left, ✕ on the right.
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(a);
        title.setText(R.string.rd_qs_title);
        OsrsStyle.text(title, OsrsStyle.ORANGE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = new TextView(a);
        close.setText("✕"); // ✕
        close.setGravity(Gravity.CENTER);
        OsrsStyle.text(close, OsrsStyle.ORANGE);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        close.setBackground(new OsrsStyle.Bevel(a, false)); // the game's square close button
        close.setOnClickListener(v -> { buzz(v); h.close(); });
        bar.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
        panel.addView(bar);

        // Battery and temperature (and battery mode when it's on).
        // Tap it to switch between °C and °F.
        Object[] dev = ControlOverlay.deviceTemperature();
        float devC = dev == null ? Float.NaN : (Float) dev[1];
        TextView status = new TextView(a);
        status.setText(statusLine(dev));
        boolean warm = ControlOverlay.temperature >= 43f || devC >= 48f;
        OsrsStyle.text(status, warm ? 0xFFFF6A3D : OsrsStyle.DIM);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setPadding(dp(2), 0, 0, dp(2));
        status.setOnClickListener(v -> {
            ControlOverlay.fahrenheit = !ControlOverlay.fahrenheit;
            s.setString(Settings.TEMP_UNIT, ControlOverlay.fahrenheit ? "f" : "c");
            h.reopen();
        });
        panel.addView(status);

        ScrollView scroll = new ScrollView(a);
        scroll.setTag(SCROLL_TAG); // redrawing the panel keeps its scroll position
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Most used first: sound, the clients, AFK, apps beside the game; then how you control
        // the game (touch, then the buttons and zones on screen), the keyboard, the picture, and leaving.
        sound(body);
        if (XTiler.active) twoClients(body);
        afk(body);
        beside(body);
        touch(body);
        if (ControlOverlay.mouseConnected() || s.mouseLock()) mouse(body);
        buttons(body);
        layouts(body);
        keyboard(body);
        display(body);
        game(body);
        return scrim;
    }

    // ------------------------------------------------------------------ sections

    private void sound(LinearLayout body) {
        header(body, R.string.rd_qs_sound);
        List<View> t = new ArrayList<>();
        if (!s.sound()) {
            t.add(tile("", str(R.string.rd_qs_sound_master_off), false, () -> {
                s.setSound(true);
                Toast.makeText(a, R.string.rd_qs_sound_next_start, Toast.LENGTH_LONG).show();
                h.reopen();
            }));
            grid(body, t, 1);
            return;
        }
        String from = s.soundFrom();
        if (XTiler.active) {
            Paths vp = new Paths(a);
            body.addView(slider(name(vp.credentials(), R.string.rd_qs_client1), s.gameVolume(1), v -> s.setGameVolume(1, v)));
            body.addView(slider(name(vp.credentials2(), R.string.rd_qs_client2), s.gameVolume(2), v -> s.setGameVolume(2, v)));
        } else {
            body.addView(slider(str(R.string.rd_qs_volume), s.gameVolume(1), v -> s.setGameVolume(1, v)));
        }
        if (XTiler.active) { // two clients: whose sound
            Paths p = new Paths(a);
            t.add(choice(str(R.string.rd_qs_sound_follow_label), str(R.string.rd_qs_sound_follow), from, Settings.SOUND_FOLLOW));
            t.add(choice(str(R.string.rd_qs_client1), name(p.credentials(), R.string.rd_qs_client1), from, "1"));
            t.add(choice(str(R.string.rd_qs_client2), name(p.credentials2(), R.string.rd_qs_client2), from, "2"));
            t.add(choice("", str(R.string.rd_qs_sound_both), from, Settings.SOUND_BOTH));
            t.add(choice("", str(R.string.rd_qs_off), from, Settings.SOUND_OFF));
            grid(body, t, Math.min(cols, 3));
        } else {
            boolean on = !Settings.SOUND_OFF.equals(from);
            t.add(tile("", str(R.string.rd_qs_on), on, () -> { if (!on) s.setSoundFrom(s.soundFromLast()); h.reopen(); }));
            t.add(tile("", str(R.string.rd_qs_off), !on, () -> { s.setSoundFrom(Settings.SOUND_OFF); h.reopen(); }));
            grid(body, t, 2);
        }
    }

    /** Button layouts: three saved sets of buttons; tap to switch, hold to rename. */
    private void layouts(LinearLayout body) {
        header(body, R.string.rd_qs_layouts);
        android.content.SharedPreferences p = s.raw();
        int active = ButtonLayouts.active(p);
        List<View> t = new ArrayList<>();
        for (int n = 1; n <= ButtonLayouts.SLOTS; n++) {
            final int slot = n;
            String nm = ButtonLayouts.name(p, n, a.getString(R.string.rd_qs_layout_n, n));
            View tile = tile("", nm, n == active, () -> {
                if (slot == ButtonLayouts.active(p)) return;
                ButtonLayouts.switchTo(p, slot);
                h.rebuildButtons();
            });
            tile.setOnLongClickListener(v -> { rename(slot, nm); return true; });
            t.add(tile);
        }
        grid(body, t, 3);
        hint(body, R.string.rd_qs_layouts_hint);
    }

    private void rename(int slot, String current) {
        android.widget.EditText e = new android.widget.EditText(a);
        e.setText(current);
        e.setSingleLine(true);
        e.setSelectAllOnFocus(true);
        new androidx.appcompat.app.AlertDialog.Builder(a)
                .setTitle(R.string.rd_qs_layout_rename)
                .setView(e)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    ButtonLayouts.rename(s.raw(), slot, e.getText().toString());
                    h.reopen();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** A volume slider: name, the game's sunken groove with a green orb, percent. */
    private View slider(String label, int value, java.util.function.IntConsumer set) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(4), dp(4), dp(4));
        TextView name = new TextView(a);
        name.setText(label);
        OsrsStyle.text(name, OsrsStyle.ORANGE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.SeekBar bar = new android.widget.SeekBar(a);
        bar.setMax(100);
        bar.setProgress(value);
        bar.setProgressDrawable(androidx.core.content.ContextCompat.getDrawable(a, R.drawable.rd_slider_track));
        bar.setThumb(androidx.core.content.ContextCompat.getDrawable(a, R.drawable.rd_slider_orb));
        bar.setSplitTrack(false);
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(40), 1f));
        TextView pct = new TextView(a);
        pct.setText(value + "%");
        OsrsStyle.text(pct, OsrsStyle.YELLOW);
        pct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        pct.setGravity(Gravity.END);
        row.addView(pct, new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int v, boolean user) {
                pct.setText(v + "%");
                if (user) set.accept(v);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
        });
        return row;
    }

    /** "🔋 76% · charging · battery 34°C · device 41°C · battery mode". */
    private String statusLine(Object[] dev) {
        StringBuilder b = new StringBuilder("\uD83D\uDD0B ");
        int level = ControlOverlay.batteryLevel;
        b.append(level >= 0 ? level + "%" : "?");
        if (ControlOverlay.charging) b.append("  \u00B7  ").append(str(R.string.rd_qs_charging));
        if (!Float.isNaN(ControlOverlay.temperature))
            b.append("  \u00B7  ").append(a.getString(R.string.rd_qs_temp_battery, ControlOverlay.formatTemp(ControlOverlay.temperature)));
        if (dev != null)
            b.append("  \u00B7  ").append(a.getString("cpu".equals(dev[0]) ? R.string.rd_qs_temp_cpu : R.string.rd_qs_temp_device,
                    ControlOverlay.formatTemp((Float) dev[1])));
        else if (android.os.Build.VERSION.SDK_INT >= 29) {
            // No readable sensor: Android's own heat level instead.
            android.os.PowerManager pm = a.getSystemService(android.os.PowerManager.class);
            int t = pm == null ? 0 : pm.getCurrentThermalStatus();
            int[] names = {R.string.rd_qs_heat_0, R.string.rd_qs_heat_1, R.string.rd_qs_heat_2, R.string.rd_qs_heat_3,
                    R.string.rd_qs_heat_4, R.string.rd_qs_heat_4, R.string.rd_qs_heat_4};
            b.append("  \u00B7  ").append(a.getString(R.string.rd_qs_heat, str(names[Math.max(0, Math.min(6, t))])));
        }
        if (Settings.lowBatteryNow && s.lowBatteryMode()) b.append("  \u00B7  ").append(str(R.string.rd_qs_battery_mode_active));
        return b.toString();
    }

    private View choice(String label, String value, String current, String mine) {
        return tile(label, value, mine.equals(current), () -> { s.setSoundFrom(mine); h.reopen(); });
    }

    private void twoClients(LinearLayout body) {
        header(body, R.string.rd_qs_two);
        Paths p = new Paths(a);
        String want = XTiler.wanted();
        int run = XTiler.running, st = XTiler.starting;
        List<View> t = new ArrayList<>();
        for (int n = 1; n <= 2; n++) {
            final int c = n;
            boolean up = (run & 1 << n) != 0, wanted = want.contains(String.valueOf(n));
            int state = up && (st & 1 << n) == 0 ? R.string.rd_qs_client_playing
                    : up || wanted ? R.string.rd_qs_client_starting : R.string.rd_qs_client_closed;
            String nm = name(n == 1 ? p.credentials() : p.credentials2(), n == 1 ? R.string.rd_qs_client1 : R.string.rd_qs_client2);
            t.add(tile(nm, str(state), up || wanted, () -> openOrClose(c, nm, up || wanted)));
        }
        grid(body, t, 2);
        hint(body, R.string.rd_qs_client_hint);

        if ((run & 6) == 6) { // both open
            List<View> v = new ArrayList<>();
            v.add(tile(str(R.string.rd_qs_screen), str(XTiler.solo ? R.string.rd_qs_solo : R.string.rd_qs_both_clients), XTiler.solo, () -> {
                XTiler.solo = !XTiler.solo;
                XTiler.autoSolo = false; // your choice now: stays until you change it
                XTiler.refit = true;
                XTiler.poke();
                h.reopen();
            }));
            // Side by side or one above the other, for the way the screen is turned now.
            View deco = a.getWindow().getDecorView();
            boolean portrait = deco.getHeight() > deco.getWidth();
            boolean sideNow = XTiler.sideBySide == 1;
            v.add(tile(str(R.string.rd_qs_layout), str(sideNow ? R.string.rd_qs_side : R.string.rd_qs_stacked), false, () -> {
                s.setTwoLayout(portrait, sideNow ? Settings.LAYOUT_STACK : Settings.LAYOUT_SIDE);
                h.applyDisplay();
                XTiler.poke();
                h.reopen();
            }));
            v.add(tile("", str(R.string.rd_qs_swap), false, () -> {
                XTiler.swapped = !XTiler.swapped;
                XTiler.poke();
                Toast.makeText(a, R.string.rd_qs_swapped, Toast.LENGTH_SHORT).show();
            }));
            grid(body, v, 3);
        }
    }

    /** Opens or closes client n (start-runelite.sh does the actual starting and closing). */
    private void openOrClose(int n, String name, boolean isOpen) {
        String want = XTiler.wanted(), me = String.valueOf(n), other = String.valueOf(3 - n);
        boolean otherOpen = (XTiler.running & 1 << (3 - n)) != 0 || want.contains(other);
        if (isOpen) {
            if (!otherOpen) {
                Toast.makeText(a, R.string.rd_qs_client_last, Toast.LENGTH_LONG).show();
                return;
            }
            XTiler.setWanted(other);
            Toast.makeText(a, a.getString(R.string.rd_qs_client_closing, name), Toast.LENGTH_SHORT).show();
        } else {
            XTiler.setWanted(otherOpen ? "12" : me);
            Toast.makeText(a, a.getString(R.string.rd_qs_client_opening, name), Toast.LENGTH_SHORT).show();
        }
        h.reopen();
    }

    private void hint(LinearLayout body, int text) {
        TextView t = new TextView(a);
        t.setText(text);
        OsrsStyle.text(t, 0xFFB5A27A);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(2), dp(4), dp(2));
        body.addView(t, lp);
    }

    /** How touches work: mode, long-press, gestures, vibration. */
    private void touch(LinearLayout body) {
        header(body, R.string.rd_qs_sec_touch);
        List<View> t = new ArrayList<>();
        boolean cursor = Settings.MODE_CURSOR.equals(s.touchMode());
        t.add(tile(str(R.string.rd_qs_touch), str(cursor ? R.string.rd_qs_touch_cursor : R.string.rd_qs_touch_tap), false, () -> {
            s.setTouchMode(cursor ? Settings.MODE_TAP : Settings.MODE_CURSOR);
            h.touchModeChanged();
            h.reopen();
        }));

        int lp = s.longPressRightMode();
        int[] lpNames = {R.string.rd_qs_off, R.string.rd_qs_lp_tap, R.string.rd_qs_lp_both};
        t.add(tile(str(R.string.rd_qs_longpress), str(lpNames[lp]), lp > 0, () -> {
            String[] v = {"off", "tap", "both"};
            s.setString(Settings.LONGPRESS_RIGHT, v[(lp + 1) % 3]);
            TouchInputHandler.rdLongPressRightMode = s.longPressRightMode();
            h.reopen();
        }));

        // One-finger drag on the game world: turns the camera (needs the zones: turns them on).
        boolean world = s.worldDragCamera();
        t.add(toggle(R.string.rd_qs_world_drag, world, () -> {
            s.setBool(Settings.WORLD_DRAG_CAMERA, !world);
            if (!world) new Zones(s.raw()).enableAll();
            TouchInputHandler.rdWorldDragCamera = !world;
        }));
        // Two-finger drag: Drag (mouse) → Arrow keys → Off (scrolls) → Drag.
        boolean rotate = s.twoFingerRotate(), keys = s.twoFingerKeys();
        t.add(tile(str(R.string.rd_qs_rotate),
                str(!rotate ? R.string.rd_qs_off : keys ? R.string.rd_qs_rotate_keys : R.string.rd_qs_camera_mouse),
                rotate, () -> {
                    boolean nextRotate = !(rotate && keys), nextKeys = rotate && !keys;
                    s.setBool(Settings.TWO_FINGER_ROTATE, nextRotate);
                    s.setBool(Settings.TWO_FINGER_KEYS, nextKeys);
                    TouchInputHandler.rdTwoFingerRotate = nextRotate;
                    TouchInputHandler.rdTwoFingerKeys = nextKeys;
                    h.reopen();
                }));
        boolean pinch = s.pinchZoom();
        t.add(toggle(R.string.rd_qs_pinch, pinch, () -> {
            s.setBool(Settings.PINCH_ZOOM, !pinch);
            TouchInputHandler.rdPinchToWheel = !pinch;
        }));
        boolean buzz = s.haptics();
        t.add(toggle(R.string.rd_qs_haptics, buzz, () -> s.setBool(Settings.HAPTICS, !buzz)));
        grid(body, t, cols);
    }

    /** A real mouse: lock it to the game (and its speed then), and what its side buttons press. */
    private void mouse(LinearLayout body) {
        header(body, R.string.rd_qs_sec_mouse);
        List<View> t = new ArrayList<>();
        boolean lock = s.mouseLock();
        t.add(toggle(R.string.rd_qs_mouse_lock, lock, () -> {
            s.setBool(Settings.MOUSE_LOCK, !lock); // Termux:X11 picks this up by itself
            if (!lock) Toast.makeText(a, R.string.rd_qs_mouse_lock_tip, Toast.LENGTH_LONG).show();
        }));
        if (lock) { // speed only applies to a locked mouse (unlocked it's the phone's pointer)
            int[] speeds = {50, 75, 100, 125, 150, 200, 300};
            int si = nearest(speeds, s.mouseSpeed());
            t.add(tile(str(R.string.rd_qs_mouse_speed), speeds[si] + "%", false, () -> {
                s.setInt(Settings.MOUSE_SPEED, speeds[(si + 1) % speeds.length]);
                h.reopen();
            }));
        }
        t.add(sideButton(R.string.rd_qs_mouse_back, Settings.MOUSE_BACK, s.mouseBackName(), true));
        t.add(sideButton(R.string.rd_qs_mouse_forward, Settings.MOUSE_FORWARD, s.mouseForwardName(), false));
        grid(body, t, cols);
    }

    /** The common picks, in tap order; the rest (1–5, F-keys, Tab…) are in Settings → Mouse. */
    private static final String[] SIDE_PICKS = {"space", "esc", "shift", "ctrl", "enter", "right", "middle", "off"};

    private View sideButton(int label, String key, String now, boolean back) {
        int i = java.util.Arrays.asList(SIDE_PICKS).indexOf(now);
        return tile(str(label), sideName(now), !"off".equals(now), () -> {
            String next = SIDE_PICKS[(i + 1) % SIDE_PICKS.length]; // not in the list: starts over at Space
            s.setString(key, next);
            if (back) TouchInputHandler.rdMouseBack = Settings.mouseAction(next);
            else TouchInputHandler.rdMouseForward = Settings.mouseAction(next);
            h.reopen();
        });
    }

    private String sideName(String v) {
        switch (v) {
            case "right": return str(R.string.rd_qs_mouse_right);
            case "middle": return str(R.string.rd_qs_mouse_middle);
            case "off": return str(R.string.rd_qs_off);
            default: return v.isEmpty() ? v : Character.toUpperCase(v.charAt(0)) + v.substring(1);
        }
    }

    /** What's on screen over the game: the buttons (show, move, size, look) and the zones. */
    private void buttons(LinearLayout body) {
        header(body, R.string.rd_qs_sec_buttons);
        List<View> t = new ArrayList<>();
        boolean hidden = ControlOverlay.buttonsHidden;
        t.add(tile(str(R.string.rd_qs_buttons), str(hidden ? R.string.rd_qs_hidden : R.string.rd_qs_shown), hidden, () -> {
            ControlOverlay.buttonsHidden = !hidden;
            h.applyVisibility();
            h.reopen();
        }));
        t.add(tile(str(R.string.rd_qs_buttons), str(R.string.rd_qs_move), false, () -> { h.close(); h.moveButtons(); }));
        // Inventory / minimap / chat / sidebar zones for the screen layout you're in now.
        t.add(tile(str(R.string.rd_qs_zones), str(R.string.rd_qs_zones_set), false, h::editZones));

        int[] sizes = {40, 48, 60, 72};
        int[] sizeNames = {R.string.rd_qs_size_s, R.string.rd_qs_size_m, R.string.rd_qs_size_l, R.string.rd_qs_size_xl};
        int si = nearest(sizes, s.buttonSize());
        t.add(tile(str(R.string.rd_qs_button_size), str(sizeNames[si]), false, () -> {
            s.setInt(Settings.BUTTON_SIZE, sizes[(si + 1) % sizes.length]);
            h.rebuildButtons();
        }));
        int[] opac = {35, 55, 75, 100};
        int oi = nearest(opac, s.buttonOpacity());
        t.add(tile(str(R.string.rd_qs_button_opacity), opac[oi] + "%", false, () -> {
            s.setInt(Settings.BUTTON_OPACITY, opac[(oi + 1) % opac.length]);
            h.rebuildButtons();
        }));
        boolean fade = s.fadeIdle();
        t.add(toggle(R.string.rd_qs_fade, fade, () -> { s.setBool(Settings.FADE_IDLE, !fade); h.rebuildButtons(); }));
        if (s.showCameraButton()) {
            boolean stick = s.cameraStick();
            t.add(tile(str(R.string.rd_qs_camera), str(stick ? R.string.rd_qs_camera_stick : R.string.rd_qs_camera_mouse), false, () -> {
                s.setString(Settings.CAMERA_STYLE, stick ? "mouse" : "stick");
                h.rebuildButtons();
            }));
        }
        grid(body, t, cols);
    }

    private void keyboard(LinearLayout body) {
        header(body, R.string.rd_qs_keyboard);
        List<View> t = new ArrayList<>();
        t.add(tile("", str(R.string.rd_qs_kb_show), false, () -> { h.close(); h.toggleKeyboard(); }));
        boolean builtin = s.builtinKeyboard();
        t.add(tile(str(R.string.rd_qs_kb_type), str(builtin ? R.string.rd_qs_kb_builtin : R.string.rd_qs_kb_android), false, () -> {
            s.setString(Settings.KEYBOARD_MODE, builtin ? "system" : "builtin");
            if (builtin) ControlOverlay.builtinKeyboardShown = false;
            h.rebuildButtons();
        }));
        grid(body, t, Math.min(cols, 3));
    }

    private void display(LinearLayout body) {
        header(body, R.string.rd_qs_display);
        List<View> t = new ArrayList<>();
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        boolean portrait = dm.heightPixels > dm.widthPixels;
        String key = portrait ? Settings.RENDER_SCALE_PORTRAIT : Settings.RENDER_SCALE;
        String[] values = {"auto", "100", "133", "200", "250"};
        int[] names = {R.string.rd_qs_sharp_auto, R.string.rd_qs_sharp_native, R.string.rd_qs_sharp_75,
                R.string.rd_qs_sharp_50, R.string.rd_qs_sharp_40};
        String cur = s.raw().getString(key, portrait ? "auto" : "200");
        int ci = 0;
        for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) ci = i;
        final int at = ci;
        // What's in use can differ from the pick (sharper so RuneLite fits, or Auto): show both.
        int[] named = {0, 100, 75, 50, 40};
        int now = s.currentRenderPercent();
        String value = str(names[at]) + (named[at] == now ? "" : "  ·  " + a.getString(R.string.rd_qs_sharp_now, now));
        t.add(tile(str(portrait ? R.string.rd_qs_sharp_port : R.string.rd_qs_sharp_land), value, false, () -> {
            s.setString(key, values[(at + 1) % values.length]);
            h.applyDisplay();
            h.reopen();
        }));

        boolean low = s.lowBatteryMode();
        t.add(tile(str(R.string.rd_qs_battery_mode), str(low ? (Settings.lowBatteryNow ? R.string.rd_qs_battery_mode_active : R.string.rd_qs_on) : R.string.rd_qs_off), low, () -> {
            s.setBool(Settings.LOW_BATTERY, !low);
            h.applyDisplay();
            h.reopen();
        }));

        // Which way the screen turns: auto → landscape → portrait.
        String[] turns = {"auto", "landscape", "portrait"};
        int[] turnNames = {R.string.rd_qs_rot_auto, R.string.rd_qs_rot_land, R.string.rd_qs_rot_port};
        String turn = s.raw().getString("forceOrientation", "landscape");
        int ti = 0;
        for (int i = 0; i < turns.length; i++) if (turns[i].equals(turn)) ti = i;
        final int tAt = ti;
        t.add(tile(str(R.string.rd_qs_rotation), str(turnNames[tAt]), false, () -> {
            String next = turns[(tAt + 1) % turns.length];
            s.setString("forceOrientation", next);
            if (!a.isInMultiWindowMode())
                a.setRequestedOrientation("portrait".equals(next) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        : "landscape".equals(next) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            h.reopen();
        }));

        boolean statsOn = s.showStats();
        t.add(toggle(R.string.rd_qs_stats, statsOn, () -> {
            s.setBool(Settings.SHOW_STATS, !statsOn);
            h.toggleStats();
            h.reopen();
        }));

        android.os.PowerManager pm = a.getSystemService(android.os.PowerManager.class);
        if (pm != null && pm.isSustainedPerformanceModeSupported()) {
            boolean steady = s.sustained();
            t.add(toggle(R.string.rd_qs_steady, steady, () -> {
                s.setBool(Settings.SUSTAINED, !steady);
                h.applySustained();
            }));
        }
        grid(body, t, Math.min(cols, 3));
    }

    /** AFK screen: the game keeps running behind a black screen (or small in the middle). */
    private void afk(LinearLayout body) {
        header(body, R.string.rd_qs_afk);
        List<View> t = new ArrayList<>();
        t.add(tile("", str(R.string.rd_qs_afk_black), false, () -> h.startAfk(false)));
        t.add(tile("", str(R.string.rd_qs_afk_small), false, () -> h.startAfk(true)));
        boolean btn = s.showAfkButton();
        t.add(tile(str(R.string.rd_qs_afk_button), str(btn ? R.string.rd_qs_on : R.string.rd_qs_off), btn, () -> {
            s.setBool(Settings.SHOW_AFK, !btn);
            h.rebuildButtons();
        }));
        int auto = s.autoAfkMinutes(); // by itself after 1–4 minutes without input, or off
        t.add(tile(str(R.string.rd_qs_afk_auto), auto == 0 ? str(R.string.rd_qs_off) : a.getString(R.string.rd_qs_minutes, auto),
                auto > 0, () -> {
                    s.setString(Settings.AUTO_AFK, String.valueOf(auto >= 4 ? 0 : auto + 1));
                    h.reopen();
                }));
        grid(body, t, cols);
    }

    /** Beside the game: the wiki and your picked apps, opened next to the game (split screen). */
    private void beside(LinearLayout body) {
        header(body, R.string.rd_qs_sec_beside);
        List<View> t = new ArrayList<>();
        t.add(tile("", str(R.string.rd_qs_wiki), false, () -> {
            h.close();
            try {
                ControlOverlay.openBeside(a, new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(str(R.string.rd_wiki_url)))
                        .addCategory(Intent.CATEGORY_BROWSABLE));
            } catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(a, R.string.rd_no_browser, Toast.LENGTH_LONG).show();
            }
        }));
        List<String> apps = BesideApps.load(s);
        int shown = 0;
        for (String pkg : apps) {
            CharSequence name = BesideApps.label(a, pkg);
            if (name == null) continue; // uninstalled since
            shown++;
            TextView tile = tile("", name.toString(), false, () -> {
                h.close();
                BesideApps.open(a, pkg);
            });
            tile.setMaxLines(2);
            tile.setEllipsize(android.text.TextUtils.TruncateAt.END);
            android.graphics.drawable.Drawable ic = BesideApps.icon(a, pkg);
            if (ic != null) {
                int px = dp(28);
                ic.setBounds(0, 0, px, px);
                tile.setCompoundDrawables(null, ic, null, null);
                tile.setCompoundDrawablePadding(dp(2));
            }
            tile.setOnLongClickListener(v -> { // hold: take it off the list
                List<String> now = BesideApps.load(s);
                now.remove(pkg);
                BesideApps.save(s, now);
                Toast.makeText(a, a.getString(R.string.rd_beside_removed, name), Toast.LENGTH_SHORT).show();
                h.reopen();
                return true;
            });
            t.add(tile);
        }
        if (apps.size() < BesideApps.MAX)
            t.add(tile("", str(R.string.rd_qs_beside_add), false, () -> BesideApps.pick(a, s, h::reopen)));
        grid(body, t, cols);
        hint(body, shown > 0 ? R.string.rd_qs_beside_hint : R.string.rd_qs_beside_hint_empty);
    }

    private void game(LinearLayout body) {
        header(body, R.string.rd_qs_game);
        List<View> t = new ArrayList<>();
        t.add(tile("", str(R.string.rd_qs_howto), false, h::howTo));

        t.add(tile(str(R.string.rd_qs_rl_sidebar), str(R.string.rd_qs_rl_sidebar_toggle), false, () -> {
            h.close();
            h.runeliteSidebar();
        }));
        t.add(tile("", str(R.string.rd_qs_all_settings), false, () -> {
            h.close();
            ControlOverlay.startFromGame(a, SettingsActivity.fromGame(a), false);
        }));
        t.add(tile("", str(R.string.rd_qs_main_screen), false, () -> {
            h.close();
            ControlOverlay.startFromGame(a, new Intent(a, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), false);
        }));
        long left = 3000 - (System.currentTimeMillis() - stopArmedAt);
        boolean armed = left > 0;
        if (armed) // back to plain "Stop game" when the 3 s are up
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> { if (h.isOpen()) h.reopen(); }, left + 50);
        t.add(tile("", str(armed ? R.string.rd_qs_stop_again : R.string.rd_qs_stop), armed, () -> {
            if (System.currentTimeMillis() - stopArmedAt < 3000) {
                stopArmedAt = 0;
                h.close();
                a.startService(new Intent(a, GameService.class).setAction(GameService.ACTION_STOP));
            } else {
                stopArmedAt = System.currentTimeMillis(); // one more tap within 3 s stops the game
                h.reopen();
            }
        }));
        grid(body, t, Math.min(cols, 3));
    }

    // ------------------------------------------------------------------ pieces

    private void header(LinearLayout body, int text) {
        TextView t = new TextView(a);
        t.setText(text);
        OsrsStyle.text(t, OsrsStyle.YELLOW);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(14), 0, dp(4));
        body.addView(t, lp);
    }

    private View toggle(int label, boolean on, Runnable flip) {
        return tile(str(label), str(on ? R.string.rd_qs_on : R.string.rd_qs_off), on, () -> { flip.run(); h.reopen(); });
    }

    /**
     * One tile: a small label over the value. "On" / selected ones are the red stone of a
     * selected side-panel tab with yellow text.
     */
    private TextView tile(String label, String value, boolean on, Runnable click) {
        TextView t = new TextView(a);
        OsrsStyle.text(t, on ? OsrsStyle.YELLOW : OsrsStyle.ORANGE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setGravity(Gravity.CENTER);
        SpannableStringBuilder b = new SpannableStringBuilder();
        if (!label.isEmpty()) {
            b.append(label);
            b.setSpan(new ForegroundColorSpan(0xFFB5A27A), 0, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.setSpan(new RelativeSizeSpan(0.8f), 0, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.append('\n');
        }
        b.append(value);
        t.setText(b);
        t.setMinHeight(dp(60));
        t.setPadding(dp(8), dp(8), dp(8), dp(8));
        OsrsStyle.Bevel bg = new OsrsStyle.Bevel(a, false);
        bg.set(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, on);
        t.setBackground(bg);
        t.setOnClickListener(v -> { buzz(v); click.run(); });
        return t;
    }

    /** Tiles in rows of n, all the same width. */
    private void grid(LinearLayout body, List<View> tiles, int n) {
        for (int i = 0; i < tiles.size(); i += n) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int k = 0; k < n; k++) {
                View v = i + k < tiles.size() ? tiles.get(i + k) : new View(a); // fill the last row
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                row.addView(v, lp);
            }
            body.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void buzz(View v) {
        if (s.haptics()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** A character's name from its saved login, or the fallback text. */
    private String name(java.io.File credentials, int fallback) {
        String n = LauncherActivity.displayName(credentials);
        return n == null || "?".equals(n) ? str(fallback) : n;
    }

    private static int nearest(int[] options, int v) {
        int best = 0;
        for (int i = 1; i < options.length; i++)
            if (Math.abs(options[i] - v) < Math.abs(options[best] - v)) best = i;
        return best;
    }

    private String str(int id) { return a.getString(id); }

    private int dp(float v) { return Math.round(v * d); }
}
