package dev.runedroid;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;

import com.github.luben.zstd.ZstdInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Downloads the Linux environment (Debian arm64 + Java + Mesa Turnip/Zink + RuneLite launcher)
 * and unpacks it into app storage. Keeps ~/.runelite (settings, plugins, login) across updates.
 */
public final class RootfsInstaller {
    public interface Listener {
        void onProgress(String stage, long done, long total);
    }

    public static volatile boolean running;

    private RootfsInstaller() {}

    /** Blocking; call from a background thread. */
    public static void install(android.content.Context ctx, Paths p, String url, Listener l) throws IOException {
        if (url == null || url.isEmpty())
            throw new IOException("No environment download URL set. Put one in Settings → Environment URL.");
        running = true;
        File sig = new File(p.download.getPath() + ".sig");
        try {
            //noinspection ResultOfMethodCallIgnored
            new File(p.download.getParentFile(), "rootfs-download.tar.xz").delete(); // older versions' name
            String got = url;
            try {
                download(url, p.download, l);
            } catch (NotFound e) {
                // A .tar.zst link before that environment release has one: the .tar.xz is there.
                if (!url.endsWith(".tar.zst")) throw e;
                got = url.substring(0, url.length() - 4) + ".xz";
                download(got, p.download, l);
            }
            // Nothing from the download is unpacked or run before its signature checks out.
            if (EnvSignature.required(ctx, url)) {
                l.onProgress("Checking the download…", 0, 1);
                try {
                    download(got + ".sig", sig, (stage, done, total) -> {});
                } catch (NotFound e) {
                    throw new IOException("This environment release isn't signed yet. Try again in a few minutes.");
                }
                EnvSignature.verify(ctx, p.download, sig,
                        (done, total) -> l.onProgress("Checking the download…", done, total));
            }
            l.onProgress("Unpacking…", 0, 1);
            deleteRecursive(p.rootfsStaging);
            extract(p.download, p.rootfsStaging, l);

            l.onProgress("Finishing…", 0, 1);
            File oldHome = p.runeliteHome();
            File newHome = new File(p.rootfsStaging, "root/.runelite");
            if (oldHome.isDirectory()) {
                deleteRecursive(newHome);
                //noinspection ResultOfMethodCallIgnored
                newHome.getParentFile().mkdirs();
                if (!oldHome.renameTo(newHome))
                    throw new IOException("Could not keep your RuneLite settings folder");
            }
            deleteRecursive(p.rootfs);
            if (!p.rootfsStaging.renameTo(p.rootfs))
                throw new IOException("Could not move the new environment into place");

            prepareRuntimeDirs(p);
            writeText(p.installedMarker(), url + "\n" + System.currentTimeMillis() + "\n");
            //noinspection ResultOfMethodCallIgnored
            p.download.delete();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            p.download.delete(); // a bad or partial download isn't kept around
            throw e;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            sig.delete();
            running = false;
        }
    }

