#!/usr/bin/env python3
"""Emit a minimal CycloneDX 1.5 SBOM for the engine's LOCKED npm dependency tree.

Scope (explicit): this is an npm-lockfile manifest, NOT a manifest of the final engine.zip.
js/build-engine.sh adds local packages, vendored adapters and wasm builds, then prunes a large
set of lockfile entries before zipping; this tool reads only js/engine/package-lock.json and
therefore neither includes every shipped component nor excludes every pruned one. Do not treat
it as a complete inventory of the published artifact. A build-output SBOM (from the pruned
stage tree) is a separate, future deliverable; see docs/SUPPLY-CHAIN.md.

No network, no extra packages: reads js/engine/package-lock.json and prints JSON to stdout.
Integrity hashes are included when the lockfile provides them, with CycloneDX 1.5 algorithm
names (SHA-256 / SHA-512).
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def main():
    lock = json.loads((ROOT / "js" / "engine" / "package-lock.json").read_text(encoding="utf-8"))
    # CycloneDX 1.5 requires the hash algorithm names SHA-256 / SHA-512, not SHA256 / SHA512.
    hash_alg = {"sha256": "SHA-256", "sha512": "SHA-512"}
    components = []
    seen_refs = set()
    for key, meta in sorted(lock.get("packages", {}).items()):
        if not key.startswith("node_modules/"):
            continue
        # Use the package name after the LAST node_modules/ so a nested install such as
        # @scope/a/node_modules/@scope/b maps to @scope/b, not the whole install path.
        name = key.rsplit("node_modules/", 1)[-1]
        purl = f"pkg:npm/{name}@{meta.get('version', '')}"
        # The same name/version can be installed at multiple paths; keep bom-ref unique.
        if purl in seen_refs:
            purl = f"{purl}#{key}"
        seen_refs.add(purl)
        comp = {
            "type": "library",
            "name": name,
            "version": meta.get("version", ""),
            "bom-ref": purl,
        }
        integrity = meta.get("integrity")
        if integrity and "-" in integrity:
            algo, b64 = integrity.split("-", 1)
            if algo in hash_alg:
                import base64
                comp["hashes"] = [{"alg": hash_alg[algo], "content": base64.b64decode(b64).hex()}]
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
            },
            # Machine-readable scope marker so consumers cannot mistake this for a build-output SBOM.
            "properties": [
                {"name": "dsh:sbomScope", "value": "npm-lockfile-only"},
                {"name": "dsh:buildOutputInventory", "value": "not-included"},
            ],
        },
        "components": components,
    }
    json.dump(bom, sys.stdout, ensure_ascii=False, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
