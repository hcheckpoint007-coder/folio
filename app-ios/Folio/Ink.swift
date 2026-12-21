import PencilKit
import SwiftUI
import UIKit

/// Between PencilKit and the shared stroke format. Pages sit one under the other with a small gap; [k] is screen points per page unit.
enum Ink {
    static let gap = 16.0
    static func top(of page: Int) -> Double { Double(page) * (Page.height + gap) }
    /// Which page a height falls on, and the height within it.
    static func page(at y: Double, pages: Int) -> (Int, Double) {
        let p = min(max(0, Int(y / (Page.height + gap))), max(0, pages - 1)); return (p, y - top(of: p))
    }
    static func argb(_ c: UIColor) -> Int64 {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0; c.getRed(&r, green: &g, blue: &b, alpha: &a)
        let v = UInt32(a * 255) << 24 | UInt32(r * 255) << 16 | UInt32(g * 255) << 8 | UInt32(b * 255)
        return Int64(Int32(bitPattern: v))
    }
    static func color(_ argb: Int64) -> UIColor {
        let v = UInt32(bitPattern: Int32(truncatingIfNeeded: argb))
        return UIColor(red: CGFloat((v >> 16) & 0xff) / 255, green: CGFloat((v >> 8) & 0xff) / 255, blue: CGFloat(v & 0xff) / 255, alpha: CGFloat((v >> 24) & 0xff) / 255)
    }
    static func tool(_ t: PKInk.InkType) -> String { switch t { case .pencil: "PENCIL"; case .marker: "HIGHLIGHTER"; default: "PEN" } }
    static func inkType(_ t: String) -> PKInk.InkType { switch t { case "PENCIL": .pencil; case "HIGHLIGHTER": .marker; default: .pen } }

    /// A PencilKit stroke written here, in page units, on the page where it starts.
    static func folio(_ s: PKStroke, k: Double, pages: Int, order: Int64, id: String) -> Stroke {
        let points = Array(s.path); let first = points.first.map { $0.location.applying(s.transform) } ?? .zero
        let (page, _) = page(at: Double(first.y) / k, pages: pages); let top = top(of: page)
        let samples = points.map { p -> Sample in let at = p.location.applying(s.transform)
            return Sample(x: Double(at.x) / k, y: Double(at.y) / k - top, ms: Int64(p.timeOffset * 1000), pressure: Double(p.force)) }
        let width = points.isEmpty ? 2 : points.map { Double($0.size.width) }.reduce(0, +) / Double(points.count) / k
        return .made(id: id, page: page, tool: tool(s.ink.inkType), color: argb(s.ink.color), width: max(0.5, width), order: order, samples: samples)
    }
    /// A stroke from the shared format, drawn by PencilKit where its page is. [date] tells strokes apart when the drawing changes.
    static func pencil(_ s: Stroke, k: Double, date: Date) -> PKStroke {
        let top = top(of: s.page)
        let points = s.samples.map { p in PKStrokePoint(location: CGPoint(x: p.x * k, y: (p.y + top) * k), timeOffset: Double(p.ms) / 1000,
                                                        size: CGSize(width: s.width * k, height: s.width * k), opacity: 1, force: CGFloat((p.pressure ?? 1) > 0 ? (p.pressure ?? 1) : 1), azimuth: 0, altitude: .pi / 2) }
        return PKStroke(ink: PKInk(inkType(s.tool), color: color(s.color)), path: PKStrokePath(controlPoints: points, creationDate: date))
    }
    /// What tells one drawn stroke from another across a change: unchanged strokes keep all three.
    static func key(_ s: PKStroke) -> String { "\(s.path.creationDate.timeIntervalSince1970)|\(s.path.count)|\(NSCoder.string(for: s.renderBounds))" }
}

/// The pages behind the ink, and type printed as ink on another device (kept exactly as it came).
final class PagesView: UIView {
    var pages = 1 { didSet { setNeedsDisplay() } }
    var k = 1.0 { didSet { setNeedsDisplay() } }
    var printed: [Stroke] = [] { didSet { setNeedsDisplay() } }
    override init(frame: CGRect) { super.init(frame: frame); backgroundColor = .clear; isUserInteractionEnabled = false }
    required init?(coder: NSCoder) { fatalError() }
    override func draw(_ rect: CGRect) {
        guard let c = UIGraphicsGetCurrentContext() else { return }
        for p in 0..<pages { let r = CGRect(x: 0, y: Ink.top(of: p) * k, width: Page.width * k, height: Page.height * k)
            c.setFillColor(UIColor.systemBackground.cgColor); c.fill(r); c.setStrokeColor(UIColor.separator.cgColor); c.stroke(r) }
        for s in printed { c.setFillColor(Ink.color(s.color).cgColor); let top = Ink.top(of: s.page)
            for o in s.outlines where o.count > 2 { c.beginPath(); c.move(to: CGPoint(x: o[0].0 * k, y: (o[0].1 + top) * k))
                for p in o.dropFirst() { c.addLine(to: CGPoint(x: p.0 * k, y: (p.1 + top) * k)) }; c.closePath() }
            c.fillPath(using: .evenOdd) }
    }
}

