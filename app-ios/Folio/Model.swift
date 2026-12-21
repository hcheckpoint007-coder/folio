import Foundation

/// Any JSON value. A note keeps every field it was given, so a field this app does not know (an excerpt, a frame, a future field) survives a save.
enum JSON: Codable, Equatable {
    case string(String), number(Double), bool(Bool), array([JSON]), object([String: JSON]), null
    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null }
        else if let b = try? c.decode(Bool.self) { self = .bool(b) }
        else if let n = try? c.decode(Double.self) { self = .number(n) }
        else if let s = try? c.decode(String.self) { self = .string(s) }
        else if let a = try? c.decode([JSON].self) { self = .array(a) }
        else { self = .object(try c.decode([String: JSON].self)) }
    }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .string(let s): try c.encode(s)
        case .number(let n): if n == n.rounded(), abs(n) < 9.0e15 { try c.encode(Int64(n)) } else { try c.encode(n) }
        case .bool(let b): try c.encode(b)
        case .array(let a): try c.encode(a)
        case .object(let o): try c.encode(o)
        case .null: try c.encodeNil()
        }
    }
    var string: String? { if case .string(let s) = self { return s }; return nil }
    var number: Double? { if case .number(let n) = self { return n }; return nil }
    var bool: Bool? { if case .bool(let b) = self { return b }; return nil }
    var array: [JSON]? { if case .array(let a) = self { return a }; return nil }
    var object: [String: JSON]? { if case .object(let o) = self { return o }; return nil }
}

/// The shared page: 768 by 1024 units, the same on the tablet, the Mac and here.
enum Page { static let width: Double = 768, height: Double = 1024 }

enum Kind: String { case note = "NOTE", draft = "DRAFT", pdf = "PDF", canvas = "CANVAS" }

/// One point of a stroke, in page units, as the shared format writes it.
struct Sample: Equatable { var x: Double, y: Double, ms: Int64 = 0, pressure: Double? = nil }

/// A stroke in the shared format. [raw] holds the stroke as it was read, so its other fields (outlines, transcript, link) are kept.
struct Stroke: Equatable, Identifiable {
    var raw: [String: JSON]
    var id: String { raw["id"]?.string ?? "" }
    var page: Int { Int(raw["page"]?.number ?? 0) }
    var tool: String { raw["tool"]?.string ?? "PEN" }
    var width: Double { raw["width"]?.number ?? 2 }
    var color: Int64 { Int64(raw["color"]?.number ?? Double(Int32(bitPattern: 0xff202622))) }
    var order: Int64 { Int64(raw["order"]?.number ?? 0) }
    var dx: Double { raw["dx"]?.number ?? 0 }
    var dy: Double { raw["dy"]?.number ?? 0 }
    var scale: Double { raw["scale"]?.number ?? 1 }
    var transcript: String { raw["transcript"]?.string ?? "" }
    var group: String? { raw["group"]?.string }
    /// Printed type set as ink on another device: drawn as filled shapes, never as a pen line, and never changed here.
    var printed: Bool { !(raw["outlines"]?.array ?? []).isEmpty }
    var samples: [Sample] { (raw["samples"]?.array ?? []).compactMap { s in
        guard let o = s.object, let x = o["x"]?.number, let y = o["y"]?.number else { return nil }
        return Sample(x: x * scale + dx, y: y * scale + dy, ms: Int64(o["ms"]?.number ?? 0), pressure: o["pressure"]?.number) } }
    var outlines: [[(Double, Double)]] { (raw["outlines"]?.array ?? []).map { ($0.array ?? []).compactMap { p in
        guard let o = p.object, let x = o["x"]?.number, let y = o["y"]?.number else { return nil }; return (x * scale + dx, y * scale + dy) } } }

    /// A stroke written here, with its moves already applied.
    static func made(id: String = UUID().uuidString.lowercased(), page: Int, tool: String, color: Int64, width: Double, order: Int64, samples: [Sample]) -> Stroke {
        Stroke(raw: ["id": .string(id), "page": .number(Double(page)), "tool": .string(tool), "color": .number(Double(color)), "width": .number(width),
                     "samples": .array(samples.map { s in var o: [String: JSON] = ["x": .number(s.x), "y": .number(s.y), "ms": .number(Double(s.ms))]
                         if let p = s.pressure { o["pressure"] = .number(p) }; return .object(o) }),
                     "outlines": .array([]), "brushVersion": .number(1), "order": .number(Double(order)), "group": .null, "transcript": .string(""), "link": .null,
                     "dx": .number(0), "dy": .number(0), "scale": .number(1)])
    }
}

/// A note in the shared format. Only the fields this app edits are written; everything else is carried through unchanged.
struct Doc: Identifiable, Equatable {
    var raw: [String: JSON]
    var id: String { raw["id"]?.string ?? "" }
    var title: String { get { raw["title"]?.string ?? "Untitled" } set { raw["title"] = .string(newValue) } }
    var kind: Kind { Kind(rawValue: raw["kind"]?.string ?? "NOTE") ?? .note }
    var text: String { get { raw["text"]?.string ?? "" } set { raw["text"] = .string(newValue) } }
    var project: String { raw["project"]?.string ?? "Inbox" }
    var deleted: Bool { get { raw["deleted"]?.bool ?? false } set { raw["deleted"] = .bool(newValue) } }
    var localOnly: Bool { raw["localOnly"]?.bool ?? false }
    var pages: Int { get { max(1, Int(raw["pages"]?.number ?? 1)) } set { raw["pages"] = .number(Double(newValue)) } }
    var strokes: [Stroke] {
        get { (raw["strokes"]?.array ?? []).compactMap { $0.object.map(Stroke.init(raw:)) } }
        set { raw["strokes"] = .array(newValue.map { .object($0.raw) }) }
    }
    /// The words a search can find: the typed text and what was read from the handwriting.
    var words: String { ([title, text] + strokes.map(\.transcript).filter { !$0.isEmpty }).joined(separator: "\n") }

    static func new(_ kind: Kind, title: String = "Untitled", project: String = "Inbox") -> Doc {
        Doc(raw: ["id": .string(UUID().uuidString.lowercased()), "title": .string(title), "kind": .string(kind.rawValue), "text": .string(""), "project": .string(project),
                  "notebook": .string(""), "tags": .array([]), "pinned": .bool(false), "deleted": .bool(false), "localOnly": .bool(false), "pdfHash": .null,
                  "source": .object(["author": .string(""), "date": .string(""), "doi": .string(""), "url": .string(""), "citeKey": .string("")]),
                  "pages": .number(1), "pageText": .array([]), "bookmarks": .array([]), "strokes": .array([]), "excerpts": .array([]), "frames": .array([])])
    }
    static func read(_ data: Data) throws -> Doc {
        guard case .object(let o) = try JSONDecoder().decode(JSON.self, from: data), o["id"]?.string?.isEmpty == false else { throw CocoaError(.fileReadCorruptFile) }
        return Doc(raw: o)
    }
    func data() throws -> Data { let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]; return try e.encode(JSON.object(raw)) }
}
