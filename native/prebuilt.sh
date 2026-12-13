#!/usr/bin/env bash
# Prebuilt native libraries for the app (libnode + JNI + addons), published as a GitHub Release so
# app/engine builds never rebuild Node. The release tag is derived from every native input
# (Node version, build.sh, patches, JNI and launcher sources): change any of them and the tag changes.
#
#   native/prebuilt.sh key       # print the tag for the current inputs
#   native/prebuilt.sh fetch     # download + verify into $JNI_DIR (default toolchains/out/jniLibs)
#   native/prebuilt.sh package   # assemble $JNI_DIR from build.sh outputs ($OUT) into a tarball
#   native/prebuilt.sh publish   # package + create the release (gh, needs push access)
#
# Typical flow: `fetch`; only if no release exists for the key, run native/build.sh then `publish`.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
WORK="${WORK:-$(cd "$REPO/.." && pwd)/toolchains}"
OUT="${OUT:-$WORK/out/arm64-v8a}"
JNI_DIR="${JNI_DIR:-$WORK/out/jniLibs}"
ABI=arm64-v8a
GH_REPO="${GH_REPO:-damemod/SolverGo}"

key() {
  local v; v="$(sed -n 's/^NODE_VERSION=//p' "$HERE/build.sh")"
  local h; h="$(cd "$HERE" && find build.sh patches engine-jni dshnode -type f | LC_ALL=C sort | xargs sha256sum | sha256sum | cut -c1-10)"
  echo "native-node$v-$h"
}

# jniLibs name ← build.sh output path (librg.so is a pinned upstream ripgrep binary, carried over).
MAP=(
  "libnode.so:libnode.so"
  "libdshengine.so:libdshengine.so"
  "libdshnode.so:libdshnode.so"
  "libc++_shared.so:libc++_shared.so"
  "libdsh_pty.so:node_modules/node-pty/build/Release/pty.node"
  "libdsh_flock.so:node_modules/@deepseek-ai/node-addon-system-android-arm64/bin/musl/system.node"
)

