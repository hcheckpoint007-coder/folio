import AppKit

enum NoteKind: String, Codable { case note = "NOTE", draft = "DRAFT", pdf = "PDF", canvas = "CANVAS"
    var symbol: String { switch self { case .note: "note.text"; case .draft: "doc.text"; case .pdf: "doc.richtext"; case .canvas: "scribble.variable" } }
    var name: String { switch self { case .note: "Note"; case .draft: "Draft"; case .pdf: "PDF"; case .canvas: "Canvas" } }
}

enum Tag {
    static let queue = "reading-queue", memory = "project-memory", generated = "generated", archived = "folio-archived"
    static let reserved: Set<String> = [queue, memory, generated, archived]
    static func shown(_ tags: [String]) -> [String] { tags.filter { !reserved.contains($0) && !internalTag($0) } }
    /// Tags Folio keeps for itself: reviewed page text and links between versions of a paper.
    static func internalTag(_ t: String) -> Bool { t.hasPrefix("folio-") || t.hasPrefix("ocr-page-") || t.hasPrefix("folio-version:") || t.hasPrefix("folio-kept:") || t.hasPrefix("folio-sum:") }
}

/// One row of the library. Everything a list needs, without the document.
struct NoteItem: Decodable, Identifiable, Hashable {
    let id: String
    var title: String, kind: NoteKind, project: String, notebook: String, tags: [String]
    var pinned: Bool, deleted: Bool, localOnly: Bool
    /// When an Inbox item arrived; the Inbox is grouped by it. Absent elsewhere.
    var added: Double? = nil
    /// Its first page shows something a prediction still holds back.
    var covered: Bool? = nil
    var stamp: Double, pages: Int, strokes: Int, excerpts: Int
    var snippet: String, author: String, year: String
    var date: Date { Date(timeIntervalSince1970: stamp / 1000) }
    var shownTitle: String { title.trimmingCharacters(in: .whitespaces).isEmpty ? "Untitled" : title }
    var queued: Bool { tags.contains(Tag.queue) }
    var archived: Bool { tags.contains(Tag.archived) }
}

struct LibrarySnapshot: Decodable { let items: [NoteItem]; let conflicts: Int; let protected: [String] }
struct Hello: Decodable { let version: Int; let profile: String; let library: LibrarySnapshot; let sync: SyncStatus }

struct Source: Codable, Equatable { var author = "", date = "", doi = "", url = "", citeKey = ""
    var json: JSON { ["author": .string(author), "date": .string(date), "doi": .string(doi), "url": .string(url), "citeKey": .string(citeKey)] }
}

/// Fractions of the displayed page, origin at the top left, shared with Android.
struct PageRect: Codable, Equatable {
    var left, top, right, bottom: Double
    func rect(in size: CGSize) -> CGRect { CGRect(x: left * size.width, y: top * size.height, width: (right - left) * size.width, height: (bottom - top) * size.height) }
    var json: JSON { ["left": .double(left), "top": .double(top), "right": .double(right), "bottom": .double(bottom)] }
}

struct Passage: Decodable, Identifiable, Equatable {
    let id: String
    var page: Int, label: String, rects: [PageRect], quote: String, comment: String, role: String, claim: String, style: String, resolved: Bool
}
struct InkFrame: Codable, Equatable { var name: String; var x, y, width, height: Double
    var json: JSON { ["name": .string(name), "x": .double(x), "y": .double(y), "width": .double(width), "height": .double(height)] }
}
struct Transcript: Decodable, Equatable { let stroke: String; let page: Int; let text: String }

/// An open document as its owner sent it. `token` names this exact version for the next save.
struct NoteDocument: Decodable, Identifiable {
    let id: String
    var token: String, sent: String?
    /// True while the library keeps two versions of this note for the user to choose between.
    var conflict: Bool?
    var title: String, kind: NoteKind, project: String, notebook: String, tags: [String]
    var pinned: Bool, deleted: Bool, localOnly: Bool, protected: Bool
    /// True for a note that was kept on this Mac before and is not now. Its history keeps it from syncing; a copy of it syncs.
    var staysHere: Bool?
    var stamp: Double, pages: Int, strokes: Int, excerpts: Int, snippet: String, author: String, year: String
    var text: String, pdf: String?, source: Source, bookmarks: [Int]
    var passages: [Passage], frames: [InkFrame], inkPages: [Int], transcripts: [Transcript]
    var item: NoteItem {
        NoteItem(id: id, title: title, kind: kind, project: project, notebook: notebook, tags: tags, pinned: pinned, deleted: deleted,
                 localOnly: localOnly, stamp: stamp, pages: pages, strokes: strokes, excerpts: excerpts, snippet: snippet, author: author, year: year)
    }
    var pdfURL: URL? { pdf.map { URL(fileURLWithPath: $0) } }
    var hasInk: Bool { strokes > 0 }
}

