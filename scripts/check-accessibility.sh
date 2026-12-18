#!/bin/bash
# Only the test AVD is changed. Restore font scale and rotation, including on failures.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
[[ "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ && -n "${FOLIO_DISPOSABLE_AVD:-}" ]]
test "$(adb emu avd name | head -1 | tr -d '\r')" = "$FOLIO_DISPOSABLE_AVD"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36
mkdir -p .local
dir=$(mktemp -d "$PWD/.local/accessibility-test.XXXXXX")
echo "Private test logs in $dir"
scale=$(adb shell settings get system font_scale | tr -d '\r')
rotation=$(adb shell wm user-rotation | tr -d '\r')
[[ "$rotation" == free || "$rotation" =~ ^lock\ [0-3]$ ]]
[[ "$scale" =~ ^[0-9]+(\.[0-9]+)?$ ]]
restore() {
    if [[ "$(adb emu avd name | head -1 | tr -d '\r')" == "$FOLIO_DISPOSABLE_AVD" ]]; then
        adb shell settings put system font_scale "$scale"
        if [[ "$rotation" == free ]]; then adb shell wm user-rotation free
        else adb shell wm user-rotation lock "${rotation#lock }"; fi
    fi
}
trap restore EXIT
adb shell settings put system font_scale 2.0
for index in 0 1; do
    adb shell wm user-rotation lock "$index"
    sleep 2
    test "$(adb shell settings get system font_scale | tr -d '\r')" = 2.0
    adb shell am instrument -w -e class studio.folio.tablet.WindowAccessibilityTest \
        studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$dir/rotation-$index.log"
    grep -Fq 'OK (6 tests)' "$dir/rotation-$index.log"
done
