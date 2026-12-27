package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The owner's exit rules (27 Dec 2026) on one SENSEX lot of 20: buy 160, SL 100, targets 180 / 200 / 220.
 * T1 sells all at target 1. STEP: target 1 moves the stop to the buy price, target 2 to target 1, the last target
 * sells all. PROTECT: halfway to target 1 moves the stop to the buy price, target 1 sells all.
 */
class ExitRuleTest {
    private static final Instant NOW = Instant.parse("2026-12-28T05:00:00Z");

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Position open(ExitRule rule) {
        return Position.open(true, rule, 20, bd("160"), bd("100"), List.of(bd("180"), bd("200"), bd("220")), bd("60"),
                20, Charges.Kind.BSE_INDEX_OPTION, LocalDate.of(2026, 12, 28));
    }

    private static void prices(Position p, String... values) {
        for (String v : values) {
            p.onPrice(bd(v), NOW);
        }
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void t1SellsEverythingAtTheFirstTarget() {
        Position p = open(ExitRule.T1);
        prices(p, "175");
        assertMoney("100", p.stop);
        assertEquals("Target 1 reached", p.onPrice(bd("181"), NOW));
        assertFalse(p.isOpen());
        assertMoney("400", p.gross); // sold at 180: (180 - 160) x 20
        assertMoney("180", p.lastSellPrice);
    }

    @Test
    void stepMovesTheStopUpEachTargetAndSellsAtTheLast() {
        Position p = open(ExitRule.STEP);
        assertEquals("Target 1 reached, stop moved to the buy price", p.onPrice(bd("180"), NOW));
        assertMoney("160", p.stop);
        assertEquals("Target 2 reached, stop moved to target 1", p.onPrice(bd("200"), NOW));
        assertMoney("180", p.stop);
        assertNull(p.onPrice(bd("210"), NOW));
        assertEquals("Last target reached", p.onPrice(bd("220"), NOW));
        assertMoney("1200", p.gross); // (220 - 160) x 20
    }

    @Test
    void stepAfterTarget1NeverLosesMoreThanCharges() {
        Position p = open(ExitRule.STEP);
        prices(p, "185", "160");
        assertFalse(p.isOpen());
        assertEquals("Raised stop", p.exitReason);
        assertMoney("0", p.gross);
    }

    @Test
    void stepJumpingPastTwoTargetsGoesStraightToTarget1AsTheStop() {
        Position p = open(ExitRule.STEP);
        prices(p, "205");
        assertMoney("180", p.stop);
        prices(p, "179");
        assertMoney("380", p.gross); // (179 - 160) x 20
    }

    @Test
    void protectMovesTheStopHalfwayAndSellsAtTarget1() {
        Position p = open(ExitRule.PROTECT);
        prices(p, "169");
        assertMoney("100", p.stop);
        assertEquals("Halfway to target 1, stop moved to the buy price", p.onPrice(bd("170"), NOW)); // 160 + 20 / 2
        assertMoney("160", p.stop);
        prices(p, "180");
        assertFalse(p.isOpen());
        assertMoney("400", p.gross);
    }

    @Test
    void protectFallingBackAfterHalfwaySellsAtTheBuyPrice() {
        Position p = open(ExitRule.PROTECT);
        prices(p, "172", "159");
        assertFalse(p.isOpen());
        assertMoney("-20", p.gross); // filled at 159, the first price at or below the stop
    }

    @Test
    void afterTarget1TheStopIsNeverBelowTheBuyPriceForAnyRule() {
        for (ExitRule rule : ExitRule.values()) {
            Position p = Position.open(true, rule, 20, bd("160"), bd("100"), List.of(bd("180"), bd("200")), bd("60"),
                    20, Charges.Kind.BSE_INDEX_OPTION, LocalDate.of(2026, 12, 28));
            prices(p, "180");
            assertTrue(!p.isOpen() || p.stop.compareTo(bd("160")) >= 0, rule + " stop " + p.stop);
        }
    }

    @Test
    void aGapBelowTheStopFillsAtTheWorsePrice() {
        Position p = open(ExitRule.T1);
        prices(p, "90");
        assertEquals("Stop loss", p.exitReason);
        assertMoney("-1400", p.gross); // (90 - 160) x 20
    }
}
