import Foundation

/// Any JSON value. A note keeps every field it was given, so a field this app does not know (an excerpt, a frame, a future field) survives a save.
enum JSON: Codable, Equatable {
    case string(String), number(Double), bool(Bool), array([JSON]), object([String: JSON]), null
    /// An array whose items are all the same few numbers, as the points of a stroke are. It reads and writes as that array and takes a small part of the memory.
    case table(Table)
    /// [cells] row by row in the order of [keys]; a cell without a value (null) is not a number.
    struct Table { let keys: [String]; let cells: [Double]; var count: Int { cells.count / keys.count }
        var rows: [JSON] { (0..<count).map { r in .object(Dictionary(uniqueKeysWithValues: keys.enumerated().map { c, k in let v = cells[r * keys.count + c]; return (k, v.isNaN ? .null : .number(v)) })) } } }
    static func == (a: JSON, b: JSON) -> Bool {
        switch (a, b) {
        case (.string(let x), .string(let y)): return x == y
        case (.number(let x), .number(let y)): return x == y
        case (.bool(let x), .bool(let y)): return x == y
        case (.object(let x), .object(let y)): return x == y
        case (.array(let x), .array(let y)): return x == y
        case (.null, .null): return true
        case (.table(let x), .table(let y)) where x.keys == y.keys: return x.cells.count == y.cells.count && zip(x.cells, y.cells).allSatisfy { $0 == $1 || $0.isNaN && $1.isNaN }
        case (.table(let x), .array(let y)): return x.count == y.count && x.rows == y
        case (.array(let x), .table(let y)): return x.count == y.count && x == y.rows
        default: return false
        }
    }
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
        case .table(let t): try c.encode(t.rows)
        case .object(let o): try c.encode(o)
        case .null: try c.encodeNil()
        }
    }

    // MARK: Whole files. A long notebook is hundreds of thousands of numbers, which the general decoder takes seconds and much memory for.

    static func read(_ data: Data) throws -> JSON { try autoreleasepool { try JSON(JSONSerialization.jsonObject(with: data)) } }
    private init(_ v: Any) throws {
        switch v {
        case let n as NSNumber: self = CFGetTypeID(n) == CFBooleanGetTypeID() ? .bool(n.boolValue) : .number(n.doubleValue)
        case let s as String: self = .string(s)
        case let a as [Any]: if let t = JSON.table(a) { self = .table(t) } else { self = .array(try a.map { try JSON($0) }) }
        case let o as [String: Any]: self = .object(try o.mapValues { try JSON($0) })
        case is NSNull: self = .null
        default: throw CocoaError(.fileReadCorruptFile)
        }
    }
    private static func table(_ a: [Any]) -> Table? {
        guard let first = a.first as? [String: Any], !first.isEmpty, first.count <= 8 else { return nil }
        let keys = first.keys.sorted(); var cells: [Double] = []; cells.reserveCapacity(a.count * keys.count)
        for r in a { guard let o = r as? [String: Any], o.count == keys.count else { return nil }
            for k in keys { switch o[k] {
                case let n as NSNumber where CFGetTypeID(n) != CFBooleanGetTypeID(): cells.append(n.doubleValue)
                case is NSNull: cells.append(.nan)
                default: return nil } } }
        return Table(keys: keys, cells: cells)
    }
    /// The value as a file: keys in order, so the same note is always the same bytes.
    var data: Data { var out: [UInt8] = []; write(&out); return Data(out) }
    private func write(_ out: inout [UInt8]) {
        switch self {
        case .string(let s): JSON.quote(s, &out)
        case .number(let n): JSON.digits(n, &out)
        case .bool(let b): out += Array((b ? "true" : "false").utf8)
        case .null: out += Array("null".utf8)
        case .array(let a): out.append(0x5B); for (i, x) in a.enumerated() { if i > 0 { out.append(0x2C) }; x.write(&out) }; out.append(0x5D)
        case .object(let o): out.append(0x7B); for (i, k) in o.keys.sorted().enumerated() { if i > 0 { out.append(0x2C) }; JSON.quote(k, &out); out.append(0x3A); o[k]!.write(&out) }; out.append(0x7D)
        case .table(let t): let names = t.keys.map { k -> [UInt8] in var n: [UInt8] = []; JSON.quote(k, &n); n.append(0x3A); return n }, w = t.keys.count
            out.append(0x5B)
            for r in 0..<t.count { out += r > 0 ? [0x2C, 0x7B] : [0x7B]
                for c in 0..<w { if c > 0 { out.append(0x2C) }; out += names[c]; let v = t.cells[r * w + c]; if v.isNaN { out += Array("null".utf8) } else { JSON.digits(v, &out) } }
                out.append(0x7D) }
            out.append(0x5D)
        }
    }
    /// JSON has no word for a number without end; 0 keeps the note readable where refusing it would keep it from ever being saved.
    private static func digits(_ n: Double, _ out: inout [UInt8]) { if n == n.rounded(), abs(n) < 9.0e15 { out.append(contentsOf: String(Int64(n)).utf8) } else { out.append(contentsOf: (n.isFinite ? "\(n)" : "0").utf8) } }
    private static func quote(_ s: String, _ out: inout [UInt8]) {
        out.append(0x22)
        for b in s.utf8 { switch b { case 0x22: out += [0x5C, 0x22]; case 0x5C: out += [0x5C, 0x5C]; case 0x0A: out += [0x5C, 0x6E]; case 0x0D: out += [0x5C, 0x72]; case 0x09: out += [0x5C, 0x74]
            case 0..<0x20: out += Array(String(format: "\\u%04x", b).utf8); default: out.append(b) } }
        out.append(0x22)
    }

    var string: String? { if case .string(let s) = self { return s }; return nil }
    /// A whole number small enough to count with. Any other number in a file is not one: turning 1e300 into an Int would stop the app.
    var whole: Int64? { number.flatMap { $0.isFinite && abs($0) < 9.0e15 ? Int64($0) : nil } }
    var number: Double? { if case .number(let n) = self { return n }; return nil }
    var bool: Bool? { if case .bool(let b) = self { return b }; return nil }
    var array: [JSON]? { if case .array(let a) = self { return a }; if case .table(let t) = self { return t.rows }; return nil }
    /// How many items an array has, without making them.
    var count: Int { if case .array(let a) = self { return a.count }; if case .table(let t) = self { return t.count }; return 0 }
    var object: [String: JSON]? { if case .object(let o) = self { return o }; return nil }
}

