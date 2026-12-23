import AppKit
import PDFKit

/// Maps Folio's page fractions (top left origin, as shown) to PDF space, whatever the page's crop and rotation.
struct PageMap {
    let shown: CGSize
    let toPage: CGAffineTransform
    init(crop: CGRect, rotation: Int) {
        let turn = ((rotation % 360) + 360) % 360
        shown = turn % 180 == 0 ? crop.size : CGSize(width: crop.height, height: crop.width)
        switch turn {
        case 90: toPage = CGAffineTransform(a: 0, b: 1, c: 1, d: 0, tx: crop.minX, ty: crop.minY)
        case 180: toPage = CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: crop.maxX, ty: crop.minY)
        case 270: toPage = CGAffineTransform(a: 0, b: -1, c: -1, d: 0, tx: crop.maxX, ty: crop.maxY)
        default: toPage = CGAffineTransform(a: 1, b: 0, c: 0, d: -1, tx: crop.minX, ty: crop.maxY)
        }
    }
    init(_ page: PDFPage) { self.init(crop: page.bounds(for: .cropBox), rotation: page.rotation) }
    func page(_ r: PageRect) -> CGRect { r.rect(in: shown).applying(toPage) }
    func fraction(_ r: CGRect) -> PageRect {
        let d = r.applying(toPage.inverted())
        func c(_ v: CGFloat) -> Double { Double(min(1, max(0, v))) }
        return PageRect(left: c(d.minX / shown.width), top: c(d.minY / shown.height), right: c(d.maxX / shown.width), bottom: c(d.maxY / shown.height))
    }
    /// Ink uses a page 768 units wide.
    func ink(_ p: CGPoint) -> CGPoint { let d = p.applying(toPage.inverted()), k = 768 / shown.width; return CGPoint(x: d.x * k, y: d.y * k) }
}

/// Marks for one page. Immutable, because PDFKit draws pages on its own threads.
final class PageMarks: @unchecked Sendable {
    struct Highlight: Equatable { let id: String; let rects: [PageRect]; let underline: Bool; let chosen: Bool }
    let highlights: [Highlight], ink: [InkShape]
    init(highlights: [Highlight], ink: [InkShape]) { self.highlights = highlights; self.ink = ink }
    /// Whether a page with these marks would look the same.
    func shows(_ highlights: [Highlight], _ ink: [InkShape]) -> Bool {
        self.highlights == highlights && self.ink.count == ink.count && zip(self.ink, ink).allSatisfy { a, b in
            a.id == b.id && a.box == b.box && a.width == b.width && a.filled == b.filled && a.highlighter == b.highlighter && a.color == b.color && a.path == b.path }
    }
}

/// A page that draws Folio's highlights and handwriting with it, sharp at every zoom and in print.
final class MarkedPage: PDFPage, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: PageMarks?
    // PDFKit draws from copies it makes without running Swift's initializers: every stored value here has to be
    // one that is valid as zeros, so an optional and never a plain array.
    private var words: [PageRect]?
    /// Words a search found on a scanned page, marked until the person moves on. Never part of the paper.
    var found: [PageRect] { get { lock.withLock { words } ?? [] } set { lock.withLock { words = newValue } } }
    var marks: PageMarks? { get { lock.withLock { stored } } set { lock.withLock { stored = newValue } } }
    override func draw(with box: PDFDisplayBox, to context: CGContext) {
        super.draw(with: box, to: context)
        let marks = marks, found = found
        guard marks != nil || !found.isEmpty else { return }
        let map = PageMap(crop: bounds(for: .cropBox), rotation: rotation)
        context.saveGState()
        // PDFKit hands over the page as shown, with its origin at the bottom left.
        context.translateBy(x: 0, y: map.shown.height); context.scaleBy(x: 1, y: -1)
        for r in found {
            context.saveGState(); context.setBlendMode(.multiply)
            context.setFillColor(CGColor(srgbRed: 1, green: 0.82, blue: 0.2, alpha: 0.55)); context.fill(r.rect(in: map.shown).insetBy(dx: -2, dy: -1)); context.restoreGState()
        }
        guard let marks else { context.restoreGState(); return }
        for h in marks.highlights { for r in h.rects {
            let box = r.rect(in: map.shown)
            context.saveGState()
            if h.underline {
                context.setFillColor(CGColor(srgbRed: 184 / 255, green: 76 / 255, blue: 39 / 255, alpha: 200 / 255))
                context.fill(CGRect(x: box.minX, y: box.maxY - 0.6, width: box.width, height: 1.4))
            } else {
                context.setBlendMode(.multiply)
                context.setFillColor(CGColor(srgbRed: 250 / 255, green: 202 / 255, blue: 45 / 255, alpha: h.chosen ? 0.62 : 88 / 255)); context.fill(box)
            }
            if h.chosen { context.setBlendMode(.normal); context.setStrokeColor(CGColor(srgbRed: 184 / 255, green: 76 / 255, blue: 39 / 255, alpha: 0.9)); context.setLineWidth(0.8); context.stroke(box.insetBy(dx: -1, dy: -1)) }
            context.restoreGState()
        } }
        if !marks.ink.isEmpty {
            let k = map.shown.width / 768
            context.scaleBy(x: k, y: k)
            for shape in marks.ink { shape.draw(in: context, dark: false) }
        }
        context.restoreGState()
    }
}

