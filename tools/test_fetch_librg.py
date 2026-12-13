#!/usr/bin/env python3
"""Invariant tests for tools/fetch-librg.py — the librg.so seed resolver.

Design note (why this file looks the way it does)
------------------------------------------------
The previous supply-chain work kept failing review for a structural reason: it asserted single
literal strings (`has(file, "redirect: 'error'")`), so every fix moved the failure to the next
unasserted spot. Tests here assert *properties over the whole behaviour space* instead:

  I1  Every failure path is fail-closed AND leaves no output behind.
  I2  The pin is checked on the bytes actually installed, never on the input's provenance.
  I3  Both sources (--url, pinned tarball) are equally gated by the same pin.
  I4  Absent pins are errors, not skips (this is what "fail-open" would look like).
  I5  A wrong outer tarball is rejected before its contents are trusted.
  I6  Extraction targets one member and tolerates a hostile archive shape.
  I7  Success is atomic: a pre-existing correct file is not corrupted by a failed retry.

Run: python tools/test_fetch_librg.py       (no network, no pytest required)
"""
import hashlib
import io
import os
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import importlib

fetch_librg = importlib.import_module("fetch-librg")

LIBRG_GOOD = b"\x7fELF fake librg aarch64 payload" * 8
LIBRG_BAD = b"\x7fELF tampered librg payload" * 8
SHA_GOOD = hashlib.sha256(LIBRG_GOOD).hexdigest()
SHA_BAD = hashlib.sha256(LIBRG_BAD).hexdigest()


def make_tarball(path, librg_bytes=LIBRG_GOOD, extra_members=None):
    """Build a native-shaped tarball: arm64-v8a/librg.so + SHA256SUMS."""
    members = {
        "arm64-v8a/librg.so": librg_bytes,
        "arm64-v8a/libnode.so": b"node-stub",
        "SHA256SUMS": (hashlib.sha256(librg_bytes).hexdigest() +
                       "  arm64-v8a/librg.so\n").encode(),
    }
    if extra_members:
        members.update(extra_members)
    with tarfile.open(path, "w:gz") as tf:
        for name, data in members.items():
            info = tarfile.TarInfo(name)
            info.size = len(data)
            tf.addfile(info, io.BytesIO(data))
    return path


class Workdir(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)
        self.out = self.tmp / "jniLibs" / "arm64-v8a"
        self.logs = []

    def tearDown(self):
        self._tmp.cleanup()

    def log(self, msg):
        self.logs.append(msg)

    def write_lock(self, pins):
        p = self.tmp / "supply-chain.lock"
        body = ["# test lock"]
        body += [f"{k}={v}" for k, v in pins.items()]
        p.write_text("\n".join(body) + "\n", encoding="utf-8")
        return p

    def standard_lock(self, **over):
        pins = {
            "native_tag": "native-node24.22.1-c5b68634a6",
            "native_tarball_sha256": "0" * 64,
            "lib.librg.so": SHA_GOOD,
        }
        pins.update(over)
        return self.write_lock(pins)

    def resolver(self, lock, **kw):
        return fetch_librg.resolve_librg(str(self.out), lock_path=lock, log=self.log, **kw)


class I1_FailClosedAndNoResidue(Workdir):
    """Every rejection must raise AND leave no librg.so and no staging file."""

    def _assert_clean(self):
        self.assertFalse((self.out / "librg.so").exists(), "librg.so leaked on failure")
        leftovers = [p.name for p in self.out.glob(".librg-*")] if self.out.is_dir() else []
        self.assertEqual(leftovers, [], f"staging residue left behind: {leftovers}")

    def test_url_bytes_wrong_pin(self):
        lock = self.standard_lock()
        with self.assertRaises(fetch_librg.PinError):
            self.resolver(lock, url="https://example.invalid/rg",
                          download=lambda u, d: Path(d).write_bytes(LIBRG_BAD))
        self._assert_clean()

    def test_tarball_member_wrong_pin(self):
        lock = self.standard_lock(native_tarball_sha256="1" * 64)
        tb = make_tarball(self.tmp / "n.tar.gz", librg_bytes=LIBRG_BAD)
        with self.assertRaises(fetch_librg.PinError):
            self.resolver(lock, tarball=str(tb))
        self._assert_clean()

    def test_outer_tarball_hash_mismatch(self):
        # contents are FINE, but the outer archive is not the pinned bytes -> still a rejection
        tb = make_tarball(self.tmp / "n.tar.gz", librg_bytes=LIBRG_GOOD)
        lock = self.standard_lock(native_tarball_sha256="2" * 64)
        with self.assertRaises(fetch_librg.PinError) as cm:
            self.resolver(lock, tarball=str(tb))
        self.assertIn("sha256", str(cm.exception))
        self._assert_clean()

    def test_failed_retry_does_not_destroy_good_file(self):
        """I7: a good installed file survives a later failing run."""
        lock = self.standard_lock()
        ok = self.resolver(lock, url="https://example.invalid/rg",
                           download=lambda u, d: Path(d).write_bytes(LIBRG_GOOD))
        before = ok.read_bytes()
        with self.assertRaises(fetch_librg.PinError):
            self.resolver(lock, url="https://example.invalid/rg",
                          download=lambda u, d: Path(d).write_bytes(LIBRG_BAD))
        self.assertEqual(ok.read_bytes(), before, "good librg.so was modified by a failed run")


