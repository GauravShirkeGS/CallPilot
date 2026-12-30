package com.callpilot.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a channel says about one of its calls after posting it: "Active", "144", "First tg done", "110 to 140",
 * "Book your proffit", "Sl hit". Saved as the channel's own claimed result and never traded: CallPilot only uses its
 * own live prices. Null fields were not in the post.
 *
 * @param targetsDone the highest target the post says was reached (1 for "first tg done"), or null
 */
public record Claim(String summary, BigDecimal price, BigDecimal from, BigDecimal to, Integer targetsDone,
                    boolean allTargets, boolean slHit, BigDecimal slUpdate, Activity activity, boolean book) {
    /** "Active", "Wait for active" and "Not active": three different updates (owner, 29 Dec 2026). */
    public enum Activity { ACTIVE, WAIT, NOT_ACTIVE }

    private static final String N = "(\\d{1,6}(?:\\.\\d{1,2})?)";
    private static final Pattern PRICE = Pattern.compile(N);
    private static final Pattern MOVE = Pattern.compile("\\b" + N + "\\s+TO\\s+" + N + "\\b");
    private static final Pattern TARGET = Pattern.compile(
            "\\b(FIRST|1ST|SECOND|2ND|THIRD|3RD|FOURTH|4TH|ALL)\\s+(?:TG|TGT|TRG|TARGET)S?(?:\\s+FULL)?\\s+(?:DONE|HIT|ACHIEVED)\\b");
    private static final Pattern BOOK = Pattern.compile("\\bBOOK\\s+(?:YOUR\\s+)?PRO+F+I?TS?\\b");
    private static final Pattern SL_HIT = Pattern.compile("\\bSL\\s+HIT\\b");
    private static final Pattern SL_UPDATE = Pattern.compile("\\bSL\\s+UPDATED?\\s+(?:TO\\s+)?" + N + "\\b");
    private static final Pattern WAIT = Pattern.compile("\\bWAIT\\s+(?:FOR\\s+)?(?:IT\\s+TO\\s+(?:BE\\s+)?)?ACTIV(?:E|ATE|ATED)\\b");
    private static final Pattern NOT_ACTIVE = Pattern.compile("\\b(?:NOT|NO|NT)\\s+(?:YET\\s+)?ACTIV(?:E|ATED)\\b");
    private static final Pattern ACTIVE = Pattern.compile("\\bACTIV(?:E|ATED)\\b");

    /** The claim in a post, or null when the post is not an update. */
    public static Claim parse(String text) {
        String t = (text == null ? "" : text).toUpperCase(Locale.ROOT).replace("STOP LOSS", "SL")
                .replaceAll("[^A-Z0-9.\\s]", " ").replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        BigDecimal price = null, from = null, to = null, slUpdate = null;
        Integer targets = null;
        boolean all = false, slHit = false, book = false;
        Activity activity = null;
        if (PRICE.matcher(t).matches()) {
            price = new BigDecimal(t);
            parts.add("price " + t);
        }
        Matcher move = MOVE.matcher(t);
        if (move.find()) {
            from = new BigDecimal(move.group(1));
            to = new BigDecimal(move.group(2));
            parts.add(move.group(1) + " to " + move.group(2));
        }
        Matcher target = TARGET.matcher(t);
        while (target.find()) {
            String which = target.group(1);
            if (which.equals("ALL")) {
                all = true;
            } else {
                int n = switch (which) {
                    case "FIRST", "1ST" -> 1;
                    case "SECOND", "2ND" -> 2;
                    case "THIRD", "3RD" -> 3;
                    default -> 4;
                };
                targets = targets == null ? n : Math.max(targets, n);
            }
        }
        if (all) {
            parts.add("all targets done");
        } else if (targets != null) {
            parts.add(ordinal(targets) + " target done");
        }
        if (SL_HIT.matcher(t).find()) {
            slHit = true;
            parts.add("SL hit");
        }
        Matcher sl = SL_UPDATE.matcher(t);
        if (sl.find()) {
            slUpdate = new BigDecimal(sl.group(1));
            parts.add("SL moved to " + sl.group(1));
        }
        if (BOOK.matcher(t).find()) {
            book = true;
            parts.add("book profit");
        }
        if (NOT_ACTIVE.matcher(t).find()) {
            activity = Activity.NOT_ACTIVE;
            parts.add("not active");
        } else if (WAIT.matcher(t).find()) {
            activity = Activity.WAIT;
            parts.add("wait for active");
        } else if (ACTIVE.matcher(t).find()) {
            activity = Activity.ACTIVE;
            parts.add("active");
        }
        if (parts.isEmpty()) {
            return null;
        }
        return new Claim(String.join(", ", parts), price, from, to, targets, all, slHit, slUpdate, activity, book);
    }

    private static String ordinal(int n) {
        return switch (n) {
            case 1 -> "1st";
            case 2 -> "2nd";
            case 3 -> "3rd";
            default -> n + "th";
        };
    }
}
