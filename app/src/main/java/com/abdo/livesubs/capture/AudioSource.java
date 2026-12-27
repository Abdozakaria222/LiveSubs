package com.abdo.livesubs.capture;

/** One way of getting at the sound of the channel. */
public interface AudioSource {

    interface Out {
        /** 16-bit interleaved samples, called on the source's own thread. */
        void pcm(short[] data, int frames, int rate, int channels);
        /** The source stopped by itself and will deliver nothing more. */
        void ended(String why);
    }

    /** Short Arabic name shown to the viewer. */
    String label();

    /** Quietest level (0..1) that counts as real sound for this source. */
    double threshold();

    void start(Out out) throws Exception;

    void stop();
}
