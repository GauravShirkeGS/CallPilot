package com.callpilot.app;

import com.callpilot.core.CallPilotException;
import com.callpilot.core.Command;
import com.callpilot.core.Contract;
import com.callpilot.core.ContractBook;
import com.callpilot.core.ContractList;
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
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.logging.Logger;

/**
 * Today's option contracts from Angel One's public instrument file. The file needs no login. It is downloaded once a
 * day after 08:30 (Angel One updates it at about 8 AM) and kept in the cache folder. Until today's file is loaded,
 * every option call is refused: an older file could have a wrong lot size or an expired contract.
 */
public class AngelContractBook implements ContractBook {
    private static final Logger LOG = Logger.getLogger(AngelContractBook.class.getName());
    private static final LocalTime READY = LocalTime.of(8, 30);

    private final URI url;
    private final Path dir;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private volatile ContractList list;
    private volatile String problem = "it has not been loaded yet";

    public AngelContractBook(String url, Path dir, Clock clock) {
        this.url = URI.create(url);
        this.dir = dir;
        this.clock = clock;
    }

    @Override
    public Contract find(Command.OptionSpec spec, LocalDate today) {
        ContractList current = list;
        if (current == null || !current.date().equals(today)) {
            throw new CallPilotException("today's option contract list from Angel One is not loaded (" + problem
                    + "), so option calls are refused");
        }
        return current.find(spec, today);
    }

    /** Loads today's list if it is not loaded yet. Safe to call often. */
    public synchronized void refresh() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        if (list != null && list.date().equals(today)) {
            return;
        }
        Path file = dir.resolve("instruments-" + today + ".json");
        if (now.toLocalTime().isBefore(READY) && !Files.exists(file)) {
            problem = "Angel One updates it at about 8 AM, so it is loaded after " + READY;
            return;
        }
        try {
            if (!Files.exists(file)) {
                download(file);
            }
            ContractList loaded;
            try (InputStream in = Files.newInputStream(file)) {
                loaded = new ContractList(today, ScripMaster.read(in));
            }
            if (loaded.size() == 0) {
                Files.deleteIfExists(file);
                throw new IOException("the file has no NFO or BFO options");
            }
            list = loaded;
            problem = null;
            LOG.info("Loaded " + loaded.size() + " option contracts from Angel One for " + today + ".");
            deleteOlderFiles(file);
        } catch (IOException | RuntimeException e) {
            problem = "download or reading failed: " + e.getMessage();
            LOG.warning("Option contract list not loaded: " + e + ". Trying again in 10 minutes.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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

    private void deleteOlderFiles(Path keep) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "instruments-*.json*")) {
            for (Path f : files) {
                if (!f.equals(keep)) {
                    Files.deleteIfExists(f);
                }
            }
        } catch (IOException e) {
            LOG.warning("Could not delete old instrument files: " + e);
        }
    }
}
