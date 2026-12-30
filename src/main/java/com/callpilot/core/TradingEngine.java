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
 *
 * <p>One virtual account (normally SMALL). total = capital + every realised result after charges; purse = the lower of
 * capital and total, and anything above the capital is set aside. Each trade buys lotsPerTrade lots (1), one trade at
 * a time, at most maxTradesPerDay a day, and only when the trade's risk - from the top of the entry to the stop loss -
 * fits the risk limit and what is left of the daily loss limit, and its cost fits the purse. When the total falls to
 * the floor, new trades stop until RESUME.
 *
 * <p>Calls the account does not take - BTST, stock calls, and calls skipped by a limit - are WATCH ONLY: they follow
 * live prices with 1 lot and record what it would have made, but never touch the account, its limits or its results.
 * Calls that cannot be followed at all (unclear, unknown contract, too old, market closed) are refused.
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
    /** True after the account total fell to the floor; only RESUME clears it. */
    private boolean paused;
    private boolean floorWarned;
    /** The account's realised result of the days before pastResultDay, from the store. */
    private BigDecimal pastResult = BigDecimal.ZERO;
    private LocalDate pastResultDay;
    /** Where the price sequence of bought calls goes; nothing by default. */
    private PriceTape tape = PriceTape.NONE;
    /** The last price put on the tape for each call, to skip repeats. */
    private final Map<UUID, BigDecimal> taped = new java.util.HashMap<>();
    /** Calls whose tape has ended at square-off. */
    private final Set<UUID> tapeEnded = new HashSet<>();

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
        paused = store.isPaused();
        pastResultDay = null;
        calls.clear();
        calls.addAll(store.loadCurrent(today()));
        calls.stream().filter(c -> c.needsPrices() || taping(c))
                .forEach(c -> prices.watch(c.instrument(), c.lastPrice != null ? c.lastPrice : c.entry));
    }

    /** Recent index levels, only saved as call details. */
    private IndexHistory indexes = IndexHistory.NONE;

    public synchronized void setIndexHistory(IndexHistory history) {
        this.indexes = history == null ? IndexHistory.NONE : history;
    }

    // ---- The channel's "Active", "Wait for active" and "Not active" -----------------------------

    /** The latest call that is still waiting or open (account or watch-only), if any. */
    public synchronized Optional<UUID> latestLiveCall() {
        return calls.stream().filter(TradingEngine::waitingOrOpen).max(Comparator.comparing(c -> c.createdAt)).map(c -> c.id);
    }

    public synchronized boolean isWaitingOrOpen(UUID id) {
        return calls.stream().anyMatch(c -> c.id.equals(id) && waitingOrOpen(c));
    }

    private static boolean waitingOrOpen(TradeCall c) {
        return c.status == TradeCall.Status.WAITING || c.status == TradeCall.Status.OPEN;
    }

    /**
     * Acts on what the channel said about one call. ACTIVE and WAIT are recorded. NOT_ACTIVE cancels a call that was
     * not bought yet, and sells an open main trade at the live price (at the next price when there is none now). The
     * comparison positions are not sold: they record what the trade would have made without this exit.
     */
    public synchronized String onChannelStatus(UUID callId, Claim.Activity what, Instant at) {
        TradeCall call = calls.stream().filter(c -> c.id.equals(callId)).findFirst().orElse(null);
        if (call == null || !waitingOrOpen(call)) {
            return "nothing done: the call is no longer waiting or open";
        }
        Instant when = at != null ? at : clock.instant();
        switch (what) {
            case ACTIVE -> {
                if (call.activeAt == null) {
                    call.activeAt = when;
                }
                store.save(call);
                return "ACTIVE recorded for " + call.name();
            }
            case WAIT -> {
                if (call.waitAt == null) {
                    call.waitAt = when;
                }
                store.save(call);
                return "WAIT recorded for " + call.name();
            }
            default -> {
                if (call.notActiveAt == null) {
                    call.notActiveAt = when;
                }
                if (call.status == TradeCall.Status.WAITING) {
                    cancel(call, "the channel said NOT ACTIVE");
                    tell(call, call.name() + " was not bought: the channel said NOT ACTIVE.", null);
                    return "NOT ACTIVE: " + call.name() + " was not bought yet, so it was cancelled";
                }
                Optional<BigDecimal> price = prices.exitPrice(call.symbol);
                if (price.isPresent()) {
                    sellOnNotActive(call, price.get());
                    return "NOT ACTIVE: " + call.name() + " was sold at the live price " + rupees(price.get());
                }
                store.save(call);
                return "NOT ACTIVE: " + call.name() + " has no live price now; it is sold at the next one";
            }
        }
    }

    /**
     * Records the channel's "SL UPDATE" on the call. It is never followed: a post never moves a stop loss, and never
     * further away. The replay shows what following it would have done.
     */
    public synchronized String noteSlUpdate(UUID callId, BigDecimal to, Instant at) {
        TradeCall call = calls.stream().filter(c -> c.id.equals(callId)).findFirst().orElse(null);
        if (call == null) {
            return "SL UPDATE saved; the call is no longer followed, so nothing was recorded on it";
        }
        call.slUpdateTo = to;
        call.slUpdateAt = at != null ? at : clock.instant();
        store.save(call);
        Position m = call.main();
        BigDecimal current = m != null && m.isOpen() ? m.stop : call.stopLoss;
        int c = to.compareTo(current);
        return "SL UPDATE to " + rupees(to) + " recorded, not followed (" + (c < 0 ? "further away than" : c > 0 ? "closer than"
                : "the same as") + " the stop " + rupees(current) + ")";
    }

    /** Sells the main trade after NOT ACTIVE. The comparison positions carry on. */
    private void sellOnNotActive(TradeCall call, BigDecimal price) {
        Position m = call.main();
        if (m == null || !m.isOpen()) {
            return;
        }
        call.lastPrice = price;
        m.sell(m.openQuantity, price, "Channel: NOT ACTIVE", clock.instant());
        mainClosed(call, "The channel said NOT ACTIVE: sold at the live price.");
        unsaved.remove(call);
        store.save(call);
    }

    /** Extra lines for STATUS, such as the health checks. */
    private java.util.function.Supplier<List<String>> extraStatus = List::of;

    public synchronized void setExtraStatus(java.util.function.Supplier<List<String>> lines) {
        this.extraStatus = lines == null ? List::of : lines;
    }

    /**
     * Marks every call whose main position is open as UNRELIABLE, because prices or the app were down while it was
     * open. Nothing about its trading changes; like other UNRELIABLE trades its result is left out of the results.
     */
    public synchronized void markOpenUnreliable(String why) {
        for (TradeCall call : calls) {
            Position m = call.main();
            if (call.unreliable || m == null || !m.isOpen()) {
                continue;
            }
            call.unreliable = true;
            unsaved.remove(call);
            store.save(call);
            tell(call, "NOTE: " + call.name() + " is marked UNRELIABLE: " + why + " while it was open. It is still"
                    + " managed as usual, but its result is left out of the results.", null);
        }
    }

    // ---- Our price at each channel post about a call, and one minute later --------------------

    static final Duration POST_CHECK_AFTER = Duration.ofMinutes(1);
    private PostPrices postPrices = PostPrices.NONE;
    private final List<PostPrices.Check> postChecks = new ArrayList<>();

    public synchronized void setPostPrices(PostPrices postPrices) {
        this.postPrices = postPrices;
    }

    /**
     * Notes our live price now for a channel post about a call, and keeps the call's prices coming so the price one
     * minute later can be saved too (unknown when there is none).
     */
    public synchronized void notePost(long eventId, UUID callId, String post, Instant postedAt) {
        TradeCall call = calls.stream().filter(c -> c.id.equals(callId)).findFirst().orElse(null);
        if (call == null || postPrices == PostPrices.NONE) {
            return;
        }
        Instant at = postedAt != null ? postedAt : clock.instant();
        BigDecimal now = prices.exitPrice(call.symbol).orElse(null);
        prices.watch(call.instrument(), call.entry);
        postChecks.add(new PostPrices.Check(eventId, callId, call.symbol, post, at, now, null, null));
    }

    private void finishPostChecks() {
        Instant now = clock.instant();
        for (PostPrices.Check c : List.copyOf(postChecks)) {
            if (now.isBefore(c.postedAt().plus(POST_CHECK_AFTER))) {
                continue;
            }
            postChecks.remove(c);
            postPrices.save(new PostPrices.Check(c.eventId(), c.callId(), c.symbol(), c.post(), c.postedAt(), c.atPost(), now,
                    prices.exitPrice(c.symbol()).orElse(null)));
            calls.stream().filter(x -> x.id.equals(c.callId())).findFirst().ifPresent(this::release);
        }
    }

    public synchronized void setTape(PriceTape tape) {
        this.tape = tape == null ? PriceTape.NONE : tape;
    }

    /**
     * A call keeps its price recorded from its post (while it waits) until square-off, even after every position has
     * closed. A call cancelled before it was bought stops.
     */
    private boolean taping(TradeCall call) {
        return tape != PriceTape.NONE && call.tradeDate.equals(today())
                && (!call.positions.isEmpty() || call.status == TradeCall.Status.WAITING)
                && !tapeEnded.contains(call.id) && now().toLocalTime().isBefore(settings.squareOff());
    }

    private void tapeRecord(TradeCall call, BigDecimal price) {
        BigDecimal last = taped.get(call.id);
        if (last == null || last.compareTo(price) != 0) {
            taped.put(call.id, price);
            tape.record(call.id, call.symbol, price, clock.instant());
        }
    }

    /** After the price checks: puts each bought call's current price on the tape, and ends it at square-off. */
    private void recordTape() {
        if (tape == PriceTape.NONE) {
            return;
        }
        LocalDate today = today();
        for (TradeCall call : List.copyOf(calls)) {
            boolean waiting = call.status == TradeCall.Status.WAITING;
            if (!call.tradeDate.equals(today) || (call.positions.isEmpty() && !waiting) || tapeEnded.contains(call.id)) {
                continue;
            }
            boolean last = !taping(call);
            (waiting ? prices.entryPrice(call.symbol) : prices.exitPrice(call.symbol)).ifPresent(price -> tapeRecord(call, price));
            if (last) {
                // The square-off price is the last one; after that the symbol is no longer needed for the tape.
                tapeEnded.add(call.id);
                taped.remove(call.id);
                release(call);
            }
        }
    }

    // ---- Requests from Telegram -------------------------------------------------------------

    public synchronized String buy(Command.Buy cmd, String rawMessage, Instant sentAt) {
        return accept(cmd, rawMessage, sentAt).message();
    }

    /** A call that was taken, for the account or as watch only: its ID and the reply. */
    public record Accepted(UUID callId, boolean watchOnly, String message) {}

    /**
     * The channel's score uses only calls recorded live from this day (owner, 30 Dec 2026). Older history may be
     * incomplete and is shown separately.
     */
    public static final LocalDate CHANNEL_LIVE_FROM = LocalDate.of(2026, 12, 28);

    private ExitRule nextRule;
    private LocalDate nextRuleFrom;

    /**
     * The account's exit rule changes to rule from this trading day (owner, 30 Dec 2026: SAFE_LOCK after the replay is
     * approved). Null from: no change. Calls taken before the day keep the rule they were bought with.
     */
    public synchronized void setMainRuleFrom(ExitRule rule, LocalDate from) {
        nextRule = rule;
        nextRuleFrom = from;
    }

    /** The account's exit rule today. */
    public synchronized ExitRule mainRule() {
        return nextRule != null && nextRuleFrom != null && !today().isBefore(nextRuleFrom) ? nextRule : settings.mainRule();
    }

    /** The engine's clock, for the time a channel post was deleted. */
    public Instant clockNow() {
        return clock.instant();
    }

    /**
     * The channel deleted the post of a call. Not bought yet: cancelled. Bought: the trade and its stop are kept. Either
     * way the call is kept and marked with the time. Returns what was done.
     */
    public synchronized String onChannelDelete(UUID id) {
        TradeCall call = calls.stream().filter(c -> c.id.equals(id)).findFirst().orElse(null);
        if (call == null) {
            return "an older call that is no longer followed; recorded";
        }
        if (call.deletedAt == null) {
            call.deletedAt = clock.instant();
        }
        String name = call.contract != null ? call.contract.fullName() : call.symbol;
        String done;
        if (call.status == TradeCall.Status.WAITING) {
            cancel(call, "deleted by the channel before it was bought");
            done = name + " was not bought yet, so it was cancelled";
        } else if (call.status == TradeCall.Status.OPEN) {
            done = name + " is bought: the trade and its stop loss are kept";
        } else if (call.boughtAt != null || !call.positions.isEmpty()) {
            done = name + " was already closed; its result is kept";
        } else {
            done = name + " was never bought";
        }
        store.save(call);
        return done;
    }

    /** The same option called again while its trade is open: never bought again. callId is the open call. */
    public static final class Repeat extends CallPilotException {
        public final UUID callId;

        Repeat(UUID callId, String message) {
            super(message);
            this.callId = callId;
        }
    }

    /**
     * The same option called again on the same day (owner, 30 Dec 2026). Not bought yet: the new call replaces the
     * old one. Bought and still open: never buy more (throws {@link Repeat}). Already closed: one second try per option
     * per day, marked as a repeat so the channel's score counts the option once. Returns the first call of a second
     * try, or null.
     */
    private TradeCall repeatCheck(String symbol) {
        List<TradeCall> same = calls.stream().filter(c -> c.tradeDate.equals(today()) && symbol.equals(c.symbol)).toList();
        for (TradeCall c : same) {
            if (c.status == TradeCall.Status.OPEN) {
                throw new Repeat(c.id, "already bought and still open, so it is not bought again. The trade keeps its stop loss.");
            }
        }
        for (TradeCall c : same) {
            if (c.status == TradeCall.Status.WAITING) {
                cancel(c, "replaced by a newer call for the same option");
            }
        }
        List<TradeCall> tried = same.stream().filter(c -> c.status == TradeCall.Status.CLOSED && c.boughtAt != null).toList();
        if (tried.size() >= 2) {
            throw new CallPilotException("already tried twice today: one second try per option per day");
        }
        return tried.isEmpty() ? null : tried.get(0);
    }

    /** Like buy, but also returns the new call's ID. Refusals throw CallPilotException with the reason. */
    public synchronized Accepted accept(Command.Buy cmd, String rawMessage, Instant sentAt) {
        return accept(cmd, rawMessage, sentAt, false);
    }

    /** A call from the channel: like accept, with the rules for the same option called again (see repeatCheck). */
    public synchronized Accepted acceptChannel(Command.Buy cmd, String rawMessage, Instant sentAt) {
        return accept(cmd, rawMessage, sentAt, true);
    }

    private Accepted accept(Command.Buy cmd, String rawMessage, Instant sentAt, boolean channel) {
        Draft d = draft(cmd, sentAt);
        if (!d.problems().isEmpty()) {
            throw new CallPilotException(d.problems().get(0));
        }
        boolean waitingBefore = calls.stream().anyMatch(c -> c.status == TradeCall.Status.WAITING);
        TradeCall firstTry = channel ? repeatCheck(d.symbol()) : null;
        if (channel && waitingBefore) {
            // A replaced call no longer blocks this one.
            d = draft(cmd, sentAt);
            if (!d.problems().isEmpty()) {
                throw new CallPilotException(d.problems().get(0));
            }
        }
        boolean watch = !d.skips().isEmpty();
        TradeCall call = new TradeCall();
        call.id = UUID.randomUUID();
        call.tradeDate = today();
        call.symbol = d.symbol();
        call.contract = d.contract();
        call.stock = d.stock();
        call.entry = cmd.entry();
        call.entryAbove = cmd.above();
        call.entryHigh = cmd.entryHigh();
        call.stopLoss = cmd.stopLoss();
        call.target = cmd.target();
        call.targets = new ArrayList<>(cmd.targets());
        call.tag = cmd.tag();
        call.rule = cmd.rule() != null ? cmd.rule() : mainRule();
        call.trail = cmd.trail() != null ? cmd.trail() : cmd.entry().subtract(cmd.stopLoss());
        call.reason = cmd.reason();
        call.rawMessage = rawMessage;
        call.riskBudget = d.risk();
        call.watchOnly = watch;
        call.planQty = watch ? null : d.quantity();
        call.maxBuy = watch ? null : d.maxBuy();
        call.watchReason = watch ? d.skips().get(0) : null;
        call.status = TradeCall.Status.WAITING;
        call.createdAt = clock.instant();
        call.postedAt = sentAt;
        call.repeatOf = firstTry == null ? null : firstTry.id;
        if (call.contract != null) {
            call.daysToExpiry = (int) java.time.temporal.ChronoUnit.DAYS.between(call.tradeDate, call.contract.expiry());
            Instant at = sentAt != null ? sentAt : call.createdAt;
            call.indexAtCall = indexes.levelAt(call.contract.underlying(), at).orElse(null);
            call.indexMove15m = indexes.move(call.contract.underlying(), at, Duration.ofMinutes(15)).orElse(null);
        }
        store.save(call);
        calls.add(call);
        prices.watch(call.instrument(), call.entry);

        // Try to fill now instead of waiting for the next price update. A live feed has no price yet for a contract
        // it has just subscribed to, so the call waits for its first live price.
        prices.entryPrice(call.symbol).ifPresent(p -> tryFill(call, p));
        String head = watch ? "WATCH ONLY, not traded: " + call.watchReason + "\n" : "";
        if (call.status == TradeCall.Status.CANCELLED) {
            return new Accepted(call.id, watch, head + d.name() + " was not bought: " + call.note + ".");
        }
        if (call.status == TradeCall.Status.OPEN) {
            return new Accepted(call.id, watch, watch ? head + "Following 1 lot from " + rupees(call.main().buyPrice) + "."
                    : settings.fitLots() ? "Accepted: " + quantityText(call, call.main().quantity) + "." : "Accepted.");
        }
        BigDecimal[] window = buyWindow(call);
        String size = watch || !settings.fitLots() ? "" : ": " + quantityText(call, quantityOf(call)) + ",";
        return new Accepted(call.id, watch, head + (watch ? "Waiting" : "Accepted" + size + (size.isEmpty() ? ". Waiting" : " waiting")) + " for " + d.name()
                + " to trade from " + rupees(window[0]) + " to " + rupees(window[1])
                + (call.maxBuy != null ? " (highest buy price lowered so 1 lot fits)" : "")
                + " (up to " + settings.entryExpiryMinutes() + " minutes).");
    }

    /** Where this call may be bought: its entry window, with the top lowered to maxBuy when that was needed. */
    private BigDecimal[] buyWindow(TradeCall call) {
        BigDecimal[] w = entryWindow(call.isOption(), call.entry, call.entryHigh, call.entryAbove);
        if (call.maxBuy != null && call.maxBuy.compareTo(w[1]) < 0) {
            w[1] = call.maxBuy;
        }
        return w;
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

    /**
     * Everything a BUY would use. problems refuse the call; skips make it watch only (with 1 lot); both in the order
     * they are checked. risk and cost are counted at the top of the entry.
     */
    private record Draft(Contract contract, Stock stock, String symbol, String name, int quantity, BigDecimal top,
                         BigDecimal risk, BigDecimal cost, BigDecimal budget, BigDecimal purseLeft,
                         String contractProblem, List<String> problems, List<String> skips, BigDecimal maxBuy) {}

    private static final BigDecimal TICK = new BigDecimal("0.05");

    private Draft draft(Command.Buy cmd, Instant sentAt) {
        List<String> problems = new ArrayList<>();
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
        if (cmd.option() != null && contract == null) {
            return new Draft(null, null, symbol, name, 0, null, null, null, null, null, contractProblem, problems, List.of(),
                    null);
        }
        if (contract != null && contract.expiry().equals(today()) && !now().toLocalTime().isBefore(settings.lastEntry())) {
            problems.add(name + " expires today, and new trades on it stop at " + settings.lastEntry() + ".");
        }

        int lot = contract == null ? 1 : contract.lotSize();
        BigDecimal top = entryWindow(contract != null, cmd.entry(), cmd.entryHigh(), cmd.above())[1];
        // A range "170 - 180" and "160 ++" / ABOVE may fill anywhere up to the top, so their risk is counted from it.
        // A plain entry keeps its risk from the entry itself.
        BigDecimal riskFrom = cmd.entryHigh() != null || cmd.above() ? top : cmd.entry();
        BigDecimal riskPerUnit = riskFrom.subtract(cmd.stopLoss());
        List<String> skips = new ArrayList<>();
        if (cmd.tag() == Tag.BTST) {
            skips.add("BTST calls are never traded.");
        } else if (!settings.tradeTags().contains(cmd.tag())) {
            skips.add(cmd.tag() + " calls are not traded (trade-tags).");
        }
        if (contract == null && !settings.tradeStocks()) {
            skips.add("Stock calls are not traded: the account trades option lots only.");
        }
        if (stopped) {
            skips.add("New trades are blocked by STOP ALL. Send RESUME to allow them.");
        }
        if (paused && settings.floorStops()) {
            skips.add("The account total fell to the floor of " + rupees(settings.floor()) + ". Send RESUME to trade again.");
        }
        List<TradeCall> active = accountCalls().filter(TradeCall::isLive).toList();
        if (settings.maxOpenTrades() > 0 && active.size() >= settings.maxOpenTrades()) {
            skips.add("Only " + settings.maxOpenTrades() + (settings.maxOpenTrades() == 1 ? " trade" : " trades")
                    + " at a time. Still active: " + active.stream().map(TradeCall::name).collect(Collectors.joining(", ")) + ".");
        }
        long used = todaysAccount().filter(c -> c.status != TradeCall.Status.CANCELLED).count();
        if (settings.maxTradesPerDay() > 0 && used >= settings.maxTradesPerDay()) {
            skips.add("Daily limit of " + settings.maxTradesPerDay() + " trades reached.");
        }
        int qty = settings.lotsPerTrade() * lot;
        BigDecimal budget = settings.maxDailyLoss().signum() == 0 ? settings.maxRiskPerTrade()
                : settings.maxRiskPerTrade().min(remainingLossLimit());
        BigDecimal purseLeft = purseLeft(null);
        BigDecimal fullTop = top;
        BigDecimal fullRiskPerUnit = riskPerUnit;
        BigDecimal maxBuy = null;
        boolean fitSkipped = false;
        if (settings.fitLots()) {
            // The most lots that fit both the purse and the risk limit, at least 1. If 1 lot does not fit at the top
            // of the entry, the highest buy price is lowered until it does; skipped only if the bottom does not fit.
            BigDecimal lotBd = BigDecimal.valueOf(lot);
            boolean fromTop = cmd.entryHigh() != null || cmd.above();
            BigDecimal byRisk = cmd.stopLoss().add(budget.divide(lotBd, 2, RoundingMode.DOWN));
            BigDecimal cap = top;
            if (fromTop || cmd.entry().compareTo(byRisk) > 0) {
                cap = cap.min(byRisk);
            }
            cap = cap.min(purseLeft.max(BigDecimal.ZERO).divide(lotBd, 2, RoundingMode.DOWN));
            cap = cap.divide(TICK, 0, RoundingMode.DOWN).multiply(TICK).setScale(2, RoundingMode.UNNECESSARY);
            BigDecimal bottom = entryWindow(contract != null, cmd.entry(), cmd.entryHigh(), cmd.above())[0];
            if (cap.compareTo(bottom) < 0 || cap.compareTo(cmd.stopLoss()) <= 0) {
                fitSkipped = true;
                BigDecimal riskAtBottom = (fromTop ? bottom : cmd.entry().min(bottom)).subtract(cmd.stopLoss()).multiply(lotBd);
                skips.add("Even at the bottom of the entry (" + rupees(bottom) + ") 1 lot of " + name + " does not fit: it risks "
                        + rupees(riskAtBottom) + " (limit " + rupees(budget) + ") and costs " + rupees(bottom.multiply(lotBd))
                        + " (the purse has " + rupees(purseLeft.max(BigDecimal.ZERO)) + ").");
            } else {
                riskFrom = fromTop ? cap : cmd.entry().min(cap);
                riskPerUnit = riskFrom.subtract(cmd.stopLoss());
                BigDecimal riskPerLot = riskPerUnit.multiply(lotBd);
                int byRiskLots = riskPerLot.signum() <= 0 ? Integer.MAX_VALUE
                        : budget.divide(riskPerLot, 0, RoundingMode.DOWN).intValue();
                int byPurseLots = purseLeft.divide(cap.multiply(lotBd), 0, RoundingMode.DOWN).intValue();
                qty = Math.max(1, Math.min(byRiskLots, byPurseLots)) * lot;
                if (cap.compareTo(top) < 0) {
                    maxBuy = cap;
                }
                top = cap;
            }
        }
        BigDecimal risk = riskPerUnit.multiply(BigDecimal.valueOf(qty));
        BigDecimal cost = top.multiply(BigDecimal.valueOf(qty));
        String what = sizeText(contract != null, qty, lot);
        if (fitSkipped) {
            // already explained
        } else if (risk.compareTo(budget) > 0) {
            skips.add(capitalise(what) + " of " + name + " risks " + rupees(risk) + " (from " + rupees(riskFrom)
                    + " to the stop loss " + rupees(cmd.stopLoss()) + "). Limit: " + rupees(settings.maxRiskPerTrade())
                    + " per trade" + (budget.compareTo(settings.maxRiskPerTrade()) < 0
                    ? ", " + rupees(budget.max(BigDecimal.ZERO)) + " left of today's loss limit" : "") + ".");
        }
        if (!fitSkipped && cost.compareTo(purseLeft) > 0) {
            skips.add(capitalise(what) + " of " + name + " costs " + rupees(cost) + " at " + rupees(top) + ". The purse has "
                    + rupees(purseLeft.max(BigDecimal.ZERO)) + ".");
        }
        // One account trade per contract, and one watch-only copy of it. A watched call never blocks the account.
        boolean watch = !skips.isEmpty();
        if (calls.stream().anyMatch(c -> c.symbol.equals(symbol) && c.isLive() && c.watchOnly == watch)) {
            problems.add("There is already an active " + (watch ? "watch-only call" : "trade") + " in " + name + ".");
        }
        if (watch) {
            // Watch only: what 1 lot would make, over the whole entry.
            qty = lot;
            top = fullTop;
            maxBuy = null;
            risk = fullRiskPerUnit.multiply(BigDecimal.valueOf(qty));
            cost = top.multiply(BigDecimal.valueOf(qty));
        }
        return new Draft(contract, stock, symbol, name, qty, top, risk, cost, budget, purseLeft, contractProblem, problems,
                skips, maxBuy);
    }

    private static String sizeText(boolean option, int qty, int lot) {
        if (!option) {
            return qty == 1 ? "1 share" : qty + " shares";
        }
        int lots = qty / lot;
        return lots + (lots == 1 ? " lot" : " lots") + " (" + qty + ")";
    }

    private static String capitalise(String s) {
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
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
                TradeCall call = requireAny(c.symbol());
                if (!prices.simulated()) {
                    return "Nothing: PRICE only works with simulated prices, and live prices are on.";
                }
                return "Set the simulated " + (call.isOption() ? "premium" : "price") + " of " + call.name() + " to "
                        + rupees(c.price()) + ", then check entry and exits.";
            } else if (command instanceof Command.StopAll) {
                long open = accountCalls().filter(c -> c.status == TradeCall.Status.OPEN).count();
                long waiting = accountCalls().filter(c -> c.status == TradeCall.Status.WAITING).count();
                return "Sell " + open + " open and cancel " + waiting + " waiting trades, then block new trades until RESUME.";
            } else if (command instanceof Command.Resume) {
                return "Allow new trades again (clears STOP ALL and the floor stop).";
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
            BigDecimal[] window = entryWindow(o != null, cmd.entry(), cmd.entryHigh(), cmd.above());
            int lot = d.contract() == null ? 1 : d.contract().lotSize();
            b.append("\n  buy when the ").append(o == null ? "price" : "premium").append(" is from ")
                    .append(rupees(window[0])).append(" to ").append(rupees(window[1]))
                    .append(", within ").append(settings.entryExpiryMinutes()).append(" minutes; not at or below the stop loss");
            b.append("\n  size: ").append(sizeText(o != null, d.quantity(), lot)).append(", cost up to ").append(rupees(d.cost()))
                    .append(", risk ").append(rupees(d.risk())).append(" to the stop loss, before charges")
                    .append(" (limit ").append(rupees(settings.maxRiskPerTrade())).append(" per trade, ")
                    .append(rupees(d.budget().max(BigDecimal.ZERO))).append(" usable now; purse ")
                    .append(rupees(d.purseLeft().max(BigDecimal.ZERO))).append(")");
            ExitRule rule = cmd.rule() != null ? cmd.rule() : mainRule();
            b.append("\n  exit: ").append(rule.label);
        }
        if (!d.problems().isEmpty()) {
            b.append("\n  WILL BE REFUSED: ").append(String.join(" / ", d.problems()));
        } else if (!d.skips().isEmpty()) {
            b.append("\n  WATCH ONLY (1 lot, not part of the account): ").append(String.join(" / ", d.skips()));
        } else {
            b.append("\n  decision: BUY for account ").append(settings.accountName()).append("; checks: all pass now");
        }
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
            List<TradeCall> open = accountCalls().filter(c -> c.status == TradeCall.Status.OPEN).toList();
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
        store.save(call);
        return call.name() + " stop loss is now " + rupees(price) + ".";
    }

    /** Sells the account's trades and blocks new ones. Watch-only calls are not holdings and keep being followed. */
    public synchronized String stopAll() {
        stopped = true;
        store.setStopped(true);
        int sold = 0, cancelled = 0;
        List<String> failed = new ArrayList<>();
        for (TradeCall call : accountCalls().toList()) {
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
        paused = false;
        store.setStopped(false);
        store.setPaused(false);
        return "New trades are allowed again. The daily limits still apply. Account total: " + rupees(total()) + ".";
    }

    public synchronized String setPrice(String ref, BigDecimal price) {
        TradeCall call = requireAny(ref);
        prices.setPrice(call.symbol, price);
        onPrices();
        return call.name() + " simulated " + (call.isOption() ? "premium" : "price") + " is now " + rupees(price) + ".";
    }

    public synchronized String status() {
        Snapshot s = snapshot();
        StringBuilder b = new StringBuilder(s.stopped() ? "STOPPED: new trades are blocked\n" : "");
        if (s.account().paused()) {
            b.append("PAUSED: the account total fell to the floor. Send RESUME to trade again.\n");
        }
        Account a = s.account();
        b.append("PAPER TRADING").append(s.simulatedPrices() ? " with SIMULATED prices" : " with LIVE Angel One prices").append('\n')
                .append("Account ").append(a.name()).append(": total ").append(rupees(a.total())).append(", purse ")
                .append(rupees(a.purse())).append(a.setAside().signum() > 0 ? ", set aside " + rupees(a.setAside()) : "")
                .append("\nToday after charges: ").append(rupees(s.realisedToday()))
                .append("\nTrades: ").append(s.tradesToday()).append(s.maxTrades() > 0 ? " of " + s.maxTrades() : "")
                .append("\nRisk left today: ").append(s.riskLeft() == null ? "no daily loss limit" : rupees(s.riskLeft()));
        long watching = s.calls().stream().filter(c -> c.watchOnly && c.isLive()).count();
        for (TradeCall c : s.calls()) {
            if (c.watchOnly) {
                continue;
            }
            if (c.status == TradeCall.Status.WAITING) {
                b.append('\n').append(c.name()).append(": waiting for ").append(rupees(c.entry));
            } else if (c.status == TradeCall.Status.OPEN) {
                Position m = c.main();
                b.append('\n').append(c.name()).append(": ").append(quantityText(c, m.openQuantity)).append(" at ").append(rupees(m.buyPrice))
                        .append(", now ").append(rupees(c.lastPrice)).append(", SL ").append(rupees(m.stop));
            }
        }
        if (watching > 0) {
            b.append("\nWatching (not traded): ").append(watching);
        }
        for (String line : extraStatus.get()) {
            b.append('\n').append(line);
        }
        return b.toString();
    }

    public synchronized String symbolOf(UUID callId) {
        return calls.stream().filter(c -> c.id.equals(callId) && c.isLive()).map(c -> c.symbol).findFirst()
                .orElseThrow(() -> new CallPilotException("That trade is already closed."));
    }

    /**
     * Names of the account's waiting or open trades and their IDs: the stock symbol, or the underlying (such as
     * SENSEX) of an option.
     */
    public synchronized Map<String, UUID> liveCalls() {
        Map<String, UUID> names = new LinkedHashMap<>();
        accountCalls().filter(TradeCall::isLive).forEach(c -> names.put(c.isOption() ? c.contract.underlying() : c.symbol, c.id));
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

    /** Checks every active call, the account's and the watch-only ones, against the latest prices. */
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
                    cancel(call, expiring ? "the contract expires today" : "price did not come into the entry range in time");
                    tell(call, call.name() + " was not bought: " + call.note + ".", null);
                    continue;
                }
            }
            // A new buy needs a recent trade; a sale may use the best bid of a quiet contract.
            Optional<BigDecimal> latest = call.status == TradeCall.Status.WAITING
                    ? prices.entryPrice(call.symbol) : prices.exitPrice(call.symbol);
            if (latest.isEmpty()) {
                if (expiredForGood(call)) {
                    closeWithoutPrice(call);
                } else if (mustClose && !call.watchOnly && warnedNoPrice.add(call.id)) {
                    notifier.send("WARNING: " + call.name() + " should be closed now, but there is no price for it.", null);
                } else if (call.status == TradeCall.Status.OPEN && !call.watchOnly && isMarketOpen()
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
                    tell(call, call.name() + " was not bought: " + call.note + ".", null);
                }
            } else if (mustClose) {
                closePositions(call, price, expiring ? "Expiry day square-off" : "Square-off time");
            } else if (isMarketOpen() || !settings.enforceMarketHours()) {
                applyPrice(call, price);
                if (call.notActiveAt != null && call.main() != null && call.main().isOpen()) {
                    sellOnNotActive(call, price);
                }
            }
            if (!mustClose && (isMarketOpen() || !settings.enforceMarketHours())) {
                entryTests(call, price);
            }
            release(call);
        }
        recordTape();
        finishPostChecks();
        calls.removeIf(c -> !c.needsPrices() && c.tradeDate.isBefore(today()));
        saveChangedPrices();
    }

    static final Duration ACTIVE_TEST_WINDOW = Duration.ofMinutes(30);

    /**
     * The entry tests (1 lot, the channel's stop, sell all at target 1, live prices only). ENTRY_ACTIVE buys only after
     * the channel's ACTIVE, within 30 minutes of it, at a price inside the entry. ENTRY_CROSS buys when the price
     * rises from below the entry to the entry or higher, up to the top of the entry, within the call's entry time.
     * A cancelled call stops the tests that have not bought yet.
     */
    private void entryTests(TradeCall call, BigDecimal price) {
        if (call.status == TradeCall.Status.CANCELLED || !call.tradeDate.equals(today())) {
            return;
        }
        boolean changed = false;
        if (call.status == TradeCall.Status.WAITING) {
            // Not managed by applyPrice until the call is bought.
            for (Position p : call.positions) {
                if (p.rule.entryTest && p.isOpen()) {
                    int before = p.openQuantity;
                    BigDecimal stopBefore = p.stop;
                    String event = p.onPrice(price, clock.instant());
                    changed |= event != null || p.openQuantity != before || p.stop.compareTo(stopBefore) != 0;
                }
            }
        }
        Instant now = clock.instant();
        BigDecimal[] w = entryWindow(call.isOption(), call.entry, call.entryHigh, call.entryAbove);
        boolean belowT1 = price.compareTo(call.target) < 0 && price.compareTo(call.stopLoss) > 0;
        if (!hasTest(call, ExitRule.ENTRY_ACTIVE) && call.activeAt != null
                && !now.isAfter(call.activeAt.plus(ACTIVE_TEST_WINDOW)) && belowT1
                && price.compareTo(w[0]) >= 0 && price.compareTo(w[1]) <= 0) {
            openTest(call, ExitRule.ENTRY_ACTIVE, price);
            changed = true;
        }
        if (!hasTest(call, ExitRule.ENTRY_CROSS)
                && Duration.between(call.createdAt, now).toMinutes() < settings.entryExpiryMinutes()) {
            if (price.compareTo(call.entry) < 0) {
                changed |= !call.crossBelow;
                call.crossBelow = true;
            } else if (call.crossBelow && belowT1 && price.compareTo(w[1]) <= 0) {
                openTest(call, ExitRule.ENTRY_CROSS, price);
                changed = true;
            }
        }
        if (changed) {
            unsaved.remove(call);
            store.save(call);
        }
    }

    private static boolean hasTest(TradeCall call, ExitRule rule) {
        return call.positions.stream().anyMatch(p -> !p.main && p.rule == rule);
    }

    private void openTest(TradeCall call, ExitRule rule, BigDecimal price) {
        List<BigDecimal> targets = call.targets == null || call.targets.isEmpty() ? List.of(call.target) : call.targets;
        call.positions.add(Position.open(false, rule, call.lotSize(), price, call.stopLoss, targets, call.trail,
                call.lotSize(), call.chargeKind(), today()));
    }

    /** Telegram messages are only about the account's trades; watch-only calls are quiet. */
    private void tell(TradeCall call, String text, UUID buttonsFor) {
        if (!call.watchOnly) {
            notifier.send(text, buttonsFor);
        }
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
        tell(call, "PAPER SELL " + call.name() + " closed WITHOUT a valid price: it expired and no live price came."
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
        if (price.compareTo(call.target) >= 0) {
            cancel(call, "the price (" + rupees(price) + ") reached target 1 before it was bought");
            return;
        }
        BigDecimal[] window = buyWindow(call);
        if (price.compareTo(window[0]) < 0 || price.compareTo(window[1]) > 0) {
            return;
        }
        int qty = quantityOf(call);
        BigDecimal cost = price.multiply(BigDecimal.valueOf(qty));
        if (!call.watchOnly && cost.compareTo(purseLeft(call)) > 0) {
            cancel(call, quantityText(call, qty) + " costs " + rupees(cost) + " at " + rupees(price)
                    + ", more than the purse has left (" + rupees(purseLeft(call).max(BigDecimal.ZERO)) + ")");
            return;
        }
        LocalDate day = today();
        List<BigDecimal> targets = call.targets == null || call.targets.isEmpty() ? List.of(call.target) : call.targets;
        // SAFE_LOCK's own stop is closer than the channel's; the lots were still worked out from the channel's stop.
        BigDecimal ourStop = call.rule.startStop(price, call.stopLoss, targets.get(0));
        call.positions.add(Position.open(true, call.rule, qty, price, ourStop, targets, call.trail,
                call.lotSize(), call.chargeKind(), day));
        // The same trade under every exit rule, 1 lot each, to compare them on exactly the same calls. The entry tests
        // are bought by their own entry rules (entryTests).
        for (ExitRule rule : ExitRule.values()) {
            if (rule.entryTest) {
                continue;
            }
            call.positions.add(Position.open(false, rule, settings.fitLots() ? call.lotSize() : qty, price,
                    rule.startStop(price, call.stopLoss, targets.get(0)), targets, call.trail,
                    call.lotSize(), call.chargeKind(), day));
        }
        call.status = TradeCall.Status.OPEN;
        call.boughtAt = clock.instant();
        call.riskToSl = price.subtract(call.stopLoss).multiply(BigDecimal.valueOf(qty));
        call.rewardToT1 = targets.get(0).subtract(price).multiply(BigDecimal.valueOf(qty));
        if (call.postedAt != null) {
            call.minutesToEntry = BigDecimal.valueOf(Duration.between(call.postedAt, call.boughtAt).toMillis())
                    .divide(BigDecimal.valueOf(60_000), 2, RoundingMode.HALF_UP);
        }
        call.highAfterBuy = price;
        call.lowAfterBuy = price;
        store.save(call);
        tapeRecord(call, price);
        String what = call.isOption()
                ? quantityText(call, qty) + " " + call.contract.label() + " at " + rupees(price) + " premium"
                        + "\nExpiry " + call.contract.expiryText() + " · " + call.contract.exchange()
                        + " · lot size " + call.lotSize()
                : qty + " " + call.symbol + " at " + rupees(price);
        tell(call, "PAPER BUY " + what + (call.tag == Tag.RISKY ? " (RISKY)" : "")
                + (ourStop.compareTo(call.stopLoss) != 0 ? "\nOur stop " + rupees(ourStop) + " (channel's stop " + rupees(call.stopLoss) + ")"
                        : "\nStop loss " + rupees(call.stopLoss)) + (targets.size() > 1 ? ", targets " : ", target ")
                + targets.stream().map(TradingEngine::rupees).collect(Collectors.joining(" / "))
                + "\nExit: " + call.rule.label
                + "\nAt risk: " + rupees(call.main().openRisk()) + " before charges", call.id);
    }

    /** The planned quantity (or lotsPerTrade lots) for the account; 1 lot for a watch-only call. A stock's lot is 1 share. */
    private int quantityOf(TradeCall call) {
        if (call.watchOnly) {
            return call.lotSize();
        }
        return call.planQty != null ? call.planQty : settings.lotsPerTrade() * call.lotSize();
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
        if (call.highAfterBuy != null) {
            call.highAfterBuy = call.highAfterBuy.max(price);
            call.lowAfterBuy = call.lowAfterBuy.min(price);
        }
        boolean changed = false;
        for (Position p : call.positions) {
            int before = p.openQuantity;
            BigDecimal stopBefore = p.stop;
            String event = p.onPrice(price, clock.instant());
            // Sales and every raised stop (main and comparison) are saved at once, with the highest price, so a
            // restart cannot lose them.
            changed |= event != null || p.openQuantity != before || p.stop.compareTo(stopBefore) != 0;
            if (p.main && event != null) {
                if (p.isOpen()) {
                    int sold = before - p.openQuantity;
                    tell(call, call.name() + ": " + event + (sold > 0 ? ". Sold " + quantityText(call, sold) : "")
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

    /** Closes the main trade. The comparison rules carry on by themselves, on live prices only. */
    private void closeByHand(TradeCall call, String reason) {
        BigDecimal price = requirePrice(call);
        call.lastPrice = price;
        for (Position p : call.positions) {
            if (p.isOpen() && p.main) {
                p.sell(p.openQuantity, price, reason, clock.instant());
            }
        }
        mainClosed(call, reason);
        store.save(call);
        release(call);
    }

    private void mainClosed(TradeCall call, String why) {
        call.status = TradeCall.Status.CLOSED;
        if (call.watchOnly) {
            return;
        }
        Position m = call.main();
        notifier.send("PAPER SELL " + call.name() + " at " + rupees(m.lastSellPrice != null ? m.lastSellPrice : call.lastPrice)
                + "\n" + why + "\nResult after charges: " + rupees(m.net())
                + "\nToday: " + rupees(realisedToday()) + " · account total " + rupees(total()), null);
        checkFloor();
    }

    /**
     * At the floor: with floorStops, new trades stop until RESUME; without it, a Telegram warning once, repeated only
     * after the total has been above the floor again. Checked when a trade closes.
     */
    private void checkFloor() {
        BigDecimal total = total();
        if (!settings.floorStops()) {
            if (total.compareTo(settings.floor()) > 0) {
                floorWarned = false;
            } else if (!floorWarned) {
                floorWarned = true;
                notifier.send("WARNING: the account total " + rupees(total) + " is at or below " + rupees(settings.floor())
                        + ". Paper trading carries on (this is a warning, not a stop).", null);
            }
            return;
        }
        if (!paused && total.compareTo(settings.floor()) <= 0) {
            paused = true;
            store.setPaused(true);
            notifier.send("STOPPED: the account total " + rupees(total) + " fell to the floor of " + rupees(settings.floor())
                    + ". No new trades until you send RESUME. Calls are still followed as watch only.", null);
        }
    }

    private void cancel(TradeCall call, String note) {
        call.status = TradeCall.Status.CANCELLED;
        call.note = note;
        unsaved.remove(call);
        store.save(call);
        release(call);
    }

    private void release(TradeCall call) {
        if (calls.stream().noneMatch(c -> c.symbol.equals(call.symbol) && (c.needsPrices() || taping(c)))
                && postChecks.stream().noneMatch(c -> c.symbol().equals(call.symbol))) {
            prices.unwatch(call.symbol);
        }
    }

    // ---- Account and limits -----------------------------------------------------------------

    private java.util.stream.Stream<TradeCall> accountCalls() {
        return calls.stream().filter(c -> !c.watchOnly);
    }

    private java.util.stream.Stream<TradeCall> todaysAccount() {
        LocalDate today = today();
        return accountCalls().filter(c -> c.tradeDate.equals(today));
    }

    /** Today's realised result of the account: closed trades after charges, without UNRELIABLE ones. */
    private BigDecimal realisedToday() {
        return todaysAccount().filter(c -> !c.unreliable && c.status == TradeCall.Status.CLOSED).map(TradeCall::main)
                .filter(p -> p != null).map(Position::net).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Losses of today's UNRELIABLE trades. Not a result, but still counted against the daily loss limit. */
    private BigDecimal unreliableLossToday() {
        return todaysAccount().filter(c -> c.unreliable).map(TradeCall::main).filter(p -> p != null).map(Position::net)
                .filter(n -> n.signum() < 0).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The daily limit minus today's losses minus everything that open and waiting trades could still lose. */
    private BigDecimal remainingLossLimit() {
        BigDecimal atRisk = accountCalls().filter(TradeCall::isLive)
                .map(c -> c.status == TradeCall.Status.WAITING ? c.riskBudget : c.main().openRisk())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return settings.maxDailyLoss().add(realisedToday()).add(unreliableLossToday()).subtract(atRisk);
    }

    private BigDecimal pastResult() {
        LocalDate today = today();
        if (!today.equals(pastResultDay)) {
            pastResult = store.accountResultBefore(today);
            pastResultDay = today;
        }
        return pastResult;
    }

    /** capital + every realised result of the account after charges. */
    private BigDecimal total() {
        return settings.capital().add(pastResult()).add(realisedToday());
    }

    /** What the account may trade with: the capital, or less after losses. Profits above the capital are set aside. */
    private BigDecimal purse() {
        return settings.capital().min(total());
    }

    /** The purse minus what the account's other open and waiting trades use. */
    private BigDecimal purseLeft(TradeCall except) {
        BigDecimal inUse = accountCalls().filter(c -> c != except && c.isLive()).map(this::capitalOf)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return purse().subtract(inUse);
    }

    /** Bought trades count at their buy cost, waiting trades at the top of their entry. */
    private BigDecimal capitalOf(TradeCall c) {
        if (c.status == TradeCall.Status.OPEN) {
            Position m = c.main();
            return m.buyPrice.multiply(BigDecimal.valueOf(m.openQuantity));
        }
        BigDecimal top = buyWindow(c)[1];
        return top.multiply(BigDecimal.valueOf(quantityOf(c)));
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

    /**
     * Finds the one active account trade a message means: a stock symbol, an option underlying such as SENSEX, or
     * "SENSEX 82000 CE". When more than one trade matches, nothing is guessed. Watch-only calls are not trades.
     */
    private TradeCall requireLive(String ref) {
        return find(ref, accountCalls().filter(TradeCall::isLive).toList());
    }

    /** Like requireLive, but watch-only calls count too (PRICE, for simulated prices). */
    private TradeCall requireAny(String ref) {
        return find(ref, calls.stream().filter(TradeCall::isLive).toList());
    }

    private static TradeCall find(String ref, List<TradeCall> live) {
        String r = ref.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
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

    /** The account: total = capital + realised results; purse = min(capital, total); setAside = what is above the capital. */
    public record Account(String name, BigDecimal capital, BigDecimal total, BigDecimal purse, BigDecimal setAside,
                          BigDecimal floor, boolean paused, boolean floorStops) {}

    /**
     * accountRules: each exit rule on the account's calls; accountByTag: the main rule on NORMAL and on RISKY account
     * calls; channelRules: each exit rule on every call followed, the account's and the watch-only ones (1 lot each).
     */
    public record Snapshot(boolean stopped, boolean simulatedPrices, BigDecimal realisedToday, BigDecimal riskLeft,
                           long tradesToday, int maxTrades, List<TradeCall> calls, Account account,
                           List<RuleReport.Stats> accountRules, Map<Tag, RuleReport.Stats> accountByTag,
                           List<RuleReport.Stats> channelRules) {}

    public synchronized Snapshot snapshot() {
        List<Store.RuleResult> results = store.ruleResults();
        List<RuleReport.Stats> accountRules = RuleReport.of(results, r -> !r.watchOnly());
        Map<Tag, RuleReport.Stats> byTag = new LinkedHashMap<>();
        for (Tag tag : List.of(Tag.NORMAL, Tag.RISKY)) {
            byTag.put(tag, RuleReport.stats(mainRule(), results.stream()
                    .filter(r -> !r.watchOnly() && r.tag() == tag && r.rule() == mainRule()).toList()));
        }
        List<RuleReport.Stats> channelRules = RuleReport.of(results, r -> !r.repeat() && r.closedAt() != null
                && !LocalDate.ofInstant(r.closedAt(), clock.getZone()).isBefore(CHANNEL_LIVE_FROM));
        BigDecimal total = total();
        Account account = new Account(settings.accountName(), settings.capital(), total, purse(),
                total.subtract(settings.capital()).max(BigDecimal.ZERO), settings.floor(), paused && settings.floorStops(),
                settings.floorStops());
        List<TradeCall> newest = calls.stream().sorted(Comparator.comparing((TradeCall c) -> c.createdAt).reversed()).toList();
        return new Snapshot(stopped, prices.simulated(), realisedToday(),
                settings.maxDailyLoss().signum() == 0 ? null : remainingLossLimit().max(BigDecimal.ZERO),
                todaysAccount().filter(c -> c.status != TradeCall.Status.CANCELLED).count(), settings.maxTradesPerDay(),
                newest, account, accountRules, byTag, channelRules);
    }
}
