package com.abdo.livesubs;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.abdo.livesubs.core.ArabicText;
import com.abdo.livesubs.engine.Pages;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Does Google's free website widget answer, how fast, and does it keep answering at the pace of a film?
 * One viewer needs about one sentence every three seconds. "-e minutes 10" sets how long to watch.
 */
public final class WebTranslateTest {

    /** Opens the page again and again, in turn for English and for French, as a change of channel does. */
    @Test public void opening() throws Exception {
        Pages pages = new Pages(InstrumentationRegistry.getInstrumentation().getTargetContext());
        Pages.Remote t = pages.online;
        for (int i = 0; i < 8; i++) {
            String lang = i % 2 == 0 ? "en" : "fr";
            long t0 = System.currentTimeMillis();
            boolean ok = t.prepare(lang, 24_000);
            String ar = ok ? t.translate(i % 2 == 0 ? "The deal is off, number " + i : "Je ne te crois pas, " + i, lang, "") : null;
            Log.i("LiveSubs", "OPENING " + i + " " + lang + " " + ok + " after " + (System.currentTimeMillis() - t0) + " ms, " + ar + ", " + t.state);
            Thread.sleep(1500);
        }
        pages.close();
    }

    @Test public void widget() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context test = InstrumentationRegistry.getInstrumentation().getContext();
        Bundle args = InstrumentationRegistry.getArguments();
        double minutes = Double.parseDouble(args.getString("minutes", "0.5"));
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(test.getAssets().open("lines.txt"), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) if (!l.trim().isEmpty()) lines.add(l.trim());
        }
        Pages pages = new Pages(app);
        Pages.Remote t = pages.online;
        long t0 = System.currentTimeMillis();
        t.prepare("en");
        while (!t.ready("en") && System.currentTimeMillis() - t0 < 40_000) Thread.sleep(50);
        Log.i("LiveSubs", "WEB ready " + t.ready("en") + " after " + (System.currentTimeMillis() - t0) + " ms");
        long end = System.currentTimeMillis() + (long) (minutes * 60_000), total = 0, slowest = 0;
        int asked = 0, answered = 0, late = 0;
        for (int i = 0; System.currentTimeMillis() < end; i++) {
            long next = System.currentTimeMillis() + 3000;
            // every request is new text: the first round single lines, later two different ones together
            String s = lines.get(i % lines.size());
            if (i >= lines.size()) s += " " + lines.get((i * 7 + i / lines.size()) % lines.size());
            long a = System.nanoTime();
            String ar = t.translate(s, "en", "");
            long took = (System.nanoTime() - a) / 1_000_000;       // with the way to the other process and back
            asked++;
            if (ar != null) {
                answered++;
                total += took;
                slowest = Math.max(slowest, took);
                if (took > 450) late++;
            }
            if (i < lines.size() || ar == null || i % 20 == 0) {
                Log.i("LiveSubs", "WEB " + (ar == null ? "no answer (" + t.state + ")" : took + " ms") + " | " + s + " | " + ArabicText.polish(ar));
            }
            Thread.sleep(Math.max(0, next - System.currentTimeMillis()));
        }
        Log.i("LiveSubs", "WEB answered " + answered + "/" + asked + " in " + minutes + " minutes, average "
                + (answered == 0 ? 0 : total / answered) + " ms, over 450 ms: " + late + ", slowest " + slowest + " ms, state " + t.state);
        pages.close();
    }
}
