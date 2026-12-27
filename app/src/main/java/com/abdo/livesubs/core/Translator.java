package com.abdo.livesubs.core;

/** Anything that can turn a sentence into Arabic. Calls block and never happen on the main thread. */
public interface Translator {
    /** False while a model is still downloading or the service asked us to slow down. */
    boolean ready(String sourceLang);

    /**
     * @param before the previous sentence, for services that can use context; may be empty
     * @return the Arabic text, or null when there is no answer
     */
    String translate(String text, String sourceLang, String before) throws Exception;
}
