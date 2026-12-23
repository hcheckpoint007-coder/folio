import XCTest
import PDFKit
@testable import Folio

/// F2: real on-device Vision on generated scans. No network, no account.
@MainActor final class ScanReadingTests: XCTestCase {
    private var folder: URL!
    override func setUp() { folder = FileManager.default.temporaryDirectory.appending(path: "folio-scan-\(UUID().uuidString)", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true) }
    override func tearDown() { try? FileManager.default.removeItem(at: folder) }

    /// What the recognizer reads. When macOS text recognition is not working on this Mac there is nothing to check here, and
    /// the test says so as a skip, never as a pass. Anything else that goes wrong fails. Failures have tests of their own.
    private func patiently<T>(_ read: () async throws -> T) async throws -> T {
        let end = Date().addingTimeInterval(20)
        while true {
            do { return try await read() } catch is Recognizer.Unavailable {
                if Date() > end { throw XCTSkip("NOT CHECKED: macOS text recognition is unavailable on this Mac (the control picture could not be read)") }
            }
            try await Task.sleep(for: .seconds(1))
        }
    }

    /// A one-page PDF holding only an image, as a scanner makes it.
    private func scan(_ name: String, size: NSSize = NSSize(width: 1240, height: 1754), rotation: Int = 0, _ draw: (NSSize) -> Void) -> URL {
        let image = NSImage(size: size); image.lockFocus(); NSColor.white.setFill(); NSRect(origin: .zero, size: size).fill(); draw(size); image.unlockFocus()
        let doc = PDFDocument(); let page = PDFPage(image: image)!; page.rotation = rotation; doc.insert(page, at: 0)
        let url = folder.appending(path: name + ".pdf"); XCTAssertTrue(doc.write(to: url)); return url
    }
    private func text(_ s: String, at p: NSPoint, size: CGFloat = 40) {
        (s as NSString).draw(at: p, withAttributes: [.font: NSFont.systemFont(ofSize: size), .foregroundColor: NSColor.black])
    }

    func testAPlainScannedPageIsRead() async throws {
        let url = scan("plain") { s in text("Retrieval practice strengthens memory", at: NSPoint(x: 100, y: s.height - 200)) }
        let (found, rotation) = try await patiently { try await ScanReader.read(pdf: url, page: 0) }
        XCTAssertTrue(found.localizedCaseInsensitiveContains("retrieval practice"), found); XCTAssertEqual(rotation, 0)
    }

    func testARotatedScanIsReadAsItIsShown() async throws {
        let url = scan("rotated", rotation: 90) { s in
            let t = NSAffineTransform(); t.translateX(by: s.width - 200, yBy: 150); t.rotate(byDegrees: 90); t.concat()
            text("Spaced repetition beats cramming", at: .zero)
        }
        let (found, rotation) = try await patiently { try await ScanReader.read(pdf: url, page: 0) }
        XCTAssertEqual(rotation, 90)
        XCTAssertTrue(found.localizedCaseInsensitiveContains("spaced repetition"), found)
    }

