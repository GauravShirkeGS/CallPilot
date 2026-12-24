package com.callpilot.core;

import com.callpilot.core.ChannelPostParser.Result;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Acts on channel posts and tells you on Telegram what was done and why. */
public class ChannelHandler {
    private final ChannelPostParser parser = new ChannelPostParser();
    private final TradingEngine engine;
    private final Notifier notifier;

    public ChannelHandler(TradingEngine engine, Notifier notifier) {
        this.engine = engine;
        this.notifier = notifier;
    }

    public void onPost(String kind, String text, Instant postedAt) {
        Map<String, UUID> live = engine.liveCalls();
        Result result = parser.parse(text, live.keySet());
        if (kind.equals("EDIT")) {
            // Edits never change a trade: the price has moved on and the change may be a correction of any kind.
            if (!(result instanceof Result.Ignored)) {
                notifier.send("The channel edited a post. Nothing was changed.\n\n" + text, null);
            }
            return;
        }
        try {
            if (result instanceof Result.Call r) {
                notifier.send("Channel call " + r.buy().symbol() + ": " + engine.buy(r.buy(), text, postedAt), null);
            } else if (result instanceof Result.ExitAll r) {
                engine.exit(r.symbol());
            } else if (result instanceof Result.BookHalf r) {
                if (engine.isPartlySold(r.symbol())) {
                    notifier.send("The channel says to book half of " + r.symbol() + ". Part of it was already sold, so nothing was done.",
                            live.get(r.symbol()));
                } else {
                    engine.sellHalf(r.symbol());
                }
            } else if (result instanceof Result.Mention r) {
                notifier.send("The channel posted about " + r.symbol() + ". Nothing was done.\n\n" + text, live.get(r.symbol()));
            } else if (result instanceof Result.Refused r) {
                notifier.send("Channel post not traded: " + r.why() + ".\n\n" + text, null);
            }
        } catch (CallPilotException e) {
            notifier.send("Channel post not used: " + e.getMessage() + "\n\n" + text, null);
        }
    }
}
