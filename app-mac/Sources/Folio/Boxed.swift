import Foundation

/// In the App Sandbox a file someone chooses is open to this app alone, not to the library process it started earlier. So the app carries files in and
/// out through a folder both may use. Outside the sandbox the library process reads and writes in place, as before.
enum Boxed {
    nonisolated(unsafe) static var on = ProcessInfo.processInfo.environment["APP_SANDBOX_CONTAINER_ID"] != nil

    private static func folder() throws -> URL {
        let f = FileManager.default.temporaryDirectory.appending(path: "folio-carry-\(UUID().uuidString)", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: f, withIntermediateDirectories: true); return f
    }

    /// Gives `use` a file the library process can read. The name stays, because it becomes the title.
    static func lend<T>(_ file: URL, _ use: (URL) async throws -> T) async throws -> T {
        guard on else { return try await use(file) }
        let f = try folder(); defer { try? FileManager.default.removeItem(at: f) }
        let copy = f.appending(path: file.lastPathComponent)
        try await Task.detached {
            let open = file.startAccessingSecurityScopedResource(); defer { if open { file.stopAccessingSecurityScopedResource() } }
            try FileManager.default.copyItem(at: file, to: copy)
        }.value
        return try await use(copy)
    }

    /// Lets `make` write where the library process can, then brings the finished file to `target`. A file already there is replaced only by a whole one.
    static func fetch<T>(_ target: URL, _ make: (URL) async throws -> T) async throws -> T {
        guard on else { return try await make(target) }
        let f = try folder(); defer { try? FileManager.default.removeItem(at: f) }
        let made = f.appending(path: target.lastPathComponent); let result = try await make(made)
        try await Task.detached {
            let files = FileManager.default
            guard files.fileExists(atPath: target.path) else { return try files.copyItem(at: made, to: target) }
            let beside = try files.url(for: .itemReplacementDirectory, in: .userDomainMask, appropriateFor: target, create: true); defer { try? files.removeItem(at: beside) }
            let whole = beside.appending(path: target.lastPathComponent); try files.copyItem(at: made, to: whole); _ = try files.replaceItemAt(target, withItemAt: whole)
        }.value
        return result
    }
}
