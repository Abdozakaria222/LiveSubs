package com.abdo.livesubs.core;

import com.abdo.livesubs.speech.LangDetector;
import com.abdo.livesubs.speech.SherpaEngine;
import com.abdo.livesubs.speech.SpeechMeter;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Off-device rehearsal with the real recognizer: plays a 16 kHz mono WAV through the same steps as the app
 * and prints when every sentence would be ready. Run by hand or by CI, not a unit test.
 *
 * usage: Replay model-dir wav [threads] [lid-dir]
 */
public final class Replay {

    public static void main(String[] a) throws Exception {
        short[] pcm = wav(new File(a[1]));
        int threads = a.length > 2 ? Integer.parseInt(a[2]) : 2;
        SentenceTracker tracker = new SentenceTracker();
        double[] spent = {0};
        long[] clock = {0};
        List<Long> lateness = new ArrayList<>();
        double[] conf = {0, 0};
        SherpaEngine e = new SherpaEngine(new File(a[0]), threads, 700, (tok, ms, prob, now, end) -> {
            for (float p : prob) { conf[0] += p; conf[1]++; }
            for (SentenceTracker.Piece p : tracker.update(tok, ms, now, end)) {
                if (!p.closed) continue;
                long wait = clock[0] - p.endMs;
                lateness.add(wait);
                double sum = 0;
                int heard = 0;
                for (int i = 0; i < prob.length && i < ms.length; i++) {
                    if (ms[i] >= p.startMs && ms[i] <= p.endMs) { sum += prob[i]; heard++; }
                }
                String clean = TextTidy.clean(p.text);
                String ready = Idioms.english().lines(clean);
                System.out.printf(Locale.US, "%7.2f-%7.2f  +%4d ms  %5.2f  %s%s%n", p.startMs / 1000.0, p.endMs / 1000.0, wait,
                        heard == 0 ? 0 : sum / heard,
                        ready != null ? "* " : "", ready != null ? clean : Idioms.english().plain(clean));
            }
        });
        System.out.println("decoding step " + e.stepMs() + " ms");
        AudioPrep prep = new AudioPrep(16000, 1);
        for (int i = 0; i < pcm.length; i += 800) {
            int n = Math.min(800, pcm.length - i);
            short[] b = new short[n];
            System.arraycopy(pcm, i, b, 0, n);
            clock[0] = (i + n) / 16;
            long t0 = System.nanoTime();
            e.accept(prep.process(b, n), i / 16);
            spent[0] += (System.nanoTime() - t0) / 1e9;
        }
        lateness.sort(null);
        System.out.printf(Locale.US, "%nrtf %.3f with %d threads, %d sentences, ready after speech: median %d ms, 90%% %d ms, mean token log prob %.2f%n",
                spent[0] / (pcm.length / 16000.0), threads, lateness.size(),
                lateness.isEmpty() ? 0 : lateness.get(lateness.size() / 2),
                lateness.isEmpty() ? 0 : lateness.get(lateness.size() * 9 / 10), conf[0] / Math.max(1, conf[1]));
        e.close();

        if (a.length > 3) {
            LangDetector d = new LangDetector(new File(a[3]), threads);
            SpeechMeter meter = new SpeechMeter(new File(a[3], "vad.onnx"));
            for (int s = 0; s + 8 * 16000 <= pcm.length; s += 8 * 16000) {
                float[] x = new float[8 * 16000];
                for (int i = 0; i < x.length; i++) x[i] = pcm[s + i] / 32768f;
                long t0 = System.nanoTime();
                String l = d.detect(x);
                double took = (System.nanoTime() - t0) / 1e6;
                System.out.printf(Locale.US, "language at %d s: %s (%.0f ms), speech %d of 8000 ms%n", s / 16000, l, took, meter.speechMs(x));
            }
            d.close();
        }
    }

    static short[] wav(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) { in.readFully(b); }
        ByteBuffer d = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int p = 12;
        while (p + 8 <= b.length) {
            int id = d.getInt(p), size = d.getInt(p + 4);
            if (id == 0x61746164) {                     // "data"
                short[] s = new short[Math.min(size, b.length - p - 8) / 2];
                d.position(p + 8);
                d.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s);
                return s;
            }
            p += 8 + size + (size & 1);
        }
        throw new IllegalArgumentException("no data in " + f);
    }
}
