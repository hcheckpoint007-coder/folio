import SwiftUI

/// Whether Folio itself may contact AI services. Off on a new Mac. Someone who had already connected one keeps it: that is
/// decided once, the first time this version opens, and written down, so saving a key later is never taken for permission.
@MainActor enum OutsideAI {
    static var allowed: Bool { Reports.mayGenerate && Preferences.store.object(forKey: "outsideAI") as? Bool ?? false }
    static func decide() { if Preferences.store.object(forKey: "outsideAI") == nil { Preferences.store.set([Provider.claude, .openai, .router].contains { KeyStore.has($0) }, forKey: "outsideAI") } }
    /// The library process refuses on its own until it is told otherwise, so forgetting to tell it means nothing is sent.
    static func tell(_ helper: Helper) async { struct Told: Decodable { let allowed: Bool }; _ = try? await helper.call("outside", ["allowed": .bool(allowed)]) as Told }
    static func set(_ on: Bool, _ library: Library) async { Preferences.store.set(on, forKey: "outsideAI"); if let h = library.helper { await tell(h) } }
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
