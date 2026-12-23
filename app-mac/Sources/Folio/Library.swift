import AppKit
import Observation

extension Notification.Name {
    static let libraryChanged = Notification.Name("FolioLibraryChanged")
    static let documentChanged = Notification.Name("FolioDocumentChanged")
    /// A key or sign-in was saved or removed. It carries neither.
    static let keysChanged = Notification.Name("FolioKeysChanged")
    /// The tablet link's status changed.
    static let syncChanged = Notification.Name("FolioSyncChanged")
    /// Typed text could not continue in its note and was kept as a "Recovered" draft.
    static let textRecovered = Notification.Name("FolioTextRecovered")
}

enum Scope: Hashable, Codable {
    case all, pinned, queue, papers, memory, generated, archive, trash, project(String)
    var title: String {
        switch self { case .all: "All Notes"; case .pinned: "Pinned"; case .queue: "Reading Queue"; case .papers: "Papers"; case .memory: "Project Memory"; case .generated: "Saved Answers"; case .archive: "Archive"; case .trash: "Trash"; case .project(let p): p }
    }
    var symbol: String {
        switch self { case .all: "tray.full"; case .pinned: "pin"; case .queue: "text.book.closed"; case .papers: "doc.richtext"; case .memory: "brain"; case .generated: "sparkles"; case .archive: "archivebox"; case .trash: "trash"; case .project: "folder" }
    }
    func holds(_ n: NoteItem) -> Bool {
        if case .trash = self { return n.deleted }
        if n.deleted { return false }
        if case .archive = self { return n.archived }
        if n.archived { return false }
        switch self {
        case .all: return true
        case .pinned: return n.pinned
        case .queue: return n.queued
        case .papers: return n.kind == .pdf
        case .memory: return n.tags.contains(Tag.memory)
        case .generated: return n.tags.contains(Tag.generated)
        case .project(let p): return n.project == p
        case .trash, .archive: return false
        }
    }
    var project: String? { if case .project(let p) = self { p } else { nil } }
}

/// The app's single view of the library. All changes go through its owner process and are
/// shown only after that process has committed them.
@MainActor @Observable final class Library {
    enum State: Equatable { case opening, ready, failed(HelperError) }
    let profile: URL
    private(set) var state = State.opening
    private(set) var items: [NoteItem] = []
    private(set) var protected: Set<String> = []
    private(set) var conflictCount = 0
    private(set) var sync: SyncStatus? { didSet { if sync != oldValue { nearby.follow(sync); NotificationCenter.default.post(name: .syncChanged, object: self) } } }
    /// The local network advertisement, which follows `sync`.
    @ObservationIgnored private lazy var nearby = Nearby(preferences: Preferences.store)
    @ObservationIgnored private(set) var helper: Helper?
    @ObservationIgnored private var index: [String: NoteItem] = [:]
    @ObservationIgnored private var sessions: [String: NoteSession] = [:]
    @ObservationIgnored private var restarts: [Date] = []
    /// How long opening may take. Tests shorten it.
    @ObservationIgnored var patience: TimeInterval = 120
    @ObservationIgnored private var creating = false
    @ObservationIgnored private(set) var openedIn: TimeInterval = 0

    init(profile: URL) { self.profile = profile }

    /// Called each time the library has opened, also after its process was started again.
    var opened: (() -> Void)?
    func open(sample: Bool = false) async {
        state = .opening
        let start = Date()
        do {
            try FileManager.default.createDirectory(at: profile, withIntermediateDirectories: true)
            let helper = try Helper(profile: profile)
            helper.onEvent = { [weak self] name, data in MainActor.assumeIsolated { self?.event(name, data) } }
            helper.onExit = { [weak self] error in MainActor.assumeIsolated { self?.ended(error) } }
            self.helper = helper
            let hello: Hello = try await helper.call("hello", ["version": .int(Helper.version)], timeout: patience)
            OutsideAI.decide(); await OutsideAI.tell(helper)
            sync = hello.sync
            adopt(hello.library)
            if sample && items.isEmpty { adopt(try await helper.call("sample") as LibrarySnapshot) }
            openedIn = Date().timeIntervalSince(start)
            state = .ready
            for session in sessions.values { await session.reconnect() }
            NotificationCenter.default.post(name: .libraryChanged, object: self)
            opened?()
        } catch {
            sync = nil
            let reason = helper?.failure ?? (error as? HelperError) ?? HelperError(code: "open", message: "Folio could not open this library. Check that the folder can be read and that there is free space.")
            // A process that is late still holds the library, and would keep the next one out.
            await helper?.stop(); helper = nil
            state = .failed(reason)
            NotificationCenter.default.post(name: .libraryChanged, object: self)
        }
    }

