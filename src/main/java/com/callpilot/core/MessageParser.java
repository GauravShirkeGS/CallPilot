package com.callpilot.core;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads the fixed message format. Anything unclear is refused, never guessed. */
public final class MessageParser {
    private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9][A-Z0-9&-]{0,19}");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Set<String> KEYWORDS = Set.of("ENTRY", "SL", "TARGET", "EXIT", "REASON", "BUY");

    public Command parse(String text) {
        String[] t = text == null ? new String[0] : text.trim().split("[\\s:=]+");
        if (t.length == 0 || t[0].isEmpty()) {
            throw new CallPilotException("Empty message.");
        }
        String first = t[0].toUpperCase(Locale.ROOT);
        if (first.equals("BUY") && OptionPostParser.isOption(text)) {
            try {
                return new OptionPostParser().parse(text);
            } catch (CallPilotException e) {
                throw new CallPilotException("Option call not accepted: " + e.getMessage() + ". Nothing was done.");
            }
        }
        boolean option = t.length >= 4 && isOptionType(t[3]);
        return switch (first) {
            case "BUY" -> buy(t);
            case "EXIT" -> new Command.Exit(option ? contract(only(t, 4, "EXIT SENSEX 82000 CE"))
                    : symbol(only(t, 2, "EXIT TATASTEEL")[1]));
            case "HALF" -> new Command.SellHalf(option ? contract(only(t, 4, "HALF SENSEX 82000 CE"))
                    : symbol(only(t, 2, "HALF TATASTEEL")[1]));
            case "SL" -> t.length == 2
                    ? new Command.MoveStop(null, number(t[1], "SL"))
                    : option ? new Command.MoveStop(contract(only(t, 5, "SL SENSEX 82000 CE 400")), number(t[4], "SL"))
                    : new Command.MoveStop(symbol(only(t, 3, "SL TATASTEEL 149")[1]), number(t[2], "SL"));
            case "PRICE" -> option
                    ? new Command.SetPrice(contract(only(t, 5, "PRICE SENSEX 82000 CE 450")), number(t[4], "PRICE"))
                    : new Command.SetPrice(symbol(only(t, 3, "PRICE TATASTEEL 155")[1]), number(t[2], "PRICE"));
            case "STOP" -> {
                if (t.length != 2 || !t[1].equalsIgnoreCase("ALL")) {
                    throw new CallPilotException("Send STOP ALL to sell everything and block new trades.");
                }
                yield new Command.StopAll();
            }
            case "RESUME" -> new Command.Resume();
            case "STATUS" -> new Command.Status();
            case "HELP", "/HELP", "/START" -> new Command.Help();
            case "SELL", "SHORT" -> throw new CallPilotException(
                    "Short selling is not supported. To close a trade send: EXIT TATASTEEL");
            default -> throw new CallPilotException("I did not understand that, so nothing was done. Send HELP for the format.");
        };
    }

    private Command buy(String[] t) {
        if (t.length < 2) {
            throw new CallPilotException("The stock name is missing. Send HELP for the format.");
        }
        String symbol = symbol(t[1]);
        BigDecimal entry = null, sl = null, target = null, trail = null;
        ExitRule rule = null;
        String reason = null;
        Set<String> seen = new HashSet<>();
        int i = 2;
        while (i < t.length) {
            String key = t[i].toUpperCase(Locale.ROOT);
            if (!seen.add(key)) {
                throw new CallPilotException(key + " appears twice. Nothing was done.");
            }
            if (key.equals("REASON")) {
                reason = String.join(" ", java.util.Arrays.copyOfRange(t, i + 1, t.length));
                break;
            }
            if (i + 1 >= t.length) {
                throw new CallPilotException("Nothing after \"" + t[i] + "\". Nothing was done.");
            }
            String value = t[i + 1];
            i += 2;
            switch (key) {
                case "ENTRY" -> entry = number(value, key);
                case "SL" -> sl = number(value, key);
                case "TARGET" -> target = number(value, key);
                case "EXIT" -> {
                    rule = switch (value.toUpperCase(Locale.ROOT)) {
                        case "FULL" -> ExitRule.FULL;
                        case "HALF" -> ExitRule.HALF_TRAIL;
                        case "TRAIL" -> ExitRule.TRAIL;
                        case "MANUAL" -> ExitRule.MANUAL;
                        default -> throw new CallPilotException("EXIT must be FULL, HALF, TRAIL or MANUAL.");
                    };
                    boolean trails = rule == ExitRule.HALF_TRAIL || rule == ExitRule.TRAIL;
                    if (trails && i < t.length && !KEYWORDS.contains(t[i].toUpperCase(Locale.ROOT))) {
                        trail = number(t[i++], "EXIT");
                    }
                }
                default -> throw new CallPilotException(
                        "I did not understand \"" + t[i - 2] + "\". Nothing was done. Send HELP for the format.");
            }
        }
        if (sl == null) {
            throw new CallPilotException("No stop loss, so the call was refused. Add a line like: SL 146");
        }
        if (entry == null || target == null) {
            throw new CallPilotException((entry == null ? "ENTRY" : "TARGET") + " is missing. Nothing was done.");
        }
        if (sl.compareTo(entry) >= 0) {
            throw new CallPilotException("The stop loss must be below the entry price.");
        }
        if (target.compareTo(entry) <= 0) {
            throw new CallPilotException("The target must be above the entry price.");
        }
        return new Command.Buy(symbol, entry, sl, target, rule, trail, reason, false);
    }

    private static boolean isOptionType(String s) {
        return s.equalsIgnoreCase("CE") || s.equalsIgnoreCase("PE");
    }

    /** "SENSEX 82000 CE" from the words after the command. */
    private static String contract(String[] t) {
        BigDecimal strike = number(t[2], "Strike");
        return symbol(t[1]) + " " + strike.stripTrailingZeros().toPlainString() + " " + t[3].toUpperCase(Locale.ROOT);
    }

    private static String[] only(String[] t, int count, String example) {
        if (t.length != count) {
            throw new CallPilotException("Use this format: " + example);
        }
        return t;
    }

    private static String symbol(String raw) {
        String s = raw.toUpperCase(Locale.ROOT);
        if (!SYMBOL.matcher(s).matches() || KEYWORDS.contains(s) || NUMBER.matcher(s).matches()) {
            throw new CallPilotException("\"" + raw + "\" is not a valid stock symbol. Use the NSE symbol without spaces.");
        }
        return s;
    }

    private static BigDecimal number(String raw, String field) {
        String s = raw.replace(",", "").replace("₹", "");
        if (!NUMBER.matcher(s).matches() || new BigDecimal(s).signum() == 0) {
            throw new CallPilotException(field + " has an invalid number: \"" + raw + "\". Nothing was done.");
        }
        return new BigDecimal(s);
    }
}
