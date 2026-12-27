package com.abdo.livesubs.engine;

import android.content.Context;
import android.os.SystemClock;
import android.webkit.WebResourceResponse;

import com.abdo.livesubs.BuildConfig;
import com.abdo.livesubs.Journal;
import com.abdo.livesubs.core.Translator;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Google's free Website Translator, the widget that web sites embed to show their pages in another
 * language. The sentences are put on a small page of our own, inside a normal WebView, and the widget
 * turns the page into Arabic. That is Google's full online translation, far better than any model that
 * fits on a receiver. When it stops answering it is left in peace for a while, longer every time, and the
 * translation on the device takes over.
 */
final class WebTranslator implements Translator, HiddenPage.Owner {

    private static final long PATIENCE = 4000, FIRST_REST = 60_000, LONGEST_REST = 20 * 60_000;
    /** After this many sentences the page is opened afresh, so that it never grows for hours. */
    private static final int PAGE_LIFE = 700;

    private final HiddenPage page;
    private volatile String lang = "";
    private volatile boolean up, closed;
    private volatile int asked;
    private long rest = FIRST_REST;                     // main thread
    private int visit;                                  // main thread; marks timers of older pages
    volatile long lastMs, answers;
    volatile String state = "off";

    WebTranslator(Context c) { page = new HiddenPage(c, this); }

    String language() { return lang; }

    /** Opens the page for this source language. Safe to call again. */
    void prepare(String source) {
        if (source.equals(lang)) return;
        lang = source;
        page.main.post(this::open);
    }

    private void open() {
        if (closed) return;
        up = false;
        asked = 0;
        state = "opening";
        int mine = ++visit;
        String code = lang.equals("zh") ? "zh-CN" : lang.equals("he") ? "iw" : lang;
        page.load(HiddenPage.ORIGIN, PAGE.replace("%LANG%", code).replace("%HELLO%", hello())
                .replace("%DEBUG%", String.valueOf(BuildConfig.DEBUG)));
        page.main.postDelayed(() -> { if (!up && mine == visit) rest("no answer"); }, 20_000);
    }

    /** Main thread. The service is limited or there is no internet: try again later. */
    private void rest(String why) {
        up = false;
        int mine = ++visit;
        state = why + (page.complaint.isEmpty() ? "" : " (" + page.complaint + ")") + ", next try in " + rest / 1000 + " s";
        Journal.add("Google online: " + state);
        page.main.postDelayed(() -> { if (mine == visit) open(); }, rest);
        rest = Math.min(LONGEST_REST, rest * 3);
    }

    /** One sentence stayed without an answer. Before the next one a fresh greeting must come back translated. */
    private void doubt() {
        if (!up || closed) return;
        up = false;
        state = "checking";
        int mine = ++visit;
        page.run(hello());
        page.main.postDelayed(() -> { if (!up && mine == visit) rest("no answer"); }, 8000);
    }

    /** A sentence with a new number every time: an old answer from the page's own memory would prove nothing. */
    private static String hello() {
        return "ask(0,'Good morning, my friend. This is message number " + SystemClock.elapsedRealtime() % 1_000_000 + ".')";
    }

    @Override public void up(String note) {
        page.main.post(() -> {
            if (!up) Journal.add("Google online: ready");
            up = true;
            state = "ready";
        });
    }

    @Override public void down(String why) {
        page.main.post(() -> {
            if (why.startsWith("no WebView")) { closed = true; up = false; state = why; }
            else rest(why);
        });
    }

    /**
     * Web views from the time of Android 9 load our made-up address into the widget's own small frames. Without
     * an answer they would show an error page there, and the widget stops when it is not allowed to touch that.
     */
    @Override public WebResourceResponse serve(String path, boolean main) {
        return main ? null : new WebResourceResponse("text/html", "utf-8",
                new ByteArrayInputStream("<!doctype html><title></title>".getBytes(StandardCharsets.US_ASCII)));
    }

    /** Styles, pictures and fonts are for the eye. */
    @Override public boolean needless(String host, String path) {
        return host.startsWith("fonts.") || path.contains("/ss/") || path.matches(".*\\.(css|png|gif|jpg|svg|ico|woff2?|ttf)$");
    }

    @Override public boolean ready(String source) { return up && !closed && source.equals(lang); }

