package dev.runedroid;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

/**
 * The Linux environment is signed by CI with the same key that signs the app (a .sig file next
 * to it on the release). An environment from anywhere else, say a repo that took over an old
 * GitHub name, doesn't carry a signature this app accepts, so it's never unpacked or run.
 */
final class EnvSignature {
    private EnvSignature() {}

    interface Progress {
        void onProgress(long done, long total);
    }

    /** Only the built-in download is checked: a URL typed into Settings is the user's own choice. */
    static boolean required(Context ctx, String url) {
        if (!BuildConfig.VERIFY_ENV) return false; // a fork built without a signing key
        if (url == null || url.isEmpty() || !url.equals(BuildConfig.DEFAULT_ROOTFS_URL)) return false;
        // Local debug builds are signed with a debug key that never signed an environment.
        return (ctx.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0;
    }

    /** Throws unless sig is a signature over data made with this app's signing key. */
    static void verify(Context ctx, File data, File sig, Progress progress) throws IOException {
        byte[] signature = Files.readAllBytes(sig.toPath());
        long total = data.length();
        for (X509Certificate cert : signingCerts(ctx)) {
            try {
                PublicKey key = cert.getPublicKey();
                java.security.Signature s = java.security.Signature.getInstance(algorithm(key));
                s.initVerify(key);
                byte[] buf = new byte[1 << 16];
                long done = 0, last = 0;
                try (InputStream in = new FileInputStream(data)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        s.update(buf, 0, n);
                        done += n;
                        if (progress != null && done - last > (8 << 20)) {
                            progress.onProgress(done, total);
                            last = done;
                        }
                    }
                }
                if (s.verify(signature)) return;
            } catch (GeneralSecurityException ignored) {
                // a malformed signature, or another certificate in the history: try the next
            }
        }
        throw new IOException("The environment download isn't signed with RuneDroid's key, so it wasn't installed. "
                + "If this keeps happening, tell us on Discord.");
    }

    private static String algorithm(PublicKey key) {
        switch (key.getAlgorithm()) {
            case "EC": return "SHA256withECDSA";
            case "DSA": return "SHA256withDSA";
            default: return "SHA256withRSA";
        }
    }

    /** The certificates this app is signed with (more than one only after a key rotation). */
    @SuppressWarnings("deprecation")
    private static X509Certificate[] signingCerts(Context ctx) throws IOException {
        try {
            PackageManager pm = ctx.getPackageManager();
            android.content.pm.Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = pi.signingInfo.hasMultipleSigners() ? pi.signingInfo.getApkContentsSigners()
                        : pi.signingInfo.getSigningCertificateHistory();
            } else {
                sigs = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES).signatures;
            }
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            X509Certificate[] out = new X509Certificate[sigs.length];
            for (int i = 0; i < sigs.length; i++)
                out[i] = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(sigs[i].toByteArray()));
            return out;
        } catch (PackageManager.NameNotFoundException | GeneralSecurityException e) {
            throw new IOException("Couldn't read RuneDroid's own signing key: " + e.getMessage());
        }
    }
}
