# Build log

Results of builds on this fork, newest last. Each entry names the commit and what was actually run.

## 2026-12-11: baseline verification (unmodified upstream code)

- Actions was enabled on the fork by the owner. The earlier docs commit (`1c2d14f`) predated that and started no runs.
- Commit `cb5b6e8` is docs-only on top of the upstream baseline `32d6321`. The Java sources, Gradle files and
  workflows are unchanged, so the runs it triggered test the unmodified upstream code.

| Workflow | Run | Result | Duration |
|----------|-----|--------|----------|
| `CI` (`ci.yml`) | [#1](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48744777740) | Success | 3m 14s |
| `Build` (`nightbeam-build.yml`) | [#1](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48744777682) | Success | 1m 41s |

- `CI`: the `build` job (2m 17s) runs `./gradlew release`, which depends on the unit tests, then `compileMatrix` and the
  plugin.yml check. The three smoke-boot jobs (Paper 1.20.1, Paper 26.3, Folia latest) also completed successfully.
- Artifacts uploaded: `donutshards-jar`, `smoke-log-paper-1.20.1`, `smoke-log-paper-26.3`, `smoke-log-folia-latest`.
- Not checked: the jar and smoke logs were not downloaded or opened, and per-test results were not read. The statements
  above rest on the jobs finishing with status Success.
- The run page shows 14 warnings. The ones read were GitHub's notices that the Node 20 based actions
  (`checkout@v4`, `setup-java@v4`, `setup-node@v4`, `upload-artifact@v4`, `setup-gradle@v4`) are deprecated. They do not
  fail the build. Upgrading those versions is optional and is left for a later cleanup.
- The `pull_request` trigger has not been exercised on the fork yet.


## 2026-12-11: Phase 2 V1/V2 migration and default-currency repository

- Commits: `90e0fdf` introduced V1 schema-version tracking; `acc968c` added V2 currency tables and switched the
  repository to the default currency; `2bb74ad` corrected invalid UUIDs in the generated legacy fixture after the
  first V2 CI run identified the test-fixture issue.
- The first run on `acc968c` failed one test because fixture transaction IDs were not valid UUIDs. The fixture was
  corrected in `2bb74ad`; production code was not weakened to accept invalid IDs.

| Workflow | Run | Result |
|----------|-----|--------|
| `CI` (`ci.yml`) | [Phase 2 CI](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48799715497) | Success |
| `Build` (`nightbeam-build.yml`) | [Phase 2 Build](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48799715130) | Success |

- CI: 70 tests passed; release packaging, the Paper compile matrix (1.21.1, 26.1.2, 26.2 and 26.3), plugin metadata
  checks, publishing-script tests and artifact upload all passed.
- Smoke boots passed on Paper 1.20.1, Paper 26.3 and Folia latest.
- The SQLite legacy fixture checks player balances/totals, transaction rows including a rolled-back row, default-currency
  tags, the generated pre-migration backup and repository reads/writes after migration.
- Not tested yet: MariaDB integration and a real server database. The fixture is generated and contains no live player data.


## 2026-12-11: handoff check and Phase 3 step 1 (currency model and registry)

### Handoff verified against GitHub

- Commits `90e0fdf`, `acc968c`, `2bb74ad` and `7b39892` are on `master`. A fifth commit, `ef8cc4e`, adds
  `.github/workflows/fork-ci-report.yml`: a fork-only helper that comments an excerpt of the failed log on the commit or
  pull request. It runs only when `CI` fails and was skipped on the runs checked here.
- [CI run 48800951150](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48800951150) is for `7b39892`:
  Success, 1m 40s, 4 artifacts, 3 smoke jobs completed. The source contains 70 `@Test` methods; per-test results were
  not read from the run.
- `SchemaMigrationRunner`, `CurrencySchemaMigration` and `TransactionRepository` were read and match the description
  above. Loose ends found, none blocking Phase 3:
  1. On SQLite a backup file is also created for a fresh, empty database.
  2. A replayed transfer still reports tax 0 and the total debit as the amount.
  3. An `ArithmeticException` inside a ledger operation is wrapped and then cast to `SQLException`, which turns it into a
     `ClassCastException` (inherited from upstream). To be fixed when the repository becomes currency-aware.
  4. The V2 checksum hashes a text descriptor, not the SQL, so the descriptor must be edited by hand if V2 ever changes.
  5. MariaDB is still untested.

### Step 1: `Currency`, `CurrencyId`, `CurrencyRegistry`

- Commit `2415224` adds the `currency` package: validated namespaced ids (`namespace:key`, lowercase, up to 64
  characters), a `Currency` record with names, symbol, decimals (0 to 8), starting and maximum balance in exact minor
  units, `BigDecimal` conversion that throws instead of rounding, and a thread-safe registry that rejects duplicate ids
  and keeps `donutshards:shards` as the enabled, 0-decimal default.
- `CurrencyRegistryTest` adds 9 tests (registry, id validation, duplicates, default rules, exact conversion, settings validation).
- Not wired into the database, the ledger or the configuration yet.

| Workflow | Run | Result | Duration |
|----------|-----|--------|----------|
| `CI` (`ci.yml`) | [#9](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48894467213) | Success (4 artifacts, 3 smoke jobs completed) | 1m 43s |
| `Build` (`nightbeam-build.yml`) | [#9](https://github.com/Darkshinobiiiii/DonutShards/actions/runs/48894467136) | Success | 1m 26s |

- Both workflows run the Gradle tests, so the new tests compiled and passed; the run pages do not show a test count.
