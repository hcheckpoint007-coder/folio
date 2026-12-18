# Folio

**Write by hand on Android, read papers and continue your draft on Mac.**

Folio is a local-first notebook for research. You annotate and think with a pen on an Android tablet, capture passages from papers with a link back to the exact page, and keep writing the draft on a Mac. There is no account and no server: your library lives on your devices, and the two sync directly over your own network.

![A handwritten graph and calculation on a Folio note on an Android tablet, with the compact pen shelf at the bottom](docs/images/android-handwriting.png)

> **Preview.** Folio is a working preview, not a stable release. There are no downloadable builds yet; you build it from source ([how](#build-it)). Read [what works and what doesn't](#what-works-today) before trusting it with notes you can't lose, and keep backups.

## What you can do with it

- **Write by hand.** Pen, pencil, highlighter, eraser, lasso and ruler, with pressure. Controls dock to any edge or fold into one button, and stay out of the way of the page.
- **Read a paper beside your notes.** Import a PDF, open it next to a note or draft, and select a passage. Folio keeps the quotation, the page and the region on the page.
- **Cite without losing your place.** Insert a passage into a draft as a quote or a citation. Tapping the citation later opens the paper at that passage, and Back returns you to where you were writing.
- **Find handwriting.** Search covers typed text, PDF text, and handwriting you have transcribed. On Android, Folio can also read connected handwriting on the device (English and Telugu) so you can search notes you never transcribed.
- **Keep history.** Every save is a revision. You can preview earlier versions of a page as drawings and restore a whole version, or copy back just the ink you lost.
- **Take the draft anywhere.** Export Markdown, a draft with its sources, BibTeX and CSL JSON, or the whole library as one archive.
- **Ask an AI about a selection, if you want to.** Off until you add your own key. Folio shows exactly what will be sent and sends nothing until you press Send.

![A draft in Folio on Android with the cited paper open beside it and the cited passage highlighted](docs/images/android-source-beside-draft.png)

*Following a citation on Android opens the paper beside the draft, at the cited passage.*

![The same draft in Folio Preview on a Mac, formatted, with the cited paper open in a pane beside it](docs/images/mac-draft-with-source.png)

*The same draft on the Mac.*

## What works today

| | Android | Mac (Folio Preview) |
|---|---|---|
| Runs on | Android 10+ | macOS 15+, Apple silicon |
| Handwriting | Write and edit | View and select |
| Drafts | Markdown | Formatted |
| PDFs, passages, citations | Yes ¹ | Yes |
| Search text and transcribed ink | Yes | Yes |
| Read untranscribed ink | On device, optional | On request |
| History and restore | Drawn previews | Version list |
| Sync | One paired Mac | One paired tablet |
| Optional AI, your own key | Claude, Gemini | Claude, OpenAI, local Ollama |

¹ Selecting passage text needs Android 15; earlier versions keep the region without the words. The Android app is designed for tablets; it adapts to narrow windows, but phones are untested.

**Tested on.** Automated tests run on the JVM (core library and desktop) and on an Android emulator (API 36). The Mac app was built and run on macOS 27 on Apple silicon. **Nothing in this preview has been verified on a physical Android tablet or with a real stylus yet**, including the Galaxy Tab S10 it was designed around.

**Known limits.** One tablet pairs with one Mac. Sync on Android runs while the app is open. Libraries and archives are not encrypted by Folio ([details](PRIVACY.md)). The Mac app is signed only for the Mac it was built on and is not notarized. The full list is in [CHANGELOG.md](CHANGELOG.md#known-limitations).

## Build it

You need JDK 21, the Android SDK (platform 36, build tools 35.0.0) and, for the Mac app, Xcode or its command line tools. Full instructions and troubleshooting are in [docs/build.md](docs/build.md).

```bash
git clone https://github.com/hcheckpoint007-coder/folio.git && cd folio
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk
./gradlew :core:test :app-desktop:test
```

**Android.** Build **Folio Trial** first. It installs beside any other Folio with its own empty library, and pairing is switched off, so it cannot touch other notes.

```bash
./gradlew -Pfolio.trial=true :app-android:assembleDebug
adb install app-android/build-trial/outputs/apk/debug/folio-trial-debug.apk
```

**Mac.** This builds `Folio Preview.app` with its own Java runtime inside. The folder you name must not exist yet.

```bash
bash scripts/mac.sh "$HOME/Desktop/Folio build"
open "$HOME/Desktop/Folio build/Folio Preview.app"
```

## Your first note

Open Folio. There is no sign-in: it opens a blank note, and you can write straight away. Everything is saved as you go.

To see a small piece of research already set up, open the library and choose **Open sample workspace** on Android, or **Settings → Add Samples** on the Mac. It is an original example: a field note with a graph, a two-page paper with two contrary readings, and a short draft that cites both. Remove it like any other project.

![The compact pen panel on Android, showing width presets, four colours, a colour picker and Advanced](docs/images/android-pen-panel.png)

Tap the selected pen again to change its width and colour. Advanced has the test pad, exact width, opacity and pressure. **… → Writing and appearance** has the larger *Comfortable* tool size, dark mode and the pen check, which counts where touches went if a stroke ever goes missing.

## Your data

| | Where it lives | How to back it up |
|---|---|---|
| Android | The app's private storage. Not included in Android cloud backup | **… → Export → Entire library · editable archive**. Folio also keeps the last seven daily copies on the device |
| Mac | `~/Library/Application Support/Folio Preview` | **Settings → Back Up Now**, or **File → Export → Library Archive…** |

Bring an archive back with **… → Library tools → Import Folio archive** on Android, or **File → Import…** on the Mac. On the Mac, **Settings → Restore Copy…** opens one of the daily backups as a separate library in a new folder, leaving the current one alone. An archive is the whole library, private notes included, and it is not encrypted.

## Pairing and sync

The Mac and the tablet sync directly over your local network, with TLS and a certificate the tablet checks. On the Mac open **Settings → Tablet → New Invitation**; on the tablet choose **… → Settings → Pair and sync** and paste it within five minutes. After that, while both apps are open, a change shows on the other device within two seconds in our tests; when one is away, changes wait on the device until it is back. Edits that overlap are kept as separate versions for you to choose between, never silently overwritten. How it works and what it does not do: [docs/sync.md](docs/sync.md).

## Optional AI

AI is off until you set it up, and nothing else depends on it. You bring your own key: Claude or Gemini on Android; Claude, OpenAI or a local Ollama server on the Mac. Before anything is sent you see the selection, the model and the provider. [docs/ai-setup.md](docs/ai-setup.md) has the steps and [PRIVACY.md](PRIVACY.md) says exactly what leaves the device.

## More

- [How Folio is built](docs/architecture.md) and [the library format](docs/file-format.md)
- [Privacy](PRIVACY.md) · [Reporting a security problem](SECURITY.md)
- [Contributing](CONTRIBUTING.md) · [Changes and known limitations](CHANGELOG.md)
- [Third-party software](THIRD_PARTY_NOTICES.md)

## Licence

Folio is released under the [MIT Licence](LICENSE). The libraries it uses keep their own licences, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); in particular, an Android build that includes Google's Play services, sign-in and ML Kit libraries is also subject to Google's terms for them.
