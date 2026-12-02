package dev.runedroid;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Two clients mode: keeps the two RuneLite windows side by side (or one above the other when the
 * screen is taller than wide), the way a tiling window manager would, and gives the keyboard to
 * the client the mouse cursor is on (the one you last touched). One window alone fills the screen.
 *
 * Talks plain X11 to the X server over its socket, like {@link XFocus}: list the top-level
 * windows, read their size and title, move/resize them, set the input focus. Nothing extra is
 * needed inside the Linux environment.
 */
final class XTiler {
    private static final String TAG = "RuneDroidTiler";

    /** Client order swapped (the menu's "Swap clients"). */
    static volatile boolean swapped;
    /** Only the client you're using is shown, full screen (the other stays open behind it). */
    static volatile boolean solo;
    /** Game window on screen; while it's away the focus is left to the battery saver. */
    static volatile boolean gameVisible = true;
    /** A two clients session is running (the menu shows its options). */
    static volatile boolean active;
    /** The client you're using (has the keyboard): 1, 2, or 0 = not known yet. */
    static volatile int focusedClient;
    /** Window id → client number. The first game window to show up is client 1 (client 2 is only
     *  started once client 1 has finished loading); kept across reconnects. */
    private static final java.util.Map<Integer, Integer> numbers = new java.util.HashMap<>();

    private static ScheduledExecutorService timer;
    private static Conn conn;

    private XTiler() {}

    static synchronized void start(File socket) {
        stop();
        synchronized (numbers) { numbers.clear(); }
        focusedClient = 0;
        active = true;
        timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleWithFixedDelay(() -> tick(socket), 1, 400, TimeUnit.MILLISECONDS);
    }

    static synchronized void stop() {
        active = false;
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
        // The timer thread owns the connection; closing it here is safe (it only reads/writes).
        Conn c = conn;
        conn = null;
        if (c != null) c.close();
    }

    private static void tick(File socket) {
        try {
            if (conn == null) {
                if (!active || !socket.exists()) return;
                conn = Conn.open(socket);
            }
            conn.layout();
        } catch (Exception e) {
            Log.w(TAG, "tiling failed, reconnecting", e);
            Conn c = conn;
            conn = null;
            if (c != null) c.close();
        }
    }

    /** One X11 connection: requests with sequence numbers, so replies and errors can't get mixed up. */
    private static final class Conn {
        private static final int WM_NAME = 39, WM_TRANSIENT_FOR = 68; // predefined atoms
        private final LocalSocket ls;
        private final InputStream in;
        private final OutputStream out;
        private int seq;
        private int root;
        private int netWmName;

        private Conn(LocalSocket ls) throws IOException {
            this.ls = ls;
            this.in = ls.getInputStream();
            this.out = ls.getOutputStream();
        }

