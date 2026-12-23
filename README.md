<h1 align="center">Folio</h1>

<p align="center"><b>The notebook that keeps your work consistent.</b><br>
Handwriting, papers and drafts in one place, and when one fact changes, Folio shows you everything it touches.</p>

<p align="center"><img src="docs/images/android-correction-review.png" alt="Correcting 15 to 12 in Folio on an Android tablet: four linked uses are listed, the total goes from ₹120 to ₹96, and the slide waits for review" width="820"></p>

## One change, everywhere it matters

You planned to print 15 copies at ₹8 each. You built a checklist, a total, a flashcard and a slide from it. Then the order drops to 12.

In most apps you now hunt through every note by hand. In Folio you correct the 15 once. Folio lists the four places that used it, recalculates the total from ₹120 to ₹96, updates the checklist, and holds the card and the slide for your review. “Room 15” on the same page stays exactly as you wrote it, because Folio follows what it actually built, not lookalike numbers.

That idea runs through the whole app: **your notes stay connected to where they came from, so they stay right.**

## What Folio does

**Write by hand, like paper.** Pen, pencil, highlighter, eraser, lasso and ruler, with pressure, on an Android tablet or on iPad with Apple Pencil.

<p align="center"><img src="docs/images/android-handwriting.png" alt="A handwritten graph and calculation in Folio on an Android tablet" width="720"></p>

**Read a paper beside your notes.** Select a passage and Folio keeps the quote, the page and the exact region. Cite it in a draft; one tap later opens the paper at that passage.

<p align="center"><img src="docs/images/android-source-beside-draft.png" alt="A draft in Folio with the cited paper open beside it and the passage highlighted" width="720"></p>

**Pick up where you left off.** *Catch me up* tells you where you stopped, the one change that matters since, and the next step. It resumes a proof at the first step that doesn't follow without giving the answer away, reopens the unanswered question in a paper even after pages are reordered, and shows only the open actions from a meeting.

**Turn notes into work.** Ten built-in workflows: organize a notebook, teach me this page, make it look professional, research, turn it into a presentation, check my work, plan for tomorrow's exam, connect to earlier notes, explain with an animation, and a mind map. Long jobs can be paused, redirected (“skip chapter 2”) and resumed, even after the app was closed.

**Find the detail you wrote down.** Ask for “the hotel price before it changed” and Folio finds both quotes, puts them in the order your notes date them and works out the difference. It refuses to compare two different hotels, a deposit, or a price in another currency.

**Continue on the Mac.** The draft and the papers open on the Mac, synced directly from the tablet over your own network.

<p align="center"><img src="docs/images/mac-draft-with-source.png" alt="Folio on the Mac with a draft and its source side by side" width="720"></p>

## Why it is different

- **Works offline, with no account and no subscription.** Everything above runs on your own devices. No AI is needed, and nothing leaves the device unless you choose to.
- **Your library is yours.** A documented format on your own devices, daily backups, and export to Markdown, BibTeX or a full archive.
- **AI when you want it, on your terms.** Sign in with an account you already have and the answer appears beside your page, in type you can edit. Folio never spends money for you; paid routes are always marked.
- **Built to be trusted.** Every change is reviewable and undoable, passages lead back to their source, and practice and experiments never touch your real notes.

## Where it runs

| Android tablet | Mac | iPhone and iPad |
|---|---|---|
| The full app: handwriting, papers, workflows, corrections, Catch me up | Drafts, papers, search, the same workflows and corrections, sync with the tablet | Early: handwriting with Apple Pencil, typed notes, search, corrections, checklists; notes are handed over as files, not synced |

**Status:** working preview, built from source; store releases are in preparation. Tested automatically on an Android emulator, the Mac, and the iPad and iPhone simulators. Testing on physical tablets with a real stylus comes next.

## What comes next

- Store releases on Google Play and the App Store
- Papers and the remaining workflows on iPad
- Automatic sync for iPad and iPhone
- Small on-device models that make the workflows smarter, still with no subscription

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

**iPhone and iPad.** An early notebook app that reads and writes the same note format. Open `app-ios/Folio.xcodeproj` in Xcode and run it on a simulator, or test it from the command line:

```bash
cd app-ios && xcodebuild test -project Folio.xcodeproj -scheme Folio -destination 'platform=iOS Simulator,name=<your simulator>'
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

Bring an archive back with **… → Library tools → Import Folio archive** on Android, or **File → Import…** on the Mac. On Android, **… → Library tools → Bring back a backup** adds what is missing from one of the daily copies, or from copies in a folder you choose, and replaces nothing newer. On the Mac, **Settings → Restore Copy…** opens one of the daily backups as a separate library in a new folder, leaving the current one alone. An archive is the whole library, private notes included, and it is not encrypted.

## Pairing and sync

The Mac and the tablet sync directly over your local network, with TLS and a certificate the tablet checks. On the Mac open **Settings → Tablet → New Invitation**; on the tablet choose **… → Settings → Pair and sync** and paste it within five minutes. After that, while both apps are open, a change shows on the other device within two seconds in our tests; when one is away, changes wait on the device until it is back. Edits that overlap are kept as separate versions for you to choose between, never silently overwritten. How it works and what it does not do: [docs/sync.md](docs/sync.md).

## Optional AI

On a new install Folio contacts no AI service, and nothing else depends on one. If you allow it, the answers appear in Folio. Sign in with your own ChatGPT Plus or Pro plan, or use one OpenRouter account, signed in to with Google, for Claude, Gemini and others. Without any account, Folio finds exact passages in your own papers and notes. You can also bring your own key: Claude or Gemini on Android; Claude, OpenAI or a local Ollama server on the Mac. Before anything is sent you see the selection, the model and the provider. [docs/ai-setup.md](docs/ai-setup.md) has the steps and [PRIVACY.md](PRIVACY.md) says exactly what leaves the device.

## More

- [How Folio is built](docs/architecture.md) and [the library format](docs/file-format.md)
- [Privacy](PRIVACY.md) · [Reporting a security problem](SECURITY.md)
- [Contributing](CONTRIBUTING.md) · [Changes and known limitations](CHANGELOG.md)
- [Third-party software](THIRD_PARTY_NOTICES.md)

## Licence

Folio is released under the [MIT Licence](LICENSE). The libraries it uses keep their own licences, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); in particular, an Android build that includes Google's Play services, sign-in and ML Kit libraries is also subject to Google's terms for them.
