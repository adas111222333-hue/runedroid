package dev.runedroid;

import android.app.Activity;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * "How to play": the touch controls on one card, shown once on the first game start and any time
 * from quick settings. Lists only what's turned on.
 */
final class HowToPlay {
    static final String TAG = "rd_howto";

    private HowToPlay() {}

    static View build(Activity a, Settings s, int viewW, int viewH, Runnable close) {
        float d = a.getResources().getDisplayMetrics().density;
        FrameLayout scrim = new FrameLayout(a);
        scrim.setTag(TAG);
        scrim.setBackgroundColor(0xA0000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> close.run());
        scrim.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(OsrsStyle.panel(a));
        panel.setClickable(true);
        int pad = Math.round(16 * d);
        panel.setPadding(pad, Math.round(10 * d), pad, pad);
        int pw = Math.min(viewW - Math.round(24 * d), Math.round(560 * d));
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(pw, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        flp.setMargins(0, Math.round(12 * d), 0, Math.round(12 * d));
        scrim.addView(panel, flp);

        TextView title = new TextView(a);
        title.setText(R.string.rd_howto_title);
        OsrsStyle.text(title, OsrsStyle.ORANGE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setPadding(0, 0, 0, Math.round(6 * d));
        panel.addView(title);

        // The list scrolls if the screen is short; "Got it" always stays in view below it.
        final int maxList = Math.max(Math.round(120 * d), viewH - Math.round(170 * d));
        ScrollView scroll = new MaxHeightScroll(a, maxList);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        boolean cursor = Settings.MODE_CURSOR.equals(s.touchMode());
        row(a, body, "👆", R.string.rd_howto_tap, cursor ? R.string.rd_howto_tap_cursor : R.string.rd_howto_tap_tap);
        row(a, body, "✋", R.string.rd_howto_hold, R.string.rd_howto_hold_text);
        if (s.twoFingerRotate() || s.pinchZoom())
            row(a, body, "✌", R.string.rd_howto_two,
                    s.twoFingerRotate() && s.twoFingerKeys() ? R.string.rd_howto_two_keys_text : R.string.rd_howto_two_text);
        row(a, body, "↕", R.string.rd_howto_scroll, R.string.rd_howto_scroll_text);
        if (s.showKeyboardButton())
            row(a, body, "⌨", R.string.rd_howto_keyboard, R.string.rd_howto_keyboard_text);
        if (s.showCameraButton())
            row(a, body, s.cameraStick() ? "✜" : "🎥", R.string.rd_howto_camera,
                    s.cameraStick() ? R.string.rd_howto_camera_stick : R.string.rd_howto_camera_drag);
        row(a, body, "🖱", R.string.rd_howto_mode, R.string.rd_howto_mode_text);
        row(a, body, "⚙", R.string.rd_howto_quick, R.string.rd_howto_quick_text);
        if (XTiler.active)
            row(a, body, "↔", R.string.rd_howto_two_clients, R.string.rd_howto_two_clients_text);
        if (ControlOverlay.mouseConnected())
            row(a, body, "🖲", R.string.rd_howto_mouse, R.string.rd_howto_mouse_text);
        row(a, body, "🎮", R.string.rd_howto_pad, R.string.rd_howto_pad_text);

        TextView ok = new TextView(a);
        ok.setText(R.string.rd_howto_ok);
        ok.setGravity(Gravity.CENTER);
        OsrsStyle.text(ok, OsrsStyle.YELLOW);
        ok.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        OsrsStyle.Bevel bg = new OsrsStyle.Bevel(a, false);
        bg.set(OsrsStyle.ACTIVE, false);
        ok.setBackground(bg);
        ok.setOnClickListener(v -> close.run());
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(48 * d));
        olp.setMargins(0, Math.round(12 * d), 0, 0);
        panel.addView(ok, olp);
        return scrim;
    }

    /** A scroll view no taller than {@code max} pixels. */
    private static final class MaxHeightScroll extends ScrollView {
        private final int max;

        MaxHeightScroll(android.content.Context c, int max) {
            super(c);
            this.max = max;
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST));
        }
    }

    /** One control: its symbol on a small stone tile, its name in orange, what it does below. */
    private static void row(Activity a, LinearLayout body, String glyph, int name, int text) {
        float d = a.getResources().getDisplayMetrics().density;
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Math.round(6 * d), 0, Math.round(6 * d));

        TextView icon = new TextView(a);
        icon.setText(glyph);
        icon.setGravity(Gravity.CENTER);
        OsrsStyle.text(icon, OsrsStyle.ORANGE);
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        icon.setBackground(new OsrsStyle.Bevel(a, false));
        int sz = Math.round(44 * d);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        ilp.setMarginEnd(Math.round(12 * d));
        r.addView(icon, ilp);

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView n = new TextView(a);
        n.setText(name);
        OsrsStyle.text(n, OsrsStyle.ORANGE);
        n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextColor(0xFFD2C29A);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setShadowLayer(1.5f, 1f, 1f, 0xFF000000);
        words.addView(n);
        words.addView(t);
        r.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(r);
    }
}
