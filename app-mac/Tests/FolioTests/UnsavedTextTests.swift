import AppKit
import XCTest
@testable import Folio

/// Text that could not be saved. The library here has no process behind it, so every save fails, as with a full disk.
@MainActor final class UnsavedTextTests: XCTestCase {
    private var folder: URL!
    /// Work a session began may end after its test. The library it belongs to stays until then.
    private static var libraries: [Library] = []
    override func setUp() async throws { folder = FileManager.default.temporaryDirectory.appending(path: "folio-unsaved-\(UUID().uuidString)", directoryHint: .isDirectory) }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }

    private func library() -> Library { let l = Library(profile: folder); Self.libraries.append(l); return l }
    private func document(_ id: String, _ text: String, token: String = "1") throws -> NoteDocument {
        try JSONDecoder().decode(NoteDocument.self, from: Data("""
        {"id":"\(id)","token":"\(token)","title":"Title","kind":"DRAFT","project":"Inbox","notebook":"","tags":[],"pinned":false,"deleted":false,"localOnly":false,"protected":false,
         "stamp":0,"pages":1,"strokes":0,"excerpts":0,"snippet":"","author":"","year":"","text":"\(text)","source":{"author":"","date":"","doi":"","url":"","citeKey":""},
         "bookmarks":[],"passages":[],"frames":[],"inkPages":[0],"transcripts":[]}
        """.utf8))
    }
    private func editor(_ s: NoteSession, _ w: WorkspaceController) -> EditorController { let e = EditorController(s, workspace: w); _ = e.view; return e }
    private func type(_ words: String, in e: EditorController) { e.text.replace(NSRange(location: (e.liveText as NSString).length, length: 0), with: words) }

    func testANoteOpenedAgainAfterAFailedSaveShowsWhatWasTyped() async throws {
        let l = library(), w = WorkspaceController(library: l), s = NoteSession(try document("one", "saved"), library: l)
        let first = editor(s, w); type(" and typed", in: first)
        let saved = await s.flush(); XCTAssertFalse(saved)
        s.undo.registerUndo(withTarget: s) { _ in }
        first.close(); XCTAssertFalse(s.undo.canUndo, "steps of a text view that is gone")
        let again = editor(s, w); XCTAssertEqual(again.liveText, "saved and typed")
        let still = await s.flush(); XCTAssertFalse(still, "it is not told as saved"); XCTAssertEqual(UnsavedDraft.all(in: folder).map(\.text), ["saved and typed"])
        again.close(); _ = await s.flush()
    }
    func testAnEditorPutAwayAfterManyNotesComesBackWithItsUnsavedText() async throws {
        let l = library(), w = WorkspaceController(library: l), window = w.makeWindow(), s = NoteSession(try document("one", "saved"), library: l)
        w.area.show(s); let first = try XCTUnwrap(w.area.editor); type(" and typed", in: first)
        let saved = await s.flush(); XCTAssertFalse(saved)
        let others = try (0..<9).map { NoteSession(try document("other\($0)", ""), library: l) }
        for o in others { w.area.show(o) }
        XCTAssertFalse(s.inUse, "its editor was put away")
        w.area.show(s); let again = try XCTUnwrap(w.area.editor); XCTAssertFalse(again === first); XCTAssertEqual(again.liveText, "saved and typed")
        _ = await s.flush(); window.close()
    }
    func testASecondWindowShowsUnsavedTextAndTypingThereKeepsIt() async throws {
        let l = library(), w = WorkspaceController(library: l), s = NoteSession(try document("one", "saved"), library: l)
        let a = editor(s, w); type(" and typed", in: a)
        let saved = await s.flush(); XCTAssertFalse(saved)
        let b = editor(s, w); XCTAssertEqual(b.liveText, "saved and typed")
        type(" twice", in: b); XCTAssertEqual(a.liveText, "saved and typed twice"); XCTAssertEqual(s.liveText, "saved and typed twice")
        a.close(); b.close(); _ = await s.flush()
    }
    /// With nothing unsaved, the newest text of the library is shown, also when it came while no editor was open.
    func testANewerTextThatCameWithNoEditorOpenIsShown() async throws {
        let l = library(), w = WorkspaceController(library: l), s = NoteSession(try document("one", "saved"), library: l)
        let first = editor(s, w); first.close()
        s.take(try document("one", "saved and merged", token: "2"))
        let again = editor(s, w); XCTAssertEqual(again.liveText, "saved and merged"); again.close(); _ = await s.flush()
    }

    // Text recovered from an earlier run ------------------------------------------------
    /// The file as an earlier version wrote it, named after its note.
    @discardableResult private func leave(_ id: String, _ text: String, in profile: URL) throws -> URL {
        let file = profile.appending(path: "Unsaved/\(id).json"); try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(#"{"id":"\#(id)","title":"Title","text":"\#(text)","project":"Inbox","localOnly":false,"date":700000000}"#.utf8).write(to: file); return file
    }
    private func left() -> [String] { UnsavedDraft.all(in: folder).map(\.text).sorted() }

    func testLaterThenOpeningSavingAndLeavingANoteKeepsItsRecoveredText() async throws {
        let l = library(), w = WorkspaceController(library: l), s = NoteSession(try document("one", "saved"), library: l)
        try leave("one", "from the last run", in: folder); XCTAssertEqual(left(), ["from the last run"], "a file of an earlier version is found")
        let e = editor(s, w); let clean = await s.flush(); XCTAssertTrue(clean); XCTAssertEqual(left(), ["from the last run"], "opened")
        s.take(try document("one", "saved again", token: "2")); XCTAssertEqual(s.save, .saved); XCTAssertEqual(left(), ["from the last run"], "saved")
        e.close(); _ = await s.flush(); XCTAssertEqual(left(), ["from the last run"], "left")
    }
    func testNewUnsavedTextNeitherReplacesNorTakesAwayTheRecoveredText() async throws {
        let l = library(), w = WorkspaceController(library: l), s = NoteSession(try document("one", "saved"), library: l)
        try leave("one", "from the last run", in: folder)
        let e = editor(s, w); type(" and typed", in: e); let saved = await s.flush(); XCTAssertFalse(saved)
        XCTAssertEqual(left(), ["from the last run", "saved and typed"])
        type(" more", in: e); XCTAssertTrue(s.keepDraft()); XCTAssertEqual(left(), ["from the last run", "saved and typed more"], "one copy for this run, not one for each try")
        // Back to the saved text: this run's own copy is not needed any more, the other one stays.
        e.text.replace(NSRange(location: 0, length: (e.liveText as NSString).length), with: "saved")
        let clean = await s.flush(); XCTAssertTrue(clean); XCTAssertEqual(left(), ["from the last run"])
        e.close(); _ = await s.flush()
    }
    func testDealingWithOneRecoveredTextLeavesTheOtherOfTheSameNote() async throws {
        let l = library(), w = WorkspaceController(library: l), s = NoteSession(try document("one", "saved"), library: l)
        try leave("one", "from the last run", in: folder)
        let e = editor(s, w); type(" and typed", in: e); _ = await s.flush()
        let found = UnsavedDraft.all(in: folder); XCTAssertEqual(found.map(\.id), ["one", "one"]); XCTAssertEqual(Set(found.map(\.place)).count, 2)
        try XCTUnwrap(found.first { $0.text == "saved and typed" }).discard(in: folder); XCTAssertEqual(left(), ["from the last run"])
        try XCTUnwrap(found.first { $0.text == "from the last run" }).discard(in: folder); XCTAssertEqual(left(), [])
        e.text.replace(NSRange(location: 0, length: (e.liveText as NSString).length), with: "saved"); _ = await s.flush(); e.close()
    }
}
