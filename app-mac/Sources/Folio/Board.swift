import AppKit
import SwiftUI

struct BoardState: Decodable, Equatable {
    struct Card: Decodable, Equatable { let id, title, words, state, name: String; var x, y: Int; let link: String? }
    struct Line: Decodable, Equatable { let from, to, why: String }
    let none: Bool; let text: String; let unread: Int?; var cards: [Card]?; let lines, hints: [Line]?
}

/// Cards that stand for passages, notes and handwriting elsewhere. A change is one step of this note\u{2019}s own words, and moves nothing but this note.
@MainActor final class BoardController: NSViewController {
    let session: NoteSession
    private let editor: EditorController
    private unowned let workspace: WorkspaceController
    private(set) var state: BoardState?
    private let canvas = BoardView(), scroll = NSScrollView(), bar = NSStackView()
    private var read: String?
    private var watch: [NSObjectProtocol] = []
    private(set) var chosen: String?
    private(set) var line: BoardState.Line?
    private var joining: String?
    private var suggest = false
    private var placed = false

    init(_ session: NoteSession, editor: EditorController, workspace: WorkspaceController) { self.session = session; self.editor = editor; self.workspace = workspace; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }
    override func loadView() {
        editor.loadViewIfNeeded(); let v = NSView(); view = v; canvas.board = self; canvas.frame = NSRect(x: 0, y: 0, width: 3000, height: 2200)
        scroll.documentView = canvas; scroll.hasVerticalScroller = true; scroll.hasHorizontalScroller = true; scroll.autohidesScrollers = true; scroll.allowsMagnification = true; scroll.minMagnification = 0.1; scroll.maxMagnification = 3; scroll.backgroundColor = .windowBackgroundColor
        bar.orientation = .horizontal; bar.spacing = 8; bar.edgeInsets = NSEdgeInsets(top: 8, left: 14, bottom: 8, right: 14); let back = NSVisualEffectView(); back.material = .popover; back.state = .active; back.wantsLayer = true; back.layer?.cornerRadius = 12; back.layer?.masksToBounds = true
        for (x, p) in [(scroll, v), (back, v), (bar, back)] as [(NSView, NSView)] { x.translatesAutoresizingMaskIntoConstraints = false; p.addSubview(x) }
        NSLayoutConstraint.activate([scroll.leadingAnchor.constraint(equalTo: v.leadingAnchor), scroll.trailingAnchor.constraint(equalTo: v.trailingAnchor), scroll.topAnchor.constraint(equalTo: v.topAnchor), scroll.bottomAnchor.constraint(equalTo: v.bottomAnchor), back.centerXAnchor.constraint(equalTo: v.centerXAnchor), back.bottomAnchor.constraint(equalTo: v.bottomAnchor, constant: -18), back.widthAnchor.constraint(lessThanOrEqualTo: v.widthAnchor, constant: -24), bar.leadingAnchor.constraint(equalTo: back.leadingAnchor), bar.trailingAnchor.constraint(equalTo: back.trailingAnchor), bar.topAnchor.constraint(equalTo: back.topAnchor), bar.bottomAnchor.constraint(equalTo: back.bottomAnchor)])
        follow(); reload()
    }
    func close() { watch.forEach(NotificationCenter.default.removeObserver); watch = []; view.removeFromSuperview(); removeFromParent() }
    /// Typing in the list beside the board announces itself. Undo does not while the words are in no window, so the note is told here, or it would not be saved.
    private func follow() { let here = NotificationCenter.default
        watch = [here.addObserver(forName: NSText.didChangeNotification, object: editor.text, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.reload() } }] + [Notification.Name.NSUndoManagerDidUndoChange, .NSUndoManagerDidRedoChange].map { n in here.addObserver(forName: n, object: session.undo, queue: .main) { [weak self] _ in MainActor.assumeIsolated { guard let self, self.editor.liveText != self.read else { return }; self.session.typed(in: self.editor); self.reload() } } } + [here.addObserver(forName: .documentChanged, object: session, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.reload() } }] }
    override func viewDidLayout() { super.viewDidLayout(); if !placed, state?.cards?.isEmpty == false, view.bounds.width > 50 { placed = true; showAll(nil) } }

    /// The words of the note as they are now.
    var written: String { editor.liveText }
    private func reload() { let text = editor.liveText; guard text != read else { return }; read = text
        Task { let s: BoardState? = try? await workspace.library.call("board", ["id": .string(session.id), "text": .string(text)], timeout: 10); if let s, read == text { take(s) } } }
    private func take(_ s: BoardState) { state = s; if !(s.cards ?? []).contains(where: { $0.id == chosen }) { chosen = nil }; if let l = line { line = s.lines?.first { $0.from == l.from && $0.to == l.to } }; canvas.fit(); tools(); view.needsLayout = true }
    /// The helper works out the new words and the editor puts them in as one step.
    func change(_ what: String, _ more: [String: JSON], named: String, then: ((BoardState) -> Void)? = nil) { let before = editor.liveText
        Task { do { let s: BoardState = try await workspace.library.call("boardDo", .object(more.merging(["id": .string(session.id), "text": .string(before), "do": .string(what)]) { $1 }), timeout: 10); guard editor.liveText == before else { reload(); return }
            if s.text != before { editor.text.breakUndoCoalescing(); editor.text.replace(NSRange(location: 0, length: (before as NSString).length), with: s.text, select: NSRange(location: 0, length: 0)); session.undo.setActionName(named); read = editor.liveText }; take(s); then?(s) } catch { reload(); workspace.present(error) } } }

    func touched(_ card: String?, _ at: BoardState.Line?) { if let a = joining { joining = nil; if let card, card != a { join(a, card) } else { tools() }; return }; chosen = card; line = card == nil ? at : nil; tools(); canvas.needsDisplay = true }
    func open(_ card: String) { if let l = state?.cards?.first(where: { $0.id == card })?.link { workspace.follow(l, beside: true) } else if let c = state?.cards?.first(where: { $0.id == card }) { reword(c) } }
    private func join(_ a: String, _ b: String) { let old = state?.lines?.first { $0.from == a && $0.to == b || $0.from == b && $0.to == a }; tools(); Prompt.text("Why do these belong together?", "Because\u{2026}", old?.why ?? "", "Connect", in: view.window) { [weak self] w in self?.change("connect", ["card": .string(a), "to": .string(b), "words": .string(w)], named: "Connect Cards") } }
    private func reword(_ c: BoardState.Card) { Prompt.text("Your finding", "What did you find?", c.words, "Done", in: view.window) { [weak self] w in self?.change("reword", ["card": .string(c.id), "words": .string(w)], named: "Change Finding") } }
    var hints: [BoardState.Line] { suggest ? state?.hints ?? [] : [] }

    private func tools() { bar.arrangedSubviews.forEach { bar.removeArrangedSubview($0); $0.removeFromSuperview() }
        func tool(_ name: String, _ go: @escaping () -> Void) { let b = ActionButton(name, go); bar.addArrangedSubview(b) }; func say(_ t: String) { let l = NSTextField(labelWithString: t); l.lineBreakMode = .byTruncatingTail; l.setContentCompressionResistancePriority(.defaultLow, for: .horizontal); bar.addArrangedSubview(l) }
        if joining != nil { say("Click the card it belongs to"); tool("Cancel") { [weak self] in self?.joining = nil; self?.tools() } }
        else if let c = state?.cards?.first(where: { $0.id == chosen }) { tool(c.link == nil ? "Change Words\u{2026}" : "Open Beside") { [weak self] in self?.open(c.id) }; tool("Connect\u{2026}") { [weak self] in self?.joining = c.id; self?.tools() }; tool("Take Off the Board") { [weak self] in self?.change("remove", ["card": .string(c.id)], named: "Take Off the Board") } }
        else if let l = line { say(l.why); tool("Change\u{2026}") { [weak self] in self?.join(l.from, l.to) }; tool("Disconnect") { [weak self] in self?.change("disconnect", ["card": .string(l.from), "to": .string(l.to)], named: "Disconnect Cards") } }
        else { tool("Add\u{2026}") { [weak self] in self?.add() }; tool("Show All") { [weak self] in self?.showAll(nil) }; let n = state?.hints?.count ?? 0; if n > 0 { tool(suggest ? "Hide Suggestions" : n == 1 ? "1 Suggestion" : "\(n) Suggestions") { [weak self] in self?.suggest.toggle(); self?.tools(); self?.canvas.needsDisplay = true }; if suggest { tool("Accept\u{2026}") { [weak self] in self?.accept() } } } } }
    private func menu(_ items: [(String, () -> Void)]) { let m = NSMenu(); for (t, go) in items { let i = ActionItem(t, go); m.addItem(i) }; m.popUp(positioning: nil, at: NSPoint(x: 8, y: bar.bounds.height + 4), in: bar) }
    private func accept() { let names = Dictionary(uniqueKeysWithValues: (state?.cards ?? []).map { ($0.id, $0.name) }); menu((state?.hints ?? []).map { h in ("\(names[h.from]?.prefix(40) ?? "") \u{2014} \(h.why) \u{2014} \(names[h.to]?.prefix(40) ?? "")", { [weak self] in self?.change("connect", ["card": .string(h.from), "to": .string(h.to), "words": .string(h.why)], named: "Connect Cards") }) }) }
    private func add() { struct Items: Decodable { struct Item: Decodable { let link, name: String }; let items: [Item] }
        Task { let papers: Items? = try? await workspace.library.call("holdable", ["id": .string(session.id)], timeout: 20); let notes = workspace.library.notes(in: .all).filter { $0.kind != .pdf && $0.id != session.id && !$0.deleted && (session.document.localOnly || !$0.localOnly) }.prefix(40)
            menu([("A Finding of My Own\u{2026}", { [weak self] in Prompt.text("Your finding", "What did you find?", "", "Add", in: self?.view.window) { w in self?.put(nil, w) } })] + (papers?.items ?? []).prefix(40).map { i in (i.name, { [weak self] in self?.put(i.link, i.name) }) } + notes.map { n in ("Note: \(n.title)", { [weak self] in self?.put("folio://doc/\(n.id)", n.title) }) }) } }
    private func put(_ link: String?, _ words: String) { let m = canvas.middle; var p: [String: JSON] = ["words": .string(words), "x": .string("\(Int(m.x) - 130)"), "y": .string("\(Int(m.y) - 75)")]; if let link { p["link"] = .string(link) }; change("add", p, named: "Add Card") { [weak self] s in if let c = s.cards?.last(where: { link == nil || $0.link == link }) { self?.chosen = c.id; self?.tools(); self?.canvas.reveal(c) } } }
    @objc func showAll(_ sender: Any?) { canvas.fit(); let r = canvas.whole; guard !r.isEmpty else { return }; scroll.magnify(toFit: r.insetBy(dx: -30, dy: -50)); if scroll.magnification > 1.2 { scroll.setMagnification(1.2, centeredAt: NSPoint(x: r.midX, y: r.midY)) } }
}

