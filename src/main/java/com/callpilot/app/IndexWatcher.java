package com.callpilot.app;

import com.callpilot.core.IndexHistory;
import com.callpilot.core.Instrument;
import com.callpilot.core.PriceFeed;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Follows the index levels (live prices only) so each call can save the index level and its 15-minute move. The
 * symbols start with "INDEX:", so they can never be mixed up with an option: the engine never reads them.
 * Tokens are Angel One's public instrument file entries for the indices.
 */
@Component
public class IndexWatcher {
    static final String PREFIX = "INDEX:";
    /** underlying -> exchange and token (Angel One instrument file, instrument type AMXIDX). */
    static final Map<String, String[]> INDICES = Map.of(
            "NIFTY", new String[] {"NSE", "99926000"},
            "BANKNIFTY", new String[] {"NSE", "99926009"},
            "FINNIFTY", new String[] {"NSE", "99926037"},
            "MIDCPNIFTY", new String[] {"NSE", "99926074"},
            "SENSEX", new String[] {"BSE", "99919000"},
            "BANKEX", new String[] {"BSE", "99919012"});

    private final PriceFeed feed;
    private final IndexHistory history;
    private boolean watching;

    public IndexWatcher(PriceFeed feed, IndexHistory history) {
        this.feed = feed;
        this.history = history;
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    public void sample() {
        if (feed.simulated()) {
            return; // simulated index levels would be made up: leave them unknown
        }
        if (!watching) {
            INDICES.forEach((name, where) -> feed.watch(new Instrument(PREFIX + name, where[0], where[1]), BigDecimal.ZERO));
            watching = true;
        }
        Instant now = Instant.now();
        for (String name : INDICES.keySet()) {
            Optional<BigDecimal> level = feed.latest(PREFIX + name);
            level.ifPresent(v -> history.record(name, now, v));
        }
    }
}
