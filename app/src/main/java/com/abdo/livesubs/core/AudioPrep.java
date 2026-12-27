package com.abdo.livesubs.core;

/**
 * Brings any PCM the box delivers (44.1 or 48 kHz, stereo or surround) to 16 kHz mono floats at an even
 * loudness. Keeps state between calls so there are no clicks at block borders.
 */
public final class AudioPrep {

    public static final int OUT_RATE = 16000;
    private static final int HALF = 24;             // filter half length in output-spaced zero crossings * 2

    private final int channels;
    private final int step, phases;                 // out sample k is at input position k*step/phases
    private final float[][] bank;
    private final int taps;
    private float[] hist;                           // last input samples (mono)
    private int histLen;
    private long phase;                             // position inside hist, in 1/phases of an input sample

    private float gain = 1f;
    private float dcX, dcY;
    private double level;                           // smoothed loudness of the last block, 0..1

    public AudioPrep(int inRate, int channels) {
        this.channels = channels;
        int g = gcd(inRate, OUT_RATE);
        step = inRate / g;
        phases = OUT_RATE / g;
        double cutoff = 0.5 * Math.min(1.0, (double) OUT_RATE / inRate) * 0.94;    // in cycles per input sample
        int half = inRate <= OUT_RATE ? 16 : (int) Math.ceil(HALF * (double) inRate / OUT_RATE / 2);
        taps = half * 2;
        bank = new float[phases][taps];
        for (int p = 0; p < phases; p++) {
            double sum = 0;
            for (int i = 0; i < taps; i++) {
                double x = i - half + 1 - (double) p / phases;
                double sinc = x == 0 ? 2 * cutoff : Math.sin(2 * Math.PI * cutoff * x) / (Math.PI * x);
                double w = 0.5 + 0.5 * Math.cos(Math.PI * x / half);
                double v = Math.abs(x) >= half ? 0 : sinc * w;
                bank[p][i] = (float) v;
                sum += v;
            }
            for (int i = 0; i < taps; i++) bank[p][i] = (float) (bank[p][i] / sum);
        }
        hist = new float[taps + 8192];
        histLen = half - 1;                         // start with silence so the first sample lines up
    }

    /** Converts {@code frames} interleaved 16-bit frames. */
    public float[] process(short[] in, int frames) {
        need(frames);
        for (int f = 0; f < frames; f++) {
            int s = 0, o = f * channels;
            if (channels == 1) s = in[o];
            else if (channels == 2) s = (in[o] + in[o + 1]) / 2;
            else {
                // surround: dialogue sits in the centre channel (L R C LFE Ls Rs)
                s = channels >= 6 ? (in[o] + in[o + 1] + in[o + 2] * 4) / 6 : (in[o] + in[o + 1]) / 2;
            }
            hist[histLen++] = s / 32768f;
        }
        return drain();
    }

    /** Converts mono floats, for sources that already deliver them. */
    public float[] processMono(float[] in, int n) {
        need(n);
        System.arraycopy(in, 0, hist, histLen, n);
        histLen += n;
        return drain();
    }

    private void need(int frames) {
        if (histLen + frames > hist.length) {
            float[] h = new float[histLen + frames + 8192];
            System.arraycopy(hist, 0, h, 0, histLen);
            hist = h;
        }
    }

    private float[] drain() {
        long avail = (long) (histLen - taps) * phases;
        int n = avail < phase ? 0 : (int) ((avail - phase) / step) + 1;
        float[] out = new float[Math.max(0, n)];
        for (int k = 0; k < out.length; k++) {
            int base = (int) (phase / phases);
            float[] h = bank[(int) (phase % phases)];
            float acc = 0;
            for (int i = 0; i < taps; i++) acc += hist[base + i] * h[i];
            out[k] = acc;
            phase += step;
        }
        int drop = (int) Math.min(phase / phases, histLen);
        System.arraycopy(hist, drop, hist, 0, histLen - drop);
        histLen -= drop;
        phase -= (long) drop * phases;
        loudness(out);
        return out;
    }

    /** Removes DC and evens out the volume: a quiet scene is lifted slowly, never the silence itself. */
    private void loudness(float[] x) {
        if (x.length == 0) return;
        double e = 0;
        for (int i = 0; i < x.length; i++) {
            float y = x[i] - dcX + 0.995f * dcY;
            dcX = x[i];
            dcY = y;
            x[i] = y;
            e += y * y;
        }
        double rms = Math.sqrt(e / x.length);
        level = rms;
        if (rms > 0.0015) {
            double want = Math.max(0.25, Math.min(9, 0.075 / rms));
            double ms = x.length * 1000.0 / OUT_RATE;
            double k = 1 - Math.exp(-ms / (want < gain ? 180 : 1600));
            gain += (float) ((want - gain) * k);
        }
        for (int i = 0; i < x.length; i++) {
            float v = x[i] * gain;
            x[i] = v > 0.98f ? 0.98f : v < -0.98f ? -0.98f : v;
        }
    }

    /** Loudness of the last block before levelling, 0..1. */
    public double level() { return level; }

    private static int gcd(int a, int b) { return b == 0 ? a : gcd(b, a % b); }
}
