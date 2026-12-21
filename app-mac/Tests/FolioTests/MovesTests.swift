import XCTest
@testable import Folio

/// Both apps move by the same numbers. They are written down once for the tablet, in the shared core, and once here.
final class MovesTests: XCTestCase {
    func testTheRolesAreTheTabletsRoles() throws {
        let source = URL(filePath: #filePath).deletingLastPathComponent().appending(path: "../../../core/src/main/kotlin/folio/motion/Spring.kt").standardizedFileURL
        let text = try String(contentsOf: source, encoding: .utf8); var found = 0
        for m in text.matches(of: #/([A-Z]+)\((\d*\.\d+|\d+(?:\.\d+)?), *(\d+(?:\.\d+)?)\)/#) {
            guard let role = Role(rawValue: m.1.lowercased()) else { continue }
            found += 1; XCTAssertEqual(role.pull, Double(m.2.hasPrefix(".") ? "0" + m.2 : String(m.2))!, accuracy: 1e-9, "\(m.1)"); XCTAssertEqual(role.drag, Double(m.3)!, accuracy: 1e-9, "\(m.1)")
        }
        XCTAssertEqual(found, Role.allCases.count, "Every role is in both apps")
    }
    /// Held against the numbers of the specification, after 100, 200 and 350 ms, and halfway between two steps.
    func testItIsAtTheAgreedPlaceAtTheAgreedTime() {
        for (role, want) in [(Role.panel, [0.5755, 0.9160, 1.0026]), (.toolbar, [0.6305, 0.9943, 1.0199]), (.workspace, [0.3660, 0.6797, 0.8930])] {
            let r = Reference(pull: role.pull, drag: role.drag)
            for (i, n) in [6, 12, 21].enumerated() { XCTAssertEqual(r.state(at: (Double(n) + 1e-9) / 60).place, want[i], accuracy: 0.0001, "\(role) \(n)") }
            let a = r.state(at: 6.000001 / 60).place, b = r.state(at: 7.000001 / 60).place; XCTAssertEqual(r.state(at: 6.5 / 60).place, (a + b) / 2, accuracy: 1e-5); XCTAssertTrue(r.state(at: 2).done)
        }
    }
    /// The palette is written down once, in the shared core. The Mac's table has to be the same one.
    @MainActor func testTheColoursAreTheTabletsColours() throws {
        let source = URL(filePath: #filePath).deletingLastPathComponent().appending(path: "../../../core/src/main/kotlin/folio/design/Tokens.kt").standardizedFileURL
        let text = try String(contentsOf: source, encoding: .utf8)
        let mine: [String: NSColor] = ["WORKSPACE": .folioWorkspace, "PAPER": .folioPaper, "RAISED": .folioRaised, "INSET": .folioInset, "TEXT": .folioText, "SECONDARY": .folioSecondary, "ACTION": .folioAction, "ON_ACTION": .folioOnAction, "SELECTION": .folioSelection, "RULE": .folioRule, "BOUNDARY": .folioBoundary, "FOCUS": .folioFocus, "SUCCESS": .folioSuccess, "WARNING": .folioWarning, "DANGER": .folioDanger, "PLUM": .folioPlum]
        var found = 0
        for m in text.matches(of: #/([A-Z_]+)\(0x([0-9A-F]{6}), 0x([0-9A-F]{6})\)/#) {
            let name = String(m.1); let colour = try XCTUnwrap(mine[name], name); found += 1
            for (look, hex) in [(NSAppearance.Name.aqua, m.2), (.darkAqua, m.3)] {
                var got = ""; NSAppearance(named: look)!.performAsCurrentDrawingAppearance { let c = colour.usingColorSpace(.sRGB)!; got = String(format: "%02X%02X%02X", Int(round(c.redComponent * 255)), Int(round(c.greenComponent * 255)), Int(round(c.blueComponent * 255))) }
                XCTAssertEqual(got, String(hex), "\(name) \(look.rawValue)")
            }
        }
        XCTAssertEqual(found, mine.count, "Every colour is in both apps")
    }
}
