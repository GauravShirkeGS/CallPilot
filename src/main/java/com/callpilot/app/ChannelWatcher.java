package com.callpilot.app;

import com.callpilot.core.ChannelHandler;
import com.callpilot.core.ChannelPost;
import com.callpilot.core.TradingEngine;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Picks up what reader/reader.py records, five times a second. */
@Component
public class ChannelWatcher {
    private final JdbcStore store;
    private final ChannelHandler handler;

    public ChannelWatcher(JdbcStore store, TradingEngine engine, TelegramBot bot, ReaderProperties words) {
        com.callpilot.core.ReaderWords.use(words.words());
        this.store = store;
        this.handler = new ChannelHandler(engine, bot, store);
        store.refuseUnfinishedSplits();
    }

    @Scheduled(fixedDelay = 200)
    public void check() {
        for (ChannelPost p : store.newChannelPosts()) {
            // Marked first: after a crash a post may be missed, but it can never be traded twice.
            store.markChannelPost(p.eventId());
            handler.onPost(p);
        }
        handler.expire(java.time.Instant.now());
    }
}
