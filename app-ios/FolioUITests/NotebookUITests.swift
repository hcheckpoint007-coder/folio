import XCTest

/// A person on iPhone or iPad: writes on a new note, types a draft, leaves the app, comes back, finds both, deletes and restores.
final class NotebookUITests: XCTestCase {
    func testWriteTypeLeaveReturnFindDeleteRestore() throws {
        let run = UUID().uuidString
        func launch() -> XCUIApplication { let app = XCUIApplication(); app.launchArguments = ["-uitest-fresh"]; app.launchEnvironment["FOLIO_RUN"] = run; app.launch(); return app }
        var app = launch()
        app.buttons["new"].tap(); app.buttons["New note"].tap()
        let canvas = app.otherElements["canvas"].firstMatch.exists ? app.otherElements["canvas"] : app.scrollViews["canvas"]
        XCTAssertTrue(canvas.waitForExistence(timeout: 10))
        let from = canvas.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.2)), to = canvas.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.25))
        from.press(forDuration: 0.05, thenDragTo: to)
        let title = app.textFields["title"]; title.tap(); title.typeText(" feeder")
        XCTAssertTrue(app.staticTexts["Saved"].waitForExistence(timeout: 5))
        app.terminate(); app = launch()
        if app.buttons["Back"].exists { app.buttons["Back"].tap() }
        let note = app.descendants(matching: .any)["note-Untitled note feeder"]
        XCTAssertTrue(note.waitForExistence(timeout: 10), "the note is in the library after leaving")
        XCTAssertTrue(app.staticTexts["1 page · 1 strokes"].exists, "its stroke was kept")
        app.buttons["new"].tap(); app.buttons["New draft"].tap()
        let draft = app.textViews["draft"]; XCTAssertTrue(draft.waitForExistence(timeout: 5)); draft.tap(); draft.typeText("Three visits a minute")
        XCTAssertTrue(app.staticTexts["Saved"].waitForExistence(timeout: 5))
        app.terminate(); app = launch()
        if app.buttons["Back"].exists { app.buttons["Back"].tap() }
        let search = app.searchFields.firstMatch; XCTAssertTrue(search.waitForExistence(timeout: 5)); search.tap(); search.typeText("visits")
        XCTAssertTrue(app.descendants(matching: .any)["note-Untitled draft"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["note-Untitled note feeder"].exists)
        // Delete goes to Recently Deleted, and Restore brings it back.
        search.buttons["Clear text"].firstMatch.tap()
        let found = app.descendants(matching: .any)["note-Untitled draft"].firstMatch; found.press(forDuration: 1.2)
        let delete = app.buttons["Delete"]; XCTAssertTrue(delete.waitForExistence(timeout: 5)); delete.tap()
        XCTAssertTrue(app.staticTexts["Recently Deleted"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["note-Untitled draft"].exists)
        app.buttons["Restore"].firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any)["note-Untitled draft"].waitForExistence(timeout: 5))
    }
}
