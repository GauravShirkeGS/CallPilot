package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * One option contract from Angel One's instrument file. Lot size, expiry and tick size always come from that file.
 * tradingSymbol is Angel One's own symbol and is used as the key of the trade. tickSize is in rupees (the file
 * stores it in paise); null when not known, for example for a trade loaded from the database.
 */
public record Contract(String underlying, BigDecimal strike, OptionType type, LocalDate expiry, int lotSize,
                       String exchange, String token, String tradingSymbol, BigDecimal tickSize) {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM uuuu", Locale.ENGLISH);

    public Contract(String underlying, BigDecimal strike, OptionType type, LocalDate expiry, int lotSize,
                    String exchange, String token, String tradingSymbol) {
        this(underlying, strike, type, expiry, lotSize, exchange, token, tradingSymbol, null);
    }

    /** For example "SENSEX 82000 CE". */
    public String label() {
        return underlying + " " + strike.stripTrailingZeros().toPlainString() + " " + type;
    }

    /** For example "31 DEC 2026". */
    public String expiryText() {
        return DATE.format(expiry).toUpperCase(Locale.ROOT);
    }

    /** For example "SENSEX 82000 CE 31 DEC 2026". */
    public String fullName() {
        return label() + " " + expiryText();
    }

    public Charges.Kind chargeKind() {
        if (exchange.equals("NFO")) {
            return Charges.Kind.NSE_OPTION;
        }
        return underlying.equals("SENSEX") || underlying.equals("BANKEX") ? Charges.Kind.BSE_INDEX_OPTION : Charges.Kind.BSE_OPTION;
    }
}
