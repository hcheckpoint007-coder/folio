import AppKit
import SwiftUI

/// The three places work happens in. The window around them stays.
enum Room: String, CaseIterable { case write = "Write", research = "Research", explore = "Explore"
    var index: Int { Self.allCases.firstIndex(of: self)! } }

/// The agreed reference movement for one value that is driven by the display: fixed steps of a sixtieth of a second, seen in between, taken up from where it is.
struct Pull {
    var at: Double, speed = 0.0, goal: Double; let pull: Double, drag: Double
    private var x0 = 0.0, v0 = 0.0, x1 = 0.0, v1 = 0.0, part = 0.0, ready = false
    init(_ at: Double, _ role: Role) { self.at = at; goal = at; pull = role.pull; drag = role.drag }
    mutating func aim(_ to: Double) { if to != goal { goal = to; ready = false } }
    mutating func jump(_ to: Double) { at = to; goal = to; speed = 0; ready = false }
    var settled: Bool { abs(goal - at) < 0.004 && abs(speed) < 0.04 }
    private func next(_ x: Double, _ v: Double) -> (Double, Double) { let h = 1.0 / 60; var w = v + (goal - x) * pull * h; w *= exp(-drag * h); return (x + w * h, w) }
    mutating func step(_ dt: Double) {
        guard dt > 0 else { return }; if !ready { x0 = at; v0 = speed; (x1, v1) = next(x0, v0); part = 0; ready = true }; part += dt * 60
        while part >= 1 { x0 = x1; v0 = v1; (x1, v1) = next(x0, v0); part -= 1 }
        at = x0 + (x1 - x0) * part; speed = v0 + (v1 - v0) * part
    }
}

/// A part of the window that can step aside for another. From that moment it takes no click and is not read aloud, however much of it is still seen.
final class StageView: NSView {
    var open = true { didSet { setAccessibilityHidden(!open) } }
    override func hitTest(_ point: NSPoint) -> NSView? { open ? super.hitTest(point) : nil }
}

/// Write, Research and Explore in one place. Each has its own measure of how far it is here, so a change of mind at any moment goes on from what is seen.
@MainActor final class RoomsController: NSViewController {
    let area: DocumentArea; private weak var workspace: WorkspaceController?; let research: ResearchModel, explore: ExploreModel
    private(set) var room = Room.write; private var stages: [StageView?] = [nil, nil, nil]; private var here = Room.allCases.map { Pull($0 == .write ? 1 : 0, .workspace) }; private var side = [0.0, 0.0, 0.0]
    private var link: CADisplayLink?, last: CFTimeInterval = 0
    init(area: DocumentArea, workspace: WorkspaceController) { self.area = area; self.workspace = workspace; research = ResearchModel(workspace); explore = ExploreModel(workspace); super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }
    override func loadView() { view = NSView(); view.wantsLayer = true; view.clipsToBounds = true; addChild(area); put(.write, area.view) }
    private func put(_ r: Room, _ content: NSView) {
        let s = StageView(); s.wantsLayer = true; s.translatesAutoresizingMaskIntoConstraints = false; content.translatesAutoresizingMaskIntoConstraints = false; s.addSubview(content); view.addSubview(s); stages[r.index] = s
        for (a, b) in [(s, view), (content, s)] { NSLayoutConstraint.activate([a.leadingAnchor.constraint(equalTo: b.leadingAnchor), a.trailingAnchor.constraint(equalTo: b.trailingAnchor), a.topAnchor.constraint(equalTo: b.topAnchor), a.bottomAnchor.constraint(equalTo: b.bottomAnchor)]) }
    }
    private func build(_ r: Room) {
        guard stages[r.index] == nil else { return }
        let host: NSHostingController<AnyView> = r == .research ? .init(rootView: AnyView(ResearchRoom(model: research).tint(.folioAccent))) : .init(rootView: AnyView(ExploreRoom(model: explore).tint(.folioAccent)))
        host.sizingOptions = []; addChild(host); put(r, host.view)
    }
    /// How far one is here, for the tests.
    func seen(_ r: Room) -> Double { min(1, max(0, here[r.index].at)) }
    func stage(_ r: Room) -> NSView? { stages[r.index] }
    var settled: Bool { link == nil }

