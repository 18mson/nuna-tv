#!/usr/bin/env python3
"""
Generate latest.json manifest for Nuna TV in-app updater.

Usage:
  python3 scripts/generate_latest_json.py \
    --version-code 8 \
    --version-name 1.3.4 \
    --arm64 releases/v1.3.4/nuna-tv-v1.3.4-arm64-v8a.apk \
    --armeabi releases/v1.3.4/nuna-tv-v1.3.4-armeabi-v7a.apk \
    --notes-file CHANGELOG_NOTES.txt \
    --output releases/latest.json
"""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def default_url(version_name: str, apk_name: str) -> str:
    return f"https://github.com/18mson/nuna-tv/releases/download/v{version_name}/{apk_name}"


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--version-code", type=int, required=True)
    p.add_argument("--version-name", required=True)
    p.add_argument("--arm64", required=True, help="Path to arm64-v8a APK")
    p.add_argument("--armeabi", required=True, help="Path to armeabi-v7a APK")
    p.add_argument("--arm64-url", default="", help="Override URL for arm64 APK")
    p.add_argument("--armeabi-url", default="", help="Override URL for armeabi APK")
    p.add_argument("--notes", default="", help="Inline release notes")
    p.add_argument("--notes-file", default="", help="Path to text/markdown notes file")
    p.add_argument("--title", default="")
    p.add_argument("--published-at", default="")
    p.add_argument("--mandatory", action="store_true")
    p.add_argument("--output", default="latest.json")
    args = p.parse_args()

    arm64 = Path(args.arm64)
    armeabi = Path(args.armeabi)
    if not arm64.exists():
        raise SystemExit(f"APK arm64 tidak ditemukan: {arm64}")
    if not armeabi.exists():
        raise SystemExit(f"APK armeabi tidak ditemukan: {armeabi}")

    notes = args.notes.strip()
    if args.notes_file:
        notes = Path(args.notes_file).read_text(encoding="utf-8").strip()

    manifest = {
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "title": args.title.strip() or f"Nuna TV {args.version_name}",
        "notes": notes,
        "publishedAt": args.published_at.strip(),
        "mandatory": bool(args.mandatory),
        "assets": {
            "arm64-v8a": {
                "url": args.arm64_url.strip() or default_url(args.version_name, arm64.name),
                "sha256": sha256(arm64),
                "sizeBytes": arm64.stat().st_size,
            },
            "armeabi-v7a": {
                "url": args.armeabi_url.strip() or default_url(args.version_name, armeabi.name),
                "sha256": sha256(armeabi),
                "sizeBytes": armeabi.stat().st_size,
            },
        },
    }

    out = Path(args.output)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Wrote {out}")
    print(json.dumps(manifest["assets"], indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
