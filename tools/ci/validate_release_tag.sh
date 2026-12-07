#!/usr/bin/env bash
# Validate the fork release tag, derive the single MOD_VERSION used by every release step,
# and prove the tagged commit belongs to the accepted development line.
set -euo pipefail

tag="${RELEASE_TAG:?RELEASE_TAG is required}"
if [[ ! "$tag" =~ ^v([0-9]+\.[0-9]+\.[0-9]+)-fork-mc1\.21\.1-neoforge$ ]]; then
    echo "Tag '$tag' does not match v<semver>-fork-mc1.21.1-neoforge" >&2
    exit 1
fi

commit="$(git rev-parse 'HEAD^{commit}')"
on_line=0
for branch in mc/1.21.1-remote main; do
    if git fetch --no-tags --quiet origin "$branch" 2>/dev/null; then
        if git merge-base --is-ancestor "$commit" "origin/$branch"; then
            on_line=1
        fi
    fi
done
if [[ "$on_line" != 1 ]]; then
    echo "Tag commit $commit is not on the accepted development line" >&2
    exit 1
fi

grep -qx 'minecraft_version=1.21.1' gradle.properties
grep -q '^neoforge_version=' gradle.properties
test -d neoforge
test ! -d fabric

mod_version="${BASH_REMATCH[1]}+mc1.21.1.neoforge.fork"
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    printf 'tag=%s\n' "$tag" >> "$GITHUB_OUTPUT"
    printf 'mod_version=%s\n' "$mod_version" >> "$GITHUB_OUTPUT"
fi
if [[ -n "${GITHUB_ENV:-}" ]]; then
    printf 'MOD_VERSION=%s\n' "$mod_version" >> "$GITHUB_ENV"
fi
printf 'validated tag=%s commit=%s MOD_VERSION=%s\n' "$tag" "$commit" "$mod_version"
