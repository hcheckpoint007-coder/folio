import AppKit

/// Pages of handwriting and canvases. Strokes are drawn as vectors at every zoom.
final class InkCanvas: NSView {
    struct Sheet { let index: Int; let frame: CGRect; let world: CGRect; let scale: CGFloat; let shapes: [InkShape] }
    private(set) var sheets: [Sheet] = []
    var accent: Set<String> = []
    var selection: (sheet: Int, rect: CGRect)? { didSet { needsDisplay = true; selectionChanged?() } }
    var selectionChanged: (() -> Void)?
    var openLink: ((String) -> Void)?
    var contextMenu: ((Sheet, CGRect) -> NSMenu?)?
    private var origin: CGPoint?
    private static let gap: CGFloat = 24, edge: CGFloat = 32
    override var isFlipped: Bool { true }
    override var acceptsFirstResponder: Bool { true }
    override var isOpaque: Bool { false }

    func show(_ pages: [(Int, InkPage)]) {
        var y = Self.edge, widest: CGFloat = 0
        sheets = pages.map { index, page in
            let scale = 768 / max(1, page.bounds.width), size = CGSize(width: 768, height: page.bounds.height * scale)
            defer { y += size.height + Self.gap; widest = max(widest, size.width) }
            return Sheet(index: index, frame: CGRect(origin: CGPoint(x: Self.edge, y: y), size: size), world: page.bounds, scale: scale, shapes: page.strokes.compactMap(InkShape.init))
        }
        setFrameSize(CGSize(width: widest + Self.edge * 2, height: y - Self.gap + Self.edge))
        selection = nil; needsDisplay = true
        setAccessibilityElement(true); setAccessibilityRole(.image)
        let words = sheets.flatMap(\.shapes).compactMap(\.transcript)
        setAccessibilityLabel("Handwriting, \(sheets.count) page\(sheets.count == 1 ? "" : "s")" + (words.isEmpty ? "" : ". " + words.joined(separator: ". ")))
    }
    override func viewDidChangeEffectiveAppearance() { needsDisplay = true }
    override func draw(_ dirty: NSRect) {
        guard let context = NSGraphicsContext.current?.cgContext else { return }
        let dark = effectiveAppearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua
        for sheet in sheets where sheet.frame.insetBy(dx: -20, dy: -20).intersects(dirty) {
            context.saveGState()
            context.setShadow(offset: CGSize(width: 0, height: -1), blur: 5, color: NSColor.black.withAlphaComponent(dark ? 0.5 : 0.16).cgColor)
            context.setFillColor(NSColor.folioPaper.cgColor); context.fill(sheet.frame)
            context.restoreGState()
            context.saveGState()
            context.clip(to: sheet.frame)
            context.translateBy(x: sheet.frame.minX, y: sheet.frame.minY); context.scaleBy(x: sheet.scale, y: sheet.scale)
            context.translateBy(x: -sheet.world.minX, y: -sheet.world.minY)
            let visible = dirty.offsetBy(dx: -sheet.frame.minX, dy: -sheet.frame.minY).applying(CGAffineTransform(scaleX: 1 / sheet.scale, y: 1 / sheet.scale)).offsetBy(dx: sheet.world.minX, dy: sheet.world.minY)
            for shape in sheet.shapes where shape.box.intersects(visible) {
                shape.draw(in: context, dark: dark)
                if shape.link != nil || accent.contains(shape.id) {
                    context.setStrokeColor(NSColor.folioAccent.withAlphaComponent(0.7).cgColor); context.setLineWidth(1.5 / sheet.scale)
                    context.setLineDash(phase: 0, lengths: shape.link == nil ? [] : [3, 3]); context.stroke(shape.box.insetBy(dx: -5, dy: -5)); context.setLineDash(phase: 0, lengths: [])
                }
            }
            context.restoreGState()
        }
        if let s = selection {
            context.setFillColor(NSColor.folioAccent.withAlphaComponent(0.1).cgColor); context.fill(s.rect)
            context.setStrokeColor(NSColor.folioAccent.cgColor); context.setLineWidth(1); context.stroke(s.rect)
        }
    }
    private func sheet(at point: CGPoint) -> Int? { sheets.firstIndex { $0.frame.contains(point) } }
    func world(_ rect: CGRect, in sheet: Sheet) -> CGRect {
        CGRect(x: (rect.minX - sheet.frame.minX) / sheet.scale + sheet.world.minX, y: (rect.minY - sheet.frame.minY) / sheet.scale + sheet.world.minY, width: rect.width / sheet.scale, height: rect.height / sheet.scale)
    }
    var selectedShapes: [InkShape] {
        guard let s = selection else { return [] }
        let area = world(s.rect, in: sheets[s.sheet]); return sheets[s.sheet].shapes.filter { $0.box.intersects(area) }
    }
    override func mouseDown(with event: NSEvent) {
        window?.makeFirstResponder(self)
        let p = convert(event.locationInWindow, from: nil)
        if let i = sheet(at: p) {
            let at = world(CGRect(origin: p, size: .zero), in: sheets[i]).origin
            if event.clickCount == 1, let link = sheets[i].shapes.last(where: { $0.link != nil && $0.box.insetBy(dx: -5, dy: -5).contains(at) })?.link { openLink?(link); return }
        }
        selection = nil; origin = p
    }
    override func mouseDragged(with event: NSEvent) {
        guard let origin, let i = sheet(at: origin) else { return }
        let p = convert(event.locationInWindow, from: nil)
        let r = CGRect(x: min(origin.x, p.x), y: min(origin.y, p.y), width: abs(p.x - origin.x), height: abs(p.y - origin.y)).intersection(sheets[i].frame)
        if r.width > 3, r.height > 3 { selection = (i, r) }
        autoscroll(with: event)
    }
    override func rightMouseDown(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil)
        guard let i = sheet(at: p) else { return }
        if selection.map({ !$0.rect.contains(p) }) ?? true {
            let at = world(CGRect(origin: p, size: .zero), in: sheets[i]).insetBy(dx: -14, dy: -14)
            let near = sheets[i].shapes.filter { $0.box.intersects(at) }
            if let box = near.map(\.box).reduce(nil as CGRect?, { $0?.union($1) ?? $1 }) {
                let s = sheets[i]
                selection = (i, CGRect(x: (box.minX - s.world.minX) * s.scale + s.frame.minX - 4, y: (box.minY - s.world.minY) * s.scale + s.frame.minY - 4, width: box.width * s.scale + 8, height: box.height * s.scale + 8))
            }
        }
        if let s = selection, let menu = contextMenu?(sheets[s.sheet], world(s.rect, in: sheets[s.sheet])) { NSMenu.popUpContextMenu(menu, with: event, for: self) }
    }
    override func cancelOperation(_ sender: Any?) { selection = nil }
    override func selectAll(_ sender: Any?) { if let i = sheets.indices.first(where: { sheets[$0].frame.intersects(visibleRect) }) { selection = (i, sheets[i].frame) } }
    @objc func copy(_ sender: Any?) {
        let shapes = selectedShapes
        guard let s = selection, !shapes.isEmpty else { NSSound.beep(); return }
        let board = NSPasteboard.general; board.clearContents()
        let sheet = sheets[s.sheet], area = world(s.rect, in: sheet)
        board.setData(InkExport.pdf(shapes, area), forType: .pdf)
        if let png = InkExport.png(shapes, area) { board.setData(png, forType: .png) }
        let words = shapes.compactMap(\.transcript).joined(separator: " "); if !words.isEmpty { board.setString(words, forType: .string) }
    }
}

