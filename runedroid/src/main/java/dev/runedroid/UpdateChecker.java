package dev.runedroid;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks at the repo's Latest release (the newest app) and rootfs-latest and tells the launcher whether
 * there's something newer than what's installed. Also downloads + opens the new APK.
 */
final class UpdateChecker {
    private static final String TAG = "RuneDroidUpdate";

    static final class Result {
        String apkUrl;          // non-null = newer APK available
        String apkVersion;      // e.g. "0.1.58" (from the release notes), or null
        String apkNotes;        // that version's "What's new" points, or null
        boolean envNewer;       // newer Linux environment than the installed one
        long envTime;           // upload time of that environment (to remember "Later")
    }

    private UpdateChecker() {}

    /** owner/repo, taken from the environment URL the app was built with. */
    static String repo(dev.runedroid.Settings s) {
        Matcher m = Pattern.compile("github\\.com/([^/]+/[^/]+)/releases").matcher(s.rootfsUrl());
        return m.find() ? m.group(1) : null;
    }

    /** Blocking; call off the main thread. Returns null if it couldn't check. */
    static Result check(dev.runedroid.Settings s, Paths p) {
        String repo = repo(s);
        if (repo == null) return null;
        try {
            Result r = new Result();
            // Each version has its own release (the one marked Latest); apk-latest is the old
            // single release, still kept up to date, used if there's no Latest one.
            JSONObject apkRelease = get("https://api.github.com/repos/" + repo + "/releases/latest");
            JSONObject apk = asset(apkRelease, ".apk");
            if (apk == null) {
                apkRelease = release(repo, "apk-latest");
                apk = asset(apkRelease, ".apk");
            }
            if (apk != null) {
                // The release notes say "Built from <commit>". Same commit as this build = up to date.
                String notes = apkRelease.optString("body", "");
                boolean sameBuild = !BuildConfig.GIT_SHA.isEmpty() && notes.contains(BuildConfig.GIT_SHA);
                if (!sameBuild && parseTime(apk.getString("updated_at")) > BuildConfig.BUILD_TIME) {
                    r.apkUrl = apk.getString("browser_download_url");
                    Matcher v = Pattern.compile("Version (\\S+?)\\.?\\s").matcher(notes + " ");
                    if (v.find()) r.apkVersion = v.group(1);
                    r.apkNotes = whatsNew(notes);
                }
            }
            JSONObject envRelease = release(repo, "rootfs-latest");
            JSONObject env = asset(envRelease, ".tar.zst"); // newer releases; older ones only have .tar.xz
            if (env == null) env = asset(envRelease, ".tar.xz");
            if (env != null && p.rootfsInstalled()) {
                r.envTime = parseTime(env.getString("updated_at"));
                r.envNewer = r.envTime > p.installedMarker().lastModified();
            }
            return r;
        } catch (Exception e) {
            Log.w(TAG, "update check failed", e);
            return null;
        }
    }

    /** The "- " points under "What's new:" in release notes, or null. */
    static String whatsNew(String notes) {
        StringBuilder b = new StringBuilder();
        boolean in = false;
        for (String line : notes.replace("\r", "").split("\n")) {
            if (!in) {
                in = line.trim().equalsIgnoreCase("What's new:");
                continue;
            }
            if (!line.trim().startsWith("- ")) {
                if (b.length() > 0) break;
                continue;
            }
            b.append(line).append('\n');
        }
        return b.length() == 0 ? null : b.toString().trim();
    }

    /** "- " points as a list to read in a dialog. */
    static String asList(String points) {
        StringBuilder b = new StringBuilder();
        for (String line : points.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (b.length() > 0) b.append("\n\n");
            b.append(line.startsWith("  ") ? "    \u25E6 " : "\u2022 ").append(t.startsWith("- ") ? t.substring(2) : t);
        }
        return b.toString();
    }

    private static JSONObject release(String repo, String tag) throws Exception {
        return get("https://api.github.com/repos/" + repo + "/releases/tags/" + tag);
    }

    private static JSONObject get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                return new JSONObject(new String(readAll(in), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }

    private static JSONObject asset(JSONObject release, String suffix) throws Exception {
        if (release == null) return null;
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (a.getString("name").endsWith(suffix)) return a;
        }
        return null;
    }

    private static long parseTime(String iso) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        //noinspection ConstantConditions
        return f.parse(iso).getTime();
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return o.toByteArray();
    }

    /** Downloads the APK (blocking) and returns the file. */
    static File downloadApk(Activity a, String url) throws Exception {
        File dir = new File(a.getCacheDir(), "updates");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File out = new File(dir, "runedroid-update.apk");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(out)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
        } finally {
            c.disconnect();
        }
        return out;
    }

    /** Opens Android's installer for the downloaded APK (asks for "install unknown apps" once). */
    static void install(Activity a, File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName())));
            return;
        }
        Uri uri = FileProvider.getUriForFile(a, "dev.runedroid.files", apk);
        a.startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
