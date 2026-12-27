package com.abdo.livesubs.core;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class TimingTest {

    /** Feeds words at given times, 100 ms of audio at a time, like the recognizer does. */
    private static List<SentenceTracker.Piece> run(SentenceTracker t, Object[] script, long endpointAt, List<String> partials) {
        List<SentenceTracker.Piece> closed = new ArrayList<>();
        endpointAt = (endpointAt + 99) / 100 * 100;
        for (long now = 100; now <= endpointAt; now += 100) {
            List<String> tok = new ArrayList<>();
            List<Long> ms = new ArrayList<>();
            for (int i = 0; i < script.length; i += 2) {
                long at = ((Number) script[i + 1]).longValue();
                if (at <= now - 100) { tok.add((String) script[i]); ms.add(at); }
            }
            long[] tm = new long[ms.size()];
            for (int i = 0; i < tm.length; i++) tm[i] = ms.get(i);
            for (SentenceTracker.Piece p : t.update(tok.toArray(new String[0]), tm, now, now >= endpointAt)) {
                if (p.closed) closed.add(p);
                else if (partials != null) partials.add(p.text);
            }
        }
        return closed;
    }

    @Test public void closesAtFullStopWithoutWaitingForSilence() {
        List<String> partials = new ArrayList<>();
        List<SentenceTracker.Piece> c = run(new SentenceTracker(), new Object[]{
                " I", 0, " told", 200, " you", 400, ".", 600, " He's", 800, " not", 1000, " com", 1200, "ing", 1350,
                " back", 1500, ".", 1700}, 2600, partials);
        assertEquals(2, c.size());
        assertEquals("I told you.", c.get(0).text);
        assertEquals("He's not coming back.", c.get(1).text);
        assertEquals(800, c.get(1).startMs);
        assertTrue(partials.contains("I told"));
        assertFalse("half words must not be shown", partials.contains("He's not com"));
    }

    @Test public void abbreviationsAndNumbers() {
        List<SentenceTracker.Piece> c = run(new SentenceTracker(), new Object[]{
                " Mr", 0, ".", 50, " Smith", 200, " paid", 400, " 3", 600, ".", 650, "5", 700, " dollars", 900,
                " to", 1000, " Dr", 1100, ".", 1150, " J", 1250, ".", 1300, " Brown", 1400, ".", 1600}, 2500, null);
        assertEquals(1, c.size());
        assertEquals("Mr. Smith paid 3.5 dollars to Dr. J. Brown.", c.get(0).text);
    }

    @Test public void pauseEndsSentenceWithoutPunctuation() {
        List<SentenceTracker.Piece> c = run(new SentenceTracker(), new Object[]{
                " hello", 0, " there", 300, " how", 1500, " are", 1700, " you", 1900}, 2800, null);
        assertEquals(2, c.size());
        assertEquals("hello there", c.get(0).text);
        assertEquals("how are you", c.get(1).text);
    }

    @Test public void longSentenceIsCutAtNaturalPlace() {
        String[] w = ("when we finally got to the city that night it was raining hard and there was nobody in the "
                + "streets so we looked for a small hotel where we could stay").split(" ");
        Object[] s = new Object[w.length * 2];
        for (int i = 0; i < w.length; i++) { s[2 * i] = " " + w[i]; s[2 * i + 1] = i * 280; }
        List<SentenceTracker.Piece> c = run(new SentenceTracker(), s, w.length * 280 + 900, null);
        assertTrue("" + c, c.size() >= 2);
        StringBuilder all = new StringBuilder();
        for (SentenceTracker.Piece p : c) {
            all.append(p.text).append(' ');
            assertTrue(p.text, p.text.split(" ").length <= 22);
        }
        assertEquals(String.join(" ", w), all.toString().trim());
        assertFalse(c.get(0).sentenceEnd);
        assertTrue(c.get(1).text, c.get(1).text.matches("^(and|so|where|it|there|that|we).*"));
    }

    @Test public void segmentRestartWorks() {
        SentenceTracker t = new SentenceTracker();
        List<SentenceTracker.Piece> a = run(t, new Object[]{" one", 0, " two", 300}, 1200, null);
        List<SentenceTracker.Piece> b = run(t, new Object[]{" three", 0, " four", 300}, 1200, null);
        assertEquals("one two", a.get(0).text);
        assertEquals("three four", b.get(0).text);
        assertTrue(b.get(0).id > a.get(0).id);
    }

    // ------------------------------------------------------------------ live board

    @Test public void boardShowsSpeechWhileItGrowsAndHidesItLater() {
        CaptionBoard b = new CaptionBoard(40, 1);
        assertTrue(b.lines(0).isEmpty());
        b.partial(1, "لا أستطيع أن", 1000);
        assertEquals(Collections.singletonList("لا أستطيع أن"), b.lines(1000));
        b.partial(1, "لا أستطيع أن أصدق", 1500);
        b.done(1, "لا أستطيع أن أصدق ذلك", 2000);
        assertEquals(Collections.singletonList("لا أستطيع أن أصدق ذلك"), b.lines(2100));
        assertFalse(b.lines(3200).isEmpty());
        assertTrue(b.lines(5000).isEmpty());
        b.partial(1, "متأخر", 5100);                                  // stale update for a closed sentence
        assertTrue(b.lines(5100).isEmpty());
    }

    @Test public void boardKeepsTwoShortSpeakersTogether() {
        CaptionBoard b = new CaptionBoard(40, 1);
        b.done(1, "هل أنت بخير؟", 0);
        b.done(2, "نعم", 600);
        assertEquals(2, b.lines(700).size());
        b.done(3, "هيا بنا!", 1000);
        List<String> l = b.lines(1100);
        assertEquals(2, l.size());
        assertEquals("نعم", l.get(0));
        assertEquals("هيا بنا!", l.get(1));
    }

    @Test public void boardNeverExceedsTwoLinesAndPagesLongText() {
        CaptionBoard b = new CaptionBoard(36, 1);
        String s = "عندما وصلنا إلى المدينة في ذلك المساء كان المطر ينهمر بغزارة، ولم يكن هناك أحد في الشوارع، "
                + "فقررنا أن نبحث عن فندق صغير نقضي فيه الليلة";
        b.done(1, s, 0);
        StringBuilder seen = new StringBuilder();
        List<String> prev = null;
        for (long t = 0; t < 20000; t += 100) {
            List<String> l = b.lines(t);
            assertTrue(l.size() <= 2);
            if (!l.isEmpty() && !l.equals(prev)) { seen.append(String.join(" ", l)).append(' '); prev = new ArrayList<>(l); }
        }
        assertEquals(s, seen.toString().trim());
        assertTrue(b.lines(20000).isEmpty());
    }

    // ------------------------------------------------------------------ exact timing

    @Test public void cuesFollowTheVoice() {
        CueTrack c = new CueTrack(40);
        c.add(5000, 7000, "أين كنت طوال هذا الوقت؟");
        c.add(9000, 10000, "كنت أبحث عنك في كل مكان");
        assertTrue(c.at(4900).isEmpty());
        assertEquals("أين كنت طوال هذا الوقت؟", c.at(4950).get(0));
        assertEquals("أين كنت طوال هذا الوقت؟", c.at(7100).get(0));
        assertTrue(c.at(8000).isEmpty());
        assertEquals("كنت أبحث عنك في كل مكان", c.at(9000).get(0));
    }

    @Test public void quickExchangeSharesOneScreen() {
        CueTrack c = new CueTrack(40);
        c.add(1000, 1500, "مستعد؟");
        c.add(1700, 2200, "مستعد");
        assertEquals(2, c.at(1000).size());
        assertEquals(1, c.size());
    }

    @Test public void cuesNeverOverlap() {
        CueTrack c = new CueTrack(40);
        for (int i = 0; i < 30; i++) c.add(i * 1500L, i * 1500L + 1400, "هذه جملة متوسطة الطول رقم " + i + " للتجربة فقط يا صديقي");
        for (long t = 0; t < 45000; t += 40) assertTrue(c.at(t).size() <= 2);
    }

    // ------------------------------------------------------------------ language decisions

    @Test public void englishIsConfirmedQuickly() {
        LanguageDirector d = new LanguageDirector(null, "en");
        assertFalse(d.locked());
        int ms = 0;
        while (!d.heard(100)) ms += 100;
        assertTrue("" + ms, ms <= 3500);
        assertFalse(d.detected("en"));
        assertTrue(d.locked());
    }

    @Test public void oneWrongGuessDoesNotSwitch() {
        LanguageDirector d = new LanguageDirector(null, "en");
        while (!d.heard(100)) { }
        d.detected("en");
        while (!d.heard(100)) { }
        assertFalse(d.detected("cy"));                   // a song
        assertEquals("en", d.current());
        while (!d.heard(100)) { }
        assertFalse(d.detected("en"));
        assertEquals("en", d.current());
        // three votes when nothing else has happened
        for (int i = 0; i < 2; i++) {
            while (!d.heard(100)) { }
            assertFalse(d.detected("es"));
        }
        while (!d.heard(100)) { }
        assertTrue(d.detected("es"));
        assertEquals("es", d.current());
        // two after the channel has been changed
        d.channelMayHaveChanged();
        while (!d.heard(100)) { }
        assertFalse(d.detected("tr"));
        while (!d.heard(100)) { }
        assertTrue(d.detected("tr"));
        assertEquals("tr", d.current());
    }

    @Test public void clearSentencesOutweighGuesses() {
        LanguageDirector d = new LanguageDirector(null, "en");
        d.heard(1500);
        d.sentence(-0.4f, 7);
        assertTrue(d.locked());                          // understood at once, no detection needed
        for (int i = 0; i < 6; i++) {
            while (!d.heard(100)) { }
            d.sentence(-0.6f, 6);
            assertFalse(d.detected("tr"));               // music under the voices
        }
        assertEquals("en", d.current());
        for (int i = 0; i < 2; i++) {                    // now really another language: only noise is recognized
            while (!d.heard(100)) { }
            d.sentence(-1.4f, 3);
            assertFalse(d.detected("tr"));
        }
        while (!d.heard(100)) { }
        assertTrue(d.detected("tr"));
    }

    @Test public void arabicChannelIsLeftQuickly() {
        LanguageDirector d = new LanguageDirector(null, "en");
        for (int i = 0; i < 2; i++) {
            while (!d.heard(100)) { }
            d.detected("ar");
        }
        assertEquals("ar", d.current());
        d.mode(LanguageDirector.IDLE);
        while (!d.heard(100)) { }
        d.detected("ar");
        int ms = 0;
        while (!d.heard(100)) ms += 100;
        assertTrue("" + ms, ms <= 12_000);
        assertFalse(d.detected("en"));
        while (!d.heard(100)) { }
        assertTrue(d.detected("en"));
    }

    @Test public void channelChangeIsCheckedSoon() {
        LanguageDirector d = new LanguageDirector(null, "en");
        while (!d.heard(100)) { }
        d.detected("en");
        // silent pauses right after a check are nothing special
        d.channelMayHaveChanged();
        int ms = 0;
        while (!d.heard(100)) ms += 100;
        assertTrue("" + ms, ms > 8000 && ms <= 12_000);
        d.detected("en");
        for (int i = 0; i < 200; i++) d.heard(100);
        d.channelMayHaveChanged();
        ms = 0;
        while (!d.heard(100)) ms += 100;
        assertTrue("" + ms, ms <= 3500);
    }

    @Test public void fromFrenchToArabic() {
        LanguageDirector d = new LanguageDirector(null, "en");
        for (int i = 0; i < 2; i++) {
            while (!d.heard(100)) { }
            d.detected("fr");
        }
        assertEquals("fr", d.current());
        d.mode(LanguageDirector.GUESSING);
        for (int i = 0; i < 300; i++) { if (d.heard(100)) d.detected("fr"); d.sentence(-0.1f, 5); }
        d.channelMayHaveChanged();
        int ms = 0;
        // the small models are always sure of themselves, even when they hear another language
        while (!d.current().equals("ar") && ms < 60_000) {
            if (d.heard(100)) d.detected("ar");
            d.sentence(-0.1f, 5);
            ms += 100;
        }
        assertTrue("" + ms, ms <= 20_000);
    }

    @Test public void fixedLanguageNeverChanges() {
        LanguageDirector d = new LanguageDirector("fr", "en");
        assertTrue(d.locked());
        for (int i = 0; i < 1000; i++) assertFalse(d.heard(100));
        assertFalse(d.detected("en"));
        assertEquals("fr", d.current());
    }

    // ------------------------------------------------------------------ audio

    private static double tone(int inRate, int ch, double hz) {
        AudioPrep a = new AudioPrep(inRate, ch);
        int block = inRate / 10;
        double e = 0;
        int n = 0;
        long k = 0;
        for (int b = 0; b < 20; b++) {
            short[] s = new short[block * ch];
            for (int i = 0; i < block; i++, k++)
                for (int c = 0; c < ch; c++) s[i * ch + c] = (short) (9000 * Math.sin(2 * Math.PI * hz * k / inRate));
            float[] o = a.process(s, block);
            if (b < 10) continue;
            for (float v : o) { e += v * v; n++; }
        }
        assertEquals(16000, n, 60);                      // one second in, one second out
        return Math.sqrt(e / n);
    }

    @Test public void resamplerKeepsSpeechAndRemovesAliases() {
        for (int rate : new int[]{48000, 44100, 32000, 16000}) {
            for (int ch : new int[]{1, 2, 6}) {
                AudioPrep a = new AudioPrep(rate, ch);
                assertNotNull(a);
                assertEquals(rate + "/" + ch, 0.075, tone(rate, ch, 1000), 0.02);
            }
        }
        // 11 kHz cannot exist at 16 kHz: it must vanish, not come back as 5 kHz
        AudioPrep a = new AudioPrep(48000, 1);
        short[] s = new short[48000];
        for (int i = 0; i < s.length; i++) s[i] = (short) (9000 * Math.sin(2 * Math.PI * 11000 * i / 48000.0));
        a.process(s, s.length);
        a.process(s, s.length);
        assertTrue("" + a.level(), a.level() < 0.002);
    }

    @Test public void silenceStaysSilent() {
        AudioPrep a = new AudioPrep(48000, 2);
        float[] o = a.process(new short[9600], 4800);
        for (float v : o) assertEquals(0, v, 1e-6);
        assertEquals(0, a.level(), 1e-9);
    }
}
