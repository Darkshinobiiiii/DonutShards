package com.nightbeam.donutshards.currency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CurrencyStoreTest {
    private static final String TOKENS = "donutshards:tokens";

    @TempDir
    Path directory;

    private DatabaseManager database;
    private CurrencyStore store;

    @BeforeEach
    void openDatabase() throws Exception {
        database = new DatabaseManager(
                new DatabaseConfig(DatabaseConfig.Type.SQLITE, "currency-store-test.db", "", 0, "", "", "", 1, 5000),
                directory);
        database.migrate();
        store = new CurrencyStore(database);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private static Currency shards() {
        return Currency.defaultShards(9_000_000_000_000_000L);
    }

    private static Currency tokens(int decimals) {
        return new Currency(TOKENS, "Token", "Tokens", "T", decimals, 0L, 1_000_000L, true);
    }

    @Test
    void migrationAlreadyStoresTheDefaultCurrencyWithZeroDecimals() throws Exception {
        assertThat(store.stored()).containsOnlyKeys(CurrencyId.DEFAULT).containsEntry(CurrencyId.DEFAULT, 0);
        assertThat(store.sync(List.of(shards()))).isEmpty();
    }

    @Test
    void storesNewCurrenciesAndPinsTheirDecimals() throws Exception {
        var notRegistered = store.sync(List.of(shards(), tokens(2)));

        assertThat(notRegistered).isEmpty();
        assertThat(store.stored()).hasSize(2)
                .containsEntry(CurrencyId.DEFAULT, 0)
                .containsEntry(TOKENS, 2);
    }

    @Test
    void syncingTwiceChangesNothing() throws Exception {
        store.sync(List.of(shards(), tokens(2)));
        store.sync(List.of(shards(), tokens(2)));

        assertThat(store.stored()).hasSize(2).containsEntry(TOKENS, 2);
    }

    @Test
    void refusesConfiguredDecimalsThatDifferFromTheStoredOnes() throws Exception {
        store.sync(List.of(shards(), tokens(2)));

        assertThatThrownBy(() -> store.sync(List.of(shards(), tokens(4))))
                .isInstanceOf(CurrencyConflictException.class)
                .hasMessageContaining(TOKENS)
                .hasMessageContaining("stored with 2 decimals")
                .hasMessageContaining("configured with 4");
        assertThat(store.stored()).containsEntry(TOKENS, 2);
    }

    @Test
    void keepsAndReportsStoredCurrenciesThatAreNoLongerRegistered() throws Exception {
        store.sync(List.of(shards(), tokens(2)));

        var notRegistered = store.sync(List.of(shards()));

        assertThat(notRegistered).containsExactly(TOKENS);
        assertThat(store.stored()).containsEntry(TOKENS, 2);
    }

    @Test
    void aCurrencyThatIsStoredCanBeRegisteredAgainLater() throws Exception {
        store.sync(List.of(shards(), tokens(2)));
        store.sync(List.of(shards()));

        assertThat(store.sync(List.of(shards(), tokens(2)))).isEmpty();
    }
}
