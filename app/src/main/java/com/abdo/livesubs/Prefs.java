package com.abdo.livesubs;

import android.content.Context;
import android.content.SharedPreferences;

/** Everything the viewer can choose, with sensible defaults for a television. */
public final class Prefs {

    public static final String FILE = "livesubs";

    /** Languages: "auto" or a code. */
    public static final String LANG = "lang";
    public static final String FONT = "font";               // sp
    public static final String MARGIN = "margin";           // percent of the screen height
    public static final String STYLE = "style";             // 0 outline, 1 dark band
    public static final String LIVE = "live";               // show text while people are still talking
    public static final String SOURCE = "source";           // see SourcePicker
    public static final String COLOR = "color";             // 0 white, 1 yellow
    public static final String THREADS = "threads";         // 0 = choose by itself
    public static final String DELAY = "player_delay";      // seconds the player runs behind
    public static final String LAST_URL = "last_url";
    public static final String CHANNELS_APP = "channels_app";
    public static final String ONLINE = "online";           // Google online first; off = everything on the device
    public static final String LIGHT = "light";             // the smaller English model, for slow boxes
    public static final String RUNNING = "running";         // live subtitles are on; survives the end of the process
    public static final String PEER = "peer";               // last receiver this phone sent subtitles to

    private final SharedPreferences p;

    public Prefs(Context c) { p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }

    public String lang() { return p.getString(LANG, "auto"); }
    public int font() { return p.getInt(FONT, 27); }
    public int margin() { return p.getInt(MARGIN, 7); }
    public int style() { return p.getInt(STYLE, 0); }
    public boolean live() { return p.getBoolean(LIVE, true); }
    public int source() { return p.getInt(SOURCE, 0); }
    public int color() { return p.getInt(COLOR, 0); }
    public int threads() { return p.getInt(THREADS, 0); }
    public int delay() { return p.getInt(DELAY, 6); }
    public String lastUrl() { return p.getString(LAST_URL, ""); }
    public String channelsApp() { return p.getString(CHANNELS_APP, ""); }
    public boolean online() { return p.getBoolean(ONLINE, true); }
    public boolean light() { return p.getBoolean(LIGHT, false); }

    /** Were live subtitles on when the process ended? At most one restart every two minutes, so nothing can go in circles. */
    public boolean mayRestart() {
        long now = System.currentTimeMillis(), last = p.getLong("restarted_at", 0);
        if (!p.getBoolean(RUNNING, false) || Math.abs(now - last) < 120_000) return false;
        p.edit().putLong("restarted_at", now).apply();
        return true;
    }

    public String peer() { return p.getString(PEER, ""); }

    public void put(String key, String v) { p.edit().putString(key, v).apply(); }
    public void put(String key, int v) { p.edit().putInt(key, v).apply(); }
    public void put(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }

    /** Letters per line for the chosen size: a 27 sp line holds about 40 on a 960 dp wide screen. */
    public static int lineChars(int fontSp, float screenWidthDp) {
        int n = Math.round(screenWidthDp * 0.84f / (fontSp * 0.52f) * 0.72f);
        return Math.max(22, Math.min(44, n));
    }
}
