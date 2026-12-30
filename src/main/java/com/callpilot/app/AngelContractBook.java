package com.callpilot.app;

import com.callpilot.core.CallPilotException;
import com.callpilot.core.Command;
import com.callpilot.core.Contract;
import com.callpilot.core.ContractBook;
import com.callpilot.core.ContractList;
import com.callpilot.core.Notifier;
import com.callpilot.core.Stock;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Today's option contracts and NSE stocks from Angel One's public instrument file. The file needs no login. It is
 * downloaded once a day after 08:30 (Angel One updates it at about 8 AM) and kept in the cache folder.
 * If today's download fails, the copy of the previous trading day is used and you are warned; an older copy is never
 * used, because it could have a wrong lot size or an expired contract. Without either, every new call that needs the
 * list is refused.
 */
public class AngelContractBook implements ContractBook {
    private static final Logger LOG = Logger.getLogger(AngelContractBook.class.getName());
    private static final LocalTime READY = LocalTime.of(8, 30);
    private static final int KEEP_DAYS = 7;

    private final URI url;
    private final Path dir;
    private final Clock clock;
    private final Set<LocalDate> holidays;
    private final Notifier notifier;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private volatile ContractList list;
    /** The day the loaded list may be used on. */
    private volatile LocalDate usableFor;
    /** True when the list is the previous trading day's copy. */
    private volatile boolean stale;
    private volatile String problem = "it has not been loaded yet";
    private LocalDate warnedOn;

    public AngelContractBook(String url, Path dir, Clock clock) {
        this(url, dir, clock, Set.of(), null);
    }

    public AngelContractBook(String url, Path dir, Clock clock, Set<LocalDate> holidays, Notifier notifier) {
        this.url = URI.create(url);
        this.dir = dir;
        this.clock = clock;
        this.holidays = Set.copyOf(holidays);
        this.notifier = notifier;
    }

    @Override
    public Contract find(Command.OptionSpec spec, LocalDate today) {
        return usable(today, "option").find(spec, today);
    }

    @Override
    public Stock findStock(String symbol, LocalDate today) {
        return usable(today, "stock").findStock(symbol, today);
    }

    private ContractList usable(LocalDate today, String what) {
        ContractList current = list;
        if (current == null || !today.equals(usableFor)) {
            throw new CallPilotException("today's instrument list from Angel One is not loaded (" + problem
                    + "), so " + what + " calls are refused");
        }
        return current;
    }

    /** True when a contract list may be used for the given day. */
    public boolean isReadyFor(LocalDate today) {
        return list != null && today.equals(usableFor);
    }

    /** True when the list in use is the previous trading day's copy. */
    public boolean isStale() {
        return stale;
    }

    /** Loads today's list if it is not loaded yet. Safe to call often. */
    public synchronized void refresh() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        if (list != null && today.equals(usableFor) && !stale) {
            return;
        }
        Path file = fileFor(today);
        if (now.toLocalTime().isBefore(READY) && !Files.exists(file)) {
            problem = "Angel One updates it at about 8 AM, so it is loaded after " + READY;
            return;
        }
        try {
            if (!Files.exists(file)) {
                download(file);
            }
            ContractList loaded = load(file, today);
            list = loaded;
            usableFor = today;
            stale = false;
            problem = null;
            LOG.info("Loaded " + loaded.size() + " option contracts and " + loaded.stockCount()
                    + " NSE stocks from Angel One for " + today + ".");
            deleteOldFiles(today);
        } catch (IOException | RuntimeException e) {
            useFallback(today, "download or reading failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Today's file failed: use the previous trading day's copy, or refuse. Warns once a day. */
    private void useFallback(LocalDate today, String why) {
        LocalDate previous = previousTradingDay(today);
        Path old = fileFor(previous);
        if (stale && today.equals(usableFor)) {
            LOG.warning("Today's instrument file still failed (" + why + "). Still using the copy of " + previous + ".");
            return;
        }
        if (Files.exists(old)) {
            try {
                list = load(old, previous);
                usableFor = today;
                stale = true;
                problem = null;
                warnOnce(today, "WARNING: today's Angel One instrument file could not be downloaded (" + why
                        + "). Using the copy of " + previous + ". Lot sizes or new contracts may be out of date. "
                        + "Trying again every 10 minutes.");
                return;
            } catch (IOException | RuntimeException e) {
                why += "; the copy of " + previous + " could not be read either: " + e.getMessage();
            }
        }
        problem = why + ", and there is no copy from " + previous;
        warnOnce(today, "WARNING: today's Angel One instrument file could not be downloaded, and there is no copy from "
                + previous + ". New option calls" + " (and stock calls with live prices) are refused until it loads. "
                + "Trying again every 10 minutes.");
    }

    private void warnOnce(LocalDate today, String text) {
        LOG.warning(text);
        if (notifier != null && !today.equals(warnedOn)) {
            warnedOn = today;
            notifier.send(text, null);
        }
    }

    private ContractList load(Path file, LocalDate fileDate) throws IOException {
        ScripMaster.Instruments read;
        try (InputStream in = Files.newInputStream(file)) {
            read = ScripMaster.readAll(in);
        }
        if (read.options().isEmpty()) {
            Files.deleteIfExists(file);
            throw new IOException("the file has no NFO or BFO options");
        }
        return new ContractList(fileDate, read.options(), read.stocks());
    }

    LocalDate previousTradingDay(LocalDate day) {
        LocalDate d = day.minusDays(1);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY || holidays.contains(d)) {
            d = d.minusDays(1);
        }
        return d;
    }

    private Path fileFor(LocalDate day) {
        return dir.resolve("instruments-" + day + ".json");
    }

    private void download(Path file) throws IOException, InterruptedException {
        Files.createDirectories(dir);
        Path part = dir.resolve(file.getFileName() + ".part");
        HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(3)).GET().build();
        HttpResponse<Path> response = http.send(request, HttpResponse.BodyHandlers.ofFile(part));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(part);
            throw new IOException("HTTP " + response.statusCode());
        }
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Keeps the copies of the last week, so the previous trading day's copy is there when a download fails. */
    private void deleteOldFiles(LocalDate today) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "instruments-*.json*")) {
            for (Path f : files) {
                String name = f.getFileName().toString();
                boolean part = name.endsWith(".part");
                LocalDate day;
                try {
                    day = LocalDate.parse(name.substring("instruments-".length(), "instruments-".length() + 10));
                } catch (DateTimeParseException | IndexOutOfBoundsException e) {
                    continue;
                }
                if (part || day.isBefore(today.minusDays(KEEP_DAYS))) {
                    Files.deleteIfExists(f);
                }
            }
        } catch (IOException e) {
            LOG.warning("Could not delete old instrument files: " + e);
        }
    }
}
