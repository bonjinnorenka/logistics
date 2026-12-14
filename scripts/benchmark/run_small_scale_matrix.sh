#!/usr/bin/env bash
# Run three settled repetitions of the empty/100/1,000-pipe scale matrix.
# Usage: run_small_scale_matrix.sh <improved-repo-or-worktree> [baseline-repo-or-worktree]
set -euo pipefail
improved=${1:?improved repo path required}
baseline=${2:-}
runner="$(cd "$(dirname "$0")" && pwd)/run_render_benchmark.sh"
clean_world=${RENDER_BENCH_RESET_WORLD:-/home/ubuntu/benchmark-worlds/empty_5000}

run_one() {
  local repo=$1
  local prefix=$2
  local scale=$3
  local repetition=$4
  RENDER_BENCH_RESET_WORLD="$clean_world" RENDER_BENCH_WARMUP=120 RENDER_BENCH_FRAMES=600 \
    "$runner" "$repo" "${prefix}_scale_${scale}_r${repetition}" \
    "-Dlogistics.renderBenchmarkScale=$scale -Dlogistics.renderBenchmarkStartTick=80 -Dlogistics.renderBenchmarkServerTicks=100"
}

for scale in empty 100 1000; do
  for repetition in 1 2 3; do
    if [ -n "$baseline" ]; then
      run_one "$baseline" baseline "$scale" "$repetition"
    fi
    run_one "$improved" improved "$scale" "$repetition"
  done
done
