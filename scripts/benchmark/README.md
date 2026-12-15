# Pipe render benchmark reproduction

The benchmark uses a fixed overhead camera and a deterministic grid of copper item/fluid pipes. It is designed for the development client on this branch. Destructive world setup and traffic injection live in the separate development-only `logistics_renderbenchmark` mod source set, are not included in the shipped `logistics` jar, and additionally fail closed unless the save contains `logistics-render-benchmark-world.marker`.

## Prepare a world

1. Create a creative singleplayer world named `New World` in `neoforge/runs/client/saves`.
2. Enter it once, run `/tp @p 0.5 125 0.5 0 90`, then save and quit. This stores the fixed overhead camera in the player data.
3. Explicitly mark the disposable save as benchmark-owned. Without this marker the development benchmark mod refuses both layout rebuilding and traffic injection:
   ```sh
   touch 'neoforge/runs/client/saves/New World/logistics-render-benchmark-world.marker'
   ```
4. Apply the standardized client options:
   ```sh
   python3 scripts/benchmark/write_benchmark_options.py neoforge/runs/client
   ```
5. Copy the world somewhere outside the run directory as a clean backup. Benchmark runs can restore it with `RENDER_BENCH_RESET_WORLD=/path/to/clean-world` because Minecraft saves injected traffic and benchmark layout changes on shutdown.

No datapack is required for the benchmark matrix. `-Dlogistics.renderBenchmarkScale=empty|100|1000|5000` rebuilds the platform and pipe layout server-side at integrated-server tick 1. The 100/1,000 layouts are compact rectangles centered below the camera; the 5,000-pipe layout is 100 columns by 50 adjacent rows. The item half is at negative z and the fluid half at positive z. `create_pipebench_world.py` remains useful when a manually inspectable datapack setup is wanted, but the automatic `#load` tag is not reliable for editing already-generated chunks and should not be used for benchmark measurements.

## Run one benchmark

```sh
./scripts/benchmark/run_render_benchmark.sh <repo-or-worktree> <label> [extra-java-properties]
```

Defaults are 600 warm-up frames and 600 measured frames. Override with `RENDER_BENCH_WARMUP` and `RENDER_BENCH_FRAMES`. To make repeated traffic runs deterministic, keep a clean prepared world copy outside the run directory and set `RENDER_BENCH_RESET_WORLD=/path/to/clean-world`; the runner then restores `New World` before launch because Minecraft saves injected traffic on shutdown. Raw per-frame CSV is written to `<repo>/neoforge/runs/client/logistics-render-benchmark-<label>.csv`; copy it into `benchmark-results/raw/` to retain it.

World restoration is deliberately fail closed:

- the copy source must exist and contain `logistics-render-benchmark-world.marker` before anything is changed;
- source/target identity and containment are rejected after canonicalizing paths, in either direction;
- an existing `New World` is never replaced unless it also contains the benchmark marker;
- the source is first copied to a staging directory inside the saves folder, and the existing world is moved aside only after that copy completes;
- if copying fails, the staging directory is removed and the existing world remains untouched;
- while installing the copied world, the prior marked benchmark world is kept as a temporary backup until the new copy is successfully moved into place.

A fully separate benchmark run directory would require changing the NeoForge Gradle run configuration, so it is intentionally outside this script/docs-only follow-up. Run the non-launching safety tests with:

```sh
./scripts/benchmark/test_run_render_benchmark_safety.sh
```

The tests cover a missing source, unmarked source, copy failure, unmarked target, source/target containment in both directions, and a successful staged copy. All failure cases verify that the pre-existing target world is preserved.

Examples:

```sh
# Static empty-pipe baseline/quality-equivalent comparison
RENDER_BENCH_WARMUP=600 RENDER_BENCH_FRAMES=600 \
  ./scripts/benchmark/run_render_benchmark.sh /path/to/checkout improved_5000_mixed ''

# Static scale-matrix run. Measurement starts after the server-side scale rebuild.
RENDER_BENCH_RESET_WORLD=/path/to/clean-world RENDER_BENCH_WARMUP=0 RENDER_BENCH_FRAMES=240 \
  ./scripts/benchmark/run_render_benchmark.sh /path/to/checkout improved_scale_1000 \
  '-Dlogistics.renderBenchmarkScale=1000 -Dlogistics.renderBenchmarkStartTick=100'

# Deterministic active-transport comparison. Measurement starts at integrated-server tick 200
# and stops after a fixed 400-tick simulation window, so neither the injected traffic nor the
# measured simulation interval depends on client frame rate.
rm -f neoforge/runs/client/config/logistics-client-render.json
RENDER_BENCH_RESET_WORLD=/path/to/clean-world RENDER_BENCH_WARMUP=0 RENDER_BENCH_FRAMES=1000 \
  ./scripts/benchmark/run_render_benchmark.sh /path/to/checkout improved_active_dense_window \
  '-Dlogistics.renderBenchmarkTraffic=true -Dlogistics.renderBenchmarkStartTick=200 -Dlogistics.renderBenchmarkServerTicks=400'
```

