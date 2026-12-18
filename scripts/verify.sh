#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z ${JAVA_HOME:-} && -f .local/env.sh ]]; then source .local/env.sh; fi
: "${JAVA_HOME:?Set JAVA_HOME to a full JDK 21}"
: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 36 and build tools 35.0.0}"
if [[ $(uname -s) == Darwin ]]; then
    mkdir -p build/native
    swiftc -O scripts/Recognize.swift -o build/native/FolioVision
fi
./gradlew --console=plain :core:test :app-desktop:test :app-desktop:installDist \
  :app-android:testDebugUnitTest :app-android:assembleDebug :app-android:assembleDebugAndroidTest :app-android:lintDebug "$@"
apk=app-android/build/outputs/apk/debug/folio-debug.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 "$apk"
# Portable Markdown, read by a checker that knows nothing of Folio.
python3 -I scripts/check-portable-markdown.py core/src/test/resources/portable/starlings.md \
  --expect "1=Interval timing in starlings" --expect "2=reply" --expect "3=Revised édition" \
  --expect "4=Same key one" --expect "5=Same key two"
