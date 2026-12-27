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
import com.abdo.livesubs.speech.LangDetector;
import com.abdo.livesubs.speech.SherpaEngine;
import com.abdo.livesubs.speech.SpeechEngine;
import com.abdo.livesubs.speech.SpeechMeter;

import java.io.File;
import java.io.IOException;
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
    /** Mean log probability per token above which the recognizer clearly understands the language. */
    private static final float SURE = -0.45f;
    /** Below this, one to three words are nearly always music or shouting that sounded like speech. */
    private static final float NOISE = -1.3f;
    private static final int LID_RATE = 16000;
    /** In the player: how late the recognizer may be, and how far ahead of the picture it continues after that. */
    private static final int LATE_MS = 2000, AHEAD_MS = 2000;
    /** Working this much longer on the sound than it lasts, a box needs the lighter model at once. */
    private static final double HOPELESS = 1.5;

    private static final class Block {
        final float[] pcm; final double level; final long at; final int ms;
        Block(float[] pcm, double level, long at, int ms) { this.pcm = pcm; this.level = level; this.at = at; this.ms = ms; }
    }

    private final Context ctx;
    private final Prefs prefs;
    private final Output out;
    private final boolean realtime;             // false in the player, which runs a few seconds behind
    private final Pages pages;
    private final DeviceTranslator device;
    private final Pages.Remote web;             // null when the viewer wants everything on the device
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
    private volatile long retryAt;
    private long silentMs;
    private boolean gapReported;
    private long graceUntil;
    private int lagged;
    private long behindSince;
    private boolean lighterAsked;
    private volatile boolean hearing, wantLighter;
    private volatile boolean changeEnglish;     // the lighter model has arrived
    private volatile long playing = Long.MIN_VALUE;
    private final float[] lidRing = new float[LID_RATE * LanguageDirector.WINDOW_MS / 1000];
    private int lidPos, lidFill;
    private volatile boolean lidBusy;
    private LangDetector lid;                   // these two belong to lidThread
    private SpeechMeter meter;
    private boolean quiet;
    private float confidence = -9;
    private String told = "";

    // measurements for the diagnostics page
    public volatile double rtf;
    public volatile long lastDelayMs, sentences, dropped;
    public volatile String lastSource = "", lastArabic = "", lastBy = "", language = "", error = "";

    public LiveEngine(Context c, Prefs p, boolean realtime, Output out) {
        ctx = c.getApplicationContext();
        prefs = p;
        this.out = out;
        this.realtime = realtime;
        String chosen = p.lang().equals("auto") ? null : p.lang();
        director = new LanguageDirector(chosen, "en");
        int gap = realtime && p.live() ? 420 : 0;
        pages = new Pages(ctx);
        device = new DeviceTranslator(ctx, pages);
        web = p.online() ? pages.online : null;
        pipeline = new Pipeline(device, web, Idioms.english(), realtime ? 450 : 1500, gap, this);
        worker = new Thread(this::loop, "recognize");
        worker.start();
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
        playing = Long.MIN_VALUE;
        queue.clear();
        queue.add(new Block(null, 0, 0, 0));
        pipeline.clear();
    }

    /** In the player: what is on the screen now, on the clock that {@link #feed(short[], int, int, int, long)} gets. */
    public void playingAt(long ms) { playing = ms; }

    // ------------------------------------------------------------------ recognition thread

    private void loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);
        try {
            use(director.current());
        } catch (Throwable t) {
            fail(t);
        }
        hearing = true;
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
        lidThread.execute(() -> {
            if (lid != null) lid.close();
            if (meter != null) meter.close();
        });
        lidThread.shutdown();
    }

    private void step(Block b) throws IOException {
        if (b.pcm == null) {                    // flush marker
            if (engine != null) engine.reset();
            tracker.reset();
            silentMs = 0;
            return;
        }
        if (realtime) dropWhenLate();
        else if (tooLate(b)) return;

        if (b.level > SOUND) {
            silentMs = 0;
            gapReported = false;
        } else {
            silentMs += b.ms;
            // television sound never stops dead for a second, except while the channel is being changed
            if (silentMs > 1100 && !gapReported) {
                gapReported = true;
                director.channelMayHaveChanged();
                lidFill = lidPos = 0;               // the old channel has no say in the language of the new one
            }
        }

        String lang = director.current();
        if (!lang.equals(wantLang)) use(lang);
        if (readyModel != null && readyLang.equals(wantLang)) load(readyLang, readyModel);
        if (engine == null && lang.equals(failedLang) && SystemClock.elapsedRealtime() > retryAt) {
            failedLang = "";                    // perhaps the internet is back
            use(lang);
        }
        if (changeEnglish) changeEnglish();
        if (wantLighter) { wantLighter = false; lighter(); }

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
        int waiting = backlogMs();
        // a box that stays behind for ten seconds will not catch up by itself
        long now = SystemClock.elapsedRealtime();
        if (waiting < 1000) behindSince = 0;
        else if (behindSince == 0) behindSince = now;
        else if (now - behindSince > 10_000) lighter();
        if (waiting < 3500) return;
        while (waiting > 400) {
            Block q = queue.poll();
            if (q == null) break;
            waiting -= q.ms;
            dropped += q.ms;
        }
        if (engine != null) engine.reset();
        tracker.reset();
        behindSince = 0;
        if (++lagged < 2 && rtf < HOPELESS) return;
        if (engineLang.equals("en") && !prefs.light()) lighter();
        else if (lagged == 2) out.status(BUSY, 5000);
    }

    /**
     * In the player: a voice that was heard seconds ago needs no subtitle any more. Without this, a box that is
     * a little too slow would fall further behind all the time and never show a line in time again.
     */
    private boolean tooLate(Block b) {
        long now = playing;
        if (now == Long.MIN_VALUE || b.at > now - LATE_MS) return false;
        int skipped = b.ms;
        for (Block q; (q = queue.peek()) != null && q.pcm != null && q.at < now + AHEAD_MS; ) {
            queue.poll();
            skipped += q.ms;
        }
        dropped += skipped;
        Journal.add("player: " + skipped + " ms skipped, rtf " + Math.round(rtf * 100) / 100.0);
        if (engine != null) engine.reset();
        tracker.reset();
        if (SystemClock.elapsedRealtime() > graceUntil && (++lagged >= 2 || rtf > HOPELESS)) lighter();
        return true;
    }

    private int backlogMs() {
        int ms = 0;
        for (Block q : queue) ms += q.ms;
        return ms;
    }

    /** True once the recognizer is running and has worked through what it was given. */
    public boolean caughtUp() { return hearing && backlogMs() < 800; }

    /** The player reports that its subtitles keep arriving after the voice. */
    public void tooSlow() { wantLighter = true; }

    private static final String BUSY = "المعالج مشغول، قد تتأخر الترجمة قليلًا";

    /** This box is too slow for the large English model: fetch the small one once and change over. */
    private void lighter() {
        if (lighterAsked || !engineLang.equals("en")) return;
        lighterAsked = true;
        if (prefs.light() && ModelStore.hasLight(ctx)) return;                 // already using it
        Journal.add("asking for the lighter model, rtf " + rtf);
        loadThread.execute(() -> {
            Process.setThreadPriority(5);                       // the box has its hands full as it is
            try {
                ModelStore.light(ctx, pct -> {
                    if (pct == 100) out.status("أجهّز المحرّك الأخف…", 4000);           // unpacking takes a while
                    else if (pct % 10 == 0) out.status("أنزّل محرّكًا أخف يناسب هذا المعالج: " + pct + "٪", 0);
                });
                prefs.put(Prefs.LIGHT, true);
                changeEnglish = true;
                out.status("تم التبديل إلى المحرّك الأخف", 3000);
            } catch (Exception e) {
                error = "lighter model: " + e;
                Journal.add("lighter model", e);
                out.status(BUSY, 5000);
            } finally {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);
            }
        });
    }

    private void changeEnglish() throws IOException {
        changeEnglish = false;
        if (english != null) { english.close(); english = null; }
        if (!engineLang.equals("en")) return;
        engine.close();
        engine = null;
        engineLang = "";
        load("en", englishModel());
    }

    private File englishModel() throws IOException {
        return prefs.light() && ModelStore.hasLight(ctx) ? ModelStore.light(ctx, null) : ModelStore.bundled(ctx, "en");
    }

    // ------------------------------------------------------------------ language

    private void use(String lang) {
        wantLang = lang;
        language = lang;
        pipeline.language(lang);
        director.mode(lang.equals("en") ? LanguageDirector.SURE
                : lang.equals("ar") || Langs.find(lang) == null ? LanguageDirector.IDLE : LanguageDirector.GUESSING);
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
            boolean first = realtime && engine == null && english == null;
            if (first) out.status(ModelStore.unpacked(ctx, "en") ? "أجهّز الترجمة…" : "أول تشغيل: أجهّز الملفات…", 0);
            try {
                load(lang, lang.equals("en") ? englishModel() : ModelStore.language(ctx, l, null));
                if (lang.equals("en") && prefs.light() && !ModelStore.hasLight(ctx)) lighter();     // chosen in the settings
                if (!lang.equals("en")) say("لغة القناة: " + l.name, 3000);
                else if (first) out.status("الترجمة جاهزة", 1500);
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
                retryAt = SystemClock.elapsedRealtime() + 60_000;
                error = "download " + l.code + ": " + e;
                out.status("تعذّر تنزيل حزمة " + l.name + "، تحقق من الإنترنت", 6000);
            }
        });
    }

    private void load(String lang, File dir) {
        readyModel = null;
        if (!running || lang.equals(engineLang) && engine != null) return;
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
        // what was said while the model was loading would only appear late, on top of the next sentences
        if (realtime) for (int left = backlogMs(); left > 1500; ) {
            Block q = queue.poll();
            if (q == null) break;
            left -= q.ms;
        }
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
                File dir = ModelStore.bundled(ctx, "lid");
                if (meter == null) meter = new SpeechMeter(new File(dir, "vad.onnx"));
                int speech = meter.speechMs(w);
                if (speech < 2500) {                    // music, applause, a fight: ask again a little later
                    if (!quiet) Journal.add("only " + speech + " ms of speech, language not asked");
                    quiet = true;
                    director.detected(null);
                    lidBusy = false;
                    return;
                }
                if (lid == null) lid = new LangDetector(dir, 2);
                code = lid.detect(w);
            } catch (Throwable t) {
                error = "language: " + t;
                Journal.add("language detection", t);
            }
            // songs and noise come out as rare languages; such answers are ignored
            boolean plausible = code != null && (code.equals("ar") || Langs.find(code) != null);
            quiet = false;
            Journal.add("heard language " + code);
            director.detected(plausible ? code : null);
            // the next question comes in three quarters of a minute; until then its memory is better used elsewhere
            if (lid != null && plausible && !code.equals("ar") && code.equals(director.current())) { lid.close(); lid = null; }
            lidBusy = false;
        });
    }

    private boolean canTranslate(String lang) { return device.ready(lang) || web != null && web.ready(lang); }

    private void prepareTranslation(String lang) {
        if (web != null) web.prepare(lang);
        if (device.ready(lang)) return;
        loadThread.execute(() -> {
            // usually ready in a moment; only a real download is worth a message
            try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            if (!running || !lang.equals(wantLang) || canTranslate(lang)) return;
            out.status("تجهيز الترجمة لأول مرة…", 0);
            for (int i = 0; i < 600 && running && lang.equals(wantLang); i++) {
                if (canTranslate(lang)) { out.status("الترجمة جاهزة", 2000); return; }
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
            }
        });
        loadThread.execute(() -> {
            while (running && lang.equals(wantLang)) {
                try {
                    device.prepare(lang);
                    return;
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    error = "translation model: " + e;
                    Journal.add("device translation", e);
                    if (!canTranslate(lang)) out.status("تجهيز ترجمة هذه اللغة يحتاج إلى الإنترنت مرة واحدة", 0);
                    try { Thread.sleep(10_000); } catch (InterruptedException x) { return; }
                }
            }
        });
    }

    /** For the diagnostics page. */
    public String translators() {
        return "Google online: " + (web == null ? "off" : web.state + ", " + web.lastMs + " ms, " + web.answers + " answers")
                + "; built in: " + pages.pocket.state + ", " + pages.pocket.lastMs + " ms";
    }

    // ------------------------------------------------------------------ text

    @Override public void onText(String[] tokens, long[] times, float[] probs, long now, boolean endpoint) {
        for (SentenceTracker.Piece p : tracker.update(tokens, times, now, endpoint)) {
            float c = average(times, probs, p);
            int words = TextTidy.countWords(p.text);
            if (p.closed) {
                director.sentence(c, words);
                confidence = c;
            }
            if (engineLang.equals("en") && words <= 3 && c < NOISE && Idioms.english().lines(TextTidy.clean(p.text)) == null) {
                if (p.closed) out.done(p, p.text, "");          // a wrong subtitle is worse than none
                continue;
            }
            // before the language is certain, only show what was clearly understood
            if (director.locked() || confidence > SURE || c > SURE && words >= 3) pipeline.submit(p);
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

    @Override public void unavailable() { out.status("الترجمة غير متاحة الآن، تحقق من اتصال الإنترنت", 4000); }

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
        device.close();
        pages.close();
    }
}
