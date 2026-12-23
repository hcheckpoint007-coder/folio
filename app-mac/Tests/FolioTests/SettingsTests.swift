import AppKit
import SwiftUI
import XCTest
@testable import Folio

/// Settings, AI. The keychain and the services are stood in for: no library process, no keychain and no network.
@MainActor final class SettingsTests: XCTestCase {
    @MainActor private final class Seen { var asked: [Provider] = [], looked = 0 }
    private let keys = ["provider"] + Provider.allCases.map { "model " + $0.rawValue }
    private var before: [String: Any] = [:]
    override func setUp() async throws { for k in keys { before[k] = Preferences.store.object(forKey: k) } }
    override func tearDown() async throws { for k in keys { if let v = before[k] { Preferences.store.set(v, forKey: k) } else { Preferences.store.removeObject(forKey: k) } } }

    func testOpeningAiSettingsAsksNoOneAndKeepsTheChosenModel() async throws {
        for p in [Provider.ollama, .plan, .router] {
            Preferences.store.set(p.rawValue, forKey: "provider"); p.model = "chosen-before"
            let seen = Seen()
            let l = Library(profile: FileManager.default.temporaryDirectory.appending(path: "folio-settings-\(UUID().uuidString)"))
            let pane = AssistantPane(library: l, has: { _ in MainActor.assumeIsolated { seen.looked += 1 }; return true }, ask: { seen.asked.append($0); return [(id: "another", name: "Another")] })
            let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 540, height: 640), styleMask: [.titled], backing: .buffered, defer: false); window.isReleasedWhenClosed = false
            window.contentView = NSHostingView(rootView: pane); window.orderBack(nil)
            for _ in 0..<40 { if seen.looked > 0 { break }; try await Task.sleep(for: .milliseconds(50)) }
            try await Task.sleep(for: .milliseconds(300))
            if p.cloud { XCTAssertGreaterThan(seen.looked, 0, "the pane did open for \(p)") }
            XCTAssertEqual(seen.asked, [], "\(p)"); XCTAssertEqual(p.model, "chosen-before")
            window.close()
        }
    }

    func testTheLimitsSayThatAnUnknownPriceIsNotCounted() { XCTAssertTrue(AssistantPanel.uncounted.contains("unknown price are not counted")) }

    func testAListComesOnlyWhenAskedForAndGoesWithTheService() async {
        let seen = Seen(), lists = ModelLists { seen.asked.append($0); return [(id: "one", name: "One")] }
        lists.forget(); XCTAssertEqual(seen.asked, []); XCTAssertNil(lists.found)
        await lists.load(.router); XCTAssertEqual(seen.asked, [.router]); XCTAssertEqual(lists.found?.map(\.id), ["one"]); XCTAssertFalse(lists.loading)
        lists.forget(); XCTAssertEqual(seen.asked, [.router]); XCTAssertNil(lists.found)
    }
}
