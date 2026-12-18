"""Run once per isolated release build, starting in a saved, light Quick note.

Set ANDROID_SERIAL and FOLIO_DISPOSABLE_AVD. Use default settings and synthetic
data only. Creates and keeps a new Quick note. Does not install or clear data.
Timing includes ADB and screen readback, never physical pen latency.
"""
import importlib.util
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

spec = importlib.util.spec_from_file_location("hatching", Path(__file__).with_name("check-hatching.py"))
ink = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ink)
adb, require = ink.adb, ink.require
package = ink.keyboard.PACKAGE
activity = package + "/.MainActivity"
first = (820, 745, 846, 809, 42)


def guard():
    require(re.fullmatch(r"emulator-[0-9]+", ink.keyboard.SERIAL), "Select a disposable emulator.")
    require(adb("shell", "getprop", "ro.kernel.qemu") == "1", "Emulator required.")
    name = adb("emu", "avd", "name").splitlines()[0]
    require(name and name == os.environ.get("FOLIO_DISPOSABLE_AVD"), "Confirm the disposable AVD name.")
    require(adb("shell", "wm", "size") == "Physical size: 1920x1200" and
            adb("shell", "wm", "density") == "Physical density: 240", "Expected 1920x1200 at 240 dpi.")
    flags = re.search(r"\bflags=\[([^\]]*)\]", adb("shell", "dumpsys", "package", package))
    require(flags and "DEBUGGABLE" not in flags[1], "Use Folio's non-debuggable benchmark build.")
    display = adb("shell", "dumpsys", "display")
    info = next((s.strip() for s in display.splitlines() if "mDisplayInfo=DisplayInfo{" in s), "")
    print(name, "1920x1200 240dpi", flags[0], info)
    for prop in ("ro.build.version.sdk", "ro.product.model", "ro.product.cpu.abi", "debug.hwui.renderer"):
        print(prop, adb("shell", "getprop", prop) or "default")
    print("Host load averages", os.getloadavg())


def saved(empty=False):
    items = ink.nodes()
    labels = {n.get("content-desc"): n for n in items}
    require("Quick note, page 1 of 1" in labels, "Expected untranscribed Quick note.")
    require(any((s or "").startswith("Saved on this tablet") for s in labels),
            "Save not confirmed. Leaving Folio open.")
    if empty:
        for label in ("Undo", "Redo"):
            require(label in labels and labels[label].get("enabled") == "false",
                    "Expected a fresh Quick note with disabled " + label)


