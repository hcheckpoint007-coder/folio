#!/bin/bash
# Run on the foreground benchmark note after the saved-ink restart. The hatching
# test requires a saved transcription and leaves its marks for inspection.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
[[ "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ && -n "${FOLIO_DISPOSABLE_AVD:-}" ]]
test "$(adb emu avd name | head -1 | tr -d '\r')" = "$FOLIO_DISPOSABLE_AVD"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
[[ "$(adb shell wm size | tr -d '\r')" == "Physical size: 1920x1200" ]]
[[ "$(adb shell wm density | tr -d '\r')" == "Physical density: 240" ]]
mkdir -p .local
dir=$(mktemp -d "$PWD/.local/frame-test.XXXXXX")
echo "Private frame evidence in $dir"
package=studio.folio.tablet
undo="1576 77"  # The independent control uses its original target.

if [[ "${1:-}" == --control ]]; then
    shift
    [[ "${1:-}" == --presentation && "${2:-spaced}" != ink && "${2:-spaced}" != hatching ]] || exit 2
    package=studio.folio.control
fi
adb shell dumpsys package "$package" | grep -m1 'flags=\[' > "$dir/flags"
if grep -q DEBUGGABLE "$dir/flags"; then echo 'Use the isolated benchmark variant.' >&2; exit 2; fi
if [[ "$package" == studio.folio.control ]]; then
    adb shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | grep -Fq 'studio.folio.control/.Control'
elif [[ "${1:-}" != --presentation || "${2:-}" != hatching ]]; then
    # A fresh, untranscribed Quick note and the original toolbar geometry are required.
    undo=$(adb exec-out uiautomator dump /dev/tty | python3 -c '
import re,sys,xml.etree.ElementTree as ET
nodes = ET.fromstring(sys.stdin.read().partition("</hierarchy>")[0]+"</hierarchy>")
labels={n.get("content-desc"):n.get("bounds") for n in nodes.iter("node")
        if n.get("package")=="studio.folio.tablet"}
if "Quick note, page 1 of 1" not in labels or "Undo" not in labels:
    sys.exit("Start on the benchmark Quick note with standard landscape navigation.")
l,t,r,b=next(tuple(map(int,re.findall(r"\d+",n.get("bounds")))) for n in nodes.iter("node") if n.get("content-desc")=="Undo")
assert 0 < l < r <= 1920 and 0 < t < b < 240
print((l+r)//2,(t+b)//2)
')
fi
# Avoid graphics tracing here. Tracing graphics commands changes completion
# timing on this emulator. Keep untraced trials separate for comparison.
if [[ "${1:-}" == "--presentation" ]]; then
    processor=${TRACE_PROCESSOR:-trace_processor}
    command -v "$processor" >/dev/null || { echo "Set TRACE_PROCESSOR to Perfetto trace_processor." >&2; exit 2; }
    mode=${2:-spaced}
    case "$mode" in
        spaced) events='for n in 1 2 3 4 5 6 7 8 9 10 11 12; do input stylus swipe 720 824 966 912 320; sleep .1; input tap '"$undo"'; sleep .18; done' ;;
        rapid) events='for n in 1 2 3 4 5 6; do input stylus swipe 720 824 966 912 320; input tap '"$undo"'; done' ;;
        ink) events='for n in 1 2 3 4 5 6 7 8 9 10 11 12; do input stylus swipe $((560+n*50)) 480 $((720+n*50)) 720 320; done' ;;
        bursts) events=$(python3 -B scripts/check-hatching.py --commands) ;;
        hatching) ;; # check-hatching.py validates the active page and clear paper.
        *) echo 'Use --presentation spaced, rapid, ink, bursts or hatching' >&2; exit 2 ;;
    esac
    remote="/data/misc/perfetto-traces/$(basename "$dir").pftrace"
    duration=15
    if [[ "$mode" == hatching ]]; then duration=24; fi
    # Keep guest scheduler and fence evidence for the worst frames. These
    # tracepoints depend on the kernel and can be absent on other images.
    extra=""
    buffer=8192
    if [[ "$mode" == bursts || "$mode" == hatching ]]; then
        if [[ "$mode" == bursts ]]; then
            duration=95
            if [[ "$package" == studio.folio.control ]]; then duration=75; fi
        fi
        buffer=65536
        extra='data_sources: { config { name: "linux.ftrace" ftrace_config {
  ftrace_events: "sched/sched_switch"
  ftrace_events: "sched/sched_waking"
  ftrace_events: "dma_fence/dma_fence_wait_start"
  ftrace_events: "dma_fence/dma_fence_wait_end"
  ftrace_events: "dma_fence/dma_fence_signaled"
} } }'
    fi
    adb shell getprop debug.hwui.renderer >"$dir/renderer.txt"
    adb shell dumpsys gfxinfo "$package" >"$dir/before.txt"
    adb shell perfetto --txt -c - -o "$remote" --background-wait > "$dir/recorder.pid" <<EOF
