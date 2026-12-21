import XCTest
@testable import Folio

/// The correction step of the opening walk, in the app's own window on an invented study. With FOLIO_SHOTS set to a
/// folder, the window draws itself there; that needs no permission to record the screen.
@MainActor final class EvidenceTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the packaged library")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-evidence-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for k in ["sidebarWidth", "listWidth", "inspectorWidth", "windowFrame"] { Preferences.store.removeObject(forKey: k) }
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<200 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("Waited for \(what)") }
    private func shot(_ w: NSWindow, _ name: String) async throws {
        guard let to = ProcessInfo.processInfo.environment["FOLIO_SHOTS"] else { return }
        for _ in 0..<12 { try? await Task.sleep(for: .milliseconds(60)) }
        let v = w.contentView!.superview ?? w.contentView!
        let rep = try XCTUnwrap(v.bitmapImageRepForCachingDisplay(in: v.bounds)); v.cacheDisplay(in: v.bounds, to: rep)
        try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: to).appending(path: "\(name).png"))
    }

    func testACorrectedPaperIsReviewedAcceptedUndoneAndTriedInTheWindow() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        await l.reload(try await l.call("study"))
        struct Ignored: Decodable {}
        let _: Ignored = try await l.call("confirmValues", ["id": "study-paper-a", "page": 1, "index": 0])
        let w = WorkspaceController(library: l), window = w.makeWindow()
        window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil)
        window.appearance = NSAppearance(named: .aqua)
        let draft = try await l.session("study-draft"); w.open("study-draft"); await until("the draft") { w.area.editor != nil && w.inspector.session === draft }
        w.showInspector(.evidence)
        let m = w.inspector.evidence
        await until("the comparison") { m.report?.threads.first?.proposed.count == 1 }
        XCTAssertEqual(m.report?.threads.first?.statements.first?.flags.map(\.phrase), ["14%", "at least a week", "everyone"])
        try await shot(window, "m1-proposed")
        let p = try XCTUnwrap(m.report?.threads.first?.proposed.first)
        m.write("confirmValues", ["id": .string(p.source), "page": .int(p.page), "index": .int(p.index ?? 0)], "Add to Comparison")
        await until("two columns") { m.report?.threads.first?.columns.count == 2 }
        try await shot(window, "m2-compared")

        // Tried, then gone: the library holds the same revisions as before.
        let before = l.items
        m.begin(try XCTUnwrap(m.report?.threads.first?.id)); m.values = ["study-cited/0": "62"]
        await until("the trial") { m.trial?.columns.first?.gap == "4 points" }
        try await shot(window, "m3-what-if")
        m.without = ["study-paper-a"]; await until("the gap is gone") { m.trial?.columns.first?.missing == true }
        XCTAssertEqual(m.trial?.columns.last?.gap, "1 point"); m.stop(); XCTAssertNil(m.trial); XCTAssertEqual(l.items, before)

        // The corrected paper arrives, as any import does.
        await l.reload(try await l.call("studyCorrection")); await m.load(draft.id)
        await until("the correction") { m.report?.corrections.count == 1 }
        let c = try XCTUnwrap(m.report?.corrections.first)
        XCTAssertEqual([c.old.first, c.new.first, c.old.gap, c.new.gap], ["72%", "62%", "14 points", "4 points"]); XCTAssertEqual([c.old.page, c.new.page], [1, 2])
        XCTAssertFalse(c.new.rects.isEmpty); XCTAssertNotNil(SourceRegion.draw(try XCTUnwrap(c.new.pdf), c.new.page, c.new.rects, ["62%"], false))
        try await shot(window, "m4-correction")
        let words = draft.document.text
        m.write("acceptCorrection", ["id": .string(c.id), "sentences": .array(c.touches.map { ["doc": .string($0.doc), "start": .int($0.start)] })], "Accept Corrected Number")
        await until("the new number in the open draft") { w.area.editor?.liveText.contains("by 4 percentage points for at least a week in everyone. [Sample A 2027, p. 3]") == true }
        await until("the rest still open") { m.report?.threads.first?.statements.first?.open.map(\.phrase) == ["at least a week", "everyone"] }
        XCTAssertEqual(m.report?.threads.first?.columns.first?.first, "62%")
        try await shot(window, "m5-accepted")

        // One Command-Z takes back the number, the link and the new passage; one more step brings them again.
        XCTAssertEqual(App.shared.undo.undoActionName, "Accept Corrected Number")
        App.shared.undo.undo()
        await until("the old words") { w.area.editor?.liveText == words }
        await until("the correction waits again") { m.report?.corrections.count == 1 }
        App.shared.undo.redo()
        await until("the new words again") { w.area.editor?.liveText.contains("by 4 percentage points") == true }
        struct Past: Decodable { struct V: Decodable { let text: String? }; let versions: [V] }
        let past: Past = try await l.call("history", ["id": "study-draft"])
        XCTAssertTrue(past.versions.contains { $0.text?.contains("by 14%") == true } && past.versions.contains { $0.text?.contains("by 4 percentage points") == true }, "both versions stay in History")
        // Every citation still opens where it should.
        let there: Destination = try await l.call("resolveLink", ["uri": .string("folio://excerpt/study-cited")]); XCTAssertEqual(there.page, 1)
        window.close(); App.shared.undo.removeAllActions()
        _ = await l.close()
    }

    /// Two totals, everything that fits them, the record, the accepted words and the way back to the first handwritten claim.
    func testWhatElseFitsInTheWindowAndTheWayBackToTheInk() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); await l.reload(try await l.call("school"))
        let w = WorkspaceController(library: l), window = w.makeWindow()
        window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: .aqua)
        w.open("school-totals"); await until("the totals") { w.inspector.session?.id == "school-totals" }; w.showInspector(.evidence); let m = w.inspector.evidence
        await until("two counts on the page") { m.report?.pairs?.count == 1 }; try await shot(window, "n1-confirm")
        let p = try XCTUnwrap(m.report?.pairs?.first)
        m.write("confirmCounts", ["id": .string(p.source), "page": .int(p.page), "quote": .string(p.quote), "passage": "school-cited", "people": .string(p.people), "total": "100", "what": .string(p.what), "first": .string(p.first), "before": "50", "second": .string(p.second), "after": "60", "held": ["MATCHED", "MEANING", "COMPLETE"]], "Confirm Counts")
        await until("the counts are kept") { m.report?.counts?.count == 1 && m.report?.pairs?.isEmpty == true }
        let draft = try await l.session("school-draft"); w.open("school-draft"); await until("the letter") { w.area.editor != nil && w.inspector.session === draft }
        XCTAssertTrue(m.note == "school-draft" || m.report == nil || m.report?.pairs != nil)
        await until("its claim is questioned") { m.note == "school-draft" && m.report?.counts?.first?.statements?.first?.open.count == 1 }; try await shot(window, "n2-questioned")
        let before = l.items; m.fit.begin("school-cited"); await until("the fewest") { m.fit.report?.rows?.map(\.count) == [50, 10, 0, 40] }
        // A late answer for the paper that was open before may not take the place of this note.
        await m.load("school-totals"); XCTAssertEqual(m.note, "school-draft"); XCTAssertEqual(m.fit.counts, "school-cited"); try await shot(window, "n3-fewest")
        m.fit.move(to: 10); await until("the most") { m.fit.report?.rows?.map(\.count) == [10, 50, 40, 0] }; try await shot(window, "n4-most"); XCTAssertEqual(l.items, before)
        await l.reload(try await l.call("schoolMatched")); await m.load(draft.id); await until("the record is offered") { m.report?.counts?.first?.offered?.first?.count == 30 }; try await shot(window, "n5-record")
        let r = try XCTUnwrap(m.report?.counts?.first?.offered?.first)
        m.write("confirmRecord", ["id": .string(r.source), "page": .int(r.page), "quote": .string(r.quote), "counts": "school-cited", "quantity": .string(r.quantity ?? ""), "count": "30"], "Use Record")
        await until("one history") { m.fit.report?.rows?.map(\.count) == [30, 30, 20, 20] }; try await shot(window, "n6-settled")
        let words = draft.document.text, f = try XCTUnwrap(m.fit.report?.fixes?.first); m.change(f.doc, f.start, f.phrase, f.to)
        await until("the accepted words") { w.area.editor?.liveText.contains("Thirty students started passing and twenty stopped passing.") == true }; try await shot(window, "n7-accepted")
        App.shared.undo.undo(); await until("the old words") { w.area.editor?.liveText == words }
        m.fit.stop(); w.open("school-notes"); await until("the note") { w.inspector.session?.id == "school-notes" }
        // The claim that started it is still ink, and a link leads to it.
        let d: Destination = try await l.call("resolveLink", ["uri": "folio://stroke/school-claim-0"]); XCTAssertEqual(d.id, "school-notes"); XCTAssertNotNil(d.stroke)
    }
}
