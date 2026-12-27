package com.abdo.livesubs.speech;

import com.k2fsa.sherpa.onnx.EndpointConfig;
import com.k2fsa.sherpa.onnx.EndpointRule;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KaldiModelConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;

/** Streaming recognition with sherpa-onnx. Runs completely on the device. */
public final class SherpaEngine implements SpeechEngine {

    private static final int RATE = 16000;

    private final OnlineRecognizer rec;
    private final Listener listener;
    private final int shiftMs;              // audio covered by one decoding step
    private OnlineStream stream;

    private long decodedMs;                 // audio decoded in this stream
    private long segmentMs;                 // decodedMs when the current segment began
    private long fedMs;                     // audio handed over in this stream
    private long offsetMs;                  // audio clock minus stream clock
    private int fedRemainder;
    private int lastTokens = -1;
    private long lastReport;

    /**
     * @param dir     folder with encoder/decoder/joiner/tokens, or an exported Vosk folder
     * @param threads CPU threads for the network
     * @param pauseMs silence after speech that ends a segment
     */
    public SherpaEngine(File dir, int threads, int pauseMs, Listener listener) {
        this.listener = listener;
        rec = new OnlineRecognizer(config(dir, threads, pauseMs));
        stream = rec.createStream();
        shiftMs = measureShift();
        stream.release();
        stream = rec.createStream();
    }

    public static OnlineRecognizerConfig config(File dir, int threads, int pauseMs) {
        OnlineModelConfig.Builder m = OnlineModelConfig.builder()
                .setNumThreads(threads)
                .setDebug(false);
        File enc = find(dir, "encoder");
        if (enc != null) {
            m.setTransducer(OnlineTransducerModelConfig.builder()
                            .setEncoder(enc.getPath())
                            .setDecoder(find(dir, "decoder").getPath())
                            .setJoiner(find(dir, "joiner").getPath())
                            .build())
                    .setTokens(new File(dir, "tokens.txt").getPath());
        } else {
            m.setKaldi(KaldiModelConfig.builder().setModelDir(dir.getPath()).build());
        }
        return OnlineRecognizerConfig.builder()
                .setFeatureConfig(FeatureConfig.builder().setSampleRate(RATE).setFeatureDim(80).build())
                .setOnlineModelConfig(m.build())
                .setDecodingMethod("greedy_search")     // never takes a word back, so text can be shown at once
                .setEnableEndpoint(true)
                .setEndpointConfig(EndpointConfig.builder()
                        .setRule1(rule(false, 2.4f, 0))
                        .setRule2(rule(true, pauseMs / 1000f, 0))
                        .setRule3(rule(false, 0, 25))
                        .build())
                .build();
    }

    private static EndpointRule rule(boolean speech, float silence, float length) {
        return EndpointRule.builder().setMustContainNonSilence(speech)
                .setMinTrailingSilence(silence).setMinUtteranceLength(length).build();
    }

    /** encoder.int8.onnx, encoder-epoch-99-avg-1.int8.onnx, encoder.onnx ... the int8 file wins. */
    static File find(File dir, String part) {
        File[] all = dir.listFiles();
        File best = null;
        if (all != null) {
            for (File f : all) {
                String n = f.getName();
                if (!n.startsWith(part) || !n.endsWith(".onnx")) continue;
                if (best == null || n.contains("int8")) best = f;
            }
        }
        return best;
    }

    /** Feeds a little silence to learn how much audio every decoding step covers. */
    private int measureShift() {
        float[] ten = new float[RATE / 100];
        int first = -1, ms = 0;
        for (int steps = 0; ms < 12_000; ms += 10) {
            stream.acceptWaveform(ten, RATE);
            while (rec.isReady(stream)) {
                rec.decode(stream);
                if (++steps == 1) first = ms;
                else if (steps == 3) return Math.max(10, (ms - first) / 2);
            }
        }
        return 320;
    }

    public int stepMs() { return shiftMs; }

    @Override public void accept(float[] samples, long startMs) {
        if (samples.length == 0) return;
        offsetMs = startMs - fedMs;
        stream.acceptWaveform(samples, RATE);
        int total = samples.length + fedRemainder;
        fedMs += total / (RATE / 1000);
        fedRemainder = total % (RATE / 1000);

        boolean decoded = false;
        while (rec.isReady(stream)) {
            rec.decode(stream);
            decodedMs += shiftMs;
            decoded = true;
        }
        // report when something new was decoded, and now and then so that a finished sentence can settle
        if (!decoded && fedMs - lastReport < 100) return;
        lastReport = fedMs;

        OnlineRecognizerResult r = rec.getResult(stream);
        boolean end = decoded && rec.isEndpoint(stream);
        String[] tok = r.getTokens();
        if (tok.length > 0) {
            float[] ts = r.getTimestamps();
            long base = offsetMs + segmentMs;
            long now = offsetMs + Math.max(decodedMs, fedMs - 2L * shiftMs);
            long[] ms = new long[tok.length];
            for (int i = 0; i < ms.length; i++) ms[i] = base + (i < ts.length ? (long) (ts[i] * 1000) : 0);
            listener.onText(readable(tok), ms, r.getYsProbs(), Math.max(now, ms[ms.length - 1]), end);
        }
        if (end) {
            rec.reset(stream);
            segmentMs = decodedMs;
        }
    }

    /** Models with a byte vocabulary spell rare letters as {@code <0xC3><0xA9>}: put them together again. */
    static String[] readable(String[] tok) {
        boolean bytes = false;
        for (String t : tok) if (t.startsWith("<0x")) { bytes = true; break; }
        if (!bytes) return tok;
        String[] out = new String[tok.length];
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < tok.length; i++) {
            String t = tok[i];
            out[i] = t;
            if (t.length() == 6 && t.startsWith("<0x")) {
                b.write(Integer.parseInt(t.substring(3, 5), 16));
                out[i] = "";
                boolean last = i + 1 == tok.length || !tok[i + 1].startsWith("<0x");
                if (last) {
                    out[i] = new String(b.toByteArray(), StandardCharsets.UTF_8);
                    b.reset();
                }
            }
        }
        return out;
    }

    @Override public void reset() {
        stream.release();
        stream = rec.createStream();
        decodedMs = segmentMs = fedMs = lastReport = 0;
        fedRemainder = 0;
    }

    @Override public void close() {
        stream.release();
        rec.release();
    }
}