def points(stroke):
    x, y, u, v, _ = stroke
    return [(x + (u-x)*k//4, y + (v-y)*k//4) for k in (1, 2, 3)]


def dark(frame, x, y):
    return min(ink.sample(frame, x+i, y+j) for i in range(-3, 4) for j in range(-3, 4)) < 630


def verify(frame, strokes):
    missing = [i for i, stroke in enumerate(strokes) if not all(dark(frame, *p) for p in points(stroke))]
    require(not missing, "Missing ink samples at indexes " + str(missing))


def launch(evidence, stage):
    # Only called after the app explicitly reports a committed save.
    adb("shell", "am", "force-stop", package)
    start = time.monotonic()
    result = adb("shell", "am", "start", "-W", "-n", activity)
    (evidence / (stage + ".log")).write_text(result)
    print(stage, result)
    require("Status: ok" in result and "LaunchState: COLD" in result, "Expected a process-cold launch.")
    return start


def elapsed(start):
    return round(1000 * (time.monotonic() - start), 1)


def first_mark(evidence, blank):
    # Match static header pixels AND the paper before injecting, to avoid timing
    # the splash screen or opening placeholder as if it were usable.
    probes = [(x, y) for y in range(50, 105, 5) for x in range(22, 220, 5)]
    probes += points(first)
    reference = [ink.sample(blank, *p) for p in probes]
    require(min(reference) < 500, "No identifiable toolbar.")
    start = launch(evidence, "cold")
    for _ in range(25):
        frame = ink.screen()
        if all(abs(ink.sample(frame, *p) - v) < 24 for p, v in zip(probes, reference)):
            break
    else:
        sys.exit("Timed out waiting for matching editor and paper.")
    ready = elapsed(start)
    send = time.monotonic()
    adb("shell", ink.swipe_commands([first]))
    up = time.monotonic()
    for _ in range(15):
        frame = ink.screen()
        if all(dark(frame, *p) for p in points(first)):
            break
    verify(frame, [first])
    print("Host upper bounds ms, cold to editor / cold to visible / injection to visible",
          ready, elapsed(start), elapsed(send), "(includes 42 ms swipe and screen sampling)")
    saved()
    print("First swipe command return to observed Saved ms, includes UI dump", elapsed(up))


def hatch(evidence, strokes):
    # Keep the 37 strokes in one shell, with guest timestamps bracketing each
    # input command. Durations include event injection and shell overhead.
    command = " && ".join(ink.swipe_commands([s]) + " && date +%s%N" for s in strokes)
    raw = adb("shell", f"dumpsys gfxinfo {package} reset >/dev/null && date +%s%N && " + command)
    end = time.monotonic()
    (evidence / "swipes.log").write_text(raw)
    stamps = list(map(int, raw.splitlines()))
    require(len(stamps) == 38, "Missing swipe timestamps.")
    times = [round((b-a)/1e6, 2) for a, b in zip(stamps, stamps[1:])]
    print("Guest input commands ms, 24 × 42, 12 × 32, 1 × 320", times)
    time.sleep(1)
    frames = evidence / "hatching.log"
    frames.write_text(adb("shell", "dumpsys", "gfxinfo", package, "framestats"))
    saved()
    print("Hatch batch return to observed Saved ms, includes 1 s settle, gfxinfo and UI dump", elapsed(end))
    verify(ink.screen(), [first] + strokes)
    print("Saved, first mark and all 37 hatches visible")
    subprocess.run([sys.executable, "-B", str(Path(__file__).with_name("analyze-frames.py")), str(frames)],
                   check=True)


def idle(evidence):
    time.sleep(3)
    pid = adb("shell", "pidof", package)
    require(pid.isdigit(), "Expected a single Folio process.")
    top = adb("shell", "top", "-b", "-d", "1", "-n", "6", "-p", pid)
    (evidence / "idle.log").write_text(top)
    values = []
    for line in top.splitlines():
        fields = line.replace("[", " ").replace("]", " ").split()
        if fields and fields[0] == "PID":
            column = fields.index("%CPU")
        if fields and fields[0] == pid:
            values.append(float(fields[column]))
    require(len(values) == 6, "Check Android top output in idle.log.")
    print("Idle process CPU % at 1 s intervals, omit initial sample", values[1:], "mean", sum(values[1:])/5)
    memory = adb("shell", "dumpsys", "meminfo", package)
    (evidence / "memory.log").write_text(memory)
    total = next((s.strip() for s in memory.splitlines() if "TOTAL PSS:" in s), "")
    require(total, "Missing process PSS.")
    print("Idle kB", total)


def main():
    os.umask(0o077)
    guard()
    saved()
    directory = Path(__file__).resolve().parents[1] / ".local"
    directory.mkdir(exist_ok=True)
    evidence = Path(tempfile.mkdtemp(prefix="redesign-", dir=directory))
    print("Private evidence in", evidence, flush=True)
    ink.keyboard.control(42)  # Ctrl+N
    time.sleep(1)
    saved(empty=True)
    blank = ink.screen()
    strokes = ink.hatches()
    require(not any(dark(blank, *p) for s in [first] + strokes for p in points(s)),
            "Use fresh empty light paper.")
    first_mark(evidence, blank)
    hatch(evidence, strokes)
    launch(evidence, "reopen")
    time.sleep(1)
    saved()
    verify(ink.screen(), [first] + strokes)
    print("Restart verified, first mark and all 37 hatches visible")
    idle(evidence)


if __name__ == "__main__":
    main()
