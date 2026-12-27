package com.abdo.livesubs.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns raw recognizer output into clean written English before it reaches the translator.
 * Fillers, stutters and spoken contractions are what make machine translation sound literal.
 */
public final class TextTidy {

    private TextTidy() { }

    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+([,.;:?!…])");
    private static final Pattern DOUBLE_PUNCT = Pattern.compile("([,;:])[,;:]+");
    private static final Pattern LEADING_PUNCT = Pattern.compile("^[\\s,.;:!?…-]+");
    private static final Pattern FILLER = Pattern.compile(
            "(?i)(?<![\\w'])(?:uh+|um+|erm*|hm+|mm+|mhm|uh[- ]huh|ah+|oh+ uh+|uh+ oh+ uh+)(?![\\w'])[,.…]*\\s*");
    private static final Pattern LEAD_FILLER = Pattern.compile(
            "(?i)^(?:(?:well|you know|i mean|like|so|look|see|okay so|and so),\\s+)+(?=\\S+\\s+\\S+\\s+\\S+)");
    private static final Pattern MID_YOU_KNOW = Pattern.compile("(?i),\\s*(?:you know|i mean|like),\\s*");

    /** Words a speaker stutters on. "very very" or "no no" stay, "the the" and "I I" do not. */
    private static final Set<String> STUTTER = set("the", "a", "an", "i", "to", "and", "of", "in", "it", "is",
            "you", "we", "he", "she", "they", "that", "my", "your", "but", "so", "was", "were", "are", "this",
            "what", "if", "for", "with", "at", "on", "i'm", "it's", "he's", "she's", "we're", "they're",
            "you're", "that's", "just", "or", "his", "her", "our", "their", "there", "when", "where", "how",
            "because", "can", "could", "would", "will", "do", "did", "don't", "i've", "i'll", "as", "from");

    private static final Map<String, String> SPOKEN = new HashMap<>();
    static {
        String[] m = {
                "gonna", "going to", "wanna", "want to", "gotta", "have to", "gimme", "give me",
                "lemme", "let me", "kinda", "kind of", "sorta", "sort of", "dunno", "don't know",
                "cuz", "because", "'cause", "because", "coz", "because", "y'all", "you all", "outta", "out of",
                "whatcha", "what are you", "gotcha", "got you", "betcha", "bet you", "c'mon", "come on",
                "shoulda", "should have", "coulda", "could have", "woulda", "would have", "musta", "must have",
                "mighta", "might have", "hafta", "have to", "hasta", "has to", "oughta", "ought to",
                "tryna", "trying to", "imma", "i am going to", "'em", "them", "ya", "you", "yer", "your",
                "lotta", "lot of", "nothin'", "nothing", "somethin'", "something", "ma'am", "madam",
                "alright", "all right", "ok", "okay", "whaddya", "what do you", "howdy", "hello",
                "innit", "isn't it", "nuthin", "nothing", "sup", "what's up", "wassup", "what's up",
                "ain't", "isn't", "'til", "until", "til", "until", "cmon", "come on", "goin'", "going",
        };
        for (int i = 0; i < m.length; i += 2) SPOKEN.put(m[i], m[i + 1]);
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}']+");
    private static final Pattern ING = Pattern.compile("(?i)\\b(\\p{L}{2,})in'(?!\\p{L})");

