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
