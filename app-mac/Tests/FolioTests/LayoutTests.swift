import XCTest
@testable import Folio

/// The real workspace window, offscreen, at the sizes the brief names. Needs FOLIO_LIBRARY_HOME.
@MainActor final class LayoutTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-layout-\(UUID().uuidString)", directoryHint: .isDirectory)
        for key in ["sidebarWidth", "listWidth", "inspectorWidth", "windowFrame"] { Preferences.store.removeObject(forKey: key) }
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }

    struct Columns: CustomStringConvertible { var widths: [CGFloat]; var collapsed: [Bool]
        var page: CGFloat { widths[2] }
        var description: String { zip(["sidebar", "list", "page", "inspector"], zip(widths, collapsed)).map { "\($0)=\($1.1 ? "hidden" : "\(Int($1.0))")" }.joined(separator: " ") } }

    private func columns(_ w: WorkspaceController) -> Columns {
        w.view.window?.contentView?.layoutSubtreeIfNeeded()
        return Columns(widths: w.splitViewItems.map { $0.isCollapsed ? 0 : $0.viewController.view.frame.width }, collapsed: w.splitViewItems.map(\.isCollapsed))
    }
    private func settle() async { for _ in 0..<6 { try? await Task.sleep(for: .milliseconds(60)) } }

    func testEverySizeLeavesAUsablePageAndStepsColumnsAsideInOrder() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        _ = try await l.call("demo") as Nothing?
        var report: [String] = []
        for (width, height) in [(1024.0, 700.0), (1280, 800), (1440, 900)] {
            let w = WorkspaceController(library: l); let window = w.makeWindow()
            window.setContentSize(NSSize(width: width, height: height)); window.orderBack(nil); await settle()
            w.windowDidResize(Notification(name: NSWindow.didResizeNotification, object: window)); await settle()
            let closed = columns(w)
            w.showInspector(.info); await settle()
            let open = columns(w)
            // The paper beside the draft: both halves stay readable, side columns step aside instead.
            w.toggleInspector(nil); await settle()
            w.area.show(try await l.session("demo-attention")); w.area.showBeside(try await l.session("demo-paper"), at: nil); await settle()
            let both = columns(w)
            let halves = [w.area.editor?.view.frame.width ?? 0, (w.area.besidePages?.view ?? w.area.besideInk?.view ?? w.area.besideEditor?.view)?.frame.width ?? 0]
            report.append("\(Int(width))x\(Int(height)) inspector closed: \(closed) | inspector opened: \(open) | beside: \(both) halves=\(halves.map { Int($0) })")
            for half in halves { XCTAssertGreaterThanOrEqual(half, 380, "\(Int(width)): each of two pages side by side") }
            if both.collapsed[1] { XCTAssertTrue(both.collapsed[0], "\(Int(width)): the sidebar steps aside before the notes list") }
            w.area.closeBeside(); await settle()
            let after = columns(w)
            XCTAssertEqual(after.collapsed, closed.collapsed, "\(Int(width)): closing the second page brings the columns back")
            XCTAssertGreaterThanOrEqual(closed.page, 400, "\(Int(width)): page with the inspector closed")
            XCTAssertGreaterThanOrEqual(open.page, 400, "\(Int(width)): page with the inspector open")
            XCTAssertFalse(open.collapsed[3], "\(Int(width)): the inspector the person opened stays")
            if !closed.collapsed[0] { XCTAssertTrue((190...300).contains(closed.widths[0]), "\(Int(width)): sidebar \(closed.widths[0])") }
            if !closed.collapsed[1] { XCTAssertTrue((240...420).contains(closed.widths[1]), "\(Int(width)): list \(closed.widths[1])") }
            window.close()
        }
        print("LAYOUT\n" + report.joined(separator: "\n"))
        _ = await l.close()
    }

    /// Some versions of macOS widen the window while a column opens. That resize must not close the column again.
    func testAColumnThatWidensTheWindowWhileItOpensStays() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        let w = WorkspaceController(library: l), window = w.makeWindow()
        window.setContentSize(NSSize(width: 1024, height: 700)); window.orderBack(nil); await settle()
        XCTAssertFalse(w.splitViewItems[0].isCollapsed); XCTAssertFalse(w.splitViewItems[1].isCollapsed)
        var widened = 0
        let watch = w.splitViewItems[3].observe(\.isCollapsed, options: [.new]) { _, change in
            guard change.newValue == false else { return }
            MainActor.assumeIsolated { if widened == 0 { widened += 1; window.setContentSize(NSSize(width: 1120, height: 700)) } }
        }
        w.showInspector(.info); await settle()
        watch.invalidate()
        XCTAssertEqual(widened, 1, "the window was widened while the inspector opened")
        XCTAssertFalse(w.splitViewItems[3].isCollapsed, "the inspector stays: \(columns(w))")
        XCTAssertGreaterThanOrEqual(columns(w).page, 400)
        window.close(); _ = await l.close()
    }
}
