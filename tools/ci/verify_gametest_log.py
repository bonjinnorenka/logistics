#!/usr/bin/env python3
"""Fail unless a NeoForge GameTest run really executed and passed every registered shared test."""

from __future__ import annotations

import re
import sys
from pathlib import Path


def shared_catalog(root: Path) -> set[str]:
    catalog: set[str] = set()
    method = re.compile(r"public static [A-Za-z0-9_<>,.\[\] ]+?\s+(\w+)\s*\(\s*GameTestHelper")
    for file in sorted((root / "common/src/gametest").rglob("*GameTestBody.java")):
        for match in method.finditer(file.read_text()):
            catalog.add(f"{file.stem}#{match.group(1)}")
    return catalog


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: verify_gametest_log.py <log> [<log>...]", file=sys.stderr)
        return 2

    root = Path.cwd()
    text = ""
    for name in sys.argv[1:]:
        path = Path(name)
        if path.is_file():
            text += "\n" + path.read_text(errors="replace")

    complete = re.search(r"=========\s+(\d+) GAME TESTS COMPLETE", text)
    passed = re.search(r"All (\d+) required tests passed", text)
    failures = re.findall(r"required tests failed|Test .* FAILED|GameTestAssertException", text)

    if not complete:
        print("GameTest completion marker missing; the server did not finish a test run", file=sys.stderr)
        return 1
    if not passed:
        print("GameTest all-pass marker missing; treating the run as failed", file=sys.stderr)
        return 1
    if failures:
        print("GameTest failure markers found in log", file=sys.stderr)
        return 1

    completed_count = int(complete.group(1))
    passed_count = int(passed.group(1))
    expected_count = len(shared_catalog(root))
    if completed_count != passed_count:
        print(f"GameTest count mismatch: completed={completed_count}, passed={passed_count}", file=sys.stderr)
        return 1
    if passed_count != expected_count:
        print(
            f"GameTest count mismatch: passed={passed_count}, shared catalog={expected_count}; "
            "a registered test may not have run",
            file=sys.stderr,
        )
        return 1

    registration = Path("neoforge/src/gametest/java/com/logistics/gametest/pipe/PipeFlowGameTestRegistration.java")
    if "testMillionItemHighThroughputConservation" not in registration.read_text():
        print("million-item conservation GameTest is not registered", file=sys.stderr)
        return 1

    print(f"Verified {passed_count}/{expected_count} NeoForge GameTests passed, including the registered million-item conservation test")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
