package com.abdo.livesubs.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Subtitles with exact start and end times, used when the picture runs a few seconds behind the
 * recognizer: every line is ready before it is needed and appears with the voice.
 */
public final class CueTrack {

    private static final class Cue {
        long start, end;
        long speechEnd;
        List<String> lines;
    }

    private static final int LEAD_MS = 60;          // appear a touch before the voice
    private static final int KEEP = 200;

    private final int maxChars;
    private final List<Cue> cues = new ArrayList<>();
    private long shownUntil = Long.MIN_VALUE;       // cues that start before this are on screen already

    public CueTrack(int maxChars) { this.maxChars = maxChars; }

    /** Adds one translated sentence spoken from {@code start} to {@code end} (ms on the media clock). */
    public synchronized void add(long start, long end, String arabic) {
        if (arabic.isEmpty()) return;
        if (end < start + 200) end = start + 200;
        List<List<String>> pages = ArabicText.pages(arabic, maxChars);
        int all = 0;
        for (List<String> p : pages) all += CaptionBoard.chars(p);
        long t = start;
        for (int i = 0; i < pages.size(); i++) {
            List<String> p = pages.get(i);
            Cue c = new Cue();
            c.lines = p;
            c.start = i == 0 ? start - LEAD_MS : t;
            long share = Math.round((end - start) * (double) CaptionBoard.chars(p) / Math.max(1, all));
            t = i == pages.size() - 1 ? end : t + share;
            c.speechEnd = t;
            c.end = Math.max(t + 250, c.start + readMs(p));
            insert(c);
        }
    }

    private void insert(Cue c) {
        Cue prev = cues.isEmpty() ? null : cues.get(cues.size() - 1);
        if (prev != null) {
            if (c.start < prev.start) c.start = prev.start + 1;
            // two short lines in quick succession share one screen instead of flashing by
            if (prev.start > shownUntil && prev.lines.size() == 1 && c.lines.size() == 1
                    && c.start - prev.start < 1400 && c.start - prev.speechEnd < 350) {
                List<String> two = new ArrayList<>(2);
                two.add(prev.lines.get(0));
                two.add(c.lines.get(0));
                prev.lines = two;
                prev.speechEnd = c.speechEnd;
                prev.end = Math.max(c.end, prev.start + readMs(two));
                return;
            }
            if (prev.end > c.start) prev.end = c.start;                         // never overlap
            else if (c.start - prev.end < 160) prev.end = c.start;              // no one-frame blink
        }
        cues.add(c);
        if (cues.size() > KEEP) cues.remove(0);
    }

    /** What to show at this moment of the picture. */
    public synchronized List<String> at(long pos) {
        for (int i = cues.size() - 1; i >= 0; i--) {
            Cue c = cues.get(i);
            if (pos >= c.start) {
                if (c.start > shownUntil) shownUntil = c.start;
                return pos < c.end ? c.lines : Collections.<String>emptyList();
            }
        }
        return Collections.emptyList();
    }

    public synchronized void clear() {
        cues.clear();
        shownUntil = Long.MIN_VALUE;
    }

    synchronized int size() { return cues.size(); }

    private static long readMs(List<String> lines) {
        return Math.max(1000, Math.min(6000, 450 + CaptionBoard.chars(lines) * 55L));
    }
}
