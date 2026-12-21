#!/bin/bash
# Build the native Mac app: scripts/mac.sh [--library-only | --sandboxed] [DEST]
# --sandboxed signs it with the entitlements a Mac App Store build needs, to test what still works inside them.
# It is a local check with an ad hoc signature, not something a store accepts.
# DEST must not exist yet. The result is "Folio Preview.app", with its own identifier and library.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z ${JAVA_HOME:-} && -f .local/env.sh ]]; then source .local/env.sh; fi
: "${JAVA_HOME:?Set JAVA_HOME to a full JDK 21}"
only=0; boxed=0
if [[ ${1:-} == --library-only ]]; then only=1; shift; elif [[ ${1:-} == --sandboxed ]]; then boxed=1; shift; fi
mkdir -p build/mac
work=$(mktemp -d "$PWD/build/mac/work.XXXXXX")
./gradlew ${FOLIO_GRADLE_FLAGS:-} -q :app-desktop:installDist
library="$work/Library"; mkdir -p "$library/lib"
cp app-desktop/build/install/app-desktop/lib/*.jar "$library/lib"
"$JAVA_HOME/bin/jlink" --output "$library/runtime" --strip-debug --no-header-files --no-man-pages --compress zip-0 --generate-cds-archive \
    --add-modules java.desktop,java.logging,java.management,java.naming,java.sql,java.security.jgss,java.xml,jdk.crypto.ec,jdk.unsupported,jdk.localedata,jdk.charsets --include-locales en
# Two jars unpack a program file into a temporary folder at every start and load it from there. Inside the App Sandbox macOS
# refuses that, so both lie ready, signed with the rest, where the runtime looks first.
native() { unzip -p "$library"/lib/$1 "$2" > "$library/runtime/lib/$3"; test -s "$library/runtime/lib/$3"; chmod 755 "$library/runtime/lib/$3"; codesign --force --sign - "$library/runtime/lib/$3"; }
[[ $(uname -m) == arm64 ]] || { echo "The bundled database has no library for this processor. Build on a Mac with Apple silicon."; exit 1; }
native 'sqlite-bundled-jvm-*.jar' "natives/osx_arm64/libsqliteJni.dylib" libsqliteJni.dylib
native 'jna-[0-9]*.jar' "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib" libjnidispatch.dylib
# A class archive from one short session with sample notes shortens every later launch.
touch -t 202601010000.00 "$library"/lib/*.jar
python3 -B scripts/mac-train.py "$library" "$work/training"
test -s "$library/folio.jsa"
# Prove the archive is tied to the jars beside it and to nothing in this build folder: a copy somewhere else must
# start with the archive required, and the same copy with one jar changed must be refused.
check="$work/moved/Library"; mkdir -p "$work/moved"; cp -Rp "$library" "$check"
classpath=$(cd "$check" && ls lib/*.jar | LC_ALL=C sort | paste -sd: -)
probe() { (cd "$check" && ./runtime/bin/java -Xshare:on -XX:SharedArchiveFile=folio.jsa -Xlog:disable -Xlog:class+load=info:file="$work/moved/loaded.txt" -Djava.awt.headless=true -cp "$classpath" studio.folio.desktop.HelperKt >/dev/null 2>&1) || echo $?; }
[[ $(probe) == 64 ]] || { echo "The class archive is not usable from another folder"; exit 1; }
grep -q "studio.folio.desktop.HelperKt source: shared objects file (top)" "$work/moved/loaded.txt" || { echo "The class archive does not hold the library classes"; exit 1; }
printf 'x' >> "$check/lib/core.jar"
[[ $(probe) != 64 ]] || { echo "The class archive was accepted for a jar it was not made from"; exit 1; }
if [[ $only == 1 ]]; then echo "Library: $library"; exit 0; fi
dest=${1:-"$work/out"}; [[ ! -e "$dest/Folio Preview.app" ]] || { echo "$dest already holds a build"; exit 1; }
swift build --package-path app-mac -c release --product Folio
app="$work/Folio Preview.app"; mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$work/Folio.iconset"
cp "$(swift build --package-path app-mac -c release --show-bin-path)/Folio" "$app/Contents/MacOS/Folio"
swift scripts/Icon.swift "$work/Folio.iconset"; iconutil -c icns -o "$app/Contents/Resources/Folio.icns" "$work/Folio.iconset"
mv "$library" "$app/Contents/Resources/Library"
for extra in THIRD_PARTY_NOTICES.md notices; do if [[ -e $extra ]]; then cp -R "$extra" "$app/Contents/Resources/"; fi; done
cp app-mac/Info.plist "$app/Contents/Info.plist"
# A build for a store offers generated answers only together with a way to report them.
if [[ $boxed == 1 || ${FOLIO_STORE:-0} == 1 ]]; then plutil -insert FolioStore -bool true "$app/Contents/Info.plist"; fi
# Where reports about generated answers go, once there is someone who receives them.
if [[ -n ${FOLIO_REPORT_URL:-} ]]; then
    [[ $FOLIO_REPORT_URL =~ ^https://[A-Za-z0-9./_-]+$ ]] || { echo "FOLIO_REPORT_URL must be an https address"; exit 1; }
    plutil -insert FolioReportURL -string "$FOLIO_REPORT_URL" "$app/Contents/Info.plist"
fi
plutil -lint -s "$app/Contents/Info.plist"
if [[ $boxed == 1 ]]; then
    # Everything that runs is signed from the inside out. Only programs carry entitlements; they inherit the app's.
    find "$app/Contents/Resources/Library/runtime" -type f -name '*.dylib' -exec codesign --force --sign - {} +
    for program in "$app/Contents/Resources/Library/runtime/bin/"* "$app/Contents/Resources/Library/runtime/lib/jspawnhelper"; do
        if [[ -f $program && -x $program ]]; then codesign --force --sign - --entitlements app-mac/Store/Library.entitlements "$program"; fi
    done
    # A name of its own: this check must never meet the library of the app in use.
    plutil -replace CFBundleIdentifier -string studio.folio.mac.boxed "$app/Contents/Info.plist"
    codesign --force --sign - --identifier studio.folio.mac.boxed --entitlements app-mac/Store/Folio.entitlements "$app"
else
    codesign --force --sign - --identifier studio.folio.mac.preview "$app"
fi
codesign --verify --deep --strict "$app"
mkdir -p "$dest"; mv "$app" "$dest/"
(cd "$dest" && ditto -c -k --sequesterRsrc --keepParent "Folio Preview.app" Folio-Preview-macOS.zip && shasum -a 256 Folio-Preview-macOS.zip > SHA256SUMS)
echo "Signed locally for this Mac, not notarized: $dest/Folio Preview.app"
