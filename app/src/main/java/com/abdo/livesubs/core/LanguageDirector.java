package com.abdo.livesubs.core;

/**
 * Decides which language is being spoken from a series of short detections, so that one wrong guess on
 * a song or a shout does not switch the whole film to another language.
 */
public final class LanguageDirector {

    private static final int FIRST_MS = 3500;       // speech needed for the first look
    private static final int CONFIRM_MS = 4000;     // more speech before the second opinion
    private static final int ROUTINE_MS = 45_000;   // look again now and then
    public static final int WINDOW_MS = 8000;       // how much recent speech a detection should see

    private final boolean automatic;
    private String current;
    private boolean locked;
    private String candidate;
    private long speechMs;
    private long nextAt = FIRST_MS;
    private int lowConfidence;

    /** @param fixed language chosen by the viewer, or null to detect it */
    public LanguageDirector(String fixed, String startWith) {
        automatic = fixed == null;
        current = automatic ? startWith : fixed;
        locked = !automatic;
    }

    public synchronized String current() { return current; }

    /** False until the first detection has confirmed the language: captions wait for this. */
    public synchronized boolean locked() { return locked; }

    /** @return true when the last seconds of speech should be sent to the detector */
    public synchronized boolean heard(int ms) {
        if (!automatic) return false;
        speechMs += ms;
        if (speechMs < nextAt) return false;
        nextAt = speechMs + CONFIRM_MS;             // do not ask twice while one is running
        return true;
    }

    /** Result of a detection. @return true when the language in use has changed */
    public synchronized boolean detected(String lang) {
        if (!automatic) return false;
        if (lang == null || lang.isEmpty()) {
            nextAt = speechMs + CONFIRM_MS;
            return false;
        }
        if (lang.equals(current)) {
            locked = true;
            candidate = null;
            nextAt = speechMs + ROUTINE_MS;
            return false;
        }
        if (lang.equals(candidate)) {               // second opinion agrees
            current = lang;
            locked = true;
            candidate = null;
            lowConfidence = 0;
            nextAt = speechMs + ROUTINE_MS;
            return true;
        }
        candidate = lang;
        nextAt = speechMs + CONFIRM_MS;
        return false;
    }

    /**
     * Average log probability of a finished sentence. Several poor ones in a row usually mean the
     * recognizer is listening to the wrong language.
     */
    public synchronized void sentence(float avgLogProb, int words) {
        if (!automatic || words < 3) return;
        if (avgLogProb < -0.9f) {
            if (++lowConfidence >= 2) { lowConfidence = 0; soon(); }
        } else {
            lowConfidence = 0;
        }
    }

    /** The sound stopped for a moment: the viewer has probably changed the channel. */
    public synchronized void channelMayHaveChanged() {
        if (automatic) soon();
    }

    private void soon() {
        nextAt = Math.min(nextAt, speechMs + FIRST_MS);
    }
}
