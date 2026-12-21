import SwiftUI
import UniformTypeIdentifiers

@main struct FolioApp: App {
    @State private var library = Library(folder: ProcessInfo.processInfo.arguments.contains("-uitest-fresh") ? FileManager.default.temporaryDirectory.appendingPathComponent("uitest-library-\(ProcessInfo.processInfo.environment["FOLIO_RUN"] ?? "x")") : nil)
    var body: some Scene { WindowGroup { LibraryView().environment(library) } }
}

/// The library: every note, newest first, found by its words; new notes and drafts; Recently Deleted; bringing a note in from a file.
struct LibraryView: View {
    @Environment(Library.self) private var library
    @State private var query = ""
    @State private var chosen: String?
    @State private var importing = false
    @State private var notice: String?
    var body: some View {
        NavigationSplitView {
            List(selection: $chosen) {
                if let p = library.problem { Text(p).font(.footnote).foregroundStyle(.secondary) }
                Section("Notes") {
                    ForEach(library.search(query)) { d in
                        VStack(alignment: .leading, spacing: 2) { Text(d.title.isEmpty ? "Untitled" : d.title).lineLimit(1)
                            Text(d.kind == .draft ? (d.text.isEmpty ? "Empty draft" : String(d.text.prefix(60))) : "\(d.pages) page\(d.pages == 1 ? "" : "s") · \(d.strokes.count) strokes")
                                .font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                        .tag(d.id).accessibilityIdentifier("note-\(d.title)")
                        .contextMenu { Button("Delete", systemImage: "trash", role: .destructive) { library.delete(d.id); if chosen == d.id { chosen = nil } } }
                    }
                }
                if !library.deletedNotes.isEmpty { Section("Recently Deleted") { ForEach(library.deletedNotes) { d in
                    HStack { Text(d.title).foregroundStyle(.secondary); Spacer(); Button("Restore") { library.restore(d.id) } } } } }
            }
            .searchable(text: $query, prompt: "Search titles, text and read handwriting")
            .navigationTitle("Folio")
            .toolbar {
                Menu { Button("New note", systemImage: "pencil.and.scribble") { chosen = library.create(.note).id }
                    Button("New draft", systemImage: "doc.text") { chosen = library.create(.draft).id }
                    Button("Bring in a note…", systemImage: "square.and.arrow.down") { importing = true } } label: { Label("New", systemImage: "plus") }
                    .accessibilityIdentifier("new")
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { r in
                do { let u = try r.get(); let ok = u.startAccessingSecurityScopedResource(); defer { if ok { u.stopAccessingSecurityScopedResource() } }
                    chosen = try library.bring(Data(contentsOf: u)).id } catch { notice = "That file is not a Folio note. Nothing was added." } }
            .alert(notice ?? "", isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })) { Button("OK") {} }
        } detail: {
            if let id = chosen, let d = library.note(id), !d.deleted { NoteScreen(doc: d).id(id) }
            else { ContentUnavailableView("No note open", systemImage: "note.text", description: Text("Choose a note, or make a new one with +.")) }
        }
    }
}

/// One note: ink pages for a note, text for a draft. Every change is saved within a moment, and on leaving.
struct NoteScreen: View {
    @Environment(Library.self) private var library
    @State var doc: Doc
    @State private var pending: DispatchWorkItem?
    @State private var saved = true
    @AppStorage("pencilOnly") private var pencilOnly = false
    var body: some View {
        VStack(spacing: 0) {
            TextField("Title", text: Binding(get: { doc.title }, set: { doc.title = $0; later() })).font(.title2.weight(.semibold)).padding(.horizontal).padding(.vertical, 8)
                .accessibilityIdentifier("title")
            if doc.kind == .draft {
                TextEditor(text: Binding(get: { doc.text }, set: { doc.text = $0; later() })).padding(.horizontal).accessibilityIdentifier("draft")
            } else {
                InkCanvas(doc: doc, pencilOnly: pencilOnly) { strokes, pages in doc.strokes = strokes; doc.pages = pages; later() }
                    .background(Color(uiColor: .secondarySystemBackground)).ignoresSafeArea(edges: .bottom)
            }
        }
        .toolbar {
            if doc.kind != .draft { Button("Add page", systemImage: "plus.rectangle.on.rectangle") { doc.pages += 1; later() }.accessibilityIdentifier("add-page")
                Toggle(isOn: $pencilOnly) { Label("Draw with Apple Pencil only", systemImage: "applepencil") }.toggleStyle(.button) }
            ShareLink(item: ExportedNote(doc: doc), preview: SharePreview(doc.title)) { Label("Share as a Folio note", systemImage: "square.and.arrow.up") }
            Text(saved ? "Saved" : "Saving…").font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("save-state")
        }
        .onDisappear { now() }
    }
    private func later() { saved = false; pending?.cancel(); let w = DispatchWorkItem { now() }; pending = w; DispatchQueue.main.asyncAfter(deadline: .now() + 0.6, execute: w) }
    private func now() { pending?.cancel(); pending = nil; if library.save(doc) { saved = true } }
}

/// A note as a file in the shared format, for another Folio device or a backup.
struct ExportedNote: Transferable {
    let doc: Doc
    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .json) { try $0.doc.data() }.suggestedFileName { "\($0.doc.title).folio.json" }
    }
}