struct SearchHits: Decodable { let hits: [Hit]
    struct Hit: Decodable, Equatable { let id, title, snippet: String; let page: Int?; let kind: NoteKind; let project: String
        /// For a PDF page: "embedded" (the file's own text), "reviewed" (a transcript the person saved) "machine" (read by this Mac) or "ink" (handwriting read by this Mac).
        var source: String? = nil
        var stroke: String? = nil, strokes: [String]? = nil, rects: [PageRect]? = nil
        var destination: Destination? { page.map { Destination(id: id, title: title, kind: kind, page: $0, excerpt: nil, stroke: stroke, strokes: strokes, rects: rects) } }
        var shownSnippet: String { source == "machine" ? "Read by this Mac: " + snippet : source == "reviewed" ? "Reviewed text: " + snippet : source == "ink" ? "Handwriting read by this Mac: " + snippet : snippet } }
}
struct Version: Decodable, Identifiable { let revision: String; let stamp: Double; let device, title, snippet, text: String; let words, strokes: Int; let trashed: Bool
    var id: String { revision }
    var date: Date { Date(timeIntervalSince1970: stamp / 1000) }
}
struct Versions: Decodable { let versions: [Version] }
struct Conflicts: Decodable { let items: [Conflict] }
struct Conflict: Decodable, Identifiable { let id, title: String; let versions: [Version] }
struct Links: Decodable {
    struct Out: Decodable, Identifiable { let label, uri, type: String; let resolved: Bool; let id_: String?; let title: String?; let page: Int?; let pageLabel, quote, role: String?
        var id: String { uri }
        enum CodingKeys: String, CodingKey { case label, uri, type, resolved, id_ = "id", title, page, pageLabel, quote, role }
    }
    struct Back: Decodable, Identifiable { let id, title: String; let count: Int; let label: String }
    struct Answer: Decodable, Identifiable { let id, title, uri: String }
    let out: [Out], back: [Back], answers: [Answer]
}
struct Destination: Decodable { let id, title: String; let kind: NoteKind; let page: Int?; let excerpt, stroke: String?
    /// All the ink a search found, and where a scanned page holds the words. Shown briefly, never saved.
    var strokes: [String]? = nil, rects: [PageRect]? = nil }
struct Anchor: Decodable { let quote, context: String; let rects: [PageRect] }
struct Matches: Decodable { struct Match: Decodable { let page: Int; let rects: [PageRect] }; let matches: [Match] }
struct TextAnswer: Decodable { let text: String; let missing: Int? }
struct Choices: Decodable { struct Choice: Decodable, Identifiable { let excerpt, title, label, quote: String; let score: Int; var id: String { excerpt } }; let items: [Choice] }
/// The tablet link as the library process reports it. Times are milliseconds since 1970, 0 for never. Fields after
/// `addresses` are absent from an older library process.
struct SyncStatus: Decodable, Equatable {
    var status: String; var paired, listening: Bool; var invitation, fingerprint: String?; var addresses: [String]
    var state: String? = nil, label: String? = nil
    /// What stops everything from arriving, and what to do about it.
    var problem: String? = nil
    var pending: Int? = nil, conflicts: Int? = nil, port: Int? = nil
    var confirmed: Double? = nil, received: Double? = nil
    var watching: Bool? = nil, paused: Bool? = nil
    var upgradeBackup: String? = nil
    /// One row per paired device: a label, its own receipt and backlog. Never a credential.
    var devices: [Device]? = nil
    struct Device: Decodable, Equatable, Identifiable { var id: String; var name: String; var since: Double?; var pending: Int; var confirmed: Double? }

