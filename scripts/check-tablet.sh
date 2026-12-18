#!/bin/bash
# Five-minute check on a physical tablet, using only the separately installed
# "Folio Trial" app. Reads system measurements. It never installs, uninstalls,
# clears storage, changes settings or opens the real Folio library.
#   ANDROID_SERIAL=<serial from "adb devices -l"> bash scripts/check-tablet.sh
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
package=studio.folio.tablet.trial
: "${ANDROID_SERIAL:?Run adb devices -l and set ANDROID_SERIAL to the tablet}"
[[ "$ANDROID_SERIAL" != emulator-* && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]] || {
    echo 'This is an emulator. Use scripts/check-frames.sh for emulator timing.' >&2; exit 2; }
adb shell pm list packages "$package" | tr -d '\r' | grep -qx "package:$package" || {
    echo "Install Folio Trial first. This script does not install anything." >&2; exit 2; }
mkdir -p .local
out=$(mktemp -d "$PWD/.local/tablet-check.XXXXXX")
get() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
{
    echo "model $(get getprop ro.product.model)"
    echo "android $(get getprop ro.build.version.release) sdk $(get getprop ro.build.version.sdk)"
    echo "build $(get getprop ro.build.display.id)"
    echo "app $(get dumpsys package "$package" | grep -m1 versionName | xargs)"
    get dumpsys package "$package" | grep -m1 'flags=\[' | xargs
    echo "$(get wm size) · $(get wm density)"
    echo "animator scale $(get settings get global animator_duration_scale)"
    get dumpsys display | grep -m1 -oE 'mActiveSfDisplayMode=[^}]*}' || true
    get dumpsys display | grep -oE 'peakRefreshRate=[0-9.]+' | sort -u | head -8
} > "$out/device.txt"
cat "$out/device.txt"
adb shell am start -n "$package/studio.folio.tablet.MainActivity" >/dev/null

snapshot() {
    get dumpsys gfxinfo "$package" framestats > "$out/$1-frames.txt"
    get dumpsys meminfo "$package" > "$out/$1-memory.txt"
    { get dumpsys battery | grep -E 'level|temperature'; get dumpsys thermalservice | grep -m1 'Thermal Status'; } > "$out/$1-heat.txt"
}
step() {
    local name=$1; shift
    printf '\n%s\n' "$*"
    get dumpsys gfxinfo "$package" reset >/dev/null
    read -r -p 'Press Return when you have finished. '
    snapshot "$name"
    read -r -p 'Did it look right? Type yes, or describe what went wrong: ' answer
    printf '%s\t%s\n' "$name" "$answer" >> "$out/observations.tsv"
}
printf 'Use only Folio Trial. Keep your real Folio closed. About five minutes.\n'
step writing '1 of 5  Write with the S Pen for a minute: single dots, tiny subscripts, a slow diagonal, fast hatching, light to heavy pressure. Rest your palm before and during some strokes. Look for missing first dots, doubled strokes, jumps at the end of a stroke and palm marks.'
step palette '2 of 5  Drag the palette to the left, right and bottom. Tap the circle to bring it back. Turn on Auto-minimize from the palette menu and write from each dock. Hover over the tools. The page must never move and a tap on a tool must never leave ink.'
step editing '3 of 5  Pinch to zoom, pan with two fingers, undo and redo, lasso and move a word, erase part of a stroke, hold the side button and erase. Rotate the tablet, then try split screen.'
step keeping '4 of 5  Wait until the title bar reads Saved. Swipe Folio Trial away from Recents, open it again and compare the page.'
read -r -p $'\n5 of 5  Write fast hatching for 20 seconds when the recording starts. Press Return to start. '
remote=/data/misc/perfetto-traces/folio-tablet.pftrace
if printf '%s\n' 'buffers { size_kb: 65536 fill_policy: RING_BUFFER }' \
    'data_sources { config { name: "android.surfaceflinger.frametimeline" } }' \
    'data_sources { config { name: "linux.process_stats" } }' 'duration_ms: 20000' |
    adb shell perfetto --txt -c - -o "$remote" >/dev/null 2>&1; then
    adb pull -q "$remote" "$out/hatching.pftrace" && adb shell rm -f "$remote"
else echo 'System tracing was not available. Continuing without a trace.'; fi
snapshot hatching
python3 - "$out" <<'PY'
import pathlib, re, sys
out = pathlib.Path(sys.argv[1])
for p in sorted(out.glob('*-frames.txt')):
    text = p.read_text()
    def pick(label):
        m = re.search(label + r': ([^\n]+)', text); return m.group(1) if m else 'unavailable'
    print(f"{p.name[:-11]:9} frames {pick('Total frames rendered')} · janky {pick('Janky frames')} · p95 {pick('95th percentile')} · p99 {pick('99th percentile')}")
PY
cat "$out/observations.tsv"
echo "Saved in $out. These are app window frames. They do not measure pen-to-screen delay, which needs a high-speed camera."
