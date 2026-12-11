package com.nightbeam.donutshards.currency;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The set of currencies DonutShards knows about. The built-in shard currency is always present and is the default.
 * Registration and lookup are thread safe.
 */
public final class CurrencyRegistry {
    private final Object lock = new Object();
    private final Map<String, Currency> currencies = new LinkedHashMap<>();
    private final Currency defaultCurrency;

    /**
     * @throws IllegalArgumentException unless {@code defaultCurrency} is {@link CurrencyId#DEFAULT}, enabled and has 0
     *                                  decimals (existing stored balances are whole shards and are never rescaled)
     */
    public CurrencyRegistry(Currency defaultCurrency) {
        Objects.requireNonNull(defaultCurrency, "defaultCurrency");
        if (!CurrencyId.DEFAULT.equals(defaultCurrency.id())) {
            throw new IllegalArgumentException("The default currency must be " + CurrencyId.DEFAULT);
        }
        if (!defaultCurrency.enabled()) {
            throw new IllegalArgumentException("The default currency cannot be disabled");
        }
        if (defaultCurrency.decimals() != 0) {
            throw new IllegalArgumentException("The default currency must have 0 decimals because existing balances are stored as whole shards");
        }
        this.defaultCurrency = defaultCurrency;
        this.currencies.put(defaultCurrency.id(), defaultCurrency);
    }

    /**
     * Adds a currency.
     *
     * @throws IllegalArgumentException if a currency with the same id is already registered
     */
    public Currency register(Currency currency) {
        Objects.requireNonNull(currency, "currency");
        synchronized (lock) {
            if (currencies.containsKey(currency.id())) {
                throw new IllegalArgumentException("Currency already registered: " + currency.id());
            }
            currencies.put(currency.id(), currency);
            return currency;
        }
    }

    public Optional<Currency> find(String id) {
        synchronized (lock) {
            return Optional.ofNullable(currencies.get(id));
        }
    }

    /** @throws IllegalArgumentException if no currency with this id is registered */
    public Currency require(String id) {
        return find(id).orElseThrow(() -> new IllegalArgumentException("Unknown currency: " + id));
    }

    public Currency defaultCurrency() {
        return defaultCurrency;
    }

    /** A snapshot of all registered currencies, default first, in registration order. */
    public List<Currency> all() {
        synchronized (lock) {
            return List.copyOf(currencies.values());
        }
    }
}