final class ActionButton: NSButton { private var go: () -> Void = {}; convenience init(_ name: String, _ go: @escaping () -> Void) { self.init(title: name, target: nil, action: nil); self.go = go; target = self; action = #selector(act); bezelStyle = .push; controlSize = .regular }; @objc private func act() { go() } }
final class ActionItem: NSMenuItem { private var go: () -> Void = {}; convenience init(_ name: String, _ go: @escaping () -> Void) { self.init(title: name, action: #selector(act), keyEquivalent: ""); self.go = go; target = self }; @objc private func act() { go() } }

/// Draws only what is in sight. A card is a thing of its own to VoiceOver, and the list beside the board says the same in words.
@MainActor final class BoardView: NSView {
    weak var board: BoardController?
    private var origin = CGPoint.zero
    private var held: (id: String, from: NSPoint)?
    private var shift = CGSize.zero
    private var pan: NSPoint?
    static let size = CGSize(width: 260, height: 150)
    override var isFlipped: Bool { true }
    override var acceptsFirstResponder: Bool { true }
    override var undoManager: UndoManager? { board?.session.undo }
    private var cards: [BoardState.Card] { board?.state?.cards ?? [] }
    private func rect(_ c: BoardState.Card) -> CGRect { CGRect(x: CGFloat(c.x) - origin.x + (held?.id == c.id ? shift.width : 0), y: CGFloat(c.y) - origin.y + (held?.id == c.id ? shift.height : 0), width: Self.size.width, height: Self.size.height) }
    var whole: CGRect { cards.reduce(CGRect.null) { $0.union(rect($1)) }.isNull ? .zero : cards.reduce(CGRect.null) { $0.union(rect($1)) } }
    var middle: CGPoint { CGPoint(x: visibleRect.midX + origin.x, y: visibleRect.midY + origin.y) }
    /// The sheet grows with the cards, with room around them. What is in sight stays where it is.
    func fit() { let xs = cards.map(\.x), ys = cards.map(\.y); let next = CGPoint(x: CGFloat(min(0, xs.min() ?? 0)) - 800, y: CGFloat(min(0, ys.min() ?? 0)) - 600), size = CGSize(width: CGFloat(max(1600, xs.max() ?? 0)) + 1400 - next.x, height: CGFloat(max(1000, ys.max() ?? 0)) + 1100 - next.y)
        let at = CGPoint(x: visibleRect.minX + origin.x, y: visibleRect.minY + origin.y), first = origin == .zero && frame.width == 3000; if next != origin || size != frame.size { origin = next; setFrameSize(size); if !first { scroll(CGPoint(x: at.x - next.x, y: at.y - next.y)) } }; needsDisplay = true; NSAccessibility.post(element: self, notification: .layoutChanged) }
    func reveal(_ c: BoardState.Card) { scrollToVisible(rect(c).insetBy(dx: -40, dy: -80)); needsDisplay = true }

    override func draw(_ dirty: NSRect) {
        NSColor.windowBackgroundColor.setFill(); dirty.fill(); guard let board, let s = board.state else { return }; let by = Dictionary(cards.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a }); let far = (enclosingScrollView?.magnification ?? 1) < 0.42
        for (list, hint) in [(s.lines ?? [], false), (board.hints, true)] { for l in list { guard let a = by[l.from].map(rect), let b = by[l.to].map(rect), a.union(b).intersects(dirty), !a.intersects(b) else { continue }; connect(a, b, hint ? "Suggested: \(l.why)" : l.why, on: board.line == l, hint: hint, far: far) } }
        for c in cards { let r = rect(c); guard r.intersects(dirty) else { continue }; let on = c.id == board.chosen, shut = c.state == "GONE" || c.state == "CLOSED"; let p = NSBezierPath(roundedRect: r.insetBy(dx: 1, dy: 1), xRadius: 10, yRadius: 10); NSColor.textBackgroundColor.setFill(); p.fill(); (on ? NSColor.folioAccent : NSColor.separatorColor).setStroke(); p.lineWidth = on ? 2.5 : 1; if shut { p.setLineDash([6, 4], count: 2, phase: 0) }; p.stroke()
            if c.state == "OWN" { NSColor.folioAccent.setFill(); NSBezierPath(roundedRect: CGRect(x: r.minX + 1, y: r.minY + 12, width: 3, height: r.height - 24), xRadius: 1.5, yRadius: 1.5).fill() }
            if far { one(c.state == "HERE" ? c.title : c.words, .systemFont(ofSize: 26, weight: .medium), .labelColor, r.insetBy(dx: 12, dy: 12)); continue }
            one(c.title, .systemFont(ofSize: 12, weight: .medium), shut ? .systemRed : c.state == "OWN" ? NSColor.folioAccent : .secondaryLabelColor, CGRect(x: r.minX + 12, y: r.minY + 9, width: r.width - 24, height: 17), lines: 1); one(c.words, Self.serif, shut ? .secondaryLabelColor : .labelColor, CGRect(x: r.minX + 12, y: r.minY + 30, width: r.width - 24, height: r.height - 40)) }
        if cards.isEmpty { one("Nothing here yet. Add a passage, a note or a finding of your own.", .systemFont(ofSize: 17), .secondaryLabelColor, CGRect(x: visibleRect.midX - 200, y: visibleRect.midY - 30, width: 400, height: 60)) }
    }
    private static let serif = NSFont(descriptor: NSFont.systemFont(ofSize: 14).fontDescriptor.withDesign(.serif) ?? NSFont.systemFont(ofSize: 14).fontDescriptor, size: 14) ?? .systemFont(ofSize: 14)
    private func one(_ t: String, _ font: NSFont, _ shade: NSColor, _ r: CGRect, lines: Int = 0) { let s = NSMutableParagraphStyle(); s.lineBreakMode = lines == 1 ? .byTruncatingTail : .byWordWrapping; (t as NSString).draw(with: r, options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine], attributes: [.font: font, .foregroundColor: shade, .paragraphStyle: s]) }
    private func edge(_ a: CGRect, _ b: CGRect) -> CGPoint { let x = b.midX - a.midX, y = b.midY - a.midY, k = min(x == 0 ? .infinity : a.width / 2 / abs(x), y == 0 ? .infinity : a.height / 2 / abs(y)); return CGPoint(x: a.midX + x * k, y: a.midY + y * k) }
    private func connect(_ a: CGRect, _ b: CGRect, _ why: String, on: Bool, hint: Bool, far: Bool) { let p = edge(a, b), q = edge(b, a), l = NSBezierPath(); l.move(to: p); l.line(to: q); let t = atan2(q.y - p.y, q.x - p.x); for d in [2.7, -2.7] { l.move(to: q); l.line(to: CGPoint(x: q.x + 9 * cos(t + d), y: q.y + 9 * sin(t + d))) }; (on ? NSColor.folioAccent : NSColor.secondaryLabelColor).setStroke(); l.lineWidth = on ? 2.5 : 1.4; if hint { l.setLineDash([6, 4], count: 2, phase: 0) }; l.stroke(); if far { return }
        let f = NSFont.systemFont(ofSize: 12), w = min(180, (why as NSString).size(withAttributes: [.font: f]).width + 2), m = CGRect(x: (p.x + q.x) / 2 - w / 2, y: (p.y + q.y) / 2 - 8, width: w, height: 16); NSColor.windowBackgroundColor.setFill(); NSBezierPath(roundedRect: m.insetBy(dx: -5, dy: -2), xRadius: 5, yRadius: 5).fill(); one(why, f, hint ? .secondaryLabelColor : .labelColor, m, lines: 1) }

