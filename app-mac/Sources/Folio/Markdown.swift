import AppKit

/// What one line of a note is. The stored text stays plain Markdown, exactly as every other Folio reads it.
enum Block: Equatable {
    case body, heading(Int), quote, bullet(Int), ordered(Int), task(Int, Bool), code, fence, rule, table, math(String), figure(String)

    private static let headingPattern = try! NSRegularExpression(pattern: "^(#{1,6})[ \\t]+(?=\\S)")
    private static let quotePattern = try! NSRegularExpression(pattern: "^[ \\t]{0,3}>[ \\t]?")
    private static let taskPattern = try! NSRegularExpression(pattern: "^([ \\t]*)[-*+][ \\t]+\\[([ xX])\\][ \\t]+")
    private static let bulletPattern = try! NSRegularExpression(pattern: "^([ \\t]*)[-*+][ \\t]+")
    private static let orderedPattern = try! NSRegularExpression(pattern: "^([ \\t]*)\\d{1,9}[.)][ \\t]+")
    private static let rulePattern = try! NSRegularExpression(pattern: "^[ \\t]{0,3}([-*_])[ \\t]*(?:\\1[ \\t]*){2,}$")
    private static let figurePattern = try! NSRegularExpression(pattern: "^\\s*\\[([^\\]\\n]*)\\]\\(folio://stroke/([a-zA-Z0-9._-]+)\\)\\s*$")
    private static let mathPattern = try! NSRegularExpression(pattern: "^\\s*\\$\\$(.+?)\\$\\$\\s*$")

    /// The kind of a line outside a code fence, with the length of its leading marker.
    static func parse(_ line: String) -> (Block, Int) {
        let all = NSRange(location: 0, length: (line as NSString).length), s = line as NSString
        func match(_ r: NSRegularExpression) -> NSTextCheckingResult? { r.firstMatch(in: line, range: all) }
        func indent(_ m: NSTextCheckingResult) -> Int { s.substring(with: m.range(at: 1)).reduce(0) { $0 + ($1 == "\t" ? 2 : 1) } / 2 }
        guard let first = line.first(where: { $0 != " " && $0 != "\t" }) else { return (.body, 0) }
        switch first {
        case "#": if let m = match(headingPattern) { return (.heading(m.range(at: 1).length), m.range.length) }
        case ">": if let m = match(quotePattern) { return (.quote, m.range.length) }
        case "-", "*", "+", "_":
            if match(rulePattern) != nil { return (.rule, 0) }
            if let m = match(taskPattern) { return (.task(indent(m), s.substring(with: m.range(at: 2)) != " "), m.range.length) }
            if let m = match(bulletPattern) { return (.bullet(indent(m)), m.range.length) }
        case "0"..."9": if let m = match(orderedPattern) { return (.ordered(indent(m)), m.range.length) }
        case "[": if let m = match(figurePattern) { return (.figure(s.substring(with: m.range(at: 2))), 0) }
        case "$": if let m = match(mathPattern) { return (.math(s.substring(with: m.range(at: 1))), 0) }
        case "|": return (.table, 0)
        default: break
        }
        return (.body, 0)
    }
}

