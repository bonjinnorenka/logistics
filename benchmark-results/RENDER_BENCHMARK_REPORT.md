# Logistics pipe render benchmark report

Date: 2026-12-14
Branch: `devin/1797192208-pipe-render-performance`
Baseline commit: `6cc96e167` (plus benchmark-only instrumentation in a separate measurement worktree)

## Measurement environment and method

- Minecraft 1.21.1, NeoForge 21.1.228, Java 21, singleplayer integrated server
- Reference VM graphics: Mesa llvmpipe software rendering; the NVIDIA T4 device is present but has no installed driver
- Window: 854x480; render distance 8; simulation distance 8; VSync off; FPS limit 260; clouds off; particles minimal
- Fixed overhead camera: `(0.5, 125, 0.5)`, yaw `0`, pitch `90`
- Dense layout: 5,000 pipes total (2,500 copper item pipes and 2,500 copper fluid pipes), arranged as 100 columns x 50 adjacent rows at y=101; 2,993 pipes were inside the measured view/BER set
- Scale layouts: 100 pipes = 50 item + 50 fluid; 1,000 pipes = 500 item + 500 fluid
- Active transport: deterministic server-side injection every 20 ticks. Item pipes receive at most one forced item while empty; fluid pipes receive water through the normal acceptance path
- Primary indicators: frame time and render-thread CPU time. `item_ber_nanos`/`fluid_ber_nanos` measure only Logistics BER body execution. Allocation is render-thread allocation per frame.
- Absolute FPS/frame times are software-rendering results and must not be interpreted as real-GPU FPS.

Reproduction instructions are in `../scripts/benchmark/README.md`. Raw per-frame CSV files are in `raw/`.

## Dense static comparison: 5,000 empty pipes

This is the most important quality-preserving comparison: A is the old renderer and B is the chunk-mesh renderer with all normal visuals enabled.

| condition | frames | frame mean / median / P95 / P99 ms | render-thread CPU mean ms | alloc MB/frame | item BER ms | fluid BER ms | server ms/tick | GC count/time |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| A: before, normal rendering | 600 | 141.54 / 135.94 / 170.70 / 194.04 | 132.50 | 15.687 | 14.30 | 13.52 | 9.97 | 159 / 415 ms |
| B: after, normal-equivalent rendering | 300 | 113.49 / 109.44 / 133.87 / 162.21 | 111.29 | 1.103 | 0.00 | 0.00 | 10.12 | 14 / 31 ms |

Quality-preserving deltas:

- Logistics static BER time: **27.82 ms/frame -> 0.00 ms/frame** in the empty-pipe scene
- Render-thread CPU: **132.50 -> 111.29 ms/frame (-16.0%)**
- Wall frame time: **141.54 -> 113.49 ms/frame (-19.8%)**
- Render-thread allocation: **15.687 -> 1.103 MB/frame (-93.0%)**
- GC during measurement: **159 collections / 415 ms -> 14 collections / 31 ms**

The end-to-end CPU reduction is smaller than the Logistics-specific reduction because llvmpipe rasterization, vanilla chunk rendering, GUI, and integrated-server contention dominate the remaining frame time.

## Dense active-transport comparison

The active runs use the same fixed 400-tick simulation window. Server MSPT is approximately 93 ms in both A and B because this is an extreme stress scenario; therefore wall frame time includes severe integrated-server CPU contention.

| condition | frames | frame mean / median / P95 / P99 ms | render-thread CPU mean ms | alloc MB/frame | item BER ms | fluid BER ms | Logistics BER total ms | client traveling items | server ms/tick |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| A: before, normal rendering | 95 | 228.96 / 229.74 / 253.70 / 261.04 | 224.55 | 26.291 | 22.23 | 123.31 | 145.54 | 1,295.7 | 93.61 |
| B: after, normal-equivalent rendering | 104 | 196.70 / 195.33 / 223.74 / 239.63 | 187.69 | 11.161 | 11.60 | 10.94 | 22.55 | 1,907.2 | 92.55 |
| C: after, dynamic distance 32 | 129 | 165.80 / 163.46 / 206.16 / 229.66 | 155.83 | 6.456 | 7.76 | 4.91 | 12.67 | 1,136.5 | 95.57 |
| D: after, items+fluids hidden | 201 | 111.97 / 109.17 / 136.36 / 152.76 | 107.66 | 1.368 | 0.00 | 0.00 | 0.00 | 0.0 | 99.39 |
| E: after, bodies+payloads hidden | 258 | 82.38 / 81.50 / 106.36 / 125.11 | 78.14 | 1.274 | 0.00 | 0.00 | 0.00 | 0.0 | 98.44 |

A vs B active-transport deltas:

- Logistics BER time: **145.54 -> 22.55 ms/frame (-84.5%)**
- Fluid BER time: **123.31 -> 10.94 ms/frame (-91.1%)**
- Item BER time: **22.23 -> 11.60 ms/frame (-47.8%)**
- Render-thread CPU: **224.55 -> 187.69 ms/frame (-16.4%)**
- Wall frame time: **228.96 -> 196.70 ms/frame (-14.1%)**
- Render-thread allocation: **26.291 -> 11.161 MB/frame (-57.5%)**

B rendered more synchronized traveling items than A (mean 1,907.2 vs 1,295.7), so the BER reduction is not caused by showing less transport activity. Approximate per-visible-unit cost also fell:

- item BER: **17.16 -> 6.08 us per client traveling item**
- fluid BER: **80.44 -> 7.14 us per non-empty visible fluid pipe**

Additional mode effects relative to B:

