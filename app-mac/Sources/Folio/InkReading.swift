import AppKit
import Vision

/// Handwriting search on the Mac, off until the person turns it on. Lines of ink that nobody has transcribed are
/// read with on-device Vision, a few at a time. What it reads stays on this Mac, beside the library and not in it:
/// it is never synced, backed up or written into a note, and a reviewed transcript always wins over it.
@MainActor final class InkReader {
    static var enabled: Bool { get { Preferences.store.bool(forKey: "readInk") } set { Preferences.store.set(newValue, forKey: "readInk"); if newValue { App.shared.inkReader.start() } } }
    static let recognizer = "vision-ink-\(VNRecognizeTextRequest.currentRevision)"
    struct Queue: Decodable { let lines: [Line]; struct Line: Decodable { let key, image: String } }

    private let library: Library
    private var task: Task<Void, Never>?
    init(library: Library) { self.library = library }

    func start() {
        guard task == nil else { return }
        task = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, Self.enabled, library.state == .ready else { try? await Task.sleep(for: .seconds(30)); continue }
                let read = await Self.step(library)
                // Nothing waiting: look again in a minute. Otherwise leave room between batches for writing.
                try? await Task.sleep(for: read == 0 ? .seconds(60) : .milliseconds(600))
            }
        }
    }
    /// Reads the next few lines and returns how many were read. A line the recognizer failed on is asked for again.
    static func step(_ library: Library, health: RecognitionHealth = .shared, now: Date = Date(), read: (Data) async throws -> String = InkReader.line) async -> Int {
        guard !health.resting(now) else { return 0 }
        guard let queue: Queue = try? await library.call("inkQueue", ["ink": .string(recognizer), "limit": .int(6)]), !queue.lines.isEmpty else { return 0 }
        var out: [JSON] = []
        for l in queue.lines {
            guard let image = Data(base64Encoded: l.image) else { continue }
            let text: String
            do { text = try await read(image) } catch is Recognizer.Unavailable { health.failed(now); break } catch { continue }
            health.worked()
            out.append(.object(["key": .string(l.key), "text": .string(text)]))
        }
        guard !out.isEmpty else { return 0 }
        let _: Nothing? = try? await library.call("inkReadings", ["ink": .string(recognizer), "readings": .array(out)])
        return out.count
    }
    static func line(_ image: Data) async throws -> String {
        guard let picture = NSBitmapImageRep(data: image)?.cgImage else { return "" }
        return try await Recognizer.sure(picture).map(\.0).joined(separator: " ")
    }
}
