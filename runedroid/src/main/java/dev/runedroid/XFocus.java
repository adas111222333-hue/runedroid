package dev.runedroid;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Battery saver: when the game window leaves the screen, RuneLite is told it lost focus (as if
 * you'd switched to another window on a PC), and it gets focus back when you return. RuneLite's
 * FPS Control plugin ("Limit FPS unfocused") then draws only a few frames per second while you're
 * away, and RuneLite sends its alerts as it does for a background window.
 *
 * Talks to the X server directly: a few bytes of the X11 protocol over its Unix socket
 * (GetInputFocus / SetInputFocus), so nothing extra is needed inside the environment.
 */
final class XFocus {
    private static final String TAG = "RuneDroidFocus";
    private static final ExecutorService io = Executors.newSingleThreadExecutor();

    /** Window that had the keyboard focus before we took it away; 0 = nothing to give back. */
    private static int saved;
    private static int savedRevertTo = 1;

    private XFocus() {}

    /** Takes the focus away from RuneLite (game left the screen). */
    static void blur(File socket) {
        io.execute(() -> run(socket, true));
    }

    /** Gives it back (game is on screen again). */
    static void restore(File socket) {
        io.execute(() -> run(socket, false));
    }

    /** New game session: forget the old window. */
    static void reset() {
        io.execute(() -> saved = 0);
    }

    private static void run(File socket, boolean blur) {
        if (!blur && saved == 0) return;
        if (!socket.exists()) return;
        LocalSocket ls = new LocalSocket();
        try {
            ls.connect(new LocalSocketAddress(socket.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
            ls.setSoTimeout(3000);
            InputStream in = ls.getInputStream();
            OutputStream out = ls.getOutputStream();
            if (!handshake(in, out)) return;
            if (blur) {
                int[] focus = getInputFocus(in, out);
                if (focus[0] == 0) return; // nothing has the focus (or it's already taken)
                saved = focus[0];
                savedRevertTo = focus[1];
                setInputFocus(out, 0, 0);  // None
                getInputFocus(in, out);    // round trip: done before we hang up
            } else {
                int window = saved;
                saved = 0;
                setInputFocus(out, window, savedRevertTo);
                if (getInputFocus(in, out)[0] != window) {
                    // That window is gone: let the focus follow the pointer (RuneLite fills the screen).
                    setInputFocus(out, 1, 1);
                    getInputFocus(in, out);
                }
            }
        } catch (IOException e) {
            Log.w(TAG, (blur ? "blur" : "restore") + " failed", e);
        } finally {
            try { ls.close(); } catch (IOException ignored) {}
        }
    }

    /** X11 connection setup, little-endian, no authorization (the server accepts local clients). */
    private static boolean handshake(InputStream in, OutputStream out) throws IOException {
        out.write(new byte[]{'l', 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        out.flush();
        byte[] head = readFully(in, 8);
        int extra = ((head[6] & 0xff) | (head[7] & 0xff) << 8) * 4;
        readFully(in, extra); // server info we don't need
        return head[0] == 1;
    }

    /** Returns {focus window (0 None, 1 PointerRoot), revert-to}. */
    private static int[] getInputFocus(InputStream in, OutputStream out) throws IOException {
        out.write(new byte[]{43, 0, 1, 0});
        out.flush();
        while (true) {
            byte[] r = readFully(in, 32);
            int type = r[0] & 0x7f;
            if (type == 1) { // reply
                int more = le32(r, 4) * 4;
                if (more > 0) readFully(in, more);
                return new int[]{le32(r, 8), r[1] & 0xff};
            }
            // 0 = error for an earlier request (e.g. a window that's gone), else an event: skip it.
            if (type == 35) readFully(in, le32(r, 4) * 4); // GenericEvent carries extra data
        }
    }

    private static void setInputFocus(OutputStream out, int window, int revertTo) throws IOException {
        byte[] b = new byte[12];
        b[0] = 42;
        b[1] = (byte) revertTo;
        b[2] = 3; // request length in 4-byte units
        putLe32(b, 4, window);
        putLe32(b, 8, 0); // CurrentTime
        out.write(b);
        out.flush();
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new IOException("X server closed the connection");
            off += r;
        }
        return b;
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24;
    }

    private static void putLe32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }
}
