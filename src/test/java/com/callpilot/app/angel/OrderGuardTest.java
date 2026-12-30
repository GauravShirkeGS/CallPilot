package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Paper trading only. Fails if code for orders, GTT, funds, holdings or positions at a broker ever appears.
 * It looks for those ENDPOINTS, not for words: CallPilot's own Position class is fine.
 */
class OrderGuardTest {
    /** Angel One SmartAPI endpoint names and paths for orders, GTT, funds, holdings and positions. */
    private static final List<String> FORBIDDEN = List.of(
            "placeorder", "modifyorder", "cancelorder", "order/v1", "/order/", "getorderbook", "gettradebook",
            "orderdetails", "gtt/v1", "creategtt", "modifygtt", "cancelgtt", "rulelist",
            "getrms", "user/v1/getrms", "getholding", "getallholding", "portfolio/v1", "getposition",
            "convertposition", "brokerage/v1", "margin/v1/batch",
            // Removed on purpose: the profile holds personal data, and a successful login is enough.
            "getprofile");
    private static final Pattern REST_PATH = Pattern.compile("\"(/rest/[^\"]*)\"");

    @Test
    void noOrderGttFundsHoldingsOrPositionEndpointsInTheCode() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path f : sources()) {
            String text = Files.readString(f).toLowerCase(Locale.ROOT);
            for (String bad : FORBIDDEN) {
                if (text.contains(bad)) {
                    found.add(f.getFileName() + ": " + bad);
                }
            }
        }
        assertTrue(found.isEmpty(), "Forbidden broker endpoints found: " + found);
        assertFalse(Files.readString(Path.of("pom.xml")).toLowerCase(Locale.ROOT).contains("smartapi"),
                "No Angel One SDK: it contains order methods");
    }

    @Test
    void everyAngelOnePathInTheCodeIsOnTheAllowlist() throws IOException {
        List<String> paths = new ArrayList<>();
        for (Path f : sources()) {
            Matcher m = REST_PATH.matcher(Files.readString(f));
            while (m.find()) {
                paths.add(m.group(1));
            }
        }
        assertEquals(4, paths.size(), paths.toString());
        assertTrue(AngelEndpoints.ALLOWED.containsAll(paths), paths.toString());
        // Login, logout, quotes and (30 Dec 2026, read only) historical candles. Nothing else.
        assertEquals(java.util.Set.of("/rest/auth/angelbroking/user/v1/loginByPassword",
                "/rest/secure/angelbroking/user/v1/logout", "/rest/secure/angelbroking/market/v1/quote/",
                "/rest/secure/angelbroking/historical/v1/getCandleData"), AngelEndpoints.ALLOWED);
    }

    @Test
    void theHttpClientRefusesAnyOtherPathBeforeSendingAnything() {
        AngelTestKit kit = new AngelTestKit();
        for (String path : List.of("/rest/secure/angelbroking/order/v1/placeOrder",
                "/rest/secure/angelbroking/gtt/v1/createRule", "/rest/secure/angelbroking/user/v1/getRMS",
                "/rest/secure/angelbroking/portfolio/v1/getHolding", "/rest/secure/angelbroking/order/v1/getPosition",
                "/rest/secure/angelbroking/user/v1/getProfile")) {
            assertThrows(IllegalArgumentException.class, () -> kit.http.post(path, "jwt", "{}"));
        }
        assertTrue(kit.server.requests.isEmpty());
    }

    private static List<Path> sources() throws IOException {
        try (Stream<Path> s = Files.walk(Path.of("src", "main", "java"))) {
            return s.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }
}
