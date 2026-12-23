import AppKit
import SwiftUI

/// One of the offline workflows, as the shared library describes it: a title and rows to draw. Nothing about the work itself is decided here.
struct FlowSheet: Decodable {
    struct Row: Decodable, Identifiable {
        struct Node: Decodable, Identifiable { let node, label: String; let x: Double, y: Double; let page: Int; let parent: String?; var id: String { node } }
        let kind: String; var text, style, key, label, value, flow, id_, title, count: String?
        var multi, on, primary, tank: Bool?; var set: [String: String]?; var page, offset: Int?; var points: [String]?; var rate, span: Double?; var nodes: [Node]?
        let id = UUID()
        enum CodingKeys: String, CodingKey { case kind, text, style, key, label, value, flow, id_ = "id", title, count, multi, on, primary, tank, set, page, offset, points, rate, span, nodes }
    }
    let title: String; let rows: [Row]; let step: String?; let library: LibrarySnapshot?; let open: String?
}
struct FlowName: Decodable { let name, title: String }

@MainActor @Observable final class FlowModel {
    @ObservationIgnored private weak var workspace: WorkspaceController?
    let note: String; private(set) var name: String; private(set) var sheet: FlowSheet?; private(set) var problem: String?; private(set) var working = false
    var input: [String: String] = [:]
    init(_ name: String, note: String, workspace: WorkspaceController) { self.name = name; self.note = note; self.workspace = workspace; press(name, [:]) }

    func press(_ flow: String, _ set: [String: String]) {
        guard let w = workspace, !working else { return }
        if flow != name { input = [:]; name = flow }; input.merge(set) { $1 }; working = true; problem = nil
        Task { defer { working = false }
            // What is being typed in the note is saved first, so the sheet reads the note as it is.
            guard await w.library.flushAll() else { problem = "The note could not be saved, so nothing was started."; return }
            do { let s: FlowSheet = try await w.library.call("flow", ["name": .string(flow), "id": .string(note), "input": .object(input.mapValues(JSON.string))])
                sheet = s; for r in s.rows { if let k = r.key { if let v = r.value { input[k] = v } else if let on = r.on { input[k] = on ? "true" : "false" } } }
                if let l = s.library { await w.library.reload(l); NotificationCenter.default.post(name: .libraryChanged, object: w.library) }
                if let step = s.step { EvidenceModel.undoable(step, s.title, w) }
                if let made = s.open { w.open(made) }
            } catch { problem = error.localizedDescription } }
    }
    func open(_ r: FlowSheet.Row) { guard let w = workspace, let id = r.id_ else { return }; w.dismissSheet()
        w.open(id, at: Destination(id: id, title: "", kind: w.library[id]?.kind ?? .note, page: r.page, excerpt: nil, stroke: nil))
        if let o = r.offset { Task { try? await Task.sleep(for: .milliseconds(400)); if let e = w.area.activeEditor, w.session?.id == id { e.reveal(ResumePlace.caret(o, in: e.text.string)) } } } }
    func close() { workspace?.dismissSheet() }
}

