package com.callpilot.core;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sorts channel posts into calls, updates and the rest. A call is only traded when every word and number in it is
 * understood; otherwise it is refused with a reason. Updates ("Active", "144", "First tg done", "110 to 140",
 * "Book your proffit", "Sl hit") are never traded: they are saved as the channel's claimed result.
 * Posts that name a CE or PE are read by {@link OptionPostParser}; stock calls such as
 * "BUY TATASTEEL ABOVE 150 SL 146 TGT 158 / 165" here.
 */
public final class ChannelPostParser {
    public sealed interface Result {
        record Call(Command.Buy buy) implements Result {}

        /** What the channel says about a call. Never traded. */
        record Update(Claim claim) implements Result {}

        /** Looks like a call, but is not clear enough or not allowed. understood is what could be read, or "". */
        record Refused(String why, String understood) implements Result {
            public Refused(String why) {
                this(why, "");
            }
        }

        record Ignored() implements Result {}

        /**
         * An option call with its name, strike, CE/PE and entry, but without its targets and/or stop loss. They may
         * come in the next posts (see {@link ChannelReader}); it is never bought before they are known.
         */
        record Incomplete(String understood, boolean needTargets, boolean needStop) implements Result {}
    }

    /** A post that only gives targets and/or a stop loss, for a call that is waiting for them. */
    public record Piece(boolean targets, boolean stop) {}

    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    /** MCX commodities. Their calls are refused: CallPilot has no commodity prices. */
    static final Set<String> COMMODITIES = Set.of("CRUDEOIL", "CRUDEOILM", "CRUDE", "NATURALGAS", "NATGAS", "NATGASMINI",
            "GOLD", "GOLDM", "GOLDMINI", "GOLDPETAL", "GOLDGUINEA", "SILVER", "SILVERM", "SILVERMIC", "COPPER", "ZINC",
            "ZINCMINI", "ALUMINIUM", "ALUMINI", "LEAD", "LEADMINI", "NICKEL", "COTTON", "MENTHAOIL", "MCX", "COMMODITY",
            "COMMODITIES");
    private static final Pattern COMMODITY_CONTRACT =
            Pattern.compile("([A-Z]+)\\s*(\\d{2,6}(?:\\.\\d{1,2})?)\\s*(CE|PE)\\b");
    private static final Set<String> NOT_STOCKS = Set.of("CE", "PE", "CALL", "PUT", "FUT", "FUTURE", "FUTURES", "LOT", "LOTS",
            "NIFTY", "BANKNIFTY", "FINNIFTY", "SENSEX", "MIDCPNIFTY");
    private static final Set<String> FILLER = Set.of("INTRADAY", "CASH", "STOCK", "EQ", "NSE", "RS", "INR", "TODAY", "NOW",
            "PRICE", "TRADE");
    private static final Set<String> UNCERTAIN = Set.of("NOT", "NO", "DONT", "DON'T", "IF", "WHEN", "WILL", "CAN", "WAIT", "AVOID", "SHOULD", "HOLD");

    public Result parse(String text) {
        List<String> t = OptionPostParser.tokens(text);
        boolean hasNumber = t.stream().anyMatch(s -> NUMBER.matcher(s).matches());
        if (!hasNumber && t.stream().noneMatch(s -> s.equals("SL") || s.equals("ACTIVE"))) {
            Claim claim = Claim.parse(text);
            return claim != null ? new Result.Update(claim) : new Result.Ignored();
        }
        // A commodity's own name first ("CRUDEOIL"), then words such as COMMODITY or MCX.
        String commodity = t.stream().filter(s -> COMMODITIES.contains(s) && !Set.of("MCX", "COMMODITY", "COMMODITIES").contains(s))
                .findFirst().orElse(t.stream().filter(COMMODITIES::contains).findFirst().orElse(null));
        if (commodity != null) {
            return new Result.Refused(commodity + " is a commodity: commodity calls are not traded", commodityContract(text));
        }
        boolean entryWord = t.contains("BUY") || t.contains("ABOVE") || t.contains("ABV") || t.contains("ENTRY")
                || t.contains("@");
        boolean option = t.contains("CE") || t.contains("PE");
        if (entryWord && option) {
            try {
                return new Result.Call(new OptionPostParser().parse(text));
            } catch (OptionPostParser.Incomplete e) {
                return new Result.Incomplete(e.understood, e.needTargets, e.needStop);
            } catch (CallPilotException e) {
                return new Result.Refused(e.getMessage());
            }
        }
        if (!entryWord) {
            Claim claim = Claim.parse(text);
            if (claim != null) {
                return new Result.Update(claim);
            }
            if (option) {
                return new Result.Refused("names an option but has no BUY or ABOVE");
            }
            if ((t.contains("TGT") || t.contains("SL")) && hasNumber) {
                return new Result.Refused("only targets or a stop loss, and no call is waiting for them");
            }
            return new Result.Ignored();
        }
        if (t.contains("BUY")) {
            try {
                return new Result.Call(buy(t, text));
            } catch (CallPilotException e) {
                return new Result.Refused(e.getMessage());
            }
        }
        return new Result.Refused("ABOVE without an option: stock calls need BUY and the stock name");
    }

