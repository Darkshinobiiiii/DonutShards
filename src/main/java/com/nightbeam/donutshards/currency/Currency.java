package com.nightbeam.donutshards.currency;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * One independently tracked currency.
 *
 * <p>Balances are stored as whole <em>minor units</em> in a {@code long}: with {@code decimals = 2}, the amount 12.34 is
 * stored as 1234. Nothing here uses {@code double} or {@code float}. {@code startingBalance} and {@code maximumBalance}
 * are also in minor units. The default shard currency has 0 decimals, so its stored numbers are the plain shard counts.
 *
 * @param id             unique namespaced id, see {@link CurrencyId}
 * @param singularName   name for exactly one unit, for example {@code Shard}
 * @param pluralName     name for other amounts, for example {@code Shards}
 * @param symbol         short symbol shown next to amounts; may be empty
 * @param decimals       digits after the decimal point, 0 to {@link #MAX_DECIMALS}
 * @param startingBalance balance a new account starts with, in minor units
 * @param maximumBalance highest balance an account may hold, in minor units
 * @param enabled        disabled currencies keep their balances but accept no operations
 */
public record Currency(String id, String singularName, String pluralName, String symbol, int decimals,
                       long startingBalance, long maximumBalance, boolean enabled) {
    /** Matches the {@code CHECK (decimals BETWEEN 0 AND 8)} constraint of the {@code currencies} table. */
    public static final int MAX_DECIMALS = 8;

    public Currency {
        CurrencyId.require(id);
        requireText(singularName, "singularName");
        requireText(pluralName, "pluralName");
        Objects.requireNonNull(symbol, "symbol");
        if (decimals < 0 || decimals > MAX_DECIMALS) {
            throw new IllegalArgumentException("decimals must be between 0 and " + MAX_DECIMALS + ": " + decimals);
        }
        if (maximumBalance <= 0) {
            throw new IllegalArgumentException("maximumBalance must be greater than 0: " + maximumBalance);
        }
        if (startingBalance < 0 || startingBalance > maximumBalance) {
            throw new IllegalArgumentException("startingBalance must be between 0 and maximumBalance: " + startingBalance);
        }
    }

    /** The built-in shard currency, with the maximum balance taken from the existing {@code maximum-balance} setting. */
    public static Currency defaultShards(long maximumBalance) {
        return new Currency(CurrencyId.DEFAULT, "Shard", "Shards", "", 0, 0L, maximumBalance, true);
    }

    /**
     * Converts a decimal amount to minor units.
     *
     * @throws ArithmeticException if the amount has more decimal places than this currency allows (it is never rounded)
     *                             or does not fit in a {@code long}
     */
    public long toMinorUnits(BigDecimal amount) {
        Objects.requireNonNull(amount, "amount");
        return amount.setScale(decimals, RoundingMode.UNNECESSARY).unscaledValue().longValueExact();
    }

    /** The exact decimal value of an amount in minor units. */
    public BigDecimal toDecimal(long minorUnits) {
        return BigDecimal.valueOf(minorUnits, decimals);
    }

    /** The amount as plain text with exactly {@code decimals} digits after the point, no grouping and no symbol. */
    public String format(long minorUnits) {
        return toDecimal(minorUnits).toPlainString();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