    @Override public String translate(String text, String source, String before) throws Exception {
        if (!ready(source)) return null;
        long t0 = SystemClock.elapsedRealtime();
        HiddenPage.Question q = page.ask(text);
        try {
            String r = q.answer.get(PATIENCE, TimeUnit.MILLISECONDS);
            lastMs = SystemClock.elapsedRealtime() - t0;
            if (++answers % 20 == 0) page.main.post(() -> rest = FIRST_REST);
            if (++asked >= PAGE_LIFE) page.main.post(() -> { if (asked >= PAGE_LIFE) open(); });
            return r;
        } catch (TimeoutException e) {
            if (page.forget(q)) page.main.post(this::doubt);
            return null;
        }
    }

    void close() {
        closed = true;
        up = false;
        page.close();
    }

    /**
     * The page. Chrome slows the clock of pages that nobody sees down to one tick per second, and the widget
     * collects its work with timers. A worker's clock keeps its pace, so the page takes its timers from there.
     */
    private static final String PAGE = "<!doctype html><html lang='%LANG%'><head><meta charset='utf-8'><title>LiveSubs</title><script>"
            + "(function(){var next=1,jobs={};"
            + "var clock=new Worker(URL.createObjectURL(new Blob(["
            + "'onmessage=function(e){var m=e.data;setTimeout(function(){postMessage(m[0])},m[1])}'])));"
            + "clock.onmessage=function(e){var j=jobs[e.data];if(j){delete jobs[e.data];j[0].apply(window,j[1])}};"
            + "var plain=window.setTimeout.bind(window),stop=window.clearTimeout.bind(window);"
            + "window.setTimeout=function(f,ms){if(typeof f!=='function')return plain(f,ms);"
            + "var id=1e9+next++;jobs[id]=[f,Array.prototype.slice.call(arguments,2)];clock.postMessage([id,+ms||0]);return id};"
            + "window.clearTimeout=function(id){if(id>=1e9)delete jobs[id];else stop(id)};})();"
            + "document.cookie='googtrans=/%LANG%/ar;path=/';"
            + "function googleTranslateElementInit(){new google.translate.TranslateElement("
            + "{pageLanguage:'%LANG%',includedLanguages:'ar',autoDisplay:false},'g');}</script></head>"
            // fully transparent: laid out like any page, but nothing is ever painted
            + "<body style='opacity:0'><div id='g' class='notranslate'></div><div id='box'></div><script>"
            + "var box=document.getElementById('box');"
            + "function ask(id,text){var from=performance.now(),p=document.createElement('p');p.textContent=text;box.appendChild(p);"
            + "var o=new MutationObserver(check);"
            + "function check(){var t=p.textContent;if(t!==text&&/[\\u0621-\\u064a]/.test(t)){o.disconnect();"
            + "if(id)App.answer(id,t);else App.up('');tell(from);setTimeout(function(){p.remove()},2000);}}"
            + "o.observe(p,{childList:true,subtree:true,characterData:true});"
            + "setTimeout(function(){o.disconnect();p.remove()},9000);}"
            // where the time went: until the request left, on the network, until the page changed
            + "function tell(from){if(!%DEBUG%)return;var now=performance.now(),l=performance.getEntriesByType('resource'),"
            + "r=l[l.length-1];performance.clearResourceTimings();"
            + "App.note(r?'left after '+Math.round(r.startTime-from)+', network '+Math.round(r.duration)+', shown after '"
            + "+Math.round(now-r.startTime-r.duration)+' ms, '+l.length+' requests, '+document.visibilityState:'no request');}"
            + "if(%DEBUG%)[2,6,12].forEach(function(s){setTimeout(function(){App.note('after '+s+' s: cookie '+document.cookie"
            + "+', google '+(window.google&&google.translate?Object.keys(google.translate).join(','):'none')+', '+document.visibilityState"
            + "+', '+box.textContent.slice(0,50)+' | '+performance.getEntriesByType('resource').map(function(r){"
            + "return r.name.split('?')[0].split('/').slice(2,5).join('/')+':'+Math.round(r.startTime)+'+'+Math.round(r.duration)}).join(' '))},s*1000)});"
            + "%HELLO%</script>"
            + "<script src='https://translate.google.com/translate_a/element.js?cb=googleTranslateElementInit'></script>"
            + "</body></html>";
}
