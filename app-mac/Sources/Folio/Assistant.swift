import SwiftUI
import Security

/// In the order of what leaves the Mac: here first, then each maker by its own name, then OpenRouter, a separate account billed on its own.
enum Provider: String, CaseIterable, Identifiable { case ollama = "OLLAMA", plan = "CHATGPT", claude = "CLAUDE", openai = "OPENAI", router = "ROUTER", demo = "MOCK"
    var id: String { rawValue }
    var name: String { switch self { case .plan: "ChatGPT (Your Plan)"; case .router: "OpenRouter (Billed Separately)"; case .claude: "Claude"; case .openai: "OpenAI"; case .ollama: "Ollama on This Mac"; case .demo: "Offline Demonstration" } }
    var company: String { switch self { case .plan: "OpenAI"; case .router: "OpenRouter and the model\u{2019}s maker"; case .claude: "Anthropic"; case .openai: "OpenAI"; default: "this Mac" } }
    var cloud: Bool { self == .plan || self == .claude || self == .openai || self == .router }
    /// A plan the person already pays for comes first, unless something else is already set up on this Mac.
    @MainActor static var starting: Provider { Provider(rawValue: Preferences.store.string(forKey: "provider") ?? "") ?? (KeyStore.has(.claude) ? .claude : KeyStore.has(.router) ? .router : .plan) }
    var keyPage: URL? { switch self { case .claude: URL(string: "https://platform.claude.com/settings/keys"); case .openai: URL(string: "https://platform.openai.com/api-keys"); default: nil } }
    @MainActor var model: String { get { Preferences.store.string(forKey: "model " + rawValue) ?? (self == .claude ? "claude-opus-5-5" : self == .router ? "openrouter/free" : "") } nonmutating set { Preferences.store.set(newValue, forKey: "model " + rawValue) } }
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
        NotificationCenter.default.post(name: .keysChanged, object: nil)
    }
    static func remove(_ p: Provider) { SecItemDelete(query(p) as CFDictionary); NotificationCenter.default.post(name: .keysChanged, object: nil) }
}

@MainActor @Observable final class AssistantModel {
    enum Phase: Equatable { case ready, sending, done, failed(String) }
    struct Evidence: Identifiable, Equatable { let id, title, label, quote: String; var on: Bool }
    static let prompts = ["Explain", "Check reasoning", "Give one hint", "Find counterevidence", "Outline", "Tighten prose", "Transcribe",
        "Summarize the key points", "Make flashcards", "Quiz me with five questions", "List tasks and open questions", "Translate to English", "Translate to Telugu"]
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
    /// The answer as a document, from this Mac or a model. What a person picked or is changing in it is beside it.
    private(set) var doc: AnswerDoc?
    var chosenSections: Set<String> = []
    var active: String?
    var depth = "QUICK"
    /// Ticked for one question. A search is a request of its own kind, so it is never on by itself.
    var web = false
    private(set) var progress = ""
    private(set) var earlier: [Earlier] = []
    private(set) var sends: Sends?
    private(set) var talk = ""
    private(set) var after = ""
    /// Answers this conversation came from. Their notes count for privacy like any other.
    @ObservationIgnored private var said: [String] = []
    @ObservationIgnored private var fresh = false
    /// Where the words were selected: this note, or one beside it.
    @ObservationIgnored private var selectedIn: (doc: String, page: Int?)?
    /// Every request and every note has a number of its own. Whatever comes back for an older one is dropped.
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var writing = false
    /// One section asked about again, or the rest of an answer. It waits here with its cost until the person sends it.
    struct Next: Equatable { let section: String?, how: String?, title: String }
    private(set) var next: Next?
    private(set) var nextSends: Sends?
    private func mine(_ t: Int, _ note: String) -> Bool { turn == t && session?.id == note }
    /// An answer can be read, changed and kept whenever one is there and nothing is on its way.
    var settled: Bool { if doc == nil { return false }; if case .failed = phase { return true }; return phase == .done }
    struct Earlier: Decodable, Identifiable { let id, title, depth, route: String; let made: Double }
    /// What would leave, word for word, and what it can cost.
    struct Sends: Decodable, Equatable { let text, cost, reach, to: String; let known, prices, `private`, two: Bool }
    /** Quick answer, Step by step and Deep explanation for everyone; the other five under More. Choosing one only chooses: nothing is asked until the button. */
    static let depths = [("QUICK", "Quick answer"), ("STEPS", "Step by step"), ("DEEP", "Deep explanation")]
    static let moreDepths = [("GLANCE", "Glance"), ("INTUITION", "Intuition"), ("EXAMPLES", "Examples"), ("DERIVATION", "Technical derivation"), ("RESEARCH", "Research")]
    private(set) var models: [String]?
    private(set) var hasKey = false
    var memory: NoteItem?
    var offersCheck = false { didSet { pauseNote = offersCheck ? session?.id : nil } }
    @ObservationIgnored private var pauseNote: String?
    @ObservationIgnored private var pause: Task<Void, Never>?
    @ObservationIgnored private var lastOffer = Date.distantPast
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var held = false
    var session: NoteSession? { inspector?.session }
    var workspace: WorkspaceController? { inspector?.workspace }
    @ObservationIgnored private weak var editor: EditorController?

    init(library: Library) { self.library = library; provider = Provider.starting }

