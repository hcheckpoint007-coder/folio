import XCTest
@testable import Folio

/// Handwriting search on the Mac, through the real library process and window. Needs FOLIO_LIBRARY_HOME.
@MainActor final class InkReadingTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-ink-\(UUID().uuidString)", directoryHint: .isDirectory)
        for k in ["lastNote", "lastScope", "windowFrame", "view demo-retrieval"] { Preferences.store.removeObject(forKey: k) }
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func wait(_ what: String, _ ready: () -> Bool) async { for _ in 0..<200 { if ready() { return }; try? await Task.sleep(for: .milliseconds(50)) }; XCTFail("Not reached: \(what)") }

    func testInkReadHereIsFoundAndOpensWithThatInkMarked() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        let _: Nothing? = try await l.call("demo"); await l.reload(try await l.call("library"))
        XCTAssertFalse(InkReader.enabled, "off until the person turns it on")
        let before = try await l.session("demo-retrieval").document.token
        struct Busy: Error {}
        let failed = await InkReader.step(l, health: RecognitionHealth()) { _ in throw Busy() }; XCTAssertEqual(failed, 0)
        struct Count: Decodable { let count: Int }
        let nothing: Count = try await l.call("inkCount"); XCTAssertEqual(nothing.count, 0, "a failed read is not a reading")
        var pictures = 0, rounds = 0
        while await InkReader.step(l, health: RecognitionHealth(), read: { image in pictures += NSImage(data: image) == nil ? 0 : 1; return "lemur forest" }) > 0 { rounds += 1; XCTAssertLessThan(rounds, 40) }
        XCTAssertGreaterThan(pictures, 0, "the demo graph was given as pictures")
        let off: SearchHits = try await l.call("search", ["q": "lemur"]); XCTAssertTrue(off.hits.isEmpty)
        let on: SearchHits = try await l.call("search", ["q": "lemur", "ink": .string(InkReader.recognizer)])
        let hit = try XCTUnwrap(on.hits.first { $0.id == "demo-retrieval" })
        XCTAssertTrue(hit.shownSnippet.hasPrefix("Handwriting read by this Mac: "))
        let to = try XCTUnwrap(hit.destination), ink = Set(try XCTUnwrap(to.strokes)); XCTAssertTrue(ink.contains(try XCTUnwrap(to.stroke)))

        let w = WorkspaceController(library: l); let window = w.makeWindow(); window.setContentSize(NSSize(width: 1280, height: 800)); window.orderBack(nil)
        w.select([hit.id], at: to)
        await wait("the note with its ink marked") { w.area.session?.id == hit.id && w.area.ink?.canvas.accent == ink }
        window.close()
        let after = try await l.session("demo-retrieval").document.token; XCTAssertEqual(before, after, "reading makes no revision")
        _ = await l.close()
    }
}
