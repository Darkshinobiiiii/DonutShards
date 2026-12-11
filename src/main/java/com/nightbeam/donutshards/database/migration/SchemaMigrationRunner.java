package com.nightbeam.donutshards.database.migration;

import com.nightbeam.donutshards.database.DatabaseConfig;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Boots the legacy 2.0.0 schema as V1 and applies later changes in order.
 * The legacy version table was not actually created by 2.0.0, so it is
 * created here when upgrading existing installations.
 */
public final class SchemaMigrationRunner {
    public static final int LEGACY_BASELINE_VERSION = 1;
    public static final int CURRENT_SCHEMA_VERSION = 2;
    private static final String LEGACY_BASELINE_CHECKSUM = "legacy-baseline-v1";

    public void migrate(Connection connection, List<String> baselineStatements, DatabaseConfig.Type type,
                        Path sqliteFile, Path dataFolder) throws SQLException {
        ensureVersionTable(connection);

        int currentVersion = currentVersion(connection);
        if (currentVersion > CURRENT_SCHEMA_VERSION) {
            throw new SQLException("Database schema version " + currentVersion
                    + " is newer than the maximum version supported by this DonutShards build ("
                    + CURRENT_SCHEMA_VERSION + "). Refusing to start to protect player data.");
        }

        if (currentVersion == 0) {
            applyLegacyBaseline(connection, baselineStatements);
            recordVersion(connection, LEGACY_BASELINE_VERSION, LEGACY_BASELINE_CHECKSUM);
            currentVersion = LEGACY_BASELINE_VERSION;
        }

        if (currentVersion == LEGACY_BASELINE_VERSION) {
            applyCurrencyMigration(connection, type, sqliteFile, dataFolder);
            currentVersion = CURRENT_SCHEMA_VERSION;
        }

        if (currentVersion == CURRENT_SCHEMA_VERSION) {
            verifyChecksum(connection, CURRENT_SCHEMA_VERSION, CurrencySchemaMigration.checksum());
        }
    }

    private void applyLegacyBaseline(Connection connection, List<String> baselineStatements) throws SQLException {
        // The original DDL is intentionally kept unchanged so old installations are recognized as the V1 schema.
        try (Statement statement = connection.createStatement()) {
            for (String sql : baselineStatements) {
                statement.executeUpdate(sql);
            }
        }
    }

    private void applyCurrencyMigration(Connection connection, DatabaseConfig.Type type,
                                        Path sqliteFile, Path dataFolder) throws SQLException {
        boolean sqlite = type == DatabaseConfig.Type.SQLITE;
        boolean previousAutoCommit = connection.getAutoCommit();

        if (sqlite) {
            if (sqliteFile == null) {
                throw new SQLException("SQLite migration was selected without a database file path.");
            }
            CurrencySchemaMigration.createSqliteBackup(connection, dataFolder);
            if (!previousAutoCommit) {
                throw new SQLException("SQLite schema migration requires an auto-commit connection.");
            }
            connection.setAutoCommit(false);
        }

        try {
            CurrencySchemaMigration.apply(connection, type);
            recordVersion(connection, CURRENT_SCHEMA_VERSION, CurrencySchemaMigration.checksum());
            if (sqlite) {
                connection.commit();
            }
        } catch (SQLException | RuntimeException error) {
            if (sqlite) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    error.addSuppressed(rollbackError);
                }
            }
            throw error;
        } finally {
            if (sqlite) {
                connection.setAutoCommit(previousAutoCommit);
            }
        }
    }

    private void ensureVersionTable(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS schema_version ("
                    + "version INTEGER PRIMARY KEY, "
                    + "checksum VARCHAR(64) NOT NULL, "
                    + "applied_at BIGINT NOT NULL)");
        }
    }

    private int currentVersion(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_version")) {
            if (!rows.next()) {
                throw new SQLException("Could not read the DonutShards schema version.");
            }
            return rows.getInt(1);
        }
    }

    private void recordVersion(Connection connection, int version, String checksum) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO schema_version(version, checksum, applied_at) VALUES(?,?,?)")) {
            insert.setInt(1, version);
            insert.setString(2, checksum);
            insert.setLong(3, System.currentTimeMillis());
            insert.executeUpdate();
        }
    }

    private void verifyChecksum(Connection connection, int version, String expectedChecksum) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT checksum FROM schema_version WHERE version=?")) {
            query.setInt(1, version);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Database schema version " + version
                            + " is missing its migration checksum; refusing to start.");
                }
                if (!expectedChecksum.equals(rows.getString("checksum"))) {
                    throw new SQLException("Database schema migration V" + version
                            + " checksum mismatch. Refusing to start to protect player data.");
                }
            }
        }
    }
}
