import SwiftUI
import UniformTypeIdentifiers

@main struct FolioApp: App {
    @State private var library = Library(folder: ProcessInfo.processInfo.arguments.contains("-uitest-fresh") ? FileManager.default.temporaryDirectory.appendingPathComponent("uitest-library-\(ProcessInfo.processInfo.environment["FOLIO_RUN"] ?? "x")") : nil, later: true)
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
                if !library.unsaved.isEmpty { Text("Not saved to this device yet: \(library.unsaved.count) note\(library.unsaved.count == 1 ? "" : "s"). Keep Folio open; it keeps trying. Freeing some space may help.").font(.footnote).foregroundStyle(.red).accessibilityIdentifier("unsaved") }
                if let p = library.problem { Text(p).font(.footnote).foregroundStyle(.secondary) }
                if !library.ready { ProgressView("Opening your notes…").frame(maxWidth: .infinity).accessibilityIdentifier("opening") }
                Section("Notes") {
                    ForEach(library.search(query)) { d in
                        VStack(alignment: .leading, spacing: 2) { Text(d.title.isEmpty ? "Untitled" : d.title).lineLimit(1)
                            Text(d.kind == .draft ? (d.text.isEmpty ? "Empty draft" : String(d.text.prefix(60))) : "\(d.pages) page\(d.pages == 1 ? "" : "s") · \(d.strokeCount) strokes")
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
                    .accessibilityIdentifier("new").disabled(!library.ready)
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { r in
                do { let u = try r.get(); let ok = u.startAccessingSecurityScopedResource(); defer { if ok { u.stopAccessingSecurityScopedResource() } }
                    chosen = try library.bring(file: u).id } catch let e as CocoaError where e.code == .fileWriteUnknown { notice = "This device could not save the note. Nothing was added. Freeing some space may help." }
                catch is Library.Older { notice = "That file is older than the note here, which already has everything in it. Nothing was changed." }
                catch { notice = "That file is not a Folio note. Nothing was added." } }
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
    private var failed: Bool { library.unsaved.contains(doc.id) }
    @Environment(\.scenePhase) private var phase
    @State private var tool: Tool?
    @State private var version = 0
    @AppStorage("pencilOnly") private var pencilOnly = false
    @State private var asking = false
    /// The box for typed words stays while this note is open, also when everything in it was taken out: it is where the next words go.
    @State private var typed = false
    var body: some View {
        VStack(spacing: 0) {
            TextField("Title", text: Binding(get: { doc.title }, set: { doc.title = $0; later() })).font(.title2.weight(.semibold)).padding(.horizontal).padding(.vertical, 8)
                .accessibilityIdentifier("title")
            // Typed words on a page of ink (a total, a checklist, or text from another device) are part of the note, so they are shown with it.
            if doc.kind != .draft, typed || !doc.text.isEmpty { TextEditor(text: Binding(get: { doc.text }, set: { doc.text = $0; later() })).frame(minHeight: 60, maxHeight: 130).padding(.horizontal).accessibilityLabel("Typed text").accessibilityIdentifier("typed").onAppear { typed = true }; Divider() }
            if doc.kind == .draft {
                TextEditor(text: Binding(get: { doc.text }, set: { doc.text = $0; later() })).padding(.horizontal).accessibilityIdentifier("draft")
            } else {
                InkCanvas(doc: doc, pencilOnly: pencilOnly, version: version) { strokes, pages in doc.strokes = strokes; doc.pages = pages; later() }
                    .background(Color(uiColor: .secondarySystemBackground)).ignoresSafeArea(edges: .bottom)
            }
        }
        .toolbar {
            if doc.kind != .draft { Button("Add page", systemImage: "plus.rectangle.on.rectangle") { doc.pages += 1; later() }.accessibilityIdentifier("add-page")
                Toggle(isOn: $pencilOnly) { Label("Draw with Apple Pencil only", systemImage: "applepencil") }.toggleStyle(.button) }
            Menu { Button("Catch me up", systemImage: "clock.arrow.circlepath") { start(.catchUp) }; Button("Correct a number", systemImage: "number") { start(.correct) }
                Button("Work out the total", systemImage: "equal") { start(.total) }; Button("Make checklist", systemImage: "checklist") { start(.checklist) } } label: { Label("Folio tools", systemImage: "sparkles") }.accessibilityIdentifier("tools")
            if doc.localOnly { Button("Share as a Folio note", systemImage: "square.and.arrow.up") { asking = true }.accessibilityIdentifier("share-private") } else { share("Share as a Folio note") }
            Text(failed ? "Not saved" : saved && !library.writing.contains(doc.id) ? "Saved" : "Saving…").font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("save-state")
        }
        .confirmationDialog("This note is private", isPresented: $asking, titleVisibility: .visible) { share("Share anyway") } message: { Text("It is never synced. The file can be read by anyone who has it.") }
        .sheet(item: $tool) { ToolSheet(tool: $0, id: doc.id, start: { tool = $0 }) }
        // What a tool or a file changed is taken in at once, not when its sheet has closed: until then this screen would hold, and could save, the old note.
        .onChange(of: library.stamp) { refresh() }
        .onDisappear { now(); if let d = library.note(doc.id) { library.left(d) } }
        // Leaving the app can be the last thing that happens to it: what is not written yet is written then.
        .onChange(of: phase) { _, p in if p != .active { now(); library.retry(); library.finish() } }
    }
    private func share(_ title: String) -> some View { ShareLink(item: ExportedNote(doc: doc, library: library), preview: SharePreview(doc.title)) { Label(title, systemImage: "square.and.arrow.up") } }
    private func later() { saved = false; pending?.cancel(); let w = DispatchWorkItem { now() }; pending = w; DispatchQueue.main.asyncAfter(deadline: .now() + 0.6, execute: w) }
    /// A tool reads the note as it is saved, so what was just written is saved first.
    private func start(_ t: Tool) { now(); if !failed { tool = t } }
    private func refresh() { if saved, let d = library.note(doc.id), d != doc { doc = d; version += 1 } }
    /// Writes what changed, and only then. A note deleted meanwhile stays deleted.
    private func now() {
        pending?.cancel(); pending = nil
        guard !saved else { return }
        if let kept = library.note(doc.id) { doc.deleted = kept.deleted }
        // Not written means held by the library, which keeps trying: leaving this note loses nothing.
        library.editSoon(doc); saved = true; if let d = library.note(doc.id) { doc = d }
    }
}

/// A note as a file in the shared format, for another Folio device or a backup.
struct ExportedNote: Transferable {
    let doc: Doc; let library: Library
    static var transferRepresentation: some TransferRepresentation {
        // As it is kept when the file is asked for, which can be after more was written.
        DataRepresentation(exportedContentType: .json) { n in await MainActor.run { n.library.handing(n.doc.id) ?? n.doc }.data() }.suggestedFileName { $0.doc.title.components(separatedBy: CharacterSet(charactersIn: "/\\:").union(.controlCharacters)).joined(separator: "-").prefix(80) + ".folio.json" }
    }
}
