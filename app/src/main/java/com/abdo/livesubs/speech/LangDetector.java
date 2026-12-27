package com.abdo.livesubs.speech;

import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification;
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig;
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig;

import java.io.File;

/** Names the language of a few seconds of speech ("en", "ar", "fr" ...). */
public final class LangDetector {

    private final SpokenLanguageIdentification id;

    public LangDetector(File dir, int threads) {
        id = new SpokenLanguageIdentification(SpokenLanguageIdentificationConfig.builder()
                .setWhisper(SpokenLanguageIdentificationWhisperConfig.builder()
                        .setEncoder(SherpaEngine.find(dir, "encoder").getPath())
                        .setDecoder(SherpaEngine.find(dir, "decoder").getPath())
                        .setTailPaddings(300)
                        .build())
                .setNumThreads(threads)
                .setDebug(false)
                .build());
    }

    public String detect(float[] samples16k) {
        OfflineStream s = id.createStream();
        try {
            s.acceptWaveform(samples16k, 16000);
            return id.computeCode(s);
        } finally {
            s.release();
        }
    }

    public void close() { id.release(); }
}
