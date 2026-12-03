package dev.runedroid;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.TextView;

/** "Slide to unlock" for the AFK screen: drag the knob to the other end and let go. */
@SuppressLint("ViewConstructor")
final class UnlockSlider extends FrameLayout {
    interface Listener {
        /** Any touch on it (keeps it lit while you're about to swipe). */
        void touched();
        void unlocked();
    }

    private final TextView knob, label;
    private final Listener listener;
    private final float density;
    private float downX, startTx;
    private boolean dragging, done;

    UnlockSlider(Context c, CharSequence text, Listener l) {
        super(c);
        listener = l;
        density = c.getResources().getDisplayMetrics().density;

        GradientDrawable track = new GradientDrawable();
        track.setColor(0xE6231D17);
        track.setStroke(dp(2), OsrsStyle.HI);
        track.setCornerRadius(dp(28));
        setBackground(track);

        label = new TextView(c);
        label.setText(text);
        OsrsStyle.text(label, OsrsStyle.DIM);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(56), 0, dp(12), 0); // centred in the part the knob slides over
        addView(label, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        knob = new TextView(c);
        knob.setText("»");
        OsrsStyle.text(knob, OsrsStyle.YELLOW);
        knob.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        knob.setGravity(Gravity.CENTER);
        knob.setIncludeFontPadding(false);
        GradientDrawable k = new GradientDrawable();
        k.setShape(GradientDrawable.OVAL);
        k.setColor(OsrsStyle.ACTIVE);
        k.setStroke(dp(2), OsrsStyle.ACTIVE_HI);
        knob.setBackground(k);
        LayoutParams kl = new LayoutParams(dp(48), dp(48), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        kl.leftMargin = dp(4);
        addView(knob, kl);

        setClickable(true);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private float travel() {
        return Math.max(0, getWidth() - knob.getWidth() - 2 * dp(4));
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (done) return true;
        float m = travel();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                listener.touched();
                // Only a drag that starts on the knob counts (a palm or pocket brushing the track doesn't).
                float left = knob.getX() - dp(12), right = knob.getX() + knob.getWidth() + dp(12);
                dragging = e.getX() >= left && e.getX() <= right;
                downX = e.getX();
                startTx = knob.getTranslationX();
                if (dragging) {
                    knob.animate().cancel();
                    label.animate().cancel();
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!dragging || m <= 0) return true;
                listener.touched();
                float t = Math.max(0, Math.min(m, startTx + e.getX() - downX));
                knob.setTranslationX(t);
                label.setAlpha(1f - t / m);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) return true;
                dragging = false;
                if (e.getActionMasked() == MotionEvent.ACTION_UP && m > 0 && knob.getTranslationX() >= m * 0.85f) {
                    done = true;
                    knob.animate().translationX(m).setDuration(80).withEndAction(listener::unlocked).start();
                } else {
                    knob.animate().translationX(0).setDuration(200).start();
                    label.animate().alpha(1f).setDuration(200).start();
                }
                return true;
            }
            default:
                return true;
        }
    }
}
