package dev.runedroid;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.x11.MainActivity;

/**
 * Puts a small floating button on top of the game window (Termux:X11's MainActivity)
 * that flips between the two control modes:
 *   mouse cursor  - finger works like a laptop trackpad, a cursor moves around, tap = click
 *   tap to click  - the cursor jumps to wherever you tap and clicks there
 * Long-press opens RuneDroid settings.
 */
public class ControlOverlay implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "runedroid_control_toggle";

    @Override
    public void onActivityResumed(Activity activity) {
        if (!(activity instanceof MainActivity))
            return;

        Settings settings = new Settings(activity);
        View root = activity.getWindow().getDecorView();
        TextView button = root.findViewWithTag(TAG);

        if (!settings.showToggle()) {
            if (button != null)
                ((ViewGroup) button.getParent()).removeView(button);
            return;
        }

        if (button == null) {
            button = create(activity, settings);
            activity.addContentView(button, layoutFor(activity, settings.toggleCorner()));
        } else {
            button.setLayoutParams(layoutFor(activity, settings.toggleCorner()));
        }
        updateLabel(button, settings.touchMode());
    }

    private TextView create(Activity activity, Settings settings) {
        TextView b = new TextView(activity);
        b.setTag(TAG);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        b.setAlpha(0.55f);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xCC202020);
        bg.setStroke(dp(activity, 1), 0x88FFFFFF);
        b.setBackground(bg);

        b.setOnClickListener(v -> {
            String next = Settings.MODE_CURSOR.equals(settings.touchMode()) ? Settings.MODE_TAP : Settings.MODE_CURSOR;
            settings.setTouchMode(next);   // Termux:X11 listens for this key and reloads input on the fly
            updateLabel(b, next);
            Toast.makeText(activity, Settings.MODE_CURSOR.equals(next) ? R.string.rd_mode_cursor : R.string.rd_mode_tap,
                    Toast.LENGTH_SHORT).show();
        });
        b.setOnLongClickListener(v -> {
            activity.startActivity(new Intent(activity, SettingsActivity.class));
            return true;
        });
        return b;
    }

    private static void updateLabel(TextView b, String mode) {
        b.setText(Settings.MODE_CURSOR.equals(mode) ? "🖱" : "👆"); // 🖱 / 👆
        b.setContentDescription(Settings.MODE_CURSOR.equals(mode) ? "Mouse cursor mode" : "Tap to click mode");
    }

    private static FrameLayout.LayoutParams layoutFor(Activity a, String corner) {
        int size = dp(a, 44);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        int m = dp(a, 12);
        lp.setMargins(m, m, m, m);
        switch (corner) {
            case "top_right": lp.gravity = Gravity.TOP | Gravity.END; break;
            case "bottom_left": lp.gravity = Gravity.BOTTOM | Gravity.START; break;
            case "bottom_right": lp.gravity = Gravity.BOTTOM | Gravity.END; break;
            default: lp.gravity = Gravity.TOP | Gravity.START; break;
        }
        return lp;
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}
}
