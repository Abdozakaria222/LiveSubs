package com.abdo.livesubs.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads the usual IPTV channel lists (extended M3U). */
public final class Playlist {

    public static final class Item {
        public final String name, group, url;
        Item(String name, String group, String url) { this.name = name; this.group = group; this.url = url; }
    }

    private Playlist() { }

    public static boolean looksLikePlaylist(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        int q = u.indexOf('?');
        String path = q < 0 ? u : u.substring(0, q);
        return path.endsWith(".m3u") || path.endsWith(".m3u8") || path.endsWith("get.php") || u.contains("type=m3u");
    }

    public static List<Item> load(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(12000);
        h.setReadTimeout(20000);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(h.getInputStream(), StandardCharsets.UTF_8))) {
            return parse(r, url);
        } finally {
            h.disconnect();
        }
    }

    /** @return the channels, or an empty list when this is the index of a single HLS stream */
    static List<Item> parse(BufferedReader r, String base) throws IOException {
        List<Item> out = new ArrayList<>();
        String line, name = null, group = "";
        while ((line = r.readLine()) != null && out.size() < 20_000) {
            line = line.trim();
            if (line.startsWith("\ufeff")) line = line.substring(1);
            if (line.startsWith("#EXT-X-")) return new ArrayList<>();
            if (line.startsWith("#EXTINF")) {
                group = attribute(line, "group-title");
                name = title(line);
            } else if (line.startsWith("#EXTGRP:")) {
                group = line.substring(8).trim();
            } else if (!line.isEmpty() && line.charAt(0) != '#') {
                String u = line.contains("://") ? line : new URL(new URL(base), line).toString();
                out.add(new Item(name == null || name.isEmpty() ? u : name, group, u));
                name = null;
                group = "";
            }
        }
        return out;
    }

    private static String attribute(String line, String key) {
        int i = line.indexOf(key + "=\"");
        if (i < 0) return "";
        int from = i + key.length() + 2, to = line.indexOf('"', from);
        return to < 0 ? "" : line.substring(from, to).trim();
    }

    /** The name follows the first comma that is not inside quotes. */
    private static String title(String line) {
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') q = !q;
            else if (c == ',' && !q) return line.substring(i + 1).trim();
        }
        return "";
    }
}
