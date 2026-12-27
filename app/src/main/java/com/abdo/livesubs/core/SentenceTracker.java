package com.abdo.livesubs.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Cuts the recognizer's running text into subtitle-sized sentences while people are still talking.
 *
 * The recognizer hands over all tokens of the current segment again and again; greedy decoding never
 * takes a token back, so a sentence can be closed the moment its full stop (or a pause, or a natural
 * cut in a very long sentence) has been heard, without waiting for the speaker to go silent.
 */
public final class SentenceTracker {

    public static final class Piece {
        public final long id;
        public final String text;
        /** Finished: this text will not change any more. */
        public final boolean closed;
        /** False when a long sentence was cut in the middle and goes on in the next piece. */
        public final boolean sentenceEnd;
        /** Position on the audio clock. */
        public final long startMs, endMs;
        /** How long nothing new has been heard after the last word. */
        public final long quietMs;

        Piece(long id, String text, boolean closed, boolean sentenceEnd, long startMs, long endMs) {
            this(id, text, closed, sentenceEnd, startMs, endMs, 0);
        }

        Piece(long id, String text, boolean closed, boolean sentenceEnd, long startMs, long endMs, long quietMs) {
            this.quietMs = quietMs;
            this.id = id;
            this.text = text;
            this.closed = closed;
            this.sentenceEnd = sentenceEnd;
            this.startMs = startMs;
            this.endMs = endMs;
        }

        @Override public String toString() {
            return (closed ? "[" : "(") + id + ' ' + startMs + '-' + endMs + ' ' + text + (closed ? "]" : ")");
        }
    }

    private static final int PAUSE_MS = 850;        // this long between two words ends a sentence
    private static final int SETTLE_MS = 240;       // wait this long after a full stop at the live edge
    private static final int UNSTABLE_MS = 280;     // the newest word may still be growing ("some" -> "something")

    private static final Set<String> ABBREV = TextTidy.set("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st",
            "lt", "sgt", "capt", "gen", "col", "vs", "etc", "no", "inc", "ltd", "co", "mt", "ft", "fig");
    /** "no." is only an abbreviation in "No. 5"; handled by looking at the next word. */
    private static final Set<String> CUT_BEFORE = TextTidy.set("and", "but", "because", "so", "or", "which",
            "who", "that", "when", "while", "if", "unless", "until", "although", "though", "since", "before",
            "after", "where", "then", "as", "than", "whether");
    private static final Set<String> NEVER_LAST = TextTidy.set("the", "a", "an", "to", "of", "in", "on", "at",
            "for", "with", "my", "your", "his", "her", "our", "their", "is", "are", "was", "were", "be", "i",
            "he", "she", "we", "they", "you", "it", "and", "but", "or", "so", "not", "don't", "very", "this",
            "that", "from", "by", "as", "will", "would", "can", "could", "have", "has", "had");

    private final int maxWords;
    private final int maxMs;
    private long nextId = 1;
    private int consumed;

    public SentenceTracker() { this(17, 7000); }

    public SentenceTracker(int maxWords, int maxMs) {
        this.maxWords = maxWords;
        this.maxMs = maxMs;
    }

    /**
     * @param tokens   all tokens of the current segment; a token that begins a word starts with a space
     * @param timesMs  when each token was heard, on the audio clock
     * @param audioNow how much audio the recognizer has consumed, on the same clock
     * @param endpoint the segment is over: the caller resets the recognizer after this call
     * @return pieces closed by this update in order, then the open piece if there is one
     */
    public List<Piece> update(String[] tokens, long[] timesMs, long audioNow, boolean endpoint) {
        if (tokens.length < consumed) consumed = 0;     // the caller restarted the recognizer
        List<Piece> out = new ArrayList<>(2);
        int n = tokens.length;

        while (consumed < n) {
            int end = sentenceEnd(tokens, timesMs, audioNow, endpoint);
            boolean whole = true;
            if (end < 0) {
                end = longCut(tokens, timesMs, audioNow);
                whole = false;
            }
            if (end < 0) break;
            add(out, tokens, timesMs, consumed, end, true, whole, audioNow);
            consumed = end + 1;
        }

        if (consumed < n) {
            if (endpoint) {
                add(out, tokens, timesMs, consumed, n - 1, true, true, audioNow);
            } else {
                int last = n - 1;
                if (audioNow - timesMs[last] < UNSTABLE_MS) last = beforeLastWord(tokens, consumed, last);
                if (last >= consumed) add(out, tokens, timesMs, consumed, last, false, false, audioNow);
            }
        }
        if (endpoint) consumed = 0;
        return out.isEmpty() ? Collections.<Piece>emptyList() : out;
    }

    /** Forget the running segment, for example after a channel change. */
    public void reset() { consumed = 0; }

