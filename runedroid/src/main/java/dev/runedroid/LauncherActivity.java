package dev.runedroid;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.x11.MainActivity;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

public class LauncherActivity extends AppCompatActivity {
    /** Open the launcher straight into "update environment" (from Settings → Check for updates). */
    public static final String EXTRA_INSTALL_ENV = "dev.runedroid.INSTALL_ENV";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Paths paths;
    private TextView status, log, tips;
    private ProgressBar progress;
    private Button play, stop, settings;
    private ScrollView logScroll;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_launcher);
        paths = new Paths(this);

        status = findViewById(R.id.status);
        progress = findViewById(R.id.progress);
        play = findViewById(R.id.play);
        stop = findViewById(R.id.stop);
        settings = findViewById(R.id.settings);
        log = findViewById(R.id.log);
        logScroll = findViewById(R.id.log_scroll);
        tips = findViewById(R.id.tips);

        play.setOnClickListener(v -> onPlay());
        stop.setOnClickListener(v -> startService(new Intent(this, GameService.class).setAction(GameService.ACTION_STOP)));
        settings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        handleIntent(getIntent());
        findViewById(R.id.share_log).setOnClickListener(v -> shareLog());
        findViewById(R.id.check_updates).setOnClickListener(v -> checkForUpdates(true));
        findViewById(R.id.discord).setOnClickListener(v -> openLink(getString(R.string.rd_discord_url)));
        findViewById(R.id.account).setOnClickListener(v -> startActivity(new Intent(this, JagexLoginActivity.class)));
        // Two clients mode: the second character's login.
        findViewById(R.id.account2).setOnClickListener(v -> startActivity(new Intent(this, JagexLoginActivity.class)
                .putExtra(JagexLoginActivity.EXTRA_SLOT, 2)));
        findViewById(R.id.account2).setOnLongClickListener(v -> {
            if (!paths.credentials2().isFile()) return false;
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setMessage(R.string.rd_account2_remove)
                    .setPositiveButton(R.string.rd_remove, (d, w) -> {
                        //noinspection ResultOfMethodCallIgnored
                        paths.credentials2().delete();
                        refresh();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_INSTALL_ENV, false)) {
            intent.removeExtra(EXTRA_INSTALL_ENV);
            ui.post(this::confirmInstall);
        }
        // Home-screen shortcut: "Play <character>" / "Play both" straight from the launcher icon.
        if (intent != null && ACTION_PLAY.equals(intent.getAction())) {
            String start = intent.getStringExtra(EXTRA_START);
            intent.setAction(Intent.ACTION_MAIN);
            ui.post(() -> {
                if (start != null && !GameService.running && new Settings(this).dualActive()) {
                    new Settings(this).setStartClients(start);
                    shortcutStart = true;
                }
                onPlay();
            });
        }
    }

    static final String ACTION_PLAY = "dev.runedroid.PLAY", EXTRA_START = "dev.runedroid.START_CLIENTS";
    /** Play came from a shortcut that already says who plays: don't ask. */
    private boolean shortcutStart;

    /** Long-press the app icon: Play (one character), or Play each character / both (two clients). */
    private void updateShortcuts() {
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null) return;
        java.util.List<android.content.pm.ShortcutInfo> list = new java.util.ArrayList<>();
        android.graphics.drawable.Icon icon = android.graphics.drawable.Icon.createWithResource(this, R.mipmap.rd_launcher);
        Settings s = new Settings(this);
        if (s.dualActive()) {
            String n1 = displayName(paths.credentials()), n2 = displayName(paths.credentials2());
            list.add(shortcut("play1", getString(R.string.rd_shortcut_play, n1 == null || "?".equals(n1) ? getString(R.string.rd_qs_client1) : n1), "1", icon));
            list.add(shortcut("play2", getString(R.string.rd_shortcut_play, n2 == null || "?".equals(n2) ? getString(R.string.rd_qs_client2) : n2), "2", icon));
            list.add(shortcut("play12", getString(R.string.rd_shortcut_both), "12", icon));
        } else if (paths.credentials().isFile()) {
            list.add(shortcut("play", getString(R.string.rd_shortcut_play_one), null, icon));
        }
        try {
            sm.setDynamicShortcuts(list);
        } catch (RuntimeException ignored) {
            // rate-limited or not allowed by the launcher: no shortcuts this time
        }
    }

    private android.content.pm.ShortcutInfo shortcut(String id, String label, String start, android.graphics.drawable.Icon icon) {
        Intent i = new Intent(this, LauncherActivity.class).setAction(ACTION_PLAY);
        if (start != null) i.putExtra(EXTRA_START, start);
        return new android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(label.length() > 25 ? label.substring(0, 25) : label)
                .setLongLabel(label)
                .setIcon(icon)
                .setIntent(i)
                .build();
    }

    /** The last game ended by itself (within the last 10 minutes): offer to open it again. */
    private void offerReopen() {
        android.content.SharedPreferences p = new Settings(this).raw();
        long at = p.getLong(GameService.CLOSED_BY_ITSELF, 0);
        if (at == 0 || GameService.running) return;
        p.edit().remove(GameService.CLOSED_BY_ITSELF).apply();
        getSystemService(android.app.NotificationManager.class).cancel(3); // the "closed by itself" one
        if (System.currentTimeMillis() - at > 10 * 60_000L) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.rd_closed_title)
                .setMessage(CrashReason.explain(tail(paths.sessionLog(), 30_000)))
                .setPositiveButton(R.string.rd_reopen, (d, w) -> { shortcutStart = true; onPlay(); })
                .setNeutralButton(R.string.rd_share_log, (d, w) -> shareLog())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static long lastUpdateCheck;
    private boolean playAnyway;
    private static boolean askedEnvRequired;

    /** Asks once per launch of the app when this APK needs a newer environment than installed. */
    private void promptIfEnvRequired() {
        if (askedEnvRequired || RootfsInstaller.running || GameService.running || !paths.envTooOld()) return;
        askedEnvRequired = true;
        new AlertDialog.Builder(this)
                .setTitle(R.string.rd_env_required_title)
                .setMessage(R.string.rd_env_required)
                .setPositiveButton(R.string.rd_update, (d, w) -> startInstall())
                .setNegativeButton(R.string.rd_later, null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(ticker);
        checkForUpdates(false);
        updateShortcuts();
        if (!new Settings(this).raw().getBoolean(RISK_SEEN, false)) {
            showRiskWarning(); // the other prompts come after it's been read
            return;
        }
        promptIfEnvRequired();
        offerReopen();
        showWhatsNew();
    }

    private static final String RISK_SEEN = "rd_risk_warning_seen";

    /** Once: the account risk, before anything else (also for people who never read the README). */
    private void showRiskWarning() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.rd_risk_title)
                .setMessage(R.string.rd_risk_text)
                .setCancelable(false)
                .setPositiveButton(R.string.rd_risk_ok, (d, w) -> {
                    new Settings(this).raw().edit().putBoolean(RISK_SEEN, true).apply();
                    promptIfEnvRequired();
                    offerReopen();
                    showWhatsNew();
                })
                .setNegativeButton(R.string.rd_risk_close, (d, w) -> finish())
                .show();
    }

    /** First start of a new version (after an update, not a fresh install): what's new in it. */
    private void showWhatsNew() {
        android.content.SharedPreferences sp = new Settings(this).raw();
        String seen = sp.getString("rd_whats_new_seen", null);
        if (BuildConfig.VERSION_NAME.equals(seen)) return;
        sp.edit().putString("rd_whats_new_seen", BuildConfig.VERSION_NAME).apply();
        // Fresh install: nothing to compare with. (Before this version nothing was stored, so
        // an installed environment means it's an update.)
        if (seen == null && !paths.rootfsInstalled()) return;
        String notes;
        try (java.io.InputStream in = getAssets().open("whats-new.txt")) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            notes = new String(o.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (java.io.IOException e) {
            return; // built without notes (a local build)
        }
        if (notes.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.rd_whats_new_in, BuildConfig.VERSION_NAME))
                .setMessage(UpdateChecker.asList(notes))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** Asks GitHub whether apk-latest / rootfs-latest are newer than what's installed (max every 10 min). */
    private void checkForUpdates(boolean force) {
        Settings s = new Settings(this);
        if (!force && (!s.updateCheck() || System.currentTimeMillis() - lastUpdateCheck < 10 * 60_000L))
            return;
        lastUpdateCheck = System.currentTimeMillis();
        Button btn = findViewById(R.id.check_updates);
        if (force) {
            btn.setEnabled(false);
            btn.setText(R.string.rd_update_checking);
        }
        new Thread(() -> {
            UpdateChecker.Result r = UpdateChecker.check(s, paths);
            ui.post(() -> {
                btn.setEnabled(true);
                btn.setText(R.string.rd_check_updates);
                showUpdate(r);
                if (force && r == null)
                    android.widget.Toast.makeText(this, UpdateChecker.repo(s) == null ? R.string.rd_update_no_repo : R.string.rd_update_failed, android.widget.Toast.LENGTH_LONG).show();
                else if (force && r.apkUrl == null && !r.envNewer)
                    android.widget.Toast.makeText(this, getString(R.string.rd_up_to_date) + " (v" + BuildConfig.VERSION_NAME + ")", android.widget.Toast.LENGTH_SHORT).show();
            });
        }, "runedroid-update-check").start();
    }

    private void showUpdate(UpdateChecker.Result r) {
        View banner = findViewById(R.id.update_banner);
        TextView text = findViewById(R.id.update_text);
        Button button = findViewById(R.id.update_button);
        if (r == null || (r.apkUrl == null && !r.envNewer)) {
            banner.setVisibility(View.GONE);
            return;
        }
        banner.setVisibility(View.VISIBLE);
        if (r.apkUrl != null) {
            String avail = r.apkVersion != null
                    ? getString(R.string.rd_update_app_available_v, r.apkVersion, BuildConfig.VERSION_NAME)
                    : getString(R.string.rd_update_app_available);
            text.setText(avail);
            if (r.apkNotes != null) { // "What's new ›": the new version's notes before updating
                text.setText(avail + "\n" + getString(R.string.rd_whats_new_link));
                text.setOnClickListener(v -> new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.rd_whats_new_in, r.apkVersion != null ? r.apkVersion : "?"))
                        .setMessage(UpdateChecker.asList(r.apkNotes))
                        .setPositiveButton(android.R.string.ok, null)
                        .show());
            } else {
                text.setOnClickListener(null);
            }
            button.setOnClickListener(v -> {
                button.setEnabled(false);
                text.setText(R.string.rd_update_downloading);
                new Thread(() -> {
                    try {
                        File apk = UpdateChecker.downloadApk(this, r.apkUrl);
                        ui.post(() -> {
                            button.setEnabled(true);
                            text.setText(r.apkNotes != null ? avail + "\n" + getString(R.string.rd_whats_new_link) : avail);
                            UpdateChecker.install(this, apk);
                        });
                    } catch (Exception e) {
                        ui.post(() -> {
                            button.setEnabled(true);
                            text.setText(getString(R.string.rd_install_failed, e.getMessage()));
                        });
                    }
                }, "runedroid-apk-download").start();
            });
        } else {
            text.setOnClickListener(null);
            text.setText(R.string.rd_update_env_available);
            button.setOnClickListener(v -> confirmInstall());
            android.content.SharedPreferences sp = new Settings(this).raw();
            if (sp.getLong("rd_env_prompted", 0) < r.envTime && !GameService.running && !RootfsInstaller.running) {
                sp.edit().putLong("rd_env_prompted", r.envTime).apply();
                new AlertDialog.Builder(this)
                        .setTitle(R.string.rd_update_env)
                        .setMessage(R.string.rd_update_env_prompt)
                        .setPositiveButton(R.string.rd_update, (d, w) -> startInstall())
                        .setNegativeButton(R.string.rd_later, null)
                        .show();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(ticker);
    }

    private int waitedForStop;

    private void onPlay() {
        if (GameService.running && GameService.stopping) {
            // Still shutting the last game down: start the new one as soon as that's done.
            status.setText(R.string.rd_status_stopping);
            play.setEnabled(false);
            if (waitedForStop++ < 40) ui.postDelayed(this::onPlay, 250);
            return;
        }
        waitedForStop = 0;
        if (!paths.rootfsInstalled()) {
            confirmInstall();
            return;
        }
        if (paths.envTooOld() && !GameService.running && !playAnyway) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.rd_env_required_title)
                    .setMessage(R.string.rd_env_required)
                    .setPositiveButton(R.string.rd_update, (d, w) -> startInstall())
                    .setNegativeButton(R.string.rd_play_anyway, (d, w) -> { playAnyway = true; onPlay(); })
                    .show();
            return;
        }
        Settings s = new Settings(this);
        if (!GameService.running && !s.raw().getBoolean(RuneLiteSetup.ASKED, false)) {
            // Once: most people never find RuneLite's GPU plugin on their own and think it's slow.
            new AlertDialog.Builder(this)
                    .setTitle(R.string.rd_rl_setup_title)
                    .setMessage(getString(R.string.rd_rl_setup_text, RuneLiteSetup.FPS, RuneLiteSetup.BACKGROUND_FPS))
                    .setPositiveButton(R.string.rd_rl_setup_yes, (d, w) -> {
                        s.raw().edit().putBoolean(RuneLiteSetup.ASKED, true).putBoolean(RuneLiteSetup.PENDING, true).apply();
                        onPlay();
                    })
                    .setNegativeButton(R.string.rd_rl_setup_no, (d, w) -> {
                        s.raw().edit().putBoolean(RuneLiteSetup.ASKED, true).apply();
                        onPlay();
                    })
                    .setCancelable(false)
                    .show();
            return;
        }
        boolean askWho = !shortcutStart;
        shortcutStart = false;
        if (!GameService.running && s.dualActive() && askWho) {
            // Two characters logged in: play one of them, or both side by side. The other one can
            // be opened or closed later from quick settings.
            String n1 = displayName(paths.credentials()), n2 = displayName(paths.credentials2());
            String[] who = {
                    n1 == null || "?".equals(n1) ? getString(R.string.rd_qs_client1) : n1,
                    n2 == null || "?".equals(n2) ? getString(R.string.rd_qs_client2) : n2,
                    getString(R.string.rd_play_both)};
            new AlertDialog.Builder(this)
                    .setTitle(R.string.rd_play_who)
                    .setItems(who, (d, w) -> {
                        s.setStartClients(w == 0 ? "1" : w == 1 ? "2" : "12");
                        launch();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        launch();
    }

    private void launch() {
        // A monitor or TV is connected (and we're on the phone's screen): play on which one?
        android.view.Display tv = GameService.running ? null : externalDisplay();
        if (tv != null && pickedDisplay == null) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.rd_where_title)
                    .setItems(new String[]{getString(R.string.rd_where_phone), getString(R.string.rd_where_tv, tv.getName())},
                            (d, w) -> { pickedDisplay = w == 1 ? tv.getDisplayId() : android.view.Display.DEFAULT_DISPLAY; launch(); })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        int displayId = pickedDisplay != null ? pickedDisplay : myDisplayId();
        pickedDisplay = null;
        if (!GameService.running) {
            Settings s = new Settings(this);
            s.raw().edit().putInt(Settings.GAME_DISPLAY, displayId).apply();
            // Decided here too (not only in the service) so the game window already knows it.
            s.startUiScale(this);
            startForegroundService(new Intent(this, GameService.class).setAction(GameService.ACTION_START));
        }
        Intent game = new Intent(this, MainActivity.class);
        if (displayId != myDisplayId()) {
            try {
                android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
                o.setLaunchDisplayId(displayId);
                startActivity(game.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o.toBundle());
                return;
            } catch (RuntimeException e) { // that screen only mirrors the phone
                android.widget.Toast.makeText(this, R.string.rd_where_failed, android.widget.Toast.LENGTH_LONG).show();
            }
        }
        startActivity(game);
    }

    /** Chosen in the "where to play" question, for the launch() right after it. */
    private Integer pickedDisplay;

    @SuppressWarnings("deprecation")
    private int myDisplayId() {
        android.view.Display d = android.os.Build.VERSION.SDK_INT >= 30 ? getDisplay() : getWindowManager().getDefaultDisplay();
        return d != null ? d.getDisplayId() : android.view.Display.DEFAULT_DISPLAY;
    }

    /** A connected monitor or TV that apps can open on, when we're on the phone's own screen. */
    private android.view.Display externalDisplay() {
        if (myDisplayId() != android.view.Display.DEFAULT_DISPLAY) return null; // already on it
        android.hardware.display.DisplayManager dm = getSystemService(android.hardware.display.DisplayManager.class);
        if (dm == null) return null;
        for (android.view.Display d : dm.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() == android.view.Display.DEFAULT_DISPLAY || d.getState() != android.view.Display.STATE_ON) continue;
            if ((d.getFlags() & android.view.Display.FLAG_PRIVATE) != 0) continue;
            return d;
        }
        return null;
    }

    private void confirmInstall() {
        if (RootfsInstaller.running) return;
        if (GameService.running) {
            new AlertDialog.Builder(this).setMessage(R.string.rd_stop_first).setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        boolean update = paths.rootfsInstalled();
        new AlertDialog.Builder(this)
                .setTitle(update ? R.string.rd_update_env : R.string.rd_install_env)
                .setMessage(getString(R.string.rd_install_message, new Settings(this).rootfsUrl()))
                .setPositiveButton(update ? R.string.rd_update : R.string.rd_install, (d, w) -> startInstall())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void startInstall() {
        String url = new Settings(this).rootfsUrl();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        new Thread(() -> {
            String result;
            try {
                RootfsInstaller.install(this, paths, url, (stage, done, total) -> ui.post(() -> {
                    status.setText(total > 1 ? stage + " " + (done >> 20) + " / " + (total >> 20) + " MB" : stage);
                    progress.setIndeterminate(total <= 1);
                    if (total > 1) progress.setProgress((int) (done * 1000 / total));
                }));
                result = getString(R.string.rd_install_done);
            } catch (Exception e) {
                result = getString(R.string.rd_install_failed, e.getMessage());
            }
            String msg = result;
            ui.post(() -> {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                progress.setVisibility(View.GONE);
                refresh();
                checkForUpdates(true);
                new AlertDialog.Builder(this).setMessage(msg).setPositiveButton(android.R.string.ok, null).show();
            });
        }, "runedroid-install").start();
    }

    /** "Log in with Jagex Account", or who's logged in. */
    private void showAccount() {
        Button b = findViewById(R.id.account);
        String name = displayName(paths.credentials());
        b.setText(name == null ? getString(R.string.rd_account_login) : getString(R.string.rd_account_logged_in, name));
        Button b2 = findViewById(R.id.account2);
        boolean dual = new Settings(this).dualClients();
        b2.setVisibility(dual ? View.VISIBLE : View.GONE);
        if (dual) {
            String name2 = displayName(paths.credentials2());
            b2.setText(name2 == null ? getString(R.string.rd_account2_login) : getString(R.string.rd_account2_logged_in, name2));
        }
    }

    /** Character name in a saved login, "?" if it has none, null if there's no login. */
    static String displayName(java.io.File f) {
        if (!f.isFile()) return null;
        java.util.Properties p = new java.util.Properties();
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            p.load(in);
            String name = p.getProperty("JX_DISPLAY_NAME", "").trim();
            return name.isEmpty() || "null".equals(name) ? "?" : name;
        } catch (Exception e) {
            return "?";
        }
    }

    private void refresh() {
        showAccount();
        boolean installing = RootfsInstaller.running;
        boolean installed = paths.rootfsInstalled();
        boolean running = GameService.running;

        String env = installed ? paths.envBuilt() : "";
        if (env.length() >= 10) env = env.substring(0, 10);
        else if (env.isEmpty()) env = getString(installed ? R.string.rd_unknown : R.string.rd_env_none);
        ((TextView) findViewById(R.id.version)).setText(getString(R.string.rd_version_line, BuildConfig.VERSION_NAME, env));

        if (!installing) {
            if (running && GameService.stopping) status.setText(R.string.rd_status_stopping);
            else if (running) status.setText(R.string.rd_status_running);
            else if (installed) status.setText(R.string.rd_status_ready);
            else status.setText(R.string.rd_status_not_installed);
        }
        play.setEnabled(!installing && !(running && GameService.stopping));
        play.setText(running ? R.string.rd_return : (installed ? R.string.rd_play : R.string.rd_install_and_play));
        stop.setVisibility(running ? View.VISIBLE : View.GONE);
        tips.setVisibility(installed ? View.VISIBLE : View.GONE);

        String tail = tail(paths.sessionLog(), 6000);
        if (!tail.contentEquals(log.getText())) {
            log.setText(tail);
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    /** Shares one file: GPU check first, then the session log, so nothing important gets cut off. */
    private void shareLog() {
        String gpu = tail(new File(paths.tmp, "runedroid-gpu-check.txt"), 20_000);
        String log = tail(paths.sessionLog(), 2_000_000);
        String crash = tail(new File(paths.logs, "crash.txt"), 50_000);
        String logcat = appLogcat();
        String conn = tail(new File(paths.logs, "conn.log"), 60_000);
        if (log.isEmpty() && gpu.isEmpty()) {
            new AlertDialog.Builder(this).setMessage(R.string.rd_no_log).setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        File out = new File(paths.logs, "runedroid-log.txt");
        try {
            RootfsInstaller.writeText(out, hideName(hideName(redact("RuneDroid " + BuildConfig.VERSION_NAME + " — " + android.os.Build.MANUFACTURER
                    + " " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE
                    + " (" + GameService.deviceSummary(this) + "), environment " + paths.envBuilt() + "\n\n"
                    + "===== settings =====\n" + settingsSummary() + "\n"
                    + (crash.isEmpty() ? "" : "===== last app crash (" + new java.util.Date(new File(paths.logs, "crash.txt").lastModified())
                            + ") =====\n" + crash + "\n\n")
                    + (gpu.isEmpty() ? "(no GPU check yet)\n" : gpu) + "\n\n===== session log =====\n" + log
                    + "\n\n===== game window connection log =====\n" + (conn.isEmpty() ? "(empty)\n" : conn)
                    + "\n\n===== Android log (this app only) =====\n" + (logcat.isEmpty() ? "(empty)\n" : logcat)), savedDisplayName()), secondName()));
        } catch (java.io.IOException e) {
            new AlertDialog.Builder(this).setMessage(e.toString()).setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(this, "dev.runedroid.files", out);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "RuneDroid log")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.rd_share_log)));
    }

    /**
     * Safety net for shared logs: blanks anything that looks like a login secret (Jagex session,
     * tokens, login codes), in case some program ever prints one. Nothing is known to.
     */
    static String redact(String text) {
        return text
                .replaceAll("(JX_[A-Z_]+\\s*[=:]\\s*)\\S+", "$1[hidden]")
                .replaceAll("(?i)(\"?session_?id\"?\\s*[=:]\\s*\"?)[^\"\\s,&]+", "$1[hidden]")
                .replaceAll("(?i)\\b((?:code|id_token|access_token|refresh_token|code_verifier|id_token_hint|nonce|state)=)[^&\\s,#]+", "$1[hidden]")
                .replaceAll("(?i)(Bearer\\s+)\\S+", "$1[hidden]");
    }

    /** The second client's character name, or "" (two clients mode). */
    private String secondName() {
        String n = displayName(paths.credentials2());
        return n == null || "?".equals(n) ? "" : n;
    }

    /** Your character's name from the saved login, or "" if none. */
    private String savedDisplayName() {
        File f = paths.credentials();
        if (!f.isFile()) return "";
        java.util.Properties p = new java.util.Properties();
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            p.load(in);
        } catch (java.io.IOException e) {
            return "";
        }
        String n = p.getProperty("JX_DISPLAY_NAME", "").trim();
        return "null".equals(n) ? "" : n;
    }

    /**
     * Replaces your character name with [you]. OSRS treats spaces, _ and - in names the same
     * (and shows spaces as non-breaking ones), so all those spellings are caught, any case.
     */
    static String hideName(String text, String name) {
        if (name == null || name.trim().length() < 1) return text;
        StringBuilder re = new StringBuilder("(?iu)(?<![\\p{L}\\p{N}])");
        boolean first = true;
        for (String part : name.trim().split("[\\s_\\-\\u00A0]+")) {
            if (!first) re.append("[\\s_\\-\\u00A0]");
            first = false;
            re.append(java.util.regex.Pattern.quote(part));
        }
        re.append("(?![\\p{L}\\p{N}])");
        return text.replaceAll(re.toString(), "[you]");
    }

    /** The settings that matter when reading a log (nothing personal). */
    private String settingsSummary() {
        Settings s = new Settings(this);
        android.content.SharedPreferences p = s.raw();
        return "controls=" + (Settings.MODE_CURSOR.equals(s.touchMode()) ? "cursor" : "tap")
                + " faststart=" + s.fastStart() + " glthread=" + s.glThread() + " steady=" + s.sustained()
                + " twoclients=" + s.dualActive()
                + " instantTap=" + s.instantTap() + " tapWiggle=" + s.tapWiggleMm() + "mm menuSlide=" + s.menuSlide()
                + " longPressRight=" + p.getString(Settings.LONGPRESS_RIGHT, "tap")
                + " twoFingerCamera=" + (s.twoFingerRotate() ? (s.twoFingerKeys() ? "keys" : "mouse") : "off")
                + " worldDragCamera=" + s.worldDragCamera() + " pinchZoom=" + s.pinchZoom() + "\n"
                + "keyboard=" + p.getString(Settings.KEYBOARD_MODE, "system") + " keepOpen=" + s.keyboardLocked()
                + " shrinkForAndroidKeyboard=" + s.shrinkForKeyboard() + "\n"
                + "orientation=" + p.getString("forceOrientation", "landscape")
                + " render landscape=" + p.getString(Settings.RENDER_SCALE, "200")
                + " portrait=" + p.getString(Settings.RENDER_SCALE_PORTRAIT, "auto")
                + " now=" + p.getString("displayResolutionMode", "?") + "/" + p.getInt("displayScale", -1)
                + " uiScale=" + s.uiScale() + " (running " + Settings.formatScale(s.runningUiScale()) + ")\n"
                + "renderer=" + s.renderer() + " present=" + s.present() + " heap=" + s.heap()
                + " sound=" + s.sound() + " pip=" + p.getBoolean("PIP", false)
                + " keepRunning=" + s.keepRunning() + " legacyDrawing=" + s.legacyDrawing() + "\n";
    }

    /** This app's own lines from Android's system log (apps may read their own without permission). */
    private static String appLogcat() {
        try {
            Process p = new ProcessBuilder("logcat", "-d", "-v", "time", "-t", "1500")
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null)
                    sb.append(line).append('\n');
            }
            p.waitFor();
            String out = sb.toString();
            return out.length() > 300_000 ? out.substring(out.length() - 300_000) : out;
        } catch (Exception e) {
            return "(couldn't read logcat: " + e + ")";
        }
    }

    private static String tail(File f, int max) {
        if (!f.exists()) return "";
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length();
            long start = Math.max(0, len - max);
            byte[] b = new byte[(int) (len - start)];
            r.seek(start);
            r.readFully(b);
            return new String(b, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** Opens a link in the browser (or the Discord app for invites). */
    private void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, url, android.widget.Toast.LENGTH_LONG).show();
        }
    }
}
