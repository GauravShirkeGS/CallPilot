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
    /** The stock's row from Angel One's list, set with live prices. Null for options and with simulated prices. */
    public Stock stock;
    public BigDecimal entry;
    /** Never fill below the entry. */
    public boolean entryAbove;
    /** Top of an entry range such as "170 - 180" (buy only from 170 to 180), else null. */
    public BigDecimal entryHigh;
    public BigDecimal stopLoss;
    /** The first target. */
    public BigDecimal target;
    /** Every target of the call, lowest first. */
    public java.util.List<BigDecimal> targets = new ArrayList<>();
    public Tag tag = Tag.NORMAL;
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
    /**
     * True for a call the account does not take (BTST, a stock, or skipped by a limit): it follows live prices with 1
     * lot and records what that would have made, but is never part of the account, its limits or its results.
     */
    public boolean watchOnly;
    /** Why the account did not take a watch-only call. */
    public String watchReason;
    /**
     * True when the trade was closed without a valid price, for example an expired option with no live price. Its
     * result is not real, so it is left out of the results.
     */
    public boolean unreliable;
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

    /** What the price feed subscribes to. */
    public Instrument instrument() {
        if (contract != null) {
            return new Instrument(symbol, contract.exchange(), contract.token(), contract.tickSize());
        }
        return stock == null ? new Instrument(symbol, null, null)
                : new Instrument(symbol, stock.exchange(), stock.token(), stock.tickSize());
    }

    public Charges.Kind chargeKind() {
        return contract == null ? Charges.Kind.EQUITY : contract.chargeKind();
    }

    /** The channel's latest "SL UPDATE", recorded and never followed. */
    public BigDecimal slUpdateTo;
    public java.time.Instant slUpdateAt;

    /** ENTRY_CROSS: a price below the entry was seen after the post, so a rise to the entry buys. */
    public boolean crossBelow;

    /** The account's planned quantity (fit-lots), and the lowered highest buy price, if it was lowered. */
    public Integer planQty;
    public BigDecimal maxBuy;

    /** When the channel said "Active", "Wait for active" and "Not active" about this call, if it did. */
    public java.time.Instant activeAt;
    public java.time.Instant waitAt;
    public java.time.Instant notActiveAt;

    // ---- Details saved for later study (owner, 28 Dec 2026). null means unknown: never guessed.
    /** When the channel posted the call. */
    public java.time.Instant postedAt;
    /** When the main position was bought. */
    public java.time.Instant boughtAt;
    /** A second try at the same option on the same day: the first call. Left out of the channel's score. */
    public UUID repeatOf;
    /** When the channel deleted this call's post; the call and its result are kept ("DELETED BY CHANNEL"). */
    public java.time.Instant deletedAt;
    /** Calendar days from the trade date to the option's expiry. */
    public Integer daysToExpiry;
    /** At the buy: (buy - stop loss) x quantity, and (target 1 - buy) x quantity, before charges. */
    public java.math.BigDecimal riskToSl;
    public java.math.BigDecimal rewardToT1;
    /** Minutes from the post to the buy. */
    public java.math.BigDecimal minutesToEntry;
    /** Highest and lowest live price after the buy, while the call was followed. */
    public java.math.BigDecimal highAfterBuy;
    public java.math.BigDecimal lowAfterBuy;
    /** The index level at the post and its change over the 15 minutes before. Information only, never a price. */
    public java.math.BigDecimal indexAtCall;
    public java.math.BigDecimal indexMove15m;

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
