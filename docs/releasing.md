# Releasing

Source is published from `main`. Binaries, when there are any, go to GitHub Releases, never into the repository.

## Before any release

1. Everything below runs on one commit. Note its hash; every result refers to it.
2. `./gradlew :core:test :app-desktop:test` and `./gradlew -Pfolio.trial=true :app-android:assembleDebug :app-android:testDebugUnitTest :app-android:lintDebug` pass on a clean clone.
3. The instrumented Android tests pass on an emulator: `./gradlew -Pfolio.trial=true :app-android:connectedDebugAndroidTest`.
4. A secret scan of the tree and history finds nothing new: `gitleaks git --redact` and `gitleaks dir --redact`.
5. `python3 scripts/check-links.py` passes and the README's screenshots come from this commit's builds.

## Android

- The application id is `studio.folio.tablet`. Every release must be signed with the same key as the previous one, or Android refuses the update and the person would have to uninstall, losing their notes. The key is held by the maintainer outside this repository. Never generate a replacement key for a release.
- Increase `versionCode` in `app-android/build.gradle.kts` above every previously released code.
- Build `:app-android:assembleRelease`, sign it outside the repository with `apksigner`, then check it with `apksigner verify --print-certs` (same certificate as the last release) and `zipalign -c -P 16 4`.
- A build for a store takes `-Pfolio.store=true` and `-Pfolio.report.url=https://…`, the address that receives reports about generated answers. Without the address such a build has no generated answers at all. On the Mac the same is `FOLIO_STORE=1` and `FOLIO_REPORT_URL`.
- Install it over the previous release on a test device with a library, and check that every note opens. Write down how to go back: the previous APK and an archive exported before the update.
- Never publish a debug build as a release.

## Mac

- `scripts/mac.sh` makes an ad hoc signed `Folio Preview.app` for the building Mac. A public download needs a Developer ID signature and notarization, which this repository does not set up. Until then, Mac users build from source.
- The app bundles a Java runtime made with `jlink` from the JDK used to build it. Its licence files are inside the bundle; the runtime's source is the matching Eclipse Temurin release. Check that [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) names that release.
- State the processor architectures the bundle actually contains (`lipo -info`) in the release notes.

## The release

- Tag the tested commit (`vX.Y.Z`) and push only that tag.
- Attach the artifacts with a `SHA256SUMS` file, and write release notes that say what changed, what was tested and on what, how to install, how to roll back, and the known limitations.
- Download the attachments from the published release and check them against `SHA256SUMS`.
