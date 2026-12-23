import XCTest
@testable import Folio

/// A library process that never answers. A small script stands in for it, so nothing has to be built.
@MainActor final class LateLibraryTests: XCTestCase {
    private var folder: URL!, before: String?
    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-late-\(UUID().uuidString)", directoryHint: .isDirectory)
        let bin = folder.appending(path: "home/runtime/bin"), java = bin.appending(path: "java")
        try FileManager.default.createDirectory(at: bin, withIntermediateDirectories: true)
        try Data("#!/bin/sh\nexec /bin/sleep 600\n".utf8).write(to: java); try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: java.path)
        before = ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"]; setenv("FOLIO_LIBRARY_HOME", folder.appending(path: "home").path, 1)
    }
    override func tearDown() async throws {
        if let before { setenv("FOLIO_LIBRARY_HOME", before, 1) } else { unsetenv("FOLIO_LIBRARY_HOME") }
        if let folder { try? FileManager.default.removeItem(at: folder) }
    }

    func testAProcessThatNeverAnswersIsGoneBeforeTheNextTry() async throws {
        let l = Library(profile: folder.appending(path: "library")); l.patience = 0.5
        for _ in 1...2 {
            let opening = Task { await l.open() }
            for _ in 0..<10_000 where l.helper == nil { await Task.yield() }
            let pid = try XCTUnwrap(l.helper).processIdentifier; defer { Darwin.kill(pid, SIGKILL) }
            await opening.value
            guard case .failed(let e) = l.state else { return XCTFail("It opened") }; XCTAssertEqual(e.code, "timeout")
            XCTAssertNil(l.helper); XCTAssertEqual(Darwin.kill(pid, 0), -1, "still running")
        }
    }
}
