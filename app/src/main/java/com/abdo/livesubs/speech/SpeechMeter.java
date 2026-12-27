package com.abdo.livesubs.speech;

import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.io.File;

/** Tells speech from music and noise, so that nobody guesses the language of a violin. */
public final class SpeechMeter {

    private static final int WINDOW = 512;          // 32 ms at 16 kHz, fixed by the model

    private final Vad vad;

    public SpeechMeter(File model) {
        vad = new Vad(VadModelConfig.builder()
                .setSileroVadModelConfig(SileroVadModelConfig.builder().setModel(model.getPath()).setWindowSize(WINDOW).build())
                .setSampleRate(16000)
                .setNumThreads(1)
                .setDebug(false)
                .build());
    }

    /** @return how many milliseconds of this sound are speech */
    public int speechMs(float[] samples16k) {
        vad.reset();
        float[] w = new float[WINDOW];
        int n = 0;
        for (int i = 0; i + WINDOW <= samples16k.length; i += WINDOW) {
            System.arraycopy(samples16k, i, w, 0, WINDOW);
            if (vad.compute(w) > 0.5f) n++;
        }
        return n * 32;
    }

    public void close() { vad.release(); }
}
