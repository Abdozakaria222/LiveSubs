package com.abdo.livesubs.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps the translation from being word-for-word:
 * <ul>
 *   <li>whole lines that films use all the time get a ready, natural Arabic line (no waiting at all);</li>
 *   <li>idioms inside longer sentences are replaced by plain English with the same meaning, so the
 *       translator never sees "kick the bucket" and never answers with a bucket.</li>
 * </ul>
 * Data lives in {@code /livesubs/en_ar.tsv}.
 */
public final class Idioms {

    private static final String POSS = "my|your|his|her|our|their|its";
    private static final Map<String, String> TO_OBJ = map("my", "me", "your", "you", "his", "him", "her", "her",
            "our", "us", "their", "them", "its", "it");
    private static final Map<String, String> TO_SUBJ = map("my", "I", "your", "you", "his", "he", "her", "she",
            "our", "we", "their", "they", "its", "it");
    private static final Map<String, String> TO_REFL = map("my", "myself", "your", "yourself", "his", "himself",
            "her", "herself", "our", "ourselves", "their", "themselves", "its", "itself");

    private static final class Rule {
        final String key;         // a literal word that must be present, for a quick skip
        final Pattern pattern;
        final String out;
        Rule(String key, Pattern pattern, String out) { this.key = key; this.pattern = pattern; this.out = out; }
    }

    private final Map<String, String> lines = new HashMap<>();
    private final List<Rule> rules = new ArrayList<>();

    private static volatile Idioms english;

    /** The English table, loaded once. */
    public static Idioms english() {
        Idioms i = english;
        if (i == null) {
            synchronized (Idioms.class) {
                if (english == null) {
                    try (InputStream in = Idioms.class.getResourceAsStream("/livesubs/en_ar.tsv")) {
                        english = in == null ? new Idioms() : load(in);
                    } catch (IOException e) {
                        english = new Idioms();
                    }
                }
                i = english;
            }
        }
        return i;
    }

    public static Idioms load(InputStream in) throws IOException {
        Idioms t = new Idioms();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        int no = 0;
        while ((line = r.readLine()) != null) {
            no++;
            if (line.isEmpty() || line.charAt(0) == '#') continue;
            String[] c = line.split("\t");
            if (c.length != 3) throw new IOException("line " + no + ": expected 3 columns: " + line);
            if (c[0].equals("S")) {
                for (String en : c[1].split("\\|")) t.lines.put(key(en), c[2].trim());
            } else if (c[0].equals("I")) {
                t.addRule(c[1].trim(), c[2].trim());
            } else {
                throw new IOException("line " + no + ": unknown kind " + c[0]);
            }
        }
        return t;
    }

    public int lineCount() { return lines.size(); }
    public int ruleCount() { return rules.size(); }

    /** Ready Arabic for a whole line, or null. */
    public String line(String english) {
        String k = key(english);
        String ar = lines.get(k);
        if (ar == null && k.endsWith("?")) ar = null; // a question must not borrow the statement's text
        return ar;
    }

