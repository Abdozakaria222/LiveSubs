package com.abdo.livesubs.capture;

import android.content.Context;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.SystemClock;

import com.abdo.livesubs.Journal;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the input that really carries the sound of the channel. What works differs from box to box and
 * even from app to app on the same box, so every candidate is opened for a few seconds until one of them
 * is heard; when it goes silent for long, the search starts again.
 */
public final class SourcePicker implements Runnable {

    public static final int AUTO = 0, DEVICE = 1, ROOT = 2, MIC = 3;

    public interface Listener {
        void pcm(short[] data, int frames, int rate, int channels);
        /** @param round 0 for the first pass through all candidates */
        void trying(String label, int index, int count, int round);
        void found(String label);
        /** One full pass without any sound. */
        void nothing(int round);
        /** There is nothing left to try. */
        void failed(String why);
    }

    private static final int TRY_MS = 3500;
    private static final int LOST_MS = 15_000;          // this long without a sound: look elsewhere

    private final Context ctx;
    private final int mode;
    private final MediaProjection projection;
    private final boolean root;
    private final Listener out;
    private final Thread thread = new Thread(this, "source-picker");
    private volatile boolean running = true;

    private volatile boolean delivering;                // the current source has been accepted
    private volatile long lastSound;
    private volatile int loudBlocks;
    private volatile double loudest;
    private volatile String ended;
    private double threshold;
    // sound heard while a source is still on trial, so that the first words are not lost
    private final List<short[]> held = new ArrayList<>();
    private int heldRate, heldChannels;

    public SourcePicker(Context c, int mode, MediaProjection p, boolean useRoot, Listener l) {
        ctx = c;
        this.mode = mode;
        projection = p;
        root = useRoot;
        out = l;
    }

    public void start() { thread.start(); }

    public void stop() {
        running = false;
        thread.interrupt();
        try { thread.join(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private List<AudioSource> candidates() {
        List<AudioSource> l = new ArrayList<>();
        boolean auto = mode == AUTO;
        if (Build.VERSION.SDK_INT >= 29 && projection != null && (auto || mode == DEVICE)) l.add(new ProjectionSource(projection));
        if (Build.VERSION.SDK_INT >= 29 && root && (auto || mode == ROOT)) {
            l.add(new RootSource(ctx, "mix", "صوت النظام (روت)"));
            l.add(new RootSource(ctx, "1998", "مدخل التيونر (روت)"));       // RADIO_TUNER
            l.add(new RootSource(ctx, "1997", "مرجع الصوت (روت)"));         // ECHO_REFERENCE
        }
        if ((auto || mode == MIC) && MicSource.available(ctx)) l.add(new MicSource(ctx));
        return l;
    }

    @Override public void run() {
        int round = 0;
        String lastError = null;
        while (running) {
            List<AudioSource> all = candidates();
            if (all.isEmpty()) {
                out.failed(lastError);
                return;
            }
            int opened = 0;
            boolean heard = false;
            for (int i = 0; i < all.size() && running; i++) {
                AudioSource s = all.get(i);
                if (mode == AUTO || all.size() > 1) out.trying(s.label(), i + 1, all.size(), round);
                begin(s);
                try {
                    s.start(gate);
                    opened++;
                } catch (Exception e) {
                    lastError = s.label() + ": " + e.getMessage();
                    Journal.add("source " + s.getClass().getSimpleName() + " failed: " + e);
                    s.stop();
                    continue;
                }
                // with a single candidate there is nothing better to switch to: stay with it
                if (waitForSound(all.size() == 1 ? Integer.MAX_VALUE : TRY_MS)) {
                    heard = true;
                    accept(s);
                    waitUntilLost(all.size() == 1);
                }
                s.stop();
                Journal.add("source " + i + " " + s.getClass().getSimpleName() + (heard ? " was in use" : " silent")
                        + ", loudest " + String.format(java.util.Locale.US, "%.4f", loudest)
                        + (ended == null ? "" : ", ended: " + ended));
                if (heard) break;                       // start over with the best candidate
            }
            if (!running) return;
            if (heard) { round = 0; continue; }
            if (opened == 0) {
                out.failed(lastError);
                return;
            }
            out.nothing(round++);
            pause(400);
        }
    }

    private void begin(AudioSource s) {
        synchronized (held) { held.clear(); }
        delivering = false;
        ended = null;
        loudBlocks = 0;
        loudest = 0;
        threshold = s.threshold();
        lastSound = SystemClock.elapsedRealtime();
    }

    private boolean waitForSound(int ms) {
        long until = SystemClock.elapsedRealtime() + ms;
        while (running && ended == null) {
            if (loudBlocks >= 6) return true;           // 0.3 s in total: not just a click
            if (SystemClock.elapsedRealtime() > until) return false;
            pause(60);
        }
        return false;
    }

    private void accept(AudioSource s) {
        out.found(s.label());
        synchronized (held) {
            for (short[] b : held) out.pcm(b, b.length / heldChannels, heldRate, heldChannels);
            held.clear();
            delivering = true;
        }
        lastSound = SystemClock.elapsedRealtime();
    }

    private void waitUntilLost(boolean only) {
        while (running && ended == null) {
            if (!only && SystemClock.elapsedRealtime() - lastSound > LOST_MS) return;
            pause(250);
        }
    }

    private final AudioSource.Out gate = new AudioSource.Out() {
        @Override public void pcm(short[] d, int frames, int rate, int ch) {
            double level = rms(d, frames * ch);
            if (level > loudest) loudest = level;
            boolean loud = level > threshold;
            if (loud) { loudBlocks++; lastSound = SystemClock.elapsedRealtime(); }
            synchronized (held) {
                if (!delivering) {
                    heldRate = rate;
                    heldChannels = ch;
                    held.add(java.util.Arrays.copyOf(d, frames * ch));
                    if (held.size() > 40) held.remove(0);           // two seconds
                    return;
                }
            }
            out.pcm(d, frames, rate, ch);
        }
        @Override public void ended(String why) { ended = why == null ? "ended" : why; }
    };

    static double rms(short[] d, int n) {
        double e = 0;
        for (int i = 0; i < n; i++) e += (double) d[i] * d[i];
        return n == 0 ? 0 : Math.sqrt(e / n) / 32768;
    }

    private static void pause(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
