#!/usr/bin/env bash
# Run the NeoForge GameTest server and verify that its log proves every shared test ran and passed.
set -u -o pipefail

log_file="${1:-gametest-console.log}"
gradle_status=0
verify_status=0

./gradlew :neoforge:runGameTestServer --console=plain 2>&1 | tee "$log_file" || gradle_status=$?

python3 tools/ci/verify_gametest_log.py "$log_file" neoforge/runs/gameTestServer/logs/latest.log || verify_status=$?

if [ "$gradle_status" -ne 0 ]; then
    echo "Gradle GameTest task failed with exit code $gradle_status" >&2
    exit "$gradle_status"
fi
if [ "$verify_status" -ne 0 ]; then
    echo "GameTest log verification failed" >&2
    exit "$verify_status"
fi
