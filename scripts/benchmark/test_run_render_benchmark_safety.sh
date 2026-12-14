#!/usr/bin/env bash
# Fail-closed tests for run_render_benchmark.sh world restoration.
# These tests exercise only pre-launch validation/copy failures, so no Minecraft client starts.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
runner="$root/benchmark/run_render_benchmark.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
marker="logistics-render-benchmark-world.marker"
failures=0

make_target() {
  local repo=$1
  mkdir -p "$repo/neoforge/runs/client/saves/New World"
  echo sentinel > "$repo/neoforge/runs/client/saves/New World/sentinel.txt"
  touch "$repo/neoforge/runs/client/saves/New World/$marker"
}

make_source() {
  local source=$1
  mkdir -p "$source"
  echo source-data > "$source/source.txt"
  touch "$source/$marker"
}

expect_reject_preserves_target() {
  local name=$1
  local source=$2
  local repo="$work/$name/repo"
  make_target "$repo"
  set +e
  RENDER_BENCH_RESET_WORLD="$source" "$runner" "$repo" "$name" '-Dlogistics.renderBenchmarkScale=100' >"$work/$name.out" 2>&1
  local rc=$?
  set -e
  if [ "$rc" -eq 0 ]; then
    echo "FAIL $name: runner unexpectedly succeeded" >&2
    failures=$((failures + 1))
    return
  fi
  if [ ! -f "$repo/neoforge/runs/client/saves/New World/sentinel.txt" ] || [ "$(cat "$repo/neoforge/runs/client/saves/New World/sentinel.txt")" != sentinel ]; then
    echo "FAIL $name: existing target world was not preserved" >&2
    failures=$((failures + 1))
    return
  fi
  echo "PASS $name"
}

# Missing copy source is rejected before touching the existing target.
expect_reject_preserves_target missing_source "$work/does-not-exist"

# A source without the benchmark marker is rejected before touching the target.
mkdir -p "$work/unmarked-source"
expect_reject_preserves_target unmarked_source "$work/unmarked-source"

# A copy error is rejected before touching the target. The unreadable file makes cp -a fail
# for the non-root test user after copying has begun, proving partial copies are cleaned safely.
bad_source="$work/unreadable-source"
make_source "$bad_source"
echo secret > "$bad_source/unreadable"
chmod 000 "$bad_source/unreadable"
expect_reject_preserves_target copy_failure "$bad_source"

# An unmarked existing target is never replaced, even when the source is valid.
valid_source="$work/valid-source"
make_source "$valid_source"
repo="$work/unmarked-target/repo"
make_target "$repo"
rm "$repo/neoforge/runs/client/saves/New World/$marker"
set +e
RENDER_BENCH_RESET_WORLD="$valid_source" "$runner" "$repo" unmarked_target '-Dlogistics.renderBenchmarkScale=100' >"$work/unmarked-target.out" 2>&1
rc=$?
set -e
if [ "$rc" -ne 0 ] && [ -f "$repo/neoforge/runs/client/saves/New World/sentinel.txt" ]; then
  echo "PASS unmarked_target"
else
  echo "FAIL unmarked_target: rc=$rc or target changed" >&2
  failures=$((failures + 1))
fi

# Source/target containment is rejected in both directions.
repo="$work/source-inside-target/repo"
make_target "$repo"
inside="$repo/neoforge/runs/client/saves/New World/inside-source"
make_source "$inside"
set +e
RENDER_BENCH_RESET_WORLD="$inside" "$runner" "$repo" source_inside '-Dlogistics.renderBenchmarkScale=100' >"$work/source-inside.out" 2>&1
rc=$?
set -e
if [ "$rc" -ne 0 ] && [ -f "$repo/neoforge/runs/client/saves/New World/sentinel.txt" ]; then
  echo "PASS source_inside_target"
else
  echo "FAIL source_inside_target: rc=$rc or target changed" >&2
  failures=$((failures + 1))
fi

repo="$work/target-inside-source/repo"
make_target "$repo"
outer="$work/target-inside-source/outer-source"
make_source "$outer"
mkdir -p "$outer/neoforge/runs/client/saves"
# Make the lexical target sit inside the copy source by using a symlinked repo layout.
rm -rf "$repo/neoforge"
mkdir -p "$repo"
ln -s "$outer/neoforge" "$repo/neoforge"
mkdir -p "$outer/neoforge/runs/client/saves/New World"
echo sentinel > "$outer/neoforge/runs/client/saves/New World/sentinel.txt"
touch "$outer/neoforge/runs/client/saves/New World/$marker"
set +e
RENDER_BENCH_RESET_WORLD="$outer" "$runner" "$repo" target_inside '-Dlogistics.renderBenchmarkScale=100' >"$work/target-inside.out" 2>&1
rc=$?
set -e
if [ "$rc" -ne 0 ] && [ -f "$outer/neoforge/runs/client/saves/New World/sentinel.txt" ]; then
  echo "PASS target_inside_source"
else
  echo "FAIL target_inside_source: rc=$rc or target changed" >&2
  failures=$((failures + 1))
fi


# A valid marked source is staged and installed only after copying completes. The fake client exits
# immediately afterward, so the runner still fails closed before launch; the copied world is what matters here.
repo="$work/successful-copy/repo"
make_target "$repo"
mkdir -p "$repo/scripts/benchmark"
touch "$repo/scripts/benchmark/write_benchmark_options.py"
cat > "$repo/gradlew" <<'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$repo/gradlew"
set +e
RENDER_BENCH_RESET_WORLD="$valid_source" "$runner" "$repo" successful_copy '-Dlogistics.renderBenchmarkScale=100' >"$work/successful-copy.out" 2>&1
rc=$?
set -e
if [ "$rc" -ne 0 ] \
  && [ -f "$repo/neoforge/runs/client/saves/New World/source.txt" ] \
  && [ ! -e "$repo/neoforge/runs/client/saves/New World/sentinel.txt" ]; then
  echo "PASS successful_copy_install"
else
  echo "FAIL successful_copy_install: rc=$rc or copied target incorrect" >&2
  failures=$((failures + 1))
fi

if [ "$failures" -ne 0 ]; then
  echo "$failures safety test(s) failed" >&2
  exit 1
fi
echo "All render benchmark world-safety tests passed"
