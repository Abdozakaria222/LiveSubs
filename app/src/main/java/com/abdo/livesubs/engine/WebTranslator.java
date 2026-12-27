package com.abdo.livesubs.engine;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.abdo.livesubs.Journal;
import com.abdo.livesubs.core.Translator;

import org.json.JSONObject;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Google's free Website Translator, the widget that web sites embed to show their pages in another
 * language. The sentences are put on a small page of our own, inside a normal WebView, and the widget
 * turns the page into Arabic. It uses Google's full online translation, which is far better than any model
 * that fits on a receiver. When it does not answer, the app rests it for a while and continues on the device.
 */
public final class WebTranslator implements Translator {

    private static final String ORIGIN = "https://livesubs.example/";
    private static final long FIRST_REST = 60_000, LONGEST_REST = 15 * 60_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context ctx;
    private final Map<Integer, CompletableFuture<String>> waiting = new ConcurrentHashMap<>();
    private WebView web;                                // main thread only
    private volatile String lang = "";
    private volatile boolean up;
    private volatile long restUntil;
    private long rest = FIRST_REST;
    private int missed;
    private int nextId = 1;
    public volatile long lastMs;

    public WebTranslator(Context c) { ctx = c.getApplicationContext(); }

    /** Opens the page for this source language. Safe to call again. */
    public void prepare(String source) {
        if (source.equals(lang)) return;
        lang = source;
        up = false;
        main.post(() -> open(source));
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void open(String source) {
        try {
            if (web != null) web.destroy();
            web = new WebView(ctx);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setAllowFileAccess(false);
            web.setWebViewClient(new WebViewClient());
            web.addJavascriptInterface(new Bridge(), "App");
            web.layout(0, 0, 1280, 720);
            web.loadDataWithBaseURL(ORIGIN, PAGE.replace("%LANG%", source), "text/html", "utf-8", null);
        } catch (RuntimeException e) {                  // this firmware has no WebView at all
            Journal.add("web translator", e);
            restUntil = Long.MAX_VALUE;
        }
    }

    private final class Bridge {
        @JavascriptInterface public void up() {
            if (!up) Journal.add("web translator ready");
            up = true;
        }
        @JavascriptInterface public void answer(int id, String text) {
            CompletableFuture<String> f = waiting.remove(id);
            if (f != null) f.complete(text);
        }
    }

    @Override public boolean ready(String source) {
        return up && source.equals(lang) && SystemClock.elapsedRealtime() >= restUntil;
    }

    @Override public String translate(String text, String source, String before) throws Exception {
        if (!ready(source)) return null;
        CompletableFuture<String> f = new CompletableFuture<>();
        int id;
        synchronized (this) { id = nextId++; }
        waiting.put(id, f);
        long t0 = SystemClock.elapsedRealtime();
        String js = "ask(" + id + "," + JSONObject.quote(text) + ")";
        main.post(() -> { if (web != null) web.evaluateJavascript(js, null); });
        try {
            String r = f.get(4, TimeUnit.SECONDS);
            lastMs = SystemClock.elapsedRealtime() - t0;
            missed = 0;
            rest = FIRST_REST;
            return r;
        } catch (TimeoutException e) {
            // silence means that the service is limited or the internet is slow: leave it in peace for a while
            if (++missed >= 3) {
                missed = 0;
                restUntil = SystemClock.elapsedRealtime() + rest;
                Journal.add("web translator rests for " + rest / 1000 + " s");
                rest = Math.min(LONGEST_REST, rest * 3);
            }
            return null;
        } finally {
            waiting.remove(id);
        }
    }

    public void close() {
        up = false;
        main.post(() -> {
            if (web != null) { web.destroy(); web = null; }
        });
    }

    private static final String PAGE = "<!doctype html><html lang='%LANG%'><head><meta charset='utf-8'><title>LiveSubs</title>"
            + "<script>document.cookie='googtrans=/%LANG%/ar;path=/';"
            + "function googleTranslateElementInit(){new google.translate.TranslateElement("
            + "{pageLanguage:'%LANG%',includedLanguages:'ar',autoDisplay:false},'g');}</script></head>"
            + "<body><div id='g' class='notranslate'></div><div id='box'></div><script>"
            + "var box=document.getElementById('box');"
            + "function ask(id,text){var p=document.createElement('p');p.textContent=text;box.appendChild(p);"
            + "var o=new MutationObserver(check);"
            + "function check(){var t=p.textContent;if(t!==text&&/[\\u0621-\\u064a]/.test(t)){o.disconnect();"
            + "if(id)App.answer(id,t);else App.up();setTimeout(function(){p.remove()},2000);}}"
            + "o.observe(p,{childList:true,subtree:true,characterData:true});"
            + "setTimeout(function(){o.disconnect();p.remove()},9000);}"
            + "ask(0,'Good morning, my friend. How are you today?');"
            + "</script><script src='https://translate.google.com/translate_a/element.js?cb=googleTranslateElementInit'></script>"
            + "</body></html>";
}
