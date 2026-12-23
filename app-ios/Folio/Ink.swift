import PencilKit
import SwiftUI
import UIKit

/// Between PencilKit and the shared stroke format. Pages sit one under the other with a small gap; [k] is screen points per page unit.
enum Ink {
    static let gap = 16.0
    static func top(of page: Int) -> Double { Double(page) * (Page.height + gap) }
    /// Which page a height falls on, and the height within it.
    static func page(at y: Double, pages: Int) -> (Int, Double) {
        let p = y.isFinite ? min(max(0, Int(min(max(0, y / (Page.height + gap)), 1e6))), max(0, pages - 1)) : 0; return (p, y - top(of: p))
    }
    static func argb(_ c: UIColor) -> Int64 {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0; c.getRed(&r, green: &g, blue: &b, alpha: &a)
        // Wide colours reach below 0 and above 1, which a byte cannot hold.
        func byte(_ c: CGFloat) -> UInt32 { UInt32((min(max(c.isFinite ? c : 0, 0), 1) * 255).rounded()) }
        let v = byte(a) << 24 | byte(r) << 16 | byte(g) << 8 | byte(b)
        return Int64(Int32(bitPattern: v))
    }
    static func color(_ argb: Int64) -> UIColor {
        let v = UInt32(bitPattern: Int32(truncatingIfNeeded: argb))
        return UIColor(red: CGFloat((v >> 16) & 0xff) / 255, green: CGFloat((v >> 8) & 0xff) / 255, blue: CGFloat(v & 0xff) / 255, alpha: CGFloat((v >> 24) & 0xff) / 255)
    }
    static func tool(_ t: PKInk.InkType) -> String { switch t { case .pencil: "PENCIL"; case .marker: "HIGHLIGHTER"; default: "PEN" } }
    static func inkType(_ t: String) -> PKInk.InkType { switch t { case "PENCIL": .pencil; case "HIGHLIGHTER": .marker; default: .pen } }

    /// A PencilKit stroke written here, in page units, on the page where it starts.
    static func folio(_ s: PKStroke, k: Double, pages: Int, order: Int64, id: String) -> Stroke { folio(s, Array(s.path), k: k, pages: pages, order: order, id: id) }
    static func folio(_ s: PKStroke, _ points: [PKStrokePoint], k: Double, pages: Int, order: Int64, id: String) -> Stroke {
        let first = points.first.map { $0.location.applying(s.transform) } ?? .zero, began = points.first?.timeOffset ?? 0
        let (page, _) = page(at: Double(first.y) / k, pages: pages); let top = top(of: page)
        let samples = points.map { p -> Sample in let at = p.location.applying(s.transform)
            return Sample(x: Double(at.x) / k, y: Double(at.y) / k - top, ms: Int64((p.timeOffset - began) * 1000), pressure: Double(p.force)) }
        let width = points.isEmpty ? 2 : points.map { Double($0.size.width) }.reduce(0, +) / Double(points.count) / k
        return .made(id: id, page: page, tool: tool(s.ink.inkType), color: argb(s.ink.color), width: max(0.5, width), order: order, samples: samples)
    }
    /// What is left of a stroke to see: all of it, or the pieces the eraser left. PencilKit keeps the whole path and hides the rest behind a mask.
    static func pieces(_ s: PKStroke) -> [[PKStrokePoint]] {
        if s.mask == nil { return [Array(s.path)] }
        return s.maskedPathRanges.map { r in var p = Array(s.path.interpolatedPoints(in: r, by: .parametricStep(1))); if r.upperBound > r.lowerBound { p.append(s.path.interpolatedPoint(at: r.upperBound)) }; return p }.filter { !$0.isEmpty }
    }
    /// A stroke from the shared format, drawn by PencilKit where its page is. [date] tells strokes apart when the drawing changes.
    static func pencil(_ s: Stroke, k: Double, date: Date) -> PKStroke {
        let top = top(of: s.page)
        let points = s.samples.map { p in PKStrokePoint(location: CGPoint(x: p.x * k, y: (p.y + top) * k), timeOffset: Double(p.ms) / 1000,
                                                        size: CGSize(width: s.width * k, height: s.width * k), opacity: 1, force: CGFloat((p.pressure ?? 1) > 0 ? (p.pressure ?? 1) : 1), azimuth: 0, altitude: .pi / 2) }
        return PKStroke(ink: PKInk(inkType(s.tool), color: color(s.color)), path: PKStrokePath(controlPoints: points, creationDate: date))
    }
    /// Everything that can change about a drawn stroke: a stroke that still looks like this is unchanged.
    struct Look: Hashable { let birth: TimeInterval, count: Int, bounds: [CGFloat], moved: [CGFloat], ink: String, color: Int64, left: [ClosedRange<CGFloat>] }
    static func key(_ s: PKStroke) -> Look { let b = s.renderBounds, t = s.transform
        return Look(birth: birth(s), count: s.path.count, bounds: [b.minX, b.minY, b.width, b.height], moved: [t.a, t.b, t.c, t.d, t.tx, t.ty], ink: s.ink.inkType.rawValue, color: argb(s.ink.color), left: s.mask == nil ? [] : s.maskedPathRanges) }
    /// What stays the same when a stroke is moved, recoloured or partly erased.
    static func birth(_ s: PKStroke) -> TimeInterval { s.path.creationDate.timeIntervalSince1970 }
}

