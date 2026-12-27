package com.abdo.livesubs.speech;

/** A streaming recognizer. Not thread safe: everything happens on the recognition thread. */
public interface SpeechEngine {

    interface Listener {
        /**
         * @param tokens   everything heard since the last endpoint; a token that begins a word starts with a space
         * @param timesMs  position of every token on the audio clock
         * @param logProbs confidence of every token (natural log), or an empty array
         * @param audioNow end of the audio consumed so far, on the same clock
         * @param endpoint true for the last report of a segment
         */
        void onText(String[] tokens, long[] timesMs, float[] logProbs, long audioNow, boolean endpoint);
    }

    /** Feeds 16 kHz mono samples that were captured at {@code startMs} on the audio clock. */
    void accept(float[] samples, long startMs);

    /** Drops the running segment without reporting it. */
    void reset();

    void close();
}
