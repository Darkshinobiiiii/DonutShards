package com.nightbeam.donutshards.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightbeam.donutshards.currency.Currency;
import com.nightbeam.donutshards.currency.CurrencyConfig;
import com.nightbeam.donutshards.currency.CurrencyId;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class CurrencyConfigTest {
    private static final String TOKENS = "my.server:tokens";

    private static YamlConfiguration yaml(String text) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(text);
        return config;
    }

    @Test
    void anOldConfigHasOnlyShardsWithItsMaximumBalance() throws Exception {
        var registry = CurrencyConfig.load(yaml("maximum-balance: 500"));

        assertThat(registry.all()).containsExactly(Currency.defaultShards(500L));
    }

    @Test
    void readsAmountsInWholeUnitsAndKeepsDotsInIds() throws Exception {
        var registry = CurrencyConfig.load(yaml("""
                currencies:
                  - id: "my.server:tokens"
                    singular: Token
                    plural: Tokens
                    decimals: 2
                    starting-balance: 12.5
                    maximum-balance: 1000000
                """));

        assertThat(registry.require(TOKENS))
                .isEqualTo(new Currency(TOKENS, "Token", "Tokens", "", 2, 1_250L, 100_000_000L, true));
    }

    @Test
    void refusesEntriesThatCannotBeUsedExactly() {
        var head = "currencies:\n  - {id: \"a:b\", singular: A, plural: As, ";

        assertThatThrownBy(() -> CurrencyConfig.load(yaml(head + "decimals: 1, maximum-balance: 1.25}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("entry 1")
                .hasMessageContaining("maximum-balance");
        assertThatThrownBy(() -> CurrencyConfig.load(yaml(head + "maximun-balance: 5}")))
                .hasMessageContaining("unknown key maximun-balance");
        assertThatThrownBy(() -> CurrencyConfig.load(yaml(head + "}\n  - {id: \"a:b\", singular: A, plural: As}")))
                .hasMessageContaining("entry 2")
                .hasMessageContaining("already registered");
        assertThatThrownBy(() -> CurrencyConfig.load(yaml(
                "currencies:\n  - {id: \"donutshards:shards\", singular: A, plural: As}")))
                .hasMessageContaining("built in");
        assertThatThrownBy(() -> CurrencyConfig.load(yaml("currencies: {a: b}")))
                .hasMessageContaining("must be a list");
    }

    @Test
    void theShippedConfigLoadsAndMergingKeepsAnOperatorsCurrencies() throws Exception {
        var defaults = yaml(new String(getClass().getResourceAsStream("/config.yml").readAllBytes(),
                StandardCharsets.UTF_8));
        assertThat(CurrencyConfig.load(defaults).all()).hasSize(1);

        var existing = yaml("maximum-balance: 500\ncurrencies:\n  - {id: \"a:b\", singular: A, plural: As}");
        YamlKeyMerger.mergeInto("config.yml", existing, defaults);
        var reloaded = yaml(existing.saveToString());

        assertThat(CurrencyConfig.load(reloaded).all()).extracting(Currency::id)
                .containsExactly(CurrencyId.DEFAULT, "a:b");
        assertThat(reloaded.getLong("maximum-balance")).isEqualTo(500L);
    }
}
