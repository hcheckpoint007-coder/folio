import SwiftUI
import PDFKit

@MainActor @Observable final class InspectorModel {
    enum Tab: String, CaseIterable { case info, contents, research, evidence, assistant
        var symbol: String { switch self { case .info: "info.circle"; case .contents: "list.bullet.indent"; case .research: "link"; case .evidence: "scalemass"; case .assistant: "text.quote" } }
        var name: String { switch self { case .info: "Info"; case .contents: "Contents"; case .research: "Links and Sources"; case .evidence: "Evidence"; case .assistant: "Ask" } }
    }
    struct Place: Identifiable, Equatable { let id: Int; let title: String; let level: Int; let offset: Int?; let page: Int? }
    let library: Library
    @ObservationIgnored weak var workspace: WorkspaceController? { didSet { evidence.workspace = workspace } }
    let evidence = EvidenceModel()
    let assistant: AssistantModel
    var tab = Tab.info { didSet { refresh() } }
    private(set) var session: NoteSession?
    private(set) var places: [Place] = []
    private(set) var links: Links?
    /// Why the links could not be listed, so the tab never just stays empty.
    private(set) var linksProblem: String?
    private(set) var page = 0
    private(set) var pageCount = 0
    private(set) var words = 0
    private(set) var characters = 0
    var progress: String? { didSet { workspace?.area.progress(progress) } }
    @ObservationIgnored private var work: Task<Void, Never>?

    init(library: Library) { self.library = library; assistant = AssistantModel(library: library); assistant.inspector = self }
    func show(_ s: NoteSession?) { if s !== session { session = s; links = nil; linksProblem = nil; places = []; assistant.noteChanged(); refresh() } }
    func selectionMoved() { assistant.selectionMoved(); refresh(after: 250) }
    func documentMoved() { refresh(after: 120) }
    func pageMoved() { let a = workspace?.area; page = a?.activePages?.page ?? a?.activeInk?.page ?? 0; pageCount = a?.activePages?.pageCount ?? a?.activeInk?.canvas.sheets.count ?? 0 }
    func flash(_ message: String) { workspace?.area.flash(message) }
    /// Keeps counts, headings and links current, but only while someone can see them.
    func refresh(after ms: Int = 0) {
        work?.cancel()
        work = Task { [weak self] in
            if ms > 0 { try? await Task.sleep(for: .milliseconds(ms)) }
            guard !Task.isCancelled, let self, let s = session, workspace?.inspectorShown ?? false else { return }
            pageMoved()
            let text = s.liveText
            switch tab {
            case .info:
                let (w, c) = await Task.detached { (Outline.words(text), text.count) }.value
                if !Task.isCancelled { words = w; characters = c }
            case .contents:
                var next: [Place] = []
                let pdf = workspace?.area.pages?.paper.document ?? workspace?.area.besidePages?.paper.document
                func walk(_ o: PDFOutline, _ level: Int) { for i in 0..<o.numberOfChildren { if let c = o.child(at: i), next.count < 800 { next.append(Place(id: next.count, title: c.label ?? "", level: level, offset: nil, page: c.destination?.page.flatMap { pdf?.index(for: $0) })); walk(c, level + 1) } } }
                if let root = pdf?.outlineRoot { walk(root, 0) }
                let heads = Outline.headings(text), top = heads.map(\.level).min() ?? 1
                for h in heads { next.append(Place(id: next.count, title: h.title, level: h.level - top, offset: h.offset, page: nil)) }
                if next != places { places = next }
            case .research:
                guard await s.flush() else { return }
                do { let l: Links = try await library.call("links", ["id": .string(s.id)]); if !Task.isCancelled { links = l; linksProblem = nil } }
                catch { if !Task.isCancelled, (error as? HelperError)?.code != "cancelled" { linksProblem = (error as? HelperError)?.message ?? "The links in this note could not be read." } }
            case .evidence: guard await s.flush() else { return }; await evidence.load(s.id)
            case .assistant: break
            }
        }
    }
}

