# Multi-currency data design (Phase 2)

Status: **draft for review, 2026-12-11. No code has changed.** Nothing below is implemented or tested yet; the
migration code starts only after this design is approved.

## 1. The data layer today (from reading the code)

- Only two classes run SQL: `DatabaseManager` (schema) and `TransactionRepository` (all ledger work, about 170 lines).
  Everything else reaches the database through `TransactionService`, which also keeps a one-number-per-player balance cache.
- Tables the code actually uses: `players`, `transactions`, `shop_limits`. Created on every start but never read or
  written by any code: `purchases`, `reward_history`, `afk_sessions`, `audit_logs`, `permission_grants`,
  `network_fingerprints`, `schema_version`. The columns `players.last_reward`, `reward_streak` and `afk_seconds` are never
  written (`statistics()` reads two of them, so they are always 0).
- Amounts are `BIGINT` whole shards, guarded with `Math.*Exact`. `maximum-balance` (default 9,000,000,000,000,000) is one
  global number.
- Each mutation or transfer is one database transaction. MariaDB uses `SELECT ... FOR UPDATE` and a transfer locks the
  two rows in UUID order. SQLite uses a pool of one connection. `transactions.idempotency_key` is `UNIQUE` and is looked
  up before applying.
- `DatabaseManager.migrate()` only runs the `CREATE ... IF NOT EXISTS` list on every start. `schema_version` is never written.
- `transactions.rolled_back` is written as 0 and never changed. There is no rollback today.
- Every install that runs 2.0.0 has this schema because it is created on start. Upstream's 1.5.2 upgrade QA builds the
  same tables, so the current DDL is the baseline.

### Small defects found (read from the code, not reproduced)

1. **MariaDB, same idempotency key sent twice at the same moment:** the second request waits on the row lock, then tries
   to apply and hits the `UNIQUE` key, so the caller gets an `SQLException` instead of the first result. The database
   transaction is rolled back, so nobody is charged twice. Fix in the new code: look the key up again after taking the lock.
2. **Replayed transfer:** `findTransferByKey` reports tax 0 and the sender's total debit as the amount. Cosmetic. Fix in the new code.
3. **MySQL:** the baseline uses `CREATE INDEX IF NOT EXISTS`, which MariaDB accepts and MySQL does not. Supported
   databases are SQLite and MariaDB; MySQL is not claimed.

## 2. Proposed decisions

| # | Decision |
|---|----------|
| D1 | **Money is stored as `BIGINT` minor units plus a per-currency `decimals` (0 to 8).** No `double`, no `float`. The default currency has 0 decimals, so every existing number stays exactly as it is. Configuration rejects a currency whose maximum balance times 10^decimals would overflow a `long`. |
| D2 | **Currency IDs** look like `namespace:key`, lowercase, at most 64 characters: namespace `[a-z0-9_.-]+`, key `[a-z0-9_./-]+`. The default currency is `donutshards:shards`. |
| D3 | **New tables:** `currencies` and `balances` (below). `transactions` gets a `currency_id` column. |
| D4 | **The config file owns names, symbols and formats. The database pins `id` and `decimals` the first time a currency is seen.** If the config later says a different `decimals`, startup refuses with a clear message, so stored integers can never be silently re-scaled. |
| D5 | **Legacy columns stay.** `players.balance`, `total_earned` and `total_spent` are left untouched after migration and no longer written (no dual writing, one source of truth). Consequence: downgrading to an older jar is not supported, because it would read stale balances. The new jar refuses to start if the database version is newer than it knows. |
| D6 | **Code layout:** new package `com.nightbeam.donutshards.currency` and `database/migration`. `TransactionRepository` keeps its public methods and delegates to the new ledger with the default currency, so `TransactionService`, the API, PlaceholderAPI, the shop and rewards keep working unchanged for now. |
| D7 | **Versioned migrations** using the existing `schema_version` table (see section 4). |
| D8 | **Constraints in the database,** not only in code (section 3). |
| D9 | **Starting balance** (Phase 3): when an account is first created with a non-zero starting balance, it is written as a ledger row so history adds up. The default currency starts at 0, so nothing is written for it. |
| D10 | **Rollback links, offline-payment notifications and payment preferences** need their own columns and tables. They arrive as later migrations (V3 and up) when those features are built, not now. |

Upstream files that would be modified: `DatabaseManager` (one call added to `migrate()`), `TransactionRepository` (body
replaced by delegation), `DonutShardsPlugin` (builds the currency registry). Everything else is new files. These go into
`UPSTREAM_SYNC.md` when that is written.

## 3. Schema V2

SQLite shown; MariaDB differs only in the pieces noted.

