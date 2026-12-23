import XCTest
import PDFKit
@testable import Folio

/// What a command, a panel and a search act on in the Mac window: the note a person sees and means, and no other.
@MainActor final class WindowTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the packaged library")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-window-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }
    override func tearDown() async throws { App.shared.undo.removeAllActions(); if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<400 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("Waited for \(what)") }
    private struct Made: Decodable { let id: String }
    private func opened() async -> (Library, WorkspaceController, NSWindow) {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); return (l, w, window)
    }
    private func note(_ l: Library, _ title: String, _ text: String, _ more: [String: JSON] = [:]) async throws -> String {
        let n: Made = try await l.call("create", .object(["kind": "DRAFT", "title": .string(title), "text": .string(text), "project": "Trip"].merging(more) { $1 })); await l.reload(try await l.call("library")); return n.id
    }
    private func under(_ v: NSView) -> [NSView] { v.subviews + v.subviews.flatMap(under) }
    private func press(_ window: NSWindow, _ letter: String, _ code: UInt16, _ flags: NSEvent.ModifierFlags) throws -> NSEvent {
        try XCTUnwrap(NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: flags, timestamp: 0, windowNumber: window.windowNumber, context: nil, characters: letter, charactersIgnoringModifiers: letter, isARepeat: false, keyCode: code))
    }

    /// Five notes chosen, one found: what is done next is done to the one that can be seen.
    func testASearchTakesHiddenNotesOutOfTheSelection() async throws {
        let (l, w, window) = await opened(); var ids: [String] = []
        for t in ["Alpha", "Beta", "Gamma", "Delta"] { ids.append(try await note(l, t, "words of \(t)")) }
        await until("the list") { ids.allSatisfy { id in w.list.rows.contains { $0.id == id } } }
        w.select(ids, at: nil); w.list.select(ids); XCTAssertEqual(Set(w.selection), Set(ids))
        w.list.find("Gamma"); await until("the search") { !w.list.rows.contains { $0.id == ids[0] } && w.list.rows.contains { $0.id == ids[2] } }
        XCTAssertEqual(w.selection, [ids[2]]); w.moveToTrash(nil); await until("in Trash") { l[ids[2]]?.deleted == true }
        for i in [0, 1, 3] { XCTAssertEqual(l[ids[i]]?.deleted, false, "a note that was not in sight") }
        window.close(); _ = await l.close()
    }

    /// Command-Delete takes words away while somebody writes, and the note only from the list.
    func testCommandDeleteWhileWritingIsNotForTheNote() async throws {
        let (l, w, window) = await opened(); let id = try await note(l, "Plan", "One two"); w.open(id); await until("the note") { w.area.activeEditor != nil }
        let item = NSMenuItem(title: "Move to Trash", action: #selector(WorkspaceController.moveToTrash(_:)), keyEquivalent: "\u{8}"), menu = NSMenu(); item.target = w; menu.addItem(item)
        let v = try XCTUnwrap(w.area.activeEditor?.text); window.makeFirstResponder(v); v.setSelectedRange(NSRange(location: 7, length: 0)); let key = try press(window, "\u{7f}", 51, .command)
        func arrives() { NSApp.postEvent(key, atStart: true); _ = NSApp.nextEvent(matching: .keyDown, until: Date().addingTimeInterval(1), inMode: .default, dequeue: true) }
        arrives(); XCTAssertEqual(NSApp.currentEvent?.type, .keyDown); XCTAssertFalse(w.validateMenuItem(item)); XCTAssertFalse(menu.performKeyEquivalent(with: key), "The menu leaves it to the text")
        v.keyDown(with: key); XCTAssertEqual(v.string, ""); XCTAssertEqual(l[id]?.deleted, false)
        window.makeFirstResponder(w.list.table); arrives(); XCTAssertTrue(w.validateMenuItem(item), "From the list it is for the note")
        window.close(); _ = await l.close()
    }

    /// The panels speak of the main note, wherever the caret is.
    func testAPlaceInTheMainNoteIsShownThereAndNotInTheNoteBeside() async throws {
        let (l, w, window) = await opened(); let a = try await note(l, "Long", "It is certainly true that this holds."), b = try await note(l, "Short", "tiny")
        w.open(a); await until("the note") { w.area.editor != nil }; w.openBeside(id: b); await until("the other") { w.area.besideEditor != nil }
        let main = try XCTUnwrap(w.area.editor?.text), side = try XCTUnwrap(w.area.besideEditor?.text); window.makeFirstResponder(side); side.setSelectedRange(NSRange(location: 1, length: 0)); XCTAssertTrue(w.area.activeEditor === w.area.besideEditor)
        w.reveal(6, length: 9); XCTAssertEqual((main.string as NSString).substring(with: main.selectedRange()), "certainly"); XCTAssertEqual(side.selectedRange(), NSRange(location: 1, length: 0))
        // A place from before something was taken out ends where the words end.
        w.area.besideEditor?.reveal(2, length: 50); XCTAssertEqual(side.selectedRange(), NSRange(location: 2, length: 2)); w.area.besideEditor?.reveal(90, length: 5); XCTAssertEqual(side.selectedRange(), NSRange(location: 4, length: 0))
        window.close(); _ = await l.close()
    }

    /// A board beside another note shows its cards. What is about to be written into always opens as text.
    func testABoardBesideShowsItsCardsAndWritingAlwaysFindsText() async throws {
        let (l, w, window) = await opened(); await l.reload(try await l.call("study"))
        let b: NoteDocument = try await l.call("boardGather", ["id": "study-draft", "finding": "It fades within a week.", "passages": .array(["folio://excerpt/study-cited"])]); l.adopt(b)
        w.open("study-draft"); await until("the draft") { w.area.editor != nil }; w.openBeside(id: b.id); await until("its cards") { w.area.besideBoard?.state?.cards?.count == 3 }
        XCTAssertNil(w.area.besideInk); XCTAssertTrue(w.area.besideBoard?.view.window === window); w.area.closeBeside(); XCTAssertNil(w.area.besideBoard)
        w.open("study-paper-a"); await until("the paper") { w.area.pages != nil }; w.area.showBeside(try await l.session(b.id), at: nil, writing: true); XCTAssertNotNil(w.area.besideEditor); XCTAssertNil(w.area.besideBoard)
        window.close(); _ = await l.close()
    }

    /// Looking for a word with the highlighter on marks nothing. A passage somebody selects is still marked.
    func testFindingWithTheHighlighterOnMarksNothing() async throws {
        let (l, w, window) = await opened(); await l.reload(try await l.call("study")); w.open("study-paper-a"); await until("the paper") { w.area.pages?.paper.document != nil }
        let p = try XCTUnwrap(w.area.pages), s = p.session, before = s.document.passages.count; w.highlighting = true; defer { w.highlighting = false }
        let words = try XCTUnwrap(p.paper.document?.page(at: 0)?.string).split { !$0.isLetter }.map(String.init), word = try XCTUnwrap(words.first { $0.count > 3 }); p.beginFind(); let field = try XCTUnwrap(under(p.view).compactMap { $0 as? NSSearchField }.first); field.stringValue = word; XCTAssertTrue(field.sendAction(field.action, to: field.target)); XCTAssertNotNil(p.paper.currentSelection, word)
        for _ in 0..<3 { p.findNext(1); try await Task.sleep(for: .milliseconds(400)) }
        XCTAssertEqual(s.document.passages.count, before)
        p.paper.setCurrentSelection(p.paper.document?.page(at: 0)?.selection(for: NSRange(location: 0, length: 12)), animate: false); await until("a passage somebody selected") { s.document.passages.count == before + 1 }
        window.close(); _ = await l.close()
    }

    /// The share button hands nothing over from a private note, and a file with private words is asked about first.
    func testPrivateWordsLeaveOnlyAfterAQuestion() async throws {
        XCTAssertNil(WorkspaceController.leaving(own: false, sources: [])); XCTAssertEqual(WorkspaceController.leaving(own: true, sources: [])?.title, "This note is private")
        let one = try XCTUnwrap(WorkspaceController.leaving(own: false, sources: ["Diary"])), three = try XCTUnwrap(WorkspaceController.leaving(own: false, sources: ["Diary", "B", "C"])); XCTAssertTrue(one.words.contains("\u{201c}Diary\u{201d} is kept")); XCTAssertTrue(three.words.contains("\u{201c}Diary\u{201d} and 2 more are kept"))
        let (l, w, window) = await opened(); let open = try await note(l, "Open", "words"), shut = try await note(l, "Diary", "secret", ["localOnly": true]); let share = NSSharingServicePickerToolbarItem(itemIdentifier: .init("test"))
        w.open(open); await until("the note") { w.session?.id == open }; XCTAssertEqual(w.items(for: share).count, 1); w.open(shut); await until("the private note") { w.session?.id == shut }; XCTAssertTrue(w.items(for: share).isEmpty)
        window.close(); _ = await l.close()
    }

    /// The print window can also save a PDF, so a private note is asked about before it opens, as for every other copy.
    func testPrintingAPrivateNoteAsksFirst() async throws {
        let (l, w, window) = await opened(); let shut = try await note(l, "Diary", "secret", ["localOnly": true]); w.open(shut); await until("the private note") { w.session?.id == shut && w.area.activeEditor != nil }
        w.printDocument(nil); await until("the question") { window.attachedSheet != nil }; let sheet = try XCTUnwrap(window.attachedSheet), words = under(try XCTUnwrap(sheet.contentView)).compactMap { ($0 as? NSTextField)?.stringValue }
        XCTAssertTrue(words.contains("This note is private"), "\(words)"); window.endSheet(sheet, returnCode: .alertSecondButtonReturn); await until("the answer") { window.attachedSheet == nil }; try await Task.sleep(for: .milliseconds(300)); XCTAssertNil(window.attachedSheet, "No means no print window")
        window.close(); _ = await l.close()
    }

    /// Writing kept apart is offered back when nothing is saving it, and not while its note is still being written.
    func testOnlyWritingThatNothingSavesIsOfferedBack() async throws {
        let (l, w, window) = await opened(); let id = try await note(l, "Open", "words"); w.open(id); await until("the note") { w.session?.id == id && w.area.activeEditor != nil }
        let kept = folder.appending(path: "library/Unsaved"); try FileManager.default.createDirectory(at: kept, withIntermediateDirectories: true)
        for i in [id, "gone"] { try JSONEncoder().encode(UnsavedDraft(id: i, title: i, text: "kept", project: "Trip", localOnly: false, date: Date())).write(to: kept.appending(path: "\(i).json")) }
        let s = try XCTUnwrap(w.session), e = try XCTUnwrap(w.area.activeEditor); XCTAssertEqual(s.save, .saved); XCTAssertEqual(Set(l.recoverable.map(\.id)), [id, "gone"])
        e.text.insertText("More ", replacementRange: NSRange(location: 0, length: 0)); XCTAssertNotEqual(s.save, .saved); XCTAssertEqual(l.recoverable.map(\.id), ["gone"])
        window.close(); _ = await l.close()
    }

    /// Asking about something else ends what is on its way. It can neither land in the new question nor go on unseen.
    func testBeginningSomethingElseEndsTheRequestOnItsWay() async throws {
        let (l, w, window) = await opened(); await l.reload(try await l.call("study")); w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }
        let m = w.inspector.assistant, e = try XCTUnwrap(w.area.activeEditor); func ask(_ q: String) async { e.text.setSelectedRange((e.text.string as NSString).paragraphRange(for: NSRange(location: 0, length: 0))); w.showInspector(.assistant); m.begin(); m.provider = .demo; m.question = q; m.refreshSends(); await until("the cost") { m.sends?.known == true } }
        await ask("Why?"); m.send(); XCTAssertEqual(m.phase, .sending); m.beginCompare(); XCTAssertNotEqual(m.phase, .sending); XCTAssertNil(m.doc); try await Task.sleep(for: .seconds(1)); XCTAssertNil(m.doc, "The answer to the earlier question stays out"); XCTAssertNotEqual(m.phase, .done)
        await ask("And now?"); m.send(); await until("the answer") { m.phase == .done && m.doc != nil }
        window.close(); _ = await l.close()
    }

    /// Settings names the service and model for every window. Nothing is sent under a cost that was shown for another one.
    func testAModelChangedInSettingsIsShownBeforeAnythingIsSent() async throws {
        let store = Preferences.store, keys = ["provider", "model MOCK"], was = keys.map { store.object(forKey: $0) }; defer { for (k, v) in zip(keys, was) { store.set(v, forKey: k) } }
        let (l, w, window) = await opened(); await l.reload(try await l.call("study")); w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }
        let m = w.inspector.assistant, e = try XCTUnwrap(w.area.activeEditor); e.text.setSelectedRange((e.text.string as NSString).paragraphRange(for: NSRange(location: 0, length: 0))); w.showInspector(.assistant); m.begin(); m.provider = .demo; m.question = "Why?"; m.refreshSends(); await until("the cost") { m.sends?.known == true }
        Provider.demo.model = "another"; m.send(); XCTAssertEqual(m.phase, .ready, "The cost on screen was for the model before"); await until("the new cost") { m.sends?.known == true }; m.send(); await until("the answer") { m.phase == .done && m.doc != nil }
        let priced = m.choice; Provider.demo.model = "a third"; do { _ = try await m.revised(priced: priced); XCTFail("Sent under the cost of another model") } catch let e as HelperError { XCTAssertEqual(e.code, "stale") }
        m.again(); store.set(Provider.ollama.rawValue, forKey: "provider"); m.followSettings(); XCTAssertEqual(m.provider, .ollama); window.close(); _ = await l.close()
    }
}
