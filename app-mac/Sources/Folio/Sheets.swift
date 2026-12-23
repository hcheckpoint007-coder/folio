import SwiftUI
import AppKit

/// Title, content and buttons laid out the way a Mac sheet is.
private struct Sheet<Content: View, Buttons: View>: View {
    let title: String
    var note: String?
    @ViewBuilder let content: Content
    @ViewBuilder let buttons: Buttons
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 4) { Text(title).font(.headline); if let note { Text(note).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) } }.padding(.horizontal, 20).padding(.top, 18).padding(.bottom, 12)
            content.frame(maxWidth: .infinity, maxHeight: .infinity)
            Divider()
            HStack(spacing: 10) { buttons }.padding(.horizontal, 20).padding(.vertical, 14)
        }
    }
}

/// A filter field over a list, driven from the keyboard.
private struct Finder<Item: Identifiable, Row: View>: View where Item.ID: Hashable {
    let prompt: String
    @Binding var query: String
    let items: [Item]
    @Binding var chosen: Item.ID?
    let commit: () -> Void
    @ViewBuilder let row: (Item) -> Row
    @FocusState private var typing: Bool
    var body: some View {
        VStack(spacing: 0) {
            TextField(prompt, text: $query).textFieldStyle(.roundedBorder).focused($typing).onSubmit(commit).padding(.horizontal, 20).padding(.bottom, 10)
                .onKeyPress(.downArrow) { move(1) }.onKeyPress(.upArrow) { move(-1) }
            Divider()
            ScrollViewReader { proxy in
                List(items, selection: $chosen) { i in row(i).tag(i.id).contentShape(Rectangle()).simultaneousGesture(TapGesture(count: 2).onEnded { chosen = i.id; commit() }) }
                    .listStyle(.inset).onChange(of: chosen) { if let chosen { proxy.scrollTo(chosen) } }
                    .overlay { if items.isEmpty { ContentUnavailableView.search(text: query) } }
            }
        }.defaultFocus($typing, true)
        // The field takes the cursor as the sheet opens, and again once the sheet has settled, because the first
        // request is dropped when the sheet is still sliding down.
        .task { typing = true; try? await Task.sleep(for: .milliseconds(120)); typing = true }
        .onAppear { typing = true; if chosen == nil { chosen = items.first?.id } }.onChange(of: items.map(\.id)) { if !items.contains(where: { $0.id == chosen }) { chosen = items.first?.id } }
    }
    private func move(_ by: Int) -> KeyPress.Result {
        guard !items.isEmpty else { return .handled }
        let at = items.firstIndex { $0.id == chosen } ?? -1
        chosen = items[max(0, min(items.count - 1, at + by))].id; return .handled
    }
}

struct NotePicker: View {
    enum Choice { case note(String), new }
    let title, action: String, notes: [NoteItem], offersNew: Bool
    let done: (Choice?) -> Void
    @State private var query = ""
    @State private var chosen: String?
    private var found: [NoteItem] { let words = query.split(separator: " "); return Array(notes.lazy.filter { n in words.allSatisfy { n.title.localizedStandardContains($0) || n.project.localizedStandardContains($0) || n.tags.contains { t in t.localizedStandardContains(words.joined()) } } }.prefix(200)) }
    var body: some View {
        Sheet(title: title) {
            Finder(prompt: "Title or project", query: $query, items: found, chosen: $chosen, commit: commit) { n in
                HStack { Image(systemName: n.kind.symbol).foregroundStyle(.secondary).frame(width: 18); Text(n.shownTitle).lineLimit(1); Spacer(); Text(n.project).foregroundStyle(.secondary).lineLimit(1) }
            }
        } buttons: {
            if offersNew { Button("New Draft") { done(.new) } }
            Spacer(); Button("Cancel", role: .cancel) { done(nil) }.keyboardShortcut(.cancelAction); Button(action, action: commit).keyboardShortcut(.defaultAction).disabled(chosen == nil)
        }
    }
    private func commit() { if let chosen { done(.note(chosen)) } }
}

