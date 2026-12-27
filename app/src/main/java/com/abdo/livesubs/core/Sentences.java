package com.abdo.livesubs.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Splits a line into sentences for a small model, and gives its answers back the punctuation it tends to lose. */
public final class Sentences {

    private static final Set<String> SHORT = TextTidy.set("mr", "mrs", "ms", "dr", "st", "sgt", "lt", "capt", "col",
            "gen", "jr", "sr", "vs", "prof", "rev", "mt", "no", "inc", "ave");

    private Sentences() { }

    public static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        String s = text.trim();
        int from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '.' && c != '?' && c != '!' && c != '…') continue;
            int e = i + 1;
            while (e < s.length() && ".?!…\"'”’)".indexOf(s.charAt(e)) >= 0) e++;
            if (e >= s.length() || !Character.isWhitespace(s.charAt(e))) { i = e - 1; continue; }
            if (c == '.' && abbreviation(s, i)) continue;
            out.add(s.substring(from, e).trim());
            from = e + 1;
            i = e;
        }
        if (from < s.length() && !s.substring(from).trim().isEmpty()) out.add(s.substring(from).trim());
        return out;
    }

    /** "Dr." and initials such as "J." do not end a sentence. */
    private static boolean abbreviation(String s, int dot) {
        int a = dot;
        while (a > 0 && Character.isLetter(s.charAt(a - 1))) a--;
        String w = s.substring(a, dot);
        if (w.length() == 1) return !w.equals("I");
        return SHORT.contains(w.toLowerCase(Locale.ENGLISH));
    }

    /** Puts translated sentences together again; {@code source} and {@code arabic} belong together one by one. */
    public static String join(List<String> source, List<String> arabic) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arabic.size(); i++) {
            String a = arabic.get(i) == null ? "" : arabic.get(i).trim();
            if (a.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(a);
            if (".?!…؟،؛:\"".indexOf(a.charAt(a.length() - 1)) >= 0) continue;
            char end = i < source.size() ? last(source.get(i)) : '.';
            if (end == '?') sb.append('؟');
            else if (end == '!') sb.append('!');
            else if (i + 1 < arabic.size()) sb.append('.');
        }
        return sb.toString();
    }

    private static char last(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if ("\"'”’) ".indexOf(c) < 0) return c;
        }
        return '.';
    }
}
