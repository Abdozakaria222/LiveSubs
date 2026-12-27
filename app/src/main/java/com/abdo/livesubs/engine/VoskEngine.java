package com.abdo.livesubs.engine;

import com.abdo.livesubs.speech.SpeechEngine;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.IOException;

/** Recognition for the languages that are downloaded on demand. Small, and light enough for any box. */
public final class VoskEngine implements SpeechEngine {

    private final Model model;
    private final Recognizer rec;
    private final Listener listener;
    private final boolean cjk;
    private long fedMs, offsetMs;
    private int remainder;
    private String lastPartial = "";
    private long[] seen = new long[0];          // when each word of the running text was first heard

    public VoskEngine(File dir, String lang, Listener listener) throws IOException {
        this.listener = listener;
        cjk = lang.equals("ja") || lang.equals("zh");
        model = new Model(dir.getAbsolutePath());
        rec = new Recognizer(model, 16000f);
        rec.setWords(true);
    }

    @Override public void accept(float[] x, long startMs) {
        if (x.length == 0) return;
        short[] s = new short[x.length];
        for (int i = 0; i < x.length; i++) s[i] = (short) (x[i] * 32767);
        offsetMs = startMs - fedMs;
        boolean end = rec.acceptWaveForm(s, s.length);
        int total = x.length + remainder;
        fedMs += total / 16;
        remainder = total % 16;
        long now = offsetMs + fedMs;
        try {
            if (end) finished(new JSONObject(rec.getResult()), now);
            else growing(new JSONObject(rec.getPartialResult()).optString("partial", ""), now);
        } catch (JSONException ignored) { }
    }

    private void growing(String text, long now) {
        if (text.isEmpty()) { lastPartial = ""; return; }
        String[] w = text.split(" ");
        long[] t = new long[w.length];
        for (int i = 0; i < w.length; i++) t[i] = i < seen.length ? seen[i] : now - 150;
        seen = t;
        lastPartial = text;
        listener.onText(tokens(w), t.clone(), new float[0], now, false);
    }

    private void finished(JSONObject r, long now) throws JSONException {
        String text = r.optString("text", "");
        JSONArray words = r.optJSONArray("result");
        boolean had = !lastPartial.isEmpty();
        lastPartial = "";
        seen = new long[0];
        if (text.isEmpty()) {
            if (had) listener.onText(new String[0], new long[0], new float[0], now, true);
            return;
        }
        if (words == null || words.length() == 0) {
            String[] w = text.split(" ");
            long[] t = new long[w.length];
            for (int i = 0; i < t.length; i++) t[i] = now - 300L * (t.length - i);
            listener.onText(tokens(w), t, new float[0], now, true);
            return;
        }
        String[] w = new String[words.length()];
        long[] t = new long[w.length];
        float[] p = new float[w.length];
        for (int i = 0; i < w.length; i++) {
            JSONObject o = words.getJSONObject(i);
            w[i] = o.getString("word");
            t[i] = offsetMs + (long) (o.getDouble("start") * 1000);
            p[i] = (float) Math.log(Math.max(0.01, o.optDouble("conf", 1)));
        }
        listener.onText(tokens(w), t, p, now, true);
    }

    private String[] tokens(String[] w) {
        String[] t = new String[w.length];
        for (int i = 0; i < w.length; i++) t[i] = cjk ? w[i] : " " + w[i];
        return t;
    }

    @Override public void reset() {
        rec.reset();
        fedMs = 0;
        remainder = 0;
        lastPartial = "";
        seen = new long[0];
    }

    @Override public void close() {
        rec.close();
        model.close();
    }
}
