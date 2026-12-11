package com.nightbeam.donutshards.database.migration;

import com.nightbeam.donutshards.database.DatabaseConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.UUID;

/** Schema V2: introduces the default currency account without deleting legacy data. */
public final class CurrencySchemaMigration {
    public static final String DEFAULT_CURRENCY_ID = "donutshards:shards";

    // Update this descriptor whenever the meaning or shape of migration V2 changes.
    private static final String CHECKSUM_DESCRIPTOR = """
            V2 currencies(id,decimals,created_at);
            balances(player_uuid,currency_id,balance,total_earned,total_spent,version);
            balances has a currency foreign key and non-negative amount constraints;
            transactions.currency_id defaults to donutshards:shards;
            copy each player's balance, total_earned, total_spent and version;
            preserve players and all transaction rows;
            """;

    private CurrencySchemaMigration() {
    }

    public static String checksum() {
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(CHECKSUM_DESCRIPTOR.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime.", impossible);
        }
    }

    /**
     * Creates a consistent SQLite snapshot before the first V2 attempt.
     * MariaDB migrations are non-destructive and are documented for an
     * administrator-managed mysqldump backup.
     */
    public static void createSqliteBackup(Connection connection, Path dataFolder) throws SQLException {
        try {
            var backupDirectory = dataFolder.resolve("backups");
            Files.createDirectories(backupDirectory);
            var backup = backupDirectory.resolve("donutshards-v1-to-v2-" + UUID.randomUUID() + ".db");
            var escapedPath = backup.toAbsolutePath().toString().replace("'", "''");
            try (Statement statement = connection.createStatement()) {
                statement.execute("VACUUM INTO '" + escapedPath + "'");
            }
            if (!Files.isRegularFile(backup) || Files.size(backup) == 0) {
                throw new SQLException("SQLite pre-migration backup was not created or is empty: " + backup);
            }
        } catch (IOException error) {
            throw new SQLException("Could not create the SQLite pre-migration backup.", error);
        }
    }

    public static void apply(Connection connection, DatabaseConfig.Type type) throws SQLException {
        verifyLegacyColumns(connection);
        createCurrencyTables(connection);
        ensureTransactionCurrencyColumn(connection, type);
        ensureDefaultCurrency(connection);
        verifyDefaultCurrencyDecimals(connection);
        copyLegacyBalances(connection);
        ensureIndexes(connection, type);
        verifyMigratedData(connection);
    }

    private static void verifyLegacyColumns(Connection connection) throws SQLException {
        // Fail before making changes if the database is not the known 2.0.0 schema.
        try (var statement = connection.createStatement()) {
            statement.executeQuery("""
                    SELECT uuid, last_name, balance, total_earned, total_spent, reward_streak, afk_seconds, version
                    FROM players WHERE 1=0
                    """).close();
            statement.executeQuery("""
                    SELECT id, correlation_id, player_uuid, related_uuid, type, amount, previous_balance,
                           new_balance, source, created_at, server_id, administrator_uuid, metadata,
                           idempotency_key, rolled_back
                    FROM transactions WHERE 1=0
                    """).close();
        } catch (SQLException error) {
            throw new SQLException(
                    "The database does not match the DonutShards 2.0.0 schema; no currency migration was applied.",
                    error);
        }
    }

