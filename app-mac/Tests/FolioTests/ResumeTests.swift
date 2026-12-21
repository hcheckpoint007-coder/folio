import XCTest
@testable import Folio

/// F5: leaving a project and coming back, in the real workspace window, offscreen. Needs FOLIO_LIBRARY_HOME.
@MainActor final class ResumeTests: XCTestCase {
    private var folder: URL!
    private let projects = ["Writing", "AI Research", "Cognitive Science"]
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-resume-\(UUID().uuidString)", directoryHint: .isDirectory); forget()
    }
    override func tearDown() async throws { forget(); if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func forget() { for p in projects { Preferences.store.removeObject(forKey: "resume." + p.lowercased()) }; for k in ["lastNote", "lastScope", "windowFrame", "view demo-attention", "view demo-paper"] { Preferences.store.removeObject(forKey: k) } }
    private func wait(_ what: String, _ ready: () -> Bool) async { for _ in 0..<120 { if ready() { return }; try? await Task.sleep(for: .milliseconds(50)) }; XCTFail("Not reached: \(what)") }

    func testAProjectComesBackWithBothPanesZoomAndCaretAndNothingIsWrittenToTheNotes() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        let _: Nothing? = try await l.call("demo"); await l.reload(try await l.call("library"))
        func window() -> WorkspaceController { let w = WorkspaceController(library: l); let win = w.makeWindow(); win.setContentSize(NSSize(width: 1440, height: 900)); win.orderBack(nil); return w }
        let before = try await l.session("demo-attention").document.token
        let w = window()
        w.show(.project("Writing")); await wait("the draft") { w.area.session?.id == "demo-attention" && w.area.editor != nil }
        w.openBeside(id: "demo-paper"); await wait("the paper beside it") { w.area.besidePages?.paper.document != nil }
        try await Task.sleep(for: .milliseconds(200))
        w.area.besidePages!.resume(page: 0, zoom: 1.7); w.area.editor!.reveal(25)
        await wait("the zoom") { abs((w.area.besidePages?.chosenZoom ?? 0) - 1.7) < 0.01 }

        w.show(.project("AI Research")); await wait("another project") { w.area.session?.id == "demo-questions" }
        let kept = try XCTUnwrap(ResumePlace.last(in: "Writing"))
        XCTAssertEqual(kept.main.note, "demo-attention"); XCTAssertEqual(kept.main.caret, 25); XCTAssertEqual(kept.beside?.note, "demo-paper")

        func check(_ w: WorkspaceController, _ when: String) async {
            w.resume("Writing", kept)
            await wait("\(when): both panes") { w.area.session?.id == "demo-attention" && w.area.beside?.id == "demo-paper" && w.area.besidePages?.paper.document != nil }
            await wait("\(when): zoom") { abs((w.area.besidePages?.chosenZoom ?? 0) - 1.7) < 0.01 }
            XCTAssertEqual(w.area.editor?.text.selectedRange().location, 25, when); XCTAssertEqual(w.scope, .project("Writing"), when)
        }
        await check(w, "same window")
        w.view.window?.close()
        let again = window(); await check(again, "a new window, as after a restart"); again.view.window?.close()
        let after = try await l.session("demo-attention").document.token
        XCTAssertEqual(before, after, "resuming makes no revision")
        _ = await l.close()
    }

    func testACaretStaysInsideChangedTextAndOutsideALetter() {
        XCTAssertEqual(ResumePlace.caret(1, in: "తెలుగు"), 0); XCTAssertEqual(ResumePlace.caret(2, in: "తెలుగు"), 2)
        XCTAssertEqual(ResumePlace.caret(40, in: "short"), 5); XCTAssertEqual(ResumePlace.caret(3, in: ""), 0)
    }
}