enum Inline {
    enum Kind { case bold, italic, strike, code, link(String), math, footnote }
    struct Span { let kind: Kind; let whole: NSRange; let content: NSRange }
    private static let patterns: [(NSRegularExpression, (NSTextCheckingResult, NSString) -> Kind)] = [
        (try! NSRegularExpression(pattern: "`([^`\\n]+)`"), { _, _ in .code }),
        (try! NSRegularExpression(pattern: "(?<![\\\\$])\\$([^\\s$](?:[^$\\n]*[^\\s$\\\\])?)\\$(?![\\d$])"), { _, _ in .math }),
        (try! NSRegularExpression(pattern: "\\[([^\\]\\n]*)\\]\\(([^)\\s]+)\\)"), { m, s in .link(s.substring(with: m.range(at: 2))) }),
        (try! NSRegularExpression(pattern: "\\[\\^([A-Za-z0-9_-]+)\\]"), { _, _ in .footnote }),
        (try! NSRegularExpression(pattern: "(?<![~\\\\])~~(?=\\S)([^\\n]+?)(?<=\\S)~~(?!~)"), { _, _ in .strike }),
        (try! NSRegularExpression(pattern: "(?<![\\w*\\\\])\\*\\*(?=\\S)([^\\n]+?)(?<=\\S)\\*\\*(?![\\w*])"), { _, _ in .bold }),
        (try! NSRegularExpression(pattern: "(?<![\\w_\\\\])__(?=\\S)([^\\n]+?)(?<=\\S)__(?![\\w_])"), { _, _ in .bold }),
        (try! NSRegularExpression(pattern: "(?<![\\w*\\\\])\\*(?=[^\\s*])([^*\\n]+?)(?<=[^\\s*])\\*(?![\\w*])"), { _, _ in .italic }),
        (try! NSRegularExpression(pattern: "(?<![\\w_\\\\])_(?=[^\\s_])([^_\\n]+?)(?<=[^\\s_])_(?![\\w_])"), { _, _ in .italic }),
    ]
    private static let triggers = CharacterSet(charactersIn: "`$[*_~")
    static func spans(_ line: String) -> [Span] {
        guard line.rangeOfCharacter(from: triggers) != nil else { return [] }
        let s = line as NSString, all = NSRange(location: 0, length: s.length)
        var found: [Span] = [], opaque: [NSRange] = []
        for (pattern, kind) in patterns {
            for m in pattern.matches(in: line, range: all) where !opaque.contains(where: { NSIntersectionRange($0, m.range).length > 0 && !NSLocationInRange(m.range.location, $0) || NSLocationInRange(m.range.location, $0) }) {
                let k = kind(m, s)
                found.append(Span(kind: k, whole: m.range, content: m.range(at: 1)))
                switch k { case .code, .math, .footnote: opaque.append(m.range)
                case .link: opaque.append(NSRange(location: NSMaxRange(m.range(at: 1)), length: NSMaxRange(m.range) - NSMaxRange(m.range(at: 1))))
                default: break }
            }
        }
        return found
    }
}

/// Code fences of a whole note. Recomputed only when a fence can have changed.
struct Fences: Equatable {
    private(set) var ranges: [NSRange] = []
    private var unclosed = false
    init(_ text: NSString) {
        var at = 0, open: Int?
        while at < text.length {
            let hit = text.range(of: "```", options: .literal, range: NSRange(location: at, length: text.length - at))
            if hit.location == NSNotFound { break }
            let line = text.lineRange(for: hit)
            if text.substring(with: NSRange(location: line.location, length: hit.location - line.location)).allSatisfy({ $0 == " " }) {
                if let start = open { ranges.append(NSRange(location: start, length: NSMaxRange(line) - start)); open = nil } else { open = line.location }
            }
            at = max(NSMaxRange(line), hit.location + 3)
        }
        if let start = open { unclosed = true; ranges.append(NSRange(location: start, length: text.length - start + 1)) }
    }
    func state(_ line: NSRange) -> Block? {
        guard let at = ranges.firstIndex(where: { NSLocationInRange(line.location, $0) }) else { return nil }
        let r = ranges[at], closing = !(unclosed && at == ranges.count - 1) && NSMaxRange(line) >= NSMaxRange(r)
        return line.location == r.location || closing ? .fence : .code
    }
}

@MainActor struct Typography: Equatable {
    var face = Face.system, size: CGFloat = 17
    enum Face: String, CaseIterable, Identifiable { case system, serif, rounded, mono
        var id: String { rawValue }
        var name: String { switch self { case .system: "System"; case .serif: "Serif"; case .rounded: "Rounded"; case .mono: "Monospaced" } }
        var design: NSFontDescriptor.SystemDesign { switch self { case .system: .default; case .serif: .serif; case .rounded: .rounded; case .mono: .monospaced } }
    }
    func font(_ size: CGFloat, _ weight: NSFont.Weight = .regular, italic: Bool = false) -> NSFont {
        let base = NSFont.systemFont(ofSize: size, weight: weight)
        var d = base.fontDescriptor.withDesign(face.design) ?? base.fontDescriptor
        if italic { d = d.withSymbolicTraits(d.symbolicTraits.union(.italic)) }
        return NSFont(descriptor: d, size: size) ?? base
    }
    var body: NSFont { font(size) }
    func code(_ scale: CGFloat = 0.9) -> NSFont { .monospacedSystemFont(ofSize: size * scale, weight: .regular) }
    func heading(_ level: Int) -> NSFont {
        // Headings are set in a serif, as on the tablet, unless the person chose a face of their own for the whole page.
        let t = face == .system ? Typography(face: .serif, size: size) : self
        return switch level { case 1: t.font(size * 1.6, .semibold); case 2: t.font(size * 1.25, .semibold); case 3: t.font(size * 1.1, .semibold); default: font(size, .semibold) }
    }
}

