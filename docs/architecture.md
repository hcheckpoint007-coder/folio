# How Folio is built

Folio is one Kotlin library, `core`, used by three apps. Everything that touches the library on disk goes through it, so the tablet and the Mac read and write the same format and follow the same rules for merging, privacy and citations.

```mermaid
flowchart LR
    subgraph Android["Android · app-android"]
        ink["InkPage<br/>pen input, live ink, page view"]
        ui["Activity and views<br/>library, editor, PDF, pen controls"]
        aiA["AI connections<br/>your key, Keystore"]
    end
    subgraph Mac["Mac · app-mac (Folio Preview)"]
        swiftui["SwiftUI and AppKit<br/>windows, editor, PDFKit, Vision,<br/>Bonjour advertisement"]
    end
    subgraph Helper["Helper process · app-desktop"]
        helper["Helper.kt<br/>owns the Mac library"]
        link["LocalLink<br/>pairing listener"]
    end
    subgraph Core["core (Kotlin, JVM 17 bytecode)"]
        store["store<br/>SQLite journal, revisions, merge, search, archives, backups"]
        transport["transport<br/>pairing, TLS sync, coordinator"]
        research["research<br/>citations, portable Markdown, BibTeX"]
        inkc["ink<br/>handwriting index, ink search"]
        assistant["assistant<br/>providers, scope and quote checks"]
    end
    ui --> store
    ink --> store
    aiA --> assistant
    swiftui -- "versioned requests over stdin/stdout" --> helper
    helper --> store
    helper --> research
    helper --> assistant
    link --> transport
    transport -- "TLS 1.3, local network" --- transport
    ui --> transport
```

## The library

- **One writer.** A library is an SQLite database (WAL, `synchronous=FULL`) plus a folder of attachments. On Android the app opens it in-process. On the Mac, Folio Preview starts a small Java process (the *helper*, built from `app-desktop`) that owns the library; the SwiftUI app talks to it over standard input and output with a versioned protocol. There is no socket between them.
- **Revisions, not overwrites.** Every save appends an immutable revision with its parents. Current heads, the search index and page metadata are updated in the same transaction. Two heads for one note means a conflict that the person resolves.
- **Privacy is a rule over history.** A project marked to stay on one device is filtered when sending and refused when receiving (`store/ProjectPrivacy.kt`).
- **Archives** are a single checksummed file with a format version. Import checks the checksum, every identifier and the size limits.

The format is described in [file-format.md](file-format.md).

## Writing on Android

`InkPage` routes touch events: it tracks pointers by id, keeps palm contacts from starting or cancelling a pen stroke, and feeds real stylus samples to AndroidX Ink's low-latency renderer. When the pen lifts, the stroke is saved through the store at once, and the page draws its own copy before the live layer lets go of it. Diagnostics, where present, count events and never record positions or content.

## Reading and citing

A captured passage stores the paper's content hash, page, a printed page label, the region as fractions of the page, the quoted text and some surrounding context. A citation in a draft is a `folio://excerpt/<id>` link to that record, never to a title. If the paper changes or goes missing, the citation says so (`research/Citations.kt`) instead of pointing somewhere else.

## Sync

The Mac listens; the tablet connects. Both run the same code from `core/transport`. See [sync.md](sync.md).

## Optional AI

Requests are built in one place per platform, from what the person explicitly selected, and replies are checked against the passages that were sent (`core/assistant`). No feature depends on a provider.

## Tests

| Where | What | Runs on |
|---|---|---|
| `core/src/test` | Storage, recovery after killed processes and full disks, merging, sync, privacy, citations, exports | Any JVM |
| `app-desktop/src/test` | The helper protocol, PDF rendering and export, the desktop app's editor | JVM; some need a screen or macOS |
| `app-mac/Tests` | Folio Preview against a real helper and library | macOS |
| `app-android/src/test` | Provider and key handling | JVM |
| `app-android/src/androidTest` | Pen input, live ink, pen controls, citations, recovery, accessibility | Emulator or device |
