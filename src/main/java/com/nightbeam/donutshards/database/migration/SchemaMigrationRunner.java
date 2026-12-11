package com.nightbeam.donutshards.database.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Bootstraps the schema used by DonutShards 2.0.0 and establishes the
 * version-history table used by subsequent, explicit schema migrations.
 *
 * <p>The legacy 2.0.0 schema did not actually create or populate
 * {@code schema_version}; the table is therefore created here for both
 * existing installations and fresh databases.</p>
 */
public final class SchemaMigrationRunner {
    public static final int LEGACY_BASELINE_VERSION = 1;
    private static final String LEGACY_BASELINE_CHECKSUM = "legacy-baseline-v1";

    /**
     * Applies the original idempotent DDL only when no schema version has been
     * recorded. The version row is written last, so an interrupted bootstrap
     * can safely be retried: the legacy DDL uses CREATE ... IF NOT EXISTS.
     */
    public void applyBaseline(Connection connection, List<String> baselineStatements) throws SQLException {
        ensureVersionTable(connection);

        int currentVersion = currentVersion(connection);
        if (currentVersion > LEGACY_BASELINE_VERSION) {
            throw new SQLException("Database schema version " + currentVersion
                    + " is newer than the maximum version supported by this DonutShards build ("
                    + LEGACY_BASELINE_VERSION + "). Refusing to start to protect player data.");
        }
        if (currentVersion == LEGACY_BASELINE_VERSION) {
            return;
        }

        try (Statement statement = connection.createStatement()) {
            for (String sql : baselineStatements) {
                statement.executeUpdate(sql);
            }
        }

        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO schema_version(version, checksum, applied_at) VALUES(?,?,?)")) {
            insert.setInt(1, LEGACY_BASELINE_VERSION);
            insert.setString(2, LEGACY_BASELINE_CHECKSUM);
            insert.setLong(3, System.currentTimeMillis());
            insert.executeUpdate();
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
}
