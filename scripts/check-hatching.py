"""Draw into the disposable API 36 note left by check-keyboard.py. Keep it for inspection."""
from pathlib import Path
import os
import argparse
import re
import struct
import subprocess
import tempfile
import time
import importlib.util

helper = importlib.util.spec_from_file_location("keyboard", Path(__file__).with_name("check-keyboard.py"))
keyboard = importlib.util.module_from_spec(helper)
helper.loader.exec_module(keyboard)
adb, nodes, require = keyboard.adb, keyboard.nodes, keyboard.require


def screen():
    raw = subprocess.check_output(["adb", "-s", keyboard.SERIAL, "exec-out", "screencap"], timeout=30)
    width, height, fmt = struct.unpack_from("<III", raw)
    require((width, height) == (1920, 1200) and fmt in (1, 2), "Expected 1920 × 1200 RGBA or RGBX.")
    size = width * height * 4
    require(len(raw) - size in (12, 16), "Unexpected framebuffer format.")
    return memoryview(raw)[-size:]


def sample(frame, x, y):
    offset = (y * 1920 + x) * 4
    return sum(frame[offset:offset+3])


def saved():
    items = nodes()
    require(any(n.get("content-desc") == "Quick note, page 1 of 1. Checkmark" for n in items),
            "Run on the disposable keyboard test result.")
    require(any(n.get("content-desc", "").startswith("Saved on this tablet") for n in items),
            "Wait for a committed save.")


def hatches():
    strokes = [(x, 305, x+15, 380, 42) for x in range(560, 1280, 30)]
    strokes += [(x, 480, x+8, 492, 32) for x in range(560, 1280, 60)]
    strokes += [(560, 555, 1320, 698, 320)]
    return strokes


def swipe_commands(strokes):
    return " && ".join("input stylus swipe " + " ".join(map(str, stroke)) for stroke in strokes)


def confirm_page():
    require(re.fullmatch(r"emulator-[0-9]+", keyboard.SERIAL), "Choose a disposable emulator.")
    require(adb("shell", "getprop", "ro.kernel.qemu") == "1", "Emulator required.")
    require(adb("emu", "avd", "name").splitlines()[0] == os.environ.get("FOLIO_DISPOSABLE_AVD"),
            "Confirm the test AVD by name.")
    saved()


def test():
    confirm_page()
    strokes = hatches()
    points = [[(x + (u-x)*k//4, y + (v-y)*k//4) for k in (1, 2, 3)] for x,y,u,v,_ in strokes]
    before = screen()

    def dark(frame, x, y):
        return min(sample(frame, x+i, y+j) for i in range(-3, 4) for j in range(-3, 4)) < 630

    require(not any(dark(before,x,y) for line in points for x,y in line), "Expected empty light paper.")
    evidence = Path(tempfile.mkdtemp(prefix="hatching-", dir=".local"))
    print("Private hatching evidence in", evidence)
    report = adb("shell", "dumpsys gfxinfo studio.folio.tablet reset >/dev/null && " +
                 swipe_commands(strokes) + " && sleep 1 && dumpsys gfxinfo studio.folio.tablet framestats")
    (evidence / "hatching.log").write_text(report)
    for stage in ("saved", "reopened"):
        if stage == "reopened":
            adb("shell", "am", "start", "-S", "-W", "-n", keyboard.PACKAGE + "/.MainActivity")
            time.sleep(1)
        saved()
        frame = screen()
        missing = [i for i,line in enumerate(points) if not all(dark(frame,x,y) for x,y in line)]
        print(stage, len(points)-len(missing), "of", len(points), "strokes visible")
        require(not missing, "Missing stroke samples at indexes " + str(missing))


def switch_appearance(label):
    keyboard.control(39)  # Ctrl+K opens More.
    for _ in range(8):
        items = nodes()
        for item in items:
            if item.get("text", "").lower() not in (label, "writing and appearance", "switch to " + label.split()[0]) or item.get("clickable") != "true":
                continue
            left, top, right, bottom = map(int, re.findall(r"\d+", item.get("bounds")))
            if bottom - top >= 45:
                adb("shell", "input", "tap", str((left+right)//2), str((top+bottom)//2))
                time.sleep(1)
                if item.get("text", "").lower() == "writing and appearance":
                    break
                return
        else:
            require(any(i.get("scrollable") == "true" for i in items), "Expected scrollable More dialog")
            adb("shell", "input", "swipe", "1560", "850", "1560", "330", "350")
    raise SystemExit("Missing menu option: " + label)


def appearance():
    confirm_page()
    evidence = Path(tempfile.mkdtemp(prefix="appearance-", dir=".local"))
    print("Private appearance evidence in", evidence)
    before = screen()
    require(sample(before,900,285) > 700, "Start in light appearance on the completed hatching test.")
    for dark in (True, False):
        label = "dark" if dark else "light"
        switch_appearance(label + " appearance")
        saved()
        adb("shell", "am", "start", "-S", "-W", "-n", keyboard.PACKAGE + "/.MainActivity")
        time.sleep(1)
        saved()
        frame = screen()
        paper = sample(frame,900,285)
        require(paper < 150 if dark else paper > 700, "Appearance did not survive restart")
        for x,y,u,v,_ in hatches():
            for k in (1,2,3):
                a, b = x + (u-x)*k//4, y + (v-y)*k//4
                values = [sample(frame,a+i,b+j) for i in range(-3,4) for j in range(-3,4)]
                require(max(values)>300 if dark else min(values)<630, "Lost ink in " + label)
        image = subprocess.check_output(["adb","-s",keyboard.SERIAL,"exec-out","screencap","-p"],timeout=30)
        (evidence / (label + ".png")).write_bytes(image)
        print(label, "paper, 37 marks and transcript after restart passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--appearance", action="store_true", help="Check dark then light after the hatching test")
    group.add_argument("--commands", action="store_true", help="Only print the synthetic event sequence")
    args = parser.parse_args()
    if args.appearance:
        appearance()
    elif args.commands:
        print(swipe_commands(hatches()))
    else:
        test()
