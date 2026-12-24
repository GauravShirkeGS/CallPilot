package com.callpilot.core;

import java.util.UUID;

/** Must return immediately; messages are sent in the background so they never delay a trade. */
public interface Notifier {
    /** openCallId adds the Sell now / Sell half buttons; null for none. */
    void send(String text, UUID openCallId);
}
