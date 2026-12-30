package com.callpilot.core;

/** Test helper: PostLog.describe for tests in other packages. */
public final class PostLogView {
    private PostLogView() {
    }

    public static String describe(Command.Buy b) {
        return PostLog.describe(b);
    }
}