    private func ended(_ error: HelperError) {
        guard case .ready = state else { return }
        helper = nil
        // Nothing listens for the tablet until the process is back and says so.
        sync = nil
        sessions.values.forEach { $0.keepDraft() }
        restarts = restarts.filter { $0.timeIntervalSinceNow > -60 } + [Date()]
        if restarts.count > 3 { state = .failed(HelperError(code: "gone", message: "The library keeps stopping. Your unsaved text is kept. Reopen Folio to continue.")); notify(); return }
        Task { await open() }
    }

    private struct Changed: Decodable { let library: LibrarySnapshot }
    private struct SyncEvent: Decodable { let status: SyncStatus }
    private func event(_ name: String, _ data: Data) {
        if name == "changed", let message = try? JSONDecoder().decode(Changed.self, from: data) {
            adopt(message.library)
            Task { for s in sessions.values { await s.refresh() } }
        } else if name == "sync", let message = try? JSONDecoder().decode(SyncEvent.self, from: data) { sync = message.status }
        else if name == "backup", let message = try? JSONDecoder().decode(BackupEvent.self, from: data) {
            // Not from inside the main queue: over an open sheet the alert is modal, and what the helper answers meanwhile has to get through.
            RunLoop.main.perform { MainActor.assumeIsolated { Prompt.tell("Your backup needs attention", message.message, in: App.shared.front?.view.window) } }
        }
    }
    private struct BackupEvent: Decodable { let message: String }

    func call<T: Decodable>(_ op: String, _ p: JSON = [:], timeout: TimeInterval = 60, part: ((Helper.Part) -> Void)? = nil) async throws -> T {
        guard let helper else { throw HelperError.gone }
        return try await helper.call(op, p, timeout: timeout, part: part)
    }

    // Rows -----------------------------------------------------------------------------

    func adopt(_ snapshot: LibrarySnapshot) {
        items = snapshot.items; protected = Set(snapshot.protected); conflictCount = snapshot.conflicts
        index = Dictionary(items.map { ($0.id, $0) }) { $1 }
        notify()
    }
    func adopt(_ document: NoteDocument) {
        let item = document.item
        if let at = items.firstIndex(where: { $0.id == item.id }) { if items[at] == item { return }; items[at] = item } else { items.append(item) }
        index[item.id] = item
        notify()
    }
    private func notify() { NotificationCenter.default.post(name: .libraryChanged, object: self) }

    subscript(id: String) -> NoteItem? { index[id] }
    func notes(in scope: Scope) -> [NoteItem] {
        items.filter(scope.holds).sorted { ($0.pinned && scope != .trash ? 1 : 0, $0.stamp, $0.id) > ($1.pinned && scope != .trash ? 1 : 0, $1.stamp, $1.id) }
    }
    func count(_ scope: Scope) -> Int { items.reduce(0) { $0 + (scope.holds($1) ? 1 : 0) } }
    /// Projects with notes, and new ones that have none yet.
    var projects: [String] { Array(Set(items.filter { !$0.deleted && !$0.archived }.map(\.project)).union(emptyProjects)).sorted { $0.localizedStandardCompare($1) == .orderedAscending } }
    @ObservationIgnored private var emptyKey: String { "emptyProjects " + profile.path }
    private var emptyProjects: [String] { Preferences.store.stringArray(forKey: emptyKey) ?? [] }
    func addProject(_ name: String) { Preferences.store.set(Array(Set(emptyProjects + [name])), forKey: emptyKey); notify() }
    func forgetProject(_ name: String) { Preferences.store.set(emptyProjects.filter { $0 != name }, forKey: emptyKey); notify() }

