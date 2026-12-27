package com.callpilot.core;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What kind of call a post is. BTST wins when a post has both BTST and RISKY words. NORMAL and RISKY calls are traded
 * (with separate results); BTST calls are never traded, only watched.
 */
public enum Tag {
    NORMAL, RISKY, BTST;

    private static final Pattern BTST_WORDS = Pattern.compile("\\b(BTST|STBT|OVERNIGHT|CARRY|POSITIONAL)\\b");
    private static final Pattern RISKY_WORDS = Pattern.compile("\\b(RISKY|HIGH\\s+RISK|LOW\\s+(QTY|QUANTITY))\\b");
    /** The tag words, removed before a post is read strictly: "Risky trade use low quantity" leaves nothing. */
    private static final Pattern TAG_PHRASES = Pattern.compile(
            "\\b(USE\\s+)?LOW\\s+(QTY|QUANTITY)\\b|\\b(HIGH\\s+RISK|RISKY|BTST|STBT|OVERNIGHT|CARRY|POSITIONAL)(\\s+TRADE)?\\b");

    public static Tag of(String text) {
        String t = upper(text);
        if (BTST_WORDS.matcher(t).find()) {
            return BTST;
        }
        return RISKY_WORDS.matcher(t).find() ? RISKY : NORMAL;
    }

    /** The upper-case text without the tag words. */
    static String strip(String upperText) {
        return TAG_PHRASES.matcher(upperText).replaceAll(" ");
    }

    private static String upper(String text) {
        return (text == null ? "" : text).toUpperCase(Locale.ROOT);
    }
}
