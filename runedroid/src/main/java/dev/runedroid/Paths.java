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
        download = new File(files, "rootfs-download.tar.xz");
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
    public File sessionLog() { return new File(logs, "session.log"); }

    public boolean rootfsInstalled() {
        return installedMarker().exists() && startScript().exists();
    }
}
