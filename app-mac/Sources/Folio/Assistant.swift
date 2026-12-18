import SwiftUI
import Security

enum Provider: String, CaseIterable, Identifiable { case claude = "CLAUDE", openai = "OPENAI", ollama = "OLLAMA", demo = "MOCK"
    var id: String { rawValue }
    var name: String { switch self { case .claude: "Claude"; case .openai: "OpenAI"; case .ollama: "Ollama on This Mac"; case .demo: "Offline Demonstration" } }
    var company: String { switch self { case .claude: "Anthropic"; case .openai: "OpenAI"; default: "this Mac" } }
    var cloud: Bool { self == .claude || self == .openai }
    var keyPage: URL? { switch self { case .claude: URL(string: "https://platform.claude.com/settings/keys"); case .openai: URL(string: "https://platform.openai.com/api-keys"); default: nil } }
    @MainActor var model: String { get { Preferences.store.string(forKey: "model " + rawValue) ?? (self == .claude ? "claude-opus-5-5" : "") } nonmutating set { Preferences.store.set(newValue, forKey: "model " + rawValue) } }
}

/// API keys live in the login keychain under this app's own name. They are read only when a question is sent.
enum KeyStore {
    static let service = "studio.folio.mac.preview.ai"
    private static func query(_ p: Provider) -> [CFString: Any] { [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: p.rawValue] }
    static func has(_ p: Provider) -> Bool { SecItemCopyMatching(query(p).merging([kSecReturnAttributes: true]) { $1 } as CFDictionary, nil) == errSecSuccess }
    static func read(_ p: Provider) -> String? {
        var out: CFTypeRef?
        guard SecItemCopyMatching(query(p).merging([kSecReturnData: true]) { $1 } as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return nil }
        return String(data: d, encoding: .utf8)
    }
    static func save(_ key: String, for p: Provider) throws {
        let data = Data(key.utf8)
        var status = SecItemUpdate(query(p) as CFDictionary, [kSecValueData: data] as CFDictionary)
        if status == errSecItemNotFound { status = SecItemAdd(query(p).merging([kSecValueData: data, kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly, kSecAttrLabel: "Folio Preview \(p.name) key"]) { $1 } as CFDictionary, nil) }
        guard status == errSecSuccess else { throw HelperError(code: "keychain", message: "The key could not be saved to your keychain.") }
    }
    static func remove(_ p: Provider) { SecItemDelete(query(p) as CFDictionary) }
}

@MainActor @Observable final class AssistantModel {
    enum Phase: Equatable { case ready, sending, done, failed(String) }
    struct Evidence: Identifiable, Equatable { let id, title, label, quote: String; var on: Bool }
    static let prompts = ["Explain", "Check reasoning", "Give one hint", "Find counterevidence", "Outline", "Tighten prose", "Transcribe"]
    let library: Library
    @ObservationIgnored weak var inspector: InspectorModel?
    private(set) var selection = ""
    private(set) var origin = ""
    private(set) var picture: Data?
    private(set) var strokes: [String] = []
    private(set) var range: NSRange?
    var question = ""
    var provider: Provider { didSet { Preferences.store.set(provider.rawValue, forKey: "provider"); if provider != oldValue { check() } } }
    var evidence: [Evidence] = []
    private(set) var phase = Phase.ready
    private(set) var answer = ""
    private(set) var result: AssistantAnswer?
    private(set) var asked = ""
    private(set) var models: [String]?
    private(set) var hasKey = false
    var memory: NoteItem?
    var offersCheck = false { didSet { pauseNote = offersCheck ? session?.id : nil } }
    @ObservationIgnored private var pauseNote: String?
    @ObservationIgnored private var pause: Task<Void, Never>?
    @ObservationIgnored private var lastOffer = Date.distantPast
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var held = false
    private var session: NoteSession? { inspector?.session }
    private var workspace: WorkspaceController? { inspector?.workspace }
    @ObservationIgnored private weak var editor: EditorController?

    init(library: Library) { self.library = library; provider = Provider(rawValue: Preferences.store.string(forKey: "provider") ?? "") ?? .claude }

