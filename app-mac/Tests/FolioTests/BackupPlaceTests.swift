import XCTest
@testable import Folio

final class BackupPlaceTests: XCTestCase {
    private func plan(_ json: String) throws -> PlacePlan { try JSONDecoder().decode(PlacePlan.self, from: Data(json.utf8)) }
    func testThePreviewNamesScopePrivateContentRetentionAndSpace() throws {
        let full = try plan(#"{"bytes":5000000,"files":3,"keeps":7,"removes":["a","b"],"documents":12,"private":1,"free":1000}"#).preview
        for part in ["12 documents", "newest 7", "1 private document,", "not encrypted", "2 older copies", "may not be enough space"] { XCTAssertTrue(full.contains(part), "\(part): \(full)") }
        let small = try plan(#"{"bytes":10,"files":1,"keeps":7,"removes":[],"documents":1,"private":0,"free":100000}"#).preview
        XCTAssertTrue(small.contains("1 document,")); XCTAssertTrue(small.contains("not encrypted"))
        for part in ["private", "older cop", "enough space"] { XCTAssertFalse(small.contains(part), part) }
    }
}
