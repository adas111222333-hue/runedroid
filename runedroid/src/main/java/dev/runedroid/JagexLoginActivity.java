package dev.runedroid;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Jagex Account login in the phone's own browser, the way the Jagex Launcher does it on a PC
 * (and Bolt on Linux). Jagex blocks its login page inside apps, so nothing is shown in-app.
 *
 *  1. Browser: account login (email, password, 2FA). Jagex's page ends by opening a
 *     "jagex:code=…" link, which Android hands to this activity.
 *  2. Browser: game access. Jagex sends the result to http://localhost#code=…&id_token=…
 *     If Android lets us listen on localhost:80 we catch it; otherwise the browser shows
 *     "can't reach this page" and you Share that page to RuneDroid.
 *  3. The id_token becomes a game session; you pick a character; it's saved where RuneLite
 *     reads it (~/.runelite/credentials.properties), like the official launcher does.
 *
 * The password only ever goes into Jagex's page in your browser.
 */
public class JagexLoginActivity extends AppCompatActivity {
    private static final String ORIGIN = "https://account.jagex.com";
    private static final String CLIENT_ID = "com_jagex_auth_desktop_launcher";
    private static final String REDIRECT = "https://secure.runescape.com/m=weblogin/launcher-redirect";
    private static final String GAME_CLIENT_ID = "1fddee4e-b100-4f4e-b2b0-097f9088f9d2";
    private static final String GAME_SESSION_API = "https://auth.jagex.com/game-session/v1";

    /** Login state survives the app being closed while you're in the browser. */
    private static final String K_VERIFIER = "rd_jx_verifier", K_STATE = "rd_jx_state", K_NONCE = "rd_jx_nonce";
    /** Which login this is: 1 = the game, 2 = the second client (two clients mode). */
    public static final String EXTRA_SLOT = "dev.runedroid.LOGIN_SLOT";
    private static final String K_SLOT = "rd_jx_slot";

    private static ServerSocket localhost; // listening on 127.0.0.1:80, if Android allows it

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SecureRandom random = new SecureRandom();
    private SharedPreferences prefs;
    private TextView status;
    private boolean working;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle(R.string.rd_jagex_login_title);
        prefs = PreferenceManager.getDefaultSharedPreferences(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        box.addView(new ProgressBar(this));
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(16);
        status.setPadding(0, pad, 0, 0);
        box.addView(status);
        setContentView(box);

        if (b == null && !handle(getIntent())) startLogin();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    /** Step 1: open Jagex's login in the browser. */
    private void startLogin() {
        String verifier = token(32), state = token(16);
        prefs.edit().putString(K_VERIFIER, verifier).putString(K_STATE, state).remove(K_NONCE)
                .putInt(K_SLOT, getIntent().getIntExtra(EXTRA_SLOT, 1)).commit();
        status.setText(R.string.rd_jagex_login_in_browser);
        openBrowser(ORIGIN + "/oauth2/auth?auth_method=&login_type=&flow=launcher&response_type=code"
                + "&client_id=" + enc(CLIENT_ID) + "&redirect_uri=" + enc(REDIRECT)
                + "&code_challenge=" + enc(challenge(verifier)) + "&code_challenge_method=S256"
                + "&prompt=login&scope=" + enc("openid offline gamesso.token.create user.profile.read")
                + "&state=" + enc(state));
    }

    /** Works out what came back: the jagex: link, a launcher-redirect page, or the shared localhost page. */
    private boolean handle(Intent intent) {
        if (intent == null) return false;
        String text = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) text = intent.getData().toString();
        else if (Intent.ACTION_SEND.equals(intent.getAction())) text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return false;

        // The shared text may have more than the address in it: pull the address out.
        Matcher m = Pattern.compile("(jagex:\\S+|https?://\\S+)").matcher(text);
        if (!m.find()) {
            fail(getString(R.string.rd_jagex_login_bad_reply));
            return true;
        }
        Uri u = Uri.parse(m.group(1));
        if ("jagex".equals(u.getScheme())) {
            Uri q = Uri.parse("http://x/?" + u.getSchemeSpecificPart().replace(',', '&'));
            accountLoginDone(q.getQueryParameter("code"), q.getQueryParameter("state"));
            return true;
        }
        if (u.toString().startsWith(REDIRECT)) {
            accountLoginDone(u.getQueryParameter("code"), u.getQueryParameter("state"));
            return true;
        }
        if ("localhost".equals(u.getHost())) {
            gameLoginDone(u.getFragment() != null ? u.getFragment() : u.getQuery());
            return true;
        }
        fail(getString(R.string.rd_jagex_login_bad_reply));
        return true;
    }