/// The shared page: 768 by 1024 units, the same on the tablet, the Mac and here.
enum Page { static let most = 100_000, far = 1.0e6; static let width: Double = 768, height: Double = 1024 }

enum Kind: String { case note = "NOTE", draft = "DRAFT", pdf = "PDF", canvas = "CANVAS" }

/// One point of a stroke, in page units, as the shared format writes it.
struct Sample: Equatable { var x: Double, y: Double, ms: Int64 = 0, pressure: Double? = nil }

/// A stroke in the shared format. [raw] holds the stroke as it was read, so its other fields (outlines, transcript, link) are kept.
struct Stroke: Equatable, Identifiable {
    var raw: [String: JSON]
    var id: String { raw["id"]?.string ?? "" }
    var page: Int { min(max(0, Int(raw["page"]?.whole ?? 0)), Page.most - 1) }
    var tool: String { raw["tool"]?.string ?? "PEN" }
    var width: Double { raw["width"]?.number ?? 2 }
    var color: Int64 { raw["color"]?.whole ?? Int64(Int32(bitPattern: 0xff202622)) }
    var order: Int64 { raw["order"]?.whole ?? 0 }
    var dx: Double { raw["dx"]?.number ?? 0 }
    var dy: Double { raw["dy"]?.number ?? 0 }
    var scale: Double { raw["scale"]?.number ?? 1 }
    var transcript: String { raw["transcript"]?.string ?? "" }
    var group: String? { raw["group"]?.string }
    /// Printed type set as ink on another device: drawn as filled shapes, never as a pen line, and never changed here.
    var printed: Bool { (raw["outlines"]?.count ?? 0) > 0 }
    var samples: [Sample] {
        let k = scale, l = dx, t = dy
        func sample(_ x: Double?, _ y: Double?, _ ms: Double?, _ pressure: Double?) -> Sample? {
            guard let x, let y else { return nil }; let at = (x * k + l, y * k + t); guard abs(at.0) <= Page.far, abs(at.1) <= Page.far else { return nil }
            return Sample(x: at.0, y: at.1, ms: min(max(0, JSON.number(ms ?? 0).whole ?? 0), 86_400_000), pressure: pressure)
        }
        if case .table(let t)? = raw["samples"] { let w = t.keys.count, at = ["x", "y", "ms", "pressure"].map { t.keys.firstIndex(of: $0) }
            return (0..<t.count).compactMap { r in func cell(_ i: Int) -> Double? { at[i].map { t.cells[r * w + $0] }.flatMap { $0.isNaN ? nil : $0 } }; return sample(cell(0), cell(1), cell(2), cell(3)) } }
        return (raw["samples"]?.array ?? []).compactMap { s in guard let o = s.object else { return nil }; return sample(o["x"]?.number, o["y"]?.number, o["ms"]?.number, o["pressure"]?.number) }
    }
    var outlines: [[(Double, Double)]] { (raw["outlines"]?.array ?? []).map { ($0.array ?? []).compactMap { p in
        guard let o = p.object, let x = o["x"]?.number, let y = o["y"]?.number, abs(x * scale + dx) <= Page.far, abs(y * scale + dy) <= Page.far else { return nil }; return (x * scale + dx, y * scale + dy) } } }

