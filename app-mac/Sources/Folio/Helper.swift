import Foundation

/// A request value. Keeps call sites short without giving up typed encoding.
enum JSON: Encodable, ExpressibleByStringLiteral, ExpressibleByBooleanLiteral, ExpressibleByIntegerLiteral,
           ExpressibleByArrayLiteral, ExpressibleByDictionaryLiteral, ExpressibleByFloatLiteral {
    case string(String), bool(Bool), int(Int), double(Double), array([JSON]), object([String: JSON])
    init(stringLiteral value: String) { self = .string(value) }
    init(booleanLiteral value: Bool) { self = .bool(value) }
    init(integerLiteral value: Int) { self = .int(value) }
    init(floatLiteral value: Double) { self = .double(value) }
    init(arrayLiteral elements: JSON...) { self = .array(elements) }
    init(dictionaryLiteral elements: (String, JSON)...) { self = .object(Dictionary(elements) { $1 }) }
    init(_ strings: [String]) { self = .array(strings.map(JSON.string)) }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .string(let v): try c.encode(v)
        case .bool(let v): try c.encode(v)
        case .int(let v): try c.encode(v)
        case .double(let v): try c.encode(v)
        case .array(let v): try c.encode(v)
        case .object(let v): try c.encode(v)
        }
    }
}

struct HelperError: LocalizedError, Equatable {
    var code: String
    var message: String
    var errorDescription: String? { message }
    static let gone = HelperError(code: "gone", message: "The library stopped responding. Folio is reopening it.")
    static let late = HelperError(code: "timeout", message: "The library is taking too long to answer. This change may not be saved yet. Your text is still here.")
}

struct Nothing: Codable {}

/// The process that owns the library. Messages are length-prefixed JSON over two pipes.
/// Nothing here opens the database, and no network port is involved.
final class Helper: @unchecked Sendable {
    static let version = 1
    private struct Request: Encodable { let v = Helper.version; let id: Int; let op: String; let p: JSON }
    private struct Envelope: Decodable { let id: Int?; let ok: Bool?; let code: String?; let error: String?; let event: String?; let part: Part? }
    struct Part: Decodable { let text: String?; var answer: AnswerDoc?; var says: String? }
    private struct Result<T: Decodable>: Decodable { let r: T }
    private final class Waiting { let finish: (Swift.Result<Data, HelperError>) -> Void; let part: ((Part) -> Void)?
        init(finish: @escaping (Swift.Result<Data, HelperError>) -> Void, part: ((Part) -> Void)?) { self.finish = finish; self.part = part } }

    private let process = Process()
    private let input = Pipe(), output = Pipe()
    private let lock = NSLock()
    private let writing = DispatchQueue(label: "Folio library requests")
    private var waiting: [Int: Waiting] = [:]
    private var next = 1
    private var closed = false
    private(set) var failure: HelperError?
    /// Called on the main queue: an event name with its message, or nil when the process ended by itself.
    var onEvent: ((String, Data) -> Void)?
    var onExit: ((HelperError) -> Void)?

    init(profile: URL) throws {
        let launch = try Helper.command()
        process.executableURL = launch.executable
        process.currentDirectoryURL = launch.home
        process.arguments = launch.arguments + ["--profile", profile.path]
        process.environment = ["HOME": NSHomeDirectory(), "LANG": "en_US.UTF-8", "TMPDIR": NSTemporaryDirectory()]
        process.standardInput = input
        process.standardOutput = output
        process.standardError = FileHandle.standardError
        // A write after the process has gone must be an error here, not a signal that ends the app.
        signal(SIGPIPE, SIG_IGN)
        try process.run()
        Thread.detachNewThread { [weak self, handle = output.fileHandleForReading] in self?.read(handle) }
    }

    /// The packaged app carries its own runtime. A development build can point at an installed one.
    private static func command() throws -> (executable: URL, arguments: [String], home: URL) {
        let home = ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"].map { URL(fileURLWithPath: $0) }
            ?? Bundle.main.resourceURL?.appendingPathComponent("Library")
        guard let home, FileManager.default.isExecutableFile(atPath: home.appendingPathComponent("runtime/bin/java").path) else {
            throw HelperError(code: "missing", message: "This copy of Folio is incomplete. Download it again.")
        }
        var flags = ["-XX:+DisplayVMOutputToStderr", "-Xlog:disable", "-Xlog:all=warning:stderr", "-XX:+UseSerialGC", "-Xms32m", "-Xmx1400m", "-XX:TieredStopAtLevel=1", "-Xshare:auto",
                     // JNA would otherwise unpack its library into a temporary folder, which the App Sandbox does not let it load.
                     "-Djava.awt.headless=true", "-Dapple.awt.UIElement=true", "-Djna.nosys=false"]
        // A fixed order and names relative to the library folder, which the process runs in. The class archive made
        // when the app was packaged records the same names, so the runtime checks it against these very jars: it is
        // used wherever the app is put, and is ignored, never trusted, if a jar beside it is not the one it was made from.
        let lib = home.appendingPathComponent("lib")
        let jars = ((try? FileManager.default.contentsOfDirectory(atPath: lib.path)) ?? []).filter { $0.hasSuffix(".jar") }.sorted { $0.utf8.lexicographicallyPrecedes($1.utf8) }.map { "lib/" + $0 }
        if FileManager.default.fileExists(atPath: home.appendingPathComponent("folio.jsa").path) { flags.append("-XX:SharedArchiveFile=folio.jsa") }
        return (home.appendingPathComponent("runtime/bin/java"),
                flags + ["-cp", jars.joined(separator: ":"), "studio.folio.desktop.HelperKt"], home)
    }

