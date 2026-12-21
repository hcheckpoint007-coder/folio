import SwiftUI

/// The person's own ChatGPT plan, used the way OpenAI documents for apps installed on their own computer. They sign in
/// and agree in their browser; the account is kept whole in this Mac's keychain and nowhere else, and is never synced.
@MainActor enum PlanAccount {
    struct Held: Decodable { let account, access, email: String }
    private struct Models: Decodable { struct One: Decodable { let id, name: String }; let models: [One] }
    private static var renewing: Task<Held, Error>?
    /// A renewed account the keychain would not take. The old one no longer works, so this is used until it is saved or Folio quits.
    private static var unsaved: String?

    /// An opaque name for this installation, as the sign-in asks for. It says nothing about the person or the Mac.
    static var host: String {
        if let h = Preferences.store.string(forKey: "planHost") { return h }
        let h = "urn:uuid:" + UUID().uuidString.lowercased(); Preferences.store.set(h, forKey: "planHost"); return h
    }
    /// The account, renewed when it is about to end. One renewal at a time: each one makes the last refresh token useless.
    static func fresh(_ library: Library) async throws -> Held {
        if let r = renewing { return try await r.value }
        guard let kept = unsaved ?? KeyStore.read(.plan) else { throw HelperError(code: "key", message: "Sign in with ChatGPT first.") }
        let t = Task { () throws -> Held in
            let h: Held = try await library.call("planFresh", ["account": .string(kept)], timeout: 180)
            if h.account != kept || unsaved != nil { do { try KeyStore.save(h.account, for: .plan); unsaved = nil } catch { unsaved = h.account } }
            return h
        }
        renewing = t; defer { renewing = nil }
        return try await t.value
    }
    static func models(_ library: Library) async throws -> [(id: String, name: String)] {
        let h = try await fresh(library); let m: Models = try await library.call("planModels", ["account": .string(h.account)], timeout: 40)
        if Provider.plan.model.isEmpty, let first = m.models.first { Provider.plan.model = first.id }
        return m.models.map { ($0.id, $0.name) }
    }
    static func signOut(_ library: Library) async {
        struct Ended: Decodable { let ended: Bool }
        // A renewal under way would otherwise put the account back.
        if let r = renewing { _ = try? await r.value }
        if let kept = unsaved ?? KeyStore.read(.plan) { _ = try? await library.call("planEnd", ["account": .string(kept)], timeout: 40) as Ended }
        KeyStore.remove(.plan); unsaved = nil; Provider.plan.model = ""
    }
    static let manage = URL(string: "https://chatgpt.com/settings/usage")!
}

@MainActor @Observable final class PlanSignIn {
    private(set) var waiting = false
    private(set) var problem: String?
    private var task: Task<Void, Never>?
    func start(_ library: Library, open: @escaping (URL) -> Void = { NSWorkspace.shared.open($0) }, save: @escaping (String) throws -> Void = { try KeyStore.save($0, for: .plan) }, done: @escaping () -> Void) {
        guard !waiting else { return }
        waiting = true; problem = nil
        task = Task {
            do {
                guard await OutsideAI.ask(library) else { waiting = false; return }
                let h: PlanAccount.Held = try await library.call("planSignIn", ["host": .string(PlanAccount.host)], timeout: 620) { part in
                    if let t = part.text, let page = URL(string: t), page.scheme == "https", page.host == "auth.openai.com" { DispatchQueue.main.async { open(page) } }
                }
                try save(h.account); NSApp?.activate(ignoringOtherApps: true); waiting = false
                _ = try? await PlanAccount.models(library)
                done()
            } catch { waiting = false; problem = (error as? HelperError)?.code == "cancelled" || error is CancellationError ? nil : error.localizedDescription }
        }
    }
    func cancel() { task?.cancel() }
}

struct PlanButton: View {
    let library: Library; let done: () -> Void
    @State private var signIn = PlanSignIn()
    @State private var first = false
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if signIn.waiting { HStack { ProgressView().controlSize(.small); Text("Finish in your browser\u{2026}").foregroundStyle(.secondary); Button("Cancel") { signIn.cancel() } } }
            else { Button("Continue with ChatGPT") { signIn.start(library) { first = true } }.buttonStyle(.borderedProminent) }
            if let problem = signIn.problem { Text(problem).foregroundStyle(.folioDanger).fixedSize(horizontal: false, vertical: true) }
            Text("Uses the ChatGPT Plus or Pro plan you already have. There\u{2019}s no key and no separate bill, and if your plan can\u{2019}t be used, nothing else is charged.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
        .alert("You\u{2019}re using your ChatGPT plan", isPresented: $first) { Button("Got it") { done() } } message: { Text("What you send with Folio counts toward your plan\u{2019}s limits. You can set a limit for Folio, or end its access, in ChatGPT under Settings, Usage.") }
    }
}
