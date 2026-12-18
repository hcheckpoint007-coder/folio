#!/bin/bash
# No Gradle project or Folio dependencies. Produce a disposable companion APK
# without reading personal signing credentials or modifying an installation.
set -euo pipefail
umask 077
cd "$(dirname "$0")/../.."
mkdir -p .local
work=$(mktemp -d "$PWD/.local/control.XXXXXX")
cp scripts/frame-control/{AndroidManifest.xml,Control.java} "$work"
cd "$work"
mkdir compiled dex
SDK="$ANDROID_HOME/build-tools/35.0.0"
android="$ANDROID_HOME/platforms/android-36/android.jar"
javac --release 11 -classpath "$android" -d compiled Control.java
"$SDK/d8" --lib "$android" --min-api 29 --output dex compiled/studio/folio/control/*.class
"$SDK/aapt2" link -o demo.apk -I "$android" --manifest AndroidManifest.xml
zip -q -j demo.apk dex/classes.dex
"$SDK/zipalign" -f 4 demo.apk aligned.apk
trap 'rm -f "$work/ephemeral.p12"' EXIT
export TEST_PASSWORD="$(openssl rand -hex 18)"
keytool -genkeypair -keystore ephemeral.p12 -storepass:env TEST_PASSWORD -alias demo \
    -keyalg RSA -validity 5 -dname 'CN=Temporary frame control'
"$SDK/apksigner" sign --ks ephemeral.p12 --ks-pass env:TEST_PASSWORD --out control.apk aligned.apk
"$SDK/apksigner" verify control.apk
echo "$work/control.apk"
