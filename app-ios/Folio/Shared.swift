import Foundation

/// A pattern as the shared Kotlin code writes it, over UTF-16 like there, so places in a line mean the same on every device.
struct Pattern {
    let re: NSRegularExpression
    init(_ p: String, ignoreCase: Bool = false) { re = try! NSRegularExpression(pattern: p, options: ignoreCase ? [.caseInsensitive] : []) }
    func all(_ s: String) -> [NSTextCheckingResult] { re.matches(in: s, range: NSRange(location: 0, length: (s as NSString).length)) }
    func first(_ s: String) -> [String]? { all(s).first.map { m in (0..<m.numberOfRanges).map { m.range(at: $0).location == NSNotFound ? "" : (s as NSString).substring(with: m.range(at: $0)) } } }
    func has(_ s: String) -> Bool { !all(s).isEmpty }
    func replace(_ s: String, _ with: String) -> String { re.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length), withTemplate: NSRegularExpression.escapedTemplate(for: with)) }
}
extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var rows: [String] { components(separatedBy: "\n") }
    func dropping(_ prefixes: [String]) -> String { var s = self; for p in prefixes where s.hasPrefix(p) { s = String(s.dropFirst(p.count)) }; return s }
    func trimmingEnd(_ set: String) -> String { var s = self; while let c = s.last, set.contains(c) { s.removeLast() }; return s }
}

