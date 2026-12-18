#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z ${JAVA_HOME:-} && -f .local/env.sh ]]; then source .local/env.sh; fi
: "${JAVA_HOME:?Set JAVA_HOME to a full JDK 21}"
[[ "$(uname -s)" == Darwin ]] || { echo 'Run on macOS with Xcode command line tools.'; exit 1; }
if [[ ${1:-} != --verified ]]; then bash scripts/verify.sh; fi
mkdir -p build dist
work=$(mktemp -d "$PWD/build/folio-package.XXXXXX")
mkdir "$work/Folio.iconset" "$work/lib"
swift scripts/Icon.swift "$work/Folio.iconset"
iconutil -c icns -o "$work/Folio.icns" "$work/Folio.iconset"
cp app-desktop/build/install/app-desktop/lib/*.jar build/native/FolioVision "$work/lib"
if [[ -f THIRD_PARTY_NOTICES.md ]]; then cp THIRD_PARTY_NOTICES.md "$work/lib"; fi
if [[ -d notices ]]; then cp -R notices "$work/lib"; fi
"$JAVA_HOME/bin/jpackage" --type app-image --name Folio --app-version 8.1 \
    --mac-package-identifier studio.folio.desktop --dest "$work" --input "$work/lib" \
    --icon "$work/Folio.icns" --main-jar app-desktop.jar --main-class studio.folio.desktop.MainKt \
    --java-options '-Dapple.laf.useScreenMenuBar=true' --java-options '-Dapple.awt.application.name=Folio' \
    --add-modules java.desktop,java.logging,java.management,java.naming,java.sql,java.security.jgss,java.xml,jdk.crypto.ec,jdk.unsupported,jdk.localedata,jdk.charsets
test -x "$work/Folio.app/Contents/app/FolioVision"
test -x "$work/Folio.app/Contents/MacOS/Folio"
# Preserve earlier builds, including anything a user placed under dist.
dest="$PWD/dist"
if [[ -e "$dest/Folio.app" || -e "$dest/Folio-debug.apk" || -e "$dest/Folio-macOS.zip" || -e "$dest/SHA256SUMS" ]]; then
    dest=$(mktemp -d "$PWD/dist/build.XXXXXX")
fi
mv "$work/Folio.app" "$dest/Folio.app"
cp app-android/build/outputs/apk/debug/folio-debug.apk "$dest/Folio-debug.apk"
cd "$dest"
ditto -c -k --keepParent Folio.app Folio-macOS.zip
shasum -a 256 Folio-debug.apk Folio-macOS.zip > SHA256SUMS
shasum -a 256 -c SHA256SUMS
echo "Local development builds in $dest"
