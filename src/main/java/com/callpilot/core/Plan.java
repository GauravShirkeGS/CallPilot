package com.callpilot.core;

import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Writes one "PLAN" line to the log for every bot message and channel post: how it was read and what CallPilot will
 * try to do, before it acts. Then the action runs as usual and may still be refused.
 */
public final class Plan {
    private static final Logger LOG = Logger.getLogger("com.callpilot.plan");
    /** Tests can listen here. */
    static volatile Consumer<String> listener;

    private Plan() {
    }

    static void log(String source, String text, String plan) {
        String oneLine = (text == null ? "" : text).strip().replaceAll("\s*\n\s*", " / ");
        String line = "PLAN for " + source + " \"" + oneLine + "\":\n  " + plan;
        LOG.info(line);
        Consumer<String> l = listener;
        if (l != null) {
            l.accept(line);
        }
    }
}
