import XCTest
@testable import Folio

/// The tablet link's status, its advertisement on the local network and the diagnostics a person can export.
@MainActor final class SyncTests: XCTestCase {
    private var suite: String!
    private var defaults: UserDefaults!
    override func setUp() { suite = "studio.folio.mac.preview.tests." + UUID().uuidString; defaults = UserDefaults(suiteName: suite) }
    override func tearDown() { defaults.removePersistentDomain(forName: suite) }

    private func status(_ json: String) throws -> SyncStatus { try JSONDecoder().decode(SyncStatus.self, from: Data(json.utf8)) }
    private let older = #"{"status":"Off. Nothing is shared.","paired":false,"listening":false,"addresses":["192.168.1.20"]}"#
    private let synced = #"{"status":"Tablet connected","paired":true,"listening":true,"addresses":["192.168.1.20"],"state":"SYNCED","label":"Synced with your tablet at 9:42","pending":0,"confirmed":1765000000000,"received":1765000100000,"conflicts":0,"watching":true,"paused":false,"port":48528,"upgradeBackup":"folio-before-12.db"}"#

    func testAnOlderLibraryProcessStillDecodesAndStaysOutOfTheToolbar() throws {
        let s = try status(older)
        XCTAssertEqual(s.link, .off); XCTAssertFalse(s.showsInToolbar); XCTAssertFalse(s.advertises); XCTAssertEqual(s.text, "Off. Nothing is shared.")
    }
    func testStatesPickTheirSymbolAndLabel() throws {
        let s = try status(synced)
        XCTAssertEqual(s.link, .synced); XCTAssertEqual(s.text, "Synced with your tablet at 9:42"); XCTAssertEqual(s.symbol, "checkmark.circle")
        XCTAssertTrue(s.showsInToolbar); XCTAssertTrue(s.advertises)
        var p = s; p.state = "PAUSED"; p.paused = true; p.listening = false; p.port = 0
        XCTAssertEqual(p.symbol, "pause.circle"); XCTAssertFalse(p.advertises); XCTAssertTrue(p.showsInToolbar)
        for (state, symbol) in [("SYNCING", "arrow.triangle.2.circlepath"), ("WAITING", "clock"), ("CONFLICT", "exclamationmark.triangle"), ("OFF", "circle.slash")] {
            var x = s; x.state = state; XCTAssertEqual(x.symbol, symbol)
            XCTAssertNotNil(NSImage(systemSymbolName: symbol, accessibilityDescription: nil), symbol)
        }
        // Paused but still reported as listening is not advertised either.
        var q = s; q.paused = true; XCTAssertFalse(q.advertises)
    }
    func testTheAdvertisedNameIsOpaqueAndNeverKept() {
        let n = Nearby(preferences: defaults)
        let name = n.name
        XCTAssertTrue(Nearby.isOpaque(name), name); XCTAssertEqual(n.name, name); XCTAssertNil(defaults.string(forKey: "nearbyName"))
        XCTAssertNotEqual(Nearby(preferences: defaults).name, name, "A new name each time, so it cannot be followed")
        for leak in [Host.current().localizedName ?? "", NSUserName(), NSFullUserName()] where !leak.isEmpty { XCTAssertFalse(name.localizedCaseInsensitiveContains(leak)) }
        // A name that is not of the opaque form, however it got there, is replaced.
        defaults.set("Priya's MacBook", forKey: "nearbyName"); XCTAssertTrue(Nearby.isOpaque(Nearby(preferences: defaults).name))
        XCTAssertEqual(Nearby.record, [3] + Array("v=1".utf8))
    }
    func testAdvertisingFollowsTheStatus() throws {
        let n = Nearby(preferences: defaults)
        var s = try status(synced); s.port = 49_999
        n.follow(s); XCTAssertEqual(n.advertised?.port, 49_999); XCTAssertEqual(n.advertised?.name, n.name)
        s.paused = true; n.follow(s); XCTAssertNil(n.advertised)
        s.paused = false; n.follow(s); XCTAssertNotNil(n.advertised)
        n.follow(nil); XCTAssertNil(n.advertised)
        n.stop()
    }
    func testDiagnosticsHoldOnlyCountsTimesAndVersions() throws {
        let data = SyncDiagnostics.report(try status(synced), now: Date(timeIntervalSince1970: 1_765_000_200))
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(Set(fields.keys), ["generated", "app", "macOS", "state", "paired", "listening", "paused", "tabletListening", "changesWaiting", "conflicts", "lastConfirmed", "lastReceived", "copyKeptBeforeUpgrade"])
        let text = String(decoding: data, as: UTF8.self)
        for secret in ["192.168", "48528", "folio-before", "Tablet connected", NSUserName()] { XCTAssertFalse(text.contains(secret), secret) }
        XCTAssertEqual(fields["changesWaiting"] as? Int, 0); XCTAssertEqual(fields["state"] as? String, "SYNCED")
    }

    func testSeveralDevicesDecodeWithTheirOwnBacklogs() throws {
        let json = #"{"status":"Paired. Waiting for the tablet.","paired":true,"listening":true,"addresses":[],"state":"WAITING","label":"1 change waiting for your devices","pending":1,"devices":[{"id":"first","name":"Galaxy Tab S10","since":0,"pending":0,"confirmed":1797590000000},{"id":"k3x9q2m7ab","name":"Pixel 9","since":1797590000000,"pending":1,"confirmed":0}]}"#
        let s = try JSONDecoder().decode(SyncStatus.self, from: Data(json.utf8))
        XCTAssertEqual(s.devices?.map(\.name), ["Galaxy Tab S10", "Pixel 9"])
        XCTAssertEqual(s.devices?.last?.pending, 1)
        XCTAssertEqual(s.link, .waiting)
        // An older helper sends no device list; the pane then shows none.
        let older = try JSONDecoder().decode(SyncStatus.self, from: Data(#"{"status":"Ready","paired":false,"listening":false,"addresses":[]}"#.utf8))
        XCTAssertNil(older.devices)
    }
}
