package com.nightbeam.donutshards.transaction;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightbeam.donutshards.currency.Currency;
import com.nightbeam.donutshards.currency.CurrencyId;
import com.nightbeam.donutshards.currency.CurrencyRegistry;
import com.nightbeam.donutshards.currency.CurrencyStore;
import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import com.nightbeam.donutshards.model.MutationContext;
import com.nightbeam.donutshards.model.TransactionResult;
import com.nightbeam.donutshards.model.TransactionType;
import com.nightbeam.donutshards.model.TransferResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Many threads against one SQLite database (a pool of one connection, so operations are serialized). These prove the
 * ledger's own rules hold under contention: no lost updates, no double application of a key, no overdraw. They do not
 * prove MariaDB row locking, which is not tested yet.
 */
class ConcurrentLedgerTest {
    private static final String SHARDS = CurrencyId.DEFAULT;
    private static final String TOKENS = "donutshards:tokens";

    @TempDir
    Path directory;

    private DatabaseManager database;
    private TransactionRepository repository;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void openDatabase() throws Exception {
        database = new DatabaseManager(
                new DatabaseConfig(DatabaseConfig.Type.SQLITE, "concurrent-ledger-test.db", "", 0, "", "", "", 1, 30_000),
                directory);
        database.migrate();
        var registry = new CurrencyRegistry(Currency.defaultShards(9_000_000_000_000_000L));
        registry.register(new Currency(TOKENS, "Token", "Tokens", "T", 2, 0L, 1_000_000L, true));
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

    /** Starts {@code threads} tasks at the same moment and returns what each returned. */
    private <T> List<T> runTogether(int threads, IntFunction<Callable<T>> task) throws Exception {
        var executor = Executors.newFixedThreadPool(threads);
        try {
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<T>>();
            for (var i = 0; i < threads; i++) {
                var work = task.apply(i);
                futures.add(executor.submit(() -> {
                    start.await();
                    return work.call();
                }));
            }
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void manyThreadsCreditingOneAccountLoseNothing() throws Exception {
        var successes = this.<Integer>runTogether(8, thread -> () -> {
            var ok = 0;
            for (var n = 0; n < 25; n++) {
                if (repository.mutate(alice, TOKENS, null, 10, ctx("credit-" + thread + "-" + n)).success()) {
                    ok++;
                }
            }
            return ok;
        });

        assertThat(successes).containsOnly(25);
        var statistics = repository.statistics(alice, TOKENS);
        assertThat(statistics.balance()).isEqualTo(2_000L);
        assertThat(statistics.totalEarned()).isEqualTo(2_000L);
        assertThat(repository.history(alice, TOKENS, 100, 0)).hasSize(100);
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(0L);
    }

    @Test
    void theSameKeyFromManyThreadsIsAppliedOnce() throws Exception {
        var results = this.<TransactionResult>runTogether(16,
                thread -> () -> repository.mutate(alice, TOKENS, null, 100, ctx("one-key")));

        assertThat(results).allMatch(TransactionResult::success);
        assertThat(results.stream().map(result -> result.transaction().id()).distinct().count()).isEqualTo(1L);
        assertThat(repository.balance(alice, TOKENS)).isEqualTo(100L);
        assertThat(repository.history(alice, TOKENS, 100, 0)).hasSize(1);
    }

    @Test
    void oppositeTransfersBetweenTwoPlayersConserveMoney() throws Exception {
        assertThat(repository.mutate(alice, SHARDS, null, 1_000, ctx("seed-a")).success()).isTrue();
        assertThat(repository.mutate(bob, SHARDS, null, 1_000, ctx("seed-b")).success()).isTrue();

        var successes = this.<Integer>runTogether(10, thread -> () -> {
            var ok = 0;
            for (var n = 0; n < 10; n++) {
                var key = "swap-" + thread + "-" + n;
                TransferResult result = thread % 2 == 0
                        ? repository.transfer(alice, bob, SHARDS, 10, 0, ctx(key))
                        : repository.transfer(bob, alice, SHARDS, 10, 0, ctx(key));
                if (result.success()) {
                    ok++;
                }
            }
            return ok;
        });

        assertThat(successes).containsOnly(10);
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(1_000L);
        assertThat(repository.balance(bob, SHARDS)).isEqualTo(1_000L);
    }

    @Test
    void concurrentWithdrawalsCanNeverOverdraw() throws Exception {
        assertThat(repository.mutate(alice, SHARDS, null, 100, ctx("seed")).success()).isTrue();

        var results = this.<TransactionResult>runTogether(20,
                thread -> () -> repository.mutate(alice, SHARDS, null, -10, ctx("take-" + thread)));

        assertThat(results.stream().filter(TransactionResult::success).count()).isEqualTo(10L);
        assertThat(results.stream().filter(result -> !result.success()).map(TransactionResult::reason))
                .hasSize(10).containsOnly("insufficient_balance");
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(0L);
    }

    @Test
    void concurrentPurchasesNeverExceedTheLimit() throws Exception {
        assertThat(repository.mutate(alice, SHARDS, null, 1_000, ctx("seed")).success()).isTrue();
        var resetsAt = System.currentTimeMillis() + 3_600_000L;

        var results = this.<TransactionResult>runTogether(10, thread -> () -> repository.limitedRemove(
                alice, SHARDS, 10, ctx("buy-" + thread), "scope-x", 3, resetsAt));

        assertThat(results.stream().filter(TransactionResult::success).count()).isEqualTo(3L);
        assertThat(results.stream().filter(result -> !result.success()).map(TransactionResult::reason))
                .hasSize(7).containsOnly("limit_reached");
        assertThat(repository.balance(alice, SHARDS)).isEqualTo(970L);
    }
}
