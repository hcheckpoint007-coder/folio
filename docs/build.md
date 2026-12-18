# Building Folio

These steps were followed from a fresh clone on a Mac (macOS 27.2, Apple silicon) with an empty Gradle cache and no other configuration. Building the Android app on Linux works the same way; the Mac app needs a Mac.

## What you need

| | Version used | Needed for |
|---|---|---|
| JDK | 21 (Eclipse Temurin 21.0.13.1) | Everything. Point `JAVA_HOME` at it |
| Gradle | 8.14.3, through the wrapper in this repository | Nothing to install. The wrapper checks the distribution's SHA-256 |
| Android SDK | Platform 36, build tools 35.0.0, platform tools | The Android app. Point `ANDROID_HOME` at the SDK |
| Xcode or the command line tools | Swift 6.4 | The Mac app, and two desktop tests that use the Mac's text recognition |
| Python 3 | The one macOS provides | The Mac packaging script |

Nothing needs an account, a paid service or an AI key. The first build downloads the dependencies (about 1 GB into `~/.gradle`) and takes several minutes; later builds are much faster. Dependency versions are locked in `*/gradle.lockfile`.

If you install the SDK packages with `sdkmanager`:

```bash
sdkmanager "platforms;android-36" "build-tools;35.0.0" "platform-tools"
```

## Check that everything builds

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk
./gradlew :core:test :app-desktop:test
```

The core library has 173 tests and the desktop module 52. Ten of them skip themselves unless you opt in, because they need a local AI server, a long benchmark or a connected test device. On Linux, the desktop tests that need a screen or the Mac's text recognition skip as well.

## Android

There are two configurations.

- **Folio Trial** (`-Pfolio.trial=true`): application id `studio.folio.tablet.trial`, its own empty library, pairing switched off. Use it to try Folio on a device that already has notes.
- **Folio** (no flag): application id `studio.folio.tablet`, with pairing.

The trial builds into `app-android/build-trial/` and its packages are named `folio-trial-…apk`; the ordinary build uses `app-android/build/` and `folio-…apk`.

```bash
./gradlew -Pfolio.trial=true :app-android:assembleDebug :app-android:testDebugUnitTest :app-android:lintDebug
"$ANDROID_HOME/platform-tools/adb" install app-android/build-trial/outputs/apk/debug/folio-trial-debug.apk
```

A debug build is signed with your own Android debug key. Android will not install it over a copy of Folio that was signed with a different key; uninstalling that copy would delete its notes, so export an archive first if you ever need to.

`./gradlew :app-android:assembleRelease` produces an **unsigned** release APK, `app-android/build/outputs/apk/release/folio-release-unsigned.apk`. This repository contains no release signing configuration and no keys.

The instrumented tests drive the app on an emulator or device. Run them only on a test emulator or a device whose data you do not need:

```bash
./gradlew -Pfolio.trial=true :app-android:connectedDebugAndroidTest
```

## Mac

```bash
bash scripts/mac.sh "$HOME/Desktop/Folio build"
```

The script builds the desktop library, makes a trimmed Java runtime from your JDK with `jlink`, builds the SwiftUI app with `swift build`, and puts `Folio Preview.app`, a ZIP of it and its SHA-256 into the folder you name. The folder must not exist yet. It takes one or two minutes.

The app is signed ad hoc for the Mac that built it and is not notarized. It is built for your Mac's processor only; no universal binary is made. Its identifier is `studio.folio.mac.preview` and its library is `~/Library/Application Support/Folio Preview`.

To try it on a throwaway library with the sample notes:

```bash
"$HOME/Desktop/Folio build/Folio Preview.app/Contents/MacOS/Folio" --sample --profile "$(mktemp -d)"
```

The Swift tests run against the library the script builds:

```bash
bash scripts/mac.sh --library-only        # prints "Library: <folder>"
FOLIO_LIBRARY_HOME="<folder>" swift test --package-path app-mac
```

`app-desktop` also contains an older Mac app written with Java Swing (`scripts/package.sh` packages it as `Folio.app`). Folio Preview replaces it and is the one to use. The desktop module stays because Folio Preview runs its library code as a helper process.

## When something fails

| What you see | Likely cause |
|---|---|
| `SDK location not found` | `ANDROID_HOME` is not set, or there is no `local.properties` with `sdk.dir` |
| `Failed to install the following Android SDK packages` | Platform 36 or build tools 35.0.0 are missing. Install them with `sdkmanager` |
| `Unsupported class file major version` or Kotlin daemon errors | Gradle is running on a JDK other than 21 |
| `swiftc: command not found` | Install Xcode or run `xcode-select --install` |
| `already holds a build` from `scripts/mac.sh` | Choose a folder that does not exist yet |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | A Folio signed with another key is installed. See the note under Android |