    private static void createCurrencyTables(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS currencies (
                        id VARCHAR(64) PRIMARY KEY,
                        decimals INTEGER NOT NULL CHECK (decimals BETWEEN 0 AND 8),
                        created_at BIGINT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS balances (
                        player_uuid VARCHAR(36) NOT NULL,
                        currency_id VARCHAR(64) NOT NULL,
                        balance BIGINT NOT NULL DEFAULT 0 CHECK (balance >= 0),
                        total_earned BIGINT NOT NULL DEFAULT 0 CHECK (total_earned >= 0),
                        total_spent BIGINT NOT NULL DEFAULT 0 CHECK (total_spent >= 0),
                        version BIGINT NOT NULL DEFAULT 0,
                        PRIMARY KEY (player_uuid, currency_id),
                        CONSTRAINT fk_balances_currency FOREIGN KEY (currency_id) REFERENCES currencies(id)
                    )
                    """);
        }
    }

    private static void ensureTransactionCurrencyColumn(Connection connection, DatabaseConfig.Type type)
            throws SQLException {
        if (!columnExists(connection, type, "transactions", "currency_id")) {
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("ALTER TABLE transactions ADD COLUMN currency_id VARCHAR(64) "
                        + "NOT NULL DEFAULT '" + DEFAULT_CURRENCY_ID + "'");
            }
        }
    }

    private static boolean columnExists(Connection connection, DatabaseConfig.Type type, String table, String column)
            throws SQLException {
        if (type == DatabaseConfig.Type.SQLITE) {
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("PRAGMA table_info('" + table + "')")) {
                while (rows.next()) {
                    if (column.equalsIgnoreCase(rows.getString("name"))) {
                        return true;
                    }
                }
                return false;
            }
        }

        try (var query = connection.prepareStatement("""
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?
                """)) {
            query.setString(1, table);
            query.setString(2, column);
            try (var rows = query.executeQuery()) {
                return rows.next() && rows.getLong(1) > 0;
            }
        }
    }

    private static void ensureDefaultCurrency(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("""
                INSERT INTO currencies(id, decimals, created_at)
                SELECT ?, 0, ? WHERE NOT EXISTS (SELECT 1 FROM currencies WHERE id = ?)
                """)) {
            query.setString(1, DEFAULT_CURRENCY_ID);
            query.setLong(2, System.currentTimeMillis());
            query.setString(3, DEFAULT_CURRENCY_ID);
            query.executeUpdate();
        }
    }

    private static void verifyDefaultCurrencyDecimals(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("SELECT decimals FROM currencies WHERE id=?")) {
            query.setString(1, DEFAULT_CURRENCY_ID);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Default DonutShards currency was not created.");
                }
                if (rows.getInt("decimals") != 0) {
                    throw new SQLException("The existing " + DEFAULT_CURRENCY_ID
                            + " currency has a non-zero decimal setting; refusing to rescale stored balances.");
                }
            }
        }
    }

    private static void copyLegacyBalances(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("""
                INSERT INTO balances(player_uuid, currency_id, balance, total_earned, total_spent, version)
                SELECT p.uuid, ?, p.balance, p.total_earned, p.total_spent, p.version
                FROM players p
                LEFT JOIN balances b
                  ON b.player_uuid = p.uuid AND b.currency_id = ?
                WHERE b.player_uuid IS NULL
                """)) {
            query.setString(1, DEFAULT_CURRENCY_ID);
            query.setString(2, DEFAULT_CURRENCY_ID);
            query.executeUpdate();
        }
    }

    private static void ensureIndexes(Connection connection, DatabaseConfig.Type type) throws SQLException {
        if (!indexExists(connection, type, "balances", "idx_balances_top")) {
            try (var statement = connection.createStatement()) {
                statement.executeUpdate(
                        "CREATE INDEX idx_balances_top ON balances(currency_id, balance, player_uuid)");
            }
        }
        if (!indexExists(connection, type, "transactions", "idx_transactions_player_currency_time")) {
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("CREATE INDEX idx_transactions_player_currency_time "
                        + "ON transactions(player_uuid, currency_id, created_at)");
            }
        }
    }

    private static boolean indexExists(Connection connection, DatabaseConfig.Type type, String table, String index)
            throws SQLException {
        if (type == DatabaseConfig.Type.SQLITE) {
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("PRAGMA index_list('" + table + "')")) {
                while (rows.next()) {
                    if (index.equalsIgnoreCase(rows.getString("name"))) {
                        return true;
                    }
                }
                return false;
            }
        }

        try (var query = connection.prepareStatement("""
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ?
                """)) {
            query.setString(1, table);
            query.setString(2, index);
            try (var rows = query.executeQuery()) {
                return rows.next() && rows.getLong(1) > 0;
            }
        }
    }

    private static void verifyMigratedData(Connection connection) throws SQLException {
        var legacy = snapshot(connection,
                "SELECT COUNT(*), COALESCE(SUM(balance), 0), COALESCE(SUM(total_earned), 0), "
                        + "COALESCE(SUM(total_spent), 0) FROM players", null);
        var migrated = snapshot(connection,
                "SELECT COUNT(*), COALESCE(SUM(balance), 0), COALESCE(SUM(total_earned), 0), "
                        + "COALESCE(SUM(total_spent), 0) FROM balances WHERE currency_id=?", DEFAULT_CURRENCY_ID);

        if (!legacy.equals(migrated)) {
            throw new SQLException("Currency migration verification failed. Legacy players=" + legacy
                    + ", migrated default-currency balances=" + migrated
                    + ". The V2 schema version was not recorded.");
        }

        try (var query = connection.prepareStatement("""
                SELECT COUNT(*)
                FROM players p
                LEFT JOIN balances b ON b.player_uuid=p.uuid AND b.currency_id=?
                WHERE b.player_uuid IS NULL OR b.balance<>p.balance OR b.total_earned<>p.total_earned
                   OR b.total_spent<>p.total_spent OR b.version<>p.version
                """)) {
            query.setString(1, DEFAULT_CURRENCY_ID);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != 0) {
                    throw new SQLException("One or more player balances or lifetime totals were not copied exactly.");
                }
            }
        }

        try (var query = connection.prepareStatement("""
                SELECT COUNT(*)
                FROM balances b
                LEFT JOIN players p ON p.uuid=b.player_uuid
                WHERE b.currency_id=? AND p.uuid IS NULL
                """)) {
            query.setString(1, DEFAULT_CURRENCY_ID);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != 0) {
                    throw new SQLException("The default currency contains accounts with no legacy player row.");
                }
            }
        }

        try (var query = connection.prepareStatement(
                "SELECT COUNT(*) FROM transactions WHERE currency_id IS NULL OR currency_id <> ?")) {
            query.setString(1, DEFAULT_CURRENCY_ID);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != 0) {
                    throw new SQLException("Some transaction rows do not have the default currency ID.");
                }
            }
        }
    }

    private static Snapshot snapshot(Connection connection, String sql, String currencyId) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            if (currencyId != null) {
                query.setString(1, currencyId);
            }
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Could not verify migrated balance totals.");
                }
                return new Snapshot(rows.getLong(1), rows.getLong(2), rows.getLong(3), rows.getLong(4));
            }
        }
    }

    private record Snapshot(long count, long balance, long totalEarned, long totalSpent) {
    }
}
