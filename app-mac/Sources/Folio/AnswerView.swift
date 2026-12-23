import Charts
import SwiftUI

/// An answer as the library process hands it over: sections ready to draw, with what Folio could check about each.
struct AnswerDoc: Decodable, Equatable {
    /// The answer without the names of its sources, for a follow-up: those never leave this Mac.
    let unsourced: String
    struct Source: Decodable, Equatable, Identifiable { let alias, place, text, link: String; let own, changed: Bool; let `private`: Bool; var id: String { alias } }
    struct Remark: Decodable, Equatable, Hashable { let kind, text: String
        var sign: String { kind == "FOUND" ? "checkmark" : kind == "OPEN" ? "questionmark" : "exclamationmark.triangle" }
        var spoken: String { (kind == "FOUND" ? "Checked: " : kind == "OPEN" ? "Not checked: " : "Does not match: ") + text } }
    struct Version: Decodable, Equatable { let why, text: String; let shown: Bool }
    struct Waiting: Decodable, Equatable { let why: String; let blocks: [AnswerBlock]; let remarks: [Remark] }
    struct Section: Decodable, Equatable, Identifiable { let id, by, why, plain, source: String; let cut, kept, heading: Bool; var makers: String?; let under: [String]; let blocks: [AnswerBlock]; let versions: [Version]; let remarks: [Remark]; let waiting: Waiting? }
    struct Left: Decodable, Equatable, Identifiable { let key, place, words: String; var id: String { key } }
    let left: [Left]; let id, question, title, depth, route: String; let made: Double; let whole, grounded, local, again: Bool; let removed: Int; let sources: [Source]; let sections: [Section]
    var date: Date { Date(timeIntervalSince1970: made / 1000) }
}
struct AnswerRun: Decodable, Equatable { let t: String; let b, i, c: Bool?; let cite: [String]?; let m: MathTree? }
struct AnswerBlock: Decodable, Equatable {
    struct Item: Decodable, Equatable { let depth: Int; let runs: [AnswerRun] }
    struct Chart: Decodable, Equatable { struct Series: Decodable, Equatable { let name: String; let values: [Double] }; let line: Bool; let unit: String; let names: [String]; let series: [Series] }
    struct Diagram: Decodable, Equatable { struct Arrow: Decodable, Equatable { let from, to: Int; let says: String }; let names: [String]; let rows: [[Int]]; let arrows: [Arrow] }
    let part, text, plain: String; let level, more: Int; let runs: [AnswerRun]?; let items: [Item]?; let rows: [[[AnswerRun]]]?; let math: MathTree?; let chart: Chart?; let diagram: Diagram?; var live: LiveFigure?; var label: String? = nil
}
/// The tree of a formula, as the library process read it. This side only lays it out.
final class MathTree: Decodable, Equatable {
    let k: String; let t, f, open, close: String?; let w: Double?; let of: [MathTree]?; let a, b, up, down: MathTree?; let beside, aligned: Bool?; let rows: [[MathTree]]?
    static func == (l: MathTree, r: MathTree) -> Bool { l === r || l.k == r.k && l.t == r.t && l.f == r.f && l.open == r.open && l.close == r.close && l.w == r.w && l.of == r.of && l.a == r.a && l.b == r.b && l.up == r.up && l.down == r.down && l.rows == r.rows }
}

// MARK: Formulas

