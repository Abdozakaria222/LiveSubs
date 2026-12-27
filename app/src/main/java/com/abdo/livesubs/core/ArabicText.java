package com.abdo.livesubs.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Final touches on the Arabic line and the way it is broken over the screen, as on subtitled channels. */
public final class ArabicText {

    private ArabicText() { }

    private static final Pattern BIDI = Pattern.compile("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]");
    private static final Pattern SPACES = Pattern.compile("[\\s\\u00a0]+");
    private static final Pattern BEFORE = Pattern.compile("\\s+([،؛:.؟!…])");
    private static final Pattern AFTER = Pattern.compile("([،؛؟!…])(?=[\\p{L}\\p{N}])");
    private static final Pattern COMMA = Pattern.compile("(?<!\\d),|,(?!\\d)");
    private static final Pattern DOTS = Pattern.compile("\\.{2,}");
    private static final Pattern MANY = Pattern.compile("([؟!،])\\1+");
    /** Half a word that a translator leaves at the end of an unfinished sentence. */
    private static final Pattern LONE_END = Pattern.compile("\\s+(?:و|ف|ب|ل|ك|ال|بال|لل)$");
    private static final Pattern LAST_STOP = Pattern.compile("(?<![.\\p{Lu}])[.،؛:]+$");

    /** Words that must not be left alone at the end of a line. */
    private static final Set<String> STICKY = TextTidy.set("في", "من", "إلى", "على", "عن", "مع", "أن", "إن", "لن",
            "لم", "لا", "ما", "قد", "لقد", "هل", "يا", "كل", "أي", "أو", "ثم", "هذا", "هذه", "ذلك", "تلك", "غير",
            "بعد", "قبل", "حتى", "كي", "سوف", "إذا", "لو", "كان", "كانت", "ليس", "بين", "عند", "أيها", "أيتها",
            "أنا", "أنت", "هو", "هي", "نحن", "كما", "مثل", "بلا", "دون", "و", "التي", "الذي", "لأن", "لكن");
    /** Good places to start a new line. */
    private static final Set<String> OPENERS = TextTidy.set("لكن", "ولكن", "لأن", "عندما", "حتى", "ثم", "أو", "إذا",
            "لو", "الذي", "التي", "الذين", "حيث", "بينما", "كي", "لكي", "أن", "وأن", "فإن", "في", "من", "إلى",
            "على", "مع", "بعد", "قبل", "منذ", "بسبب", "دون");

    public static String polish(String s) {
        if (s == null) return "";
        String r = BIDI.matcher(s).replaceAll("");
        r = SPACES.matcher(r).replaceAll(" ").trim();
        r = r.replace('?', '؟').replace(';', '؛');
        r = COMMA.matcher(r).replaceAll("،");
        r = DOTS.matcher(r).replaceAll("…");
        r = BEFORE.matcher(r).replaceAll("$1");
        r = AFTER.matcher(r).replaceAll("$1 ");
        r = MANY.matcher(r).replaceAll("$1");
        r = dropLoneQuote(r);
        // subtitles do not end in a full stop
        r = LAST_STOP.matcher(r).replaceAll("");
        r = LONE_END.matcher(r).replaceAll("");
        return r.trim();
    }

    private static String dropLoneQuote(String r) {
        int n = 0;
        for (int i = 0; i < r.length(); i++) if (r.charAt(i) == '"') n++;
        return n % 2 == 1 ? r.replace("\"", "") : r;
    }

    /** True when the text holds at least one Arabic letter. */
    public static boolean isArabic(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x0621 && c <= 0x064a) return true;
        }
        return false;
    }

    /** What a viewer sees: letters without the small vowel marks. */
    static int width(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x064b || c > 0x0652) n++;
        }
        return n;
    }

    /** Breaks the text into screens of one or two balanced lines, at most {@code max} letters per line. */
    public static List<List<String>> pages(String text, int max) {
        List<List<String>> out = new ArrayList<>();
        String rest = text.trim();
        while (!rest.isEmpty()) {
            if (width(rest) <= max) {
                out.add(Collections.singletonList(rest));
                break;
            }
            if (width(rest) <= max * 2) {
                List<String> two = twoLines(rest, max);
                if (two != null) { out.add(two); break; }
            }
            int cut = pageCut(rest, max);
            String head = rest.substring(0, cut).trim();
            rest = rest.substring(cut).trim();
            List<String> two = width(head) <= max ? Collections.singletonList(head) : twoLines(head, max);
            out.add(two != null ? two : greedy(head, max));
        }
        return out;
    }

    /** The last screen only: what a live, still growing sentence shows. */
    public static List<String> tail(String text, int max) {
        String t = text.trim();
        if (t.isEmpty()) return Collections.emptyList();
        if (width(t) <= max) return Collections.singletonList(t);
        List<String> two = width(t) <= max * 2 ? twoLines(t, max) : null;
        if (two != null) return two;
        List<String> g = greedy(t, max);
        return g.size() <= 2 ? g : new ArrayList<>(g.subList(g.size() - 2, g.size()));
    }

    private static List<String> twoLines(String s, int max) {
        int total = width(s);
        int best = -1;
        double bestCost = Double.MAX_VALUE;
        for (int i = s.indexOf(' '); i > 0; i = s.indexOf(' ', i + 1)) {
            int left = width(s.substring(0, i)), right = total - left - 1;
            if (left > max || right > max) continue;
            double cost = Math.abs(left - right) + breakCost(s, i);
            if (cost < bestCost) { bestCost = cost; best = i; }
        }
        if (best < 0) return null;
        List<String> two = new ArrayList<>(2);
        two.add(s.substring(0, best));
        two.add(s.substring(best + 1));
        return two;
    }

    /** Lower is better: break after punctuation, before a linking word, never after a preposition. */
    private static double breakCost(String s, int space) {
        char before = s.charAt(space - 1);
        if (before == '،' || before == '؟' || before == '!' || before == '.' || before == '؛' || before == '…') return -14;
        int a = s.lastIndexOf(' ', space - 1) + 1;
        int b = s.indexOf(' ', space + 1);
        String prev = s.substring(a, space);
        String next = s.substring(space + 1, b < 0 ? s.length() : b);
        double c = 0;
        if (STICKY.contains(prev)) c += 16;
        if (OPENERS.contains(next)) c -= 6;
        else if (next.length() > 3 && next.charAt(0) == 'و') c -= 5;
        return c;
    }

    private static int pageCut(String s, int max) {
        int best = -1;
        double bestCost = Double.MAX_VALUE;
        int hard = -1;
        for (int i = s.indexOf(' '); i > 0; i = s.indexOf(' ', i + 1)) {
            int left = width(s.substring(0, i));
            if (left > max * 2 - 4) break;
            hard = i;
            if (left < max * 0.9) continue;
            double cost = (max * 2 - left) * 0.6 + breakCost(s, i) * 1.6;
            if (cost < bestCost) { bestCost = cost; best = i; }
        }
        if (best > 0) return best;
        return hard > 0 ? hard : s.indexOf(' ') > 0 ? s.indexOf(' ') : s.length();
    }

    private static List<String> greedy(String s, int max) {
        List<String> lines = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String w : s.split(" ")) {
            if (cur.length() > 0 && width(cur.toString()) + 1 + width(w) > max) {
                lines.add(cur.toString());
                cur.setLength(0);
            }
            if (cur.length() > 0) cur.append(' ');
            cur.append(w);
        }
        if (cur.length() > 0) lines.add(cur.toString());
        return lines;
    }
}
