package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Decides what to do with calls and prices. Paper trading only: nothing here can reach a broker.
 * All public methods are synchronized, so a price update and a message can never act on a trade together.
 */
public class TradingEngine {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final Settings settings;
    private final PriceFeed prices;
    private final Store store;
    private final Notifier notifier;
    private final Clock clock;
    private final List<TradeCall> calls = new ArrayList<>();
    private final Set<UUID> warnedNoPrice = new HashSet<>();
    private boolean stopped;

    public TradingEngine(Settings settings, PriceFeed prices, Store store, Notifier notifier, Clock clock) {
        this.settings = settings;
        this.prices = prices;
        this.store = store;
        this.notifier = notifier;
        this.clock = clock;
    }

    /** Restores open trades and today's results after a restart. */
    public synchronized void start() {
        stopped = store.isStopped();
        calls.clear();
        calls.addAll(store.loadCurrent(today()));
        calls.stream().filter(TradeCall::needsPrices)
                .forEach(c -> prices.watch(c.symbol, c.lastPrice != null ? c.lastPrice : c.entry));
    }

    // ---- Requests from Telegram -------------------------------------------------------------

    public synchronized String buy(Command.Buy cmd, String rawMessage, Instant sentAt) {
        if (stopped) {
            throw new CallPilotException("New trades are blocked by STOP ALL. Send RESUME first.");
        }
        checkFresh(sentAt);
        checkMarketOpenForEntry();
        if (live(cmd.symbol()).isPresent()) {
            throw new CallPilotException("There is already an active trade in " + cmd.symbol() + ".");
        }
        long used = todays().filter(c -> c.status != TradeCall.Status.CANCELLED).count();
        if (used >= settings.maxTradesPerDay()) {
            throw new CallPilotException("Daily limit of " + settings.maxTradesPerDay() + " trades reached.");
        }
        BigDecimal budget = settings.riskPerTrade().min(remainingLossLimit());
        BigDecimal riskPerShare = cmd.entry().subtract(cmd.stopLoss());
        if (budget.compareTo(riskPerShare) < 0) {
            throw new CallPilotException("Not enough risk limit left for this trade. Left today: "
                    + rupees(remainingLossLimit().max(BigDecimal.ZERO)) + ", needed for one share: " + rupees(riskPerShare) + ".");
        }
        if (cmd.entry().compareTo(settings.maxCapitalPerTrade()) > 0) {
            throw new CallPilotException("One share costs more than the limit per trade ("
                    + rupees(settings.maxCapitalPerTrade()) + ").");
        }

        TradeCall call = new TradeCall();
        call.id = UUID.randomUUID();
        call.tradeDate = today();
        call.symbol = cmd.symbol();
        call.entry = cmd.entry();
        call.entryAbove = cmd.above();
        call.stopLoss = cmd.stopLoss();
        call.target = cmd.target();
        call.rule = cmd.rule() != null ? cmd.rule() : settings.defaultExitRule();
        call.trail = cmd.trail() != null ? cmd.trail() : riskPerShare;
        call.reason = cmd.reason();
        call.rawMessage = rawMessage;
        call.riskBudget = budget;
        call.status = TradeCall.Status.WAITING;
        call.createdAt = clock.instant();
        store.save(call);
        calls.add(call);
        prices.watch(call.symbol, call.entry);

        // Try to fill now instead of waiting for the next price update.
        prices.latest(call.symbol).ifPresent(p -> tryFill(call, p));
        if (call.status == TradeCall.Status.CANCELLED) {
            return call.symbol + " was not bought: " + call.note + ".";
        }
        if (call.status == TradeCall.Status.OPEN) {
            return "Accepted.";
        }
        return "Accepted. Waiting for " + call.symbol + " to trade near " + rupees(call.entry)
                + " (up to " + settings.entryExpiryMinutes() + " minutes).";
    }