    /// A stroke written here, with its moves already applied.
    static func made(id: String = UUID().uuidString.lowercased(), page: Int, tool: String, color: Int64, width: Double, order: Int64, samples: [Sample]) -> Stroke {
        Stroke(raw: ["id": .string(id), "page": .number(Double(page)), "tool": .string(tool), "color": .number(Double(color)), "width": .number(width),
                     "samples": .table(JSON.Table(keys: ["ms", "pressure", "x", "y"], cells: samples.filter { $0.x.isFinite && $0.y.isFinite }.flatMap { [Double($0.ms), $0.pressure ?? .nan, $0.x, $0.y] })),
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
    var pages: Int { get { min(max(1, Int(raw["pages"]?.whole ?? 1)), Page.most) } set { raw["pages"] = .number(Double(newValue)); namePages() } }
    /// Where a note names its pages, each page has a name: another Folio refuses a note whose names and pages differ.
    private mutating func namePages() { guard let n = raw["pageIds"]?.array, !n.isEmpty, n.count != pages else { return }
        raw["pageIds"] = .array(Array(n.prefix(pages)) + (n.count..<max(n.count, pages)).map { _ in .string(UUID().uuidString.lowercased()) }) }
    var strokes: [Stroke] {
        get { (raw["strokes"]?.array ?? []).compactMap { $0.object.map(Stroke.init(raw:)) } }
        set { raw["strokes"] = .array(newValue.map { .object($0.raw) }) }
    }
    var strokeCount: Int { raw["strokes"]?.count ?? 0 }
    /// One short word for which strokes these are, whatever their order: another stroke in the place of one makes it another word.
    var strokeMarks: String { var all: UInt64 = 0; for s in raw["strokes"]?.array ?? [] { var h: UInt64 = 0xcbf2_9ce4_8422_2325; for b in (s.object?["id"]?.string ?? "").utf8 { h = (h ^ UInt64(b)) &* 0x100_0000_01b3 }; all = all &+ h }; return String(all, radix: 36) }
    /// The words a search can find: the typed text and what was read from the handwriting.
    var words: String { ([title, text] + strokes.map(\.transcript).filter { !$0.isEmpty }).joined(separator: "\n") }

    var tags: [String] { get { (raw["tags"]?.array ?? []).compactMap(\.string) } set { raw["tags"] = .array(newValue.map(JSON.string)) } }
    /// What Folio made from a number, on the note that holds it: the shared hidden tags.
    var uses: [Use] {
        get { var seen: [String: Int] = [:], out: [Use] = []; for t in tags where t.hasPrefix("folio-use:") { if var u = try? JSONDecoder().decode(Use.self, from: Data(t.dropFirst(10).utf8)) { u.doc = id; if let i = seen[u.id] { out[i] = u } else { seen[u.id] = out.count; out.append(u) } } }; return out }
        set { if newValue == uses { return }; let e = JSONEncoder(); e.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]; tags = tags.filter { !$0.hasPrefix("folio-use:") || (try? JSONDecoder().decode(Use.self, from: Data($0.dropFirst(10).utf8))) == nil } + newValue.compactMap { try? String(decoding: e.encode($0), as: UTF8.self) }.map { "folio-use:" + $0 } }
    }
    /// The handwriting as it was read, one entry per group in writing order, then the typed text: the words whose numbers can be corrected.
    var readings: [(String, String)] { var order: [String] = [], first: [String: (Int64, String)] = [:]
        for s in strokes { if let g = s.group, !s.transcript.trimmed.isEmpty { if first[g] == nil { first[g] = (s.order, s.transcript.trimmed); order.append(g) } else { first[g]!.0 = min(first[g]!.0, s.order) } } }
        return order.enumerated().sorted { (first[$0.element]!.0, $0.offset) < (first[$1.element]!.0, $1.offset) }.map { ($0.element, first[$0.element]!.1) } }
    var numbers: String { get { (readings.map(\.1) + [text]).joined(separator: "\n") }
        set { let r = readings, l = newValue.rows, n = r.map { $0.1.rows.count }; guard l.count >= n.reduce(0, +) else { return }; var at = 0, back: [String: (String, String)] = [:]
            for (i, x) in r.enumerated() { back[x.0] = (x.1, l[at..<(at + n[i])].joined(separator: "\n")); at += n[i] }
            if back.values.contains(where: { $0.0 != $0.1 }) { strokes = strokes.map { s in guard let g = s.group, let (old, new) = back[g], s.transcript.trimmed == old, old != new else { return s }; var c = s; c.raw["transcript"] = .string(new); return c } }
            text = l[at...].joined(separator: "\n") } }

    static func new(_ kind: Kind, title: String = "Untitled", project: String = "Inbox") -> Doc {
        Doc(raw: ["id": .string(UUID().uuidString.lowercased()), "title": .string(title), "kind": .string(kind.rawValue), "text": .string(""), "project": .string(project),
                  "notebook": .string(""), "tags": .array([]), "pinned": .bool(false), "deleted": .bool(false), "localOnly": .bool(false), "pdfHash": .null,
                  "source": .object(["author": .string(""), "date": .string(""), "doi": .string(""), "url": .string(""), "citeKey": .string("")]),
                  "pages": .number(1), "pageText": .array([]), "bookmarks": .array([]), "strokes": .array([]), "excerpts": .array([]), "frames": .array([])])
    }
    /// The rules a note from a file must meet, the same as on the other devices: a file is made by anyone, so nothing in it is taken on trust.
    func check() throws {
        func ok(_ s: String) -> Bool { s.range(of: "^[A-Za-z0-9._-]{1,160}$", options: .regularExpression) != nil }
        let n = raw["pages"]?.number ?? 1, s = strokes, ink = raw["strokes"]?.count ?? 0
        guard [Kind.note, .draft, .canvas].contains(Kind(rawValue: raw["kind"]?.string ?? "") ?? .pdf), raw["pdfHash"]?.string == nil, n >= 1, n <= Double(Page.most), ink <= 200_000, s.count == ink, Set(s.map(\.id)).count == s.count,
              s.allSatisfy({ x in ok(x.id) && (0..<n).contains(x.raw["page"]?.number ?? 0) && x.width > 0 && x.width <= Page.far && x.scale > 0 && x.scale <= Page.far && x.samples.count == x.raw["samples"]?.count ?? 0 }) else { throw CocoaError(.fileReadCorruptFile) }
    }
    static func read(_ data: Data) throws -> Doc {
        guard case .object(let o) = try JSON.read(data), o["id"]?.string?.isEmpty == false else { throw CocoaError(.fileReadCorruptFile) }
        var d = Doc(raw: o); d.namePages(); return d
    }
    func data() -> Data { JSON.object(raw).data }
}
