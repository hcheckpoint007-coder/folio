import SwiftUI

/// F5 on the Mac: research templates (plain text, fresh ids) and the project's review queue.
struct ReviewItem: Decodable, Identifiable, Equatable { let key, kind, kindTitle, text, doc, title: String; let offset: Int; var excerpt: String? = nil; var id: String { key } }
private struct ReviewQueueReply: Decodable { let items: [ReviewItem] }

extension WorkspaceController {
    @objc func newPaperReview(_ sender: Any?) { fromTemplate("PAPER_REVIEW") }
    @objc func newComparison(_ sender: Any?) {
        let field = NSTextField(string: ""); field.placeholderString = "Claim to compare"; field.frame = NSRect(x: 0, y: 0, width: 300, height: 24)
        let alert = NSAlert(); alert.messageText = "Comparison"; alert.informativeText = "Passages in this project marked as supporting or conflicting with the claim are quoted with their citations."
        alert.accessoryView = field; alert.addButton(withTitle: "Create"); alert.addButton(withTitle: "Cancel")
        guard let window = view.window else { return }
        alert.beginSheetModal(for: window) { [self] r in if r == .alertFirstButtonReturn { fromTemplate("COMPARISON", claim: field.stringValue) } }
    }
    @objc func newOutline(_ sender: Any?) { fromTemplate("DRAFT_OUTLINE") }
    private func fromTemplate(_ name: String, claim: String = "") {
        let project = scope.project ?? session?.document.project ?? Preferences.inbox
        var p: [String: JSON] = ["template": .string(name), "project": .string(project), "claim": .string(claim)]
        if let s = session, s.document.kind == .pdf { p["paper"] = .string(s.id) }
        perform { [self] in
            let made: NoteDocument = try await library.call("template", .object(p))
            library.adopt(made); select([made.id], at: nil)
        }
    }
    @objc func showReviewQueue(_ sender: Any?) {
        let project = scope.project ?? session?.document.project ?? Preferences.inbox
        sheet(ReviewQueueView(library: library, project: project) { [self] item in
            dismissSheet()
            guard let item else { return }
            if let e = item.excerpt { follow("folio://excerpt/\(e)", beside: false) } else { open(item.doc) }
        }, NSSize(width: 620, height: 520))
    }
}

struct ReviewQueueView: View {
    let library: Library; let project: String; let done: (ReviewItem?) -> Void
    @State private var items: [ReviewItem] = []
    @State private var undo: ReviewItem?
    private static let key = "review.resolved"
    private var resolved: [String] { Preferences.store.stringArray(forKey: Self.key) ?? [] }
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Review \u{00b7} \(project)").font(.title3.weight(.semibold))
            if let u = undo { HStack { Text("Marked resolved.").foregroundStyle(.secondary); Button("Undo") { set(resolved.filter { $0 != u.key }); undo = nil } } }
            List {
                ForEach(Dictionary(grouping: items, by: \.kindTitle).sorted { $0.key < $1.key }, id: \.key) { group in
                    Section(group.key) { ForEach(group.value) { item in
                        HStack(alignment: .top) {
                            VStack(alignment: .leading, spacing: 2) { Text(item.text).lineLimit(3); Text(item.title).font(.caption).foregroundStyle(.secondary) }
                            Spacer()
                            Button("Open") { done(item) }
                            Button("Resolved") { set(resolved + [item.key]); undo = item }
                        }
                    } }
                }
            }
            .overlay { if items.isEmpty { ContentUnavailableView("Nothing Waiting", systemImage: "checkmark.circle", description: Text("Open questions, claims without a citation and conflicting passages in \u{201c}\(project)\u{201d} appear here.")) } }
            HStack { Spacer(); Button("Done") { done(nil) }.keyboardShortcut(.defaultAction) }
        }
        .padding(18)
        .task { await load() }
    }
    private func set(_ keys: [String]) { Preferences.store.set(Array(Set(keys)), forKey: Self.key); Task { await load() } }
    private func load() async {
        if let r: ReviewQueueReply = try? await library.call("reviewQueue", ["project": .string(project), "resolved": JSON(resolved)]) { items = r.items }
    }
}