    func testFoundWordsAreMarkedWhereTheyAreOnEveryTurnOfAPageAndTheFileIsNotChanged() throws {
        // A word near the top left of the page as shown, whichever way the file turns it.
        let place = PageRect(left: 0.1, top: 0.15, right: 0.4, bottom: 0.2)
        for turn in [0, 90, 180, 270] {
            let url = scan("turn\(turn)", rotation: turn) { _ in }, before = try Data(contentsOf: url), holder = Pages()
            /// Where the page as shown is yellow, as fractions from its top left. Drawn with the call the page view makes; a thumbnail leaves Folio's marks out.
            func marked(_ rects: [PageRect]) throws -> PageRect? {
                let doc = try XCTUnwrap(PDFDocument(url: url)); doc.delegate = holder
                let page = try XCTUnwrap(doc.page(at: 0) as? MarkedPage); page.found = rects
                let shown = PageMap(page).shown, w = 200, h = Int((200 * shown.height / shown.width).rounded())
                let c = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
                c.setFillColor(CGColor(gray: 1, alpha: 1)); c.fill(CGRect(x: 0, y: 0, width: w, height: h)); c.scaleBy(x: CGFloat(w) / shown.width, y: CGFloat(h) / shown.height)
                page.draw(with: .cropBox, to: c)
                let r = NSBitmapImageRep(cgImage: c.makeImage()!)
                var l = Int.max, t = Int.max, right = -1, low = -1
                for y in 0..<r.pixelsHigh { for x in 0..<r.pixelsWide { if let c = r.colorAt(x: x, y: y)?.usingColorSpace(.sRGB), c.blueComponent < 0.75, c.redComponent > 0.85 { l = min(l, x); t = min(t, y); right = max(right, x); low = max(low, y) } } }
                return right < 0 ? nil : PageRect(left: Double(l) / Double(r.pixelsWide), top: Double(t) / Double(r.pixelsHigh), right: Double(right + 1) / Double(r.pixelsWide), bottom: Double(low + 1) / Double(r.pixelsHigh))
            }
            XCTAssertNil(try marked([]), "turn \(turn): nothing is marked without a search")
            let m = try XCTUnwrap(try marked([place]), "turn \(turn): marked")
            for (found, wanted) in [(m.left, place.left), (m.top, place.top), (m.right, place.right), (m.bottom, place.bottom)] { XCTAssertEqual(found, wanted, accuracy: 0.02, "turn \(turn): \(m)") }
            XCTAssertEqual(try Data(contentsOf: url), before)
        }
    }
    /// PDFKit draws pages on its own threads from copies it makes itself, which Swift never initialized.
    func testACopyPDFKitMakesOfAPageDrawsWithAndWithoutMarks() throws {
        let holder = Pages(), doc = try XCTUnwrap(PDFDocument(url: scan("copied") { _ in })); doc.delegate = holder
        let page = try XCTUnwrap(doc.page(at: 0) as? MarkedPage); page.found = [PageRect(left: 0.1, top: 0.1, right: 0.2, bottom: 0.2)]
        let copy = try XCTUnwrap(page.copy() as? MarkedPage)
        let c = try XCTUnwrap(CGContext(data: nil, width: 50, height: 50, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
        copy.draw(with: .cropBox, to: c); _ = copy.found; copy.found = page.found; XCTAssertEqual(copy.found.count, 1); copy.draw(with: .cropBox, to: c)
    }
    func testNoWordsIsOnlyBelievedFromARecognizerThatReadsTheControlPicture() async throws {
        let picture = try XCTUnwrap(CGContext(data: nil, width: 8, height: 8, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)?.makeImage())
        let words = [("Reading this page", CGRect(x: 0, y: 0, width: 1, height: 1))]
        // Nothing anywhere and no error, as seen on a busy Mac; an error on the control; an error on the page.
        struct Busy: Error {}
        for (n, broken) in [{ _ in [] }, { i in if i === picture { return [] }; throw Busy() }, { _ in throw Busy() }].enumerated() as EnumeratedSequence<[Recognizer.Reader]> {
            do { _ = try await Recognizer.sure(picture, read: broken); XCTFail("case \(n) was believed") } catch is Recognizer.Unavailable {} catch { XCTFail("case \(n) blamed the picture: \(error)") }
        }
        do { _ = try await Recognizer.sure(picture) { if $0 === picture { throw Busy() }; return words }; XCTFail("a failure was believed") } catch is Busy {} catch { XCTFail("recognition works, so it is this picture: \(error)") }
        let blank = try await Recognizer.sure(picture) { $0 === picture ? [] : words }; XCTAssertTrue(blank.isEmpty, "a working recognizer is believed")
        var asked = 0
        let found = try await Recognizer.sure(picture) { _ in asked += 1; return words }; XCTAssertEqual([found.count, asked], [1, 1], "no second read when there are words")
    }
    func testAPaperThatCannotBeOpenedIsNotABlankPage() async {
        let bad = folder.appending(path: "bad.pdf"); try? Data("not a pdf".utf8).write(to: bad)
        for (url, page) in [(bad, 0), (folder.appending(path: "none.pdf"), 0), (scan("short") { _ in }, 9)] {
            do { _ = try await ScanReader.place(pdf: url, page: page); XCTFail("\(url.lastPathComponent) was read") } catch {}
        }
    }
    func testAFailedReadIsTriedAgainAndNeverRememberedAsAPageWithoutWords() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        for n in ["one", "two"] { let _: Nothing? = try await l.call("import", ["path": .string(scan(n) { s in text(n, at: NSPoint(x: 100, y: s.height - 200)) }.path)]) }
        struct Count: Decodable { let count: Int }
        func kept() async throws -> Int { let c: Count = try await l.call("readingsCount"); return c.count }
        let start = Date(), health = RecognitionHealth(), reader = ScanReader(library: l, health: health)
        struct Busy: Error {}
        var calls = 0
        let none = await reader.step(now: start) { _, _ in calls += 1; throw Busy() }
        let first = try await kept(); XCTAssertEqual([none, first, calls], [0, 0, 2], "both failed, nothing is remembered")
        var bad: URL?
        let soon = await reader.step(now: start.addingTimeInterval(60)) { _, _ in calls += 1; return ([], 0) }; XCTAssertEqual([soon, calls], [0, 2], "not again within minutes")
        for n in 1...3 { _ = await reader.step(now: start.addingTimeInterval(Double(n) * 1200)) { url, _ in if bad == nil { bad = url }; if url == bad { throw Busy() }; return ([("winter counts", CGRect(x: 0.1, y: 0.5, width: 0.5, height: 0.1))], 0) } }
        let second = try await kept(); XCTAssertEqual(second, 1, "one page that keeps failing does not hold up the other")
        // After a restart it is tried once more; a page that really has no words is then remembered as read.
        let again = await ScanReader(library: l, health: health).step { _, _ in ([], 0) }; let third = try await kept(); XCTAssertEqual([again, third], [1, 2])
        _ = await l.close()
    }
    func testWhileRecognitionIsDownBothReadersRestLongerEachTimeAndNoPageIsBlamed() async throws {
        XCTAssertEqual((1...7).map { RecognitionHealth.rest(after: $0) / 60 }, [1, 2, 4, 8, 16, 30, 30])
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        let _: Nothing? = try await l.call("demo")
        for n in ["one", "two"] { let _: Nothing? = try await l.call("import", ["path": .string(scan(n) { s in text(n, at: NSPoint(x: 100, y: s.height - 200)) }.path)]) }
        let health = RecognitionHealth(), reader = ScanReader(library: l, health: health); var now = Date(), calls = 0
        XCTAssertNil(health.message)
        for minutes in [1.0, 2, 4, 8, 16, 30] {
            let read = await reader.step(now: now) { _, _ in calls += 1; throw Recognizer.Unavailable() }; XCTAssertEqual(read, 0)
            XCTAssertEqual(health.next, now.addingTimeInterval(minutes * 60)); XCTAssertTrue(try XCTUnwrap(health.message).contains("nothing was marked as read")); XCTAssertTrue(try XCTUnwrap(health.message).contains(RecognitionHealth.advice))
            let early = now.addingTimeInterval(minutes * 60 - 1)
            let scans = await reader.step(now: early) { _, _ in calls += 1; return ([], 0) }, ink = await InkReader.step(l, health: health, now: early) { _ in calls += 1; return "" }
            XCTAssertEqual([scans, ink], [0, 0], "both rest"); now = now.addingTimeInterval(minutes * 60)
        }
        XCTAssertEqual(calls, 6, "one picture each time, not the whole queue")
        // It works again: both pages are still waiting, however often it was down, and the notice goes.
        let back = await reader.step(now: now) { _, _ in ([("winter counts", CGRect(x: 0.1, y: 0.5, width: 0.5, height: 0.1))], 0) }
        XCTAssertEqual(back, 2); XCTAssertNil(health.message)
        _ = await l.close()
    }
    func testAReadLineKnowsItsPlaceOnTheTurnedPage() async throws {
        let url = scan("place", rotation: 90) { s in
            let t = NSAffineTransform(); t.translateX(by: s.width - 200, yBy: 150); t.rotate(byDegrees: 90); t.concat()
            text("Spaced repetition beats cramming", at: .zero)
        }
        let (lines, _) = try await patiently { try await ScanReader.place(pdf: url, page: 0) }
        let place = ScanReader.shown(try XCTUnwrap(lines.first { $0.0.localizedCaseInsensitiveContains("spaced") }).1)
        // Written 150 of 1754 from one edge and 200 of 1240 from the other.
        XCTAssertEqual(place.left, 150.0 / 1754, accuracy: 0.02); XCTAssertTrue(place.top > 0.78 && place.bottom < 0.87, "\(place)")
    }
    /// A poster is drawn no larger than it needs to be, and a place on it is still the same place, whichever way the file turns it.
    func testAVeryLargePageIsDrawnWithinTheLimitAndPlacesStayWhereTheyAre() throws {
        let word = CGRect(x: 400, y: 3000, width: 800, height: 400)
        for turn in [0, 90, 180, 270] {
            let url = folder.appending(path: "poster\(turn).pdf"); var sheet = CGRect(x: 0, y: 0, width: 6000, height: 4000)
            let pdf = try XCTUnwrap(CGContext(url as CFURL, mediaBox: &sheet, nil)); pdf.beginPDFPage(nil); pdf.setFillColor(CGColor(gray: 0, alpha: 1)); pdf.fill(word); pdf.endPDFPage(); pdf.closePDF()
            if turn != 0 { let doc = try XCTUnwrap(PDFDocument(url: url)); doc.page(at: 0)?.rotation = turn; XCTAssertTrue(doc.write(to: url)) }
            let picture = try ScanReader.picture(pdf: url, page: 0), image = picture.image
            XCTAssertEqual(picture.rotation, turn); XCTAssertLessThanOrEqual(CGFloat(max(image.width, image.height)), ScanReader.longSide)
            // Looked at small, on white: where the dark part is, as fractions from the top left of the page as shown.
            let w = 300, h = Int((300 * Double(image.height) / Double(image.width)).rounded())
            let c = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue))
            c.setFillColor(gray: 1, alpha: 1); c.fill(CGRect(x: 0, y: 0, width: w, height: h)); c.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
            let bytes = try XCTUnwrap(c.data).assumingMemoryBound(to: UInt8.self)
            var xs: [Int] = [], ys: [Int] = []
            for y in 0..<h { for x in 0..<w where bytes[y * w + x] < 128 { xs.append(x); ys.append(y) } }
            let page = try XCTUnwrap(PDFDocument(url: url)?.page(at: 0)), there = PageMap(page).fraction(word)
            XCTAssertEqual(Double(try XCTUnwrap(xs.min())) / Double(w), there.left, accuracy: 0.02, "\(turn)"); XCTAssertEqual(Double(try XCTUnwrap(xs.max()) + 1) / Double(w), there.right, accuracy: 0.02, "\(turn)")
            XCTAssertEqual(Double(try XCTUnwrap(ys.min())) / Double(h), there.top, accuracy: 0.02, "\(turn)"); XCTAssertEqual(Double(try XCTUnwrap(ys.max()) + 1) / Double(h), there.bottom, accuracy: 0.02, "\(turn)")
        }
    }
    func testAPageIsDrawnAwayFromTheMainThread() async throws {
        final class Seen: @unchecked Sendable { private let lock = NSLock(); private var threads: [Bool] = []
            func note(_ main: Bool) { lock.withLock { threads.append(main) } }
            var all: [Bool] { lock.withLock { threads } } }
        struct Stop: Error {}
        let seen = Seen()
        do { _ = try await ScanReader.place(pdf: folder.appending(path: "any.pdf"), page: 0) { _, _ in seen.note(Thread.isMainThread); throw Stop() }; XCTFail("It was not drawn with this") } catch is Stop {}
        XCTAssertEqual(seen.all, [false])
    }
    private final class Pages: NSObject, PDFDocumentDelegate { func classForPage() -> AnyClass { MarkedPage.self } }

    func testATwoColumnPageIsReadOneColumnAtATime() async throws {
        let url = scan("columns") { s in
            text("Reading in two columns", at: NSPoint(x: 330, y: s.height - 140), size: 44)
            for (i, w) in ["first", "second", "third", "fourth", "fifth"].enumerated() {
                let y = s.height - 300 - CGFloat(i) * 110
                text("Alpha \(w) line", at: NSPoint(x: 90, y: y)); text("Beta \(w) line", at: NSPoint(x: 700, y: y))
            }
        }
        let lines = (try await patiently { try await ScanReader.read(pdf: url, page: 0) }).0.components(separatedBy: "\n")
        let alphas = lines.indices.filter { lines[$0].localizedCaseInsensitiveContains("alpha") }, betas = lines.indices.filter { lines[$0].localizedCaseInsensitiveContains("beta") }
        XCTAssertEqual(alphas.count, 5, lines.joined(separator: " | ")); XCTAssertEqual(betas.count, 5, lines.joined(separator: " | "))
        XCTAssertLessThan(try XCTUnwrap(alphas.max()), try XCTUnwrap(betas.min()), "the whole left column comes first: \(lines)")
        XCTAssertTrue(lines.first?.localizedCaseInsensitiveContains("two columns") == true, "the heading above both columns stays first: \(lines)")
    }

    func testABlankPageAndADiagramYieldNoWords() async throws {
        let blank = scan("blank") { _ in }
        let empty = (try await patiently { try await ScanReader.read(pdf: blank, page: 0) }).0
        XCTAssertEqual(empty, "")
        let diagram = scan("diagram") { s in
            NSColor.black.setStroke()
            for i in 0..<4 { let r = NSBezierPath(ovalIn: NSRect(x: 150 + CGFloat(i) * 250, y: s.height / 2, width: 160, height: 160)); r.lineWidth = 6; r.stroke() }
            let p = NSBezierPath(); p.move(to: NSPoint(x: 100, y: 300)); p.line(to: NSPoint(x: 1100, y: 900)); p.lineWidth = 8; p.stroke()
        }
        let found = (try await patiently { try await ScanReader.read(pdf: diagram, page: 0) }).0
        XCTAssertFalse(found.split(whereSeparator: { !$0.isLetter }).contains { $0.count >= 3 }, "no words invented from shapes: \(found)")
    }

    func testReadingOrderFallsBackToTopToBottomWithoutColumns() {
        let lines: [(String, CGRect)] = [("second", CGRect(x: 0.1, y: 0.5, width: 0.8, height: 0.05)), ("first", CGRect(x: 0.1, y: 0.8, width: 0.8, height: 0.05))]
        XCTAssertEqual(ScanReader.ordered(lines), "first\nsecond")
    }
}