    public synchronized String exit(String symbol) {
        TradeCall call = requireLive(symbol);
        if (call.status == TradeCall.Status.WAITING) {
            cancel(call, "cancelled by message");
            return symbol + " cancelled before it was bought.";
        }
        closeByHand(call, "Manual exit");
        return "Done.";
    }

    public synchronized String sellHalf(String symbol) {
        TradeCall call = requireLive(symbol);
        Position main = call.main();
        if (main == null) {
            throw new CallPilotException(symbol + " has not been bought yet.");
        }
        int half = main.openQuantity / 2;
        if (half == 0) {
            throw new CallPilotException("Only one share is left. Send EXIT " + symbol + " to sell it.");
        }
        BigDecimal price = requirePrice(symbol);
        main.sell(half, price, "Manual half", clock.instant());
        store.save(call);
        notifier.send("Sold half: " + half + " " + symbol + " at " + rupees(price) + ". " + main.openQuantity
                + " left, stop loss " + rupees(main.stop) + ".", call.id);
        return "Done.";
    }

    public synchronized String moveStop(String symbolOrNull, BigDecimal price) {
        String symbol = symbolOrNull;
        if (symbol == null) {
            List<TradeCall> open = calls.stream().filter(c -> c.status == TradeCall.Status.OPEN).toList();
            if (open.size() != 1) {
                throw new CallPilotException(open.isEmpty() ? "No open trade."
                        : "More than one trade is open. Send for example: SL " + open.get(0).symbol + " " + price);
            }
            symbol = open.get(0).symbol;
        }
        TradeCall call = requireLive(symbol);
        Position main = call.main();
        if (main == null) {
            throw new CallPilotException(symbol + " has not been bought yet.");
        }
        if (price.compareTo(main.stop) <= 0) {
            throw new CallPilotException("The stop loss can only move up. It is now " + rupees(main.stop) + ".");
        }
        if (price.compareTo(requirePrice(symbol)) >= 0) {
            throw new CallPilotException("That is above the current price. To sell now send: EXIT " + symbol);
        }
        main.raiseStop(price);
        call.positions.stream().filter(p -> !p.main && p.rule == ExitRule.MANUAL && p.isOpen()).forEach(p -> p.raiseStop(price));
        store.save(call);
        return symbol + " stop loss is now " + rupees(price) + ".";
    }

    public synchronized String stopAll() {
        stopped = true;
        store.setStopped(true);
        int sold = 0, cancelled = 0;
        List<String> failed = new ArrayList<>();
        for (TradeCall call : List.copyOf(calls)) {
            if (call.status == TradeCall.Status.WAITING) {
                cancel(call, "cancelled by STOP ALL");
                cancelled++;
            } else if (call.status == TradeCall.Status.OPEN) {
                try {
                    closeByHand(call, "STOP ALL");
                    sold++;
                } catch (CallPilotException e) {
                    failed.add(call.symbol);
                }
            }
        }
        return "STOPPED. Closed " + sold + ", cancelled " + cancelled + ". New trades are blocked until RESUME."
                + (failed.isEmpty() ? "" : " COULD NOT CLOSE (no price): " + String.join(", ", failed));
    }

    public synchronized String resume(Instant sentAt) {
        checkFresh(sentAt);
        stopped = false;
        store.setStopped(false);
        return "New trades are allowed again. The daily limits still apply.";
    }

    public synchronized String setPrice(String symbol, BigDecimal price) {
        prices.setPrice(symbol, price);
        onPrices();
        return symbol + " simulated price is now " + rupees(price) + ".";
    }

