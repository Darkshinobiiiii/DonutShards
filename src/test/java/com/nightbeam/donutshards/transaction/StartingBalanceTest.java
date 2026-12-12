package com.nightbeam.donutshards.transaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightbeam.donutshards.currency.Currency;
import com.nightbeam.donutshards.currency.CurrencyId;
import com.nightbeam.donutshards.currency.CurrencyRegistry;
import com.nightbeam.donutshards.currency.CurrencyStore;
import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import com.nightbeam.donutshards.model.MutationContext;
import com.nightbeam.donutshards.model.ShardTransaction;
import com.nightbeam.donutshards.model.TransactionType;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StartingBalanceTest {
    private static final String SHARDS = CurrencyId.DEFAULT;
    private static final String TOKENS = "donutshards:tokens";
    private static final String BONUS = "donutshards:bonus";

    @TempDir
    Path directory;

    private DatabaseManager database;
    private TransactionRepository repository;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void openDatabase() throws Exception {
        database = new DatabaseManager(
                new DatabaseConfig(DatabaseConfig.Type.SQLITE, "starting-balance-test.db", "", 0, "", "", "", 1, 5000),
                directory);
        database.migrate();
        var registry = new CurrencyRegistry(Currency.defaultShards(9_000_000_000_000_000L));
        // Tokens have 2 decimals, so 1_000 minor units are 10.00 tokens.
        registry.register(new Currency(TOKENS, "Token", "Tokens", "T", 2, 1_000L, 5_000L, true));
        registry.register(new Currency(BONUS, "Bonus", "Bonuses", "", 0, 100L, 150L, true));
        new CurrencyStore(database).sync(registry.all());
        repository = new TransactionRepository(database, "test", registry);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private static MutationContext ctx(String key) {
        return new MutationContext(TransactionType.ADMIN_GIVE, "test", null, key, Map.of());
    }

    private long ledgerSum(UUID player, String currency) throws Exception {
        return repository.history(player, currency, 100, 0).stream().mapToLong(ShardTransaction::amount).sum();
    }

    @Test
    void aNewAccountStartsWithTheStartingBalanceAndTheHistoryShowsIt() throws Exception {
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_000L);

        var history = repository.history(alice, TOKENS, 10, 0);
        assertThat(history).hasSize(1);
        var row = history.get(0);
        assertThat(row.type()).isEqualTo(TransactionType.STARTING_BALANCE);
        assertThat(row.amount()).isEqualTo(1_000L);
        assertThat(row.previousBalance()).isEqualTo(0L);
        assertThat(row.newBalance()).isEqualTo(1_000L);

        var statistics = repository.statistics(alice, TOKENS);
        assertThat(statistics.balance()).isEqualTo(1_000L);
        assertThat(statistics.totalEarned()).isEqualTo(1_000L);
        assertThat(statistics.totalSpent()).isEqualTo(0L);
    }

    @Test
    void theStartingBalanceIsGrantedOnlyOnce() throws Exception {
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_000L);
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_000L);
        assertThat(repository.statistics(alice, TOKENS).balance()).isEqualTo(1_000L);
        repository.touch(alice, "Alice");
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_000L);

        assertThat(repository.history(alice, TOKENS, 10, 0)).hasSize(1);
    }

    @Test
    void aCurrencyWithoutAStartingBalanceWritesNoLedgerRow() throws Exception {
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(0L);
        repository.touch(alice, "Alice");

        assertThat(repository.history(alice, SHARDS, 10, 0)).isEmpty();
        assertThat(repository.history(alice, 10, 0)).isEmpty();
    }

    @Test
    void eachCurrencyUsesItsOwnStartingBalance() throws Exception {
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_000L);
        assertThat(repository.balance(alice, BONUS)).isEqualTo(100L);
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(0L);

        assertThat(repository.history(alice, TOKENS, 10, 0)).extracting(ShardTransaction::amount).containsExactly(1_000L);
        assertThat(repository.history(alice, BONUS, 10, 0)).extracting(ShardTransaction::amount).containsExactly(100L);
        assertThat(repository.history(alice, SHARDS, 10, 0)).isEmpty();
    }

    @Test
    void anOperationOnANewAccountBuildsOnTheStartingBalance() throws Exception {
        var result = repository.mutate(alice, TOKENS, null, 500, ctx("m1"));

        assertThat(result.success()).isTrue();
        assertThat(result.transaction().previousBalance()).isEqualTo(1_000L);
        assertThat(result.transaction().newBalance()).isEqualTo(1_500L);
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_500L);
        assertThat(repository.history(alice, TOKENS, 10, 0)).extracting(ShardTransaction::type)
                .containsExactlyInAnyOrder(TransactionType.STARTING_BALANCE, TransactionType.ADMIN_GIVE);
        assertThat(ledgerSum(alice, TOKENS)).isEqualTo(1_500L);

        var replay = repository.mutate(alice, TOKENS, null, 500, ctx("m1"));
        assertThat(replay.success()).isTrue();
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_500L);
        assertThat(repository.history(alice, TOKENS, 10, 0)).hasSize(2);
    }

    @Test
    void settingABalanceKeepsTheLedgerAddingUp() throws Exception {
        var result = repository.mutate(alice, TOKENS, 200L, 0, ctx("s1"));

        assertThat(result.success()).isTrue();
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(200L);
        assertThat(ledgerSum(alice, TOKENS)).isEqualTo(200L);
        var statistics = repository.statistics(alice, TOKENS);
        assertThat(statistics.totalEarned()).isEqualTo(1_000L);
        assertThat(statistics.totalSpent()).isEqualTo(800L);
    }

    @Test
    void aTransferCreditsANewRecipientsStartingBalanceToo() throws Exception {
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(1_000L);

        var result = repository.transfer(alice, bob, TOKENS, 300, 0, ctx("t1"));

        assertThat(result.success()).isTrue();
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(700L);
        assertThat(repository.balance(bob, TOKENS)).isEqualTo(1_300L);
        assertThat(repository.history(bob, TOKENS, 10, 0)).extracting(ShardTransaction::type)
                .containsExactlyInAnyOrder(TransactionType.STARTING_BALANCE, TransactionType.PLAYER_TRANSFER);
        assertThat(ledgerSum(bob, TOKENS)).isEqualTo(1_300L);
        assertThat(ledgerSum(alice, TOKENS)).isEqualTo(700L);
    }

    @Test
    void theMaximumBalanceStillApplies() throws Exception {
        var over = repository.mutate(alice, BONUS, null, 60, ctx("b1"));

        assertThat(over.success()).isFalse();
        assertThat(over.reason()).isEqualTo("balance_limit");
        assertThat(repository.balance(alice, BONUS)).isEqualTo(100L);
    }

    @Test
    void accountsThatAlreadyExistAreNotChangedWhenAStartingBalanceIsAdded() throws Exception {
        var before = new CurrencyRegistry(Currency.defaultShards(9_000_000_000_000_000L));
        before.register(new Currency(TOKENS, "Token", "Tokens", "T", 2, 0L, 5_000L, true));
        var oldRepository = new TransactionRepository(database, "test", before);
        assertThat(oldRepository.balance(alice, TOKENS)).isEqualTo(0L);

        assertThat(repository.balance(alice, TOKENS)).isEqualTo(0L);
        assertThat(repository.history(alice, TOKENS, 10, 0)).isEmpty();
        assertThat(repository.balance(bob, TOKENS)).isEqualTo(1_000L);
    }
}