struct Command: Identifiable { let id: Int; let title, path, shortcut: String; let action: Selector; let target: AnyObject?; weak var found: AnyObject?; let item: NSMenuItem }
@MainActor enum CommandList {
    /// Every command that can run right now, read from the menu bar so the two never disagree.
    static func all(enabledOnly: Bool = true, in window: NSWindow? = nil) -> [Command] {
        var out: [Command] = []
        // The usual lookup starts at the key window. A window that is not in front has none, so its own
        // chain is searched as well, and the list is the same wherever the window happens to be.
        func responder(_ action: Selector, _ item: NSMenuItem) -> AnyObject? {
            if let t = NSApp.target(forAction: action, to: nil, from: item) as AnyObject? { return t }
            var r: NSResponder? = window?.firstResponder ?? window
            while let x = r { if x.responds(to: action) { return x }; r = x.nextResponder }
            if let d = window?.delegate as? NSObject, d.responds(to: action) { return d }
            if NSApp.responds(to: action) { return NSApp }
            if let d = NSApp.delegate as? NSObject, d.responds(to: action) { return d }
            return nil
        }
        func walk(_ menu: NSMenu, _ path: String) {
            if enabledOnly { menu.delegate?.menuNeedsUpdate?(menu) }
            for item in menu.items where !item.isSeparatorItem && !item.isHidden {
                if let sub = item.submenu { if sub !== NSApp.servicesMenu, sub !== NSApp.windowsMenu || !enabledOnly { walk(sub, path.isEmpty ? item.title : "\(path) \u{203a} \(item.title)") }; continue }
                // Only what the app itself adds. Hide, Quit, Copy, Paste, Dictation and the like are already under the fingers.
                guard let action = item.action, action != #selector(WorkspaceController.showCommands(_:)), !system.contains(NSStringFromSelector(action)) else { continue }
                let target = item.target ?? responder(action, item)
                if enabledOnly { guard let target, (target as? NSMenuItemValidation)?.validateMenuItem(item) ?? (target as? NSUserInterfaceValidations)?.validateUserInterfaceItem(item) ?? item.isEnabled else { continue } }
                out.append(Command(id: out.count, title: item.title, path: path, shortcut: keys(item), action: action, target: item.target, found: target, item: item))
            }
        }
        if let m = NSApp.mainMenu { walk(m, "") }
        return out
    }
    private static let system: Set<String> = ["orderFrontStandardAboutPanel:", "showAbout:", "hide:", "hideOtherApplications:", "unhideAllApplications:", "terminate:",
        "startDictation:", "orderFrontCharacterPalette:", "performMiniaturize:", "performZoom:", "arrangeInFront:", "performClose:", "cut:", "copy:", "paste:", "pasteAsPlainText:",
        "delete:", "selectAll:", "undo:", "redo:", "toggleTabBar:", "toggleTabOverview:", "selectNextTab:", "selectPreviousTab:", "moveTabToNewWindow:", "mergeAllWindows:",
        "toggleContinuousSpellChecking:", "showGuessPanel:", "checkSpelling:", "performFindPanelAction:", "performTextFinderAction:", "centerSelectionInVisibleArea:"]
    static func keys(_ i: NSMenuItem) -> String {
        guard let k = i.keyEquivalent.unicodeScalars.first else { return "" }
        let m = i.keyEquivalentModifierMask, names: [UInt32: String] = [8: "\u{232b}", 127: "\u{232b}", 13: "\u{21a9}", 27: "esc", 0xF700: "\u{2191}", 0xF701: "\u{2193}", 0xF702: "\u{2190}", 0xF703: "\u{2192}"]
        let shift = m.contains(.shift) || i.keyEquivalent != i.keyEquivalent.lowercased()
        return (m.contains(.control) ? "\u{2303}" : "") + (m.contains(.option) ? "\u{2325}" : "") + (shift ? "\u{21e7}" : "") + (m.contains(.command) ? "\u{2318}" : "") + (names[k.value] ?? i.keyEquivalent.uppercased())
    }
}
struct CommandSheet: View {
    let commands: [Command]
    let done: (Command?) -> Void
    @State private var query = ""
    @State private var chosen: Int?
    private var found: [Command] { let words = query.split(separator: " "); return commands.filter { c in words.allSatisfy { c.title.localizedStandardContains($0) || c.path.localizedStandardContains($0) } } }
    var body: some View {
        Sheet(title: "Commands") {
            Finder(prompt: "Type a command", query: $query, items: found, chosen: $chosen, commit: commit) { c in HStack { Text(c.title).lineLimit(1); Text(c.path).foregroundStyle(.tertiary).lineLimit(1); Spacer(); Text(c.shortcut).foregroundStyle(.secondary).monospacedDigit() } }
        } buttons: { Spacer(); Button("Cancel", role: .cancel) { done(nil) }.keyboardShortcut(.cancelAction); Button("Choose", action: commit).keyboardShortcut(.defaultAction).disabled(chosen == nil) }
    }
    private func commit() { if let c = commands.first(where: { $0.id == chosen }) { done(c) } }
}

