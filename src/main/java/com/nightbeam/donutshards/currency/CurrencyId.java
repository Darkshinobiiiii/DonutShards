package com.nightbeam.donutshards.currency;

import java.util.regex.Pattern;

/** Currency identifiers such as {@code donutshards:shards}: {@code namespace:key}, lowercase, at most 64 characters. */
public final class CurrencyId {
    /** The currency that every balance from before multi-currency support belongs to. */
    public static final String DEFAULT = "donutshards:shards";

    public static final int MAX_LENGTH = 64;
    private static final Pattern FORMAT = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private CurrencyId() {
    }

    public static boolean isValid(String id) {
        return id != null && id.length() <= MAX_LENGTH && FORMAT.matcher(id).matches();
    }

    /** Returns {@code id} unchanged, or throws {@link IllegalArgumentException} when it is not a valid currency id. */
    public static String require(String id) {
        if (!isValid(id)) {
            throw new IllegalArgumentException("Invalid currency id (expected namespace:key, lowercase, at most "
                    + MAX_LENGTH + " characters): " + id);
        }
        return id;
    }
}