/// Drawing notes for a paragraph that text alone cannot express.
final class Decoration: NSObject {
    let block: Block, active: Bool, figure: FigureImage?
    init(_ block: Block, active: Bool, figure: FigureImage? = nil) { self.block = block; self.active = active; self.figure = figure }
}
/// Something drawn in place of its source: a formula or live handwriting.
final class FigureImage: NSObject {
    let size: CGSize; let draw: (CGContext, CGRect, NSAppearance) -> Void
    init(size: CGSize, draw: @escaping (CGContext, CGRect, NSAppearance) -> Void) { self.size = size; self.draw = draw }
}
extension NSAttributedString.Key {
    static let folioBlock = NSAttributedString.Key("FolioBlock")
    static let folioInline = NSAttributedString.Key("FolioInline")
}

/// Styles one paragraph for display. The storage is never changed, so undo, copy and saving only ever see the note's own text.
@MainActor final class MarkdownStyler {
    var type = Typography()
    var math: ((String, Bool) -> FigureImage?)?
    var figure: ((String) -> FigureImage?)?

    static let hidden: [NSAttributedString.Key: Any] = [.font: NSFont.systemFont(ofSize: 0.01), .foregroundColor: NSColor.clear]

    /// The width a line of text gets, so a table row knows how much room its cells have.
    var measure: CGFloat = 580
    /// One row of a table, drawn in equal columns. Cell text wraps, and the row is as tall as its tallest cell.
    private func tableRow(_ cells: [String], heading: Bool) -> FigureImage {
        let em = type.size, pad = em * 0.55, across = max(1, cells.count)
        let font = heading ? type.font(em * 0.88, .semibold) : type.font(em * 0.92)
        let column = max(40, measure / CGFloat(across))
        let texts: [NSAttributedString] = cells.map { cell in
            let out = NSMutableAttributedString(string: cell, attributes: [.font: font, .foregroundColor: heading ? NSColor.secondaryLabelColor : NSColor.labelColor])
            for span in Inline.spans(cell) { inline(span, in: out, line: cell, font: font, active: false) }
            return out
        }
        let tallest = texts.map { ceil($0.boundingRect(with: CGSize(width: column - pad * 2, height: 4000), options: [.usesLineFragmentOrigin, .usesFontLeading]).height) }.max() ?? em
        let height = max(em * 1.2, tallest) + em * 0.72
        return FigureImage(size: CGSize(width: 0, height: height)) { context, rect, appearance in
            appearance.performAsCurrentDrawingAppearance {
                NSGraphicsContext.saveGraphicsState(); defer { NSGraphicsContext.restoreGraphicsState() }
                NSGraphicsContext.current = NSGraphicsContext(cgContext: context, flipped: true)
                let each = rect.width / CGFloat(across)
                for (i, text) in texts.enumerated() {
                    text.draw(with: CGRect(x: rect.minX + CGFloat(i) * each + pad, y: rect.minY + em * 0.36, width: each - pad * 2, height: rect.height - em * 0.5), options: [.usesLineFragmentOrigin, .usesFontLeading])
                }
                (heading ? NSColor.tertiaryLabelColor : NSColor.separatorColor).setFill()
                CGRect(x: rect.minX, y: rect.maxY - 1, width: rect.width, height: 1).fill()
            }
        }
    }
    func display(_ source: NSAttributedString, fenced: Block?, active: Bool, heading: Bool = false) -> NSAttributedString {
        let out = NSMutableAttributedString(attributedString: source)
        let s = source.string as NSString
        let full = NSRange(location: 0, length: s.length)
        let body = s.hasSuffix("\n") ? NSRange(location: 0, length: s.length - 1) : full
        let line = s.substring(with: body)
        let (block, marker) = fenced.map { ($0, 0) } ?? Block.parse(line)
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineHeightMultiple = 1.22
        paragraph.paragraphSpacing = type.size * 0.42
        var font = type.body, color = NSColor.labelColor, decoration: Decoration?
        let em = type.size
        // An empty line separates paragraphs. It is drawn shorter than a line of text so the page keeps an even rhythm.
        if body.length == 0, fenced == nil { paragraph.lineHeightMultiple = 1; paragraph.minimumLineHeight = em * 0.7; paragraph.maximumLineHeight = em * 0.7; paragraph.paragraphSpacing = 0 }
        switch block {
        case .heading(let level):
            font = type.heading(level); paragraph.lineHeightMultiple = 1.08
            paragraph.paragraphSpacingBefore = em * (level == 1 ? 1.1 : 0.9); paragraph.paragraphSpacing = em * 0.3
        case .quote:
            color = .secondaryLabelColor; font = type.font(em, italic: type.face == .serif)
            paragraph.headIndent = em * 1.2; paragraph.firstLineHeadIndent = em * 1.2; paragraph.paragraphSpacing = em * 0.1
            decoration = Decoration(block, active: active)
        case .bullet(let depth), .task(let depth, _), .ordered(let depth):
            let indent = em * 1.5 * CGFloat(depth + 1)
            paragraph.headIndent = indent; paragraph.paragraphSpacing = em * 0.16
            paragraph.firstLineHeadIndent = active ? max(0, indent - markerWidth(s.substring(to: marker))) : indent
            if case .ordered = block { paragraph.firstLineHeadIndent = max(0, indent - markerWidth(s.substring(to: marker))) }
            else if !active { decoration = Decoration(block, active: false) }
            if case .task(_, true) = block { color = .secondaryLabelColor }
        case .code, .fence:
            font = type.code(); paragraph.lineHeightMultiple = 1.2; paragraph.paragraphSpacing = 0
            paragraph.headIndent = em * 0.9; paragraph.firstLineHeadIndent = em * 0.9; paragraph.tailIndent = -em * 0.9
            paragraph.lineBreakMode = .byCharWrapping
            if block == .fence { color = active ? .tertiaryLabelColor : .clear; if !active { paragraph.maximumLineHeight = em * 0.7; paragraph.minimumLineHeight = em * 0.7 } }
            decoration = Decoration(block, active: active)
        case .table:
            paragraph.paragraphSpacing = 0
            if active { font = type.code(0.86) }
            else if Table.isRule(line) {
                // The row of dashes only says where the heading ends. The heading row draws that line itself.
                font = .systemFont(ofSize: 0.01); color = .clear; paragraph.lineHeightMultiple = 1; paragraph.minimumLineHeight = 0.01; paragraph.maximumLineHeight = 0.01
            } else {
                let row = tableRow(Table.cells(line), heading: heading)
                decoration = Decoration(block, active: false, figure: row)
                font = .systemFont(ofSize: 0.01); color = .clear
                paragraph.lineHeightMultiple = 1; paragraph.minimumLineHeight = row.size.height; paragraph.maximumLineHeight = row.size.height
            }
        case .rule: if !active { color = .clear }; decoration = Decoration(block, active: active)
        case .math(let source):
            if !active, let image = math?(source, true) {
                decoration = Decoration(block, active: false, figure: image); color = .clear; font = .systemFont(ofSize: 0.01)
                paragraph.lineHeightMultiple = 1; paragraph.minimumLineHeight = image.size.height + em * 0.8; paragraph.alignment = .center
            } else { font = type.code() }
        case .figure(let id):
            if let image = figure?(id) {
                decoration = Decoration(block, active: active, figure: image)
                paragraph.lineHeightMultiple = 1; paragraph.alignment = .center
                paragraph.minimumLineHeight = image.size.height + em * 1.9; paragraph.paragraphSpacingBefore = em * 0.4
            }
            font = type.font(em * 0.76); color = .secondaryLabelColor
        case .body: break
        }
        out.addAttributes([.font: font, .foregroundColor: color, .paragraphStyle: paragraph], range: full)
        if let decoration { out.addAttribute(.folioBlock, value: decoration, range: full) }
        if marker > 0 {
            let m = NSRange(location: 0, length: marker)
            if case .ordered = block { out.addAttribute(.foregroundColor, value: NSColor.secondaryLabelColor, range: m) }
            else if active { out.addAttribute(.foregroundColor, value: NSColor.tertiaryLabelColor, range: m) }
            else { out.addAttributes(Self.hidden, range: m) }
        }
        // A table row that is drawn as a row keeps its source out of sight, marks and all.
        switch block { case .code, .fence, .math, .rule: return out; case .table where !active: return out; default: break }
        for span in Inline.spans(line) where span.whole.location >= marker { inline(span, in: out, line: line, font: font, active: active, caption: block.isFigure && !active) }
        return out
    }

