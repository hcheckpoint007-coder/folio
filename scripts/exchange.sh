#!/bin/bash
# Only on a disposable emulator where the two debug APKs are already installed.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to your isolated test emulator}"
[[ "$ANDROID_SERIAL" == emulator-[0-9]* ]] || exit 2
mkdir -p .local
export FOLIO_EXCHANGE="$(mktemp -d "$PWD/.local/exchange-XXXXXX")"
test_app=studio.folio.tablet.test/androidx.test.runner.AndroidJUnitRunner
run_test() {
    adb shell am instrument -w -e class "studio.folio.tablet.ExchangeTest#$1" "$test_app" | tee "$FOLIO_EXCHANGE/$1.log"
    grep -Fq 'ExchangeTest:.' "$FOLIO_EXCHANGE/$1.log"
    grep -q 'OK (1 test)' "$FOLIO_EXCHANGE/$1.log"
}
run_test send
for item in tablet.png tablet-page.png tablet.folio; do
    adb exec-out run-as studio.folio.tablet cat "files/$item" > "$FOLIO_EXCHANGE/$item"
done
./gradlew :app-desktop:test --tests studio.folio.desktop.ExchangeTest --rerun-tasks
grep -q 'tests="1" skipped="0" failures="0" errors="0"' app-desktop/build/test-results/test/TEST-studio.folio.desktop.ExchangeTest.xml
cat "$FOLIO_EXCHANGE/comparison.txt"
adb shell -T run-as studio.folio.tablet sh -c "'cat >files/return.folio'" < "$FOLIO_EXCHANGE/return.folio"
adb exec-out run-as studio.folio.tablet cat files/return.folio | cmp - "$FOLIO_EXCHANGE/return.folio"
run_test receive
echo "Exchange evidence in $FOLIO_EXCHANGE"
