package dev.runedroid;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Game sound: inside the environment ALSA's "file" plugin writes raw 48 kHz stereo 16-bit PCM
 * into a named pipe (see start-runelite.sh); this reads the pipe and plays it with AudioTrack.
 * The pipe also paces Java's audio: if we're not reading, it waits instead of racing ahead.
 *
 * With two clients each has its own pipe and its own AudioTrack (Android mixes them). Which ones
 * you hear (quick settings → Sound) is just the track's volume, so it switches instantly and the
 * game never notices: a muted client keeps playing into its pipe at normal speed.
 */
final class AudioBridge {
    static final int RATE = 48000;
    private static final String TAG = "RuneDroidAudio";

    /** What you hear: "follow" (the client you're using), "1", "2", "both" or "off". */
    static volatile String from = Settings.SOUND_FOLLOW;
    /** Game volume per client (0..1), quick settings → Sound. */
    private static final float[] volume = {1f, 1f, 1f};

    static void setVolume(int client, float v) {
        if (client >= 1 && client <= 2) volume[client] = Math.max(0f, Math.min(1f, v));
    }

    private final File fifo;
    private final int client;
    private volatile boolean running;
    private Thread thread;

    AudioBridge(File fifo, int client) {
        this.fifo = fifo;
        this.client = client;
    }

    /** Should client 1 or 2 be heard right now. */
    static boolean audible(int client) {
        String f = from;
        if (Settings.SOUND_OFF.equals(f)) return false;
        if (!XTiler.active) return client == 1; // one client: on or off
        switch (f) {
            case Settings.SOUND_BOTH: return true;
            case "1": return client == 1;
            case "2": return client == 2;
            default: {
                int using = XTiler.focusedClient;
                return client == (using == 0 ? 1 : using);
            }
        }
    }

    void start() throws IOException {
        //noinspection ResultOfMethodCallIgnored
        fifo.delete();
        try {
            Os.mkfifo(fifo.getAbsolutePath(), 0600);
        } catch (Exception e) {
            throw new IOException("mkfifo " + fifo + ": " + e);
        }
        running = true;
        thread = new Thread(this::loop, "runedroid-audio-" + client);
        thread.start();
    }

    private void loop() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(Math.max(min * 2, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build();
        track.play();
        float level = audible(client) ? volume[client] : 0f;
        track.setVolume(level);
        byte[] buf = new byte[4096];
        try {
            while (running) {
                // Opening blocks until the game opens its end; EOF = game closed its audio device.
                try (InputStream in = new FileInputStream(fifo)) {
                    // AudioTrack only takes whole frames (4 bytes); keep a split frame's start for the next read.
                    int have = 0, n;
                    while (running && (n = in.read(buf, have, buf.length - have)) > 0) {
                        have += n;
                        int whole = have & ~3;
                        float now = audible(client) ? volume[client] : 0f;
                        if (now != level) {
                            level = now;
                            track.setVolume(level); // muted is still written: keeps the game's pace
                        }
                        if (whole > 0) track.write(buf, 0, whole);
                        if (have > whole) System.arraycopy(buf, whole, buf, 0, have - whole);
                        have -= whole;
                    }
                } catch (IOException e) {
                    if (running) Log.w(TAG, "audio pipe", e);
                    sleep();
                }
            }
        } finally {
            track.stop();
            track.release();
        }
    }

    void stop() {
        running = false;
        // Unblock a reader stuck in open() by briefly opening the write end ourselves.
        try {
            FileDescriptor fd = Os.open(fifo.getAbsolutePath(), OsConstants.O_WRONLY | OsConstants.O_NONBLOCK, 0);
            Os.close(fd);
        } catch (Exception ignored) {}
        if (thread != null) thread.interrupt();
    }

    private static void sleep() {
        try { Thread.sleep(200); } catch (InterruptedException ignored) {}
    }
}