/// Numbers as people write them: 4000, 1,250.75 and 12,50,000. One with no single reading is refused, never guessed: “12,50” is twelve and a half to one
/// reader and a slip to another, and in a price “1.200” is one euro twenty or twelve hundred.
enum Figures {
    /// All of a written number, with every point and comma inside it.
    static let token = #"\d+(?:[.,]\d+)*"#
    private static let certain = Pattern(#"^(?:\d+(?:\.\d+)?|[1-9]\d{0,2}(?:,\d{3})+(?:\.\d+)?|[1-9]\d?(?:,\d{2})+,\d{3}(?:\.\d+)?)\z"#), points = Pattern(#"^[1-9]\d{0,2}\.\d{3}\z"#)
    /// [s] as a number, or nil where it cannot be told; [price] when it is an amount or a count to be worked with, where three places after a point may be thousands.
    static func read(_ s: String, price: Bool = false) -> Decimal? { guard certain.has(s), !(price && points.has(s)) else { return nil }
        // Digits of any script (१५) are the same numbers.
        return Decimal(string: String(s.filter { $0 != "," }.map { c in c.wholeNumberValue.map { Character(String($0)) } ?? c }), locale: Locale(identifier: "en_US_POSIX")) }
}

enum Quantities {
    /// Stored links are keyed by it, so it never changes; [cut] and [clear] say what of it is used.
    static let number = Pattern(#"(?<![\p{L}\d.,])\d+(?:,\d{2,3})*(?:\.\d+)?(?![\p{L}\d])"#)
    private static let money = Pattern(#"(?:[₹€£\$]|\b(?:rs\.?|inr|usd|eur|gbp))\#(space)?$"#, ignoreCase: true)
    struct Q: Equatable { let line, start, end: Int; let value, key, text: String }
    /// The hash the shared code gives a line's shape, so a link made on one device finds its number on another.
    static func hash(_ s: String) -> String { var h: Int32 = 0; for u in s.utf16 { h = h &* 31 &+ Int32(u) }; return String(h, radix: 36) }
    /// A space of any kind, written out: \s does not mean the same on every device.
    static let space = #"[\t-\r\u0085\p{Z}]"#
    static func shape(_ l: String) -> String { Pattern(space + "+").replace(number.replace(l.trimmed.lowercased(), "#"), " ") }
    /// The number ending at [end] goes on: it is the 12 of 12.5kg or the 1 of 1,500kg, and changing it alone would write a wrong number.
    static func cut(_ l: String, _ end: Int) -> Bool { let s = l as NSString; guard end + 1 < s.length, [46, 44].contains(s.character(at: end)) else { return false }
        return UnicodeScalar(s.character(at: end + 1)).map(CharacterSet.decimalDigits.contains) ?? false }
    private static func priced(_ q: Q) -> Bool { money.has((q.text as NSString).substring(to: q.start)) }
    /// Whether [value], written where [q] stands, would read two ways: there it is a price or it is not.
    static func twoWays(_ q: Q, _ value: String) -> Bool { Figures.read(value, price: priced(q)) == nil }
    /// Every quantity of [text] that can be corrected: whole, and with one reading, which “12,50” and “€1.200” do not have.
    static func of(_ text: String) -> [Q] { keyed(text).filter { !cut($0.text, $0.end) && !twoWays($0, $0.value) } }
    /// Every number of [text] a stored link may stand on, those no longer offered included.
    static func keyed(_ text: String) -> [Q] {
        var seen: [String: Int] = [:], out: [Q] = []
        for (i, l) in text.rows.enumerated() { let s = shape(l); guard s.contains("#") else { continue }; let nth = seen[s, default: 0]; seen[s] = nth + 1
            for (k, m) in number.all(l).enumerated() { out.append(Q(line: i, start: m.range.location, end: m.range.upperBound, value: (l as NSString).substring(with: m.range), key: "\(hash(s)).\(nth)#\(k)", text: l)) } }
        return out
    }
    static func find(_ text: String, _ key: String) -> Q? { keyed(text).first { $0.key == key } }
    static func tokens(_ l: String) -> [(String, NSRange)] { number.all(l).map { ((l as NSString).substring(with: $0.range), $0.range) } }
    static func same(_ a: String, _ b: String) -> Bool { if let x = Figures.read(a), let y = Figures.read(b) { return x == y }; return a == b }
    static func swapAt(_ l: String, _ at: Int, _ old: String, _ new: String) -> String? { let t = tokens(l); func fits(_ m: (String, NSRange)) -> Bool { same(m.0, old) && !cut(l, m.1.upperBound) }
        guard let m = at < 0 ? t.first(where: fits) : (t.indices.contains(at) && fits(t[at]) ? t[at] : nil) else { return nil }
        return (l as NSString).replacingCharacters(in: m.1, with: new) }
    /// Nil for a number that is part of a longer one.
    static func retext(_ text: String, _ key: String, _ value: String) -> String? { guard let q = find(text, key), !cut(q.text, q.end) else { return nil }; var l = text.rows
        l[q.line] = (l[q.line] as NSString).replacingCharacters(in: NSRange(location: q.start, length: q.end - q.start), with: value); return l.joined(separator: "\n") }
}

struct Total { let quantity, thing, currency, price: String
    private static let at = Pattern(#"(?<![\d.,])(\#(Figures.token))\#(Quantities.space)+([\p{L}][\p{L} ]{0,30}?)\#(Quantities.space)+at\#(Quantities.space)+(₹|Rs\.?\#(Quantities.space)?|\$|€|£)\#(Quantities.space)?(\#(Figures.token))\#(Quantities.space)+(each|apiece|per \p{L}+)"#, ignoreCase: true)
    /// Whole digits in groups of three.
    static func grouped(_ whole: String) -> String { let neg = whole.hasPrefix("-"), d = Array(whole.dropFirst(neg ? 1 : 0)); var g = ""
        for (i, c) in d.enumerated() { if i > 0, (d.count - i) % 3 == 0 { g += "," }; g.append(c) }; return (neg ? "-" : "") + g }
    /// [v] in plain digits, without ending zeros: its whole part and what follows the point.
    static func parts(_ v: Decimal) -> (String, String) { let p = "\(v)".split(separator: ".", omittingEmptySubsequences: false).map(String.init); return (p[0], p.count > 1 ? p[1].trimmingEnd("0") : "") }
    static func money(_ v: Decimal) -> String { var x = v, r = Decimal(); NSDecimalRound(&r, &x, 2, .plain); let (w, f) = parts(r); return grouped(w) + (f.isEmpty ? "" : "." + f) }
    var field: String { "\(quantity) × \(currency)\(price) = \(currency)\(Total.money(Figures.read(quantity, price: true)! * Figures.read(price, price: true)!))" }
    var line: String { "Total for \(thing): \(field)" }
    static func find(_ l: String) -> Total? { guard unclear(l) == nil, let m = at.first(l) else { return nil }; return Total(quantity: m[1], thing: m[2].trimmed, currency: m[3].hasPrefix("Rs") ? "₹" : m[3], price: m[4]) }
    /// Where the quantity and the price of `find` stand on the line: a line can hold the same number twice.
    static func places(_ l: String) -> (Int, Int)? { at.all(l).first.map { ($0.range(at: 1).location, $0.range(at: 4).location) } }
    /// The number of a written plan that has no single reading, like the 12,50 of “15 copies at €12,50 each”; nil where there is none.
    static func unclear(_ l: String) -> String? { at.first(l).flatMap { m in [m[1], m[4]].first { Figures.read($0, price: true) == nil } } }
}

struct Anchor: Codable, Equatable { var doc, key, value: String }
/// What Folio made from a number, exactly as the shared code writes it in a note's hidden tags.
struct Use: Codable, Equatable, Identifiable {
    var id: String, from: Anchor, doc: String, line: String, field: String, how: String, label: String
    var factor = "", currency = "", review = false, note = "", at = -1, price = false, seen = ""
    var last: String { seen.isEmpty ? from.value : seen }
    init(id: String = UUID().uuidString.lowercased(), from: Anchor, doc: String, line: String, field: String, how: String, label: String, factor: String = "", currency: String = "", at: Int = -1, price: Bool = false) { self.id = id; self.from = from; self.doc = doc; self.line = line; self.field = field; self.how = how; self.label = label; self.factor = factor; self.currency = currency; self.at = at; self.price = price }
    enum CodingKeys: String, CodingKey { case id, from, doc, line, field, how, label, factor, currency, review, note, at, price, seen }
    init(from d: Decoder) throws { let c = try d.container(keyedBy: CodingKeys.self); func s(_ k: CodingKeys) -> String { (try? c.decode(String.self, forKey: k)) ?? "" }
        id = try c.decode(String.self, forKey: .id); from = try c.decode(Anchor.self, forKey: .from); doc = s(.doc); line = try c.decode(String.self, forKey: .line); field = try c.decode(String.self, forKey: .field); how = try c.decode(String.self, forKey: .how); label = s(.label)
        factor = s(.factor); currency = s(.currency); note = s(.note); seen = s(.seen); review = (try? c.decode(Bool.self, forKey: .review)) ?? false; price = (try? c.decode(Bool.self, forKey: .price)) ?? false; at = (try? c.decode(Int.self, forKey: .at)) ?? -1 }
}

struct Change: Codable, Equatable, Identifiable { let use: Use; let oldLine, newLine, oldField, newField, reason: String; var id: String { use.id }; var needsReview: Bool { use.how == "REVIEW" } }

enum Ripple {
    /// Every use downstream of [anchor] taking [value], in dependency order, each once.
    static func plan(_ anchor: Anchor, _ value: String, _ uses: [Use]) -> [Change] { all(anchor, value, uses).changes }
    /// The same, with the uses whose own text could no longer be worked out: they stay as they are, and are named.
    static func all(_ anchor: Anchor, _ value: String, _ uses: [Use]) -> (changes: [Change], lost: [Use]) {
        var out: [Change] = [], lost: [Use] = [], done = Set<String>(), queue = [(anchor.doc, anchor.key, anchor.value, value)], steps = 0
        while !queue.isEmpty, steps < 256 { steps += 1; let (doc, key, sourceOld, new) = queue.removeFirst()
            for u in uses where u.from.doc == doc && u.from.key == key { guard done.insert(u.id).inserted else { continue }
                let old = key.hasPrefix("use:") ? sourceOld : u.from.value; if Quantities.same(old, new) { continue }
                var made: (String, String, (String, String))?
                // A number that reads two ways gives no total.
                if u.how == "PRODUCT" { if let o = Figures.read(u.factor, price: true), let a = Figures.read(old, price: true), let b = Figures.read(new, price: true) { let was = a * o, now = b * o, d = now - was, c = u.currency
                        made = (u.price ? "\(u.factor) × \(c)\(new) = \(c)\(Total.money(now))" : "\(new) × \(c)\(u.factor) = \(c)\(Total.money(now))", "Recalculated: \(c)\(Total.money(was)) → \(c)\(Total.money(now)), \(d < 0 ? "\(c)\(Total.money(-d)) less" : "\(c)\(Total.money(d)) more")", (Total.money(was), Total.money(now))) } }
                else if let f = Quantities.swapAt(u.field, u.at, old, new) { made = (f, u.how == "COPY" ? "Uses this number: \(old) → \(new)" : "Written from \(old). Check the wording before it says \(new).", (old, new)) }
                guard let (f, why, on) = made, u.line.contains(u.field) else { lost.append(u); continue }
                out.append(Change(use: u, oldLine: u.line, newLine: u.line.replacingOccurrences(of: u.field, with: f), oldField: u.field, newField: f, reason: why)); if u.how != "REVIEW" { queue.append((u.doc, "use:\(u.id)", on.0, on.1)) } } }
        return (out, lost)
    }
    static func relined(_ t: String, _ old: String, _ new: String) -> String { var l = t.rows; if let k = l.lastIndex(of: old) { l[k] = new }; return l.joined(separator: "\n") }
    /// All of [chosen] or nothing (nil): every target line must still read as shown. Other links on a changed line move with it; those left are flagged.
    static func apply(_ texts: [String: String], _ anchor: Anchor, _ value: String, _ plan: [Change], _ chosen: Set<String>, _ uses: [Use]) -> ([String: String], [Use])? {
        let take = plan.filter { chosen.contains($0.id) }; for c in take where texts[c.use.doc]?.rows.contains(c.oldLine) != true { return nil }
        var out = texts; for c in take { out[c.use.doc] = relined(out[c.use.doc]!, c.oldLine, c.newLine) }
        let left = Set(plan.map(\.id)).subtracting(chosen)
        return (out, uses.map { u0 in var u = u0; let direct = u.from.doc == anchor.doc && u.from.key == anchor.key
            if let c = take.first(where: { $0.id == u.id }) { u.line = c.newLine; u.field = c.newField; if direct { u.from.value = value }; u.review = false; u.note = "" }
            else if let c = take.first(where: { $0.use.doc == u.doc && $0.oldLine == u.line }) { u.line = c.newLine
                if u.field != c.oldField, !c.newLine.contains(u.field) { u.field = c.newLine }
                else { if u.field == c.oldField { u.field = c.newField }; if u.how == "PRODUCT", c.use.how == "PRODUCT", u.price != c.use.price { u.factor = value } } }
            if left.contains(u.id) { u.review = true; u.note = "Still says \(u0.field) after \(anchor.value) became \(value)" }
            if direct { u.seen = value; if Quantities.same(u.from.value, value) { u.review = false; u.note = "" } }
            return u })
    }
    /// Links brought up to date with what the notes say now. A number whose line moved because a similar line was added is found again, where exactly one
    /// such line has its value. A correction taken back by hand ([kept]: its number, and the links before it) gives its links back too, and nothing stays
    /// flagged for a number that reads as it did. [numbers] is a note's text for its numbers, [words] its typed text; nil for a note that is gone.
    static func settle(_ uses: [Use], _ kept: (anchor: Anchor, before: [Use])?, numbers: (String) -> String?, words: (String) -> String?) -> [Use] {
        var read: [String: [Quantities.Q]?] = [:]; func of(_ doc: String) -> [Quantities.Q]? { if let r = read[doc] { return r }; let r = numbers(doc).map(Quantities.keyed); read[doc] = .some(r); return r }
        let undone = kept.map { k in of(k.anchor.doc)?.first { $0.key == k.anchor.key }.map { Quantities.same($0.value, k.anchor.value) } ?? false } ?? false
        let back = undone ? Dictionary(kept!.before.map { ($0.id, $0) }) { $1 } : [:]
        return uses.map { u0 in var u = u0; if let b = back[u0.id], let lines = words(b.doc)?.rows, lines.contains(b.line), u0.line == b.line || !lines.contains(u0.line) { u = b }
            if u.from.key.hasPrefix("use:") { return u }
            guard let qs = of(u.from.doc) else { return u }; let here = qs.first { $0.key == u.from.key }; if let here, Quantities.same(here.value, u.last) { return u }
            func shape(_ k: String) -> String { k.components(separatedBy: ".")[0] }; func place(_ k: String) -> String { k.components(separatedBy: "#").last! }
            let again = qs.filter { shape($0.key) == shape(u.from.key) && place($0.key) == place(u.from.key) && Quantities.same($0.value, u.last) }
            if again.count == 1 { u.from.key = again[0].key } else if let here {
                if Quantities.same(here.value, u.from.value) { u.review = false; u.note = ""; u.seen = "" }
                // The number was changed by hand: what was made from it is out of date, and says so.
                else { let last = u.last; u.review = true; u.seen = here.value; u.note = "Still says \(u.field) after \(last) became \(here.value)" } }
            return u }
    }
}

/// Make checklist: rows from the person's own words, each field only from what is written.
struct Todo: Equatable, Identifiable { var id: String, action: String, owner: String?, due: String?, status: String, sources: [String], change: String?
    var keepable: Bool { status != "QUESTION" && status != "PROHIBITED" } }
/// Whether a line is maths with at most one unknown, read as the shared code reads it: that is working, and nothing to do. “deposit = 200 by friday” is no maths.
struct MathsLine {
    private struct No: Error {}
    private let s: [Unicode.Scalar]
    private var i = 0, depth = 0
    private init(_ side: String) { s = Array(side.unicodeScalars) }
    private static let comparison = Pattern("<=|>=|<|>"), named = Pattern(#"^[a-wyz]\z"#)
    static func reads(_ line: String) -> Bool {
        guard line.contains(where: { "=<>≤≥".contains($0) }) else { return false }
        var t = line.trimmingEnd(".").trimmed
        for (a, b) in [("−", "-"), ("–", "-"), ("×", "*"), ("·", "*"), ("²", "^2"), ("³", "^3")] { t = t.replacingOccurrences(of: a, with: b) }
        t = t.lowercased().replacingOccurrences(of: "≤", with: "<=").replacingOccurrences(of: "≥", with: ">=")
        // Two letters together that are a unit belong to a sum with units. Only this one has a single letter twice.
        if t.contains("mm") { return false }
        let between = comparison.all(t), sides: [String]
        if let m = between.first?.range {
            guard between.count == 1, !t.replacingOccurrences(of: "<=", with: "").replacingOccurrences(of: ">=", with: "").contains("=") else { return false }
            sides = [(t as NSString).substring(to: m.location), (t as NSString).substring(from: m.upperBound)]
        } else { sides = t.components(separatedBy: "=") }
        guard sides.count == 2 else { return false }
        let l = sides[0].trimmed, r = sides[1].trimmed
        if between.isEmpty, l == "f(x)" || named.has(l), letters(r) == ["x"] { return fits(r) }
        return letters(l).union(letters(r)).count < 2 && fits(l) && fits(r)
    }
    private static func letter(_ c: Unicode.Scalar) -> Bool { switch c.properties.generalCategory { case .lowercaseLetter, .uppercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: return true; default: return false } }
    private static func digit(_ c: Unicode.Scalar) -> Bool { c.properties.generalCategory == .decimalNumber }
    private static func letters(_ t: String) -> Set<Unicode.Scalar> { Set(t.unicodeScalars.filter(letter)) }
    private static func fits(_ side: String) -> Bool { var r = MathsLine(side); guard let d = try? r.sum(), r.peek() == nil else { return false }; return d <= 3 }
    private mutating func peek() -> Unicode.Scalar? { while i < s.count, s[i] == " " { i += 1 }; return i < s.count ? s[i] : nil }
    /// Each of these answers with the highest power of the unknown in what it read, and refuses what the shared code refuses.
    private mutating func sum() throws -> Int {
        if let c = peek(), c == "-" || c == "+" { i += 1 }
        var d = try product()
        while let c = peek(), c == "+" || c == "-" { i += 1; d = max(d, try product()) }
        return d
    }
    private mutating func product() throws -> Int {
        var d = try power()
        while let c = peek() {
            if c == "*" { i += 1; d += try power() }
            else if c == "/" { i += 1; guard try power() == 0 else { throw No() } }
            else if c == "(" || Self.letter(c) { d += try power() }
            else if Self.digit(c) || c == "." { throw No() }
            else { break }
            guard d <= 6 else { throw No() }
        }
        return d
    }
    private mutating func power() throws -> Int {
        let d = try atom(); guard peek() == "^" else { return d }
        i += 1; _ = peek(); var n = "" ; while i < s.count, Self.digit(s[i]) { n.unicodeScalars.append(s[i]); i += 1 }
        guard let n = Int(n), n <= 3, d * n <= 6 else { throw No() }
        return d * n
    }
    private mutating func atom() throws -> Int {
        guard let c = peek() else { throw No() }
        // Brackets in brackets without end are no line of maths, and must not use up the memory.
        if c == "(" { depth += 1; guard depth < 200 else { throw No() }; i += 1; let d = try sum(); guard peek() == ")" else { throw No() }; i += 1; depth -= 1; return d }
        if Self.letter(c) { i += 1; return 1 }
        var points = 0, digits = 0
        while i < s.count, s[i] == "." || Self.digit(s[i]) { if s[i] == "." { points += 1 } else { digits += 1 }; i += 1 }
        guard digits > 0, points < 2 else { throw No() }
        return 0
    }
}
enum Checklist {
    static let head = "Checklist from this page"
    private static let days = Pattern(#"\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|this week|end of (?:the )?(?:day|week|month)|by [^,.;]+|on \d{1,2}(?:st|nd|rd|th)? \w+|\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}(?:/\d{2,4})?)\b"#, ignoreCase: true), commitment = Pattern(#"^([A-Z][\p{L}'-]+)\s+(will|is going to|has to|must|should)\s+(.+)$"#), update = Pattern(#"^(?:update|correction|change|changed|now)\s*[—–:-]+\s*"#, ignoreCase: true)
    /// Words that open a sentence where a name could stand, and name nobody. “Name to …” is no owner either: “Introduction to algebra” reads the same.
    private static let nobody: Set<String> = ["I", "We", "You", "They", "He", "She", "It", "This", "That", "These", "Those", "There"]
    /// “There will be rain on Friday” tells of a day and gives nobody anything to do by it.
    private static let telling = Pattern(#"^(?:there|it|this|that|these|those)\s+(?:will|is|are|was|were|has|have|must|should)\b"#, ignoreCase: true)
    private static let stop: Set<String> = ["the", "a", "an", "it", "this", "that", "them", "to", "of", "and", "instead", "will", "send", "is", "on", "by"]
    static func statements(_ t: String) -> [String] { t.rows.flatMap { l -> [String] in var cuts = [0]; for m in Pattern(#"(?=\[[ xX]\])|(?<=[.!?])\s+(?=\S)"#).all(l) { cuts += [m.range.location, m.range.upperBound] }; cuts.append((l as NSString).length)
        return stride(from: 0, to: cuts.count, by: 2).map { (l as NSString).substring(with: NSRange(location: cuts[$0], length: cuts[$0 + 1] - cuts[$0])).trimmed.replacingOccurrences(of: #"^[-*• ]+"#, with: "", options: .regularExpression) }.filter { !$0.trimmed.isEmpty } } }
    private static func words(_ s: String) -> Set<String> { Set(s.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { $0.count > 2 && !stop.contains($0) }) }
    static func from(_ text: String) -> [Todo] {
        var rows: [Todo] = []; func id() -> String { "r\(rows.count + 1)" }
        for raw in statements(text) { let s = raw.trimmed
            if s.hasPrefix("#") || Pattern(#"\d\s*[×*+÷/−-]\s*\S*\d.*=\s*\S*\d"#).has(s) || MathsLine.reads(s) { continue }
            // What an update says, and the row it updates: the same owner, and a word of the action in common, latest first.
            let told = update.has(s), body = update.replace(s, "").trimmingEnd("."), due = days.first(body)?[0], owner = commitment.first(body).flatMap { nobody.contains($0[1]) ? nil : $0[1] }
            // “Wood instead of steel” compares two things; with an owner or a day it moves something already agreed.
            let moved = Pattern(#"\binstead\b"#, ignoreCase: true).has(s) && (owner != nil || due != nil || !Pattern(#"\binstead of\b"#, ignoreCase: true).has(s))
            let target = !told && !moved ? nil : rows.indices.reversed().first { i in let r = rows[i]; return r.keepable && (owner == nil || r.owner == owner) && (!words(r.action).isDisjoint(with: words(body)) || Pattern(#"\b(it|this|that)\b"#).has(body)) }
            if let b = Pattern(#"^\[([ xX])\]\s*(.*)$"#).first(s) { let a = b[2].trimmed.trimmingEnd("."); rows.append(Todo(id: id(), action: a, due: days.first(a)?[0], status: b[1].trimmed.isEmpty ? "PROPOSED" : "COMPLETED", sources: [s])) }
            else if s.hasSuffix("?") { rows.append(Todo(id: id(), action: s, status: "QUESTION", sources: [s])) }
            else if Pattern(#"^(do not|don't|never|no need to)\b"#, ignoreCase: true).has(s) { rows.append(Todo(id: id(), action: s.trimmingEnd("."), status: "PROHIBITED", sources: [s])) }
            else if let t = target { let r = rows[t]; rows[t].change = due != nil && r.due != nil && due != r.due ? "due \(r.due!) → \(due!)" : "updated"; rows[t].due = due ?? r.due; rows[t].sources.append(s) }
            else if told { rows.append(Todo(id: id(), action: body, owner: owner, due: due, status: "UNRESOLVED", sources: [s], change: "an update with nothing earlier to update")) }
            else if let c = commitment.first(s.trimmingEnd(".")), !nobody.contains(c[1]) { let rest = c[3].trimmed; let due = days.first(rest)?[0]
                rows.append(Todo(id: id(), action: (due.map { Pattern(#"\s+"#).replace(rest.replacingOccurrences(of: $0, with: ""), " ").trimmed } ?? rest).trimmingEnd(".,"), owner: c[1], due: due, status: "AGREED", sources: [s], change: nil)) }
            else { rows.append(Todo(id: id(), action: s.trimmingEnd("."), due: telling.has(s) ? nil : days.first(s)?[0], status: "UNRESOLVED", sources: [s])) } }
        return rows
    }
    static func write(_ rows: [Todo]) -> String { rows.filter(\.keepable).map { r in "- \(r.status == "COMPLETED" ? "[x]" : "[ ]") \(r.action)" + [r.owner.map { "owner: \($0)" }, r.due.map { "due: \($0)" }, r.change].compactMap { $0 }.map { " · \($0)" }.joined() }.joined(separator: "\n") }
}
extension Todo { init(id: String, action: String, due: String? = nil, status: String, sources: [String]) { self.init(id: id, action: action, owner: nil, due: due, status: status, sources: sources, change: nil) } }

/// Catch me up from the note's own words: what changed since it was left, and the next step.
enum CatchUp {
    private static let amount = Pattern(#"(₹|\$|€|£|\b(?:rs\.?|inr|usd|eur|gbp)\s?)?\s?(\#(Figures.token))(?:\s?(k|thousand|lakhs?|lacs?|crores?|cr|millions?|mn|billions?|bn)\b)?\s?(rupees|usd|eur|gbp|inr)?"#, ignoreCase: true)
    private static let nights = Pattern(#"\b(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\s+(nights?|days?|people|persons|tickets|rooms)\b"#, ignoreCase: true)
    /// “per night”, “a day”, “/ticket”: what one amount is for.
    private static let each = Pattern(#"(?:\b(?:per|a|an|each|every)\s|/\s?)(night|day|person|ticket|room)\b"#, ignoreCase: true)
    /// What makes the number before it more than it reads: a letter that is no known scale (“$5m”), or thousands after a space (“€1 200”).
    private static let more = Pattern(#"^(?:\p{L}(?!\p{L})|[ \u00a0\u202f]\d{3}(?!\d))"#)
    private static let symbols = ["₹": "₹", "rs": "₹", "inr": "₹", "rupees": "₹", "$": "$", "usd": "$", "€": "€", "eur": "€", "£": "£", "gbp": "£"], small = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"]
    private static let scales: [String: Decimal] = ["k": 1_000, "thousand": 1_000, "lakh": 100_000, "lac": 100_000, "crore": 10_000_000, "cr": 10_000_000, "million": 1_000_000, "mn": 1_000_000, "billion": 1_000_000_000, "bn": 1_000_000_000]
    /// Amounts with their currency where it is written. A number without one is not a price, and one that reads two ways is left out.
    static func amounts(_ t: String) -> [(Decimal, String)] { amount.all(t).compactMap { m in func g(_ i: Int) -> String { m.range(at: i).location == NSNotFound ? "" : (t as NSString).substring(with: m.range(at: i)) }
        let a = g(1).trimmed.lowercased().trimmingEnd("."); guard let c = symbols[a.isEmpty ? g(4).lowercased() : a], let n = Figures.read(g(2), price: true) else { return nil }
        let w = g(3).lowercased(), scale = scales[w.hasSuffix("s") ? String(w.dropLast()) : w]
        if scale == nil, g(4).isEmpty, more.has((t as NSString).substring(from: m.range(at: 2).upperBound)) { return nil }; return (n * (scale ?? 1), c) } }
    static func shown(_ v: (Decimal, String)) -> String { let (w, f) = Total.parts(v.0); return v.1 + Total.grouped(w) + (f.isEmpty ? "" : "." + (f.count == 1 ? f + "0" : f)) }
    /// How many of its own unit the line pays for (“₹4,000 per night for 3 nights”: 3 and “nights”). Nil unless it has one amount, for one kind of unit, and
    /// one count of that unit: a total, or a taxi beside three nights, is not multiplied.
    private static func times(_ l: String) -> (Int, String)? { let units = each.all(l); guard amounts(l).count == 1, units.count == 1 else { return nil }; let unit = (l as NSString).substring(with: units[0].range(at: 1)).lowercased()
        let found = nights.all(l).map { ((l as NSString).substring(with: $0.range(at: 1)), (l as NSString).substring(with: $0.range(at: 2))) }.filter { let u = $0.1.lowercased(); return u == unit || u == unit + "s" || unit == "person" && u == "people" }
        guard found.count == 1, let n = Int(found[0].0) ?? small.firstIndex(of: found[0].0.lowercased()), n > 0 else { return nil }; return (n, found[0].1) }
    static func changes(_ before: String, _ after: String) -> [(String?, String?)] { func l(_ t: String) -> [String] { t.rows.map(\.trimmed).filter { !$0.isEmpty } }; func words(_ s: String) -> Set<String> { Set(Pattern(#"[^\p{L}]+"#).replace(s.lowercased(), " ").split(separator: " ").map(String.init).filter { $0.count > 2 }) }
        // Counted, not only looked up: one of two equal lines taken away is a change.
        var came = l(after), gone: [String] = [], out: [(String?, String?)] = []; for w in l(before) { if let i = came.firstIndex(of: w) { came.remove(at: i) } else { gone.append(w) } }
        for g in gone { let need = max(1, min(2, words(g).count)); var best = -1, at: Int?; for (i, c) in came.enumerated() { let n = words(c).intersection(words(g)).count; if n > best { best = n; at = i } }
            if let i = at, best >= need { out.append((g, came.remove(at: i))); gone.remove(at: gone.firstIndex(of: g)!) } }
        return out + gone.map { ($0, nil) } + came.map { (nil, $0) } }
    static func said(_ before: String, _ now: String) -> String? { let ch = changes(before, now)
        if let (a, b) = ch.first(where: { p in guard let a = p.0, let b = p.1, let x = amounts(a).first, let y = amounts(b).first else { return false }; return x != y }), let x = amounts(a!).first, let y = amounts(b!).first {
            if x.1 != y.1 { return "Two amounts differ: \(shown(x)) and \(shown(y)). Compare quotes." }; let base = "The amount changed from \(shown(x)) to \(shown(y))."
            // A difference is given only when what it multiplies is written down.
            if let m = times(b!), let w = times(a!), m == w { return "\(base) For \(m.0) \(m.1) the total \(y.0 > x.0 ? "increases" : "falls") by \(shown((abs(y.0 - x.0) * Decimal(m.0), y.1)))." }; return base }
        guard let (a, b) = ch.first else { return nil }; if let a, let b { return "“\(a.prefix(60))” now reads “\(b.prefix(60))”." }; return b.map { "Added: “\($0.prefix(80))”." } ?? "Removed: “\(a!.prefix(80))”." }
    static func next(_ now: String) -> String? { now.rows.compactMap { Pattern(#"^\s*[-*]?\s*\[ \]\s*(.+)$"#).first($0)?[1].trimmed }.first }
}
