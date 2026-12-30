package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Lot sizes compared (owner, 28-29 Dec 2026), display only: the account always trades its configured lots. Four
 * columns each start at the capital (₹15,000) and keep their own balance, updated when each trade closes:
 * (a) 1 lot, (b) 2 lots, (c) as many lots as fit both the purse and the per-trade risk limit, (d) as many lots as the
 * purse can buy. Every column sells at the main rule's (T1's) prices; only the size changes, and charges are worked
 * out again for each size. purse = the lower of the capital and the balance, minus the cost of the column's trades
 * still open. The daily loss limit is not applied. Lots are decided at the buy, from trades closed before it.
 */
public final class LotComparison {
    public static final int TOO_FEW = 20;

    public enum Column {
        ONE("(a) 1 lot"), TWO("(b) 2 lots"), FIT("(c) Fits purse and risk limit"), MAX("(d) As many as the purse buys");

        public final String label;

        Column(String label) {
            this.label = label;
        }
    }

    /** lots == 0 means skipped, with the reason. */
    public record Cell(int lots, BigDecimal net, String skipped) {}

    public record Row(TradeCall call, BigDecimal buy, BigDecimal sold, Map<Column, Cell> cells) {}

    /** biggestLoss: the worst single trade (zero or below); biggestFall: largest drop from a high point (positive). */
    public record Stats(Column column, int trades, int skipped, BigDecimal total, BigDecimal biggestLoss,
                        BigDecimal biggestFall, BigDecimal lowestBalance, BigDecimal balance) {}

    public record Table(List<Row> rows, List<Stats> stats, int unreliableLeftOut) {
        public boolean tooFew() {
            return rows.size() < TOO_FEW;
        }

        public Stats stats(Column c) {
            return stats.get(c.ordinal());
        }
    }

    /**
     * account: only the calls the account took. all: account and watch-only option calls, in buy order.
     * realAccountResult: the account's real result on its option trades; column (a) of the account table must match.
     */
    /**
     * The check compares column (a) with the account's real result on its option trades before rulesFrom (when the
     * account traded 1 lot); null rulesFrom means all of them.
     */
    public record Report(Table account, Table all, BigDecimal realAccountResult, boolean matches, java.time.LocalDate rulesFrom) {}

    /** Column (c) keeps the risk limit of 2,100 a trade, whatever the account uses now. */
    public static final BigDecimal FIT_RISK = new BigDecimal("2100");

    private LotComparison() {
    }

    /** finished: finished option calls (others are ignored), UNRELIABLE ones included so they can be counted. */
    public static Report of(List<TradeCall> finished, Settings settings) {
        return of(finished, settings, null);
    }

