#!/bin/bash
# Run only with the app and test APK already installed on a disposable AVD.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to the isolated test emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]] && [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || {
    echo "Choose a disposable Android emulator." >&2
    exit 2
}
mkdir -p .local
results=$(mktemp -d "$PWD/.local/instrumentation-XXXXXX")
for test in workspace sampleSelection selectCutReopen; do
    echo "Testing $test"
    adb shell am instrument -w -e class "studio.folio.tablet.ExchangeTest#$test" \
        studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/$test.log"
    grep -Fq 'ExchangeTest:.' "$results/$test.log"
    grep -Fq 'OK (1 test)' "$results/$test.log"
done
adb shell am instrument -w -e class studio.folio.tablet.PenTest \
    studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/pen.log"
grep -Fq 'PenTest:......' "$results/pen.log"
grep -Fq 'OK (6 tests)' "$results/pen.log"
adb shell am instrument -w -e class studio.folio.tablet.PagePerformanceTest,studio.folio.tablet.InkRedrawTest \
    studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/redraw.log"
grep -Fq 'OK (7 tests)' "$results/redraw.log"
adb shell am instrument -w -e class studio.folio.tablet.AccessibilityTest \
    studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/accessibility.log"
grep -Fq 'OK (6 tests)' "$results/accessibility.log"
adb shell am instrument -w -e class 'studio.folio.tablet.CursiveTest#geometryAndTiming' \
    studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/geometry.log"
grep -Fq 'OK (1 test)' "$results/geometry.log"
adb shell am instrument -w -e class studio.folio.tablet.WindowAccessibilityTest \
    studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/windows.log"
grep -Fq 'OK (6 tests)' "$results/windows.log"
for entry in StylusInputTest:7 StudioTest:12 AskPanelTest:4 PageToolsTest:3 AssistantScopeTest:1 PaletteMotionTest:11 AiVaultTest:1 SelectionPrivacyTest:2 StreamingPaperTest:1 InkSettleTest:5; do
    name=${entry%:*}
    count=${entry#*:}
    adb shell am instrument -w -e class "studio.folio.tablet.$name" \
        studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner | tee "$results/$name.log"
    grep -Eq "^OK \($count tests?\)" "$results/$name.log"
done
bash scripts/exchange.sh
FOLIO_TLS_TEST=1 ./gradlew :core:test --tests folio.services.TabletTest --rerun-tasks
grep -q 'tests="1" skipped="0" failures="0" errors="0"' core/build/test-results/test/TEST-folio.services.TabletTest.xml
echo "Android workspace, exchange and paired TLS passed."
