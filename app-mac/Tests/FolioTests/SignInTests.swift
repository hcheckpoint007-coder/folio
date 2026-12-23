import XCTest
@testable import Folio

/// Signing in to the AI account with the real library process. The browser is stood in for, and OpenRouter is never contacted. Needs FOLIO_LIBRARY_HOME.
@MainActor final class SignInTests: XCTestCase {
    private var folder: URL!
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "No library process was built")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-signin-\(UUID().uuidString)", directoryHint: .isDirectory)
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func wait(_ what: String, _ ready: () -> Bool) async { for _ in 0..<200 { if ready() { return }; try? await Task.sleep(for: .milliseconds(50)) }; XCTFail("Not reached: \(what)") }

    func testTheBrowserOpensOpenRouterAndDecliningOrCancellingSavesNothing() async throws {
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        var pages: [URL] = [], saved = 0, finished = 0
        let s = RouterSignIn()
        func start() { s.start(l, open: { pages.append($0) }, save: { _ in saved += 1 }, done: { finished += 1 }) }

        start(); await wait("the page") { pages.count == 1 }
        let q = Dictionary(uniqueKeysWithValues: (URLComponents(url: pages[0], resolvingAgainstBaseURL: false)?.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        XCTAssertEqual(pages[0].host, "openrouter.ai"); XCTAssertEqual(q["code_challenge_method"], "S256")
        let back = try XCTUnwrap(URL(string: (q["callback_url"] ?? "").replacingOccurrences(of: "localhost", with: "127.0.0.1") + "?error=access_denied"))
        let (page, _) = try await URLSession.shared.data(from: back)
        XCTAssertTrue(String(decoding: page, as: UTF8.self).contains("Not connected"))
        await wait("the end of a declined sign-in") { !s.waiting }
        XCTAssertNotNil(s.problem)

        start(); await wait("a second page") { pages.count == 2 }
        XCTAssertNotEqual(pages[0], pages[1], "every sign-in has its own secret")
        s.cancel(); await wait("the end of a cancelled sign-in") { !s.waiting }
        XCTAssertNil(s.problem); XCTAssertEqual(saved, 0); XCTAssertEqual(finished, 0); XCTAssertEqual(l.state, .ready)
    }

    /// The ChatGPT plan, up to the point where OpenAI would answer. Nothing is sent to OpenAI: the browser is stood in for, and declining needs no request.
    func testContinueWithChatGptOpensOpenAiAndDecliningSavesNothing() async throws {
        let before = Preferences.store.object(forKey: "outsideAI"); Preferences.store.set(true, forKey: "outsideAI")
        defer { if let before { Preferences.store.set(before, forKey: "outsideAI") } else { Preferences.store.removeObject(forKey: "outsideAI") } }
        // Allowed in words, not carried over from an earlier version.
        let words = Preferences.store.object(forKey: "outsideAIInWords"); Preferences.store.set(true, forKey: "outsideAIInWords")
        defer { if let words { Preferences.store.set(words, forKey: "outsideAIInWords") } else { Preferences.store.removeObject(forKey: "outsideAIInWords") } }
        let l = Library(profile: folder.appending(path: "library")); await l.open(); XCTAssertEqual(l.state, .ready)
        var pages: [URL] = [], saved = 0, finished = 0
        let s = PlanSignIn(); s.start(l, open: { pages.append($0) }, save: { _ in saved += 1 }, done: { finished += 1 }); await wait("the page") { pages.count == 1 }
        let q = Dictionary(uniqueKeysWithValues: (URLComponents(url: pages[0], resolvingAgainstBaseURL: false)?.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        XCTAssertEqual(pages[0].host, "auth.openai.com"); XCTAssertEqual(q["client_id"], "dynamic_agent_client"); XCTAssertEqual(q["ext_agent_host_id"], PlanAccount.host)
        XCTAssertTrue(q["scope"]?.contains("chatgpt.tokens.use.direct") == true); XCTAssertTrue(q["redirect_uri"]?.hasPrefix("http://127.0.0.1:") == true)
        let back = try XCTUnwrap(URL(string: (q["redirect_uri"] ?? "") + "?error=access_denied&state=" + (q["state"] ?? "")))
        _ = try await URLSession.shared.data(from: back); await wait("the end") { !s.waiting }
        XCTAssertNotNil(s.problem); XCTAssertEqual(saved, 0); XCTAssertEqual(finished, 0)
        // With the setting on, the library process itself refuses, whatever the window does.
        await OutsideAI.set(false, l)
        do { let _: PlanAccount.Held = try await l.call("planSignIn", ["host": .string(PlanAccount.host)]); XCTFail("refused expected") } catch { XCTAssertTrue(error.localizedDescription.contains("contact AI services")) }
        _ = await l.close()
    }
}
