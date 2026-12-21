import Foundation

/// Whether macOS text recognition works at the moment, for everything here that reads by itself. While it does not,
/// both readers rest together, for longer each time, and no page or line is held to have been read or to be at fault.
@MainActor final class RecognitionHealth: ObservableObject {
    /// macOS prepares its reading model once and keeps it in a cache. The app that prepared it can fail until it is opened again,
    /// and on a nearly full disk the cache does not last, so every start is like the first.
    nonisolated static let advice = "Quitting and reopening Folio can help. So can freeing up storage if this Mac is nearly full."
    static let shared = RecognitionHealth()
    @Published private(set) var next: Date?
    private var times = 0
    /// One minute, then two, four and so on, at most half an hour.
    static func rest(after times: Int) -> TimeInterval { 60 * min(30, pow(2, Double(max(1, times) - 1))) }
    func resting(_ now: Date) -> Bool { next.map { now < $0 } ?? false }
    func failed(_ now: Date) { times += 1; next = now.addingTimeInterval(Self.rest(after: times)) }
    func worked() { times = 0; if next != nil { next = nil } }
    /// What Settings says while reading waits; nil while it works.
    var message: String? {
        next.map { "macOS text recognition isn\u{2019}t working right now. What is still to be read is waiting, and nothing was marked as read. Folio tries again by itself, next at about \($0.formatted(date: .omitted, time: .shortened)). \(Self.advice)" }
    }
}
