package com.nightbeam.donutshards.transaction;

import com.nightbeam.donutshards.currency.Currency;
import com.nightbeam.donutshards.currency.CurrencyId;
import com.nightbeam.donutshards.currency.CurrencyRegistry;
import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import com.nightbeam.donutshards.model.*;
import com.nightbeam.donutshards.util.JsonMetadata;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/**
 * All ledger SQL. Every operation works on one currency; the methods without a currency argument use the default
 * shard currency so existing callers keep working. Currencies must be stored first (see
 * {@link com.nightbeam.donutshards.currency.CurrencyStore#sync}) because accounts reference the {@code currencies} table.
 * An account is created the first time a player is read or changed in a currency and starts with that currency's
 * starting balance, recorded as a {@code STARTING_BALANCE} ledger row.
 *
 * <p>Failure results use these reasons: {@code insufficient_balance}, {@code balance_limit}, {@code invalid_amount},
 * {@code invalid_transfer}, {@code limit_reached}, {@code currency_disabled} and {@code idempotency_key_reused}.
 * Asking for a currency that is not registered throws {@link IllegalArgumentException}.
 */
public final class TransactionRepository {
    private final DatabaseManager database;
    private final String serverId;
    private final CurrencyRegistry currencies;

    /** Shard-only repository; the maximum balance comes from the existing {@code maximum-balance} setting. */
    public TransactionRepository(DatabaseManager database, String serverId, long maximumBalance) {
        this(database, serverId, new CurrencyRegistry(Currency.defaultShards(maximumBalance)));
    }

    public TransactionRepository(DatabaseManager database, String serverId, CurrencyRegistry currencies) {
        this.database = database;
        this.serverId = serverId;
        this.currencies = currencies;
    }

    public CurrencyRegistry currencies() {
        return currencies;
    }

    // ---- default currency (shards): unchanged signatures used by the rest of the plugin ----

    public long balance(UUID player) throws SQLException {
        return balance(player, CurrencyId.DEFAULT);
    }

    public PlayerStatistics statistics(UUID player) throws SQLException {
        return statistics(player, CurrencyId.DEFAULT);
    }

    public List<LeaderboardEntry> topBalances(int limit) throws SQLException {
        return topBalances(CurrencyId.DEFAULT, limit);
    }

    /** The default currency's ledger entries, newest first. */
    public List<ShardTransaction> history(UUID player, int limit, int offset) throws SQLException {
        return history(player, CurrencyId.DEFAULT, limit, offset);
    }

    public TransactionResult limitedRemove(UUID player, long price, MutationContext context,
                                            String scope, long limit, long resetsAt) throws SQLException {
        return limitedRemove(player, CurrencyId.DEFAULT, price, context, scope, limit, resetsAt);
    }

    public TransactionResult mutate(UUID player, Long absolute, long delta, MutationContext context) throws SQLException {
        return mutate(player, CurrencyId.DEFAULT, absolute, delta, context);
    }

    public TransferResult transfer(UUID from, UUID to, long amount, int taxBps, MutationContext context)
            throws SQLException {
        return transfer(from, to, CurrencyId.DEFAULT, amount, taxBps, context);
    }

    // ---- reads that do not depend on a currency ----

    public Optional<ShardTransaction> find(UUID id) throws SQLException {
        try (var connection = database.connection();
             var query = connection.prepareStatement("SELECT * FROM transactions WHERE id=?")) {
            query.setString(1, id.toString());
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        }
    }