    public synchronized String status() {
        Snapshot s = snapshot();
        StringBuilder b = new StringBuilder(s.stopped() ? "STOPPED: new trades are blocked\n" : "");
        b.append("PAPER TRADING").append(s.simulatedPrices() ? " with SIMULATED prices" : "").append('\n')
                .append("Today after charges: ").append(rupees(s.realisedToday()))
                .append("\nTrades: ").append(s.tradesToday()).append(" of ").append(s.maxTrades())
                .append("\nRisk left today: ").append(rupees(s.riskLeft()));
        for (TradeCall c : s.calls()) {
            if (c.status == TradeCall.Status.WAITING) {
                b.append('\n').append(c.symbol).append(": waiting for ").append(rupees(c.entry));
            } else if (c.status == TradeCall.Status.OPEN) {
                Position m = c.main();
                b.append('\n').append(c.symbol).append(": ").append(m.openQuantity).append(" at ").append(rupees(m.buyPrice))
                        .append(", now ").append(rupees(c.lastPrice)).append(", SL ").append(rupees(m.stop));
            }
        }
        return b.toString();
    }

    public synchronized String symbolOf(UUID callId) {
        return calls.stream().filter(c -> c.id.equals(callId) && c.isLive()).map(c -> c.symbol).findFirst()
                .orElseThrow(() -> new CallPilotException("That trade is already closed."));
    }

    /** Symbols with a waiting or open trade, and the ID of that trade. */
    public synchronized Map<String, UUID> liveCalls() {
        return calls.stream().filter(TradeCall::isLive).collect(Collectors.toMap(c -> c.symbol, c -> c.id));
    }

    public synchronized boolean isPartlySold(String symbol) {
        Position main = requireLive(symbol).main();
        return main != null && main.openQuantity < main.quantity;
    }

    // ---- Prices -----------------------------------------------------------------------------

    /** Checks every active call against the latest prices. */
    public synchronized void onPrices() {
        boolean squareOff = settings.enforceMarketHours() && !now().toLocalTime().isBefore(settings.squareOff());
        for (TradeCall call : List.copyOf(calls)) {
            if (!call.needsPrices()) {
                continue;
            }
            boolean mustClose = squareOff || (settings.enforceMarketHours() && call.tradeDate.isBefore(today()) && isMarketOpen());
            if (call.status == TradeCall.Status.WAITING) {
                Duration age = Duration.between(call.createdAt, clock.instant());
                if (mustClose || age.toMinutes() >= settings.entryExpiryMinutes()) {
                    cancel(call, "price did not come near the entry in time");
                    notifier.send(call.symbol + " was not bought: " + call.note + ".", null);
                    continue;
                }
            }
            Optional<BigDecimal> latest = prices.latest(call.symbol);
            if (latest.isEmpty()) {
                if (mustClose && warnedNoPrice.add(call.id)) {
                    notifier.send("WARNING: " + call.symbol + " should be closed now, but there is no price for it.", null);
                }
                continue;
            }
            BigDecimal price = latest.get();
            if (call.status == TradeCall.Status.WAITING) {
                tryFill(call, price);
                if (call.status == TradeCall.Status.CANCELLED) {
                    notifier.send(call.symbol + " was not bought: " + call.note + ".", null);
                }
            } else if (mustClose) {
                closePositions(call, price);
            } else if (isMarketOpen() || !settings.enforceMarketHours()) {
                applyPrice(call, price);
            }
            release(call);
        }
        calls.removeIf(c -> !c.needsPrices() && c.tradeDate.isBefore(today()));
    }