        static Conn open(File socket) throws IOException {
            LocalSocket ls = new LocalSocket();
            try {
                ls.connect(new LocalSocketAddress(socket.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
                ls.setSoTimeout(3000);
                Conn c = new Conn(ls);
                c.handshake();
                c.netWmName = c.internAtom("_NET_WM_NAME");
                return c;
            } catch (IOException e) {
                try { ls.close(); } catch (IOException ignored) {}
                throw e;
            }
        }

        void close() {
            try { ls.close(); } catch (IOException ignored) {}
        }

        // ------------------------------------------------------------ the tiling

        void layout() throws IOException {
            int[] rg = geometry(root);
            if (rg == null) return;
            int sw = rg[2], sh = rg[3];

            // The RuneLite main windows: mapped, normal (not menus/tooltips, not dialogs), titled
            // "RuneLite…" but not the launcher's splash screen, and big enough to be the game.
            List<Integer> clients = new ArrayList<>();
            for (int w : children(root)) {
                int[] attr = attributes(w);
                if (attr == null || attr[0] != 2 || attr[1] != 0) continue; // not viewable / override-redirect
                if (hasProperty(w, WM_TRANSIENT_FOR)) continue;            // a dialog
                String title = title(w);
                if (title == null || !title.startsWith("RuneLite") || title.contains("Launcher")) continue;
                int[] g = geometry(w);
                if (g == null || g[2] < 500 || g[3] < 300) continue;        // a splash screen
                clients.add(w);
            }
            if (clients.isEmpty()) return;
            synchronized (numbers) {
                numbers.keySet().retainAll(clients);
                Collections.sort(clients); // two new at once (not expected): lower id first
                for (int w : clients)
                    if (!numbers.containsKey(w)) numbers.put(w, numbers.containsValue(1) ? 2 : 1);
                clients.sort((x, y) -> Integer.compare(numbers.get(x), numbers.get(y)));
            }
            if (swapped) Collections.reverse(clients);

            int focusTop = topLevel(focus());
            noteFocused(focusTop);
            if (clients.size() == 1) {
                place(clients.get(0), 0, 0, sw, sh, -1);
            } else {
                int a = clients.get(0), b = clients.get(1);
                if (solo) {
                    int shown = focusTop == b ? b : a;
                    place(shown, 0, 0, sw, sh, 0);                         // on top
                    place(shown == a ? b : a, 0, 0, sw, sh, 1);            // behind
                } else if (sw >= sh) {
                    place(a, 0, 0, sw / 2, sh, -1);
                    place(b, sw / 2, 0, sw - sw / 2, sh, -1);
                } else {
                    place(a, 0, 0, sw, sh / 2, -1);
                    place(b, 0, sh / 2, sw, sh - sh / 2, -1);
                }
            }

            // Keyboard follows the cursor (it stays where you last tapped), like a window manager.
            // Left alone while the game is off screen (battery saver) or a dialog has the focus.
            if (!gameVisible) return;
            int under = pointerChild();
            if (!clients.contains(under)) return;
            boolean focusOnClient = clients.contains(focusTop);
            boolean noFocus = focusTop == 0 || focusTop == 1; // None / PointerRoot
            if ((focusOnClient || noFocus) && focusTop != under) {
                setInputFocus(under);
                noteFocused(under);
                if (solo) place(under, 0, 0, sw, sh, 0);
            }
        }

        /** Remembers which client has the keyboard (for sound that follows the one you're using). */
        private void noteFocused(int w) {
            Integer n;
            synchronized (numbers) { n = numbers.get(w); }
            if (n != null) focusedClient = n;
        }

        /** Moves/resizes a window if it isn't there yet; stack: 0 = on top, 1 = to the bottom, -1 = leave. */
        private void place(int w, int x, int y, int width, int height, int stack) throws IOException {
            int[] g = geometry(w);
            if (g == null) return;
            boolean moved = g[0] != x || g[1] != y || g[2] != width || g[3] != height || g[4] != 0;
            if (!moved && stack < 0) return;
            if (moved && stack >= 0) configure(w, x, y, width, height, stack);
            else if (moved) configure(w, x, y, width, height, -1);
            else configure(w, -1, -1, -1, -1, stack);
        }

        /** The top-level window (child of the root) that window w is inside; w itself for 0 / 1. */
        private int topLevel(int w) throws IOException {
            for (int i = 0; i < 32 && w > 1; i++) {
                int[] t = tree(w);
                if (t == null) return 0;
                if (t[1] == root) return w;
                w = t[1];
            }
            return w;
        }

        // ------------------------------------------------------------ requests

        private void handshake() throws IOException {
            out.write(new byte[]{'l', 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0});
            out.flush();
            byte[] head = readFully(8);
            byte[] info = readFully(le16(head, 6) * 4);
            if (head[0] != 1) throw new IOException("X server refused the connection");
            int vendor = le16(info, 16), formats = info[21] & 0xff;
            int screen = 32 + ((vendor + 3) & ~3) + formats * 8;
            root = le32(info, screen);
        }

        private int internAtom(String name) throws IOException {
            byte[] n = name.getBytes(StandardCharsets.US_ASCII);
            byte[] b = new byte[8 + ((n.length + 3) & ~3)];
            b[0] = 16;
            putLe16(b, 2, b.length / 4);
            putLe16(b, 4, n.length);
            System.arraycopy(n, 0, b, 8, n.length);
            byte[] r = request(b);
            return r == null ? 0 : le32(r, 8);
        }

        /** {x, y, width, height, border}, or null if the window is gone. */
        private int[] geometry(int w) throws IOException {
            byte[] r = request(simple(14, w));
            if (r == null) return null;
            return new int[]{(short) le16(r, 12), (short) le16(r, 14), le16(r, 16), le16(r, 18), le16(r, 20)};
        }

        /** {root, parent}, or null. */
        private int[] tree(int w) throws IOException {
            byte[] r = request(simple(15, w));
            return r == null ? null : new int[]{le32(r, 8), le32(r, 12)};
        }

        private int[] children(int w) throws IOException {
            byte[] r = request(simple(15, w));
            if (r == null) return new int[0];
            int n = le16(r, 16);
            int[] c = new int[n];
            for (int i = 0; i < n; i++) c[i] = le32(r, 32 + i * 4);
            return c;
        }

        /** {map state (2 = viewable), override-redirect}, or null. */
        private int[] attributes(int w) throws IOException {
            byte[] r = request(simple(3, w));
            return r == null ? null : new int[]{r[26] & 0xff, r[27] & 0xff};
        }

        private byte[] property(int w, int prop, int maxLongs) throws IOException {
            byte[] b = new byte[24];
            b[0] = 20;
            putLe16(b, 2, 6);
            putLe32(b, 4, w);
            putLe32(b, 8, prop);
            putLe32(b, 12, 0);        // any type
            putLe32(b, 16, 0);        // offset
            putLe32(b, 20, maxLongs); // length
            byte[] r = request(b);
            if (r == null || le32(r, 8) == 0) return null; // gone, or no such property
            int format = r[1] & 0xff, items = le32(r, 16);
            int bytes = Math.min(items * Math.max(1, format / 8), r.length - 32);
            byte[] v = new byte[bytes];
            System.arraycopy(r, 32, v, 0, bytes);
            return v;
        }

        private boolean hasProperty(int w, int prop) throws IOException {
            return property(w, prop, 1) != null;
        }

        private String title(int w) throws IOException {
            byte[] v = netWmName != 0 ? property(w, netWmName, 32) : null;
            if (v == null) v = property(w, WM_NAME, 32);
            return v == null ? null : new String(v, StandardCharsets.UTF_8);
        }

        /** The window with the keyboard focus (0 None, 1 PointerRoot). */
        private int focus() throws IOException {
            byte[] r = request(new byte[]{43, 0, 1, 0});
            return r == null ? 0 : le32(r, 8);
        }

        /** The top-level window the mouse cursor is over (0 if none). */
        private int pointerChild() throws IOException {
            byte[] r = request(simple(38, root));
            return r == null ? 0 : le32(r, 12);
        }

        private void setInputFocus(int w) throws IOException {
            byte[] b = new byte[12];
            b[0] = 42;
            b[1] = 1; // revert to PointerRoot
            putLe16(b, 2, 3);
            putLe32(b, 4, w);
            send(b);
        }

        /** ConfigureWindow: position/size (any -1 = leave), border 0, and optionally the stacking. */
        private void configure(int w, int x, int y, int width, int height, int stack) throws IOException {
            int mask = 0;
            List<Integer> values = new ArrayList<>();
            if (x >= 0) { mask |= 1; values.add(x); }
            if (y >= 0) { mask |= 2; values.add(y); }
            if (width > 0) { mask |= 4; values.add(width); }
            if (height > 0) { mask |= 8; values.add(height); }
            if (width > 0) { mask |= 16; values.add(0); } // border width
            if (stack >= 0) { mask |= 64; values.add(stack); } // Above = 0, Below = 1
            byte[] b = new byte[12 + values.size() * 4];
            b[0] = 12;
            putLe16(b, 2, b.length / 4);
            putLe32(b, 4, w);
            putLe16(b, 8, mask);
            for (int i = 0; i < values.size(); i++) putLe32(b, 12 + i * 4, values.get(i));
            send(b);
        }

        private static byte[] simple(int opcode, int window) {
            byte[] b = new byte[8];
            b[0] = (byte) opcode;
            putLe16(b, 2, 2);
            putLe32(b, 4, window);
            return b;
        }

        /** A request with no reply (errors for it are skipped when they turn up). */
        private void send(byte[] b) throws IOException {
            seq = (seq + 1) & 0xffff;
            out.write(b);
            out.flush();
        }

        /** Sends a request and returns its whole reply, or null if the server answered with an error. */
        private byte[] request(byte[] b) throws IOException {
            send(b);
            int want = seq;
            while (true) {
                byte[] r = readFully(32);
                int type = r[0] & 0x7f;
                if (type == 1) { // reply
                    int more = le32(r, 4) * 4;
                    byte[] full = r;
                    if (more > 0) {
                        full = new byte[32 + more];
                        System.arraycopy(r, 0, full, 0, 32);
                        System.arraycopy(readFully(more), 0, full, 32, more);
                    }
                    if (le16(r, 2) == want) return full;
                    continue; // a reply to something older (shouldn't happen): skip
                }
                if (type == 0) { // error
                    if (le16(r, 2) == want) return null;
                    continue; // for an earlier request without a reply (e.g. a window that's gone)
                }
                if (type == 35) readFully(le32(r, 4) * 4); // GenericEvent carries extra data
                // any other event: not asked for, skip
            }
        }

        private byte[] readFully(int n) throws IOException {
            byte[] b = new byte[n];
            int off = 0;
            while (off < n) {
                int r = in.read(b, off, n - off);
                if (r < 0) throw new IOException("X server closed the connection");
                off += r;
            }
            return b;
        }
    }

    private static int le16(byte[] b, int o) {
        return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8;
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24;
    }

    private static void putLe16(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
    }

    private static void putLe32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }
}
