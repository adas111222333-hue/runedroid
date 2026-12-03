package dev.runedroid;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A small Old School panel over the game with a title and rows of tiles (the keyboard menu,
 * the interface zones list). Drawn inside the game's own overlay rather than as an Android
 * pop-up, so it always shows and never takes the game window's focus. Tapping outside closes it.
 */
final class GamePanel {
    final FrameLayout scrim;
    private final LinearLayout panel, body;
    private final Context c;
    private final float d;
    private final int cols;
    private LinearLayout row;

    GamePanel(Context c, String tag, String title, int viewW, int cols, Runnable close) {
        this.c = c;
        this.d = c.getResources().getDisplayMetrics().density;
        this.cols = cols;
        scrim = new FrameLayout(c);
        scrim.setTag(tag);
        scrim.setBackgroundColor(0x80000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> close.run());
        scrim.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(OsrsStyle.panel(c));
        panel.setClickable(true); // taps on the panel itself don't close it
        int pad = dp(14);
        panel.setPadding(pad, dp(8), pad, pad);
        int w = viewW > 0 ? Math.min(viewW - dp(24), dp(520)) : dp(360);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        plp.topMargin = plp.bottomMargin = dp(12);
        scrim.addView(panel, plp);

        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(c);
        t.setText(title);
        OsrsStyle.text(t, OsrsStyle.ORANGE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView x = new TextView(c);
        x.setText("✕"); // ✕
        x.setGravity(Gravity.CENTER);
        OsrsStyle.text(x, OsrsStyle.ORANGE);
        x.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        x.setBackground(new OsrsStyle.Bevel(c, false));
        x.setOnClickListener(v -> close.run());
        bar.addView(x, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(6);
        panel.addView(bar, blp);

        // The tiles scroll when there are more than fit (a phone held sideways).
        android.widget.ScrollView scroll = new android.widget.ScrollView(c);
        scroll.setVerticalScrollBarEnabled(true);
        body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** A small heading between groups of tiles. */
    void section(String text) {
        TextView t = new TextView(c);
        t.setText(text);
        OsrsStyle.text(t, OsrsStyle.YELLOW);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setPadding(dp(4), dp(8), dp(4), dp(2));
        body.addView(t);
        row = null;
    }

    /** Adds a tile to the current row (a new row once this one is full). On = red, like a selected tab. */
    TextView tile(String text, boolean on, Runnable click) {
        if (row == null || row.getChildCount() >= cols) newRow();
        TextView t = new TextView(c);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        int p = dp(4);
        t.setPadding(p, p, p, p);
        t.setBackground(new OsrsStyle.Bevel(c, false));
        paint(t, on);
        t.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        int m = dp(3);
        lp.setMargins(m, m, m, m);
        row.addView(t, lp);
        return t;
    }

    /** Shows a tile as on / off (for tiles that flip in place). */
    static void paint(TextView t, boolean on) {
        if (t.getBackground() instanceof OsrsStyle.Bevel)
            ((OsrsStyle.Bevel) t.getBackground()).set(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, on);
        OsrsStyle.text(t, on ? OsrsStyle.YELLOW : OsrsStyle.ORANGE);
    }

    /** Starts a new row of tiles. */
    void newRow() {
        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** A line of small text under the tiles. */
    void hint(String text) {
        TextView t = new TextView(c);
        t.setText(text);
        OsrsStyle.text(t, OsrsStyle.DIM);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setPadding(dp(4), dp(6), dp(4), 0);
        body.addView(t);
        row = null;
    }

    private int dp(float v) {
        return Math.round(v * d);
    }
}
