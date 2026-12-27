package com.abdo.livesubs.core;

/**
 * Decides which language is being spoken from a series of short detections, so that one wrong guess on
 * a song or a shout does not switch the whole film to another language.
 */
public final class LanguageDirector {

    private static final int FIRST_MS = 3500;       // speech needed for the first look
    private static final int CONFIRM_MS = 4000;     // more speech before the second opinion
    /** How often the language is checked again: rarely when the sentences themselves prove that it is right. */
    private static final int[] ROUTINE_MS = {12_000, 20_000, 45_000};
    /** Nothing is translated now; listening without knowing how well it goes; listening with proof. */
    public static final int IDLE = 0, GUESSING = 1, SURE = 2;
    private static final int FRESH_MS = 30_000;     // this long after a change of channel two votes are enough
    private static final int MEMORY_MS = 14_000;    // sentences younger than this show how well listening goes
    public static final int WINDOW_MS = 8000;       // how much recent speech a detection should see

    private final boolean automatic;
    private String current;
    private boolean locked;
    private String candidate;
    private int votes;
    private long changedAt = Long.MIN_VALUE / 2;
    private final java.util.ArrayDeque<double[]> recent = new java.util.ArrayDeque<>();      // when, words, words * log prob
    private long speechMs;
    private long nextAt = FIRST_MS;
    private int lowConfidence;
    private int mode = SURE;
    private long confirmedAt = Long.MIN_VALUE / 2;

    /** @param fixed language chosen by the viewer, or null to detect it */
    public LanguageDirector(String fixed, String startWith) {
        automatic = fixed == null;
        current = automatic ? startWith : fixed;
        locked = !automatic;
    }

    public synchronized String current() { return current; }

    /** False until the first detection has confirmed the language: captions wait for this. */
    public synchronized boolean locked() { return locked; }

    /** {@link #IDLE} for Arabic and unknown languages, {@link #SURE} when {@link #sentence} gets honest numbers. */
    public synchronized void mode(int m) {
        mode = m;
        recent.clear();
    }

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
            confirmedAt = speechMs;
            nextAt = speechMs + ROUTINE_MS[mode];
            return false;
        }
        if (locked && understands(-0.85)) {         // clear sentences weigh more than a guess at the sound
            candidate = null;
            nextAt = speechMs + ROUTINE_MS[SURE] / 2;
            return false;
        }
        votes = lang.equals(candidate) ? votes + 1 : 1;
        candidate = lang;
        if (votes >= (locked && mode != IDLE && speechMs - changedAt > FRESH_MS ? 3 : 2)) {
            current = lang;
            locked = true;
            candidate = null;
            lowConfidence = 0;
            recent.clear();
            confirmedAt = speechMs;
            nextAt = speechMs + ROUTINE_MS[GUESSING];
            return true;
        }
        nextAt = speechMs + CONFIRM_MS;
        return false;
    }

    /** At least five words in the last sentences, recognized with this certainty on average. */
    private boolean understands(double logProb) {
        while (!recent.isEmpty() && recent.peek()[0] < speechMs - MEMORY_MS) recent.poll();
        double words = 0, sum = 0;
        for (double[] r : recent) { words += r[1]; sum += r[2]; }
        return words >= 5 && sum / words > logProb;
    }

    /**
     * Average log probability of a finished sentence. Several poor ones in a row usually mean the
     * recognizer is listening to the wrong language.
     */
    public synchronized void sentence(float avgLogProb, int words) {
        if (!automatic || words == 0 || mode != SURE) return;
        recent.add(new double[]{speechMs, words, words * (double) avgLogProb});
        if (!locked && understands(-0.55)) {        // no need to wait for the detector
            locked = true;
            nextAt = Math.max(nextAt, speechMs + ROUTINE_MS[SURE]);
        }
        if (words < 3) return;
        if (avgLogProb < -0.9f) {
            if (++lowConfidence >= 2) { lowConfidence = 0; soon(); }
        } else {
            lowConfidence = 0;
        }
    }

    /** The sound stopped for a moment: the viewer has probably changed the channel. */
    public synchronized void channelMayHaveChanged() {
        if (!automatic) return;
        changedAt = speechMs;
        recent.clear();
        candidate = null;
        // a film with silent pauses must not be examined after every single one of them
        nextAt = Math.min(nextAt, Math.max(speechMs + FIRST_MS, confirmedAt + ROUTINE_MS[IDLE]));
    }

    private void soon() {
        nextAt = Math.min(nextAt, speechMs + FIRST_MS);
    }
}
