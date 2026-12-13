# Pipe rendering regression validation

Date: 2026-12-14
Branch: `devin/1797192208-pipe-render-performance`

## Automated validation

- `./gradlew build`: passed
- `./gradlew test checkImportBoundaries checkNeoForgeGameTestRegistration`: passed
- `./gradlew :neoforge:runGameTestServer`: **503/503 GameTests passed**
- The new resource contract test verifies that `dynamic_pipe.json` declares every shipped procedural pipe texture, so all code-generated layers are stitched into the block atlas.

The GameTest suite covers item/fluid transport, routing, orders, inventory interaction, persistence, restart behavior, and network logic. No transport simulation behavior was changed.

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