    /**
     * Several short sentences in one line ("Yeah. Okay. Let's go.") also work, as long as every
     * one of them is known.
     */
    public String lines(String english) {
        String one = line(english);
        if (one != null) return one;
        String[] parts = english.trim().split("(?<=[.?!…])\\s+");
        if (parts.length < 2 || parts.length > 4) return null;
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            String ar = line(p);
            if (ar == null) return null;
            if (sb.length() > 0) sb.append(' ');
            sb.append(ar);
        }
        return sb.toString();
    }

    /** Replaces idioms with plain wording. */
    public String plain(String english) {
        String s = english;
        String low = s.toLowerCase(Locale.ENGLISH);
        for (Rule r : rules) {
            if (!low.contains(r.key)) continue;
            Matcher m = r.pattern.matcher(s);
            if (!m.find()) continue;
            StringBuffer sb = new StringBuffer();
            do {
                m.appendReplacement(sb, Matcher.quoteReplacement(fill(r.out, m)));
            } while (m.find());
            m.appendTail(sb);
            s = fixArticles(sb.toString());
            low = s.toLowerCase(Locale.ENGLISH);
        }
        return TextTidy.capitalize(s);
    }

    // ---------------------------------------------------------------- internals

    /** Lower case, no punctuation except a final question mark. */
    static String key(String s) {
        boolean q = s.trim().endsWith("?");
        StringBuilder sb = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if (c == '\u2019') c = '\'';
            if (Character.isLetterOrDigit(c) || c == '\'') {
                if (space && sb.length() > 0) sb.append(' ');
                sb.append(c);
                space = false;
            } else {
                space = true;
            }
        }
        if (q) sb.append('?');
        return sb.toString();
    }

    private void addRule(String left, String right) {
        List<String[]> groups = altGroups(left);
        List<String[]> outGroups = altGroups(right);
        // "(kick|kicked) the bucket" -> "(die|died)": groups of equal size are walked together
        int paired = -1;
        if (outGroups.size() == 1) {
            for (int i = 0; i < groups.size(); i++) {
                if (groups.get(i).length == outGroups.get(0).length) { paired = i; break; }
            }
            if (paired < 0) throw new IllegalArgumentException("no matching group: " + left + " => " + right);
        } else if (outGroups.size() > 1) {
            throw new IllegalArgumentException("one group at most on the right: " + right);
        }
        if (paired < 0) {
            compile(left, right);
            return;
        }
        String[] ins = groups.get(paired), outs = outGroups.get(0);
        for (int k = 0; k < ins.length; k++) {
            compile(replaceGroup(left, paired, ins[k]), replaceGroup(right, 0, outs[k]));
        }
    }

    private void compile(String left, String right) {
        StringBuilder re = new StringBuilder("(?i)(?<![\\w'])");
        String key = "";
        boolean first = true;
        for (String tok : tokens(left)) {
            if (tok.equals("{end}")) {
                re.append("(?=\\s*(?:[.,;:!?…]|$))");
                continue;
            }
            if (tok.equals("{brk}")) {
                re.append("(?=\\s*(?:[.,;:!?…]|$)|\\s+(?:on|in|at|from|and|but|or|when|because|before|after|again"
                        + "|for|with|right|here|there|now|today|tonight|yesterday|last|so|if|while|until|by)\\b)");
                continue;
            }
            if (!first) re.append("\\s+");
            first = false;
            if (isGroup(tok)) {
                re.append("(?:");
                String[] alts = alts(tok);
                for (int i = 0; i < alts.length; i++) {
                    if (i > 0) re.append('|');
                    re.append(Pattern.quote(alts[i]));
                }
                re.append(')');
            } else if (tok.equals("{poss}")) {
                re.append("(?<poss>").append(POSS).append(')');
            } else if (tok.equals("{obj}")) {
                re.append("(?<obj>me|you|him|her|us|them|it|this|that|(?-i:[A-Z][a-z]+)"
                        + "|(?:my|your|his|her|our|their|the) \\w+)");
            } else if (tok.equals("{who}")) {
                re.append("(?<obj>me|you|him|her|us|them|everyone|everybody|(?-i:[A-Z][a-z]+)"
                        + "|(?:my|your|his|her|our|their) \\w+)");
            } else if (tok.equals("{pro}")) {
                re.append("(?<obj>me|you|him|her|us|them|everyone|everybody|(?-i:[A-Z][a-z]+))");
            } else if (tok.equals("{w}")) {
                re.append("(?<w>[\\w'-]+)");
            } else if (tok.equals("{num}")) {
                re.append("(?<num>\\d[\\d,.]*|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty"
                        + "|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|few|couple)");
            } else {
                re.append(Pattern.quote(tok));
                if (tok.length() > key.length()) key = tok;
            }
        }
        re.append("(?![\\w'])");
        rules.add(new Rule(key.toLowerCase(Locale.ENGLISH), Pattern.compile(re.toString()), right));
    }

    private static String fill(String out, Matcher m) {
        if (out.indexOf('{') < 0) return out;
        String poss = group(m, "poss");
        String p = poss == null ? null : poss.toLowerCase(Locale.ENGLISH);
        String obj = group(m, "obj");
        String r = out;
        if (p != null) {
            r = r.replace("{poss}", p).replace("{subj}", TO_SUBJ.get(p)).replace("{refl}", TO_REFL.get(p));
            if (obj == null) r = r.replace("{obj}", TO_OBJ.get(p));
        }
        if (obj != null) r = r.replace("{obj}", obj);
        String w = group(m, "w");
        if (w != null) r = r.replace("{w}", w);
        String n = group(m, "num");
        if (n != null) r = r.replace("{num}", n);
        return r;
    }

    private static String group(Matcher m, String name) {
        try { return m.group(name); } catch (IllegalArgumentException e) { return null; }
    }

    private static final Pattern A_VOWEL = Pattern.compile("\\b([Aa]) (?=(?:[aeio]|un(?!i)|under|up|ugly)\\w)");
    private static final Pattern AN_CONS = Pattern.compile("\\b([Aa])n (?=[bcdfgjklmnpqrstvwxyz]\\w)");
    private static final Pattern A_A = Pattern.compile("\\b(a|an|the) (?:a|an) ", Pattern.CASE_INSENSITIVE);
    private static final Pattern VERY_VERY = Pattern.compile("\\b(?:so|too|really|very) very\\b", Pattern.CASE_INSENSITIVE);

    /** After swapping words, "a old" must read "an old" and "a a" must not survive. */
    private static String fixArticles(String s) {
        s = A_A.matcher(s).replaceAll("$1 ");
        s = VERY_VERY.matcher(s).replaceAll("very");
        s = A_VOWEL.matcher(s).replaceAll("$1n ");
        return AN_CONS.matcher(s).replaceAll("$1 ");
    }

    /** Splits on spaces but keeps "(took part|takes part)" in one piece. */
    private static List<String> tokens(String s) {
        List<String> t = new ArrayList<>();
        int depth = 0, start = 0;
        for (int i = 0; i <= s.length(); i++) {
            char c = i == s.length() ? ' ' : s.charAt(i);
            if (c == '(') depth++;
            if (c == ')') depth--;
            if (c == ' ' && depth == 0) {
                if (i > start) t.add(s.substring(start, i));
                start = i + 1;
            }
        }
        return t;
    }

    private static boolean isGroup(String tok) {
        return tok.startsWith("(") && tok.endsWith(")") && tok.indexOf('|') > 0;
    }

    private static String[] alts(String tok) { return tok.substring(1, tok.length() - 1).split("\\|"); }

    private static List<String[]> altGroups(String s) {
        List<String[]> g = new ArrayList<>();
        for (String tok : tokens(s)) if (isGroup(tok)) g.add(alts(tok));
        return g;
    }

    private static String replaceGroup(String s, int index, String with) {
        StringBuilder sb = new StringBuilder();
        int seen = 0;
        for (String tok : tokens(s)) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(isGroup(tok) && seen++ == index ? with : tok);
        }
        return sb.toString();
    }

    private static Map<String, String> map(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }
}
