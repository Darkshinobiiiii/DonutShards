package com.nightbeam.donutshards.database;

import com.nightbeam.donutshards.model.MutationContext;
import com.nightbeam.donutshards.model.TransactionType;
import com.nightbeam.donutshards.transaction.TransactionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LegacyDatabaseMigrationTest {
    @TempDir
    Path directory;

    private DatabaseManager database;

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void migratesExistingBalancesAndHistoryWithoutChangingLegacyPlayerRows() throws Exception {
        var databaseFile = directory.resolve("legacy.db");
        var zeroBalancePlayer = UUID.randomUUID();
        var regularPlayer = UUID.randomUUID();
        var highBalancePlayer = UUID.randomUUID();

        createLegacyV1Database(databaseFile, zeroBalancePlayer, regularPlayer, highBalancePlayer);

        database = new DatabaseManager(
                new DatabaseConfig(DatabaseConfig.Type.SQLITE, "legacy.db", "", 0, "", "", "", 1, 5000),
                directory);
        database.migrate();

        try (var connection = database.connection();
             var query = connection.prepareStatement("""
                     SELECT balance, total_earned, total_spent, version
                     FROM balances WHERE player_uuid=? AND currency_id='donutshards:shards'
                     """)) {
            query.setString(1, regularPlayer.toString());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong("balance")).isEqualTo(1250);
                assertThat(rows.getLong("total_earned")).isEqualTo(3000);
                assertThat(rows.getLong("total_spent")).isEqualTo(1750);
                assertThat(rows.getLong("version")).isEqualTo(7);
            }
        }

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT COUNT(*), COALESCE(SUM(balance),0), COALESCE(SUM(total_earned),0),
                            COALESCE(SUM(total_spent),0)
                     FROM balances WHERE currency_id='donutshards:shards'
                     """)) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getLong(1)).isEqualTo(3);
            assertThat(rows.getLong(2)).isEqualTo(9_000_000_000_001_250L);
            assertThat(rows.getLong(3)).isEqualTo(9_000_000_000_004_250L);
            assertThat(rows.getLong(4)).isEqualTo(1_750L);
        }

        try (var connection = database.connection();
             var query = connection.prepareStatement("SELECT balance, total_earned, total_spent FROM players WHERE uuid=?")) {
            query.setString(1, regularPlayer.toString());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong("balance")).isEqualTo(1250);
                assertThat(rows.getLong("total_earned")).isEqualTo(3000);
                assertThat(rows.getLong("total_spent")).isEqualTo(1750);
            }
        }

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT COUNT(*), SUM(CASE WHEN rolled_back=1 THEN 1 ELSE 0 END),
                            SUM(CASE WHEN currency_id='donutshards:shards' THEN 1 ELSE 0 END)
                     FROM transactions
                     """)) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getLong(1)).isEqualTo(2);
            assertThat(rows.getLong(2)).isEqualTo(1);
            assertThat(rows.getLong(3)).isEqualTo(2);
        }

        var repository = new TransactionRepository(database, "test", 9_000_000_000_000_000L);
        assertThat(repository.balance(regularPlayer)).isEqualTo(1250);
        assertThat(repository.statistics(regularPlayer).totalEarned()).isEqualTo(3000);
        assertThat(repository.topBalances(3).get(0).player()).isEqualTo(highBalancePlayer);
        assertThat(repository.history(regularPlayer, 10, 0)).hasSize(1);

        var result = repository.mutate(regularPlayer, null, 50,
                new MutationContext(TransactionType.API, "migration-regression", null, "after-migration", Map.of()));
        assertThat(result.success()).isTrue();
        assertThat(repository.balance(regularPlayer)).isEqualTo(1300);

        // The legacy columns are deliberately kept as a safety/reference copy and are no longer written.
        try (var connection = database.connection();
             var query = connection.prepareStatement("SELECT balance FROM players WHERE uuid=?")) {
            query.setString(1, regularPlayer.toString());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong(1)).isEqualTo(1250);
            }
        }

        try (var backups = Files.list(directory.resolve("backups"))) {
            assertThat(backups.filter(path -> path.getFileName().toString().endsWith(".db")).count())
                    .isEqualTo(1L);
        }
    }

    private static void createLegacyV1Database(Path file, UUID zero, UUID regular, UUID rich) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE schema_version (
                        version INTEGER PRIMARY KEY,
                        checksum VARCHAR(64) NOT NULL,
                        applied_at BIGINT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    INSERT INTO schema_version(version, checksum, applied_at)
                    VALUES(1, 'legacy-baseline-v1', 1)
                    """);
            statement.executeUpdate("""
                    CREATE TABLE players (
                        uuid VARCHAR(36) PRIMARY KEY, last_name VARCHAR(16),
                        balance BIGINT NOT NULL DEFAULT 0,
                        total_earned BIGINT NOT NULL DEFAULT 0,
                        total_spent BIGINT NOT NULL DEFAULT 0,
                        last_reward BIGINT NOT NULL DEFAULT 0,
                        reward_streak INTEGER NOT NULL DEFAULT 0,
                        afk_seconds BIGINT NOT NULL DEFAULT 0,
                        version BIGINT NOT NULL DEFAULT 0
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE transactions (
                        id VARCHAR(36) PRIMARY KEY, correlation_id VARCHAR(36) NOT NULL,
                        player_uuid VARCHAR(36) NOT NULL, related_uuid VARCHAR(36),
                        type VARCHAR(32) NOT NULL, amount BIGINT NOT NULL,
                        previous_balance BIGINT NOT NULL, new_balance BIGINT NOT NULL,
                        source VARCHAR(128) NOT NULL, created_at BIGINT NOT NULL,
                        server_id VARCHAR(64) NOT NULL, administrator_uuid VARCHAR(36),
                        metadata TEXT NOT NULL, idempotency_key VARCHAR(128) NOT NULL UNIQUE,
                        rolled_back INTEGER NOT NULL DEFAULT 0
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE shop_limits (
                        scope_key VARCHAR(255) PRIMARY KEY, count BIGINT NOT NULL, resets_at BIGINT NOT NULL
                    )
                    """);
        }

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var insert = connection.prepareStatement("""
                     INSERT INTO players(uuid,last_name,balance,total_earned,total_spent,last_reward,reward_streak,afk_seconds,version)
                     VALUES(?,?,?,?,?,0,0,0,?)
                     """)) {
            addPlayer(insert, zero, "Zero", 0, 0, 0, 0);
            addPlayer(insert, regular, "Regular", 1250, 3000, 1750, 7);
            addPlayer(insert, rich, "Rich", 9_000_000_000_000_000L,
                    9_000_000_000_001_250L, 0, 3);
        }

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             var insert = connection.prepareStatement("""
                     INSERT INTO transactions(
                         id,correlation_id,player_uuid,related_uuid,type,amount,previous_balance,new_balance,
                         source,created_at,server_id,administrator_uuid,metadata,idempotency_key,rolled_back
                     ) VALUES(?,?,?,NULL,?,?,?,?,?,?,'test',NULL,'{}',?,?)
                     """)) {
            addTransaction(insert, regular, "key-one", 1250, 1000, 0);
            addTransaction(insert, rich, "key-two", 100, 1001, 1);
        }
    }

    private static void addPlayer(java.sql.PreparedStatement insert, UUID id, String name,
                                  long balance, long earned, long spent, long version) throws Exception {
        insert.setString(1, id.toString());
        insert.setString(2, name);
        insert.setLong(3, balance);
        insert.setLong(4, earned);
        insert.setLong(5, spent);
        insert.setLong(6, version);
        insert.executeUpdate();
    }

    private static void addTransaction(java.sql.PreparedStatement insert, UUID player, String idempotencyKey,
                                       long amount, long createdAt, int rolledBack) throws Exception {
        insert.setString(1, UUID.randomUUID().toString());
        insert.setString(2, UUID.randomUUID().toString());
        insert.setString(3, player.toString());
        insert.setString(4, TransactionType.REWARD.name());
        insert.setLong(5, amount);
        insert.setLong(6, 0);
        insert.setLong(7, amount);
        insert.setString(8, "reward:test");
        insert.setLong(9, createdAt);
        insert.setString(10, idempotencyKey);
        insert.setInt(11, rolledBack);
        insert.executeUpdate();
    }
}
