# Sync between the tablet and the Mac

Folio syncs Android tablets with Macs, directly, over the local network. There is no relay, cloud copy or account. This page describes what the code in this repository does.

## Pairing

1. On the Mac, open **Settings → Tablet → New Invitation**. Folio Preview shows the invitation as text with a Copy button.
2. On the tablet, choose **… → Settings → Pair and sync**, paste the invitation (or choose a QR image of it) within five minutes, and check the fingerprint the Mac shows.

The invitation carries the Mac's address, port, a short code and a one-time secret. It works once and expires after five minutes. During pairing the two exchange a new 256-bit secret, which replaces the invitation. Treat the invitation like a password until it expires.

The tablet keeps the Mac's certificate fingerprint and the shared secret, encrypted with a key held in the Android Keystore, in storage that is excluded from backups. The Mac keeps its side in the Keychain.

A Mac can pair with several tablets and a tablet with several Macs. Each pair needs its own invitation and has its own secret and its own record of what has been received, so removing one leaves the others paired. To unpair, use **Forget this Mac** on the tablet and revoke the tablet on the Mac; each side removes its own credential.

Tablets do not connect to each other, nor Macs to each other. A change from one device reaches the others through a device that both are paired with, and only while that device is reachable.

## The connection

- The Mac listens on TCP port 48528 on all its IPv4 interfaces, while an invitation is open and once it is paired. It closes connections from addresses that are not private or loopback.
- Every connection is TLS 1.3. The tablet accepts only the certificate whose fingerprint it saved at pairing. The Mac accepts only a tablet that presents the shared secret.
- Folio Preview advertises itself with Bonjour as `_folio._tcp`, under a random name (`Folio-` and six characters) and with no titles or other details. The tablet looks for it with Android's network service discovery and tries the address it saved first. If the Mac's address changes, discovery finds it again; the credential, not the address, identifies it.
- The protocol has a version (`Folio/3`), and the tablet falls back to the previous one for an older Mac.

## What is exchanged

Each device keeps every edit as an immutable revision. When they connect, each side compares what the other has confirmed and sends only the revisions it is missing, together with any PDFs they need.

After the first exchange the tablet keeps a connection open, and the Mac tells it as soon as something changes, so an edit shows on the other device within two seconds in our tests. The Mac sends a heartbeat every 15 seconds. If a connection fails, the tablet retries with a growing delay, up to five minutes. On Android, sync runs while Folio is open; it does not run in the background.

Not exchanged: notes in a project you keep on one device (the receiving side also refuses them), credentials and keys, the handwriting-recognition index, and device settings such as where the pen controls sit.

## Offline and conflicts

Every edit is written to the device's own database first, with a full sync to disk, before anything is sent. Losing the connection, closing the app or the Mac sleeping loses nothing; the device's status shows how many changes are waiting for the other.

When both sides changed the same note while apart:

- Text merges when each side changed different lines.
- Ink added on both sides is combined.
- Anything else, such as both sides editing the same lines or one side removing ink the other moved, keeps both versions. The note shows a conflict, and you choose which to keep. Your choice is recorded as a new revision, so the history keeps both.

## iPhone and iPad

The iPhone and iPad app does not pair or sync. One note at a time is handed over as a file: **Export → One note · for iPad and iPhone** on the tablet or **File → Export → Note for iPad…** on the Mac, then **Bring in a note…** on the iPad; back with its Share button and an ordinary import. The file names the revision it was made from and the changes that were handed over before, so what comes back is merged from the last state both had, by the same rules as above. The same file brought in twice changes nothing. The iPad replaces its own copy only when it was not changed there, or when the file says its last change was received; otherwise it keeps both. Papers are not handed over.

## What is not done yet

- Sync for iPhone and iPad.
- Sync while Folio is in the background on Android.
- Sync over the internet. There is code for an encrypted relay through a shared folder, but neither app uses it.

## Tests

Going back to Folio Preview 0.8.3 or earlier on a Mac needs one new pairing, because the pairing record changed.

Sync is covered by the JVM tests in `core/src/test/kotlin/folio/sync/` and `folio/transport/`: convergence after concurrent edits, killed processes mid-sync and mid-save, a full disk on either side, repeated and out-of-order delivery, project privacy and a live timing test. An end-to-end run of the Mac's engine against the Android app on an emulator is in `scripts/check-live-sync.sh`; it needs a disposable emulator. Several devices at once are covered by JVM tests and by one run on an emulator paired with two libraries on one Mac. None of this has been repeated between physical devices for this preview.
