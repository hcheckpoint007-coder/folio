import PencilKit
import XCTest
@testable import Folio

/// The shared format survives this app: unknown fields kept, moves applied, strokes converted both ways in page units.
final class ModelTests: XCTestCase {
    /// Written as the tablet writes a note (field names and defaults of the shared Kotlin model), with fields this app does not edit.
    let tablet = """
    {"id":"n1","title":"Feeder","kind":"NOTE","text":"","project":"Trip","notebook":"","tags":["birds"],"pinned":false,"deleted":false,"localOnly":false,"pdfHash":null,
     "source":{"author":"","date":"","doi":"","url":"","citeKey":""},"pages":2,"pageText":[],"bookmarks":[1],
     "strokes":[{"id":"s1","page":1,"tool":"PEN","color":-14670302,"width":2.0,"samples":[{"x":10.0,"y":20.0,"ms":0},{"x":30.0,"y":40.0,"ms":8,"pressure":0.5}],
        "outlines":[],"brushVersion":1,"order":3,"group":"g1","transcript":"visits","link":null,"dx":5.0,"dy":-2.0,"scale":2.0},
       {"id":"s2","page":0,"tool":"PEN","color":-14670302,"width":1.0,"samples":[{"x":1,"y":1,"ms":0},{"x":9,"y":1,"ms":90}],"outlines":[[{"x":1,"y":1},{"x":9,"y":1},{"x":9,"y":9}]],
        "brushVersion":1,"order":4,"group":"g2","transcript":"AI · printed","link":null,"dx":0,"dy":0,"scale":1}],
     "excerpts":[{"id":"e1","sourceId":"p1","hash":"","page":0,"label":"p1","rects":[],"quote":"q","context":"","comment":"Why?","role":"Support","claim":"","style":"Highlight"}],
     "frames":[{"name":"f","x":1,"y":2,"width":3,"height":4}],"pageIds":["a","b"],"futureField":{"kept":true}}
    """

    func testEveryFieldSurvivesAnEdit() throws {
        var d = try Doc.read(Data(tablet.utf8)); d.title = "Feeder visits"
        let back = try JSONDecoder().decode(JSON.self, from: d.data()).object!
        XCTAssertEqual(back["title"]?.string, "Feeder visits")
        for k in ["excerpts", "frames", "pageIds", "futureField", "bookmarks", "source", "tags"] { XCTAssertEqual(back[k], d.raw[k], k) }
        XCTAssertEqual(back["strokes"], try Doc.read(Data(tablet.utf8)).raw["strokes"], "strokes untouched")
    }

    func testMovesAreAppliedAndPrintedInkIsKeptApart() throws {
        let d = try Doc.read(Data(tablet.utf8)); let s = d.strokes[0]
        XCTAssertEqual(s.samples[0], Sample(x: 25, y: 38, ms: 0, pressure: nil)); XCTAssertEqual(s.samples[1].pressure, 0.5)
        XCTAssertFalse(s.printed); XCTAssertTrue(d.strokes[1].printed); XCTAssertEqual(d.words, "Feeder\n\nvisits\nAI · printed")
    }

    func testAStrokeGoesToPencilKitAndBackOnItsPage() {
        let k = 0.75
        let made = Stroke.made(page: 1, tool: "PENCIL", color: Ink.argb(.red), width: 3, order: 1, samples: [Sample(x: 100, y: 200, ms: 0, pressure: 1), Sample(x: 300, y: 400, ms: 50, pressure: 1)])
        let pk = Ink.pencil(made, k: k, date: Date(timeIntervalSince1970: 1))
        XCTAssertEqual(pk.ink.inkType, .pencil)
        let back = Ink.folio(pk, k: k, pages: 2, order: 2, id: "x")
        XCTAssertEqual(back.page, 1); XCTAssertEqual(back.tool, "PENCIL")
        XCTAssertEqual(back.samples.first!.x, 100, accuracy: 0.5); XCTAssertEqual(back.samples.first!.y, 200, accuracy: 0.5)
        XCTAssertEqual(back.samples.last!.y, 400, accuracy: 0.5); XCTAssertEqual(back.width, 3, accuracy: 0.2)
        XCTAssertEqual(Ink.color(Ink.argb(.red)).cgColor.components?.first ?? 0, 1, accuracy: 0.01)
    }

    func testTheLibrarySavesWholeKeepsCopiesAndSearchesReadHandwriting() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let lib = Library(folder: dir)
        let a = try lib.bring(Data(tablet.utf8)); let b = try lib.bring(Data(tablet.utf8))
        XCTAssertNotEqual(a.id, b.id, "a second copy never overwrites the first"); XCTAssertTrue(b.title.hasSuffix("(copy)"))
        XCTAssertEqual(lib.search("visits").count, 2); XCTAssertEqual(lib.search("nothing here").count, 0)
        lib.delete(a.id); XCTAssertEqual(lib.search("visits").count, 1); XCTAssertEqual(lib.deletedNotes.count, 1)
        let again = Library(folder: dir); XCTAssertEqual(again.notes.count, 2); XCTAssertTrue(again.note(a.id)!.deleted)
        try "not a note".write(to: dir.appendingPathComponent("broken.json"), atomically: true, encoding: .utf8)
        let third = Library(folder: dir); XCTAssertEqual(third.notes.count, 2); XCTAssertNotNil(third.problem)
    }
}
