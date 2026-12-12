# Phase 3 progress (multi-currency engine)

One row per step. A step is only marked done after its GitHub Actions runs succeeded. Earlier history is in
[BUILD_LOG.md](BUILD_LOG.md); the design is in [DESIGN-multicurrency-data.md](DESIGN-multicurrency-data.md).

| Step | What | Commit | CI | Build |
|------|------|--------|----|-------|
| 1 | `Currency`, `CurrencyId`, `CurrencyRegistry` (ids, per-currency decimals/limits, exact minor units, duplicate rejection). 9 tests. | `2415224` | [#9](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48894467213) success | [#9](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48894467136) success |
| 2 | `CurrencyStore`: stores new currencies in the `currencies` table, pins their decimals, refuses a config whose decimals differ from the stored ones (`CurrencyConflictException`), keeps and reports unregistered rows. 6 tests. | `73d7927` | [#11](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48895580687) success | [#11](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48895580460) success |
| 3 | `TransactionRepository` is currency-aware: balance, statistics, history, leaderboard, mutate, transfer and limitedRemove take a currency id, use that currency's maximum and enabled flag, and reject an idempotency key reused for another currency. The old shard-only methods delegate to `donutshards:shards`, so `TransactionService` and the rest of the plugin are unchanged. Also fixes: overflow now returns a failure result (was a `ClassCastException`), a replayed transfer reports its real amount and tax, a negative tax rate is rejected. 10 new tests in `MultiCurrencyLedgerTest`. | `1f00586` | [#13](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48896357729) success | [#13](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48896357676) success |

Both workflows run the Gradle tests, so the new tests compiled and passed; the run pages do not show test counts.

## Not done yet (in suggested order)

1. Load currencies from configuration (own file or section), build the `CurrencyRegistry`, call `CurrencyStore.sync` at
   plugin startup and log currencies that exist in the database but not in the config. The plugin still constructs
   `TransactionRepository` with the old shard-only constructor in `DonutShardsPlugin`.
2. Starting balance: `Currency.startingBalance` exists but is not applied to new accounts. Plan: write it as a ledger row
   when an account is first created so history adds up (needs a new `TransactionType` and its message handling).
3. Currency-aware `TransactionService` (its balance cache is one number per player, so it must be keyed by currency)
   before the public API exposes other currencies.
4. Concurrency tests (several threads, same key) and MariaDB tests; MariaDB is still untested.
5. Phase 3 checklist items stay unticked until the config loading and starting balance exist.

## Notes for whoever continues

- No local build harness: push to `master`, read the Actions result, then continue.
- Unknown currency ids throw `IllegalArgumentException` from the repository; the public API (Phase 4) should turn that
  into a typed result.
- Failure reasons in use: `insufficient_balance`, `balance_limit`, `invalid_amount`, `invalid_transfer`,
  `limit_reached`, `currency_disabled`, `idempotency_key_reused`. Check that the message layer has text for the two new ones.