    private func inline(_ span: Inline.Span, in out: NSMutableAttributedString, line: String, font: NSFont, active: Bool, caption: Bool = false) {
        let s = line as NSString
        let before = NSRange(location: span.whole.location, length: span.content.location - span.whole.location)
        let after = NSRange(location: NSMaxRange(span.content), length: NSMaxRange(span.whole) - NSMaxRange(span.content))
        func traits(_ t: NSFontDescriptor.SymbolicTraits) {
            out.enumerateAttribute(.font, in: span.content) { value, range, _ in
                let f = value as? NSFont ?? font
                out.addAttribute(.font, value: NSFont(descriptor: f.fontDescriptor.withSymbolicTraits(f.fontDescriptor.symbolicTraits.union(t)), size: f.pointSize) ?? f, range: range)
            }
        }
        switch span.kind {
        case .bold: traits(.bold)
        case .italic: traits(.italic)
        case .strike: out.addAttributes([.strikethroughStyle: NSUnderlineStyle.single.rawValue, .strikethroughColor: NSColor.secondaryLabelColor, .foregroundColor: NSColor.secondaryLabelColor], range: span.content)
        case .code: out.addAttributes([.font: type.code(), .backgroundColor: NSColor.quaternarySystemFill], range: span.content)
        case .link where caption: break
        case .link(let uri):
            out.addAttribute(.foregroundColor, value: uri.hasPrefix("folio://") ? NSColor.folioAccent : NSColor.linkColor, range: span.content)
            if !active { out.addAttributes([.underlineStyle: NSUnderlineStyle.single.rawValue, .underlineColor: NSColor.folioAccent.withAlphaComponent(0.3)], range: span.content) }
        case .math:
            if !active, let image = math?(s.substring(with: span.content), false) {
                out.addAttributes(Self.hidden, range: span.whole)
                let last = NSRange(location: NSMaxRange(span.whole) - 1, length: 1)
                out.addAttributes([.kern: image.size.width, .folioInline: image], range: last)
                return
            }
            out.addAttribute(.font, value: type.code(), range: span.content)
        case .footnote:
            out.addAttributes([.font: type.font(type.size * 0.72), .baselineOffset: type.size * 0.32, .foregroundColor: NSColor.folioAccent], range: span.content)
        }
        for marker in [before, after] where marker.length > 0 {
            if active { out.addAttribute(.foregroundColor, value: NSColor.tertiaryLabelColor, range: marker) }
            else { out.addAttributes(Self.hidden, range: marker) }
        }
    }

