#!/bin/bash
# Install OLD, give it a synthetic library, write in it, install NEW over it and compare every note.
# Erases Folio on the emulator, so it refuses anything but a rooted emulator set aside for testing.
# Usage: ANDROID_SERIAL=emulator-NNNN FOLIO_DISPOSABLE=1 scripts/check-tablet-upgrade.sh OLD.apk OLD_JARS NEW.apk NEW_JARS OUT
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ && "${FOLIO_DISPOSABLE:-}" == 1 ]] ||
    { echo 'Set ANDROID_SERIAL to a disposable emulator and FOLIO_DISPOSABLE=1.' >&2; exit 2; }
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 && "$(adb shell id -u | tr -d '\r')" == 0 ]] ||
    { echo 'Needs a rooted emulator (adb root).' >&2; exit 2; }
old=$1; oldjars=$2; new=$3; newjars=$4; out=$5
package=studio.folio.tablet; data=/data/data/$package/files
test ! -e "$out"; mkdir -p "$out"
check() { "$JAVA_HOME/bin/java" -cp "$1/*" scripts/CheckTabletUpgrade.java "${@:2}"; }
start() { adb shell am start -W -n $package/.MainActivity > /dev/null; sleep 4; }
pull() { adb shell am force-stop $package; adb exec-out tar -C $data -cf - library | tar -C "$out" -xf -; mv "$out/library" "$out/$1"; }
version() { adb shell dumpsys package $package | grep -m1 versionName | tr -d ' \r'; }

check "$oldjars" seed "$out/seed"
adb uninstall $package > /dev/null 2>&1 || true
adb install "$old" | tail -1
owner=$(adb shell stat -c %u /data/data/$package | tr -d '\r')
adb shell mkdir -p $data; adb push -q "$out/seed" $data/library > /dev/null
# The copied files need this installation's own label, or the app is refused its library.
label=$(adb shell stat -c %C /data/data/$package | tr -d '\r')
adb shell "chown -R $owner:$owner $data && chcon -R $label $data"
start
for y in 420 500 580; do adb shell input stylus swipe 500 $y 1300 $((y + 40)) 260; sleep 1; done
sleep 3; version; adb exec-out screencap -p > "$out/before.png"
pull before
adb install -r "$new" | tail -1
start; version; adb exec-out screencap -p > "$out/after.png"
adb shell pm path $package; adb logcat -d -b crash | grep -c "$package" || true
pull after
check "$newjars" compare "$out/before" "$out/after"
# Without this, a library that never opened would also "match".
check "$oldjars" grew "$out/seed" "$out/before"
start
for y in 660 740; do adb shell input stylus swipe 500 $y 1300 $((y + 30)) 260; sleep 1; done
sleep 3; pull written
check "$newjars" grew "$out/after" "$out/written"
