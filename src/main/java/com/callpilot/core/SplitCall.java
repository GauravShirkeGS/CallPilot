package com.callpilot.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A call split over several posts (owner, 29 Dec 2026): a header "📊BANKNIFTY 62800 PUT BUY ABOVE ₹130-140+", then
 * "TGT 150/170/200++" (or "🎯 115/125/140++") and "SL 110" (or "💀 90"). CALL is CE and PUT is PE. Nothing is bought
 * until the stop loss and the targets are known; then the joined call is read like any other channel call.
 */
public final class SplitCall {
    private static final String NUM = "(\\d{1,6}(?:\\.\\d{1,2})?)";
    private static final Pattern HEADER = Pattern.compile(
            "^([A-Z]{3,15})\\s+(\\d{3,6})\\s+(CALL|PUT)\\s+BUY\\s+ABOVE\\s*₹?\\s*" + NUM + "(?:\\s*-\\s*" + NUM + ")?\\s*\\+*\\s*(.*)$");
    private static final Pattern TARGETS = Pattern.compile("^(?:🎯|(?:TGT|TG|TRG|TARGETS?)\\b)\\s*[-:]?\\s*"
            + NUM + "((?:\\s*/\\s*\\d{1,6}(?:\\.\\d{1,2})?)*)\\s*\\+*\\s*(.*)$");
    private static final Pattern STOP = Pattern.compile("^(?:💀|(?:SL|STOP\\s*LOSS)\\b)\\s*[-:]?\\s*" + NUM + "\\s*(.*)$");

    /** The header: underlying, strike, CE or PE, the entry ("from" and the raw "to", which may be shorthand), tag words. */
    public record Header(String underlying, BigDecimal strike, String type, BigDecimal from, String to, String rest) {}

    public sealed interface Part {
        String rest();

        record Targets(List<BigDecimal> targets, String rest) implements Part {}

        record Stop(BigDecimal stop, String rest) implements Part {}
    }

    private SplitCall() {
    }

    /** Upper case, without leading emoji or symbols, spaces squeezed. Emoji used as keywords (🎯, 💀) are kept. */
    private static String clean(String text) {
        String t = (text == null ? "" : text).toUpperCase(Locale.ROOT).replace('\n', ' ').replaceAll("\\s+", " ").trim();
        while (!t.isEmpty() && !t.startsWith("🎯") && !t.startsWith("💀") && !Character.isLetterOrDigit(t.codePointAt(0))) {
            t = t.substring(Character.charCount(t.codePointAt(0))).trim();
        }
        return t;
    }

    /** The header of a split call, or null when the post is not one. */
    public static Header header(String text) {
        Matcher m = HEADER.matcher(clean(text));
        if (!m.matches()) {
            return null;
        }
        return new Header(m.group(1), new BigDecimal(m.group(2)), m.group(3).equals("CALL") ? "CE" : "PE",
                new BigDecimal(m.group(4)), m.group(5), m.group(6).trim());
    }

    /** A target or stop loss post that belongs to a split call, or null. "SL UPDATE 80" is not a part. */
    public static Part part(String text) {
        String t = clean(text);
        Matcher m = TARGETS.matcher(t);
        if (m.matches()) {
            List<BigDecimal> targets = new ArrayList<>();
            targets.add(new BigDecimal(m.group(1)));
            for (String s : m.group(2).split("/")) {
                if (!s.isBlank()) {
                    targets.add(new BigDecimal(s.trim()));
                }
            }
            return new Part.Targets(targets, m.group(3).trim());
        }
        m = STOP.matcher(t);
        return m.matches() ? new Part.Stop(new BigDecimal(m.group(1)), m.group(2).trim()) : null;
    }

    /**
     * Joins the header and its parts into one call, read by the usual parser (so the same checks apply). A shorthand
     * range "140-45" is read as 140 to 145 only if the stop loss is below 140 and target 1 above 145. Tag words in any
     * part (RISKY, BTST) apply to the joined call. Anything else unclear throws with the reason.
     */
    public static Command.Buy join(Header h, List<BigDecimal> targets, BigDecimal stop, List<String> texts) {
        StringBuilder words = new StringBuilder(h.rest());
        for (String t : texts) {
            words.append(' ').append(t);
        }
        Tag tag = Tag.of(words.toString());
        String leftover = Tag.strip(words.toString().toUpperCase(Locale.ROOT)).replaceAll("[^A-Z0-9]", " ").trim();
        if (!leftover.isEmpty()) {
            throw new CallPilotException("words in the split call that are not understood: " + leftover);
        }
        BigDecimal to = null;
        if (h.to() != null) {
            to = new BigDecimal(h.to());
            if (to.compareTo(h.from()) <= 0) {
                to = shorthand(h.from(), h.to());
                if (to == null || stop.compareTo(h.from()) >= 0 || targets.get(0).compareTo(to) <= 0) {
                    throw new CallPilotException("the entry range " + h.from().toPlainString() + "-" + h.to()
                            + " is not clear");
                }
            }
        }
        String entry = h.from().toPlainString() + (to == null ? "" : " - " + to.toPlainString()) + " ++";
        String text = h.underlying() + " " + h.strike().toPlainString() + " " + h.type() + "\nBuy - " + entry + "\nTg - "
                + String.join(" / ", targets.stream().map(BigDecimal::toPlainString).toList()) + "\nSl " + stop.toPlainString()
                + (tag == Tag.NORMAL ? "" : "\n" + tag.name());
        ChannelPostParser.Result r = new ChannelPostParser().parse(text);
        if (r instanceof ChannelPostParser.Result.Call c) {
            return c.buy();
        }
        throw new CallPilotException(r instanceof ChannelPostParser.Result.Refused f ? f.why() : "the joined call is not clear");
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
}
