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

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            setPreferencesFromResource(R.xml.runedroid_prefs, rootKey);

            // Applied by the game window for whichever orientation it's in when you go back.


            Preference url = findPreference(Settings.ROOTFS_URL);
            if (url != null)
                url.setSummaryProvider(p -> new Settings(requireContext()).rootfsUrl());

            click("rd_import_credentials", () -> pickCredentials.launch(new String[]{"*/*"}));
            click("rd_remove_credentials", () -> {
                File f = new Paths(requireContext()).credentials();
                toast(f.delete() ? R.string.rd_credentials_removed : R.string.rd_credentials_none);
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
