import Foundation
import Observation

/// The notes on this device, one file each in the shared format, written whole and swapped in so a crash leaves the previous note.
@Observable final class Library {
    let folder: URL
    private(set) var notes: [Doc] = []
    private(set) var problem: String?
    /// Moves on with every change to a note, so an open note can take in what a tool or a file changed.
    private(set) var stamp = 0

    /// False while the notes are still being read, after the app has already come up.
    private(set) var ready = false
    /// [later]: the notes are read beside the screen, so a large library never keeps the app from opening.
    init(folder: URL? = nil, later: Bool = false) {
        let base = folder ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Library", isDirectory: true)
        self.folder = base
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        if later { DispatchQueue.global(qos: .userInitiated).async { let r = Library.read(base); DispatchQueue.main.async { self.take(r) } } } else { take(Library.read(base)) }
    }
    /// Written whole, and unreadable while the device is locked.
    static let safely: Data.WritingOptions = [.atomic, .completeFileProtectionUnlessOpen]
    func url(_ id: String) -> URL { folder.appendingPathComponent(id).appendingPathExtension("json") }

    func reload() { take(Library.read(folder)) }
    private typealias Read = (docs: [Doc], unreadable: Int)
    private static func read(_ folder: URL) -> Read {
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey, .fileProtectionKey])) ?? []
        var out: [(Doc, Date)] = []; var unreadable = 0
        for f in files { autoreleasepool {
            // Notes from an earlier version get the protection new ones are written with.
            if (try? f.resourceValues(forKeys: [.fileProtectionKey]).fileProtection) != .completeUnlessOpen { try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUnlessOpen], ofItemAtPath: f.path) }
            guard f.pathExtension == "json" else { return }
            if let d = try? Data(contentsOf: f), let doc = try? Doc.read(d) {
                out.append((doc, (try? f.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast))
            } else { unreadable += 1 } } }
        return (out.sorted { $0.1 > $1.1 }.map(\.0), unreadable)
    }
    /// What is newer here than on the device stays: a change still to be written, and anything made while the notes were being read.
    private func take(_ r: Read) {
        let newer = notes.filter { !ready || unsaved.contains($0.id) || writing.contains($0.id) }, ids = Set(newer.map(\.id))
        notes = newer + r.docs.filter { !ids.contains($0.id) }; ready = true; stamp += 1
        problem = r.unreadable > 0 ? "\(r.unreadable) file\(r.unreadable == 1 ? "" : "s") could not be read and \(r.unreadable == 1 ? "was" : "were") left as \(r.unreadable == 1 ? "it was" : "they were")." : nil
    }
    var shown: [Doc] { notes.filter { !$0.deleted } }
    var deletedNotes: [Doc] { notes.filter { $0.deleted } }
    func note(_ id: String) -> Doc? { notes.first { $0.id == id } }

    /// A change made here. It is given a mark of its own, so the device a note is handed to can say that it has this change.
    private func marked(_ doc: Doc) -> Doc { var d = doc; d.raw["folioEdit"] = .string(UUID().uuidString.lowercased()); return d }
    @discardableResult func edit(_ doc: Doc, hold: Bool = false) -> Bool { save(marked(doc), hold: hold) }
    /// What a person writes: here at once, on the device a moment later, so a long notebook never holds up the pen. What cannot be written is kept and tried again.
    func editSoon(_ doc: Doc) { saveSoon(marked(doc)) }
    /// Notes whose last change is only in memory, because the device would not take it (full, or locked). They stay open to read and edit, and are tried again.
    private(set) var unsaved: Set<String> = []
    /// Notes whose last change is on its way to the device.
    private(set) var writing: Set<String> = []
    /// One at a time and in order: the newest text of a note is always the last one written.
    private let disk = DispatchQueue(label: "studio.folio.notes", qos: .userInitiated)
    private var turn: [String: Int] = [:]
    private var retrying = false
    func retry() { for id in unsaved where !writing.contains(id) { if let d = note(id) { saveSoon(d) } } }
    /// Waits until everything on its way is on the device: for the moment the app is left.
    func finish() { disk.sync {} }
    private func retryLater() { guard !retrying, !unsaved.isEmpty else { return }; retrying = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in guard let self else { return }; retrying = false; retry(); retryLater() } }
    private func place(_ doc: Doc) { if let i = notes.firstIndex(where: { $0.id == doc.id }) { if notes[i] == doc { return }; notes.remove(at: i) }; notes.insert(doc, at: 0); stamp += 1 }
    private func next(_ id: String) -> Int { turn[id, default: 0] += 1; return turn[id]! }
    private func saveSoon(_ doc: Doc) {
        let id = doc.id, n = next(id), file = url(id); place(doc); writing.insert(id)
        disk.async { [weak self] in let ok = (try? doc.data().write(to: file, options: Library.safely)) != nil
            DispatchQueue.main.async { [weak self] in guard let self, turn[id] == n else { return }; writing.remove(id); if ok { written(id) } else { unsaved.insert(id); retryLater() } } }
    }
    private var saveProblem = false
    private func written(_ id: String) { unsaved.remove(id); if saveProblem { saveProblem = false; problem = nil } }
    /// Written before this returns. [hold] is for what a person wrote: if it cannot be written to the device it is kept here, never dropped.
    @discardableResult func save(_ doc: Doc, hold: Bool = false) -> Bool {
        let file = url(doc.id); var failure: Error?
        disk.sync { do { try doc.data().write(to: file, options: Self.safely) } catch { failure = error } }
        guard let failure else { _ = next(doc.id); writing.remove(doc.id); written(doc.id); place(doc); return true }
        if hold { _ = next(doc.id); writing.remove(doc.id); unsaved.insert(doc.id); place(doc); retryLater() } else { saveProblem = true; problem = "Could not save “\(doc.title)”: \(failure.localizedDescription)" }
        return false
    }
    func create(_ kind: Kind) -> Doc { let d = Doc.new(kind, title: kind == .draft ? "Untitled draft" : "Untitled note"); edit(d); return d }
    /// Into Recently Deleted; nothing is removed from the device here.
    func delete(_ id: String) { if var d = note(id) { d.deleted = true; edit(d) } }
    func restore(_ id: String) { if var d = note(id) { d.deleted = false; edit(d) } }

    /// Every note whose title, text or read handwriting holds all the words asked for.
    func search(_ query: String) -> [Doc] {
        let words = query.lowercased().split(whereSeparator: \.isWhitespace).map(String.init)
        if words.isEmpty { return shown }
        return shown.filter { d in let all = d.words.lowercased(); return words.allSatisfy { all.contains($0) } }
    }
    /// A note brought in from a file in the shared format. One already here is brought up to date only where nothing written here can be lost: it came
    /// by hand-over and was not changed here since, or the file says it has the last change made here. Otherwise the file becomes a copy.
    func bring(file: URL) throws -> Doc {
        // Measured before it is read, so a huge file cannot fill the memory.
        guard let n = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize, n <= 32 * 1024 * 1024 else { throw CocoaError(.fileReadTooLarge) }
        return try bring(Data(contentsOf: file, options: .mappedIfSafe))
    }
    /// The file is older than the note here, which has everything in it.
    struct Older: Error {}
    func bring(_ data: Data) throws -> Doc {
        guard data.count <= 32 * 1024 * 1024 else { throw CocoaError(.fileReadTooLarge) }
        var d = try Doc.read(data); try d.check(); d.deleted = false
        // The id becomes a file name, so only a plain one is taken from a file.
        if d.id.range(of: "^[A-Za-z0-9_-]{1,64}$", options: .regularExpression) == nil { d.raw["id"] = .string(UUID().uuidString.lowercased()) }
        if let here = note(d.id) {
            // A file from before the one this note was last brought up to date from: all it holds is in here already.
            if let at = d.raw["folioBase"]?.string, (here.raw["folioPast"]?.array ?? []).contains(where: { $0.string == at }) {
                // Out of Trash the note here comes back, as it is.
                guard here.deleted else { throw Older() }; var back = here; back.deleted = false; guard save(back) else { throw CocoaError(.fileWriteUnknown) }; return back }
            let mine = here.raw["folioEdit"]?.string, got = (d.raw["folioGot"]?.array ?? []).compactMap(\.string)
            if mine.map(got.contains) ?? (here.raw["folioBase"] != nil) { if d.raw["folioBase"] != nil { d.raw["folioEdit"] = nil; guard save(d) else { throw CocoaError(.fileWriteUnknown) }; if handed[d.id] != nil { handed[d.id] = nil }; return d } }
        }
        // A file that is here but could not be read is not written over either.
        if note(d.id) != nil || FileManager.default.fileExists(atPath: url(d.id).path) { d.raw["id"] = .string(UUID().uuidString.lowercased()); d.title += " (copy)"
            // A note of its own: what the original was made from, and which changes of it arrived, say nothing about this one.
            for k in ["folioBase", "folioGot", "folioSent", "folioPast"] { d.raw[k] = nil }; d = marked(d) }
        guard save(d) else { throw CocoaError(.fileWriteUnknown) }
        return d
    }

    // MARK: - Numbers and what was made from them

    private var keptURL: URL { folder.appendingPathComponent("last-correction").appendingPathExtension("kept") }
    /// Every link, brought up to date with what its notes say now. Worked out once for each state of the notes, not for every row that asks.
    var links: [Use] { let at = stamp; if let s = settled, s.at == at { return s.uses }
        let all = shown.flatMap(\.uses), uses = all.isEmpty ? [] : Ripple.settle(all, lastKept, numbers: { self.live($0)?.numbers }, words: { self.live($0)?.text }); settled = (at, uses); return uses }
    @ObservationIgnored private var settled: (at: Int, uses: [Use])?
    private func live(_ id: String) -> Doc? { note(id).flatMap { $0.deleted ? nil : $0 } }
    /// The number the last correction changed, as it was, and the links as they were before it.
    private var lastKept: (anchor: Anchor, before: [Use])? { guard let all = (try? JSON.read(Data(contentsOf: keptURL)))?.array, let o = all.first?.object, let d = o["doc"]?.string, let k = o["key"]?.string, let v = o["value"]?.string else { return nil }
        return (Anchor(doc: d, key: k, value: v), all.flatMap { $0.object?["before"]?.object.map(Doc.init(raw:))?.uses ?? [] }) }
    func flagged(_ d: Doc) -> [Use] { links.filter { $0.review && ($0.from.doc == d.id || $0.doc == d.id) } }
    /// The changes a correction would make, only where the line still reads as Folio left it.
    func review(_ a: Anchor, _ value: String) -> [Change] { reviewed(a, value).changes.sorted { !$0.needsReview && $1.needsReview } }
    /// What such a correction could not work out again, which stays as it is and is named.
    func lost(_ a: Anchor, _ value: String) -> [Use] { reviewed(a, value).lost }
    private func reviewed(_ a: Anchor, _ value: String) -> (changes: [Change], lost: [Use]) { Ripple.all(a, value, links.filter { u in note(u.doc)?.text.rows.contains(u.line) == true }) }
    /// Keeps [chosen]: every note read and checked now, then all saved; if one cannot be, those already written are put back.
    func keep(_ a: Anchor, _ value: String, _ plan: [Change], _ chosen: Set<String>) -> String? {
        guard var src = note(a.doc), let now = Quantities.find(src.numbers, a.key) else { return "That number is no longer on the page. Nothing was changed." }
        if Quantities.twoWays(now, value) { return "“\(value)” can be read two ways. Nothing was changed; write it like 12.50." }
        if !Quantities.same(now.value, value) { guard Quantities.same(now.value, a.value) else { return "That number now reads \(now.value). Nothing was changed; correct it again." }
            guard let t = Quantities.retext(src.numbers, a.key, value) else { return "That number is part of a longer one. Nothing was changed." }; src.numbers = t }
        let uses = links; var docs: [String: Doc] = [a.doc: src]; for u in uses { if docs[u.doc] == nil { docs[u.doc] = note(u.doc) } }
        guard let (texts, after) = Ripple.apply(docs.mapValues(\.text), a, value, plan, chosen, uses) else { return "A linked note changed since you looked. Nothing was applied; look again." }
        var next: [Doc] = []; for (id, d) in docs { var x = d; x.text = texts[id]!; x.uses = after.filter { $0.doc == id }; if x != note(id) { next.append(x) } }
        return write(next, undo: a)
    }
    /// All of [docs] or none. With [undo], how to take them back is written first: a correction that could not be taken back is not made.
    private func write(_ docs: [Doc], undo: Anchor?) -> String? {
        let before = docs.compactMap { note($0.id) }, old = try? Data(contentsOf: keptURL)
        let pairs = zip(before, docs).map { b, d in JSON.object(["before": .object(b.raw), "text": .string(d.text), "numbers": .string(d.numbers), "doc": .string(undo?.doc ?? ""), "key": .string(undo?.key ?? ""), "value": .string(undo?.value ?? "")]) }
        if undo != nil { do { try JSON.array(pairs).data.write(to: keptURL, options: Self.safely) } catch { return "Could not save. Nothing was changed." } }
        var done: [Doc] = []
        for (b, d) in zip(before, docs) { if edit(d) { done.append(b); continue }
            done.forEach { save($0, hold: true) }
            if undo != nil { if let old { try? old.write(to: keptURL, options: Self.safely) } else { try? FileManager.default.removeItem(at: keptURL) } }
            return "Could not save. Nothing was changed." }
        return nil
    }
    var canTakeBack: Bool { FileManager.default.fileExists(atPath: keptURL.path) }
    /// Takes the last correction back in every note that still reads as it left it.
    func takeBack() -> String {
        guard let data = try? Data(contentsOf: keptURL), let all = (try? JSON.read(data))?.array else { return "There is no correction to take back." }
        var missed = 0, next: [Doc] = []
        for p in all { guard let o = p.object, let b = o["before"]?.object.map(Doc.init(raw:)), var d = note(b.id) else { missed += 1; continue }
            // Line by line, so writing made since stays. The line is the one at the same place; only where that has moved, the one other line that reads so.
            let was = b.numbers.rows, now = o["numbers"]?.string?.rows ?? []; var t = d.numbers.rows, back = Set<Int>(); guard was.count == now.count else { missed += 1; continue }
            for (i, (x, y)) in zip(was, now).enumerated() where x != y {
                let same = t.indices.filter { t[$0] == y && !back.contains($0) }
                if let k = same.contains(i) ? i : same.count == 1 ? same[0] : nil { t[k] = x; back.insert(k) } else { missed += 1 } }
            d.numbers = t.joined(separator: "\n");
            // A link whose line was edited since keeps what it says now; only one that can go back does.
            let old = b.uses.filter { u in d.text.rows.contains(u.line) }; d.uses = old + d.uses.filter { u in !old.contains { $0.id == u.id } }; next.append(d) }
        if write(next, undo: nil) != nil { return "Could not save. Nothing was taken back; try again." }
        try? FileManager.default.removeItem(at: keptURL); return missed == 0 ? "Taken back." : "Taken back, except \(missed) line\(missed == 1 ? "" : "s") written over since."
    }
    /// The first written plan (“15 copies at ₹8 each”) worked out on a line of its own, linked to both its numbers.
    func workOutTotal(_ id: String) -> String {
        guard var d = note(id) else { return "This note is no longer here." }; let qs = Quantities.of(d.numbers)
        guard let (i, t) = d.numbers.rows.enumerated().compactMap({ i, l in Total.find(l).map { (i, $0) } }).first, let place = Total.places(d.numbers.rows[i]), let q = qs.first(where: { $0.line == i && $0.start == place.0 && $0.value == t.quantity }) else {
            return d.numbers.rows.compactMap(Total.unclear).first.map { "“\($0)” can be read two ways, so no total is worked out. Write it like 12.50 or 1,250." } ?? "No line here says how many at what price, like “15 copies at ₹8 each”." }
        if d.text.rows.contains(t.line) { return "This total is already worked out in the note." }
        var made = [Use(from: Anchor(doc: id, key: q.key, value: q.value), doc: id, line: t.line, field: t.field, how: "PRODUCT", label: "Total", factor: t.price, currency: t.currency)]
        if let p = qs.first(where: { $0.line == i && $0.start == place.1 && $0.value == t.price }) { made.append(Use(from: Anchor(doc: id, key: p.key, value: p.value), doc: id, line: t.line, field: t.field, how: "PRODUCT", label: "Total", factor: t.quantity, currency: t.currency, price: true)) }
        d.text = d.text.trimmingEnd(" \n") + (d.text.trimmed.isEmpty ? "" : "\n") + t.line + "\n"; d.uses += made; return edit(d) ? t.line : "Could not save. Nothing was added."
    }
    func keepChecklist(_ id: String, _ rows: [Todo]) -> String {
        guard var d = note(id), !rows.isEmpty else { return "There is nothing new to keep." }; let lines = Checklist.write(rows); let qs = Quantities.of(d.numbers); var made: [Use] = []
        for l in lines.rows { let core = l.dropping(["- [ ] ", "- [x] "]).components(separatedBy: " · ")[0].trimmed.lowercased(); guard core.count >= 4 else { continue }
            let byLine = Dictionary(grouping: qs, by: \.line).values.map { ($0, $0[0].text.trimmed.lowercased()) }; let exact = byLine.filter { $0.1 == core }; let from = exact.isEmpty ? byLine.filter { $0.1.contains(core) || core.contains($0.1) } : exact
            guard from.count == 1 else { continue }; let shown = Quantities.tokens(l), src = from[0].0
            for q in src { let here = shown.indices.filter { Quantities.same(shown[$0].0, q.value) && !Quantities.cut(l, shown[$0].1.upperBound) }, there = src.filter { Quantities.same($0.value, q.value) }
                guard !here.isEmpty, here.count == there.count || there.count == 1 else { continue }; let at = here.count == there.count ? here[there.firstIndex(of: q)!] : here[0]
                made.append(Use(from: Anchor(doc: id, key: q.key, value: q.value), doc: id, line: l, field: l, how: "COPY", label: "Checklist row", at: at)) } }
        d.text = d.text.trimmingEnd(" \n") + (d.text.contains(Checklist.head) ? "\n" : "\n\n\(Checklist.head)\n") + lines + "\n"; d.uses += made; return edit(d) ? "Kept \(rows.count) row\(rows.count == 1 ? "" : "s")." : "Could not save. Nothing was added."
    }

    // MARK: - Catch me up

    private var placesURL: URL { folder.appendingPathComponent("places").appendingPathExtension("kept") }
    private var places: [String: JSON] { get { (try? JSON.read(Data(contentsOf: placesURL)))?.object ?? [:] } set { try? JSON.object(newValue).data.write(to: placesURL, options: Self.safely) } }
    /// On leaving a note: the words to compare with later, set once and then only by Mark reviewed.
    func left(_ d: Doc) { if places[d.id] == nil { reviewed(d) } }
    func reviewed(_ d: Doc) { places[d.id] = .object(["text": .string(d.text), "ink": .number(Double(d.strokeCount)), "marks": .string(d.strokeMarks)]) }
    func leftText(_ id: String) -> String? { places[id].flatMap { $0.string ?? $0.object?["text"]?.string } }
    /// How many strokes the page had then; nil where an earlier version did not keep it.
    func leftInk(_ id: String) -> Int? { places[id]?.object?["ink"]?.whole.map(Int.init) }
    /// What changed in the handwriting since then, mark by mark: one rubbed out and another written leaves the same number of them. Nil where nothing did.
    func inkSaid(_ d: Doc) -> String? {
        guard let ink = leftInk(d.id) else { return nil }
        if ink != d.strokeCount { return "The handwriting changed: \(ink) stroke\(ink == 1 ? "" : "s") then, \(d.strokeCount) now." }
        guard let marks = places[d.id]?.object?["marks"]?.string, marks != d.strokeMarks else { return nil }
        return "The handwriting changed: as many strokes as then, but not the same ones."
    }

    // MARK: - Handing a note over

    private var handedURL: URL { folder.appendingPathComponent("handed").appendingPathExtension("kept") }
    private var handed: [String: JSON] { get { (try? JSON.read(Data(contentsOf: handedURL)))?.object ?? [:] } set { try? JSON.object(newValue).data.write(to: handedURL, options: Self.safely) } }
    /// The note as it goes into a file: with the mark of each change of its own that was handed over before. The other device merges from the last of those it
    /// has, so what it took in once is not taken for new writing, and a line changed here twice is not kept there twice.
    func handing(_ id: String) -> Doc? {
        guard var d = note(id) else { return nil }
        // From before changes were marked, and of no other device's making: without a mark, the same note handed over twice would become two there.
        if d.raw["folioEdit"] == nil, d.raw["folioBase"] == nil { edit(d); d = note(id) ?? d }
        d.raw["folioPast"] = nil; guard let mark = d.raw["folioEdit"]?.string else { d.raw["folioSent"] = nil; return d }
        let sent = ((handed[id]?.array ?? []).compactMap(\.string).filter { $0 != mark } + [mark]).suffix(20).map { JSON.string($0) }
        handed[id] = .array(sent); d.raw["folioSent"] = .array(sent); return d
    }
}
