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
- Primary indicators: frame time and render-thread CPU time. `item_ber_nanos`/`fluid_ber_nanos` are wall-clock elapsed time inside Logistics BER bodies; `*_cpu_nanos` columns are their thread-CPU counterparts. Allocation is render-thread allocation per frame.
- Follow-up fixed-tick windows begin only after the configured frame warmup. Small-scale empty/100/1,000-pipe measurements were repeated three times per condition; power/wrench stress runs are diagnostic single-run scenarios because each run rebuilds a large world.
- Pipe-mesh counters are reset at measurement start and reported as per-frame intervals/per-second totals because chunk compilation is asynchronous. `worker_cpu_nanos` is the whole shared Minecraft worker pool and therefore an upper-bound proxy, not pure chunk-mesh CPU.
- GC counts/times are normalized per measured second in follow-up comparisons.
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

### Follow-up validation after review fixes

The final follow-up implementation was re-run in the same dense scenes. These are validation runs, not replacements for the original A/B rows above:

| condition | frames | frame mean / median / P95 / P99 ms | render-thread CPU mean ms | alloc MB/frame | item BER wall/CPU ms | fluid BER wall/CPU ms | server ms/tick |
|---|---:|---:|---:|---:|---:|---:|---:|
| static 5,000, after fixes | 76 | 112.73 / 109.44 / 130.28 / 146.06 | 110.06 | 0.968 | 0.00 / 0.00 | 0.00 / 0.00 | 8.77 |
| active 5,000, after fixes | 90 | 198.62 / 196.65 / 237.15 / 248.89 | 179.31 | 7.927 | 2.00 / 2.00 | 15.43 / 14.56 | 111.05 |

Thus the central result is preserved after the follow-up fixes: static-pipe BER cost remains zero in the empty dense scene, and active Logistics BER cost remains far below the 145.54 ms/frame baseline. The active validation run had higher server MSPT (111.05 ms) than the original active comparison (about 93 ms), so end-to-end active frame times should not be compared as a like-for-like regression assessment. BER wall-clock elapsed time and CPU time are close in this run (fluid: 15.43 vs 14.56 ms/frame), so blocking inside the BER body does not explain the remaining measured BER cost.

A closed Java Flight Recording is gzip-compressed at `raw/followup_logistics-render-benchmark-validation_active_5000_v2.jfr.gz`. In its measurement window, deep execution-sample stacks show client-side `loadLogisticsData` much more frequently than renderer classes; static `NeoForgePipeModel`/geometry baking did not appear in the measured steady-state samples. This supports the conclusion that transport synchronization/client tick processing is now a larger remaining cost than static pipe mesh rendering. JFR sampling is used qualitatively here because JIT/inlined-stack attribution does not exactly match the instrumented BER timers.

## Scale matrix: repeated settled follow-up measurements

Three independent world rebuilds/client launches per condition. Values are mean ± sample stdev of the per-run means. Measurement starts after 120 rendered frames following tick 80 and then covers a fixed 100-server-tick window.

| scale | condition | frame mean ms | frame P95 ms | render CPU ms | Logistics BER ms | alloc MB/frame | GC collections/s |
|---|---|---:|---:|---:|---:|---:|---:|
| empty control | before | 85.37 ± 3.96 | 99.74 ± 15.45 | 82.96 ± 3.89 | 0.000 ± 0.000 | 0.189 ± 0.014 | 0.000 ± 0.000 |
| empty control | after | 88.52 ± 6.25 | 107.09 ± 12.19 | 86.17 ± 6.18 | 0.000 ± 0.000 | 0.174 ± 0.012 | 0.000 ± 0.000 |
| 100 pipes | before | 91.73 ± 0.73 | 107.24 ± 1.43 | 88.61 ± 0.57 | 1.241 ± 0.030 | 0.679 ± 0.026 | 0.449 ± 0.389 |
| 100 pipes | after | 87.04 ± 6.60 | 101.75 ± 10.68 | 84.63 ± 6.55 | 0.000 ± 0.000 | 0.201 ± 0.030 | 0.000 ± 0.000 |
| 1,000 pipes | before | 98.82 ± 0.51 | 112.89 ± 8.32 | 95.02 ± 0.67 | 8.744 ± 0.097 | 5.573 ± 0.355 | 0.375 ± 0.260 |
| 1,000 pipes | after | 94.77 ± 6.48 | 108.42 ± 5.11 | 92.44 ± 6.28 | 0.000 ± 0.000 | 0.404 ± 0.010 | 0.149 ± 0.129 |

Interpretation:

- The small-scale Logistics BER cost is eliminated at both 100 and 1,000 pipes, as expected because static bodies are no longer submitted through BERs.
- Allocation falls by **70.3%** at 100 pipes and **92.7%** at 1,000 pipes.
- End-to-end frame/render-CPU differences remain small and noisy at these scales. The empty controls differ by +3.15 ms mean frame time in the unfavorable direction, so control-adjusted pipe-scaling cost fell by about 7.2 ms at 100 pipes and 5.8 ms at 1,000 pipes. These control-adjusted values are useful trends, not precise causal measurements.
- There is no repeated settled evidence of a small-scale regression, but the empty-control means do overlap only weakly; software-renderer noise remains the dominant uncertainty.

