package com.abdo.livesubs.engine;

import com.abdo.livesubs.core.Translator;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Google's own on-device translation (ML Kit): free, no key, no daily limit and no network delay.
 * Needs the internet once, to fetch about 30 MB per language.
 */
public final class MlKitTranslator implements Translator {

    private static final class Entry {
        final com.google.mlkit.nl.translate.Translator client;
        volatile boolean ready;
        Entry(com.google.mlkit.nl.translate.Translator c) { client = c; }
    }

    private final Map<String, Entry> entries = new HashMap<>();

    private synchronized Entry entry(String lang) {
        Entry e = entries.get(lang);
        if (e == null) {
            String src = TranslateLanguage.fromLanguageTag(lang);
            if (src == null) return null;
            e = new Entry(Translation.getClient(new TranslatorOptions.Builder()
                    .setSourceLanguage(src)
                    .setTargetLanguage(TranslateLanguage.ARABIC)
                    .build()));
            entries.put(lang, e);
        }
        return e;
    }

    /** Blocks until the model is on the device; the first translation is done here because it is slow. */
    public void prepare(String lang) throws Exception {
        Entry e = entry(lang);
        if (e == null) throw new IllegalArgumentException("unsupported language " + lang);
        if (e.ready) return;
        Tasks.await(e.client.downloadModelIfNeeded(new DownloadConditions.Builder().build()), 15, TimeUnit.MINUTES);
        Tasks.await(e.client.translate("Hello, my friend."), 60, TimeUnit.SECONDS);
        e.ready = true;
    }

    @Override public boolean ready(String lang) {
        synchronized (this) {
            Entry e = entries.get(lang);
            return e != null && e.ready;
        }
    }

    @Override public String translate(String text, String lang, String before) throws Exception {
        Entry e = entry(lang);
        if (e == null || !e.ready) return null;
        return Tasks.await(e.client.translate(text), 5, TimeUnit.SECONDS);
    }

    public synchronized void close() {
        for (Entry e : entries.values()) e.client.close();
        entries.clear();
    }
}