    /// The notes the selection or picture was taken from. A paper or note open beside the main one counts too.
    private(set) var sources: Set<String> = []
    /// Private when the note being written in is, or anything that would be sent came from a private note.
    /// A note that cannot be found is treated as private.
    var localOnly: Bool { (session?.document.localOnly ?? false) || sources.contains { library[$0]?.localOnly ?? true } }
    var blocked: Bool { localOnly && provider.cloud }
    var needsSetup: Bool { provider.cloud ? !hasKey || provider.model.isEmpty : provider == .ollama ? (models?.isEmpty ?? false) || provider.model.isEmpty : false }
    var canSend: Bool { !blocked && !needsSetup && phase != .sending && !question.trimmingCharacters(in: .whitespaces).isEmpty && (!selection.isEmpty || picture != nil || evidence.contains(where: \.on)) }
    var chosen: [Evidence] { evidence.filter(\.on) }
    var context: String { memory.flatMap { m in memoryText.map { selection + "\n\nProject note (context only)\n" + $0 } } ?? selection }
    private(set) var memoryText: String?

    func check() {
        hasKey = provider.cloud && KeyStore.has(provider); models = nil
        if provider == .ollama { struct M: Decodable { let models: [String] }
            Task { let m: M? = try? await library.call("models", timeout: 8); models = m?.models ?? []; if let first = m?.models.first, !(m?.models.contains(provider.model) ?? false) { provider.model = first } } }
    }
    func noteChanged() { stop(); reset(); offersCheck = false; held = false }
    private func reset() { phase = .ready; answer = ""; result = nil; evidence = []; memory = nil; memoryText = nil }
    /// Follows the selection until a question is being answered. Looking never sends anything.
    func selectionMoved() {
        if pauseNote != nil { restartPause() }
        guard !held, phase == .ready || phase == .done && false, inspector?.tab == .assistant, workspace?.inspectorShown ?? false else { return }
        capture()
    }
    private func capture() {
        guard let area = workspace?.area, let s = session else { return }
        picture = nil; strokes = []; range = nil; editor = nil; selection = ""; origin = ""; sources = [s.id]
        let ink = workspace?.selectedInk ?? []
        if let e = area.activeEditor, !e.selection.isEmpty { selection = e.selection; range = e.text.selectedRange(); editor = e; origin = e.session.title; sources.insert(e.session.id) }
        else if !ink.isEmpty { strokes = ink.map(\.id); selection = ink.compactMap(\.transcript).joined(separator: " ")
            picture = area.activeInk.flatMap { c in c.canvas.selection.flatMap { InkExport.png(c.canvas.selectedShapes, c.canvas.world($0.rect, in: c.canvas.sheets[$0.sheet])) } } ?? area.activePages?.areaImage(); origin = s.title
            for id in [area.activeInk?.session.id, area.activePages?.session.id].compactMap({ $0 }) { sources.insert(id) } }
        else if let p = area.activePages, p.paper.area != nil { picture = p.areaImage(); origin = "\(p.session.title), page \(p.label)"; sources.insert(p.session.id) }
        else if let p = area.activePages, !p.selectedText.isEmpty { selection = p.selectedText; origin = "\(p.session.title), page \(p.label)"; sources.insert(p.session.id) }
    }
    func begin() { check(); if phase != .sending { reset(); held = false; capture(); if question.isEmpty { question = Self.prompts[0] } } }
    func beginPassage(_ p: Passage, in s: NoteSession) { workspace?.showInspector(.assistant); check(); reset(); capture(); sources.insert(s.id); selection = p.quote; origin = "\(s.title), page \(p.label)"; held = true; question = "Explain"; evidence = [Evidence(id: p.id, title: s.title, label: p.label, quote: p.quote, on: true)] }
    func beginCompare() { check(); reset(); held = true; selection = ""; picture = nil; origin = session?.document.project ?? ""; question = "Compare sources"; loadEvidence(select: true) }
    func loadEvidence(select: Bool = false) {
        guard let s = session else { return }
        Task {
            guard let c: Choices = try? await library.call("choices", ["id": .string(s.id), "q": .string(selection.isEmpty ? s.title : String(selection.prefix(400)))]) else { return }
            var budget = 12_000
            evidence = c.items.map { i in budget -= i.quote.count; return Evidence(id: i.excerpt, title: i.title, label: i.label, quote: i.quote, on: select && budget > 0) }
            if evidence.isEmpty { phase = .failed("No passages in this project yet. Highlight one in a paper first.") }
        }
    }
    var memories: [NoteItem] { guard let s = session, !s.document.localOnly else { return [] }; return library.items.filter { !$0.deleted && !$0.localOnly && $0.project == s.document.project && $0.tags.contains(Tag.memory) } }
    func use(_ note: NoteItem?) { memory = note; memoryText = nil; if let note { Task { let d: NoteDocument? = try? await library.call("open", ["id": .string(note.id)]); memoryText = d?.text } } }