/// The pages behind the ink, and type printed as ink on another device (kept exactly as it came). Only the pages near what is on screen exist, so a long
/// notebook takes no more memory than a short one.
final class PagesView: UIView {
    final class PageView: UIView {
        var k = 1.0, printed: [Stroke] = []
        override func draw(_ rect: CGRect) {
            guard let c = UIGraphicsGetCurrentContext() else { return }
            c.setFillColor(UIColor.white.cgColor); c.fill(bounds); c.setStrokeColor(UIColor.separator.cgColor); c.stroke(bounds)
            for s in printed { c.setFillColor(Ink.color(s.color).cgColor)
                for o in s.outlines where o.count > 2 { c.beginPath(); c.move(to: CGPoint(x: o[0].0 * k, y: o[0].1 * k)); for p in o.dropFirst() { c.addLine(to: CGPoint(x: p.0 * k, y: p.1 * k)) }; c.closePath() }
                c.fillPath(using: .evenOdd) }
        }
    }
    private var pages = 0, k = 1.0, printed: [Int: [Stroke]] = [:]
    private(set) var shown: [Int: PageView] = [:]
    override init(frame: CGRect) { super.init(frame: frame); backgroundColor = .clear; isUserInteractionEnabled = false }
    required init?(coder: NSCoder) { fatalError() }
    func set(pages: Int, k: Double, printed: [Stroke]) { self.pages = pages; self.k = k; self.printed = Dictionary(grouping: printed, by: \.page); shown.values.forEach { $0.removeFromSuperview() }; shown = [:] }
    /// Pages within half a screen of [part] are there; the others are let go.
    func show(_ part: CGRect) {
        guard pages > 0, part.height > 0 else { return }
        let step = (Page.height + Ink.gap) * k, near = part.insetBy(dx: 0, dy: -part.height / 2); func at(_ y: CGFloat) -> Int { min(max(0, Int(max(0, min(Double(y) / step, 1e6)))), pages - 1) }
        let want = at(near.minY)...at(near.maxY)
        for (p, v) in shown where !want.contains(p) { v.removeFromSuperview(); shown[p] = nil }
        for p in want where shown[p] == nil { let v = PageView(frame: CGRect(x: 0, y: Ink.top(of: p) * k, width: Page.width * k, height: Page.height * k)); v.k = k; v.printed = printed[p] ?? []; v.backgroundColor = .white; v.isUserInteractionEnabled = false; addSubview(v); shown[p] = v }
    }
}

