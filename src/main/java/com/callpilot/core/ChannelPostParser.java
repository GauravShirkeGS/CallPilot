package com.callpilot.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads posts such as "BUY TATASTEEL ABOVE 150 SL 146 TGT 158 / 165". A post is only traded when every word and
 * number in it is understood; otherwise it is refused with a reason. The first target is used.
 * Posts that name a CE or PE are read by {@link OptionPostParser}.
 */
public final class ChannelPostParser {
    public sealed interface Result {
        record Call(Command.Buy buy) implements Result {}

        record ExitAll(String symbol) implements Result {}

        record BookHalf(String symbol) implements Result {}

        /** About an open trade, but not a clear instruction. */
        record Mention(String symbol) implements Result {}

        /** Looks like a call, but is not clear enough to trade. */
        record Refused(String why) implements Result {}

        record Ignored() implements Result {}
    }

    private static final Pattern TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?|[A-Z][A-Z0-9&'-]*|[/@-]");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Set<String> NOT_STOCKS = Set.of("CE", "PE", "CALL", "PUT", "FUT", "FUTURE", "FUTURES", "LOT", "LOTS",
            "NIFTY", "BANKNIFTY", "FINNIFTY", "SENSEX", "MIDCPNIFTY");
    private static final Set<String> FILLER = Set.of("INTRADAY", "CASH", "STOCK", "EQ", "NSE", "RS", "INR", "TODAY", "NOW", "PRICE");
    private static final Set<String> UNCERTAIN = Set.of("NOT", "NO", "DONT", "DON'T", "IF", "WHEN", "WILL", "CAN", "WAIT", "AVOID", "SHOULD", "HOLD");

    public Result parse(String text, Set<String> liveSymbols) {
        String clean = (text == null ? "" : text).toUpperCase(Locale.ROOT).replace('’', '\'')
                .replaceAll("(?<=\\d),(?=\\d{2,3})", "")
                .replaceAll("STOP[ -]*LOSS", "SL").replaceAll("\\bS/L\\b", "SL")
                .replaceAll("\\b(TARGETS?|TGTS?|TP)(?=\\d|\\b)", "TGT ").replaceAll("\\bSL(?=\\d)", "SL ")
                .replaceAll("\\b(SL|TGT|ABOVE|ABV|AT|ENTRY|NEAR|CMP)\\s*-\\s*(?=₹?\\d)", "$1 ");
        List<String> t = new ArrayList<>();
        Matcher m = TOKEN.matcher(clean);
        while (m.find()) {
            t.add(m.group());
        }
        if (t.contains("BUY") && t.stream().anyMatch(s -> NUMBER.matcher(s).matches())) {
            try {
                if (OptionPostParser.isOption(text)) {
                    return new Result.Call(new OptionPostParser().parse(text));
                }
                return new Result.Call(buy(t, text));
            } catch (CallPilotException e) {
                return new Result.Refused(e.getMessage());
            }
        }
        List<String> named = liveSymbols.stream().filter(t::contains).toList();
        if (named.size() != 1) {
            return new Result.Ignored();
        }
        String symbol = named.get(0);
        if (t.stream().noneMatch(UNCERTAIN::contains)) {
            // "EXIT SENSEX" or "Sensex exit". For options the engine acts only when exactly one such trade is open.
            if (t.size() == 2 && t.contains("EXIT")) {
                return new Result.ExitAll(symbol);
            }
            if (clean.matches("(?s).*\\bBOOK\\s+(HALF|PARTIAL)\\b.*")) {
                return new Result.BookHalf(symbol);
            }
        }
        return new Result.Mention(symbol);
    }

    private static Command.Buy buy(List<String> t, String text) {
        for (String s : t) {
            if (NOT_STOCKS.contains(s)) {
                throw new CallPilotException("futures and index calls without CE or PE are not supported");
            }
        }
        int i = 0;
        while (FILLER.contains(t.get(i))) {
            i++;
        }
        if (!t.get(i).equals("BUY")) {
            throw new CallPilotException("unexpected word before BUY: " + t.get(i));
        }
        if (++i >= t.size() || !t.get(i).matches("[A-Z0-9][A-Z0-9&-]{0,19}") || NUMBER.matcher(t.get(i)).matches()
                || Set.of("ABOVE", "SL", "TGT", "AT").contains(t.get(i))) {
            throw new CallPilotException("no stock name after BUY");
        }
        String symbol = t.get(i++);
        BigDecimal entry = null, sl = null, target = null;
        boolean above = false;
        while (i < t.size()) {
            String key = t.get(i++);
            switch (key) {
                case "ABOVE", "ABV", "AT", "@", "ENTRY", "NEAR", "CMP" -> {
                    if (key.equals("ENTRY") && i < t.size() && Set.of("ABOVE", "AT", "NEAR").contains(t.get(i))) {
                        continue;
                    }
                    entry = once(entry, "entry price", t, i++);
                    above = key.startsWith("AB");
                }
                case "SL" -> sl = once(sl, "stop loss", t, i++);
                case "TGT" -> {
                    target = once(target, "target", t, i++);
                    while (i + 1 < t.size() && t.get(i).equals("/")) {
                        number("target", t, i + 1);
                        i += 2;
                    }
                }
                default -> {
                    if (!FILLER.contains(key)) {
                        throw new CallPilotException("not understood: \"" + key + "\"");
                    }
                }
            }
        }
        if (entry == null || sl == null || target == null) {
            throw new CallPilotException("no " + (sl == null ? "stop loss" : entry == null ? "entry price" : "target"));
        }
        if (sl.compareTo(entry) >= 0 || target.compareTo(entry) <= 0) {
            throw new CallPilotException("the stop loss must be below the entry and the target above it");
        }
        return new Command.Buy(symbol, entry, sl, target, null, null, null, above);
    }

    private static BigDecimal once(BigDecimal before, String name, List<String> t, int i) {
        if (before != null) {
            throw new CallPilotException("more than one " + name);
        }
        return number(name, t, i);
    }

    private static BigDecimal number(String name, List<String> t, int i) {
        if (i >= t.size() || !NUMBER.matcher(t.get(i)).matches() || new BigDecimal(t.get(i)).signum() == 0) {
            throw new CallPilotException("no clear number for the " + name);
        }
        return new BigDecimal(t.get(i));
    }
}