/// Lays a formula out with the system serif. `up` and `down` are its reach above and below the line it stands on.
struct MathBox {
    let width, up, down: CGFloat
    let draw: (GraphicsContext, CGFloat, CGFloat) -> Void
    private static func font(_ f: String?, _ size: CGFloat) -> NSFont {
        let base = NSFont.systemFont(ofSize: size, weight: f == "BOLD" ? .semibold : .regular).fontDescriptor.withDesign(.serif) ?? NSFont.systemFont(ofSize: size).fontDescriptor
        return NSFont(descriptor: f == "ITALIC" ? base.withSymbolicTraits(.italic) : base, size: size) ?? .systemFont(ofSize: size)
    }
    private static func text(_ t: String, _ f: String?, _ size: CGFloat, rise: CGFloat = 0) -> MathBox {
        let font = font(f, size), w = (t as NSString).size(withAttributes: [.font: font]).width
        return MathBox(width: w + (f == "ITALIC" ? size * 0.04 : 0), up: font.ascender * 0.86 + rise, down: -font.descender * 0.8 - rise) { c, x, y in
            c.draw(Text(t).font(Font(font as CTFont)), at: CGPoint(x: x, y: y - rise - font.ascender), anchor: .topLeading) }
    }
    private static func gap(_ w: CGFloat) -> MathBox { MathBox(width: w, up: 0, down: 0) { _, _, _ in } }
    private static func row(_ p: [MathBox]) -> MathBox { MathBox(width: p.reduce(0) { $0 + $1.width }, up: p.map(\.up).max() ?? 0, down: p.map(\.down).max() ?? 0) { c, x, y in var at = x; for b in p { b.draw(c, at, y); at += b.width } } }
    private static func line(_ c: GraphicsContext, _ w: CGFloat, _ make: (inout Path) -> Void) { var p = Path(); make(&p); c.stroke(p, with: .foreground, style: StrokeStyle(lineWidth: w, lineCap: .round, lineJoin: .round)) }
    // The distances TeX uses: five, four and three eighteenths of an em, and none in an exponent.
    private static let relations = Set("=<>≤≥≠≈→←⇒⇔∈∉⊂⊆∝≡∼≃⟶↦≪≫∣⊥∥≜".map(String.init)), operators = Set("×÷±∓∪∩+−∧∨⊕⊗⊙·∖∗∘".map(String.init))