    private void tryFill(TradeCall call, BigDecimal price) {
        call.lastPrice = price;
        if (price.compareTo(call.stopLoss) <= 0) {
            cancel(call, "the price (" + rupees(price) + ") is already at or below the stop loss");
            return;
        }
        BigDecimal tolerance = call.entry.multiply(settings.entryTolerancePercent()).divide(HUNDRED, 4, RoundingMode.HALF_UP);
        if (price.subtract(call.entry).abs().compareTo(tolerance) > 0 || price.compareTo(call.target) >= 0
                || (call.entryAbove && price.compareTo(call.entry) < 0)) {
            return;
        }
        // The larger distance keeps the quantity sensible when the price is just above the stop.
        BigDecimal riskPerShare = price.max(call.entry).subtract(call.stopLoss);
        int qty = call.riskBudget.divide(riskPerShare, 0, RoundingMode.DOWN)
                .min(settings.maxCapitalPerTrade().divide(price, 0, RoundingMode.DOWN)).intValue();
        if (qty < 1) {
            cancel(call, "one share is more than the limits allow");
            return;
        }
        call.positions.add(Position.open(true, call.rule, qty, price, call.stopLoss, call.target, call.trail));
        for (ExitRule rule : ExitRule.values()) {
            call.positions.add(Position.open(false, rule, qty, price, call.stopLoss, call.target, call.trail));
        }
        call.status = TradeCall.Status.OPEN;
        store.save(call);
        notifier.send("PAPER BUY " + qty + " " + call.symbol + " at " + rupees(price)
                + "\nStop loss " + rupees(call.stopLoss) + ", target " + rupees(call.target)
                + "\nExit: " + call.rule.label
                + "\nAt risk: " + rupees(call.main().openRisk()) + " before charges", call.id);
    }

    private void applyPrice(TradeCall call, BigDecimal price) {
        if (price.equals(call.lastPrice)) {
            return;
        }
        call.lastPrice = price;
        for (Position p : call.positions) {
            int before = p.openQuantity;
            String event = p.onPrice(price, clock.instant());
            if (p.main && event != null) {
                if (p.isOpen()) {
                    int sold = before - p.openQuantity;
                    notifier.send(call.symbol + ": " + event + (sold > 0 ? ". Sold " + sold : "")
                            + ". Stop loss " + rupees(p.stop) + ".", call.id);
                } else {
                    mainClosed(call, event);
                }
            }
        }
        store.save(call);
    }

    private void closePositions(TradeCall call, BigDecimal price) {
        call.lastPrice = price;
        for (Position p : call.positions) {
            if (p.isOpen()) {
                p.sell(p.openQuantity, price, "Square-off time", clock.instant());
                if (p.main) {
                    mainClosed(call, "Square-off time");
                }
            }
        }
        store.save(call);
    }

    /** Closes the main trade and the "manual exit" comparison. The other rules carry on by themselves. */
    private void closeByHand(TradeCall call, String reason) {
        BigDecimal price = requirePrice(call.symbol);
        call.lastPrice = price;
        for (Position p : call.positions) {
            if (p.isOpen() && (p.main || p.rule == ExitRule.MANUAL)) {
                p.sell(p.openQuantity, price, reason, clock.instant());
            }
        }
        mainClosed(call, reason);
        store.save(call);
        release(call);
    }

    private void mainClosed(TradeCall call, String why) {
        call.status = TradeCall.Status.CLOSED;
        Position m = call.main();
        notifier.send("PAPER SELL " + call.symbol + " at " + rupees(m.exitReason.equals("Target") ? m.target : call.lastPrice)
                + "\n" + why + "\nResult after charges: " + rupees(m.net())
                + "\nToday: " + rupees(realisedToday()), null);
    }

    private void cancel(TradeCall call, String note) {
        call.status = TradeCall.Status.CANCELLED;
        call.note = note;
        store.save(call);
        release(call);
    }

    private void release(TradeCall call) {
        if (calls.stream().noneMatch(c -> c.symbol.equals(call.symbol) && c.needsPrices())) {
            prices.unwatch(call.symbol);
        }
    }

    // ---- Limits -----------------------------------------------------------------------------