- C reduces Logistics BER time from **22.55 to 12.67 ms/frame** by distance-culling dynamic payloads
- D removes all dynamic payload BER cost while retaining pipe bodies
- E approaches the empty-scene cost but is a visibility mode, not evidence of renderer quality-preserving improvement

## Scale matrix

Single 240-frame runs per scale. These runs rebuild the world server-side at tick 1 and start measurement at tick 100. They are useful primarily for BER/allocation scaling; end-to-end control differences at empty/100 pipes are noisy and can include client chunk-rebuild settling after the dense template is cleared.

| scale | before CPU ms/frame | after CPU ms/frame | direct CPU delta | before BER ms/frame | after BER ms/frame | before alloc MB/frame | after alloc MB/frame |
|---|---:|---:|---:|---:|---:|---:|---:|
| empty control | 77.65 | 83.81 | -7.9% | 0.000 | 0.000 | 0.269 | 0.300 |
| 100 pipes | 74.55 | 76.33 | -2.4% | 0.938 | 0.000 | 0.732 | 0.294 |
| 1,000 pipes | 95.11 | 87.61 | +7.9% reduction | 8.308 | 0.000 | 5.309 | 0.504 |
| 5,000 pipes static | 132.50 | 111.29 | +16.0% reduction | 27.818 | 0.000 | 15.687 | 1.103 |

Interpretation: at very small pipe counts the old BER cost is below about 1 ms/frame and is smaller than run-to-run software-renderer noise. The architecture migration is intended for large factories; benefit grows approximately with pipe count. The negative empty/100 direct deltas should not be read as a real rendering regression without repeated settled measurements, because the same runs are sensitive to startup chunk rebuilds and system noise.

## Initial chunk-mesh construction cost

A cold 5,000-pipe mesh build was measured separately:

- 150,066 pipe quads baked
- 207.58 ms total `getQuads`/baking time spread over 12 frames
- average over the 120-frame run: 1.73 ms/frame
- largest single frame attribution: 60.46 ms
- steady-state mesh cost after the initial build: 0 ms in the measured frames

Chunk mesh building runs on chunk worker threads. The recorded attribution is approximate because worker completion does not align exactly with render-frame boundaries. The important result is that static pipe geometry is not rebuilt every frame and unchanged transport syncs do not rebuild it.

## Appearance comparison

Files:

- `baseline_5000_mixed_appearance.png`
- `improved_5000_mixed_appearance.png`
- `appearance_comparison_5000.png`
- `baseline_items_visible.png` / `improved_items_visible.png` (dynamic item visibility evidence)

After disabling AO and directional shading for the migrated pipe quads to match the old BER submission path, the dense-scene normalized crop RMSE was about **3.1%**. The zoomed composite is visually nearly identical. The residual difference is consistent with tiny rasterization/time/lighting differences in software rendering rather than missing pipe geometry.

## Bottleneck analysis

The baseline renderer rebuilt and resubmitted static pipe bodies, arms, decorations, tints, and feature overlays through BERs every frame, even when pipes were empty. In the dense empty-pipe scene this cost 27.82 ms/frame of measured Logistics BER body time and 15.69 MB/frame of render-thread allocation. Under active transport, fluid rendering dominated and reached 123.31 ms/frame in the stress scenario.

The improved implementation:

1. captures static pipe appearance in immutable client snapshots;
2. invalidates chunk mesh only when exact visual inputs change (connection types, powered-arm mask, module state, block state);
3. bakes static pipe geometry through NeoForge `ModelData`/`BakedModel` chunk meshes;
4. keeps BERs only for traveling items and contained fluids;
5. exits before light lookup/model setup when a pipe is empty, hidden, or outside the configured dynamic distance;
6. bounds baked-geometry caching with a 512-entry access-order LRU;
7. avoids querying player/world state from chunk worker threads by publishing a volatile effective body-visibility snapshot.

## Rejected or changed approaches

- Hidden-face/coplanar-face culling was prototyped but rejected: pipe textures contain transparent cutout pixels, so nominally internal faces can remain visible through holes. Removing them would change appearance.
- Automatic `#load` datapack world editing was rejected for measurement because it can run before target chunks are loaded. Server-side tick-1 scale generation is used instead.
- Edge-only traffic injection was rejected because the dense adjacent pipe grid routes, turns, and spills items rather than preserving a simple straight-line flow.
- A fixed number of wall-clock frames was not sufficient for active comparisons because different frame rates sample different simulation durations. Fixed integrated-server tick windows are used instead.
- Hash-only visual invalidation was replaced with exact immutable input copies to avoid skipping required mesh rebuilds after collisions.

## Remaining bottlenecks and future work

- In this VM, most remaining frame time is llvmpipe rasterization and vanilla/client engine cost, not Logistics BER execution.
- Active-transport server MSPT around 93-99 ms shows that the extreme logistics simulation itself can starve the integrated client; this is outside the rendering-only scope and was intentionally not simplified.
- Dynamic payload rendering still uses vanilla item/fluid BER submission. Further batching or LOD could reduce C-mode cost, but should be validated against visual quality.
- Real-GPU measurements require a machine with a working GPU driver. The results here demonstrate CPU-side and software-rasterizer improvements only.
- 10,000+ pipe runs were not attempted: the active 5,000-pipe stress world already saturated the integrated server at roughly 93-99 ms/tick on this VM, so a larger active measurement would primarily measure simulation starvation rather than client rendering.
- Small-scale end-to-end differences are within software-renderer noise; repeated settled control runs are needed if small-factory regression testing becomes a concern.