    static func lay(_ t: MathTree, _ size: CGFloat, least: CGFloat = 8, tight: Bool = false) -> MathBox {
        let small = max(size * 0.72, least), thick = max(0.8, size * 0.05)
        switch t.k {
        case "w": let w = t.t ?? ""
            return ["∑", "∏", "⋃", "⋂"].contains(w) ? text(w, nil, size * 1.5, rise: -size * 0.12) : ["∫", "∬", "∮"].contains(w) ? text(w, nil, size * 1.55, rise: -size * 0.15) : text(w, t.f, size)
        case "s": return gap(CGFloat(t.w ?? 0) * size)
        case "r":
            let of = t.of ?? []; var out: [MathBox] = []
            for (i, x) in of.enumerated() { let b = lay(x, size, least: least, tight: tight), word = x.t ?? ""; let before = of[..<i].last { $0.k != "s" }
                let alone = before == nil || before!.k == "w" && before!.f == "SIGN" && !")]}!|".contains(before!.t ?? "x")
                let apart: CGFloat = x.k != "w" || x.f != "SIGN" ? 0 : relations.contains(word) ? 5 / 18 : operators.contains(word) ? 4 / 18 : 0
                if apart > 0, !(alone && ["−", "+", "±"].contains(word)) { out += tight ? [b] : [gap(size * apart), b, gap(size * apart)] }
                else if x.k == "w", x.f == "UPRIGHT", word.count > 1, word.allSatisfy(\.isLetter), i + 1 < of.count, of[i + 1].k == "w" { out += [b, gap(size * 0.14)] }
                else if word == "," || word == ";", !tight { out += [b, gap(size * 3 / 18)] } else { out.append(b) } }
            return row(out)
        case "f": let s = max(size * 0.9, least), a = lay(t.a!, s, least: least), u = lay(t.b!, s, least: least), w = max(a.width, u.width) + size * 0.3, axis = size * 0.28, g = size * 0.16
            return MathBox(width: w, up: axis + g + a.down + a.up, down: u.up + u.down + g - axis) { c, x, y in line(c, thick) { $0.move(to: CGPoint(x: x + size * 0.06, y: y - axis)); $0.addLine(to: CGPoint(x: x + w - size * 0.06, y: y - axis)) }
                a.draw(c, x + (w - a.width) / 2, y - axis - g - a.down); u.draw(c, x + (w - u.width) / 2, y - axis + g + u.up) }
        case "q": let o = lay(t.a!, size, least: least), n = t.b.map { lay($0, small, least: least) }, hook = size * 0.5, g = size * 0.12, lead = max(0, (n?.width ?? 0) - hook * 0.4), top = o.up + g
            return MathBox(width: lead + hook + o.width + size * 0.1, up: top + thick + size * 0.06, down: o.down + size * 0.04) { c, x, y in let x0 = x + lead
                line(c, thick) { $0.move(to: CGPoint(x: x0 + size * 0.04, y: y - o.up * 0.38)); $0.addLine(to: CGPoint(x: x0 + hook * 0.34, y: y - o.up * 0.5)); $0.addLine(to: CGPoint(x: x0 + hook * 0.62, y: y + o.down)); $0.addLine(to: CGPoint(x: x0 + hook * 0.92, y: y - top)); $0.addLine(to: CGPoint(x: x0 + hook + o.width + size * 0.08, y: y - top)) }
                n?.draw(c, x, y - o.up * 0.62); o.draw(c, x0 + hook, y) }
        case "x": let o = lay(t.a!, size, least: least, tight: tight), u = t.up.map { lay($0, small, least: least, tight: true) }, d = t.down.map { lay($0, small, least: least, tight: true) }
            if t.beside == false { let w = max(o.width, u?.width ?? 0, d?.width ?? 0), g = size * 0.1
                return MathBox(width: w + size * 0.14, up: o.up + (u.map { $0.up + $0.down + g } ?? 0), down: o.down + (d.map { $0.up + $0.down + g } ?? 0)) { c, x, y in o.draw(c, x + (w - o.width) / 2, y); u.map { $0.draw(c, x + (w - $0.width) / 2, y - o.up - g - $0.down) }; d.map { $0.draw(c, x + (w - $0.width) / 2, y + o.down + g + $0.up) } } }
            let rise = max(o.up - small * 0.5, size * 0.38), drop = max(o.down * 0.7, size * 0.1) + small * 0.3
            return MathBox(width: o.width + max(u?.width ?? 0, d?.width ?? 0) + size * 0.05, up: max(o.up, u.map { $0.up + rise } ?? 0), down: max(o.down, d.map { $0.down + drop } ?? 0)) { c, x, y in o.draw(c, x, y); u?.draw(c, x + o.width + size * 0.03, y - rise); d?.draw(c, x + o.width + size * 0.01, y + drop) }
        case "p": let o = lay(t.a!, size, least: least); return row([fence(t.open ?? "", o, size, true), o, fence(t.close ?? "", o, size, false)])
        case "g": let cells = (t.rows ?? []).map { $0.map { lay($0, size, least: least) } }, cols = cells.map(\.count).max() ?? 0, ws = (0..<cols).map { k in cells.map { k < $0.count ? $0[k].width : 0 }.max() ?? 0 }
            let aligned = t.aligned ?? false, between = aligned ? size * 0.12 : size * 0.9, lead = size * 0.42, ups = cells.map { $0.map(\.up).max() ?? size * 0.7 }, downs = cells.map { $0.map(\.down).max() ?? size * 0.2 }
            let tall = ups.reduce(0, +) + downs.reduce(0, +) + lead * CGFloat(max(0, cells.count - 1)), w = ws.reduce(0, +) + between * CGFloat(max(0, cols - 1))
            let o = MathBox(width: w, up: tall / 2 + size * 0.28, down: tall / 2 - size * 0.28) { c, x, y in var at = y - size * 0.28 - tall / 2
                for (i, r) in cells.enumerated() { at += ups[i]; var cx = x; for (k, cell) in r.enumerated() { cell.draw(c, !aligned ? cx + (ws[k] - cell.width) / 2 : k % 2 == 0 ? cx + ws[k] - cell.width : cx, at); cx += ws[k] + between }; at += downs[i] + lead } }
            return (t.open ?? "").isEmpty && (t.close ?? "").isEmpty ? o : row([fence(t.open ?? "", o, size, true), o, fence(t.close ?? "", o, size, false)])
        case "m": let o = lay(t.a!, size, least: least), sign = t.t ?? ""
            return MathBox(width: o.width, up: o.up + size * 0.16, down: o.down) { c, x, y in o.draw(c, x, y); let top = y - o.up + size * 0.02, m = x + o.width / 2
                switch sign { case "‾": line(c, thick) { $0.move(to: CGPoint(x: x + size * 0.04, y: top)); $0.addLine(to: CGPoint(x: x + o.width - size * 0.04, y: top)) }
                case "→": line(c, thick) { $0.move(to: CGPoint(x: x, y: top)); $0.addLine(to: CGPoint(x: x + o.width, y: top)); $0.move(to: CGPoint(x: x + o.width - size * 0.14, y: top - size * 0.09)); $0.addLine(to: CGPoint(x: x + o.width, y: top)); $0.addLine(to: CGPoint(x: x + o.width - size * 0.14, y: top + size * 0.09)) }
                case "^": line(c, thick) { $0.move(to: CGPoint(x: m - size * 0.14, y: top + size * 0.04)); $0.addLine(to: CGPoint(x: m, y: top - size * 0.08)); $0.addLine(to: CGPoint(x: m + size * 0.14, y: top + size * 0.04)) }
                case "~": line(c, thick) { $0.move(to: CGPoint(x: m - size * 0.16, y: top + size * 0.02)); $0.addCurve(to: CGPoint(x: m + size * 0.16, y: top - size * 0.02), control1: CGPoint(x: m - size * 0.06, y: top - size * 0.12), control2: CGPoint(x: m + size * 0.06, y: top + size * 0.12)) }
                default: for at in sign == "¨" ? [m - size * 0.08, m + size * 0.08] : [m] { c.fill(Path(ellipseIn: CGRect(x: at - thick, y: top - thick, width: thick * 2, height: thick * 2)), with: .foreground) } } }
        default: return gap(0)
        }
    }
    private static func fence(_ sign: String, _ o: MathBox, _ size: CGFloat, _ left: Bool) -> MathBox {
        if sign.isEmpty { return gap(size * 0.04) }
        if o.up + o.down < size * 1.35 || !"()[]{}|‖⌊⌋⌈⌉⟨⟩".contains(sign) { return text(sign, nil, size) }
        let w = size * 0.36, up = o.up + size * 0.06, down = o.down + size * 0.06
        return MathBox(width: w, up: up, down: down) { c, x, y in let top = y - up, end = y + down, mid = (top + end) / 2; func at(_ v: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: left ? x + w * v : x + w * (1 - v), y: y) }
            line(c, max(0.8, size * 0.055)) { p in switch sign {
                case "(", ")": p.move(to: at(0.86, top)); p.addCurve(to: at(0.86, end), control1: at(0.1, top + (end - top) * 0.28), control2: at(0.1, end - (end - top) * 0.28))
                case "[", "]": p.move(to: at(0.84, top)); p.addLine(to: at(0.3, top)); p.addLine(to: at(0.3, end)); p.addLine(to: at(0.84, end))
                case "⌊", "⌋": p.move(to: at(0.3, top)); p.addLine(to: at(0.3, end)); p.addLine(to: at(0.84, end))
                case "⌈", "⌉": p.move(to: at(0.84, top)); p.addLine(to: at(0.3, top)); p.addLine(to: at(0.3, end))
                case "{", "}": p.move(to: at(0.9, top)); p.addCurve(to: at(0.12, mid), control1: at(0.3, top), control2: at(0.75, mid)); p.addCurve(to: at(0.9, end), control1: at(0.75, mid), control2: at(0.3, end))
                case "⟨", "⟩": p.move(to: at(0.8, top)); p.addLine(to: at(0.25, mid)); p.addLine(to: at(0.8, end))
                case "‖": p.move(to: at(0.35, top)); p.addLine(to: at(0.35, end)); p.move(to: at(0.65, top)); p.addLine(to: at(0.65, end))
                default: p.move(to: at(0.5, top)); p.addLine(to: at(0.5, end)) } } }
    }
}
struct MathView: View {
    let tree: MathTree; let spoken: String; var size: CGFloat = 17
    var body: some View { let b = MathBox.lay(tree, size), e = size * 0.2
        ScrollView(.horizontal, showsIndicators: false) { Canvas { c, _ in b.draw(c, e, e + b.up) }.frame(width: b.width + 2 * e, height: b.up + b.down + 2 * e) }.accessibilityElement().accessibilityLabel("Formula: \(spoken)") }
}

