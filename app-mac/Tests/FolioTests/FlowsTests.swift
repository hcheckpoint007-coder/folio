import XCTest
@testable import Folio

/// The offline workflows in the Mac window, on the packaged library: a correction reviewed everywhere, taken back with Command-Z, and the ten workflows opened.
@MainActor final class FlowsTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "needs the packaged library")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-flows-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<200 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; XCTFail("Waited for \(what)") }
    private struct Made: Decodable { let id: String; let text: String }

    func testACorrectionIsReviewedKeptAndTakenBack() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open()
        let n: Made = try await l.call("create", ["kind": "DRAFT", "title": "Print job", "text": "Print 15 copies at \u{20B9}8 each\nRoom 15", "project": "Trip"])
        struct Lib: Decodable { let items: [NoteItem]; let conflicts: Int; let protected: [String] }; await l.reload(try await l.call("library"))
        let w = WorkspaceController(library: l), window = w.makeWindow(); window.orderBack(nil); w.open(n.id); await until("the note") { w.session?.id == n.id && w.area.activeEditor != nil }
        func words() -> String { w.area.activeEditor?.text.string ?? "" }
        func flow(_ name: String) async throws -> FlowModel { let m = try XCTUnwrap(w.startFlow(named: name)); await until(name) { m.sheet != nil && !m.working }; XCTAssertNil(m.problem); return m }
        func press(_ m: FlowModel, _ start: String) async throws { let r = try XCTUnwrap(m.sheet?.rows.first { $0.kind == "button" && $0.label!.hasPrefix(start) }, "\(start) in \(m.sheet!.rows.compactMap(\.label))"); m.press(r.flow!, r.set ?? [:]); await until(start) { !m.working }; XCTAssertNil(m.problem) }
        _ = try await flow("total"); await until("the total") { words().contains("15 \u{D7} \u{20B9}8 = \u{20B9}120") }; w.dismissSheet()
        let m = try await flow("correct"); try await press(m, "15  \u{B7}  \u{201C}Print 15 copies"); m.input["to"] = "12"; try await press(m, "Change the Plan")
        let said = m.sheet!.rows.compactMap { $0.text }; XCTAssertTrue(said.contains("1 linked use \u{B7} Review changes"), "\(said)"); XCTAssertTrue(said.contains { $0.contains("\u{20B9}120 \u{2192} \u{20B9}96, \u{20B9}24 less") }, "\(said)")
        try await press(m, "Keep Selected"); await until("\u{20B9}96") { words().contains("Print 12 copies") && words().contains("12 \u{D7} \u{20B9}8 = \u{20B9}96") }; XCTAssertTrue(words().contains("Room 15")); w.dismissSheet()
        App.shared.undo.undo(); await until("Command-Z") { words().contains("Print 15 copies") && words().contains("\u{20B9}120") }
        for name in WorkspaceController.flows.map(\.1) where !["", "total", "cards", "teach"].contains(name) { let f = try await flow(name); XCTAssertFalse(f.sheet!.rows.isEmpty, name); w.dismissSheet() }
        window.close()
    }
}
