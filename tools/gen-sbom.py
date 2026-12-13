#!/usr/bin/env python3
"""Emit a minimal CycloneDX 1.5 SBOM for the engine's locked npm dependencies.

No network, no extra packages: reads js/engine/package-lock.json and prints JSON to stdout.
The component list is exactly the lockfile's pinned tree, so the SBOM describes what the
build actually installs (integrity included when the lockfile provides it).
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def main():
    lock = json.loads((ROOT / "js" / "engine" / "package-lock.json").read_text(encoding="utf-8"))
    components = []
    for key, meta in sorted(lock.get("packages", {}).items()):
        if not key.startswith("node_modules/"):
            continue
        name = key[len("node_modules/"):]
        # scoped packages appear as node_modules/@scope/name — already correct.
        comp = {
            "type": "library",
            "name": name,
            "version": meta.get("version", ""),
            "bom-ref": f"pkg:npm/{name}@{meta.get('version', '')}",
        }
        integrity = meta.get("integrity")
        if integrity and "-" in integrity:
            algo, b64 = integrity.split("-", 1)
            if algo in ("sha256", "sha512"):
                import base64
                comp["hashes"] = [{"alg": algo.upper(), "content": base64.b64decode(b64).hex()}]
        components.append(comp)

    bom = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {
            "component": {
                "type": "application",
                "name": "dsh-android-engine",
                "version": lock.get("packages", {}).get("", {}).get("version", "0.1.0"),
            }
        },
        "components": components,
    }
    json.dump(bom, sys.stdout, ensure_ascii=False, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