```sql
CREATE TABLE IF NOT EXISTS currencies (
  id         VARCHAR(64) PRIMARY KEY,
  decimals   INTEGER NOT NULL CHECK (decimals BETWEEN 0 AND 8),
  created_at BIGINT  NOT NULL
);

CREATE TABLE IF NOT EXISTS balances (
  player_uuid  VARCHAR(36) NOT NULL,
  currency_id  VARCHAR(64) NOT NULL REFERENCES currencies(id),
  balance      BIGINT NOT NULL DEFAULT 0 CHECK (balance >= 0),
  total_earned BIGINT NOT NULL DEFAULT 0 CHECK (total_earned >= 0),
  total_spent  BIGINT NOT NULL DEFAULT 0 CHECK (total_spent >= 0),
  version      BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (player_uuid, currency_id)
);
CREATE INDEX IF NOT EXISTS idx_balances_top ON balances(currency_id, balance, player_uuid);

-- SQLite: no IF NOT EXISTS for columns, so the runner checks PRAGMA table_info first.
-- MariaDB: ADD COLUMN IF NOT EXISTS.
ALTER TABLE transactions ADD COLUMN currency_id VARCHAR(64) NOT NULL DEFAULT 'donutshards:shards';
CREATE INDEX IF NOT EXISTS idx_transactions_player_currency_time
  ON transactions(player_uuid, currency_id, created_at);
```

- `transactions.currency_id` has no foreign key: SQLite does not allow adding a `REFERENCES` column with a non-null
  default. The ledger code validates the currency instead.
- The `CHECK` constraints make a negative balance impossible even if a future code bug tries it. MariaDB enforces `CHECK` from 10.2.1.
- SQLite foreign keys are off by default; the pool will run `PRAGMA foreign_keys=ON` on each connection.
- `idempotency_key` stays globally `UNIQUE`. Keys built by the new code include the currency, so the same key can never
  mean two different currencies.
- A transfer is same-currency only. Its two ledger rows share a correlation ID, as today, and both carry `currency_id`.

## 4. Migration procedure

1. **Baseline (V1):** the upstream statements run exactly as they do today and are recorded as version 1. They are not
   checksummed, so upstream edits to that list never break the fork.
2. **Pre-check:** `players` and `transactions` must have the columns the code expects; if not, abort with a clear error before changing anything.
3. **Backup:** SQLite: copy the database file to `plugins/DonutShards/backups/` before V2. MariaDB: nothing is dropped
   or rewritten (D5), so `players` is itself the safety copy; the docs will tell admins to take a `mysqldump` first.
4. **V2 steps are safe to re-run,** because MariaDB commits DDL immediately and a crash halfway must be recoverable:
   create tables, add the column, insert the default currency, then copy balances with
   `INSERT ... SELECT uuid, 'donutshards:shards', balance, total_earned, total_spent, version FROM players`
   skipping rows that already exist. On SQLite the whole step runs in one transaction.
5. **Verify before recording:** row count and `SUM(balance)`, `SUM(total_earned)`, `SUM(total_spent)` of the default
   currency in `balances` must equal `players`, and no `transactions` row may lack a `currency_id`. On any mismatch, abort
   startup and do **not** write the version row.
6. **Record** `(2, checksum, applied_at)` in `schema_version`. On later starts, a version above what the jar knows, or a
   stored V2 checksum that differs from the migration text, stops the plugin with a clear message.

## 5. Rules for the new ledger code

- One database transaction per operation. On MariaDB lock rows with `FOR UPDATE`; transfers lock in sorted UUID order.
- Look up the idempotency key again after taking the locks (defect 1).
- `Math.*Exact` everywhere; the maximum balance is per currency; no floating point anywhere.
- A disabled or unknown currency rejects every operation (Phase 3).

## 6. Test plan for the Phase 2 code

- **Fixture:** a test builds a database from the V1 DDL and fills it with varied data: zero balance, a balance at the
  maximum, non-zero totals, both sides of a transfer, a `rolled_back = 1` row. Then it runs the migration and asserts:
  per-player balances and totals match; every transaction carries the default currency; `players` is unchanged;
  re-running changes nothing; a simulated crash halfway can be re-run; a mismatch aborts without recording the version;
  a newer version and a changed checksum are refused.
- **Regression:** the existing `TransactionRepositoryTest` and `LedgerFeaturesTest` must pass unchanged through the delegation.
- **Concurrency:** many threads using the same idempotency key produce one ledger row and the same result for every caller (SQLite in CI).
- **MariaDB:** a CI job with a MariaDB service container (test-only) would run the same tests. Proposed for approval below.

## 7. Points for you to approve or change

1. D1 to D10 as written, especially **D5** (legacy columns kept, no downgrade).
2. Add a MariaDB service container job to CI, used for tests only. Without it, MariaDB behaviour stays untested until Phase 11.
3. Optional: a copy of your real DonutShards database (the SQLite file) would let me run the migration against real data
   in a test. If you do not use DonutShards yet, the generated fixture covers the check. I would not commit anyone's player data.