/// A canvas that says when its width changes, so the pages are laid out for the width really shown.
final class FolioCanvas: PKCanvasView {
    var resized: ((CGFloat) -> Void)?; private var last: CGFloat = 0
    var under: UIView?
    /// Undo for the ink alone. What it could bring back belongs to the drawing as it is laid out now, so it starts again when the page is laid out afresh.
    private let ink = UndoManager()
    override var undoManager: UndoManager? { ink }
    override func layoutSubviews() { super.layoutSubviews(); if let u = under, subviews.first !== u { sendSubviewToBack(u) }; if bounds.width > 0, abs(bounds.width - last) > 0.5 { last = bounds.width; resized?(bounds.width) }; (under as? PagesView)?.show(bounds) }
}

/// A notebook page set for Apple Pencil and touch. Every change is turned into shared strokes and handed to [changed].
struct InkCanvas: UIViewRepresentable {
    var doc: Doc
    var pencilOnly = false
    /// Moves on when the note was changed by something other than this canvas, which then shows it afresh.
    var version = 0
    var changed: ([Stroke], Int) -> Void
    final class Coordinator: NSObject, PKCanvasViewDelegate {
        var parent: InkCanvas; var k = 1.0; var pages = 1; var printed: [Stroke] = []; var loading = false
        /// Every look a stroke has had since the note was opened, with what was stored for it, and each stroke by its birth: so undo brings back the stroke that
        /// was there, and one that is moved or recoloured keeps its reading, its link and its id.
        private var seen: [Ink.Look: [[Stroke]]] = [:]; private var born: [TimeInterval: Stroke] = [:]
        var docId = ""; var version = 0; var picker: PKToolPicker?; var pickerShown = false
        let pagesView = PagesView(frame: .zero)
        /// The note as this canvas last showed or changed it, and its strokes in the order they are handed on.
        private var current: Doc, last: [Stroke] = []
        private var using = false, waiting: CGFloat?
        init(_ p: InkCanvas) { parent = p; current = p.doc }
        func canvasViewDidBeginUsingTool(_ canvas: PKCanvasView) { using = true }
        func canvasViewDidEndUsingTool(_ canvas: PKCanvasView) { using = false; guard waiting != nil else { return }
            // The finished stroke is handed over just after the pen lifts.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self, weak canvas] in guard let self, let canvas, !using, let w = waiting else { return }; fit(canvas, width: w) } }
        /// The page laid out for another width, never under a pen that is still down.
        func fit(_ canvas: PKCanvasView, width: CGFloat) {
            if using { waiting = width; return }; waiting = nil
            if docId == current.id { canvasViewDrawingDidChange(canvas) }
            load(canvas, current, width: width)
        }
        func canvasViewDrawingDidChange(_ canvas: PKCanvasView) {
            if loading { return }
            // Two strokes can look the same (a line drawn twice): each stored stroke is claimed once, so no id is ever written twice.
            let drawn = canvas.drawing.strokes, keys = drawn.map(Ink.key); var used = Set(printed.map(\.id)), now = [[Stroke]?](repeating: nil, count: drawn.count), order = Int64(Date().timeIntervalSince1970 * 1000)
            for i in drawn.indices { if let same = seen[keys[i]]?.first(where: { $0.allSatisfy { !used.contains($0.id) } }) { now[i] = same; used.formUnion(same.map(\.id)) } }       // unchanged, or back again: its stored form
            for i in drawn.indices where now[i] == nil { let s = drawn[i], old = born[Ink.birth(s)]; var made: [Stroke] = []
                for piece in Ink.pieces(s) { order += 1; var x = Ink.folio(s, piece, k: k, pages: pages, order: old?.order ?? order, id: UUID().uuidString.lowercased())
                    if let old { let mine = !used.contains(old.id); var raw = old.raw; for f in ["page", "tool", "color", "width", "samples", "outlines", "dx", "dy", "scale"] { raw[f] = x.raw[f] }
                        // The first piece is still the stroke that was read; other pieces, and a pasted copy, were never read themselves.
                        if !mine { raw["id"] = x.raw["id"]; raw["transcript"] = .string(""); if s.mask == nil { raw["group"] = .null; raw["link"] = .null } }; x.raw = raw }
                    used.insert(x.id); made.append(x) }
                if old == nil, let f = made.first { born[Ink.birth(s)] = f }
                now[i] = made; seen[keys[i], default: []].append(made) }
            let out = printed + now.flatMap { $0 ?? [] }
            canvas.accessibilityValue = "\(out.count) strokes"
            if out == last { return }
            last = out; current.strokes = out; parent.changed(out, pages)
        }
        func load(_ canvas: PKCanvasView, _ doc: Doc, width: CGFloat) {
            loading = true; defer { loading = false }
            current = doc; docId = doc.id; pages = doc.pages; k = max(0.2, Double(width) / Page.width)
            let all = doc.strokes; printed = all.filter(\.printed); seen = [:]; born = [:]; let ink = all.filter { !$0.printed }; last = printed + ink
            canvas.drawing = PKDrawing(strokes: ink.enumerated().map { i, s in Ink.pencil(s, k: k, date: Date(timeIntervalSince1970: Double(i) + 1)) })
            for (s, pk) in zip(ink, canvas.drawing.strokes) { seen[Ink.key(pk), default: []].append([s]); born[Ink.birth(pk)] = s }
            canvas.undoManager?.removeAllActions()
            layout(canvas)
            canvas.accessibilityValue = "\(all.count) strokes"
        }
        /// The strokes kept here are what the next pen stroke writes back, so a note changed elsewhere is loaded again first.
        func update(_ v: PKCanvasView, _ doc: Doc, version: Int) {
            current = doc
            if docId != doc.id || self.version != version { self.version = version; load(v, doc, width: v.bounds.width) }
            else if pages != doc.pages { pages = doc.pages; layout(v) }
        }
        /// The tool picker comes up once, when the page is first laid out; after that the canvas never takes focus from the title or a text field.
        func showPicker(_ v: PKCanvasView) {
            guard let p = picker, v.window != nil, v.bounds.width > 0, !pickerShown else { return }
            pickerShown = true; p.setVisible(true, forFirstResponder: v); p.addObserver(v); DispatchQueue.main.async { v.becomeFirstResponder() }
        }
        func layout(_ canvas: PKCanvasView) {
            let size = CGSize(width: Page.width * k, height: (Ink.top(of: pages - 1) + Page.height) * k)
            canvas.contentSize = size; pagesView.frame = CGRect(origin: .zero, size: size); canvas.sendSubviewToBack(pagesView); pagesView.set(pages: pages, k: k, printed: printed); pagesView.show(canvas.bounds)
        }
    }
    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> FolioCanvas {
        let v = FolioCanvas(); let c = context.coordinator
        v.resized = { [weak v] w in guard let v else { return }; c.fit(v, width: w); c.showPicker(v) }; v.delegate = context.coordinator; v.backgroundColor = .clear; v.isOpaque = false
        v.drawingPolicy = pencilOnly ? .pencilOnly : .anyInput; v.tool = PKInkingTool(.pen, color: .black, width: 3)
        // Paper is paper: in dark mode the page stays white, so black ink never turns invisible here or on another device.
        v.overrideUserInterfaceStyle = .light
        // Only the inks the shared format has. Another ink would come back as a plain pen line, a wash of water colour as a solid band.
        v.maximumSupportedContentVersion = .version1
        v.minimumZoomScale = 1; v.maximumZoomScale = 1; v.alwaysBounceVertical = true
        v.insertSubview(context.coordinator.pagesView, at: 0); v.under = context.coordinator.pagesView
        v.isAccessibilityElement = true; v.accessibilityLabel = "Notebook pages"; v.accessibilityIdentifier = "canvas"
        let p = PKToolPicker(); p.maximumSupportedContentVersion = .version1; context.coordinator.picker = p
        return v
    }
    func updateUIView(_ v: FolioCanvas, context: Context) {
        context.coordinator.parent = self
        v.drawingPolicy = pencilOnly ? .pencilOnly : .anyInput
        // Laid out only once the real width is known; until then there is nothing to draw against.
        guard v.bounds.width > 0 else { return }
        context.coordinator.update(v, doc, version: version)
        context.coordinator.showPicker(v)
    }
}