class I2_PinOnInstalledBytes(Workdir):
    """The pin must be evaluated on what lands at the destination."""

    def test_download_fn_writing_unexpected_bytes_is_caught(self):
        # Simulate a download that "succeeds" but yields different bytes than the URL promised.
        lock = self.standard_lock()
        with self.assertRaises(fetch_librg.PinError):
            self.resolver(lock, url="https://example.invalid/rg",
                          download=lambda u, d: Path(d).write_bytes(b"x" * len(LIBRG_GOOD)))
        self.assertFalse((self.out / "librg.so").exists())

    def test_installed_file_hash_equals_pin(self):
        lock = self.standard_lock()
        p = self.resolver(lock, url="https://example.invalid/rg",
                          download=lambda u, d: Path(d).write_bytes(LIBRG_GOOD))
        self.assertEqual(hashlib.sha256(p.read_bytes()).hexdigest(), SHA_GOOD)
        self.assertEqual(p.name, "librg.so")


class I3_BothSourcesSameGate(Workdir):
    """I3: provenance is irrelevant; the same pin decides both paths."""

    def test_url_and_tarball_agree(self):
        tb = make_tarball(self.tmp / "n.tar.gz", librg_bytes=LIBRG_GOOD)
        outer = hashlib.sha256(Path(tb).read_bytes()).hexdigest()

        lock_a = self.standard_lock(native_tarball_sha256=outer)
        p1 = self.resolver(lock_a, tarball=str(tb))
        h1 = hashlib.sha256(p1.read_bytes()).hexdigest()

        lock_b = self.standard_lock(native_tarball_sha256=outer)
        p2 = self.resolver(lock_b, url="https://example.invalid/rg",
                           download=lambda u, d: Path(d).write_bytes(LIBRG_GOOD))
        h2 = hashlib.sha256(p2.read_bytes()).hexdigest()

        self.assertEqual(h1, h2)
        self.assertEqual(h1, SHA_GOOD)

    def test_swapping_tarball_pin_does_not_weaken_librg_pin(self):
        """A matching outer pin must not be able to smuggle a different librg.so."""
        tb = make_tarball(self.tmp / "n.tar.gz", librg_bytes=LIBRG_BAD)
        outer_bad = hashlib.sha256(Path(tb).read_bytes()).hexdigest()
        lock = self.standard_lock(native_tarball_sha256=outer_bad)  # outer matches!
        with self.assertRaises(fetch_librg.PinError) as cm:
            self.resolver(lock, tarball=str(tb))
        self.assertIn("librg.so", str(cm.exception))


class I4_AbsentPinsAreErrors(Workdir):
    """I4: a missing pin is a hard error. Silence here is exactly the fail-open bug class."""

    def test_missing_librg_pin(self):
        lock = self.write_lock({"native_tag": "t", "native_tarball_sha256": "0" * 64})
        with self.assertRaises(fetch_librg.PinError) as cm:
            self.resolver(lock, url="https://example.invalid/rg",
                          download=lambda u, d: Path(d).write_bytes(LIBRG_GOOD))
        self.assertIn("lib.librg.so", str(cm.exception))

    def test_missing_tarball_pin_blocks_extraction(self):
        lock = self.write_lock({"native_tag": "t", "lib.librg.so": SHA_GOOD})
        tb = make_tarball(self.tmp / "n.tar.gz", librg_bytes=LIBRG_GOOD)
        with self.assertRaises(fetch_librg.PinError) as cm:
            self.resolver(lock, tarball=str(tb))
        self.assertIn("native_tarball_sha256", str(cm.exception))

    def test_missing_lock_file(self):
        with self.assertRaises(Exception):
            self.resolver(self.tmp / "nope.lock", url="https://example.invalid/rg",
                          download=lambda u, d: Path(d).write_bytes(LIBRG_GOOD))


