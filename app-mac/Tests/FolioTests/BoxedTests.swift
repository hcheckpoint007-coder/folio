import XCTest
@testable import Folio

/// Files on their way in and out of a sandboxed Folio. The sandbox itself is checked with scripts/mac.sh --sandboxed.
final class BoxedTests: XCTestCase {
    private var place: URL!
    private struct Stop: Error {}
    override func setUpWithError() throws { place = FileManager.default.temporaryDirectory.appending(path: "boxed-\(UUID().uuidString)", directoryHint: .isDirectory); try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true); Boxed.on = true }
    override func tearDownWithError() throws { Boxed.on = false; try FileManager.default.removeItem(at: place) }
    private func carried() throws -> Int { try FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path).filter { $0.hasPrefix("folio-carry-") }.count }

    func testAChosenFileIsReadAsACopyWithItsNameAndNothingIsLeftBehind() async throws {
        let file = place.appending(path: "A paper.md"); try Data("words".utf8).write(to: file); let before = try carried()
        let seen = try await Boxed.lend(file) { c in XCTAssertNotEqual(c.path, file.path); XCTAssertEqual(c.lastPathComponent, "A paper.md"); return try String(contentsOf: c, encoding: .utf8) }
        XCTAssertEqual(seen, "words"); XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        do { _ = try await Boxed.lend(file) { _ in throw Stop() } as Int; XCTFail() } catch is Stop {}
        XCTAssertEqual(try carried(), before)
    }

    func testAnExportArrivesWholeAndAFailureLeavesTheOldFile() async throws {
        let target = place.appending(path: "out.pdf"); let before = try carried()
        try await Boxed.fetch(target) { try Data("one".utf8).write(to: $0) }; XCTAssertEqual(try Data(contentsOf: target), Data("one".utf8))
        try await Boxed.fetch(target) { try Data("two".utf8).write(to: $0) }; XCTAssertEqual(try Data(contentsOf: target), Data("two".utf8))
        do { try await Boxed.fetch(target) { try Data("half".utf8).write(to: $0); throw Stop() }; XCTFail() } catch is Stop {}
        XCTAssertEqual(try Data(contentsOf: target), Data("two".utf8)); XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: place.path), ["out.pdf"]); XCTAssertEqual(try carried(), before)
    }

    func testOutsideTheSandboxEverythingStaysInPlace() async throws {
        Boxed.on = false; let file = place.appending(path: "a.md"); try Data().write(to: file)
        try await Boxed.lend(file) { XCTAssertEqual($0, file) }; try await Boxed.fetch(file) { XCTAssertEqual($0, file) }
    }
}
