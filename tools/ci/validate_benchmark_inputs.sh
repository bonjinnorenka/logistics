#!/usr/bin/env bash
# Validate workflow-dispatch benchmark inputs before they influence shell or git commands.
set -euo pipefail

if [[ -n "${BASELINE_REF:-}" ]]; then
    if [[ ! "$BASELINE_REF" =~ ^[A-Za-z0-9._/-]+$ || "$BASELINE_REF" == -* || "$BASELINE_REF" == *..* ]]; then
        echo "baseline_ref is not a safe git ref" >&2
        exit 1
    fi
fi
for pair in \
    "DISTANCES:${DISTANCES:-}" \
    "SPEEDS:${SPEEDS:-}" \
    "LOADS:${LOADS:-}" \
    "REPETITIONS:${REPETITIONS:-}"; do
    name="${pair%%:*}"
    value="${pair#*:}"
    if [[ ! "$value" =~ ^[A-Za-z0-9.,_-]+$ ]]; then
        echo "$name contains unsupported characters: $value" >&2
        exit 1
    fi
done
if [[ ! "${REPETITIONS:-}" =~ ^[0-9]+$ ]] || (( ${REPETITIONS:-0} < 1 || ${REPETITIONS:-0} > 20 )); then
    echo "repetitions must be an integer from 1 through 20" >&2
    exit 1
fi
