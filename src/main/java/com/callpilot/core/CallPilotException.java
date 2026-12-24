package com.callpilot.core;

/** A request that was refused. The message is shown to the sender as it is. */
public class CallPilotException extends RuntimeException {
    public CallPilotException(String message) {
        super(message);
    }
}