    private void add(List<Piece> out, String[] tok, long[] t, int from, int to, boolean closed, boolean whole, long now) {
        String text = join(tok, from, to);
        if (!hasWord(text)) return;
        long end = t[to] + 220;
        if (to + 1 < tok.length) end = Math.min(end, Math.max(t[to], t[to + 1]));
        out.add(new Piece(nextId, text, closed, whole, t[from], end, to + 1 == tok.length ? Math.max(0, now - t[to]) : 0));
        if (closed) nextId++;
    }

    /** Index of the last token of a finished sentence, or -1. */
    private int sentenceEnd(String[] tok, long[] t, long now, boolean endpoint) {
        int n = tok.length;
        for (int i = consumed; i < n; i++) {
            if (i + 1 < n && startsWord(tok[i + 1]) && t[i + 1] - t[i] >= PAUSE_MS
                    && hasWord(join(tok, consumed, i))) return i;
            if (!isStop(tok[i])) continue;
            if (i + 1 < n) {
                if (!startsWord(tok[i + 1])) continue;              // 3.5, U.S.
                if (isAbbreviation(tok, i, tok[i + 1])) continue;
                if (hasWord(join(tok, consumed, i))) return i;
            } else if (endpoint || now - t[i] >= SETTLE_MS) {
                if (!isAbbreviation(tok, i, null) && hasWord(join(tok, consumed, i))) return i;
            }
        }
        return -1;
    }

    /** People who never stop talking: cut at a comma or before a linking word. */
    private int longCut(String[] tok, long[] t, long now) {
        int n = tok.length;
        int words = 0;
        for (int i = consumed; i < n; i++) if (startsWord(tok[i])) words++;
        boolean tooLong = words >= maxWords || (words >= 9 && now - t[consumed] >= maxMs);
        if (!tooLong) return -1;

        int best = -1;
        double bestScore = 0;
        int left = 1;
        for (int i = consumed + 1; i < n; i++) {
            if (!startsWord(tok[i])) continue;
            int right = words - left;
            if (left >= 5 && right >= 2) {
                String before = lastWord(tok, consumed, i - 1);
                String next = wordAt(tok, i);
                double s;
                char c = lastChar(tok[i - 1]);
                if (c == ',' || c == ';' || c == ':' || c == '،' || c == '，' || c == '、') s = 100;
                else if (CUT_BEFORE.contains(next) && !NEVER_LAST.contains(before)) s = 70;
                else if (t[i] - t[i - 1] >= 380 && !NEVER_LAST.contains(before)) s = 60;
                else if (words >= maxWords + 5 && !NEVER_LAST.contains(before)) s = 20;
                else s = 0;
                if (s > 0) {
                    s -= Math.abs(left - words * 0.62) * 2.2;       // not too close to either end
                    if (s > bestScore) { bestScore = s; best = i - 1; }
                }
            }
            left++;
        }
        if (best < 0 && words >= maxWords + 9) best = beforeLastWord(tok, consumed, n - 1);
        return best;
    }

    // ------------------------------------------------------------------ tokens

    static boolean startsWord(String tok) {
        if (tok.isEmpty()) return false;
        char c = tok.charAt(0);
        return c == ' ' || c == '▁' || isCjk(c);
    }

    private static boolean isCjk(char c) {
        return (c >= 0x3040 && c <= 0x30ff) || (c >= 0x3400 && c <= 0x9fff) || (c >= 0xac00 && c <= 0xd7af);
    }

    private static char lastChar(String tok) {
        for (int i = tok.length() - 1; i >= 0; i--) if (tok.charAt(i) != ' ') return tok.charAt(i);
        return ' ';
    }

    private static boolean isStop(String tok) {
        char c = lastChar(tok);
        return c == '.' || c == '?' || c == '!' || c == '…' || c == '。' || c == '？' || c == '！' || c == '؟';
    }

    private boolean isAbbreviation(String[] tok, int i, String next) {
        if (lastChar(tok[i]) != '.') return false;
        String w = lastWord(tok, consumed, i);
        if (w.length() == 1 && !w.equals("i")) return true;                 // J. Smith, U. S.
        if (w.equals("no")) {
            return next != null && next.trim().length() > 0 && Character.isDigit(next.trim().charAt(0));
        }
        return ABBREV.contains(w);
    }

    static String join(String[] tok, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= to; i++) sb.append(tok[i]);
        return sb.toString().replace('▁', ' ').trim();
    }

    private static boolean hasWord(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isLetterOrDigit(s.charAt(i))) return true;
        return false;
    }

    private static int beforeLastWord(String[] tok, int from, int to) {
        int i = to;
        while (i > from && !startsWord(tok[i])) i--;
        return i > from ? i - 1 : from - 1;
    }

    private static String lastWord(String[] tok, int from, int to) {
        int i = to;
        while (i > from && !startsWord(tok[i])) i--;
        return TextTidy.bare(join(tok, i, to).toLowerCase(Locale.ROOT));
    }

    private static String wordAt(String[] tok, int i) {
        int e = i;
        while (e + 1 < tok.length && !startsWord(tok[e + 1])) e++;
        return TextTidy.bare(join(tok, i, e).toLowerCase(Locale.ROOT));
    }
}
