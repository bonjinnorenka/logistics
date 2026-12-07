#!/usr/bin/env bash
# Select exactly one installable NeoForge jar, copy it under the requested distribution
# name, and write/verify a SHA-256 checksum that references only that basename.
set -euo pipefail

libs_dir="${1:?usage: collect_dist_jar.sh <libs-dir> <output-dir> <output-basename>}"
out_dir="${2:?usage: collect_dist_jar.sh <libs-dir> <output-dir> <output-basename>}"
out_name="${3:?usage: collect_dist_jar.sh <libs-dir> <output-dir> <output-basename>}"

if [[ "$out_name" == */* || "$out_name" != *.jar ]]; then
    echo "distribution jar name must be a simple .jar basename: $out_name" >&2
    exit 2
fi
if [[ ! -d "$libs_dir" ]]; then
    echo "jar directory does not exist: $libs_dir" >&2
    exit 2
fi

mapfile -t jars < <(
    find "$libs_dir" -maxdepth 1 -type f -name 'logistics-*.jar' \
        ! -name '*sources*' ! -name '*gametest*' ! -name '*api*' \
        -printf '%f\n' | sort
)
if (( ${#jars[@]} != 1 )); then
    printf 'expected exactly one installable logistics jar in %s, found %d:\n' "$libs_dir" "${#jars[@]}" >&2
    printf '  %s\n' "${jars[@]}" >&2
    exit 1
fi

mkdir -p "$out_dir"
cp -- "$libs_dir/${jars[0]}" "$out_dir/$out_name"
(
    cd "$out_dir"
    sha256sum -- "$out_name" > "$out_name.sha256"
    sha256sum --check "$out_name.sha256"
)
printf 'selected %s as %s\n' "${jars[0]}" "$out_name"