/// A canvas that says when its width changes, so the pages are laid out for the width really shown.
final class FolioCanvas: PKCanvasView {
    var resized: ((CGFloat) -> Void)?; private var last: CGFloat = 0
    var under: UIView?
    override func layoutSubviews() { super.layoutSubviews(); if let u = under, subviews.first !== u { sendSubviewToBack(u) }; if bounds.width > 0, abs(bounds.width - last) > 0.5 { last = bounds.width; resized?(bounds.width) } }
}

/// A notebook page set for Apple Pencil and touch. Every change is turned into shared strokes and handed to [changed].
struct InkCanvas: UIViewRepresentable {
    var doc: Doc
    var pencilOnly = false
    var changed: ([Stroke], Int) -> Void
    final class Coordinator: NSObject, PKCanvasViewDelegate {
        var parent: InkCanvas; var ids: [String: String] = [:]; var kept: [String: Stroke] = [:]; var k = 1.0; var pages = 1; var printed: [Stroke] = []; var loading = false
        var docId = ""; var picker: PKToolPicker?; var pickerShown = false
        let pagesView = PagesView(frame: .zero)
        init(_ p: InkCanvas) { parent = p }
        func canvasViewDrawingDidChange(_ canvas: PKCanvasView) {
            if loading { return }
            var next: [String: String] = [:]; var order = Int64(Date().timeIntervalSince1970 * 1000)
            var out = printed
            for s in canvas.drawing.strokes { let key = Ink.key(s)
                if let id = ids[key], let old = kept[id] { next[key] = id; out.append(old) }       // unchanged: its stored form, with its reading, as it was
                else { let id = UUID().uuidString.lowercased(); next[key] = id; order += 1
                    let made = Ink.folio(s, k: k, pages: pages, order: order, id: id); kept[id] = made; out.append(made) } }
            ids = next
            canvas.accessibilityValue = "\(out.count) strokes"
            parent.changed(out, pages)
        }
        func load(_ canvas: PKCanvasView, _ doc: Doc, width: CGFloat) {
            loading = true; defer { loading = false }
            docId = doc.id; pages = doc.pages; k = max(0.2, Double(width) / Page.width)
            let all = doc.strokes; printed = all.filter(\.printed); kept = [:]; ids = [:]
            var drawn: [PKStroke] = []
            for (i, s) in all.filter({ !$0.printed }).enumerated() { let pk = Ink.pencil(s, k: k, date: Date(timeIntervalSince1970: Double(i) + 1)); drawn.append(pk)
                ids[Ink.key(pk)] = s.id; kept[s.id] = s }
            canvas.drawing = PKDrawing(strokes: drawn)
            layout(canvas)
            canvas.accessibilityValue = "\(all.count) strokes"
        }
        /// The tool picker comes up once, when the page is first laid out; after that the canvas never takes focus from the title or a text field.
        func showPicker(_ v: PKCanvasView) {
            guard let p = picker, v.window != nil, v.bounds.width > 0, !pickerShown else { return }
            pickerShown = true; p.setVisible(true, forFirstResponder: v); p.addObserver(v); DispatchQueue.main.async { v.becomeFirstResponder() }
        }
        func layout(_ canvas: PKCanvasView) {
            let size = CGSize(width: Page.width * k, height: (Ink.top(of: pages - 1) + Page.height) * k)
            canvas.contentSize = size; pagesView.frame = CGRect(origin: .zero, size: size); canvas.sendSubviewToBack(pagesView); pagesView.pages = pages; pagesView.k = k; pagesView.printed = printed
        }
    }
    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> FolioCanvas {
        let v = FolioCanvas(); let c = context.coordinator
        v.resized = { [weak v] w in guard let v else { return }; c.load(v, c.parent.doc, width: w); c.showPicker(v) }; v.delegate = context.coordinator; v.backgroundColor = .clear; v.isOpaque = false
        v.drawingPolicy = pencilOnly ? .pencilOnly : .anyInput; v.tool = PKInkingTool(.pen, color: .label, width: 3)
        v.minimumZoomScale = 1; v.maximumZoomScale = 1; v.alwaysBounceVertical = true
        v.insertSubview(context.coordinator.pagesView, at: 0); v.under = context.coordinator.pagesView
        v.isAccessibilityElement = true; v.accessibilityLabel = "Notebook pages"; v.accessibilityIdentifier = "canvas"
        context.coordinator.picker = PKToolPicker()
        return v
    }
    func updateUIView(_ v: FolioCanvas, context: Context) {
        context.coordinator.parent = self
        v.drawingPolicy = pencilOnly ? .pencilOnly : .anyInput
        // Laid out only once the real width is known; until then there is nothing to draw against.
        guard v.bounds.width > 0 else { return }
        if context.coordinator.docId != doc.id { context.coordinator.load(v, doc, width: v.bounds.width) }
        else if context.coordinator.pages != doc.pages { context.coordinator.pages = doc.pages; context.coordinator.layout(v) }
        context.coordinator.showPicker(v)
    }
}
