# Logistics: Automation — NeoForge 1.21.1 fork

An independent fork of [Logistics: Automation](https://github.com/indemnity83/logistics), maintained for **Minecraft 1.21.1 / NeoForge / Java 21** only. Fabric and other Minecraft versions are not supported.

Logistics adds visible in-pipe item transport, fluid handling, power distribution, forestry farms, quarry automation, and machine processing inspired by BuildCraft and Logistics Pipes.

## Fork-only features

This fork retains the fork-specific feature work now maintained on `main`, including:

- Remote Gateway and Remote Gateway v2
- modern Request Pipe GUI
- fixed-speed item transport
- external direct insertion into Basic Logistics Pipes
- provider/extractor/supplier/crafting transport improvements
- restart, chunk-boundary, and item-conservation regression harnesses

## Compatibility

- Minecraft: **1.21.1**
- Loader: **NeoForge** (`21.1.x`)
- Java: **21**
- Fabric: **not supported**
- MOD ID remains `logistics`; registry IDs, NBT, and network protocol are intentionally preserved where possible.
- Do **not** install this fork together with upstream Logistics: Automation. They use the same MOD ID.
- Back up worlds before updating or migrating from upstream.

## Download

Installable jars are published on this repository's [GitHub Releases](https://github.com/bonjinnorenka/logistics/releases). Verify the `.sha256` file next to the jar before installation. Modrinth and CurseForge are not distribution targets for this fork.

## Build from source

```bash
git clone https://github.com/bonjinnorenka/logistics.git
cd logistics
./gradlew build
```

Useful commands:

```bash
./gradlew test                              # unit tests
./gradlew spotlessCheck                     # formatting/static checks
./gradlew :neoforge:assemble                # installable NeoForge jar
./gradlew :neoforge:runGameTestServer       # full GameTest suite
./gradlew :neoforge:runClient               # development client
./gradlew :neoforge:runServer               # development server
```

The installable jar is written under `neoforge/build/libs/`. Sources jars, API jars, and GameTest classes are not player distribution artifacts.

## Continuous integration

CI builds, unit-tests, and GameTests the NeoForge mod on GitHub-hosted Ubuntu runners using Temurin JDK 21. See `.github/workflows/ci.yml`. Release validation additionally runs the two-process stop/restart persistence check before attaching a jar to GitHub Releases.

## Bug reports and contributing

Report bugs in [this fork's issue tracker](https://github.com/bonjinnorenka/logistics/issues), not upstream. Include Minecraft/NeoForge versions, mod version, logs, world reproduction steps, and whether the world previously ran upstream Logistics.

Read [`AGENTS.md`](AGENTS.md) and [`TESTING.md`](TESTING.md) before contributing. Player-visible changes use conventional-commit PR titles.

## License and credits

MIT license. Upstream copyright, [`CREDITS.md`](CREDITS.md), and dependency/asset license notices are retained. This repository is derived from [indemnity83/logistics](https://github.com/indemnity83/logistics); please review upstream license notices before redistribution.
