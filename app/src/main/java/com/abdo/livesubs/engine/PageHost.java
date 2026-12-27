package com.abdo.livesubs.engine;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import com.abdo.livesubs.core.Translator;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs the two translators that need a web page in a process of their own. Android may end a process with a
 * WebView at any time, for example whenever Google Play services update themselves. Here that costs a moment
 * without translation; in the main process it would end the subtitles. {@link Pages} is the other side.
 */
public final class PageHost extends Service {

    static final int ONLINE = 1, POCKET = 2, ASK = 3;               // to this service
    static final int STATE = 10, ANSWER = 11;                       // back to the app
    static final String LANG = "lang", TEXT = "text", READY = "ready", NOTE = "note", MS = "ms", COUNT = "count",
            FAILED = "failed";
    private static final int TICK_MS = 120;

    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger door = new Messenger(main);
    private final Set<Messenger> clients = new HashSet<>();         // main thread
    private final ExecutorService work = Executors.newCachedThreadPool();
    private WebTranslator online;
    private PocketTranslator pocket;
    private String told = "";

    @Override public IBinder onBind(Intent i) {
        main.post(this::tick);
        return door.getBinder();
    }

    private boolean receive(Message m) {
        Messenger from = m.replyTo;
        if (from != null && clients.add(from)) told = "";           // a newcomer needs the current state
        Bundle b = m.getData();
        switch (m.what) {
            case ONLINE:
                if (online == null) online = new WebTranslator(this);
                online.prepare(b.getString(LANG, "en"));
                break;
            case POCKET:
                if (pocket == null) pocket = new PocketTranslator(this);
                pocket.open();
                break;
            case ASK:
                answer(m.arg2 == 1 ? online : pocket, m.arg1, b.getString(TEXT, ""), b.getString(LANG, ""), from);
                break;
            default:
                return false;
        }
        return true;
    }

    private void answer(Translator t, int id, String text, String lang, Messenger to) {
        work.execute(() -> {
            String r = null;
            try {
                if (t != null) r = t.translate(text, lang, "");
            } catch (Exception ignored) { }
            Message m = Message.obtain(null, ANSWER, id, 0);
            Bundle b = new Bundle();
            b.putString(TEXT, r);
            m.setData(b);
            try { if (to != null) to.send(m); } catch (RemoteException ignored) { }
        });
    }

    /** Reports what has changed; a few small comparisons, eight times a second. */
    private void tick() {
        main.removeCallbacksAndMessages(this);
        Bundle on = new Bundle(), in = new Bundle();
        if (online != null) {
            on.putString(LANG, online.language());
            on.putBoolean(READY, online.ready(online.language()));
            on.putString(NOTE, online.state);
            on.putLong(MS, online.lastMs);
            on.putLong(COUNT, online.answers);
        }
        if (pocket != null) {
            in.putString(LANG, "en");
            in.putBoolean(READY, pocket.ready("en"));
            in.putString(NOTE, pocket.state);
            in.putBoolean(FAILED, pocket.failed());
            in.putLong(MS, pocket.lastMs);
        }
        String now = on.getString(LANG) + on.getBoolean(READY) + on.getString(NOTE) + on.getLong(COUNT)
                + in.getBoolean(READY) + in.getBoolean(FAILED) + in.getString(NOTE) + in.getLong(MS);
        if (!now.equals(told)) {
            told = now;
            for (Iterator<Messenger> i = clients.iterator(); i.hasNext(); ) {
                Messenger c = i.next();
                try {
                    c.send(state(1, on));
                    c.send(state(0, in));
                } catch (RemoteException gone) {
                    i.remove();
                }
            }
        }
        main.postAtTime(this::tick, this, android.os.SystemClock.uptimeMillis() + TICK_MS);
    }

    private static Message state(int which, Bundle b) {
        Message m = Message.obtain(null, STATE, 0, which);
        m.setData(b);
        return m;
    }

    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (online != null) online.close();
        if (pocket != null) pocket.close();
        work.shutdownNow();
        super.onDestroy();
    }
}
