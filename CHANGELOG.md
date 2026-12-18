# Changes

## Unreleased · first public source preview

This is the first time Folio's source is published. It is a preview: it works for its author's own research, it is covered by a large set of automated tests, and it has not yet been checked on physical devices by anyone else.

What it contains:

- **Android app** (`app-android`, Android 10 and later): handwriting with pen, pencil, highlighter, eraser, lasso and ruler; compact pen controls that dock to any edge or fold into one button; notes, drafts and PDFs; passage capture and citations that open the paper at the cited place; search over text and transcribed handwriting, and optional on-device reading of handwriting; revision history with drawn previews; Markdown, portable Markdown, BibTeX and archive export; pairing with a Mac; optional AI with your own key.
- **Mac app, Folio Preview** (`app-mac`, macOS 15 and later): SwiftUI and AppKit, with a Java helper that owns the library. Notes, formatted drafts, PDFs side by side, citations, search, versions, exports and backups; hosts sync for one tablet; optional AI with your own key or a local Ollama server.
- **Shared library** (`core`): storage, revisions and merging, sync, citations and exports, used by both apps.
- **Older desktop app** (`app-desktop`): a Java Swing app for macOS, kept because Folio Preview uses its library code as a helper. It is not the recommended Mac app.

## Known limitations

- **Not verified on physical devices.** Automated and manual checks ran on an Android emulator (API 36) and on one Apple silicon Mac. No physical tablet or stylus result is claimed.
- **Two instrumented tests fail.** Of the 120 Android tests that run on an emulator, two in `InkSettleTest` fail on this preview: one waits for ink to reach the page after a selection and times out, the other compares the screen after a long run of strokes with a full redraw. The causes are understood (state carried between test runs and the timing of the hand-over from the live layer) and the fix is in progress. All JVM and Swift tests pass.
- **No binary downloads.** There is no release-signed Android package and no notarized Mac app. Build from source; see [docs/build.md](docs/build.md).
- **The Mac cannot draw ink.** It shows and selects handwriting from the tablet.
- **One tablet, one Mac.** A Mac pairs with one tablet at a time, on the same local network. No sync over the internet.
- **Android syncs only while Folio is open.**
- **Rare crash when leaving a note at the moment ink is handed over.** On the emulator, closing the screen within about half a second after strokes move from the pen's live layer to the page can make the app close itself, inside AndroidX's renderer. Strokes are saved before this can happen. Work on it is ongoing.
- **No encryption at rest.** Libraries, daily backups and archives rely on the device's own storage encryption. Archives include private notes.
- **Selecting passage text in PDFs needs Android 15.** Earlier Android versions store the region without the words.
- **The Android draft editor shows Markdown.** Headings, emphasis and links appear with their Markdown marks while you edit and in the reading view; the Mac shows them formatted.
- **Phones are untested.** The Android layout adapts to narrow windows, but the app was designed and tested on a tablet-sized screen.
- **Account sign-in for ChatGPT and Gemini** needs client identifiers that are not in this repository. Personal API keys for Claude and Gemini work.
