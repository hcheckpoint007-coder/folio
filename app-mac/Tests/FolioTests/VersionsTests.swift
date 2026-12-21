import XCTest
@testable import Folio

final class VersionsTests: XCTestCase {
    func testVersionLinksStayHiddenAndTheHelperReplyDecodes() throws {
        XCTAssertEqual(Tag.shown(["field", "folio-version:abc", "ocr-page-2"]), ["field"])
        let json = #"{"versions":[{"id":"r","title":"Revised","kind":"SAME_WORK","kindTitle":"Another version of the same work","reason":"Same DOI 10.5555/x","differences":[{"field":"Year","here":"2024","there":"2025"}]}],"passages":[{"id":"e","quote":"q","label":"2","citedIn":[{"id":"d","title":"Draft"}]}]}"#
        let v = try JSONDecoder().decode(PaperVersions.self, from: Data(json.utf8))
        XCTAssertEqual(v.versions.single?.differences.first?.there, "2025"); XCTAssertEqual(v.passages.first?.citedIn.first?.title, "Draft")
    }
}
private extension Array { var single: Element? { count == 1 ? first : nil } }
