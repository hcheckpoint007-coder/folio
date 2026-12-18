#!/bin/bash
# Opt-in model downloads. Use only a disposable AVD with test APK installed.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ && "$(adb shell getprop ro.kernel.qemu |tr -d '\r')" == 1 ]]
[[ "${FOLIO_DOWNLOAD_TEST_MODELS:-}" = yes ]] || { echo "Set FOLIO_DOWNLOAD_TEST_MODELS=yes to download the two test languages." >&2; exit 1; }
mkdir -p .local
result=$(mktemp "$PWD/.local/cursive.XXXXXX")
mode=${1:-yes}
[[ "$mode" == yes || "$mode" == keep || "$mode" == offline ]]
adb shell am instrument -w -e models "$mode" -e class studio.folio.tablet.CursiveTest \
    studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$result"
grep -Fq 'OK (2 tests)' "$result"