package() {
  local tag; tag="$(key)"
  local stage="$WORK/tmp/$tag/$ABI"
  rm -rf "$WORK/tmp/$tag"; mkdir -p "$stage"
  for m in "${MAP[@]}"; do cp "$OUT/${m#*:}" "$stage/${m%%:*}"; done
  cp "$JNI_DIR/$ABI/librg.so" "$stage/librg.so"
  (cd "$WORK/tmp/$tag" && sha256sum "$ABI"/* > SHA256SUMS && tar -czf "$WORK/tmp/$tag.tar.gz" SHA256SUMS "$ABI")
  echo "$WORK/tmp/$tag.tar.gz"
}

publish() {
  # Accept an optional already-built tarball so CI publishes the EXACT artifact whose sha256 it
  # computed/logged. Without it, package() reruns and can produce a different gzip stream (mtime in
  # the tar headers), so the logged sha256 no longer matches the released tarball and the
  # supply-chain.lock pin derived from the log would never match the fetched release.
  local tag tarball; tag="$(key)"
  tarball="${2:-$(package)}"
  [[ -f "$tarball" ]] || { echo "tarball not found: $tarball" >&2; exit 4; }
  echo "publishing $tarball (sha256 $(sha256sum "$tarball" | cut -d' ' -f1))"
  # NOTE: do NOT gate on the lock here. This workflow is exactly what produces a NEW tarball whose
  # hash the maintainer then copies into supply-chain.lock via bump-supply-chain.yml. build-release
  # fetch + verify-supply-chain enforce the pin at CONSUMPTION time instead.
  gh release create "$tag" --prerelease --latest=false "$tarball" "$WORK/out/symbols/libnode.so#libnode.so (unstripped symbols)" \
    --repo "$GH_REPO" --title "$tag" \
    --notes "Prebuilt android $ABI native libs for inputs $tag (native/build.sh + patches). Fetch with native/prebuilt.sh fetch."
}

fetch() {
  local tag; tag="$(key)"
  local dl="$WORK/tmp/fetch-$tag"; rm -rf "$dl"; mkdir -p "$dl"
  gh release download "$tag" --repo "$GH_REPO" --pattern "$tag.tar.gz" --dir "$dl" \
    || { echo "no prebuilt release $tag — run native/build.sh, then native/prebuilt.sh publish" >&2; exit 2; }

  # Integrity gate: verify the tarball against the pin committed in this repo before using
  # anything inside it. The tarball's own SHA256SUMS travels with the archive, so the lock
  # value provides an independent check. Set SKIP_PIN=1 only for an intentional pin bump
  # (see docs/SUPPLY-CHAIN.md); CI never sets it.
  local lock="$REPO/supply-chain.lock"
  if [[ "${SKIP_PIN:-0}" != "1" ]]; then
    [[ -f "$lock" ]] || { echo "missing $lock (required for native pin verification)" >&2; exit 3; }
    local expected_tag expected_sha got
    expected_tag="$(sed -n 's/^native_tag=//p' "$lock" | head -1)"
    expected_sha="$(sed -n 's/^native_tarball_sha256=//p' "$lock" | head -1)"
    [[ "$tag" == "$expected_tag" ]] \
      || { echo "native tag $tag != lock $expected_tag (audit + regenerate supply-chain.lock)" >&2; exit 3; }
    got="$(sha256sum "$dl/$tag.tar.gz" | cut -d' ' -f1)"
    [[ "$got" == "$expected_sha" ]] \
      || { echo "native tarball sha256 $got != lock $expected_sha (hash mismatch, stop)" >&2; exit 3; }
    echo "native pin OK ($tag, $got)"
  else
    echo "WARNING: SKIP_PIN=1, native tarball pin verification skipped" >&2
  fi

  tar -C "$dl" -xzf "$dl/$tag.tar.gz"
  # The archive's own SHA256SUMS is self-attested (travels with the payload). Independently
  # verify every unpacked library against the lib.* pins committed in supply-chain.lock, so a
  # tarball whose SHA256SUMS was forged together with its bytes cannot pass.
  if [[ "${SKIP_PIN:-0}" != "1" ]]; then
    local name expected got libs=0
    local pinned_names=""
    while IFS='=' read -r key expected; do
      [[ "$key" == lib.* ]] || continue
      name="${key#lib.}"
      pinned_names+="$name"$'\n'
      [[ -f "$dl/$ABI/$name" ]] || { echo "pinned lib $name missing from tarball" >&2; exit 3; }
      got="$(sha256sum "$dl/$ABI/$name" | cut -d' ' -f1)"
      [[ "$got" == "$expected" ]] || { echo "lib $name sha256 $got != lock $expected (stop)" >&2; exit 3; }
      libs=$((libs + 1))
    done < "$lock"
    [[ "$libs" -gt 0 ]] || { echo "no lib.* pins found in $lock (stop)" >&2; exit 3; }
    # Set consistency: every .so that would be copied into JNI_DIR (and thus Gradle's native
    # inputs) must have its own lib.* pin. Otherwise an extra un-attested .so in an otherwise
    # pinned tarball bypasses per-library verification entirely.
    local extra=""
    for f in "$dl/$ABI"/*.so; do
      [[ -f "$f" ]] || continue
      name="$(basename "$f")"
      if ! printf '%s' "$pinned_names" | grep -Fxq -- "$name"; then
        extra+=" $name"
      fi
    done
    [[ -z "$extra" ]] || { echo "tarball contains .so files with no lib.* pin:$extra (stop)" >&2; exit 3; }
    echo "lib.* pin OK ($libs libraries, set matches tarball)"
  fi
  (cd "$dl" && sha256sum -c --quiet SHA256SUMS)
  mkdir -p "$JNI_DIR/$ABI"
  rm -f "$JNI_DIR/$ABI"/*.so
  cp "$dl/$ABI"/*.so "$JNI_DIR/$ABI/"
  echo "$tag → $JNI_DIR/$ABI"
}

case "${1:-}" in
  key|fetch|package) "$1" ;;
  publish) publish "$@" ;; # forward optional tarball path: publish <tarball>
  *) sed -n '2,12p' "$0"; exit 1 ;;
esac
