package com.abdo.livesubs.engine;

import android.content.Context;
import android.os.Process;
import android.os.SystemClock;

import com.abdo.livesubs.Journal;
import com.abdo.livesubs.Langs;
import com.abdo.livesubs.Prefs;
import com.abdo.livesubs.core.AudioPrep;
import com.abdo.livesubs.core.Idioms;
import com.abdo.livesubs.core.LanguageDirector;
import com.abdo.livesubs.core.Pipeline;
import com.abdo.livesubs.core.SentenceTracker;
import com.abdo.livesubs.core.TextTidy;
import com.abdo.livesubs.core.Translator;
import com.abdo.livesubs.speech.LangDetector;
import com.abdo.livesubs.speech.SherpaEngine;
import com.abdo.livesubs.speech.SpeechEngine;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Sound in, Arabic subtitles out. Used by the live overlay, by the player and by a phone that listens for
 * a receiver; only the way the result is shown differs.
 */
public final class LiveEngine implements SpeechEngine.Listener, Pipeline.Sink {

    public interface Output {
        void partial(long id, String arabic);
        void done(SentenceTracker.Piece piece, String source, String arabic);
        /** A short message for the viewer; {@code ms} 0 removes it. */
        void status(String text, int ms);
    }

    private static final double SOUND = 0.0012;
    private static final int LID_RATE = 16000;

    private static final class Block {
        final float[] pcm; final double level; final long at; final int ms;
        Block(float[] pcm, double level, long at, int ms) { this.pcm = pcm; this.level = level; this.at = at; this.ms = ms; }
    }

    private final Context ctx;
    private final Prefs prefs;
    private final Output out;
    private final boolean realtime;             // false in the player: never drop anything
    private final MlKitTranslator mlkit = new MlKitTranslator();
    private final Pipeline pipeline;
    private final LanguageDirector director;
    private final SentenceTracker tracker = new SentenceTracker();
    private final LinkedBlockingQueue<Block> queue = new LinkedBlockingQueue<>();
    private final Thread worker;
    private final ExecutorService lidThread = Executors.newSingleThreadExecutor();
    private final ExecutorService loadThread = Executors.newCachedThreadPool();
    private volatile boolean running = true;

    // capture thread
    private AudioPrep prep;
    private int prepRate, prepChannels;
    private long clock = -1;                    // audio clock in ms, when the caller does not supply one
    private double clockRest;

    // recognition thread
    private SpeechEngine engine;
    private SpeechEngine english;               // parked while another language is on
    private String engineLang = "";
    private String wantLang = "";
    private volatile File readyModel;           // finished download
    private volatile String readyLang = "", failedLang = "";
    private long silentMs;
    private boolean gapReported;
    private long graceUntil;
    private int lagged;
    private final float[] lidRing = new float[LID_RATE * LanguageDirector.WINDOW_MS / 1000];
    private int lidPos, lidFill;
    private volatile boolean lidBusy;
    private LangDetector lid;
    private float confidence = -9;
    private String told = "";

    // measurements for the diagnostics page
    public volatile double rtf;
    public volatile long lastDelayMs, sentences, dropped;
    public volatile String lastSource = "", lastArabic = "", lastBy = "", language = "", error = "";

    public LiveEngine(Context c, Prefs p, Translator online, boolean realtime, Output out) {
        ctx = c.getApplicationContext();
        prefs = p;
        this.out = out;
        this.realtime = realtime;
        String chosen = p.lang().equals("auto") ? null : p.lang();
        director = new LanguageDirector(chosen, "en");
        int gap = realtime && p.live() ? 420 : 0;
        pipeline = new Pipeline(mlkit, online, Idioms.english(), realtime ? 450 : 1500, gap, this);
        worker = new Thread(this::loop, "recognize");
        worker.start();
        prepareTranslation("en");
    }

    // ------------------------------------------------------------------ input

    /** Live sound; the clock simply counts what arrives. */
    public void feed(short[] d, int frames, int rate, int channels) { feed(d, frames, rate, channels, -1); }

    /** @param atMs position of the first frame on the media clock, or -1 for live sound */
    public void feed(short[] d, int frames, int rate, int channels, long atMs) {
        if (!running || frames <= 0) return;
        if (prep == null || rate != prepRate || channels != prepChannels) {
            prep = new AudioPrep(rate, channels);
            prepRate = rate;
            prepChannels = channels;
        }
        long at;
        double ms = frames * 1000.0 / rate;
        if (atMs >= 0) {
            at = atMs;
        } else {
            if (clock < 0) clock = SystemClock.elapsedRealtime();
            at = clock;
            clockRest += ms;
            clock += (long) clockRest;
            clockRest -= (long) clockRest;
        }
        float[] x = prep.process(d, frames);
        queue.add(new Block(x, prep.level(), at, (int) Math.round(ms)));
    }

