#!/usr/bin/env python3
"""Manage SaltReader's version in one place.

Usage:
  python3 scripts/bump_version.py show
  python3 scripts/bump_version.py alpha|beta|rc      # bump pre-release counter (or switch stage)
  python3 scripts/bump_version.py release            # promote current base version to stable
  python3 scripts/bump_version.py patch|minor|major  # bump base version, reset to alpha.1
  python3 scripts/bump_version.py set 1.2.3-alpha.1  # set an explicit version name

Every non-show command increments versionCode by one, so APKs always upgrade in place.

Release cadence (see docs/versioning.md): publish six `alpha` bumps, then one `beta`
(the seventh release); keep incrementing the alpha counter afterwards.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FILE = ROOT / "version.properties"
STAGES = {"alpha", "beta", "rc", "stable"}


def load() -> dict[str, str]:
    data: dict[str, str] = {}
    for line in FILE.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            data[key.strip()] = value.strip()
    return data


STAGE_COUNTER_KEYS = {
    "alpha": "versionAlphaNumber",
    "beta": "versionBetaNumber",
    "rc": "versionRcNumber",
}


def save(data: dict[str, str]) -> None:
    order = ["versionMajor", "versionMinor", "versionPatch", "versionStage", "versionStageNumber", "versionCode"]
    extra = [key for key in STAGE_COUNTER_KEYS.values() if key in data]
    lines = ["# Single source of truth for the app version (managed by scripts/bump_version.py)."]
    lines += [f"{key}={data[key]}" for key in order + extra]
    FILE.write_text("\n".join(lines) + "\n", encoding="utf-8")


def version_name(d: dict[str, str]) -> str:
    base = f"{d['versionMajor']}.{d['versionMinor']}.{d['versionPatch']}"
    if d["versionStage"] == "stable":
        return base
    return f"{base}-{d['versionStage']}.{d['versionStageNumber']}"


def show(d: dict[str, str]) -> None:
    print(f"versionName = {version_name(d)}")
    print(f"versionCode = {d['versionCode']}")


def bump_code(d: dict[str, str]) -> None:
    d["versionCode"] = str(int(d["versionCode"]) + 1)


def sync_current_stage_counter(d: dict[str, str]) -> None:
    current_key = STAGE_COUNTER_KEYS.get(d.get("versionStage", ""))
    if current_key and current_key not in d:
        d[current_key] = d.get("versionStageNumber", "0")


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print(__doc__)
        return 2
    action = argv[1].lower()
    d = load()

    if action == "show":
        show(d)
        return 0

    if action != "set" and len(argv) != 2:
        print(__doc__)
        return 2

    if action in {"alpha", "beta", "rc"}:
        sync_current_stage_counter(d)
        counter_key = STAGE_COUNTER_KEYS[action]
        next_num = int(d.get(counter_key, "0")) + 1
        d["versionStage"] = action
        d["versionStageNumber"] = str(next_num)
        d[counter_key] = str(next_num)
        bump_code(d)
    elif action == "release":
        if d["versionStage"] != "stable":
            sync_current_stage_counter(d)
            d["versionStage"] = "stable"
            d["versionStageNumber"] = "0"
            bump_code(d)
        else:
            print("Already stable; use patch/minor/major for the next release.")
            return 1
    elif action in {"patch", "minor", "major"}:
        if action == "patch":
            d["versionPatch"] = str(int(d["versionPatch"]) + 1)
        elif action == "minor":
            d["versionMinor"] = str(int(d["versionMinor"]) + 1)
            d["versionPatch"] = "0"
        else:
            d["versionMajor"] = str(int(d["versionMajor"]) + 1)
            d["versionMinor"] = "0"
            d["versionPatch"] = "0"
        d["versionStage"] = "alpha"
        d["versionStageNumber"] = "1"
        for key in STAGE_COUNTER_KEYS.values():
            d.pop(key, None)
        d[STAGE_COUNTER_KEYS["alpha"]] = "1"
        bump_code(d)
    elif action == "set":
        if len(argv) != 3:
            print("usage: bump_version.py set <major>.<minor>.<patch>[-stage.N]")
            return 2
        match = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)(?:-([a-z]+)\.(\d+))?", argv[2].strip())
        if not match or (match.group(4) and match.group(4) not in STAGES):
            print("invalid version name")
            return 2
        d["versionMajor"], d["versionMinor"], d["versionPatch"] = match.group(1), match.group(2), match.group(3)
        d["versionStage"] = match.group(4) or "stable"
        d["versionStageNumber"] = match.group(5) or "0"
        if d["versionStage"] in STAGE_COUNTER_KEYS:
            d[STAGE_COUNTER_KEYS[d["versionStage"]]] = d["versionStageNumber"]
        bump_code(d)
    else:
        print(__doc__)
        return 2

    save(d)
    show(d)
    print("Remember to tag the commit after building, e.g.: git tag " + version_name(d))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