final class PaperView: PDFView {
    var clicked: ((CGPoint, PDFPage, NSEvent) -> Bool)?
    var menuItems: (() -> [NSMenuItem])?
    var area: (page: PDFPage, rect: CGRect)? { didSet { overlay.rect = area.map { convert($0.rect, from: $0.page) }; areaChanged?() } }
    var areaChanged: (() -> Void)?
    var selectsArea = false { didSet { window?.invalidateCursorRects(for: self); if !selectsArea { area = nil } } }
    private var start: CGPoint?
    private let overlay = AreaOverlay()

    private final class AreaOverlay: NSView {
        var rect: CGRect? { didSet { needsDisplay = true } }
        override func hitTest(_ point: NSPoint) -> NSView? { nil }
        override func draw(_ dirty: NSRect) {
            guard let rect else { return }
            NSColor.folioAccent.withAlphaComponent(0.12).setFill(); rect.fill(using: .sourceOver)
            NSColor.folioAccent.setStroke(); let p = NSBezierPath(rect: rect); p.lineWidth = 1; p.stroke()
        }
    }
    func prepare() {
        overlay.frame = bounds; overlay.autoresizingMask = [.width, .height]; addSubview(overlay)
        for name in [Notification.Name.PDFViewScaleChanged, .PDFViewVisiblePagesChanged] { NotificationCenter.default.addObserver(self, selector: #selector(moved), name: name, object: self) }
        if let clip = documentView?.enclosingScrollView?.contentView { clip.postsBoundsChangedNotifications = true; NotificationCenter.default.addObserver(self, selector: #selector(moved), name: NSView.boundsDidChangeNotification, object: clip) }
    }
    @objc private func moved() { if let area { overlay.rect = convert(area.rect, from: area.page) } }
    override func resetCursorRects() { if selectsArea { addCursorRect(bounds, cursor: .crosshair) } else { super.resetCursorRects() } }
    override func mouseDown(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil)
        guard let page = page(for: p, nearest: false) else { area = nil; super.mouseDown(with: event); return }
        if selectsArea || event.modifierFlags.contains(.option) {
            start = p; area = nil
            while let next = window?.nextEvent(matching: [.leftMouseDragged, .leftMouseUp]), next.type != .leftMouseUp {
                let q = convert(next.locationInWindow, from: nil)
                let r = CGRect(x: min(p.x, q.x), y: min(p.y, q.y), width: abs(p.x - q.x), height: abs(p.y - q.y))
                if r.width > 3, r.height > 3 { area = (page, convert(r, to: page).intersection(page.bounds(for: .cropBox))) }
            }
            start = nil; return
        }
        area = nil
        if event.clickCount == 1, clicked?(convert(p, to: page), page, event) == true { return }
        super.mouseDown(with: event)
    }
    override func menu(for event: NSEvent) -> NSMenu? {
        let menu = super.menu(for: event) ?? NSMenu()
        let mine = menuItems?() ?? []
        for (i, item) in mine.enumerated() { menu.insertItem(item, at: i) }
        if !mine.isEmpty { menu.insertItem(.separator(), at: mine.count) }
        return menu
    }
    override func scrollWheel(with event: NSEvent) {
        if event.modifierFlags.contains(.command) { zoom(by: 1 + event.scrollingDeltaY * (event.hasPreciseScrollingDeltas ? 0.004 : 0.05), at: convert(event.locationInWindow, from: nil)) }
        else { super.scrollWheel(with: event) }
    }
    /// Zooms while the same point of the page stays under the pointer.
    func zoom(by factor: CGFloat, at point: CGPoint) {
        guard let page = page(for: point, nearest: true), let scroll = documentView?.enclosingScrollView else { return }
        let anchor = convert(point, to: page)
        autoScales = false
        scaleFactor = min(maxScaleFactor, max(minScaleFactor, scaleFactor * factor))
        layoutDocumentView()
        let now = convert(anchor, from: page), clip = scroll.contentView
        let delta = CGPoint(x: now.x - point.x, y: now.y - point.y)
        let flipped = clip.isFlipped != isFlipped
        clip.scroll(to: clip.constrainBoundsRect(clip.bounds.offsetBy(dx: delta.x, dy: flipped ? -delta.y : delta.y)).origin)
        scroll.reflectScrolledClipView(clip)
    }
    override func magnify(with event: NSEvent) { zoom(by: 1 + event.magnification, at: convert(event.locationInWindow, from: nil)) }
}

@MainActor final class PagesController: NSViewController, PDFDocumentDelegate, NSSearchFieldDelegate {
    let session: NoteSession
    unowned let workspace: WorkspaceController
    let paper = PaperView()
    private let stack = NSStackView(), finder = NSStackView(), field = NSSearchField(), count = NSTextField(labelWithString: "")
    private var ink: [Int: [InkShape]] = [:]
    private var target: Destination?
    private var matches: [PDFSelection] = [], match = 0
    private(set) var reattaching: String?
    private let notice = NSTextField(labelWithString: "")
    private let noticeBar = NSStackView()
    var chosen: String? { didSet { if oldValue != chosen { mark() } } }
    var pageChanged: (() -> Void)?

    init(_ session: NoteSession, workspace: WorkspaceController, target: Destination? = nil) { self.session = session; self.workspace = workspace; self.target = target; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }

    override func loadView() {
        paper.displayMode = .singlePageContinuous; paper.displaysPageBreaks = true; paper.autoScales = true
        paper.backgroundColor = .underPageBackgroundColor; paper.displayBox = .cropBox
        paper.setAccessibilityLabel("PDF pages")
        field.placeholderString = "Find in PDF"; field.delegate = self; field.target = self; field.action = #selector(search); field.sendsSearchStringImmediately = false
        count.textColor = .secondaryLabelColor; count.font = .systemFont(ofSize: 11)
        let arrows = NSSegmentedControl(images: [NSImage(systemSymbolName: "chevron.left", accessibilityDescription: "Previous match")!, NSImage(systemSymbolName: "chevron.right", accessibilityDescription: "Next match")!], trackingMode: .momentary, target: self, action: #selector(step(_:)))
        let done = NSButton(title: "Done", target: self, action: #selector(endFind)); done.bezelStyle = .push; done.controlSize = .small
        finder.setViews([field, count, arrows, done], in: .leading)
        finder.edgeInsets = NSEdgeInsets(top: 6, left: 12, bottom: 6, right: 12); finder.spacing = 8; finder.isHidden = true
        field.setContentHuggingPriority(.defaultLow, for: .horizontal)
        let cancel = NSButton(title: "Cancel", target: self, action: #selector(cancelReattach)); cancel.controlSize = .small
        noticeBar.setViews([notice, cancel], in: .leading); noticeBar.edgeInsets = finder.edgeInsets; noticeBar.isHidden = true
        stack.orientation = .vertical; stack.spacing = 0; stack.alignment = .width
        stack.setViews([noticeBar, finder, paper], in: .top); stack.distribution = .fill
        paper.setContentHuggingPriority(.defaultLow, for: .vertical)
        view = stack
        paper.clicked = { [weak self] in self?.click($0, $1, $2) ?? false }
        paper.menuItems = { [weak self] in self?.contextItems() ?? [] }
        NotificationCenter.default.addObserver(forName: .PDFViewSelectionChanged, object: paper, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.selectionMovedForHighlighter() } }
        paper.areaChanged = { [weak self] in self?.workspace.selectionMoved() }
        session.users += 1
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(changed), name: .documentChanged, object: session)
        center.addObserver(self, selector: #selector(turned), name: .PDFViewPageChanged, object: paper)
        center.addObserver(self, selector: #selector(selected), name: .PDFViewSelectionChanged, object: paper)
        open()
    }
    private func open() {
        guard let url = session.document.pdfURL, let document = PDFDocument(url: url) else { workspace.present(HelperError(code: "pdf", message: "This PDF\u{2019}s file is missing or damaged. Its notes are still here.")); return }
        document.delegate = self
        // Highlights go on the pages before the view first draws them. Handwriting follows when it has been read.
        marked = []; _ = apply(to: document)
        paper.document = document
        paper.prepare()
        Task { await loadInk() }
        DispatchQueue.main.async { [self] in if let target { show(target) } else { paper.goToFirstPage(nil) } }
    }
    nonisolated func classForPage() -> AnyClass { MarkedPage.self }
    func close() { session.users -= 1; session.library.release(session); NotificationCenter.default.removeObserver(self) }
    @objc private func changed() { Task { await loadInk() } }
    @objc private func turned() { pageChanged?() }
    @objc private func selected() { workspace.selectionMoved() }

    private func loadInk() async {
        for page in session.document.inkPages {
            if let data: InkPage = try? await session.library.call("ink", ["id": .string(session.id), "page": .int(page)]) { ink[page] = data.strokes.compactMap(InkShape.init) }
        }
        for page in ink.keys where !session.document.inkPages.contains(page) { ink[page] = nil }
        mark()
    }
    func mark() {
        guard let document = paper.document else { return }
        // The page view keeps finished tiles and does not redraw them when told a page changed, so a new highlight
        // could stay unseen until the window was resized. Laying the pages out again always redraws them.
        if apply(to: document), paper.window != nil {
            let clip = paper.documentView?.enclosingScrollView?.contentView, at = clip?.bounds.origin
            paper.layoutDocumentView()
            if let clip, let at, clip.bounds.origin != at { clip.scroll(to: at); clip.enclosingScrollView?.reflectScrolledClipView(clip) }
        }
    }
    /// Gives each page its highlights and handwriting. Says whether any page now looks different.
    private func apply(to document: PDFDocument) -> Bool {
        let byPage = Dictionary(grouping: session.document.passages.filter(\.resolved), by: \.page)
        var changed = false
        for i in 0..<document.pageCount {
            let highlights = (byPage[i] ?? []).map { PageMarks.Highlight(id: $0.id, rects: $0.rects, underline: $0.style == "Underline", chosen: $0.id == chosen) }
            let shapes = ink[i] ?? []
            // Asking for a page makes it, so pages with nothing on them are left alone.
            if highlights.isEmpty && shapes.isEmpty && !marked.contains(i) { continue }
            guard let page = document.page(at: i) as? MarkedPage else { continue }
            if let now = page.marks, now.shows(highlights, shapes) { continue }
            page.marks = PageMarks(highlights: highlights, ink: shapes); marked.insert(i)
            if paper.document === document { paper.annotationsChanged(on: page) }
            changed = true
        }
        return changed
    }
    private var marked: Set<Int> = []

    var page: Int { paper.currentPage.flatMap { paper.document?.index(for: $0) } ?? 0 }
    var pageCount: Int { paper.document?.pageCount ?? session.document.pages }
    var label: String { paper.currentPage?.label ?? "\(page + 1)" }
    func go(to index: Int) { if let p = paper.document?.page(at: index) { paper.go(to: p) } }
    /// The zoom the person chose, or nil while the page follows the width of the view.
    var chosenZoom: CGFloat? { paper.autoScales ? nil : paper.scaleFactor }
    /// Returns to a page and zoom. It waits for the first layout, which would otherwise go to the first page.
    func resume(page: Int, zoom: CGFloat?) {
        DispatchQueue.main.async { [self] in
            if let zoom { paper.autoScales = false; paper.scaleFactor = min(paper.maxScaleFactor, max(paper.minScaleFactor, zoom)) }
            go(to: page)
        }
    }
    /// Marks where a scanned page holds the words that were searched for, and clears the last ones.
    private func mark(_ rects: [PageRect], on index: Int?) {
        guard let document = paper.document else { return }
        for i in 0..<document.pageCount { if let p = document.page(at: i) as? MarkedPage, !p.found.isEmpty { p.found = []; paper.annotationsChanged(on: p) } }
        if let index, !rects.isEmpty, let p = document.page(at: index) as? MarkedPage { p.found = rects; paper.annotationsChanged(on: p) }
    }
    func show(_ d: Destination) {
        target = d
        mark(d.rects ?? [], on: d.page)
        if let first = d.rects?.first, let page = d.page, let p = paper.document?.page(at: page) { paper.go(to: PageMap(p).page(first).insetBy(dx: -120, dy: -120), on: p); return }
        if let id = d.excerpt { reveal(id) } else if let stroke = d.stroke, let page = d.page { reveal(stroke: stroke, on: page) } else if let page = d.page { go(to: page) }
    }
    func reveal(_ excerpt: String) {
        guard let p = session.document.passages.first(where: { $0.id == excerpt }), let page = paper.document?.page(at: p.page) else { return }
        chosen = excerpt
        let map = PageMap(page), box = p.rects.map(map.page).reduce(CGRect.null) { $0.union($1) }
        if box.isNull { paper.go(to: page) } else { paper.go(to: box.insetBy(dx: 0, dy: -120), on: page) }
    }
    private func reveal(stroke: String, on index: Int) {
        guard let page = paper.document?.page(at: index) else { return }
        paper.go(to: page)
    }

    // Selection --------------------------------------------------------------------------

    /// Selected lines of the first page the selection touches, in Folio's fractions.
    /// With the highlighter switched on, a passage is marked as soon as selecting it is finished, as in Preview.
    private var marking: Task<Void, Never>?
    /// What finding selects is shown, not chosen, so the highlighter leaves it alone.
    private var showing = false
    private func selectionMovedForHighlighter() {
        guard workspace.highlighting, !showing else { return }
        marking?.cancel()
        marking = Task { [weak self] in
            // Wait for the drag to end: the selection has stopped changing and the button is up.
            repeat { try? await Task.sleep(for: .milliseconds(240)) } while !Task.isCancelled && NSEvent.pressedMouseButtons & 1 != 0
            guard !Task.isCancelled, let self, workspace.highlighting, selectedLines != nil else { return }
            workspace.highlightSelection(self)
        }
    }
    var selectedLines: (page: Int, rects: [PageRect])? {
        if let area = paper.area, let i = paper.document?.index(for: area.page) { return (i, [PageMap(area.page).fraction(area.rect)]) }
        guard let selection = paper.currentSelection, let page = selection.pages.first, let i = paper.document?.index(for: page) else { return nil }
        let map = PageMap(page)
        let rects = selection.selectionsByLine().filter { $0.pages.first == page }.map { map.fraction($0.bounds(for: page)) }.filter { $0.right > $0.left && $0.bottom > $0.top }
        return rects.isEmpty ? nil : (i, rects)
    }
    var selectedText: String { paper.area != nil ? "" : (paper.currentSelection?.string ?? "") }
    var selectedInk: [InkShape] {
        guard let area = paper.area, let i = paper.document?.index(for: area.page) else { return [] }
        let map = PageMap(area.page), a = map.ink(area.rect.origin), b = map.ink(CGPoint(x: area.rect.maxX, y: area.rect.maxY))
        let box = CGRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y))
        return (ink[i] ?? []).filter { $0.box.intersects(box) }
    }
    /// The chosen area exactly as shown, for a question the person has asked to send.
    func areaImage() -> Data? {
        guard let area = paper.area else { return nil }
        let map = PageMap(area.page), f = map.fraction(area.rect).rect(in: map.shown), k = min(2, 2048 / max(f.width, f.height, 1))
        guard let c = CGContext(data: nil, width: Int(ceil(f.width * k)), height: Int(ceil(f.height * k)), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        c.setFillColor(CGColor(gray: 1, alpha: 1)); c.fill(CGRect(x: 0, y: 0, width: c.width, height: c.height))
        c.scaleBy(x: k, y: k); c.translateBy(x: -f.minX, y: -(map.shown.height - f.maxY))
        area.page.draw(with: .cropBox, to: c)
        return c.makeImage().flatMap { NSBitmapImageRep(cgImage: $0).representation(using: .png, properties: [:]) }
    }

    private func click(_ point: CGPoint, _ page: PDFPage, _ event: NSEvent) -> Bool {
        guard let i = paper.document?.index(for: page) else { return false }
        let map = PageMap(page), at = map.ink(point)
        if let link = (ink[i] ?? []).last(where: { $0.link != nil && $0.box.insetBy(dx: -5, dy: -5).contains(at) })?.link { workspace.follow(link, beside: false); return true }
        if let hit = session.document.passages.first(where: { p in p.page == i && p.resolved && p.rects.contains { map.page($0).insetBy(dx: -1, dy: -1).contains(point) } }) {
            chosen = hit.id
            let view = paper.convert(hit.rects.map(map.page).reduce(CGRect.null) { $0.union($1) }, from: page)
            workspace.showPassage(hit, in: session, from: paper, rect: view)
            return true
        }
        chosen = nil
        return false
    }
    private func contextItems() -> [NSMenuItem] {
        var items: [NSMenuItem] = []
        func add(_ title: String, _ action: Selector) { let i = NSMenuItem(title: title, action: action, keyEquivalent: ""); i.target = workspace; items.append(i) }
        if reattaching != nil, selectedLines != nil { add("Reattach Passage Here", #selector(WorkspaceController.finishReattach(_:))) }
        if selectedLines != nil {
            add("Highlight", #selector(WorkspaceController.highlightSelection(_:)))
            add("Underline", #selector(WorkspaceController.underlineSelection(_:)))
            add("Highlight and Quote", #selector(WorkspaceController.quoteSelection(_:)))
            add("Ask Folio\u{2026}", #selector(WorkspaceController.askAboutSelection(_:)))
        }
        if !selectedInk.isEmpty { add("Recognize Handwriting\u{2026}", #selector(WorkspaceController.recognizeHandwriting(_:))); add("Edit Transcript\u{2026}", #selector(WorkspaceController.editTranscript(_:))) }
        if paper.area != nil { add("Export Selection as PNG\u{2026}", #selector(WorkspaceController.exportSelectionPNG(_:))) }
        return items
    }

    func beginReattach(_ id: String) { reattaching = id; notice.stringValue = "Select the passage\u{2019}s text, then choose Reattach Passage Here."; noticeBar.isHidden = false }
    @objc func cancelReattach() { reattaching = nil; noticeBar.isHidden = true }

    // Find -------------------------------------------------------------------------------

    func beginFind() { finder.isHidden = false; view.window?.makeFirstResponder(field); field.selectText(nil) }
    @objc func endFind() { finder.isHidden = true; paper.highlightedSelections = nil; matches = []; view.window?.makeFirstResponder(paper) }
    @objc private func search() {
        let q = field.stringValue
        guard !q.isEmpty, let document = paper.document else { matches = []; paper.highlightedSelections = nil; count.stringValue = ""; return }
        matches = document.findString(q, withOptions: [.caseInsensitive, .diacriticInsensitive])
        matches.forEach { $0.color = NSColor.findHighlightColor.withAlphaComponent(0.45) }
        paper.highlightedSelections = matches
        match = matches.firstIndex { ($0.pages.first.flatMap { document.index(for: $0) } ?? 0) >= page } ?? 0
        showMatch()
    }
    private func showMatch() {
        count.stringValue = matches.isEmpty ? "Not found" : "\(match + 1) of \(matches.count)"
        if matches.indices.contains(match) { marking?.cancel(); showing = true; paper.go(to: matches[match]); paper.setCurrentSelection(matches[match], animate: true)
            // The word of a changed selection can come one turn of the run loop later.
            DispatchQueue.main.async { DispatchQueue.main.async { [weak self] in self?.showing = false } } }
    }
    @objc private func step(_ control: NSSegmentedControl) { findNext(control.selectedSegment == 0 ? -1 : 1) }
    func findNext(_ by: Int) { guard !matches.isEmpty else { beginFind(); return }; match = (match + by + matches.count) % matches.count; showMatch() }
    func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
        if selector == #selector(NSResponder.cancelOperation(_:)) { endFind(); return true }
        return false
    }
}