    /** Step 1 finished: swap the code for tokens, then open the game-access step. */
    private void accountLoginDone(String code, String state) {
        if (code == null || state == null || !state.equals(prefs.getString(K_STATE, null))) {
            fail(getString(R.string.rd_jagex_login_bad_reply));
            return;
        }
        String verifier = prefs.getString(K_VERIFIER, null);
        run(() -> {
            String idToken = exchangeCode(code, verifier);
            String nonce = token(24), state2 = token(16);
            prefs.edit().putString(K_NONCE, nonce).putString(K_STATE, state2).remove(K_VERIFIER).commit();
            startLocalhostListener();
            String consent = ORIGIN + "/oauth2/auth?id_token_hint=" + enc(idToken) + "&nonce=" + enc(nonce)
                    + "&prompt=consent&redirect_uri=" + enc("http://localhost") + "&response_type=" + enc("id_token code")
                    + "&state=" + enc(state2) + "&client_id=" + enc(GAME_CLIENT_ID) + "&scope=" + enc("openid offline");
            ui.post(() -> {
                working = false;
                status.setText(localhost != null ? R.string.rd_jagex_login_step2 : R.string.rd_jagex_login_step2_share);
                openBrowser(consent);
            });
        });
    }

    /** Step 2 finished: "code=…&id_token=…&state=…" from the localhost address. */
    private void gameLoginDone(String fragment) {
        stopLocalhostListener();
        Uri f = Uri.parse("http://x/?" + (fragment == null ? "" : fragment));
        String idToken = f.getQueryParameter("id_token");
        String state = f.getQueryParameter("state");
        if (idToken == null || state == null || !state.equals(prefs.getString(K_STATE, null))
                || !nonceMatches(idToken, prefs.getString(K_NONCE, null))) {
            fail(getString(R.string.rd_jagex_login_bad_reply));
            return;
        }
        prefs.edit().remove(K_STATE).remove(K_NONCE).apply();
        run(() -> {
            String session = createSession(idToken);
            JSONArray accounts = listCharacters(session);
            ui.post(() -> pickCharacter(session, accounts));
        });
    }

    // ------------------------------------------------------------------ localhost:80

    /**
     * Tries to catch step 2 by itself: listens on 127.0.0.1:80. A page there reads the #part of
     * the address (browsers never send it to the server) and hands it to us. Most Android
     * versions don't let apps use port 80; then this quietly does nothing and Share is used.
     */
    private void startLocalhostListener() {
        stopLocalhostListener();
        try {
            ServerSocket s = new ServerSocket(80, 4, InetAddress.getByName("127.0.0.1"));
            localhost = s;
            new Thread(() -> serve(s), "runedroid-localhost").start();
        } catch (Exception e) {
            localhost = null;
        }
    }

    private static void stopLocalhostListener() {
        ServerSocket s = localhost;
        localhost = null;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
    }