enum InkExport {
    static func pdf(_ shapes: [InkShape], _ area: CGRect) -> Data {
        let data = NSMutableData(); var box = CGRect(origin: .zero, size: area.size)
        guard let context = CGContext(consumer: CGDataConsumer(data: data)!, mediaBox: &box, nil) else { return Data() }
        context.beginPDFPage(nil); context.translateBy(x: -area.minX, y: area.maxY); context.scaleBy(x: 1, y: -1)
        shapes.forEach { $0.draw(in: context, dark: false) }
        context.endPDFPage(); context.closePDF(); return data as Data
    }
    static func png(_ shapes: [InkShape], _ area: CGRect, scale: CGFloat = 2) -> Data? {
        let k = min(scale, 3072 / max(area.width, area.height, 1)), w = Int(ceil(area.width * k)), h = Int(ceil(area.height * k))
        guard w > 0, h > 0, let context = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.setFillColor(CGColor(gray: 1, alpha: 1)); context.fill(CGRect(x: 0, y: 0, width: w, height: h))
        context.translateBy(x: 0, y: CGFloat(h)); context.scaleBy(x: k, y: -k); context.translateBy(x: -area.minX, y: -area.minY)
        shapes.forEach { $0.draw(in: context, dark: false) }
        return context.makeImage().flatMap { NSBitmapImageRep(cgImage: $0).representation(using: .png, properties: [:]) }
    }
    static func svg(_ shapes: [InkShape], _ area: CGRect) -> String {
        func n(_ v: CGFloat) -> String { String(format: "%.2f", v) }
        let body = shapes.map { s -> String in
            var d = ""
            s.path.applyWithBlock { e in let p = e.pointee.points
                switch e.pointee.type {
                case .moveToPoint: d += "M\(n(p[0].x)) \(n(p[0].y))"
                case .addLineToPoint: d += "L\(n(p[0].x)) \(n(p[0].y))"
                case .addQuadCurveToPoint: d += "Q\(n(p[0].x)) \(n(p[0].y)) \(n(p[1].x)) \(n(p[1].y))"
                case .addCurveToPoint: d += "C\(n(p[0].x)) \(n(p[0].y)) \(n(p[1].x)) \(n(p[1].y)) \(n(p[2].x)) \(n(p[2].y))"
                case .closeSubpath: d += "Z"
                @unknown default: break } }
            let c = s.color.usingColorSpace(.sRGB)!, hex = String(format: "#%02x%02x%02x", Int(round(c.redComponent * 255)), Int(round(c.greenComponent * 255)), Int(round(c.blueComponent * 255)))
            return s.filled ? "<path d=\"\(d)\" fill=\"\(hex)\" fill-opacity=\"\(n(c.alphaComponent))\"/>"
                : "<path d=\"\(d)\" fill=\"none\" stroke=\"\(hex)\" stroke-opacity=\"\(n(c.alphaComponent))\" stroke-width=\"\(n(s.width))\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>"
        }.joined(separator: "\n")
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"\(n(area.minX)) \(n(area.minY)) \(n(area.width)) \(n(area.height))\">\n\(body)\n</svg>\n"
    }
}

