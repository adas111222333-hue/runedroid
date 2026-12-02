package dev.runedroid;

import android.content.Context;

import java.io.File;

/** Every location the app uses, in one place. */
public final class Paths {
    public final File files;
    public final File rootfs;
    public final File rootfsStaging;
    public final File download;
    public final File tmp;
    public final File prootTmp;
    public final File logs;
    public final File nativeLib;
    public final String apk;

    public Paths(Context ctx) {
        files = ctx.getFilesDir();
        rootfs = new File(files, "rootfs");
        rootfsStaging = new File(files, "rootfs-new");
        download = new File(files, "rootfs-download"); // .tar.zst or .tar.xz
        tmp = new File(rootfs, "tmp");
        prootTmp = new File(files, "proot-tmp");
        logs = new File(files, "logs");
        nativeLib = new File(ctx.getApplicationInfo().nativeLibraryDir);
        apk = ctx.getApplicationInfo().sourceDir;
    }

    public File proot() { return new File(nativeLib, "libproot.so"); }
    public File prootLoader() { return new File(nativeLib, "libproot-loader.so"); }
    public File xlorie() { return new File(nativeLib, "libXlorie.so"); }
    public File installedMarker() { return new File(rootfs, ".runedroid-installed"); }
    public File startScript() { return new File(rootfs, "opt/runedroid/start-runelite.sh"); }
    public File runeliteHome() { return new File(rootfs, "root/.runelite"); }
    public File credentials() { return new File(runeliteHome(), "credentials.properties"); }
    /** Login for the second client (two clients mode); never in backups or shared logs. */
    public File credentials2() { return new File(runeliteHome(), "credentials-2.properties"); }
    public File sessionLog() { return new File(logs, "session.log"); }

    /** "built=" from the environment's /etc/runedroid-release, e.g. 2026-11-30T04:47Z ("" if unknown). */
    public String envBuilt() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(new File(rootfs, "etc/runedroid-release")))) {
            String line;
            while ((line = r.readLine()) != null)
                if (line.startsWith("built=")) return line.substring(6).trim();
        } catch (java.io.IOException ignored) {}
        return "";
    }

    /** True if the installed environment is older than this APK needs. */
    public boolean envTooOld() {
        return rootfsInstalled() && envBuilt().compareTo(BuildConfig.MIN_ENV_BUILT) < 0;
    }

    public boolean rootfsInstalled() {
        return installedMarker().exists() && startScript().exists();
    }
}
