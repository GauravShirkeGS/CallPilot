package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One simulated holding. Each call has one main position, plus one shadow position per exit rule
 * so that the rules can be compared on exactly the same calls.
 */
public class Position {
    public UUID id;
    public boolean main;
    public ExitRule rule;
    /** Every quantity here is a whole number of lots. 1 for a stock. */
    public int lotSize = 1;
    public Charges.Kind chargeKind = Charges.Kind.EQUITY;
    public int quantity;
    public int openQuantity;
    public BigDecimal buyPrice;
    public BigDecimal initialStop;
    public BigDecimal stop;
    /** Target 1. */
    public BigDecimal target;
    /** All targets, rising; the first is target. STEP uses them all. */
    public List<BigDecimal> targets = List.of();
    /** Not used by the exit rules any more; kept for old rows. */
    public BigDecimal trail;
    public BigDecimal high;
    /** Not used by the exit rules any more; kept for old rows. */
    public boolean halfBooked;
    /** The price of the last sale, for the sell message. Not saved. */
    public BigDecimal lastSellPrice;
    /** Profit on sold shares, before charges. */
    public BigDecimal gross = BigDecimal.ZERO;
    public BigDecimal charges = BigDecimal.ZERO;
    public String exitReason;
    public Instant closedAt;

    public static Position open(boolean main, ExitRule rule, int qty, BigDecimal price, BigDecimal stop,
                                BigDecimal target, BigDecimal trail) {
        return open(main, rule, qty, price, stop, target, trail, 1, Charges.Kind.EQUITY, LocalDate.now(Charges.IST));
    }

    public static Position open(boolean main, ExitRule rule, int qty, BigDecimal price, BigDecimal stop,
                                BigDecimal target, BigDecimal trail, int lotSize, Charges.Kind kind, LocalDate day) {
        return open(main, rule, qty, price, stop, List.of(target), trail, lotSize, kind, day);
    }

