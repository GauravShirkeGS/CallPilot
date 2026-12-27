package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.CallPilotException;
import com.callpilot.core.Command;
import com.callpilot.core.OptionType;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** When today's instrument file cannot be downloaded: the previous trading day's copy with a warning, never older. */
class AngelContractBookTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** Nothing listens here, so the download fails at once. */
    private static final String NO_SERVER = "http://127.0.0.1:9/OpenAPIScripMaster.json";
    private static final String FILE = """
            [{"token":"2002","symbol":"NIFTY29DEC2626000PE","name":"NIFTY","expiry":"29DEC2026","strike":"2600000.000000","lotsize":"65","instrumenttype":"OPTIDX","exch_seg":"NFO","tick_size":"5.000000"},
             {"token":"3045","symbol":"SBIN-EQ","name":"SBIN","expiry":"","strike":"-1.000000","lotsize":"1","instrumenttype":"","exch_seg":"NSE","tick_size":"10.000000"}]
            """;
    private static final Command.OptionSpec NIFTY_PE = new Command.OptionSpec("NIFTY", new BigDecimal("26000"),
            OptionType.PE, null, null, null);

    @TempDir
    Path dir;

    private final List<String> told = new ArrayList<>();
    /** Monday 28 Dec 2026, 09:00. Friday 25 Dec was a holiday, so the previous trading day is Thursday 24 Dec. */
    private final Clock monday = Clock.fixed(ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, IST).toInstant(), IST);
    private final LocalDate today = LocalDate.of(2026, 12, 28);

    private AngelContractBook book() {
        return new AngelContractBook(NO_SERVER, dir, monday, Set.of(LocalDate.of(2026, 12, 25)), (text, id) -> told.add(text));
    }

    @Test
    void usesThePreviousTradingDaysCopyAndWarnsOnce() throws Exception {
        Files.writeString(dir.resolve("instruments-2026-12-24.json"), FILE);
        AngelContractBook book = book();
        book.refresh();
        book.refresh();
        assertTrue(book.isStale());
        assertEquals("2002", book.find(NIFTY_PE, today).token());
        assertEquals("3045", book.findStock("SBIN", today).token());
        assertEquals(new BigDecimal("0.1"), book.findStock("SBIN", today).tickSize());
        assertEquals(1, told.size());
        assertTrue(told.get(0).contains("Using the copy of 2026-12-24"), told.get(0));
    }

    @Test
    void anOlderCopyIsNeverUsed() throws Exception {
        Files.writeString(dir.resolve("instruments-2026-12-23.json"), FILE);
        AngelContractBook book = book();
        book.refresh();
        CallPilotException e = assertThrows(CallPilotException.class, () -> book.find(NIFTY_PE, today));
        assertTrue(e.getMessage().contains("option calls are refused"), e.getMessage());
        assertThrows(CallPilotException.class, () -> book.findStock("SBIN", today));
        assertEquals(1, told.size());
        assertTrue(told.get(0).contains("no copy from 2026-12-24"), told.get(0));
    }

    @Test
    void todaysFileIsUsedWhenItIsThere() throws Exception {
        Files.writeString(dir.resolve("instruments-2026-12-28.json"), FILE);
        AngelContractBook book = book();
        book.refresh();
        assertEquals(65, book.find(NIFTY_PE, today).lotSize());
        assertEquals(false, book.isStale());
        assertTrue(told.isEmpty());
        CallPilotException unknown = assertThrows(CallPilotException.class, () -> book.findStock("NOSUCH", today));
        assertTrue(unknown.getMessage().contains("not an NSE stock"));
    }

    @Test
    void previousTradingDaySkipsWeekendsAndHolidays() {
        AngelContractBook book = book();
        assertEquals(LocalDate.of(2026, 12, 24), book.previousTradingDay(LocalDate.of(2026, 12, 28)));
        assertEquals(LocalDate.of(2026, 12, 28), book.previousTradingDay(LocalDate.of(2026, 12, 29)));
    }
}
