import XCTest
@testable import Folio

/// The real library process with disposable folders. Needs FOLIO_LIBRARY_HOME from `scripts/mac.sh --library-only`.
@MainActor final class LibraryTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-mac-\(UUID().uuidString)", directoryHint: .isDirectory)
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func opened(_ name: String = "library") async throws -> Library { let l = Library(profile: folder.appending(path: name)); await l.open(); XCTAssertEqual(l.state, .ready); return l }
    private final class Editor: TextSource { var liveText: String; init(_ t: String) { liveText = t }; func replaceText(_ text: String) { liveText = text } }

    func testWritingIsThereAfterReopening() async throws {
        let l = try await opened(); let d = try await l.create(title: "Attention and memory", in: .project("Cognitive Science")); let s = try await l.session(d.id)
        let e = Editor(""); s.attach(e)
        for i in 1...40 { e.liveText += "word\(i) "; s.typed(in: e) }
        let text = e.liveText; let closed = await l.close(); XCTAssertTrue(closed)
        let again = try await opened(); let back: NoteDocument = try await again.call("open", ["id": .string(d.id)])
        XCTAssertEqual(back.text, text); XCTAssertEqual(back.title, "Attention and memory"); XCTAssertEqual(again.conflictCount, 0); _ = await again.close()
    }
    /// A save that has begun keeps its library until it is done. It once asked one that was already gone for the place of the safety copy.
    func testASaveOutlivesWhoeverHeldTheLibrary() async throws {
        for n in 1...8 {
            var l: Library? = try await opened("alone\(n)"); weak var gone = l
            let d = try await l!.create(title: "Alone", in: .all); let s = try await l!.session(d.id); let e = Editor(""); s.attach(e)
            e.liveText = "kept to the end"; s.typed(in: e)
            let saving = Task { await s.flush() }; for _ in 0..<n { await Task.yield() }; l = nil
            let ok = await saving.value; XCTAssertTrue(ok); XCTAssertEqual(s.document.text, "kept to the end"); _ = gone
        }
    }
    /// The last letters of a title, typed while the save of the first ones is on its way.
    func testATitleTypedDuringASaveIsSavedToTheEnd() async throws {
        let l = try await opened(); let d = try await l.create(title: "Untitled", in: .all); let s = try await l.session(d.id); let e = Editor(""); s.attach(e)
        for n in 1...20 {
            s.retitle("Meeting \(n)"); let saving = Task { await s.flush() }; while s.save != .saving { await Task.yield() }
            s.retitle("Meeting \(n) notes"); _ = await saving.value; let ok = await s.flush(); XCTAssertTrue(ok)
            let stored: NoteDocument = try await l.call("open", ["id": .string(d.id)]); XCTAssertEqual(stored.title, "Meeting \(n) notes"); XCTAssertEqual(s.title, "Meeting \(n) notes"); XCTAssertEqual(s.save, .saved)
        }
        // A title set by a command, and one typed right after it.
        let given = Task { await s.patch(["title": "From a citation"]) }; while s.save != .saving { await Task.yield() }; s.retitle("My own words"); _ = await given.value; _ = await s.flush()
        let stored: NoteDocument = try await l.call("open", ["id": .string(d.id)]); XCTAssertEqual(stored.title, "My own words"); _ = await l.close()
    }
    func testTypingDuringSavesNeverLosesOrDuplicates() async throws {
        let l = try await opened(); let d = try await l.create(title: "Fast", in: .all); let s = try await l.session(d.id); let e = Editor(""); s.attach(e)
        for i in 1...60 { e.liveText += "\(i),"; s.typed(in: e); if i % 7 == 0 { Task { await s.flush() } }; if i == 30 { try await l.change([d.id], ["pinned": true], add: ["reading-queue"]) }; try await Task.sleep(for: .milliseconds(4)) }
        let ok = await s.flush(); XCTAssertTrue(ok); XCTAssertEqual(s.document.text, e.liveText); XCTAssertTrue(s.document.pinned); XCTAssertEqual(l.conflictCount, 0); _ = await l.close()
    }
    /// Several callers wait for the same save. Whoever is woken first must not keep the others from finishing: that froze the app.
    func testManyWhoWaitForOneSaveAllComeThrough() async throws {
        let l = try await opened(); let d = try await l.create(title: "Busy", in: .all); let s = try await l.session(d.id); let e = Editor(""); s.attach(e)
        let alive = DispatchWorkItem { fputs("SAVE FROZE: callers of one save never came back\n", stderr); exit(9) }; DispatchQueue.global().asyncAfter(deadline: .now() + 60, execute: alive); defer { alive.cancel() }
        for i in 1...120 { e.liveText += "\(i),"; s.typed(in: e); let first = Task { await s.flush() }; let rest = (0..<4).map { n in Task { for _ in 0..<n { await Task.yield() }; return await s.flush() } }; for t in [first] + rest { let ok = await t.value; XCTAssertTrue(ok) } }
        XCTAssertEqual(s.document.text, e.liveText); XCTAssertEqual(l.conflictCount, 0); _ = await l.close()
    }
    /// A change that is refused is told as refused to whoever made it, also when somebody else waited for the same save and was woken first.
    func testARefusedChangeIsNeverToldAsSaved() async throws {
        let l = try await opened(); let d = try await l.create(title: "Refused", in: .all); let s = try await l.session(d.id); let e = Editor(""); s.attach(e)
        for _ in 1...25 { let change = Task { await s.patch(["frames": .array([.string("not a frame")])]) }; let others = (0..<3).map { n in Task { for _ in 0..<n { await Task.yield() }; return await s.flush() } }; let ok = await change.value; XCTAssertFalse(ok); for o in others { let there = await o.value; XCTAssertTrue(there, "The words are on disk") }; if case .failed = s.save {} else { XCTFail("It says \(s.save) although the change was refused") }
            let again = await s.flush(); XCTAssertTrue(again); XCTAssertEqual(s.save, .saved) }
        _ = await l.close()
    }
    func testAKilledLibraryComesBackWithTheUnsavedText() async throws {
        let l = try await opened(); let d = try await l.create(title: "Crash", text: "saved", in: .all); let s = try await l.session(d.id); let e = Editor("saved"); s.attach(e)
        e.liveText = "saved and typed"; s.typed(in: e); kill(l.helper!.processIdentifier, SIGKILL)
        for _ in 0..<200 { try await Task.sleep(for: .milliseconds(50)); if l.state == .ready, l.helper != nil, s.document.text == "saved and typed" { break } }
        let ok = await s.flush(); XCTAssertTrue(ok); let back: NoteDocument = try await l.call("open", ["id": .string(d.id)]); XCTAssertEqual(back.text, "saved and typed"); _ = await l.close()
    }
    func testANoteLeftOpenStillSavesAfterLongWorkInAnother() async throws {
        let l = try await opened(); let a = try await l.create(title: "Left open", text: "start", in: .all); let b = try await l.create(title: "Busy", in: .all)
        let idle = try await l.session(a.id); let ea = Editor("start"); idle.attach(ea)
        let busy = try await l.session(b.id); let eb = Editor(""); busy.attach(eb)
        for _ in 1...320 { eb.liveText += "x"; busy.typed(in: eb); let ok = await busy.flush(); XCTAssertTrue(ok) }
        ea.liveText = "start and later"; idle.typed(in: ea)
        let ok = await idle.flush(); XCTAssertTrue(ok); XCTAssertEqual(idle.save, .saved)
        let back: NoteDocument = try await l.call("open", ["id": .string(a.id)]); XCTAssertEqual(back.text, "start and later"); XCTAssertEqual(l.conflictCount, 0); _ = await l.close()
    }
    func testTypedTextStaysWhenAnotherVersionArrivesFirst() async throws {
        for round in 0..<6 {
            let l = try await opened("conflict\(round)"); let d = try await l.create(title: "Shared", text: "line one", in: .all)
            let s = try await l.session(d.id); let e = Editor("line one"); s.attach(e)
            // Another device saves from the same starting text while this editor is being typed in.
            e.liveText = "line one typed on the Mac"; s.typed(in: e)
            let _: NoteDocument = try await l.call("edit", ["id": .string(d.id), "token": .string(d.token), "patch": ["text": "line one from the tablet"]])
            let ok = await s.flush(); XCTAssertTrue(ok)
            // The library reports each change, and open notes look again. That must not swap in the other version.
            try await Task.sleep(for: .milliseconds(150)); await s.refresh()
            XCTAssertEqual(e.liveText, "line one typed on the Mac"); XCTAssertEqual(s.document.text, "line one typed on the Mac"); XCTAssertEqual(s.document.conflict, true)
            // Typing goes on from the same text, and both versions stay available to choose between.
            e.liveText += " and more"; s.typed(in: e)
            let again = await s.flush(); XCTAssertTrue(again); XCTAssertEqual(e.liveText, "line one typed on the Mac and more")
            try await Task.sleep(for: .milliseconds(150)); await s.refresh(); XCTAssertEqual(e.liveText, "line one typed on the Mac and more")
            struct Kept: Decodable { struct Item: Decodable { struct V: Decodable { let text: String }; let versions: [V] }; let items: [Item] }
            let kept: Kept = try await l.call("conflicts")
            XCTAssertEqual(Set(kept.items.first?.versions.map(\.text) ?? []), ["line one from the tablet", "line one typed on the Mac and more"]); _ = await l.close()
        }
    }
    func testANoteThatMovedUnderneathKeepsTheTypedTextAsItsOwnNote() async throws {
        let l = try await opened(); let d = try await l.create(title: "Moved", text: "base", in: .all); let s = try await l.session(d.id); let e = Editor("base"); s.attach(e)
        e.liveText = "base typed here"
        // The library restarts while the note was changed elsewhere: the editor's text has no place to continue from.
        let _: NoteDocument = try await l.call("edit", ["id": .string(d.id), "token": .string(d.token), "patch": ["text": "base changed elsewhere"]])
        await s.reconnect()
        XCTAssertEqual(e.liveText, "base changed elsewhere"); XCTAssertEqual(s.save, .saved)
        let recovered = l.items.first { $0.title.hasPrefix("Recovered") }; XCTAssertNotNil(recovered)
        if let recovered { let r: NoteDocument = try await l.call("open", ["id": .string(recovered.id)]); XCTAssertEqual(r.text, "base typed here") }
        _ = await l.close()
    }
    /// The library changed the note while no editor was open: the next editor shows the newest text, not what the last one held.
    func testAnEditorOpenedAfterARefreshShowsTheNewestText() async throws {
        let l = try await opened(); let w = WorkspaceController(library: l); let d = try await l.create(title: "Fresh", text: "base", in: .all); let s = try await l.session(d.id); s.users += 1
        let first = EditorController(s, workspace: w); _ = first.view; first.close()
        let _: NoteDocument = try await l.call("edit", ["id": .string(d.id), "token": .string(d.token), "patch": ["text": "base from the tablet"]])
        await s.refresh(); let again = EditorController(s, workspace: w); _ = again.view; XCTAssertEqual(again.liveText, "base from the tablet")
        again.close(); s.users -= 1; _ = await l.close()
    }
    /// "Later" is an answer about the recovered text, not a yes to deleting it: writing, saving and quitting leave it alone.
    func testRecoveredTextOutlivesSavingTheNoteAndQuitting() async throws {
        let l = try await opened(); let d = try await l.create(title: "Later", text: "base", in: .all); let folder = l.profile.appending(path: "Unsaved"), file = folder.appending(path: d.id + ".json")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try JSONEncoder().encode(UnsavedDraft(id: d.id, title: "Later", text: "from the last run", project: "Inbox", localOnly: false, date: Date())).write(to: file)
        let s = try await l.session(d.id); let e = Editor("base"); s.attach(e); e.liveText = "base and more"; s.typed(in: e)
        let ok = await s.flush(); XCTAssertTrue(ok); XCTAssertEqual(UnsavedDraft.all(in: l.profile).map(\.text), ["from the last run"])
        let closed = await l.close(); XCTAssertTrue(closed); XCTAssertEqual(UnsavedDraft.all(in: l.profile).map(\.text), ["from the last run"])
        let again = try await opened(); XCTAssertEqual(UnsavedDraft.all(in: again.profile).map(\.text), ["from the last run"], "offered again the next time"); _ = await again.close()
    }
    func testASecondOwnerIsRefusedAndTheFirstKeepsWorking() async throws {
        let l = try await opened(); let other = Library(profile: l.profile); await other.open()
        guard case .failed(let e) = other.state else { return XCTFail("Two owners") }; XCTAssertEqual(e.code, "locked"); _ = try await l.create(title: "Still fine", in: .all); _ = await l.close()
    }
    func testArchiveMovesALibraryToAnotherFolder() async throws {
        let l = try await opened(); await l.reload(try await l.call("sample", timeout: 120)); let before = Set(l.items.map(\.title)); let file = folder.appending(path: "all.folio")
        let _: Nothing = try await l.call("export", ["kind": "archive", "path": .string(file.path)]); _ = await l.close()
        let other = try await opened("other"); let _: Nothing = try await other.call("import", ["path": .string(file.path)]); let now: LibrarySnapshot = try await other.call("library"); XCTAssertEqual(Set(now.items.map(\.title)), before); _ = await other.close()
    }
    func testOpeningIsQuick() async throws {
        var times: [Double] = []
        for _ in 0..<5 { let l = try await opened(); times.append(l.openedIn * 1000); _ = await l.close() }
        print("LIBRARY OPEN ms: \(times.map { Int($0) })")
    }
}
