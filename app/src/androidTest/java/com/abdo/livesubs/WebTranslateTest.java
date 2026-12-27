package com.abdo.livesubs;

import android.content.Context;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.abdo.livesubs.core.ArabicText;
import com.abdo.livesubs.core.Idioms;
import com.abdo.livesubs.core.TextTidy;
import com.abdo.livesubs.engine.WebTranslator;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Does the free online widget answer, how fast, and how well? Printed for a person to judge. */
public final class WebTranslateTest {

    @Test public void widget() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context test = InstrumentationRegistry.getInstrumentation().getContext();
        WebTranslator t = new WebTranslator(app);
        long t0 = System.currentTimeMillis();
        t.prepare("en");
        while (!t.ready("en") && System.currentTimeMillis() - t0 < 40_000) Thread.sleep(50);
        Log.i("LiveSubs", "WEB ready " + t.ready("en") + " after " + (System.currentTimeMillis() - t0) + " ms");
        if (!t.ready("en")) return;
        long total = 0;
        int n = 0, ok = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(test.getAssets().open("lines.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String raw = t.translate(line, "en", "");
                long a = t.lastMs;
                String plain = Idioms.english().plain(TextTidy.clean(line));
                String shown = plain.equals(line) ? raw : t.translate(plain, "en", "");
                n++;
                if (raw != null) { ok++; total += a; }
                Log.i("LiveSubs", "WEB " + a + " ms | " + line + " | " + ArabicText.polish(raw)
                        + (plain.equals(line) ? "" : " | plain: " + ArabicText.polish(shown)));
            }
        }
        Log.i("LiveSubs", "WEB answered " + ok + "/" + n + ", average " + (ok == 0 ? 0 : total / ok) + " ms");
        t.close();
    }
}
