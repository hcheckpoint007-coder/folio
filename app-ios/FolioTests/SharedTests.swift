import PencilKit
import XCTest
@testable import Folio

/// The same worked examples as the shared code (written by its own test), and correcting a number across notes here.
final class SharedTests: XCTestCase {
    private var examples: [String: JSON]!
    override func setUpWithError() throws { examples = try JSONDecoder().decode(JSON.self, from: Data(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("shared.json"))).object }
    private func uses(_ j: JSON?) throws -> [Use] { try JSONDecoder().decode([Use].self, from: JSONEncoder().encode(j)) }
    private func texts(_ j: JSON?) -> [String: String] { (j?.object ?? [:]).compactMapValues(\.string) }

    func testNumbersTotalsAndChecklistsMatch() {
        for e in examples["quantities"]!.array! { let t = e.object!["text"]!.string!
            XCTAssertEqual(Quantities.of(t).map { "\($0.line) \($0.start) \($0.end) \($0.value) \($0.key)" }, e.object!["found"]!.array!.map { q in let a = q.array!; return "\(Int(a[0].number!)) \(Int(a[1].number!)) \(Int(a[2].number!)) \(a[3].string!) \(a[4].string!)" }, t) }
        for e in examples["totals"]!.array! { XCTAssertEqual(Total.find(e.object!["text"]!.string!)?.line, e.object!["line"]?.string) }
        for e in examples["checklists"]!.array! { let r = Checklist.from(e.object!["text"]!.string!); XCTAssertEqual(r.map { [$0.action, $0.owner, $0.due, $0.status, $0.change] }, e.object!["rows"]!.array!.map { $0.array!.map(\.string) }); XCTAssertEqual(Checklist.write(r), e.object!["written"]!.string!) }
        for e in examples["catchUps"]!.array! { XCTAssertEqual(CatchUp.said(e.object!["before"]!.string!, e.object!["now"]!.string!), e.object!["changed"]?.string) }
    }
    func testCorrectionsMatch() throws {
        for e in examples["corrections"]!.array!.map({ $0.object! }) { let a = e["anchor"]!.object!, anchor = Anchor(doc: a["doc"]!.string!, key: a["key"]!.string!, value: a["value"]!.string!), v = e["value"]!.string!, u = try uses(e["uses"])
            let p = Ripple.plan(anchor, v, u); XCTAssertEqual(p.map { [$0.id, $0.newLine, $0.reason] }, e["changes"]!.array!.map { $0.array!.map { $0.string! } })
            let r = try XCTUnwrap(Ripple.apply(texts(e["texts"]), anchor, v, p, Set(e["keep"]!.array!.compactMap(\.string)), u)); XCTAssertEqual(r.0, texts(e["after"])); XCTAssertEqual(r.1, try uses(e["usesAfter"])) }
    }
    func testACorrectionAcrossNotesIsKeptFlaggedAndTakenBack() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.draft); d.text = "Print 15 copies at ₹8 each\nRoom 15"; lib.edit(d)
        XCTAssertEqual(lib.workOutTotal(d.id), "Total for copies: 15 × ₹8 = ₹120"); XCTAssertEqual(lib.keepChecklist(d.id, Checklist.from("Print 15 copies at ₹8 each")), "Kept 1 row.")
        let q = Quantities.of(lib.note(d.id)!.numbers)[0], a = Anchor(doc: d.id, key: q.key, value: "15"); var card = lib.create(.draft); card.text = "A: 15"; card.uses = [Use(from: a, doc: card.id, line: "A: 15", field: "A: 15", how: "REVIEW", label: "Practice card")]; lib.edit(card)
        let p = lib.review(a, "12"); XCTAssertEqual(p.count, 3); XCTAssertNil(lib.keep(a, "12", p, Set(p.filter { !$0.needsReview }.map(\.id))))
        let t = lib.note(d.id)!.text; XCTAssertTrue(t.contains("12 × ₹8 = ₹96") && t.contains("- [ ] Print 12 copies") && t.contains("Room 15"), t); XCTAssertEqual(lib.note(card.id)!.text, "A: 15"); XCTAssertEqual(lib.flagged(d).map(\.label), ["Practice card"])
        var later = lib.note(d.id)!; later.text += "Call the printer\n"; lib.edit(later)
        XCTAssertEqual(Library(folder: lib.folder).takeBack(), "Taken back.", "also after a restart"); lib.reload(); let b = lib.note(d.id)!.text; XCTAssertTrue(b.contains("15 × ₹8 = ₹120") && b.contains("Print 15 copies") && b.contains("Call the printer"), b); XCTAssertTrue(lib.flagged(d).isEmpty)
    }
    /// The line was written on after the correction, so it stays, and so does what links it to its number.
    func testTakingBackKeepsTheLinkOfALineWrittenOnSince() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.draft); d.text = "Print 15 copies at ₹8 each"; lib.edit(d); _ = lib.workOutTotal(d.id)
        let a = Anchor(doc: d.id, key: Quantities.of(lib.note(d.id)!.numbers)[0].key, value: "15"), p = lib.review(a, "12"); XCTAssertNil(lib.keep(a, "12", p, Set(p.map(\.id)))); let ids = Set(lib.links.map(\.id)); XCTAssertEqual(ids.count, 2)
        d = lib.note(d.id)!; d.text = d.text.replacingOccurrences(of: "= ₹96", with: "= ₹96 (paid)"); XCTAssertTrue(d.text.contains("(paid)"), d.text); lib.edit(d)
        XCTAssertEqual(lib.takeBack(), "Taken back, except 1 line written over since."); XCTAssertTrue(lib.note(d.id)!.text.contains("(paid)")); XCTAssertEqual(Set(lib.note(d.id)!.uses.map(\.id)), ids)
    }
    func testANoteHandedBackNeverOverwritesWorkDoneHere() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); func file(_ text: String, got: [String] = []) -> Data { Data(#"{"id":"n1","kind":"DRAFT","title":"Trip","text":"\#(text)","tags":[],"folioBase":"r","folioGot":[\#(got.map { "\"\($0)\"" }.joined(separator: ","))]}"#.utf8) }
        _ = try lib.bring(file("one")); _ = try lib.bring(file("two")); XCTAssertEqual(lib.shown.map(\.text), ["two"], "not changed here, so brought up to date")
        var d = lib.note("n1")!; d.text = "mine"; lib.edit(d); let copy = try lib.bring(file("three")); XCTAssertNotEqual(copy.id, "n1"); XCTAssertEqual(lib.note("n1")!.text, "mine")
        let mark = lib.note("n1")!.raw["folioEdit"]!.string!; _ = try lib.bring(file("mine, merged", got: [mark])); XCTAssertEqual(lib.note("n1")!.text, "mine, merged", "the other device says it has this change")
    }
    /// Brought up to date twice and then given the first file again: what is here has everything in that one, so nothing goes back.
    func testAnOlderFileNeverTakesANoteBack() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        func file(_ text: String, _ base: String, past: [String]) -> Data { Data(#"{"id":"n1","kind":"DRAFT","title":"Trip","text":"\#(text)","tags":[],"folioBase":"\#(base)","folioGot":[],"folioPast":[\#(past.map { "\"\($0)\"" }.joined(separator: ","))]}"#.utf8) }
        _ = try lib.bring(file("one", "r1", past: [])); _ = try lib.bring(file("two", "r2", past: ["r1"])); XCTAssertEqual(lib.note("n1")?.text, "two")
        XCTAssertThrowsError(try lib.bring(file("one", "r1", past: []))) { XCTAssertTrue($0 is Library.Older) }; XCTAssertEqual(lib.shown.map(\.text), ["two"])
        var d = lib.note("n1")!; d.deleted = true; lib.save(d); XCTAssertEqual(try lib.bring(file("one", "r1", past: [])).text, "two", "it comes out of Trash as it was put there"); XCTAssertEqual(lib.shown.map(\.text), ["two"])
        XCTAssertNil(lib.handing("n1")?.raw["folioPast"], "of no use to the device it came from")
    }
    func testACopyIsANoteOfItsOwn() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.draft); d.text = "mine"; lib.edit(d)
        let copy = try lib.bring(Data(#"{"id":"\#(d.id)","kind":"DRAFT","title":"Trip","text":"other","tags":[],"folioBase":"r","folioGot":["x"],"folioPast":["q"]}"#.utf8))
        XCTAssertNotEqual(copy.id, d.id); for k in ["folioBase", "folioGot", "folioPast", "folioSent"] { XCTAssertNil(lib.note(copy.id)?.raw[k], k) }; XCTAssertNotNil(lib.handing(copy.id)?.raw["folioEdit"])
        // Written before changes were marked: handed over twice, it is one note there and not two.
        var old = lib.create(.draft); old.raw["folioEdit"] = nil; lib.save(old); let first = lib.handing(old.id)?.raw["folioEdit"]?.string; XCTAssertNotNil(first); XCTAssertEqual(lib.handing(old.id)?.raw["folioEdit"]?.string, first)
    }
    func testANoteWrittenBeforeHandOverExistedIsNeverReplaced() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.draft); d.text = "written with an earlier version"; d.raw["folioEdit"] = nil; lib.save(d)
        let copy = try lib.bring(Data(#"{"id":"\#(d.id)","kind":"DRAFT","title":"Trip","text":"other","tags":[],"folioBase":"r","folioGot":[]}"#.utf8)); XCTAssertNotEqual(copy.id, d.id); XCTAssertEqual(lib.note(d.id)!.text, "written with an earlier version")
    }
    /// A reading corrected while the note is open is what the next pen stroke writes back, not the reading from before.
    @MainActor func testTheCanvasTakesInACorrectedReading() throws {
        var d = Doc.new(.note, title: "Ink"); func line(_ y: CGFloat) -> PKStroke { PKStroke(ink: PKInk(.pen, color: .black), path: PKStrokePath(controlPoints: [CGPoint(x: 20, y: y), CGPoint(x: 90, y: y), CGPoint(x: 160, y: y)].enumerated().map { PKStrokePoint(location: $1, timeOffset: Double($0) / 10, size: CGSize(width: 3, height: 3), opacity: 1, force: 1, azimuth: 0, altitude: 1) }, creationDate: Date())) }
        var s = Ink.folio(line(40), k: 1, pages: 1, order: 1, id: "s1"); s.raw["group"] = .string("g"); s.raw["transcript"] = .string("Room 15"); d.strokes = [s]
        var out: [Stroke] = []; let c = InkCanvas(doc: d) { x, _ in out = x }.makeCoordinator(), v = PKCanvasView(frame: CGRect(x: 0, y: 0, width: 800, height: 900)); c.update(v, d, version: 0)
        d.numbers = "Room 12\n"; XCTAssertEqual(d.strokes[0].transcript, "Room 12"); c.update(v, d, version: 1)
        v.drawing.strokes.append(line(200)); c.canvasViewDrawingDidChange(v)
        XCTAssertEqual(out.count, 2); XCTAssertEqual(out.first { $0.id == "s1" }?.transcript, "Room 12")
    }
    /// A note as this app saves it, which the shared code must read, correct and hand back (HandoffTest). TEST_RUNNER_FOLIO_WRITE_SHARED=1 writes it again.
    @MainActor func testTheNoteTheSharedCodeIsTestedWithIsOneThisAppWrites() throws {
        let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("from-ipad.json"), lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        if ProcessInfo.processInfo.environment["FOLIO_WRITE_SHARED"] == "1" {
            var d = Doc.new(.note, title: "From iPad"); d.raw["id"] = .string("from-ipad"); let pts = (0..<12).map { PKStrokePoint(location: CGPoint(x: 40 + 18 * CGFloat($0), y: 60 + 9 * sin(CGFloat($0))), timeOffset: Double($0) / 60, size: CGSize(width: 3, height: 3), opacity: 1, force: 1, azimuth: 0, altitude: 1) }
            d.strokes = [Ink.folio(PKStroke(ink: PKInk(.pen, color: .black), path: PKStrokePath(controlPoints: pts, creationDate: Date())), k: 1, pages: 1, order: 1, id: "ink-1")]; d.text = "Print 15 copies at ₹8 each\n"; lib.edit(d)
            XCTAssertEqual(lib.workOutTotal(d.id), "Total for copies: 15 × ₹8 = ₹120"); try lib.note(d.id)!.data().write(to: file)
        }
        let d = try lib.note("from-ipad") ?? lib.bring(Data(contentsOf: file)); XCTAssertEqual(d.strokes.count, 1); XCTAssertEqual(d.uses.map(\.how), ["PRODUCT", "PRODUCT"]); XCTAssertEqual(try JSONDecoder().decode(JSON.self, from: d.data()), try JSONDecoder().decode(JSON.self, from: Data(contentsOf: file)), "nothing is lost by reading and writing it")
    }
    /// Waits for what is on its way to the device, and for the library to have heard of it.
    private func settled(_ lib: Library) { lib.finish(); let heard = expectation(description: "heard"); DispatchQueue.main.async { heard.fulfill() }; wait(for: [heard], timeout: 30) }
    /// Writing is there at once and on the device a moment later, the newest last, and reading the folder again meanwhile takes nothing back.
    func testWhatIsWrittenIsHereAtOnceAndTheNewestIsTheOneKept() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString), lib = Library(folder: dir); var d = lib.create(.draft)
        for i in 1...40 { d.text = "line \(i)"; lib.editSoon(d) }; XCTAssertEqual(lib.note(d.id)?.text, "line 40"); XCTAssertEqual(lib.writing, [d.id]); lib.reload(); XCTAssertEqual(lib.note(d.id)?.text, "line 40", "still on its way")
        settled(lib); XCTAssertTrue(lib.writing.isEmpty && lib.unsaved.isEmpty); XCTAssertEqual(Library(folder: dir).note(d.id)?.text, "line 40")
        // A later save that waits for the device is not written over by an earlier one still on its way.
        d.text = "earlier"; lib.editSoon(d); d.text = "later"; XCTAssertTrue(lib.edit(d)); settled(lib); XCTAssertEqual(Library(folder: dir).note(d.id)?.text, "later")
    }
    func testAFileSaysWhichChangesWereHandedOverBefore() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString), lib = Library(folder: dir); var d = lib.create(.draft); func sent(_ l: Library) -> [String] { (l.handing(d.id)?.raw["folioSent"]?.array ?? []).compactMap(\.string) }; func mark() -> String { lib.note(d.id)!.raw["folioEdit"]!.string! }
        let first = mark(); XCTAssertEqual(sent(lib), [first]); XCTAssertEqual(sent(lib), [first], "the same file twice is one change"); XCTAssertNil(lib.note(d.id)?.raw["folioSent"], "said in the file, not kept in the note")
        d.text = "more"; lib.edit(d); let second = mark(); XCTAssertNotEqual(first, second); XCTAssertEqual(sent(Library(folder: dir)), [first, second], "in order, and also after a restart")
        for i in 0..<30 { d.text = "\(i)"; lib.edit(d); _ = lib.handing(d.id) }; XCTAssertEqual(sent(lib).count, 20); XCTAssertEqual(sent(lib).last, mark())
        // Brought up to date from the other device: what was sent before is in that note already.
        _ = try lib.bring(Data(#"{"id":"\#(d.id)","kind":"DRAFT","title":"T","text":"joined","tags":[],"folioBase":"r","folioGot":["\#(mark())"]}"#.utf8)); XCTAssertEqual(lib.note(d.id)?.text, "joined"); XCTAssertEqual(sent(lib), [])
        d = lib.note(d.id)!; d.text = "joined\nand on"; lib.edit(d); XCTAssertEqual(sent(lib), [mark()])
    }
    /// A line like the numbered one, written above it, moves the number: the link goes with it, and the new line's number is nobody's source.
    func testALinkFollowsItsNumberWhenALikeLineIsAdded() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.draft); d.text = "Room 15"; lib.edit(d); let q = Quantities.of("Room 15")[0]
        var card = lib.create(.draft); card.text = "- [ ] Room 15"; card.uses = [Use(from: Anchor(doc: d.id, key: q.key, value: "15"), doc: card.id, line: "- [ ] Room 15", field: "- [ ] Room 15", how: "COPY", label: "Checklist row")]; lib.edit(card)
        d.text = "Room 16\nRoom 15"; lib.edit(d); let now = Quantities.of(d.text); XCTAssertEqual(now[0].key, q.key, "the new line has the old place")
        XCTAssertTrue(lib.review(Anchor(doc: d.id, key: now[0].key, value: "16"), "20").isEmpty, "nothing was made from 16")
        let a = Anchor(doc: d.id, key: now[1].key, value: "15"), p = lib.review(a, "12"); XCTAssertEqual(p.map(\.newLine), ["- [ ] Room 12"]); XCTAssertNil(lib.keep(a, "12", p, Set(p.map(\.id)))); XCTAssertEqual(lib.note(d.id)?.text, "Room 16\nRoom 12"); XCTAssertEqual(lib.note(card.id)?.text, "- [ ] Room 12")
        // Typed over by hand: what was made from it says so, until the number reads as it did.
        d = lib.note(d.id)!; d.text = "Room 16\nRoom 13"; lib.edit(d); XCTAssertEqual(lib.flagged(d).map(\.note), ["Still says - [ ] Room 12 after 12 became 13"]); d.text = "Room 16\nRoom 12"; lib.edit(d); XCTAssertTrue(lib.flagged(d).isEmpty)
    }
    func testANumberThatReadsTwoWaysIsNeverGuessed() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.draft); d.text = "15 copies at €12,50 each"; lib.edit(d)
        XCTAssertEqual(lib.workOutTotal(d.id), "“12,50” can be read two ways, so no total is worked out. Write it like 12.50 or 1,250."); XCTAssertEqual(lib.note(d.id)?.text, "15 copies at €12,50 each")
        var twice = lib.create(.draft); twice.text = "8 people: 8 copies at ₹8 each, code 8"; lib.edit(twice); _ = lib.workOutTotal(twice.id); twice = lib.note(twice.id)!; let on = Quantities.of("8 people: 8 copies at ₹8 each, code 8")
        XCTAssertEqual(twice.uses.map(\.from.key), [on[1].key, on[2].key], "the numbers of the plan, not the same number elsewhere on the line")
        d.text = "15 copies at €12.50 each"; lib.edit(d); XCTAssertEqual(lib.workOutTotal(d.id), "Total for copies: 15 × €12.50 = €187.5"); d = lib.note(d.id)!; let price = Quantities.of(d.text)[1], a = Anchor(doc: d.id, key: price.key, value: "12.50"); XCTAssertEqual(price.value, "12.50")
        XCTAssertTrue(Quantities.twoWays(price, "13,50") && Quantities.twoWays(price, "1.200") && !Quantities.twoWays(Quantities.of(d.text)[0], "1.200")); XCTAssertEqual(lib.keep(a, "13,50", [], []), "“13,50” can be read two ways. Nothing was changed; write it like 12.50."); XCTAssertEqual(lib.note(d.id)?.text, d.text)
        XCTAssertEqual(lib.lost(a, "13,50").map(\.label), ["Total"], "named, not left out in silence"); XCTAssertTrue(lib.review(a, "13,50").isEmpty)
        // The 12 of 12.5kg is not a number of its own: it is not offered, and what shows it is not linked to a 12.
        XCTAssertEqual(Quantities.of("Buy 12.5kg rice and 3 pans").map(\.value), ["3"]); XCTAssertNil(Quantities.retext("Buy 12.5kg rice", Quantities.keyed("Buy 12.5kg rice")[0].key, "15"))
    }
    func testOneMarkRubbedOutAndAnotherWrittenIsAChange() throws {
        let lib = Library(folder: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)); var d = lib.create(.note); func s(_ id: String) -> Stroke { Stroke.made(id: id, page: 0, tool: "PEN", color: -16777216, width: 3, order: 1, samples: [Sample(x: 1, y: 1, ms: 0, pressure: 1)]) }
        d.strokes = [s("a"), s("b")]; lib.edit(d); lib.reviewed(d); XCTAssertNil(lib.inkSaid(d)); d.strokes = [s("b"), s("a")]; XCTAssertNil(lib.inkSaid(d), "the same marks in another order")
        d.strokes = [s("a"), s("c")]; XCTAssertEqual(lib.inkSaid(d), "The handwriting changed: as many strokes as then, but not the same ones."); d.strokes = [s("a")]; XCTAssertEqual(lib.inkSaid(d), "The handwriting changed: 2 strokes then, 1 now.")
    }
    func testWhatCannotBeWrittenIsKeptShownAndWrittenLater() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString), lib = Library(folder: dir); var d = lib.create(.draft); let away = dir.appendingPathExtension("away")
        try FileManager.default.moveItem(at: dir, to: away); d.text = "written while the device was full"; XCTAssertFalse(lib.edit(d, hold: true)); XCTAssertEqual(lib.unsaved, [d.id])
        XCTAssertEqual(lib.note(d.id)?.text, "written while the device was full", "another note can be opened and this one returned to"); lib.reload(); XCTAssertEqual(lib.note(d.id)?.text, "written while the device was full")
        try FileManager.default.moveItem(at: away, to: dir); lib.retry(); settled(lib); XCTAssertTrue(lib.unsaved.isEmpty); XCTAssertEqual(Library(folder: dir).note(d.id)?.text, "written while the device was full")
    }
    func testEveryPageKeepsANameWherePagesAreNamed() throws {
        var d = try Doc.read(Data(#"{"id":"n","kind":"NOTE","pages":3,"pageIds":["a","b"]}"#.utf8)); func names() -> [String] { d.raw["pageIds"]!.array!.compactMap(\.string) }
        XCTAssertEqual(names().count, 3, "one an earlier version left short is put right"); d.pages += 1; XCTAssertEqual(names().count, 4); XCTAssertEqual(Set(names()).count, 4); XCTAssertEqual(Array(names().prefix(2)), ["a", "b"])
        var plain = Doc.new(.note, title: "x"); plain.pages += 1; XCTAssertTrue((plain.raw["pageIds"]?.array ?? []).isEmpty)
    }
    @MainActor private func canvas() -> (Doc, InkCanvas.Coordinator, FolioCanvas, () -> [Stroke]) {
        var d = Doc.new(.note, title: "Ink"); var s = Stroke.made(id: "s1", page: 0, tool: "PEN", color: -16777216, width: 3, order: 7, samples: (0...20).map { Sample(x: 40 + Double($0) * 10, y: 100, ms: Int64($0) * 10, pressure: 1) })
        s.raw["group"] = .string("g"); s.raw["transcript"] = .string("Room 15"); s.raw["link"] = .string("folio://x"); d.strokes = [s]
        final class Box { var out: [Stroke] = [] }; let box = Box(), c = InkCanvas(doc: d) { x, _ in box.out = x }.makeCoordinator(), v = FolioCanvas(frame: CGRect(x: 0, y: 0, width: 768, height: 900)); c.update(v, d, version: 0); return (d, c, v, { box.out })
    }
    @MainActor func testAMovedStrokeKeepsItsReadingAndUndoBringsBackTheOneThatWasThere() throws {
        let (d, c, v, out) = canvas(); let first = v.drawing
        var moved = v.drawing.strokes[0]; moved.transform = CGAffineTransform(translationX: 0, y: 50); v.drawing = PKDrawing(strokes: [moved]); c.canvasViewDrawingDidChange(v)
        XCTAssertEqual(out().map { [$0.id, $0.transcript, $0.group ?? "", $0.raw["link"]?.string ?? ""] }, [["s1", "Room 15", "g", "folio://x"]]); XCTAssertEqual(out()[0].samples[0].y, 150, accuracy: 0.01); XCTAssertEqual(out()[0].order, 7)
        v.drawing = PKDrawing(); c.canvasViewDrawingDidChange(v); XCTAssertTrue(out().isEmpty); v.drawing = first; c.canvasViewDrawingDidChange(v); XCTAssertEqual(out(), d.strokes, "exactly as it was stored")
        // A pasted copy is another stroke, and was never read.
        v.drawing = PKDrawing(strokes: [first.strokes[0], moved]); c.canvasViewDrawingDidChange(v); XCTAssertEqual(out().map(\.transcript), ["Room 15", ""]); XCTAssertEqual(Set(out().map(\.id)).count, 2)
    }
    @MainActor func testWhatWasErasedStaysErased() throws {
        let (_, c, v, out) = canvas(); let s = v.drawing.strokes[0]
        // The middle of the line, x 100 to 180, rubbed out: what is left to see is two pieces.
        let left = UIBezierPath(rect: CGRect(x: 0, y: 0, width: 100, height: 900)); left.append(UIBezierPath(rect: CGRect(x: 180, y: 0, width: 400, height: 900)))
        v.drawing = PKDrawing(strokes: [PKStroke(ink: s.ink, path: s.path, transform: s.transform, mask: left)]); c.canvasViewDrawingDidChange(v)
        XCTAssertEqual(out().count, 2); XCTAssertEqual(out().first?.id, "s1"); XCTAssertEqual(out().map(\.transcript), ["Room 15", ""])
        let xs = out().flatMap { $0.samples.map(\.x) }; XCTAssertFalse(xs.contains { $0 > 106 && $0 < 174 }, "\(xs)"); XCTAssertTrue(xs.contains { $0 < 60 } && xs.contains { $0 > 220 })
    }
    @MainActor func testALongNotebookHoldsOnlyThePagesNearTheScreen() throws {
        var d = Doc.new(.note, title: "Long"); d.pages = 100; let c = InkCanvas(doc: d) { _, _ in }.makeCoordinator(), v = FolioCanvas(frame: CGRect(x: 0, y: 0, width: 768, height: 900)); v.under = c.pagesView; v.addSubview(c.pagesView); c.update(v, d, version: 0)
        for y in [0.0, 30_000, 102_000] { v.contentOffset = CGPoint(x: 0, y: y); v.setNeedsLayout(); v.layoutIfNeeded(); let p = c.pagesView.shown
            XCTAssertLessThanOrEqual(p.count, 4); XCTAssertTrue(p.values.contains { $0.frame.intersects(v.bounds) }, "\(y)"); XCTAssertTrue(p.values.allSatisfy { $0.frame.height <= 1100 }) }
        XCTAssertFalse(PagesView.instancesRespond(to: #selector(UIView.draw(_:))) && c.pagesView.layer.contents != nil, "the whole notebook is never one picture")
    }
    /// A note file can be made by anyone. One that is wrong is refused, adds nothing, and can never stop the app from opening.
    func testACraftedFileIsRefusedAndCannotStopTheApp() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString), lib = Library(folder: dir); func ink(_ s: String, _ rest: String = "") -> String { #"{"id":"n","kind":"NOTE","pages":2,"strokes":[\#(s)]\#(rest)}"# }
        let good = #"{"id":"a","page":0,"width":2,"scale":1,"samples":[{"x":1,"y":2,"ms":3}]}"#; _ = try lib.bring(Data(ink(good).utf8)); XCTAssertEqual(lib.notes.count, 1)
        let bad = [#"{"id":"n","kind":"NOTE","pages":1e300}"#, #"{"id":"n","kind":"NOTE","pages":0}"#, #"{"id":"n","kind":"PDF"}"#, #"{"id":"n","kind":"NOTE","pdfHash":"x"}"#, #"{"id":"n"}"#, ink(good + "," + good), ink(good.replacingOccurrences(of: #""page":0"#, with: #""page":1e300"#)), ink(good.replacingOccurrences(of: #""page":0"#, with: #""page":2"#)),
                   ink(good.replacingOccurrences(of: #""x":1"#, with: #""x":1e300"#)), ink(good.replacingOccurrences(of: #""scale":1"#, with: #""scale":0"#)), ink(#"{"id":"../x","page":0,"samples":[]}"#), ink("7"), "[]", "", String(repeating: "[", count: 100_000)]
        for b in bad { XCTAssertThrowsError(try lib.bring(Data(b.utf8)), String(b.prefix(90))) }; XCTAssertEqual(lib.notes.count, 1); XCTAssertThrowsError(try lib.bring(Data(count: 32 * 1024 * 1024 + 1)))
        // The same numbers in a file that is already here: it opens, and every number is read within bounds.
        try Data(#"{"id":"old","kind":"NOTE","pages":1e300,"strokes":[{"id":"a","page":1e300,"order":-1e300,"color":1e300,"samples":[{"x":1e300,"y":0,"ms":1e300}]}]}"#.utf8).write(to: dir.appendingPathComponent("old.json"))
        let d = try XCTUnwrap(Library(folder: dir).note("old")); XCTAssertEqual(d.pages, 1, "not a number of pages at all: the same as none given"); XCTAssertEqual(d.strokes[0].page, 0); XCTAssertEqual(d.strokes[0].order, 0); XCTAssertTrue(d.strokes[0].samples.isEmpty); XCTAssertNotNil(try d.data()); XCTAssertEqual(Ink.page(at: 1e300, pages: 3).0, 2)
        // A whole number that is only far too large is held to the most a note can have.
        try Data(#"{"id":"big","kind":"NOTE","pages":1000000000000,"strokes":[{"id":"a","page":1000000000000,"samples":[]}]}"#.utf8).write(to: dir.appendingPathComponent("big.json"))
        let b = try XCTUnwrap(Library(folder: dir).note("big")); XCTAssertEqual(b.pages, Page.most); XCTAssertEqual(b.strokes[0].page, Page.most - 1)
    }
}
