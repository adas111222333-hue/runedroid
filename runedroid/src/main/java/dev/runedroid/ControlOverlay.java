package dev.runedroid;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.LorieView;
import com.termux.x11.MainActivity;
import com.termux.x11.input.InputStub;
import com.termux.x11.input.TapGestureDetector;
import com.termux.x11.input.TouchInputHandler;

import java.util.HashSet;
import java.util.Set;

/**
 * On-screen buttons drawn over the game window (Termux:X11's MainActivity):
 *
 *   🖱/👆  control mode   tap = switch cursor / tap-to-click, long-press = menu
 *   ⌨     keyboard        tap = show/hide the soft keyboard
 *   R     right click     tap to arm: the next tap on the game is a right click
 *   ⇧     shift           tap to latch Shift (shift-click drop), tap again to release
 *   key bar               collapsible strip of keys chosen in settings (Esc, Space, 1-5, F-keys…)
 *   (long-press on the game itself can also right-click, see settings)
 *   🎥    camera          hold = middle mouse button; drag your thumb off it to rotate the camera,
 *                         or keep holding it and move another finger anywhere on screen
 *   ◀▲▼▶  arrow keys      hold = arrow key (camera rotation in OSRS), toggle from the menu
 *
 * "Move buttons" in the menu lets you drag them anywhere; positions are saved as screen fractions.
 */