    var processIdentifier: Int32 { process.processIdentifier }

    func call<T: Decodable>(_ op: String, _ p: JSON = [:], timeout: TimeInterval = 60, as type: T.Type = T.self,
                            part: ((Part) -> Void)? = nil) async throws -> T {
        let id = lock.withLock { defer { next += 1 }; return next }
        let data: Data = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data, Error>) in
                let entry = Waiting(finish: { continuation.resume(with: $0.mapError { $0 as Error }) }, part: part)
                let refused = lock.withLock { () -> Bool in if closed { return true }; waiting[id] = entry; return false }
                if refused { continuation.resume(throwing: HelperError.gone); return }
                send(Request(id: id, op: op, p: p))
                if Task.isCancelled { cancel(id) }
                DispatchQueue.global().asyncAfter(deadline: .now() + timeout) { [weak self] in
                    guard let self, let entry = self.take(id) else { return }
                    self.send(Request(id: 0, op: "cancel", p: ["target": .int(id)]))
                    entry.finish(.failure(.late))
                }
            }
        } onCancel: { cancel(id) }
        do { return try JSONDecoder().decode(Result<T>.self, from: data).r }
        catch { throw HelperError(code: "decode", message: "The library sent an answer this version cannot read.") }
    }

    private func cancel(_ id: Int) { send(Request(id: 0, op: "cancel", p: ["target": .int(id)])) }
    private func take(_ id: Int) -> Waiting? { lock.withLock { waiting.removeValue(forKey: id) } }

    /// A request that cannot be sent is answered here at once, so nothing waits half a minute for a reply that cannot come.
    private func send(_ request: Request) {
        guard let body = try? JSONEncoder().encode(request) else {
            take(request.id)?.finish(.failure(HelperError(code: "request", message: "That could not be sent to the library. Nothing was changed.")))
            return
        }
        writing.async { [weak self, input] in
            var size = UInt32(body.count).bigEndian
            let frame = Data(bytes: &size, count: 4) + body
            do { try input.fileHandleForWriting.write(contentsOf: frame) }
            catch { self?.take(request.id)?.finish(.failure(.gone)) }
        }
    }

    private func read(_ handle: FileHandle) {
        func bytes(_ count: Int) -> Data? {
            var data = Data(capacity: count)
            while data.count < count {
                guard let next = try? handle.read(upToCount: count - data.count), !next.isEmpty else { return nil }
                data.append(next)
            }
            return data
        }
        while let head = bytes(4) {
            let size = head.reduce(0) { $0 << 8 | Int($1) }
            guard size > 1, size <= 64 << 20, let body = bytes(size),
                  let message = try? JSONDecoder().decode(Envelope.self, from: body) else { break }
            if let event = message.event {
                if event == "failed" { failure = HelperError(code: message.code ?? "open", message: message.error ?? "") }
                DispatchQueue.main.async { self.onEvent?(event, body) }
            } else if let id = message.id {
                if let part = message.part { lock.withLock { waiting[id] }?.part?(part) }
                else if message.ok == true { take(id)?.finish(.success(body)) }
                else { take(id)?.finish(.failure(HelperError(code: message.code ?? "failed", message: message.error ?? "That did not finish."))) }
            }
        }
        let (left, expected) = lock.withLock { () -> ([Waiting], Bool) in
            defer { waiting = [:]; closed = true }
            return (Array(waiting.values), closed)
        }
        left.forEach { $0.finish(.failure(failure ?? .gone)) }
        if !expected { DispatchQueue.main.async { self.onExit?(self.failure ?? .gone) } }
    }

    /// Lets accepted work finish, then closes the pipe. The library is closed by its owner.
    func shutdown() async {
        let _: Nothing? = try? await call("bye", timeout: 40)
        lock.withLock { closed = true }
        writing.sync { try? input.fileHandleForWriting.close() }
        // Work the library already accepted is finished before it leaves. That is normally immediate.
        for _ in 0..<1500 where process.isRunning { try? await Task.sleep(for: .milliseconds(20)) }
        if process.isRunning { process.terminate() }
    }
    /// Ends a process whose library could not be opened in time. No writing was accepted from the app yet, so nothing is waited for.
    func stop() async {
        lock.withLock { closed = true }
        writing.async { [input] in try? input.fileHandleForWriting.close() }
        if process.isRunning { process.terminate() }
        for _ in 0..<250 where process.isRunning { try? await Task.sleep(for: .milliseconds(20)) }
        if process.isRunning { kill() }
        for _ in 0..<250 where process.isRunning { try? await Task.sleep(for: .milliseconds(20)) }
    }
    /// Test hook for an abrupt end, and the last resort of `stop`.
    func kill() { Darwin.kill(process.processIdentifier, SIGKILL) }
}
