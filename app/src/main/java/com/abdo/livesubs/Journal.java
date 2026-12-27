package com.abdo.livesubs;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** The last few hundred log lines, kept in memory for the device report. Nothing is written or sent anywhere. */
public final class Journal {

    private static final ArrayDeque<String> LINES = new ArrayDeque<>();

    private Journal() { }

    public static void add(String s) {
        Log.i("LiveSubs", s);
        synchronized (LINES) {
            LINES.add(new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "  " + s);
            while (LINES.size() > 400) LINES.poll();
        }
    }

    public static void add(String s, Throwable t) {
        add(s + ": " + t);
        Log.w("LiveSubs", s, t);
    }

    public static String dump() {
        synchronized (LINES) { return String.join("\n", LINES); }
    }
}
