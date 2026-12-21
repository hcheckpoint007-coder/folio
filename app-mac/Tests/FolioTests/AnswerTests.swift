import SwiftUI
import XCTest
@testable import Folio

/// Asking on the Mac: an answer is read, changed, chosen and kept, and the draft's own Undo takes it back. Nothing is contacted.
@MainActor final class AnswerTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the packaged library")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-answers-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for k in ["sidebarWidth", "listWidth", "inspectorWidth", "windowFrame"] { Preferences.store.removeObject(forKey: k) }
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<250 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("Waited for \(what)") }
    private func shot(_ w: NSWindow, _ name: String) async throws {
        guard let to = ProcessInfo.processInfo.environment["FOLIO_SHOTS"] else { return }
        for _ in 0..<14 { try? await Task.sleep(for: .milliseconds(60)) }
        let v = w.contentView!.superview ?? w.contentView!; let rep = try XCTUnwrap(v.bitmapImageRepForCachingDisplay(in: v.bounds)); v.cacheDisplay(in: v.bounds, to: rep)
        try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: to).appending(path: "\(name).png"))
    }
    private let rich = "The gap was **14 percentage points** at 24 hours.\n\n| Group | 24 hours | 7 days |\n|---|---:|---:|\n| Retrieval practice | 72% | 51% |\n| Rereading | 58% | 50% |\n\n$$ \\mathrm{softmax}\\left(\\frac{QK^T}{\\sqrt{d_k}}\\right)V + \\sum_{i=1}^{n} x_i^2 $$\n\n```chart\ntype: line\ntitle: Share recalled\ny: %\nlabels: 24 hours, 7 days\nRetrieval practice: 72, 51\nRereading: 58, 50\n```\n\n```diagram\nPractice -> Recall: for a day\nRereading -> Recall\nRecall -> Exam result\n```\n\nCalc: 72% - 58% = 14 percentage points\n\nCaution: One study is not enough."

    func testAnAnswerIsReadChangedKeptAndTakenBack() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready); await l.reload(try await l.call("study"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: ProcessInfo.processInfo.environment["FOLIO_DARK"] == nil ? .aqua : .darkAqua)
        w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }; let e = try XCTUnwrap(w.area.activeEditor), m = w.inspector.assistant
        let first = (e.text.string as NSString).paragraphRange(for: NSRange(location: 0, length: 0)); e.text.setSelectedRange(first); w.showInspector(.assistant); m.begin(); m.question = "Does retrieval practice help after a week?"; try await shot(window, "a1-ask")
        XCTAssertFalse(OutsideAI.allowed); m.look(); await until("the passages") { m.phase == .done && m.doc != nil }; let d = try XCTUnwrap(m.doc); XCTAssertTrue(d.local); XCTAssertTrue(d.sections.contains { $0.blocks.first?.part == "QUOTE" }); try await shot(window, "a2-passages")
        // A wording of one's own can hold everything an answer can. The old wording stays to go back to.
        let q = try XCTUnwrap(d.sections.first { $0.blocks.first?.part == "QUOTE" }); m.change("edit", q.id, ["text": .string(rich)]); await until("the new wording") { m.doc?.sections.first { $0.id == q.id }?.why == "Your wording" }
        let now = try XCTUnwrap(m.doc?.sections.first { $0.id == q.id }); XCTAssertEqual(now.blocks.map(\.part), ["TEXT", "TABLE", "EQUATION", "CHART", "DIAGRAM", "CALCULATION", "CAUTION"]); XCTAssertTrue(now.remarks.contains { $0.kind == "FOUND" && $0.text.contains("14 percentage points") }); m.active = q.id; try await shot(window, "a3-figures")
        // The same panel without the window's translucent backing, whose blending a picture cannot show.
        if ProcessInfo.processInfo.environment["FOLIO_SHOTS"] != nil { for (name, look) in [("a6-panel-light", NSAppearance.Name.aqua), ("a7-panel-dark", .darkAqua)] {
            let plain = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 360, height: 900), styleMask: [.titled], backing: .buffered, defer: false); plain.isReleasedWhenClosed = false; plain.appearance = NSAppearance(named: look)
            plain.contentView = NSHostingView(rootView: AssistantPanel(model: m).tint(.folioAccent).background(Color(nsColor: .windowBackgroundColor))); plain.orderBack(nil); try await shot(plain, name); plain.close() } }
        m.choose(now); XCTAssertEqual(m.chosenSections, [q.id]); let before = e.liveText; m.insert(); await until("in the draft") { e.liveText != before }; XCTAssertTrue(e.liveText.contains("| Retrieval practice | 72% | 51% |")); try await shot(window, "a5-kept")
        e.text.undoManager?.undo(); XCTAssertEqual(e.liveText, before, "One step back"); m.change("choose", q.id, ["version": "0"]); await until("the first wording") { m.doc?.sections.first { $0.id == q.id }?.blocks.first?.part == "QUOTE" }
        // Opened again later it asks nobody.
        let id = try XCTUnwrap(m.doc?.id); m.again(); m.loadEarlier(); await until("the list") { m.earlier.contains { $0.id == id } }; m.open(id); await until("the same answer") { m.doc?.id == id }; XCTAssertEqual(m.doc?.again, true); window.close()
    }
    /// Nothing is sent before its cost and destination are shown, and nothing that comes back late lands in another note.
    func testEveryRequestIsShownFirstAndBelongsToItsNote() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); await l.reload(try await l.call("study"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil)
        w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }; let e = try XCTUnwrap(w.area.activeEditor), m = w.inspector.assistant
        e.text.setSelectedRange((e.text.string as NSString).paragraphRange(for: NSRange(location: 0, length: 0))); w.showInspector(.assistant); m.begin(); m.provider = .demo; m.question = "Why?"
        XCTAssertNil(m.sends); m.send(); XCTAssertEqual(m.phase, .ready, "Nothing goes before the panel has said what"); m.refreshSends(); await until("the cost") { m.sends?.known == true }; m.send(); await until("the answer") { m.phase == .done && m.doc != nil }
        // Another wording waits with its cost. It replaces nothing by itself.
        let first = try XCTUnwrap(m.doc?.sections.first), old = first.plain; m.active = first.id; m.prepare(.init(section: first.id, how: "SIMPLER", title: "Simpler")); XCTAssertEqual(m.phase, .done); await until("its cost") { m.nextSends != nil }; XCTAssertTrue(m.nextSends?.text.contains(String(old.prefix(20))) == true); try await shot(window, "a8-before-sending")
        m.sendNext(); await until("the new wording") { m.phase == .done && m.doc?.sections.first?.waiting != nil }; XCTAssertEqual(m.doc?.sections.first?.plain, old)
        // Kept twice only when that is asked for, and where the caret is now.
        m.choose(try XCTUnwrap(m.doc?.sections.first)); let before = e.liveText; m.insert(); m.insert(); await until("in the draft") { e.liveText != before }; try await Task.sleep(for: .milliseconds(300)); XCTAssertEqual(e.liveText.components(separatedBy: "Offline example").count, 2, "Two presses are one step"); e.text.undoManager?.undo(); XCTAssertEqual(e.liveText, before)
        // Leaving the note while something is on its way: it stays out of the next note.
        e.text.setSelectedRange((e.text.string as NSString).paragraphRange(for: NSRange(location: 0, length: 0))); m.question = "Once more, differently"; m.again(); m.refreshSends(); await until("the cost") { m.sends?.known == true }; m.send(); XCTAssertEqual(m.phase, .sending); w.open("study-paper-a"); await until("the paper") { w.inspector.session?.id == "study-paper-a" }; try await Task.sleep(for: .seconds(1)); XCTAssertNil(m.doc); XCTAssertNotEqual(m.phase, .done)
        window.orderOut(nil)
    }
    /// A formula in a draft is drawn and tried out on this Mac. Kept values stand beside the first ones.
    func testAFormulaIsDrawnTriedOutAndKept() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); await l.reload(try await l.call("study"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: .aqua); w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }
        let e = try XCTUnwrap(w.area.activeEditor), m = w.inspector.assistant, line = "y = ax² + bx + c"; e.text.setSelectedRange(NSRange(location: 0, length: 0)); e.text.insertText(line + "\n\n", replacementRange: NSRange(location: 0, length: 0)); e.text.setSelectedRange(NSRange(location: 0, length: (line as NSString).length))
        w.showInspector(.assistant); m.begin(); await until("the offer") { m.figures.count == 1 }; XCTAssertTrue(m.figures[0].offer.hasPrefix("Draw y")); try await shot(window, "f1-offer"); m.draw(m.figures[0]); await until("the graph") { m.doc?.sections.first?.blocks.first?.live != nil }; let d = try XCTUnwrap(m.doc), s = d.sections[0], f = try XCTUnwrap(s.blocks[0].live); XCTAssertTrue(d.local); XCTAssertEqual(f.controls.map(\.name), ["a", "b", "c", "from", "to"]); try await shot(window, "f2-graph")
        let host = m.liveHost(s.id); var now = try await host.work(["kind": "graph", "text": .string(f.text), "name": "b", "value": "-3"]); XCTAssertTrue(now.says.contains { $0.moved && $0.text.contains("1.5") }, now.spoken); let clock = ContinuousClock.now; for i in 0..<60 { now = try await host.work(["kind": "graph", "text": .string(f.text), "now": .string(now.text), "name": "a", "value": .string(LiveFigureView.written(Double(i + 1) / 10))]) }; print("FIGURE 60 changes", ContinuousClock.now - clock)
        host.keep?(0, now); await until("the kept values") { m.doc?.sections.first?.why == "Your values" }; XCTAssertEqual(m.doc?.sections.first?.versions.count, 2); XCTAssertTrue(m.doc?.sections.first?.source.contains("a = 6") == true); try await shot(window, "f3-kept")
        // Counts by kind and attention draw in the same way.
        for (i, t) in ["```rates\nof: tasks solved\nA: easy 9/10, difficult 54/90\nB: easy 72/90, difficult 5/10\n```", "```attention\nsize: 4\nscores: 0, 2, 1\nwords: the, cat, sat\n```"].enumerated() { m.change("edit", s.id, ["text": .string(t)]); await until("the figure") { m.doc?.sections.first?.blocks.first?.live?.kind == (i == 0 ? "rates" : "attention") }; try await shot(window, "f\(4 + i)-\(i == 0 ? "rates" : "attention")") }
        XCTAssertEqual(LiveFigureView.written(-0.30000000000000004), "-0.3"); XCTAssertEqual(LiveFigureView.written(120), "120"); window.orderOut(nil)
    }
    /// Rewording changes only what was selected, an expectation opens its result in one step, and the sheets show all of it.
    func testWordsAreRewordedAndAnExpectationIsOpened() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); await l.reload(try await l.call("study"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: .aqua); w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }
        let e = try XCTUnwrap(w.area.activeEditor), m = w.inspector.assistant, all = "It helps everyone. It helps everyone.", one = "It helps everyone."; e.text.setSelectedRange(NSRange(location: 0, length: 0)); e.text.insertText(all + "\n\n", replacementRange: NSRange(location: 0, length: 0)); try await Task.sleep(for: .milliseconds(60))
        e.text.setSelectedRange(NSRange(location: 19, length: (one as NSString).length)); w.showInspector(.assistant); m.begin(); XCTAssertEqual(m.selection, one); XCTAssertTrue(m.canReword); let before = e.liveText; XCTAssertTrue(m.reworded("It helped 40 students.")); XCTAssertTrue(e.liveText.hasPrefix("It helps everyone. It helped 40 students.")); e.text.undoManager?.undo(); XCTAssertEqual(e.liveText, before); e.text.setSelectedRange(NSRange(location: 3, length: 0)); m.begin(); XCTAssertFalse(m.canReword, "Nothing is selected"); XCTAssertFalse(m.reworded("Again.")); XCTAssertEqual(e.liveText, before); e.text.setSelectedRange(NSRange(location: 19, length: (one as NSString).length)); m.begin()
        for (n, v) in [("g1-reword", AnyView(RewordSheet(model: m) {})), ("g2-expect", AnyView(ExpectSheet(model: m) {}))] { try await photo(v, n) }
        struct Items: Decodable { struct Item: Decodable { let link, name: String }; let items: [Item] }; let items: Items = try await l.call("holdable", ["id": "study-draft"]); let held = try XCTUnwrap(items.items.first { $0.link.hasSuffix("study-cited") })
        let d: NoteDocument = try await l.call("expect", ["id": "study-draft", "words": "I expect the gap to be at least 20 points.", "held": .array([.string(held.link)]), "rests": .array([])]); l.adopt(d); w.open(d.id); await until("the expectation") { w.inspector.session?.id == d.id && w.area.activeEditor != nil }; w.showInspector(.assistant); m.begin(); try await photo(AnyView(ExpectationCard(model: m)), "g3-closed"); try await shot(window, "g4-window")
        window.orderOut(nil)
    }
    /// The board is the same note as its list, every change is one undoable step, and practice is worked out on this Mac.
    func testABoardMovesItsCardsAndPracticeIsChecked() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); await l.reload(try await l.call("study"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: .aqua)
        let b: NoteDocument = try await l.call("boardGather", ["id": "study-draft", "finding": "It fades within a week, and one day is not a week.", "passages": .array(["folio://excerpt/study-cited"])]); l.adopt(b); w.open(b.id); await until("the board") { w.area.board?.state?.cards?.count == 3 }; let board = try XCTUnwrap(w.area.board), s = try XCTUnwrap(w.area.session); try await Task.sleep(for: .milliseconds(400)); board.showAll(nil); try await shot(window, "h1-board")
        let before = s.document.text, card = try XCTUnwrap(board.state?.cards?.first { $0.state == "OWN" }); board.change("move", ["card": .string(card.id), "x": "640", "y": "420"], named: "Move Card"); await until("the move") { board.state?.cards?.first { $0.id == card.id }?.x == 640 }; XCTAssertTrue(s.undo.canUndo); XCTAssertEqual(s.undo.undoActionName, "Move Card"); let saved = await s.flush(); XCTAssertTrue(saved); XCTAssertTrue(s.document.text.contains("640, 420")); s.undo.undo(); await until("it is back") { board.state?.cards?.first { $0.id == card.id }?.x == card.x }; XCTAssertEqual(w.area.board?.state?.text, before); let again = await s.flush(); XCTAssertTrue(again); XCTAssertEqual(s.document.text, before, "What was undone is saved"); s.undo.redo(); await until("forward again") { board.state?.cards?.first { $0.id == card.id }?.x == 640 }; s.undo.undo(); await until("back again") { board.state?.cards?.first { $0.id == card.id }?.x == card.x }
        board.touched(card.id, nil); XCTAssertEqual(board.chosen, card.id); try await shot(window, "h2-chosen"); w.area.setMode(.both); await until("board and list") { w.area.editor != nil && w.area.board?.state?.cards?.count == 3 }; try await shot(window, "h3-both")
        w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }; let m = w.inspector.assistant; w.showInspector(.assistant); m.begin(); m.question = "Does retrieval practice help after 24 hours?"; m.look(); await until("the passages") { m.phase == .done && m.doc != nil }; try await photo(AnyView(PracticeSheet(model: m) {}), "h4-practice"); window.orderOut(nil)
    }
    private func photo(_ v: AnyView, _ name: String) async throws { guard let to = ProcessInfo.processInfo.environment["FOLIO_SHOTS"] else { return }
        let p = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 540, height: 720), styleMask: [.titled], backing: .buffered, defer: false); p.isReleasedWhenClosed = false; p.appearance = NSAppearance(named: .aqua); p.contentView = NSHostingView(rootView: v.tint(.folioAccent).background(Color(nsColor: .windowBackgroundColor))); p.orderBack(nil); try await Task.sleep(for: .milliseconds(900)); let c = try XCTUnwrap(p.contentView), r = try XCTUnwrap(c.bitmapImageRepForCachingDisplay(in: c.bounds)); c.cacheDisplay(in: c.bounds, to: r); try r.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: to).appending(path: "\(name).png")); p.orderOut(nil) }
    func testFormulasAreLaidOutWithoutLosingAnything() throws {
        let tree = try JSONDecoder().decode(MathTree.self, from: Data(#"{"k":"f","a":{"k":"r","of":[{"k":"w","t":"72","f":"UPRIGHT"},{"k":"w","t":"−","f":"SIGN"},{"k":"w","t":"58","f":"UPRIGHT"}]},"b":{"k":"q","a":{"k":"w","t":"n","f":"ITALIC"}}}"#.utf8))
        let b = MathBox.lay(tree, 17); XCTAssertGreaterThan(b.up, 12); XCTAssertGreaterThan(b.down, 8); XCTAssertGreaterThan(b.width, 40); XCTAssertLessThan(b.width, 80)
    }
}
