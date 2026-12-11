# Phase 3 progress (multi-currency engine)

One row per step. A step is only marked done after its GitHub Actions runs succeeded. Earlier history is in
[BUILD_LOG.md](BUILD_LOG.md); the design is in [DESIGN-multicurrency-data.md](DESIGN-multicurrency-data.md).

| Step | What | Commit | CI | Build |
|------|------|--------|----|-------|
| 1 | `Currency`, `CurrencyId`, `CurrencyRegistry` (ids, per-currency decimals/limits, exact minor units, duplicate rejection). 9 tests. | `2415224` | [#9](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48894467213) success | [#9](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48894467136) success |
| 2 | `CurrencyStore`: stores new currencies in the `currencies` table, pins their decimals, refuses a config whose decimals differ from the stored ones (`CurrencyConflictException`), keeps and reports unregistered rows. 6 tests. | `73d7927` | [#11](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48895580687) success | [#11](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48895580460) success |

Both workflows run the Gradle tests, so the new tests compiled and passed; the run pages do not show test counts.

## Not done yet

- Make `TransactionRepository` currency-aware (next step).
- Load currencies from configuration and sync them at plugin startup.
- Starting balance (stored on `Currency`, not applied to new accounts yet).
- Per-currency enabled flag and maximum in every operation.
- Tests for independent balances across currencies at ledger level.
- MariaDB is still untested.
