package com.abdo.livesubs.engine;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;

import com.abdo.livesubs.Journal;
import com.abdo.livesubs.core.Translator;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** The app's side of {@link PageHost}: two translators that live in another process and may restart at any time. */
public final class Pages implements ServiceConnection {

    /** Google's website widget. */
    public final Remote online = new Remote(true);
    /** Firefox's model inside the APK, English only. */
    public final Remote pocket = new Remote(false);

    private final Context ctx;
    private final HandlerThread thread = new HandlerThread("pages");
    private final Messenger inbox;
    private final Map<Integer, CompletableFuture<String>> waiting = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private volatile Messenger host;
    private volatile boolean closed;

    public Pages(Context c) {
        ctx = c.getApplicationContext();
        thread.start();
        inbox = new Messenger(new Handler(thread.getLooper(), this::receive));
        bind();
    }

    private void bind() {
        boolean ok = false;
        try {
            ok = ctx.bindService(new Intent(ctx, PageHost.class), this, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (RuntimeException e) {
            Journal.add("translation pages", e);
        }
        if (!ok) { pocket.failed = true; pocket.state = "cannot start"; }
    }

    // ------------------------------------------------------------------ connection, main thread

    @Override public void onServiceConnected(ComponentName n, IBinder b) {
        host = new Messenger(b);
        online.wake();
        pocket.wake();
    }

    /** The other process has ended. Android starts it again by itself and then connects again. */
    @Override public void onServiceDisconnected(ComponentName n) {
        host = null;
        if (closed) return;
        Journal.add("translation pages restart");
        online.ready = pocket.ready = false;
        online.state = pocket.state = "restarting";
        for (CompletableFuture<String> f : waiting.values()) f.complete(null);
        waiting.clear();
    }

    @Override public void onBindingDied(ComponentName n) {
        onServiceDisconnected(n);
        if (closed) return;
        try { ctx.unbindService(this); } catch (RuntimeException ignored) { }
        bind();
    }

    public void close() {
        closed = true;
        try { ctx.unbindService(this); } catch (RuntimeException ignored) { }
        for (CompletableFuture<String> f : waiting.values()) f.complete(null);
        waiting.clear();
        thread.quitSafely();
    }

    private boolean send(int what, int id, int which, String lang, String text) {
        Messenger h = host;
        if (h == null) return false;
        Message m = Message.obtain(null, what, id, which);
        Bundle b = new Bundle();
        b.putString(PageHost.LANG, lang);
        b.putString(PageHost.TEXT, text);
        m.setData(b);
        m.replyTo = inbox;
        try { h.send(m); return true; } catch (RemoteException e) { return false; }
    }

    private boolean receive(Message m) {
        Bundle b = m.getData();
        if (m.what == PageHost.ANSWER) {
            CompletableFuture<String> f = waiting.remove(m.arg1);
            if (f != null) f.complete(b.getString(PageHost.TEXT));
        } else if (m.what == PageHost.STATE) {
            (m.arg2 == 1 ? online : pocket).update(b);
        }
        return true;
    }

    // ------------------------------------------------------------------ one translator

    public final class Remote implements Translator {
        private final boolean web;
        private volatile String wanted;                         // null until somebody needs it
        private volatile String lang = "";
        private volatile boolean ready, failed;
        private volatile long wokenAt;
        /** Measured inside the other process, without the way there and back. */
        public volatile long lastMs, answers;
        public volatile String state = "off";

        private Remote(boolean web) { this.web = web; }

        /** Opens the page for this language. Safe to call again. */
        public void prepare(String language) {
            if (language.equals(wanted)) return;
            wanted = language;
            wake();
        }

        /** Like {@link #prepare(String)}, and waits. @return false when it cannot work here or takes too long */
        public boolean prepare(String language, long waitMs) throws InterruptedException {
            prepare(language);
            long end = SystemClock.elapsedRealtime() + waitMs;
            while (!ready(language) && !failed && !closed && SystemClock.elapsedRealtime() < end) Thread.sleep(40);
            return ready(language);
        }

        private void wake() {
            wokenAt = SystemClock.elapsedRealtime();
            if (wanted != null) send(web ? PageHost.ONLINE : PageHost.POCKET, 0, web ? 1 : 0, wanted, null);
        }

        private void update(Bundle b) {
            if (!b.containsKey(PageHost.READY)) return;         // not opened in the other process yet
            boolean was = ready;
            String note = b.getString(PageHost.NOTE, "");
            lang = b.getString(PageHost.LANG, "");
            lastMs = b.getLong(PageHost.MS);
            answers = b.getLong(PageHost.COUNT);
            failed = b.getBoolean(PageHost.FAILED);
            ready = b.getBoolean(PageHost.READY);
            if (was != ready || !note.equals(state)) Journal.add((web ? "Google online: " : "built-in translator: ") + note);
            state = note;
        }

        @Override public boolean ready(String l) {
            if (host == null) return false;
            if (l.equals(lang)) return ready;
            // another screen of the app has turned the page to its own language in the meantime
            long now = SystemClock.elapsedRealtime();
            if (l.equals(wanted) && now - wokenAt > 30_000) wake();
            return false;
        }

        @Override public String translate(String text, String l, String before) throws Exception {
            if (!ready(l)) return null;
            int id = ids.incrementAndGet();
            CompletableFuture<String> f = new CompletableFuture<>();
            waiting.put(id, f);
            try {
                return send(PageHost.ASK, id, web ? 1 : 0, l, text) ? f.get(6, TimeUnit.SECONDS) : null;
            } catch (TimeoutException e) {
                return null;
            } finally {
                waiting.remove(id);
            }
        }
    }
}
