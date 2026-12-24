package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One BUY message and everything that came from it. */
public class TradeCall {
    public enum Status { WAITING, OPEN, CLOSED, CANCELLED }

    public UUID id;
    public LocalDate tradeDate;
    /** The stock symbol, or Angel One's trading symbol for an option. Prices are looked up with it. */
    public String symbol;
    /** Null for a stock. */
    public Contract contract;
    public BigDecimal entry;
    /** Never fill below the entry. */
    public boolean entryAbove;
    public BigDecimal stopLoss;
    public BigDecimal target;
    public ExitRule rule;
    public BigDecimal trail;
    public String reason;
    public String rawMessage;
    /** Most this call may lose, fixed when it is accepted. */
    public BigDecimal riskBudget;
    public Status status;
    public String note;
    public BigDecimal lastPrice;
    public Instant createdAt;
    public List<Position> positions = new ArrayList<>();

    public boolean isOption() {
        return contract != null;
    }

    /** 1 for a stock. Quantities are always whole lots. */
    public int lotSize() {
        return contract == null ? 1 : contract.lotSize();
    }

    /** What people read: "TATASTEEL" or "SENSEX 82000 CE 31 DEC 2026". */
    public String name() {
        return contract == null ? symbol : contract.fullName();
    }

    public Charges.Kind chargeKind() {
        return contract == null ? Charges.Kind.EQUITY : contract.chargeKind();
    }

    public Position main() {
        return positions.stream().filter(p -> p.main).findFirst().orElse(null);
    }

    /** True while the main trade or any comparison position still needs prices. */
    public boolean needsPrices() {
        return status == Status.WAITING || positions.stream().anyMatch(Position::isOpen);
    }

    public boolean isLive() {
        return status == Status.WAITING || status == Status.OPEN;
    }
}