    // Documents ------------------------------------------------------------------------

    func session(_ id: String) async throws -> NoteSession {
        if let open = sessions[id] { return open }
        let document: NoteDocument = try await call("open", ["id": .string(id)])
        if let open = sessions[id] { return open }
        let session = NoteSession(document, library: self)
        sessions[id] = session
        return session
    }
    func openSession(_ id: String) -> NoteSession? { sessions[id] }
    /// Writing kept apart that nothing is saving at the moment: what can be offered back.
    var recoverable: [UnsavedDraft] { UnsavedDraft.all(in: profile).filter { d in openSession(d.id).map { $0.save == .saved } ?? true } }
    /// A session stays until its window has moved on and everything in it is saved.
    func release(_ session: NoteSession) {
        Task { if await session.flush(), !session.inUse { sessions[session.id] = nil } }
    }
    /// Notes whose last save failed. They stay open, with their text, until it succeeds.
    var unsavedSessions: [NoteSession] { sessions.values.filter { if case .failed = $0.save { true } else { false } } }
    /// Writes the safety copy of every unsaved note. False when any of them could not be written.
    func keepDrafts() -> Bool { sessions.values.reduce(true) { $1.keepDraft() && $0 } }
    func flushAll() async -> Bool {
        var saved = true
        for s in sessions.values { if !(await s.flush()) { saved = false } }
        return saved
    }

    func create(kind: NoteKind = .note, title: String = "Untitled", text: String = "", in scope: Scope, tags: [String] = [], localOnly: Bool = false) async throws -> NoteDocument {
        let project = scope.project ?? Preferences.inbox
        let document: NoteDocument = try await call("create", ["kind": .string(kind.rawValue), "title": .string(title), "text": .string(text), "project": .string(project),
            "tags": JSON(tags), "localOnly": .bool(localOnly || protected.contains(project))])
        adopt(document)
        return document
    }
    /// One press makes one note, however fast it is repeated.
    func createOnce(_ make: () async throws -> NoteDocument) async throws -> NoteDocument? {
        if creating { return nil }
        creating = true; defer { creating = false }
        return try await make()
    }

    /// Changes many notes at once and returns the steps that put them back.
    @discardableResult func change(_ ids: [String], _ patch: [String: JSON] = [:], add: [String] = [], remove: [String] = []) async throws -> Void {
        for id in ids { if let s = sessions[id] { guard await s.flush() else { throw HelperError(code: "failed", message: "A change in \u{201c}\(s.document.title)\u{201d} is not saved yet. Nothing was moved.") } } }
        adopt(try await call("bulk", ["ids": JSON(ids), "patch": .object(patch), "addTags": JSON(add), "removeTags": JSON(remove)]) as LibrarySnapshot)
        for id in ids { await sessions[id]?.refresh() }
    }

    func reload(_ snapshot: LibrarySnapshot) async { adopt(snapshot); for s in sessions.values { await s.refresh() } }
    func setSync(_ status: SyncStatus) { sync = status }

    func close() async -> Bool {
        guard await flushAll() else { return false }
        // The advertisement ends before the process that listens does.
        sync = nil
        await helper?.shutdown()
        helper = nil
        return true
    }
}

/// Where an editor keeps its live text, so a save never copies it on every key.
@MainActor protocol TextSource: AnyObject {
    var liveText: String { get }
    /// Shows text that changed elsewhere with the caret, selection and scroll position kept. Not undoable. The editor
    /// keeps its undo stack where that is safe and clears it where it is not.
    func replaceText(_ text: String)
    /// Shows what was typed in another window on the same note. That window owns the undo stack.
    func mirrorText(_ text: String)
}
extension TextSource { func mirrorText(_ text: String) { replaceText(text) } }

