package com.abdo.livesubs.engine;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.abdo.livesubs.BuildConfig;
import com.abdo.livesubs.Journal;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A web page that nobody sees. It defines {@code ask(id, text)} and answers through {@code App.answer(id, text)};
 * {@code App.up(note)} says that it works, {@code App.down(why)} that it cannot. The WebView itself is only
 * touched on the main thread, everything else may be called from anywhere.
 */
final class HiddenPage {

    interface Owner {
        void up(String note);
        void down(String why);
        /** Content for an address below {@link #ORIGIN}, or null for the normal way. {@code main} is the page itself. */
        default WebResourceResponse serve(String path, boolean main) { return null; }
        /** True for things that only a page on the screen would need. */
        default boolean needless(String host, String path) { return false; }
    }

    static final String HOST = "livesubs.example", ORIGIN = "https://" + HOST + "/";

    final Handler main = new Handler(Looper.getMainLooper());
    private final Context ctx;
    private final Owner owner;
    private final Map<Integer, CompletableFuture<String>> waiting = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private WebView web;                        // main thread only
    /** The last error that the page's scripts have run into. */
    volatile String complaint = "";

    HiddenPage(Context c, Owner owner) {
        ctx = c.getApplicationContext();
        this.owner = owner;
    }

    /** Opens a page: its text, or null to fetch {@code url} through {@link Owner#serve}. */
    void load(String url, String html) {
        main.post(() -> {
            try {
                destroy();
                complaint = "";
                web = create();
                if (html == null) web.loadUrl(url);
                else web.loadDataWithBaseURL(url, html, "text/html", "utf-8", null);
            } catch (Throwable t) {             // some receivers come without any WebView
                Journal.add("no web view", t);
                owner.down("no WebView: " + t);
            }
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView create() {
        WebView w = new WebView(ctx);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // the page is never on the screen, but its work is as important as the subtitles
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        w.addJavascriptInterface(new Bridge(), "App");
        w.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String host = String.valueOf(r.getUrl().getHost()), path = String.valueOf(r.getUrl().getPath());
                if (BuildConfig.DEBUG) Journal.add("page: " + r.getMethod() + " " + host + path);
                if (HOST.equals(host)) return owner.serve(path, r.isForMainFrame());
                return owner.needless(host, path)
                        ? new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0])) : null;
            }
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                boolean mine = v == web;
                if (mine) web = null;
                v.destroy();
                if (mine) owner.down(d.didCrash() ? "page crashed" : "page was closed by the system");
                return true;                    // without this the whole app would be closed as well
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                String s = String.valueOf(m.message());
                if (BuildConfig.DEBUG) Journal.add("page: " + m.messageLevel() + " " + s + " @" + m.sourceId() + ":" + m.lineNumber());
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) complaint = s.length() > 160 ? s.substring(0, 160) : s;
                return true;
            }
        });
        w.layout(0, 0, 1280, 720);
        return w;
    }

    private void destroy() {
        if (web != null) { web.destroy(); web = null; }
    }

    void close() {
        main.removeCallbacksAndMessages(null);
        main.post(this::destroy);
        for (CompletableFuture<String> f : waiting.values()) f.complete(null);
        waiting.clear();
    }

    /** One question on its way; {@link #id} identifies it. */
    static final class Question {
        final int id;
        final CompletableFuture<String> answer = new CompletableFuture<>();
        Question(int id) { this.id = id; }
    }

    Question ask(String text) {
        Question q = new Question(ids.incrementAndGet());
        waiting.put(q.id, q.answer);
        run("ask(" + q.id + "," + JSONObject.quote(text) + ")");
        return q;
    }

    /** Stops waiting. @return true when the question had not been answered yet */
    boolean forget(Question q) { return waiting.remove(q.id) != null; }

    void run(String js) {
        main.post(() -> { if (web != null) web.evaluateJavascript(js, null); });
    }

    private final class Bridge {
        @JavascriptInterface public void up(String note) { owner.up(note); }
        @JavascriptInterface public void down(String why) { owner.down(why); }
        @JavascriptInterface public void note(String s) { Journal.add("page: " + s); }
        @JavascriptInterface public void answer(int id, String text) {
            CompletableFuture<String> f = waiting.remove(id);
            if (f != null) f.complete(text);
        }
    }
}
