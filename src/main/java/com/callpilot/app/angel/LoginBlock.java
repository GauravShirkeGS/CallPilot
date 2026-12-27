package com.callpilot.app.angel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Remembers on disk that logins were stopped after two refused logins, so a restart does not try again and risk
 * locking the Angel One account. Only a manual reset clears it: delete the file, or run CallPilotCheck --reset-login.
 * The file holds only a time and a masked reason.
 */
public final class LoginBlock {
    private final Path file;

    public LoginBlock(Path file) {
        this.file = file;
    }

    public boolean isBlocked() {
        return Files.exists(file);
    }

    public String reason() {
        try {
            return isBlocked() ? Files.readString(file, StandardCharsets.UTF_8).lines().skip(1).findFirst().orElse("") : "";
        } catch (IOException e) {
            return "";
        }
    }

    public void block(String maskedReason, Instant at) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, "Angel One logins stopped at " + at + " after two refused logins.\n"
                    + Secrets.mask(maskedReason) + "\n"
                    + "To allow logins again: fix the ANGEL_ values, then delete this file or run CallPilotCheck --reset-login.\n",
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not save the login block in " + file, e);
        }
    }

    /** The manual reset. */
    public void reset() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not delete " + file, e);
        }
    }

    public Path file() {
        return file;
    }
}