    /// The notes the selection or picture was taken from. A paper or note open beside the main one counts too.
    private(set) var sources: Set<String> = []
    /// Private when the note being written in is, or anything that would be sent came from a private note.
    /// A note that cannot be found is treated as private.
    var localOnly: Bool { (session?.document.localOnly ?? false) || sources.contains { library[$0]?.localOnly ?? true } }
    var blocked: Bool { localOnly && provider.cloud }
    var noteID: String? { session?.id }
    var needsSetup: Bool { provider.cloud ? !hasKey || provider.model.isEmpty : provider == .ollama ? (models?.isEmpty ?? false) || provider.model.isEmpty : false }
    /// The words selected in a draft that is open to be written in.
    var canReword: Bool { editor?.text.isEditable == true && range != nil && !selection.isEmpty }
    /// The new wording in place of the selected one, as one step, and only while the old one still stands there.
    func reworded(_ text: String) -> Bool { guard canReplace || canReword, let r = range, let e = editor, NSMaxRange(r) <= (e.liveText as NSString).length, (e.liveText as NSString).substring(with: r) == selection else { return false }; e.text.breakUndoCoalescing(); e.text.replace(r, with: text, select: NSRange(location: r.location, length: (text as NSString).length)); e.text.undoManager?.setActionName("Reword"); e.focusText(); inspector?.flash("Reworded"); return true }
    /// What one request for a wording would send and cost, and the wording it brings back. Nothing is replaced by it.
    func revision() -> [String: JSON]? { guard let s = session else { return nil }; var p = service(about(s)); p["revise"] = "true"; p["png"] = nil; return p }
    func revised(priced: String) async throws -> Wording { guard priced == choice else { throw HelperError(code: "stale", message: "The AI service was changed. See what is sent now, then ask again.") }; guard var p = revision() else { throw HelperError(code: "stale", message: "Select the words again.") }; let provider = provider; p["key"] = .string(provider == .plan ? try await PlanAccount.fresh(library).access : provider.cloud ? KeyStore.read(provider) ?? "" : ""); try Task.checkCancellation(); return try await library.call("asked", .object(p), timeout: 600) }
    struct Wording: Decodable { let text, route: String }
    var canSend: Bool { Reports.mayGenerate && !blocked && !needsSetup && phase != .sending && !question.trimmingCharacters(in: .whitespaces).isEmpty && (!selection.isEmpty || picture != nil || evidence.contains(where: \.on) || web && provider == .router) }
    var chosen: [Evidence] { evidence.filter(\.on) }
    var context: String { memory.flatMap { m in memoryText.map { selection + "\n\nProject note (context only)\n" + $0 } } ?? selection }
    private(set) var memoryText: String?

    func check() {
        hasKey = provider.cloud && KeyStore.has(provider); models = nil
        if provider == .ollama { struct M: Decodable { let models: [String] }
            Task { let m: M? = try? await library.call("models", timeout: 8); models = m?.models ?? []; if let first = m?.models.first, !(m?.models.contains(provider.model) ?? false) { provider.model = first } } }
    }
    /// Something else is asked now. What is still on its way ends, so it can neither land here nor go on unseen.
    private func anew() { turn += 1; stop(); reset() }
    func noteChanged() { anew(); offersCheck = false; held = false }
    private func reset() { phase = .ready; doc = nil; chosenSections = []; active = nil; web = false; progress = ""; talk = ""; after = ""; said = []; next = nil; nextSends = nil; selectedIn = nil; sends = nil; evidence = []; memory = nil; memoryText = nil; loadEarlier() }
    /// Follows the selection until a question is being answered. Looking never sends anything.
    func selectionMoved() {
        if pauseNote != nil { restartPause() }
        guard !held, phase == .ready, inspector?.tab == .assistant, workspace?.inspectorShown ?? false else { return }
        capture()
    }
    private func capture() {
        guard let area = workspace?.area, let s = session else { return }
        picture = nil; strokes = []; range = nil; editor = nil; selection = ""; origin = ""; sources = [s.id]; selectedIn = nil
        let ink = workspace?.selectedInk ?? []
        if let e = area.activeEditor, !e.selection.isEmpty { selection = e.selection; range = e.text.selectedRange(); editor = e; origin = e.session.title; sources.insert(e.session.id); selectedIn = (e.session.id, nil) }
        else if !ink.isEmpty { strokes = ink.map(\.id); selection = ink.compactMap(\.transcript).joined(separator: " ")
            picture = area.activeInk.flatMap { c in c.canvas.selection.flatMap { InkExport.png(c.canvas.selectedShapes, c.canvas.world($0.rect, in: c.canvas.sheets[$0.sheet])) } } ?? area.activePages?.areaImage(); origin = s.title
            for id in [area.activeInk?.session.id, area.activePages?.session.id].compactMap({ $0 }) { sources.insert(id); selectedIn = (id, nil) } }
        else if let p = area.activePages, p.paper.area != nil { picture = p.areaImage(); origin = "\(p.session.title), page \(p.label)"; sources.insert(p.session.id); selectedIn = (p.session.id, p.page) }
        else if let p = area.activePages, !p.selectedText.isEmpty { selection = p.selectedText; origin = "\(p.session.title), page \(p.label)"; sources.insert(p.session.id); selectedIn = (p.session.id, p.page) }
    }
    func begin() { check(); if phase != .sending { reset(); held = false; capture(); if question.isEmpty { question = Self.prompts[0] } } }
    func beginPassage(_ p: Passage, in s: NoteSession) { workspace?.showInspector(.assistant); check(); anew(); capture(); sources.insert(s.id); selection = ""; picture = nil; strokes = []; origin = "\(s.title), page \(p.label)"; held = true; question = "Explain"; evidence = [Evidence(id: p.id, title: s.title, label: p.label, quote: p.quote, on: true)] }
    /// The passages of one comparison, with the question what speaks against it. Each can be left out before anything is sent.
    func beginEvidence(_ t: EvidenceReport.Thread) { workspace?.showInspector(.assistant); check(); anew(); held = true; picture = nil; strokes = []; selection = t.statements.map(\.text).joined(separator: "\n"); origin = t.topic
        evidence = t.columns.compactMap { c in c.id.map { Evidence(id: $0, title: c.title, label: c.label ?? "\(c.page + 1)", quote: c.quote, on: true) } }; question = "What speaks against this, and what would settle it?"; refreshSends() }
    func beginCompare() { check(); anew(); held = true; selection = ""; picture = nil; origin = session?.document.project ?? ""; question = "Compare sources"; loadEvidence(select: true) }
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

