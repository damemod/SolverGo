#!/usr/bin/env python3
"""CI gate: verify that all build inputs match supply-chain.lock before building.

Run from the repo root (workflow does this before native fetch / engine build):
  python3 tools/verify-supply-chain.py [--jni-dir DIR] [--engine-lock FILE]

What it checks (all must pass):
  1. js/patches/*.patch hashes == the patch.* pins in supply-chain.lock
  2. js/engine/package-lock.json dsh version+integrity == the engine_* pins
  3. if the native tarball is present at the expected path, its sha256 == native_tarball_sha256
  4. if unpacked native libs are present, each .so sha256 == the lib.* pins

This is deliberately a *pre-build* gate on inputs already in the tree. The native tarball
sha256 is additionally enforced at fetch time in the workflow (the lock value is passed to
native/prebuilt.sh fetch), because the tarball is downloaded during CI, not committed.

On any mismatch the script prints an actionable hint (which pin to bump and how) and exits 1.
"""
import argparse
import hashlib
import json
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCK = ROOT / "supply-chain.lock"


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def load_pins():
    pins = {}
    for line in LOCK.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        pins[k.strip()] = v.strip()
    return pins


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--jni-dir", default=None,
                    help="unpacked arm64-v8a dir to check lib.* pins against. When given explicitly, "
                         "EVERY pinned lib must exist and match; a missing lib is an error. When omitted, "
                         "the default build-output dir is checked opportunistically (pre-build gate).")
    ap.add_argument("--tarball", default="", help="optional native tarball to verify if present")
    a = ap.parse_args()

    if not LOCK.is_file():
        print(f"FATAL: missing {LOCK}", file=sys.stderr)
        return 1
    pins = load_pins()
    errors = []

    hint = ("\n  To update after an audited change: fetch/audit the new input, run\n"
            "  python3 tools/gen-supply-chain-lock.py --tarball <native tag>.tar.gz,\n"
            "  review the supply-chain.lock diff, then commit. See docs/SUPPLY-CHAIN.md.")

    # 1. patch hashes
    patch_dir = ROOT / "js" / "patches"
    declared_patches = {k[len("patch."):]: v for k, v in pins.items() if k.startswith("patch.")}
    actual_patches = {p.name: sha256_file(p) for p in patch_dir.glob("*.patch")}
    if set(declared_patches) != set(actual_patches):
        added = sorted(set(actual_patches) - set(declared_patches))
        removed = sorted(set(declared_patches) - set(actual_patches))
        errors.append(f"patch set changed: added={added}, removed={removed}" + hint)
    for name, expected in sorted(declared_patches.items()):
        if name in actual_patches and actual_patches[name] != expected:
            errors.append(f"patch {name}: lock {expected[:16]} != file {actual_patches[name][:16]}" + hint)

    # 2. engine dsh version + integrity
    # Fail closed: a missing required pin is an error, not a silent skip. A pin can only be
    # legitimately absent before the very first lock is generated; CI always runs on a committed
    # lock, so refusing to compare hides nothing and catches truncated/corrupt locks.
    engine_lock = ROOT / "js" / "engine" / "package-lock.json"
    if engine_lock.is_file():
        data = json.loads(engine_lock.read_text(encoding="utf-8"))
        dsh = data.get("packages", {}).get("node_modules/@deepseek-ai/dsh", {})
        for key, actual in (("engine_dsh_version", dsh.get("version")),
                            ("engine_dsh_integrity", dsh.get("integrity"))):
            expected = pins.get(key)
            if not expected:
                errors.append(f"missing required pin {key} in {LOCK}" + hint)
            elif actual != expected:
                errors.append(f"{key}: lock {expected[:40]} != lockfile {str(actual)[:40]}" + hint)
    else:
        errors.append(f"missing {engine_lock}" + hint)

    # 3. native tarball
    # When --tarball is explicitly given, a missing file or missing pin is an error: the caller
    # asked for that file to be verified, so skipping it silently would defeat the gate.
    if a.tarball:
        if not os.path.isfile(a.tarball):
            errors.append(f"--tarball given but file not found: {a.tarball}")
        else:
            actual = sha256_file(a.tarball)
            expected = pins.get("native_tarball_sha256")
            if not expected:
                errors.append(f"missing required pin native_tarball_sha256 in {LOCK}" + hint)
            elif actual != expected:
                errors.append(f"native tarball: lock {expected[:16]} != file {actual[:16]} (hash mismatch, stop)" + hint)

    # 4. unpacked native libs. Two callers, two intents — the distinction is load-bearing:
    #  - bump-supply-chain.yml passes --jni-dir explicitly after unpacking the freshly downloaded
    #    tarball. That is a STRICT attestation: every lib.* pin must both exist in the archive and
    #    match its hash. A pin whose file is missing would produce a lock the later `fetch` rejects
    #    (prebuilt.sh:102), so the refresh must fail here instead of opening an un-consumable PR.
    #  - build-release.yml runs the pre-build gate with NO --jni-dir: the tarball has not been
    #    fetched yet, so the default build-output dir is only checked opportunistically (files that
    #    are present are hashed); absence is normal and must not fail the gate.
    strict_jni = a.jni_dir is not None
    jni = Path(a.jni_dir) if strict_jni else (ROOT / "toolchains" / "out" / "jniLibs" / "arm64-v8a")
    declared_libs = {k[len("lib."):]: v for k, v in pins.items() if k.startswith("lib.")}
    if jni.is_dir():
        for name, expected in sorted(declared_libs.items()):
            p = jni / name
            if not p.is_file():
                # A pinned lib missing from an explicitly attested archive is a hard error. In the
                # opportunistic pre-build path it is expected (native libs arrive at fetch time).
                if strict_jni:
                    errors.append(f"native lib {name}: pinned in lock but MISSING from {jni} "
                                  f"(a fetch/build would fail on this pin)" + hint)
                continue
            actual = sha256_file(p)
            if actual != expected:
                errors.append(f"native lib {name}: lock {expected[:16]} != file {actual[:16]}" + hint)
        # Every .so that would reach Gradle's native inputs must have its own lib.* pin.
        extra = sorted(p.name for p in jni.glob("*.so") if p.is_file() and p.name not in declared_libs)
        if extra:
            errors.append(f"JNI dir contains .so files with no lib.* pin: {extra} (attest them in supply-chain.lock)" + hint)
    elif strict_jni:
        errors.append(f"--jni-dir given but not a directory: {jni} (cannot attest lib.* pins)" + hint)

    if errors:
        print("SUPPLY-CHAIN VERIFY FAILED:", file=sys.stderr)
        for e in errors:
            print("  - " + e, file=sys.stderr)
        return 1
    print(f"SUPPLY-CHAIN OK: {len(declared_patches)} patches, engine {pins.get('engine_dsh_version')}, "
          f"native {pins.get('native_tag')}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
