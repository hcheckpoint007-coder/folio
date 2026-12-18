# Contributing

Thank you for looking. Folio is a small project kept in spare time, so the most useful contributions are careful ones: a clear bug report with steps, a test that fails, or a focused fix.

## Before you start

- **Bugs.** Open an issue with the bug template. For anything to do with the pen, use the pen template: whether ink goes missing depends on details like the tool, palm contact and where the controls were.
- **Security problems.** Do not open an issue. See [SECURITY.md](SECURITY.md).
- **Larger changes.** Open an issue first to describe what you would like to change and why. A change to how notes are stored, merged or synced needs a discussion before code, because it affects every existing library.
- **Never attach real notes, papers, archives, API keys or pairing invitations.** A made-up note that shows the problem is enough.

## Making a change

Build and test as described in [docs/build.md](docs/build.md). Before opening a pull request:

```bash
./gradlew :core:test :app-desktop:test
./gradlew -Pfolio.trial=true :app-android:testDebugUnitTest :app-android:lintDebug
python3 scripts/check-links.py
```

If you changed Android behaviour, run the relevant instrumented tests on an emulator (never on a device with notes you need):

```bash
./gradlew -Pfolio.trial=true :app-android:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=studio.folio.tablet.StylusInputTest
```

What helps a pull request get merged:

- **One change per pull request**, with a description of what someone using Folio will notice.
- **A test** that fails without the change. Bugs in storage, merging, sync or the pen need one.
- **No weakened checks.** Don't loosen an assertion, skip a test or relax dependency locking to make something pass. If a test is wrong, say why in the pull request.
- **Data safety first.** Existing libraries must keep opening. A change to the storage or archive format needs a version bump, a migration and a test that opens the old format.
- **Privacy.** Nothing new may leave the device without an explicit action by the person, and nothing may be logged that contains note text, ink positions or keys.
- **Dependencies.** Avoid new ones. If one is needed, update the lockfiles (`./gradlew dependencies --write-locks`), and add it with its licence to [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [notices/runtime.md](notices/runtime.md).
- **Artwork and fixtures** must be your own or clearly licensed for this use. Test papers and notes are synthetic.

## Licence of contributions

Folio is under the [MIT Licence](LICENSE). By opening a pull request you agree that your contribution is released under the same licence.

## Style

Kotlin follows the official style (`kotlin.code.style=official`). Keep functions small and names plain. Comments explain why something is done, not what the next line does. User-facing text is short, concrete and says what to do next.
