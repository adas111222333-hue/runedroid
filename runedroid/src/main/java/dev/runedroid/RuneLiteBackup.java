package dev.runedroid;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Backs up RuneLite's settings (~/.runelite: profiles, plugin settings, plugin data) to a zip and
 * restores them. Leaves out what's big or comes back by itself (caches, logs, screenshots,
 * downloaded client and plugin jars) and the saved Jagex login.
 *
 * Restore also takes a zip of a PC's .runelite folder (or just its profiles2 folder), so a
 * desktop setup can be brought over.
 */
final class RuneLiteBackup {
    /** Folders of ~/.runelite that are never backed up or restored. */
    private static final Set<String> SKIP_DIRS = new HashSet<>(Arrays.asList(
            "cache", "logs", "repository2", "repository", "screenshots", "plugin-hub", "jagexcache"));
    /** The login: not put into backups (import it again from Settings → Account). */
    static final String LOGIN = "credentials.properties";

    static final class Result {
        int files;
        long bytes;
    }

    private RuneLiteBackup() {}

    /** Writes the backup zip. */
    static Result write(File home, OutputStream out) throws IOException {
        Result r = new Result();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.setComment("RuneDroid RuneLite settings backup");
            add(zip, home, "", r);
        }
        if (r.files == 0) throw new IOException("There are no RuneLite settings yet. Start the game once first.");
        return r;
    }

    private static void add(ZipOutputStream zip, File dir, String prefix, Result r) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        byte[] buf = new byte[65536];
        for (File f : files) {
            String name = prefix + f.getName();
            if (f.isDirectory()) {
                if (prefix.isEmpty() && SKIP_DIRS.contains(f.getName())) continue;
                add(zip, f, name + "/", r);
            } else if (f.isFile() && keepFile(name)) {
                ZipEntry e = new ZipEntry(name);
                e.setTime(f.lastModified());
                zip.putNextEntry(e);
                try (InputStream in = new FileInputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
                }
                zip.closeEntry();
                r.files++;
                r.bytes += f.length();
            }
        }
    }

    private static boolean keepFile(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return !name.equals(LOGIN) && !lower.endsWith(".log") && !lower.startsWith("jvm_crash")
                && !lower.endsWith(".tmp") && !lower.endsWith(".lock");
    }

    /**
     * Unpacks a backup into ~/.runelite, replacing the files it contains and leaving the others.
     * Paths may sit inside a ".runelite/" folder (a zip of a PC's folder); that part is dropped.
     */
    static Result restore(File home, InputStream in) throws IOException {
        Result r = new Result();
        String homePath = home.getCanonicalPath() + File.separator;
        byte[] buf = new byte[65536];
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                int dot = name.lastIndexOf(".runelite/");
                if (dot >= 0) name = name.substring(dot + ".runelite/".length());
                while (name.startsWith("./")) name = name.substring(2);
                while (name.startsWith("/")) name = name.substring(1);
                if (name.isEmpty() || name.startsWith("__MACOSX/")) continue;
                int slash = name.indexOf('/');
                if (slash > 0 && SKIP_DIRS.contains(name.substring(0, slash))) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".log") || lower.startsWith("jvm_crash")) continue;

                File out = new File(home, name);
                // Never write outside ~/.runelite, whatever the zip says.
                if (!out.getCanonicalPath().startsWith(homePath))
                    throw new IOException("Bad path in the zip: " + e.getName());
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                    throw new IOException("Could not create " + parent);
                File tmp = new File(out.getPath() + ".rdtmp");
                try (OutputStream o = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) {
                        o.write(buf, 0, n);
                        r.bytes += n;
                    }
                }
                if (!tmp.renameTo(out)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    throw new IOException("Could not write " + name);
                }
                if (e.getTime() > 0) //noinspection ResultOfMethodCallIgnored
                    out.setLastModified(e.getTime());
                r.files++;
            }
        }
        if (r.files == 0) throw new IOException("That zip has no RuneLite settings in it.");
        return r;
    }
}
