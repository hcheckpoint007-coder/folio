"""Keyboard-only transcription smoke test on a disposable benchmark emulator.

Run after the two synthetic pen strokes and a cold restart, optionally after check-frames.
No app reset, fixture injection, network access or model download.
"""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

SERIAL = os.environ.get("ANDROID_SERIAL", "")
PACKAGE = "studio.folio.tablet"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], timeout=30).decode().strip()


def nodes():
    data = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    root = ET.fromstring(data.split("</hierarchy>")[0] + "</hierarchy>")
    items = [node for node in root.iter("node") if node.get("package") == PACKAGE]
    require(items, "Expected Folio in the foreground.")
    return items


def focus_contains(items, value):
    return any(n.get("focused") == "true" and value.lower() in (n.get("content-desc") or n.get("text") or "").lower() for n in items)


def keys(*codes):
    adb("shell", "input", "keyevent", *map(str, codes))


def control(code):
    adb("shell", "input", "keycombination", "113", str(code))


def test():
    require(re.fullmatch(r"emulator-[0-9]+", SERIAL), "Choose a disposable emulator.")
    require(adb("shell", "getprop", "ro.kernel.qemu") == "1", "Emulator required.")
    name = adb("emu", "avd", "name").splitlines()[0]
    require(name and name == os.environ.get("FOLIO_DISPOSABLE_AVD"), "Confirm the test AVD by name.")
    start = nodes()
    require(any(n.get("content-desc") == "Quick note, page 1 of 1" for n in start),
            "Start on the untranscribed Quick note benchmark page.")
    # Toolbar contents and disabled actions change how many Tabs reach the page.
    for _ in range(32):
        keys(61)
        if focus_contains(nodes(), "Quick note, page 1"):
            break
    require(focus_contains(nodes(), "Quick note, page 1"), "Page focus order changed.")
    keys(66)
    require(any(n.get("text") == "Select visible handwriting" for n in nodes()), "Missing page actions.")
    keys(111)
    time.sleep(.4)
    control(29)
    selection = nodes()
    require(any(n.get("text") == "Transcribe" for n in selection), "No pen selection.")
    # Android can initially focus the strip itself or its first button.
    for _ in range(10):
        if focus_contains(selection, "Transcribe"):
            break
        keys(61)
        selection = nodes()
    require(focus_contains(selection, "Transcribe"), "Cannot tab to Transcribe.")
    keys(66)
    items = nodes()
    field = next(n for n in items if n.get("class") == "android.widget.EditText")
    require(not field.get("content-desc") and any(n.get("text") == "Reviewed transcription" for n in items),
            "A separate field label is required.")
    if field.get("focused") != "true":
        keys(61)
    require(any(n.get("class") == "android.widget.EditText" and n.get("focused") == "true"
                for n in nodes()), "Cannot reach correction field.")
    control(29)
    adb("shell", "input", "text", "Checkmark")
    for _ in range(12):
        keys(61)
        items = nodes()
        if focus_contains(items,"Save alongside ink"):
            break
    require(any(n.get("text") == "Checkmark" for n in items), "Correction missing.")
    require(focus_contains(items, "SAVE ALONGSIDE INK"), "Save is unreachable.")
    keys(66)
    time.sleep(1)
    require(any(n.get("content-desc", "").startswith("Saved on this tablet") for n in nodes()),
            "No save confirmation. Leaving app open.")
    adb("shell", "am", "start", "-S", "-W", "-n", PACKAGE + "/.MainActivity")
    time.sleep(1)
    require(any("page 1 of 1. Checkmark" in n.get("content-desc", "") for n in nodes()),
            "Reopened page is missing the corrected transcript.")
    print("Keyboard selection, correction, save and restart passed.")


if __name__ == "__main__":
    test()
