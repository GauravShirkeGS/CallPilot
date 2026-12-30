package com.callpilot.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The words a call may use for buy, target, stop loss, CE and PE (owner, 30 Dec 2026). Set in application.yml under
 * callpilot.reader; an empty list keeps the defaults. Words are flexible, numbers never: a word of 5 or more letters
 * may have one wrong, missing or swapped letter, but only when exactly one known word fits, and never CE, PE, CALL or
 * PUT. A number is never guessed, corrected or completed.
 */
public record ReaderWords(List<String> buy, List<String> target, List<String> stopLoss, List<String> ce, List<String> pe) {
    public static final ReaderWords DEFAULT = new ReaderWords(
            List.of("buy", "by", "above", "abv", "entry", "@"),
            List.of("tg", "tgt", "trg", "trgt", "target", "traget", "tp", "🎯"),
            List.of("sl", "s.l", "s/l", "stoploss", "stop loss", "💀", "🚫"),
            List.of("ce", "call"),
            List.of("pe", "put"));

    /** Index names: corrected only when exactly one fits, so NIFTY, BANKNIFTY, FINNIFTY and MIDCPNIFTY are never mixed up. */
    static final List<String> INDEXES = List.of("NIFTY", "BANKNIFTY", "FINNIFTY", "MIDCPNIFTY", "SENSEX", "BANKEX");
    /** Words that keep their own meaning in the buy list: ABOVE/ABV mean "at or above"; ENTRY and @ an entry price. */
    private static final Set<String> OWN_BUY_WORDS = Set.of("BUY", "ABOVE", "ABV", "ENTRY", "@");
    /** Never corrected: one letter changes CE into PE. */
    private static final Set<String> EXACT_ONLY = Set.of("CE", "PE", "CALL", "PUT");

    private static volatile ReaderWords current = DEFAULT;

    public static ReaderWords current() {
        return current;
    }

    /** Uses these words from now on. Null or empty lists keep the defaults. */
    public static void use(ReaderWords words) {
        current = words == null ? DEFAULT : new ReaderWords(or(words.buy, DEFAULT.buy), or(words.target, DEFAULT.target),
                or(words.stopLoss, DEFAULT.stopLoss), or(words.ce, DEFAULT.ce), or(words.pe, DEFAULT.pe));
    }

    private static List<String> or(List<String> list, List<String> fallback) {
        return list == null || list.isEmpty() ? fallback : list;
    }

    // ---- Compiled form, built once per word list ----------------------------------------------------------

    /** Written word (upper case) → the word the parser reads: BUY, ABOVE, ABV, ENTRY, @, TGT, SL, CE or PE. */
    record Compiled(Map<String, String> words, List<String[]> phrases, List<String> fuzzy, Pattern stuckType) {}

    private static final Map<ReaderWords, Compiled> CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    Compiled compiled() {
        return CACHE.computeIfAbsent(this, ReaderWords::compile);
    }

    private static Compiled compile(ReaderWords w) {
        Map<String, String> words = new HashMap<>();
        List<String[]> phrases = new ArrayList<>();
        add(words, phrases, w.buy, null);
        add(words, phrases, w.target, "TGT");
        add(words, phrases, w.stopLoss, "SL");
        add(words, phrases, w.ce, "CE");
        add(words, phrases, w.pe, "PE");
        // Plurals and old forms that were always read.
        words.putIfAbsent("TARGETS", "TGT");
        words.putIfAbsent("TGTS", "TGT");
        phrases.sort(Comparator.comparingInt((String[] p) -> p[0].length()).reversed());
        List<String> fuzzy = new ArrayList<>(INDEXES);
        for (Map.Entry<String, String> e : words.entrySet()) {
            if (e.getKey().matches("[A-Z]{5,}") && !EXACT_ONLY.contains(e.getKey())) {
                fuzzy.add(e.getKey());
            }
        }
        List<String> types = new ArrayList<>();
        for (Map.Entry<String, String> e : words.entrySet()) {
            if ((e.getValue().equals("CE") || e.getValue().equals("PE")) && e.getKey().matches("[A-Z]+")) {
                types.add(e.getKey());
            }
        }
        types.sort(Comparator.comparingInt(String::length).reversed());
        Pattern stuck = Pattern.compile("([A-Z][A-Z&]*?)(\\d{2,6}(?:\\.\\d{1,2})?)(" + String.join("|", types) + ")");
        return new Compiled(Map.copyOf(words), List.copyOf(phrases), List.copyOf(fuzzy), stuck);
    }

    private static void add(Map<String, String> words, List<String[]> phrases, List<String> list, String canonical) {
        for (String raw : list) {
            String s = raw.trim().toUpperCase(Locale.ROOT);
            if (s.isEmpty()) {
                continue;
            }
            String to = canonical != null ? canonical : OWN_BUY_WORDS.contains(s) ? s : "BUY";
            if (s.matches("[A-Z]+")) {
                words.put(s, to);
            } else {
                phrases.add(new String[] {s, to});
            }
        }
    }

    /** The word the parser reads for a written word, or null. One letter off is allowed only as described above. */
    String canonical(String word) {
        Compiled c = compiled();
        String exact = c.words().get(word);
        if (exact != null) {
            return exact;
        }
        if (INDEXES.contains(word)) {
            return word;
        }
        if (word.length() < 4 || !word.matches("[A-Z]+")) {
            return null;
        }
        String found = null;
        for (String known : c.fuzzy()) {
            if (known.length() >= 5 && oneOff(word, known)) {
                String to = c.words().getOrDefault(known, known);
                if (found != null && !found.equals(to)) {
                    return null; // two words fit: not clear
                }
                found = to;
            }
        }
        return found;
    }

    /** written is known with one letter wrong, one letter missing, or two neighbouring letters swapped. */
    static boolean oneOff(String written, String known) {
        String a = written, b = known;
        if (a.equals(b)) {
            return false;
        }
        int la = a.length(), lb = b.length();
        if (la == lb) {
            int first = -1, diffs = 0;
            for (int i = 0; i < la; i++) {
                if (a.charAt(i) != b.charAt(i)) {
                    if (diffs++ == 0) {
                        first = i;
                    }
                }
            }
            if (diffs == 1) {
                return true;
            }
            return diffs == 2 && first + 1 < la && a.charAt(first) == b.charAt(first + 1)
                    && a.charAt(first + 1) == b.charAt(first) && a.substring(first + 2).equals(b.substring(first + 2));
        }
        if (lb - la != 1) {
            return false; // an extra letter is not one of the allowed slips
        }
        String s = a, l = b;
        int i = 0;
        while (i < s.length() && s.charAt(i) == l.charAt(i)) {
            i++;
        }
        return s.substring(i).equals(l.substring(i + 1));
    }
}