struct InspectorView: View {
    @Bindable var model: InspectorModel
    var body: some View {
        VStack(spacing: 0) {
            Picker("Inspector", selection: $model.tab) { ForEach(InspectorModel.Tab.allCases, id: \.self) { Image(systemName: $0.symbol).help($0.name).accessibilityLabel($0.name).tag($0) } }
                .pickerStyle(.segmented).labelsHidden().padding(.horizontal, 14).padding(.vertical, 10)
            Divider()
            if let s = model.session {
                switch model.tab {
                case .info: InfoPanel(model: model, session: s).id(s.id)
                case .contents: ContentsPanel(model: model, session: s)
                case .research: ResearchPanel(model: model, session: s)
                case .evidence: EvidencePanel(model: model, session: s).id(s.id)
                case .assistant: AssistantPanel(model: model.assistant)
                }
            } else { ContentUnavailableView("No Note Selected", systemImage: model.tab.symbol).frame(maxHeight: .infinity) }
        }
        .environment(\.openURL, OpenURLAction { url in model.workspace?.follow(url.absoluteString, beside: false); return .handled })
    }
}

private struct InfoPanel: View {
    let model: InspectorModel
    let session: NoteSession
    @State private var tags = ""
    @State private var notebook = ""
    @State private var source = Source()
    @State private var was = (tags: "", notebook: "", source: Source())
    @State private var pasted = ""
    @State private var problem: String?
    @State private var asksPaste = false
    private var d: NoteDocument { session.document }
    var body: some View {
        Form {
            Section {
                LabeledContent("Kind", value: d.kind.name)
                Picker("Project", selection: Binding(get: { d.project }, set: { p in set(["project": .string(p)]) })) { ForEach(Array(Set(model.library.projects + [d.project])).sorted(), id: \.self) { Text($0).tag($0) } }
                TextField("Notebook", text: $notebook, prompt: Text("None")).onSubmit(saveText)
                TextField("Tags", text: $tags, prompt: Text("Comma separated")).onSubmit(saveText)
                Toggle("Pinned", isOn: Binding(get: { d.pinned }, set: { set(["pinned": .bool($0)]) }))
                Toggle("In reading queue", isOn: Binding(get: { d.tags.contains(Tag.queue) }, set: { on in set(["tags": JSON(on ? d.tags + [Tag.queue] : d.tags.filter { $0 != Tag.queue })]) }))
            }
            Section {
                Toggle("Keep on this Mac", isOn: Binding(get: { d.localOnly }, set: { set(["localOnly": .bool($0)]) })).disabled(d.protected)
            } footer: { Text(d.protected ? "Everything in this project stays on this Mac." : (d.localOnly ? "This note isn\u{2019}t synced to a tablet or sent to a cloud service. It won\u{2019}t sync later either, even with this off; a duplicate of it can." : d.staysHere == true ? "This note was kept on this Mac before, so it still doesn\u{2019}t sync. To sync what is in it, choose File \u{203a} Duplicate." : "Turn this on to keep the note off the tablet and away from cloud services.")).font(.caption).foregroundStyle(.secondary) }
            if d.kind == .pdf {
                Section("Source") {
                    TextField("Author", text: $source.author).onSubmit(saveSource); TextField("Year", text: $source.date).onSubmit(saveSource)
                    TextField("DOI", text: $source.doi).onSubmit(saveSource); TextField("URL", text: $source.url).onSubmit(saveSource); TextField("Citation key", text: $source.citeKey).onSubmit(saveSource)
                    HStack { Button("Paste Citation\u{2026}") { asksPaste = true }.help("Fill these fields from BibTeX or CSL-JSON"); Spacer(); if source != was.source { Button("Save", action: saveSource).keyboardShortcut(.defaultAction) } }
                }
            }
            Section {
                LabeledContent("Edited", value: Self.edited(d.item.date)).help(d.item.date.formatted(date: .long, time: .shortened))
                if d.kind != .pdf || model.words > 0 { LabeledContent("Words", value: model.words.formatted()); LabeledContent("Characters", value: model.characters.formatted()) }
                if d.pages > 1 || d.kind == .pdf { LabeledContent("Pages", value: "\(d.pages)") }
                if d.strokes > 0 { LabeledContent("Pen strokes", value: d.strokes.formatted()) }
                LabeledContent("Status", value: status)
            }
        }
        .formStyle(.grouped).scrollContentBackground(.hidden)
        .onAppear(perform: follow).onChange(of: d.token) { follow() }.onDisappear { if tags != was.tags || notebook != was.notebook { saveText() }; saveSource() }
        .alert("Paste a citation", isPresented: $asksPaste) { TextField("BibTeX or CSL-JSON", text: $pasted); Button("Use") { read() }; Button("Cancel", role: .cancel) {} } message: { Text("Folio fills in the source\u{2019}s details. You can change them before saving.") }
        .alert("That didn\u{2019}t work", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) { Button("OK") {} } message: { Text(problem ?? "") }
    }
    private var status: String { switch session.save { case .saved: "Saved on this Mac"; case .edited, .saving: "Saving\u{2026}"; case .failed: "Not saved" } }
    private var shownTags: String { Tag.shown(d.tags).joined(separator: ", ") }
    /// What each field showed before it was changed here. A field nobody is changing follows the note.
    private func follow() {
        if tags == was.tags { tags = shownTags; was.tags = tags }
        if notebook == was.notebook { notebook = d.notebook; was.notebook = notebook }
        if source == was.source { source = d.source; was.source = source }
    }
    private func set(_ f: [String: JSON]) { Task { await session.patch(f) } }
    private func saveText() {
        let mine = tags.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty && !Tag.reserved.contains($0) }
        let sent = (tags, notebook)
        Task { if await session.patch(["notebook": .string(notebook.trimmingCharacters(in: .whitespaces)), "tags": JSON(mine + d.tags.filter { Tag.reserved.contains($0) || Tag.internalTag($0) })]) {
            if tags == sent.0 { was.tags = tags }; if notebook == sent.1 { was.notebook = notebook }; follow() } }
    }
    private func saveSource() { guard source != was.source else { return }; let sent = source; Task { if await session.patch(["source": sent.json]) { if source == sent { was.source = sent }; follow() } } }
    /// Short enough for one line: the time for today and yesterday, the day for anything older.
    static func edited(_ date: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return "Today, " + date.formatted(date: .omitted, time: .shortened) }
        if calendar.isDateInYesterday(date) { return "Yesterday, " + date.formatted(date: .omitted, time: .shortened) }
        return date.formatted(date: .abbreviated, time: .omitted)
    }
    private struct Meta: Decodable { let title: String; let source: Source }
    private func read() {
        Task { do { let m: Meta = try await model.library.call("metadata", ["text": .string(pasted)]); source = m.source; if !m.title.isEmpty { if await session.patch(["title": .string(m.title), "source": m.source.json]) { if source == m.source { was.source = source }; follow() } } else { saveSource() }; pasted = "" } catch { problem = error.localizedDescription } }
    }
}

