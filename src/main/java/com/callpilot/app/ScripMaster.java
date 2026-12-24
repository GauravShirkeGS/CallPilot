package com.callpilot.app;

import com.callpilot.core.Contract;
import com.callpilot.core.OptionType;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reads Angel One's public instrument file (OpenAPIScripMaster.json, checked 24 Dec 2026): one JSON array of rows
 * such as {"token":"35235","symbol":"NIFTY29DEC2630000CE","name":"NIFTY","expiry":"29DEC2026",
 * "strike":"3000000.000000","lotsize":"65","instrumenttype":"OPTIDX","exch_seg":"NFO",...}.
 * The strike is stored times 100. Only index and stock options on NSE F&O (NFO) and BSE F&O (BFO) are kept.
 * The file is read as a stream, so its 40 MB are never held in memory at once.
 */
public final class ScripMaster {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> OPTION_TYPES = Set.of("OPTIDX", "OPTSTK");
    private static final Set<String> EXCHANGES = Set.of("NFO", "BFO");
    private static final DateTimeFormatter EXPIRY = new DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("ddMMMuuuu").toFormatter(Locale.ENGLISH);

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Row(String token, String symbol, String name, String expiry, String strike, String lotsize,
               String instrumenttype, @JsonProperty("exch_seg") String exchSeg) {}

    private ScripMaster() {
    }

    public static List<Contract> read(InputStream in) throws IOException {
        List<Contract> contracts = new ArrayList<>();
        try (JsonParser p = JSON.getFactory().createParser(in)) {
            if (p.nextToken() != JsonToken.START_ARRAY) {
                throw new IOException("the instrument file is not a JSON array");
            }
            while (p.nextToken() == JsonToken.START_OBJECT) {
                Contract c = contract(JSON.readValue(p, Row.class));
                if (c != null) {
                    contracts.add(c);
                }
            }
        }
        return contracts;
    }

    /** Null for rows that are not a usable option. */
    static Contract contract(Row r) {
        if (r.instrumenttype() == null || !OPTION_TYPES.contains(r.instrumenttype())
                || r.exchSeg() == null || !EXCHANGES.contains(r.exchSeg()) || r.symbol() == null) {
            return null;
        }
        OptionType type = r.symbol().endsWith("CE") ? OptionType.CE : r.symbol().endsWith("PE") ? OptionType.PE : null;
        try {
            BigDecimal strike = new BigDecimal(r.strike()).movePointLeft(2).stripTrailingZeros();
            if (strike.scale() < 0) {
                strike = strike.setScale(0); // 82000, not 8.2E+4
            }
            int lot = Integer.parseInt(r.lotsize().trim());
            LocalDate expiry = LocalDate.parse(r.expiry().trim(), EXPIRY);
            if (type == null || strike.signum() <= 0 || lot <= 0 || r.name() == null || r.name().isBlank()
                    || r.token() == null || r.token().isBlank()) {
                return null;
            }
            return new Contract(r.name().trim().toUpperCase(Locale.ROOT), strike, type, expiry, lot, r.exchSeg(),
                    r.token().trim(), r.symbol().trim());
        } catch (NumberFormatException | NullPointerException | DateTimeParseException e) {
            return null;
        }
    }
}