struct PassagePicker: View {
    @MainActor @Observable final class Model {
        let library: Library; var items: [Choices.Choice] = []; var loading = true; var problem: String?
        @ObservationIgnored private var task: Task<Void, Never>?
        init(library: Library) { self.library = library }
        func find(_ q: String, for note: String?) {
            task?.cancel()
            task = Task { if !q.isEmpty { try? await Task.sleep(for: .milliseconds(160)) }; guard !Task.isCancelled else { return }
                do { let c: Choices = try await library.call("choices", ["id": note.map(JSON.string) ?? "", "q": .string(q)]); if !Task.isCancelled { items = c.items; problem = nil } } catch { if !Task.isCancelled { problem = error.localizedDescription } }
                loading = false }
        }
    }
    @Bindable var model: Model
    let done: (String?, Bool) -> Void
    @State private var query = ""
    @State private var chosen: String?
    var body: some View {
        Sheet(title: "Insert a citation", note: "Passages you highlighted in this note\u{2019}s project.") {
            Finder(prompt: "Quote, title or comment", query: $query, items: model.items, chosen: $chosen, commit: { commit(false) }) { c in
                VStack(alignment: .leading, spacing: 3) { Text(c.quote.isEmpty ? "Image region" : c.quote.replacingOccurrences(of: "\n", with: " ")).lineLimit(2); Text("\(c.title), p. \(c.label)").font(.caption).foregroundStyle(.secondary).lineLimit(1) }.padding(.vertical, 2)
            }.overlay { if let p = model.problem { Text(p).foregroundStyle(.secondary) } else if model.loading { ProgressView().controlSize(.small) } }
        } buttons: {
            Spacer(); Button("Cancel", role: .cancel) { done(nil, false) }.keyboardShortcut(.cancelAction); Button("Quote and Cite") { commit(true) }.disabled(chosen == nil); Button("Cite") { commit(false) }.keyboardShortcut(.defaultAction).disabled(chosen == nil)
        }.onAppear { model.find("", for: App.shared.front?.session?.id) }.onChange(of: query) { model.find(query, for: App.shared.front?.session?.id) }
    }
    private func commit(_ quote: Bool) { if let chosen { done(chosen, quote) } }
}

/// Reading is checked by a person before it becomes searchable.
struct TranscriptSheet: View {
    let image: NSImage?, text: String, suggestions: [String], recognized: Bool
    var page: Int?
    let done: (String?) -> Void
    @State private var draft = ""
    var body: some View {
        Sheet(title: page.map { "Text on page \($0)" } ?? (recognized ? "Check the handwriting" : "Edit transcript"), note: recognized ? "Read on this Mac. Correct anything that\u{2019}s wrong, then save it to make it searchable." : "The transcript is used for search. Your handwriting doesn\u{2019}t change.") {
            HSplitView {
                Group { if let image { ScrollView([.horizontal, .vertical]) { Image(nsImage: image).resizable().scaledToFit().frame(maxWidth: page == nil ? 420 : 560) }.background(Color(nsColor: .textBackgroundColor)) } else { ContentUnavailableView("No Preview", systemImage: "photo") } }.frame(minWidth: 220, idealWidth: 380, maxWidth: .infinity, maxHeight: .infinity)
                VStack(alignment: .leading, spacing: 8) {
                    TextEditor(text: $draft).font(.body).scrollContentBackground(.hidden).padding(8).background(Color(nsColor: .textBackgroundColor)).accessibilityLabel("Transcript")
                    if !suggestions.isEmpty { VStack(alignment: .leading, spacing: 4) { Text("Other readings").font(.caption).foregroundStyle(.secondary); ForEach(suggestions.prefix(4), id: \.self) { s in Button(s) { draft = s }.buttonStyle(.link).lineLimit(1) } }.padding(.horizontal, 10).padding(.bottom, 8) }
                }.frame(minWidth: 220, idealWidth: 320, maxWidth: .infinity, maxHeight: .infinity)
            }
        } buttons: { if !recognized, !text.isEmpty { Button("Remove Transcript", role: .destructive) { done("") } }; Spacer(); Button("Cancel", role: .cancel) { done(nil) }.keyboardShortcut(.cancelAction); Button("Save") { done(draft) }.keyboardShortcut(.return, modifiers: .command).buttonStyle(.borderedProminent).disabled(draft == text && !recognized) }
        .onAppear { draft = text }
    }
}

