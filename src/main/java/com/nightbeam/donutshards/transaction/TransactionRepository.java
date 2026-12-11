package com.nightbeam.donutshards.transaction;

import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import com.nightbeam.donutshards.database.migration.CurrencySchemaMigration;
import com.nightbeam.donutshards.model.*;
import com.nightbeam.donutshards.util.JsonMetadata;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

public final class TransactionRepository {
    private final DatabaseManager database;
    private final String serverId;
    private final long maximumBalance;

    public TransactionRepository(DatabaseManager database, String serverId, long maximumBalance) {
        this.database = database;
        this.serverId = serverId;
        this.maximumBalance = maximumBalance;
    }

    public long balance(UUID player) throws SQLException {
        try (var connection = database.connection()) {
            ensure(connection, player);
            return balance(connection, player, false);
        }
    }

    public Optional<ShardTransaction> find(UUID id) throws SQLException {
        try (var connection = database.connection();
             var query = connection.prepareStatement("SELECT * FROM transactions WHERE id=?")) {
            query.setString(1, id.toString());
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        }
    }

    public PlayerStatistics statistics(UUID player) throws SQLException {
        try (var connection = database.connection()) {
            ensure(connection, player);
            try (var query = connection.prepareStatement("""
                    SELECT b.balance, b.total_earned, b.total_spent, p.afk_seconds, p.reward_streak
                    FROM players p
                    JOIN balances b ON b.player_uuid = p.uuid AND b.currency_id = ?
                    WHERE p.uuid = ?
                    """)) {
                query.setString(1, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
                query.setString(2, player.toString());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) {
                        throw new SQLException("Missing default currency account for " + player);
                    }
                    return new PlayerStatistics(player, rows.getLong("balance"), rows.getLong("total_earned"),
                            rows.getLong("total_spent"), rows.getLong("afk_seconds"), rows.getInt("reward_streak"));
                }
            }
        }
    }

    public List<LeaderboardEntry> topBalances(int limit) throws SQLException {
        var capped = Math.max(1, Math.min(limit, 100));
        var entries = new ArrayList<LeaderboardEntry>();
        try (var connection = database.connection();
             var query = connection.prepareStatement("""
                     SELECT p.uuid, b.balance, p.last_name
                     FROM balances b
                     JOIN players p ON p.uuid = b.player_uuid
                     WHERE b.currency_id = ?
                     ORDER BY b.balance DESC, p.uuid
                     LIMIT ?
                     """)) {
            query.setString(1, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
            query.setInt(2, capped);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    entries.add(new LeaderboardEntry(UUID.fromString(rows.getString("uuid")),
                            rows.getLong("balance"), rows.getString("last_name")));
                }
            }
        }
        return entries;
    }

    /** Records the player's current name (shown by leaderboards and history). */
    public void touch(UUID player, String name) throws SQLException {
        try (var connection = database.connection()) {
            ensure(connection, player);
            try (var query = connection.prepareStatement("UPDATE players SET last_name=? WHERE uuid=?")) {
                query.setString(1, name);
                query.setString(2, player.toString());
                query.executeUpdate();
            }
        }
    }

    /** The default currency's ledger entries, newest first. */
    public List<ShardTransaction> history(UUID player, int limit, int offset) throws SQLException {
        var rows = new ArrayList<ShardTransaction>();
        try (var connection = database.connection();
             var query = connection.prepareStatement("""
                     SELECT * FROM transactions
                     WHERE player_uuid=? AND currency_id=?
                     ORDER BY created_at DESC, id
                     LIMIT ? OFFSET ?
                     """)) {
            query.setString(1, player.toString());
            query.setString(2, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
            query.setInt(3, Math.max(1, Math.min(limit, 100)));
            query.setInt(4, Math.max(0, offset));
            try (var result = query.executeQuery()) {
                while (result.next()) {
                    rows.add(map(result));
                }
            }
        }
        return rows;
    }

    /** How many times each limit scope has been used (missing or expired scopes count 0). */
    public Map<String, Long> limitCounts(Collection<String> scopes, long nowMillis) throws SQLException {
        var counts = new HashMap<String, Long>();
        try (var connection = database.connection();
             var query = connection.prepareStatement("SELECT count, resets_at FROM shop_limits WHERE scope_key=?")) {
            for (var scope : scopes) {
                query.setString(1, scope);
                try (var rows = query.executeQuery()) {
                    counts.put(scope, rows.next() && rows.getLong("resets_at") > nowMillis
                            ? rows.getLong("count") : 0L);
                }
            }
        }
        return counts;
    }

    /**
     * Takes shards and consumes one purchase from the scope's limit in one SQL transaction.
     */
    public TransactionResult limitedRemove(UUID player, long price, MutationContext context,
                                            String scope, long limit, long resetsAt) throws SQLException {
        if (price <= 0) {
            return TransactionResult.failure("invalid_amount");
        }
        try {
            return database.transaction(connection -> {
                try {
                    ensure(connection, player);
                    var existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return TransactionResult.success(existing.get());
                    }

                    long used = 0;
                    var now = System.currentTimeMillis();
                    var lock = database.type() != DatabaseConfig.Type.SQLITE ? " FOR UPDATE" : "";
                    try (var query = connection.prepareStatement(
                            "SELECT count, resets_at FROM shop_limits WHERE scope_key=?" + lock)) {
                        query.setString(1, scope);
                        try (var rows = query.executeQuery()) {
                            if (rows.next() && rows.getLong("resets_at") > now) {
                                used = rows.getLong("count");
                            }
                        }
                    }

                    var before = balance(connection, player, true);
                    existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return TransactionResult.success(existing.get());
                    }
                    if (used >= limit) {
                        return TransactionResult.failure("limit_reached");
                    }

                    var after = Math.subtractExact(before, price);
                    if (after < 0) {
                        return TransactionResult.failure("insufficient_balance");
                    }
                    update(connection, player, after, -price);
                    var transaction = create(connection, UUID.randomUUID(), UUID.randomUUID(), player, null,
                            context.type(), -price, before, after, context);

                    var newCount = Math.addExact(used, 1);
                    int updated;
                    try (var query = connection.prepareStatement(
                            "UPDATE shop_limits SET count=?, resets_at=? WHERE scope_key=?")) {
                        query.setLong(1, newCount);
                        query.setLong(2, resetsAt);
                        query.setString(3, scope);
                        updated = query.executeUpdate();
                    }
                    if (updated == 0) {
                        try (var query = connection.prepareStatement(
                                "INSERT INTO shop_limits(scope_key, count, resets_at) VALUES(?,?,?)")) {
                            query.setString(1, scope);
                            query.setLong(2, newCount);
                            query.setLong(3, resetsAt);
                            query.executeUpdate();
                        }
                    }
                    return TransactionResult.success(transaction);
                } catch (SQLException | ArithmeticException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    public TransactionResult mutate(UUID player, Long absolute, long delta, MutationContext context) throws SQLException {
        try {
            return database.transaction(connection -> {
                try {
                    ensure(connection, player);
                    var existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return TransactionResult.success(existing.get());
                    }
                    var before = balance(connection, player, true);
                    existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return TransactionResult.success(existing.get());
                    }

                    var after = absolute == null ? Math.addExact(before, delta) : absolute;
                    if (after < 0 || after > maximumBalance) {
                        return TransactionResult.failure(after < 0 ? "insufficient_balance" : "balance_limit");
                    }
                    var actual = Math.subtractExact(after, before);
                    update(connection, player, after, actual);
                    var transaction = create(connection, UUID.randomUUID(), UUID.randomUUID(), player, null,
                            context.type(), actual, before, after, context);
                    return TransactionResult.success(transaction);
                } catch (SQLException | ArithmeticException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    public TransferResult transfer(UUID from, UUID to, long amount, int taxBps, MutationContext context)
            throws SQLException {
        if (from.equals(to) || amount <= 0) {
            return TransferResult.failure("invalid_transfer");
        }
        try {
            return database.transaction(connection -> {
                try {
                    var old = findTransferByKey(connection, context.idempotencyKey());
                    if (old != null) {
                        return old;
                    }

                    ensure(connection, from);
                    ensure(connection, to);
                    var ordered = new UUID[]{from, to};
                    Arrays.sort(ordered, Comparator.comparing(UUID::toString));
                    var balances = new HashMap<UUID, Long>();
                    for (var id : ordered) {
                        balances.put(id, balance(connection, id, true));
                    }

                    old = findTransferByKey(connection, context.idempotencyKey());
                    if (old != null) {
                        return old;
                    }

                    var tax = Math.floorDiv(Math.addExact(Math.multiplyExact(amount, (long) taxBps), 9999L), 10000L);
                    var debit = Math.addExact(amount, tax);
                    var fromAfter = Math.subtractExact(balances.get(from), debit);
                    var toAfter = Math.addExact(balances.get(to), amount);
                    if (fromAfter < 0) {
                        return TransferResult.failure("insufficient_balance");
                    }
                    if (toAfter > maximumBalance) {
                        return TransferResult.failure("balance_limit");
                    }

                    update(connection, from, fromAfter, -debit);
                    update(connection, to, toAfter, amount);
                    var correlation = UUID.randomUUID();
                    create(connection, UUID.randomUUID(), correlation, from, to, TransactionType.PLAYER_TRANSFER,
                            -debit, balances.get(from), fromAfter, context);
                    var recipientContext = new MutationContext(TransactionType.PLAYER_TRANSFER, context.source(),
                            context.actor(), context.idempotencyKey() + ":recipient",
                            Map.of("tax", Long.toString(tax)));
                    create(connection, UUID.randomUUID(), correlation, to, from, TransactionType.PLAYER_TRANSFER,
                            amount, balances.get(to), toAfter, recipientContext);
                    return new TransferResult(true, "ok", correlation, amount, tax);
                } catch (SQLException | ArithmeticException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    private TransferResult findTransferByKey(Connection connection, String key) throws SQLException {
        var found = findByKey(connection, key);
        return found.map(transaction ->
                new TransferResult(true, "ok", transaction.correlationId(), Math.abs(transaction.amount()), 0))
                .orElse(null);
    }

    private void ensure(Connection connection, UUID player) throws SQLException {
        var insertPrefix = database.type() == DatabaseConfig.Type.SQLITE ? "INSERT OR IGNORE" : "INSERT IGNORE";
        try (var insertPlayer = connection.prepareStatement(insertPrefix
                + " INTO players(uuid, balance, total_earned, total_spent) VALUES(?,0,0,0)")) {
            insertPlayer.setString(1, player.toString());
            insertPlayer.executeUpdate();
        }
        try (var insertBalance = connection.prepareStatement(insertPrefix
                + " INTO balances(player_uuid, currency_id, balance, total_earned, total_spent, version) "
                + "VALUES(?,?,0,0,0,0)")) {
            insertBalance.setString(1, player.toString());
            insertBalance.setString(2, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
            insertBalance.executeUpdate();
        }
    }

    private long balance(Connection connection, UUID player, boolean lock) throws SQLException {
        var sql = "SELECT balance FROM balances WHERE player_uuid=? AND currency_id=?"
                + (lock && database.type() != DatabaseConfig.Type.SQLITE ? " FOR UPDATE" : "");
        try (var query = connection.prepareStatement(sql)) {
            query.setString(1, player.toString());
            query.setString(2, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Missing default currency account for " + player);
                }
                return rows.getLong(1);
            }
        }
    }

    private void update(Connection connection, UUID player, long newBalance, long delta) throws SQLException {
        long earned = delta > 0 ? delta : 0;
        long spent = delta < 0 ? Math.negateExact(delta) : 0;
        try (var query = connection.prepareStatement("""
                UPDATE balances
                SET balance=?, total_earned=total_earned+?, total_spent=total_spent+?, version=version+1
                WHERE player_uuid=? AND currency_id=?
                """)) {
            query.setLong(1, newBalance);
            query.setLong(2, earned);
            query.setLong(3, spent);
            query.setString(4, player.toString());
            query.setString(5, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
            if (query.executeUpdate() != 1) {
                throw new SQLException("Could not update default currency account for " + player);
            }
        }
    }

    private Optional<ShardTransaction> findByKey(Connection connection, String key) throws SQLException {
        try (var query = connection.prepareStatement("SELECT * FROM transactions WHERE idempotency_key=?")) {
            query.setString(1, key);
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        }
    }

    private ShardTransaction create(Connection connection, UUID id, UUID correlation, UUID player, UUID related,
                                    TransactionType type, long amount, long before, long after,
                                    MutationContext context) throws SQLException {
        var now = Instant.now();
        try (var query = connection.prepareStatement("""
                INSERT INTO transactions(
                    id, correlation_id, player_uuid, related_uuid, type, amount, previous_balance, new_balance,
                    source, created_at, server_id, administrator_uuid, metadata, idempotency_key, rolled_back,
                    currency_id
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,?)
                """)) {
            var index = 1;
            query.setString(index++, id.toString());
            query.setString(index++, correlation.toString());
            query.setString(index++, player.toString());
            query.setString(index++, related == null ? null : related.toString());
            query.setString(index++, type.name());
            query.setLong(index++, amount);
            query.setLong(index++, before);
            query.setLong(index++, after);
            query.setString(index++, context.source());
            query.setLong(index++, now.toEpochMilli());
            query.setString(index++, serverId);
            query.setString(index++, context.actor() == null ? null : context.actor().toString());
            query.setString(index++, JsonMetadata.encode(context.metadata()));
            query.setString(index++, context.idempotencyKey());
            query.setString(index, CurrencySchemaMigration.DEFAULT_CURRENCY_ID);
            query.executeUpdate();
        }
        return new ShardTransaction(id, correlation, player, related, type, amount, before, after,
                context.source(), now, serverId, context.actor(), false);
    }

    private ShardTransaction map(ResultSet row) throws SQLException {
        return new ShardTransaction(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("correlation_id")),
                UUID.fromString(row.getString("player_uuid")),
                row.getString("related_uuid") == null ? null : UUID.fromString(row.getString("related_uuid")),
                TransactionType.valueOf(row.getString("type")),
                row.getLong("amount"),
                row.getLong("previous_balance"),
                row.getLong("new_balance"),
                row.getString("source"),
                Instant.ofEpochMilli(row.getLong("created_at")),
                row.getString("server_id"),
                row.getString("administrator_uuid") == null ? null
                        : UUID.fromString(row.getString("administrator_uuid")),
                row.getBoolean("rolled_back"));
    }

    private static final class StorageFailure extends RuntimeException {
        private StorageFailure(Throwable cause) {
            super(cause);
        }
    }
}