/// Keeps a page centred while it is smaller than the window, and zooms around the pointer.
final class CenteringClipView: NSClipView {
    override func constrainBoundsRect(_ proposed: NSRect) -> NSRect {
        var r = super.constrainBoundsRect(proposed)
        guard let document = documentView else { return r }
        if r.width > document.frame.width { r.origin.x = (document.frame.width - r.width) / 2 }
        if r.height > document.frame.height { r.origin.y = min(0, (document.frame.height - r.height) / 2) }
        return r
    }
}
final class ZoomScrollView: NSScrollView {
    override func scrollWheel(with event: NSEvent) {
        guard event.modifierFlags.contains(.command) else { super.scrollWheel(with: event); return }
        let point = contentView.convert(event.locationInWindow, from: nil)
        setMagnification(magnification * (1 + event.scrollingDeltaY * (event.hasPreciseScrollingDeltas ? 0.004 : 0.05)), centeredAt: point)
    }
}

@MainActor final class InkController: NSViewController {
    let session: NoteSession
    unowned let workspace: WorkspaceController
    let scroll = ZoomScrollView()
    let canvas = InkCanvas()
    private(set) var frameIndex: Int?
    private var loaded: [Int] = [], target: String?, sized = false
    var pageChanged: (() -> Void)?

    init(_ session: NoteSession, workspace: WorkspaceController, stroke: String? = nil) { self.session = session; self.workspace = workspace; target = stroke; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }
    override func loadView() {
        scroll.contentView = CenteringClipView()
        scroll.documentView = canvas
        scroll.hasVerticalScroller = true; scroll.hasHorizontalScroller = true; scroll.autohidesScrollers = true
        scroll.allowsMagnification = true; scroll.minMagnification = 0.25; scroll.maxMagnification = 6
        scroll.backgroundColor = .underPageBackgroundColor
        canvas.openLink = { [weak self] in self?.workspace.follow($0, beside: false) }
        canvas.contextMenu = { [weak self] sheet, area in self?.menu(sheet, area) }
        canvas.selectionChanged = { [weak self] in self?.workspace.selectionMoved() }
        view = scroll
        session.users += 1
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .documentChanged, object: session)
        NotificationCenter.default.addObserver(self, selector: #selector(scrolled), name: NSView.boundsDidChangeNotification, object: scroll.contentView)
        scroll.contentView.postsBoundsChangedNotifications = true
        Task { await load() }
    }
    func close() { session.users -= 1; session.library.release(session); NotificationCenter.default.removeObserver(self) }
    @objc private func scrolled() { pageChanged?() }
    @objc private func changed() { Task { await load() } }

