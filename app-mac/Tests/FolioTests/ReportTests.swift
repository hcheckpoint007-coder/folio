import XCTest
@testable import Folio

final class ReportTests: XCTestCase {
    func testAReportHoldsOnlyWhatItsWindowNames() {
        let b = Reports.body("  the words \n", .false, model: "Some Model", id: "n")
        XCTAssertEqual(Set(b.keys), ["kind", "id", "reason", "text", "model", "folio"]); XCTAssertEqual(b["text"], "the words"); XCTAssertEqual(b["reason"], "false")
        XCTAssertEqual(Reports.body(String(repeating: "x", count: 50_000), .other, model: "m", id: "n")["text"]?.count, Reports.most)
    }

    func testOnlyAConfirmationWithANumberIsAReceipt() {
        XCTAssertEqual(Reports.read(200, Data(#"{"received":true,"number":"R-1234"}"#.utf8)), .received("R-1234"))
        for s in ["", "OK", "<html>signed in</html>", "{}", #"{"received":true}"#, #"{"received":false,"number":"R-1234"}"#, #"{"received":true,"number":"<b>"}"#] { XCTAssertEqual(Reports.read(200, Data(s.utf8)), .refused, s) }
        XCTAssertEqual(Reports.read(500, Data(#"{"received":true,"number":"R-1234"}"#.utf8)), .refused)
    }

    func testOnlyAnHttpsAddressCountsAndThisBuildHasNone() {
        for s in ["", "http://example.test/report", "not an address", "https://"] { XCTAssertNil(Reports.usable(s), s) }
        XCTAssertNotNil(Reports.usable("https://example.test/report")); XCTAssertNil(Reports.address); XCTAssertTrue(Reports.mayGenerate)
    }
}