struct FlowView: View {
    @Bindable var model: FlowModel
    private func text(_ key: String) -> Binding<String> { Binding { model.input[key] ?? "" } set: { model.input[key] = $0 } }
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(model.sheet?.title ?? "").font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader).padding(.bottom, 10)
            ScrollView { VStack(alignment: .leading, spacing: 8) { ForEach(model.sheet?.rows ?? []) { row($0) }
                if let p = model.problem { Text(p).foregroundStyle(.red) } }.frame(maxWidth: .infinity, alignment: .leading).padding(.trailing, 8) }
            Divider().padding(.vertical, 10)
            HStack { if model.working { ProgressView().controlSize(.small) }; Spacer(); Button("Done") { model.close() }.keyboardShortcut(.cancelAction) }
        }.padding(20).frame(minWidth: 520, minHeight: 420)
    }
    @ViewBuilder private func row(_ r: FlowSheet.Row) -> some View {
        switch r.kind {
        case "text": Text(r.text ?? "").font(r.style == "title" ? .headline : r.style == "soft" ? .callout : .body).foregroundStyle(r.style == "soft" ? AnyShapeStyle(.secondary) : r.style == "accent" ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary)).textSelection(.enabled)
        case "field": if r.multi == true { Text(r.label ?? "").font(.callout).foregroundStyle(.secondary); TextEditor(text: text(r.key!)).font(.body).frame(minHeight: 70).overlay(RoundedRectangle(cornerRadius: 5).stroke(.separator)).accessibilityLabel(r.label ?? "") }
            else { LabeledContent(r.label ?? "") { TextField(r.label ?? "", text: text(r.key!)).labelsHidden().textFieldStyle(.roundedBorder) } }
        case "check": Toggle(r.label ?? "", isOn: Binding { model.input[r.key!] == "true" } set: { model.input[r.key!] = $0 ? "true" : "false" })
        case "button": Button(r.label ?? "") { model.press(r.flow ?? model.name, r.set ?? [:]) }.buttonStyle(.bordered).tint(r.primary == true ? .accentColor : nil).disabled(model.working)
        case "open": Button(r.label ?? "") { model.open(r) }.buttonStyle(.link)
        case "slide": VStack(alignment: .leading, spacing: 14) { Text(r.title ?? "").font(.largeTitle.weight(.semibold)); ForEach(Array((r.points ?? []).enumerated()), id: \.offset) { Text("•  " + $0.element).font(.title2) }; Text(r.count ?? "").foregroundStyle(.secondary) }.padding(24).frame(maxWidth: .infinity, minHeight: 260, alignment: .topLeading).background(.background.secondary, in: RoundedRectangle(cornerRadius: 10))
        case "rate": RateView(rate: r.rate ?? 1, span: r.span ?? 1, tank: r.tank ?? false).id("\(r.rate ?? 0) \(r.span ?? 0) \(r.tank ?? false)")
        case "map": MapView(nodes: r.nodes ?? [], model: model, note: r)
        default: EmptyView()
        }
    }
}

/// Visits arriving, or a tank emptying, at a constant rate: played, scrubbed, always with its sum, and as a table.
struct RateView: View {
    let rate, span: Double; let tank: Bool
    @State private var at = 0.0; @State private var playing = false
    private var end: Double { tank ? span / rate : span }
    static func plain(_ v: Double) -> String { v == v.rounded() ? String(Int(v)) : String(format: "%.2f", v) }
    private var sum: String { tank ? "\(Self.plain(span)) − \(Self.plain(rate)) × \(Self.plain(at)) = \(Self.plain(max(0, span - rate * at))) litres" : "\(Self.plain(rate)) × \(Self.plain(at)) = \(Self.plain(rate * at))" }
    var body: some View {
        VStack(alignment: .leading) {
            Canvas { c, size in
                if tank { let box = CGRect(x: size.width / 2 - 60, y: 4, width: 120, height: size.height - 8); c.stroke(Path(box), with: .color(.secondary)); let h = box.height * max(0, 1 - rate * at / span); c.fill(Path(CGRect(x: box.minX, y: box.maxY - h, width: box.width, height: h)), with: .color(.accentColor)) }
                else { let n = min(400, Int(rate * span)); let across = 20; for i in 0..<n { let r = CGRect(x: 6 + Double(i % across) * (size.width - 12) / Double(across), y: 6 + Double(i / across) * 18, width: 12, height: 12); c.fill(Path(ellipseIn: r), with: .color(Double(i) < rate * at ? .accentColor : .secondary.opacity(0.25))) } }
            }.frame(height: 150).accessibilityHidden(true)
            HStack { Button(playing ? "Pause" : "Play") { if at >= end { at = 0 }; playing.toggle() }; Slider(value: $at, in: 0...end) { Text("Minutes") }.labelsHidden().accessibilityValue(sum) }
            Text(sum).font(.title3.monospacedDigit()); Text(tank ? "Empty after \(Self.plain(end)) minutes" : "All \(Self.plain(span)) minutes: \(Self.plain(rate * span))").foregroundStyle(.secondary)
            DisclosureGroup("As a table") { ForEach(0...min(60, Int(end)), id: \.self) { Text("minute \($0): \(Self.plain(tank ? max(0, span - rate * Double($0)) : rate * Double($0)))").monospacedDigit().frame(maxWidth: .infinity, alignment: .leading) } }
        }.task(id: playing) { while playing, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(33)); at = min(end, at + end / 180); if at >= end { playing = false } } }
    }
}

