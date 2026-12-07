package dev.runedroid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import com.termux.x11.MainActivity;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the whole stack while you play:
 *   app_process → Termux:X11 X server (CmdEntryPoint) → proot → Debian → start-runelite.sh → RuneLite
 * The X server starts proot itself (its "--" xstartup argument), so when RuneLite exits the
 * server exits too and we tear everything down.
 */
public class GameService extends Service {
    public static final String ACTION_START = "dev.runedroid.START";
    public static final String ACTION_STOP = "dev.runedroid.STOP";
    private static final String TAG = "RuneDroid";
    private static final String NICE_NAME = "runedroid-x11";
    private static final String CHANNEL = "runedroid_game";
    private static final int NOTIFICATION_ID = 4711;

    public static volatile boolean running;
    /** When the last game ended by itself (not with Stop), for "Reopen" on the main screen. */
    static final String CLOSED_BY_ITSELF = "rd_closed_by_itself";
    /** Stop was pressed and the game is shutting down (running is still true until it's done). */
    public static volatile boolean stopping;
    private static volatile Process server;

    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            if (running) stopping = true;
            new Thread(GameService::killEverything, "runedroid-stop").start();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            startForeground(NOTIFICATION_ID, buildNotification());
            acquireWifiLock();
            new Thread(this::runSession, "runedroid-session").start();
        }
        return START_NOT_STICKY;
    }

    private void runSession() {
        Paths p = new Paths(this);
        Settings s = new Settings(this);
        OutputStream log = null;
        AudioBridge audio = null, audio2 = null;
        NotificationBridge notify = null;
        LinkBridge links = null;
        ScreenshotSync shots = null;
        try {
            XFocus.reset();
            XTiler.swapped = false;
            XTiler.solo = false;
            XTiler.autoSolo = false;
            ControlOverlay.toldTooSmall = false;
            RootfsInstaller.prepareRuntimeDirs(p);
            installStartScript(p);
            log = new FileOutputStream(p.sessionLog(), false);
            final OutputStream sessionLog = log;
            String tilerTag = s.dualActive() ? "== Two clients: " : "== Game window: ";
            XTiler.log = line -> write(sessionLog, tilerTag + line + "\n");
            //noinspection ResultOfMethodCallIgnored
            new File(p.logs, "conn.log").delete(); // connection log starts fresh with each game session
            cleanStaleXLocks(p);
            AudioBridge.from = s.soundFrom();
            AudioBridge.setVolume(1, s.gameVolume(1) / 100f);
            AudioBridge.setVolume(2, s.gameVolume(2) / 100f);
            //noinspection ResultOfMethodCallIgnored
            new File(p.tmp, "runedroid-audio-2.fifo").delete(); // never a stale pipe nobody reads
            for (String f : new String[]{"rd-clients-want", "rd-clients-running", "rd-uiscale-1", "rd-uiscale-2", "rd-uiscale-solo", "rd-uiscale-dual"}) // the last session's
                //noinspection ResultOfMethodCallIgnored
                new File(p.tmp, f).delete();
            if (s.sound()) {
                audio = new AudioBridge(new File(p.tmp, "runedroid-audio.fifo"), 1);
                audio.start();
                if (s.dualActive()) { // the second client gets its own pipe (see start-runelite.sh)
                    audio2 = new AudioBridge(new File(p.tmp, "runedroid-audio-2.fifo"), 2);
                    audio2.start();
                }
            }
            notify = new NotificationBridge(this, new File(p.tmp, "rd-notify"));
            notify.start();
            links = new LinkBridge(this, new File(p.tmp, "rd-open"));
            links.start();
            if (s.screenshotsToGallery()) {
                shots = new ScreenshotSync(this, new File(p.runeliteHome(), "screenshots"),
                        new File(p.rootfs, "root/.rd-client2/.runelite/screenshots")); // see start-runelite.sh
                shots.start();
            }
            // Two clients: RuneDroid places them. One: it only reads where the game area is (zones).
            XTiler.start(new File(p.tmp, ".X11-unix/X0"), s.dualActive());
            if (s.keepRunning()) acquireWakeLock();

            if (s.raw().getBoolean(RuneLiteSetup.PENDING, false)) {
                try {
                    String done = RuneLiteSetup.apply(p.runeliteHome());
                    if (done != null) {
                        s.raw().edit().remove(RuneLiteSetup.PENDING).apply();
                        write(log, "== Set up RuneLite for smooth play: " + done + "\n");
                    } else {
                        write(log, "== RuneLite gets set up for smooth play at the next start (its first start sets up its settings)\n");
                    }
                } catch (IOException e) {
                    write(log, "== Couldn't set up RuneLite for smooth play: " + e.getMessage() + "\n");
                }
            }
            venusOn = wantsPhoneDriver(s) && startGpuServer(p, log);
            float ui = s.startUiScale(this);
            List<String> cmd = serverCommand(p, s, ui);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.directory(p.files);
            Map<String, String> env = pb.environment();
            env.remove("LD_LIBRARY_PATH");
            env.remove("LD_PRELOAD");
            env.put("CLASSPATH", p.apk);
            env.put("TMPDIR", p.tmp.getAbsolutePath());
            env.put("XKB_CONFIG_ROOT", new File(p.rootfs, "usr/share/X11/xkb").getAbsolutePath());
            env.put("TERMUX_X11_LIBXLORIE", p.xlorie().getAbsolutePath());
            // Only the proot child gets these (the X server re-exports XSTARTUP_* for it).
            env.put("XSTARTUP_LD_LIBRARY_PATH", p.nativeLib.getAbsolutePath());
            env.put("PROOT_LOADER", p.prootLoader().getAbsolutePath());
            env.put("PROOT_TMP_DIR", p.prootTmp.getAbsolutePath());
            if (s.debugLog()) {
                env.put("TERMUX_X11_DEBUG", "1");
                env.put("PROOT_VERBOSE", "1");
            }

            write(log, "== RuneDroid " + BuildConfig.VERSION_NAME + " on " + Build.MANUFACTURER + " " + Build.MODEL
                    + " (Android " + Build.VERSION.RELEASE + ", " + deviceSummary(this) + ")\n");
            write(log, "== renderer=" + s.renderer() + " present=" + s.present() + " heap=" + s.heap()
                    + " uiScale=" + s.uiScale() + (ui < s.uiScaleValue() - 0.01f
                        ? " (Java at " + Settings.formatScale(ui) + " so RuneLite fits every orientation; render resolution makes up the rest)" : "")
                    + " controls=" + (Settings.MODE_CURSOR.equals(s.touchMode()) ? "cursor" : "tap")
                    + " faststart=" + s.fastStart() + " glthread=" + s.glThread() + " steady=" + s.sustained()
                    + " twoclients=" + (s.dualActive() ? "start " + s.startClients() : "off") + "\n");

            Process proc = pb.start();
            server = proc;
            pump(proc.getInputStream(), log);
            int code = proc.waitFor();
            write(log, "\n== Session ended (exit code " + code + ")\n");
        } catch (Exception e) {
            Log.e(TAG, "session failed", e);
            if (log != null) write(log, "\n== Failed to start: " + e + "\n");
        } finally {
            server = null;
            XTiler.stop();
            XTiler.log = null;
            killEverything();
            if (audio != null) audio.stop();
            if (audio2 != null) audio2.stop();
            if (notify != null) notify.stop();
            if (links != null) links.stop();
            if (shots != null) shots.stop();
            releaseWakeLock();
            if (log != null) try { log.close(); } catch (IOException ignored) {}
            // Ended without anyone pressing Stop: RuneLite closed by itself (crash, out of memory…).
            // The main screen offers to open it again.
            if (!stopping) {
                new Settings(this).raw().edit().putLong(CLOSED_BY_ITSELF, System.currentTimeMillis()).apply();
                notifyClosed();
            }
            running = false;
            stopping = false;
            // Close the game window if it's still open.
            sendBroadcast(new Intent(MainActivity.ACTION_STOP).setPackage(getPackageName()));
            releaseWifiLock();
            stopForeground(true);
            stopSelf();
        }
    }

    private List<String> serverCommand(Paths p, Settings s, float uiScale) {
        List<String> c = new ArrayList<>();
        c.add("/system/bin/app_process");
        c.add("-Xnoimage-dex2oat");
        c.add("/");
        c.add("--nice-name=" + NICE_NAME);
        c.add("com.termux.x11.CmdEntryPoint");
        c.add(":0");
        if (s.legacyDrawing())
            c.add("-legacy-drawing");
        c.add("--");
        c.addAll(prootCommand(p, s, uiScale));
        return c;
    }

    private List<String> prootCommand(Paths p, Settings s, float uiScale) {
        String root = p.rootfs.getAbsolutePath();
        List<String> c = new ArrayList<>();
        c.add(p.proot().getAbsolutePath());
        c.add("--kill-on-exit");
        c.add("--link2symlink");
        c.add("--sysvipc");          // Java/X11 use SysV shared memory, Android has none
        c.add("-L");
        c.add("-0");
        c.add("-r"); c.add(root);
        c.add("-w"); c.add("/root");
        bind(c, "/dev");
        bind(c, "/proc");
        bind(c, "/sys");
        bind(c, "/dev/urandom:/dev/random");
        bind(c, "/proc/self/fd:/dev/fd");
        bind(c, root + "/tmp:/dev/shm");
        // Android hides some /proc files from apps; Java and friends want them, so fake them.
        for (String f : new String[]{"stat", "loadavg", "uptime", "version", "vmstat"}) {
            File fake = new File(p.rootfs, "opt/runedroid/proc/" + f);
            if (!new File("/proc/" + f).canRead() && fake.exists())
                bind(c, fake.getAbsolutePath() + ":/proc/" + f);
        }

        c.add("/usr/bin/env");
        c.add("-i");
        c.add("HOME=/root");
        c.add("USER=root");
        c.add("LANG=C.UTF-8");
        c.add("TERM=xterm-256color");
        c.add("TMPDIR=/tmp");
        c.add("DISPLAY=:0");
        c.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        c.add("RD_RENDERER=" + s.renderer());
        c.add("RD_VENUS=" + (venusOn ? "1" : "0")); // the phone's own GPU driver, via the GPU server
        c.add("RD_PRESENT=" + s.present());
        c.add("RD_UI_SCALE=" + Settings.formatScale(uiScale));
        c.add("RD_UI_SCALE_SOLO=" + Settings.formatScale(s.soloUiScale())); // alone on the screen
        c.add("RD_HEAP=" + s.heap());
        c.add("RD_DUAL=" + (s.dualActive() ? "1" : "0"));
        c.add("RD_START=" + s.startClients());
        c.add("RD_FAST_START=" + (s.fastStart() ? "1" : "0"));
        c.add("RD_GLTHREAD=" + (s.glThread() ? "1" : "0"));
        c.add("RD_EXTRA_JVM=" + s.extraJvm());
        c.add("RD_DEBUG=" + (s.debugLog() ? "1" : "0"));
        c.add("RD_SOUND=" + (s.sound() ? "1" : "0"));
        for (String line : s.extraEnv().split("\n")) {
            line = line.trim();
            if (!line.isEmpty() && !line.startsWith("#") && line.indexOf('=') > 0)
                c.add(line);
        }
        c.add("/bin/bash");
        c.add("/opt/runedroid/start-runelite.sh");
        return c;
    }

    /** "2400x1504 px, 16 GB RAM, 8 cores" for the logs. */
    static String deviceSummary(Context ctx) {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        ((android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        ((android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
        return Math.max(dm.widthPixels, dm.heightPixels) + "x" + Math.min(dm.widthPixels, dm.heightPixels) + " px, "
                + Math.round(mi.totalMem / 1073741824.0) + " GB RAM, " + Runtime.getRuntime().availableProcessors() + " cores";
    }

    private static void bind(List<String> c, String spec) {
        c.add("-b");
        c.add(spec);
    }

    /** Refreshes the environment's start script from the copy bundled in the APK. */
    private void installStartScript(Paths p) throws IOException {
        File out = p.startScript();
        //noinspection ResultOfMethodCallIgnored
        out.getParentFile().mkdirs();
        try (InputStream in = getAssets().open("start-runelite.sh");
             OutputStream o = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
        try { Os.chmod(out.getAbsolutePath(), 0755); } catch (Exception ignored) {}
    }

    private static void cleanStaleXLocks(Paths p) {
        //noinspection ResultOfMethodCallIgnored
        new File(p.tmp, ".X0-lock").delete();
        //noinspection ResultOfMethodCallIgnored
        new File(p.tmp, ".X11-unix/X0").delete();
    }

    // ---- GPU server: the phone's own Vulkan driver for phones without an Adreno GPU ----

    /** The GPU server is up for this session (start-runelite.sh then uses Venus + Zink). */
    private static volatile boolean venusOn;
    private static volatile Process gpuServer;

    /**
     * Turnip only drives Adreno GPUs (/dev/kgsl-3d0). Everything else (Mali, Xclipse, PowerVR)
     * gets the phone's own driver through the GPU server; Settings can pick it on Adreno too.
     */
    static boolean wantsPhoneDriver(Settings s) {
        return Settings.RENDERER_PHONE.equals(s.renderer())
                || ("gpu".equals(s.renderer()) && !new File("/dev/kgsl-3d0").exists());
    }

    /**
     * Starts virglrenderer's vtest server (Venus) on the Android side, where Android's GPU driver
     * can be loaded. Inside the environment, Mesa's Venus driver reaches it at /tmp/.virgl_test.
     */
    private boolean startGpuServer(Paths p, OutputStream log) {
        File exe = new File(p.nativeLib, "libvirgl_test_server.so");
        if (!exe.exists()) {
            write(log, "== No GPU server in this build: CPU rendering\n");
            return false;
        }
        File sock = new File(p.tmp, ".virgl_test");
        //noinspection ResultOfMethodCallIgnored
        sock.delete();
        try {
            ProcessBuilder pb = new ProcessBuilder(exe.getAbsolutePath(), "--venus", "--no-virgl",
                    "--socket-path=" + sock.getAbsolutePath());
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("LD_LIBRARY_PATH", p.nativeLib.getAbsolutePath());
            // Venus contexts live in a separate render server process; virglrenderer finds it
            // here (its built-in path points into Termux, which isn't there).
            env.put("RENDER_SERVER_EXEC_PATH", renderServerLink(p, log).getAbsolutePath());
            env.put("TMPDIR", p.tmp.getAbsolutePath());
            Process proc = pb.start();
            gpuServer = proc;
            Thread t = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) write(log, "[gpu server] " + line + "\n");
                } catch (IOException ignored) {
                    // closed with the session
                }
            }, "runedroid-gpu-server-log");
            t.setDaemon(true);
            t.start();
            for (int i = 0; i < 50 && !sock.exists() && proc.isAlive(); i++) Thread.sleep(100);
            if (!sock.exists()) {
                write(log, "!! GPU server didn't start" + (proc.isAlive() ? "" : " (exit code " + proc.exitValue() + ")") + ": CPU rendering\n");
                proc.destroy();
                gpuServer = null;
                return false;
            }
            write(log, "== GPU server running: the phone's own Vulkan driver, through Venus\n");
            return true;
        } catch (IOException | InterruptedException e) {
            write(log, "!! GPU server failed to start: " + e + "\n");
            return false;
        }
    }

    /** Name the render server must run under: Termux's build only uses Android's Vulkan loader
     *  (libvulkan.so) and Android hardware buffers for GPU memory when it's called this. */
    static final String RENDER_SERVER_NAME = "virgl_test_server_android";

    /**
     * The render server, reached through a link with {@link #RENDER_SERVER_NAME}: virglrenderer
     * starts it with the path as its program name, and the program name picks the mode. Without
     * it the server looks for Termux's Vulkan loader, which isn't there. The real file stays in
     * nativeLibraryDir (Android only runs app code from there); the link is remade each start
     * because that directory moves when the app updates.
     */
    private static File renderServerLink(Paths p, OutputStream log) {
        File real = new File(p.nativeLib, "libvirgl_render_server.so");
        File dir = new File(p.files, "gpu-server");
        File link = new File(dir, RENDER_SERVER_NAME);
        try {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            //noinspection ResultOfMethodCallIgnored
            link.delete();
            Os.symlink(real.getAbsolutePath(), link.getAbsolutePath());
            return link;
        } catch (android.system.ErrnoException e) {
            write(log, "!! Couldn't link the GPU render server (" + e.getMessage() + "): it may not find the phone's driver\n");
            return real;
        }
    }

    private static void pump(InputStream in, OutputStream log) throws IOException {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            synchronized (log) {
                log.write(buf, 0, n);
                log.flush();
            }
        }
    }

    private static void write(OutputStream log, String s) {
        try {
            synchronized (log) {
                log.write(s.getBytes(StandardCharsets.UTF_8));
                log.flush();
            }
        } catch (IOException ignored) {}
    }

    /** Kills the X server and everything it started (proot, java, …). */
    static void killEverything() {
        List<Integer> roots = new ArrayList<>();
        Map<Integer, List<Integer>> children = new HashMap<>();
        File[] procs = new File("/proc").listFiles();
        if (procs == null) return;
        int self = Os.getpid();
        for (File f : procs) {
            int pid;
            try { pid = Integer.parseInt(f.getName()); } catch (NumberFormatException e) { continue; }
            if (pid == self) continue;
            int ppid = readPpid(pid);
            if (ppid > 0) children.computeIfAbsent(ppid, k -> new ArrayList<>()).add(pid);
            String cmd = readCmdline(pid);
            if (NICE_NAME.equals(cmd) || cmd.endsWith("/libvirgl_test_server.so") || cmd.endsWith("/libvirgl_render_server.so") || cmd.endsWith("/" + RENDER_SERVER_NAME))
                roots.add(pid);
        }

        List<Integer> all = new ArrayList<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>(roots);
        while (!queue.isEmpty()) {
            int pid = queue.poll();
            all.add(pid);
            List<Integer> kids = children.get(pid);
            if (kids != null) queue.addAll(kids);
        }
        signal(all, OsConstants.SIGTERM);
        try { Thread.sleep(800); } catch (InterruptedException ignored) {}
        signal(all, OsConstants.SIGKILL);

        Process proc = server;
        if (proc != null) proc.destroy();
        Process gpu = gpuServer;
        if (gpu != null) gpu.destroy();
        gpuServer = null;
        venusOn = false;
    }

    private static void signal(List<Integer> pids, int sig) {
        for (int pid : pids) {
            try { Os.kill(pid, sig); } catch (Exception ignored) {}
        }
    }

    private static int readPpid(int pid) {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/" + pid + "/stat"))) {
            String line = r.readLine();
            if (line == null) return -1;
            // Format: pid (comm) state ppid ... ; comm may contain spaces/parens.
            String rest = line.substring(line.lastIndexOf(')') + 2);
            return Integer.parseInt(rest.split(" ")[1]);
        } catch (Exception e) {
            return -1;
        }
    }

    private static String readCmdline(int pid) {
        try (FileReader r = new FileReader("/proc/" + pid + "/cmdline")) {
            char[] buf = new char[512]; // long enough for a path in nativeLibraryDir
            int n = r.read(buf);
            if (n <= 0) return "";
            String s = new String(buf, 0, n);
            int nul = s.indexOf('\0');
            return nul >= 0 ? s.substring(0, nul) : s;
        } catch (IOException e) {
            return "";
        }
    }

    /** If you weren't looking (AFK screen, another app), a notification says the game closed. */
    private void notifyClosed() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            String ch = "runedroid_closed";
            nm.createNotificationChannel(new NotificationChannel(ch, getString(R.string.rd_closed_channel),
                    NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(this, 2,
                    new Intent(this, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nm.notify(3, new Notification.Builder(this, ch)
                    .setSmallIcon(R.drawable.rd_notification)
                    .setContentTitle(getString(R.string.rd_closed_title))
                    .setContentText(getString(R.string.rd_closed_notify))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build());
        } catch (RuntimeException e) {
            Log.w(TAG, "closed notification", e);
        }
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.rd_channel_name),
                NotificationManager.IMPORTANCE_LOW));

        int f = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), f);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, GameService.class).setAction(ACTION_STOP), f);

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.rd_notification)
                .setContentTitle(getString(R.string.rd_app_name))
                .setContentText(getString(R.string.rd_running))
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.rd_stop), stop).build())
                .build();
    }

    private void acquireWifiLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "runedroid");
            wifiLock.acquire();
        } catch (Exception e) {
            Log.w(TAG, "no wifi lock", e);
        }
    }

    /** Keeps the CPU awake with the screen off, so AFK skilling keeps going. */
    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "runedroid:game");
            wakeLock.acquire();
        } catch (Exception e) {
            Log.w(TAG, "no wake lock", e);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    private void releaseWifiLock() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        wifiLock = null;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
