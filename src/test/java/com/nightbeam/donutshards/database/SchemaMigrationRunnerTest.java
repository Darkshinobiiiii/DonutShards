package com.nightbeam.donutshards.database;

import com.nightbeam.donutshards.database.migration.CurrencySchemaMigration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaMigrationRunnerTest {
    @TempDir
    Path directory;

    private DatabaseManager database;

    @BeforeEach
    void openDatabase() {
        database = new DatabaseManager(
                new DatabaseConfig(DatabaseConfig.Type.SQLITE, "migration-test.db", "", 0, "", "", "", 1, 5000),
                directory);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void recordsLegacyAndCurrencySchemaVersions() throws Exception {
        database.migrate();

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT version, checksum FROM schema_version ORDER BY version")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt("version")).isEqualTo(1);
            assertThat(rows.getString("checksum")).isEqualTo("legacy-baseline-v1");

            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt("version")).isEqualTo(2);
            assertThat(rows.getString("checksum")).isEqualTo(CurrencySchemaMigration.checksum());
            assertThat(rows.next()).isFalse();
        }

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery(
                     "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('currencies','balances')")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(2);
        }
    }

    @Test
    void repeatedStartupDoesNotDuplicateMigrationsOrCurrencyRows() throws Exception {
        database.migrate();
        database.migrate();

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM schema_version")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(2);
        }

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM currencies")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void refusesADatabaseCreatedByANewerPluginVersion() throws Exception {
        database.migrate();
        try (var connection = database.connection();
             var statement = connection.createStatement()) {
            statement.executeUpdate(
                    "INSERT INTO schema_version(version, checksum, applied_at) VALUES(99, 'future', 1)");
        }

        assertThatThrownBy(database::migrate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("newer")
                .hasMessageContaining("Refusing to start");
    }

    @Test
    void refusesAChangedCurrencyMigrationChecksum() throws Exception {
        database.migrate();
        try (var connection = database.connection();
             var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE schema_version SET checksum='changed' WHERE version=2");
        }

        assertThatThrownBy(database::migrate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("checksum mismatch");
    }
}