    public static Report of(List<TradeCall> finished, Settings settings, java.time.LocalDate rulesFrom) {
        List<TradeCall> usable = finished.stream().filter(c -> c.isOption() && closedAt(c, settings) != null).toList();
        List<TradeCall> account = usable.stream().filter(c -> !c.watchOnly).toList();
        Table a = table(account, settings);
        // The channel's calls: a second try at the same option counts once (owner, 30 Dec 2026).
        // Only calls recorded live since 28 Dec 2026 count for the channel.
        Table all = table(usable.stream().filter(c -> c.repeatOf == null
                && !c.tradeDate.isBefore(TradingEngine.CHANNEL_LIVE_FROM)).toList(), settings);
        List<TradeCall> oneLot = rulesFrom == null ? account
                : account.stream().filter(c -> c.tradeDate.isBefore(rulesFrom)).toList();
        BigDecimal real = oneLot.stream().filter(c -> !c.unreliable && c.main() != null && !c.main().isOpen())
                .map(c -> c.main().net()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal column = oneLot == account ? a.stats(Column.ONE).total() : table(oneLot, settings).stats(Column.ONE).total();
        return new Report(a, all, real, column.compareTo(real) == 0, rulesFrom);
    }

    private static Position rulePosition(TradeCall c, Settings settings) {
        return c.positions.stream().filter(p -> !p.main && p.rule == settings.mainRule()).findFirst().orElse(null);
    }

    private static Instant closedAt(TradeCall c, Settings settings) {
        Position p = rulePosition(c, settings);
        return p == null || p.isOpen() ? null : p.closedAt;
    }

    private static Instant boughtAt(TradeCall c) {
        return c.boughtAt != null ? c.boughtAt : c.createdAt;
    }

    private record Open(Instant closes, BigDecimal net, BigDecimal cost) {}

    /** One column's running state. */
    private static final class Book {
        BigDecimal balance;
        BigDecimal peak;
        BigDecimal fall = BigDecimal.ZERO;
        BigDecimal lowest;
        BigDecimal worst = BigDecimal.ZERO;
        int trades;
        int skipped;
        final List<Open> open = new ArrayList<>();

        Book(BigDecimal start) {
            balance = start;
            peak = start;
            lowest = start;
        }

        /** Books every open trade that closed at or before the moment, in closing order. */
        void settle(Instant upTo) {
            open.sort(Comparator.comparing(Open::closes));
            while (!open.isEmpty() && !open.get(0).closes().isAfter(upTo)) {
                Open o = open.remove(0);
                balance = balance.add(o.net());
                peak = peak.max(balance);
                fall = fall.max(peak.subtract(balance));
                lowest = lowest.min(balance);
                worst = worst.min(o.net());
            }
        }

        BigDecimal purse(BigDecimal capital) {
            BigDecimal inUse = open.stream().map(Open::cost).reduce(BigDecimal.ZERO, BigDecimal::add);
            return capital.min(balance).subtract(inUse);
        }
    }

    private static Table table(List<TradeCall> calls, Settings settings) {
        int unreliable = (int) calls.stream().filter(c -> c.unreliable).count();
        List<TradeCall> ordered = calls.stream().filter(c -> !c.unreliable)
                .sorted(Comparator.comparing(LotComparison::boughtAt, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
        BigDecimal capital = settings.capital();
        Map<Column, Book> books = new EnumMap<>(Column.class);
        for (Column col : Column.values()) {
            books.put(col, new Book(capital));
        }
        List<Row> rows = new ArrayList<>();
        for (TradeCall c : ordered) {
            Position p = rulePosition(c, settings);
            Instant at = boughtAt(c);
            BigDecimal costPerLot = p.buyPrice.multiply(BigDecimal.valueOf(p.lotSize));
            int mainLots = c.main() == null ? 1 : Math.max(1, c.main().quantity / c.main().lotSize);
            BigDecimal riskPerLot = c.riskBudget == null ? null
                    : c.riskBudget.divide(BigDecimal.valueOf(mainLots), 2, RoundingMode.HALF_UP);
            Map<Column, Cell> cells = new EnumMap<>(Column.class);
            for (Column col : Column.values()) {
                Book book = books.get(col);
                if (at != null) {
                    book.settle(at);
                }
                BigDecimal purse = book.purse(capital);
                int byPurse = purse.signum() <= 0 ? 0 : purse.divide(costPerLot, 0, RoundingMode.DOWN).intValue();
                int lots;
                String why = null;
                switch (col) {
                    case ONE -> lots = byPurse >= 1 ? 1 : 0;
                    case TWO -> lots = byPurse >= 2 ? 2 : 0;
                    case FIT -> {
                        int byRisk = riskPerLot == null || riskPerLot.signum() <= 0 ? Integer.MAX_VALUE
                                : FIT_RISK.divide(riskPerLot, 0, RoundingMode.DOWN).intValue();
                        lots = Math.min(byPurse, byRisk);
                        if (lots == 0 && byRisk == 0) {
                            why = "1 lot risks " + TradingEngine.rupees(riskPerLot) + ", over the "
                                    + TradingEngine.rupees(FIT_RISK) + " limit";
                        }
                    }
                    default -> lots = byPurse;
                }
                if (lots == 0) {
                    if (why == null) {
                        why = "the purse (" + TradingEngine.rupees(purse.max(BigDecimal.ZERO)) + ") could not pay for "
                                + (col == Column.TWO ? "2 lots" : "1 lot");
                    }
                    book.skipped++;
                    cells.put(col, new Cell(0, BigDecimal.ZERO, why));
                    continue;
                }
                BigDecimal net = netWith(p, lots * p.lotSize, c.tradeDate);
                book.open.add(new Open(p.closedAt, net, costPerLot.multiply(BigDecimal.valueOf(lots))));
                book.trades++;
                cells.put(col, new Cell(lots, net, null));
            }
            rows.add(new Row(c, p.buyPrice, soldAt(p), cells));
        }
        List<Stats> stats = new ArrayList<>();
        for (Column col : Column.values()) {
            Book b = books.get(col);
            b.settle(Instant.MAX);
            stats.add(new Stats(col, b.trades, b.skipped, b.balance.subtract(capital), b.worst, b.fall, b.lowest, b.balance));
        }
        return new Table(rows, stats, unreliable);
    }

    static BigDecimal soldAt(Position p) {
        return p.buyPrice.add(p.gross.divide(BigDecimal.valueOf(p.quantity), 2, RoundingMode.HALF_UP));
    }

    /** A closed position's result with qty instead of its own quantity: same prices, charges worked out again. */
    static BigDecimal netWith(Position p, int qty, LocalDate day) {
        BigDecimal sold = p.buyPrice.add(p.gross.divide(BigDecimal.valueOf(p.quantity), 4, RoundingMode.HALF_UP));
        LocalDate sellDay = p.closedAt == null ? day : LocalDate.ofInstant(p.closedAt, Charges.IST);
        BigDecimal gross = sold.subtract(p.buyPrice).multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal charges = Charges.buy(p.chargeKind, p.buyPrice, qty, day)
                .add(Charges.sell(p.chargeKind, sold.setScale(2, RoundingMode.HALF_UP), qty, sellDay));
        return gross.subtract(charges);
    }
}
