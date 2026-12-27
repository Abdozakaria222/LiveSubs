package com.abdo.livesubs;

import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import com.abdo.livesubs.core.ArabicText;
import com.abdo.livesubs.core.Idioms;
import com.abdo.livesubs.core.TextTidy;
import com.abdo.livesubs.engine.DeviceTranslator;
import com.abdo.livesubs.engine.Pages;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Writes "English / word for word / what the app shows" for many film lines, so that a person can judge them. */
public final class TranslateTest {

    @Test public void filmLines() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context test = InstrumentationRegistry.getInstrumentation().getContext();
        Pages pages = new Pages(app);
        DeviceTranslator t = new DeviceTranslator(app, pages);
        long t0 = System.currentTimeMillis();
        t.prepare("en");
        Log.i("LiveSubs", "TRANSLATE ready after " + (System.currentTimeMillis() - t0) + " ms, built-in model: " + pages.pocket.state);
        assertTrue("the built-in model must work here", pages.pocket.ready("en"));
        Idioms idioms = Idioms.english();
        StringBuilder out = new StringBuilder();
        long total = 0;
        int n = 0, arabic = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(test.getAssets().open("lines.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String raw = t.translate(line, "en", "");
                String clean = TextTidy.clean(line);
                String ready = idioms.lines(clean);
                String plain = idioms.plain(clean);
                long a = System.nanoTime();
                String shown = ArabicText.polish(ready != null ? ready : t.translate(plain, "en", ""));
                total += System.nanoTime() - a;
                n++;
                if (ArabicText.isArabic(shown)) arabic++;
                out.append(line).append('\n').append("  raw   ").append(raw).append('\n')
                        .append("  plain ").append(ready != null ? "(ready line)" : plain).append('\n')
                        .append("  shown ").append(shown).append("\n\n");
            }
        }
        out.append("average ").append(total / n / 1000).append(" us per line\n");
        // another language goes through ML Kit, which fetches its model first
        try {
            t0 = System.currentTimeMillis();
            t.prepare("fr");
            out.append("fr ready after ").append(System.currentTimeMillis() - t0).append(" ms: ")
                    .append(t.translate("Je ne sais pas où il est, mais je vais le trouver.", "fr", "")).append('\n');
        } catch (Exception e) {
            out.append("fr failed: ").append(e).append('\n');
        }
        File f = new File(app.getExternalFilesDir(null), "translations.txt");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(out.toString().getBytes(StandardCharsets.UTF_8)); }
        Log.i("LiveSubs", "TRANSLATE wrote " + f + ", " + total / n / 1000 + " us per line");
        t.close();
        pages.close();
        assertTrue(arabic + "/" + n, arabic >= n - 2);
    }
}
