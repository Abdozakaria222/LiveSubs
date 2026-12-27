package com.abdo.livesubs.engine;

import android.app.ActivityManager;
import android.content.Context;

import com.abdo.livesubs.core.Translator;

/** Whatever can translate on this box without the internet: Firefox's model for English, Google's ML Kit for the rest. */
public final class DeviceTranslator implements Translator {

    private final Pages.Remote pocket;
    private final MlKitTranslator mlkit = new MlKitTranslator();
    /** Firefox's model needs about 400 MB while it runs; on a box with 2 GB that would squeeze out the channel. */
    private final boolean small;

    public DeviceTranslator(Context c, Pages pages) {
        pocket = pages.pocket;
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        small = m.totalMem < 2_600L << 20;
    }

    /** Blocks until this language can be translated. ML Kit fetches about 30 MB per language, once. */
    public void prepare(String lang) throws Exception {
        if (ready(lang)) return;
        boolean english = lang.equals("en");
        if (english && !small && pocket.prepare("en", 90_000)) return;
        try {
            mlkit.prepare(lang);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            // no internet for the download: the large model is better than nothing
            if (!english || !small || !pocket.prepare("en", 90_000)) throw e;
        }
    }

    @Override public boolean ready(String lang) { return pocket.ready(lang) || mlkit.ready(lang); }

    @Override public String translate(String text, String lang, String before) throws Exception {
        if (pocket.ready(lang)) {
            String r = pocket.translate(text, lang, before);
            if (r != null) return r;
        }
        return mlkit.ready(lang) ? mlkit.translate(text, lang, before) : null;
    }

    public void close() { mlkit.close(); }
}