    public static Position open(boolean main, ExitRule rule, int qty, BigDecimal price, BigDecimal stop,
                                List<BigDecimal> targets, BigDecimal trail, int lotSize, Charges.Kind kind, LocalDate day) {
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("a position needs at least one target");
        }
        BigDecimal target = targets.get(0);
        if (lotSize < 1 || qty % lotSize != 0) {
            throw new IllegalArgumentException("quantity " + qty + " is not a whole number of lots of " + lotSize);
        }
        Position p = new Position();
        p.lotSize = lotSize;
        p.chargeKind = kind;
        p.id = UUID.randomUUID();
        p.main = main;
        p.rule = rule;
        p.quantity = qty;
        p.openQuantity = qty;
        p.buyPrice = price;
        p.initialStop = stop;
        p.stop = stop;
        p.target = target;
        p.targets = List.copyOf(targets);
        p.trail = trail;
        p.high = price;
        p.charges = Charges.buy(kind, price, qty, day);
        return p;
    }

    public boolean isOpen() {
        return openQuantity > 0;
    }

    /** Realised profit after charges. */
    public BigDecimal net() {
        return gross.subtract(charges);
    }

    /** What would be lost from here if the stop is hit, before charges and price gaps. */
    public BigDecimal openRisk() {
        return buyPrice.subtract(stop).max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(openQuantity));
    }

    public int lots() {
        return quantity / lotSize;
    }

    /** Applies one price. Returns a description of what happened, or null. */
    public String onPrice(BigDecimal price, Instant now) {
        if (!isOpen()) {
            return null;
        }
        List<BigDecimal> levels = targets.isEmpty() ? List.of(target) : targets;
        BigDecimal t1 = levels.get(0);
        // LOCK, once its stop is at target 1 or higher: only a price strictly below the stop sells.
        boolean strict = (rule == ExitRule.LOCK || rule == ExitRule.SAFE_LOCK)
                && (high.compareTo(t1) >= 0 || stop.compareTo(t1) >= 0);
        int belowStop = price.compareTo(stop);
        if (strict ? belowStop < 0 : belowStop <= 0) {
            // Filled at the traded price, which can be worse than the stop when the price gaps down.
            String reason = stop.compareTo(initialStop) > 0 ? "Raised stop" : "Stop loss";
            sell(openQuantity, price, reason, now);
            return reason + " hit";
        }
        high = high.max(price);
        String event = null;
        // Every rule: once target 1 has been reached, the stop is never below the buy price.
        if (high.compareTo(t1) >= 0 && stop.compareTo(buyPrice) < 0) {
            raiseStop(buyPrice);
            event = "Target 1 reached, stop moved to the buy price";
        }
        switch (rule) {
            case T1 -> {
                if (price.compareTo(t1) >= 0) {
                    sell(openQuantity, t1, "Target 1", now);
                    return "Target 1 reached";
                }
            }
            case OWN_SL_1, OWN_SL_1_5, ENTRY_ACTIVE, ENTRY_CROSS -> {
                if (price.compareTo(t1) >= 0) {
                    sell(openQuantity, t1, "Target 1", now);
                    return "Target 1 reached";
                }
            }
            case PROTECT, PROTECT_THIRD -> {
                if (price.compareTo(t1) >= 0) {
                    sell(openQuantity, t1, "Target 1", now);
                    return "Target 1 reached";
                }
                boolean third = rule == ExitRule.PROTECT_THIRD;
                BigDecimal trigger = buyPrice.add(t1.subtract(buyPrice).divide(BigDecimal.valueOf(third ? 3 : 2), 2, RoundingMode.UP));
                if (high.compareTo(trigger) >= 0 && stop.compareTo(buyPrice) < 0) {
                    raiseStop(buyPrice);
                    return (third ? "A third of the way" : "Halfway") + " to target 1, stop moved to the buy price";
                }
            }
            case STEP -> {
                // Worked out from the highest price, so it is the same after a restart.
                int reached = (int) levels.stream().filter(t -> high.compareTo(t) >= 0).count();
                if (reached == levels.size()) {
                    BigDecimal last = levels.get(levels.size() - 1);
                    sell(openQuantity, last, levels.size() == 1 ? "Target 1" : "Last target", now);
                    return levels.size() == 1 ? "Target 1 reached" : "Last target reached";
                }
                if (reached >= 2 && stop.compareTo(levels.get(reached - 2)) < 0) {
                    raiseStop(levels.get(reached - 2));
                    return "Target " + reached + " reached, stop moved to target " + (reached - 1);
                }
            }
            case LOCK, SAFE_LOCK -> {
                BigDecimal last = levels.get(levels.size() - 1);
                if (price.compareTo(last) >= 0) {
                    sell(openQuantity, last, levels.size() == 1 ? "Target 1" : "Last target", now);
                    return levels.size() == 1 ? "Target 1 reached" : "Last target reached";
                }
                // Worked out from the highest price, so it is the same after a restart.
                if (rule == ExitRule.SAFE_LOCK && high.compareTo(t1) < 0) {
                    BigDecimal third = buyPrice.add(t1.subtract(buyPrice).divide(BigDecimal.valueOf(3), 2, RoundingMode.UP));
                    if (high.compareTo(third) >= 0 && stop.compareTo(buyPrice) < 0) {
                        raiseStop(buyPrice);
                        return "A third of the way to target 1, stop moved to the buy price";
                    }
                    return event;
                }
                List<BigDecimal> steps = lockLevels(levels);
                int reached = -1;
                for (int i = 0; i < steps.size(); i++) {
                    if (high.compareTo(steps.get(i)) >= 0) {
                        reached = i;
                    }
                }
                if (reached >= 0 && stop.compareTo(steps.get(reached)) < 0) {
                    raiseStop(steps.get(reached));
                    int target = reached / 2 + 1;
                    return reached % 2 == 0
                            ? "Target " + target + " reached, stop moved to target " + target
                            : "Halfway to target " + (target + 1) + ", stop moved to " + steps.get(reached).toPlainString();
                }
            }
        }
        return event;
    }

    /**
     * LOCK's stop levels below the last target: target 1, halfway to target 2, target 2, halfway to target 3, and so
     * on. Halfway points are rounded down to the paisa.
     */
    static List<BigDecimal> lockLevels(List<BigDecimal> targets) {
        List<BigDecimal> steps = new java.util.ArrayList<>();
        for (int i = 0; i < targets.size() - 1; i++) {
            steps.add(targets.get(i));
            steps.add(targets.get(i).add(targets.get(i + 1)).divide(BigDecimal.valueOf(2), 2, RoundingMode.DOWN));
        }
        return steps;
    }

    public void raiseStop(BigDecimal to) {
        stop = stop.max(to);
    }

    public void sell(int qty, BigDecimal price, String reason, Instant now) {
        lastSellPrice = price;
        gross = gross.add(price.subtract(buyPrice).multiply(BigDecimal.valueOf(qty)));
        charges = charges.add(Charges.sell(chargeKind, price, qty, LocalDate.ofInstant(now, Charges.IST)));
        openQuantity -= qty;
        if (openQuantity == 0) {
            exitReason = reason;
            closedAt = now;
        }
    }
}
