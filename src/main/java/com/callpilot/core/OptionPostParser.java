package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Month;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads option calls such as "Sensex 82700 pe / Buy - 160 ++ / Tg - 180 / 200 ++ / Sl 100". Only buying CE or PE is
 * supported. The contract must be written as NAME STRIKE CE|PE ("82700PE" joined is fine). Entry, stop loss and targets
 * are premiums. Emojis, dashes, spaces and letter case do not matter. Any other word or number that is not understood
 * refuses the whole post: nothing is guessed.
 * <ul>
 * <li>Entry: BUY or ABOVE. "160 ++" or "ABOVE 160": at 160 or higher, up to a limit set in the configuration.
 * "170 - 180" (with or without ++): only from 170 to 180.
 * <li>Targets: TG, TGT, TRG, TARGET; "180 / 200 ++": every target is kept; a "+" after a target is ignored.
 * <li>Expiry: a date right after CE/PE, or EX/EXP/EXPIRY anywhere: "EX 15 JN" (15 January), "EX - JAN" (January's
 * monthly expiry). Without one the nearest expiry is used. A stated expiry is never replaced by another.
 * <li>Tags: risky, high risk, low quantity (RISKY); btst, stbt, overnight, carry, positional (BTST, which wins).
 * </ul>
 */
