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
    /** Clients running (bit 1 = client 1, bit 2 = client 2) and those still starting. */
    static volatile int running, starting;
    /** Both clients on screen side by side (not "only the one you're using"). */
    static volatile boolean split;
    /** Two clients go side by side (1) or one above the other (0); -1 = by the screen's shape. */
    static volatile int sideBySide = -1;
    /** A client couldn't go as small as its share of the screen (RuneLite's minimum size). */
    static volatile boolean tooSmall;
    /** solo was turned on by RuneDroid because they didn't fit (not by you): undone when the window grows. */
    static volatile boolean autoSolo;
    /** Forget which clients refused to shrink, so both are asked to fit again (the window changed). */
    static volatile boolean refit;
    /** Where each client is, as fractions of the screen {x, y, w, h}; [1] and [2], null = not shown. */
    static volatile float[][] rects = new float[3][];
    /**
     * Each client's window and, inside it, its game area (the game's own canvas, without RuneLite's
     * side panel), as fractions of the screen: {x, y, width, height}, or null if not known. Read
     * with one client too (see start), for the interface zones.
     */
    static volatile float[][] frames = new float[3][], games = new float[3][];
    /** Two clients mode: windows are placed and the keyboard follows the cursor. Otherwise it only measures. */
    private static volatile boolean placing;
    private static volatile boolean started;
    /** The X screen's size in pixels (0 = not known yet). */
    static volatile int screenW, screenH;
    /** Called (on the tiler's thread) when any of the above changes. */
    static volatile Runnable onChange;
    /** Writes a line into the session log (Share log), for keyboard-focus problems. */
    static volatile java.util.function.Consumer<String> log;
    private static int lastRawFocus = -1;

    private static void note(String line) {
        java.util.function.Consumer<String> l = log;
        if (l != null) l.accept(line);
    }
    /** Called (on the tiler's thread) when a client closed without being asked to (crashed). */
    static volatile java.util.function.IntConsumer onClientLost;
    /** Clients you closed from quick settings (so their closing isn't reported as a crash). */
    private static final boolean[] closeAsked = new boolean[3];

    /** A touch just picked this client: it gets the keyboard even if the cursor isn't there yet. */
    private static volatile int picked;
    private static volatile long pickedAt;

    /** Window id → client number, from which client was starting when the window showed up
     *  (the clients start one at a time); kept across reconnects. */
    private static final java.util.Map<Integer, Integer> numbers = new java.util.HashMap<>();

    private static ScheduledExecutorService timer;
    private static Conn conn;
    private static File socket, tmp;

    private XTiler() {}

    /** place: two clients mode (place the windows, move the keyboard); false: only measure. */
    static synchronized void start(File socket, boolean place) {
        stop();
        placing = place;
        frames = new float[3][];
        games = new float[3][];
        synchronized (numbers) { numbers.clear(); }
        closeAsked[1] = closeAsked[2] = false;
        lastRawFocus = -1;
        focusedClient = 0;
        running = starting = 0;
        split = false;
        tooSmall = false;
        rects = new float[3][];
        XTiler.socket = socket;
        tmp = socket.getParentFile().getParentFile(); // <rootfs>/tmp/.X11-unix/X0
        active = place;
        started = true;
        timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleWithFixedDelay(XTiler::tick, 1, 400, TimeUnit.MILLISECONDS);
    }

    /** Run the tiler again soon (a touch just picked the other client). */
    static synchronized void poke() {
        if (timer != null) timer.schedule(XTiler::tick, 80, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------ which clients run

    /** The clients you want running ("1", "2", "12"); start-runelite.sh starts / closes them to match. */
    static String wanted() {
        File t = tmp;
        if (t == null) return "";
        try {
            byte[] b = java.nio.file.Files.readAllBytes(new File(t, "rd-clients-want").toPath());
            return new String(b, StandardCharsets.US_ASCII).replaceAll("[^12]", "");
        } catch (IOException e) {
            return "";
        }
    }

    static void setWanted(String clients) {
        File t = tmp;
        if (t == null) return;
        for (int n = 1; n <= 2; n++) closeAsked[n] = !clients.contains(String.valueOf(n));
        File f = new File(t, "rd-clients-want"), part = new File(t, "rd-clients-want.part");
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(part)) {
            o.write((clients + "\n").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            Log.w(TAG, "can't write " + f, e);
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        part.renameTo(f);
    }

    /** The UI scale each running client started with (start-runelite.sh writes rd-uiscale-N), 0 = unknown. */
    static final float[] clientScale = new float[3];

    /** The biggest UI scale among the running clients, or 0 if none is known. */
    static float biggestClientScale() {
        float m = 0;
        for (int n = 1; n <= 2; n++) if ((running & 1 << n) != 0) m = Math.max(m, clientScale[n]);
        return m;
    }

    /** The UI scale client n started with (start-runelite.sh writes it), 0 if not known. */
    private static float readScale(int n) {
        File t = tmp;
        if (t == null) return 0;
        try {
            return Float.parseFloat(new String(java.nio.file.Files.readAllBytes(
                    new File(t, "rd-uiscale-" + n).toPath())).trim());
        } catch (IOException | NumberFormatException e) {
            return 0; // not written (yet)
        }
    }

    /** Reads what start-runelite.sh reports: "12", "1s2" ("s" = that one is still starting). */
    private static boolean readRunning() {
        int run = 0, st = 0;
        try {
            byte[] b = java.nio.file.Files.readAllBytes(new File(tmp, "rd-clients-running").toPath());
            int last = 0;
            for (byte c : b) {
                if (c == '1' || c == '2') { last = c - '0'; run |= 1 << last; }
                else if (c == 's' && last != 0) st |= 1 << last;
            }
        } catch (IOException ignored) {
            // not written yet
        }
        for (int n = 1; n <= 2; n++)
            clientScale[n] = (run & 1 << n) != 0 ? readScale(n) : 0;
        boolean changed = run != running || st != starting;
        int gone = running & ~run;
        running = run;
        starting = st;
        for (int n = 1; n <= 2; n++) {
            if ((gone & 1 << n) != 0 && !closeAsked[n]) {
                java.util.function.IntConsumer c = onClientLost;
                if (c != null) c.accept(n);
            }
        }
        return changed;
    }

    /**
     * Two clients side by side, touch-to-click mode: a touch on the client you're not using only
     * picks it (the cursor goes there, the keyboard follows), so you don't click by accident.
     * x, y: fractions of the game screen.
     */
    static boolean pickOnly(float x, float y) {
        if (!active || !split) return false;
        float[][] r = rects;
        int n = 0;
        for (int i = 1; i <= 2; i++)
            if (r[i] != null && x >= r[i][0] && x < r[i][0] + r[i][2] && y >= r[i][1] && y < r[i][1] + r[i][3]) n = i;
        if (n == 0 || n == focusedClient) return false;
        focusedClient = n; // the next touch goes through, even before the tiler has caught up
        picked = n;
        pickedAt = android.os.SystemClock.uptimeMillis();
        Runnable c = onChange;
        if (c != null) c.run();
        poke();
        return true;
    }

    static synchronized void stop() {
        active = false;
        started = false;
        frames = new float[3][];
        games = new float[3][];
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
        // The timer thread owns the connection; closing it here is safe (it only reads/writes).
        Conn c = conn;
        conn = null;
        if (c != null) c.close();
    }

    private static void tick() {
        try {
            if (conn == null) {
                File sock = socket;
                if (!started || sock == null || !sock.exists()) return;
                conn = Conn.open(sock);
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
        private int netWmName, wmProtocols, wmTakeFocus;
        /** The screen size this tick, and the last size asked of each window. */
        private int screenW, screenH;
        private final java.util.Map<Integer, int[]> askedSize = new java.util.HashMap<>();
        /** How many ticks in a row a window has come back bigger than asked. */
        private final java.util.Map<Integer, Integer> regrown = new java.util.HashMap<>();
        /** The last window asked to take the keyboard, and when (so it isn't asked every tick). */
        private int asked;
        private long askedAt;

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
                c.wmProtocols = c.internAtom("WM_PROTOCOLS");
                c.wmTakeFocus = c.internAtom("WM_TAKE_FOCUS");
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
            screenW = sw;
            screenH = sh;
            XTiler.screenW = sw;
            XTiler.screenH = sh;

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
            if (!placing) { // one client: only where its game area is
                float sc = readScale(1);
                boolean rescaled = sc != clientScale[1];
                clientScale[1] = sc;
                float[][] f = new float[3][], gm = new float[3][];
                if (!clients.isEmpty()) {
                    int w = clients.get(0);
                    int[] g = geometry(w);
                    if (g != null) {
                        f[1] = frac(g, sw, sh);
                        gm[1] = frac(gameCanvas(w, g), sw, sh);
                    }
                }
                boolean moved = rescaled || !sameRects(f, frames) || !sameRects(gm, games);
                if (!sameRects(gm, games)) noteGame(1, gm[1], f[1]);
                if (moved) { // new arrays only when something changed (the overlay compares them)
                    frames = f;
                    games = gm;
                }
                Runnable c = onChange;
                if (moved && c != null) c.run();
                return;
            }
            if (refit) {
                refit = false;
                regrown.clear();
                askedSize.clear();
            }
            boolean changed = readRunning();
            synchronized (numbers) {
                numbers.keySet().retainAll(clients);
                Collections.sort(clients);
                for (int w : clients)
                    if (!numbers.containsKey(w)) numbers.put(w, newcomer());
                clients.sort((x, y) -> Integer.compare(numbers.get(x), numbers.get(y)));
            }
            if (swapped) Collections.reverse(clients);

            int rawFocus = focus();
            int focusTop = topLevel(rawFocus);
            if (rawFocus != lastRawFocus) {
                lastRawFocus = rawFocus;
                note("keyboard on " + describe(focusTop, rawFocus));
            }
            // Where each one really is (a client that can't go as small as its half keeps its own
            // size), as fractions of the screen: for the frame and for picking by touch.
            float[][] r = new float[3][];
            if (clients.size() == 1) {
                r[number(clients.get(0))] = frac(place(clients.get(0), 0, 0, sw, sh, -1), sw, sh);
            } else if (clients.size() >= 2) {
                int a = clients.get(0), b = clients.get(1);
                // Side by side or one above the other: whichever RuneLite fits better in (worked out
                // with the render resolution, see Settings.applyRenderScaleFor).
                int dir = sideBySide;
                boolean side = dir < 0 ? sw >= sh : dir == 1;
                if (solo) {
                    int shown = focusTop == b ? b : a;
                    r[number(shown)] = frac(place(shown, 0, 0, sw, sh, 0), sw, sh);   // on top
                    place(shown == a ? b : a, 0, 0, sw, sh, 1);                       // behind
                } else if (side) {
                    r[number(a)] = frac(place(a, 0, 0, sw / 2, sh, -1), sw, sh);
                    r[number(b)] = frac(place(b, sw / 2, 0, sw - sw / 2, sh, -1), sw, sh);
                } else {
                    r[number(a)] = frac(place(a, 0, 0, sw, sh / 2, -1), sw, sh);
                    r[number(b)] = frac(place(b, 0, sh / 2, sw, sh - sh / 2, -1), sw, sh);
                }
            }
            boolean nowSplit = clients.size() >= 2 && !solo;
            if (nowSplit != split || !sameRects(r, rects)) changed = true;
            split = nowSplit;
            rects = r;
            // Each one's game area, for the interface zones.
            float[][] gm = new float[3][];
            for (int w : clients) {
                int n = number(w);
                int[] g = n >= 1 && n <= 2 ? geometry(w) : null;
                if (g != null) gm[n] = frac(gameCanvas(w, g), sw, sh);
            }
            if (!sameRects(gm, games)) {
                for (int n = 1; n <= 2; n++)
                    if (!java.util.Arrays.equals(gm[n], games[n]) && r[n] != null) noteGame(n, gm[n], r[n]);
                changed = true;
                games = gm;
            }
            if (!sameRects(r, frames)) frames = r;

            // Keyboard follows the cursor (it stays where you last tapped), like a window manager.
            // Left alone while the game is off screen (battery saver) or a dialog has the focus.
            int focused = focusTop;
            if (gameVisible) {
                int under = pointerChild();
                // Just picked by a touch: that one, until the cursor has arrived there.
                int pick = picked != 0 && android.os.SystemClock.uptimeMillis() - pickedAt < 1500 ? windowOf(picked, clients) : 0;
                if (pick == 0 || under == pick) picked = 0;
                int target = pick != 0 ? pick : under;
                boolean focusOnClient = clients.contains(focusTop);
                boolean noFocus = focusTop == 0 || focusTop == 1; // None / PointerRoot
                if (clients.contains(target) && (focusOnClient || noFocus) && focusTop != target) {
                    giveFocus(target);
                    focused = target;
                    if (solo) place(target, 0, 0, sw, sh, 0);
                }
            }
            Integer n;
            synchronized (numbers) { n = numbers.get(focused); }
            if (n != null && n != focusedClient) {
                focusedClient = n; // also where the sound goes when it follows you
                changed = true;
            }
            if (clients.size() == 1 && focusedClient != number(clients.get(0))) {
                focusedClient = number(clients.get(0)); // the only one on screen
                changed = true;
            }
            Runnable c = onChange;
            if (changed && c != null) c.run();
        }

        private int windowOf(int number, List<Integer> clients) {
            synchronized (numbers) {
                for (int w : clients)
                    if (Integer.valueOf(number).equals(numbers.get(w))) return w;
            }
            return 0;
        }

        private int number(int w) {
            synchronized (numbers) {
                Integer n = numbers.get(w);
                return n == null ? 1 : n;
            }
        }

        /** The number for a game window that just showed up: the running client that has no window
         *  yet (the clients start one at a time, so it's the one starting). */
        private int newcomer() {
            int free = 0;
            for (int n = 1; n <= 2; n++)
                if ((running & 1 << n) != 0 && !numbers.containsValue(n)) {
                    if ((starting & 1 << n) != 0) return n;
                    if (free == 0) free = n;
                }
            if (free != 0) return free;
            return numbers.containsValue(1) ? 2 : 1; // not reported yet: first come, first numbered
        }

        /** Moves/resizes a window if it isn't there yet; stack: 0 = on top, 1 = to the bottom, -1 = leave. */
        /**
         * Puts a window at (x, y) with that size. A game window that grows by itself (opening
         * RuneLite's side panel) is put back to its size, and RuneLite fits the panel inside. One
         * that keeps growing back (RuneLite's minimum size is bigger than its share) is left at its
         * own size after a few tries and only moved so it stays on screen; asking again every tick
         * made it jump. Returns {x, y, width, height} where it is.
         */
        private int[] place(int w, int x, int y, int width, int height, int stack) throws IOException {
            int[] g = geometry(w);
            if (g == null) return null;
            int[] want = {x, y, width, height};
            int[] before = askedSize.put(w, want);
            boolean bigger = before != null && java.util.Arrays.equals(before, want)
                    && (g[2] > width || g[3] > height);
            int times = bigger ? regrown.merge(w, 1, Integer::sum) : 0;
            if (!bigger) regrown.remove(w);
            boolean refused = times > 3;
            if (refused) {
                tooSmall = true;
                width = Math.max(width, g[2]);
                height = Math.max(height, g[3]);
                x = Math.max(0, Math.min(x, screenW - width));
                y = Math.max(0, Math.min(y, screenH - height));
                if (g[0] != x || g[1] != y) configure(w, x, y, -1, -1, stack);
                else if (stack >= 0) configure(w, -1, -1, -1, -1, stack);
                return new int[]{x, y, g[2], g[3]};
            }
            boolean moved = g[0] != x || g[1] != y || g[2] != width || g[3] != height || g[4] != 0;
            if (moved && stack >= 0) configure(w, x, y, width, height, stack);
            else if (moved) configure(w, x, y, width, height, -1);
            else if (stack >= 0) configure(w, -1, -1, -1, -1, stack);
            return new int[]{x, y, width, height};
        }

        private static float[] frac(int[] p, int sw, int sh) {
            if (p == null || sw <= 0 || sh <= 0) return null;
            return new float[]{p[0] / (float) sw, p[1] / (float) sh, p[2] / (float) sw, p[3] / (float) sh};
        }

        /**
         * Where the game itself draws inside a RuneLite window, {x, y, width, height} in screen
         * pixels, or null. Java gives the game's canvas an X window of its own, while RuneLite's
         * side panel and its icon strip are drawn into the frame; so it's the deepest big window
         * in there (big: at least 40% of the frame's width and half its height, which leaves out
         * Java's tiny focus window). Only window sizes are read, nothing of what's drawn.
         * frame: the RuneLite window's own geometry (it's a child of the root, so x/y are on screen).
         */
        private int[] gameCanvas(int top, int[] frame) throws IOException {
            int[] best = null;
            int bestDepth = 0;
            List<int[]> level = new ArrayList<>();
            level.add(new int[]{top, frame[0] + frame[4], frame[1] + frame[4]}); // window, its inside on screen
            for (int depth = 1; depth <= 4 && !level.isEmpty(); depth++) {
                List<int[]> next = new ArrayList<>();
                for (int[] parent : level) {
                    for (int c : children(parent[0])) {
                        int[] attr = attributes(c);
                        if (attr == null || attr[0] != 2) continue; // not viewable
                        int[] g = geometry(c);
                        if (g == null) continue;
                        int x = parent[1] + g[0] + g[4], y = parent[2] + g[1] + g[4];
                        next.add(new int[]{c, x, y});
                        if (g[2] < frame[2] * 0.4f || g[3] < frame[3] * 0.5f) continue;
                        if (depth > bestDepth || (depth == bestDepth && best != null
                                && (long) g[2] * g[3] > (long) best[2] * best[3])) {
                            best = new int[]{x, y, g[2], g[3]};
                            bestDepth = depth;
                        }
                    }
                }
                level = next;
            }
            // Right after a rotation or resize the window has its new size a moment before the
            // game's own window does: a game area that doesn't fit in the window is from before,
            // so it's left unknown until it settles (zones don't jump to the old picture).
            if (best != null && (best[0] < frame[0] - 2 || best[1] < frame[1] - 2
                    || best[0] + best[2] > frame[0] + frame[2] + frame[4] * 2 + 2
                    || best[1] + best[3] > frame[1] + frame[3] + frame[4] * 2 + 2))
                return null;
            return best;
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

        /**
         * Hands the keyboard to a game window, the way a window manager does. Java windows use the
         * "globally active" focus model: they ignore focus set straight onto them (they don't even
         * listen for it) and move the keyboard to their own hidden focus window when asked with a
         * WM_TAKE_FOCUS message. Setting the focus directly only took it away from the other client,
         * so neither one got keys.
         */
        private void giveFocus(int w) throws IOException {
            long now = android.os.SystemClock.uptimeMillis();
            if (w == asked && now - askedAt < 1500) return; // asked a moment ago: give it time
            asked = w;
            askedAt = now;
            if (wmProtocols != 0 && wmTakeFocus != 0 && takesFocus(w)) {
                sendTakeFocus(w);
                note("asked " + describe(w, w) + " to take the keyboard");
            } else {
                setInputFocus(w);
                note("gave the keyboard to " + describe(w, w));
            }
        }

        /** Whether the window lists WM_TAKE_FOCUS in its WM_PROTOCOLS. */
        private boolean takesFocus(int w) throws IOException {
            byte[] v = property(w, wmProtocols, 16);
            if (v == null) return false;
            for (int i = 0; i + 4 <= v.length; i += 4)
                if (le32(v, i) == wmTakeFocus) return true;
            return false;
        }

        /** SendEvent: a ClientMessage WM_PROTOCOLS / WM_TAKE_FOCUS to the window's own program. */
        private void sendTakeFocus(int w) throws IOException {
            byte[] b = new byte[44];
            b[0] = 25;              // SendEvent
            b[1] = 0;               // don't propagate
            putLe16(b, 2, 11);
            putLe32(b, 4, w);       // destination
            putLe32(b, 8, 0);       // no event mask: goes to the client that made the window
            b[12] = 33;             // ClientMessage
            b[13] = 32;             // format: 32-bit data
            putLe32(b, 16, w);
            putLe32(b, 20, wmProtocols);
            putLe32(b, 24, wmTakeFocus);
            putLe32(b, 28, 0);      // timestamp: CurrentTime
            send(b);
        }

        /** "client 2 (window 0x…)" for the log. */
        private String describe(int top, int raw) {
            Integer n;
            synchronized (numbers) { n = numbers.get(top); }
            String where = raw == 0 ? "nothing" : raw == 1 ? "the window under the cursor"
                    : "window 0x" + Integer.toHexString(raw);
            return n != null ? "client " + n + " (" + where + ")" : where;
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

    /** Session log: where client n's game area is in its window (from the window sizes alone), for the zones. */
    private static void noteGame(int n, float[] game, float[] frame) {
        java.util.function.Consumer<String> l = log;
        if (l == null) return;
        int sw = screenW, sh = screenH;
        if (game == null || frame == null) return; // settling after a resize, or the game's window isn't up yet
        float sc = clientScale[n];
        l.accept(String.format(java.util.Locale.ROOT,
                "client %d: game area %dx%d in a %dx%d window, UI scale %s: zones %s",
                n, Math.round(game[2] * sw), Math.round(game[3] * sh), Math.round(frame[2] * sw), Math.round(frame[3] * sh),
                sc > 0 ? String.valueOf(sc) : "not known", sc > 0 ? "follow the game" : "stay where they're put"));
    }

    private static boolean sameRects(float[][] a, float[][] b) {
        for (int i = 1; i <= 2; i++)
            if (!java.util.Arrays.equals(a[i], b[i])) return false;
        return true;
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
