package com.nightbeam.donutshards.currency;

import java.sql.SQLException;

/**
 * A currency's configured decimals differ from the decimals already stored for it. Balances are stored as whole minor
 * units, so changing the decimals of a currency that has data would silently rescale every balance.
 */
public final class CurrencyConflictException extends SQLException {
    public CurrencyConflictException(String message) {
        super(message);
    }
}