    func send() {
        guard canSend, let s = session else { return }
        held = true; phase = .sending; answer = ""; result = nil; asked = question
        let key = provider.cloud ? KeyStore.read(provider) ?? "" : ""
        var p: [String: JSON] = ["id": .string(s.id), "selection": .string(context), "question": .string(question), "provider": .string(provider.rawValue), "model": .string(provider.model), "key": .string(key), "evidence": JSON(chosen.map(\.id)), "maxTokens": .int(Preferences.store.object(forKey: "answerLimit") as? Int ?? 1024)]
        if let picture { p["png"] = .string(picture.base64EncodedString()) }
        p["from"] = JSON(Array(sources.union(memory.map { [$0.id] } ?? [])))
        task = Task {
            do {
                guard await s.flush() else { throw HelperError(code: "failed", message: "Save this note before asking.") }
                let a: AssistantAnswer = try await library.call("ask", .object(p), timeout: 180) { part in if let t = part.text { DispatchQueue.main.async { if self.phase == .sending { self.answer += t } } } }
                answer = a.text; result = a; phase = .done
            } catch {
                let e = error as? HelperError
                phase = e?.code == "cancelled" || error is CancellationError ? .failed(answer.isEmpty ? "Stopped." : "Stopped. This answer is not complete.") : .failed(e?.message ?? error.localizedDescription)
            }
        }
    }
    func stop() { task?.cancel(); task = nil }
    func again() { phase = .ready; held = false; answer = ""; result = nil; capture() }

    /// Only Folio writes its own links. Anything that looks like one in an answer is made inert first.
    var linked: String {
        var out = answer.replacingOccurrences(of: "folio://", with: "folio\u{2236}//", options: .caseInsensitive)
        for (i, id) in (result?.citations ?? []).enumerated() { out = out.replacingOccurrences(of: "[\(id)]", with: "[\u{201c}\(i + 1)\u{201d}](folio://excerpt/\(id))") }
        return out
    }
    var canReplace: Bool { guard let r = range, let e = editor, phase == .done, result?.editable ?? false, memory == nil else { return false }; let t = e.liveText as NSString; return NSMaxRange(r) <= t.length && t.substring(with: r) == selection }
    func replace() { guard canReplace, let r = range, let e = editor else { return }; e.text.breakUndoCoalescing(); e.text.replace(r, with: answer, select: NSRange(location: r.location, length: (answer as NSString).length)); e.text.undoManager?.setActionName("Replace with Answer"); e.focusText(); held = false; phase = .ready }
    func insert() {
        guard let e = editor ?? workspace?.area.textEditor, e.text.isEditable else { saveNote(); return }
        // An answer made from a private note stays out of notes that sync.
        if localOnly, !e.session.document.localOnly {
            Prompt.tell("This answer stays on this Mac", "It was made from a note kept on this Mac, so it can\u{2019}t be added to a note that syncs. Save it as its own note instead.", in: workspace?.view.window)
            return
        }
        let t = e.liveText as NSString, end = range.map { min(NSMaxRange($0), t.length) } ?? e.text.selectedRange().location
        let at = NSMaxRange(t.lineRange(for: NSRange(location: end, length: 0)))
        e.text.breakUndoCoalescing(); e.text.setSelectedRange(NSRange(location: at, length: 0)); e.text.insertBlock(linked); e.text.undoManager?.setActionName("Insert Answer"); e.focusText()
    }
    func saveNote() {
        guard let s = session else { return }
        Task { do {
            let d: NoteDocument = try await library.call("answer", ["id": .string(s.id), "selection": .string(selection), "question": .string(asked), "provider": .string(provider.rawValue), "model": .string(provider.model), "text": .string(answer), "citations": JSON(result?.citations ?? []), "from": JSON(Array(sources)), "evidence": JSON(chosen.map(\.id)), "strokes": JSON(strokes)])
            library.adopt(d); await s.refresh(); inspector?.flash(strokes.isEmpty ? "Saved as a note" : "Saved and linked to the handwriting")
        } catch { workspace?.present(error) } }
    }
    private func restartPause() {
        pause?.cancel()
        pause = Task { [weak self] in
            try? await Task.sleep(for: .seconds(20))
            guard !Task.isCancelled, let self, pauseNote == session?.id, Date().timeIntervalSince(lastOffer) > 60, let e = workspace?.area.activeEditor else { return }
            let t = e.liveText as NSString, line = t.lineRange(for: NSRange(location: min(e.text.selectedRange().location, t.length), length: 0))
            guard line.length > 60 else { return }
            lastOffer = Date()
            workspace?.area.offer("Check the reasoning in this paragraph?", "Review\u{2026}") { [weak self] in guard let self else { return }; e.text.setSelectedRange(line); question = "Check reasoning"; workspace?.showInspector(.assistant); check(); reset(); capture() }
        }
    }
}

