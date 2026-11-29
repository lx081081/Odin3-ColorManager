#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Extract release notes for a specific version from CHANGELOG.md."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def extract(changelog: Path, version: str) -> str:
    text = changelog.read_text(encoding="utf-8")
    ver = version.lstrip("v")
    pattern = re.compile(
        rf"^##\s+v?{re.escape(ver)}\s*$\n(.*?)(?=^##\s+|\Z)",
        re.MULTILINE | re.DOTALL,
    )
    match = pattern.search(text)
    if not match:
        raise SystemExit(f"Version section '## v{ver}' not found in {changelog}")
    body = match.group(1).strip()
    if not body:
        raise SystemExit(f"Version section '## v{ver}' in {changelog} is empty")
    return body + "\n"


def main() -> None:
    parser = argparse.ArgumentParser(description="Extract version notes from CHANGELOG.md")
    parser.add_argument("--version", required=True)
    parser.add_argument("--changelog", default=str(ROOT / "CHANGELOG.md"))
    parser.add_argument("--out", default="")
    args = parser.parse_args()

    notes = extract(Path(args.changelog), args.version)
    if args.out:
        Path(args.out).write_text(notes, encoding="utf-8")
    else:
        sys.stdout.write(notes)


if __name__ == "__main__":
    main()