private struct ContentsPanel: View {
    let model: InspectorModel
    let session: NoteSession
    private var workspace: WorkspaceController? { model.workspace }
    var body: some View {
        let d = session.document, pdf = workspace?.area.pages?.paper
        List {
            if !d.bookmarks.isEmpty { Section("Bookmarks") { ForEach(d.bookmarks, id: \.self) { p in Button { go(p) } label: { Label("Page \(p + 1)", systemImage: "bookmark.fill") }.buttonStyle(.plain) } } }
            if !d.frames.isEmpty { Section("Frames") {
                Button { workspace?.area.ink?.showFrame(nil) } label: { Label("Whole canvas", systemImage: "rectangle.dashed") }.buttonStyle(.plain)
                ForEach(Array(d.frames.enumerated()), id: \.offset) { i, f in Button { workspace?.area.ink?.showFrame(i) } label: { Label(f.name, systemImage: "viewfinder") }.buttonStyle(.plain) }
            } }
            if !model.places.isEmpty { Section(d.kind == .pdf && d.text.isEmpty ? "Outline" : "Headings") {
                ForEach(model.places) { p in
                    Button { if let o = p.offset { workspace?.reveal(o) } else if let page = p.page { go(page) } } label: {
                        HStack { Text(p.title).lineLimit(2); Spacer(); if let page = p.page { Text("\(page + 1)").foregroundStyle(.tertiary).monospacedDigit() } }.padding(.leading, CGFloat(p.level) * 12).contentShape(Rectangle())
                    }.buttonStyle(.plain)
                }
            } }
            if d.kind == .pdf, let pdf { Section("Pages \u{00b7} \(model.page + 1) of \(model.pageCount)") { Thumbnails(view: pdf).frame(height: 560).listRowInsets(EdgeInsets()) } }
        }
        .listStyle(.sidebar).scrollContentBackground(.hidden)
        .overlay { if model.places.isEmpty && d.bookmarks.isEmpty && d.kind != .pdf && d.frames.isEmpty { ContentUnavailableView("No Headings", systemImage: "list.bullet.indent", description: Text("Headings in this note appear here.")) } }
    }
    private func go(_ p: Int) { workspace?.area.activePages?.go(to: p); workspace?.area.activeInk?.go(to: p) }
    private struct Thumbnails: NSViewRepresentable { let view: PDFView
        func makeNSView(context: Context) -> PDFThumbnailView { let t = PDFThumbnailView(); t.pdfView = view; t.thumbnailSize = NSSize(width: 96, height: 124); t.maximumNumberOfColumns = 2; t.backgroundColor = .clear; return t }
        func updateNSView(_ t: PDFThumbnailView, context: Context) { if t.pdfView !== view { t.pdfView = view } }
    }
}

