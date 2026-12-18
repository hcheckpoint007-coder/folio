#!/bin/bash
# Live two-device check: the real Mac sync helper on this Mac and the real tablet app on a disposable
# Android emulator. It pairs through the tablet's own UI, edits both ways, cuts the emulator's network
# with airplane mode, force-stops the app, and counts bytes through a loopback proxy.
#
#   ANDROID_SERIAL=emulator-5554 [ANDROID_ADB_SERVER_PORT=5037] scripts/check-live-sync.sh [--no-build]
#
# Only an emulator is accepted. A pairing left on it by an earlier run is cleared with `pm clear`.
# Evidence (summary, logs, screenshots) goes to .local/live-sync-<time>/ unless FOLIO_LIVE_OUT is set.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to a disposable emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo "ANDROID_SERIAL must be emulator-<port>." >&2; exit 2; }
export ANDROID_SERIAL ANDROID_ADB_SERVER_PORT="${ANDROID_ADB_SERVER_PORT:-5037}"
[[ "$(adb -s "$ANDROID_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || { echo "$ANDROID_SERIAL is not an emulator." >&2; exit 2; }
out="${FOLIO_LIVE_OUT:-$PWD/.local/live-sync-$(date +%Y%m%d-%H%M%S)}"
mkdir -p "$out"
{ echo "HEAD $(git rev-parse HEAD)"; echo "Uncommitted changes when the run started:"; git status --short; echo "Tablet APKs rebuilt for this run: $([[ "${1:-}" == "--no-build" ]] && echo no || echo yes)"; } > "$out/tree.txt"
if [[ "${1:-}" != "--no-build" ]]; then
    ./gradlew --offline -q :app-android:assembleDebug :app-android:assembleDebugAndroidTest
    adb -s "$ANDROID_SERIAL" install -r app-android/build/outputs/apk/debug/folio-debug.apk >/dev/null
    adb -s "$ANDROID_SERIAL" install -r app-android/build/outputs/apk/androidTest/debug/folio-debug-androidTest.apk >/dev/null
fi
# FOLIO_LIVE_RESET=1 lets the run erase Folio's library on the emulator when it holds an earlier pairing.
export FOLIO_LIVE_OUT="$out" FOLIO_DEVICE_TEST=1 FOLIO_LIVE_RESET="${FOLIO_LIVE_RESET:-0}" ADB="$(command -v adb)"
status=0
./gradlew --offline -q :app-desktop:test --tests studio.folio.desktop.LiveDeviceTest --rerun || status=$?
cp app-desktop/build/test-results/test/TEST-studio.folio.desktop.LiveDeviceTest.xml "$out/" 2>/dev/null || true
echo "Evidence: $out"
exit $status
