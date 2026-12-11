package com.nightbeam.donutshards.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;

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
    void recordsLegacySchemaAsVersionOne() throws Exception {
        database.migrate();

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT version, checksum FROM schema_version")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt("version")).isEqualTo(1);
            assertThat(rows.getString("checksum")).isEqualTo("legacy-baseline-v1");
            assertThat(rows.next()).isFalse();
        }

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='players'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void repeatedStartupPreservesExistingPlayerDataAndDoesNotDuplicateTheBaseline() throws Exception {
        database.migrate();
        var player = UUID.randomUUID();

        try (var connection = database.connection();
             var insert = connection.prepareStatement(
                     "INSERT INTO players(uuid, last_name, balance, total_earned, total_spent) VALUES(?,?,?,?,?)")) {
            insert.setString(1, player.toString());
            insert.setString(2, "ExistingPlayer");
            insert.setLong(3, 1250);
            insert.setLong(4, 2000);
            insert.setLong(5, 750);
            insert.executeUpdate();
        }

        database.migrate();

        try (var connection = database.connection();
             var query = connection.prepareStatement(
                     "SELECT balance, total_earned, total_spent FROM players WHERE uuid=?")) {
            query.setString(1, player.toString());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong("balance")).isEqualTo(1250);
                assertThat(rows.getLong("total_earned")).isEqualTo(2000);
                assertThat(rows.getLong("total_spent")).isEqualTo(750);
            }
        }

        try (var connection = database.connection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM schema_version")) {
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
}