public final class OptionPostParser {
    private static final Pattern TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?|[A-Z][A-Z0-9&'-]*|[/@-]|\\++");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9&-]{0,19}");
    private static final Pattern STUCK_CONTRACT = Pattern.compile("([A-Z][A-Z&-]*?)(\\d{2,6}(?:\\.\\d{1,2})?)(CE|PE)");
    private static final List<String> MONTHS =
            List.of("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC");
    /** Short forms the channel uses. "JN" is January (the owner's rule). */
    private static final Map<String, Integer> MONTH_ALIASES = Map.of("JN", 1);
    private static final Pattern MONTH_YEAR = Pattern.compile("(" + String.join("|", MONTHS) + ")(\\d{2}|\\d{4})");

    private static final Set<String> ENTRY_WORDS = Set.of("ABOVE", "ABV", "AT", "@", "ENTRY", "NEAR", "CMP");
    private static final Set<String> FILLER = Set.of("INTRADAY", "OPTION", "OPTIONS", "INDEX", "PREMIUM", "RS", "INR",
            "TODAY", "NOW", "NSE", "BSE", "NFO", "BFO", "PRICE", "TRADE");
    private static final Set<String> EXPIRY_WORDS = Set.of("EX", "EXP", "EXPIRY");
    private static final Set<String> SELLING = Set.of("SELL", "SHORT", "WRITE", "WRITING", "WRITER");
    private static final Set<String> FUTURES = Set.of("FUT", "FUTURE", "FUTURES");
    private static final Set<String> QUANTITY = Set.of("LOT", "LOTS", "QTY", "QUANTITY");
    private static final Set<String> CALL_PUT = Set.of("CALL", "CALLS", "PUT", "PUTS");
    private static final Set<String> NOT_A_NAME = new HashSet<>();

    static {
        NOT_A_NAME.addAll(Set.of("BUY", "SL", "TGT", "CE", "PE"));
        NOT_A_NAME.addAll(ENTRY_WORDS);
        NOT_A_NAME.addAll(FILLER);
        NOT_A_NAME.addAll(EXPIRY_WORDS);
        NOT_A_NAME.addAll(MONTHS);
        NOT_A_NAME.addAll(MONTH_ALIASES.keySet());
    }

    /** True when the text names a CE or PE, so it must be read as an option call. */
    public static boolean isOption(String text) {
        List<String> t = tokens(text);
        return t.contains("CE") || t.contains("PE");
    }

    /** The entry as read: low is the entry; high the top of a range; plus for "160 ++". */
    private static final class Entry {
        BigDecimal low;
        BigDecimal high;
        boolean plus;
    }

    public Command.Buy parse(String text) {
        Tag tag = Tag.of(text);
        List<String> t = tokens(text);
        for (String s : t) {
            if (SELLING.contains(s)) {
                throw new CallPilotException("option selling is not supported, only buying CE or PE");
            }
            if (FUTURES.contains(s)) {
                throw new CallPilotException("futures are not supported");
            }
            if (QUANTITY.contains(s)) {
                throw new CallPilotException("the post mentions lots or quantity, but CallPilot works out the quantity itself");
            }
            if (CALL_PUT.contains(s)) {
                throw new CallPilotException("write CE or PE instead of CALL or PUT");
            }
        }
        List<Integer> types = new ArrayList<>();
        for (int i = 0; i < t.size(); i++) {
            if (t.get(i).equals("CE") || t.get(i).equals("PE")) {
                types.add(i);
            }
        }
        if (types.size() != 1) {
            throw new CallPilotException(types.isEmpty() ? "no CE or PE" : "more than one CE or PE in the post");
        }
        int k = types.get(0);
        if (k < 1 || !NUMBER.matcher(t.get(k - 1)).matches() || new BigDecimal(t.get(k - 1)).signum() == 0) {
            throw new CallPilotException("no strike price right before " + t.get(k));
        }
        if (k < 2 || !NAME.matcher(t.get(k - 2)).matches() || NOT_A_NAME.contains(t.get(k - 2))) {
            throw new CallPilotException("no index or stock name before the strike, for example: SENSEX 82000 CE");
        }
        boolean[] used = new boolean[t.size()];
        used[k - 2] = used[k - 1] = used[k] = true;
        String name = t.get(k - 2);
        BigDecimal strike = new BigDecimal(t.get(k - 1));
        OptionType type = OptionType.valueOf(t.get(k));

        // An expiry date may follow CE or PE directly.
        int[] expiry = null;
        int j = k + 1;
        if (j < t.size() && EXPIRY_WORDS.contains(t.get(j))) {
            used[j] = true;
            expiry = expiry(t, used, j + 1);
        } else {
            int[] date = date(t, j);
            if (date != null) {
                expiry = date;
                mark(used, j, date[3]);
            }
        }

        Entry entry = null;
        BigDecimal sl = null;
        List<BigDecimal> targets = new ArrayList<>();
        int buys = 0;
        boolean aboveWord = false;
        for (int p = 0; p < t.size(); p++) {
            if (used[p]) {
                continue;
            }
            String key = t.get(p);
            used[p] = true;
            switch (key) {
                case "BUY" -> {
                    buys++;
                    if (p + 1 < t.size() && !used[p + 1] && NUMBER.matcher(t.get(p + 1)).matches()) {
                        entry = entry(entry, t, used, p + 1);
                    }
                }
                case "ABOVE", "ABV" -> {
                    aboveWord = true;
                    entry = entry(entry, t, used, p + 1);
                    entry.plus = entry.high == null;
                }
                case "AT", "@", "ENTRY", "NEAR", "CMP" -> {
                    if (key.equals("ENTRY") && p + 1 < t.size() && Set.of("ABOVE", "AT", "NEAR").contains(t.get(p + 1))) {
                        continue;
                    }
                    entry = entry(entry, t, used, p + 1);
                }
                case "SL" -> {
                    if (sl != null) {
                        throw new CallPilotException("more than one stop loss");
                    }
                    sl = number("stop loss", t, used, p + 1);
                }
                case "TGT" -> {
                    if (!targets.isEmpty()) {
                        throw new CallPilotException("more than one target line");
                    }
                    int q = p + 1;
                    targets.add(number("target", t, used, q));
                    q = skipPlus(t, used, q + 1);
                    while (q + 1 < t.size() && !used[q] && t.get(q).equals("/")) {
                        used[q] = true;
                        targets.add(number("target", t, used, q + 1));
                        q = skipPlus(t, used, q + 2);
                    }
                }
                case "EX", "EXP", "EXPIRY" -> {
                    if (expiry != null) {
                        throw new CallPilotException("more than one expiry");
                    }
                    expiry = expiry(t, used, p + 1);
                }
                default -> {
                    if (FILLER.contains(key)) {
                        continue;
                    }
                    if (key.startsWith("+")) {
                        throw new CallPilotException("not understood: \"" + key + "\" (a plus only counts right after the entry or a target)");
                    }
                    if (NUMBER.matcher(key).matches()) {
                        throw new CallPilotException("the number " + key + " has no label (BUY, SL or TG)");
                    }
                    throw new CallPilotException("not understood: \"" + key + "\"");
                }
            }
        }
        if (buys > 1) {
            throw new CallPilotException("more than one BUY");
        }
        if (buys == 0 && !aboveWord) {
            throw new CallPilotException("no BUY or ABOVE");
        }
        if (entry == null || sl == null || targets.isEmpty()) {
            throw new CallPilotException("no " + (entry == null ? "entry premium" : sl == null ? "stop loss" : "target"));
        }
        BigDecimal top = entry.high != null ? entry.high : entry.low;
        if (sl.compareTo(entry.low) >= 0 || targets.get(0).compareTo(top) <= 0) {
            throw new CallPilotException("the stop loss must be below the entry premium and the first target above it");
        }
        for (int i = 1; i < targets.size(); i++) {
            if (targets.get(i).compareTo(targets.get(i - 1)) <= 0) {
                throw new CallPilotException("the targets must rise: " + targets);
            }
        }
        Integer day = null, month = null, year = null;
        if (expiry != null) {
            day = expiry[0] == 0 ? null : expiry[0];
            month = expiry[1];
            year = expiry[2] == 0 ? null : expiry[2];
        }
        Command.OptionSpec spec = new Command.OptionSpec(name, strike, type, day, month, year);
        return new Command.Buy(spec.label(), entry.low, sl, targets.get(0), null, null, null,
                entry.plus && entry.high == null, spec, entry.high, targets, tag);
    }

    /** Reads "160", "160 ++" or "170 - 180" starting at i. */
    private static Entry entry(Entry before, List<String> t, boolean[] used, int i) {
        if (before != null) {
            throw new CallPilotException("more than one entry price");
        }
        Entry e = new Entry();
        e.low = number("entry price", t, used, i);
        int q = i + 1;
        if (q + 1 < t.size() && !used[q] && t.get(q).equals("-") && NUMBER.matcher(t.get(q + 1)).matches()) {
            used[q] = true;
            e.high = number("entry range", t, used, q + 1);
            if (e.high.compareTo(e.low) <= 0) {
                throw new CallPilotException("unclear entry range " + e.low.toPlainString() + " - " + e.high.toPlainString());
            }
            q += 2;
        }
        if (q < t.size() && !used[q] && t.get(q).startsWith("+")) {
            used[q] = true;
            e.plus = true;
        }
        return e;
    }

    private static int skipPlus(List<String> t, boolean[] used, int q) {
        if (q < t.size() && !used[q] && t.get(q).startsWith("+")) {
            used[q] = true;
            return q + 1;
        }
        return q;
    }

    /** After EX: "15 JN", "15 JAN 2027", "15-01-2027" or a month alone ("JAN"): {day or 0, month, year or 0, end}. */
    private static int[] expiry(List<String> t, boolean[] used, int i) {
        int[] date = date(t, i);
        if (date == null && i < t.size() && month(t.get(i)) > 0) {
            int month = month(t.get(i));
            int end = i + 1;
            int year = 0;
            if (end < t.size() && isYear(t.get(end))) {
                year = year(t.get(end));
                end++;
            }
            date = new int[] {0, month, year, end};
        }
        if (date == null) {
            throw new CallPilotException("no clear expiry date, use for example: EX 15 JAN, EX - JAN or 31-12-2026");
        }
        mark(used, i, date[3]);
        return date;
    }

    private static void mark(boolean[] used, int from, int to) {
        for (int p = from; p < to; p++) {
            used[p] = true;
        }
    }

    private static int month(String s) {
        int i = MONTHS.indexOf(s);
        return i >= 0 ? i + 1 : MONTH_ALIASES.getOrDefault(s, 0);
    }

    /** {day, month, year or 0, index after the date}, or null when no date starts at i. */
    private static int[] date(List<String> t, int i) {
        if (i >= t.size() || !t.get(i).matches("\\d{1,2}")) {
            return null;
        }
        int day = Integer.parseInt(t.get(i));
        int month, year = 0, end;
        if (i + 1 < t.size() && month(t.get(i + 1)) > 0) {
            month = month(t.get(i + 1));
            end = i + 2;
            if (end < t.size() && isYear(t.get(end))) {
                year = year(t.get(end));
                end++;
            }
        } else if (i + 4 < t.size() && Set.of("-", "/").contains(t.get(i + 1)) && t.get(i + 3).equals(t.get(i + 1))
                && t.get(i + 2).matches("\\d{1,2}") && isYear(t.get(i + 4))) {
            month = Integer.parseInt(t.get(i + 2));
            year = year(t.get(i + 4));
            end = i + 5;
        } else {
            return null;
        }
        if (month < 1 || month > 12 || day < 1
                || day > (year == 0 ? Month.of(month).maxLength() : YearMonth.of(year, month).lengthOfMonth())) {
            throw new CallPilotException("the expiry is not a real date");
        }
        return new int[] {day, month, year, end};
    }

    private static boolean isYear(String s) {
        return s.matches("2[5-9]|3\\d|20[2-3]\\d");
    }

    private static int year(String s) {
        return s.length() == 2 ? 2000 + Integer.parseInt(s) : Integer.parseInt(s);
    }

    private static BigDecimal number(String name, List<String> t, boolean[] used, int i) {
        if (i >= t.size() || used[i] || !NUMBER.matcher(t.get(i)).matches() || new BigDecimal(t.get(i)).signum() == 0) {
            throw new CallPilotException("no clear number for the " + name);
        }
        used[i] = true;
        return new BigDecimal(t.get(i));
    }

    /** The words and numbers of a post, upper case, without emojis and tag words. Shared with ChannelPostParser. */
    static List<String> tokens(String text) {
        String clean = (text == null ? "" : text).toUpperCase(Locale.ROOT).replace('’', '\'')
                .replace('–', '-').replace('—', '-')
                .replaceAll("[^A-Z0-9₹.,/@+&'\\-\\s]", " ");
        clean = Tag.strip(clean)
                .replaceAll("(?<=\\d),(?=\\d{2,3})", "")
                .replaceAll("\\bBANK\\s+NIFTY\\b", "BANKNIFTY").replaceAll("\\bFIN\\s+NIFTY\\b", "FINNIFTY")
                .replaceAll("STOP[ -]*LOSS", "SL").replaceAll("\\bS/L\\b", "SL")
                .replaceAll("\\b(TARGETS?|TGTS?|TP|TG|TRG)(?=\\d|\\b)", "TGT ").replaceAll("\\bSL(?=\\d)", "SL ")
                .replaceAll("\\b(BUY|ABOVE|ABV|ENTRY|AT)(?=\\d)", "$1 ")
                .replaceAll("\\b(SL|TGT|ABOVE|ABV|AT|ENTRY|NEAR|CMP|BUY)\\s*-\\s*(?=₹?\\d)", "$1 ")
                .replaceAll("\\b(EX|EXP|EXPIRY)\\s*-\\s*(?=\\d|[A-Z])", "$1 ");
        List<String> t = new ArrayList<>();
        Matcher m = TOKEN.matcher(clean);
        while (m.find()) {
            String s = m.group();
            Matcher stuck = STUCK_CONTRACT.matcher(s);
            Matcher monthYear = MONTH_YEAR.matcher(s);
            if (stuck.matches()) {
                t.add(stuck.group(1));
                t.add(stuck.group(2));
                t.add(stuck.group(3));
            } else if (monthYear.matches()) {
                t.add(monthYear.group(1));
                t.add(monthYear.group(2));
            } else {
                t.add(s);
            }
        }
        return t;
    }
}