    /// Everything a question carries. The words, the picture and the notes they are from; nothing else is looked at.
    private func about(_ s: NoteSession) -> [String: JSON] {
        var p: [String: JSON] = ["id": .string(s.id), "selection": .string(selection), "question": .string(question), "depth": .string(depth), "talk": .string(talk), "from": JSON(Array(sources)), "said": JSON(said), "excerpts": JSON(chosen.map(\.id))]
        if let memory { p["memory"] = .string(memory.id) }
        p["neverSpend"] = .string(Preferences.neverSpend ? "true" : "false")
        if !strokes.isEmpty { p["hand"] = "true" }; if let at = selectedIn { p["selected"] = .string(at.doc); if let n = at.page { p["page"] = .string("\(n)") } }
        if let picture { p["png"] = .string(picture.base64EncodedString()) }
        if web, provider == .router { p["web"] = "true" }
        return p
    }
    private func service(_ p: [String: JSON]) -> [String: JSON] { p.merging(["provider": .string(provider.rawValue), "model": .string(provider.model)]) { $1 } }
    /// Looks on this Mac only: exact passages, for any note, private or not. No model and no request.
    func look(before: Bool = false) { guard let s = session, phase != .sending else { return }; var p = about(s); if before { p["before"] = "true" }; held = true; phase = .sending; progress = "Looking in your papers and notes"; doc = nil; turn += 1; let t = turn
        task = Task { do { guard await s.flush() else { throw HelperError(code: "failed", message: "Save this note before asking.") }; let a: AnswerDoc = try await library.call("look", .object(p), timeout: 60); guard mine(t, s.id) else { return }; doc = a; phase = .done } catch { if mine(t, s.id) { fail(error) } } } }
    /// Sends only when the panel has said where it goes and what it can cost.
    func send() { guard canSend, sends?.known == true, let s = session else { return }; guard stated == choice else { return refreshSends() }; var p = service(about(s)); if fresh { p["fresh"] = "true" }; fresh = false; doc = nil; run(p, "Waiting for \(provider.company)") }
    private func again(_ n: Next, _ s: NoteSession) -> [String: JSON] { var p = service(about(s)); p["answer"] = .string(doc?.id ?? ""); if let x = n.section { p["section"] = .string(x) }; if let h = n.how { p["how"] = .string(h) }; p["png"] = nil; return p }
    /// Shows what one more request would send and cost. Nothing goes out before `sendNext`.
    func prepare(_ n: Next?) { next = n; nextSends = nil; guard let n, let s = session else { return }; let p = again(n, s), t = turn, c = choice; Task { let x: Sends? = try? await library.call("sends", .object(p), timeout: 10); if mine(t, s.id), next == n, choice == c { nextSends = x; nextStated = c } } }
    func sendNext() { guard Reports.mayGenerate, let n = next, nextSends?.known == true, let s = session, settled else { return }; guard nextStated == choice else { return prepare(n) }; let p = again(n, s); next = nil; nextSends = nil; active = nil; run(p, "\(n.title): waiting for \(provider.company)") }
    private func run(_ request: [String: JSON], _ says: String) {
        guard let s = session else { return }
        held = true; phase = .sending; progress = says; chosenSections = []; turn += 1; let provider = provider, t = turn
        task = Task {
            do {
                guard await s.flush() else { throw HelperError(code: "failed", message: "Save this note before asking.") }
                var p = request; p["key"] = .string(provider == .plan ? try await PlanAccount.fresh(library).access : provider.cloud ? KeyStore.read(provider) ?? "" : "")
                guard mine(t, s.id) else { return }; try Task.checkCancellation()
                let a: AnswerDoc = try await library.call("asked", .object(p), timeout: 600) { part in DispatchQueue.main.async { guard self.mine(t, s.id), self.phase == .sending else { return }; if let d = part.answer { self.doc = d }; if let w = part.says { self.progress = w } } }
                guard mine(t, s.id) else { return }
                doc = a; phase = .done; loadEarlier()
            } catch { if mine(t, s.id) { fail(error) } }
        }
    }
    private func fail(_ error: Error) { let e = error as? HelperError
        phase = e?.code == "cancelled" || error is CancellationError ? .failed(doc == nil ? "Stopped." : "Stopped. What is here is kept.") : .failed(e?.message ?? error.localizedDescription); unpriced = e?.code == "unpriced" }
    /// Asks OpenRouter what its models cost. It sends nothing from a note.
    func checkPrices() { guard let s = session else { return }; let t = turn; Task { struct M: Decodable { let models: [String] }; do { let _: M = try await library.call("routerModels", timeout: 30); if mine(t, s.id) { refreshSends(); if next != nil { prepare(next) } } } catch { if mine(t, s.id) { workspace?.present(error) } } } }
    private(set) var unpriced = false
    func allowCost() { unpriced = false; Task { let _: Ignored? = try? await library.call("aiLimits", ["allow": .string(provider.rawValue), "yes": "true"]); if case .failed = phase, doc == nil { phase = .ready }; refreshSends(); if next != nil { prepare(next) } } }
    struct Ignored: Decodable {}
    /// What would be sent, asked of the same code that sends it.
    func refreshSends() { guard let s = session, provider.cloud || provider == .ollama || provider == .demo, !localOnly || !provider.cloud, !question.isEmpty else { sends = nil; return }; let p = service(about(s)), q = question, t = turn, c = choice; sends = nil; asked = c
        Task { let x: Sends? = try? await library.call("sends", .object(p), timeout: 10); if mine(t, s.id), question == q, choice == c { sends = x; stated = c } } }
    /// The service and model a shown cost is for. Nothing is sent under the cost of another one.
    var choice: String { provider.rawValue + "|" + provider.model }
    @ObservationIgnored private var stated = ""
    @ObservationIgnored private var asked = ""
    @ObservationIgnored private var nextStated = ""
    /// Settings names the service for every window. An answer on its way keeps the one it was sent to.
    func followSettings() { guard phase != .sending else { return }; guard let p = Provider(rawValue: Preferences.store.string(forKey: "provider") ?? "") else { return }; if p != provider { provider = p; refreshSends() } else if asked != choice { refreshSends() } }
    /// What can be drawn from the words selected, or from the passages of the answer, without asking anyone.
    private(set) var figures: [LiveFigure] = []
    private struct Figures: Decodable { let items: [LiveFigure] }
    func findFigures() async { guard let s = session else { figures = []; return }; let text = doc.map { $0.sources.map(\.text).joined(separator: "\n") } ?? selection, t = turn; guard !text.isEmpty else { figures = []; return }
        let x: Figures? = try? await library.call("live", ["found": .string(text)], timeout: 10); guard mine(t, s.id) else { return }; let there = Set((doc?.sections ?? []).flatMap(\.blocks).compactMap { $0.live?.kind }); figures = (x?.items ?? []).filter { doc == nil || !there.contains($0.kind) } }
    func liveHost(_ section: String?) -> LiveHost { LiveHost(work: { [library] p in try await library.call("live", .object(p), timeout: 10) }, keep: section.map { id in { [weak self] block, f in self?.change("values", id, ["block": .string("\(block)"), "kind": .string(f.kind), "text": .string(f.text)]) } }) }
    /// Alone it becomes an answer of its own; in an answer it becomes one more section.
    func draw(_ f: LiveFigure) { guard let s = session else { return }; if doc != nil { change("figure", "", ["kind": .string(f.kind), "text": .string(f.text)]); return }
        turn += 1; let t = turn, p: [String: JSON] = ["id": .string(s.id), "kind": .string(f.kind), "text": .string(f.text), "selection": .string(selection), "from": JSON(Array(sources))]; Task { do { let a: AnswerDoc = try await library.call("drawing", .object(p), timeout: 30); guard mine(t, s.id) else { return }; doc = a; held = true; phase = .done; chosenSections = []; active = nil; loadEarlier() } catch { if mine(t, s.id) { fail(error) } } } }
    func loadEarlier() { guard let s = session else { earlier = []; return }; let id = s.id; Task { struct R: Decodable { let items: [Earlier] }; let r: R? = try? await library.call("answersOf", ["id": .string(id)]); if session?.id == id { earlier = r?.items ?? [] } } }
    func open(_ id: String) { guard let s = session else { return }; turn += 1; let t = turn; Task { do { let a: AnswerDoc = try await library.call("answerOpen", ["answer": .string(id)]); guard mine(t, s.id) else { return }; doc = a; held = true; phase = .done; chosenSections = []; active = nil } catch { if mine(t, s.id) { fail(error) } } } }
    func change(_ what: String, _ section: String = "", _ more: [String: JSON] = [:]) { guard let d = doc, let s = session else { return }; Task { do { let a: AnswerDoc = try await library.call("answerDo", .object(more.merging(["answer": .string(d.id), "do": .string(what), "section": .string(section)]) { $1 })); if session?.id == s.id, doc?.id == d.id { doc = a } } catch { workspace?.present(error) } } }
    func choose(_ s: AnswerDoc.Section) { let g = Set(s.under); chosenSections = g.isSubset(of: chosenSections) ? chosenSections.subtracting(g) : chosenSections.union(g) }
    var picked: [String] { doc?.sections.map(\.id).filter(chosenSections.contains) ?? [] }
    func follow(_ alias: String) { guard let x = doc?.sources.first(where: { $0.alias == alias }), !x.own else { return }; workspace?.follow(x.link, beside: true) }
    func followUp() { guard let d = doc else { return }; talk = String((talk + "\n\nQuestion: \(d.question)\nAnswer: " + d.unsourced).suffix(14_000)); said.append(d.id); after = d.title; question = ""; doc = nil; phase = .ready }
    func forgetTalk() { talk = ""; after = ""; said = []; refreshSends() }
    func stop() { task?.cancel(); task = nil }
    /// Turning outside AI off also ends what is already on its way.
    func permissionEnded() { if phase == .sending, provider.cloud { stop() } }
    func again() { phase = .ready; held = false; doc = nil; chosenSections = []; active = nil; unpriced = false; capture() }
    func askAgain() { fresh = true; doc = nil; phase = .ready; chosenSections = [] }

