# CLAUDE.md

Guidance for coding agents working in `bonjinnorenka/logistics`.

## Repository direction

This is an independent **Minecraft 1.21.1 / NeoForge / Java 21** fork of upstream `indemnity83/logistics`.

- Fabric support has been removed. Do not reintroduce Fabric-only dependencies, tasks, CI, or compatibility shims.
- The single active development line is `main`; target new work and automation there. `mc/1.21.1-remote` is a retained migration reference, not an active development branch.
- Do not update Minecraft or NeoForge compatibility versions unless explicitly requested.
- Keep MOD ID `logistics` unchanged.
- Preserve registry IDs, NBT formats, network protocol, and world compatibility unless the user explicitly approves a migration.
- `common/` contains loader-independent game logic and must not import `net.neoforged.*` or `com.logistics.neoforge.*`.
- `neoforge/` contains NeoForge adapters, registration, capabilities, networking, client wiring, and GameTest registration.
- Keeping this separation is architectural hygiene, not a promise of multi-loader support.
- Do not publish to Modrinth or CurseForge. GitHub Releases is the only distribution channel.
- Do not send crash reports to the upstream Sentry project. There is no default DSN in this fork.
- Never merge PRs, change default branches, rename/delete remote branches, force-push, edit branch protection, create release tags, or publish releases unless explicitly instructed.

## Build and verification

Use Java 21:

```bash
./gradlew build
./gradlew test
./gradlew spotlessCheck
./gradlew :neoforge:assemble
./gradlew :neoforge:runGameTestServer
```

Targeted checks:

```bash
./gradlew checkImportBoundaries
./gradlew checkNeoForgeGameTestRegistration
./gradlew :neoforge:runClient
./gradlew :neoforge:runServer
```

`./gradlew build` must remain meaningful: do not disable existing tests or static checks merely to make it pass.

## Gradle layout

- `settings.gradle` includes only `common` and `neoforge`.
- `common/` compiles against vanilla Minecraft through NeoForm (`neoform_version` in `gradle.properties`).
- `neoforge/` compiles the same common sources into the shipped NeoForge mod using ModDevGradle.
- Floating library versions live in the root `build.gradle` `ext` block where Dependabot can see them.
- Minecraft/NeoForge/NeoForm compatibility pins live in `gradle.properties` and are branch policy, not Dependabot floating versions.

## GameTests

Shared GameTest bodies live in `common/src/gametest`. NeoForge registrations live in `neoforge/src/gametest` and must carry `@GameTestHolder("logistics_gametest")` and `@PrefixGameTestTemplate(false)`.

`checkNeoForgeGameTestRegistration` prevents accidental deletion or missing registration. CI also parses the GameTest completion log and fails unless the number of passed tests exactly matches the shared-test catalog.

The suite includes the million-item transport conservation stress test. Restart persistence is an opt-in two-process harness controlled by `LOGISTICS_RESTART_PHASE=write|verify` and is required in release validation.

## CI/CD

- `.github/workflows/ci.yml` — PR/push validation, unit tests, jar artifact, full GameTests.
- `.github/workflows/release.yml` — explicit fork-tag validation and GitHub Releases publication.
- `.github/workflows/benchmark.yml` — manual same-runner before/after transport benchmark.
- PR jobs must remain read-only and must not receive secrets.
- Actions are pinned to full commit SHAs.
- Do not recreate upstream Release Please, Modrinth/CurseForge publishing, Sentry release upload, Dependabot automerge, or Claude review workflows.

## Versioning and releases

Fork tags use:

```text
v<semver>-fork-mc1.21.1-neoforge
```

Example: `v0.1.0-fork-mc1.21.1-neoforge`. The embedded mod version is `<semver>+mc1.21.1.neoforge.fork`, identifying both the Minecraft/NeoForge target and the fork without changing MOD ID or world data.

Creating tags and publishing releases is maintainer-only. Agents may implement and validate workflows but must not create official release tags unless explicitly asked.

## Code style and PRs

- Follow existing Java formatting; run `./gradlew spotlessApply` when needed.
- Prefer small, focused edits and existing abstractions.
- Keep comments short and only where they explain non-obvious design constraints.
- PR titles use conventional-commit format, for example `build(neoforge): remove Fabric loader support`.
- Describe user-visible compatibility risks and verification in the PR body.