    /**
     * A call split over several posts, joined: read like one post, with a short entry range ("140-45") allowed. Its
     * targets and stop loss must all be there now.
     */
    public Result parseJoined(String text) {
        try {
            return new Result.Call(new OptionPostParser().parse(text, true));
        } catch (OptionPostParser.Incomplete e) {
            return new Result.Refused("still " + e.getMessage());
        } catch (CallPilotException e) {
            return new Result.Refused(e.getMessage());
        }
    }

    /**
     * Whether a post only gives targets and/or a stop loss ("TGT 490/530/570++", "Sl - 160", "🎯 115/125"), with no
     * option, no buy and no claim such as "SL hit" or "SL UPDATE 80". Null when it does not. Whether every word in it is
     * clear is checked when the call is joined.
     */
    public static Piece piece(String text) {
        List<String> t = OptionPostParser.tokens(text);
        for (String s : t) {
            if (Set.of("CE", "PE", "BUY", "ABOVE", "ABV", "ENTRY", "@").contains(s)) {
                return null;
            }
        }
        Claim claim = Claim.parse(text);
        if (claim != null && (claim.slHit() || claim.slUpdate() != null || claim.targetsDone() != null || claim.allTargets()
                || claim.activity() != null || claim.book() || claim.from() != null)) {
            return null; // "SL hit", "SL UPDATE 80", "First tg done": claims, not parts ("💀 90" reads as a bare price)
        }
        boolean targets = false, stop = false;
        for (int i = 0; i + 1 < t.size(); i++) {
            boolean number = NUMBER.matcher(t.get(i + 1)).matches();
            targets |= t.get(i).equals("TGT") && number;
            stop |= t.get(i).equals("SL") && number;
        }
        return targets || stop ? new Piece(targets, stop) : null;
    }

    private static String commodityContract(String text) {
        Matcher m = COMMODITY_CONTRACT.matcher(String.join(" ", OptionPostParser.tokens(text)));
        return m.find() ? m.group(1) + " " + m.group(2) + " " + m.group(3) : "";
    }

    private static Command.Buy buy(List<String> t, String text) {
        for (String s : t) {
            if (NOT_STOCKS.contains(s)) {
                throw new CallPilotException("futures and index calls without CE or PE are not supported");
            }
            if (UNCERTAIN.contains(s)) {
                throw new CallPilotException("not a clear instruction (\"" + s + "\")");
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
        BigDecimal entry = null, sl = null;
        List<BigDecimal> targets = new java.util.ArrayList<>();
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
                    if (!targets.isEmpty()) {
                        throw new CallPilotException("more than one target line");
                    }
                    targets.add(number("target", t, i++));
                    while (i + 1 < t.size() && t.get(i).equals("/")) {
                        targets.add(number("target", t, i + 1));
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
        if (entry == null || sl == null || targets.isEmpty()) {
            throw new CallPilotException("no " + (sl == null ? "stop loss" : entry == null ? "entry price" : "target"));
        }
        if (sl.compareTo(entry) >= 0 || targets.get(0).compareTo(entry) <= 0) {
            throw new CallPilotException("the stop loss must be below the entry and the target above it");
        }
        for (int k = 1; k < targets.size(); k++) {
            if (targets.get(k).compareTo(targets.get(k - 1)) <= 0) {
                throw new CallPilotException("the targets must rise: " + targets);
            }
        }
        return new Command.Buy(symbol, entry, sl, targets.get(0), null, null, null, above, null, null, targets, Tag.of(text));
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
