#!/usr/bin/env bash
set -euo pipefail

# Deterministic PureVideo release verification gate:
# 1. Runs offline release JVM unit tests (CoreTest) and archives XML
# 2. Verifies aapt2 badging (package, SDK, versionCode/versionName)
# 3. Verifies APK Signature Scheme v3 via apksigner
# 4. Verifies 16 KiB ZIP alignment via zipalign -c -P 16 4
# 5. Verifies all lib/arm64-v8a/*.so ELF PT_LOAD segments are aligned to 0x4000 (16 KiB)
#
# Usage: bash scripts/verify_release.sh [--skip-tests]

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
EVID="$ROOT/evidence"
SKIP_TESTS=0

if [ "${1:-}" = "--skip-tests" ]; then
  SKIP_TESTS=1
fi

SDK_ROOT="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
SDK_BT="$(ls -d "$SDK_ROOT"/build-tools/* | sort -V | tail -n 1)"
NDK_READELF="$(find "$SDK_ROOT"/ndk -name 'llvm-readelf' | sort -V | tail -n 1)"

mkdir -p "$EVID"

if [ "$SKIP_TESTS" -eq 0 ]; then
  echo "=== [1/5] Release JVM Unit Tests (CoreTest, offline) ==="
  (cd "$ROOT" && ./gradlew :app:testReleaseUnitTest --offline)
  cp "$ROOT/app/build/test-results/testReleaseUnitTest/TEST-dev.njzy.purevideo.CoreTest.xml" \
     "$EVID/TEST-dev.njzy.purevideo.CoreTest.xml"
  grep -E '<testsuite ' "$EVID/TEST-dev.njzy.purevideo.CoreTest.xml"
else
  echo "=== [1/5] Skipping JVM Unit Tests (--skip-tests) ==="
fi

if [ ! -f "$APK" ]; then
  echo "ERROR: Release APK not found at $APK. Run: ./gradlew :app:assembleRelease --offline" >&2
  exit 1
fi
if [ -z "$NDK_READELF" ] || [ ! -x "$NDK_READELF" ]; then
  echo "ERROR: llvm-readelf not found under $SDK_ROOT/ndk" >&2
  exit 1
fi

echo "=== [2/5..5/5] Verifying Signed Release APK & 16 KiB Alignment ==="
TMPD="$(mktemp -d)"
trap 'rm -rf "$TMPD"' EXIT

{
  echo "APK: $APK"
  echo "Size: $(stat -f%z "$APK") bytes"
  echo "SHA-256: $(shasum -a 256 "$APK" | awk '{print $1}')"
  echo "--- aapt2 badging ---"
  "$SDK_BT/aapt2" dump badging "$APK" | sed -n '1,3p'
  echo "--- apksigner verify ---"
  "$SDK_BT/apksigner" verify --verbose --print-certs "$APK" | sed -n '1,20p'
  echo "--- zipalign -c -P 16 4 ---"
  "$SDK_BT/zipalign" -c -P 16 4 "$APK" && echo "ZIPALIGN_16K: PASS"
  echo "--- ELF PT_LOAD 16 KiB check (arm64-v8a) ---"
  unzip -q "$APK" 'lib/arm64-v8a/*.so' -d "$TMPD"
  SO_COUNT=0
  for so in "$TMPD"/lib/arm64-v8a/*.so; do
    SO_COUNT=$((SO_COUNT + 1))
    aligns="$("$NDK_READELF" -l "$so" | awk '/LOAD/{print $NF}' | tr '\n' ' ')"
    echo "$(basename "$so"): LOAD_ALIGN=$aligns"
    for a in $aligns; do
      if [ "$a" != "0x4000" ] && [ "$a" != "0x10000" ]; then
        echo "FAIL: $(basename "$so") has non-16KiB PT_LOAD align: $a" >&2
        exit 1
      fi
    done
  done
  echo "ELF_16K_CHECK: PASS ($SO_COUNT libraries verified)"
} | tee "$EVID/apk.txt"

echo "VERIFY_RELEASE: ALL GATES PASS"