struct AssistantPanel: View {
    @Bindable var model: AssistantModel
    @State private var showsRequest = false
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Picker("Service", selection: $model.provider) { ForEach(Provider.allCases) { Text($0.name).tag($0) } }.labelsHidden().disabled(model.phase == .sending)
                if model.blocked { notice("lock", "This note stays on this Mac, so it can\u{2019}t be sent to \(model.provider.company). Choose Ollama to ask privately.") }
                else if model.needsSetup { setup }
                selectionCard
                if !model.evidence.isEmpty { evidence }
                if model.phase == .ready || model.phase == .sending { composer }
                if !model.answer.isEmpty || model.phase == .sending { answer }
                if case .failed(let why) = model.phase { notice("exclamationmark.circle", why); Button("Try Again") { model.again() } }
                if model.phase == .ready { Toggle("Offer a check when I pause", isOn: $model.offersCheck).font(.callout).foregroundStyle(.secondary) }
            }.padding(14)
        }.onAppear { model.check(); model.selectionMoved() }
    }
    private func notice(_ symbol: String, _ text: String) -> some View { Label { Text(text).fixedSize(horizontal: false, vertical: true) } icon: { Image(systemName: symbol) }.font(.callout).foregroundStyle(.secondary) }
    private var setup: some View {
        VStack(alignment: .leading, spacing: 8) {
            notice("key", model.provider.cloud ? "Add your \(model.provider.company) API key to use \(model.provider.name). It\u{2019}s kept in your keychain." : "Ollama isn\u{2019}t running, or has no models installed.")
            Button("Set Up\u{2026}") { App.shared.showSettings(.assistant) }.buttonStyle(.borderedProminent)
        }
    }
    private var selectionCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(model.selection.isEmpty && model.picture == nil ? "Nothing selected" : "Selected").font(.caption).fontWeight(.semibold).foregroundStyle(.secondary)
            if let p = model.picture, let i = NSImage(data: p) { Image(nsImage: i).resizable().scaledToFit().frame(maxHeight: 150).clipShape(RoundedRectangle(cornerRadius: 5)).accessibilityLabel("Selected area") }
            if !model.selection.isEmpty { Text(model.selection).lineLimit(8).textSelection(.enabled) }
            else if model.picture == nil { Text(model.evidence.isEmpty ? "Select text, handwriting or part of a page to ask about it." : "Comparing the passages below.").foregroundStyle(.secondary) }
            if !model.origin.isEmpty, !model.selection.isEmpty || model.picture != nil { Text(model.origin).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
        }.frame(maxWidth: .infinity, alignment: .leading).padding(11).background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }
    private var evidence: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Passages to include").font(.caption).fontWeight(.semibold).foregroundStyle(.secondary)
            ForEach($model.evidence) { $e in Toggle(isOn: $e.on) { VStack(alignment: .leading) { Text(e.quote.replacingOccurrences(of: "\n", with: " ")).lineLimit(2); Text("\(e.title), p. \(e.label)").font(.caption).foregroundStyle(.secondary).lineLimit(1) } }.disabled(model.phase == .sending) }
        }
    }
    private var composer: some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack(alignment: .top, spacing: 6) {
                TextField("Question", text: $model.question, axis: .vertical).lineLimit(1...5).textFieldStyle(.roundedBorder).onSubmit { model.send() }.disabled(model.phase == .sending)
                Menu { ForEach(AssistantModel.prompts, id: \.self) { p in Button(p) { model.question = p } }
                    Divider(); Button("Add Passages from This Project") { model.loadEvidence() }
                    if !model.memories.isEmpty { Menu("Add Project Memory") { Button("None") { model.use(nil) }; ForEach(model.memories) { m in Button(m.shownTitle) { model.use(m) } } } }
                } label: { Image(systemName: "ellipsis.circle") }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("Suggestions and context")
            }
            if let m = model.memory { HStack { Label(m.shownTitle, systemImage: "brain").lineLimit(1); Spacer(); Button { model.use(nil) } label: { Image(systemName: "xmark.circle.fill") }.buttonStyle(.plain).accessibilityLabel("Remove project memory") }.font(.callout).foregroundStyle(.secondary) }
            HStack(alignment: .firstTextBaseline) {
                Text(model.provider.cloud ? "Only what\u{2019}s shown here is sent to \(model.provider.company)." : model.provider == .demo ? "A sample answer. Nothing is sent." : "Stays on this Mac.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                Spacer()
                if model.phase == .sending { Button("Stop", role: .cancel) { model.stop() }.keyboardShortcut(".", modifiers: .command) } else { Button("Send") { model.send() }.buttonStyle(.borderedProminent).disabled(!model.canSend).keyboardShortcut(.return, modifiers: .command) }
            }
            if model.provider.cloud { DisclosureGroup("What will be sent", isExpanded: $showsRequest) { Text([model.provider.model, model.question, model.context, model.picture == nil ? "" : "[The selected image]"].filter { !$0.isEmpty }.joined(separator: "\n\n") + model.chosen.map { "\n\n[\($0.id)] \($0.quote)" }.joined()).font(.caption.monospaced()).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(.top, 4) }.font(.caption).foregroundStyle(.secondary) }
        }
    }
    private var answer: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack { Text(model.provider == .demo ? "Sample answer" : "Answer").font(.caption).fontWeight(.semibold).foregroundStyle(.secondary); if model.phase == .sending { ProgressView().controlSize(.mini) } }
            Text((try? AttributedString(markdown: model.linked, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))) ?? AttributedString(model.linked)).textSelection(.enabled).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading)
            if model.phase == .done {
                if let c = model.result?.citations, !c.isEmpty { VStack(alignment: .leading, spacing: 4) { Text("Check against the source").font(.caption).foregroundStyle(.secondary)
                    ForEach(Array(c.enumerated()), id: \.offset) { i, id in if let e = model.evidence.first(where: { $0.id == id }) { Button { model.inspector?.workspace?.follow("folio://excerpt/\(id)", beside: true) } label: { Text("\(i + 1). \(e.title), p. \(e.label)").lineLimit(1) }.buttonStyle(.link) } } } }
                HStack { if model.canReplace { Button("Replace") { model.replace() } }; Button("Insert Below") { model.insert() }
                    Spacer()
                    Menu { Button("Copy") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(model.answer, forType: .string) }; Button("Save as Note") { model.saveNote() }; Divider(); Button("Ask Something Else") { model.again() } } label: { Image(systemName: "ellipsis.circle") }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("More") }
                if let r = model.result, let i = r.input, let o = r.output { Text("\(i) tokens in, \(o) out. \(model.provider.company) bills your key.").font(.caption).foregroundStyle(.tertiary) }
            }
        }
    }
}
