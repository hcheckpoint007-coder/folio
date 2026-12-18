# Privacy

Folio has no account, no server of its own, no analytics and no crash reporting. A library stays on the devices you put it on.

Data leaves a device in three cases, and you start each one: syncing with a Mac you paired, sending a question to an AI provider you set up, and installing a handwriting-recognition model. Everything else works offline.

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

The Android app asks for two permissions: internet access and network state. It has no access to your contacts, location, camera, microphone or files beyond those you pick or share into it.

## What crosses the network

### Sync with your Mac

Sync is direct, between one tablet and one Mac on the same local network. There is no relay and no cloud copy.

- Once paired, the Mac listens on TCP port 48528 on all its IPv4 interfaces. It closes connections from addresses outside private ranges. Folio Preview also advertises itself on the local network by Bonjour under a random name (`Folio-` and six characters), not your computer's name.
- The connection is TLS 1.3. The tablet checks the Mac's certificate against the fingerprint it received at pairing. The Mac checks a secret the two exchanged at pairing.
- Pairing starts from an invitation the Mac shows as text (the older desktop app also shows a QR code). It works once and expires after five minutes. Until then it is a password: anyone who sees it can pair in your place.
- The tablet keeps its pairing secret encrypted with a key in the Android Keystore, outside backups. The Mac keeps its side in the Keychain.
- Notes in a project you keep on one device are not sent, and the receiving side refuses them if they arrive.

More detail, including what happens offline and on conflict, is in [docs/sync.md](docs/sync.md).

### AI requests

AI is off until you add a key or sign in, and the rest of Folio does not depend on it.

- A request goes straight from your device to the provider you chose: Anthropic or Google on Android; Anthropic, OpenAI or a local Ollama server on the Mac. It does not pass through any Folio service, because there is none. A local Ollama server is reached only on the Mac itself (127.0.0.1).
- Nothing is sent until you press Send. Before that, the panel shows what will go: your question, the text you selected, a picture of the ink or page area you selected, and any passages you ticked as evidence. Notes in a project kept on one device are blocked.
- What the provider does with a request is governed by your agreement with them, not by Folio.
- Keys and sign-in tokens are stored encrypted with the Android Keystore on Android and in the Keychain in Folio Preview. They are never synced or included in a `.folio` archive. The older desktop app asks for the key each time and does not store it.
- On the Mac, Folio records the time, provider, model and token counts of each request in a local file so you can see usage. It does not record the content.

Setting up a provider is described in [docs/ai-setup.md](docs/ai-setup.md).

### Handwriting recognition on Android

Reading connected handwriting is optional and uses Google's ML Kit on the device. When you choose Install for a language, ML Kit downloads that model from Google. Recognition then runs on the device, and the resulting index never leaves it: it is not synced and not included in archives.

ML Kit is Google's software, under [Google's terms](https://developers.google.com/ml-kit/terms). We have not independently verified what the SDK itself reports to Google. Folio starts it only when you open the handwriting search settings or install or use a model.

### Signing in with a provider account

The Android app contains code for signing in with a ChatGPT or Google account instead of pasting a key. It needs client identifiers that are not part of this repository, so in a build made from this source those buttons explain that setup is required and nothing is contacted.

## What Folio does not do

- No analytics, advertising identifiers, crash reports or usage pings.
- No background uploads. Sync on Android runs while the app is open.
- No logging of note text, ink or keys. The pen diagnostics page counts events and exports only those counts.

## If you find this page is wrong

That is a bug, and possibly a security one. See [SECURITY.md](SECURITY.md).
