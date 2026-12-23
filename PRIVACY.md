# Privacy

Folio has no account, no server of its own, no analytics and no crash reporting. A library stays on the devices you put it on.

Data leaves a device in four cases, and you start each one: syncing with a device you paired, sending a question to an AI provider you set up, installing a handwriting-recognition model, and keeping extra backups in a folder you choose, if that folder is itself synced or shared. Everything else works offline.

This page describes the code in this repository. Where something has not been checked, it says so.

## What is stored, and where

| | Location | In device backups? |
|---|---|---|
| Android | The app's private storage (`files/library`) | No. Android cloud backup and device-to-device transfer are switched off for the app |
| Mac, Folio Preview | `~/Library/Application Support/Folio Preview` | Yes, if you use Time Machine or similar |
| Mac, older desktop app | `~/Library/Application Support/Folio` | Yes, as above |

A library is an SQLite database plus the PDFs you imported. It holds your notes, ink, transcriptions, excerpts, history, the search index and trash.

**Folio does not encrypt the library.** It relies on the device's own storage encryption: Android's file encryption, and FileVault on a Mac if you have turned it on. Anyone who can read those files can read your notes.

**Backups contain everything.** A `.folio` archive, and the automatic daily copies Folio keeps (the last seven), include notes in projects you marked as kept on one device, the full history and the trash. They are not encrypted. Treat an archive like the notebook itself.

**Extra backups go where you point them.** You can have Folio also copy its daily backup to a folder you choose, after a preview of what will be there. If that folder belongs to a cloud service or a shared drive, the whole library goes there, unencrypted, under that service's terms.

**What you capture is stored like any note.** Text, links, pictures and PDFs you share, paste or drop into Folio are saved in the library once you confirm. A picture is kept as a one-page PDF without its place and camera details. Folio does not open or fetch a link you save.

The Android app uses internet access and network state, a foreground service while a sign-in waits for your browser, and, only if you open a voice note, the microphone after asking you. It has no access to your contacts, location, camera or files beyond those you pick or share into it.

## What crosses the network

### Sync with your Mac

Sync is direct, between tablets and Macs you paired, on the same local network. There is no server and no cloud copy. Each pair of devices has its own secret. If a Mac is paired with several tablets, or a tablet with several Macs, a change passes through it to the others.

- Once paired, the Mac listens on TCP port 48528 on all its IPv4 interfaces. It closes connections from addresses outside private ranges. Folio Preview also advertises itself on the local network by Bonjour under a random name (`Folio-` and six characters), not your computer's name.
- The connection is TLS 1.3. The tablet checks the Mac's certificate against the fingerprint it received at pairing. The Mac checks a secret the two exchanged at pairing.
- Pairing starts from an invitation the Mac shows as text (the older desktop app also shows a QR code). It works once and expires after five minutes. Until then it is a password: anyone who sees it can pair in your place.
- The tablet keeps its pairing secret encrypted with a key in the Android Keystore, outside backups. The Mac keeps its side in the Keychain.
- Notes in a project you keep on one device are not sent, and the receiving side refuses them if they arrive.

More detail, including what happens offline and on conflict, is in [docs/sync.md](docs/sync.md).

### AI requests

**On a new install, Folio contacts no AI service at all:** no questions, no sign-in refreshes, no lists of models, no checks. The setting is *Never contact AI services*. It is tested where connections are opened, not where buttons are drawn, so nothing in the background can get past it. It stays on until you allow contact in words; an account or key you saved earlier is not taken as permission. After an update, Folio may ask you once more. Your saved keys and sign-ins are kept. Disconnecting an account while the setting is on removes it from this device without contacting the provider; to end it there too, use the provider's own page.

Linking handwriting to a source, comparing findings, testing an idea and reviewing a corrected paper are worked out on the device and need no AI. The values you confirm are kept with the passage in your library and sync like any other words you write.

**Answers kept on the device.** An answer is kept on the device it was made on, with the passages it rests on, so that opening it again sends nothing. Folio also keeps a record of requests: time, service, model, size and cost, and no words from your notes. Boards, predictions and a practice record are notes like any other: they sync where the project syncs, you can read and correct them, and deleting one forgets what it holds. A practice record exists only where you asked for one. A file for others to check holds the sections you chose, the numbers that go into them and the names of the sources; their words only if you tick that, and never a note, handwriting, a link or a path. Neither is synced, exported or backed up, and you can clear both in **Limits and record**. What you kept in a note is part of that note. A note that has a kept answer carries a hidden mark with the answer's number, so that it is not added twice.

What follows applies only if you allow Folio to contact a provider.

