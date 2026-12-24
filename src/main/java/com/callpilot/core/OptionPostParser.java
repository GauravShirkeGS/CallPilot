package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Month;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads option calls such as "Sensex 82000 ce / Buy 420 / Tgt 500 / Sl 380". Only buying CE or PE is supported.
 * The contract must be written as NAME STRIKE CE|PE, optionally followed by an expiry date. Entry, stop loss and
 * target are premiums. Any word or number that is not understood refuses the whole post: nothing is guessed.
 */
public final class OptionPostParser {
    private static final Pattern TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?|[A-Z][A-Z0-9&'-]*|[/@-]");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9&-]{0,19}");
    private static final Pattern STUCK_CONTRACT = Pattern.compile("([A-Z][A-Z&-]*?)(\\d{2,6}(?:\\.\\d{1,2})?)(CE|PE)");
    private static final List<String> MONTHS =
            List.of("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC");
    private static final Pattern MONTH_YEAR = Pattern.compile("(" + String.join("|", MONTHS) + ")(\\d{2}|\\d{4})");

    private static final Set<String> ENTRY_WORDS = Set.of("ABOVE", "ABV", "AT", "@", "ENTRY", "NEAR", "CMP");
    private static final Set<String> FILLER = Set.of("INTRADAY", "OPTION", "OPTIONS", "INDEX", "PREMIUM", "RS", "INR",
            "TODAY", "NOW", "NSE", "BSE", "NFO", "BFO", "PRICE");
    private static final Set<String> EXPIRY_WORDS = Set.of("EXP", "EXPIRY");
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
    }

    /** True when the text names a CE or PE, so it must be read as an option call. */
    public static boolean isOption(String text) {
        List<String> t = tokens(text);
        return t.contains("CE") || t.contains("PE");
    }

    public Command.Buy parse(String text) {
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

        // Optional expiry, right after CE or PE.
        Integer day = null, month = null, year = null;
        int j = k + 1;
        boolean expiryWord = j < t.size() && EXPIRY_WORDS.contains(t.get(j));
        if (expiryWord) {
            used[j++] = true;
        }
        int[] date = date(t, j);
        if (date != null) {
            day = date[0];
            month = date[1];
            year = date[2] == 0 ? null : date[2];
            for (int p = j; p < date[3]; p++) {
                used[p] = true;
            }
        } else if (expiryWord) {
            throw new CallPilotException("no clear expiry date, use for example: 31 DEC or 31-12-2026");
        }

        BigDecimal entry = null, sl = null, target = null;
        boolean above = false;
        int buys = 0;
        for (int p = 0; p < t.size(); p++) {
            if (used[p]) {
                continue;
            }
            String key = t.get(p);
            switch (key) {
                case "BUY" -> {
                    buys++;
                    if (p + 1 < t.size() && !used[p + 1] && NUMBER.matcher(t.get(p + 1)).matches()) {
                        entry = once(entry, "entry price", t, used, ++p);
                    }
                }
                case "ABOVE", "ABV", "AT", "@", "ENTRY", "NEAR", "CMP" -> {
                    if (key.equals("ENTRY") && p + 1 < t.size() && Set.of("ABOVE", "AT", "NEAR").contains(t.get(p + 1))) {
                        continue;
                    }
                    entry = once(entry, "entry price", t, used, ++p);
                    above = key.startsWith("AB");
                }
                case "SL" -> sl = once(sl, "stop loss", t, used, ++p);
                case "TGT" -> {
                    target = once(target, "target", t, used, ++p);
                    while (p + 2 < t.size() && t.get(p + 1).equals("/") && !used[p + 1]) {
                        number("target", t, used, p + 2);
                        p += 2;
                    }
                }
                default -> {
                    if (FILLER.contains(key)) {
                        continue;
                    }
                    if (NUMBER.matcher(key).matches()) {
                        throw new CallPilotException("the number " + key + " has no label (BUY, SL or TGT)");
                    }
                    throw new CallPilotException("not understood: \"" + key + "\"");
                }
            }
        }
        if (buys != 1) {
            throw new CallPilotException(buys == 0 ? "no BUY" : "more than one BUY");
        }
        if (entry == null || sl == null || target == null) {
            throw new CallPilotException("no " + (entry == null ? "entry premium" : sl == null ? "stop loss" : "target"));
        }
        if (sl.compareTo(entry) >= 0 || target.compareTo(entry) <= 0) {
            throw new CallPilotException("the stop loss must be below the entry premium and the target above it");
        }
        Command.OptionSpec spec = new Command.OptionSpec(name, strike, type, day, month, year);
        return new Command.Buy(spec.label(), entry, sl, target, null, null, null, above, spec);
    }

    /** {day, month, year or 0, index after the date}, or null when no date starts at i. */
    private static int[] date(List<String> t, int i) {
        if (i >= t.size() || !t.get(i).matches("\\d{1,2}")) {
            return null;
        }
        int day = Integer.parseInt(t.get(i));
        int month, year = 0, end;
        if (i + 1 < t.size() && MONTHS.contains(t.get(i + 1))) {
            month = MONTHS.indexOf(t.get(i + 1)) + 1;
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

    private static BigDecimal once(BigDecimal before, String name, List<String> t, boolean[] used, int i) {
        if (before != null) {
            throw new CallPilotException("more than one " + name);
        }
        return number(name, t, used, i);
    }

    private static BigDecimal number(String name, List<String> t, boolean[] used, int i) {
        if (i >= t.size() || used[i] || !NUMBER.matcher(t.get(i)).matches() || new BigDecimal(t.get(i)).signum() == 0) {
            throw new CallPilotException("no clear number for the " + name);
        }
        used[i] = true;
        return new BigDecimal(t.get(i));
    }

    static List<String> tokens(String text) {
        String clean = (text == null ? "" : text).toUpperCase(Locale.ROOT).replace('’', '\'')
                .replaceAll("(?<=\\d),(?=\\d{2,3})", "")
                .replaceAll("\\bBANK\\s+NIFTY\\b", "BANKNIFTY").replaceAll("\\bFIN\\s+NIFTY\\b", "FINNIFTY")
                .replaceAll("STOP[ -]*LOSS", "SL").replaceAll("\\bS/L\\b", "SL")
                .replaceAll("\\b(TARGETS?|TGTS?|TP)(?=\\d|\\b)", "TGT ").replaceAll("\\bSL(?=\\d)", "SL ")
                .replaceAll("\\b(BUY|ABOVE|ABV|ENTRY|AT)(?=\\d)", "$1 ")
                .replaceAll("\\b(SL|TGT|ABOVE|ABV|AT|ENTRY|NEAR|CMP|BUY)\\s*-\\s*(?=₹?\\d)", "$1 ");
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
