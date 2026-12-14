# Pipe rendering regression validation

Date: 2026-12-14
Branch: `devin/1797192208-pipe-render-performance`

## Automated validation

Final follow-up validation:

- `./gradlew build`: passed
- `./gradlew test checkImportBoundaries checkNeoForgeGameTestRegistration spotlessCheck`: passed
- `./gradlew :neoforge:compileBenchmarkJava`: passed
- `./gradlew :neoforge:runGameTestServer`: **503/503 GameTests passed**
- `FluidPipeDisplayFillTest`: 3/3 passed. It covers fadeout eventually crossing the shared cutoff, the cutoff boundary itself, and re-entry eligibility when physical fluid returns.
- `PipeTextureBasesContractTest`: passed. It verifies exact consistency among `PipeTextureBases.ALL`, non-particle keys and exact texture references in `dynamic_pipe.json`, and the shipped PNG resources.
- Product-jar inspection: `jar tf neoforge/build/libs/logistics-0.0.0-dev.neoforge.jar | grep -E 'RenderBenchmarkTraffic|neoforge/benchmark'` returned **0 entries**. Destructive benchmark-world mutation is not present in the product jar.
- `./scripts/benchmark/test_run_render_benchmark_safety.sh`: passed. It verifies that a missing/unmarked copy source, copy failure, unmarked target, and source/target containment are rejected while preserving the pre-existing target world; it also verifies successful staged-copy installation.

The GameTest suite covers item/fluid transport, routing, orders, inventory interaction, persistence, restart behavior, and network logic. No transport simulation behavior was changed.

## Follow-up rendering validation

- **Fluid drain recovery:** after dense water transport was stopped and the fadeout completed, `fluid_ber_calls` dropped from 1,533 on the drain frame to 0 for every following measured frame; fluid BER wall time correspondingly dropped from 5.442 ms to 0. Raw data: `raw/followup_improved_fluid_drain_stop.csv`.
- **Never-used empty control:** the same dense empty-pipe scene had 0 fluid BER calls/time throughout. Raw data: `raw/followup_improved_dense_empty_unused.csv`.
- **Targeted wrench invalidation:** wrench-held body visibility changes scan currently loaded chunks around the camera and invalidate only pipe-containing sections. In the 5,000-pipe stress scene this scheduled exactly 33 sections per toggle and reduced measured shared-worker CPU by about 67% versus an `allChanged()` comparison patch while retaining immediate visual updates. Raw data: `raw/followup_wrench_targeted.csv` and `raw/followup_wrench_allchanged.csv`.
- **Power/marking stress:** stable power produced zero steady-state pipe-mesh evaluation work. Even 2,500 smart pipes changing power state every 5 ticks did not regress frame mean/P95 relative to stable power in the software-rendered environment, although background worker cost rose. No dynamic overlay redesign was therefore added. Raw data: `raw/followup_logistics-render-benchmark-powerstress_*.csv`.
- **Dense-scene validation after fixes:** static 5,000 pipes remained at 0 item/fluid BER cost; active 5,000 pipes remained far below the original 145.54 ms/frame BER baseline. Raw data: `raw/followup_logistics-render-benchmark-validation_static_5000_v2.csv` and `raw/followup_logistics-render-benchmark-validation_active_5000_v2.csv`.
- **Closed JFR evidence:** `raw/followup_logistics-render-benchmark-validation_active_5000_v2.jfr.gz` is gzip-compressed raw data; after decompression it is readable with `jfr print`, proving that it is not a truncated killed-process recording.

## Appearance contract validation

The follow-up appearance scene was generated in a clean benchmark world and visually checked in `evidence/appearance_contract_client.png` and `evidence/appearance_contract_zoom.png`. The scene covers:

- powered Basic Logistics Pipes using a real Power Junction;
- Gold Transport Pipes in powered and unpowered states;
- normal/weathered/oxidized Copper Transport Pipes;
- copper pipes with multiple pipe-marking colors;
- direction-tinted Item Filter Pipe overlays;
- Item Merger Pipe feature/output-face appearance.

The zoomed evidence shows the powered green/black logistics state, distinct powered/unpowered gold rows, copper weathering variation, colored marking inserts, cyan filter rows, and the light item-merger feature row. Orientation-specific assertions are limited to what is visible in the image.

## Client/UI validation

Validated in the NeoForge development client using the dense prepared pipe world.

Passed:

- Static copper item/fluid pipe bodies and connection arms render after world load.
- Static appearance before/after is visually nearly identical; see `appearance_comparison_5000.png` and the benchmark report.
- Traveling diamond items are visible through normal pipe bodies after the migration; see `baseline_items_visible.png` and `improved_items_visible.png`.
- With pipe bodies hidden, traveling items remain visible as floating dynamic payloads; see `improved_items_bodyoff.png`.
- `/logistics_render fluids false` hides only the blue fluid payload; `true` restores it.
- `/logistics_render body false` hides static pipe bodies/arms; `true` restores them.
- Holding the Logistics wrench temporarily reveals bodies while body rendering is configured off; putting the wrench away hides them again.
- `config/logistics-client-render.json` is written and retains configured values.
- Breaking a pipe removes the core and neighboring arm meshes; placing it again updates the chunk mesh without a resource reload.
- F3+T resource reload preserves pipe body, arm, and fluid rendering.
- Saving/quitting and re-entering the world preserves pipe mesh rendering.
- `/logistics_render distance 8` and `/logistics_render distance 64` are accepted and persisted.

Multiplayer validation:

- A dedicated NeoForge server was started with the dense pipe world and a separate development client joined `localhost:25565`.
- Static pipe meshes rendered correctly after initial multiplayer chunk sync; see `multiplayer_pipe_mesh.png`.
- `/logistics_render body false` was executed as a client-side command on the multiplayer client and hid pipe bodies locally; see `multiplayer_bodyoff.png`. `/logistics_render body true` restored them.

## Investigation note: transient item-visibility concern

An initial exploratory UI run did not reproduce traveling items in a reused, heavily lagging dense world and incorrectly raised the possibility that chunk-mesh depth writing always hid items. A controlled re-test disproved that for the current implementation:

- baseline live injection: items are visible (`baseline_items_visible.png`);
- improved live injection: items are visible through normal bodies (`improved_items_visible.png`);
- improved body-hidden mode: many items are clearly visible (`improved_items_bodyoff.png`).

The earlier observation is therefore not treated as a rendering regression. The dense benchmark world can accumulate extreme server lag (`Can't keep up` warnings), which makes manual command/input timing unreliable.

## Known limitations / untested items

- Dynamic-distance visual culling was benchmarked and the setting was persisted, but its exact visual cutoff was not separately screenshot-verified.
- Manual right-click placement was inconclusive in the heavily lagging dense world; mesh refresh after placement was instead verified with `/setblock` plus break/place behavior.
- Embeddium/Sodium compatibility was not live-tested. The implementation uses NeoForge's standard `IDynamicBakedModel`/`ModelData` chunk-mesh path, like the existing cable model, rather than a custom render pipeline.
- Real-GPU behavior was not tested because the VM uses llvmpipe software rendering.
- Cache growth is bounded structurally: baked pipe geometry uses a synchronized 512-entry access-order LRU and immutable visual snapshots are replaced per block entity rather than accumulated globally.
