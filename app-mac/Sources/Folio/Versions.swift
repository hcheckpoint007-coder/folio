import SwiftUI

/// F3: other versions of a paper, found by DOI, arXiv id or a link the person made (never by title),
/// with what differs, which drafts cite it, and explicit moves of citations to another version.
struct PaperVersions: Decodable {
    let versions: [Version]; let passages: [Cited]
    struct Version: Decodable, Identifiable { let id, title, kind, kindTitle, reason: String; let differences: [Difference] }
    struct Difference: Decodable, Hashable { let field, here, there: String }
    struct Cited: Decodable, Identifiable { let id, quote, label: String; let citedIn: [Named] }
    struct Named: Decodable, Hashable { let id, title: String }
}
private struct Moved: Decodable { let moved: Bool; let reason: String?; let label: String? }

struct VersionsSection: View {
    let model: InspectorModel
    let session: NoteSession
    @State private var info: PaperVersions?
    @State private var note = ""
    var body: some View {
        Section("Versions") {
            if let info {
                if info.versions.isEmpty {
                    Text("No other version in this library. Versions are matched by DOI or arXiv id, or linked by you; never by title.")
                        .font(.caption).foregroundStyle(.secondary)
                }
                ForEach(info.versions) { v in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(v.title).lineLimit(2)
                        Text("\(v.kindTitle) \u{00b7} \(v.reason)").font(.caption).foregroundStyle(.secondary)
                        ForEach(v.differences, id: \.self) { d in
                            Text("\(d.field): \(d.here.isEmpty ? "\u{2014}" : d.here) \u{2192} \(d.there.isEmpty ? "\u{2014}" : d.there)")
                                .font(.caption2).foregroundStyle(.secondary).lineLimit(2)
                        }
                        HStack {
                            Button("Open Beside") { model.workspace?.openBeside(id: v.id) }
                            let cited = info.passages.filter { !$0.citedIn.isEmpty }
                            if !cited.isEmpty, v.kind != "IDENTICAL" {
                                Button("Move \(cited.count == 1 ? "Citation" : "\(cited.count) Citations") Here") { move(cited, to: v) }
                                    .help("Each cited passage moves only if its quotation is found in this version. The original stays as it is.")
                            }
                            if v.kind == "LINKED" { Button("Unlink") { unlink() }.help("Removes this paper from the versions you linked. Both papers and their highlights stay.") }
                        }.controlSize(.small)
                    }
                }
                let cited = info.passages.filter { !$0.citedIn.isEmpty }
                if !cited.isEmpty {
                    Text("Cited: " + cited.map { "p. \($0.label) in " + $0.citedIn.map(\.title).joined(separator: ", ") }.joined(separator: "; "))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Button("Link a Paper as a Version\u{2026}") { model.workspace?.linkVersion(of: session.id) }.controlSize(.small)
            if !note.isEmpty { Text(note).font(.caption) }
        }
        .task(id: session.document.passages.count + session.document.tags.count) { await load() }
        .onReceive(NotificationCenter.default.publisher(for: .libraryChanged)) { _ in Task { await load() } }
    }
    private func unlink() {
        guard let workspace = model.workspace else { return }
        Task {
            do { let saved: NoteDocument = try await workspace.library.call("unlinkVersion", ["id": .string(session.id)]); workspace.library.adopt(saved); note = "Unlinked." }
            catch { note = (error as? HelperError)?.message ?? "Not unlinked." }
            await load()
        }
    }
    private func load() async {
        guard let library = model.workspace?.library else { return }
        info = try? await library.call("versions", ["id": .string(session.id)])
    }
    private func move(_ cited: [PaperVersions.Cited], to v: PaperVersions.Version) {
        guard let library = model.workspace?.library else { return }
        Task {
            var moved = 0; var left: [String] = []
            for c in cited {
                guard let r: Moved = try? await library.call("reattach", ["from": .string(session.id), "excerpt": .string(c.id), "to": .string(v.id)]) else { left.append("p. \(c.label): not moved"); continue }
                if r.moved { moved += 1 } else { left.append("p. \(c.label): \(r.reason ?? "not found")") }
            }
            note = (moved > 0 ? "Moved \(moved) to \u{201c}\(v.title)\u{201d}. " : "") + left.joined(separator: " ")
            await load()
        }
    }
}

extension WorkspaceController {
    /// Links another paper to this one as a version of the same work. Nothing is merged or copied.
    func linkVersion(of id: String) {
        let papers = library.items.filter { !$0.deleted && $0.id != id && $0.kind == .pdf }
        guard !papers.isEmpty else { inspector.flash("No other paper to link."); return }
        pickPaper("Link as a version", papers) { [self] other in
            perform { [self] in
                let saved: NoteDocument = try await library.call("linkVersion", ["id": .string(id), "other": .string(other)])
                library.adopt(saved); inspector.flash("Linked as versions")
                NotificationCenter.default.post(name: .libraryChanged, object: library)
            }
        }
    }
}