public class ControlOverlay implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "runedroid_overlay";

    /** Modifier keys currently latched down by the ⇧ button or the key bar. */
    static final Set<Integer> latched = new HashSet<>();
    /** Built-in keyboard currently open (survives the overlay being rebuilt). */
    static boolean builtinKeyboardShown;

    /** True while the game window is on screen (used to skip notifications you'd see anyway). */
    static volatile boolean gameVisible;
    /** Set from Settings → "Move buttons": open the game straight into move mode. */
    public static volatile boolean editRequested;

    @Override
    public void onActivityResumed(Activity activity) {
        if (activity instanceof MainActivity) {
            gameVisible = true;
            Overlay o = new Overlay((MainActivity) activity);
            o.attach();
            if (editRequested) {
                editRequested = false;
                o.root.post(o::startEditing);
            }
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        // Never leave Shift/Ctrl stuck down in the game while we're not looking.
        if (activity instanceof MainActivity) {
            gameVisible = false;
            for (int code : latched)
                ((MainActivity) activity).getLorieView().sendKeyEvent(0, code, false);
            latched.clear();
        }
    }

    private static final class Overlay {
        final MainActivity a;
        final Settings s;
        final SharedPreferences p;
        final float density;
        FrameLayout root;
        TextView modeBtn, kbdBtn, camBtn, rightBtn, shiftBtn;
        LinearLayout keybar;
        FrameLayout dpad;
        TextView doneChip;
        boolean editing;
        boolean cameraHeld;
        boolean builtinWasActive;

        Overlay(MainActivity a) {
            this.a = a;
            this.s = new Settings(a);
            this.p = s.raw();
            this.density = a.getResources().getDisplayMetrics().density;
        }

        void attach() {
            View old = a.getWindow().getDecorView().findViewWithTag(TAG);
            if (old != null)
                ((ViewGroup) old.getParent()).removeView(old);

            // A plain FrameLayout isn't clickable, so touches that miss our buttons fall through to the game.
            root = new FrameLayout(a) {
                @Override
                public boolean dispatchTouchEvent(MotionEvent e) {
                    int act = e.getActionMasked();
                    if (s.haptics() && (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN)) {
                        int i = e.getActionIndex();
                        if (hitsControl(e.getX(i), e.getY(i)))
                            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    }
                    return super.dispatchTouchEvent(e);
                }
            };
            root.setTag(TAG);
            a.addContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Right-click behaviour lives in Termux:X11's touch handler; hand it our settings.
            TouchInputHandler.rdLongPressRightMode = s.longPressRightMode();
            TapGestureDetector.longPressTimeoutOverride = s.longPressMs();
            TouchInputHandler.rdNextTapRight = false;
            TouchInputHandler.rdOnNextTapRightUsed = null;
            TouchInputHandler.rdPinchToWheel = s.pinchZoom();
            TouchInputHandler.rdPinchInvert = s.pinchInvert();
            TouchInputHandler.rdTwoFingerRotate = s.twoFingerRotate();
            TouchInputHandler.rdCameraFactor = cameraFactor();
            TouchInputHandler.rdPinchSpeed = s.pinchSpeed() / 100f;
            TouchInputHandler.rdInstantTap = s.instantTap();

            int size = dp(s.buttonSize());

            modeBtn = button(modeLabel(), size);
            modeBtn.setOnClickListener(v -> toggleMode());
            modeBtn.setOnLongClickListener(v -> { showMenu(); return true; });
            add(modeBtn, "mode", 0.03f, 0.38f);

            if (s.showKeyboardButton()) {
                kbdBtn = button("⌨", size); // ⌨
                kbdBtn.setOnClickListener(v -> { if (!editing) toggleKeyboard(); });
                add(kbdBtn, "kbd", 0.03f, 0.50f);
            }

            if (s.showRightButton()) {
                rightBtn = button("R", size);
                rightBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                rightBtn.setOnClickListener(v -> {
                    if (editing) return;
                    setRightArmed(!TouchInputHandler.rdNextTapRight);
                });
                TouchInputHandler.rdOnNextTapRightUsed = () -> setRightArmed(false);
                add(rightBtn, "right", 0.03f, 0.62f);
            }

            if (s.showShift()) {
                shiftBtn = button("\u21E7", size); // ⇧
                shiftBtn.setTag(R.id.rd_key_code, KeyEvent.KEYCODE_SHIFT_LEFT);
                shiftBtn.setOnClickListener(v -> {
                    if (!editing) toggleLatch(KeyEvent.KEYCODE_SHIFT_LEFT);
                });
                add(shiftBtn, "shift", 0.03f, 0.74f);
            }

            if (s.showKeybar()) {
                keybar = buildKeybar(size);
                add(keybar, "keybar", 0.5f, 0.0f);
            }

            if (s.showCameraButton()) {
                camBtn = button("🎥", size); // 🎥
                setupCamera(camBtn);
                add(camBtn, "cam", 0.03f, 0.88f);
            }

            if (s.showArrows()) {
                dpad = buildDpad(size);
                add(dpad, "dpad", 0.14f, 0.92f);
            }

            refreshLatchedViews();

            // Keyboards. Termux:X11's own "Reseed" overestimates the keyboard height, so we reserve
            // the space ourselves using Android's exact keyboard inset.
            builtinWasActive = builtinActive();
            if (builtinWasActive) {
                MainActivity.rdKeyboardToggleOverride = this::toggleKeyboard; // Back toggles ours
                MainActivity.rdOnImeChanged = null;
                if (builtinKeyboardShown || s.keyboardLocked()) showBuiltinKeyboard();
                else setBottomInset(0);
            } else {
                MainActivity.rdKeyboardToggleOverride = null;
                MainActivity.rdOnImeChanged = () -> root.post(this::fitAboveSystemKeyboard);
                fitAboveSystemKeyboard();
            }

            // While 🎥 is held, any other finger on the screen just moves the mouse (no clicks),
            // whichever touch mode is active. Otherwise the overlay lets touches through to the game.
            final float[] lastOther = new float[2];
            root.setOnTouchListener((v, e) -> {
                if (!cameraHeld || editing) return false;
                LorieView lv = a.getLorieView();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        lastOther[0] = e.getRawX();
                        lastOther[1] = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float k = cameraFactor();
                        float dx = (e.getRawX() - lastOther[0]) * k, dy = (e.getRawY() - lastOther[1]) * k;
                        lastOther[0] = e.getRawX();
                        lastOther[1] = e.getRawY();
                        if (cameraHeld && (dx != 0 || dy != 0))
                            lv.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
                        return true;
                    }
                }
                return true;
            });

            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol || b - t != ob - ot) {
                    placeAll();
                    // Portrait needs more pixels than landscape for RuneLite to fit, so each
                    // orientation has its own render resolution.
                    // Picture-in-picture is view-only: hide our buttons there, and keep the game's
                    // resolution (Termux:X11 just scales the picture down).
                    boolean pip = a.isInPictureInPictureMode();
                    if (!pip) s.applyRenderScaleFor(r - l, b - t);
                    // Went into / out of split screen or a floating window: switch keyboards.
                    if (!pip && builtinActive() != builtinWasActive) {
                        root.post(this::attach);
                        return;
                    }
                    for (int i = 0; i < root.getChildCount(); i++)
                        root.getChildAt(i).setVisibility(pip ? View.INVISIBLE : View.VISIBLE);
                    TouchInputHandler.rdCameraFactor = cameraFactor();
                }
            });
            root.post(this::placeAll);
        }

        // ------------------------------------------------------------------ buttons

        TextView button(String label, int size) {
            TextView b = new TextView(a);
            b.setText(label);
            b.setGravity(Gravity.CENTER);
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.42f);
            b.setTextColor(0xFFFFFFFF);
            b.setAlpha(s.buttonOpacity() / 100f);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xCC202020);
            bg.setStroke(dp(1), 0x88FFFFFF);
            b.setBackground(bg);
            b.setLayoutParams(new FrameLayout.LayoutParams(size, size));
            return b;
        }

        void add(View v, String id, float defX, float defY) {
            v.setTag(R.id.rd_overlay_id, id);
            v.setTag(R.id.rd_overlay_default, new float[]{defX, defY});
            root.addView(v);
        }

        @SuppressLint("ClickableViewAccessibility")
        void setupCamera(TextView b) {
            final float[] last = new float[2];
            b.setOnTouchListener((v, e) -> {
                if (editing) return false;
                LorieView lv = a.getLorieView();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        last[0] = e.getRawX();
                        last[1] = e.getRawY();
                        lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, true, true);
                        cameraHeld = true;
                        v.setPressed(true);
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        // Finger pixels → X screen pixels (render resolution can be below native), times user speed.
                        float k = cameraFactor();
                        float dx = (e.getRawX() - last[0]) * k, dy = (e.getRawY() - last[1]) * k;
                        last[0] = e.getRawX();
                        last[1] = e.getRawY();
                        if (dx != 0 || dy != 0)
                            lv.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        cameraHeld = false;
                        lv.sendMouseEvent(0, 0, InputStub.BUTTON_MIDDLE, false, true);
                        v.setPressed(false);
                        v.setAlpha(s.buttonOpacity() / 100f);
                        return true;
                }
                return false;
            });
        }

        float cameraFactor() {
            int displayScale = p.getInt("displayScale", 100);
            boolean scaled = "scaled".equals(p.getString("displayResolutionMode", "native"));
            return (scaled ? 100f / displayScale : 1f) * s.cameraSpeed() / 100f;
        }

        FrameLayout buildDpad(int size) {
            int key = Math.round(size * 0.85f);
            FrameLayout pad = new FrameLayout(a);
            pad.setLayoutParams(new FrameLayout.LayoutParams(key * 3, key * 3));
            arrow(pad, "▲", KeyEvent.KEYCODE_DPAD_UP, key, 1, 0);    // ▲
            arrow(pad, "◀", KeyEvent.KEYCODE_DPAD_LEFT, key, 0, 1);  // ◀
            arrow(pad, "▶", KeyEvent.KEYCODE_DPAD_RIGHT, key, 2, 1); // ▶
            arrow(pad, "▼", KeyEvent.KEYCODE_DPAD_DOWN, key, 1, 2);  // ▼
            return pad;
        }

        @SuppressLint("ClickableViewAccessibility")
        void arrow(FrameLayout pad, String label, int keyCode, int key, int col, int row) {
            TextView b = button(label, key);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(key, key);
            lp.leftMargin = col * key;
            lp.topMargin = row * key;
            b.setLayoutParams(lp);
            b.setOnTouchListener((v, e) -> {
                if (editing) return false; // let the drag reach the pad
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        a.getLorieView().sendKeyEvent(0, keyCode, true);
                        v.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        a.getLorieView().sendKeyEvent(0, keyCode, false);
                        v.setAlpha(s.buttonOpacity() / 100f);
                        return true;
                }
                return true;
            });
            pad.addView(b);
        }

        /** True if (x, y) in overlay coordinates is on one of our buttons/bars/keyboard. */
        boolean hitsControl(float x, float y) {
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getVisibility() != View.VISIBLE) continue;
                if (x >= v.getX() && x < v.getX() + v.getWidth() && y >= v.getY() && y < v.getY() + v.getHeight())
                    return v.getTag(R.id.rd_overlay_id) != null || "rd_builtin_kb".equals(v.getTag());
            }
            return false;
        }

        // ------------------------------------------------------------------ keyboards

        /**
         * The built-in keyboard only makes sense with room to spare: in split screen, floating
         * windows or very short windows the Android keyboard (which overlaps instead of taking
         * the game's space) is used even if the built-in one is selected.
         */
        boolean builtinActive() {
            return s.builtinKeyboard() && !a.isInMultiWindowMode()
                    && a.getResources().getConfiguration().screenHeightDp >= 480;
        }

        void toggleKeyboard() {
            if (!builtinActive()) {
                a.rdToggleSystemKeyboard();
                return;
            }
            if (root.findViewWithTag("rd_builtin_kb") != null) hideBuiltinKeyboard();
            else showBuiltinKeyboard();
        }

        void showBuiltinKeyboard() {
            View old = root.findViewWithTag("rd_builtin_kb");
            if (old != null) root.removeView(old);
            int[] h = new int[1];
            View kb = GameKeyboard.build(a, s, new GameKeyboard.Host() {
                @Override public void toggleLatch(int code) { Overlay.this.toggleLatch(code); }
                @Override public boolean isLatched(int code) { return latched.contains(code); }
                @Override public void onLockChanged(boolean locked) {}
                @Override public void hide() { hideBuiltinKeyboard(); }
            }, h);
            kb.setTag("rd_builtin_kb");
            root.addView(kb, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h[0], Gravity.BOTTOM));
            builtinKeyboardShown = true;
            setBottomInset(h[0]); // the game shrinks to sit above the keyboard
            root.post(this::placeAll);
        }

        void hideBuiltinKeyboard() {
            View kb = root.findViewWithTag("rd_builtin_kb");
            if (kb != null) root.removeView(kb);
            builtinKeyboardShown = false;
            if (s.keyboardLocked()) s.setKeyboardLocked(false); // hiding it means you don't want it pinned
            setBottomInset(0);
            root.post(this::placeAll);
        }

        /** Android keyboard: shrink the game to end exactly where the keyboard starts. */
        void fitAboveSystemKeyboard() {
            int ime = 0;
            if (s.shrinkForKeyboard()) {
                View decor = a.getWindow().getDecorView();
                android.view.WindowInsets wi = decor.getRootWindowInsets();
                if (wi != null && android.os.Build.VERSION.SDK_INT >= 30)
                    ime = wi.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            }
            setBottomInset(ime);
        }

        void setBottomInset(int px) {
            // Never leave the game less than ~160dp tall (small split-screen / floating windows).
            if (root.getHeight() > 0)
                px = Math.max(0, Math.min(px, root.getHeight() - dp(160)));
            if (MainActivity.rdExtraBottomInset != px) {
                MainActivity.rdExtraBottomInset = px;
                a.rdRefreshInsets();
            }
        }

        // ------------------------------------------------------------------ keys

        /** Tap = latch / unlatch a modifier, like holding it on a keyboard. One tap, one key state. */
        void toggleLatch(int code) {
            boolean down = !latched.contains(code);
            if (down) latched.add(code); else latched.remove(code);
            a.getLorieView().sendKeyEvent(0, code, down);
            refreshLatchedViews();
        }

        void refreshLatchedViews() {
            for (int i = 0; i < root.getChildCount(); i++)
                refreshLatched(root.getChildAt(i));
        }

        void refreshLatched(View v) {
            Object code = v.getTag(R.id.rd_key_code);
            if (code instanceof Integer && Keys.isSticky((Integer) code)) {
                boolean on = latched.contains(code);
                GradientDrawable bg = (GradientDrawable) v.getBackground();
                bg.setColor(on ? 0xEEFFB300 : 0xCC202020);
                ((TextView) v).setTextColor(on ? 0xFF000000 : 0xFFFFFFFF);
                v.setAlpha(on ? 1f : s.buttonOpacity() / 100f);
            }
            if (v instanceof ViewGroup)
                for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++)
                    refreshLatched(((ViewGroup) v).getChildAt(i));
        }

        /** Collapsible strip of keys picked in settings. Each tap sends exactly that key. */
        LinearLayout buildKeybar(int size) {
            int h = Math.round(size * 0.8f);
            LinearLayout bar = new LinearLayout(a);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h));

            TextView handle = keyView(s.keybarCollapsed() ? "\u2328 \u25B8" : "\u25C2", h); // ⌨ ▸ / ◂
            handle.setOnClickListener(v -> {
                if (editing) return;
                s.setKeybarCollapsed(!s.keybarCollapsed());
                attach();
            });
            bar.addView(handle);
            if (s.keybarCollapsed())
                return bar;

            for (String name : s.keybarKeys().split(",")) {
                if (name.trim().isEmpty()) continue;
                int code = Keys.code(name);
                if (code < 0) continue; // unknown names are skipped (settings explains the format)
                TextView k = keyView(Keys.label(name), h);
                k.setTag(R.id.rd_key_code, code);
                if (Keys.isSticky(code)) {
                    k.setOnClickListener(v -> { if (!editing) toggleLatch(code); });
                } else {
                    k.setOnTouchListener((v, e) -> {
                        if (editing) return false;
                        switch (e.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                a.getLorieView().sendKeyEvent(0, code, true);
                                v.setAlpha(1f);
                                return true;
                            case MotionEvent.ACTION_UP:
                            case MotionEvent.ACTION_CANCEL:
                                a.getLorieView().sendKeyEvent(0, code, false);
                                v.setAlpha(s.buttonOpacity() / 100f);
                                return true;
                        }
                        return true;
                    });
                }
                bar.addView(k);
            }
            return bar;
        }

        TextView keyView(String label, int h) {
            TextView k = new TextView(a);
            k.setText(label);
            k.setGravity(Gravity.CENTER);
            k.setTextColor(0xFFFFFFFF);
            k.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.38f);
            k.setMinWidth(h);
            k.setPadding(dp(8), 0, dp(8), 0);
            k.setAlpha(s.buttonOpacity() / 100f);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(8));
            bg.setColor(0xCC202020);
            bg.setStroke(dp(1), 0x88FFFFFF);
            k.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h);
            lp.setMargins(dp(2), 0, dp(2), 0);
            k.setLayoutParams(lp);
            return k;
        }

        /** R button: armed = the next tap on the game is a right click (one-shot). */
        void setRightArmed(boolean armed) {
            TouchInputHandler.rdNextTapRight = armed;
            if (rightBtn == null) return;
            GradientDrawable bg = (GradientDrawable) rightBtn.getBackground();
            bg.setColor(armed ? 0xEEFFB300 : 0xCC202020);
            rightBtn.setTextColor(armed ? 0xFF000000 : 0xFFFFFFFF);
            rightBtn.setAlpha(armed ? 1f : s.buttonOpacity() / 100f);
        }

        // ------------------------------------------------------------------ mode + menu

        String modeLabel() {
            return Settings.MODE_CURSOR.equals(s.touchMode()) ? "🖱" : "👆"; // 🖱 / 👆
        }

        void toggleMode() {
            if (editing) return;
            String next = Settings.MODE_CURSOR.equals(s.touchMode()) ? Settings.MODE_TAP : Settings.MODE_CURSOR;
            s.setTouchMode(next); // Termux:X11 reloads input when this pref changes
            modeBtn.setText(modeLabel());
            Toast.makeText(a, Settings.MODE_CURSOR.equals(next) ? R.string.rd_mode_cursor : R.string.rd_mode_tap,
                    Toast.LENGTH_SHORT).show();
        }

        void showMenu() {
            if (editing) return;
            PopupMenu m = new PopupMenu(a, modeBtn);
            m.getMenu().add(0, 1, 0, R.string.rd_menu_launcher);
            m.getMenu().add(0, 2, 1, R.string.rd_menu_keyboard);
            m.getMenu().add(0, 3, 2, s.showArrows() ? R.string.rd_menu_hide_arrows : R.string.rd_menu_show_arrows);
            m.getMenu().add(0, 4, 3, R.string.rd_menu_move);
            m.getMenu().add(0, 5, 4, R.string.rd_settings);
            m.getMenu().add(0, 6, 5, R.string.rd_menu_stop);
            m.setOnMenuItemClickListener(item -> {
                switch (item.getItemId()) {
                    case 1:
                        a.startActivity(new Intent(a, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        break;
                    case 2:
                        toggleKeyboard();
                        break;
                    case 3:
                        p.edit().putBoolean(Settings.SHOW_ARROWS, !s.showArrows()).apply();
                        attach();
                        break;
                    case 4:
                        startEditing();
                        break;
                    case 5:
                        a.startActivity(new Intent(a, SettingsActivity.class));
                        break;
                    case 6:
                        a.startService(new Intent(a, GameService.class).setAction(GameService.ACTION_STOP));
                        break;
                }
                return true;
            });
            m.show();
        }

        // ------------------------------------------------------------------ moving buttons

        @SuppressLint("ClickableViewAccessibility")
        void startEditing() {
            if (builtinKeyboardView() != null) hideBuiltinKeyboard(); // move on the full screen
            editing = true;
            doneChip = new TextView(a);
            doneChip.setText(R.string.rd_move_done);
            doneChip.setTextColor(0xFF000000);
            doneChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            doneChip.setPadding(dp(18), dp(8), dp(18), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20));
            bg.setColor(0xFFFFB300);
            doneChip.setBackground(bg);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(16);
            doneChip.setOnClickListener(v -> stopEditing());
            root.addView(doneChip, lp);
            Toast.makeText(a, R.string.rd_move_hint, Toast.LENGTH_LONG).show();

            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getTag(R.id.rd_overlay_id) == null) continue;
                v.setAlpha(1f);
                if (v instanceof ViewGroup) disarmChildren((ViewGroup) v); // let drags reach the group
                final float[] off = new float[2];
                v.setOnTouchListener((view, e) -> {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            off[0] = view.getX() - e.getRawX();
                            off[1] = view.getY() - e.getRawY();
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            view.setX(clamp(e.getRawX() + off[0], 0, root.getWidth() - view.getWidth()));
                            view.setY(clamp(e.getRawY() + off[1], 0, root.getHeight() - view.getHeight()));
                            return true;
                        case MotionEvent.ACTION_UP:
                            savePosition(view);
                            return true;
                    }
                    return true;
                });
            }
        }

        void disarmChildren(ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                c.setOnTouchListener(null);
                c.setOnClickListener(null);
                c.setClickable(false);
                c.setLongClickable(false);
                if (c instanceof ViewGroup) disarmChildren((ViewGroup) c);
            }
        }

        void stopEditing() {
            editing = false;
            root.removeView(doneChip);
            attach(); // rebuild with normal touch handling
        }

        void savePosition(View v) {
            String id = (String) v.getTag(R.id.rd_overlay_id);
            float fx = root.getWidth() > v.getWidth() ? v.getX() / (root.getWidth() - v.getWidth()) : 0;
            float fy = root.getHeight() > v.getHeight() ? v.getY() / (root.getHeight() - v.getHeight()) : 0;
            p.edit().putFloat("rd_pos_" + id + "_x", fx).putFloat("rd_pos_" + id + "_y", fy).apply();
        }

        View builtinKeyboardView() {
            return root.findViewWithTag("rd_builtin_kb");
        }

        /** Everything goes where you put it. With the built-in keyboard open, anything it would
         *  cover is lifted just above it (same left/right spot), and drops back when it closes. */
        void placeAll() {
            View kb = builtinKeyboardView();
            int kbTop = kb != null ? root.getHeight() - kb.getLayoutParams().height : Integer.MAX_VALUE;
            int m = dp(6);
            java.util.List<View> fine = new java.util.ArrayList<>(), covered = new java.util.ArrayList<>();
            for (int i = 0; i < root.getChildCount(); i++) {
                View v = root.getChildAt(i);
                if (v.getTag(R.id.rd_overlay_id) == null) continue;
                placeSaved(v);
                (v.getY() + heightOf(v) > kbTop - m ? covered : fine).add(v);
            }
            // Lowest first, each one goes right above the keyboard, or above whatever it would land on.
            covered.sort((v1, v2) -> Float.compare(v2.getY(), v1.getY()));
            for (View v : covered) {
                float y = kbTop - heightOf(v) - m;
                boolean moved = true;
                while (moved && y > 0) {
                    moved = false;
                    for (View o : fine)
                        if (v.getX() < o.getX() + widthOf(o) && o.getX() < v.getX() + widthOf(v)
                                && y < o.getY() + heightOf(o) && o.getY() < y + heightOf(v)) {
                            y = o.getY() - heightOf(v) - m;
                            moved = true;
                        }
                }
                v.setY(Math.max(0, y));
                fine.add(v);
            }
        }

        int widthOf(View v) { return v.getWidth() > 0 ? v.getWidth() : v.getLayoutParams().width; }
        int heightOf(View v) { return v.getHeight() > 0 ? v.getHeight() : v.getLayoutParams().height; }

        View childWithId(String id) {
            for (int i = 0; i < root.getChildCount(); i++)
                if (id.equals(root.getChildAt(i).getTag(R.id.rd_overlay_id))) return root.getChildAt(i);
            return null;
        }

        void placeSaved(View v) {
            {
                Object id = v.getTag(R.id.rd_overlay_id);
                float[] def = (float[]) v.getTag(R.id.rd_overlay_default);
                float fx = p.getFloat("rd_pos_" + id + "_x", def[0]);
                float fy = p.getFloat("rd_pos_" + id + "_y", def[1]);
                int w = v.getWidth() > 0 ? v.getWidth() : v.getLayoutParams().width;
                int h = v.getHeight() > 0 ? v.getHeight() : v.getLayoutParams().height;
                v.setX(clamp(fx * (root.getWidth() - w), 0, Math.max(0, root.getWidth() - w)));
                v.setY(clamp(fy * (root.getHeight() - h), 0, Math.max(0, root.getHeight() - h)));
            }
        }

        static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

        int dp(float v) { return Math.round(v * density); }
    }

    /** Called from settings: forget saved button positions. */
    public static void resetPositions(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet())
            if (k.startsWith("rd_pos_")) e.remove(k);
        e.apply();
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}
}
