package com.callpilot.app;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Loads Angel One's option contract list soon after start, and checks every 10 minutes whether a new day needs it. */
@Component
public class ContractListUpdater {
    private final AngelContractBook book;

    public ContractListUpdater(AngelContractBook book) {
        this.book = book;
    }

    @Scheduled(initialDelay = 2_000, fixedDelay = 600_000)
    public void update() {
        book.refresh();
    }
}
