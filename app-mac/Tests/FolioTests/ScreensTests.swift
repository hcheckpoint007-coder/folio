import XCTest
import SwiftUI
@testable import Folio

/// Every main view of the Mac app on a library that looks as if it had been used for years, under names that stay the same,
/// so that two versions can be laid side by side. Everything is invented. Only with FOLIO_SHOTS; FOLIO_LOOK=dark for night.
@MainActor final class ScreensTests: XCTestCase {
    private var folder: URL!
    private var missed: [String] = []
    override func setUp() async throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["FOLIO_SHOTS"] == nil || ProcessInfo.processInfo.environment["FOLIO_LIBRARY_HOME"] == nil, "photographs only")
        folder = FileManager.default.temporaryDirectory.appending(path: "folio-screens-\(UUID().uuidString)"); try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for k in ["sidebarWidth", "listWidth", "inspectorWidth", "windowFrame"] { Preferences.store.removeObject(forKey: k) }
    }
    override func tearDown() async throws { if let folder { try? FileManager.default.removeItem(at: folder) } }
    private func until(_ what: String, _ test: () -> Bool) async { for _ in 0..<200 { if test() { return }; try? await Task.sleep(for: .milliseconds(30)) }; missed.append(what) }
    private func shot(_ w: NSWindow, _ name: String) async throws {
        for _ in 0..<14 { try? await Task.sleep(for: .milliseconds(60)) }
        let v = w.contentView!.superview ?? w.contentView!, rep = try XCTUnwrap(v.bitmapImageRepForCachingDisplay(in: v.bounds)); v.cacheDisplay(in: v.bounds, to: rep)
        try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: ProcessInfo.processInfo.environment["FOLIO_SHOTS"]!).appending(path: "\(name).png"))
    }

    func testEveryScreen() async throws {
        let dark = ProcessInfo.processInfo.environment["FOLIO_LOOK"] == "dark"
        let l = Library(profile: folder.appending(path: "library")); await l.open()
        for op in ["study", "school", "report", "demo"] { await l.reload(try await l.call(op, timeout: 120)) }
        let notes = [("Attention and load", "Cognitive Science"), ("Sleep and memory", "Cognitive Science"), ("Reading Baddeley again", "Cognitive Science"), ("Annealing, week 3", "Materials"), ("Grain size by hand", "Materials"), ("Garden plan", "House"), ("Roof estimate", "House"), ("Lecture 4: errors that help", "Teaching"), ("Marking scheme", "Teaching"), ("On walking", "Reading journal"), ("The map and the place", "Reading journal"), ("సంధులు", "తెలుగు వ్యాకరణం")]
        struct Ignored: Decodable {}
        for (t, p) in notes { let _: Ignored = try await l.call("create", ["kind": "NOTE", "title": .string(t), "project": .string(p), "text": .string("What limits us is not storage but attention. \(t), with a line or two to read in the list."), "localOnly": false]) }
        let essay = "# Why forgetting is useful\n\nMost of what we learn is gone by the end of the week. That sounds like a fault, and for a long time it was studied as one.\n\n## A different question\n\nSuppose forgetting is what makes the rest findable. A library that kept every draft of every letter would be complete, and nobody could use it.\n\n> The question is not how much we keep, but what we can still reach.\n\n- [x] Read the two recall papers\n- [ ] Compare with the sleep notes\n- [ ] Ask what \u{201c}useful\u{201d} means here\n"
        struct Made: Decodable { let id: String }
        let made: Made = try await l.call("create", ["kind": "DRAFT", "title": "Why forgetting is useful", "project": "Cognitive Science", "text": .string(essay), "localOnly": false])
        await l.reload(try await l.call("library"))
        let w = WorkspaceController(library: l), window = w.makeWindow()
        window.setContentSize(NSSize(width: 1440, height: 900)); window.orderBack(nil); window.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
        w.open(made.id); await until("the essay") { w.area.editor != nil }; try await shot(window, "t01-essay")
        for (tab, name) in [(InspectorModel.Tab.info, "t02-info"), (.contents, "t03-contents"), (.research, "t04-links"), (.assistant, "t05-ask")] { w.showInspector(tab); try await shot(window, name) }
        w.open("study-draft"); await until("the draft") { w.inspector.session?.id == "study-draft" }; w.showInspector(.evidence); try await shot(window, "t06-evidence")
        w.open("study-paper-a"); await until("the paper") { w.inspector.session?.id == "study-paper-a" }; try await shot(window, "t07-paper")
        w.open("study-notes"); await until("the notes") { w.inspector.session?.id == "study-notes" }; try await shot(window, "t08-handwriting")
        window.setContentSize(NSSize(width: 1024, height: 700)); try await shot(window, "t09-small-window")
        XCTAssertTrue(missed.isEmpty, missed.joined(separator: ", "))
    }
}