## Initial chunk-mesh construction cost

A cold 5,000-pipe mesh build was measured separately:

- 150,066 pipe quads baked
- 207.58 ms total `getQuads`/baking time spread over 12 frames
- average over the 120-frame run: 1.73 ms/frame
- largest single frame attribution: 60.46 ms
- steady-state mesh cost after the initial build: 0 ms in the measured frames

Chunk mesh building runs on chunk worker threads. The recorded attribution is approximate because worker completion does not align exactly with render-frame boundaries. The important result is that static pipe geometry is not rebuilt every frame and unchanged transport syncs do not rebuild it.

## Follow-up correctness and stress validation

### Benchmark world-mutation isolation

Destructive world layout generation and forced traffic injection now live only in the NeoForge `benchmark` source set (`neoforge/src/benchmark`) and are packaged as the separate development-only `logistics_renderbenchmark` mod. The shipped client/server mod jar was checked with `jar tf`: it contains no `com/logistics/neoforge/benchmark` entries and no `RenderBenchmarkTraffic.class` (the passive timing counters in common client code remain present but perform no world mutation).

The benchmark mod also fails closed: before clearing/rebuilding blocks or injecting traffic it requires `logistics-render-benchmark-world.marker` in the world save. The shell runner validates both copy source and existing target markers, rejects same/contained paths, copies into staging before moving the old marked world aside, and preserves the existing world on validation/copy failure. The matrix script restores a disposable benchmark-world backup for every run. The world-generation procedures remain reproducible through `scripts/benchmark/README.md` and `run_small_scale_matrix.sh`.

### Fluid fadeout and BER shutdown

`hasDisplayFluidForRender()` now uses the same epsilon as the fluid renderer while still returning true whenever physical fluid parcels exist. This preserves the fadeout, stops eligibility once the eased fill is visually empty, and automatically resumes on re-inflow because physical parcels bypass the epsilon.

Measured dense-fluid drain transition after traffic stopped:

| scene | frames | fluid BER calls/frame | fluid BER wall ms/frame | nonempty physical fluid pipes |
|---|---:|---:|---:|---:|
| unused empty dense pipes | 76 | 0.0 | 0.000 | 0.0 |
| drained after prior water transport | 30 | 1.70 mean; 1,533 on frame 0 then 0 for frames 1-29 | 0.181 mean; 5.442 on frame 0 then 0 | 0.0 |

Thus previously filled pipes fall back to the same BER call/time state as never-used empty pipes after the short fadeout frame. Unit regression coverage is in `FluidPipeDisplayFillTest` for threshold convergence, cutoff-boundary behavior, and re-entry eligibility.

### Wrench/body-visibility mesh invalidation

`LevelRenderer.allChanged()` was replaced with scan-based targeted invalidation. When wrench/body visibility changes, the client scans currently loaded chunks within the effective render distance around the camera, collects chunk sections containing pipe block entities, and marks only those sections dirty. This intentionally avoids complex persistent per-chunk dependency tracking.

Measured continuous wrench switching every 20 ticks in the 5,000-pipe dense world:

| implementation | frames | frame mean / P95 / P99 ms | render CPU mean ms | scheduled pipe-section invalidations | pipe-model evaluations | pipe mesh wall ms/s | shared worker CPU |
|---|---:|---:|---:|---:|---:|---:|---:|
| `allChanged()` comparison patch | 215 | 30.64 / 55.78 / 67.22 | 24.04 | not bounded; whole render area | 350,000 | 24.35 | 16.919 CPU-s over about 10 wall seconds |
| targeted pipe sections | 91 | 91.04 / 133.87 / 139.11 | 86.28 | 297 total (9 toggles x 33 sections) | 350,000 | 17.04 | 5.627 CPU-s over about 10 wall seconds |

The lower render-thread frame time in the `allChanged()` run is not a legitimate performance win: it was produced while large portions of ordinary terrain were dirty/incomplete and the shared worker pool was saturated. The meaningful comparison is worker load and rebuild scope. Targeted invalidation reduced measured shared-worker CPU consumption by about **67%** while performing the same pipe-model evaluation work and limiting scheduling to exactly 33 pipe-containing sections per toggle. Since pipe geometry is required to reappear immediately when the wrench is held, rebuilding those sections is unavoidable; broader terrain rebuild is not.

### Power/marking appearance stress

The stress world contains 2,500 Basic Logistics Pipes plus 2,500 Copper Transport Pipes. Power is driven through a real Power Junction energy buffer, so powered/unpowered arm/core state is produced by the normal network power calculation. Marking changes are direct benchmark-module mutations. Transport injection is active on every tenth column.

