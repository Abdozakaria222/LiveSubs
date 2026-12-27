package com.abdo.livesubs.engine;

import android.content.Context;
import android.os.SystemClock;
import android.webkit.WebResourceResponse;

import com.abdo.livesubs.Journal;
import com.abdo.livesubs.core.Sentences;
import com.abdo.livesubs.core.Translator;

import org.json.JSONArray;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * English to Arabic without the internet: the model that Firefox uses, inside the APK. It was trained on
 * film subtitles among other things, so its lines read like subtitles. The engine (Bergamot) comes as
 * WebAssembly and runs in a worker of a hidden page, away from the app's own threads.
 */
public final class PocketTranslator implements Translator, HiddenPage.Owner {

    private static final String FOLDER = "translate/";

    private final Context ctx;
    private final HiddenPage page;
    private final CountDownLatch decided = new CountDownLatch(1);
    private volatile boolean up, failed;
    private boolean opened;
    private int crashes;
    public volatile String state = "off";
    public volatile long lastMs;

    public PocketTranslator(Context c) {
        ctx = c.getApplicationContext();
        page = new HiddenPage(c, this);
    }

    /** Loads the model if that has not happened yet and waits for it. @return false when this box cannot run it */
    public boolean prepare(long waitMs) throws InterruptedException {
        synchronized (this) {
            if (!opened) {
                opened = true;
                state = "loading";
                page.load(HiddenPage.ORIGIN + FOLDER + "index.html", null);
            }
        }
        return decided.await(waitMs, TimeUnit.MILLISECONDS) && up;
    }

    @Override public WebResourceResponse serve(String path) {
        String name = path.startsWith("/" + FOLDER) ? path.substring(1) : null;
        if (name != null && name.indexOf("..") < 0) {
            try {
                String mime = name.endsWith(".html") ? "text/html" : name.endsWith(".js") ? "text/javascript"
                        : name.endsWith(".wasm") ? "application/wasm" : "application/octet-stream";
                return new WebResourceResponse(mime, mime.startsWith("text") ? "utf-8" : null, ctx.getAssets().open(name));
            } catch (IOException ignored) { }
        }
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0]));
    }

    @Override public void up(String note) {
        Journal.add("pocket translator ready: " + note);
        state = "ready, " + note;
        up = true;
        decided.countDown();
    }

    @Override public void down(String why) {
        up = false;
        state = why;
        Journal.add("pocket translator: " + why);
        // the system may take the page's memory away; a real problem comes back at once and is final
        if (why.startsWith("page") && ++crashes <= 3) {
            page.main.postDelayed(() -> page.load(HiddenPage.ORIGIN + FOLDER + "index.html", null), 1500);
            return;
        }
        failed = true;
        decided.countDown();
    }

    @Override public boolean ready(String lang) { return up && !failed && lang.equals("en"); }

    @Override public String translate(String text, String lang, String before) throws Exception {
        if (!ready(lang)) return null;
        long t0 = SystemClock.elapsedRealtime();
        List<String> parts = Sentences.split(text);
        if (parts.isEmpty()) return "";
        HiddenPage.Question q = page.ask(new JSONArray(parts).toString());
        try {
            String r = q.answer.get(6, TimeUnit.SECONDS);
            lastMs = SystemClock.elapsedRealtime() - t0;
            if (r == null || r.isEmpty()) return null;
            JSONArray a = new JSONArray(r);
            List<String> arabic = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) arabic.add(a.getString(i));
            return Sentences.join(parts, arabic);
        } catch (TimeoutException e) {
            return null;
        } finally {
            page.forget(q);
        }
    }

    public void close() {
        up = false;
        failed = true;
        decided.countDown();
        page.close();
    }
}
