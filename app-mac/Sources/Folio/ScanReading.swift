import AppKit
import PDFKit
import Vision

/// F2 on the Mac: reads scanned PDF pages (pages with no text of their own) with on-device Vision, only
/// when the person turned it on. Readings stay on this Mac, are never written into the PDF or the note,
/// and are searched with their source named. Reviewing a page (Recognize Page) is still how text becomes
/// part of the document.
@MainActor final class ScanReader {
    static var enabled: Bool { get { Preferences.store.bool(forKey: "readScans") } set { Preferences.store.set(newValue, forKey: "readScans"); if newValue { App.shared.scans.start() } } }
    static let recognizer = "vision-\(VNRecognizeTextRequest.currentRevision)"
    private struct Queue: Decodable { let pages: [Page]; struct Page: Decodable { let id: String; let page: Int; let hash: String; let pdf: String } }

    private let library: Library
    private var task: Task<Void, Never>?
    private let health: RecognitionHealth
    init(library: Library, health: RecognitionHealth = .shared) { self.library = library; self.health = health }

    /// Runs while reading is on; one page at a time, with pauses, so writing and reading never wait on it.
    func start() {
        guard task == nil else { return }
        task = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, Self.enabled, library.state == .ready else { try? await Task.sleep(for: .seconds(30)); continue }
                let read = await step()
                try? await Task.sleep(for: read == 0 ? .seconds(60) : .milliseconds(400))
            }
        }
    }
    /// Pages that failed although recognition works, since the app started: how often, and when to try again. After
    /// three tries a page waits for the next start, so one bad page never holds up the rest.
    private var failed: [String: (times: Int, again: Date)] = [:]
    /// Reads the next pages and returns how many were read. Nothing is remembered for a page that was not.
    func step(now: Date = Date(), read: (URL, Int) async throws -> ([(String, CGRect)], Int) = { try await ScanReader.place(pdf: $0, page: $1) }) async -> Int {
        guard !health.resting(now) else { return 0 }
        func waits(_ key: String) -> Bool { failed[key].map { $0.times >= 3 || now < $0.again } ?? false }
        guard let queue: Queue = try? await library.call("readingQueue", ["recognizer": .string(Self.recognizer), "limit": .int(2 + failed.keys.filter(waits).count)]) else { return 0 }
        var done = 0
        for p in queue.pages {
            let key = "\(p.hash) \(p.page)"
            guard !Task.isCancelled, !waits(key) else { continue }
            let lines: [(String, CGRect)], rotation: Int
            do { (lines, rotation) = try await read(URL(fileURLWithPath: p.pdf), p.page) }
            catch is Recognizer.Unavailable { health.failed(now); return done }
            catch { let times = (failed[key]?.times ?? 0) + 1; failed[key] = (times, now.addingTimeInterval(300 * Double(times))); continue }
            health.worked()
            let _: Nothing? = try? await library.call("pageReading", ["hash": .string(p.hash), "page": .int(p.page),
                "rotation": .int(rotation), "recognizer": .string(Self.recognizer), "text": .string(lines.map(\.0).joined(separator: "\n")),
                "rects": .array(lines.map { Self.shown($0.1).json })])
            failed[key] = nil; done += 1
        }
        return done
    }

    /// The words on one page as displayed (rotation applied), in reading order, and the page's rotation.
    static func read(pdf url: URL, page index: Int) async throws -> (String, Int) {
        let (lines, rotation) = try await place(pdf: url, page: index)
        return (lines.map(\.0).joined(separator: "\n"), rotation)
    }
    /// Vision counts from the bottom left; Folio's places on a page count from the top left of the page as shown.
    static func shown(_ box: CGRect) -> PageRect {
        func unit(_ v: CGFloat) -> Double { Double(min(1, max(0, v))) }
        return PageRect(left: unit(box.minX), top: unit(1 - box.maxY), right: unit(box.maxX), bottom: unit(1 - box.minY))
    }
    /// The same, line by line with each line's place. The page is drawn away from the main thread, so typing never waits for it.
    static func place(pdf url: URL, page index: Int, draw: @escaping @Sendable (URL, Int) throws -> Picture = { try ScanReader.picture(pdf: $0, page: $1) }) async throws -> ([(String, CGRect)], Int) {
        let drawn = try await Task.detached(priority: .utility) { try draw(url, index) }.value
        return (inOrder(try await Recognizer.sure(drawn.image)), drawn.rotation)
    }
    /// A page as shown, ready to be read. The image is never changed after it is made.
    struct Picture: @unchecked Sendable { let image: CGImage; let rotation: Int }
    /// The longest side of a drawn page, in pixels. A poster at the usual scale would take hundreds of megabytes.
    nonisolated static let longSide: CGFloat = 4096
    /// Width and height shrink together, and places are fractions of the page, so they are the same at every scale.
    nonisolated static func picture(pdf url: URL, page index: Int) throws -> Picture {
        guard let doc = PDFDocument(url: url), let page = doc.page(at: index) else { throw Recognizer.NotRead() }
        let box = page.bounds(for: .cropBox), scale = min(2.5, longSide / max(box.width, box.height, 1))
        let upright = page.rotation % 180 == 0 ? box.size : NSSize(width: box.height, height: box.width)
        let image = page.thumbnail(of: NSSize(width: upright.width * scale, height: upright.height * scale), for: .cropBox)
        guard let cg = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { throw Recognizer.NotRead() }
        return Picture(image: cg, rotation: page.rotation)
    }

    /// Reading order: on a two-column page the whole left column comes before the right one, with headings
    /// that span both columns kept above them and footers below. Otherwise top to bottom.
    static func ordered(_ lines: [(String, CGRect)]) -> String { inOrder(lines).map(\.0).joined(separator: "\n") }
    static func inOrder(_ lines: [(String, CGRect)]) -> [(String, CGRect)] {
        let down: ((String, CGRect), (String, CGRect)) -> Bool = { $0.1.midY != $1.1.midY ? $0.1.midY > $1.1.midY : $0.1.minX < $1.1.minX }
        let left = lines.filter { $0.1.maxX <= 0.52 }, right = lines.filter { $0.1.minX >= 0.48 }
        guard left.count >= 3, right.count >= 3, Double(left.count + right.count) >= Double(lines.count) * 0.7 else {
            return lines.sorted(by: down)
        }
        let spanning = lines.filter { $0.1.maxX > 0.52 && $0.1.minX < 0.48 }
        let top = (left + right).map(\.1.maxY).max() ?? 1
        let above = spanning.filter { $0.1.midY >= top }, below = spanning.filter { $0.1.midY < top }
        return (above.sorted(by: down) + left.sorted(by: down) + right.sorted(by: down) + below.sorted(by: down))
    }
}