| mode | frames | frame mean / P95 / P99 ms | render CPU mean ms | pipe mesh wall ms/s | pipe mesh CPU ms/s | worker CPU ms/s | pipe-model evaluations |
|---|---:|---:|---:|---:|---:|---:|---:|
| stable power | 25 | 162.25 / 190.93 / 225.76 | 156.58 | 0.0 | 0.0 | 8.25 | 0 |
| 20-tick power loss/recovery + marking | 22 | 166.31 / 198.99 / 204.86 | 162.19 | 41.41 | 23.10 | 228.82 | 179,816 |
| 5-tick power/marking changes | 18 | 163.90 / 213.72 / 225.51 | 157.17 | 115.80 | 50.87 | 428.85 | 284,109 |
| 5-tick power-only changes | 23 | 157.74 / 179.11 / 190.49 | 153.23 | 41.51 | 20.72 | 211.91 | 296,268 |

Stable power caused no steady-state pipe-mesh rebuild work after warmup. Periodic changes do create substantial background worker work, but frame mean remained essentially unchanged and P95 increased only in the extreme 5-tick case. Baked geometry was almost entirely reused from the visual-state LRU cache (only one bake in the fast run), so the remaining cost is reassembly of unchanged/cached pipe geometry into chunk meshes rather than repeated procedural baking.

The power-only control shows that power overlay changes themselves do cause background section reassembly, but even 2,500 pipes changing state every 5 ticks did not degrade frame mean/P95 relative to stable power in this software-rendered environment. No dynamic power-overlay renderer was added. Cost/benefit does not justify it in this measurement: it would add a permanent per-frame BER cost for all smart pipes to reduce an intermittent background cost that stayed around 0.21-0.43 CPU-core in these extreme stress cases, and marking/module geometry is legitimately static chunk geometry. The remaining worker cost is documented as a bottleneck; batching visual syncs or separating overlays can be revisited if real factories show user-visible chunk-worker starvation.

## Appearance comparison and resource contract

Files:

- `baseline_5000_mixed_appearance.png`
- `improved_5000_mixed_appearance.png`
- `appearance_comparison_5000.png`
- `baseline_items_visible.png` / `improved_items_visible.png` (dynamic item visibility evidence)
- `evidence/appearance_contract_client.png` and `evidence/appearance_contract_zoom.png` (follow-up appearance contract scene)

After disabling AO and directional shading for the migrated pipe quads to match the old BER submission path, the dense-scene normalized crop RMSE was about **3.1%**. The zoomed composite is visually nearly identical. The residual difference is consistent with tiny rasterization/time/lighting differences in software rendering rather than missing pipe geometry.

The follow-up appearance scene was generated in a clean benchmark world and visually checked in the zoomed evidence image. Bottom-to-top rows cover:

1. powered Basic Logistics Pipes (green power overlay driven by a real Power Junction);
2. Gold Transport Pipes, half redstone-powered and half unpowered;
3. copper pipes across normal/weathered/oxidized states;
4. copper pipes with multiple pipe-marking colors;
5. Item Filter Pipes with direction-tinted overlays;
6. Item Merger Pipes with a configured feature/output face.

The automated resource contract test now checks exact consistency among `PipeTextureBases.ALL`, every non-particle texture key and texture reference in `dynamic_pipe.json`, and the existence of each corresponding PNG under `assets/logistics/textures/block/pipe/`.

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

- In this VM, much of the remaining frame time is llvmpipe rasterization and vanilla/client engine cost, not static Logistics pipe mesh rendering.
- The active validation JFR points to client-side transport synchronization/deserialization (`loadLogisticsData`) as a larger remaining main-thread cost than pipe mesh rendering. Reducing sync volume or making client visual-state refresh cheaper is future work, but changing network protocol/world compatibility was outside this rendering PR's scope.
- Dynamic payload rendering still uses vanilla item/fluid BER submission. Further batching or LOD could reduce C-mode cost, but should be validated against visual quality.
- Frequent smart-pipe visual changes still cause background section reassembly: about 212 ms/s worker CPU for 2,500 pipes changing power every 5 ticks, and about 429 ms/s when marking changes are added. Geometry-cache reuse prevents repeated baking, but sync batching or a future power-overlay separation remain candidates if real factories exhibit worker starvation.
- Active-transport server MSPT around 93-111 ms shows that the extreme logistics simulation itself can starve the integrated client; this is outside the rendering-only scope and was intentionally not simplified.
- Real-GPU measurements require a machine with a working GPU driver. The results here demonstrate CPU-side and software-rasterizer improvements only.
- Embeddium/Sodium compatibility remains untested in this environment.
- 10,000+ pipe runs were not attempted: the active 5,000-pipe stress world already saturated the integrated server at roughly 93-111 ms/tick on this VM, so a larger active measurement would primarily measure simulation starvation rather than client rendering.
- Small-scale end-to-end differences remain within software-renderer noise even after three repetitions per condition; allocation and BER-time improvements are much clearer than whole-frame differences at those scales.