/// Claims down the side, what supports and contradicts them across.
struct EvidenceBoard: View {
    struct Entry: Identifiable { let p: Passage; let source: String; var id: String { p.id } }
    let library: Library, project: String
    let done: (String?) -> Void
    @State private var entries: [Entry]?
    @State private var query = ""
    private let roles = [("Support", "Supports"), ("Conflict", "Conflicts"), ("Question", "Open Questions")]
    var body: some View {
        let shown = (entries ?? []).filter { e in query.isEmpty || [e.p.quote, e.p.claim, e.p.comment, e.source].contains { $0.localizedStandardContains(query) } }
        let claims = Dictionary(grouping: shown) { $0.p.claim.trimmingCharacters(in: .whitespacesAndNewlines) }.sorted { a, b in a.key.isEmpty != b.key.isEmpty ? b.key.isEmpty : a.key.localizedStandardCompare(b.key) == .orderedAscending }
        Sheet(title: "Evidence in \(project)") {
            VStack(spacing: 0) {
                TextField("Filter claims and passages", text: $query).textFieldStyle(.roundedBorder).padding(.horizontal, 20).padding(.bottom, 10)
                Divider()
                if entries == nil { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
                else if shown.isEmpty { query.isEmpty ? AnyView(ContentUnavailableView("No Evidence Yet", systemImage: "quote.opening", description: Text("Highlight a passage in a paper and give it a role and a claim."))) : AnyView(ContentUnavailableView.search(text: query)) }
                else { ScrollView { LazyVStack(alignment: .leading, spacing: 0) { ForEach(claims, id: \.key) { claim, items in
                    VStack(alignment: .leading, spacing: 10) {
                        Text(claim.isEmpty ? "No claim yet" : claim).font(.headline).foregroundStyle(claim.isEmpty ? .secondary : .primary)
                        HStack(alignment: .top, spacing: 18) { ForEach(roles, id: \.0) { role, name in VStack(alignment: .leading, spacing: 6) {
                            Text(name).font(.caption).foregroundStyle(.secondary)
                            ForEach(items.filter { $0.p.role == role }) { e in PassageRow(p: e.p, source: e.source) { done("folio://excerpt/\(e.id)") }.padding(9).background(.quaternary.opacity(0.45), in: RoundedRectangle(cornerRadius: 7, style: .continuous)) }
                        }.frame(maxWidth: .infinity, alignment: .topLeading) } }
                    }.padding(20); Divider()
                } } } }
            }
        } buttons: { Text(entries.map { "\($0.count) passage\($0.count == 1 ? "" : "s")" } ?? "").foregroundStyle(.secondary); Spacer(); Button("Done") { done(nil) }.keyboardShortcut(.defaultAction) }
        .task {
            var out: [Entry] = []
            for n in library.items where !n.deleted && n.project == project && n.excerpts > 0 { if let d: NoteDocument = try? await library.call("open", ["id": .string(n.id)]) { out += d.passages.map { Entry(p: $0, source: n.shownTitle) } } }
            entries = out
        }
    }
}

private struct VersionPreview: View { let v: Version
    var body: some View { ScrollView { VStack(alignment: .leading, spacing: 10) {
        Text(v.title).font(.title2.bold()); Text([v.date.formatted(date: .long, time: .shortened), "\(v.words) words", v.strokes > 0 ? "\(v.strokes) pen strokes" : nil, v.trashed ? "In the Trash" : nil].compactMap { $0 }.joined(separator: " \u{00b7} ")).font(.callout).foregroundStyle(.secondary)
        Text(v.text.isEmpty ? "No text in this version." : v.text).foregroundStyle(v.text.isEmpty ? .secondary : .primary).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
    }.padding(20) }.background(Color(nsColor: .textBackgroundColor)) }
}
struct HistorySheet: View {
    let title: String, versions: [Version]
    let done: (String?) -> Void
    @State private var chosen: String?
    var body: some View {
        Sheet(title: "Versions of \u{201c}\(title)\u{201d}", note: "Restoring adds a new version. Nothing is deleted.") {
            HSplitView {
                List(versions, selection: $chosen) { v in VStack(alignment: .leading, spacing: 2) { Text(v.date.formatted(date: .abbreviated, time: .shortened)); Text(v.snippet.isEmpty ? "\(v.words) words" : v.snippet).font(.caption).foregroundStyle(.secondary).lineLimit(1) }.padding(.vertical, 2).tag(v.id) }.listStyle(.inset).frame(minWidth: 210, idealWidth: 250, maxWidth: 320)
                Group { if let v = versions.first(where: { $0.id == chosen }) { VersionPreview(v: v) } else { ContentUnavailableView("No Version Selected", systemImage: "clock.arrow.circlepath") } }.frame(minWidth: 320, maxWidth: .infinity, maxHeight: .infinity)
            }
        } buttons: { Spacer(); Button("Cancel", role: .cancel) { done(nil) }.keyboardShortcut(.cancelAction); Button("Restore") { done(chosen) }.keyboardShortcut(.defaultAction).disabled(chosen == nil || chosen == versions.first?.id) }
        .onAppear { chosen = versions.first?.id }
    }
}
struct ConflictSheet: View {
    let items: [Conflict]
    let resolve: (String, String, [String]) async -> String?
    let done: () -> Void
    @State private var at = 0
    @State private var settled = Set<String>()
    @State private var problem: String?
    @State private var working = false
    var body: some View {
        let left = items.filter { !settled.contains($0.id) }, item = left.isEmpty ? nil : left[min(at, left.count - 1)]
        Sheet(title: item.map { "Two versions of \u{201c}\($0.title)\u{201d}" } ?? "All conflicts are settled", note: item == nil ? nil : "This note changed in two places. Choose the one to continue with. The other stays in its history.") {
            if let item { HStack(spacing: 0) { ForEach(Array(item.versions.enumerated()), id: \.element.id) { i, v in
                if i > 0 { Divider() }
                VStack(spacing: 0) { VersionPreview(v: v); Divider(); HStack { Text(v.device).font(.caption).foregroundStyle(.secondary).lineLimit(1); Spacer(); Button("Keep This One") { keep(v, item) }.disabled(working) }.padding(12) }
            } } } else { ContentUnavailableView("Nothing Left to Review", systemImage: "checkmark.circle") }
        } buttons: { if let problem { Text(problem).foregroundStyle(.folioDanger).lineLimit(2) } else if left.count > 1 { Text("\(left.count) notes to review").foregroundStyle(.secondary) }; Spacer(); if left.count > 1 { Button("Skip") { at = (at + 1) % left.count } }; Button(left.isEmpty ? "Done" : "Later", action: done).keyboardShortcut(left.isEmpty ? .defaultAction : .cancelAction) }
    }
    private func keep(_ v: Version, _ item: Conflict) { working = true; Task { problem = await resolve(item.id, v.revision, item.versions.map(\.revision)); if problem == nil { settled.insert(item.id); at = 0 }; working = false } }
}
struct RecoverySheet: View {
    let drafts: [UnsavedDraft]
    let done: (UnsavedDraft?, Bool) -> Void
    // By file: one note can have left more than one text.
    @State private var chosen: String?
    @State private var asks = false
    var body: some View {
        let d = drafts.first { $0.place == chosen }
        Sheet(title: "Recovered text", note: "Folio closed before this was saved. Keep it as a new draft, or delete it.") {
            HSplitView {
                List(drafts, id: \.place, selection: $chosen) { d in VStack(alignment: .leading) { Text(d.title).lineLimit(1); Text(d.date.formatted(date: .abbreviated, time: .shortened)).font(.caption).foregroundStyle(.secondary) }.tag(d.place) }.listStyle(.inset).frame(minWidth: 180, idealWidth: 210, maxWidth: 280)
                ScrollView { Text(d?.text ?? "").textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(16) }.background(Color(nsColor: .textBackgroundColor)).frame(minWidth: 260, maxWidth: .infinity)
            }
        } buttons: { Button("Delete\u{2026}", role: .destructive) { asks = true }.disabled(d == nil); Spacer(); Button("Later", role: .cancel) { done(nil, false) }.keyboardShortcut(.cancelAction); Button("Keep as Draft") { done(d, true) }.keyboardShortcut(.defaultAction).disabled(d == nil) }
        .onAppear { chosen = drafts.first?.place }
        .alert("Delete this recovered text?", isPresented: $asks) { Button("Delete", role: .destructive) { done(d, false) }; Button("Cancel", role: .cancel) {} } message: { Text("You can\u{2019}t undo this.") }
    }
}
