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

Traffic injection targets every pipe in the 5,000-pipe layout (at most one forced item per empty item pipe, plus normal water acceptance in fluid pipes) and is enabled only with `-Dlogistics.renderBenchmarkTraffic=true`.

## Render-setting modes

Write a mode before launching the client:

```sh
# B: default/current-equivalent quality
rm -f neoforge/runs/client/config/logistics-client-render.json

# C: dynamic-payload distance restriction
python3 scripts/benchmark/write_render_settings.py neoforge/runs/client true true true 32

# D: hide traveling items and fluids, keep bodies
python3 scripts/benchmark/write_render_settings.py neoforge/runs/client false false true 64

# E: hide pipe bodies and dynamic payloads
python3 scripts/benchmark/write_render_settings.py neoforge/runs/client false false false 64
```

The arguments are: run directory, render items, render fluids, render bodies, dynamic distance.

## Summarize

```sh
python3 scripts/benchmark/summarize_render_benchmark.py benchmark-results/raw/*.csv
```

Frame time is the primary metric. `render_thread_cpu_nanos` is render-thread CPU time, not GPU time. In the reference VM, graphics are Mesa llvmpipe software rendering, so absolute FPS/frame times must not be interpreted as real-GPU results.
