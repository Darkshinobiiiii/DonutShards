# DonutShards — Fork Enhancement Instructions & Completion Checklist

> Progress is tracked in this copy of the checklist. Last updated 2026-12-11 (Phase 1 complete; Phase 2 V1/V2 migration and default-currency repository switch implemented and CI-verified on `2bb74ad`).
> Baseline and audit notes: [AUDIT.md](AUDIT.md). Build results: [BUILD_LOG.md](BUILD_LOG.md). Phase 2 design: [DESIGN-multicurrency-data.md](DESIGN-multicurrency-data.md).

## Project goal

Continue the existing **DonutShards** project as a genuine GitHub fork of:

https://github.com/MeherBenSalem/DonutShards

Keep the project name **DonutShards**. Do not rename it to ArcEconomy or create an unrelated replacement project.

Your task is to improve the existing plugin carefully, in the right order, and keep the repository buildable throughout development. This is a long-term project, not a one-shot rewrite.

**Important: work incrementally.** Complete the essential foundation first. Only move to optional/side features after the core economy, API, data safety and compatibility are working. Do not attempt every feature in one huge coding session or burn through the available credits.

---

## 1. Working rules

- [ ] Inspect the complete upstream repository before changing code. *(Survey done, see AUDIT.md; classes not yet read are read when a phase touches them. The whole data layer has now been read.)*
- [x] Confirm the current default branch, build system, Java version, supported server versions, licence and latest upstream commit.
- [x] Create a real GitHub fork under my connected GitHub account. Keep the repository named **DonutShards**. If GitHub automatically names the fork differently because of a naming conflict, explain the situation before choosing an alternative.
- [ ] Keep the original repository configured as the `upstream` remote and my fork as `origin`. *(GitHub records the fork relationship; the local remotes belong in your clone and will be documented in UPSTREAM_SYNC.md.)*
- [x] Preserve the original licence, copyright notices and attribution.
- [ ] Preserve all existing working DonutShards features and existing configuration values.
- [ ] Do not rewrite the plugin from scratch.
- [ ] Do not add unnecessary dependencies, integrations, abstractions or side features.
- [ ] Do not implement VaultUnlocked. I will not use it.
- [ ] Do not register DonutShards as a competing normal Vault economy provider. CMI must remain the server's normal Vault economy provider.
- [ ] Keep the code readable, documented and maintainable.
- [ ] Never claim something works or a test passed unless it was actually tested.
- [ ] Use GitHub Actions for builds and tests. Do not set up a local test harness or spend credits running a local build unless I explicitly ask.

### Work in small stages to conserve credits

At the start of each work session:
1. Read this checklist and identify the next incomplete essential task.
2. Work only on that task and its necessary dependencies.
3. Avoid exploring or implementing unrelated optional features.
4. Build and test the changes.
5. Commit the completed work to GitHub with a clear, descriptive commit message.
6. Update this checklist in the repository.
7. Report briefly what changed, what was tested, the commit link and the next task.

Do not make one enormous commit containing many unrelated features. Keep commits small and frequent. Push completed, working milestones to the GitHub repository.

If a task is too large for one session, split it into smaller tasks and commit each working stage. Do not leave the default branch broken.

---

## 2. Correct implementation order

Follow these phases in order. Do not jump to optional features while an earlier essential phase is incomplete.

### Phase 1 — Audit, fork and establish a reliable build

