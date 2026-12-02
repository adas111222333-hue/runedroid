package dev.runedroid;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.termux.x11.LoriePreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class SettingsActivity extends AppCompatActivity {
    /** Key of a setting to scroll to when opening (e.g. from holding Fn on the game keyboard). */
    public static final String EXTRA_SCROLL_TO = "dev.runedroid.SCROLL_TO";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getSupportActionBar() != null)
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        if (savedInstanceState == null)
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new Fragment())
                    .commit();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    public static class Fragment extends PreferenceFragmentCompat {
        private final ActivityResultLauncher<String[]> pickCredentials =
                registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::importCredentials);
        private final ActivityResultLauncher<String> createBackup =
                registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), this::writeBackup);
        private final ActivityResultLauncher<String[]> pickBackup =
                registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::confirmRestore);
        private static final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

        /** Roomier rows that are easier on the eyes: our own layouts for every setting. */
        private static void spaceOut(androidx.preference.PreferenceGroup g) {
            for (int i = 0; i < g.getPreferenceCount(); i++) {
                Preference p = g.getPreference(i);
                p.setIconSpaceReserved(false);
                p.setSingleLineTitle(false);
                if (p instanceof androidx.preference.PreferenceCategory) {
                    p.setLayoutResource(R.layout.rd_pref_category);
                    spaceOut((androidx.preference.PreferenceGroup) p);
                } else if (p instanceof androidx.preference.SeekBarPreference) {
                    p.setLayoutResource(R.layout.rd_pref_seekbar);
                } else {
                    p.setLayoutResource(R.layout.rd_pref);
                    if (p instanceof androidx.preference.PreferenceGroup) spaceOut((androidx.preference.PreferenceGroup) p);
                }
            }
        }

        @Override
        public void onViewCreated(@androidx.annotation.NonNull android.view.View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            setDivider(androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.rd_pref_divider));
            setDividerHeight(Math.round(2 * getResources().getDisplayMetrics().density));
            getListView().setPadding(0, 0, 0, Math.round(32 * getResources().getDisplayMetrics().density));
            getListView().setClipToPadding(false);
            String to = requireActivity().getIntent().getStringExtra(EXTRA_SCROLL_TO);
            if (to != null && savedInstanceState == null) scrollToPreference(to);
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            setPreferencesFromResource(R.xml.runedroid_prefs, rootKey);
            spaceOut(getPreferenceScreen());

            androidx.preference.ListPreference heap = findPreference(Settings.HEAP);
            if (heap != null) limitHeapChoices(heap);

            Preference url = findPreference(Settings.ROOTFS_URL);
            if (url != null)
                url.setSummaryProvider(p -> new Settings(requireContext()).rootfsUrl());

            click("rd_jagex_login", () -> startActivity(new Intent(requireContext(), JagexLoginActivity.class)));
            click("rd_import_credentials", () -> pickCredentials.launch(new String[]{"*/*"}));
            click("rd_remove_credentials", () -> {
                File f = new Paths(requireContext()).credentials();
                toast(f.delete() ? R.string.rd_credentials_removed : R.string.rd_credentials_none);
            });
            Preference sustained = findPreference(Settings.SUSTAINED);
            android.os.PowerManager power = requireContext().getSystemService(android.os.PowerManager.class);
            if (sustained != null && (power == null || !power.isSustainedPerformanceModeSupported())) {
                sustained.setEnabled(false);
                sustained.setSummary(R.string.rd_sustained_unsupported);
            }
            click("rd_zones_help", () -> {
                if (!GameService.running) {
                    toast(R.string.rd_move_start_game);
                    return;
                }
                ControlOverlay.editRequested = true;
                ControlOverlay.zonesRequested = true;
                startActivity(new Intent(requireContext(), com.termux.x11.MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                requireActivity().finish();
            });
            click("rd_zones_reset", () -> {
                Zones.reset(getPreferenceManager().getSharedPreferences());
                toast(R.string.rd_zones_reset_done);
            });
            click("rd_move_buttons", () -> {
                if (!GameService.running) {
                    toast(R.string.rd_move_start_game);
                    return;
                }
                ControlOverlay.editRequested = true;
                startActivity(new Intent(requireContext(), com.termux.x11.MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                requireActivity().finish();
            });
            click("rd_backup", () -> createBackup.launch("runedroid-backup-"
                        + new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date()) + ".zip"));
            click("rd_restore", () -> {
                if (GameService.running) {
                    toast(R.string.rd_stop_first);
                    return;
                }
                if (!new Paths(requireContext()).rootfsInstalled()) {
                    toast(R.string.rd_install_first);
                    return;
                }
                pickBackup.launch(new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
            });
            click("rd_reinstall_env", () -> startActivity(new Intent(requireContext(), LauncherActivity.class)
                    .putExtra(LauncherActivity.EXTRA_INSTALL_ENV, true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)));
            click("rd_kb_reset", () -> {
                new Settings(requireContext()).resetKbLayout();
                toast(R.string.rd_kb_reset_done);
            });
            click("rd_reset_positions", () -> {
                ControlOverlay.resetPositions(getPreferenceManager().getSharedPreferences());
                toast(R.string.rd_positions_reset);
            });
            click("rd_battery", () -> {
                android.os.PowerManager pm = requireContext().getSystemService(android.os.PowerManager.class);
                if (pm.isIgnoringBatteryOptimizations(requireContext().getPackageName())) {
                    toast(R.string.rd_battery_already);
                    return;
                }
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + requireContext().getPackageName())));
            });
            Preference checkNow = findPreference("rd_check_now");
            if (checkNow != null) {
                String sha = BuildConfig.GIT_SHA.length() >= 7 ? " (" + BuildConfig.GIT_SHA.substring(0, 7) + ")" : "";
                checkNow.setSummary(getString(R.string.rd_version_summary, BuildConfig.VERSION_NAME + sha,
                        java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(BuildConfig.BUILD_TIME))));
            }
            click("rd_check_now", this::checkForUpdatesNow);
            click("rd_advanced_display", () -> startActivity(new Intent(requireContext(), LoriePreferences.class)));
        }

        /**
         * Lists only the Java memory sizes this device has room for: up to ~45% of its RAM, the
         * rest stays for Android, the graphics driver and the X server.
         */
        private void limitHeapChoices(androidx.preference.ListPreference heap) {
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            ((android.app.ActivityManager) requireContext().getSystemService(android.content.Context.ACTIVITY_SERVICE))
                    .getMemoryInfo(mi);
            long maxMb = Math.max(1024, mi.totalMem / (1024 * 1024) * 45 / 100);
            CharSequence[] names = heap.getEntries(), values = heap.getEntryValues();
            java.util.List<CharSequence> keepNames = new java.util.ArrayList<>(), keepValues = new java.util.ArrayList<>();
            String current = heap.getValue();
            for (int i = 0; i < values.length; i++) {
                String v = values[i].toString();
                long mb;
                try { mb = Long.parseLong(v.substring(0, v.length() - 1)); } catch (NumberFormatException e) { continue; }
                if (mb <= maxMb || v.equals(current)) {
                    keepNames.add(names[i]);
                    keepValues.add(values[i]);
                }
            }
            heap.setEntries(keepNames.toArray(new CharSequence[0]));
            heap.setEntryValues(keepValues.toArray(new CharSequence[0]));
        }

        private void checkForUpdatesNow() {
            android.content.Context ctx = requireContext();
            Settings s = new Settings(ctx);
            if (UpdateChecker.repo(s) == null) {
                toast(R.string.rd_update_no_repo);
                return;
            }
            Toast.makeText(ctx, R.string.rd_update_checking, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                UpdateChecker.Result r = UpdateChecker.check(s, new Paths(ctx));
                if (getActivity() == null) return;
                requireActivity().runOnUiThread(() -> showResult(r));
            }, "runedroid-update-check").start();
        }

        private void showResult(UpdateChecker.Result r) {
            if (getActivity() == null) return;
            androidx.appcompat.app.AlertDialog.Builder b = new androidx.appcompat.app.AlertDialog.Builder(requireContext());
            if (r == null) {
                b.setMessage(R.string.rd_update_failed).setPositiveButton(android.R.string.ok, null);
            } else if (r.apkUrl != null) {
                b.setMessage(r.envNewer ? R.string.rd_update_both : R.string.rd_update_app_available)
                        .setPositiveButton(R.string.rd_update, (d, w) -> downloadAndInstall(r.apkUrl))
                        .setNegativeButton(R.string.rd_later, null);
            } else if (r.envNewer) {
                b.setMessage(R.string.rd_update_env_available)
                        .setPositiveButton(R.string.rd_update, (d, w) -> startActivity(
                                new Intent(requireContext(), LauncherActivity.class)
                                        .putExtra(LauncherActivity.EXTRA_INSTALL_ENV, true)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)))
                        .setNegativeButton(R.string.rd_later, null);
            } else {
                b.setMessage(R.string.rd_up_to_date).setPositiveButton(android.R.string.ok, null);
            }
            b.show();
        }

        private void downloadAndInstall(String url) {
            android.app.Activity act = requireActivity();
            Toast.makeText(act, R.string.rd_update_downloading, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    java.io.File apk = UpdateChecker.downloadApk(act, url);
                    act.runOnUiThread(() -> UpdateChecker.install(act, apk));
                } catch (Exception e) {
                    act.runOnUiThread(() -> Toast.makeText(act, getString(R.string.rd_install_failed, e.getMessage()),
                            Toast.LENGTH_LONG).show());
                }
            }, "runedroid-apk-download").start();
        }

        private void click(String key, Runnable r) {
            Preference p = findPreference(key);
            if (p != null)
                p.setOnPreferenceClickListener(x -> { r.run(); return true; });
        }

        /** Zips ~/.runelite into the file the user picked (off the main thread). */
        private void writeBackup(Uri uri) {
            if (uri == null) return;
            android.content.Context ctx = requireContext().getApplicationContext();
            File home = new Paths(ctx).runeliteHome();
            Toast.makeText(ctx, R.string.rd_backup_working, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String msg;
                boolean ok = false;
                try (OutputStream o = ctx.getContentResolver().openOutputStream(uri)) {
                    if (o == null) throw new java.io.IOException("can't write to that file");
                    RuneLiteBackup.Result r = RuneLiteBackup.write(home,
                            androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx), o);
                    msg = ctx.getString(R.string.rd_backup_done, r.files,
                            android.text.format.Formatter.formatShortFileSize(ctx, r.bytes));
                    ok = true;
                } catch (Exception e) {
                    msg = ctx.getString(R.string.rd_backup_failed, e.getMessage());
                }
                if (!ok) {
                    // Don't leave a broken zip behind.
                    try { android.provider.DocumentsContract.deleteDocument(ctx.getContentResolver(), uri); } catch (Exception ignored) {}
                }
                String m = msg;
                ui.post(() -> Toast.makeText(ctx, m, Toast.LENGTH_LONG).show());
            }, "runedroid-backup").start();
        }

        private void confirmRestore(Uri uri) {
            if (uri == null || getActivity() == null) return;
            new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle(R.string.rd_restore_title)
                    .setMessage(R.string.rd_restore_confirm)
                    .setPositiveButton(R.string.rd_restore, (d, w) -> restoreBackup(uri))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        /** Unpacks a backup (or a PC's .runelite zip) into ~/.runelite (off the main thread). */
        private void restoreBackup(Uri uri) {
            android.content.Context ctx = requireContext().getApplicationContext();
            if (GameService.running) {
                Toast.makeText(ctx, R.string.rd_stop_first, Toast.LENGTH_SHORT).show();
                return;
            }
            File home = new Paths(ctx).runeliteHome();
            Toast.makeText(ctx, R.string.rd_restore_working, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String msg;
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("can't open that file");
                    //noinspection ResultOfMethodCallIgnored
                    home.mkdirs();
                    RuneLiteBackup.Result r = RuneLiteBackup.restore(home,
                            androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx), in);
                    msg = r.appSettings > 0 ? ctx.getString(R.string.rd_restore_done_all, r.files)
                            : ctx.getString(R.string.rd_restore_done, r.files);
                    // Show the restored values on this screen.
                    if (r.appSettings > 0) ui.post(() -> { if (getActivity() != null) getActivity().recreate(); });
                } catch (Exception e) {
                    msg = ctx.getString(R.string.rd_restore_failed, e.getMessage());
                }
                String m = msg;
                ui.post(() -> Toast.makeText(ctx, m, Toast.LENGTH_LONG).show());
            }, "runedroid-restore").start();
        }

        private void importCredentials(Uri uri) {
            if (uri == null) return;
            Paths paths = new Paths(requireContext());
            if (!paths.rootfsInstalled()) {
                toast(R.string.rd_install_first);
                return;
            }
            File out = paths.credentials();
            //noinspection ResultOfMethodCallIgnored
            out.getParentFile().mkdirs();
            try (InputStream in = requireContext().getContentResolver().openInputStream(uri);
                 OutputStream o = new FileOutputStream(out)) {
                if (in == null) throw new java.io.IOException("can't open file");
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                toast(R.string.rd_credentials_imported);
            } catch (Exception e) {
                Toast.makeText(requireContext(), getString(R.string.rd_credentials_failed, e.getMessage()), Toast.LENGTH_LONG).show();
            }
        }

        private void toast(int res) {
            Toast.makeText(requireContext(), res, Toast.LENGTH_SHORT).show();
        }
    }
}
