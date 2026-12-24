package com.callpilot.core;

import java.time.Instant;

/** Turns message text into an action and a reply. */
public class CommandHandler {
    public static final String HELP = """
            BUY TATASTEEL
            ENTRY 150
            SL 146
            TARGET 158
            EXIT HALF 4   (optional: FULL, HALF, TRAIL or MANUAL)
            REASON breakout   (optional, last line)

            EXIT TATASTEEL - sell everything
            HALF TATASTEEL - sell half
            SL TATASTEEL 149 - raise the stop loss
            STATUS - open trades and today's result
            STOP ALL - sell everything, block new trades
            RESUME - allow new trades again
            PRICE TATASTEEL 155 - set a price (simulation only)

            Edited messages are ignored. Send a new one.""";

    private final MessageParser parser = new MessageParser();
    private final TradingEngine engine;

    public CommandHandler(TradingEngine engine) {
        this.engine = engine;
    }

    public String handle(String text, Instant sentAt) {
        try {
            Command command = parser.parse(text);
            if (command instanceof Command.Buy c) {
                return engine.buy(c, text, sentAt);
            } else if (command instanceof Command.Exit c) {
                return engine.exit(c.symbol());
            } else if (command instanceof Command.SellHalf c) {
                return engine.sellHalf(c.symbol());
            } else if (command instanceof Command.MoveStop c) {
                return engine.moveStop(c.symbol(), c.price());
            } else if (command instanceof Command.SetPrice c) {
                return engine.setPrice(c.symbol(), c.price());
            } else if (command instanceof Command.StopAll) {
                return engine.stopAll();
            } else if (command instanceof Command.Resume) {
                return engine.resume(sentAt);
            } else if (command instanceof Command.Status) {
                return engine.status();
            }
            return HELP;
        } catch (CallPilotException e) {
            return e.getMessage();
        }
    }
}
