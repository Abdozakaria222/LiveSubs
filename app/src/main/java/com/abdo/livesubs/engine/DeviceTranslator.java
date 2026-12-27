package com.abdo.livesubs.engine;

import com.abdo.livesubs.core.Translator;

/** Whatever can translate on this box without the internet: Firefox's model for English, Google's ML Kit for the rest. */
public final class DeviceTranslator implements Translator {

    private final Pages.Remote pocket;
    private final MlKitTranslator mlkit = new MlKitTranslator();

    public DeviceTranslator(Pages pages) { pocket = pages.pocket; }

    /** Blocks until this language can be translated. ML Kit fetches about 30 MB per language, once. */
    public void prepare(String lang) throws Exception {
        if (ready(lang)) return;
        if (lang.equals("en") && pocket.prepare("en", 90_000)) return;
        mlkit.prepare(lang);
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
