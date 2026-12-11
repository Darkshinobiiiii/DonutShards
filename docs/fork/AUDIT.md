# Fork baseline and implementation audit

Written 2026-12-11 and updated after Phase 2. The original baseline findings are retained; current fork implementation
status and verified GitHub Actions results are recorded below.

## Upstream baseline

| Item | Value |
|------|-------|
| Upstream | https://github.com/MeherBenSalem/DonutShards |
| Default branch | `master` |
| Baseline commit | `32d6321736d40da8988759f42fbd40aa0ae8ff05` ("Merge align PR #2: fixed build workflow", 2026-12-07) |
| Version at baseline | 2.0.0 |
| Fork | https://github.com/Darkshinobiiiii/DonutShards (real GitHub fork, name unchanged) |
| Licence | Apache-2.0 (`LICENSE`, `NOTICE`: "Copyright 2026 NightBeam"), unmodified |

When this audit was written the fork's `master` was identical to the baseline commit. Upstream also has a branch
`claude/zealous-johnson-hlzwza`, which has not been examined.

## Build facts

- Gradle 9.3.1 wrapper, Kotlin DSL, Shadow plugin 9.3.1. Toolchain Java 25; bytecode release 17 (the jar runs on Java 17+).
- Compile-only: Paper API 1.20.1, VaultAPI 1.7, PlaceholderAPI 2.11.6. Shaded and relocated under
  `com.nightbeam.donutshards.lib`: HikariCP, sqlite-jdbc, mariadb-java-client, configurate-yaml, bStats.
- `./gradlew build`: unit tests and the shadow jar. `./gradlew release`: tests, source-safety check, jar and
  `SHA256SUMS.txt` in `build/release/` and `releases/`. `./gradlew compileMatrix`: compiles against Paper 1.21.1, 26.1.2,
  26.2 and 26.3.
- Supported: Paper and Folia 1.20.1 to 26.3 with one jar.
- Tests: 70 `@Test` methods across the original suite and the new database migration tests (JUnit 5 and AssertJ).
  They run as part of `./gradlew release` in GitHub Actions.

### Existing workflows (`.github/workflows/`)

| Workflow | What it does |
|----------|--------------|
| `ci.yml` | `release` (tests and jar), `compileMatrix`, plugin.yml check, publisher script tests, uploads the `donutshards-jar` artifact, then smoke boots on Paper 1.20.1, Paper 26.3 and Folia latest |
| `nightbeam-build.yml` | `./gradlew build` on push and pull request |
| `publish.yml` | Uploads `releases/*.jar` to upstream's CurseForge project on a `v*.*.*` tag or manual dispatch (needs secrets) |

Upstream's own `CI` and `Build` runs for `32d6321` were green on 2026-12-07.

## Fork build status: confirmed 2026-12-11

- Builds and tests are intentionally verified through GitHub Actions; no local test harness is used.
- The baseline passed on `cb5b6e8`. The Phase 2 migration and default-currency repository switch passed on `2bb74ad`:
  70 tests, release packaging, the Paper compile matrix and smoke boots on Paper 1.20.1, Paper 26.3 and Folia latest.
  Details and links are in [BUILD_LOG.md](BUILD_LOG.md).

## What already exists (extend, do not duplicate)

- **Economy:** the fork now uses `balances`, keyed by player UUID and currency ID; the default is
  `donutshards:shards`. BIGINT minor units, earned/spent totals and account version are stored per currency. The
  original `players.balance` and total columns are retained unchanged as a legacy safety/reference copy. New
  transactions carry `currency_id`; the ledger keeps `idempotency_key UNIQUE`, `correlation_id` and `rolled_back`.
- **API:** `DonutShardsApi` registered through Bukkit's `ServicesManager`. Methods return `CompletionStage`; amounts are
  `long`; mutations take a `MutationContext` (type, source, actor, idempotency key, metadata). Events:
  `AfkZoneEnterEvent`, `AfkZoneLeaveEvent`, `ShardRewardEvent`, `ShardPurchaseEvent`, `ShardTransferEvent`.
  `ShardBalanceChangeEvent` exists but is not fired (see `API.md`).
- **Vault:** `VaultHook` only reads the Economy provider that is already registered, to power `/shards convert`. It does
  not register DonutShards as a provider, so the CMI requirement holds today.
- **PlaceholderAPI:** expansion `donutshard_*`.
- **Commands:** `/shards` (balance, pay, top, history, booster, convert, confirmation), `/shardshop`, `/afk`,
  `/shardmanager` (give/take/set, info, history, zone, booster, board, reload). `/shards pay` works for online players only.
- **Config files:** `config.yml` (schema-version, server-id, maximum-balance, transfer, leaderboard, conversion, rewards,
  afk, boosters), `messages.yml`, `gui.yml`, `shop.yml`, `zones.yml`, `kills.yml`, `database.yml`; `YamlKeyMerger` adds
  missing keys.
- **Other features to preserve:** AFK zones, kill rewards, boosters, shop and Daily Deals, boss bars, in-world leaderboards.

## Gaps against the checklist (inputs for later phases)

- **Phase 3:** only the default shard currency is operational. Additional currency registration, independent currency
  operations, configurable decimal precision and currency-selecting API methods remain to be implemented.
- **Migrations:** V1/V2 are implemented and SQLite-tested. The original 2.0.0 code did not create a `schema_version`
  table; the fork now creates it and records both versions. MariaDB service-container and concurrency tests remain pending.
- **Payments:** `/shards pay` remains online-only; offline notifications and `paytoggle` remain Phase 6 work.
- `/shards pay` is online-only: no offline payments, pending notifications or `paytoggle`.
- API signatures are single-currency `(UUID, long)`; new currency-aware methods should be added next to them, not replace them.

## Risks and decisions to settle later

- `publish.yml` is wired to upstream's CurseForge project. Without secrets it should fail, but it still runs on a
  `v*.*.*` tag. Decide in the release phase whether to disable it on this fork or replace it with GitHub Releases.
- The workflows use deprecated Node 20 based action versions (`checkout@v4`, `setup-java@v4` and others). GitHub warns
  about them; builds still pass. Upgrade them only as a separate, small cleanup commit.