    func load() async {
        let d = session.document
        var pages: [(Int, InkPage)] = []
        for i in 0..<max(1, d.kind == .canvas ? 1 : d.pages) {
            var p: [String: JSON] = ["id": .string(d.id), "page": .int(i)]
            if let frameIndex { p["frame"] = .int(frameIndex) }
            if let page: InkPage = try? await session.library.call("ink", .object(p)) { pages.append((i, page)) }
        }
        canvas.show(pages)
        if let target { canvas.accent = Set(group).union([target]); if revealed != target { revealed = target; DispatchQueue.main.async { self.reveal(target) } } }
        if !sized { sized = true; DispatchQueue.main.async { self.fit(); self.settle() } }
        pageChanged?()
    }
    func showFrame(_ index: Int?) { frameIndex = index; sized = false; Task { await load() } }
    func fit() {
        guard canvas.frame.width > 0 else { return }
        scroll.magnification = max(0.4, min(1.6, scroll.contentSize.width / canvas.frame.width))
        if target == nil { canvas.scroll(CGPoint(x: 0, y: 0)) }
    }
    var page: Int { let middle = scroll.contentView.bounds.midY; return canvas.sheets.firstIndex { $0.frame.maxY >= middle } ?? 0 }
    var chosenZoom: CGFloat { scroll.magnification }
    private var waiting: (page: Int, zoom: CGFloat?)?
    /// Returns to a page and zoom, once the ink has been read and first fitted.
    func resume(page: Int, zoom: CGFloat?) { waiting = (page, zoom); if sized, !canvas.sheets.isEmpty { settle() } }
    private func settle() {
        guard let place = waiting else { return }
        waiting = nil
        if let zoom = place.zoom { scroll.magnification = min(scroll.maxMagnification, max(scroll.minMagnification, zoom)) }
        go(to: place.page)
    }
    func go(to page: Int) { guard canvas.sheets.indices.contains(page) else { return }; canvas.scroll(CGPoint(x: 0, y: canvas.sheets[page].frame.minY - 24)) }
    /// Goes to ink found while this note is already open.
    func find(_ stroke: String, _ others: [String]) { target = stroke; group = others; revealed = stroke; reveal(stroke) }
    /// Ink that was found is gone to once. Every save reads the ink again, and must not take the reader back there.
    private var revealed: String?
    /// The rest of the ink a search found with the target, marked with it.
    var group: [String] = [] { didSet { if let target, !canvas.sheets.isEmpty { canvas.accent = Set(group).union([target]); canvas.needsDisplay = true } } }
    func reveal(_ stroke: String) {
        for s in canvas.sheets { if let shape = s.shapes.first(where: { $0.id == stroke }) {
            let y = (shape.box.minY - s.world.minY) * s.scale + s.frame.minY
            canvas.scroll(CGPoint(x: 0, y: max(0, y - 160))); return } }
    }
    func zoom(_ factor: CGFloat?) {
        let centre = CGPoint(x: scroll.contentView.bounds.midX, y: scroll.contentView.bounds.midY)
        scroll.animator().setMagnification(factor.map { scroll.magnification * $0 } ?? 1, centeredAt: centre)
    }
    private func menu(_ sheet: InkCanvas.Sheet, _ area: CGRect) -> NSMenu? {
        let menu = NSMenu(); let marks = canvas.selectedShapes
        func add(_ title: String, _ action: Selector) { let i = menu.addItem(withTitle: title, action: action, keyEquivalent: ""); i.target = workspace }
        if !marks.isEmpty {
            add("Recognize Handwriting\u{2026}", #selector(WorkspaceController.recognizeHandwriting(_:)))
            add("Edit Transcript\u{2026}", #selector(WorkspaceController.editTranscript(_:)))
            add("Insert Drawing in a Draft", #selector(WorkspaceController.insertDrawing(_:)))
            add("Ask Folio\u{2026}", #selector(WorkspaceController.askAboutSelection(_:)))
            menu.addItem(.separator())
            let copy = menu.addItem(withTitle: "Copy", action: #selector(InkCanvas.copy(_:)), keyEquivalent: ""); copy.target = canvas
            add("Export Selection as SVG\u{2026}", #selector(WorkspaceController.exportSelectionSVG(_:)))
            add("Export Selection as PNG\u{2026}", #selector(WorkspaceController.exportSelectionPNG(_:)))
        }
        if session.document.kind == .canvas { if !marks.isEmpty { menu.addItem(.separator()) }; add("Save Area as Frame\u{2026}", #selector(WorkspaceController.saveFrame(_:))) }
        return menu.items.isEmpty ? nil : menu
    }
}