// MARK: Figures

struct AnswerDiagram: View {
    let d: AnswerBlock.Diagram; let spoken: String
    var body: some View {
        GeometryReader { g in let boxes = place(g.size.width).0
            Canvas { c, size in
                for a in d.arrows { let f = boxes[a.from], t = boxes[a.to], down = t.minY >= f.maxY; var p = Path(); let s: CGFloat = 4
                    let from, to: CGPoint
                    if down { from = CGPoint(x: f.midX, y: f.maxY); to = CGPoint(x: t.midX, y: t.minY - 2); p.move(to: from); p.addCurve(to: to, control1: CGPoint(x: from.x, y: (from.y + to.y) / 2), control2: CGPoint(x: to.x, y: (from.y + to.y) / 2)) }
                    else { let right = t.minX > f.maxX, same = f.minY == t.minY; from = CGPoint(x: right || !same && t.minX >= f.minX ? f.maxX : f.minX, y: f.midY); to = CGPoint(x: same ? (right ? t.minX : t.maxX) : t.maxX, y: t.midY); let out = same ? (from.x + to.x) / 2 : size.width - 1; p.move(to: from); p.addCurve(to: to, control1: CGPoint(x: out, y: from.y), control2: CGPoint(x: out, y: to.y)) }
                    c.stroke(p, with: .color(.secondary), lineWidth: 1.2); var h = Path()
                    if down { h.move(to: CGPoint(x: to.x, y: to.y + 2)); h.addLine(to: CGPoint(x: to.x - s, y: to.y - s * 1.4)); h.addLine(to: CGPoint(x: to.x + s, y: to.y - s * 1.4)) } else { let k: CGFloat = f.minY == t.minY && to.x > from.x ? -1 : 1; h.move(to: to); h.addLine(to: CGPoint(x: to.x + k * s * 1.4, y: to.y - s)); h.addLine(to: CGPoint(x: to.x + k * s * 1.4, y: to.y + s)) }
                    h.closeSubpath(); c.fill(h, with: .color(.secondary))
                    if !a.says.isEmpty { let t = c.resolve(Text(a.says.count > 28 ? a.says.prefix(27) + "…" : a.says).font(.caption).foregroundStyle(.secondary)), m = t.measure(in: size), at = CGPoint(x: min(max((from.x + to.x) / 2, m.width / 2), size.width - m.width / 2), y: (from.y + to.y) / 2); c.fill(Path(CGRect(x: at.x - m.width / 2 - 3, y: at.y - m.height / 2, width: m.width + 6, height: m.height)), with: .color(Color(nsColor: .windowBackgroundColor))); c.draw(t, at: at) } }
                for (i, r) in boxes.enumerated() { let path = Path(roundedRect: r, cornerRadius: 7); c.fill(path, with: .color(Color(nsColor: .textBackgroundColor))); c.stroke(path, with: .color(.secondary), lineWidth: 1); c.draw(c.resolve(Text(d.names[i]).font(.callout)), in: r.insetBy(dx: 8, dy: 6)) }
            } }.frame(height: place(300).1).accessibilityElement().accessibilityLabel("Diagram. \(spoken)")
    }
    private func place(_ width: CGFloat) -> ([CGRect], CGFloat) { var out = Array(repeating: CGRect.zero, count: d.names.count); let gap: CGFloat = 10, lead: CGFloat = d.arrows.contains { !$0.says.isEmpty } ? 42 : 28; var y: CGFloat = 2
        for r in d.rows { let each = min((width - gap * CGFloat(r.count - 1)) / CGFloat(r.count), 190), all = each * CGFloat(r.count) + gap * CGFloat(r.count - 1); let tall = r.map { i in ceil((d.names[i] as NSString).boundingRect(with: CGSize(width: max(20, each - 16), height: 200), options: .usesLineFragmentOrigin, attributes: [.font: NSFont.preferredFont(forTextStyle: .callout)]).height) }.max() ?? 16; var x = (width - all) / 2
            for i in r { out[i] = CGRect(x: x, y: y, width: each, height: min(tall, 80) + 14); x += each + gap }; y += min(tall, 80) + 14 + lead }
        return (out, y - lead + 4) }
}
struct AnswerChart: View {
    let b: AnswerBlock; let chart: AnswerBlock.Chart
    private let colours: [Color] = [Color.folioAccent, Color.primary, Color.secondary, Color.folioAccent.opacity(0.6), Color.primary.opacity(0.6), Color.secondary.opacity(0.6)]
    private var labelled: Bool { chart.names.count * chart.series.count <= 12 }
    // In small parts with their types written out: as one expression, the compiler of Xcode 26 gives up on it.
    private var marks: some View {
        Chart { ForEach(chart.series, id: \.name) { s in ForEach(Array(s.values.enumerated()), id: \.offset) { i, v in
            if chart.line { line(chart.names[i], v, s.name) } else { bar(chart.names[i], v, s.name) } } } }
    }
    private func line(_ name: String, _ value: Double, _ series: String) -> some ChartContent {
        let by: PlottableValue<String> = .value("Series", series)
        return LineMark(x: .value("", name), y: .value(chart.unit, value)).foregroundStyle(by: by).lineStyle(by: by).symbol(by: by)
    }
    private func bar(_ name: String, _ value: Double, _ series: String) -> some ChartContent {
        let by: PlottableValue<String> = .value("Series", series)
        return BarMark(x: .value("", name), y: .value(chart.unit, value)).foregroundStyle(by: by).position(by: by)
            .annotation(position: .top, spacing: 2) { if labelled { Text(value.formatted()).font(.caption2).foregroundStyle(.secondary) } }
    }
    var body: some View {
        marks
            .chartForegroundStyleScale(domain: chart.series.map(\.name), range: colours)
            .chartXScale(domain: chart.names).chartYAxisLabel(chart.unit).chartLegend(chart.series.count > 1 || !chart.series[0].name.isEmpty ? .visible : .hidden).chartLegend(position: .bottom, alignment: .leading).frame(height: 190)
            .accessibilityLabel((chart.line ? "Line chart" : "Bar chart") + (b.text.isEmpty ? "" : ", \(b.text)"))
    }
}

