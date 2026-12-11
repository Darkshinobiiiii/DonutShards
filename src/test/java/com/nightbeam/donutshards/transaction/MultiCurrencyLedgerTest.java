package com.nightbeam.donutshards.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightbeam.donutshards.currency.Currency;
import com.nightbeam.donutshards.currency.CurrencyId;
import com.nightbeam.donutshards.currency.CurrencyRegistry;
import com.nightbeam.donutshards.currency.CurrencyStore;
import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import com.nightbeam.donutshards.model.LeaderboardEntry;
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

class MultiCurrencyLedgerTest {
    private static final String SHARDS = CurrencyId.DEFAULT;
    private static final String TOKENS = "donutshards:tokens";
    private static final String LEGACY = "donutshards:legacy";

    @TempDir
    Path directory;

    private DatabaseManager database;
    private TransactionRepository repository;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();

    @BeforeEach
    void openDatabase() throws Exception {
        database = new DatabaseManager(
                new DatabaseConfig(DatabaseConfig.Type.SQLITE, "multi-currency-test.db", "", 0, "", "", "", 1, 5000),
                directory);
        database.migrate();
        var registry = new CurrencyRegistry(Currency.defaultShards(9_000_000_000_000_000L));
        registry.register(new Currency(TOKENS, "Token", "Tokens", "T", 2, 0L, 5_000L, true));
        registry.register(new Currency(LEGACY, "Old", "Olds", "", 0, 0L, 1_000L, false));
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

    private void give(UUID player, String currency, long amount, String key) throws Exception {
        assertThat(repository.mutate(player, currency, null, amount, ctx(key)).success()).isTrue();
    }

    @Test
    void balancesAreIndependentPerCurrency() throws Exception {
        give(alice, SHARDS, 100, "a1");
        give(alice, TOKENS, 250, "a2");

        assertThat(repository.balance(alice, SHARDS)).isEqualTo(100L);
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(250L);
        assertThat(repository.balance(alice)).isEqualTo(100L);
        assertThat(repository.balance(bob, TOKENS)).isEqualTo(0L);
    }

    @Test
    void totalsAndHistoryAreTrackedPerCurrency() throws Exception {
        give(alice, SHARDS, 100, "h1");
        give(alice, TOKENS, 300, "h2");
        assertThat(repository.mutate(alice, TOKENS, null, -50, ctx("h3")).success()).isTrue();

        var tokens = repository.statistics(alice, TOKENS);
        assertThat(tokens.balance()).isEqualTo(250L);
        assertThat(tokens.totalEarned()).isEqualTo(300L);
        assertThat(tokens.totalSpent()).isEqualTo(50L);
        var shards = repository.statistics(alice, SHARDS);
        assertThat(shards.balance()).isEqualTo(100L);
        assertThat(shards.totalEarned()).isEqualTo(100L);
        assertThat(shards.totalSpent()).isEqualTo(0L);

        assertThat(repository.history(alice, TOKENS, 10, 0)).hasSize(2);
        assertThat(repository.history(alice, SHARDS, 10, 0)).extracting(ShardTransaction::amount).containsExactly(100L);
        assertThat(repository.history(alice, 10, 0)).hasSize(1);
    }

    @Test
    void eachCurrencyEnforcesItsOwnMaximum() throws Exception {
        give(alice, TOKENS, 5_000, "m1");

        var over = repository.mutate(alice, TOKENS, null, 1, ctx("m2"));
        assertThat(over.success()).isFalse();
        assertThat(over.reason()).isEqualTo("balance_limit");

        give(alice, SHARDS, 5_001, "m3");
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(5_000L);
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(5_001L);
    }

    @Test
    void leaderboardsAreRankedPerCurrency() throws Exception {
        give(alice, TOKENS, 50, "l1");
        give(bob, TOKENS, 300, "l2");
        give(carol, TOKENS, 100, "l3");
        give(alice, SHARDS, 900, "l4");
        give(bob, SHARDS, 10, "l5");

        assertThat(repository.topBalances(TOKENS, 10)).extracting(LeaderboardEntry::player)
                .containsExactly(bob, carol, alice);
        assertThat(repository.topBalances(TOKENS, 10)).extracting(LeaderboardEntry::balance)
                .containsExactly(300L, 100L, 50L);
        assertThat(repository.topBalances(SHARDS, 2)).extracting(LeaderboardEntry::player)
                .containsExactly(alice, bob);
        assertThat(repository.topBalances(10)).extracting(LeaderboardEntry::player).startsWith(alice, bob);
    }

    @Test
    void transfersStayInsideOneCurrency() throws Exception {
        give(alice, SHARDS, 1_000, "t1");
        give(alice, TOKENS, 1_000, "t2");
        give(carol, SHARDS, 5_000, "t3");

        var result = repository.transfer(alice, bob, TOKENS, 300, 0, ctx("t4"));

        assertThat(result.success()).isTrue();
        assertThat(result.amount()).isEqualTo(300L);
        assertThat(result.tax()).isEqualTo(0L);
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(700L);
        assertThat(repository.balance(bob, TOKENS)).isEqualTo(300L);
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(1_000L);
        assertThat(repository.balance(bob, SHARDS)).isEqualTo(0L);
        assertThat(repository.history(bob, TOKENS, 10, 0)).hasSize(1);
        assertThat(repository.history(bob, SHARDS, 10, 0)).isEmpty();

        var poor = repository.transfer(carol, alice, TOKENS, 1, 0, ctx("t5"));
        assertThat(poor.success()).isFalse();
        assertThat(poor.reason()).isEqualTo("insufficient_balance");
        assertThat(repository.balance(carol, SHARDS)).isEqualTo(5_000L);
    }

    @Test
    void disabledCurrenciesRejectOperationsButCanStillBeRead() throws Exception {
        var mutation = repository.mutate(alice, LEGACY, null, 5, ctx("d1"));
        assertThat(mutation.success()).isFalse();
        assertThat(mutation.reason()).isEqualTo("currency_disabled");

        var transfer = repository.transfer(alice, bob, LEGACY, 1, 0, ctx("d2"));
        assertThat(transfer.success()).isFalse();
        assertThat(transfer.reason()).isEqualTo("currency_disabled");

        assertThat(repository.balance(alice, LEGACY)).isEqualTo(0L);
    }

    @Test
    void unknownCurrenciesAreRejected() {
        assertThatThrownBy(() -> repository.balance(alice, "donutshards:nope")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.mutate(alice, "donutshards:nope", null, 1, ctx("u1")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anIdempotencyKeyCannotBeReusedForAnotherCurrency() throws Exception {
        give(alice, SHARDS, 10, "same-key");

        var other = repository.mutate(alice, TOKENS, null, 10, ctx("same-key"));
        assertThat(other.success()).isFalse();
        assertThat(other.reason()).isEqualTo("idempotency_key_reused");
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(0L);

        var again = repository.mutate(alice, SHARDS, null, 10, ctx("same-key"));
        assertThat(again.success()).isTrue();
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(10L);
    }

    @Test
    void aReplayedTransferReportsTheOriginalAmountAndTax() throws Exception {
        give(alice, SHARDS, 1_000, "r1");

        var first = repository.transfer(alice, bob, SHARDS, 100, 1_000, ctx("r2"));
        assertThat(first.success()).isTrue();
        assertThat(first.amount()).isEqualTo(100L);
        assertThat(first.tax()).isEqualTo(10L);

        var replay = repository.transfer(alice, bob, SHARDS, 100, 1_000, ctx("r2"));
        assertThat(replay.success()).isTrue();
        assertThat(replay.amount()).isEqualTo(100L);
        assertThat(replay.tax()).isEqualTo(10L);
        assertThat(replay.correlationId()).isEqualTo(first.correlationId());
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(890L);
        assertThat(repository.balance(bob, SHARDS)).isEqualTo(100L);
    }

    @Test
    void overflowIsAFailureResultNotACrash() throws Exception {
        give(alice, SHARDS, 5, "o1");

        var huge = repository.mutate(alice, SHARDS, null, Long.MAX_VALUE, ctx("o2"));
        assertThat(huge.success()).isFalse();
        assertThat(huge.reason()).isEqualTo("balance_limit");

        var transfer = repository.transfer(alice, bob, SHARDS, Long.MAX_VALUE, 10_000, ctx("o3"));
        assertThat(transfer.success()).isFalse();

        var negativeTax = repository.transfer(alice, bob, SHARDS, 1, -1, ctx("o4"));
        assertThat(negativeTax.success()).isFalse();
        assertThat(negativeTax.reason()).isEqualTo("invalid_transfer");

        assertThat(repository.balance(alice, SHARDS)).isEqualTo(5L);
        assertThat(repository.balance(bob, SHARDS)).isEqualTo(0L);
    }
}
