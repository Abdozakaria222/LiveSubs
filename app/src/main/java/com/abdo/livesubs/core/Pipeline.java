package com.abdo.livesubs.core;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sentence in, Arabic subtitle out.
 *
 * Finished sentences always go first and in order. While somebody is still talking, the newest version of
 * the open sentence is translated on the device in between, so text appears during the speech. The final
 * version comes from the online service, which normally needs a fifth of a second. When it is slower than
 * that, the device prepares its own translation in reserve, and at the deadline the reserve is shown.
 */
public final class Pipeline {

    public interface Sink {
        void partial(long id, String arabic);
        /** @param arabic empty when there is nothing to show for this sentence */
        void done(SentenceTracker.Piece piece, String source, String arabic, String by, long tookMs);
        /** No translator can work at the moment. */
        void unavailable();
    }

    private static final int CACHE = 400;
    /** The online answer gets this long before the device starts to work on a reserve. */
    private static final long RESERVE_AFTER = 300;
    /** With no reserve at all, a late line is still better than none. */
    private static final long LAST_CHANCE = 2500;

    private final Translator quick;
    private final Translator best;                  // may be null
    private final Idioms idioms;
    private final Sink sink;
    private final long deadlineMs;
    private final int partialGapMs;
    private final Thread worker;
    private final ExecutorService net = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "translate-online");
        t.setDaemon(true);
        return t;
    });

    private final ArrayDeque<SentenceTracker.Piece> finals = new ArrayDeque<>();
    private SentenceTracker.Piece open;             // newest version of the sentence being spoken
    private volatile String lang = "en";
    private volatile boolean running = true;
    private volatile long closedId;
    private long epoch;                             // raised by clear(): older work is thrown away

    private String lastPartialSource = "";
    private long lastPartialAt, lastPartialId, shownId = Long.MIN_VALUE;
    private long partialCost;                       // how long the device needs for a growing sentence
    private String before = "";

    private final Map<String, String> cache = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > CACHE; }
    };

    /**
     * @param quick        on-device translator
     * @param best         online translator, or null
     * @param deadlineMs   how long a finished sentence may wait for {@code best}
     * @param partialGapMs shortest time between two updates of a growing sentence; 0 turns updates off
     */
    public Pipeline(Translator quick, Translator best, Idioms idioms, long deadlineMs, int partialGapMs, Sink sink) {
        this.quick = quick;
        this.best = best;
        this.idioms = idioms;
        this.deadlineMs = deadlineMs;
        this.partialGapMs = partialGapMs;
        this.sink = sink;
        worker = new Thread(this::loop, "translate");
        worker.setDaemon(true);
        worker.start();
    }

    public void language(String code) { lang = code; }

    public synchronized void submit(SentenceTracker.Piece p) {
        if (p.closed) {
            closedId = p.id;
            open = null;
            finals.add(p);
            // far behind (a very slow box): the oldest lines are useless by now
            while (finals.size() > 6) finals.poll();
            notifyAll();
        } else if (partialGapMs > 0) {
            open = p;
            notifyAll();
        }
    }

    /** Channel changed: whatever is waiting belongs to the old one. */
    public synchronized void clear() {
        finals.clear();
        open = null;
        before = "";
        epoch++;
    }

    public void close() {
        running = false;
        synchronized (this) { notifyAll(); }
        worker.interrupt();
        net.shutdownNow();
    }

    private void loop() {
        while (running) {
            SentenceTracker.Piece p;
            long myEpoch;
            synchronized (this) {
                p = next();
                while (running && p == null) {
                    try { wait(waitMs()); } catch (InterruptedException e) { if (!running) return; }
                    p = next();
                }
                myEpoch = epoch;
            }
            if (!running) return;
            try {
                if (p.closed) finish(p, myEpoch);
                else grow(p, myEpoch);
            } catch (InterruptedException e) {
                if (!running) return;
            } catch (Throwable t) {
                if (p.closed && current(myEpoch)) sink.done(p, p.text, "", "error: " + t, 0);
            }
        }
    }

    private SentenceTracker.Piece next() {
        if (!finals.isEmpty()) return finals.poll();
        if (open == null || waitMs() > 1) return null;
        SentenceTracker.Piece p = open;
        open = null;
        return p;
    }

    /** Time until the growing sentence may be translated again. */
    private long waitMs() {
        if (open == null) return 0;                 // wait() without limit
        // a slow box gets longer pauses, so that translating never takes the processor away from listening
        long left = lastPartialAt + Math.max(partialGapMs, partialCost * 2) - now();
        return Math.max(1, left);
    }

    private synchronized boolean current(long e) { return e == epoch; }

    private void grow(SentenceTracker.Piece p, long myEpoch) throws Exception {
        String src = lang;
        String text = src.equals("en") ? TextTidy.settled(TextTidy.clean(p.text)) : p.text.trim();
        int words = TextTidy.countWords(text);
        if (words == 0) return;
        if (p.id == lastPartialId && text.equals(lastPartialSource)) return;
        // short sentences are over in a moment and then appear at once in their final form
        if (words < 4 && p.endMs - p.startMs < 1400 && p.quietMs < 500) return;
        if (!quick.ready(src)) return;
        lastPartialAt = now();
        lastPartialSource = text;
        lastPartialId = p.id;
        String ar = src.equals("en") ? idioms.lines(text) : null;
        if (ar == null) {
            ar = quick.translate(src.equals("en") ? idioms.plain(text) : text, src, "");
            partialCost = (partialCost * 3 + now() - lastPartialAt) / 4;
        }
        ar = ArabicText.polish(ar);
        if (!ar.isEmpty() && closedId < p.id && current(myEpoch)) {
            shownId = p.id;
            sink.partial(p.id, ar);
        }
    }

    private void finish(SentenceTracker.Piece p, long myEpoch) throws Exception {
        long t0 = now();
        String src = lang;
        boolean en = src.equals("en");
        String text = en ? TextTidy.dropLoose(TextTidy.clean(p.text)) : p.text.trim();
        if (TextTidy.countWords(text) == 0) {
            if (current(myEpoch)) sink.done(p, text, "", "empty", 0);
            return;
        }
        String ready = !hasLetters(text) ? text : en ? idioms.lines(text) : null;       // "10, 9, 8..." stays as it is
        if (ready != null) {
            before = text;
            if (current(myEpoch)) sink.done(p, text, ArabicText.polish(ready), "phrase", now() - t0);
            return;
        }
        String key = src + '|' + text;
        String hit = cache.get(key);
        if (hit != null) {
            before = text;
            if (current(myEpoch)) sink.done(p, text, hit, "cache", now() - t0);
            return;
        }

        // the online service knows idioms well and gets the original words
        Future<String> online = null;
        if (best != null && best.ready(src)) {
            String ctx = before;
            online = net.submit(() -> best.translate(text, src, ctx));
        }
        // while a growing version is on the screen, its final wording may take a little longer
        long deadline = shownId == p.id ? deadlineMs * 2 : deadlineMs;
        String ar = online == null ? null : answer(online, Math.min(RESERVE_AFTER, deadline));
        String by = "online";
        if (ar == null && quick.ready(src)) {
            String local = null;
            try {
                local = quick.translate(en ? idioms.plain(text) : text, src, before);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception ignored) { }
            if (online != null) ar = answer(online, deadline - (now() - t0));
            if (ar == null && local != null) { ar = local; by = "device"; }
        }
        if (ar == null && online != null) ar = answer(online, LAST_CHANCE - (now() - t0));
        if (online != null) online.cancel(true);
        before = text;
        if (ar == null) {
            if (current(myEpoch)) { sink.done(p, text, "", "none", now() - t0); sink.unavailable(); }
            return;
        }
        ar = ArabicText.polish(ar);
        if (best == null || by.equals("online")) cache.put(key, ar);
        if (current(myEpoch)) sink.done(p, text, ar, by, now() - t0);
    }

    /** The Arabic answer, or null when it does not come in time. */
    private static String answer(Future<String> f, long ms) throws InterruptedException {
        try {
            String s = f.get(Math.max(1, ms), TimeUnit.MILLISECONDS);
            return s != null && ArabicText.isArabic(s) ? s : null;
        } catch (TimeoutException | ExecutionException | CancellationException e) {
            return null;
        }
    }

    private static boolean hasLetters(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) return true;
        return false;
    }

    private static long now() { return System.nanoTime() / 1_000_000; }
}
