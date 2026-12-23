import XCTest
@testable import Folio

/// Which library `--drive` may be used on. Folders of the test's own stand in for the everyday library.
final class DriveTests: XCTestCase {
    func testDriveIsRefusedOnTheEverydayLibraryHoweverItIsSpelled() throws {
        let files = FileManager.default, room = files.temporaryDirectory.appending(path: "folio-drive-\(UUID().uuidString)", directoryHint: .isDirectory)
        defer { try? files.removeItem(at: room) }
        let everyday = room.appending(path: "Everyday", directoryHint: .isDirectory), other = room.appending(path: "Other", directoryHint: .isDirectory), link = room.appending(path: "Link")
        for f in [everyday, other] { try files.createDirectory(at: f, withIntermediateDirectories: true) }
        try files.createSymbolicLink(at: link, withDestinationURL: everyday)
        func driven(_ profile: URL?) -> URL? { App.driven(by: ["Folio", "--drive", "/tmp/steps"], profile: profile, everyday: everyday) }

        XCTAssertEqual(driven(other)?.lastPathComponent, "steps", "a separate library may be driven")
        XCTAssertNil(driven(nil))
        XCTAssertNil(driven(everyday)); XCTAssertNil(driven(URL(fileURLWithPath: everyday.path)))
        XCTAssertNil(driven(other.appending(path: "../Everyday"))); XCTAssertNil(driven(link))
        let shouted = room.appending(path: "EVERYDAY", directoryHint: .isDirectory)
        if files.fileExists(atPath: shouted.path) { XCTAssertNil(driven(shouted), "the same folder on a disk that ignores case") }
    }
}
