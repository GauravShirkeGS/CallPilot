package com.callpilot.core;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The option contracts and NSE stocks of one day's instrument file. Exact matches only, never the closest strike or
 * a similar name.
 */
public final class ContractList implements ContractBook {
    private final LocalDate date;
    private final Map<String, List<Contract>> byName;
    private final Map<String, Stock> stocks;
    private final int size;

    public ContractList(LocalDate date, Collection<Contract> contracts) {
        this(date, contracts, List.of());
    }

    public ContractList(LocalDate date, Collection<Contract> contracts, Collection<Stock> stocks) {
        this.date = date;
        this.byName = contracts.stream().collect(Collectors.groupingBy(Contract::underlying));
        this.stocks = stocks.stream().collect(Collectors.toMap(Stock::symbol, Function.identity(), (a, b) -> a));
        this.size = contracts.size();
    }

    public int stockCount() {
        return stocks.size();
    }

    @Override
    public Stock findStock(String symbol, LocalDate today) {
        Stock s = stocks.get(symbol.trim().toUpperCase(Locale.ROOT));
        if (s == null) {
            throw new CallPilotException(symbol + " is not an NSE stock in the EQ series in Angel One's instrument list");
        }
        return s;
    }

    /** The day the file was downloaded. */
    public LocalDate date() {
        return date;
    }

    public int size() {
        return size;
    }

    @Override
    public Contract find(Command.OptionSpec spec, LocalDate today) {
        List<Contract> sameName = byName.getOrDefault(spec.underlying(), List.of());
        if (sameName.isEmpty()) {
            throw new CallPilotException("there are no " + spec.underlying() + " options in Angel One's contract list");
        }
        List<Contract> exact = sameName.stream()
                .filter(c -> c.type() == spec.type() && c.strike().compareTo(spec.strike()) == 0
                        && !c.expiry().isBefore(today))
                .sorted(Comparator.comparing(Contract::expiry)).toList();
        if (exact.isEmpty()) {
            throw new CallPilotException("there is no " + spec.label() + " contract that has not expired");
        }
        List<Contract> chosen;
        if (spec.isMonthly()) {
            // "EX - JAN": the monthly expiry, which is the last expiry of that month (the nearest such month).
            List<Contract> inMonth = exact.stream().filter(c -> spec.matchesExpiry(c.expiry())).toList();
            if (inMonth.isEmpty()) {
                throw new CallPilotException(spec.label() + " has no expiry in " + spec.expiryText().replace(" monthly", "")
                        + ". Next expiry: " + exact.get(0).expiryText());
            }
            java.time.YearMonth month = java.time.YearMonth.from(inMonth.get(0).expiry());
            LocalDate last = inMonth.stream().map(Contract::expiry).filter(d -> java.time.YearMonth.from(d).equals(month))
                    .max(Comparator.naturalOrder()).orElseThrow();
            chosen = inMonth.stream().filter(c -> c.expiry().equals(last)).toList();
        } else if (spec.hasExpiry()) {
            chosen = exact.stream().filter(c -> spec.matchesExpiry(c.expiry())).toList();
            if (chosen.isEmpty()) {
                throw new CallPilotException(spec.label() + " has no expiry on " + spec.expiryText()
                        + ". Next expiry: " + exact.get(0).expiryText());
            }
            // Without a year, the same day and month can only be meant once: take the nearest.
            LocalDate first = chosen.get(0).expiry();
            chosen = chosen.stream().filter(c -> c.expiry().equals(first)).toList();
        } else {
            LocalDate nearest = exact.get(0).expiry();
            chosen = exact.stream().filter(c -> c.expiry().equals(nearest)).toList();
        }
        if (chosen.size() != 1) {
            throw new CallPilotException("more than one " + spec.label() + " contract matches (" + chosen.stream()
                    .map(c -> c.exchange() + " " + c.tradingSymbol()).collect(Collectors.joining(", ")) + ")");
        }
        return chosen.get(0);
    }
}