/// A mind map of the headings: drag a branch onto another, or use its menu; double-click opens its page. The same branches as a list for the keyboard and VoiceOver.
struct MapView: View {
    let nodes: [FlowSheet.Row.Node]; let model: FlowModel; let note: FlowSheet.Row
    @State private var zoom = 1.0; @State private var drag: (String, CGSize)?
    private func at(_ n: FlowSheet.Row.Node, _ o: CGPoint) -> CGPoint { CGPoint(x: o.x + n.x * 190 * zoom, y: o.y + n.y * 34 * zoom) }
    var body: some View {
        let reach = nodes.map { abs($0.x) }.max() ?? 1, tall = nodes.map { abs($0.y) }.max() ?? 1
        let size = CGSize(width: max(480, (reach * 380 + 200) * zoom), height: max(260, (tall * 68 + 80) * zoom)), o = CGPoint(x: size.width / 2, y: size.height / 2)
        VStack(alignment: .leading) {
            HStack { Button("Zoom Out") { zoom = max(0.4, zoom / 1.25) }; Button("Zoom In") { zoom = min(2.5, zoom * 1.25) } }
            ScrollView([.horizontal, .vertical]) { ZStack {
                Canvas { c, _ in for n in nodes { if let p = nodes.first(where: { $0.node == n.parent }) { var l = Path(); l.move(to: at(p, o)); l.addLine(to: at(n, o)); c.stroke(l, with: .color(.secondary)) } } }
                ForEach(nodes) { n in Text(n.label).lineLimit(1).font(n.parent == nil ? .headline : .callout).padding(.horizontal, 8).padding(.vertical, 4).frame(maxWidth: 176).fixedSize()
                    .background(.background, in: Capsule()).overlay(Capsule().stroke(.separator)).offset(drag?.0 == n.node ? drag!.1 : .zero).position(at(n, o))
                    .onTapGesture(count: 2) { open(n) }
                    .gesture(DragGesture().onChanged { drag = (n.node, $0.translation) }.onEnded { g in drag = nil; let end = CGPoint(x: at(n, o).x + g.translation.width, y: at(n, o).y + g.translation.height)
                        if let to = nodes.filter({ $0.node != n.node }).min(by: { hypot(at($0, o).x - end.x, at($0, o).y - end.y) < hypot(at($1, o).x - end.x, at($1, o).y - end.y) }), hypot(at(to, o).x - end.x, at(to, o).y - end.y) < 60 { model.press("map", ["node": n.node, "onto": to.node, "way": ""]) } })
                    .contextMenu { moves(n) } }
            }.frame(width: size.width, height: size.height) }.frame(height: 320).accessibilityHidden(true)
            DisclosureGroup("As a list") { ForEach(nodes.filter { $0.parent != nil }) { n in HStack { Button(n.label) { open(n) }.buttonStyle(.link); Spacer(); Menu("Move") { moves(n) }.fixedSize() } } }
        }
    }
    private func open(_ n: FlowSheet.Row.Node) { var r = note; r.page = n.page; model.open(r) }
    @ViewBuilder private func moves(_ n: FlowSheet.Row.Node) -> some View { ForEach([("Up", "UP"), ("Down", "DOWN"), ("In", "IN"), ("Out", "OUT")], id: \.1) { t in Button(t.0) { model.press("map", ["node": n.node, "way": t.1, "onto": ""]) } } }
}

extension WorkspaceController {
    static let flows: [(String, String)] = [("Catch Me Up", "catch"), ("Correct a Number\u{2026}", "correct"), ("Work Out the Total", "total"), ("Make Checklist\u{2026}", "checklist"), ("Find in My Notes\u{2026}", "find"), ("", ""),
        ("Organize This Notebook\u{2026}", "organize"), ("Teach Me This Page\u{2026}", "teach"), ("Make This Look Professional\u{2026}", "clean"), ("Turn into a Presentation\u{2026}", "slides"), ("Check My Work\u{2026}", "check"),
        ("Prepare for the Exam\u{2026}", "exam"), ("Connect to Previous Notes\u{2026}", "connect"), ("Explain with an Animation\u{2026}", "rate"), ("Mind Map\u{2026}", "map"), ("Change These Cards\u{2026}", "cards")]
    @objc func startFlow(_ sender: Any?) { if let name = (sender as? NSMenuItem)?.representedObject as? String { startFlow(named: name) } }
    @discardableResult func startFlow(named name: String) -> FlowModel? {
        guard let id = session?.id else { inspector.flash("Open a note first."); return nil }
        let m = FlowModel(name, note: id, workspace: self); sheet(FlowView(model: m), NSSize(width: 640, height: 600)); return m
    }
}
extension Dictionary where Key == String, Value == JSON { var json: JSON { .object(self) } }
