package com.callpilot.core;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Health checks (owner, 28 Dec 2026). Each check says what is wrong, or null when all is well. A problem that lasts
 * FAIL_AFTER during market hours is sent once on Telegram, and again when it is fixed. At READY_AT on each trading day
 * one message says "CallPilot is ready" or exactly what is not ready. When the prices check fails for FAIL_AFTER, or
 * the app was off for longer than that, open trades are marked UNRELIABLE (their trading is not changed).
 */
public class HealthMonitor {
    public static final Duration FAIL_AFTER = Duration.ofMinutes(2);
    public static final LocalTime READY_AT = LocalTime.of(9, 10);
    public static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);
    public static final String PRICES = "Prices";
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    /** problem() gives a sentence saying what is wrong, or null when the check passes. */
    public record Check(String name, Supplier<String> problem) {}

    /** What must survive a restart. */
    public interface State {
        LocalDate readyDay();

        void setReadyDay(LocalDate day);
    }

    private final Settings settings;
    private final Clock clock;
    private final Notifier notifier;
    private final List<Check> checks;
    private final State state;
    private final Consumer<String> markOpenUnreliable;
    private final Map<String, Instant> failingSince = new HashMap<>();
    private final Set<String> warned = new HashSet<>();
    private boolean pricesDownMarked;

    public HealthMonitor(Settings settings, Clock clock, Notifier notifier, List<Check> checks, State state,
                         Consumer<String> markOpenUnreliable) {
        this.settings = settings;
        this.clock = clock;
        this.notifier = notifier;
        this.checks = List.copyOf(checks);
        this.state = state;
        this.markOpenUnreliable = markOpenUnreliable;
    }

    /** At start: if the app was off for longer than FAIL_AFTER, trades that were open then are marked UNRELIABLE. */
    public synchronized void appStarted(Instant lastAlive) {
        Instant now = clock.instant();
        if (lastAlive != null && Duration.between(lastAlive, now).compareTo(FAIL_AFTER) > 0) {
            markOpenUnreliable.accept("the app was off from " + hm(lastAlive) + " to " + hm(now));
        }
    }

    /** Runs every few seconds. */
    public synchronized void check() {
        Instant now = clock.instant();
        LocalDateTime local = LocalDateTime.ofInstant(now, clock.getZone());
        boolean marketHours = isTradingDay(local.toLocalDate()) && !local.toLocalTime().isBefore(settings.marketOpen())
                && local.toLocalTime().isBefore(MARKET_CLOSE);
        for (Check c : checks) {
            String problem = problemOf(c);
            if (problem != null) {
                Instant since = failingSince.computeIfAbsent(c.name(), k -> now);
                boolean long_ = Duration.between(since, now).compareTo(FAIL_AFTER) >= 0;
                if (long_ && marketHours && warned.add(c.name())) {
                    notifier.send("WARNING: " + problem + " (since " + hm(since) + ")", null);
                }
                if (long_ && c.name().equals(PRICES) && !pricesDownMarked) {
                    pricesDownMarked = true;
                    markOpenUnreliable.accept("live prices were down from " + hm(since));
                }
            } else {
                failingSince.remove(c.name());
                if (c.name().equals(PRICES)) {
                    pricesDownMarked = false;
                }
                if (warned.remove(c.name())) {
                    notifier.send("OK again: " + c.name() + " is working again (" + hm(now) + ").", null);
                }
            }
        }
        LocalDate today = local.toLocalDate();
        if (isTradingDay(today) && !local.toLocalTime().isBefore(READY_AT) && local.toLocalTime().isBefore(MARKET_CLOSE)
                && !today.equals(state.readyDay())) {
            state.setReadyDay(today);
            notifier.send(readyMessage(), null);
        }
    }

    /** "CallPilot is ready" with what was checked, or exactly what is not ready. */
    public synchronized String readyMessage() {
        List<String> problems = new ArrayList<>();
        List<String> fine = new ArrayList<>();
        for (Check c : checks) {
            String p = problemOf(c);
            if (p == null) {
                fine.add(c.name());
            } else {
                problems.add(p);
            }
        }
        if (problems.isEmpty()) {
            return "CallPilot is ready. Checked: " + String.join(", ", fine) + ".";
        }
        return "CallPilot is NOT ready:\n- " + String.join("\n- ", problems);
    }

    /** One line per check, checked now, for the dashboard and STATUS. */
    public synchronized List<String> lines() {
        List<String> lines = new ArrayList<>();
        for (Check c : checks) {
            String problem = problemOf(c);
            Instant since = failingSince.get(c.name());
            lines.add(problem == null ? c.name() + ": OK"
                    : c.name() + ": PROBLEM" + (since == null ? "" : " since " + hm(since)) + " - " + problem);
        }
        return lines;
    }

    private static String problemOf(Check c) {
        try {
            return c.problem().get();
        } catch (RuntimeException e) {
            return c.name() + " could not be checked (" + e.getClass().getSimpleName() + ")";
        }
    }

    private boolean isTradingDay(LocalDate day) {
        DayOfWeek d = day.getDayOfWeek();
        return d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY && !settings.holidays().contains(day);
    }

    private String hm(Instant t) {
        return HM.format(t.atZone(clock.getZone()));
    }
}
