package dev.runedroid;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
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
 *
 * RuneDroid's own settings (buttons, keyboard, zones, every option) go in too, as one JSON entry,
 * so the whole setup survives a reinstall.
 */
final class RuneLiteBackup {
    /** Folders of ~/.runelite that are never backed up or restored. */
    private static final Set<String> SKIP_DIRS = new HashSet<>(Arrays.asList(
            "cache", "logs", "repository2", "repository", "screenshots", "plugin-hub", "jagexcache"));
    /** The login: not put into backups (import it again from Settings → Account). */
    static final String LOGIN = "credentials.properties";
    /** The second client's login (two clients mode): not in backups either. */
    static final String LOGIN2 = "credentials-2.properties";
    /** RuneDroid's own settings inside the zip (next to RuneLite's files, never written to disk). */
    static final String APP_SETTINGS = "runedroid-settings.json";

    /** Settings that are not settings: the browser-login handshake and values worked out at runtime. */
    private static boolean skipPref(String key) {
        return key.startsWith("rd_jx_") || key.equals(Settings.RUNNING_UI_SCALE);
    }

    static final class Result {
        int files;
        long bytes;
        /** RuneDroid settings saved / restored (0 if none). */
        int appSettings;
    }

    private RuneLiteBackup() {}

    /** Writes the backup zip: RuneDroid's settings, then RuneLite's files (if the game has run). */
    static Result write(File home, SharedPreferences prefs, OutputStream out) throws IOException {
        Result r = new Result();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.setComment("RuneDroid settings backup");
            byte[] json = appSettingsJson(prefs, r).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            zip.putNextEntry(new ZipEntry(APP_SETTINGS));
            zip.write(json);
            zip.closeEntry();
            if (home.isDirectory()) add(zip, home, "", r);
        }
        return r;
    }

    /** {"version":1,"prefs":{"key":{"t":"b|i|l|f|s|ss","v":value}}} */
    private static String appSettingsJson(SharedPreferences prefs, Result r) throws IOException {
        try {
            JSONObject all = new JSONObject();
            for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
                Object v = e.getValue();
                if (v == null || skipPref(e.getKey())) continue;
                JSONObject item = new JSONObject();
                if (v instanceof Boolean) item.put("t", "b").put("v", v);
                else if (v instanceof Integer) item.put("t", "i").put("v", v);
                else if (v instanceof Long) item.put("t", "l").put("v", v);
                else if (v instanceof Float) item.put("t", "f").put("v", ((Float) v).doubleValue());
                else if (v instanceof String) item.put("t", "s").put("v", v);
                else if (v instanceof Set) item.put("t", "ss").put("v", new JSONArray((Set<?>) v));
                else continue;
                all.put(e.getKey(), item);
                r.appSettings++;
            }
            return new JSONObject().put("version", 1).put("prefs", all).toString(1);
        } catch (Exception e) {
            throw new IOException("Could not save RuneDroid's settings: " + e.getMessage());
        }
    }

    /** Puts RuneDroid's settings from a backup back (adds / replaces, keeps anything not in it). */
    private static int applyAppSettings(SharedPreferences prefs, byte[] json) throws IOException {
        try {
            JSONObject all = new JSONObject(new String(json, java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("prefs");
            SharedPreferences.Editor ed = prefs.edit();
            int n = 0;
            java.util.Iterator<String> keys = all.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (skipPref(k)) continue;
                JSONObject item = all.getJSONObject(k);
                switch (item.getString("t")) {
                    case "b": ed.putBoolean(k, item.getBoolean("v")); break;
                    case "i": ed.putInt(k, item.getInt("v")); break;
                    case "l": ed.putLong(k, item.getLong("v")); break;
                    case "f": ed.putFloat(k, (float) item.getDouble("v")); break;
                    case "s": ed.putString(k, item.getString("v")); break;
                    case "ss": {
                        JSONArray a = item.getJSONArray("v");
                        Set<String> set = new HashSet<>();
                        for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
                        ed.putStringSet(k, set);
                        break;
                    }
                    default: continue;
                }
                n++;
            }
            if (!ed.commit()) throw new IOException("could not save them");
            return n;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("RuneDroid's settings in that zip are damaged (" + e.getMessage() + ")");
        }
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
        return !name.equals(LOGIN) && !name.equals(LOGIN2) && !lower.endsWith(".log") && !lower.startsWith("jvm_crash")
                && !lower.endsWith(".tmp") && !lower.endsWith(".lock");
    }

    /**
     * Unpacks a backup into ~/.runelite, replacing the files it contains and leaving the others.
     * Paths may sit inside a ".runelite/" folder (a zip of a PC's folder); that part is dropped.
     */
    static Result restore(File home, SharedPreferences prefs, InputStream in) throws IOException {
        Result r = new Result();
        String homePath = home.getCanonicalPath() + File.separator;
        byte[] buf = new byte[65536];
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                if (name.equals(APP_SETTINGS)) { // RuneDroid's own settings: into the app, not ~/.runelite
                    ByteArrayOutputStream json = new ByteArrayOutputStream();
                    int n;
                    while ((n = zip.read(buf)) > 0 && json.size() < 4_000_000) json.write(buf, 0, n);
                    r.appSettings = applyAppSettings(prefs, json.toByteArray());
                    continue;
                }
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
        if (r.files == 0 && r.appSettings == 0) throw new IOException("That zip has no settings in it.");
        return r;
    }
}
