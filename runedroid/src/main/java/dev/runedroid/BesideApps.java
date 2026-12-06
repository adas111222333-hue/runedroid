package dev.runedroid;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Quick settings → Beside the game: a few favourite apps (YouTube, Discord, a music app…) that
 * open next to the game in split screen with one tap. Android 12L and newer start split screen
 * by themselves for an app launched "adjacent"; an app that refuses split screen just opens
 * full screen as usual.
 */
final class BesideApps {
    static final int MAX = 6;

    private BesideApps() {}

    /** The picked apps (package names), in the order they were added. */
    static List<String> load(Settings s) {
        List<String> out = new ArrayList<>();
        for (String p : s.raw().getString(Settings.BESIDE_APPS, "").split(","))
            if (!p.trim().isEmpty() && !out.contains(p.trim())) out.add(p.trim());
        return out;
    }

    static void save(Settings s, List<String> pkgs) {
        s.setString(Settings.BESIDE_APPS, String.join(",", pkgs));
    }

    /** The app's name, or null if it isn't installed (any more). */
    static CharSequence label(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static Drawable icon(Context c, String pkg) {
        try {
            return c.getPackageManager().getApplicationIcon(pkg);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /** Opens the app next to the game. */
    static void open(Activity a, String pkg) {
        Intent i = a.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            Toast.makeText(a, R.string.rd_beside_missing, Toast.LENGTH_LONG).show();
            return;
        }
        ControlOverlay.openBeside(a, i);
    }

    /** Every app with a home-screen icon, by name, to add one; done runs after one was added. */
    static void pick(Activity a, Settings s, Runnable done) {
        List<String> have = load(s);
        new Thread(() -> {
            PackageManager pm = a.getPackageManager();
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> found = pm.queryIntentActivities(home, 0);
            List<String[]> apps = new ArrayList<>(); // {package, name}
            for (ResolveInfo r : found) {
                String pkg = r.activityInfo.packageName;
                if (pkg.equals(a.getPackageName()) || have.contains(pkg)) continue;
                boolean dup = false;
                for (String[] x : apps) if (x[0].equals(pkg)) { dup = true; break; }
                if (!dup) apps.add(new String[]{pkg, String.valueOf(r.loadLabel(pm))});
            }
            apps.sort((x, y) -> x[1].compareToIgnoreCase(y[1]));
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                show(a, s, apps, done);
            });
        }, "rd-beside-apps").start();
    }

    private static void show(Activity a, Settings s, List<String[]> apps, Runnable done) {
        float d = a.getResources().getDisplayMetrics().density;
        int iconPx = Math.round(36 * d);
        Map<String, Drawable> icons = new HashMap<>();
        ArrayAdapter<String[]> list = new ArrayAdapter<String[]>(a, 0, apps) {
            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = convert instanceof TextView ? (TextView) convert : new TextView(a);
                String[] app = getItem(pos);
                t.setText(app[1]);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setMinHeight(Math.round(56 * d));
                t.setPadding(Math.round(20 * d), Math.round(4 * d), Math.round(16 * d), Math.round(4 * d));
                t.setCompoundDrawablePadding(Math.round(16 * d));
                Drawable ic = icons.get(app[0]);
                if (ic == null && !icons.containsKey(app[0])) { // loaded as rows come into view
                    ic = icon(a, app[0]);
                    icons.put(app[0], ic);
                }
                if (ic != null) ic.setBounds(0, 0, iconPx, iconPx);
                t.setCompoundDrawables(ic, null, null, null);
                return t;
            }
        };
        new androidx.appcompat.app.AlertDialog.Builder(a)
                .setTitle(R.string.rd_beside_pick_title)
                .setAdapter(list, (dlg, which) -> {
                    List<String> now = load(s);
                    String pkg = apps.get(which)[0];
                    if (!now.contains(pkg) && now.size() < MAX) {
                        now.add(pkg);
                        save(s, now);
                    }
                    done.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
