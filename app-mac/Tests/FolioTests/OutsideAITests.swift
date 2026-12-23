import XCTest
@testable import Folio

/// Permission to contact AI services. Uses the test's own preferences: no library is opened, no keychain is read and nothing is sent.
@MainActor final class OutsideAITests: XCTestCase {
    private let keys = ["outsideAI", "outsideAIInWords"]
    private var before: [String: Any] = [:]
    override func setUp() async throws { for k in keys { before[k] = Preferences.store.object(forKey: k); Preferences.store.removeObject(forKey: k) } }
    override func tearDown() async throws { for k in keys { if let v = before[k] { Preferences.store.set(v, forKey: k) } else { Preferences.store.removeObject(forKey: k) } } }

    func testAYesLeftByAnEarlierVersionIsAskedAgain() {
        Preferences.store.set(true, forKey: "outsideAI")
        XCTAssertFalse(OutsideAI.allowed, "not even before the library has opened")
        OutsideAI.decide(); XCTAssertFalse(OutsideAI.allowed)
        XCTAssertEqual(Preferences.store.object(forKey: "outsideAI") as? Bool, false)
    }
    func testWithoutAnAnswerItIsOff() { XCTAssertFalse(OutsideAI.allowed); OutsideAI.decide(); XCTAssertFalse(OutsideAI.allowed) }
    func testAnAnswerInWordsIsKeptOnLaterLaunches() async {
        let l = Library(profile: FileManager.default.temporaryDirectory.appending(path: "folio-outside-\(UUID().uuidString)"))
        OutsideAI.decide()
        await OutsideAI.set(true, l); OutsideAI.decide(); XCTAssertTrue(OutsideAI.allowed); OutsideAI.decide(); XCTAssertTrue(OutsideAI.allowed)
        await OutsideAI.set(false, l); OutsideAI.decide(); XCTAssertFalse(OutsideAI.allowed)
    }
    func testAnEarlierNoStaysNo() { Preferences.store.set(false, forKey: "outsideAI"); OutsideAI.decide(); XCTAssertFalse(OutsideAI.allowed) }
}