    /** Records the player's current name (shown by leaderboards and history). */
    public void touch(UUID player, String name) throws SQLException {
        ensureAccount(player, CurrencyId.DEFAULT);
        try (var connection = database.connection()) {
            try (var query = connection.prepareStatement("UPDATE players SET last_name=? WHERE uuid=?")) {
                query.setString(1, name);
                query.setString(2, player.toString());
                query.executeUpdate();
            }
        }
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

    // ---- currency-aware operations ----

    public long balance(UUID player, String currencyId) throws SQLException {
        currencies.require(currencyId);
        ensureAccount(player, currencyId);
        try (var connection = database.connection()) {
            return balance(connection, player, currencyId, false);
        }
    }

    public PlayerStatistics statistics(UUID player, String currencyId) throws SQLException {
        currencies.require(currencyId);
        ensureAccount(player, currencyId);
        try (var connection = database.connection()) {
            try (var query = connection.prepareStatement("""
                    SELECT b.balance, b.total_earned, b.total_spent, p.afk_seconds, p.reward_streak
                    FROM players p
                    JOIN balances b ON b.player_uuid = p.uuid AND b.currency_id = ?
                    WHERE p.uuid = ?
                    """)) {
                query.setString(1, currencyId);
                query.setString(2, player.toString());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) {
                        throw new SQLException("Missing " + currencyId + " account for " + player);
                    }
                    return new PlayerStatistics(player, rows.getLong("balance"), rows.getLong("total_earned"),
                            rows.getLong("total_spent"), rows.getLong("afk_seconds"), rows.getInt("reward_streak"));
                }
            }
        }
    }

    public List<LeaderboardEntry> topBalances(String currencyId, int limit) throws SQLException {
        currencies.require(currencyId);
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
            query.setString(1, currencyId);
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

    /** The player's ledger entries in one currency, newest first. */
    public List<ShardTransaction> history(UUID player, String currencyId, int limit, int offset) throws SQLException {
        currencies.require(currencyId);
        var rows = new ArrayList<ShardTransaction>();
        try (var connection = database.connection();
             var query = connection.prepareStatement("""
                     SELECT * FROM transactions
                     WHERE player_uuid=? AND currency_id=?
                     ORDER BY created_at DESC, id
                     LIMIT ? OFFSET ?
                     """)) {
            query.setString(1, player.toString());
            query.setString(2, currencyId);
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

    /**
     * Takes {@code price} of a currency and consumes one purchase from the scope's limit in one SQL transaction.
     */
    public TransactionResult limitedRemove(UUID player, String currencyId, long price, MutationContext context,
                                            String scope, long limit, long resetsAt) throws SQLException {
        var currency = currencies.require(currencyId);
        if (price <= 0) {
            return TransactionResult.failure("invalid_amount");
        }
        if (!currency.enabled()) {
            return TransactionResult.failure("currency_disabled");
        }
        try {
            return database.transaction(connection -> {
                try {
                    ensure(connection, player, currencyId);
                    var existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return replay(existing.get(), currencyId);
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

                    var before = balance(connection, player, currencyId, true);
                    existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return replay(existing.get(), currencyId);
                    }
                    if (used >= limit) {
                        return TransactionResult.failure("limit_reached");
                    }

                    var after = before - price;
                    if (after < 0) {
                        return TransactionResult.failure("insufficient_balance");
                    }
                    update(connection, player, currencyId, after, -price);
                    var transaction = create(connection, UUID.randomUUID(), UUID.randomUUID(), player, null,
                            currencyId, context.type(), -price, before, after, context);

                    var newCount = used + 1;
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
                } catch (SQLException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    /**
     * Adds {@code delta} to the balance, or sets it to {@code absolute} when that is not null. An amount that would
     * overflow a {@code long} is reported as {@code balance_limit} (or {@code insufficient_balance} when negative).
     */
    public TransactionResult mutate(UUID player, String currencyId, Long absolute, long delta,
                                    MutationContext context) throws SQLException {
        var currency = currencies.require(currencyId);
        if (!currency.enabled()) {
            return TransactionResult.failure("currency_disabled");
        }
        try {
            return database.transaction(connection -> {
                try {
                    ensure(connection, player, currencyId);
                    var existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return replay(existing.get(), currencyId);
                    }
                    var before = balance(connection, player, currencyId, true);
                    existing = findByKey(connection, context.idempotencyKey());
                    if (existing.isPresent()) {
                        return replay(existing.get(), currencyId);
                    }

                    var target = absolute == null ? plus(before, delta) : OptionalLong.of(absolute);
                    if (target.isEmpty()) {
                        return TransactionResult.failure(delta < 0 ? "insufficient_balance" : "balance_limit");
                    }
                    var after = target.getAsLong();
                    if (after < 0 || after > currency.maximumBalance()) {
                        return TransactionResult.failure(after < 0 ? "insufficient_balance" : "balance_limit");
                    }
                    var actual = after - before; // both are between 0 and Long.MAX_VALUE, so this cannot overflow
                    update(connection, player, currencyId, after, actual);
                    var transaction = create(connection, UUID.randomUUID(), UUID.randomUUID(), player, null,
                            currencyId, context.type(), actual, before, after, context);
                    return TransactionResult.success(transaction);
                } catch (SQLException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    /**
     * Moves {@code amount} of one currency from one player to another; the sender also pays the tax. Arithmetic that
     * would overflow is reported as {@code balance_limit}. A negative tax rate is rejected as {@code invalid_transfer}.
     */
    public TransferResult transfer(UUID from, UUID to, String currencyId, long amount, int taxBps,
                                   MutationContext context) throws SQLException {
        if (from.equals(to) || amount <= 0 || taxBps < 0) {
            return TransferResult.failure("invalid_transfer");
        }
        var currency = currencies.require(currencyId);
        if (!currency.enabled()) {
            return TransferResult.failure("currency_disabled");
        }
        try {
            return database.transaction(connection -> {
                try {
                    var old = findTransferByKey(connection, context.idempotencyKey(), currencyId);
                    if (old != null) {
                        return old;
                    }

                    var ordered = new UUID[]{from, to};
                    Arrays.sort(ordered, Comparator.comparing(UUID::toString));
                    // Created in a fixed order so two opposite transfers between new accounts cannot deadlock.
                    for (var id : ordered) {
                        ensure(connection, id, currencyId);
                    }
                    var balances = new HashMap<UUID, Long>();
                    for (var id : ordered) {
                        balances.put(id, balance(connection, id, currencyId, true));
                    }

                    old = findTransferByKey(connection, context.idempotencyKey(), currencyId);
                    if (old != null) {
                        return old;
                    }

                    long tax;
                    long debit;
                    long toAfter;
                    try {
                        tax = Math.floorDiv(Math.addExact(Math.multiplyExact(amount, (long) taxBps), 9999L), 10000L);
                        debit = Math.addExact(amount, tax);
                        toAfter = Math.addExact(balances.get(to), amount);
                    } catch (ArithmeticException overflow) {
                        return TransferResult.failure("balance_limit");
                    }
                    var fromAfter = balances.get(from) - debit;
                    if (fromAfter < 0) {
                        return TransferResult.failure("insufficient_balance");
                    }
                    if (toAfter > currency.maximumBalance()) {
                        return TransferResult.failure("balance_limit");
                    }

                    update(connection, from, currencyId, fromAfter, -debit);
                    update(connection, to, currencyId, toAfter, amount);
                    var correlation = UUID.randomUUID();
                    create(connection, UUID.randomUUID(), correlation, from, to, currencyId, TransactionType.PLAYER_TRANSFER,
                            -debit, balances.get(from), fromAfter, context);
                    var recipientContext = new MutationContext(TransactionType.PLAYER_TRANSFER, context.source(),
                            context.actor(), context.idempotencyKey() + ":recipient",
                            Map.of("tax", Long.toString(tax)));
                    create(connection, UUID.randomUUID(), correlation, to, from, currencyId, TransactionType.PLAYER_TRANSFER,
                            amount, balances.get(to), toAfter, recipientContext);
                    return new TransferResult(true, "ok", correlation, amount, tax);
                } catch (SQLException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    // ---- helpers ----

    private static OptionalLong plus(long a, long b) {
        try {
            return OptionalLong.of(Math.addExact(a, b));
        } catch (ArithmeticException overflow) {
            return OptionalLong.empty();
        }
    }

    /** A stored ledger row and the currency it belongs to. */
    private record Stored(ShardTransaction transaction, String currencyId) {
    }

    /** An idempotency key may only be replayed for the currency it was first used with. */
    private TransactionResult replay(Stored stored, String currencyId) {
        return stored.currencyId().equals(currencyId)
                ? TransactionResult.success(stored.transaction())
                : TransactionResult.failure("idempotency_key_reused");
    }

    /** The original result of a transfer that was already applied with this key, or null when the key is new. */
    private TransferResult findTransferByKey(Connection connection, String key, String currencyId) throws SQLException {
        var found = findByKey(connection, key);
        if (found.isEmpty()) {
            return null;
        }
        var transaction = found.get().transaction();
        if (!found.get().currencyId().equals(currencyId) || transaction.type() != TransactionType.PLAYER_TRANSFER) {
            return TransferResult.failure("idempotency_key_reused");
        }
        var debit = Math.abs(transaction.amount());
        var received = findByKey(connection, key + ":recipient")
                .map(row -> row.transaction().amount())
                .orElse(debit);
        return new TransferResult(true, "ok", transaction.correlationId(), received, debit - received);
    }

    /**
     * Makes sure the account exists before a read. Creating it is its own short SQL transaction, so the account and
     * its starting balance appear together or not at all. It must not be called while holding another connection
     * (the SQLite pool has one).
     */
    private void ensureAccount(UUID player, String currencyId) throws SQLException {
        if (accountExists(player, currencyId)) {
            return;
        }
        try {
            database.transaction(connection -> {
                try {
                    ensure(connection, player, currencyId);
                    return Boolean.TRUE;
                } catch (SQLException error) {
                    throw new StorageFailure(error);
                }
            });
        } catch (StorageFailure error) {
            throw (SQLException) error.getCause();
        }
    }

    private boolean accountExists(UUID player, String currencyId) throws SQLException {
        try (var connection = database.connection();
             var query = connection.prepareStatement(
                     "SELECT 1 FROM balances WHERE player_uuid=? AND currency_id=?")) {
            query.setString(1, player.toString());
            query.setString(2, currencyId);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * Creates the player row and the account for one currency on the given connection. A newly created account is
     * credited with the currency's starting balance by a {@code STARTING_BALANCE} ledger row, so the history always
     * adds up to the balance. This happens once per player and currency, even if the currency is disabled.
     */
    private void ensure(Connection connection, UUID player, String currencyId) throws SQLException {
        var insertPrefix = database.type() == DatabaseConfig.Type.SQLITE ? "INSERT OR IGNORE" : "INSERT IGNORE";
        try (var insertPlayer = connection.prepareStatement(insertPrefix
                + " INTO players(uuid, balance, total_earned, total_spent) VALUES(?,0,0,0)")) {
            insertPlayer.setString(1, player.toString());
            insertPlayer.executeUpdate();
        }
        boolean created;
        try (var insertBalance = connection.prepareStatement(insertPrefix
                + " INTO balances(player_uuid, currency_id, balance, total_earned, total_spent, version) "
                + "VALUES(?,?,0,0,0,0)")) {
            insertBalance.setString(1, player.toString());
            insertBalance.setString(2, currencyId);
            created = insertBalance.executeUpdate() == 1;
        }
        if (!created) {
            return;
        }
        var starting = currencies.require(currencyId).startingBalance();
        if (starting > 0) {
            update(connection, player, currencyId, starting, starting);
            var context = new MutationContext(TransactionType.STARTING_BALANCE, "starting-balance", null,
                    "starting-balance:" + currencyId + ":" + player, Map.of());
            create(connection, UUID.randomUUID(), UUID.randomUUID(), player, null, currencyId,
                    TransactionType.STARTING_BALANCE, starting, 0L, starting, context);
        }
    }

    private long balance(Connection connection, UUID player, String currencyId, boolean lock) throws SQLException {
        var sql = "SELECT balance FROM balances WHERE player_uuid=? AND currency_id=?"
                + (lock && database.type() != DatabaseConfig.Type.SQLITE ? " FOR UPDATE" : "");
        try (var query = connection.prepareStatement(sql)) {
            query.setString(1, player.toString());
            query.setString(2, currencyId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Missing " + currencyId + " account for " + player);
                }
                return rows.getLong(1);
            }
        }
    }

    private void update(Connection connection, UUID player, String currencyId, long newBalance, long delta)
            throws SQLException {
        long earned = delta > 0 ? delta : 0;
        long spent = delta < 0 ? -delta : 0;
        try (var query = connection.prepareStatement("""
                UPDATE balances
                SET balance=?, total_earned=total_earned+?, total_spent=total_spent+?, version=version+1
                WHERE player_uuid=? AND currency_id=?
                """)) {
            query.setLong(1, newBalance);
            query.setLong(2, earned);
            query.setLong(3, spent);
            query.setString(4, player.toString());
            query.setString(5, currencyId);
            if (query.executeUpdate() != 1) {
                throw new SQLException("Could not update " + currencyId + " account for " + player);
            }
        }
    }

    private Optional<Stored> findByKey(Connection connection, String key) throws SQLException {
        try (var query = connection.prepareStatement("SELECT * FROM transactions WHERE idempotency_key=?")) {
            query.setString(1, key);
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(new Stored(map(rows), rows.getString("currency_id"))) : Optional.empty();
            }
        }
    }

    private ShardTransaction create(Connection connection, UUID id, UUID correlation, UUID player, UUID related,
                                    String currencyId, TransactionType type, long amount, long before, long after,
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
            query.setString(index, currencyId);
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