    func go(_ to: Room, now: Bool = false) {
        guard to != room else { return }; let old = room; build(to); room = to
        if to == .research { research.arrive() } else if to == .explore { explore.arrive() }
        for r in Room.allCases { let i = r.index; if here[i].at < 0.001 || here[i].at > 0.999 { side[i] = i > (r == to ? old.index : to.index) ? 1 : -1 }; here[i].aim(r == to ? 1 : 0); stages[i]?.open = r == to; if r == to || r == old { stages[i]?.isHidden = false } }
        if let w = view.window, let f = w.firstResponder as? NSView, f.isDescendant(of: stages[old.index]!) { w.makeFirstResponder(nil) }
        NSAccessibility.post(element: view, notification: .announcementRequested, userInfo: [.announcement: to.rawValue, .priority: NSAccessibilityPriorityLevel.medium.rawValue])
        if now || motionStill || view.window == nil { for i in 0..<3 { here[i].jump(here[i].goal) }; show(); rest() } else if link == nil { last = 0; link = view.displayLink(target: self, selector: #selector(frame(_:))); link?.add(to: .main, forMode: .common) }
        if to == .write { workspace?.focusEditor() }
    }
    @objc private func frame(_ l: CADisplayLink) { let t = l.targetTimestamp; let dt = last == 0 ? 1.0 / 60 : min(0.1, t - last); last = t; advance(dt) }
    /// One frame. The tests turn the clock by hand.
    func advance(_ dt: Double) { for i in 0..<3 { here[i].step(dt) }; if here.allSatisfy(\.settled) { for i in 0..<3 { here[i].jump(here[i].goal) }; show(); rest() } else { show() } }
    private func show() { for i in 0..<3 { guard let s = stages[i] else { continue }; let a = min(1, max(0, here[i].at)); s.alphaValue = a; s.layer?.setAffineTransform(CGAffineTransform(translationX: side[i] * 75 * (1 - a), y: 0)) } }
    private func rest() { link?.invalidate(); link = nil; for i in 0..<3 where i != room.index { stages[i]?.isHidden = true }; stages[room.index]?.layer?.setAffineTransform(.identity) }
    override func viewDidDisappear() { super.viewDidDisappear(); if link != nil { for i in 0..<3 { here[i].jump(here[i].goal) }; show(); rest() } }
    func documentMoved() { if room == .explore { explore.arrive() } else if room == .research { research.arrive() } }
}

// MARK: Research

/// What has been asked and what is kept so far. It stays while one writes.
@MainActor @Observable final class ResearchModel {
    struct Found: Decodable, Identifiable { let key, quote, before, after, place, document, standpoint: String; let page: Int?; let printed: Bool; let bold: [[Int]]; let cautions, also: [String]; var id: String { key } }
    struct Differ: Decodable, Identifiable { let title, a, b, why: String; let conflict: Bool; var id: String { a + b + why } }
    struct Answer: Decodable { let looked, unread, generated: Int; let found: [Found]; let differs: [Differ] }
    @ObservationIgnored private weak var workspace: WorkspaceController?
    private let library: Library
    init(_ w: WorkspaceController) { workspace = w; library = w.library }
    var question = ""
    var everywhere: Bool?
    var answer: Answer?
    var looking = false
    var problem: String?
    var kept: [Found] = []
    var mine: [String: String] = [:]
    var made: NoteItem?
    var writing = false
    private(set) var here: NoteItem?
    private var task: Task<Void, Never>?
    private(set) var openings: [String] = []
    var wide: Bool { everywhere ?? (here?.project == "Inbox") }
    func arrive() { let s = workspace?.session; if here?.id != s?.id { made = nil }; here = s.flatMap { library[$0.id] }; openings = s.map(Self.openings) ?? [] }
    /// What the note itself asks: its questions, then its headings, then what it is called. Nothing is invented.
    static func openings(_ s: NoteSession) -> [String] {
        func plain(_ t: String) -> String { t.replacingOccurrences(of: #"\[([^\]]*)\]\([^)]*\)"#, with: "$1", options: .regularExpression).replacingOccurrences(of: #"^[\s#>*\-]+|\*\*|`"#, with: "", options: .regularExpression).trimmingCharacters(in: .whitespaces) }
        let lines = s.document.text.split(separator: "\n").map(String.init); var out: [String] = []
        for l in lines where l.contains("?") { for part in plain(l).split(separator: "?", omittingEmptySubsequences: false).dropLast() { let q = (part.split(whereSeparator: { ".!".contains($0) }).last.map(String.init) ?? "").trimmingCharacters(in: .whitespaces); if (7...139).contains(q.count) { out.append(q + "?") } } }
        out += lines.filter { $0.hasPrefix("#") }.map(plain).filter { $0.count >= 4 }; if !s.title.isEmpty, s.title != "Untitled" { out.append(s.title) }
        var seen = Set<String>(); return Array(out.filter { seen.insert($0.lowercased()).inserted }.prefix(4))
    }
    private var ask: [String: JSON] { ["id": .string(here?.id ?? ""), "question": .string(question), "project": .string(wide ? "" : here?.project ?? "")] }
    func look(_ q: String? = nil) {
        if let q { question = q }; let text = question.trimmingCharacters(in: .whitespacesAndNewlines); task?.cancel(); looking = false; guard !text.isEmpty, here != nil else { answer = nil; return }; looking = true; problem = nil
        task = Task { do { let sent = ask, from = (text, wide ? "" : here?.project ?? ""); let a: Answer = try await library.call("inquire", .object(sent)); if !Task.isCancelled { last = from; move(.panel) { answer = a }; looking = false } } catch { if !Task.isCancelled { problem = (error as? HelperError)?.message ?? "Your papers and notes could not be read."; looking = false } } }
    }
    /// Which question a passage was kept from, and where one looked: it is found again by them.
    var asked: [String: (String, String)] = [:]
    private var last = ("", "")
    func keep(_ f: Found) { move(.panel) { if let i = kept.firstIndex(where: { $0.key == f.key }) { kept.remove(at: i); mine[f.key] = nil; asked[f.key] = nil } else { kept.append(f); asked[f.key] = last }; made = nil } }
    func write(into: Bool = false) {
        guard !writing, !kept.isEmpty else { return }; writing = true; problem = nil
        var p = ask; p["chosen"] = .array(kept.map { .object(["key": .string($0.key), "mine": .string(mine[$0.key] ?? ""), "question": .string(asked[$0.key]?.0 ?? question), "project": .string(asked[$0.key]?.1 ?? "")]) }); if into, let here { p["into"] = .string(here.id) }
        Task { defer { writing = false }; if into, let s = workspace?.session, !(await s.flush()) { problem = "This draft could not be saved first. Nothing was changed."; return }
            do { let d: NoteDocument = try await library.call("writeDown", .object(p)); library.adopt(d); if into { await workspace?.session?.refresh() }; move(.panel) { made = library[d.id]; kept = []; mine = [:]; asked = [:] } } catch { problem = (error as? HelperError)?.message ?? "Could not save this. Nothing was changed." } }
    }
    func open(_ f: Found) { workspace?.go(.write); workspace?.open(f.document, at: Destination(id: f.document, title: "", kind: f.printed ? .pdf : .note, page: f.page, excerpt: nil, stroke: nil)) }
    func openMade() { if let made { workspace?.go(.write); workspace?.open(made.id) } }
}

struct ResearchRoom: View {
    @Bindable var model: ResearchModel; @FocusState private var asking: Bool
    var body: some View { GeometryReader { g in let wide = g.size.width >= 770
        ZStack(alignment: .topTrailing) {
            ScrollView { HStack(spacing: 0) { VStack(alignment: .leading, spacing: 0) { question(wide); found; if !wide { Divider().padding(.vertical, 24); note } }.frame(maxWidth: 680, alignment: .leading); Spacer(minLength: 0) }.padding(.leading, wide ? max(38, (g.size.width - 1030) / 2 + 30) : 28).padding(.trailing, wide ? 386 : 28).padding(.top, 34).padding(.bottom, 48) }
            if wide { ScrollView { note.padding(24) }.scrollIndicators(.never).frame(width: 350).frame(maxHeight: .infinity).background(Color.folioRaised, in: .rect(cornerRadius: 24)).overlay { RoundedRectangle(cornerRadius: 24).strokeBorder(Color.folioRule) }.shadow(color: .black.opacity(0.12), radius: 14, y: 5).padding(EdgeInsets(top: 16, leading: 0, bottom: 15, trailing: 12)) }
        } }.background(Color.folioPaper).onAppear { asking = model.question.isEmpty } }
    @ViewBuilder private func question(_ wide: Bool) -> some View {
        TextField("What do you want to find out?", text: $model.question, axis: .vertical).textFieldStyle(.plain).font(.system(size: wide ? 34 : 28, design: .serif)).foregroundStyle(Color.folioText).lineLimit(1...3).fixedSize(horizontal: false, vertical: true).focused($asking).onSubmit { model.look() }.accessibilityLabel("Your question")
        HStack(spacing: 18) { WordRow(name: "Where to look", items: [(false, model.here?.project ?? "This project"), (true, "Everything here")], chosen: model.wide) { v in model.everywhere = v; model.look() }; if model.looking { ProgressView().controlSize(.small) } }.padding(.top, 10); Divider().padding(.top, 8)
    }
    private func head(_ t: String) -> some View { Text(t).font(.callout.weight(.medium)).foregroundStyle(Color.folioSecondary).padding(.top, 26).padding(.bottom, 4).accessibilityAddTraits(.isHeader) }
    @ViewBuilder private var found: some View {
        if let p = model.problem { Label(p, systemImage: "exclamationmark.circle").foregroundStyle(Color.folioDanger).padding(.top, 14) }
        if let a = model.answer {
            Text(["\(a.found.count) \(a.found.count == 1 ? "passage" : "passages") from \(a.looked) papers and notes", a.unread > 0 ? "\(a.unread) \(a.unread == 1 ? "paper has" : "papers have") no text to search" : nil, a.generated > 0 ? "\(a.generated) made by AI left out" : nil].compactMap { $0 }.joined(separator: "  ·  ")).font(.callout).foregroundStyle(Color.folioSecondary).padding(.top, 14)
            if a.found.isEmpty { Text("Nothing here speaks to this.").font(.system(.title2, design: .serif)).padding(.top, 18); Text(model.wide ? "Try other words, or bring in a paper about it." : "Try other words, or look in everything.").foregroundStyle(Color.folioSecondary).padding(.top, 6) }
            if !a.differs.isEmpty { head("Where sources differ"); ForEach(a.differs) { d in VStack(alignment: .leading, spacing: 3) { Text(d.title).fontWeight(.medium).foregroundStyle(d.conflict ? Color.folioDanger : Color.folioText); Text("\(d.a) and \(d.b). \(d.why)").font(.callout).foregroundStyle(Color.folioSecondary) }.padding(.vertical, 6) } }
            ForEach(a.found) { f in passage(f); if f.id != a.found.last?.id { Divider() } }
        } else {
            Text("Ask in your own words. Folio looks through your papers and notes on this Mac and shows the exact passages. No AI takes part and nothing is sent.").foregroundStyle(Color.folioSecondary).fixedSize(horizontal: false, vertical: true).padding(.top, 16)
            if !model.openings.isEmpty { head("From \u{201c}\(model.here?.title ?? "this note")\u{201d}"); ForEach(model.openings, id: \.self) { q in Button { model.look(q) } label: { Text(q).font(.system(size: 17, design: .serif)).foregroundStyle(Color.folioText).multilineTextAlignment(.leading).frame(maxWidth: .infinity, minHeight: 40, alignment: .leading).contentShape(.rect) }.buttonStyle(.plain); Divider() } }
        }
    }
    private func bold(_ f: ResearchModel.Found) -> AttributedString { var t = AttributedString("\u{201c}"); let s = f.quote as NSString; var at = 0; for b in f.bold where b.count == 2 && b[0] >= at && b[0] + b[1] <= s.length { t += AttributedString(s.substring(with: NSRange(location: at, length: b[0] - at))); var w = AttributedString(s.substring(with: NSRange(location: b[0], length: b[1]))); w.inlinePresentationIntent = .stronglyEmphasized; t += w; at = b[0] + b[1] }; return t + AttributedString(s.substring(from: at) + "\u{201d}") }
    private func passage(_ f: ResearchModel.Found) -> some View { let has = model.kept.contains { $0.key == f.key }
        return VStack(alignment: .leading, spacing: 5) { Text(bold(f)).font(.system(size: 18, design: .serif)).lineSpacing(5).textSelection(.enabled).fixedSize(horizontal: false, vertical: true); Text(f.place + "  ·  " + f.standpoint).font(.callout).foregroundStyle(Color.folioSecondary)
            if !f.also.isEmpty { Text("The same words also stand in \(f.also.joined(separator: " and ")). That is one finding, not two.").font(.caption).foregroundStyle(Color.folioSecondary) }; if !f.cautions.isEmpty { Text(f.cautions.joined(separator: ". ") + ".").font(.caption).foregroundStyle(f.printed ? Color.folioWarning : Color.folioSecondary) }
            HStack(spacing: 18) { Button(has ? "Kept" : "Keep") { model.keep(f) }.foregroundStyle(has ? Color.folioSecondary : Color.folioAction).accessibilityLabel("\(has ? "Do not keep" : "Keep") the passage from \(f.place)"); Button("Open") { model.open(f) }.foregroundStyle(Color.folioAction).accessibilityLabel("Open \(f.place)") }.buttonStyle(.plain).fontWeight(.medium).padding(.top, 4) }.padding(.vertical, 16) }
    @ViewBuilder private var note: some View { VStack(alignment: .leading, spacing: 8) {
        if let m = model.made { Text("Written down").font(.system(.title2, design: .serif)); Text("\u{201c}\(m.title)\u{201d} in \(m.project). Every quotation links to its place.").foregroundStyle(Color.folioSecondary); Button("Open It") { model.openMade() }.buttonStyle(.borderedProminent).controlSize(.large).padding(.top, 8) }
        else if model.kept.isEmpty { Text("Your note").font(.system(.title2, design: .serif)); Text("Keep the passages that matter. Say what you make of each, and Folio writes them down with their sources.").foregroundStyle(Color.folioSecondary).fixedSize(horizontal: false, vertical: true) }
        else { Text("Your note").font(.system(.title2, design: .serif)); Text("\(model.kept.count) kept").font(.callout).foregroundStyle(Color.folioSecondary)
            ForEach(model.kept) { f in VStack(alignment: .leading, spacing: 6) { TextField("What you make of it, in your words", text: Binding(get: { model.mine[f.key] ?? "" }, set: { model.mine[f.key] = $0 }), axis: .vertical).textFieldStyle(.plain).padding(10).background(Color.folioInset, in: .rect(cornerRadius: 12)); Text("\u{201c}\(f.quote)\u{201d}").font(.system(.callout, design: .serif)).lineLimit(4); HStack { Text(f.place).font(.caption).foregroundStyle(Color.folioSecondary).lineLimit(1); Spacer(); Button("Remove") { model.keep(f) }.buttonStyle(.plain).font(.caption).foregroundStyle(Color.folioAction) } }.padding(.top, 10) }
            Button("Make a Note") { model.write() }.buttonStyle(.borderedProminent).controlSize(.large).disabled(model.writing).padding(.top, 14); if model.here?.kind == .draft { Button("Add to \u{201c}\(model.here!.title.prefix(32))\u{201d}") { model.write(into: true) }.disabled(model.writing) } }
    }.frame(maxWidth: .infinity, alignment: .leading) }
}

// MARK: Explore

/// The note among everything it is tied to, and along its own past.
@MainActor @Observable final class ExploreModel {
    struct Doc: Decodable, Identifiable { let id, title, kind, project: String; let local: Bool; let x, y: Double }
    struct Tie: Decodable { let from, to, why, words: String; let times: Int }
    struct Around: Decodable { let center: String; let more: Int; let docs: [Doc]; let ties: [Tie] }
    @ObservationIgnored weak var workspace: WorkspaceController?
    private let library: Library
    init(_ w: WorkspaceController) { workspace = w; library = w.library }
    var time = false
    var list = false
    var around: Around?
    var problem: String?
    var chosen: String?
    var spots: [String: CGPoint] = [:]
    var pan = CGSize.zero
    var zoom = 1.0
    var versions: [Version] = []
    var at = 0
    var page: InkPage?
    var undo: [[String: CGPoint]] = []
    private(set) var here: String?
    private var center: String?
    private var stamp = -1.0
    private var drawing: Task<Void, Never>?
    func arrive() { guard let s = workspace?.session else { here = nil; around = nil; return }; let t = library[s.id]?.stamp ?? 0; if here == s.id, stamp == t, around != nil { return }; if here != s.id { center = nil; chosen = nil; pan = .zero; zoom = 1; undo = []; versions = [] }; here = s.id; stamp = t; load(); if time { past() } }
    private var key: String { "sight." + (center ?? here ?? "") }
    func look(from id: String?) { center = id; chosen = nil; pan = .zero; undo = []; load() }
    var centre: String? { center ?? here }
    func load() { guard let id = center ?? here else { return }
        Task { do { let a: Around = try await library.call("around", ["id": .string(id)]); guard id == (center ?? here) else { return }; let own = (Preferences.store.dictionary(forKey: key) as? [String: [Double]]) ?? [:]; around = a; problem = nil; spots = Dictionary(uniqueKeysWithValues: a.docs.map { d in (d.id, own[d.id].map { CGPoint(x: $0[0], y: $0[1]) } ?? CGPoint(x: d.x, y: d.y)) }); if let c = chosen, spots[c] == nil { chosen = nil } } catch { problem = (error as? HelperError)?.message ?? "This could not be read. Your notes are unchanged." } } }
    func begin() { undo.append(spots); if undo.count > 30 { undo.removeFirst() } }
    func save() { Preferences.store.set(spots.mapValues { [$0.x, $0.y] }, forKey: key) }
    func arrange() { guard let around else { return }; begin(); move(.panel) { for d in around.docs { spots[d.id] = CGPoint(x: d.x, y: d.y) }; pan = .zero }; Preferences.store.removeObject(forKey: key) }
    func back() { guard let was = undo.popLast() else { return }; move(.panel) { spots = was }; save() }
    func ties(_ id: String) -> [Tie] { around?.ties.filter { $0.from == id || $0.to == id } ?? [] }
    func title(_ id: String) -> String { around?.docs.first { $0.id == id }?.title ?? "" }
    func said(_ t: Tie, _ id: String) -> String { let out = t.from == id, other = "\u{201c}\(title(out ? t.to : t.from))\u{201d}"; let often = t.times > 1 && t.why != "INK" ? ", \(t.times) times" : ""
        return (t.why == "LINK" ? out ? "Links to \(other)" : "Linked from \(other)" : t.why == "INK" ? out ? "Its handwriting links to \(other)" : "Handwriting in \(other) links here" : t.why == "CITES" ? out ? "Cites \(other)" : "Cited in \(other)" : out ? "Has a card for \(other)" : "On the board \(other)") + often }
    func open(_ id: String) { workspace?.go(.write); workspace?.open(id) }
    func past() { guard let id = here else { return }; Task { do { let v: Versions = try await library.call("history", ["id": .string(id)]); guard id == here else { return }; versions = v.versions.reversed(); at = max(0, versions.count - 1); put() } catch { problem = (error as? HelperError)?.message ?? "The history could not be read." } } }
    /// Only the version the thumb rests on is drawn.
    func put() { drawing?.cancel(); guard versions.indices.contains(at), versions[at].strokes > 0, let id = here else { page = nil; return }; let r = versions[at].revision; drawing = Task { if let p: InkPage = try? await library.call("ink", ["id": .string(id), "revision": .string(r), "page": .int(0)]), !Task.isCancelled { page = p } } }
}

struct ExploreRoom: View {
    @Bindable var model: ExploreModel; @State private var held: (id: String, from: CGPoint)?; @State private var panned: CGSize?; @State private var zoomed: Double?; @State private var wide = true
    var body: some View { ZStack(alignment: .bottom) {
        Group { if let p = model.problem { empty("This could not be read", p) } else if model.time { past } else if let a = model.around { if a.docs.count < 2 { empty("\u{201c}\(a.docs.first?.title ?? "")\u{201d} stands alone", "Nothing links to it, and it links to nothing yet. Link a word or a line of handwriting to another note, or put it on a board, and it shows here.") } else if model.list { list(a) } else { map(a) } } else if model.here == nil { empty("No note is open", "Choose a note, and what it is tied to shows here.") } else { ProgressView().controlSize(.small).frame(maxWidth: .infinity, maxHeight: .infinity) } }
        pill.padding(.bottom, 24).padding(.trailing, model.chosen != nil && !model.time && !model.list && wide ? 340 : 0)
    }.frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.folioWorkspace).onGeometryChange(for: Bool.self) { $0.size.width >= 770 } action: { wide = $0 } }
    private func empty(_ t: String, _ about: String) -> some View { VStack(spacing: 10) { Text(t).font(.system(.title, design: .serif)).multilineTextAlignment(.center); Text(about).foregroundStyle(Color.folioSecondary).multilineTextAlignment(.center).frame(maxWidth: 420) }.padding(40).frame(maxWidth: .infinity, maxHeight: .infinity) }
    private var pill: some View { HStack(spacing: 12) {
        Picker("Space or time", selection: Binding(get: { model.time }, set: { v in model.time = v; if v { model.past() } })) { Text("Space").tag(false); Text("Time").tag(true) }.pickerStyle(.segmented).labelsHidden().frame(width: 168)
        if !model.time { Button("Arrange", systemImage: "circle.hexagongrid") { model.arrange() }.disabled(model.list); Button("Take the last move back", systemImage: "arrow.uturn.backward") { model.back() }.disabled(model.undo.isEmpty); Button(model.list ? "Show as a map" : "Show as a list", systemImage: model.list ? "point.3.connected.trianglepath.dotted" : "list.bullet") { model.list.toggle() } }
    }.labelStyle(.iconOnly).buttonStyle(.borderless).controlSize(.large).padding(.horizontal, 16).frame(height: 52).background(.regularMaterial, in: .capsule).overlay { Capsule().strokeBorder(Color.folioRule) }.shadow(color: .black.opacity(0.14), radius: 14, y: 5) }

    private func spot(_ id: String, _ mid: CGPoint) -> CGPoint { let p = model.spots[id] ?? .zero; return CGPoint(x: mid.x + p.x * model.zoom, y: mid.y + p.y * model.zoom) }
    private func middle(_ size: CGSize) -> CGPoint { let beside: CGFloat = model.chosen != nil && size.width >= 770 ? 340 : 0; return CGPoint(x: (size.width - beside) / 2 + model.pan.width, y: (size.height - 60) / 2 + model.pan.height) }
    private func map(_ a: ExploreModel.Around) -> some View {
        GeometryReader { g in
            let mid = middle(g.size)
            ZStack(alignment: .topTrailing) {
                ZStack { ground; lines(a, mid); cards(a, mid) }.clipped()
                if let d = a.docs.first(where: { $0.id == model.chosen }) { about(d).transition(.move(edge: .trailing).combined(with: .opacity)) }
            }
        }
    }
    private var ground: some View {
        Color.clear.contentShape(.rect).onTapGesture { move(.panel) { model.chosen = nil } }
            .gesture(DragGesture(minimumDistance: 3).onChanged { v in let from = panned ?? model.pan; panned = from; model.pan = CGSize(width: from.width + v.translation.width, height: from.height + v.translation.height) }.onEnded { _ in panned = nil })
            .gesture(MagnifyGesture().onChanged { v in let from = zoomed ?? model.zoom; zoomed = from; model.zoom = min(2, max(0.45, from * v.magnification)) }.onEnded { _ in zoomed = nil })
    }
    private func lines(_ a: ExploreModel.Around, _ mid: CGPoint) -> some View {
        ForEach(Array(a.ties.enumerated()), id: \.offset) { i, t in
            let lit = model.chosen == t.from || model.chosen == t.to
            let shade: Color = lit ? .folioAccent : .folioBoundary.opacity(model.chosen == nil ? 0.55 : 0.28)
            TieLine(from: spot(t.from, mid), to: spot(t.to, mid), bend: i % 2 == 0 ? 0.07 : -0.1).stroke(shade, style: StrokeStyle(lineWidth: lit ? 2 : 1.2, lineCap: .round)).allowsHitTesting(false).accessibilityHidden(true)
        }
    }
    private func cards(_ a: ExploreModel.Around, _ mid: CGPoint) -> some View { ForEach(a.docs) { d in card(d, a).position(spot(d.id, mid)).gesture(drag(d.id)) } }
    private func drag(_ id: String) -> some Gesture {
        DragGesture(minimumDistance: 3, coordinateSpace: .global).onChanged { v in
            if held?.id != id { model.begin(); held = (id, model.spots[id] ?? .zero) }
            let from = held!.from; model.spots[id] = CGPoint(x: from.x + v.translation.width / model.zoom, y: from.y + v.translation.height / model.zoom)
        }.onEnded { _ in held = nil; model.save() }
    }
    private func card(_ d: ExploreModel.Doc, _ a: ExploreModel.Around) -> some View { let main = d.id == a.center, on = model.chosen == d.id
        return Button { move(.panel) { model.chosen = on ? nil : d.id } } label: { VStack(alignment: .leading, spacing: 3) { Text(d.title).font(.system(size: main ? 15 : 13.5, weight: main ? .semibold : .medium, design: .serif)).lineLimit(2).multilineTextAlignment(.leading); Text(d.kind + (main ? "  ·  in the middle" : "")).font(.system(size: 10.5)).foregroundStyle(Color.folioSecondary) }.frame(width: 156, alignment: .leading).padding(.horizontal, 14).padding(.vertical, 11).background(Color.folioRaised, in: .rect(cornerRadius: 14)).overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(on ? Color.folioAccent : Color.folioRule, lineWidth: on ? 1.5 : 1) }.shadow(color: .black.opacity(main ? 0.16 : 0.1), radius: main ? 8 : 5, y: 2) }.buttonStyle(.plain).foregroundStyle(Color.folioText).accessibilityLabel(d.title).accessibilityValue(model.ties(d.id).map { model.said($0, d.id) }.joined(separator: ". ")).accessibilityAddTraits(on ? .isSelected : []) }
    private func about(_ d: ExploreModel.Doc) -> some View { ScrollView { VStack(alignment: .leading, spacing: 8) { Text(d.title).font(.system(.title2, design: .serif)).accessibilityAddTraits(.isHeader); Text([d.kind, d.project == "Inbox" ? nil : d.project, d.local ? "Only on this Mac" : nil].compactMap { $0 }.joined(separator: "  ·  ")).font(.callout).foregroundStyle(Color.folioSecondary)
        ForEach(Array(model.ties(d.id).enumerated()), id: \.offset) { _, t in VStack(alignment: .leading, spacing: 2) { Text(model.said(t, d.id)).font(.callout); if !t.words.isEmpty { Text("\u{201c}\(t.words)\u{201d}").font(.system(.callout, design: .serif)).foregroundStyle(Color.folioSecondary) } }.padding(.top, 6) }
        Button(d.id == model.here ? "Back to Writing" : "Open") { model.open(d.id) }.buttonStyle(.borderedProminent).controlSize(.large).padding(.top, 12); if d.id != model.centre { Button("Look from Here") { model.look(from: d.id) } } else if d.id != model.here { Button("Back to the Open Note") { model.look(from: nil) } } }.padding(22).frame(maxWidth: .infinity, alignment: .leading) }.scrollIndicators(.never).frame(width: 320).frame(maxHeight: .infinity).background(Color.folioRaised, in: .rect(cornerRadius: 24)).overlay { RoundedRectangle(cornerRadius: 24).strokeBorder(Color.folioRule) }.shadow(color: .black.opacity(0.12), radius: 14, y: 5).padding(EdgeInsets(top: 16, leading: 0, bottom: 15, trailing: 12)) }
    private func list(_ a: ExploreModel.Around) -> some View { List { Section("Tied to \u{201c}\(a.docs.first?.title ?? "")\u{201d}") { ForEach(a.docs.dropFirst()) { d in Button { model.open(d.id) } label: { VStack(alignment: .leading, spacing: 3) { Text(d.title).font(.system(.body, design: .serif)); Text(model.ties(d.id).filter { $0.from == a.center || $0.to == a.center }.map { model.said($0, d.id) }.joined(separator: " · ")).font(.callout).foregroundStyle(Color.folioSecondary) }.frame(maxWidth: .infinity, alignment: .leading).contentShape(.rect) }.buttonStyle(.plain).padding(.vertical, 4) }; if a.more > 0 { Text("\(a.more) more are tied to it.").foregroundStyle(Color.folioSecondary) } } }.scrollContentBackground(.hidden).padding(.bottom, 70) }

    @ViewBuilder private var past: some View { if model.versions.count < 2 { empty("Its past begins here", "Folio keeps every saved state of this note on this Mac. Once it has changed you can go back through it here.") } else { let v = model.versions[min(model.at, model.versions.count - 1)], old = model.at > 0 ? model.versions[model.at - 1] : nil
        VStack(spacing: 10) { Group { if v.strokes > 0, let p = model.page { Then(page: p) } else { ScrollView { Text(v.text.isEmpty ? "No text in this version." : v.text.replacingOccurrences(of: #"\[([^\]]*)\]\(folio://[^)]*\)"#, with: "$1", options: .regularExpression)).font(.system(size: 15, design: .serif)).lineSpacing(5).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(28) }.background(Color.folioPaper, in: .rect(cornerRadius: 10)) } }.frame(maxWidth: 680, maxHeight: .infinity).shadow(color: .black.opacity(0.1), radius: 8, y: 2)
            Text(model.at == model.versions.count - 1 ? "Now" : v.date.formatted(date: .long, time: .shortened)).font(.system(.title3, design: .serif)); Text(changes(v, old)).font(.callout).foregroundStyle(Color.folioSecondary)
            HStack(spacing: 16) { Slider(value: Binding(get: { Double(model.at) }, set: { let n = Int($0.rounded()); if n != model.at { model.at = n; model.put() } }), in: 0...Double(model.versions.count - 1), step: 1).accessibilityLabel("Versions").accessibilityValue("\(v.date.formatted(date: .long, time: .shortened)), \(changes(v, old))"); Button("All Versions\u{2026}") { model.workspace?.showHistory(nil) } }.frame(maxWidth: 680) }.padding(EdgeInsets(top: 24, leading: 32, bottom: 92, trailing: 32)) } }
    private func changes(_ v: Version, _ old: Version?) -> String { func n(_ k: Int, _ one: String) -> String { "\(abs(k)) \(one)\(abs(k) == 1 ? "" : "s")" }; guard let old else { return "The first saved state  ·  1 of \(model.versions.count)" }; var c: [String] = []; let s = v.strokes - old.strokes, w = v.words - old.words; if s != 0 { c.append((s > 0 ? "+ " : "\u{2212} ") + n(s, "stroke")) }; if w != 0 { c.append((w > 0 ? "+ " : "\u{2212} ") + n(w, "word")) }; if v.title != old.title { c.append("renamed") }; if c.isEmpty { c.append(v.text != old.text ? "text reworded" : "details changed") }; return (c + ["\(model.at + 1) of \(model.versions.count)"]).joined(separator: "  ·  ") }
}
private struct TieLine: Shape { var from, to: CGPoint; let bend: Double
    var animatableData: AnimatablePair<AnimatablePair<CGFloat, CGFloat>, AnimatablePair<CGFloat, CGFloat>> { get { .init(.init(from.x, from.y), .init(to.x, to.y)) } set { from = CGPoint(x: newValue.first.first, y: newValue.first.second); to = CGPoint(x: newValue.second.first, y: newValue.second.second) } }
    func path(in rect: CGRect) -> Path { var p = Path(); p.move(to: from); p.addQuadCurve(to: to, control: CGPoint(x: (from.x + to.x) / 2 - (to.y - from.y) * bend, y: (from.y + to.y) / 2 + (to.x - from.x) * bend)); return p } }
/// The page as it was, drawn from its strokes.
private struct Then: View { let page: InkPage; @Environment(\.colorScheme) private var scheme
    var body: some View { let shapes = page.strokes.compactMap(InkShape.init); let low = min(page.height, max(page.width * 0.62, (shapes.map(\.box.maxY).max() ?? 0) - page.y + 60)); Canvas { c, size in c.withCGContext { g in let k = min(size.width / page.width, size.height / low); g.translateBy(x: (size.width - page.width * k) / 2, y: 0); g.setFillColor(NSColor.folioPaper.cgColor); g.fill(CGRect(x: 0, y: 0, width: page.width * k, height: low * k)); g.scaleBy(x: k, y: k); g.translateBy(x: -page.x, y: -page.y); for s in shapes { s.draw(in: g, dark: scheme == .dark) } } }.accessibilityLabel("The handwriting of this version, \(page.strokes.count) strokes") } }