private struct ResearchPanel: View {
    let model: InspectorModel
    let session: NoteSession
    var body: some View {
        let d = session.document
        List {
            if d.kind == .pdf { VersionsSection(model: model, session: session).id(session.id) }
            if !d.passages.isEmpty { Section("Passages") { ForEach(d.passages.sorted { ($0.page, $0.rects.first?.top ?? 0) < ($1.page, $1.rects.first?.top ?? 0) }) { p in PassageRow(p: p, source: nil, quoteAction: { model.workspace?.quote(p.id) }) { open(p) } } } }
            if let l = model.links {
                if !l.out.isEmpty { Section("Links in This Note") { ForEach(l.out) { o in
                    Button { model.workspace?.follow(o.uri, beside: false) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Label(o.title ?? o.label, systemImage: !o.resolved ? "exclamationmark.triangle" : o.type == "excerpt" ? "quote.opening" : o.type == "stroke" ? "scribble" : "note.text").lineLimit(2)
                            if !o.resolved { Text("This link\u{2019}s target is missing.").font(.caption).foregroundStyle(.secondary) } else if let q = o.quote, !q.isEmpty { Text(q).font(.caption).foregroundStyle(.secondary).lineLimit(3) }
                        }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).contextMenu { Button("Open") { model.workspace?.follow(o.uri, beside: false) }; Button("Open Beside") { model.workspace?.follow(o.uri, beside: true) } }
                } } }
                if !l.answers.isEmpty { Section("Saved Answers") { ForEach(l.answers) { a in Button { model.workspace?.follow(a.uri, beside: true) } label: { Label(a.title, systemImage: "sparkles").lineLimit(2) }.buttonStyle(.plain) } } }
                if !l.back.isEmpty { Section("Linked From") { ForEach(l.back) { b in
                    Button { model.workspace?.open(b.id) } label: { VStack(alignment: .leading, spacing: 2) { Label(b.title, systemImage: "arrow.turn.up.left").lineLimit(2); if !b.label.isEmpty { Text(b.label).font(.caption).foregroundStyle(.secondary).lineLimit(2) } }.contentShape(Rectangle()) }.buttonStyle(.plain)
                } } }
            }
        }
        .listStyle(.sidebar).scrollContentBackground(.hidden)
        .overlay {
            if d.passages.isEmpty, let l = model.links, l.out.isEmpty, l.back.isEmpty, l.answers.isEmpty { ContentUnavailableView("No Links Yet", systemImage: "link", description: Text(d.kind == .pdf ? "Select text in the paper and highlight it to collect a passage." : "Link to another note with \u{2318}L, or quote a passage from a paper.")) }
            else if d.passages.isEmpty, model.links == nil, let problem = model.linksProblem { ContentUnavailableView("Links Unavailable", systemImage: "exclamationmark.triangle", description: Text(problem)) }
        }
    }
    private func open(_ p: Passage) {
        if let pages = model.workspace?.area.pages { p.resolved ? pages.reveal(p.id) : pages.beginReattach(p.id) } else { model.workspace?.follow("folio://excerpt/\(p.id)", beside: false) }
    }
}

