import XCTest
@testable import Folio

/// Write, Research and Explore on the Mac: the way between them at any moment, and what is done in them.
@MainActor final class RoomsTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws { try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the helper"); folder = FileManager.default.temporaryDirectory.appending(path: "folio-rooms-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true) }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private struct Made: Decodable { let id: String }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<250 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("waited for \(what)") }
    private func shot(_ w: NSWindow, _ name: String) async throws {
        guard let place = ProcessInfo.processInfo.environment["FOLIO_SHOTS"] else { return }; for _ in 0..<14 { try? await Task.sleep(for: .milliseconds(60)) }
        let v = w.contentView!.superview ?? w.contentView!, rep = try XCTUnwrap(v.bitmapImageRepForCachingDisplay(in: v.bounds)); v.cacheDisplay(in: v.bounds, to: rep); try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: place).appending(path: "\(name).png"))
    }
    private func window() async throws -> (Library, WorkspaceController, NSWindow, String, String) {
        let l = Library(profile: folder.appending(path: "library")); await l.open()
        func make(_ t: String, _ text: String) async throws -> String { let m: Made = try await l.call("create", ["kind": "DRAFT", "title": .string(t), "project": "Memory", "text": .string(text), "localOnly": false]); return m.id }
        let paper = try await make("Attention is a limited resource", "Working memory holds about four items. It may depend on age."), plan = try await make("Understanding attention", "# What does attention choose?\n\nRead [attention](folio://doc/\(paper)) again. How long does it last?"); _ = try await make("Sleep and recall", "Recall improves after sleep. See [the plan](folio://doc/\(plan))."); await l.reload(try await l.call("library"))
        let w = WorkspaceController(library: l), win = w.makeWindow(); win.appearance = NSAppearance(named: .aqua); win.setContentSize(NSSize(width: 1440, height: 868)); win.orderBack(nil); w.open(plan); await until("the note") { w.area.editor != nil && w.session?.id == plan }; return (l, w, win, plan, paper)
    }

    func testEachComesFromItsSideAndAChangeOfMindJumpsNowhere() async throws {
        let (_, w, win, _, _) = try await window(); let rooms = w.rooms; func x(_ r: Room) -> Double { Double(rooms.stage(r)?.layer?.affineTransform().tx ?? 0) }
        rooms.go(.research, now: true); rooms.go(.explore, now: true); rooms.go(.write, now: true); XCTAssertEqual(rooms.seen(.write), 1); XCTAssertTrue(rooms.stage(.research)!.isHidden)
        for turn in [0.25, 0.5, 0.75] { rooms.go(.research); let mid = NSPoint(x: 300, y: 300); XCTAssertNil(rooms.stage(.write)!.hitTest(mid), "What leaves takes no click"); if motionStill { return }
            var last = rooms.seen(.research); while rooms.seen(.research) < turn { rooms.advance(1.0 / 60); XCTAssertLessThan(abs(rooms.seen(.research) - last), 0.12); last = rooms.seen(.research); XCTAssertEqual(rooms.seen(.write) + rooms.seen(.research), 1, accuracy: 0.03); XCTAssertEqual(x(.write), -75 * (1 - rooms.seen(.write)), accuracy: 0.01); XCTAssertEqual(x(.research), 75 * (1 - rooms.seen(.research)), accuracy: 0.01) }
            rooms.go(.write); XCTAssertEqual(rooms.seen(.research), last, accuracy: 1e-9, "Turned round it begins where it is"); for _ in 0..<200 where !rooms.settled { rooms.advance(1.0 / 60) }; XCTAssertEqual(rooms.seen(.write), 1); XCTAssertTrue(rooms.stage(.research)!.isHidden); XCTAssertFalse(rooms.stage(.write)!.isHidden) }
        win.close()
    }
    /// The same numbers as on the tablet, at a third of the way, two thirds and near the end.
    func testTheMovementIsTheAgreedOne() { for dt in [1.0 / 60, 1.0 / 120, 1.0 / 90] { var p = Pull(0, .workspace); p.aim(1); var t = 0.0, seen: [Double] = []; for at in [0.1, 0.2, 0.35] { while t < at - 1e-9 { p.step(dt); t += dt }; seen.append(p.at) }; for (a, b) in zip(seen, [0.3660, 0.6797, 0.8930]) { XCTAssertEqual(a, b, accuracy: 0.03, "\(dt)") } } }
    func testResearchIsAskedKeptWrittenDownAndReopened() async throws {
        let (l, w, win, _, paper) = try await window(); w.go(.research); let m = w.rooms.research; XCTAssertEqual(m.openings, ["What does attention choose?", "How long does it last?", "Understanding attention"]); try await shot(win, "r1-research"); if #available(macOS 15, *) { XCTAssertTrue(win.toolbar!.items.filter { ["studio.folio.format", "studio.folio.insert"].contains($0.itemIdentifier.rawValue) }.allSatisfy(\.isHidden), "Nothing here sets text") }; m.look("how many items does working memory hold"); await until("the passages") { m.answer != nil }; let f = try XCTUnwrap(m.answer?.found.first); XCTAssertEqual(f.quote, "Working memory holds about four items."); XCTAssertEqual(f.document, paper)
        m.keep(f); m.mine[f.key] = "Four, not seven."; w.go(.write); w.go(.research); XCTAssertEqual(m.kept.count, 1, "It stays while one writes"); try await shot(win, "r2-research-kept"); m.look("what does recall do after sleep"); await until("the second answer") { m.answer?.found.first?.quote.contains("sleep") == true }; m.keep(m.answer!.found[0]); m.question = "changed since"; m.write(); await until("the note") { m.made != nil || m.problem != nil }; XCTAssertNil(m.problem); let made = try XCTUnwrap(m.made); let d: NoteDocument = try await l.call("open", ["id": .string(made.id)]); XCTAssertTrue(d.text.contains("Four, not seven.") && d.text.contains("about four items") && d.text.contains("after sleep"), "Both questions' passages are in it"); m.openMade(); await until("the note to open") { w.session?.id == made.id }; XCTAssertEqual(w.rooms.room, .write); win.close()
    }
    func testTheMapIsMovedByHandAndTheListSaysTheSame() async throws {
        let (_, w, win, plan, paper) = try await window(); w.go(.explore); let m = w.rooms.explore; await until("the map") { m.around != nil }; XCTAssertEqual(m.around?.docs.count, 3); XCTAssertEqual(m.ties(paper).map { m.said($0, paper) }, ["Linked from \u{201c}Understanding attention\u{201d}"]); try await shot(win, "r3-explore")
        m.begin(); m.spots[paper] = CGPoint(x: -300, y: 40); m.save(); m.chosen = paper; try await shot(win, "r4-explore-chosen"); m.load(); try? await Task.sleep(for: .milliseconds(300)); XCTAssertEqual(m.spots[paper], CGPoint(x: -300, y: 40), "Its place is kept"); m.arrange(); XCTAssertNotEqual(m.spots[paper], CGPoint(x: -300, y: 40)); m.back(); XCTAssertEqual(m.spots[paper], CGPoint(x: -300, y: 40)); m.arrange()
        w.go(.write); w.area.editor?.text.insertText(" More.", replacementRange: NSRange(location: 0, length: 0)); _ = await w.session?.flush(); w.go(.explore); m.time = true; m.past(); await until("the past") { m.versions.count >= 2 && m.here == plan }; m.at = 0; m.put(); try await shot(win, "r5-time"); win.close()
    }
}
