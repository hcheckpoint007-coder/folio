import SwiftUI

/// Whether Folio itself may contact AI services. Off until the person allows it in words; a saved key or sign-in is never
/// taken for permission. Earlier versions wrote down a yes for whoever had a key, which cannot be told from a real one, so
/// what they left counts for nothing and every Mac is asked once more. Keys and sign-ins stay where they are.
@MainActor enum OutsideAI {
    /// Written with every answer given since then. An answer without it is from an earlier version.
    private static let inWords = "outsideAIInWords"
    static var allowed: Bool { Reports.mayGenerate && Preferences.store.bool(forKey: inWords) && Preferences.store.object(forKey: "outsideAI") as? Bool ?? false }
    static func decide() { if !Preferences.store.bool(forKey: inWords) { write(false) } }
    private static func write(_ on: Bool) { Preferences.store.set(on, forKey: "outsideAI"); Preferences.store.set(true, forKey: inWords) }
    /// The library process refuses on its own until it is told otherwise, so forgetting to tell it means nothing is sent.
    static func tell(_ helper: Helper) async { struct Told: Decodable { let allowed: Bool }; _ = try? await helper.call("outside", ["allowed": .bool(allowed)]) as Told }
    static func set(_ on: Bool, _ library: Library) async { write(on); if let h = library.helper { await tell(h) } }
    /// Says what changes before anything does.
    static func ask(_ library: Library) async -> Bool {
        if allowed { return true }
        guard Reports.mayGenerate else { let a = NSAlert(); a.messageText = "This version of Folio has no generated answers."; a.runModal(); return false }
        let a = NSAlert(); a.messageText = "Let Folio contact AI services?"
        a.informativeText = "Folio would then send what you choose, when you press Send, to the account you connect. That account\u{2019}s limits or charges can apply. Nothing is sent in the background, and notes kept on this Mac are never included. You can turn this off again in Settings."
        a.addButton(withTitle: "Allow"); a.addButton(withTitle: "Cancel")
        guard a.runModal() == .alertFirstButtonReturn else { return false }
        await set(true, library); return true
    }
}
