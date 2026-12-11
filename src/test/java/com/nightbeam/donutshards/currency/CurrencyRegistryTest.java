package com.nightbeam.donutshards.currency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightbeam.donutshards.database.migration.CurrencySchemaMigration;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class CurrencyRegistryTest {
    private static final long SHARD_MAX = 9_000_000_000_000_000L;

    private static Currency tokens(String id, int decimals) {
        return new Currency(id, "Token", "Tokens", "T", decimals, 0L, 1_000_000L, true);
    }

    @Test
    void defaultCurrencyIsRegisteredFirstWithZeroDecimals() {
        var registry = new CurrencyRegistry(Currency.defaultShards(SHARD_MAX));

        assertThat(registry.defaultCurrency().id()).isEqualTo("donutshards:shards");
        assertThat(registry.all()).extracting(Currency::id).containsExactly("donutshards:shards");
        assertThat(registry.require("donutshards:shards").decimals()).isZero();
        assertThat(registry.require("donutshards:shards").maximumBalance()).isEqualTo(SHARD_MAX);
    }

    @Test
    void defaultIdMatchesTheMigrationConstant() {
        assertThat(CurrencyId.DEFAULT).isEqualTo(CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
    }

    @Test
    void registersAdditionalCurrenciesKeepingOrderAndOwnSettings() {
        var registry = new CurrencyRegistry(Currency.defaultShards(SHARD_MAX));
        registry.register(new Currency("donutshards:tokens", "Token", "Tokens", "T", 2, 500L, 2_000_000L, true));
        registry.register(tokens("other.plugin:gems", 0));

        assertThat(registry.all()).extracting(Currency::id)
                .containsExactly("donutshards:shards", "donutshards:tokens", "other.plugin:gems");
        var found = registry.require("donutshards:tokens");
        assertThat(found.decimals()).isEqualTo(2);
        assertThat(found.startingBalance()).isEqualTo(500L);
        assertThat(found.maximumBalance()).isEqualTo(2_000_000L);
        assertThat(registry.require("donutshards:shards").decimals()).isZero();
    }

    @Test
    void rejectsDuplicateIdsAndKeepsTheFirstRegistration() {
        var registry = new CurrencyRegistry(Currency.defaultShards(SHARD_MAX));
        registry.register(tokens("donutshards:tokens", 2));

        assertThatThrownBy(() -> registry.register(tokens("donutshards:tokens", 0)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already registered");
        assertThatThrownBy(() -> registry.register(Currency.defaultShards(5L)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already registered");
        assertThat(registry.require("donutshards:tokens").decimals()).isEqualTo(2);
        assertThat(registry.all()).hasSize(2);
    }

    @Test
    void rejectsInvalidIds() {
        var tooLong = "a".repeat(40) + ":" + "b".repeat(30);
        for (var bad : new String[]{"Shards", "shards", "Donutshards:shards", "donutshards:", ":shards", "donut shards:x", "a:b:c", tooLong, ""}) {
            assertThatThrownBy(() -> tokens(bad, 0)).as("id '%s'", bad)
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid currency id");
        }
        assertThatThrownBy(() -> new Currency(null, "A", "As", "", 0, 0L, 10L, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CurrencyId.isValid("my_plugin.v2:gold/coin-1")).isTrue();
    }

    @Test
    void unknownCurrenciesAreReportedClearly() {
        var registry = new CurrencyRegistry(Currency.defaultShards(SHARD_MAX));

        assertThat(registry.find("donutshards:missing")).isEmpty();
        assertThat(registry.find(null)).isEmpty();
        assertThatThrownBy(() -> registry.require("donutshards:missing"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown currency");
    }

    @Test
    void defaultCurrencyMustBeTheShardIdEnabledWithZeroDecimals() {
        assertThatThrownBy(() -> new CurrencyRegistry(new Currency("donutshards:shards", "Shard", "Shards", "", 2, 0L, 100L, true)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0 decimals");
        assertThatThrownBy(() -> new CurrencyRegistry(new Currency("donutshards:shards", "Shard", "Shards", "", 0, 0L, 100L, false)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("disabled");
        assertThatThrownBy(() -> new CurrencyRegistry(tokens("donutshards:tokens", 0)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("donutshards:shards");
    }

    @Test
    void amountsAreExactMinorUnitsAndNeverRounded() {
        var cents = tokens("donutshards:tokens", 2);

        assertThat(cents.toMinorUnits(new BigDecimal("12.34"))).isEqualTo(1234L);
        assertThat(cents.toMinorUnits(new BigDecimal("12.3"))).isEqualTo(1230L);
        assertThat(cents.toMinorUnits(new BigDecimal("12.30"))).isEqualTo(1230L);
        assertThat(cents.toMinorUnits(new BigDecimal("0.1").add(new BigDecimal("0.2")))).isEqualTo(30L);
        assertThatThrownBy(() -> cents.toMinorUnits(new BigDecimal("12.345"))).isInstanceOf(ArithmeticException.class);

        assertThat(cents.toMinorUnits(new BigDecimal("92233720368547758.07"))).isEqualTo(Long.MAX_VALUE);
        assertThatThrownBy(() -> cents.toMinorUnits(new BigDecimal("92233720368547758.08"))).isInstanceOf(ArithmeticException.class);

        assertThat(cents.toDecimal(5L)).isEqualByComparingTo("0.05");
        assertThat(cents.format(1234L)).isEqualTo("12.34");
        assertThat(cents.format(5L)).isEqualTo("0.05");

        var whole = tokens("donutshards:gems", 0);
        assertThat(whole.toMinorUnits(new BigDecimal("7"))).isEqualTo(7L);
        assertThat(whole.format(7L)).isEqualTo("7");
        assertThatThrownBy(() -> whole.toMinorUnits(new BigDecimal("7.5"))).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void currencySettingsAreValidated() {
        var id = "donutshards:tokens";
        assertThatThrownBy(() -> new Currency(id, "T", "Ts", "", 9, 0L, 10L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Currency(id, "T", "Ts", "", -1, 0L, 10L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Currency(id, " ", "Ts", "", 0, 0L, 10L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Currency(id, "T", "", "", 0, 0L, 10L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Currency(id, "T", "Ts", null, 0, 0L, 10L, true)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Currency(id, "T", "Ts", "", 0, 0L, 0L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Currency(id, "T", "Ts", "", 0, 11L, 10L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Currency(id, "T", "Ts", "", 0, -1L, 10L, true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(List.of(0, 8)).allSatisfy(d -> assertThat(tokens(id, d).decimals()).isEqualTo(d));
    }
}
