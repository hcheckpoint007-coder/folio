import XCTest
@testable import Folio

/// Command-Z in the Mac window takes back what was done last and only that, and what comes in or is remembered belongs to the right note.
@MainActor final class StepsTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-steps-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }
    override func tearDown() async throws { App.shared.undo.removeAllActions(); if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<200 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("Waited for \(what)") }
    private struct Made: Decodable { let id: String }
    private struct Empty: Decodable { }
    private func needsLibrary() throws { try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the packaged library") }

    /// The order of two lists, without a window or a library.
    func testTheLastStepComesFirstWhicheverListKeepsIt() {
        final class Box: NSObject { var said = "" }
        let order = StepOrder(), note = UndoManager(), app = UndoManager(), box = Box()
        func step(_ m: UndoManager, _ word: String) {
            m.groupsByEvent = false; m.beginUndoGrouping()
            func turn(_ to: String, _ back: String) { m.registerUndo(withTarget: box) { b in b.said = back; turn(back, to) } }
            let was = box.said; box.said = word; turn(word, was); m.endUndoGrouping()
        }
        step(note, "typed"); step(app, "pinned"); step(note, "typed again")
        XCTAssertTrue(order.next(note, app) === note); order.next(note, app).undo(); XCTAssertEqual(box.said, "pinned")
        XCTAssertTrue(order.next(note, app) === app); order.next(note, app).undo(); XCTAssertEqual(box.said, "typed")
        XCTAssertTrue(order.next(note, app) === note)
        XCTAssertTrue(order.next(note, app, redo: true) === app); order.next(note, app, redo: true).redo(); XCTAssertEqual(box.said, "pinned")
        XCTAssertTrue(order.next(note, app, redo: true) === note); XCTAssertTrue(order.next(note, app) === app)
        // Another note's typing is never taken back from here.
        let other = UndoManager(); step(other, "elsewhere"); XCTAssertTrue(order.next(note, app) === app)
        app.removeAllActions(); XCTAssertTrue(order.next(note, app) === note)
    }

    func testCommandZTakesBackTheLastStepAndLeavesTheProjectAlone() async throws {
        try needsLibrary(); let l = Library(profile: folder.appending(path: "library")); await l.open()
        let n: Made = try await l.call("create", ["kind": "DRAFT", "title": "Plan", "text": "One", "project": "Trip"]); await l.reload(try await l.call("library"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.orderBack(nil); w.open(n.id); await until("the note") { w.session?.id == n.id && w.area.activeEditor != nil }
        let v = try XCTUnwrap(w.area.activeEditor?.text); _ = App.shared.order; window.makeFirstResponder(v); v.setSelectedRange(NSRange(location: 3, length: 0))
        v.insertText(" two", replacementRange: NSRange(location: NSNotFound, length: 0)); await until("saved") { w.session?.document.text == "One two" && w.session?.save == .saved }
        w.setPinned([n.id], true); await until("pinned") { l[n.id]?.pinned == true }
        try await l.change([n.id], ["project": "Home"])
        let item = NSMenuItem(title: "Undo", action: #selector(WritingView.undo(_:)), keyEquivalent: "z"); XCTAssertTrue(v.validateMenuItem(item)); XCTAssertEqual(item.title, "Undo Pin")
        v.undo(nil); await until("not pinned") { l[n.id]?.pinned == false }
        XCTAssertEqual(v.string, "One two", "The typing stays"); XCTAssertEqual(l[n.id]?.project, "Home", "It was moved after it was pinned")
        v.redo(nil); await until("pinned again") { l[n.id]?.pinned == true }; v.undo(nil); await until("not pinned again") { l[n.id]?.pinned == false }
        v.undo(nil); XCTAssertEqual(v.string, "One"); window.close(); _ = await l.close()
    }

    /// Two quick Command-Z and a Redo, with the window of the steps closed: each waits for the one before it.
    func testQuickStepsBackRunInOrderAlsoWithoutTheirWindow() async throws {
        try needsLibrary(); let l = Library(profile: folder.appending(path: "library")); await l.open()
        let n: Made = try await l.call("create", ["kind": "DRAFT", "title": "Plan", "text": "One", "project": "Trip"]); await l.reload(try await l.call("library"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.orderBack(nil); let undo = App.shared.undo
        w.setPinned([n.id], true); await until("pinned") { l[n.id]?.pinned == true && undo.canUndo }; try await Task.sleep(for: .milliseconds(60))
        w.setPinned([n.id], false); await until("not pinned") { l[n.id]?.pinned == false }; try await Task.sleep(for: .milliseconds(60)); window.close()
        undo.undo(); undo.undo(); await StepQueue.done(); XCTAssertEqual(l[n.id]?.pinned, false, "as before both"); XCTAssertFalse(undo.canUndo)
        undo.redo(); await StepQueue.done(); XCTAssertEqual(l[n.id]?.pinned, true); undo.redo(); undo.undo(); undo.undo(); await StepQueue.done(); XCTAssertEqual(l[n.id]?.pinned, false); _ = await l.close()
    }

    /// The search field and other fields have typing of their own.
    func testCommandZInAFieldNeverTouchesANote() async throws {
        try needsLibrary(); let l = Library(profile: folder.appending(path: "library")); await l.open()
        let w = WorkspaceController(library: l), window = w.makeWindow(), field = NSTextView(frame: NSRect(x: 0, y: 0, width: 80, height: 20)); window.orderBack(nil); field.allowsUndo = true
        App.shared.undo.registerUndo(withTarget: self) { _ in XCTFail("A step in the library was taken back from a field") }
        window.contentView?.addSubview(field); XCTAssertTrue(window.makeFirstResponder(field)); field.insertText("hotel", replacementRange: NSRange(location: NSNotFound, length: 0))
        let m = try XCTUnwrap(window.undoManager); XCTAssertFalse(m === App.shared.undo); XCTAssertTrue(m.canUndo); m.undo(); XCTAssertEqual(field.string, "")
        field.removeFromSuperview(); window.makeFirstResponder(nil); XCTAssertTrue(window.undoManager === App.shared.undo); window.close(); _ = await l.close()
    }

    func testAnOpenNoteShowsTheNewerCopyThatWasImported() async throws {
        try needsLibrary(); let l = Library(profile: folder.appending(path: "library")); await l.open()
        let n: Made = try await l.call("create", ["kind": "DRAFT", "title": "Packing", "text": "hotel", "project": "Trip"]); await l.reload(try await l.call("library"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.orderBack(nil); w.open(n.id); await until("the note") { w.area.activeEditor?.text.string == "hotel" }
        let file = folder.appending(path: "packing.json"); let _: Empty = try await l.call("export", ["id": .string(n.id), "kind": "note", "path": .string(file.path)])
        var o = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any]); o["text"] = "hotel\nflights"; try JSONSerialization.data(withJSONObject: o).write(to: file)
        w.importFiles([file]); await until("the newer words") { w.area.activeEditor?.text.string == "hotel\nflights" }; window.close(); _ = await l.close()
    }

    /// The words, their project, their link and their privacy are those of the note they were chosen in.
    func testWordsRememberedFromTheNoteBesideBelongToThatNote() async throws {
        try needsLibrary(); let l = Library(profile: folder.appending(path: "library")); await l.open()
        let main: Made = try await l.call("create", ["kind": "DRAFT", "title": "Trip plan", "text": "Leave on Friday", "project": "Trip"])
        let side: Made = try await l.call("create", ["kind": "DRAFT", "title": "Diary", "text": "The doctor said rest", "project": "Home", "localOnly": true]); await l.reload(try await l.call("library"))
        XCTAssertEqual(l[side.id]?.localOnly, true)
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.orderBack(nil); w.open(main.id); await until("the note") { w.session?.id == main.id && w.area.activeEditor != nil }
        w.openBeside(id: side.id); await until("the note beside") { w.area.besideEditor?.text.string == "The doctor said rest" }
        let v = try XCTUnwrap(w.area.besideEditor?.text); window.makeFirstResponder(v); v.setSelectedRange(NSRange(location: 0, length: 10))
        w.rememberInProject(nil); await until("kept") { l.items.contains { $0.tags.contains(Tag.memory) } }
        let kept = try XCTUnwrap(l.items.first { $0.tags.contains(Tag.memory) }); XCTAssertEqual(kept.project, "Home"); XCTAssertTrue(kept.localOnly, "Words of a private note stay private")
        let words = try await l.session(kept.id).document.text; XCTAssertTrue(words.hasPrefix("The doctor\n")); XCTAssertTrue(words.contains("folio://doc/\(side.id)")); XCTAssertFalse(words.contains(main.id))
        window.close(); _ = await l.close()
    }

    /// One picture that cannot be read does not keep the others out, and none is lost without a word.
    func testPicturesDroppedTogetherEachBecomeAPaper() async throws {
        try needsLibrary(); let l = Library(profile: folder.appending(path: "library")); await l.open()
        func picture(_ gray: CGFloat) -> Data { let r = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 300, pixelsHigh: 200, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
            NSGraphicsContext.saveGraphicsState(); NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: r); NSColor(white: gray, alpha: 1).setFill(); NSRect(x: 0, y: 0, width: 300, height: 200).fill(); NSGraphicsContext.restoreGraphicsState(); return r.representation(using: .png, properties: [:])! }
        let one = picture(0.2), two = picture(0.8), w = WorkspaceController(library: l), window = w.makeWindow(); window.orderBack(nil)
        w.importPictures([("Board", { one }), ("Broken", { Data("not a picture".utf8) }), ("Menu: lunch", { two })], into: "Trip")
        await until("the two that are pictures") { l.items.filter { $0.kind == .pdf }.count == 2 }; await until("what was left out is named") { window.attachedSheet != nil }
        XCTAssertEqual(Set(l.items.map(\.title)), ["Board", "Menu- lunch"]); XCTAssertTrue(l.items.allSatisfy { $0.project == "Trip" })
        func said(_ v: NSView?) -> [String] { guard let v else { return [] }; return ((v as? NSTextField).map { [$0.stringValue] } ?? []) + v.subviews.flatMap(said) }
        XCTAssertTrue(said(window.attachedSheet?.contentView).joined(separator: " ").contains("Broken"))
        if let s = window.attachedSheet { window.endSheet(s) }; window.close(); _ = await l.close()
    }
}