/// One open document and its unsaved changes.
@MainActor @Observable final class NoteSession {
    enum Save: Equatable { case saved, edited, saving, failed(String) }
    let id: String
    private(set) var document: NoteDocument
    private(set) var save = Save.saved
    @ObservationIgnored let undo = UndoManager()
    @ObservationIgnored unowned let library: Library
    /// Two windows can show the same note. The one last typed in holds the text.
    @ObservationIgnored private weak var editor: TextSource?
    @ObservationIgnored private let editors = NSHashTable<AnyObject>.weakObjects()
    @ObservationIgnored var users = 0
    @ObservationIgnored private var text: String
    @ObservationIgnored private(set) var title: String
    @ObservationIgnored private var timer: Task<Void, Never>?
    @ObservationIgnored private var firstEdit: Date?
    @ObservationIgnored private var working: Task<Outcome, Never>?
    @ObservationIgnored private var revision = 0
    var inUse: Bool { users > 0 }
    var liveText: String { editor?.liveText ?? text }
    private var dirty: Bool { liveText != document.text || title != document.title }

    init(_ document: NoteDocument, library: Library) {
        self.document = document; self.library = library
        id = document.id; text = document.text; title = document.title
        undo.levelsOfUndo = 1200
    }

    func retitle(_ value: String) { title = value; edited() }
    func attach(_ source: TextSource) { editors.add(source); if editor == nil { editor = source } }
    /// The editor is going away. Keep what it held.
    func detach(_ source: TextSource) {
        editors.remove(source)
        // The steps to undo are places in the text view that is going, so they go with it.
        if editor === source { text = source.liveText; editor = editors.allObjects.first as? TextSource; undo.removeAllActions() }
    }
    func typed(in source: TextSource) {
        if editor !== source { editor = source; undo.removeAllActions() }
        if editors.count > 1 { let now = source.liveText; for case let other as TextSource in editors.allObjects where other !== source { other.mirrorText(now) } }
        edited()
    }
    /// Text from elsewhere. Each editor decides whether its undo stack can stay; with no editor there is nothing to keep.
    private func show(_ next: String) {
        text = next
        if editors.count == 0 { undo.removeAllActions() }
        for case let e as TextSource in editors.allObjects { e.replaceText(next) }
    }

    func edited() {
        revision += 1
        if save != .saving { save = .edited }
        let first = firstEdit ?? Date(); firstEdit = first
        // Save shortly after a pause, and at least every 1.8 seconds while typing continues.
        let wait = max(0.02, min(0.42, 1.8 - Date().timeIntervalSince(first)))
        timer?.cancel()
        timer = Task { [weak self] in
            try? await Task.sleep(for: .seconds(wait))
            if !Task.isCancelled { _ = await self?.flush() }
        }
    }

    /// Waits until no save is running. Whoever is woken first takes the finished one off the list. Waiting for it again would
    /// come straight back without letting anybody else run, and the app would stand still.
    /// True when the last one it waited for failed.
    @discardableResult private func free() async -> Bool { var failed = false; while let one = working { failed = await one.value == .failed; if working == one { working = nil } }; return failed }
    /// How one save ended. Whoever waited for it and whoever began it must hear the same, in whatever order they are woken.
    private enum Outcome { case saved, newer, failed }
    /// True once the current text is on disk.
    @discardableResult func flush() async -> Bool {
        timer?.cancel()
        let failed = await free()
        // The words are on disk, but a change of another kind was just refused. That must stay to be seen.
        if !dirty { if failed { return true }; if save != .saved { save = .saved }; firstEdit = nil; removeDraft(); return true }
        return await write([:])
    }

    /// Saves named fields together with any text still waiting.
    @discardableResult func patch(_ fields: [String: JSON]) async -> Bool {
        timer?.cancel()
        await free()
        return await write(fields)
    }

    /// A save whose answer never came. It may or may not be in the library, so the next save asks first.
    @ObservationIgnored private var unconfirmed: (text: String, title: String)?
    /// False when the safety copy of unsaved text could not be written either.
    @ObservationIgnored private(set) var draftKept = true

