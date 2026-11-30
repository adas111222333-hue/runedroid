package dev.runedroid;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Properties;

/**
 * Logs in to a Jagex Account the same way the Jagex Launcher does (and Bolt, the open-source
 * launcher for Linux): Jagex's own login page in a WebView, then a game session for the chosen
 * character, saved where RuneLite reads it (~/.runelite/credentials.properties).
 *
 * The password is typed into Jagex's page and never touches RuneDroid. Only the session ID,
 * character ID and display name are saved: exactly what the official launcher hands RuneLite.
 */
public class JagexLoginActivity extends AppCompatActivity {
    private static final String ORIGIN = "https://account.jagex.com";
    private static final String CLIENT_ID = "com_jagex_auth_desktop_launcher";
    private static final String REDIRECT = "https://secure.runescape.com/m=weblogin/launcher-redirect";
    /** Second step (game login consent) uses this client and redirects to http://localhost#… */
    private static final String GAME_CLIENT_ID = "1fddee4e-b100-4f4e-b2b0-097f9088f9d2";
    private static final String GAME_SESSION_API = "https://auth.jagex.com/game-session/v1";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SecureRandom random = new SecureRandom();
    private WebView web;
    private ProgressBar busy;
    private String verifier, state, nonce;
    private boolean working, step1Done, step2Done;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle(R.string.rd_jagex_login_title);
        FrameLayout frame = new FrameLayout(this);
        web = new WebView(this);
        busy = new ProgressBar(this);
        busy.setVisibility(View.GONE);
        frame.addView(web);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER);
        frame.addView(busy, lp);
        setContentView(frame);

        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        // A fresh login every time (no leftover Jagex cookies from another account).
        CookieManager.getInstance().removeAllCookies(null);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return intercept(req.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return intercept(Uri.parse(url));
            }

            // Fallback: Android doesn't always ask about redirects that follow a form POST.
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                if (url != null && intercept(Uri.parse(url))) view.stopLoading();
            }
        });

        verifier = randomToken(32);
        state = randomToken(16);
        web.loadUrl(ORIGIN + "/oauth2/auth?auth_method=&login_type=&flow=launcher&response_type=code"
                + "&client_id=" + enc(CLIENT_ID) + "&redirect_uri=" + enc(REDIRECT)
                + "&code_challenge=" + enc(challenge(verifier)) + "&code_challenge_method=S256"
                + "&prompt=login&scope=" + enc("openid offline gamesso.token.create user.profile.read")
                + "&state=" + enc(state));
    }

    /** Catches the two redirects that end each step of Jagex's login. */
    private boolean intercept(Uri u) {
        String url = u.toString();
        if ("jagex".equals(u.getScheme())) {
            // What the redirect page hands the official launcher: jagex:code=…,state=…
            Uri q = Uri.parse("http://x/?" + u.getSchemeSpecificPart().replace(',', '&'));
            u = Uri.parse(REDIRECT + "?code=" + enc(String.valueOf(q.getQueryParameter("code")))
                    + "&state=" + enc(String.valueOf(q.getQueryParameter("state"))));
            url = u.toString();
        }
        if (url.startsWith(REDIRECT)) {
            if (step1Done) return true;
            // Step 1 done: account login. Swap the code for tokens, then ask for game access.
            String code = u.getQueryParameter("code");
            if (code == null || !state.equals(u.getQueryParameter("state"))) {
                fail(getString(R.string.rd_jagex_login_bad_reply));
                return true;
            }
            step1Done = true;
            runStep(() -> {
                String idToken = exchangeCode(code);
                nonce = randomToken(24);
                state = randomToken(16);
                String consent = ORIGIN + "/oauth2/auth?id_token_hint=" + enc(idToken) + "&nonce=" + enc(nonce)
                        + "&prompt=consent&redirect_uri=" + enc("http://localhost") + "&response_type=" + enc("id_token code")
                        + "&state=" + enc(state) + "&client_id=" + enc(GAME_CLIENT_ID) + "&scope=" + enc("openid offline");
                ui.post(() -> {
                    working = false;
                    busy.setVisibility(View.GONE);
                    web.loadUrl(consent);
                });
            });
            return true;
        }
        if ("http".equals(u.getScheme()) && "localhost".equals(u.getHost())) {
            if (step2Done) return true;
            step2Done = true;
            // Step 2 done: game login. The id_token comes back in the #fragment.
            Uri f = Uri.parse("http://x/?" + (u.getFragment() == null ? "" : u.getFragment()));
            String idToken = f.getQueryParameter("id_token");
            if (idToken == null || !state.equals(f.getQueryParameter("state")) || !nonceMatches(idToken)) {
                fail(getString(R.string.rd_jagex_login_bad_reply));
                return true;
            }
            runStep(() -> {
                String session = createSession(idToken);
                JSONArray accounts = listCharacters(session);
                ui.post(() -> pickCharacter(session, accounts));
            });
            return true;
        }
        return false;
    }

    private interface Step { void run() throws Exception; }

    private void runStep(Step step) {
        if (working) return;
        working = true;
        busy.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                step.run();
            } catch (Exception e) {
                ui.post(() -> fail(e.getMessage()));
            }
        }, "runedroid-jagex-login").start();
    }

    private void pickCharacter(String session, JSONArray accounts) {
        working = false;
        busy.setVisibility(View.GONE);
        int n = accounts.length();
        if (n == 0) {
            fail(getString(R.string.rd_jagex_login_no_characters));
            return;
        }
        String[] names = new String[n];
        for (int i = 0; i < n; i++) {
            JSONObject a = accounts.optJSONObject(i);
            String name = a == null ? null : a.optString("displayName", null);
            names[i] = name == null || name.isEmpty() || "null".equals(name)
                    ? getString(R.string.rd_jagex_login_unnamed) : name;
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
            File out = new Paths(this).credentials();
            File dir = out.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't create " + dir);
            File tmp = new File(out.getPath() + ".tmp");
            try (OutputStream o = new FileOutputStream(tmp)) {
                p.store(o, "Jagex Account login (saved by RuneDroid)");
            }
            if (!tmp.renameTo(out)) throw new IOException("can't write " + out);
            Toast.makeText(this, getString(R.string.rd_jagex_login_done, shownName), Toast.LENGTH_LONG).show();
            setResult(RESULT_OK);
            finish();
        } catch (Exception e) {
            fail(e.getMessage());
        }
    }

    private void fail(String why) {
        working = false;
        busy.setVisibility(View.GONE);
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.rd_jagex_login_failed)
                .setMessage(why == null ? "" : why)
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    // ------------------------------------------------------------------ Jagex API

    private String exchangeCode(String code) throws Exception {
        String body = "grant_type=authorization_code&client_id=" + enc(CLIENT_ID) + "&code=" + enc(code)
                + "&code_verifier=" + enc(verifier) + "&redirect_uri=" + enc(REDIRECT);
        JSONObject r = new JSONObject(http("POST", ORIGIN + "/oauth2/token", "application/x-www-form-urlencoded", body, null));
        String idToken = r.optString("id_token", null);
        if (idToken == null) throw new IOException("Jagex didn't send a login token.");
        return idToken;
    }

    private String createSession(String idToken) throws Exception {
        JSONObject req = new JSONObject().put("idToken", idToken);
        JSONObject r = new JSONObject(http("POST", GAME_SESSION_API + "/sessions", "application/json", req.toString(), null));
        String s = r.optString("sessionId", null);
        if (s == null) throw new IOException("Jagex didn't start a game session.");
        return s;
    }

    private JSONArray listCharacters(String session) throws Exception {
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

    /** The id_token from step 2 must carry the nonce we sent (it's a JWT: header.payload.signature). */
    private boolean nonceMatches(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length != 3) return false;
            String payload = new String(Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8);
            return nonce != null && nonce.equals(new JSONObject(payload).optString("nonce"));
        } catch (Exception e) {
            return false;
        }
    }

    private String randomToken(int bytes) {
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

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }
}
