package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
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
    public BigDecimal target;
    public BigDecimal trail;
    public BigDecimal high;
    public boolean halfBooked;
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
        if (price.compareTo(stop) <= 0) {
            // Filled at the traded price, which can be worse than the stop when the price gaps down.
            String reason = stop.compareTo(initialStop) > 0 ? "Raised stop" : "Stop loss";
            sell(openQuantity, price, reason, now);
            return reason + " hit";
        }
        high = high.max(price);
        boolean targetReached = price.compareTo(target) >= 0;
        switch (rule) {
            case FULL -> {
                if (targetReached) {
                    sell(openQuantity, target, "Target", now);
                    return "Target reached";
                }
            }
            case TRAIL -> raiseStop(high.subtract(trail));
            case HALF_TRAIL -> {
                String event = null;
                if (price.compareTo(buyPrice.add(buyPrice.subtract(initialStop))) >= 0 && stop.compareTo(buyPrice) < 0) {
                    raiseStop(buyPrice);
                    event = "Stop moved to the buy price";
                }
                if (targetReached && !halfBooked) {
                    halfBooked = true;
                    // Whole lots only. With one lot nothing is sold here and the full lot is trailed.
                    int half = quantity / lotSize / 2 * lotSize;
                    // If half was already sold by hand, only the trailing starts here.
                    if (half > 0 && openQuantity == quantity) {
                        sell(half, target, "Target", now);
                    }
                    event = "Target reached, trailing the rest";
                }
                if (halfBooked) {
                    raiseStop(high.subtract(trail));
                }
                return event;
            }
            case MANUAL -> {
            }
        }
        return null;
    }

    public void raiseStop(BigDecimal to) {
        stop = stop.max(to);
    }

    public void sell(int qty, BigDecimal price, String reason, Instant now) {
        gross = gross.add(price.subtract(buyPrice).multiply(BigDecimal.valueOf(qty)));
        charges = charges.add(Charges.sell(chargeKind, price, qty, LocalDate.ofInstant(now, Charges.IST)));
        openQuantity -= qty;
        if (openQuantity == 0) {
            exitReason = reason;
            closedAt = now;
        }
    }
}