- [x] Inspect the existing source code, commands, configuration, database, API, integrations and tests. *(Survey level, see AUDIT.md.)*
- [x] Identify which features already exist so they are extended rather than duplicated.
- [x] Create the genuine GitHub fork named DonutShards. *(https://github.com/Darkshinobiiiii/DonutShards)*
- [x] Record the upstream repository URL, branch and baseline commit SHA. *(`master`, `32d6321736d40da8988759f42fbd40aa0ae8ff05`)*
- [x] Confirm that the unmodified fork builds successfully. *(CI #1 and Build #1 both succeeded on `cb5b6e8`, a docs-only change on the baseline. See BUILD_LOG.md. CI #2 and Build #2 also passed on `1b45b63`.)*
- [x] Set up or repair GitHub Actions so every push/PR can compile the plugin and run available tests. *(Upstream's `ci.yml` and `nightbeam-build.yml` work on the fork as shipped; no repair was needed. The pull-request trigger has not been exercised yet.)*
- [x] Make the first small commit containing only the fork/build/CI foundation and relevant documentation.

**Do not start adding features until the original fork builds reliably.**

### Phase 2 — Protect existing data and design the multi-currency foundation

This is the most important technical foundation. Design it before adding lots of commands.

- [x] Review the current balance and transaction database schema. *(Done by reading the code; findings in DESIGN-multicurrency-data.md section 1.)*
- [x] Design currency-aware accounts so every balance belongs to a distinct currency ID. *(`currencies`/`balances` tables and default ID `donutshards:shards`; registering additional currencies remains Phase 3.)*
- [x] Use exact integer-based storage; do not use floating-point balances. *(BIGINT/long minor units; default shards remain 0 decimals. Configurable precision remains Phase 3.)*
- [x] Add safe, versioned database migrations. *(V1 legacy baseline + V2 currency schema; unknown versions and changed V2 checksum are rejected.)*
- [x] Ensure existing DonutShards balances migrate into the default currency without being lost. *(SQLite fixture compares every player's balance, totals and version.)*
- [x] Preserve existing transaction history and player data wherever possible. *(Transactions are retained and tagged; legacy player balance columns remain unchanged.)*
- [x] Add database constraints and transaction handling to prevent duplicate or inconsistent transfers. *(Non-negative constraints, currency FK and idempotency re-checks after locks; MariaDB concurrency coverage remains pending.)*
- [x] Test migration using a copy of an existing database. *(Generated legacy V1 SQLite fixture; no live player database was used.)*
- [x] Commit this foundation separately. *(Implementation: `acc968c`; fixture correction: `2bb74ad`; CI green.)*

Do not add bank accounts, cheques or item-selling systems at this stage.

### Phase 3 — Implement the essential multi-currency engine

- [ ] Add independent currencies with unique IDs, such as `donutshards:shards` and `donutshards:tokens`.
- [ ] Give each currency its own player balances and transaction history.
- [ ] Add currency metadata: singular/plural names, symbol, display format and decimal precision.
- [ ] Add safe currency registration and lookup.
- [ ] Prevent duplicate IDs and accidental currency collisions.
- [ ] Add configurable starting balance, maximum balance and enabled/disabled status.
- [ ] Ensure operations on one currency cannot change another currency's balance.
- [ ] Keep the existing shard currency as the default so old commands continue to work.
- [ ] Add tests for independent balances, precision, limits and concurrent operations.
- [ ] Commit when the engine is working.

### Phase 4 — Build the public API

The API is a core requirement because other plugins must be able to use DonutShards currencies.

- [ ] Provide a stable public API for retrieving the DonutShards service.
- [ ] Register the API through Bukkit's `ServicesManager`.
- [ ] Allow other plugins to list currencies and retrieve one by ID.
- [ ] Allow plugins to read balances for a selected currency.
- [ ] Allow safe deposits, withdrawals and transfers.
- [ ] Provide asynchronous operations using `CompletableFuture` or `CompletionStage` for database-backed work.
- [ ] Provide typed results and useful error information.
- [ ] Add currency/provider registration interfaces so compatible plugins can integrate without editing DonutShards internals.
- [ ] Add documented events for balance changes, deposits, withdrawals and transfers.
- [ ] Ensure events are fired on the correct Paper/Folia thread.
- [ ] Provide a small example integration showing how another plugin selects a currency and reads or changes a balance.
- [ ] Write concise API documentation and commit this phase.

Do not build a complicated framework before the basic API works. Add only the interfaces and extension points that are actually needed.

### Phase 5 — CMI and Vault compatibility

My intended server setup is:

- CMI manages the normal server money.
- Vault continues to use CMI as its normal economy provider.
- DonutShards manages its own separate currencies, such as Shards.
- Other plugins that explicitly support the DonutShards API can choose and use those currencies.

Requirements:

- [ ] Preserve the existing DonutShards Vault conversion feature if it works.
- [ ] Detect and use the existing Vault economy provider for conversions where configured.
- [ ] Do not register DonutShards as the default Vault economy provider.
- [ ] Do not replace or interfere with CMI's Vault provider.
- [ ] Clearly document that ordinary legacy Vault plugins use the one selected Vault economy, normally CMI money.
- [ ] Document that plugins must use the DonutShards API to select DonutShards currencies.
- [ ] Test that CMI and DonutShards can run together without provider conflicts.
- [ ] Commit the integration and documentation.

**Do not add VaultUnlocked or another multi-currency Vault implementation.** It is not needed for my setup.

### Phase 6 — Essential player payments and administration

Only after the engine, API and data migrations are working:

- [ ] Add offline player-to-player payments using UUIDs.
- [ ] Ensure an invalid/unresolved recipient never causes the sender to lose money.
- [ ] Persist offline payment notifications until the recipient next joins.
- [ ] Add `/shards paytoggle` to control whether a player accepts incoming payments.
- [ ] Add configurable payment cooldowns, limits, tax and large-payment confirmation.
- [ ] Prevent self-payments and duplicate/concurrent payment exploits.
- [ ] Make existing commands continue to use the default shard currency.
- [ ] Add optional currency arguments to balance, pay, history and leaderboard commands.
- [ ] Add currency administration commands with permission checks.
- [ ] Add paginated, currency-specific transaction history.
- [ ] Add safe transaction rollback using compensating transactions; never erase history.
- [ ] Prevent a transaction from being rolled back twice.
- [ ] Test online payments, offline payments, restart persistence, preferences, taxes and rollback.
- [ ] Commit each completed group of features.

### Phase 7 — Configuration and messages

Configuration quality is essential, but do not expose dozens of settings that are not implemented or needed.

- [ ] Keep `config.yml` focused on essential settings and sensible defaults.
- [ ] Put player-facing and administrator-facing text in `messages.yml`.
- [ ] Make messages editable, with consistent colour/format support.
- [ ] Add clear comments explaining non-obvious configuration options.
- [ ] Add a separate currency configuration file only if it makes currency management clearer and safer.
- [ ] Preserve existing configuration during upgrades.
- [ ] Add missing default keys without overwriting user values.
- [ ] Validate configuration values and report invalid settings clearly in console.
- [ ] Do not require users to edit Java code for normal configuration changes.
- [ ] Keep optional/advanced settings out of the default config until their features are implemented.

Every new command, permission, currency option and player-facing message should be configurable where appropriate.

### Phase 8 — PlaceholderAPI and existing feature compatibility

- [ ] Extend PlaceholderAPI with currency-specific balance and display placeholders.
- [ ] Avoid blocking database calls during placeholder requests.
- [ ] Preserve existing AFK rewards and zones.
- [ ] Preserve kill rewards, multipliers and boosters.
- [ ] Preserve the shard shop and Daily Deals.
- [ ] Preserve boss bars, leaderboards and existing commands.
- [ ] Ensure existing configurations continue to work.
- [ ] Add regression tests for important existing functionality.
- [ ] Commit the changes.

---

## 3. Optional features — only after all essential phases pass

These are side features. Do not work on them early just because they sound interesting.

### Phase 9 — Optional economy features

- [ ] Item worth system.
- [ ] `/sell hand` and `/sell all`.
- [ ] Secure physical currency notes/cheques with duplicate-redemption protection.
- [ ] Optional bank accounts.
- [ ] Optional payment requests.
- [ ] More advanced conversion rates and fees.
- [ ] Additional leaderboard options and economy statistics.

Before implementing any of these, check whether the feature is genuinely useful, compatible with the current architecture and safe to maintain. Skip anything unnecessary rather than bloating the plugin.

### Phase 10 — Import, export and operational tools

- [ ] Add safe balance export.
- [ ] Add import tools only for sources that can actually be read.
- [ ] Provide a dry-run mode and detailed import report.
- [ ] Back up data before imports.
- [ ] Never silently overwrite existing balances.
- [ ] Add useful administrator audit/search tools.
- [ ] Add database backup/restore only if it can be implemented reliably.

### Phase 11 — Final release quality

- [ ] Run the full test suite.
- [ ] Test SQLite and MariaDB/MySQL where supported. *(Supported databases are SQLite and MariaDB; MySQL is not claimed, see DESIGN-multicurrency-data.md.)*
- [ ] Test on the documented Paper/Purpur versions.
- [ ] Check Folia compatibility and thread ownership where supported.
- [ ] Verify plugin startup, shutdown and missing-optional-dependency behaviour.
- [ ] Verify the release JAR and its dependencies.
- [ ] Update README, API, commands, permissions, configuration, migration and changelog documentation.
- [ ] Generate a SHA-256 checksum.
- [ ] Publish the tested JAR as a GitHub Actions artifact and GitHub Release.
- [ ] Mark the checklist items complete only when the corresponding work is implemented and tested.

---

## 4. Keep upstream updates easy

This fork must remain maintainable when the original DonutShards project receives fixes or new releases.

- [ ] Keep the original repository as the `upstream` Git remote.
- [ ] Keep the fork as `origin`.
- [x] Record the upstream baseline SHA. *(In AUDIT.md.)*
- [ ] Keep custom multi-currency code separated from original code wherever practical. *(Planned in the design: new `currency` package, three upstream files touched.)*
- [ ] Avoid large unnecessary edits to upstream classes.
- [ ] Document every upstream file that must be modified for custom functionality.
- [ ] Add `UPSTREAM_SYNC.md` explaining how to fetch, compare, merge and test upstream changes.
- [ ] Add a GitHub Actions workflow that periodically checks for upstream commits and creates a report or reviewable update branch/PR.
- [ ] Never automatically merge unreviewed upstream changes into the release branch.
- [ ] After an upstream sync, run the build and relevant regression tests before merging.

The goal is to make future upstream bug fixes easy to incorporate, not to create a complicated patch-management system that takes more effort than maintaining the plugin.

---

## 5. GitHub Actions and continuous commits

Use GitHub Actions to build the plugin. Do not rely on my local computer to produce the release JAR.

- [x] Configure a workflow for pushes and pull requests. *(Fork CI and Build workflows both triggered on the current code commit.)*
- [x] Build using the repository's Gradle wrapper. *(`release`, `compileMatrix` and `build` passed in GitHub Actions on `2bb74ad`.)*
- [x] Run tests. *(70 tests passed in GitHub Actions. The first V2 fixture attempt failed on invalid UUID test data; corrected in `2bb74ad` and rerun green.)*
- [x] Upload the built JAR as an Actions artifact for successful builds. *(`donutshards-jar` uploaded by the successful Phase 2 CI run.)*
- [ ] Add release publishing when a version/tag is ready.
- [ ] Keep generated build folders, local databases and credentials out of Git.
- [ ] Commit and push after each logical, tested milestone.
- [ ] Keep the repository usable throughout development.

If a build fails, fix it before moving to unrelated features.

---

## 6. If you need help from another AI

If you get stuck, encounter an unfamiliar API, need a second opinion, or cannot confidently resolve a technical issue:

1. Do not guess or implement a risky workaround.
2. Do not burn the remaining credits repeatedly trying random fixes.
3. Prepare a concise, self-contained prompt that I can give to another AI.
4. Include the exact problem, relevant file paths, error messages, what you tried, current branch/commit, and what kind of answer or fix is needed.
5. Clearly state whether the other AI should only investigate or is expected to propose code changes.
6. Wait for me to bring back the response before proceeding if the answer affects the architecture or data safety.

Keep a `HANDOFF.md` file for unresolved issues if useful. Do not include credentials, tokens or private server information in handoff prompts.

---

## 7. Progress reporting format

After each meaningful work session, report in this concise format:

**Completed**
- [x] Specific task completed and tested.
- [x] Specific task completed and committed.

**Still pending**
- [ ] Next task.
- [ ] Remaining issue.

**Build/test**
- Build result:
- Tests run:
- Known failures or limitations:

**GitHub**
- Branch:
- Latest commit:
- Commit link:
- Actions build/artifact link, if available:

**Next step**
- State only the next logical task. Do not start optional features prematurely.

Update the checklist in the repository itself, not just in chat.

---

## 8. Definition of done

The essential project is not complete until:

- The fork builds through GitHub Actions.
- Existing DonutShards data and features are preserved.
- Multiple independent currencies work correctly.
- The public API is usable by another plugin.
- CMI remains the normal Vault provider.
- DonutShards currencies can be selected through the DonutShards API.
- Offline payments and persistent notifications work.
- Configuration and messages are customizable.
- Database migrations and transaction safety are tested.
- The project has clear upstream-sync instructions.
- A tested JAR can be obtained from GitHub Actions.

**Continue with Phase 3 — the general multi-currency engine — only after the Phase 2 migration foundation is stable. Work one logical task at a time, use GitHub Actions for builds/tests (no local harness), push each completed task, and leave optional features until the essential system works.**