    private void serve(ServerSocket s) {
        while (!s.isClosed()) {
            try (Socket c = s.accept()) {
                c.setSoTimeout(5000);
                String line = readLine(c.getInputStream());
                String[] parts = line.split(" ");
                String path = parts.length > 1 ? parts[1] : "/";
                String done = "<p style=\"font:20px sans-serif;text-align:center;margin-top:30vh\">Logged in. Go back to RuneDroid.</p>";
                String page;
                if (path.startsWith("/rd-done?")) {
                    String frag = path.substring("/rd-done?".length());
                    ui.post(() -> {
                        gameLoginDone(frag);
                        // Bring RuneDroid back in front of the browser.
                        startActivity(new Intent(this, JagexLoginActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                    });
                    page = done;
                } else {
                    page = "<script>fetch('/rd-done?'+location.hash.substring(1)).then(function(){document.body.innerHTML='"
                            + done + "'})</script>";
                }
                byte[] body = page.getBytes(StandardCharsets.UTF_8);
                OutputStream o = c.getOutputStream();
                o.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n"
                        + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                o.write(body);
                o.flush();
            } catch (IOException ignored) {
                // closed, or a browser opening an extra connection: carry on
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int ch;
        while ((ch = in.read()) >= 0 && ch != '\n' && sb.length() < 16384) sb.append((char) ch);
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ steps / UI

    private interface Step { void run() throws Exception; }

    private void run(Step step) {
        if (working) return;
        working = true;
        status.setText(R.string.rd_jagex_login_working);
        new Thread(() -> {
            try {
                step.run();
            } catch (Exception e) {
                ui.post(() -> fail(e.getMessage()));
            }
        }, "runedroid-jagex-login").start();
    }

    private void openBrowser(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            fail(getString(R.string.rd_no_browser));
        }
    }

    private void pickCharacter(String session, JSONArray accounts) {
        working = false;
        int n = accounts.length();
        if (n == 0) {
            fail(getString(R.string.rd_jagex_login_no_characters));
            return;
        }
        String[] names = new String[n];
        for (int i = 0; i < n; i++) {
            JSONObject a = accounts.optJSONObject(i);
            String name = a == null ? null : a.optString("displayName", null);
            names[i] = name == null || name.isEmpty() || "null".equals(name) ? getString(R.string.rd_jagex_login_unnamed) : name;
        }
        if (n == 1) {
            save(session, accounts.optJSONObject(0), names[0]);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.rd_jagex_login_pick)
                .setItems(names, (d, which) -> save(session, accounts.optJSONObject(which), names[which]))
                .setOnCancelListener(d -> finish())
                .show();
    }

    /** Writes the login the way the Jagex Launcher hands it to RuneLite. */
    private void save(String session, JSONObject account, String shownName) {
        try {
            Properties p = new Properties();
            p.setProperty("JX_SESSION_ID", session);
            p.setProperty("JX_CHARACTER_ID", account.getString("accountId"));
            String dn = account.optString("displayName", "");
            p.setProperty("JX_DISPLAY_NAME", "null".equals(dn) ? "" : dn);
            p.setProperty("JX_REFRESH_TOKEN", "");
            p.setProperty("JX_ACCESS_TOKEN", "");
            boolean second = prefs.getInt(K_SLOT, 1) == 2;
            File out = second ? new Paths(this).credentials2() : new Paths(this).credentials();
            File dir = out.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't create " + dir);
            File tmp = new File(out.getPath() + ".tmp");
            try (OutputStream o = new FileOutputStream(tmp)) {
                p.store(o, "Jagex Account login (saved by RuneDroid)");
            }
            if (!tmp.renameTo(out)) throw new IOException("can't write " + out);
            Toast.makeText(this, getString(R.string.rd_jagex_login_done, shownName), Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, LauncherActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
        } catch (Exception e) {
            fail(e.getMessage());
        }
    }

    private void fail(String why) {
        working = false;
        stopLocalhostListener();
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.rd_jagex_login_failed)
                .setMessage(why == null ? "" : why)
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    // ------------------------------------------------------------------ Jagex API

    private static String exchangeCode(String code, String verifier) throws Exception {
        if (verifier == null) throw new IOException("This login was started earlier and has expired. Start it again.");
        String body = "grant_type=authorization_code&client_id=" + enc(CLIENT_ID) + "&code=" + enc(code)
                + "&code_verifier=" + enc(verifier) + "&redirect_uri=" + enc(REDIRECT);
        JSONObject r = new JSONObject(http("POST", ORIGIN + "/oauth2/token", "application/x-www-form-urlencoded", body, null));
        String idToken = r.optString("id_token", null);
        if (idToken == null) throw new IOException("Jagex didn't send a login token.");
        return idToken;
    }

    private static String createSession(String idToken) throws Exception {
        JSONObject req = new JSONObject().put("idToken", idToken);
        JSONObject r = new JSONObject(http("POST", GAME_SESSION_API + "/sessions", "application/json", req.toString(), null));
        String s = r.optString("sessionId", null);
        if (s == null) throw new IOException("Jagex didn't start a game session.");
        return s;
    }

    private static JSONArray listCharacters(String session) throws Exception {
        return new JSONArray(http("GET", GAME_SESSION_API + "/accounts", null, null, session));
    }

    private static String http(String method, String url, String type, String body, String bearer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", type);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = in == null ? "" : read(in);
        if (code >= 400) throw new IOException("Jagex said HTTP " + code + " (" + url.replaceAll("\\?.*", "") + ")");
        return text;
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static boolean nonceMatches(String jwt, String nonce) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length != 3 || nonce == null) return false;
            String payload = new String(Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8);
            return nonce.equals(new JSONObject(payload).optString("nonce"));
        } catch (Exception e) {
            return false;
        }
    }

    private String token(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static String challenge(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.encodeToString(d, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
