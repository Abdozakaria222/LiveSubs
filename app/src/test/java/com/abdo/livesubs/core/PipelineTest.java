package com.abdo.livesubs.core;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class PipelineTest {

    private static final class Fake implements Translator {
        final String tag; final long delay; volatile boolean ready = true; volatile int calls; volatile String ctx = "", text = "";
        Fake(String tag, long delay) { this.tag = tag; this.delay = delay; }
        @Override public boolean ready(String l) { return ready; }
        @Override public String translate(String t, String l, String before) throws Exception {
            calls++; ctx = before; text = t;
            Thread.sleep(delay);
            return tag + " ترجمة " + t;
        }
    }

    private static final class Log implements Pipeline.Sink {
        final List<String> out = Collections.synchronizedList(new ArrayList<>());
        volatile int partials, unavailable;
        @Override public void partial(long id, String ar) { partials++; out.add("p" + id); }
        @Override public void done(SentenceTracker.Piece p, String src, String ar, String by, long ms) {
            out.add("d" + p.id + ":" + by + ":" + ar);
        }
        @Override public void unavailable() { unavailable++; }
        String last() { return out.isEmpty() ? "" : out.get(out.size() - 1); }
    }

    private static SentenceTracker.Piece piece(long id, String text, boolean closed) {
        return new SentenceTracker.Piece(id, text, closed, true, id * 1000, id * 1000 + 1500);
    }

    private static void until(java.util.function.BooleanSupplier c) throws Exception {
        long end = System.currentTimeMillis() + 4000;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
        assertTrue("timed out", c.getAsBoolean());
    }

    @Test public void onlineWinsWhenFast() throws Exception {
        Log log = new Log();
        Fake dev = new Fake("جهاز", 10), net = new Fake("شبكة", 40);
        Pipeline p = new Pipeline(dev, net, Idioms.english(), 600, 300, log);
        p.submit(piece(1, " The train leaves tomorrow morning.", true));
        until(() -> log.out.size() == 1);
        assertTrue(log.last(), log.last().startsWith("d1:online:شبكة"));
        p.submit(piece(2, " We should be there early.", true));
        until(() -> log.out.size() == 2);
        assertEquals("The train leaves tomorrow morning.", net.ctx);
        p.close();
    }

    @Test public void slowNetworkNeverDelaysTheLine() throws Exception {
        Log log = new Log();
        Pipeline p = new Pipeline(new Fake("جهاز", 20), new Fake("شبكة", 3000), Idioms.english(), 300, 300, log);
        long t0 = System.currentTimeMillis();
        p.submit(piece(1, " The train leaves tomorrow morning.", true));
        until(() -> log.out.size() == 1);
        assertTrue(log.last(), log.last().startsWith("d1:device:جهاز"));
        assertTrue(System.currentTimeMillis() - t0 < 700);
        p.close();
    }

    @Test public void deviceRestsWhileTheNetworkIsFast() throws Exception {
        Log log = new Log();
        Fake dev = new Fake("جهاز", 10), net = new Fake("شبكة", 40);
        Pipeline p = new Pipeline(dev, net, Idioms.english(), 600, 300, log);
        // the online service gets the original idiom, the small model gets plain words
        p.submit(piece(1, " He kicked the bucket last winter, they say.", true));
        until(() -> log.out.size() == 1);
        assertEquals("He kicked the bucket last winter, they say.", net.text);
        assertEquals(0, dev.calls);
        net.ready = false;
        p.submit(piece(2, " She kicked the bucket last summer, they say.", true));
        until(() -> log.out.size() == 2);
        assertEquals("She died last summer, they say.", dev.text);
        assertTrue(log.last(), log.last().startsWith("d2:device:"));
        // a line that only had the reserve is asked again when the service is back
        net.ready = true;
        p.submit(piece(3, " She kicked the bucket last summer, they say.", true));
        until(() -> log.out.size() == 3);
        assertTrue(log.last(), log.last().startsWith("d3:online:"));
        p.submit(piece(4, " She kicked the bucket last summer, they say.", true));
        until(() -> log.out.size() == 4);
        assertTrue(log.last(), log.last().startsWith("d4:cache:"));
        p.close();
    }

    @Test public void aGrowingLineGivesTheNetworkMoreTime() throws Exception {
        Log log = new Log();
        Pipeline p = new Pipeline(new Fake("جهاز", 5), new Fake("شبكة", 420), Idioms.english(), 300, 50, log);
        p.submit(piece(1, " The train leaves tomorrow morning and", false));
        until(() -> log.partials == 1);
        p.submit(piece(1, " The train leaves tomorrow morning and we go.", true));
        until(() -> log.last().startsWith("d1"));
        assertTrue(log.last(), log.last().startsWith("d1:online:"));
        p.submit(piece(2, " We should be there early.", true));
        until(() -> log.last().startsWith("d2"));
        assertTrue(log.last(), log.last().startsWith("d2:device:"));
        p.close();
    }

    @Test public void numbersAndSilentTranslatorsDoNotStop() throws Exception {
        Log log = new Log();
        Fake dev = new Fake("جهاز", 5), net = new Fake("شبكة", 900);
        dev.ready = false;
        Pipeline p = new Pipeline(dev, net, Idioms.english(), 200, 300, log);
        p.submit(piece(1, " 10, 9, 8, 7.", true));
        until(() -> log.out.size() == 1);
        assertEquals("d1:phrase:10، 9، 8، 7", log.last());
        // with no reserve the late online answer is still shown
        p.submit(piece(2, " The train leaves tomorrow morning.", true));
        until(() -> log.out.size() == 2);
        assertTrue(log.last(), log.last().startsWith("d2:online:"));
        p.close();
    }

    @Test public void shortRemarksWaitForAPause() throws Exception {
        Log log = new Log();
        Pipeline p = new Pipeline(new Fake("جهاز", 5), null, Idioms.english(), 300, 50, log);
        p.submit(new SentenceTracker.Piece(1, " Look, Celia", false, false, 1000, 1600, 100));
        Thread.sleep(150);
        assertEquals(0, log.partials);
        p.submit(new SentenceTracker.Piece(1, " Look, Celia", false, false, 1000, 1600, 560));
        until(() -> log.partials == 1);
        p.submit(new SentenceTracker.Piece(1, " Look, Celia", false, false, 1000, 1600, 900));
        Thread.sleep(150);
        assertEquals(1, log.partials);
        p.close();
    }

    @Test public void knownLinesAreInstant() throws Exception {
        Log log = new Log();
        Fake dev = new Fake("جهاز", 500);
        Pipeline p = new Pipeline(dev, null, Idioms.english(), 300, 300, log);
        p.submit(piece(1, " What are you doing here?", true));
        until(() -> log.out.size() == 1);
        assertEquals("d1:phrase:ماذا تفعل هنا؟", log.last());
        assertEquals(0, dev.calls);
        p.close();
    }

    @Test public void finalsStayInOrderAndBeatPartials() throws Exception {
        Log log = new Log();
        Pipeline p = new Pipeline(new Fake("جهاز", 30), null, Idioms.english(), 300, 50, log);
        for (int i = 1; i <= 5; i++) {
            p.submit(piece(i, " This is sentence number " + i + " and more", false));
            Thread.sleep(60);
            p.submit(piece(i, " This is sentence number " + i + " and more words.", true));
        }
        until(() -> log.last().startsWith("d5"));
        int prev = 0;
        for (String s : new ArrayList<>(log.out)) {
            int id = Character.digit(s.charAt(1), 10);
            assertTrue(log.out.toString(), id >= prev);
            prev = id;
        }
        assertTrue(log.partials > 0);
        p.close();
    }

    @Test public void clearDropsTheOldChannel() throws Exception {
        Log log = new Log();
        Pipeline p = new Pipeline(new Fake("جهاز", 200), null, Idioms.english(), 300, 300, log);
        p.submit(piece(1, " Something from the old channel here.", true));
        Thread.sleep(50);
        p.clear();
        Thread.sleep(300);
        assertEquals(0, log.out.size());
        p.submit(piece(2, " Something from the new channel here.", true));
        until(() -> log.out.size() == 1);
        p.close();
    }

    @Test public void saysWhenNothingCanTranslate() throws Exception {
        Log log = new Log();
        Fake dev = new Fake("جهاز", 5);
        dev.ready = false;
        Pipeline p = new Pipeline(dev, null, Idioms.english(), 100, 300, log);
        p.submit(piece(1, " The train leaves tomorrow morning.", true));
        until(() -> log.unavailable == 1);
        p.close();
    }
}
