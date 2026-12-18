#!/bin/bash
# Record all palette transitions at normal speed on a disposable emulator.
# Input is real window input. The recording is never edited, retimed or composed.
# Usage: ANDROID_SERIAL=emulator-NNNN scripts/record-motion.sh OUTPUT_DIR [light|dark]
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ ]] || { echo 'Set ANDROID_SERIAL to a disposable emulator.' >&2; exit 2; }
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
out=${1:?output directory}; mode=${2:-light}; mkdir -p "$out"
for key in animator_duration_scale transition_animation_scale window_animation_scale; do
    value=$(adb shell settings get global $key | tr -d '\r')
    [[ "$value" == 1 || "$value" == 1.0 || "$value" == null ]] || { echo "$key is $value, not 1" >&2; exit 2; }
done
package=studio.folio.tablet
remote=/sdcard/folio-motion.mp4
adb shell run-as $package rm -f files/recording files/motion.csv
adb shell rm -f $remote
adb shell am instrument -w -e film "$mode" -e class $package.MotionFilmTest \
    $package.test/androidx.test.runner.AndroidJUnitRunner > "$out/instrumentation.txt" &
test_pid=$!
for _ in $(seq 1 300); do
    [[ "$(adb shell run-as $package cat files/recording 2>/dev/null || true)" == ready ]] && break
    kill -0 $test_pid 2>/dev/null || { cat "$out/instrumentation.txt"; exit 1; }
    sleep .1
done
adb shell screenrecord --bit-rate 24000000 --time-limit 60 $remote &
recorder=$!
sleep 1.2
adb shell "run-as $package sh -c 'echo go > files/recording'"
wait $test_pid
adb shell 'kill -2 $(pidof screenrecord)' || true
wait $recorder || true
grep -q '^OK (1 test)' "$out/instrumentation.txt" || { cat "$out/instrumentation.txt"; exit 1; }
adb pull -q $remote "$out/motion-$mode.mp4"
adb exec-out run-as $package cat files/motion.csv > "$out/motion-$mode.csv"
adb shell rm -f $remote
ffprobe -v error -select_streams v -show_entries packet=pts_time -of csv=p=0 "$out/motion-$mode.mp4" | sort -n > "$out/motion-$mode.pts"
echo "Saved $(wc -l < "$out/motion-$mode.pts") recorded frames in $out"