    /** Full clean-up used for finished sentences. */
    public static String clean(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\u2019', '\'').replace('\u2018', '\'').replace('▁', ' ');
        s = SPACES.matcher(s).replaceAll(" ").trim();
        if (s.isEmpty()) return "";
        s = fixCase(s);
        s = FILLER.matcher(s).replaceAll("");
        s = expandSpoken(s);
        s = dropStutters(s);
        s = MID_YOU_KNOW.matcher(s).replaceAll(", ");
        s = LEAD_FILLER.matcher(s).replaceFirst("");
        s = SPACE_BEFORE_PUNCT.matcher(s).replaceAll("$1");
        s = DOUBLE_PUNCT.matcher(s).replaceAll("$1");
        s = LEADING_PUNCT.matcher(s).replaceFirst("");
        s = SPACES.matcher(s).replaceAll(" ").trim();
        return capitalize(s);
    }

    /** Some models print everything in capitals or in lower case; the translator needs normal case. */
    static String fixCase(String s) {
        int up = 0, low = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isUpperCase(c)) up++;
            else if (Character.isLowerCase(c)) low++;
        }
        if (up > 3 && up > low * 3) s = s.toLowerCase(Locale.ENGLISH);
        s = s.replaceAll("\\bi\\b(?!\\.)", "I");
        return s;
    }

    private static String expandSpoken(String s) {
        s = ING.matcher(s).replaceAll("$1ing");
        Matcher m = WORD.matcher(s);
        StringBuilder out = new StringBuilder(s.length() + 16);
        int last = 0;
        while (m.find()) {
            String w = m.group();
            String r = SPOKEN.get(w.toLowerCase(Locale.ENGLISH));
            if (r == null) continue;
            // "I gotta go" and "I've gotta go" both mean "I have to go"
            if (w.equalsIgnoreCase("gotta")) {
                String before = s.substring(last, m.start());
                if (before.toLowerCase(Locale.ENGLISH).matches("(?s).*'(ve|s)\\s$")) r = "got to";
            }
            if (Character.isUpperCase(w.charAt(0))) r = Character.toUpperCase(r.charAt(0)) + r.substring(1);
            out.append(s, last, m.start()).append(r);
            last = m.end();
        }
        return out.append(s, last, s.length()).toString();
    }

    /** "I, I think the the man" becomes "I think the man"; "no, no, no, no" becomes "no, no". */
    private static String dropStutters(String s) {
        List<String> out = new ArrayList<>();
        for (String cur : s.split(" ")) {
            String key = bare(cur);
            int n = out.size();
            if (n > 0 && !key.isEmpty() && key.equals(bare(out.get(n - 1))) && !endsSentence(out.get(n - 1))) {
                boolean stutter = STUTTER.contains(key);
                boolean third = n > 1 && key.equals(bare(out.get(n - 2)));
                if (stutter || third) {
                    out.set(n - 1, sameCase(out.get(n - 1), cur));
                    continue;
                }
            }
            out.add(cur);
            dropRepeatedPhrase(out);
        }
        return String.join(" ", out);
    }

    /** Speakers restart: "I want to, I want to go" says it once. */
    private static void dropRepeatedPhrase(List<String> out) {
        for (int len = 3; len >= 2; len--) {
            int n = out.size();
            if (n < len * 2) continue;
            boolean same = true, hasStutter = false;
            for (int i = 0; i < len && same; i++) {
                String first = out.get(n - 2 * len + i), second = out.get(n - len + i);
                String key = bare(first);
                if (key.isEmpty() || !key.equals(bare(second)) || endsSentence(first)) same = false;
                if (STUTTER.contains(key)) hasStutter = true;
            }
            if (same && hasStutter) {
                String head = sameCase(out.get(n - 2 * len), out.get(n - len));
                for (int i = 0; i < len; i++) out.remove(n - 2 * len);
                out.set(n - 2 * len, head);
                return;
            }
        }
    }

    private static String sameCase(String from, String to) {
        if (from.isEmpty() || to.isEmpty() || !Character.isUpperCase(from.charAt(0))) return to;
        return Character.toUpperCase(to.charAt(0)) + to.substring(1);
    }

    private static boolean endsSentence(String w) {
        if (w.isEmpty()) return true;
        char c = w.charAt(w.length() - 1);
        return c == '.' || c == '?' || c == '!';
    }

    static String bare(String w) {
        int a = 0, b = w.length();
        while (a < b && !Character.isLetterOrDigit(w.charAt(a)) && w.charAt(a) != '\'') a++;
        while (b > a && !Character.isLetterOrDigit(w.charAt(b - 1))) b--;
        return w.substring(a, b).toLowerCase(Locale.ENGLISH);
    }

    public static String capitalize(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) {
                return s.substring(0, i) + Character.toUpperCase(c) + s.substring(i + 1);
            }
        }
        return s;
    }

    /** Words that promise more to come. Translated too early they give half a word or the wrong meaning. */
    private static final Set<String> HANGING = set("a", "an", "the", "my", "your", "his", "our", "their", "its",
            "to", "of", "for", "from", "with", "without", "at", "by", "into", "onto", "than", "as", "in", "on",
            "and", "or", "but", "if", "because", "before", "after", "when", "where", "while", "until", "unless",
            "which", "who", "whose", "that", "i", "we", "they", "he", "she", "will", "would", "can", "could",
            "should", "might", "must", "is", "are", "was", "were", "am", "be", "been", "have", "has", "had",
            "does", "did", "i'm", "you're", "we're", "they're", "he's", "she's", "it's", "there's", "i'll",
            "you'll", "we'll", "they'll", "he'll", "she'll", "i've", "you've", "we've", "they've", "i'd",
            "you'd", "he'd", "she'd", "we'd", "they'd", "very", "going", "some", "any", "every", "mr", "mrs", "dr",
            "just", "really", "only", "even", "still", "always", "never", "not", "do", "don't", "doesn't", "didn't",
            "won't", "wouldn't", "can't", "couldn't", "shouldn't", "isn't", "aren't", "wasn't", "weren't",
            "haven't", "hasn't", "hadn't", "maybe", "perhaps", "how", "why", "what", "so");
    /** "Why don't you ..." has only begun; "I love you" is complete. */
    private static final Set<String> ASKS = set("do", "don't", "did", "didn't", "are", "aren't", "were", "can", "can't",
            "could", "couldn't", "will", "won't", "would", "wouldn't", "should", "shouldn't", "have", "haven't", "that",
            "if", "when", "because", "what", "and", "but");
    /** Left over at the end when a speaker pauses in the middle of a sentence. */
    private static final Set<String> LOOSE = set("and", "or", "but", "so", "because", "if", "that", "the", "a", "an",
            "of", "to", "with", "my", "your", "our", "their");

    /** The part of a sentence, still being spoken, that already stands on its own. */
    public static String settled(String s) {
        int end = s.length();
        while (end > 0) {
            int a = s.lastIndexOf(' ', end - 1);
            String w = bare(s.substring(a + 1, end));
            boolean begun = w.equals("you") && a > 0
                    && ASKS.contains(bare(s.substring(s.lastIndexOf(' ', a - 1) + 1, a)));
            if (!begun && !HANGING.contains(w)) break;
            end = Math.max(0, a);
        }
        return noComma(s.substring(0, end).trim());
    }

    /** "Memory synced and" (a pause) "locked": the first half reads better without its last word. */
    static String dropLoose(String s) {
        int end = s.length();
        while (end > 0) {
            int a = s.lastIndexOf(' ', end - 1);
            String w = s.substring(a + 1, end);
            // a word with its own punctuation was meant to be the last one
            if (a <= 0 || !Character.isLetter(w.charAt(w.length() - 1)) || !LOOSE.contains(bare(w))) break;
            end = a;
        }
        return end == s.length() ? s : noComma(s.substring(0, end).trim());
    }

    private static String noComma(String r) { return r.endsWith(",") ? r.substring(0, r.length() - 1) : r; }

    public static int countWords(String s) {
        int n = 0;
        Matcher m = WORD.matcher(s);
        while (m.find()) n++;
        return n;
    }

    static Set<String> set(String... a) {
        Set<String> s = new HashSet<>(a.length * 2);
        for (String x : a) s.add(x);
        return s;
    }
}