buffers: { size_kb: $buffer fill_policy: RING_BUFFER }
data_sources: { config { name: "android.surfaceflinger.frametimeline" } }
data_sources: { config { name: "linux.process_stats" } }
$extra
duration_ms: ${duration}000
EOF
    recorder=$(tr -d '\r' < "$dir/recorder.pid")
    [[ "$recorder" =~ ^[0-9]+$ ]] || { echo "Perfetto did not supply a recording PID." >&2; exit 1; }
    echo "Perfetto PID $recorder"
    start=$SECONDS
    sleep .7
    if [[ "$mode" == bursts ]]; then
        # Four new disposable pages, each with 2 reference strokes, then 3
        # batches of 37. The first page on screen remains untouched.
        for page in 1 2 3 4; do
            adb shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | grep -Fq "$package/"
            if [[ "$package" == studio.folio.control ]]; then
                # Same setup gestures and cadence. The control has no notes.
                adb shell 'sleep .65 && input stylus swipe 720 824 966 912 320 && input stylus swipe 966 912 1140 718 320 && sleep .75'
            else
                # Bracket just the shortcut and settling time using the guest's
                # boot clock. The first stylus event follows the second timestamp.
                adb shell 'cat /proc/uptime && input keycombination 113 42 && sleep .65 && cat /proc/uptime && input stylus swipe 720 824 966 912 320 && input stylus swipe 966 912 1140 718 320 && sleep .75' >"$dir/switch-$page.txt"
            fi
            for pass in 1 2 3; do
                adb shell "dumpsys gfxinfo $package reset >/dev/null && $events && sleep .6 && dumpsys gfxinfo $package framestats" > "$dir/h-$page-$pass.log"
            done
        done
    elif [[ "$mode" == hatching ]]; then
        python3 -B scripts/check-hatching.py | tee "$dir/hatching.txt"
        marks=$(sed -n 's/^Private hatching evidence in //p' "$dir/hatching.txt")
        cp "$marks/hatching.log" "$dir/frames.log"
    else
        adb shell "dumpsys gfxinfo $package reset >/dev/null; $events; sleep 1; dumpsys gfxinfo $package framestats" >"$dir/frames.log"
    fi
    # Preserve the trace even if guest scheduling consumes the recording
    # budget. A partial capture must still fail the test.
    elapsed=$((SECONDS-start))
    if (( elapsed < duration+2 )); then sleep $((duration+2-elapsed)); fi
    if [[ "$mode" == ink ]]; then
        # Restore the original two marks after the capture is complete.
        adb shell 'for n in 1 2 3 4 5 6 7 8 9 10 11 12; do input tap '"$undo"'; sleep .25; done; sleep .8'
    fi
    # --background-wait confirms startup, not completion. Guest time can lag
    # the host, and a nonempty file can be just the 32 KiB trace preamble.
    adb shell "n=0; while kill -0 $recorder 2>/dev/null; do
        n=\$((n+1)); if [ \$n -gt 180 ]; then echo 'Perfetto did not finish writing.' >&2; exit 1; fi
        sleep .25
    done"
    adb pull "$remote" "$dir/window.pftrace"
    test -s "$dir/window.pftrace"
    if (( elapsed >= duration )); then
        echo 'Workload outlasted trace. Partial data retained. Repeat under lighter host load.' >&2
        exit 1
    fi
    args=("$dir/frames.log" "$dir/window.pftrace" --processor "$processor")
    if [[ "$mode" == bursts ]]; then
        logs=("$dir"/h-*.log)
        args=("${logs[0]}" "$dir/window.pftrace" --processor "$processor" --also "${logs[@]:1}")
        if [[ "$package" == studio.folio.tablet ]]; then args+=(--switches "$dir"/switch-*.txt); fi
    fi
    if [[ "$package" == studio.folio.control ]]; then args+=(--control); fi
    if [[ -n "$extra" ]]; then args+=(--scheduler); fi
    python3 scripts/analyze-frames.py "${args[@]}"
    exit
fi
[[ $# == 0 ]] || exit 2
for run in 1 2 3; do
    adb shell 'dumpsys gfxinfo studio.folio.tablet reset >/dev/null; for n in 1 2 3 4; do input stylus swipe 720 824 966 912 320; input tap '"$undo"'; done; sleep 1; dumpsys gfxinfo studio.folio.tablet framestats' > "$dir/mixed-$run.log"
done
for run in 1 2 3; do
    adb shell 'dumpsys gfxinfo studio.folio.tablet reset >/dev/null; for n in 1 2 3 4; do input stylus swipe $((600+n*100)) 480 $((760+n*100)) 720 320; done; sleep 1; dumpsys gfxinfo studio.folio.tablet framestats' > "$dir/ink-$run.log"
    adb shell 'for n in 1 2 3 4; do input tap '"$undo"'; sleep .2; done; sleep .6'
done
python3 - "$dir" <<'PY'
import pathlib, re, sys
print("Trial | frames | janky | p50 ms | p95 ms | p99 ms | slow UI | slow draw commands | high input latency")
for path in sorted(pathlib.Path(sys.argv[1]).glob("*.log")):
    data = path.read_text()
    keys = ["Total frames rendered:", "Janky frames:", "50th percentile:", "95th percentile:",
            "99th percentile:", "Number Slow UI thread:", "Number Slow issue draw commands:",
            "Number High input latency:"]
    counts = [int(re.search(key + r" *(\d+)", data)[1]) for key in keys]
    if counts[0] == 0:
        sys.exit("No rendered frames for " + path.stem)
    print(path.stem, *counts, sep=" | ")
PY