- **Your ChatGPT plan.** You sign in at openai.com in your own browser and allow Folio to use your plan. OpenAI gives Folio a sign-in for your account on this device, with your account's id and email address, which Folio keeps in the Mac's keychain, or encrypted on the tablet, and nowhere else. Folio also makes a random name for this installation, which the sign-in requires; it says nothing about you or the device. While you sign in, Folio listens for the browser's answer on this device only (127.0.0.1). Questions go straight to OpenAI, which is asked not to store them as API responses.
- **The AI account (OpenRouter).** You sign in at openrouter.ai in your own browser, with Google or another way it offers. Folio never sees your password or your Google account. OpenRouter gives Folio a key to your OpenRouter account, which Folio stores like any other key (below). While you sign in, Folio listens for the browser's answer on this device only (127.0.0.1) and stops when the sign-in ends. Your questions go to OpenRouter, which passes them to the maker of the model you chose. OpenRouter says it does not store prompts and answers unless you turn that on, and its privacy settings decide which companies may receive them. Free models can have looser terms than paid ones.

- A request goes straight from your device to the provider you chose: OpenRouter, Anthropic, OpenAI or Google on Android; OpenRouter, Anthropic, OpenAI or a local Ollama server on the Mac. It does not pass through any Folio service, because there is none. A local Ollama server is reached only on the Mac itself (127.0.0.1).
- Nothing is sent until you press Send. Before that, the panel shows what will go: your question, the text you selected (or the page or whole note you chose), in a follow-up the earlier questions and answers, a picture of the ink or page area you selected, and any passages you ticked as evidence. Notes in a project kept on one device are blocked.
- **Asking all your notes** (Android) first searches on the tablet. Only the matching passages are sent, you can read them before you press Send, and notes in a project kept on one device are never among them.
- **Searching the web** (Android and Mac, with OpenRouter) is part of the same request, so OpenRouter receives everything the panel shows: your question, the passages and any picture, not only the question. OpenRouter runs the search and charges your credit for it. What it passes to its search service is up to OpenRouter.
- **Voice notes** (Android) ask for the microphone when you first use one. Folio uses only speech recognition that Android reports as working on the tablet itself. If there is none, the feature says so and does nothing. No recording is kept, and the text is not sent anywhere unless you ask for meeting notes and press Send.
- **Listening** uses the text-to-speech voice installed on the tablet. Some voices you can install there work over the network; that is your tablet's setting, not Folio's.
- When a flashcard is next due, and questions you keep, are stored on the tablet only. Decks you save are ordinary drafts and sync like them.
- What the provider does with a request is governed by your agreement with them, not by Folio.
- Keys and sign-in tokens are stored encrypted with the Android Keystore on Android and in the Keychain in Folio Preview. They are never synced or included in a `.folio` archive. The older desktop app asks for the key each time and does not store it.
- Each request is listed in **Limits and record** on the device that sent it, on the Mac as on the tablet, without its content. Requests with an unknown price are listed but not counted in the monthly limit.

Setting up a provider is described in [docs/ai-setup.md](docs/ai-setup.md).

### Handwriting recognition on Android

Reading connected handwriting is optional and uses Google's ML Kit on the device. When you choose Install for a language, ML Kit downloads that model from Google. Recognition then runs on the device, and the resulting index never leaves it: it is not synced and not included in archives.

ML Kit is Google's software, under [Google's terms](https://developers.google.com/ml-kit/terms). We have not independently verified what the SDK itself reports to Google. Folio starts it only when you open the handwriting search settings, install or use a model, or turn on scanned page search.

### Reading scanned pages on Android

This is off until you turn it on in Settings ▸ Scanned page search. Folio then reads PDF pages that have no text of their own, using Google's ML Kit on the tablet. This model is part of the app, so nothing is downloaded for it and it works offline. The words it finds are kept in a separate file on the tablet: they are not synced, not included in backups or archives, and not written into your PDFs. **Forget readings** deletes them. What the handwriting section says about ML Kit and Google's terms applies here too.

### Reading scans and handwriting on the Mac

Both are off until you turn them on in Settings. Folio Preview uses Apple's Vision text recognition on the Mac. The readings are kept in a separate file beside the library: they are not synced, not included in backups or archives, and not written into your notes or PDFs. **Forget Readings** deletes them.

### Signing in with a provider account

A sign-in page opens over Folio on Android. It is your browser's page: Folio cannot read it or see a password typed there. While it is open, the Android app runs a short foreground service so that Android does not stop it. It does nothing else and ends with the sign-in, after 11 minutes at most. Android 12 and earlier show a notification meanwhile; Folio does not ask to show any on later versions.

The Android app also contains code for signing in to Gemini with a Google account, and to ChatGPT through an app id of one's own. Both need client identifiers that are not part of this repository. Without them, ChatGPT uses your own plan as described above, and Gemini offers OpenRouter or a key.

## What Folio does not do

- No analytics, advertising identifiers, crash reports or usage pings.
- No background uploads. Sync on Android runs while the app is open.
- No logging of note text, ink or keys. The pen diagnostics page counts events and exports only those counts.

## If you find this page is wrong

That is a bug, and possibly a security one. See [SECURITY.md](SECURITY.md).