    /// Words may take the place of the selection only while the selection is still what was asked about.
    var canReplace: Bool { guard let r = range, let e = editor, settled, !picked.isEmpty, memory == nil else { return false }; let t = e.liveText as NSString; return NSMaxRange(r) <= t.length && t.substring(with: r) == selection }
    private struct Kept: Decodable { let text, tag: String; let already: Bool }
    private func kept(into: String) async throws -> Kept { try await library.call("answerKeep", .object(["answer": .string(doc?.id ?? ""), "sections": JSON(picked), "into": .string(into)])) }
    /// One at a time: a second press while the first is being carried out does nothing.
    private func once(_ work: @escaping () async throws -> Void) { guard !writing, !picked.isEmpty else { return }; writing = true; Task { defer { writing = false }; do { try await work() } catch { workspace?.present(error) } } }
    func replace() { guard canReplace, let r = range, let e = editor else { return }; once { [self] in let ids = picked, k = try await kept(into: e.session.id); guard canReplace else { throw HelperError(code: "stale", message: "The words you asked about have changed. Nothing was replaced.") }; e.text.breakUndoCoalescing(); e.text.replace(r, with: k.text, select: NSRange(location: r.location, length: (k.text as NSString).length)); e.text.undoManager?.setActionName("Replace with Answer"); e.focusText(); done(ids, e.session.id, "Replaced. Undo brings your words back.") } }
    /// The chosen sections after the paragraph with the caret as it stands now, in one step that Undo takes back.
    func insert(again: Bool = false) {
        guard let e = editor ?? workspace?.area.textEditor, e.text.isEditable else { saveNote(); return }
        once { [self] in
            let ids = picked, k = try await kept(into: e.session.id)
            if k.already, !again { Prompt.confirm("Add these sections again?", "They are in this draft already.", "Add Again", in: e.text.window) { self.insert(again: true) }; return }
            let t = e.liveText as NSString, at = NSMaxRange(t.lineRange(for: NSRange(location: min(NSMaxRange(e.text.selectedRange()), t.length), length: 0)))
            e.text.breakUndoCoalescing(); e.text.setSelectedRange(NSRange(location: at, length: 0)); e.text.insertBlock(k.text); e.text.undoManager?.setActionName("Insert Answer"); e.focusText(); done(ids, e.session.id, "Added to your draft")
        }
    }
    private func done(_ ids: [String], _ id: String, _ says: String) { change("kept", "", ["sections": JSON(ids), "doc": .string(id)]); chosenSections = []; inspector?.flash(says) }
    func saveNote() {
        guard let s = session, let d = doc else { return }
        once { [self] in let n: NoteDocument = try await library.call("answerKeep", .object(["answer": .string(d.id), "sections": JSON(picked)])); library.adopt(n); let a: AnswerDoc? = try? await library.call("answerOpen", ["answer": .string(d.id)]); if session?.id == s.id, doc?.id == d.id { if let a { doc = a }; chosenSections = [] }; await s.refresh(); inspector?.flash("Saved as \u{201c}\(n.title)\u{201d}") }
    }
    func copy() { guard let d = doc else { return }; let w = d.sections.filter { picked.isEmpty || chosenSections.contains($0.id) }.map(\.plain).joined(separator: "\n\n"); NSPasteboard.general.clearContents(); NSPasteboard.general.setString(w, forType: .string); inspector?.flash("Copied") }
    private func restartPause() {
        pause?.cancel()
        pause = Task { [weak self] in
            try? await Task.sleep(for: .seconds(20))
            guard !Task.isCancelled, let self, phase != .sending, pauseNote == session?.id, Date().timeIntervalSince(lastOffer) > 60, let e = workspace?.area.activeEditor else { return }
            let t = e.liveText as NSString, line = t.lineRange(for: NSRange(location: min(e.text.selectedRange().location, t.length), length: 0))
            guard line.length > 60 else { return }
            lastOffer = Date()
            workspace?.area.offer("Check the reasoning in this paragraph?", "Review\u{2026}") { [weak self] in guard let self, phase != .sending, NSMaxRange(line) <= (e.liveText as NSString).length else { return }; e.text.setSelectedRange(line); question = "Check reasoning"; workspace?.showInspector(.assistant); check(); reset(); capture() }
        }
    }
}

