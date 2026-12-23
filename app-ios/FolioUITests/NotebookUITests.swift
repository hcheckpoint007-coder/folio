import XCTest

/// A person on iPhone or iPad: writes on a new note, types a draft, leaves the app, comes back, finds both, deletes and restores.
final class NotebookUITests: XCTestCase {
    private let run = UUID().uuidString
    private func launch() -> XCUIApplication { let app = XCUIApplication(); app.launchArguments = ["-uitest-fresh"]; app.launchEnvironment["FOLIO_RUN"] = run; app.launch(); return app }
    private func row(_ app: XCUIApplication, _ title: String) -> XCUIElement { app.descendants(matching: .any)["note-" + title].firstMatch }
    /// To the list: always there on iPad; behind the first navigation button on iPhone.
    private func toList(_ app: XCUIApplication) { if !app.buttons["new"].firstMatch.isHittable { app.navigationBars.buttons.element(boundBy: 0).tap() }
        XCTAssertTrue(app.buttons["new"].firstMatch.waitForExistence(timeout: 5)) }
    private func delete(_ app: XCUIApplication, _ title: String) { row(app, title).press(forDuration: 1.2)
        XCTAssertTrue(app.buttons["Delete"].waitForExistence(timeout: 5)); app.buttons["Delete"].tap() }

    func testWriteTypeLeaveReturnAndFind() throws {
        var app = launch()
        app.buttons["new"].tap(); app.buttons["New note"].tap()
        let canvas = app.descendants(matching: .any)["canvas"].firstMatch
        XCTAssertTrue(canvas.waitForExistence(timeout: 10))
        let from = canvas.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.2)), to = canvas.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.25))
        from.press(forDuration: 0.05, thenDragTo: to)
        let title = app.textFields["title"]; title.tap(); title.typeText(" feeder")
        // Left at once, before the usual moment has passed: leaving the app writes what is waiting.
        XCUIDevice.shared.press(.home); sleep(1); app.terminate(); app = launch()
        XCTAssertTrue(row(app, "Untitled note feeder").waitForExistence(timeout: 10), "the note and its whole title are in the library after leaving")
        XCTAssertTrue(app.staticTexts["1 page · 1 strokes"].exists, "its stroke was kept")
        app.buttons["new"].tap(); app.buttons["New draft"].tap()
        let draft = app.textViews["draft"]; XCTAssertTrue(draft.waitForExistence(timeout: 5)); draft.tap(); draft.typeText("Three visits a minute")
        XCUIDevice.shared.press(.home); sleep(1); app.terminate(); app = launch()
        let search = app.searchFields.firstMatch; XCTAssertTrue(search.waitForExistence(timeout: 5)); search.tap(); search.typeText("visits")
        XCTAssertTrue(row(app, "Untitled draft").waitForExistence(timeout: 5)); XCTAssertFalse(row(app, "Untitled note feeder").exists)
    }

    func testDeleteRestoreAndDeletedWhileOpen() throws {
        let app = launch()
        app.buttons["new"].tap(); app.buttons["New draft"].tap()
        let draft = app.textViews["draft"]; XCTAssertTrue(draft.waitForExistence(timeout: 5)); draft.tap(); draft.typeText("Milk")
        // Deleted while it is open and just typed in, it stays deleted.
        toList(app); delete(app, "Untitled draft"); sleep(2)
        XCTAssertFalse(row(app, "Untitled draft").exists, "it does not come back")
        XCTAssertTrue(app.staticTexts["Recently Deleted"].exists)
        app.buttons["Restore"].firstMatch.tap(); XCTAssertTrue(row(app, "Untitled draft").waitForExistence(timeout: 5))
        delete(app, "Untitled draft"); XCTAssertTrue(app.staticTexts["Recently Deleted"].waitForExistence(timeout: 5)); XCTAssertFalse(row(app, "Untitled draft").exists)
    }

    func testANumberIsCorrectedWithItsTotal() throws {
        let app = launch(); func tool(_ name: String) { app.buttons["tools"].firstMatch.tap(); app.buttons[name].firstMatch.tap() }
        app.buttons["new"].tap(); app.buttons["New draft"].tap()
        let draft = app.textViews["draft"]; XCTAssertTrue(draft.waitForExistence(timeout: 5)); draft.tap(); draft.typeText("Print 15 copies at $8 each\nRoom 15")
        tool("Work out the total"); XCTAssertTrue(app.staticTexts["Total for copies: 15 \u{D7} $8 = $120"].waitForExistence(timeout: 5)); app.buttons["Done"].firstMatch.tap()
        tool("Correct a number"); let n = app.buttons["number-0-15"].firstMatch; XCTAssertTrue(n.waitForExistence(timeout: 5)); n.tap()
        let v = app.textFields["value"]; XCTAssertTrue(v.waitForExistence(timeout: 5)); v.tap(); v.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 4) + "12"); app.buttons["Change the plan"].tap()
        XCTAssertTrue(app.staticTexts["Now: 12 \u{D7} $8 = $96"].waitForExistence(timeout: 5)); app.buttons["Keep selected"].tap(); XCTAssertTrue(app.staticTexts["15 is now 12. Kept 1 change."].waitForExistence(timeout: 5)); app.buttons["Done"].firstMatch.tap()
        let text = try XCTUnwrap(draft.value as? String); XCTAssertTrue(text.contains("Print 12 copies at $8 each") && text.contains("12 \u{D7} $8 = $96") && text.contains("Room 15"), text)
    }
}
