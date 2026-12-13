#!/usr/bin/env python3
"""Resolve and verify the librg.so seed used by the native prebuilt tarball.

librg.so is an upstream ripgrep aarch64 binary that this repo does not build. It is a pinned
seed: supply-chain.lock records its sha256 (`lib.librg.so`) and prebuilt.sh packages it into the
release tarball. This tool is the only supported way for CI to place it in the JNI dir.

Two sources, one contract
-------------------------
  --url URL     Download a caller-supplied ripgrep aarch64 binary.
  (no --url)    Extract it from the already-pinned upstream native tarball, whose sha256 is
                `native_tarball_sha256` in the lock. This is the default so that a plain
                workflow_dispatch needs no extra input.

Both paths end the same way: the resulting bytes must hash to `lib.librg.so`. That single check is
what makes the two sources equivalent, and it is the check that must never be skippable.

Why extraction from the pinned tarball is sound
-----------------------------------------------
prebuilt.sh:43 copies librg.so from the JNI dir into the staged tarball and prebuilt.sh:44 folds it
into SHA256SUMS, so the released tarball already carries a verified copy. Reusing it means the seed
enters through a channel whose outer bytes are pinned.

Why --url still exists
----------------------
The tarball is named after `prebuilt.sh key`, which is derived from the native inputs. If any of
build.sh / patches / engine-jni / dshnode changes, the key changes and no release exists under the
new tag yet -- extracting from "the" tarball would then be a chicken-and-egg failure exactly when a
rebuild is needed. --url breaks that cycle; it is optional, not removed.

Exit codes: 0 ok, 2 usage/lock error, 3 pin mismatch (fail closed).
"""
import argparse
import hashlib
import os
import sys
import tarfile
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCK = ROOT / "supply-chain.lock"
NAME = "librg.so"
TARBALL_MEMBER = "arm64-v8a/" + NAME

# The release that actually carries the pinned native_tag today. A lock-level override is honoured
# (`native_repo=`) for the day this repo starts publishing its own tarballs, but it is NOT required:
# making it required would fail closed on every existing lock that predates it.
DEFAULT_NATIVE_REPO = "jackwener/DSH-Android"
UPSTREAM_REPO = DEFAULT_NATIVE_REPO


class PinError(Exception):
    """A pin is missing, unreadable, or does not match the bytes we obtained."""


def sha256_file(path, chunk=1 << 20):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(chunk), b""):
            h.update(block)
    return h.hexdigest()


def load_pins(lock_path=LOCK):
    pins = {}
    text = Path(lock_path).read_text(encoding="utf-8")
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        pins[k.strip()] = v.strip()
    return pins


def require_pin(pins, key):
    value = pins.get(key, "")
    if not value:
        # Fail closed: a missing pin means the gate cannot run, not that the check passed.
        raise PinError(f"missing required pin {key} in supply-chain.lock")
    return value


def _default_download(url, dest):
    with urllib.request.urlopen(url, timeout=120) as r, open(dest, "wb") as f:
        while True:
            block = r.read(1 << 20)
            if not block:
                break
            f.write(block)


def resolve_librg(out_dir, url="", tarball="", lock_path=LOCK,
                  download=None, log=None):
    """Place a verified librg.so in out_dir and return its path.

    Injection points (download, log) exist so tests can drive every branch without network
    access. Production callers leave them at their defaults.
    """
    download = download or _default_download
    log = log or (lambda msg: print(msg, file=sys.stderr))
    pins = load_pins(lock_path)
    expected = require_pin(pins, "lib.librg.so")

    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    final = out_dir / NAME

    # Stage beside the destination and rename only after the hash matches. A failed run must not
    # leave a plausible-looking-but-wrong librg.so behind for the next step to pick up.
    fd, staged_name = tempfile.mkstemp(prefix=".librg-", dir=str(out_dir))
    staged = Path(staged_name)
    os.close(fd)
    try:
        if url:
            log(f"librg: downloading {url}")
            download(url, staged)
            source = f"url {url}"
        else:
            outer = require_pin(pins, "native_tarball_sha256")
            if tarball:
                archive = Path(tarball)
                if not archive.is_file():
                    raise PinError(f"tarball given but not found: {archive}")
                log(f"librg: extracting from {archive}")
            else:
                # No file supplied: fetch the pinned release next to the staged output.
                tag = require_pin(pins, "native_tag")
                repo = pins.get("native_repo") or DEFAULT_NATIVE_REPO
                archive = out_dir / f".{tag}.tar.gz"
                release_url = f"https://github.com/{repo}/releases/download/{tag}/{tag}.tar.gz"
                log(f"librg: downloading pinned tarball {release_url}")
                download(release_url, archive)
            got_outer = sha256_file(archive)
            if got_outer != outer:
                raise PinError(
                    f"native tarball sha256 {got_outer} != lock {outer} (refusing to mine librg)")
            with tarfile.open(archive, "r:gz") as tf:
                try:
                    member = tf.getmember(TARBALL_MEMBER)
                except KeyError:
                    raise PinError(f"{TARBALL_MEMBER} not present in {archive.name}")
                # isfile() must be checked BEFORE extractfile(): for a symlink/hardlink member
                # tarfile follows the link and raises KeyError for an unresolvable target, which
                # would escape as an unexpected exception instead of a fail-closed PinError.
                if not member.isfile():
                    raise PinError(
                        f"{TARBALL_MEMBER} is not a regular file in {archive.name} "
                        f"(tar type {member.type!r}); refusing to follow it")
                src = tf.extractfile(member)
                if src is None:
                    raise PinError(f"{TARBALL_MEMBER} could not be read from {archive.name}")
                with open(staged, "wb") as f:
                    for block in iter(lambda: src.read(1 << 20), b""):
                        f.write(block)
            source = f"tarball {archive.name}"

        got = sha256_file(staged)
        if got != expected:
            raise PinError(f"{NAME} sha256 {got} != lock {expected} (source: {source})")

        os.replace(staged, final)
        log(f"librg: pin OK ({got}) from {source}")
        return final
    finally:
        if staged.exists():
            staged.unlink()


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", required=True, help="JNI dir to place librg.so in (…/jniLibs/arm64-v8a)")
    ap.add_argument("--url", default="", help="upstream ripgrep aarch64 binary; omit to extract "
                                              "from the pinned native tarball")
    ap.add_argument("--tarball", default="", help="local native tarball to extract from "
                                                  "(default: download the release named by native_tag)")
    a = ap.parse_args()
    try:
        resolve_librg(a.out, url=a.url, tarball=a.tarball)
    except PinError as e:
        print(f"::error::{e}", file=sys.stderr)
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