Traffic injection targets every pipe in the 5,000-pipe layout (at most one forced item per empty item pipe, plus normal water acceptance in fluid pipes) and is enabled only with `-Dlogistics.renderBenchmarkTraffic=true`. In the `powerstress` layout injection is reduced to every tenth column so ordinary transport sync is present without making the server-side logistics simulation the only measured variable.

Additional deterministic harnesses:

```sh
# Drain injected fluid at tick 180, then measure the fadeout/BER-stop transition after tick 260.
'-Dlogistics.renderBenchmarkScale=5000 -Dlogistics.renderBenchmarkTraffic=true -Dlogistics.renderBenchmarkTrafficStopTick=180 -Dlogistics.renderBenchmarkStartTick=260 -Dlogistics.renderBenchmarkServerTicks=200'

# Alternate the integrated player's wrench every 20 ticks. Use RENDER_BENCH_BODY=false so the
# temporary wrench reveal invalidates pipe sections.
'-Dlogistics.renderBenchmarkScale=5000 -Dlogistics.renderBenchmarkWrenchToggleInterval=20 -Dlogistics.renderBenchmarkStartTick=100 -Dlogistics.renderBenchmarkServerTicks=200'

# Logistics-pipe power/marking stress: stable power, 20-tick power loss/recovery, or 5-tick
# high-frequency changes. Power is driven through a real Power Junction energy buffer; marking is
# direct module-state stress only.
'-Dlogistics.renderBenchmarkScale=powerstress -Dlogistics.renderBenchmarkTraffic=true -Dlogistics.renderBenchmarkPowerStress=pulse -Dlogistics.renderBenchmarkPowerStressInterval=20 -Dlogistics.renderBenchmarkStartTick=80 -Dlogistics.renderBenchmarkServerTicks=100'

# Small appearance-contract world with powered gold, power-overlay, weathered/oxidized, marked,
# filter, and feature-face pipes.
'-Dlogistics.renderBenchmarkScale=appearance -Dlogistics.renderBenchmarkStartTick=60'
```

`scale=powerstress` uses 2,500 Basic Logistics Pipes and 2,500 Copper Transport Pipes. `stable`, `pulse`, and `fast` are render stress modes, not power-network correctness tests. Add `-Dlogistics.renderBenchmarkPowerStressMarking=false` for a power-only control without marking mutations.

## Render-setting modes

The runner rewrites `config/logistics-client-render.json` deterministically before every launch. Control it with environment variables:

```sh
# B: default/current-equivalent quality
RENDER_BENCH_ITEMS=true RENDER_BENCH_FLUIDS=true RENDER_BENCH_BODY=true RENDER_BENCH_DISTANCE=64

# C: dynamic-payload distance restriction
RENDER_BENCH_DISTANCE=32

# D: hide traveling items and fluids, keep bodies
RENDER_BENCH_ITEMS=false RENDER_BENCH_FLUIDS=false RENDER_BENCH_BODY=true

# E: hide pipe bodies and dynamic payloads
RENDER_BENCH_ITEMS=false RENDER_BENCH_FLUIDS=false RENDER_BENCH_BODY=false
```

`write_render_settings.py` remains available for manual client experiments.

## Summarize

```sh
python3 scripts/benchmark/summarize_render_benchmark.py benchmark-results/raw/*.csv
```

Frame time is the primary metric. `render_thread_cpu_nanos` is render-thread CPU time, not GPU time. BER wall-clock elapsed columns are reported separately from their CPU-time counterparts. Pipe-mesh and worker-pool columns are cumulative because chunk compilation is asynchronous; the summarizer converts them to per-frame intervals and per-second totals. New CSVs include cumulative `measurement_wall_nanos`; the summarizer uses it for rates when present and falls back to summed frame durations for legacy CSVs. `worker_cpu_nanos` is the whole shared Minecraft worker pool, so it is an upper-bound proxy rather than pure chunk-mesh CPU.

Set `RENDER_BENCH_JFR=1` to write a Java Flight Recording next to the CSV. The runner stops the recording with `jcmd` before terminating the client so the `.jfr` file is closed cleanly.

For the repeated small-scale matrix use:

```sh
RENDER_BENCH_RESET_WORLD=/path/to/clean-world \
  ./scripts/benchmark/run_small_scale_matrix.sh /path/to/improved-checkout [/path/to/baseline-worktree]
```

This runs empty/100/1,000 pipes three times each after a 120-frame post-start warmup and measures a fixed 100-server-tick window. Aggregate the repetition CSVs with:

```sh
python3 scripts/benchmark/summarize_repeated_render_benchmark.py \
  /path/to/baseline/neoforge/runs/client/logistics-render-benchmark-baseline_scale_*_r*.csv \
  /path/to/improved/neoforge/runs/client/logistics-render-benchmark-improved_scale_*_r*.csv
```