/// Opens the browser, where the person signs in with Google or another way, and keeps the account's key in the keychain.
@MainActor @Observable final class RouterSignIn {
    private(set) var waiting = false
    private(set) var problem: String?
    private var task: Task<Void, Never>?
    private struct Key: Decodable { let key: String }
    func start(_ library: Library, open: @escaping (URL) -> Void = { NSWorkspace.shared.open($0) }, save: @escaping (String) throws -> Void = { try KeyStore.save($0, for: .router) }, done: @escaping () -> Void) {
        guard !waiting else { return }
        waiting = true; problem = nil
        task = Task {
            do {
                let k: Key = try await library.call("routerSignIn", timeout: 620) { part in
                    if let t = part.text, let page = URL(string: t), page.scheme == "https", page.host == "openrouter.ai" { DispatchQueue.main.async { open(page) } }
                }
                try save(k.key); NSApp?.activate(ignoringOtherApps: true); waiting = false; done()
            } catch { waiting = false; problem = (error as? HelperError)?.code == "cancelled" || error is CancellationError ? nil : error.localizedDescription }
        }
    }
    func cancel() { task?.cancel() }
}
struct RouterButton: View {
    let library: Library; let done: () -> Void
    @State private var signIn = RouterSignIn()
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if signIn.waiting { HStack { ProgressView().controlSize(.small); Text("Finish in your browser\u{2026}").foregroundStyle(.secondary); Button("Cancel") { signIn.cancel() } } }
            else { Button("Sign In with Google\u{2026}") { Task { if await OutsideAI.ask(library) { signIn.start(library, done: done) } } }.buttonStyle(.borderedProminent) }
            if let problem = signIn.problem { Text(problem).foregroundStyle(.folioDanger) }
            Text("Your browser opens OpenRouter, where you choose Google or another way to sign in. What you send goes through OpenRouter to the model\u{2019}s maker.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
    }
}

