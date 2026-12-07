# Testing — NeoForge 1.21.1 fork

This fork supports NeoForge only. Fabric test tasks, loader-parity checks, and multi-loader matrix jobs have been removed intentionally.

## Test layers

| Layer | Location | Command |
|---|---|---|
| Common unit tests | `common/src/test` | `./gradlew :common:test` |
| NeoForge unit tests | `neoforge/src/test` | `./gradlew :neoforge:test` |
| Static/format checks | root Gradle tasks | `./gradlew spotlessCheck checkImportBoundaries checkNeoForgeGameTestRegistration` |
| NeoForge GameTests | `common/src/gametest` + `neoforge/src/gametest` | `./gradlew :neoforge:runGameTestServer` |
| Restart persistence harness | same GameTest source, two processes | see below |
| Transport benchmark | opt-in GameTest harness | see below |

## Unit tests

Run all unit tests:

```bash
./gradlew test
```

Common unit tests bootstrap vanilla Minecraft registries directly. They register real mod content through `DomainRegistrations` so resource, registry, menu, persistence, machine, pipe, power, forestry, and requester behavior is tested without a running server.

The common test bootstrap contains a deliberate reflection-only unfrozen-registry hook because vanilla `Bootstrap.bootStrap()` freezes registries. Keep that workaround confined to `MinecraftTestEnvironment`; production code must not depend on it.

## GameTests

Shared bodies live in `common/src/gametest`; NeoForge entry points live in `neoforge/src/gametest`.

Run the full suite:

```bash
rm -rf neoforge/runs/gameTestServer
./gradlew :neoforge:runGameTestServer
```

Every registration class must have:

```java
@GameTestHolder("logistics_gametest")
@PrefixGameTestTemplate(false)
```

`./gradlew checkNeoForgeGameTestRegistration` statically checks catalog/registration consistency and guards against accidental deletion. CI runs `tools/ci/run_gametest.sh`, which additionally parses the server completion log. A run is valid only when:

1. the server reaches `GAME TESTS COMPLETE`,
2. `All <n> required tests passed` is present,
3. `<n>` exactly matches the shared-test catalog,
4. no failure markers are present,
5. the million-item conservation test remains registered.

Important coverage includes transport conservation, the million-item high-throughput stress test, chunk unload/reload, Remote Gateway, Request Pipe, provider/extractor/supplier/crafting, fixed-speed transport, power, farms, quarry behavior, and resource loading.

## Actual stop/restart persistence

`PipeRestartPersistenceGameTestBody` is inert unless `LOGISTICS_RESTART_PHASE` selects a phase. The valid two-phase procedure is:

```bash
rm -rf neoforge/runs/gameTestServer
LOGISTICS_RESTART_PHASE=write tools/ci/run_gametest.sh restart-write.log
LOGISTICS_RESTART_PHASE=verify tools/ci/run_gametest.sh restart-verify.log
```

The first run leaves cargo in transit and exits through the normal server stop path. The second reuses the persistent GameTest world and requires exact item conservation. Release automation runs this check. Do not delete the world between write and verify.

## Transport benchmark

The benchmark is opt-in and writes JSONL:

```bash
LOGISTICS_BENCHMARK=1 \
LOGISTICS_BENCHMARK_OUTPUT=$PWD/benchmark.jsonl \
./gradlew :neoforge:runGameTestServer
```

Optional environment variables: `LOGISTICS_BENCHMARK_DISTANCES`, `LOGISTICS_BENCHMARK_SPEEDS`, `LOGISTICS_BENCHMARK_LOADS`, `LOGISTICS_BENCHMARK_REPETITIONS`, and `LOGISTICS_BENCHMARK_LABEL`.

Use `.github/workflows/benchmark.yml` for before/after comparisons. It runs both revisions sequentially on one GitHub-hosted runner. Do not compare absolute numbers across different runners.

## CI requirements

Required local verification before review:

```bash
./gradlew build
./gradlew test
./gradlew spotlessCheck
./gradlew :neoforge:assemble
./gradlew :neoforge:runGameTestServer
```

A change that reduces test count must explain whether removal was Fabric-only or shared/NeoForge coverage. Shared/NeoForge feature coverage must not be lost.