    enum Link: String { case off = "OFF", saved = "SAVED", waiting = "WAITING", syncing = "SYNCING", synced = "SYNCED", conflict = "CONFLICT", paused = "PAUSED", denied = "DENIED" }
    var link: Link { state.flatMap(Link.init(rawValue:)) ?? (paired ? .waiting : .off) }
    /// Shown in the toolbar only once there is or was a tablet.
    var showsInToolbar: Bool { paired || (link != .off && link != .saved) }
    /// The local network is told about this Mac only while it really listens for its tablet.
    var advertises: Bool { listening && !(paused ?? false) && (port ?? 0) > 0 }
    var symbol: String {
        switch link {
        case .synced: "checkmark.circle"
        case .syncing: "arrow.triangle.2.circlepath"
        case .waiting: "clock"
        case .paused: "pause.circle"
        case .conflict, .denied: "exclamationmark.triangle"
        case .off, .saved: "circle.slash"
        }
    }
    var text: String { label ?? status }
    static func date(_ ms: Double?) -> Date? { guard let ms, ms > 0 else { return nil }; return Date(timeIntervalSince1970: ms / 1000) }
}
struct HandwritingLines: Decodable { let images: [String]; let whole: String; let suggestions: [String]; let text: String }

/// Vector ink for one page, in page units.
struct InkPage: Decodable {
    struct Stroke: Decodable { let id, tool: String; let color: Int32; let width: Double; let loops: [Int]?; let points: String; let link, transcript: String? }
    let x, y, width, height: Double
    let strokes: [Stroke]
    var bounds: CGRect { CGRect(x: x, y: y, width: width, height: height) }
}
struct InkFigure: Decodable { let id, title: String; let page: Int; let x, y, width, height: Double; let strokes: [InkPage.Stroke]
    var bounds: CGRect { CGRect(x: x, y: y, width: width, height: height) }
}

/// A stroke ready to draw: the same filled contour Android saved, never a bitmap.
struct InkShape {
    let id: String, path: CGPath, color: NSColor, filled: Bool, width: CGFloat, highlighter: Bool, link: String?, transcript: String?, box: CGRect
    init?(_ s: InkPage.Stroke) {
        guard let data = Data(base64Encoded: s.points), data.count >= 8 else { return nil }
        let values = data.withUnsafeBytes { raw in (0..<raw.count / 4).map { CGFloat(Float(bitPattern: UInt32(littleEndian: raw.loadUnaligned(fromByteOffset: $0 * 4, as: UInt32.self)))) } }
        func point(_ i: Int) -> CGPoint { CGPoint(x: values[i * 2], y: values[i * 2 + 1]) }
        let path = CGMutablePath()
        var fills = true
        if let loops = s.loops {
            var at = 0
            for count in loops where at + count <= values.count / 2 {
                path.addLines(between: (at..<at + count).map(point)); path.closeSubpath(); at += count
            }
        } else if values.count == 2 {
            let r = s.width / 2, p = point(0)
            path.addEllipse(in: CGRect(x: p.x - r, y: p.y - r, width: r * 2, height: r * 2))
        } else {
            path.addLines(between: (0..<values.count / 2).map(point)); fills = false
        }
        let argb = UInt32(bitPattern: s.color)
        func c(_ shift: UInt32) -> CGFloat { CGFloat((argb >> shift) & 255) / 255 }
        id = s.id; self.path = path; filled = fills; width = s.width; link = s.link; transcript = s.transcript
        highlighter = s.tool == "HIGHLIGHTER"
        color = NSColor(srgbRed: c(16), green: c(8), blue: c(0), alpha: c(24))
        box = path.boundingBoxOfPath.insetBy(dx: fills ? 0 : -s.width, dy: fills ? 0 : -s.width)
    }
    func draw(in context: CGContext, dark: Bool) {
        let ink = dark && !highlighter ? color.onDarkPaper : (dark ? color.withAlphaComponent(color.alphaComponent * 0.6) : color)
        context.addPath(path)
        if filled { context.setFillColor(ink.cgColor); context.fillPath(using: .winding) }
        else { context.setStrokeColor(ink.cgColor); context.setLineWidth(width); context.setLineCap(.round); context.setLineJoin(.round); context.strokePath() }
    }
}

extension NSColor {
    /// Same rule as the existing app: softer saturation and enough brightness to read on dark paper.
    var onDarkPaper: NSColor {
        guard let c = usingColorSpace(.sRGB) else { return self }
        return NSColor(hue: c.hueComponent, saturation: c.saturationComponent * 0.67, brightness: max(0.88, c.brightnessComponent), alpha: c.alphaComponent)
    }
}

extension NoteDocument { /// A note whose words are a board.
    var isBoard: Bool { tags.contains("folio-space") } }
