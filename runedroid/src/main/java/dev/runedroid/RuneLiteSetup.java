package dev.runedroid;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;

/**
 * "Set RuneLite up for smooth play": turns on settings a desktop player would set by hand in
 * RuneLite (GPU plugin with unlocked FPS, FPS Control's lower frame rate in the background).
 * Only RuneLite's own config file changes; RuneLite itself isn't touched. Done before the game
 * starts, never while RuneLite runs (it would write its own copy back over it).
 */
final class RuneLiteSetup {
    /** The user agreed; waits for the next start (RuneLite's first start creates its settings). */
    static final String PENDING = "rd_rl_setup_pending";
    /** Asked once, whatever the answer. */
    static final String ASKED = "rd_rl_setup_asked";

    static final int FPS = 60;
    static final int BACKGROUND_FPS = 15;

    private RuneLiteSetup() {}

    /**
     * Applies the settings to the active RuneLite profile; returns what it did, for the log, or
     * null when it has to wait for RuneLite's next start (stays pending).
     */
    static String apply(File runeliteHome) throws IOException {
        File dir = new File(runeliteHome, "profiles2");
        // Old-style settings (say, restored from a PC) are turned into a profile by RuneLite's
        // first start: making a profile before that would skip it.
        if (!new File(dir, "profiles.json").exists() && new File(runeliteHome, "settings.properties").exists())
            return null;
        File profile = activeProfileFile(dir);
        Properties p = new Properties();
        if (profile.exists())
            try (java.io.Reader in = new java.io.InputStreamReader(new FileInputStream(profile), StandardCharsets.UTF_8)) {
                p.load(in); // UTF-8, like RuneLite reads and writes it
            }
        StringBuilder done = new StringBuilder();
        // 117 HD replaces the GPU plugin (both on clash), so leave the renderer alone if it's on.
        if (!"true".equals(p.getProperty("runelite.hdplugin"))) {
            p.setProperty("runelite.gpuplugin", "true");
            p.setProperty("gpu.unlockFps", "true");
            p.setProperty("gpu.vsyncMode", "OFF");
            p.setProperty("gpu.fpsTarget", String.valueOf(FPS));
            done.append("GPU plugin on, unlocked FPS ").append(FPS);
        } else {
            done.append("117 HD is on, GPU plugin left alone");
        }
        p.setProperty("runelite.fpsplugin", "true");
        p.setProperty("fpscontrol.limitFpsUnfocused", "true");
        p.setProperty("fpscontrol.maxFpsUnfocused", String.valueOf(BACKGROUND_FPS));
        done.append(", ").append(BACKGROUND_FPS).append(" fps in the background (AFK screen)");

        File tmp = new File(dir, profile.getName() + ".runedroid");
        try (java.io.Writer out = new java.io.OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            p.store(out, "RuneLite configuration");
        }
        if (!tmp.renameTo(profile)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("couldn't save " + profile.getName());
        }
        return done + " (" + profile.getName() + ")";
    }

    /**
     * profiles2/&lt;name&gt;-&lt;id&gt;.properties of the profile RuneLite will use (the active one, like
     * RuneLite picks it). Before RuneLite's first start there are no profiles: then this creates
     * the "default" one RuneLite would create, so even the very first start gets the settings.
     */
    private static File activeProfileFile(File dir) throws IOException {
        File list = new File(dir, "profiles.json");
        try {
            if (list.exists()) {
                JSONArray profiles = new JSONObject(new String(Files.readAllBytes(list.toPath()), StandardCharsets.UTF_8))
                        .optJSONArray("profiles");
                JSONObject pick = null, firstOwn = null;
                for (int i = 0; profiles != null && i < profiles.length(); i++) {
                    JSONObject o = profiles.getJSONObject(i);
                    if (o.optString("name").startsWith("$")) continue; // RuneLite's internal ones
                    if (firstOwn == null) firstOwn = o;
                    if (o.optBoolean("active")) { pick = o; break; }
                }
                if (pick == null) pick = firstOwn;
                if (pick != null) return new File(dir, pick.getString("name") + "-" + pick.getLong("id") + ".properties");
                throw new IOException("no RuneLite profile to set up");
            }
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("couldn't create " + dir);
            long id = System.currentTimeMillis();
            JSONObject profile = new JSONObject().put("id", id).put("name", "default").put("sync", false).put("active", true);
            String json = new JSONObject().put("profiles", new JSONArray().put(profile)).toString();
            Files.write(list.toPath(), json.getBytes(StandardCharsets.UTF_8));
            return new File(dir, "default-" + id + ".properties");
        } catch (org.json.JSONException e) {
            throw new IOException("RuneLite's profile list couldn't be read: " + e.getMessage());
        }
    }
}
