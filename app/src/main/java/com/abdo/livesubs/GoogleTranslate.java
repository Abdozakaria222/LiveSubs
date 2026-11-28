package com.abdo.livesubs;

import org.json.JSONArray;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Free online Google Translate (no API key) via the public translate_a/single endpoint.
 * Translates text from the given source language to Arabic. Higher quality than the
 * on-device ML Kit models, but needs the internet. Call off the main thread.
 */
public final class GoogleTranslate {

    private GoogleTranslate() {}

    public static String translate(String text, String src) throws Exception {
        if (text == null || text.trim().isEmpty()) return "";
        String q = URLEncoder.encode(text, "UTF-8");
        String s = (src == null || src.isEmpty()) ? "auto" : src;
        String spec = "https://translate.googleapis.com/translate_a/single"
                + "?client=gtx&sl=" + s + "&tl=ar&dt=t&q=" + q;

        HttpURLConnection c = (HttpURLConnection) new URL(spec).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36");
        try {
            int code = c.getResponseCode();
            InputStream in = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream();
            StringBuilder body = new StringBuilder();
            if (in != null) {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) body.append(line);
                }
            }
            if (code < 200 || code >= 400) throw new Exception("HTTP " + code);
            return parse(body.toString());
        } finally {
            c.disconnect();
        }
    }

    /** Response shape: [[["مرحبا","hello",...],["…","…"]], …]  — join every translated segment. */
    private static String parse(String json) throws Exception {
        JSONArray root = (JSONArray) new JSONTokener(json).nextValue();
        JSONArray segs = root.optJSONArray(0);
        if (segs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segs.length(); i++) {
            JSONArray seg = segs.optJSONArray(i);
            if (seg != null) {
                String piece = seg.optString(0, "");
                if (!piece.isEmpty()) sb.append(piece);
            }
        }
        return sb.toString().trim();
    }
}
