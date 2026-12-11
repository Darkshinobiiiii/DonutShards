package com.nightbeam.donutshards.currency;

import com.nightbeam.donutshards.database.DatabaseConfig;
import com.nightbeam.donutshards.database.DatabaseManager;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Keeps the {@code currencies} table in step with the registered currencies.
 *
 * <p>The first time a currency is seen its id and decimals are stored. From then on the stored decimals are the truth:
 * a currency configured with different decimals is refused with a {@link CurrencyConflictException}, so stored balances
 * can never be re-scaled by a config edit. Rows for currencies that are no longer registered are never deleted.
 */
public final class CurrencyStore {
    private final DatabaseManager database;

    public CurrencyStore(DatabaseManager database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    /**
     * Stores any currency that is new and checks the decimals of every one that is already stored. Safe to call on
     * every start and from several servers sharing one database.
     *
     * @return ids that exist in the database but are not in {@code currencies}; their rows and balances are kept
     * @throws CurrencyConflictException if a stored currency has different decimals than the configured one
     */
    public List<String> sync(Collection<Currency> currencies) throws SQLException {
        try (var connection = database.connection()) {
            var configured = new HashSet<String>();
            for (var currency : currencies) {
                insertIfMissing(connection, currency);
                requireSameDecimals(connection, currency);
                configured.add(currency.id());
            }
            var notRegistered = new ArrayList<String>();
            for (var id : storedDecimals(connection).keySet()) {
                if (!configured.contains(id)) {
                    notRegistered.add(id);
                }
            }
            return List.copyOf(notRegistered);
        }
    }

    /** Every stored currency id with its pinned decimals, ordered by id. */
    public Map<String, Integer> stored() throws SQLException {
        try (var connection = database.connection()) {
            return storedDecimals(connection);
        }
    }

    private void insertIfMissing(Connection connection, Currency currency) throws SQLException {
        var prefix = database.type() == DatabaseConfig.Type.SQLITE ? "INSERT OR IGNORE" : "INSERT IGNORE";
        try (var insert = connection.prepareStatement(prefix + " INTO currencies(id, decimals, created_at) VALUES(?,?,?)")) {
            insert.setString(1, currency.id());
            insert.setInt(2, currency.decimals());
            insert.setLong(3, System.currentTimeMillis());
            insert.executeUpdate();
        }
    }

    private void requireSameDecimals(Connection connection, Currency currency) throws SQLException {
        try (var query = connection.prepareStatement("SELECT decimals FROM currencies WHERE id=?")) {
            query.setString(1, currency.id());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Currency " + currency.id() + " could not be stored.");
                }
                var stored = rows.getInt(1);
                if (stored != currency.decimals()) {
                    throw new CurrencyConflictException("Currency " + currency.id() + " is stored with " + stored
                            + " decimals but is configured with " + currency.decimals() + ". Changing the decimals would"
                            + " rescale existing balances, so DonutShards refuses to start. Set the decimals back to "
                            + stored + " or give the currency a new id.");
                }
            }
        }
    }

    private Map<String, Integer> storedDecimals(Connection connection) throws SQLException {
        var result = new LinkedHashMap<String, Integer>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT id, decimals FROM currencies ORDER BY id")) {
            while (rows.next()) {
                result.put(rows.getString(1), rows.getInt(2));
            }
        }
        return result;
    }
}