struct PassageRow: View {
    let p: Passage, source: String?
    var quoteAction: (() -> Void)?
    let open: () -> Void
    var body: some View {
        Button(action: open) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 5) {
                    Image(systemName: p.role == "Conflict" ? "xmark.circle" : p.role == "Question" ? "questionmark.circle" : "checkmark.circle").foregroundStyle(p.role == "Conflict" ? .folioWarning : .secondary)
                    Text(p.resolved ? p.role : "Needs reattaching").fontWeight(.medium); Spacer(); Text("p. \(p.label)").foregroundStyle(.secondary)
                }.font(.caption)
                Text(p.quote.isEmpty ? "Image region" : p.quote.replacingOccurrences(of: "\n", with: " ")).lineLimit(4)
                if !p.comment.isEmpty { Text(p.comment).font(.callout).foregroundStyle(.secondary).lineLimit(3) }
                if let source { Text(source).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }.padding(.vertical, 3).frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
        .contextMenu { Button("Show in Paper", action: open); if let quoteAction { Button("Quote in a Note", action: quoteAction) } }
    }
}

/// Details of a highlight, shown where it is.
final class PassagePopover: NSPopover {
    @MainActor init(_ p: Passage, session: NoteSession, workspace: WorkspaceController) {
        super.init(); behavior = .transient; animates = !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion
        contentViewController = NSHostingController(rootView: PassageEditor(p: p, session: session, workspace: workspace) { [weak self] in self?.close() })
    }
    required init?(coder: NSCoder) { fatalError() }
}
private struct PassageEditor: View {
    let p: Passage, session: NoteSession
    weak var workspace: WorkspaceController?
    let done: () -> Void
    @State private var comment = ""
    @State private var claim = ""
    @State private var role = "Support"
    @State private var style = "Highlight"
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(p.quote.isEmpty ? "Image region on page \(p.label)" : p.quote.replacingOccurrences(of: "\n", with: " ")).lineLimit(5).fixedSize(horizontal: false, vertical: true)
            Picker("Role", selection: $role) { ForEach(["Support", "Conflict", "Question"], id: \.self) { Text($0) } }.pickerStyle(.segmented).labelsHidden()
            TextField("Claim it speaks to", text: $claim)
            TextField("Comment", text: $comment, axis: .vertical).lineLimit(2...5)
            Picker("Mark", selection: $style) { Text("Highlight").tag("Highlight"); Text("Underline").tag("Underline") }
            HStack {
                Button("Quote in a Note") { done(); workspace?.quote(p.id) }.keyboardShortcut(.defaultAction)
                Button("Cite") { done(); workspace?.quote(p.id, includeQuote: false) }
                Spacer()
                Menu { Button("Ask About This Passage\u{2026}") { done(); workspace?.inspector.assistant.beginPassage(p, in: session) }
                    Button("Reattach\u{2026}") { done(); workspace?.area.activePages?.beginReattach(p.id) }
                    Divider(); Button("Remove \(p.style)", role: .destructive) { dropped = true; done(); workspace?.removePassage(p.id, in: session) }
                } label: { Image(systemName: "ellipsis.circle") }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("More")
            }
        }.padding(14).frame(width: 330)
        .onAppear { comment = p.comment; claim = p.claim; role = p.role; style = p.style }
        .onDisappear { if !dropped, comment != p.comment || claim != p.claim || role != p.role || style != p.style { workspace?.changePassage(p.id, in: session, ["comment": .string(comment), "claim": .string(claim), "role": .string(role), "style": .string(style)]) } }
    }
    @State private var dropped = false
}