    private BigDecimal realisedToday() {
        return todays().map(TradeCall::main).filter(p -> p != null).map(Position::net).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The daily limit minus today's losses minus everything that open and waiting trades could still lose. */
    private BigDecimal remainingLossLimit() {
        BigDecimal atRisk = calls.stream().filter(TradeCall::isLive)
                .map(c -> c.status == TradeCall.Status.WAITING ? c.riskBudget : c.main().openRisk())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return settings.maxDailyLoss().add(realisedToday()).subtract(atRisk);
    }

    private void checkFresh(Instant sentAt) {
        if (Duration.between(sentAt, clock.instant()).getSeconds() > settings.maxMessageAgeSeconds()) {
            throw new CallPilotException("That message is too old, so it was not used. Send it again if it is still valid.");
        }
    }

    private void checkMarketOpenForEntry() {
        if (settings.enforceMarketHours() && !(isMarketOpen() && now().toLocalTime().isBefore(settings.lastEntry()))) {
            throw new CallPilotException("New trades are only taken on market days from " + settings.marketOpen()
                    + " to " + settings.lastEntry() + ".");
        }
    }

    private boolean isMarketOpen() {
        LocalDateTime now = now();
        DayOfWeek day = now.getDayOfWeek();
        LocalTime time = now.toLocalTime();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !settings.holidays().contains(now.toLocalDate())
                && !time.isBefore(settings.marketOpen()) && time.isBefore(LocalTime.of(15, 30));
    }

    private Optional<TradeCall> live(String symbol) {
        return calls.stream().filter(c -> c.symbol.equals(symbol) && c.isLive()).findFirst();
    }

    private TradeCall requireLive(String symbol) {
        return live(symbol).orElseThrow(() -> new CallPilotException("There is no active trade in " + symbol + "."));
    }

    private BigDecimal requirePrice(String symbol) {
        return prices.latest(symbol).orElseThrow(() -> new CallPilotException("No current price for " + symbol + ", so nothing was done."));
    }

    private java.util.stream.Stream<TradeCall> todays() {
        LocalDate today = today();
        return calls.stream().filter(c -> c.tradeDate.equals(today));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    public static String rupees(BigDecimal v) {
        BigDecimal r = v.setScale(2, RoundingMode.HALF_UP);
        return (r.signum() < 0 ? "-₹" : "₹") + String.format(java.util.Locale.ENGLISH, "%,.2f", r.abs());
    }

    // ---- Dashboard --------------------------------------------------------------------------

    public record RuleStats(ExitRule rule, int trades, int wins, BigDecimal net, BigDecimal averageLoss, int losingStreak) {}

    public record Snapshot(boolean stopped, boolean simulatedPrices, BigDecimal realisedToday, BigDecimal riskLeft,
                           long tradesToday, int maxTrades, List<TradeCall> calls, List<RuleStats> rules) {}

    public synchronized Snapshot snapshot() {
        List<Store.RuleResult> results = store.ruleResults();
        List<RuleStats> stats = new ArrayList<>();
        for (ExitRule rule : ExitRule.values()) {
            int trades = 0, wins = 0, losses = 0, streak = 0, worst = 0;
            BigDecimal net = BigDecimal.ZERO, lost = BigDecimal.ZERO;
            for (Store.RuleResult r : results) {
                if (r.rule() != rule) {
                    continue;
                }
                trades++;
                net = net.add(r.net());
                if (r.net().signum() > 0) {
                    wins++;
                    streak = 0;
                } else {
                    losses++;
                    lost = lost.add(r.net());
                    worst = Math.max(worst, ++streak);
                }
            }
            stats.add(new RuleStats(rule, trades, wins, net,
                    losses == 0 ? BigDecimal.ZERO : lost.divide(BigDecimal.valueOf(losses), 2, RoundingMode.HALF_UP), worst));
        }
        List<TradeCall> newest = calls.stream().sorted(Comparator.comparing((TradeCall c) -> c.createdAt).reversed()).toList();
        return new Snapshot(stopped, prices.simulated(), realisedToday(), remainingLossLimit().max(BigDecimal.ZERO),
                todays().filter(c -> c.status != TradeCall.Status.CANCELLED).count(), settings.maxTradesPerDay(), newest, stats);
    }
}
