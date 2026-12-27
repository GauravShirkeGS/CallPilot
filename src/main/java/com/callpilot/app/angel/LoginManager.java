package com.callpilot.app.angel;

import com.callpilot.core.Notifier;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Keeps one Angel One session on market days from 08:45 to 16:00, logs in again each day and logs out at 16:00.
 * <ul>
 * <li>Only a login Angel One refuses (wrong client code, PIN, TOTP or API key) counts as a failed login. The second
 * try waits for a new TOTP code. After two refused logins, logins stop, the stop is saved in LoginBlock so a restart
 * does not try again, and you get one Telegram message.</li>
 * <li>Network errors, timeouts, rate limits and server errors do not count; they are retried after 5, 15, 30, 60,
 * 120, then every 300 seconds.</li>
 * <li>When Angel One stops accepting the session, it logs in again, at most once a minute.</li>
 * </ul>
 * tick() is called every few seconds; it never blocks for longer than one login request.
 */
public final class LoginManager {
    private static final Logger LOG = Logger.getLogger(LoginManager.class.getName());
    private static final long[] RETRY_SECONDS = {5, 15, 30, 60, 120, 300};
    static final LocalTime LOGIN_FROM = LocalTime.of(8, 45);
    static final LocalTime LOGOUT_AT = LocalTime.of(16, 0);

    /** Waits, for CallPilotCheck. Tests pass one that only records. */
    public interface Sleeper {
        void sleep(long seconds) throws InterruptedException;
    }

    private final AngelLogin login;
    private final LoginBlock block;
    private final Notifier notifier;
    private final Clock clock;
    private final Set<LocalDate> holidays;
    private final String maskedClient;
    private volatile AngelSession session;
    private Instant nextAttempt = Instant.EPOCH;
    private Instant lastAttempt = Instant.EPOCH;
    private int rejected;
    private int retries;
    private boolean wasBlocked;
    private boolean toldBlocked;

    public LoginManager(AngelLogin login, LoginBlock block, Notifier notifier, Clock clock, Set<LocalDate> holidays,
                        String maskedClient) {
        this.login = login;
        this.block = block;
        this.notifier = notifier;
        this.clock = clock;
        this.holidays = Set.copyOf(holidays);
        this.maskedClient = maskedClient;
    }

    public Optional<AngelSession> session() {
        return Optional.ofNullable(session);
    }

    public boolean isBlocked() {
        return block.isBlocked();
    }

    public synchronized void tick() {
        Instant now = clock.instant();
        if (block.isBlocked()) {
            wasBlocked = true;
            session = null;
            if (!toldBlocked) {
                toldBlocked = true;
                tell("Angel One logins are STOPPED (saved after two refused logins), so there are no live prices. "
                        + block.reason() + " To allow logins: check the four ANGEL_ values and the PC clock, then delete "
                        + block.file() + " or run CallPilotCheck --reset-login.");
            }
            return;
        }
        if (wasBlocked) { // manual reset
            wasBlocked = false;
            toldBlocked = false;
            rejected = 0;
            retries = 0;
            nextAttempt = now;
            LOG.info("The Angel One login block was cleared. Logging in again.");
        }
        LocalDateTime t = LocalDateTime.now(clock);
        boolean wanted = isMarketDay(t.toLocalDate()) && !t.toLocalTime().isBefore(LOGIN_FROM)
                && t.toLocalTime().isBefore(LOGOUT_AT);
        AngelSession current = session;
        if (current != null) {
            Instant todayStart = t.toLocalDate().atTime(LOGIN_FROM).atZone(clock.getZone()).toInstant();
            if (wanted && !current.createdAt().isBefore(todayStart)) {
                return;
            }
            session = null;
            login.logout(current);
            LOG.info(wanted ? "Yesterday's Angel One session ended. Logging in for today." : "Logged out of Angel One for the day.");
        }
        if (wanted && !now.isBefore(nextAttempt)) {
            attempt(now);
        }
    }

    /** Called when Angel One stops accepting the session, for example after midnight. */
    public synchronized void invalidate(String why) {
        if (session != null) {
            LOG.warning("Angel One no longer accepts the session (" + Secrets.mask(why) + "). Logging in again.");
            session = null;
        }
        Instant earliest = lastAttempt.plus(Duration.ofMinutes(1));
        if (nextAttempt.isBefore(earliest)) {
            nextAttempt = earliest;
        }
    }

    private void attempt(Instant now) {
        lastAttempt = now;
        AngelLogin.Result r = login.login();
        switch (r.kind()) {
            case OK -> {
                session = r.session();
                rejected = 0;
                retries = 0;
                LOG.info("Logged in to Angel One (client " + maskedClient + ").");
            }
            case RETRY -> {
                long wait = RETRY_SECONDS[Math.min(retries, RETRY_SECONDS.length - 1)];
                retries++;
                nextAttempt = now.plusSeconds(wait);
                LOG.warning("Angel One login did not go through (" + r.message() + "). Trying again in " + wait + " seconds.");
            }
            case REJECTED -> {
                rejected++;
                if (rejected >= 2) {
                    block.block(r.message(), now);
                    wasBlocked = true;
                    toldBlocked = true;
                    tell("Angel One login STOPPED after two refused logins: " + r.message() + ". Live prices are off."
                            + " Check ANGEL_CLIENT_CODE, ANGEL_PIN, ANGEL_TOTP_SECRET, ANGEL_API_KEY and the PC clock."
                            + " Then delete " + block.file() + " or run CallPilotCheck --reset-login, and restart.");
                } else {
                    long wait = Totp.secondsToNextStep(now.getEpochSecond()) + 2;
                    nextAttempt = now.plusSeconds(wait);
                    LOG.warning(r.message() + ". Trying once more with the next TOTP code in " + wait + " seconds.");
                }
            }
        }
    }

    /**
     * For CallPilotCheck: logs in now with the same rules, waiting with sleeper. Gives up after 3 network retries.
     */
    public synchronized AngelLogin.Result loginNow(Sleeper sleeper) throws InterruptedException {
        if (block.isBlocked()) {
            return new AngelLogin.Result(AngelLogin.Kind.REJECTED, "logins are stopped: " + block.reason(), null);
        }
        while (true) {
            Instant now = clock.instant();
            lastAttempt = now;
            AngelLogin.Result r = login.login();
            switch (r.kind()) {
                case OK -> {
                    session = r.session();
                    return r;
                }
                case RETRY -> {
                    if (retries >= 3) {
                        return r;
                    }
                    sleeper.sleep(RETRY_SECONDS[retries++]);
                }
                case REJECTED -> {
                    if (++rejected >= 2) {
                        block.block(r.message(), now);
                        return r;
                    }
                    sleeper.sleep(Totp.secondsToNextStep(now.getEpochSecond()) + 2);
                }
            }
        }
    }

    /** Logs out now, for CallPilotCheck and at shutdown. */
    public synchronized void logout() {
        AngelSession current = session;
        session = null;
        if (current != null) {
            login.logout(current);
        }
    }

    private boolean isMarketDay(LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    private void tell(String text) {
        String masked = Secrets.mask(text);
        LOG.warning(masked);
        if (notifier != null) {
            notifier.send(masked, null);
        }
    }
}