    /** The picture jumped (seek, new channel in the player): forget everything heard so far. */
    public void flush() {
        queue.clear();
        queue.add(new Block(null, 0, 0, 0));
        pipeline.clear();
    }

    // ------------------------------------------------------------------ recognition thread

    private void loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);
        try {
            use(director.current());
        } catch (Throwable t) {
            fail(t);
        }
        while (running) {
            Block b;
            try { b = queue.poll(400, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { break; }
            if (b == null) continue;
            try {
                step(b);
            } catch (Throwable t) {
                fail(t);
            }
        }
        if (engine != null) engine.close();
        if (english != null) english.close();
        if (lid != null) lidThread.execute(() -> lid.close());
        lidThread.shutdown();
    }

    private void step(Block b) {
        if (b.pcm == null) {                    // flush marker
            if (engine != null) engine.reset();
            tracker.reset();
            silentMs = 0;
            return;
        }
        if (realtime) dropWhenLate();

        if (b.level > SOUND) {
            silentMs = 0;
            gapReported = false;
        } else {
            silentMs += b.ms;
            // television sound never stops dead for a second, except while the channel is being changed
            if (silentMs > 1100 && !gapReported) {
                gapReported = true;
                director.channelMayHaveChanged();
            }
        }

        String lang = director.current();
        if (!lang.equals(wantLang)) use(lang);
        if (readyModel != null && readyLang.equals(wantLang)) load(readyLang, readyModel);

        if (silentMs == 0) {
            remember(b.pcm);
            if (director.heard(b.ms) && !lidBusy) detect();
        }
        if (engine == null || silentMs > 2800) return;      // the engine has closed its segment by then
        long t0 = System.nanoTime();
        engine.accept(b.pcm, b.at);
        double took = (System.nanoTime() - t0) / 1e6;
        rtf = rtf * 0.985 + took / Math.max(1, b.ms) * 0.015;
    }

    /** Live subtitles that lag are worthless: skip ahead when the box cannot keep up. */
    private void dropWhenLate() {
        if (SystemClock.elapsedRealtime() < graceUntil) return;
        int waiting = 0;
        for (Block q : queue) waiting += q.ms;
        if (waiting < 3500) return;
        while (waiting > 400) {
            Block q = queue.poll();
            if (q == null) break;
            waiting -= q.ms;
            dropped += q.ms;
        }
        if (engine != null) engine.reset();
        tracker.reset();
        if (++lagged == 3) out.status("المعالج مشغول، قد تتأخر الترجمة قليلًا", 5000);
    }

    // ------------------------------------------------------------------ language

    private void use(String lang) {
        wantLang = lang;
        language = lang;
        pipeline.language(lang);
        if (lang.equals("ar")) {
            drop();
            say("القناة بالعربية", 3500);
            return;
        }
        Langs.Lang l = Langs.find(lang);
        if (l == null) {
            drop();
            say("لغة القناة: " + Langs.name(lang) + " (غير مدعومة حاليًا)", 5000);
            return;
        }
        prepareTranslation(lang);
        if (ModelStore.has(ctx, l)) {
            try {
                load(lang, ModelStore.language(ctx, l, null));
                if (!lang.equals("en")) say("لغة القناة: " + l.name, 3000);
            } catch (Exception e) {
                fail(e);
            }
        } else if (!lang.equals(failedLang)) {
            drop();
            fetch(l);
        }
    }

    private void fetch(Langs.Lang l) {
        out.status("لغة القناة: " + l.name + "، جارٍ تنزيل حزمتها (" + l.megabytes + " م.ب)", 0);
        loadThread.execute(() -> {
            try {
                File dir = ModelStore.language(ctx, l, pct -> {
                    if (pct % 5 == 0) out.status("تنزيل حزمة " + l.name + ": " + pct + "٪", 0);
                });
                readyLang = l.code;
                readyModel = dir;
                out.status("تم تجهيز " + l.name, 2500);
            } catch (Exception e) {
                failedLang = l.code;
                error = "download " + l.code + ": " + e;
                out.status("تعذّر تنزيل حزمة " + l.name + "، تحقق من الإنترنت", 6000);
            }
        });
    }

    private void load(String lang, File dir) {
        readyModel = null;
        if (lang.equals(engineLang) && engine != null) return;
        drop();
        long t0 = SystemClock.elapsedRealtime();
        try {
            if (lang.equals("en")) {
                engine = english != null ? english : new SherpaEngine(dir, threads(), 700, this);
                english = null;
            } else {
                engine = new VoskEngine(dir, lang, this);
            }
            engineLang = lang;
        } catch (Exception e) {
            fail(e);
        }
        Journal.add("loaded " + lang + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
        graceUntil = SystemClock.elapsedRealtime() + 6000;      // time to work off what piled up meanwhile
        tracker.reset();
    }

    /** English is kept in memory, because viewers hop between Arabic and English channels all the time. */
    private void drop() {
        if (engine != null) {
            if (engineLang.equals("en")) { engine.reset(); english = engine; }
            else engine.close();
        }
        engine = null;
        engineLang = "";
        tracker.reset();
    }

    private int threads() {
        int t = prefs.threads();
        if (t > 0) return t;
        int cores = Runtime.getRuntime().availableProcessors();
        return cores >= 8 ? 4 : cores >= 4 ? 3 : Math.max(1, cores - 1);
    }

    private void remember(float[] x) {
        for (float v : x) {
            lidRing[lidPos] = v;
            if (++lidPos == lidRing.length) lidPos = 0;
        }
        lidFill = Math.min(lidRing.length, lidFill + x.length);
    }

    private void detect() {
        float[] w = new float[lidFill];
        int from = (lidPos - lidFill + lidRing.length) % lidRing.length;
        for (int i = 0; i < w.length; i++) w[i] = lidRing[(from + i) % lidRing.length];
        lidBusy = true;
        lidThread.execute(() -> {
            String code = null;
            try {
                if (lid == null) lid = new LangDetector(ModelStore.bundled(ctx, "lid"), 2);
                code = lid.detect(w);
            } catch (Throwable t) {
                error = "language: " + t;
                Journal.add("language detection", t);
            }
            // songs and noise come out as rare languages; such answers are ignored
            boolean plausible = code != null && (code.equals("ar") || Langs.find(code) != null);
            Journal.add("heard language " + code);
            director.detected(plausible ? code : null);
            lidBusy = false;
        });
    }

    private void prepareTranslation(String lang) {
        if (mlkit.ready(lang)) return;
        loadThread.execute(() -> {
            // usually ready in a moment; only a real download is worth a message
            try { Thread.sleep(2500); } catch (InterruptedException e) { return; }
            if (running && !mlkit.ready(lang)) out.status("تجهيز ترجمة جوجل لأول مرة…", 0);
        });
        loadThread.execute(() -> {
            long t0 = SystemClock.elapsedRealtime();
            for (int i = 0; i < 6 && running; i++) {
                try {
                    mlkit.prepare(lang);
                    if (SystemClock.elapsedRealtime() - t0 > 2500) out.status("الترجمة جاهزة", 2000);
                    return;
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    error = "translation model: " + e;
                    Journal.add("ML Kit", e);
                    out.status("تنزيل ترجمة جوجل يحتاج إلى الإنترنت (مرة واحدة)", 0);
                    try { Thread.sleep(8000); } catch (InterruptedException x) { return; }
                }
            }
        });
    }

    // ------------------------------------------------------------------ text

    @Override public void onText(String[] tokens, long[] times, float[] probs, long now, boolean endpoint) {
        for (SentenceTracker.Piece p : tracker.update(tokens, times, now, endpoint)) {
            if (p.closed) {
                float c = average(times, probs, p);
                director.sentence(c, TextTidy.countWords(p.text));
                confidence = c;
            }
            // before the language is certain, only show what was clearly understood
            if (director.locked() || confidence > -0.45f) pipeline.submit(p);
        }
    }

    private static float average(long[] times, float[] probs, SentenceTracker.Piece p) {
        double s = 0;
        int n = 0;
        for (int i = 0; i < probs.length && i < times.length; i++) {
            if (times[i] >= p.startMs && times[i] <= p.endMs) { s += probs[i]; n++; }
        }
        return n == 0 ? 0 : (float) (s / n);
    }

    @Override public void partial(long id, String arabic) { out.partial(id, arabic); }

    @Override public void done(SentenceTracker.Piece p, String source, String arabic, String by, long tookMs) {
        sentences++;
        lastSource = source;
        lastArabic = arabic;
        lastBy = by;
        if (realtime && clock > 0) lastDelayMs = Math.max(0, clock - p.endMs);
        Journal.add("[" + by + " " + tookMs + " ms, " + lastDelayMs + " ms after speech] " + source + " => " + arabic);
        out.done(p, source, arabic);
    }

    @Override public void unavailable() { }

    // ------------------------------------------------------------------ misc

    private void say(String s, int ms) {
        if (s.equals(told)) return;
        told = s;
        out.status(s, ms);
    }

    private void fail(Throwable t) {
        error = String.valueOf(t);
        Journal.add("engine", t);
        say("حدث خطأ في محرك التعرّف: " + t.getMessage(), 6000);
    }

    public void close() {
        running = false;
        worker.interrupt();
        pipeline.close();
        loadThread.shutdownNow();
        mlkit.close();
    }
}
