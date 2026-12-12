package com.nightbeam.donutshards.currency;

import org.bukkit.configuration.ConfigurationSection;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the {@link CurrencyRegistry} from {@code config.yml}. The shard currency is built in and takes its maximum from
 * {@code maximum-balance}; further currencies are entries of the {@code currencies} list. It is a list, not a section,
 * because currency ids may contain dots (Bukkit's path separator) and so that merging missing keys never puts back an
 * entry the operator removed.
 */
public final class CurrencyConfig {
    private static final long DEFAULT_MAXIMUM = 9_000_000_000_000_000L;
    private static final Set<String> KEYS = Set.of("id", "singular", "plural", "symbol", "decimals",
            "starting-balance", "maximum-balance", "enabled");

    private CurrencyConfig() {
    }

    /** @throws IllegalArgumentException naming the entry that is wrong */
    public static CurrencyRegistry load(ConfigurationSection config) {
        var registry = new CurrencyRegistry(Currency.defaultShards(config.getLong("maximum-balance", DEFAULT_MAXIMUM)));
        var raw = config.get("currencies");
        if (raw == null) {
            return registry;
        }
        if (!(raw instanceof List<?> entries)) {
            throw new IllegalArgumentException("config.yml: currencies must be a list of entries starting with \"- id:\"");
        }
        var number = 0;
        for (var entry : entries) {
            number++;
            try {
                registry.register(parse(entry));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("config.yml: currencies entry " + number + ": " + error.getMessage(), error);
            }
        }
        return registry;
    }

    private static Currency parse(Object raw) {
        if (!(raw instanceof Map<?, ?> entry)) {
            throw new IllegalArgumentException("expected keys such as id, singular and plural");
        }
        for (var key : entry.keySet()) {
            if (!KEYS.contains(String.valueOf(key))) {
                throw new IllegalArgumentException("unknown key " + key);
            }
        }
        var id = text(entry, "id");
        if (CurrencyId.DEFAULT.equals(id)) {
            throw new IllegalArgumentException(id + " is built in (its limit is maximum-balance); remove this entry");
        }
        var singular = text(entry, "singular");
        var plural = text(entry, "plural");
        var symbol = entry.get("symbol") == null ? "" : String.valueOf(entry.get("symbol"));
        Object decimals = entry.get("decimals") == null ? Integer.valueOf(0) : entry.get("decimals");
        if (!(decimals instanceof Integer places)) {
            throw new IllegalArgumentException("decimals must be a whole number from 0 to " + Currency.MAX_DECIMALS);
        }
        Object enabled = entry.get("enabled") == null ? Boolean.TRUE : entry.get("enabled");
        if (!(enabled instanceof Boolean on)) {
            throw new IllegalArgumentException("enabled must be true or false");
        }
        var maximum = amount(entry, "maximum-balance", places, DEFAULT_MAXIMUM);
        var starting = amount(entry, "starting-balance", places, 0L);
        return new Currency(id, singular, plural, symbol, places, starting, maximum, on);
    }

    private static String text(Map<?, ?> entry, String key) {
        var value = entry.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return String.valueOf(value);
    }

    /** Reads an amount written in whole units and returns it in minor units, without ever rounding. */
    private static long amount(Map<?, ?> entry, String key, int decimals, long fallback) {
        var value = entry.get(key);
        if (value == null) {
            return fallback;
        }
        if (decimals < 0 || decimals > Currency.MAX_DECIMALS) {
            throw new IllegalArgumentException("decimals must be from 0 to " + Currency.MAX_DECIMALS + ": " + decimals);
        }
        try {
            var parsed = new BigDecimal(String.valueOf(value));
            // YAML reads unquoted fractions as doubles, which only keep about 15 digits exactly.
            if (value instanceof Double && parsed.precision() > 15) {
                throw new IllegalArgumentException(key + " has too many digits; write it in quotes");
            }
            return parsed.setScale(decimals, RoundingMode.UNNECESSARY).unscaledValue().longValueExact();
        } catch (NumberFormatException | ArithmeticException error) {
            throw new IllegalArgumentException(key + " must be a number with at most " + decimals
                    + " decimal places that fits the currency: " + value, error);
        }
    }
}
