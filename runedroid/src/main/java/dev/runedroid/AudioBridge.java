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
 */
final class AudioBridge {
    static final int RATE = 48000;
    private static final String TAG = "RuneDroidAudio";

    private final File fifo;
    private volatile boolean running;
    private Thread thread;

    AudioBridge(File fifo) {
        this.fifo = fifo;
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
        thread = new Thread(this::loop, "runedroid-audio");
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
