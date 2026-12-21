import Foundation
import Observation

/// The notes on this device, one file each in the shared format, written whole and swapped in so a crash leaves the previous note.
@Observable final class Library {
    let folder: URL
    private(set) var notes: [Doc] = []
    private(set) var problem: String?

    init(folder: URL? = nil) {
        let base = folder ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Library", isDirectory: true)
        self.folder = base
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        reload()
    }
    func url(_ id: String) -> URL { folder.appendingPathComponent(id).appendingPathExtension("json") }

    func reload() {
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        var out: [(Doc, Date)] = []; var unreadable = 0
        for f in files where f.pathExtension == "json" {
            if let d = try? Data(contentsOf: f), let doc = try? Doc.read(d) {
                out.append((doc, (try? f.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast))
            } else { unreadable += 1 }
        }
        notes = out.sorted { $0.1 > $1.1 }.map(\.0)
        problem = unreadable > 0 ? "\(unreadable) file\(unreadable == 1 ? "" : "s") could not be read and \(unreadable == 1 ? "was" : "were") left as \(unreadable == 1 ? "it was" : "they were")." : nil
    }
    var shown: [Doc] { notes.filter { !$0.deleted } }
    var deletedNotes: [Doc] { notes.filter { $0.deleted } }
    func note(_ id: String) -> Doc? { notes.first { $0.id == id } }

    @discardableResult func save(_ doc: Doc) -> Bool {
        do { try doc.data().write(to: url(doc.id), options: [.atomic])
            if let i = notes.firstIndex(where: { $0.id == doc.id }) { notes.remove(at: i) }
            notes.insert(doc, at: 0); return true
        } catch { problem = "Could not save “\(doc.title)”: \(error.localizedDescription)"; return false }
    }
    func create(_ kind: Kind) -> Doc { let d = Doc.new(kind, title: kind == .draft ? "Untitled draft" : "Untitled note"); save(d); return d }
    /// Into Recently Deleted; nothing is removed from the device here.
    func delete(_ id: String) { if var d = note(id) { d.deleted = true; save(d) } }
    func restore(_ id: String) { if var d = note(id) { d.deleted = false; save(d) } }

    /// Every note whose title, text or read handwriting holds all the words asked for.
    func search(_ query: String) -> [Doc] {
        let words = query.lowercased().split(whereSeparator: \.isWhitespace).map(String.init)
        if words.isEmpty { return shown }
        return shown.filter { d in let all = d.words.lowercased(); return words.allSatisfy { all.contains($0) } }
    }
    /// A note brought in from a file in the shared format. One with the same id is kept as a copy, never overwritten.
    func bring(_ data: Data) throws -> Doc {
        var d = try Doc.read(data)
        if note(d.id) != nil { d.raw["id"] = .string(UUID().uuidString.lowercased()); d.title += " (copy)" }
        guard save(d) else { throw CocoaError(.fileWriteUnknown) }
        return d
    }
}