// MARK: Sections

/// Draws the blocks of a section. Links go to `folio-source://`, which the panel turns into the passage.
struct AnswerBlocks: View {
    let blocks: [AnswerBlock]
    var body: some View { VStack(alignment: .leading, spacing: 8) { ForEach(Array(blocks.enumerated()), id: \.offset) { i, b in AnswerBlockView(b: b, at: i); if b.more > 0 { Label("\(b.more) more \(b.part == "TABLE" ? "rows" : "lines") are not shown", systemImage: "exclamationmark.triangle").font(.caption).foregroundStyle(.folioDanger) } } }.frame(maxWidth: .infinity, alignment: .leading) }
    static func words(_ runs: [AnswerRun], serif: Bool = false) -> AttributedString {
        runs.reduce(into: AttributedString()) { out, r in
            if let c = r.cite { for (i, a) in c.enumerated() { if i > 0 { out += AttributedString(" ") }; var s = AttributedString(a); s.link = URL(string: "folio-source://\(a)"); s.font = .caption.weight(.semibold); out += s }; return }
            var s = AttributedString(r.t)
            // Plain words take the face of where they stand, so a heading stays a heading.
            if r.m != nil || r.c == true || serif || r.b == true || r.i == true {
                var f: Font = r.m != nil ? .system(.body, design: .serif).italic() : r.c == true ? .system(.callout, design: .monospaced) : serif ? .system(.body, design: .serif) : .body
                if r.b == true { f = f.weight(.semibold) }; if r.i == true { f = f.italic() }; s.font = f }
            out += s }
    }
}
struct AnswerBlockView: View {
    let b: AnswerBlock; var at = 0
    @State private var plain = false
    var body: some View {
        switch b.part {
        case "HEADING": Text(AnswerBlocks.words(b.runs ?? [])).font(.system(b.level <= 2 ? .title3 : .headline, design: .serif).weight(.semibold)).accessibilityAddTraits(.isHeader)
        case "LIST": VStack(alignment: .leading, spacing: 4) { ForEach(Array((b.items ?? []).enumerated()), id: \.offset) { n, i in HStack(alignment: .firstTextBaseline, spacing: 6) { Text(b.level > 0 && i.depth == 0 ? "\(b.level + (b.items ?? [])[..<n].filter { $0.depth == 0 }.count)." : i.depth == 0 ? "•" : "–").foregroundStyle(.secondary).monospacedDigit(); line(i.runs) }.padding(.leading, CGFloat(i.depth) * 16) } }
        case "EQUATION": if let m = b.math { MathView(tree: m, spoken: b.plain) }
        case "TABLE": table(b.rows ?? [])
        case "CHART": if let c = b.chart { VStack(alignment: .leading, spacing: 4) { if !b.text.isEmpty { Text(b.text).font(.callout) }; AnswerChart(b: b, chart: c); flip("Show the Numbers")
            if plain { Grid(alignment: .trailing, horizontalSpacing: 14, verticalSpacing: 4) { GridRow { Text(""); ForEach(c.names, id: \.self) { Text($0).foregroundStyle(.secondary) } }; ForEach(c.series, id: \.name) { s in GridRow { Text(s.name).gridColumnAlignment(.leading); ForEach(Array(s.values.enumerated()), id: \.offset) { Text($1.formatted()).monospacedDigit() } } } }.font(.callout) } } }
        case "DIAGRAM": if let d = b.diagram { VStack(alignment: .leading, spacing: 4) { AnswerDiagram(d: d, spoken: b.plain); flip("Show as a List"); if plain { Text(b.plain).font(.callout).textSelection(.enabled) } } }
        case "LIVE": if let l = b.live { LiveFigureView(start: l, block: at) } else { Text(b.text).font(.system(.callout, design: .monospaced)) }
        case "QUOTE": HStack(alignment: .top, spacing: 10) { Rectangle().fill(Color.folioAccent).frame(width: 2); Text(AnswerBlocks.words(b.runs ?? [], serif: true)).textSelection(.enabled).fixedSize(horizontal: false, vertical: true) }.fixedSize(horizontal: false, vertical: true)
        case "CODE": ScrollView(.horizontal) { Text(b.text).font(.system(.callout, design: .monospaced)).textSelection(.enabled).padding(8) }.background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 6))
        case "CALCULATION": line(b.runs ?? []).monospacedDigit().padding(.horizontal, 10).padding(.vertical, 6).frame(maxWidth: .infinity, alignment: .leading).background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 6))
        case "EXAMPLE", "DETAIL", "QUESTION", "CAUTION": VStack(alignment: .leading, spacing: 2) { Text(b.part == "EXAMPLE" ? "Example" : b.part == "DETAIL" ? "More detail" : b.part == "QUESTION" ? "A question for you" : b.label ?? "Not settled").font(.caption).foregroundStyle(b.part == "CAUTION" ? Color.orange : .secondary); line(b.runs ?? []) }
        default: line(b.runs ?? [])
        }
    }
    private func line(_ r: [AnswerRun]) -> some View { Text(AnswerBlocks.words(r)).textSelection(.enabled).lineSpacing(2).fixedSize(horizontal: false, vertical: true) }
    private func flip(_ t: String) -> some View { Button(plain ? "Hide" : t) { plain.toggle() }.buttonStyle(.link).font(.caption) }
    private func table(_ rows: [[[AnswerRun]]]) -> some View {
        let number = (rows.first ?? []).indices.map { k in k > 0 && rows.dropFirst().filter { Double(($0[k].map(\.t).joined()).trimmingCharacters(in: CharacterSet(charactersIn: "% $−-")).components(separatedBy: " ")[0]) != nil }.count * 2 > rows.count - 1 }
        return ScrollView(.horizontal, showsIndicators: false) { Grid(alignment: .topLeading, horizontalSpacing: 14, verticalSpacing: 5) { ForEach(Array(rows.enumerated()), id: \.offset) { i, r in
            if i > 0 { Divider().gridCellUnsizedAxes(.horizontal) }
            GridRow { ForEach(Array(r.enumerated()), id: \.offset) { k, c in Text(AnswerBlocks.words(c)).font(.callout).monospacedDigit().foregroundStyle(i == 0 ? .secondary : .primary).frame(maxWidth: 190, alignment: number[k] ? .trailing : .leading).gridColumnAlignment(number[k] ? .trailing : .leading).fixedSize(horizontal: false, vertical: true) } } } } }
    }
}
struct AnswerRemarks: View { let remarks: [AnswerDoc.Remark]
    var body: some View { ForEach(remarks, id: \.self) { r in Label { Text(r.text) } icon: { Image(systemName: r.sign) }.font(.caption).foregroundStyle(r.kind == "TROUBLE" ? Color.red : .secondary).accessibilityElement(children: .ignore).accessibilityLabel(r.spoken) } } }
