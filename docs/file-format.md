# Folio 1 data and exchange

## Units and identity

The editable model is defined in [Model.kt](../core/src/main/kotlin/folio/Model.kt). A document has a stable ID, title, kind, project and notebook names, tags, privacy flag, text, page count, bookmarks, optional PDF hash, source metadata, derived page text, excerpts, strokes and free-canvas frames. Normal IDs are random UUIDs. Sample IDs are deterministic. Page numbers in the format are zero-based. Labels are display strings.

Paper width is 768 units. A notebook page is 1024 units high. A PDF uses 768 multiplied by the displayed crop aspect ratio, height over width. Canvas coordinates may be negative. A stroke has an ID, page, ARGB signed integer, tool, width, brush version, order, group, optional link and reviewed transcript. Its ordered samples store x, y and elapsed milliseconds from contact, with nullable pressure, tilt and orientation in Android conventions. Time may repeat. Pressure is clamped to the normalized range. Angles are radians. Predicted samples never enter the batch. Cached polygon loops are filled with nonzero winding. For loop and centerline points use `world = sample * scale + (dx,dy)`. Sort by order and ID. A duplicate gets a new ID. Partial erasure makes independently editable runs. Original inputs remain in the revision journal.

Each excerpt names a source document and exact SHA-256 edition, a physical page index, display label, normalized rectangles, selected words, nearby context, separate comment, evidence role, claim and mark style. Origin is the top left after crop and clockwise rotation, with y increasing downward. Multiply fractions by the displayed width and height. For raw PDF point coordinates, let (x,y) be the displayed point in PDF units and L,B,R,T the crop edges.

| Rotation | Raw point |
|---|---|
| 0° | L+x, T−y |
| 90° | L+y, B+x |
| 180° | R−x, B+y |
| 270° | R−y, T−x |

A Markdown link target can be `folio://doc/<id>`, `folio://excerpt/<id>` or `folio://stroke/<id>`. Relative exported source files are separate from these internal links. A missing source, changed hash or invalid page needs reattachment. Multiple text columns, ligatures and hyphenation can require manual correction.

## SQLite and attachments

A profile contains folio.sqlite, SQLite sidecars, blobs/&lt;sha256&gt;, optional partial/&lt;sha256&gt; and local preferences. Schema 1 introduced settings, journal, edges and heads. Version 2 adds library and words. FTS5 uses unicode61 with combining marks. A token-prefix fallback is tested with the same interface. Filters include project, type, tag, author, after and before. Results are limited to 100. Device identity is generated for each profile and is never imported as a local identity.

A revision ID is the lowercase SHA-256 digest of the exact UTF-8 bytes of a serialized Change, version 1. Payload fields include parent IDs, creator, stamp, operation and document data. A null removed list means a full checkpoint. Delta records name deleted strokes, include changed or added ones, optionally specify the full resulting order, and may reuse text and page text from the first parent. Maximum delta chain length is 63. No clock timestamp resolves a conflict. A tombstone is a revision with deleted set. Trash and history remain recoverable, with no automatic purge.

## Archive grammar

The .folio container is a binary stream, not a ZIP or a SQLite database. Integers are big endian. The header is ASCII FOLIO001 for synchronization and ordinary backups, or FOLIO002 for manual backups with local project policies, followed by a signed 32-bit item count. Each item starts with a one-byte type and 64 ASCII lowercase hexadecimal SHA-256 characters.

| Type | Remaining bytes |
|---|---|
| 1 · attachment | Signed 64-bit full length, signed 64-bit resume offset, then the bytes from that offset through EOF of the attachment. Backups require offset zero. |
| 2 · revision | Signed 32-bit length, then the exact JSON bytes used for the digest. |
| 3 · project policy | FOLIO002 only. Signed 32-bit length and 1–4,096 UTF-8 bytes of the normalized project name. The preceding digest covers these bytes. |

A protected backup contains at least one policy. All project names together occupy at most 8 MiB. The key is the trimmed, lowercased name in Unicode NFC. Import applies policies and journal changes transactionally, including to histories already present. Earlier builds reject protected backups. Current builds still read first-generation archives. Both clients reject project-policy records over sync.

The trailer is the raw 32-byte SHA-256 of all preceding bytes followed by EOF. Checksums detect corruption. They provide no confidentiality or proof of origin. Limits are 100,000 items, 256 MiB per blob, 32 MiB per revision and 1 GiB of declared payload across the archive. There are no input paths, symlinks, compressed entries or executable scripts. Files are staged and verified before journal changes. The importer rejects corrupt, duplicate, unsupported, cyclic or incomplete entries. A failed install can leave an unreferenced valid blob, excluded from exports. Unknown versions must be rejected.

TLS wire generation 2 is separate from the file version. Sync omits any document with local-only history and associated private changes. For a previously shared document, future peer edits are left on that peer and reported as deferred instead of overwriting the private copy. Archives deliberately include all documents and histories. A full restore should use a fresh profile. Importing into an existing profile merges history and may surface conflicts.