    private func write(_ fields: [String: JSON]) async -> Bool {
        // A save that has begun is finished, and the safety copy cleared, even if nobody else holds the library any more.
        let library = library; defer { withExtendedLifetime(library) {} }
        let task = Task { () -> Outcome in
            // After a save that was never answered, find out where the note stands before sending another.
            if unconfirmed != nil, !(await settle()) { return .failed }
            var again = false
            while true {
                // A title given with this save stands until another one is typed.
                if case .string(let t)? = fields["title"], !again { title = t }
                let started = revision, sentText = liveText, sentTitle = title
                var patch = fields
                if sentText != document.text { patch["text"] = .string(sentText) }
                if fields["title"] != nil || sentTitle != document.title { patch["title"] = .string(sentTitle) }
                if patch.isEmpty { save = .saved; firstEdit = nil; removeDraft(); return revision == started ? .saved : .newer }
                save = .saving; firstEdit = nil
                do {
                    let saved: NoteDocument = try await library.call("edit", ["id": .string(id), "token": .string(document.token), "patch": .object(patch)], timeout: 30)
                    unconfirmed = nil
                    // The title that was sent, never the one being typed now: that one still has to be saved.
                    accept(saved, sentText: sentText, sentTitle: sentTitle, typedSince: revision != started)
                    return revision == started ? .saved : .newer
                } catch {
                    let known = error as? HelperError
                    // The owner no longer knows the version this editor started from. Ask where the note stands, then try once more.
                    if known?.code == "stale", !again, await settle() { again = true; continue }
                    // No answer is not a refusal: the change may have been stored.
                    if known == nil || ["timeout", "gone", "decode"].contains(known?.code ?? "") { unconfirmed = (sentText, sentTitle) }
                    fail(known?.message ?? error.localizedDescription)
                    return .failed
                }
            }
        }
        working = task
        let end = await task.value
        // Somebody who waited may have begun the next save already. That one stays on the list.
        if working == task { working = nil }
        if end == .failed { return false }
        if end == .newer && dirty { edited(); return await flush() }
        return end == .saved || !dirty
    }
    private func fail(_ message: String) {
        draftKept = keepDraft()
        save = .failed(draftKept ? message : message + " A safety copy could not be written either. Keep this window open.")
        NotificationCenter.default.post(name: .documentChanged, object: self)
    }

    private func accept(_ saved: NoteDocument, sentText: String, sentTitle: String, typedSince: Bool) {
        var next = saved
        // Keep writing from our own text when typing continued during the save, so the next save merges again
        // instead of removing another device's change. And when the library had to keep two versions, this editor
        // stays on the one it wrote: what was typed is never replaced by the other version.
        if (typedSince || saved.conflict == true) && (saved.text != sentText || saved.title != sentTitle) {
            next.token = saved.sent ?? saved.token; next.text = sentText; next.title = sentTitle
        }
        document = next
        if !typedSince {
            if next.text != sentText { show(next.text) }
            title = next.title
            save = .saved; draftKept = true; removeDraft()
        } else { save = .edited }
        library.adopt(saved)
        NotificationCenter.default.post(name: .documentChanged, object: self)
    }

    /// Takes a document the owner already committed, such as a new highlight.
    func take(_ saved: NoteDocument) { accept(saved, sentText: document.text, sentTitle: document.title, typedSince: dirty) }

    func refresh() async {
        guard !dirty, unconfirmed == nil else { return }
        let fresh: NoteDocument
        do { fresh = try await library.call("open", ["id": .string(id), "token": .string(document.token)]) }
        catch {
            // A note that is gone must not look saved. Anything else is tried again at the next change.
            if (error as? HelperError)?.code == "missing" { NotificationCenter.default.post(name: .documentChanged, object: self) }
            return
        }
        guard !dirty else { return }
        let changed = fresh.text != document.text
        document = fresh; title = fresh.title
        if changed { show(fresh.text) }
        NotificationCenter.default.post(name: .documentChanged, object: self)
    }