    private func markerWidth(_ marker: String) -> CGFloat { (marker as NSString).size(withAttributes: [.font: type.body]).width }
}

/// Draws bars, bullets, boxes and figures behind or in place of a paragraph's text.
final class FolioFragment: NSTextLayoutFragment {
    private var decoration: Decoration? {
        guard let p = textElement as? NSTextParagraph, p.attributedString.length > 0 else { return nil }
        return p.attributedString.attribute(.folioBlock, at: 0, effectiveRange: nil) as? Decoration
    }
    private var width: CGFloat { textLayoutManager?.textContainer?.size.width ?? layoutFragmentFrame.width }
    override var renderingSurfaceBounds: CGRect {
        let base = super.renderingSurfaceBounds
        return base.union(CGRect(x: -layoutFragmentFrame.minX - 4, y: -2, width: width + 8, height: layoutFragmentFrame.height + 4))
    }
    override func draw(at point: CGPoint, in context: CGContext) {
        let frame = layoutFragmentFrame, left = point.x - frame.minX
        let appearance = NSAppearance.currentDrawing()
        let first = textLineFragments.first?.typographicBounds ?? CGRect(origin: .zero, size: frame.size)
        func draw(_ body: () -> Void) { context.saveGState(); body(); context.restoreGState() }
        if let d = decoration {
            let em = (textElement as? NSTextParagraph).flatMap { $0.attributedString.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle }?.headIndent ?? 0
            let spacing = (textElement as? NSTextParagraph).flatMap { $0.attributedString.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle }?.paragraphSpacing ?? 0
            let lineY = point.y + first.midY
            switch d.block {
            case .quote: draw {
                context.setFillColor(NSColor.folioAccent.withAlphaComponent(0.55).cgColor)
                context.fill(CGRect(x: left + 2, y: point.y, width: 3, height: frame.height + spacing)) }
            case .code, .fence: draw {
                context.setFillColor(NSColor.quaternarySystemFill.cgColor)
                context.fill(CGRect(x: left, y: point.y, width: width, height: frame.height)) }
            case .bullet(let depth): draw {
                let r: CGFloat = 2.6, x = left + em - 13
                let dot = CGRect(x: x - r, y: lineY - r + 1, width: r * 2, height: r * 2)
                if depth % 2 == 0 { context.setFillColor(NSColor.secondaryLabelColor.cgColor); context.fillEllipse(in: dot) }
                else { context.setStrokeColor(NSColor.secondaryLabelColor.cgColor); context.setLineWidth(1.2); context.strokeEllipse(in: dot) } }
            case .task(_, let done): draw {
                let name = done ? "checkmark.circle.fill" : "circle"
                let config = NSImage.SymbolConfiguration(pointSize: 15, weight: .regular).applying(.init(hierarchicalColor: done ? NSColor.folioAccent : .secondaryLabelColor))
                if let image = NSImage(systemSymbolName: name, accessibilityDescription: nil)?.withSymbolConfiguration(config) {
                    let box = CGRect(x: left + em - 22, y: lineY - image.size.height / 2 + 1, width: image.size.width, height: image.size.height)
                    NSGraphicsContext.saveGraphicsState()
                    NSGraphicsContext.current = NSGraphicsContext(cgContext: context, flipped: true)
                    image.draw(in: box, from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
                    NSGraphicsContext.restoreGraphicsState()
                } }
            case .rule where !d.active: draw {
                context.setFillColor(NSColor.separatorColor.cgColor); context.fill(CGRect(x: left, y: lineY, width: width, height: 1)) }
            case .table: if let row = d.figure { draw { row.draw(context, CGRect(x: left, y: point.y, width: width, height: frame.height), appearance) } }
            case .math, .figure: if let image = d.figure { draw {
                let scale = min(1, width / image.size.width), w = image.size.width * scale, h = image.size.height * scale
                let y = d.block.isFigure ? point.y + 6 : point.y + (first.height - h) / 2
                image.draw(context, CGRect(x: left + (width - w) / 2, y: y, width: w, height: h), appearance) } }
            default: break
            }
        }
        super.draw(at: point, in: context)
        for line in textLineFragments {
            line.attributedString.enumerateAttribute(.folioInline, in: line.characterRange) { value, range, _ in
                guard let image = value as? FigureImage else { return }
                let at = line.locationForCharacter(at: range.location)
                let box = CGRect(x: point.x + line.typographicBounds.minX + at.x, y: point.y + line.typographicBounds.minY + at.y - image.size.height * 0.74, width: image.size.width, height: image.size.height)
                draw { image.draw(context, box, appearance) }
            }
        }
    }
}
extension Block { var isFigure: Bool { if case .figure = self { true } else { false } } }

enum Table {
    /// The cells of one row, without the bars around them. `\|` is a bar inside a cell.
    static func cells(_ line: String) -> [String] {
        var t = Substring(line.trimmingCharacters(in: .whitespacesAndNewlines))
        if t.hasPrefix("|") { t = t.dropFirst() }
        if t.hasSuffix("|"), !t.hasSuffix("\\|") { t = t.dropLast() }
        var out: [String] = [], cell = "", escaped = false
        for c in t {
            if escaped { if c != "|" { cell.append("\\") }; cell.append(c); escaped = false }
            else if c == "\\" { escaped = true }
            else if c == "|" { out.append(cell); cell = "" }
            else { cell.append(c) }
        }
        if escaped { cell.append("\\") }
        out.append(cell)
        return out.map { $0.trimmingCharacters(in: .whitespaces) }
    }
    /// The row of dashes under the heading row.
    static func isRule(_ line: String) -> Bool {
        let c = cells(line)
        return !c.isEmpty && c.allSatisfy { $0.range(of: "^:?-+:?$", options: .regularExpression) != nil }
    }
}