struct AssistantPanel: View {
    @Bindable var model: AssistantModel
    @State private var showsRequest = false
    @State private var outside = OutsideAI.allowed
    @State private var editing: String?
    @State private var wording = ""
    @State private var reported: AnswerDoc.Section?
    private enum Sheet: String, Identifiable { case export, expect, reword, practice; var id: String { rawValue } }
    @State private var sheet: Sheet?
    @State private var limits = false
    /// Said beside the limits, because a cost nobody can name is not in the month's sum.
    static let uncounted = "Requests with an unknown price are not counted in the limits below, so what they cost can go beyond them. They are sent only where you allowed unknown cost."
    /// No service may be asked, because the person has not allowed it or the note is private. Looking on this Mac still works.
    private var alone: Bool { model.provider.cloud && (!outside || model.blocked) }
    @State private var place = ScrollPosition(); @State private var below = false; @State private var following = false; @FocusState private var asking: Bool
    private var sending: Bool { model.phase == .sending }
    var body: some View {
        VStack(spacing: 0) {
            ScrollView { VStack(alignment: .leading, spacing: 14) {
                if let d = model.doc, model.phase != .ready { document(d) } else { compose }
                if case .failed(let why) = model.phase { notice("exclamationmark.circle", why); if model.doc == nil { HStack { if model.unpriced { Button("Allow Unknown Cost") { model.allowCost() } }; Button("Try Again") { model.again() } } } }
            }.padding(.horizontal, 16).padding(.vertical, 14).frame(maxWidth: .infinity, alignment: .leading) }
                .scrollPosition($place)
                .onScrollGeometryChange(for: Bool.self) { $0.contentSize.height - $0.visibleRect.maxY > 40 } action: { _, now in below = now }
                // Whoever scrolls reads. From then on nothing takes them along any more.
                .onScrollPhaseChange { _, phase in if phase == .interacting || phase == .tracking { following = false } }
                .onChange(of: model.doc?.sections.last?.blocks.count ?? 0) { if following { toEnd() } }.onChange(of: model.doc?.sections.count ?? 0) { if following { toEnd() } }.onChange(of: sending) { if !sending { following = false } }
            Divider()
            // What comes next is always in the same place, however long the text above it is.
            foot.padding(.horizontal, 16).padding(.vertical, 10)
        }.onAppear { outside = OutsideAI.allowed; model.followSettings(); model.check(); model.selectionMoved(); model.loadEarlier(); model.refreshSends() }
            .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification)) { _ in if outside != OutsideAI.allowed { outside = OutsideAI.allowed; if !outside { model.permissionEnded() }; model.check(); model.refreshSends() }; model.followSettings() }
            .onReceive(NotificationCenter.default.publisher(for: .keysChanged).receive(on: DispatchQueue.main)) { _ in model.check(); model.refreshSends() }
            .task(id: "\(model.doc?.id ?? "")|\(model.doc?.sections.count ?? 0)|\(model.selection)") { await model.findFigures() }
            .onChange(of: [model.question, model.selection, model.depth, model.provider.rawValue, model.provider.model, model.chosen.map(\.id).joined(), "\(model.web)", model.memory?.id ?? "", model.after]) { model.refreshSends() }
            .environment(\.openURL, OpenURLAction { url in if url.scheme == "folio-source" { model.follow(url.host() ?? "") }; return .handled })
            .sheet(item: $sheet) { s in switch s { case .export: ReasoningSheet(model: model) { sheet = nil }; case .expect: ExpectSheet(model: model) { sheet = nil }; case .reword: RewordSheet(model: model) { sheet = nil }; case .practice: PracticeSheet(model: model) { sheet = nil } } }
            .sheet(item: $reported) { s in if let url = Reports.address { ReportSheet(words: (model.doc?.sections ?? []).filter { s.under.contains($0.id) }.map(\.plain).joined(separator: "\n\n"), model: s.makers.flatMap { $0.isEmpty ? nil : $0 } ?? "unknown", url: url) { reported = nil } } }
            .sheet(isPresented: $limits) { VStack(spacing: 0) {
                Text(Self.uncounted).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading).padding([.horizontal, .top], 20)
                AnswerLimits(library: model.library) { limits = false; model.refreshSends() }
            }.frame(width: 460) }
    }
    private func toEnd() { following = true; move(.workspace) { place.scrollTo(edge: .bottom) } }
    @ViewBuilder private var foot: some View {
        if sending { VStack(alignment: .leading, spacing: 6) { progress; if model.doc == nil { sentWhere } } } else if let d = model.doc, model.phase != .ready { if !model.chosenSections.isEmpty, model.settled { footer } else { after(d) } } else { ask }
    }
    /// What usually follows an answer.
    private func after(_ d: AnswerDoc) -> some View { HStack { if !d.local { Button("Ask a Follow-Up") { model.followUp() }; Spacer(); Button("Ask Again") { model.askAgain() }.buttonStyle(.link) } else { Spacer() }; Button("New Question") { model.again() }.buttonStyle(.link) }.font(.callout).disabled(editing != nil) }
    /// Who is asked stands next to the button that asks, and under both what goes there.
    @ViewBuilder private var ask: some View {
        if alone || model.needsSetup { Button { model.look() } label: { Text("Look in My Papers and Notes").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent).controlSize(.large) }
        else { VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) { Picker("Service", selection: $model.provider) { ForEach(Provider.allCases) { Text($0.name).tag($0) } }.labelsHidden().buttonStyle(.borderless).fixedSize(horizontal: false, vertical: true); Spacer(minLength: 0)
                Button("Ask\(model.sends.map { " \u{00b7} \($0.cost)" } ?? "")") { model.send() }.buttonStyle(.borderedProminent).keyboardShortcut(.return, modifiers: .command).disabled(!model.canSend || model.sends?.known != true).fixedSize() }
            sentWhere
        } }
    }
    /// Where the words go, before it is asked and while it is on its way.
    @ViewBuilder private var sentWhere: some View { if let s = model.sends { Text((model.provider.cloud ? "Sends \(what) to \(model.provider.company)." : "Stays on this Mac.") + (s.two ? " Deep: up to two requests." : "")).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) } }
    private var progress: some View { HStack { ProgressView().controlSize(.small); Text(model.progress).font(.callout).foregroundStyle(.secondary).lineLimit(1); Spacer()
        // Only offered, never done by itself. Its place is kept, so that nothing beside it moves.
        Button("Newest") { toEnd() }.buttonStyle(.link).help("Go to the newest part").opacity(below && !following ? 1 : 0).allowsHitTesting(below && !following).accessibilityHidden(!below || following).animation(motionStill ? nil : Role.fade.spring, value: below && !following)
        Button("Stop") { model.stop() }.keyboardShortcut(".", modifiers: .command) } }

    // Asking
    /// A formula or counts that are there can be tried out on this Mac.
    @ViewBuilder private var offers: some View { if !model.figures.isEmpty { VStack(alignment: .leading, spacing: 4) { ForEach(model.figures, id: \.text) { f in Button { model.draw(f) } label: { Label(f.offer, systemImage: "chart.xyaxis.line").multilineTextAlignment(.leading) }.buttonStyle(.link) } } } }
    private static let ready = [("Explain", "Explain"), ("Challenge", "What speaks against this, and what would settle it?"), ("Check", "Check reasoning")]
    private var compose: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let s = model.session, s.document.tags.contains("folio-prediction") { ExpectationCard(model: model) }
            selectionCard
            offers
            if !model.evidence.isEmpty { evidence }
            if !model.after.isEmpty { HStack(alignment: .firstTextBaseline) { Text("After \u{201c}\(model.after)\u{201d}. What was said goes along.").font(.caption).foregroundStyle(.secondary); Button("Start Anew") { model.forgetTalk() }.buttonStyle(.link).font(.caption) } }
            TextField("What do you want to know?", text: $model.question, axis: .vertical).lineLimit(1...5).font(.system(.title2, design: .serif)).focused($asking).modifier(WrittenLine(on: asking)).onSubmit { if alone { model.look() } else if model.sends?.known == true { model.send() } }.disabled(sending).padding(.top, 4)
            HStack(spacing: 6) {
                WordRow(name: "Ready questions", items: Self.ready.map { ($0.1, $0.0) }, chosen: Self.ready.first { $0.1 == model.question }?.1) { model.question = $0 }.layoutPriority(1)
                Spacer(minLength: 0)
                Menu { ForEach(AssistantModel.prompts, id: \.self) { p in Button(p) { model.question = p } }
                    Divider(); Button("Add Passages from This Project") { model.loadEvidence() }
                    if !model.memories.isEmpty { Menu("Add Project Memory") { Button("None") { model.use(nil) }; ForEach(model.memories) { m in Button(m.shownTitle) { model.use(m) } } } }
                    Divider(); if model.session?.document.kind == .pdf { Button("What Did I Think Before This Paper?") { model.look(before: true) } }; Button("Write Down What I Expect First\u{2026}") { sheet = .expect }; Button("Say It More Exactly\u{2026}") { sheet = .reword }.disabled(!model.canReword)
                    Divider(); Toggle("Offer a Check When I Pause", isOn: $model.offersCheck)
                } label: { Image(systemName: "ellipsis.circle") }.menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().accessibilityLabel("Suggestions and context")
            }
            if let m = model.memory { HStack(spacing: 4) { Label(m.shownTitle, systemImage: "brain").font(.caption).foregroundStyle(.secondary).lineLimit(1); Button { model.use(nil) } label: { Image(systemName: "xmark.circle.fill") }.buttonStyle(.plain).foregroundStyle(.tertiary).accessibilityLabel("Remove project memory") } }
            HStack(spacing: 10) {
                WordRow(name: "How deep the answer goes", items: AssistantModel.depths, chosen: model.depth, font: .caption, gap: 10) { model.depth = $0 }
                Menu(AssistantModel.moreDepths.first { $0.0 == model.depth }?.1 ?? "More ways") {
                    ForEach(AssistantModel.moreDepths, id: \.0) { d in Button { model.depth = d.0 } label: { if d.0 == model.depth { Label(d.1, systemImage: "checkmark") } else { Text(d.1) } } }
                }.menuStyle(.borderlessButton).fixedSize().font(.caption).accessibilityLabel("More ways to explain")
            }
            if alone {
                if model.blocked { notice("lock", "This note stays on this Mac, so it is never sent to \(model.provider.company).") }
                else { notice("person.crop.circle", "To have it explained as well, connect ChatGPT, Claude, Gemini or a free model. Sign in once; there is no key to type.")
                    Button("Connect an Account\u{2026}") { Task { if await OutsideAI.ask(model.library) { outside = true; model.check(); model.refreshSends() } } } }
                Button("Use Ollama on This Mac") { model.provider = .ollama }.buttonStyle(.link).font(.callout)
            } else {
                if model.needsSetup { Picker("Service", selection: $model.provider) { ForEach(Provider.allCases) { Text($0.name).tag($0) } }.labelsHidden() }
                if model.provider == .router, !model.needsSetup { Toggle("Search the web too. OpenRouter charges for its search.", isOn: $model.web).font(.callout) }
                if model.needsSetup { setup } else if let s = model.sends {
                    DisclosureGroup("See Exactly What Is Sent", isExpanded: $showsRequest) { Text(s.text).font(.caption).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(8).background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 6)) }.font(.callout)
                    if s.prices { Button("Check Prices") { model.checkPrices() }.buttonStyle(.link).font(.callout) } else if !s.known { Button("Allow Unknown Cost for \(model.provider.company)") { model.allowCost() }.buttonStyle(.link).font(.callout) }
                }
                if !model.needsSetup { Button("Look in My Papers") { model.look() }.buttonStyle(.link).disabled(sending) }
            }
            if !model.earlier.isEmpty, model.phase == .ready { VStack(alignment: .leading, spacing: 8) { Text("Earlier answers").font(.caption).foregroundStyle(.secondary)
                ForEach(model.earlier.prefix(5)) { e in Button { model.open(e.id) } label: { VStack(alignment: .leading, spacing: 1) { Text(e.title).lineLimit(1); Text("\(e.depth) \u{00b7} \(e.route)").font(.caption).foregroundStyle(.secondary).lineLimit(1) }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle()) }.buttonStyle(.plain) } } }
            Button("Limits and Record\u{2026}") { limits = true }.buttonStyle(.link).font(.caption)
        }
    }
    private var what: String { var l: [String] = []; if model.picture != nil { l.append("the picture") }; if !model.selection.isEmpty { l.append("the words you selected") }; let n = model.chosen.count; if n > 0 { l.append(n == 1 ? "one passage" : "\(n) passages") }; if model.memory != nil { l.append("project memory") }; l.append("your question"); if !model.talk.isEmpty { l.append("what was said before") }; return ListFormatter.localizedString(byJoining: l) }

    // Reading
    @ViewBuilder private func document(_ d: AnswerDoc) -> some View {
        VStack(alignment: .leading, spacing: 3) { Text(d.title).font(.system(.title2, design: .serif)).lineLimit(3).fixedSize(horizontal: false, vertical: true); Text("\(d.route) \u{00b7} \(d.date.formatted(date: .abbreviated, time: .shortened))").font(.caption).foregroundStyle(.secondary) }
        if !d.grounded, !d.local, model.settled { Text("From the model\u{2019}s general knowledge. Nothing here was compared with your papers.").font(.caption) }
        VStack(alignment: .leading, spacing: 4) { ForEach(d.sections) { s in section(s, d).transition(.opacity) } }.animation(motionStill ? nil : Role.fade.spring, value: d.sections.count).animation(motionStill ? nil : Role.panel.spring, value: model.active)
        if !sending {
            if !d.whole, !d.local, editing == nil, !alone { if model.next?.section == nil, model.next != nil { confirm } else { Button("Go On\u{2026}") { model.prepare(.init(section: nil, how: nil, title: "Going on")) } } }
            if d.removed > 0 { Button(d.removed == 1 ? "Bring Back the Removed Section" : "Bring Back \(d.removed) Removed Sections") { model.change("restore") }.buttonStyle(.link) }
            if !d.left.isEmpty { Menu(d.left.count == 1 ? "One Passage Is Left Out" : "\(d.left.count) Passages Are Left Out") { ForEach(d.left) { x in Button("Bring back \(x.place): \(x.words.prefix(50))") { model.change("back", "", ["key": .string(x.key)]) } } }.fixedSize() }
            if model.settled, editing == nil { offers; Button { sheet = .practice } label: { Label("Practise with This", systemImage: "pencil.and.list.clipboard") }.buttonStyle(.link) }
            if !d.sources.isEmpty { VStack(alignment: .leading, spacing: 4) { Text("Sources").font(.caption).foregroundStyle(.secondary); ForEach(d.sources) { x in Button { model.follow(x.alias) } label: { Text("\(Text(x.alias).fontWeight(.semibold))  \(x.place)\(x.changed ? ", changed since" : "")").multilineTextAlignment(.leading) }.buttonStyle(.link).disabled(x.own).help(x.text) } } }
            if d.again { Text("Opened from this Mac. Nothing was sent.").font(.caption).foregroundStyle(.secondary) }
        }
    }
    private func section(_ s: AnswerDoc.Section, _ d: AnswerDoc) -> some View {
        let on = model.chosenSections.contains(s.id), act = model.active == s.id && model.settled
        return HStack(alignment: .top, spacing: 8) {
            Rectangle().fill(on ? Color.folioAccent : .clear).frame(width: 3)
            VStack(alignment: .leading, spacing: 5) {
                if editing == s.id { TextEditor(text: $wording).font(.body).frame(minHeight: 90).padding(4).background(Color(nsColor: .textBackgroundColor), in: RoundedRectangle(cornerRadius: 6)).accessibilityLabel("Your wording")
                    HStack { Button("Save") { model.change("edit", s.id, ["text": .string(wording)]); editing = nil; model.active = nil }.keyboardShortcut(.return, modifiers: .command); Button("Cancel") { editing = nil }.keyboardShortcut(.cancelAction) } }
                else { AnswerBlocks(blocks: s.blocks).environment(\.liveHost, model.liveHost(model.settled ? s.id : nil)) }
                if !s.why.isEmpty { Text(s.why).font(.caption).foregroundStyle(.secondary) }
                AnswerRemarks(remarks: s.remarks)
                if s.cut { Label("The answer stopped here", systemImage: "exclamationmark.triangle").font(.caption).foregroundStyle(.folioDanger) }
                if s.kept { Label("Kept", systemImage: "checkmark").font(.caption).foregroundStyle(.secondary) }
                if let w = s.waiting { VStack(alignment: .leading, spacing: 6) { Text(w.why).font(.caption).foregroundStyle(.secondary); AnswerBlocks(blocks: w.blocks); AnswerRemarks(remarks: w.remarks); HStack { Button("Use This") { model.change("take", s.id) }; Button("Keep Mine") { model.change("drop", s.id) } } }.padding(10).overlay(RoundedRectangle(cornerRadius: 8).stroke(.quaternary)) }
                if act, editing == nil { HStack(spacing: 10) {
                    Button(on ? "Chosen" : "Keep") { model.choose(s) }.help("Choose this section to keep")
                    Button("Edit") { wording = s.source; editing = s.id }
                    Menu("Rework") { ForEach([("SIMPLER", "Simpler"), ("DEEPER", "More Detail"), ("CHALLENGE", "Challenge This"), ("AGAIN", "Another Wording")], id: \.0) { h, t in Button(t) { model.prepare(.init(section: s.id, how: h, title: t)) } } }.disabled(alone || model.needsSetup).fixedSize()
                    Menu("More") { if s.versions.count > 1 { Section("Earlier Wordings") { ForEach(Array(s.versions.enumerated()), id: \.offset) { n, v in Button("\(v.shown ? "\u{2713} " : "")\(v.why): \(v.text.prefix(48))") { model.change("choose", s.id, ["version": .string("\(n)")]) } } } }
                        Button("Copy") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(s.plain, forType: .string) }; if Reports.address != nil, s.by == "MODEL" { Button("Report This Answer\u{2026}") { reported = s } }; if s.blocks.contains(where: { $0.part == "TABLE" }), !d.sources.isEmpty { Button("Add a Column\u{2026}") { Prompt.text("Compare what else?", "Like dose, age or how it was measured", "", "Add the Column", in: NSApp.keyWindow) { model.change("column", s.id, ["name": .string($0)]) } } }; if d.local, s.blocks.first?.part == "QUOTE" { Button("Leave This Passage Out from Now On") { model.change("leave", s.id) } }; Button("Remove") { model.change("remove", s.id) } }.fixedSize()
                }.controlSize(.small).transition(.opacity)
                if model.next?.section == s.id { confirm } }
            }.padding(.vertical, 6)
        }.fixedSize(horizontal: false, vertical: true).padding(.trailing, 4).background(act ? AnyShapeStyle(.quaternary.opacity(0.4)) : AnyShapeStyle(.clear), in: RoundedRectangle(cornerRadius: 6)).contentShape(Rectangle())
            .onTapGesture { if model.settled, editing == nil { model.prepare(nil); model.active = act ? nil : s.id } }
            .accessibilityElement(children: .contain).accessibilityAction(named: on ? "Do Not Keep" : "Choose to Keep") { model.choose(s) }.accessibilityAction(named: "Show Actions") { model.active = s.id }
    }
    /// One more request, with where it goes, what it can cost and exactly what it sends. Nothing is sent before the button.
    private var confirm: some View { VStack(alignment: .leading, spacing: 6) {
        if let x = model.nextSends { Text("Sends this to \(x.to).").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            DisclosureGroup("See Exactly What Is Sent") { Text(x.text).font(.caption).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(8).background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 6)) }.font(.caption)
            HStack { if x.prices { Button("Check Prices") { model.checkPrices() } } else if !x.known { Button("Allow Unknown Cost") { model.allowCost() } } else { Button("\(model.next?.title ?? "Send") \u{00b7} \(x.cost)") { model.sendNext() }.buttonStyle(.borderedProminent) }; Button("Cancel") { model.prepare(nil) } } }
        else { ProgressView().controlSize(.small) } }.controlSize(.small) }
    private var footer: some View { HStack { Button("Clear") { model.chosenSections = [] }; Spacer(); let n = model.chosenSections.count
        Menu(n == 1 ? "Keep 1 Section" : "Keep \(n) Sections") { Button("After the Paragraph with the Cursor") { model.insert() }; Button("In a New Draft") { model.saveNote() }; Button("In Place of the Selection") { model.replace() }.disabled(!model.canReplace); Divider(); Button("On a Board\u{2026}") { model.onBoard() }; Button("As a File Others Can Check\u{2026}") { sheet = .export }; Button("Copy") { model.copy() } } primaryAction: { model.insert() }.buttonStyle(.borderedProminent).fixedSize() }.padding(12) }
    private func notice(_ symbol: String, _ text: String) -> some View { Label { Text(text).fixedSize(horizontal: false, vertical: true) } icon: { Image(systemName: symbol) }.font(.callout).foregroundStyle(.secondary) }
    private var setup: some View {
        VStack(alignment: .leading, spacing: 8) {
            if model.provider == .plan { PlanButton(library: model.library) { model.check() } }
            else if model.provider == .router { notice("person.crop.circle", "Sign in once to use Claude, GPT, Gemini and other models. There\u{2019}s no key to copy."); RouterButton(library: model.library) { model.check() } } else {
            notice("key", model.provider.cloud ? "Add your \(model.provider.company) API key to use \(model.provider.name). It\u{2019}s kept in your keychain." : "Ollama isn\u{2019}t running, or has no models installed.")
            Button("Set Up\u{2026}") { App.shared.showSettings(.assistant) }.buttonStyle(.borderedProminent) }
        }
    }
    private var selectionCard: some View {
        Group {
            if model.selection.isEmpty && model.picture == nil { Text(model.evidence.isEmpty ? "Select text, handwriting or part of a page to ask about it." : "Comparing the passages below.").foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            else { Quoted {
                if let p = model.picture, let i = NSImage(data: p) { Image(nsImage: i).resizable().scaledToFit().frame(maxHeight: 110).accessibilityLabel("Selected area") }
                if !model.selection.isEmpty { Text(model.selection).font(.system(.body, design: .serif)).lineLimit(8).textSelection(.enabled) }
                if !model.origin.isEmpty { Text(model.origin).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            } }
        }
    }
    private var evidence: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Passages to include").font(.caption).fontWeight(.semibold).foregroundStyle(.secondary)
            ForEach($model.evidence) { $e in Toggle(isOn: $e.on) { VStack(alignment: .leading) { Text(e.quote.replacingOccurrences(of: "\n", with: " ")).lineLimit(2); Text("\(e.title), p. \(e.label)").font(.caption).foregroundStyle(.secondary).lineLimit(1) } }.disabled(model.phase == .sending) }
        }
    }
}