    /** Directories proot and the X server expect; also called before every launch. */
    public static void prepareRuntimeDirs(Paths p) throws IOException {
        mkdirs(p.tmp);
        mkdirs(p.prootTmp);
        mkdirs(p.logs);
        mkdirs(p.runeliteHome());
        chmod(p.tmp, 01777);
        File resolv = new File(p.rootfs, "etc/resolv.conf");
        if (!resolv.exists() || resolv.length() == 0) {
            //noinspection ResultOfMethodCallIgnored
            resolv.delete(); // could be a dangling symlink
            writeText(resolv, "nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
        }
    }

    private static void download(String url, File out, Listener l) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        int code = c.getResponseCode();
        if (code == 404) {
            c.disconnect();
            throw new NotFound("Download failed: HTTP 404 for " + url);
        }
        if (code != 200)
            throw new IOException("Download failed: HTTP " + code + " for " + url);
        long total = c.getContentLengthLong();
        long done = 0, lastReport = 0;
        byte[] buf = new byte[1 << 16];
        try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(out)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                o.write(buf, 0, n);
                done += n;
                if (done - lastReport > (1 << 20)) {
                    l.onProgress("Downloading…", done, total);
                    lastReport = done;
                }
            }
        } finally {
            c.disconnect();
        }
        if (total > 0 && done != total)
            throw new IOException("Download was cut off (" + done + " of " + total + " bytes)");
    }

    private static final class NotFound extends IOException {
        NotFound(String message) { super(message); }
    }

    /** zstd (current environment releases) or xz (older ones), told apart by the first bytes. */
    private static InputStream decompress(File archive, InputStream in) throws IOException {
        byte[] magic = new byte[4];
        int n;
        try (InputStream peek = new FileInputStream(archive)) {
            n = peek.read(magic);
        }
        if (n == 4 && (magic[0] & 0xFF) == 0x28 && (magic[1] & 0xFF) == 0xB5
                && (magic[2] & 0xFF) == 0x2F && (magic[3] & 0xFF) == 0xFD)
            return new ZstdInputStream(in);
        if (n == 4 && (magic[0] & 0xFF) == 0xFD && magic[1] == '7' && magic[2] == 'z' && magic[3] == 'X')
            return new XZCompressorInputStream(in);
        throw new IOException("The environment download isn't a .tar.zst or .tar.xz file");
    }

    private static void extract(File archive, File dest, Listener l) throws IOException {
        mkdirs(dest);
        long total = archive.length();
        CountingInputStream counted = new CountingInputStream(new FileInputStream(archive));
        long lastReport = 0;
        byte[] buf = new byte[1 << 16];

        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new BufferedInputStream(decompress(archive, new BufferedInputStream(counted, 1 << 20)), 1 << 16))) {
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                String name = e.getName();
                while (name.startsWith("./")) name = name.substring(2);
                while (name.startsWith("/")) name = name.substring(1);
                if (name.isEmpty() || name.equals("."))
                    continue;
                if (("/" + name + "/").contains("/../"))
                    throw new IOException("Bad path in archive: " + name);
                File f = new File(dest, name);
                mkdirs(f.getParentFile());

                int mode = e.getMode() & 07777;
                if (e.isDirectory()) {
                    mkdirs(f);
                    chmod(f, mode | 0700);
                } else if (e.isSymbolicLink()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    try {
                        Os.symlink(e.getLinkName(), f.getAbsolutePath());
                    } catch (ErrnoException ex) {
                        throw new IOException("symlink " + name + ": " + ex.getMessage());
                    }
                } else if (e.isLink()) {
                    // Hard link: Android app storage handles these poorly through proot, so copy.
                    String target = e.getLinkName();
                    while (target.startsWith("./")) target = target.substring(2);
                    File src = new File(dest, target);
                    if (src.isFile()) {
                        try (InputStream in = new FileInputStream(src); OutputStream o = new FileOutputStream(f)) {
                            copy(in, o, buf);
                        }
                        chmod(f, mode | 0600);
                    }
                } else if (e.isFile()) {
                    try (OutputStream o = new FileOutputStream(f)) {
                        copy(tar, o, buf);
                    }
                    chmod(f, mode | 0600);
                }
                // Device nodes / fifos are skipped: proot binds the real /dev.

                if (counted.count - lastReport > (1 << 20)) {
                    l.onProgress("Unpacking…", counted.count, total);
                    lastReport = counted.count;
                }
            }
        }
    }

    private static void copy(InputStream in, OutputStream o, byte[] buf) throws IOException {
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
    }

    /** Deletes a tree without following symlinks out of it. */
    public static void deleteRecursive(File f) {
        StructStat st;
        try {
            st = Os.lstat(f.getAbsolutePath());
        } catch (ErrnoException e) {
            return; // doesn't exist
        }
        if (OsConstants.S_ISDIR(st.st_mode)) {
            // Make sure we can list/delete it even if the archive made it read-only.
            try { Os.chmod(f.getAbsolutePath(), 0700); } catch (ErrnoException ignored) {}
            String[] children = f.list();
            if (children != null)
                for (String c : children)
                    deleteRecursive(new File(f, c));
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static void mkdirs(File f) throws IOException {
        if (!f.isDirectory() && !f.mkdirs() && !f.isDirectory())
            throw new IOException("Could not create " + f);
    }

    private static void chmod(File f, int mode) {
        try { Os.chmod(f.getAbsolutePath(), mode); } catch (ErrnoException ignored) {}
    }

    static void writeText(File f, String s) throws IOException {
        mkdirs(f.getParentFile());
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class CountingInputStream extends FilterInputStream {
        long count;
        CountingInputStream(InputStream in) { super(in); }
        @Override public int read() throws IOException {
            int r = super.read();
            if (r >= 0) count++;
            return r;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            int r = super.read(b, off, len);
            if (r > 0) count += r;
            return r;
        }
        @Override public long skip(long n) throws IOException {
            long r = super.skip(n);
            count += r;
            return r;
        }
    }
}
