import XCTest
@testable import Folio

/// Lines confirmed on the tablet are worked out here, tried, followed to their source and followed back, and nothing is written.
@MainActor final class SumsTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the packaged library")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-sums-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for k in ["sidebarWidth", "listWidth", "inspectorWidth", "windowFrame"] { Preferences.store.removeObject(forKey: k) }
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<200 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("Waited for \(what)") }
    private func shot(_ w: NSWindow, _ name: String) async throws {
        guard let to = ProcessInfo.processInfo.environment["FOLIO_SHOTS"] else { return }
        for _ in 0..<12 { try? await Task.sleep(for: .milliseconds(60)) }
        let v = w.contentView!.superview ?? w.contentView!; let rep = try XCTUnwrap(v.bitmapImageRepForCachingDisplay(in: v.bounds)); v.cacheDisplay(in: v.bounds, to: rep)
        try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: to).appending(path: "\(name).png"))
    }

    func testAConfirmedLineIsWorkedOutTriedPutBackAndFollowedBack() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready); await l.reload(try await l.call("season")); await l.reload(try await l.call("study"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: .aqua)
        w.open("season-notes"); await until("the note") { w.inspector.session?.id == "season-notes" }; w.showInspector(.evidence); let m = w.inspector.evidence.sums
        func line(_ t: String) -> SumsReport.Line? { m.report?.lines.first { $0.title == t } }
        await until("the result") { line("need")?.result == "22.5 kg" }; XCTAssertEqual(line("daily")?.cite, "Sample G 2026"); try await shot(window, "s1-sums")
        struct Head: Decodable { let items: [Item]; struct Item: Decodable { let id, token: String? } }
        let before = l.items.map { "\($0)" }
        m.suppose(try XCTUnwrap(line("days")), "120"); await until("the trial") { line("need")?.tried == "30 kg" }; XCTAssertEqual(line("need")?.result, "22.5 kg"); try await shot(window, "s2-tried")
        m.restore(); await until("the page again") { line("need")?.moved == false }; XCTAssertEqual(l.items.map { "\($0)" }, before)
        m.tell(line: try XCTUnwrap(line("need")).id); await until("the story") { m.past?.moments.first?.turn == "confirmed" }; m.close(); XCTAssertNil(m.past)
        // The story of a sentence in a draft, from the menu command. Nothing read for the last note stays.
        w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" && w.area.activeEditor != nil }; await until("no sums here") { m.report?.lines.isEmpty == true }
        let e = try XCTUnwrap(w.area.activeEditor); let at = (e.text.string as NSString).range(of: "week").location; XCTAssertNotEqual(at, NSNotFound); e.text.setSelectedRange(NSRange(location: at, length: 0)); w.showSentenceHistory(nil)
        await until("its story") { m.past?.moments.contains { $0.turn == "written" } == true }; try await shot(window, "s3-sentence"); window.close()
    }
}
