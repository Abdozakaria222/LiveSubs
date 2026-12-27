package com.abdo.livesubs.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * Decides what is on screen during live translation: never more than two lines, new speech appears at
 * once, and a finished line stays long enough to be read. Pure logic; the caller supplies the clock.
 */
public final class CaptionBoard {

    private static final class Entry {
        final long id;
        List<List<String>> pages = new ArrayList<>();
        int page;
        long pageAt;            // when the current page appeared
        long hideAt;            // valid once done
        boolean done;
        long bornAt;
        Entry(long id, long now) { this.id = id; this.bornAt = now; this.pageAt = now; }
        List<String> lines() { return pages.isEmpty() ? Collections.<String>emptyList() : pages.get(page); }
    }

    private final int maxChars;
    private final double speed;     // 1 = normal reading time, higher = lines stay longer
    private final List<Entry> entries = new ArrayList<>();
    private long lastDoneId;

    public CaptionBoard(int maxChars, double speed) {
        this.maxChars = maxChars;
        this.speed = speed;
    }

    /** Text of a sentence that is still being spoken. */
    public synchronized void partial(long id, String arabic, long now) {
        if (id <= lastDoneId || arabic.isEmpty()) return;
        Entry e = find(id);
        if (e == null) { e = new Entry(id, now); entries.add(e); }
        e.pages = new ArrayList<>();
        e.pages.add(ArabicText.tail(arabic, maxChars));
        e.page = 0;
        makeRoom();
    }

    /** Final text of a sentence. */
    public synchronized void done(long id, String arabic, long now) {
        if (id <= lastDoneId) return;
        lastDoneId = id;
        Entry e = find(id);
        if (arabic.isEmpty()) {
            if (e != null) entries.remove(e);
            return;
        }
        boolean seen = e != null;
        if (e == null) { e = new Entry(id, now); entries.add(e); }
        e.done = true;
        e.page = 0;
        long already = seen ? now - e.bornAt : 0;
        if (seen && already > 1500) {
            // the beginning has been on screen while it was spoken; only the last two lines matter now
            e.pages = new ArrayList<>();
            e.pages.add(ArabicText.tail(arabic, maxChars));
        } else {
            e.pages = ArabicText.pages(arabic, maxChars);
        }
        e.pageAt = now;
        e.hideAt = now + readMs(e.lines()) - Math.min(already / 3, 1200);
        if (e.pages.size() > 1) e.hideAt = now + quickMs(e.lines());
        makeRoom();
    }

    /** Lines to draw now, top to bottom. Empty when the screen should be clear. */
    public synchronized List<String> lines(long now) {
        for (Iterator<Entry> it = entries.iterator(); it.hasNext(); ) {
            Entry e = it.next();
            while (e.done && now >= e.hideAt && e.page + 1 < e.pages.size()) {
                e.page++;
                e.pageAt = e.hideAt;
                boolean last = e.page + 1 == e.pages.size();
                e.hideAt += last ? readMs(e.lines()) : quickMs(e.lines());
            }
            if (e.done && now >= e.hideAt) it.remove();
            else if (!e.done && now - e.pageAt > 12_000) it.remove();   // the final text never came
        }
        List<String> out = new ArrayList<>(2);
        for (Entry e : entries) out.addAll(e.lines());
        return out.size() <= 2 ? out : out.subList(out.size() - 2, out.size());
    }

    /** Milliseconds until {@link #lines} may change by itself, or -1. */
    public synchronized long nextChange(long now) {
        long next = -1;
        for (Entry e : entries) {
            long t = (e.done ? e.hideAt : e.pageAt + 12_000) - now;
            if (next < 0 || t < next) next = Math.max(t, 0);
        }
        return next;
    }

    public synchronized void clear() { entries.clear(); }

    private void makeRoom() {
        int total = 0;
        for (Entry e : entries) total += e.lines().size();
        while (total > 2 && entries.size() > 1) total -= entries.remove(0).lines().size();
    }

    private Entry find(long id) {
        for (Entry e : entries) if (e.id == id) return e;
        return null;
    }

    static int chars(List<String> lines) {
        int n = 0;
        for (String l : lines) n += ArabicText.width(l);
        return n;
    }

    /** About 16 letters per second, the usual rate for Arabic television subtitles. */
    private long readMs(List<String> lines) {
        return (long) (Math.max(1500, Math.min(6500, 700 + chars(lines) * 62L)) * speed);
    }

    /** Pages of a very long sentence move faster, or they would fall behind the speaker. */
    private long quickMs(List<String> lines) { return Math.max(1100, chars(lines) * 45L); }
}