    /// After the owner process restarted. Continue only from where the library really stands.
    func reconnect() async { _ = await settle() }

    /// Asks the library where this note stands and lines the editor up with it. Typed text is never dropped:
    /// it carries on when the note did not move underneath, and goes into a "Recovered" draft when it did.
    /// False means it could not be settled, and the text stays in the editor, marked as not saved.
    @discardableResult private func settle() async -> Bool {
        let fresh: NoteDocument
        do { fresh = try await library.call("open", ["id": .string(id), "token": .string(document.token)]) }
        catch { fail((error as? HelperError)?.message ?? error.localizedDescription); return false }
        let mine = liveText
        // A save that was never answered may be in the library. If so, that is this editor's own text, not someone else's.
        let ours = unconfirmed.map { $0.text == fresh.text && $0.title == fresh.title } ?? false
        let textEdited = mine != document.text, titleEdited = title != document.title
        let textMoved = fresh.text != document.text && !ours
        if textEdited, textMoved, mine != fresh.text {
            // Both sides changed the text. The library's version is shown, and ours is kept beside it as its own note.
            do { _ = try await library.create(kind: .draft, title: "Recovered \u{00b7} \(title)", text: mine, in: .project(document.project), localOnly: document.localOnly) }
            catch { fail("The note changed elsewhere, and a copy of your text could not be made: " + ((error as? HelperError)?.message ?? error.localizedDescription)); return false }
            document = fresh; title = fresh.title; unconfirmed = nil
            show(fresh.text); undo.removeAllActions(); save = .saved; draftKept = true; removeDraft()
            NotificationCenter.default.post(name: .documentChanged, object: self)
            NotificationCenter.default.post(name: .textRecovered, object: self)
            return true
        }
        document = fresh; unconfirmed = nil
        if !titleEdited { title = fresh.title }
        if !textEdited, mine != fresh.text { show(fresh.text); undo.removeAllActions() }
        if dirty { edited() } else { save = .saved; draftKept = true; removeDraft() }
        NotificationCenter.default.post(name: .documentChanged, object: self)
        return true
    }

    // Text that could not be saved is kept beside the library until it is.
    // A copy an earlier run left belongs to the person: it is never written over and never removed here.
    @ObservationIgnored private var draftURL: URL?
    private func newDraftURL() -> URL {
        let folder = library.profile.appendingPathComponent("Unsaved", isDirectory: true), usual = folder.appendingPathComponent(id + ".json")
        return FileManager.default.fileExists(atPath: usual.path) ? folder.appendingPathComponent("\(id) \(UUID().uuidString).json") : usual
    }
    /// True when there is nothing to keep, or it was written.
    @discardableResult func keepDraft() -> Bool {
        guard dirty else { return true }
        let draft = UnsavedDraft(id: id, title: title, text: liveText, project: document.project, localOnly: document.localOnly, date: Date())
        do {
            let url = draftURL ?? newDraftURL()
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try JSONEncoder().encode(draft).write(to: url, options: .atomic)
            draftURL = url
            return true
        } catch { return false }
    }
    private func removeDraft() { if let url = draftURL { try? FileManager.default.removeItem(at: url); draftURL = nil } }
}

struct UnsavedDraft: Codable, Identifiable { let id, title, text, project: String; let localOnly: Bool; let date: Date
    /// Where it was read from. One note can have several, each from another run.
    var file: URL? = nil
    var place: String { file?.path ?? id }
    private enum CodingKeys: String, CodingKey { case id, title, text, project, localOnly, date }
    static func all(in profile: URL) -> [UnsavedDraft] {
        let folder = profile.appendingPathComponent("Unsaved", isDirectory: true)
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        return files.compactMap { url -> UnsavedDraft? in var d = try? JSONDecoder().decode(UnsavedDraft.self, from: Data(contentsOf: url)); d?.file = url; return d }.sorted { $0.date > $1.date }
    }
    func discard(in profile: URL) { try? FileManager.default.removeItem(at: file ?? profile.appendingPathComponent("Unsaved/\(id).json")) }
}
