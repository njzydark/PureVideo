#!/usr/bin/env python3
"""Packages plugins/youtube into a deterministic SHA-256-verified .pvplugin.json bundle
and syncs it to app/src/main/assets/plugin_catalog/youtube.pvplugin.json."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parent.parent
MANIFEST_PATH = ROOT / "manifest.json"
SCRIPT_PATH = ROOT / "plugin.js"
DIST_PATH = ROOT / "dist" / "youtube.pvplugin.json"
ASSET_CATALOG_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "plugin_catalog" / "youtube.pvplugin.json"


def main() -> None:
    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    script = SCRIPT_PATH.read_text(encoding="utf-8")
    sha256 = hashlib.sha256(script.encode("utf-8")).hexdigest()
    manifest["sha256"] = sha256

    MANIFEST_PATH.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )

    bundle = {
        "manifest": manifest,
        "script": script,
    }
    bundle_json = json.dumps(bundle, ensure_ascii=False, indent=2) + "\n"

    DIST_PATH.parent.mkdir(parents=True, exist_ok=True)
    DIST_PATH.write_text(bundle_json, encoding="utf-8")

    ASSET_CATALOG_PATH.parent.mkdir(parents=True, exist_ok=True)
    ASSET_CATALOG_PATH.write_text(bundle_json, encoding="utf-8")

    print(f"Packaged {manifest['id']} v{manifest['version']}")
    print(f"  sha256:  {sha256}")
    print(f"  dist:    {DIST_PATH} ({DIST_PATH.stat().st_size} bytes)")
    print(f"  catalog: {ASSET_CATALOG_PATH} ({ASSET_CATALOG_PATH.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
