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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Decides what to do with calls and prices. Paper trading only: nothing here can reach a broker.
 * All public methods are synchronized, so a price update and a message can never act on a trade together.
 * Stocks and options work the same way; an option trades in whole lots and its prices are premiums.
 */
public class TradingEngine {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final Settings settings;
    private final PriceFeed prices;
    private final Store store;
    private final Notifier notifier;
    private final Clock clock;
    private final ContractBook contracts;
    private final List<TradeCall> calls = new ArrayList<>();
    private final Set<UUID> warnedNoPrice = new HashSet<>();
    /** Open trades whose live price stopped; each gets one warning, and one message when prices are back. */
    private final Set<UUID> warnedStale = new HashSet<>();
    /** Trades whose last price and high changed but were not saved yet; saved together every SAVE_EVERY. */
    private final Set<TradeCall> unsaved = new HashSet<>();
    private Instant lastSave = Instant.EPOCH;
    /** No "prices stopped" warning in the first minute after start, while a live feed is still connecting. */
    private Instant startedAt = Instant.EPOCH;
    private static final Duration SAVE_EVERY = Duration.ofSeconds(15);
    /** Market close of the exchanges: after this an expiring option can no longer get a price that day. */
    private static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);
    private boolean stopped;

    public TradingEngine(Settings settings, PriceFeed prices, Store store, Notifier notifier, Clock clock) {
        this(settings, prices, store, notifier, clock, ContractBook.NONE);
    }

    public TradingEngine(Settings settings, PriceFeed prices, Store store, Notifier notifier, Clock clock,
                         ContractBook contracts) {
        this.settings = settings;
        this.prices = prices;
        this.store = store;
        this.notifier = notifier;
        this.clock = clock;
        this.contracts = contracts;
    }

    /** Restores open trades and today's results after a restart. */
    public synchronized void start() {
        startedAt = clock.instant();
        stopped = store.isStopped();
        calls.clear();
        calls.addAll(store.loadCurrent(today()));
        calls.stream().filter(TradeCall::needsPrices)
                .forEach(c -> prices.watch(c.instrument(), c.lastPrice != null ? c.lastPrice : c.entry));
    }

    // ---- Requests from Telegram -------------------------------------------------------------

    public synchronized String buy(Command.Buy cmd, String rawMessage, Instant sentAt) {
        return accept(cmd, rawMessage, sentAt).message();
    }

    /** A call that was taken: its ID and the reply. */
    public record Accepted(UUID callId, String message) {}

    /** Like buy, but also returns the new call's ID. Refusals throw CallPilotException with the reason. */
    public synchronized Accepted accept(Command.Buy cmd, String rawMessage, Instant sentAt) {
        Draft d = draft(cmd, sentAt);
        if (!d.problems().isEmpty()) {
            throw new CallPilotException(d.problems().get(0));
        }
        Contract contract = d.contract();
        String symbol = d.symbol();
        String name = d.name();
        BigDecimal budget = d.budget();
        BigDecimal riskPerUnit = d.riskPerUnit();

        TradeCall call = new TradeCall();
        call.id = UUID.randomUUID();
        call.tradeDate = today();
        call.symbol = symbol;
        call.contract = contract;
        call.stock = d.stock();
        call.entry = cmd.entry();
        call.entryAbove = cmd.above();
        call.entryHigh = cmd.entryHigh();
        call.stopLoss = cmd.stopLoss();
        call.target = cmd.target();
        call.targets = new ArrayList<>(cmd.targets());
        call.tag = cmd.tag();
        call.rule = cmd.rule() != null ? cmd.rule() : settings.defaultExitRule();
        call.trail = cmd.trail() != null ? cmd.trail() : riskPerUnit;
        call.reason = cmd.reason();
        call.rawMessage = rawMessage;
        call.riskBudget = budget;
        call.status = TradeCall.Status.WAITING;
        call.createdAt = clock.instant();
        store.save(call);
        calls.add(call);
        prices.watch(call.instrument(), call.entry);

        // Try to fill now instead of waiting for the next price update. A live feed has no price yet for a contract
        // it has just subscribed to, so the call waits for its first live price.
        prices.entryPrice(call.symbol).ifPresent(p -> tryFill(call, p));
        if (call.status == TradeCall.Status.CANCELLED) {
            return new Accepted(call.id, name + " was not bought: " + call.note + ".");
        }
        if (call.status == TradeCall.Status.OPEN) {
            return new Accepted(call.id, "Accepted.");
        }
        BigDecimal[] window = entryWindow(call.isOption(), call.entry, call.entryHigh, call.entryAbove);
        return new Accepted(call.id, "Accepted. Waiting for " + name + " to trade from " + rupees(window[0]) + " to "
                + rupees(window[1]) + " (up to " + settings.entryExpiryMinutes() + " minutes).");
    }

    /**
     * Where a buy may fill: a range "170 - 180" exactly; "160 ++" or ABOVE on an option from 160 up to aboveMaxPercent
     * higher (on a stock up to its tolerance); otherwise within the tolerance either side of the entry.
     */
    private BigDecimal[] entryWindow(boolean option, BigDecimal entry, BigDecimal entryHigh, boolean above) {
        if (entryHigh != null) {
            return new BigDecimal[] {entry, entryHigh};
        }
        BigDecimal tolerancePercent = option ? settings.optionEntryTolerancePercent() : settings.entryTolerancePercent();
        BigDecimal upPercent = above && option ? settings.aboveMaxPercent() : tolerancePercent;
        BigDecimal up = entry.multiply(upPercent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        BigDecimal down = above ? BigDecimal.ZERO : entry.multiply(tolerancePercent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        return new BigDecimal[] {entry.subtract(down), entry.add(up)};
    }

    /** Everything a BUY would use, and every reason it would be refused now, in the order they are checked. */
    private record Draft(Contract contract, Stock stock, String symbol, String name, BigDecimal budget,
                         BigDecimal riskPerUnit, BigDecimal capital, String contractProblem, List<String> problems) {}

    private Draft draft(Command.Buy cmd, Instant sentAt) {
        List<String> problems = new ArrayList<>();
        if (stopped) {
            problems.add("New trades are blocked by STOP ALL. Send RESUME first.");
        }
        if (Duration.between(sentAt, clock.instant()).getSeconds() > settings.maxMessageAgeSeconds()) {
            problems.add("That message is too old, so it was not used. Send it again if it is still valid.");
        }
        if (settings.enforceMarketHours() && !(isMarketOpen() && now().toLocalTime().isBefore(settings.lastEntry()))) {
            problems.add("New trades are only taken on market days from " + settings.marketOpen() + " to " + settings.lastEntry() + ".");
        }
        Contract contract = null;
        String contractProblem = null;
        if (cmd.option() != null) {
            try {
                contract = contracts.find(cmd.option(), today());
            } catch (CallPilotException e) {
                contractProblem = e.getMessage();
                problems.add(contractProblem);
            }
        }
        Stock stock = null;
        if (cmd.option() == null && !prices.simulated()) {
            // Live prices need the stock's exact token, so a stock that is not in Angel One's list is refused.
            try {
                stock = contracts.findStock(cmd.symbol(), today());
            } catch (CallPilotException e) {
                contractProblem = e.getMessage();
                problems.add(contractProblem);
            }
        }
        String symbol = contract != null ? contract.tradingSymbol() : cmd.symbol();
        String name = contract != null ? contract.fullName() : cmd.symbol();
        BigDecimal riskPerUnit = cmd.entry().subtract(cmd.stopLoss());
        BigDecimal budget = settings.riskPerTrade().min(remainingLossLimit());
        BigDecimal capital = capitalLeft(null);
        if (cmd.option() != null && contract == null) {
            return new Draft(null, null, symbol, name, budget, riskPerUnit, capital, contractProblem, problems);
        }
        if (live(symbol).isPresent()) {
            problems.add("There is already an active trade in " + name + ".");
        }
        if (contract != null && contract.expiry().equals(today()) && !now().toLocalTime().isBefore(settings.lastEntry())) {
            problems.add(name + " expires today, and new trades on it stop at " + settings.lastEntry() + ".");
        }
        List<TradeCall> active = calls.stream().filter(TradeCall::isLive).toList();
        if (settings.maxOpenTrades() > 0 && active.size() >= settings.maxOpenTrades()) {
            problems.add("Only " + settings.maxOpenTrades() + (settings.maxOpenTrades() == 1 ? " trade" : " trades")
                    + " at a time. Still active: " + active.stream().map(TradeCall::name).collect(Collectors.joining(", ")) + ".");
        }
        long used = todays().filter(c -> c.status != TradeCall.Status.CANCELLED).count();
        if (settings.maxTradesPerDay() > 0 && used >= settings.maxTradesPerDay()) {
            problems.add("Daily limit of " + settings.maxTradesPerDay() + " trades reached.");
        }
        if (contract != null) {
            BigDecimal lot = BigDecimal.valueOf(contract.lotSize());
            BigDecimal lotCost = cmd.entry().multiply(lot);
            BigDecimal lotRisk = riskPerUnit.multiply(lot);
            if (lotCost.compareTo(capital) > 0 || lotRisk.compareTo(budget) > 0) {
                problems.add("One lot of " + name + " is more than the limits allow. 1 lot = "
                        + contract.lotSize() + " units: costs " + rupees(lotCost) + " and risks " + rupees(lotRisk)
                        + " before charges. Allowed now: " + rupees(capital.max(BigDecimal.ZERO)) + " capital and "
                        + rupees(budget.max(BigDecimal.ZERO)) + " risk.");
            }
        } else {
            if (budget.compareTo(riskPerUnit) < 0) {
                problems.add("Not enough risk limit left for this trade. Left today: "
                        + rupees(remainingLossLimit().max(BigDecimal.ZERO)) + ", needed for one share: " + rupees(riskPerUnit) + ".");
            }
            if (cmd.entry().compareTo(capital) > 0) {
                problems.add("One share costs more than the capital allowed for this trade ("
                        + rupees(capital.max(BigDecimal.ZERO)) + ").");
            }
        }
        return new Draft(contract, stock, symbol, name, budget, riskPerUnit, capital, contractProblem, problems);
    }

    /**
     * What CallPilot will try to do with a command, before it acts. Changes nothing. Used for the PLAN log, so that
     * every message shows how it was read even when it is then refused.
     */
    public synchronized String plan(Command command, Instant sentAt) {
        try {
            if (command instanceof Command.Buy b) {
                return planBuy(b, sentAt);
            } else if (command instanceof Command.Exit c) {
                TradeCall call = requireLive(c.symbol());
                return call.status == TradeCall.Status.WAITING
                        ? "Cancel " + call.name() + " (not bought yet)."
                        : "Sell all " + quantityText(call, call.main().openQuantity) + " of " + call.name()
                        + " at the current price" + priceText(call) + ".";
            } else if (command instanceof Command.SellHalf c) {
                TradeCall call = requireLive(c.symbol());
                Position m = call.main();
                if (m == null) {
                    return "Nothing: " + call.name() + " has not been bought yet.";
                }
                int half = m.openQuantity / m.lotSize / 2 * m.lotSize;
                return half == 0 ? "Nothing: only " + quantityText(call, m.openQuantity) + " of " + call.name() + " is open."
                        : "Sell " + quantityText(call, half) + " of " + call.name() + " at the current price" + priceText(call)
                        + ", keep " + quantityText(call, m.openQuantity - half) + ".";
            } else if (command instanceof Command.MoveStop c) {
                String target = c.symbol() == null ? "the one open trade" : c.symbol();
                if (c.symbol() != null) {
                    TradeCall call = requireLive(c.symbol());
                    target = call.name() + (call.main() == null ? "" : " from " + rupees(call.main().stop));
                }
                return "Raise the stop loss of " + target + " to " + rupees(c.price()) + " (only up, and only below the current price).";
            } else if (command instanceof Command.SetPrice c) {
                TradeCall call = requireLive(c.symbol());
                if (!prices.simulated()) {
                    return "Nothing: PRICE only works with simulated prices, and live prices are on.";
                }
                return "Set the simulated " + (call.isOption() ? "premium" : "price") + " of " + call.name() + " to "
                        + rupees(c.price()) + ", then check entry and exits.";
            } else if (command instanceof Command.StopAll) {
                long open = calls.stream().filter(c -> c.status == TradeCall.Status.OPEN).count();
                long waiting = calls.stream().filter(c -> c.status == TradeCall.Status.WAITING).count();
                return "Sell " + open + " open and cancel " + waiting + " waiting trades, then block new trades until RESUME.";
            } else if (command instanceof Command.Resume) {
                return "Allow new trades again.";
            } else if (command instanceof Command.Status) {
                return "Reply with open trades and today's result.";
            }
            return "Reply with the help text.";
        } catch (CallPilotException e) {
            return "Nothing: " + e.getMessage();
        }
    }

    private String planBuy(Command.Buy cmd, Instant sentAt) {
        Draft d = draft(cmd, sentAt);
        StringBuilder b = new StringBuilder();
        Command.OptionSpec o = cmd.option();
        b.append(o == null ? "BUY stock " + cmd.symbol()
                : "BUY option " + o.label() + ", expiry " + (o.hasExpiry() ? o.expiryText() : "nearest that has not passed"));
        b.append("\n  entry ").append(rupees(cmd.entry()))
                .append(cmd.entryHigh() != null ? " to " + rupees(cmd.entryHigh()) + " (range)" : cmd.above() ? " (ABOVE: never below it)" : "")
                .append(", stop loss ").append(rupees(cmd.stopLoss())).append(cmd.targets().size() > 1 ? ", targets " : ", target ")
                .append(cmd.targets().stream().map(TradingEngine::rupees).collect(Collectors.joining(" / ")))
                .append(cmd.tag() != Tag.NORMAL ? ", tag " + cmd.tag() : "");
        if (o != null) {
            b.append("\n  contract: ").append(d.contract() == null ? "NOT FOUND - " + d.contractProblem()
                    : d.contract().fullName() + " · " + d.contract().exchange() + " · lot " + d.contract().lotSize()
                    + " · token " + d.contract().token());
        }
        if (o == null && !prices.simulated()) {
            b.append("\n  stock: ").append(d.stock() == null ? "NOT FOUND - " + d.contractProblem()
                    : d.stock().tradingSymbol() + " · " + d.stock().exchange() + " · token " + d.stock().token());
        }
        if (d.contract() != null || o == null) {
            int lotSize = d.contract() == null ? 1 : d.contract().lotSize();
            BigDecimal[] window = entryWindow(o != null, cmd.entry(), cmd.entryHigh(), cmd.above());
            b.append("\n  buy when the ").append(o == null ? "price" : "premium").append(" is from ")
                    .append(rupees(window[0])).append(" to ").append(rupees(window[1]))
                    .append(", within ").append(settings.entryExpiryMinutes()).append(" minutes; not at or below the stop loss");
            int qty = quantity(lotSize, cmd.entry(), cmd.entry(), cmd.stopLoss(), d.budget(), d.capital());
            BigDecimal lot = BigDecimal.valueOf(lotSize);
            if (qty > 0) {
                b.append("\n  size at the entry: ").append(o == null ? qty + " shares" : (qty / lotSize) + (qty / lotSize == 1 ? " lot" : " lots") + " (" + qty + ")")
                        .append(", cost ").append(rupees(cmd.entry().multiply(BigDecimal.valueOf(qty))))
                        .append(", risk ").append(rupees(d.riskPerUnit().multiply(BigDecimal.valueOf(qty)))).append(" before charges");
            } else {
                b.append("\n  size: NONE - one ").append(o == null ? "share" : "lot").append(" costs ")
                        .append(rupees(cmd.entry().multiply(lot))).append(" and risks ").append(rupees(d.riskPerUnit().multiply(lot)));
            }
            b.append(" (allowed now: ").append(rupees(d.capital().max(BigDecimal.ZERO))).append(" capital, ")
                    .append(rupees(d.budget().max(BigDecimal.ZERO))).append(" risk)");
            ExitRule rule = cmd.rule() != null ? cmd.rule() : settings.defaultExitRule();
            BigDecimal trail = cmd.trail() != null ? cmd.trail() : d.riskPerUnit();
            b.append("\n  exit: ").append(rule.label);
            if (rule == ExitRule.HALF_TRAIL) {
                int lots = qty / lotSize;
                b.append(" - stop to ").append(rupees(cmd.entry())).append(" at ").append(rupees(cmd.entry().add(d.riskPerUnit())))
                        .append("; at ").append(rupees(cmd.target())).append(lots == 1 ? " nothing is sold (1 lot)" : " sell half")
                        .append(", then trail ").append(rupees(trail)).append(" below the high");
            }
        }
        b.append(d.problems().isEmpty() ? "\n  checks: all pass now" : "\n  WILL BE REFUSED: " + String.join(" / ", d.problems()));
        return b.toString();
    }

    private String priceText(TradeCall call) {
        return prices.latest(call.symbol).map(p -> " (now " + rupees(p) + ")").orElse(" (no price now)");
    }

    public synchronized String exit(String ref) {
        TradeCall call = requireLive(ref);
        if (call.status == TradeCall.Status.WAITING) {
            cancel(call, "cancelled by message");
            return call.name() + " cancelled before it was bought.";
        }
        closeByHand(call, "Manual exit");
        return "Done.";
    }

    public synchronized String sellHalf(String ref) {
        TradeCall call = requireLive(ref);
        Position main = call.main();
        if (main == null) {
            throw new CallPilotException(call.name() + " has not been bought yet.");
        }
        int half = main.openQuantity / main.lotSize / 2 * main.lotSize;
        if (half == 0) {
            throw new CallPilotException(call.isOption()
                    ? "Only 1 lot of " + call.name() + " is open, so it cannot be split. Send EXIT " + ref + " to sell it."
                    : "Only one share is left. Send EXIT " + ref + " to sell it.");
        }
        BigDecimal price = requirePrice(call);
        main.sell(half, price, "Manual half", clock.instant());
        store.save(call);
        notifier.send("Sold half: " + quantityText(call, half) + " " + call.name() + " at " + rupees(price) + ". "
                + quantityText(call, main.openQuantity) + " left, stop loss " + rupees(main.stop) + ".", call.id);
        return "Done.";
    }

    public synchronized String moveStop(String refOrNull, BigDecimal price) {
        TradeCall call;
        if (refOrNull == null) {
            List<TradeCall> open = calls.stream().filter(c -> c.status == TradeCall.Status.OPEN).toList();
            if (open.size() != 1) {
                throw new CallPilotException(open.isEmpty() ? "No open trade."
                        : "More than one trade is open. Send for example: SL " + open.get(0).symbol + " " + price);
            }
            call = open.get(0);
        } else {
            call = requireLive(refOrNull);
        }
        Position main = call.main();
        if (main == null) {
            throw new CallPilotException(call.name() + " has not been bought yet.");
        }
        if (price.compareTo(main.stop) <= 0) {
            throw new CallPilotException("The stop loss can only move up. It is now " + rupees(main.stop) + ".");
        }
        if (price.compareTo(requirePrice(call)) >= 0) {
            throw new CallPilotException("That is above the current price. To sell now send: EXIT "
                    + (refOrNull != null ? refOrNull : call.isOption() ? call.contract.label() : call.symbol));
        }
        main.raiseStop(price);
        call.positions.stream().filter(p -> !p.main && p.rule == ExitRule.MANUAL && p.isOpen()).forEach(p -> p.raiseStop(price));
        store.save(call);
        return call.name() + " stop loss is now " + rupees(price) + ".";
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
                    failed.add(call.name());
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

    public synchronized String setPrice(String ref, BigDecimal price) {
        TradeCall call = requireLive(ref);
        prices.setPrice(call.symbol, price);
        onPrices();
        return call.name() + " simulated " + (call.isOption() ? "premium" : "price") + " is now " + rupees(price) + ".";
    }

    public synchronized String status() {
        Snapshot s = snapshot();
        StringBuilder b = new StringBuilder(s.stopped() ? "STOPPED: new trades are blocked\n" : "");
        b.append("PAPER TRADING").append(s.simulatedPrices() ? " with SIMULATED prices" : " with LIVE Angel One prices").append('\n')
                .append("Today after charges: ").append(rupees(s.realisedToday()))
                .append("\nTrades: ").append(s.tradesToday()).append(s.maxTrades() > 0 ? " of " + s.maxTrades() : "")
                .append("\nRisk left today: ").append(rupees(s.riskLeft()));
        for (TradeCall c : s.calls()) {
            if (c.status == TradeCall.Status.WAITING) {
                b.append('\n').append(c.name()).append(": waiting for ").append(rupees(c.entry));
            } else if (c.status == TradeCall.Status.OPEN) {
                Position m = c.main();
                b.append('\n').append(c.name()).append(": ").append(quantityText(c, m.openQuantity)).append(" at ").append(rupees(m.buyPrice))
                        .append(", now ").append(rupees(c.lastPrice)).append(", SL ").append(rupees(m.stop));
            }
        }
        return b.toString();
    }

    public synchronized String symbolOf(UUID callId) {
        return calls.stream().filter(c -> c.id.equals(callId) && c.isLive()).map(c -> c.symbol).findFirst()
                .orElseThrow(() -> new CallPilotException("That trade is already closed."));
    }

    /**
     * Names that channel posts may use for a waiting or open trade, and the ID of that trade: the stock symbol, or
     * the underlying (such as SENSEX) of an option.
     */
    public synchronized Map<String, UUID> liveCalls() {
        Map<String, UUID> names = new LinkedHashMap<>();
        calls.stream().filter(TradeCall::isLive).forEach(c -> names.put(c.isOption() ? c.contract.underlying() : c.symbol, c.id));
        return names;
    }

    /** Like isPartlySold, but false instead of an error when the trade cannot be found. */
    public synchronized boolean isPartlySoldSafe(String ref) {
        try {
            return isPartlySold(ref);
        } catch (CallPilotException e) {
            return false;
        }
    }

    public synchronized boolean isPartlySold(String ref) {
        Position main = requireLive(ref).main();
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
            boolean expiring = expiresNow(call);
            boolean mustClose = squareOff || expiring
                    || (settings.enforceMarketHours() && call.tradeDate.isBefore(today()) && isMarketOpen());
            if (call.status == TradeCall.Status.WAITING) {
                Duration age = Duration.between(call.createdAt, clock.instant());
                if (mustClose || age.toMinutes() >= settings.entryExpiryMinutes()) {
                    cancel(call, expiring ? "the contract expires today" : "price did not come near the entry in time");
                    notifier.send(call.name() + " was not bought: " + call.note + ".", null);
                    continue;
                }
            }
            // A new buy needs a recent trade; a sale may use the best bid of a quiet contract.
            Optional<BigDecimal> latest = call.status == TradeCall.Status.WAITING
                    ? prices.entryPrice(call.symbol) : prices.exitPrice(call.symbol);
            if (latest.isEmpty()) {
                if (expiredForGood(call)) {
                    closeWithoutPrice(call);
                } else if (mustClose && warnedNoPrice.add(call.id)) {
                    notifier.send("WARNING: " + call.name() + " should be closed now, but there is no price for it.", null);
                } else if (call.status == TradeCall.Status.OPEN && isMarketOpen()
                        && Duration.between(startedAt, clock.instant()).toSeconds() >= 60 && warnedStale.add(call.id)) {
                    notifier.send("WARNING: no live price for " + call.name() + " for over 30 seconds. Its stop loss and "
                            + "target are not checked until prices are back.", null);
                }
                continue;
            }
            if (warnedStale.remove(call.id)) {
                notifier.send("Prices for " + call.name() + " are back. It is managed again.", null);
            }
            BigDecimal price = latest.get();
            if (call.status == TradeCall.Status.WAITING) {
                tryFill(call, price);
                if (call.status == TradeCall.Status.CANCELLED) {
                    notifier.send(call.name() + " was not bought: " + call.note + ".", null);
                }
            } else if (mustClose) {
                closePositions(call, price, expiring ? "Expiry day square-off" : "Square-off time");
            } else if (isMarketOpen() || !settings.enforceMarketHours()) {
                applyPrice(call, price);
            }
            release(call);
        }
        calls.removeIf(c -> !c.needsPrices() && c.tradeDate.isBefore(today()));
        saveChangedPrices();
    }

    /** Last price and high are saved every SAVE_EVERY, not on every price; stops and sales are saved at once. */
    private void saveChangedPrices() {
        Instant now = clock.instant();
        if (unsaved.isEmpty() || Duration.between(lastSave, now).compareTo(SAVE_EVERY) < 0) {
            return;
        }
        unsaved.forEach(store::save);
        unsaved.clear();
        lastSave = now;
    }

    /** An option whose last trading moment has passed: no valid price can come any more. */
    private boolean expiredForGood(TradeCall call) {
        if (!call.isOption() || call.status != TradeCall.Status.OPEN) {
            return false;
        }
        LocalDate expiry = call.contract.expiry();
        return today().isAfter(expiry) || (today().equals(expiry) && !now().toLocalTime().isBefore(MARKET_CLOSE));
    }

    /**
     * Closes an expired option that never got a valid closing price, for example because the app was off. The last
     * known price is used only to close the books; the trade is marked UNRELIABLE and left out of the results.
     */
    private void closeWithoutPrice(TradeCall call) {
        BigDecimal price = call.lastPrice != null ? call.lastPrice : call.main().buyPrice;
        call.lastPrice = price;
        call.unreliable = true;
        String reason = "Expired without a valid price";
        for (Position p : call.positions) {
            if (p.isOpen()) {
                p.sell(p.openQuantity, price, reason, clock.instant());
            }
        }
        call.status = TradeCall.Status.CLOSED;
        unsaved.remove(call);
        store.save(call);
        notifier.send("PAPER SELL " + call.name() + " closed WITHOUT a valid price: it expired and no live price came."
                + "\nBooked at the last known price " + rupees(price) + " only to close it. Marked UNRELIABLE and left"
                + " out of the results.", null);
        release(call);
    }

    /** An option is closed at square-off time on its expiry day, even when market hours are not enforced. */
    private boolean expiresNow(TradeCall call) {
        if (!call.isOption()) {
            return false;
        }
        LocalDate expiry = call.contract.expiry();
        return today().isAfter(expiry) || (today().equals(expiry) && !now().toLocalTime().isBefore(settings.squareOff()));
    }

    private void tryFill(TradeCall call, BigDecimal price) {
        call.lastPrice = price;
        if (price.compareTo(call.stopLoss) <= 0) {
            cancel(call, "the price (" + rupees(price) + ") is already at or below the stop loss");
            return;
        }
        BigDecimal[] window = entryWindow(call.isOption(), call.entry, call.entryHigh, call.entryAbove);
        if (price.compareTo(window[0]) < 0 || price.compareTo(window[1]) > 0 || price.compareTo(call.target) >= 0) {
            return;
        }
        int qty = quantity(call, price, capitalLeft(call));
        if (qty < 1) {
            cancel(call, call.isOption() ? "one lot is more than the limits allow at " + rupees(price)
                    : "one share is more than the limits allow");
            return;
        }
        LocalDate day = today();
        call.positions.add(Position.open(true, call.rule, qty, price, call.stopLoss, call.target, call.trail,
                call.lotSize(), call.chargeKind(), day));
        for (ExitRule rule : ExitRule.values()) {
            call.positions.add(Position.open(false, rule, qty, price, call.stopLoss, call.target, call.trail,
                    call.lotSize(), call.chargeKind(), day));
        }
        call.status = TradeCall.Status.OPEN;
        store.save(call);
        String what = call.isOption()
                ? quantityText(call, qty) + " " + call.contract.label() + " at " + rupees(price) + " premium"
                        + "\nExpiry " + call.contract.expiryText() + " · " + call.contract.exchange()
                        + " · lot size " + call.lotSize()
                : qty + " " + call.symbol + " at " + rupees(price);
        notifier.send("PAPER BUY " + what
                + "\nStop loss " + rupees(call.stopLoss) + ", target " + rupees(call.target)
                + "\nExit: " + call.rule.label
                + "\nAt risk: " + rupees(call.main().openRisk()) + " before charges", call.id);
    }

    /**
     * Whole lots (shares for a stock) within the call's risk budget and the capital left.
     * The larger of entry and price is used for the risk, which keeps the quantity sensible just above the stop.
     */
    private int quantity(TradeCall call, BigDecimal price, BigDecimal capital) {
        return quantity(call.lotSize(), call.entry, price, call.stopLoss, call.riskBudget, capital);
    }

    private static int quantity(int lotSize, BigDecimal entry, BigDecimal price, BigDecimal stopLoss,
                                BigDecimal riskBudget, BigDecimal capital) {
        BigDecimal lot = BigDecimal.valueOf(lotSize);
        BigDecimal riskPerUnit = price.max(entry).subtract(stopLoss);
        if (riskPerUnit.signum() <= 0 || riskBudget.signum() <= 0) {
            return 0;
        }
        BigDecimal lots = riskBudget.divide(riskPerUnit.multiply(lot), 0, RoundingMode.DOWN)
                .min(capital.max(BigDecimal.ZERO).divide(price.multiply(lot), 0, RoundingMode.DOWN));
        return lots.max(BigDecimal.ZERO).intValue() * lotSize;
    }

    private static String quantityText(TradeCall call, int qty) {
        if (!call.isOption()) {
            return String.valueOf(qty);
        }
        int lots = qty / call.lotSize();
        return lots + (lots == 1 ? " lot" : " lots") + " (" + qty + ")";
    }

    private void applyPrice(TradeCall call, BigDecimal price) {
        if (price.equals(call.lastPrice)) {
            return;
        }
        call.lastPrice = price;
        boolean changed = false;
        for (Position p : call.positions) {
            int before = p.openQuantity;
            BigDecimal stopBefore = p.stop;
            String event = p.onPrice(price, clock.instant());
            // Sales and the main trade's stop are saved at once; comparison stops wait for the regular save.
            changed |= event != null || p.openQuantity != before || (p.main && p.stop.compareTo(stopBefore) != 0);
            if (p.main && event != null) {
                if (p.isOpen()) {
                    int sold = before - p.openQuantity;
                    notifier.send(call.name() + ": " + event + (sold > 0 ? ". Sold " + quantityText(call, sold) : "")
                            + ". Stop loss " + rupees(p.stop) + ".", call.id);
                } else {
                    mainClosed(call, event);
                }
            }
        }
        if (changed) {
            unsaved.remove(call);
            store.save(call);
        } else {
            unsaved.add(call);
        }
    }

    private void closePositions(TradeCall call, BigDecimal price, String reason) {
        call.lastPrice = price;
        for (Position p : call.positions) {
            if (p.isOpen()) {
                p.sell(p.openQuantity, price, reason, clock.instant());
                if (p.main) {
                    mainClosed(call, reason);
                }
            }
        }
        store.save(call);
    }

    /** Closes the main trade and the "manual exit" comparison. The other rules carry on by themselves. */
    private void closeByHand(TradeCall call, String reason) {
        BigDecimal price = requirePrice(call);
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
        notifier.send("PAPER SELL " + call.name() + " at " + rupees(m.exitReason.equals("Target") ? m.target : call.lastPrice)
                + "\n" + why + "\nResult after charges: " + rupees(m.net())
                + "\nToday: " + rupees(realisedToday()), null);
    }

    private void cancel(TradeCall call, String note) {
        call.status = TradeCall.Status.CANCELLED;
        call.note = note;
        unsaved.remove(call);
        store.save(call);
        release(call);
    }

    private void release(TradeCall call) {
        if (calls.stream().noneMatch(c -> c.symbol.equals(call.symbol) && c.needsPrices())) {
            prices.unwatch(call.symbol);
        }
    }

    // ---- Limits -----------------------------------------------------------------------------

    /** Today's result, without UNRELIABLE trades. */
    private BigDecimal realisedToday() {
        return todays().filter(c -> !c.unreliable).map(TradeCall::main).filter(p -> p != null).map(Position::net)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Losses of today's UNRELIABLE trades. Not a result, but still counted against the daily loss limit. */
    private BigDecimal unreliableLossToday() {
        return todays().filter(c -> c.unreliable).map(TradeCall::main).filter(p -> p != null).map(Position::net)
                .filter(n -> n.signum() < 0).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The daily limit minus today's losses minus everything that open and waiting trades could still lose. */
    private BigDecimal remainingLossLimit() {
        BigDecimal atRisk = calls.stream().filter(TradeCall::isLive)
                .map(c -> c.status == TradeCall.Status.WAITING ? c.riskBudget : c.main().openRisk())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return settings.maxDailyLoss().add(realisedToday()).add(unreliableLossToday()).subtract(atRisk);
    }

    /** Capital a new or waiting trade may use: the limit per trade, or what the total capital still has free. */
    private BigDecimal capitalLeft(TradeCall except) {
        BigDecimal inUse = calls.stream().filter(c -> c != except && c.isLive()).map(this::capitalOf)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return settings.maxCapitalPerTrade().min(settings.totalCapital().subtract(inUse));
    }

    /** Bought trades count at their buy cost, waiting trades at what they would buy at their entry. */
    private BigDecimal capitalOf(TradeCall c) {
        if (c.status == TradeCall.Status.OPEN) {
            Position m = c.main();
            return m.buyPrice.multiply(BigDecimal.valueOf(m.openQuantity));
        }
        return c.entry.multiply(BigDecimal.valueOf(quantity(c, c.entry, settings.maxCapitalPerTrade())));
    }

    private void checkFresh(Instant sentAt) {
        if (Duration.between(sentAt, clock.instant()).getSeconds() > settings.maxMessageAgeSeconds()) {
            throw new CallPilotException("That message is too old, so it was not used. Send it again if it is still valid.");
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

    /**
     * Finds the one active trade a message means: a stock symbol, an option underlying such as SENSEX, or
     * "SENSEX 82000 CE". When more than one trade matches, nothing is guessed.
     */
    private TradeCall requireLive(String ref) {
        String r = ref.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        List<TradeCall> live = calls.stream().filter(TradeCall::isLive).toList();
        String[] parts = r.split(" ");
        List<TradeCall> matches = live.stream().filter(c -> {
            if (c.symbol.equals(r)) {
                return true;
            }
            if (!c.isOption()) {
                return false;
            }
            if (parts.length == 1) {
                return c.contract.underlying().equals(r);
            }
            return parts.length == 3 && c.contract.label().equals(r);
        }).toList();
        if (matches.isEmpty()) {
            throw new CallPilotException("There is no active trade in " + ref + ".");
        }
        if (matches.size() > 1) {
            throw new CallPilotException(matches.size() + " trades are active for " + ref + ": "
                    + matches.stream().map(TradeCall::name).collect(Collectors.joining(", "))
                    + ". Nothing was done. Name one, for example: EXIT " + (matches.get(0).isOption()
                    ? matches.get(0).contract.label() : matches.get(0).symbol));
        }
        return matches.get(0);
    }

    private BigDecimal requirePrice(TradeCall call) {
        return prices.exitPrice(call.symbol).orElseThrow(
                () -> new CallPilotException("No current price for " + call.name() + ", so nothing was done."));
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
