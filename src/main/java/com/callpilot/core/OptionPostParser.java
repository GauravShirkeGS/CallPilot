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
    private static final Pattern TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?|[A-Z][A-Z0-9&']*(?:-[A-Z][A-Z0-9&']*)*|[/@#-]|\\++");
    private static final Pattern LETTERS_NUMBER = Pattern.compile("([A-Z]+)(\\d+(?:\\.\\d+)?)");
    /** A number written with thousands commas: 3,150.50 / 12,500 / 1,25,000. Any other comma between digits is unclear. */
    private static final Pattern THOUSANDS =
            Pattern.compile("(?<![\\d,.])(?:\\d{1,2}(?:,\\d{2})*,\\d{3}|\\d{1,2}(?:,\\d{3})+)(?:\\.\\d+)?(?![\\d,])");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9&-]{0,19}");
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
        return parse(text, false);
    }

    /**
     * Reads a call. With splitCall, a short entry range "140-45" is read as 140 to 145 (owner, 29 Dec 2026): only for a
     * call split over several posts, and the usual checks (stop loss below 140, target 1 above 145) still apply.
     * A call with its name, strike, CE/PE and entry but no target or stop loss throws {@link Incomplete}.
     */
    public Command.Buy parse(String text, boolean splitCall) {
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
            if (s.equals("#")) {
                throw new CallPilotException("a number with a comma that is not clear (numbers are never guessed)");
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
        boolean aboveWord = false, entryWord = false;
        boolean[] shorthand = {false};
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
                        entry = entry(entry, t, used, p + 1, shorthand);
                    }
                }
                case "ABOVE", "ABV" -> {
                    aboveWord = true;
                    entry = entry(entry, t, used, p + 1, shorthand);
                    entry.plus = entry.high == null;
                }
                case "AT", "@", "ENTRY", "NEAR", "CMP" -> {
                    if (key.equals("ENTRY") && p + 1 < t.size() && Set.of("ABOVE", "AT", "NEAR").contains(t.get(p + 1))) {
                        continue;
                    }
                    entryWord = true;
                    entry = entry(entry, t, used, p + 1, shorthand);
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
                    // "230 / 250 / 270" or "450 470": every target is kept.
                    while (q < t.size() && !used[q]) {
                        if (q + 1 < t.size() && t.get(q).equals("/")) {
                            used[q] = true;
                            targets.add(number("target", t, used, q + 1));
                            q = skipPlus(t, used, q + 2);
                        } else if (NUMBER.matcher(t.get(q)).matches()) {
                            targets.add(number("target", t, used, q));
                            q = skipPlus(t, used, q + 1);
                        } else {
                            break;
                        }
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
                    if (key.equals("-")) {
                        throw new CallPilotException("a dash between two numbers is only read as a range right after Buy");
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
        if (buys == 0 && !aboveWord && !entryWord) {
            throw new CallPilotException("no BUY or ABOVE");
        }
        if (entry != null && (sl == null || targets.isEmpty())) {
            String what = name + " " + strike.toPlainString() + " " + type + " · buy " + entry.low.toPlainString()
                    + (entry.high != null ? " to " + entry.high.toPlainString() : entry.plus ? " ++" : "");
            throw new Incomplete(what, targets.isEmpty(), sl == null);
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
        if (shorthand[0] && !splitCall) {
            throw new CallPilotException("unclear entry range: a short range such as 140-45 is only read in a call split over"
                    + " several posts");
        }
        Command.OptionSpec spec = new Command.OptionSpec(name, strike, type, day, month, year);
        return new Command.Buy(spec.label(), entry.low, sl, targets.get(0), null, null, null,
                entry.plus && entry.high == null, spec, entry.high, targets, tag);
    }

    /** Reads "160", "160 ++" or "170 - 180" starting at i. */
    private static Entry entry(Entry before, List<String> t, boolean[] used, int i, boolean[] shorthand) {
        if (before != null) {
            throw new CallPilotException("more than one entry price");
        }
        Entry e = new Entry();
        e.low = number("entry price", t, used, i);
        int q = i + 1;
        if (q + 1 < t.size() && !used[q] && t.get(q).equals("-") && NUMBER.matcher(t.get(q + 1)).matches()) {
            used[q] = true;
            e.high = number("entry range", t, used, q + 1);
            BigDecimal full = e.high.compareTo(e.low) <= 0 ? shorthand(e.low, t.get(q + 1)) : null;
            if (full != null) {
                e.high = full;
                shorthand[0] = true;
            }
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

    /** A call with its option and entry, but without its targets or stop loss yet: they may come in the next posts. */
    public static final class Incomplete extends CallPilotException {
        public final String understood;
        public final boolean needTargets;
        public final boolean needStop;

        Incomplete(String understood, boolean needTargets, boolean needStop) {
            super("no " + (needTargets && needStop ? "target or stop loss" : needTargets ? "target" : "stop loss"));
            this.understood = understood;
            this.needTargets = needTargets;
            this.needStop = needStop;
        }
    }

    /** "140" and "45": 145 (the last digits of 140 replaced). Null when that does not give a higher number. */
    static BigDecimal shorthand(BigDecimal from, String to) {
        String f = from.toPlainString();
        if (f.contains(".") || to.contains(".") || to.length() >= f.length()) {
            return null;
        }
        BigDecimal full = new BigDecimal(f.substring(0, f.length() - to.length()) + to);
        return full.compareTo(from) > 0 ? full : null;
    }

    /** The words and numbers of a post, upper case, without emojis and tag words. Shared with ChannelPostParser. */
    static List<String> tokens(String text) {
        ReaderWords words = ReaderWords.current();
        ReaderWords.Compiled c = words.compiled();
        String clean = (text == null ? "" : text).toUpperCase(Locale.ROOT).replace('’', '\'')
                .replace('–', '-').replace('—', '-');
        // Words with symbols or spaces ("STOP LOSS", "S/L", "S.L", 🎯, 💀) are read before symbols are dropped.
        for (String[] p : c.phrases()) {
            String body = Pattern.quote(p[0]).replace(" ", "\\E[\\s.-]*\\Q");
            String before = Character.isLetter(p[0].charAt(0)) ? "(?<![A-Z])" : "";
            // A symbol word (🎯, 💀, @) only counts right before a number; elsewhere it is decoration ("Sl hit 🎯").
            String after = Character.isLetter(p[0].charAt(p[0].length() - 1)) ? "(?![A-Z])"
                    : Character.isLetter(p[0].charAt(0)) ? "" : "(?=[\\s:=|.-]*₹?\\s*\\d)";
            clean = clean.replaceAll(before + body + after, " " + Matcher.quoteReplacement(p[1]) + " ");
        }
        // Emojis, bullets and : = | are dropped.
        clean = clean.replaceAll("[^A-Z0-9₹.,/@+&'\\-\\s]", " ");
        clean = Tag.strip(clean);
        Matcher th = THOUSANDS.matcher(clean);
        StringBuilder sb = new StringBuilder();
        while (th.find()) {
            th.appendReplacement(sb, th.group().replace(",", ""));
        }
        th.appendTail(sb);
        clean = sb.toString()
                .replaceAll("(?<=\\d),(?=\\d)", " # ")
                // A dot is kept only inside a number.
                .replaceAll("(?<!\\d)\\.|\\.(?!\\d)", " ")
                .replaceAll("\\bBANK\\s+NIFTY\\b", "BANKNIFTY").replaceAll("\\bFIN\\s+NIFTY\\b", "FINNIFTY")
                .replaceAll("\\bMIDCP\\s+NIFTY\\b", "MIDCPNIFTY")
                .replaceAll("\\b(EX|EXP|EXPIRY)\\s*-\\s*(?=\\d|[A-Z])", "$1 ");
        List<String> raw = new ArrayList<>();
        Matcher m = TOKEN.matcher(clean);
        while (m.find()) {
            String s = m.group();
            Matcher stuck = c.stuckType().matcher(s);
            Matcher monthYear = MONTH_YEAR.matcher(s);
            Matcher lettersNumber = LETTERS_NUMBER.matcher(s);
            if (stuck.matches()) {
                raw.add(stuck.group(1));
                raw.add(stuck.group(2));
                raw.add(stuck.group(3));
            } else if (monthYear.matches()) {
                raw.add(monthYear.group(1));
                raw.add(monthYear.group(2));
            } else if (lettersNumber.matches() && words.canonical(lettersNumber.group(1)) != null) {
                // "TG230", "SL160", "NIFTY25000"
                raw.add(lettersNumber.group(1));
                raw.add(lettersNumber.group(2));
            } else {
                raw.add(s);
            }
        }
        // A dash counts only between two numbers ("190 - 200"); anywhere else it is a separator and dropped.
        List<String> t = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            String s = raw.get(i);
            if (s.equals("-") && !(i > 0 && i + 1 < raw.size() && NUMBER.matcher(raw.get(i - 1)).matches()
                    && NUMBER.matcher(raw.get(i + 1)).matches())) {
                continue;
            }
            t.add(s);
        }
        List<String> written = List.copyOf(t);
        for (int i = 0; i < t.size(); i++) {
            String s = t.get(i);
            if (!s.matches("[A-Z]+")) {
                continue;
            }
            String to = words.canonical(s);
            if (to != null) {
                t.set(i, to);
            }
        }
        // A short buy word ("BY") only counts right before a number in a post that names CE or PE: "by 210", not
        // "profit booked by 10 points".
        boolean option = t.contains("CE") || t.contains("PE");
        for (int i = 0; i < t.size(); i++) {
            if (t.get(i).equals("BUY") && written.get(i).length() <= 2
                    && !(option && i + 1 < t.size() && NUMBER.matcher(t.get(i + 1)).matches())) {
                t.set(i, written.get(i));
            }
        }
        return t;
    }
}
