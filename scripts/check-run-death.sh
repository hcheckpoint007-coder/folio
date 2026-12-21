#!/bin/bash
# Real process death during a long run, on the disposable emulator only. Prints PASS or FAIL lines.

: "${ANDROID_SERIAL:?set ANDROID_SERIAL to a disposable emulator}"; P=studio.folio.tablet
runs() { timeout 15 adb shell "run-as $P sh -c 'cat files/test-death/runs/*.json 2>/dev/null'"; }
adb shell am force-stop $P; adb shell run-as $P rm -rf files/test-death no_backup/derived/test-death
timeout 30 adb shell am start -W -n $P/.DeathFixtureActivity --es step start >/dev/null
for i in $(seq 1 60); do n=$(runs | grep -o '"part":"q[0-9]"' | wc -l | tr -d ' '); [ "$n" -ge 2 ] && break; sleep 0.5; done
before=$(runs); [ -z "$before" ] && echo "FAIL could not read the run before the kill"
echo "outputs before kill: $(echo "$before" | grep -o '"part":"q[0-9]"' | tr '\n' ' ')"
echo "$before" | grep -q '"part":"q3"' && echo "FAIL page 3 was committed while in flight" || echo "PASS page 3 not committed while in flight"
adb shell am force-stop $P; sleep 2
adb shell pidof $P >/dev/null && echo "FAIL process still alive" || echo "PASS process killed"
timeout 30 adb shell am start -W -n $P/.DeathFixtureActivity --es step reopen >/dev/null; sleep 4
# The relaunch can be slow on a busy device: read the screen until the run's sheet is there, for up to 30 s.
for i in $(seq 1 10); do adb shell uiautomator dump /sdcard/death.xml >/dev/null 2>&1; screen=$(adb shell cat /sdcard/death.xml); echo "$screen" | grep -q 'Interrupted' && break; sleep 3; done
echo "$screen" | grep -q 'Interrupted. Check the sources, then resume.' && echo "PASS comes back paused and says so" || echo "FAIL no paused state on screen"
echo "$screen" | grep -q 'text="Resume"' && echo "PASS waits for Resume" || echo "FAIL no Resume button"
sleep 3; after=$(runs)
[ "$(echo "$before" | grep -o '"part":"q[0-9]"' | sort)" == "$(echo "$after" | grep -o '"part":"q[0-9]"' | sort)" ] && echo "PASS nothing restarted by itself" || echo "FAIL work continued without Resume"
adb shell am force-stop $P