    private func card(_ p: NSPoint) -> BoardState.Card? { cards.last { rect($0).contains(p) } }
    private func line(_ p: NSPoint) -> BoardState.Line? { let by = Dictionary(cards.map { ($0.id, rect($0)) }, uniquingKeysWith: { a, _ in a }); func away(_ l: BoardState.Line) -> CGFloat { guard let a = by[l.from], let b = by[l.to] else { return .infinity }; let u = edge(a, b), v = edge(b, a), n = (v.x - u.x) * (v.x - u.x) + (v.y - u.y) * (v.y - u.y), t = n == 0 ? 0 : min(1, max(0, ((p.x - u.x) * (v.x - u.x) + (p.y - u.y) * (v.y - u.y)) / n)); return hypot(p.x - u.x - t * (v.x - u.x), p.y - u.y - t * (v.y - u.y)) }
        return board?.state?.lines?.min { away($0) < away($1) }.flatMap { away($0) < 12 / (enclosingScrollView?.magnification ?? 1) ? $0 : nil } }
    override func mouseDown(with e: NSEvent) { window?.makeFirstResponder(self); let p = convert(e.locationInWindow, from: nil); if let c = card(p) { if e.clickCount == 2 { board?.open(c.id); return }; held = (c.id, p); shift = .zero } else { pan = e.locationInWindow } }
    override func mouseDragged(with e: NSEvent) { if let h = held { let p = convert(e.locationInWindow, from: nil); shift = CGSize(width: p.x - h.from.x, height: p.y - h.from.y); needsDisplay = true } else if let a = pan, let s = enclosingScrollView { let m = s.magnification, o = visibleRect.origin; scroll(NSPoint(x: o.x - (e.locationInWindow.x - a.x) / m, y: o.y + (e.locationInWindow.y - a.y) / m)); pan = e.locationInWindow } }
    override func mouseUp(with e: NSEvent) { defer { held = nil; pan = nil; shift = .zero }; let p = convert(e.locationInWindow, from: nil); if let h = held, let c = cards.first(where: { $0.id == h.id }) { if hypot(shift.width, shift.height) > 3 { move(c, Int(shift.width.rounded()), Int(shift.height.rounded())) } else { board?.touched(c.id, nil) } } else if let a = pan, hypot(e.locationInWindow.x - a.x, e.locationInWindow.y - a.y) < 3 { board?.touched(nil, line(p)) } }
    func move(_ c: BoardState.Card, _ dx: Int, _ dy: Int) { board?.change("move", ["card": .string(c.id), "x": .string("\(c.x + dx)"), "y": .string("\(c.y + dy)")], named: "Move Card") }
    override func keyDown(with e: NSEvent) { guard let c = cards.first(where: { $0.id == board?.chosen }) else { super.keyDown(with: e); return }; let n = e.modifierFlags.contains(.shift) ? 40 : 10; switch e.specialKey { case .leftArrow?: move(c, -n, 0); case .rightArrow?: move(c, n, 0); case .upArrow?: move(c, 0, -n); case .downArrow?: move(c, 0, n); case .carriageReturn?: board?.open(c.id); default: if e.keyCode == 53 { board?.touched(nil, nil) } else { super.keyDown(with: e) } } }
    override func isAccessibilityElement() -> Bool { false }
    override func accessibilityRole() -> NSAccessibility.Role? { .group }
    override func accessibilityLabel() -> String? { "Board with \(cards.count) cards" }
    override func accessibilityChildren() -> [Any]? { cards.map { c in let e = CardElement(); e.setAccessibilityParent(self); e.setAccessibilityRole(.button); let ways = (board?.state?.lines ?? []).filter { $0.from == c.id || $0.to == c.id }.map(\.why); e.setAccessibilityLabel("\(c.title). \(c.words)" + (ways.isEmpty ? "" : ". Connected: \(ways.joined(separator: ", "))")); e.setAccessibilityFrameInParentSpace(rect(c)); e.press = { [weak self] in self?.board?.touched(c.id, nil) }; return e } }
    private final class CardElement: NSAccessibilityElement { var press: (() -> Void)?; override func accessibilityPerformPress() -> Bool { press?(); return press != nil } }
}