class I5_OuterArchiveGatedBeforeTrust(Workdir):
    """I5: reject the archive itself before reading members out of it."""

    def test_correct_bytes_wrong_outer_rejected(self):
        tb = make_tarball(self.tmp / "n.tar.gz", librg_bytes=LIBRG_GOOD)
        # lock claims a different outer hash than the file we pass
        lock = self.standard_lock(native_tarball_sha256="9" * 64)
        with self.assertRaises(fetch_librg.PinError):
            self.resolver(lock, tarball=str(tb))

    def test_missing_tarball_file(self):
        lock = self.standard_lock(native_tarball_sha256="9" * 64)
        with self.assertRaises(fetch_librg.PinError) as cm:
            self.resolver(lock, tarball=str(self.tmp / "absent.tar.gz"))
        self.assertIn("not found", str(cm.exception))


class I6_HostileArchiveShapes(Workdir):
    """I6: only the exact member is read; odd archives fail closed rather than guessing."""

    def _lock_for(self, tb):
        return self.standard_lock(
            native_tarball_sha256=hashlib.sha256(Path(tb).read_bytes()).hexdigest())

    def test_path_traversal_member_is_ignored(self):
        tb = make_tarball(self.tmp / "n.tar.gz", extra_members={
            "../../../etc/evil": b"pwn",
        })
        p = self.resolver(self._lock_for(tb), tarball=str(tb))
        self.assertEqual(hashlib.sha256(p.read_bytes()).hexdigest(), SHA_GOOD)
        self.assertFalse(Path(self.tmp / ".." / ".." / ".." / "etc" / "evil").exists())

    def test_missing_member(self):
        # archive without arm64-v8a/librg.so
        tb = self.tmp / "n.tar.gz"
        with tarfile.open(tb, "w:gz") as tf:
            for name, data in {"arm64-v8a/libnode.so": b"node"}.items():
                info = tarfile.TarInfo(name)
                info.size = len(data)
                tf.addfile(info, io.BytesIO(data))
        with self.assertRaises(fetch_librg.PinError) as cm:
            self.resolver(self._lock_for(tb), tarball=str(tb))
        self.assertIn("librg.so", str(cm.exception))

    def test_symlink_member_refused(self):
        tb = self.tmp / "n.tar.gz"
        with tarfile.open(tb, "w:gz") as tf:
            info = tarfile.TarInfo("arm64-v8a/librg.so")
            info.type = tarfile.SYMTYPE
            info.linkname = "/etc/passwd"
            tf.addfile(info)
        with self.assertRaises(fetch_librg.PinError):
            self.resolver(self._lock_for(tb), tarball=str(tb))


class I8_WorkflowWiring(unittest.TestCase):
    """The resolver is only as good as its wiring: the workflow must call it and must not carry a
    second, divergent copy of the logic."""

    def setUp(self):
        self.root = Path(__file__).resolve().parent.parent
        self.wf = self.root / ".github" / "workflows" / "build-native.yml"

    def test_workflow_invokes_resolver(self):
        text = self.wf.read_text(encoding="utf-8")
        self.assertIn("tools/fetch-librg.py", text)

    def test_workflow_has_no_inline_librg_hashing(self):
        text = self.wf.read_text(encoding="utf-8")
        # The old inline block did curl + sha256sum + compare on librg.so. That logic now lives in
        # one place; a second copy is what drifts out of sync.
        self.assertNotIn('sha256sum "$JNI_DIR/arm64-v8a/librg.so"', text)
        self.assertNotIn("lock 缺少 lib.librg.so pin", text)

    def test_librg_url_is_optional(self):
        text = self.wf.read_text(encoding="utf-8")
        block = text.split("librg_url:", 1)
        self.assertEqual(len(block), 2, "librg_url input disappeared entirely")
        head = block[1][:400]
        self.assertIn("required: false", head)

    def test_yaml_parses(self):
        try:
            import yaml
        except ImportError:
            self.skipTest("PyYAML not installed")
        doc = yaml.safe_load(self.wf.read_text(encoding="utf-8"))
        self.assertIn("jobs", doc)
        trig = doc.get("on") or doc.get(True)  # YAML 1.1 parses `on:` as boolean True
        self.assertIn("workflow_dispatch", trig)


if __name__ == "__main__":
    unittest.main(verbosity=2)
