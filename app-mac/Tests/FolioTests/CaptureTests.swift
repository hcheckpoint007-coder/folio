import XCTest
@testable import Folio

@MainActor final class CaptureTests: XCTestCase {
    func testOnlyTextOrAWebLinkIsTakenFromThePasteboard() {
        let board = NSPasteboard(name: .init("folio-capture-test-\(UUID().uuidString)")); defer { board.releaseGlobally() }
        board.clearContents(); board.setString("A passage\nhttps://example.org/a", forType: .string)
        XCTAssertEqual(WorkspaceController.sharedText(board), "A passage\nhttps://example.org/a")
        board.clearContents(); board.writeObjects([URL(string: "https://example.org/b")! as NSURL])
        XCTAssertEqual(WorkspaceController.sharedText(board), "https://example.org/b")
        board.clearContents(); board.writeObjects([URL(fileURLWithPath: "/tmp/x.pdf") as NSURL])
        XCTAssertNil(WorkspaceController.sharedText(board), "a file is imported, never captured as its path")
        board.clearContents(); board.setString("  \n ", forType: .string)
        XCTAssertNil(WorkspaceController.sharedText(board))
    }
}
