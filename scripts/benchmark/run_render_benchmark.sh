#!/usr/bin/env bash
# Run one client render benchmark in an already prepared world.
# Usage: run_render_benchmark.sh <repo-or-worktree> <label> [extra-java-tool-options]
# The world must contain the benchmark layout and the fixed camera before starting.
set -u
repo=${1:?repo path required}
label=${2:?label required}
extra_props=${3:-}
out="$repo/neoforge/runs/client/logistics-render-benchmark-$label.csv"
warmup=${RENDER_BENCH_WARMUP:-600}
frames=${RENDER_BENCH_FRAMES:-600}
rm -f "$out"
cd "$repo" || exit 1
if [ -n "${RENDER_BENCH_RESET_WORLD:-}" ]; then
  rm -rf "neoforge/runs/client/saves/New World"
  cp -a "$RENDER_BENCH_RESET_WORLD" "neoforge/runs/client/saves/New World"
fi
case " $extra_props " in
  *renderBenchmarkScale*|*renderBenchmarkTraffic*)
    marker="neoforge/runs/client/saves/New World/logistics-render-benchmark-world.marker"
    if [ ! -f "$marker" ]; then
      echo "refusing destructive benchmark run: $marker is missing; mark only a disposable benchmark world" >&2
      exit 1
    fi
    ;;
esac
props="-Dlogistics.renderBenchmark=true -Dlogistics.renderBenchmarkLabel=$label -Dlogistics.renderBenchmarkWarmup=$warmup -Dlogistics.renderBenchmarkFrames=$frames $extra_props"
setsid env DISPLAY=:0 JAVA_TOOL_OPTIONS="$props" JAVA_HOME="$HOME/.jdk21" PATH="$HOME/.jdk21/bin:$PATH" \
  ./gradlew :neoforge:runClient -PquickPlayBenchmark --no-daemon >/tmp/logistics-render-benchmark-$label.log 2>&1 &
pid=$!
expected_lines=$((frames + 1))
timeout_seconds=$((warmup + frames + 180))
for _ in $(seq 1 "$timeout_seconds"); do
  if { [ -f "$out" ] && [ "$(wc -l < "$out")" -ge "$expected_lines" ]; } || grep -q "Render benchmark finished" "/tmp/logistics-render-benchmark-$label.log" 2>/dev/null; then
    kill -TERM -- -"$pid" 2>/dev/null || true
    sleep 1
    kill -KILL -- -"$pid" 2>/dev/null || true
    echo "$out"
    exit 0
  fi
  if ! kill -0 "$pid" 2>/dev/null; then
    echo "client exited before benchmark completion; see /tmp/logistics-render-benchmark-$label.log" >&2
    exit 1
  fi
  sleep 1
done
kill -TERM -- -"$pid" 2>/dev/null || true
echo "timed out waiting for $out" >&2
exit 1
