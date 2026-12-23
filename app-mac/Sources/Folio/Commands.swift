import AppKit
import PDFKit
import os
import UniformTypeIdentifiers

/// Everything a menu, shortcut or context menu can do to the library.
extension WorkspaceController {
    struct Imported: Decodable { let id: String?; let title: String?; let existing, trashed: Bool?; let records: Int?; let told: String? }
    private struct Bytes: Decodable { let bytes: Int; var left: String? = nil }

    // Make -----------------------------------------------------------------------------------

    @objc func newNote(_ sender: Any?) { make(.note) }
    @objc func newDraft(_ sender: Any?) { make(.draft) }
    private func make(_ kind: NoteKind) {
        perform { [self] in
            if inFocus { toggleFocus(nil) }
            switch scope { case .trash, .archive, .papers, .memory, .generated: show(.all); default: break }
            let project = scope.project ?? Preferences.inbox
            // An untouched note is reused, so repeated presses never leave a trail of empty ones.
            if let blank = library.items.first(where: { $0.kind == kind && !$0.deleted && !$0.archived && $0.project == project && $0.title == "Untitled" && $0.snippet.isEmpty && $0.strokes == 0 }),
               library.openSession(blank.id)?.liveText.isEmpty ?? true, library.openSession(blank.id).map({ $0.title == "Untitled" }) ?? true { open(blank.id); focusTitle(); return }
            let tags = scope == .queue ? [Tag.queue] : []
            guard let d = try await library.createOnce({ try await library.create(kind: kind, in: scope, tags: tags) }) else { return }
            if scope == .pinned { try await library.change([d.id], ["pinned": true]) }
            list.select([d.id], scroll: true)
            let s = try await library.session(d.id)
            select([d.id], at: nil); _ = s
            focusTitle()
        }
    }
    private func focusTitle() { DispatchQueue.main.async { [self] in area.editor?.focusTitle() } }
    @objc func duplicateNote(_ sender: Any?) {
        guard let s = session else { return }
        perform { [self] in
            guard await s.flush() else { return }
            let d: NoteDocument = try await library.call("duplicate", ["id": .string(s.id)]); library.adopt(d); open(d.id)
        }
    }
    @objc func saveVersion(_ sender: Any?) {
        guard let s = session else { return }
        perform { [self] in
            guard await s.flush() else { return }
            s.take(try await library.call("snapshot", ["id": .string(s.id)]))
            inspector.flash("Version saved")
        }
    }

    // Organise -------------------------------------------------------------------------------

    /// Applies one change to many notes and registers its exact reverse.
    private func organise(_ ids: [String], _ name: String, _ patch: [String: JSON] = [:], add: [String] = [], remove: [String] = []) {
        let before = ids.compactMap { library[$0] }
        guard !before.isEmpty else { return }
        perform { [self] in
            try await library.change(ids, patch, add: add, remove: remove)
            Self.registerReverse(library, Notes(before), name, Set(patch.keys), Set(add + remove))
        }
    }
    private final class Notes { var items: [NoteItem]; init(_ n: [NoteItem]) { items = n } }
    /// Puts back only what the step changed: a note moved, renamed or pinned since keeps that. It outlives the window it was made in.
    private static func registerReverse(_ library: Library, _ held: Notes, _ name: String, _ fields: Set<String>, _ tags: Set<String>) {
        let undo = App.shared.undo
        undo.registerUndo(withTarget: App.shared) { _ in
            MainActor.assumeIsolated {
                // Registered at once, so this becomes Redo. What it goes back to is read when its turn comes.
                registerReverse(library, held, name, fields, tags)
                StepQueue.add {
                    let before = held.items; held.items = before.compactMap { library[$0.id] }; var failed: Error?
                    for n in before {
                        let all: [String: JSON] = ["project": .string(n.project), "pinned": .bool(n.pinned), "deleted": .bool(n.deleted)]
                        do { try await library.change([n.id], all.filter { fields.contains($0.key) }, add: tags.filter(n.tags.contains), remove: tags.filter { !n.tags.contains($0) }) } catch { failed = failed ?? error }
                    }
                    if let failed { throw failed }
                }
            }
        }
        undo.setActionName(name)
    }
    @objc func moveToTrash(_ sender: Any?) { trash(selection) }
    func trash(_ ids: [String]) {
        guard !ids.isEmpty else { return }
        let next = list.neighbour(of: ids), open = ids.contains(session?.id ?? "")
        organise(ids, ids.count == 1 ? "Move to Trash" : "Move \(ids.count) Notes to Trash", ["deleted": true])
        if open, scope != .trash { if let next { select([next], at: nil); list.select([next]) } else { area.showNothing(0); inspector.show(nil) } }
    }
    @objc func restoreSelected(_ sender: Any?) { restore(selection) }
    func restore(_ ids: [String]) { organise(ids, "Restore", ["deleted": false]) }
    @objc func togglePinned(_ sender: Any?) { let n = selection.compactMap { library[$0] }; setPinned(selection, !n.allSatisfy(\.pinned)) }
    func setPinned(_ ids: [String], _ on: Bool) { organise(ids, on ? "Pin" : "Unpin", ["pinned": .bool(on)]) }
    @objc func toggleQueue(_ sender: Any?) { let on = !selection.compactMap { library[$0] }.allSatisfy(\.queued); organise(selection, on ? "Add to Reading Queue" : "Remove from Reading Queue", add: on ? [Tag.queue] : [], remove: on ? [] : [Tag.queue]) }
    @objc func toggleArchive(_ sender: Any?) { let on = !selection.compactMap { library[$0] }.allSatisfy(\.archived); organise(selection, on ? "Archive" : "Move Out of Archive", add: on ? [Tag.archived] : [], remove: on ? [] : [Tag.archived]) }
    @objc func moveToProject(_ sender: Any?) { if let p = (sender as? NSMenuItem)?.representedObject as? String { move(selection, to: .project(p)) } }
    @objc func moveToNewProject(_ sender: Any?) { let ids = selection; Prompt.text("New project", "Name", "", "Move", in: view.window) { [self] name in library.addProject(name); move(ids, to: .project(name)) } }
    func move(_ ids: [String], to target: Scope) {
        switch target {
        case .project(let p): organise(ids, "Move to \u{201c}\(p)\u{201d}", ["project": .string(p)])
        case .trash: trash(ids)
        case .pinned: setPinned(ids, true)
        case .queue: organise(ids, "Add to Reading Queue", add: [Tag.queue])
        case .archive: organise(ids, "Archive", add: [Tag.archived])
        default: break
        }
    }
    @objc func copyLink(_ sender: Any?) {
        guard let s = session else { return }
        let b = NSPasteboard.general; b.clearContents(); b.setString(NoteLink.text(title: s.title, id: s.id, private: s.document.localOnly), forType: .string)
    }
    @objc func openInNewWindow(_ sender: Any?) { if let id = selection.first { openWindow(id) } }
    @objc func openBeside(_ sender: Any?) {
        if let id = (sender as? NSMenuItem)?.representedObject as? String { openBeside(id: id); return }
        pickNote("Open beside", "Open") { [self] id in openBeside(id: id) }
    }
    @objc func showInfo(_ sender: Any?) { showInspector(.info) }
    @objc func showLinks(_ sender: Any?) { showInspector(.research) }
    @objc func showEvidence(_ sender: Any?) { showInspector(.evidence) }
    @objc func showSentenceHistory(_ sender: Any?) {
        guard let e = area.activeEditor else { return }; let s = e.session
        // The panel is about the main note: a place in the note beside it would be looked up in the wrong words.
        guard inspector.session === s else { area.flash("Open this note on its own to see how a sentence in it changed."); return }
        showInspector(.evidence); let m = inspector.evidence
        // Read after the pause for the report: the caret and the words before it may have moved.
        Task { await m.load(s.id); if m.note == s.id { m.sums.tell(start: e.text.selectedRange().location) } }
    }
    @objc func showContents(_ sender: Any?) { showInspector(.contents) }
    @objc func reopenLibrary(_ sender: Any?) { perform { [self] in await library.open() } }

    // Files ----------------------------------------------------------------------------------

    static let importTypes: [UTType] = [.pdf, .json, .plainText, UTType(filenameExtension: "md") ?? .plainText, UTType(filenameExtension: "folio") ?? .data, .png, .jpeg, .heic, .webP, .gif, .tiff]
    @objc func importDocuments(_ sender: Any?) {
        guard let window = view.window else { return }
        let panel = NSOpenPanel(); panel.allowsMultipleSelection = true; panel.allowedContentTypes = Self.importTypes; panel.prompt = "Import"; panel.message = "Choose PDF, image, Markdown or text files, a note from an iPad, or a Folio archive."
        panel.beginSheetModal(for: window) { [self] in if $0 == .OK { _ = importFiles(panel.urls) } }
    }
    @discardableResult func importFiles(_ files: [URL], into target: Scope? = nil) -> Bool {
        let known = files.filter { ["pdf", "md", "markdown", "txt", "folio", "json"].contains($0.pathExtension.lowercased()) }
        let place = target ?? scope
        let pictures = files.filter { ImagePaper.extensions.contains($0.pathExtension.lowercased()) }
        if !pictures.isEmpty {
            importPictures(pictures.map { f in (f.deletingPathExtension().lastPathComponent, { try ImagePaper.data(f) }) }, into: place.project ?? "Inbox")
        }
        guard !known.isEmpty else { return !pictures.isEmpty }
        perform { [self] in
            var last: String?, failed: [String] = [], kept: [String] = []
            for (i, file) in known.enumerated() {
                inspector.progress = known.count == 1 ? "Importing \(file.lastPathComponent)" : "Importing \(i + 1) of \(known.count)"
                defer { inspector.progress = nil }
                do {
                    let r: Imported = try await Boxed.lend(file) { try await library.call("import", ["path": .string($0.path), "project": .string(place.project ?? "Inbox")], timeout: 600) }
                    if r.existing == true { kept.append(file.lastPathComponent); if r.trashed == true, let id = r.id { try await library.change([id], ["deleted": false]) } }
                    if let n = r.records { inspector.flash(n == 0 ? "Already up to date" : "Imported \(n) change\(n == 1 ? "" : "s")") }
                    // A backup that has gaps says which.
                    if let told = r.told { Prompt.tell("The backup is back, with gaps", told, in: view.window) }
                    last = r.id ?? last
                } catch { failed.append("\(file.lastPathComponent): \((error as? HelperError)?.message ?? error.localizedDescription)") }
            }
            // An open note may be one of those that came: it is shown as it is now, and what was being typed stays.
            await library.reload(try await library.call("library"))
            if let last { open(last) }
            if !failed.isEmpty { Prompt.tell(failed.count == 1 ? "One file was not imported" : "\(failed.count) files were not imported", failed.joined(separator: "\n"), in: view.window) }
            else if !kept.isEmpty, known.count == 1 { inspector.flash("Already in your library") }
        }
        return true
    }
    func save(_ name: String, _ type: UTType, _ write: @escaping (URL) async throws -> Void) {
        guard let window = view.window else { return }
        let panel = NSSavePanel(); panel.allowedContentTypes = [type]; panel.nameFieldStringValue = name.replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: ":", with: "-"); panel.canCreateDirectories = true
        panel.beginSheetModal(for: window) { [self] in if $0 == .OK, let url = panel.url { perform { try await Boxed.fetch(url) { try await write($0) }; self.inspector.flash("Exported") } } }
    }
    /// Asked before private words leave in a file. [sources] are private notes a draft would take along.
    static func leaving(own: Bool, sources: [String]) -> (title: String, words: String)? {
        if own { return ("This note is private", "It stays on this Mac and is never synced. The file can be read by anyone who has it. Choose a secure location.") }
        guard let first = sources.first else { return nil }
        let names = sources.count == 1 ? "\u{201c}\(first)\u{201d} is" : "\u{201c}\(first)\u{201d} and \(sources.count - 1) more are"
        return ("This draft cites private notes", "\(names) kept on this Mac and never synced. The file would hold what it cites and can be read by anyone who has it.")
    }
    private func agreed(_ title: String, _ words: String, yes: String = "Choose Location\u{2026}") async -> Bool {
        guard let window = view.window else { return false }
        let alert = NSAlert(); alert.messageText = title; alert.informativeText = words; alert.addButton(withTitle: yes); alert.addButton(withTitle: "Cancel")
        return await alert.beginSheetModal(for: window) == .alertFirstButtonReturn
    }
    /// Ink, an area or a printout of a private note leaves only after a yes, as every other copy of it does.
    private func leaving(_ s: NoteSession, printing: Bool = false, _ go: @escaping @MainActor () -> Void) {
        guard let ask = Self.leaving(own: s.document.localOnly, sources: []) else { go(); return }
        perform { [self] in
            if await agreed(ask.title, printing ? "It stays on this Mac and is never synced. What is printed, or saved as a PDF from the print window, can be read by anyone who has it." : ask.words, yes: printing ? "Print\u{2026}" : "Choose Location\u{2026}") { go() }
        }
    }
    struct Held: Decodable { let own: Bool; let sources: [String] }
    private func export(_ kind: String, _ suffix: String, _ type: UTType) {
        guard let s = session else { return }
        perform { [self] in
            guard await s.flush() else { return }
            let held: Held = try await library.call("exportHolds", ["id": .string(s.id), "kind": .string(kind)])
            if let ask = Self.leaving(own: held.own, sources: held.sources), !(await agreed(ask.title, ask.words)) { return }
            save(s.title + suffix, type) { [self] url in let _: Bytes = try await library.call("export", ["id": .string(s.id), "kind": .string(kind), "path": .string(url.path)], timeout: 600) }
        }
    }
    @objc func exportArchive(_ sender: Any?) {
        perform { [self] in
            guard await library.flushAll() else { throw HelperError(code: "failed", message: "Some changes are not saved yet. Save them before exporting.") }
            guard await agreed("Export the whole library?", "The archive holds every note in readable form, also private notes, earlier versions, Trash and the original files. Choose a secure location.") else { return }
            save("Folio Library " + Date().formatted(.iso8601.year().month().day()), UTType(filenameExtension: "folio") ?? .data) { [self] url in let b: Bytes = try await library.call("export", ["kind": "archive", "path": .string(url.path)], timeout: 900); if let left = b.left { Prompt.tell("Exported, but not everything", left, in: view.window) } }
        }
    }
    @objc func exportMarkdown(_ sender: Any?) { export("markdown", "", UTType(filenameExtension: "md") ?? .plainText) }
    @objc func exportDraft(_ sender: Any?) { export("draft", " with sources", .zip) }
    @objc func exportAnnotated(_ sender: Any?) { export("annotated", " annotated", .pdf) }
    @objc func exportPages(_ sender: Any?) { export("pages", " pages", .pdf) }
    @objc func exportBibTeX(_ sender: Any?) { export("bibtex", "", UTType(filenameExtension: "bib") ?? .plainText) }
    @objc func exportNote(_ sender: Any?) { export("note", ".folio", .json) }
    @objc func exportCSL(_ sender: Any?) { export("csl", "", .json) }

    @objc func printDocument(_ sender: Any?) {
        guard let s = session, let window = view.window else { return }
        let e = area.mode == .pages ? nil : area.activeEditor
        leaving(e?.session ?? s, printing: true) { [self] in printOut(s, e, in: window) }
    }
    private func printOut(_ s: NoteSession, _ editor: EditorController?, in window: NSWindow) {
        guard let e = editor else {
            perform { [self] in
                guard await s.flush() else { return }
                let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".pdf")
                let _: Bytes = try await library.call("export", ["id": .string(s.id), "kind": .string(s.document.kind == .pdf ? "annotated" : "pages"), "path": .string(file.path)], timeout: 600)
                guard let pdf = PDFDocument(url: file), let op = pdf.printOperation(for: .shared, scalingMode: .pageScaleDownToFit, autoRotate: true) else { throw HelperError(code: "print", message: "These pages could not be prepared for printing.") }
                op.jobTitle = s.title; op.runModal(for: window, delegate: nil, didRun: nil, contextInfo: nil)
                try? FileManager.default.removeItem(at: file)
            }
            return
        }
        let info = NSPrintInfo.shared.copy() as! NSPrintInfo
        info.horizontalPagination = .fit; info.verticalPagination = .automatic; info.isVerticallyCentered = false; info.topMargin = 60; info.bottomMargin = 60; info.leftMargin = 60; info.rightMargin = 60
        let op = NSPrintOperation(view: PrintView.make(title: e.session.title, editor: e, width: info.paperSize.width - 120), printInfo: info)
        op.jobTitle = e.session.title; op.runModal(for: window, delegate: nil, didRun: nil, contextInfo: nil)
    }

    // Passages -------------------------------------------------------------------------------

    private struct Was: Decodable { let was: String? }
    private func addPassage(_ style: String) async throws -> (NoteSession, String)? {
        guard let p = area.activePages, let lines = p.selectedLines else { return nil }
        let s = p.session
        guard await s.flush() else { return nil }
        let rects = JSON.array(lines.rects.map(\.json))
        let a: Anchor = try await library.call("anchor", ["id": .string(s.id), "page": .int(lines.page), "rects": rects])
        var q: [String: JSON] = ["id": .string(s.id), "page": .int(lines.page), "label": .string(p.paper.document?.page(at: lines.page)?.label ?? "\(lines.page + 1)"), "style": .string(style),
            "rects": .array(a.rects.map(\.json)), "quote": .string(a.quote), "context": .string(a.context)]
        if let id = p.reattaching { q["excerpt"] = .string(id) }
        let before = Set(s.document.passages.map(\.id))
        let (saved, was) = try await passage(q)
        s.take(saved)
        let id = p.reattaching ?? saved.passages.first { !before.contains($0.id) }?.id ?? ""
        p.cancelReattach(); p.paper.clearSelection(); p.paper.area = nil; p.mark()
        reversible(before.contains(id) ? "Reattach Passage" : style, id, in: s, was)
        return (s, id)
    }
    /// Writes one passage. Also gives the version of the note before it, which is what undo goes back to.
    private func passage(_ q: [String: JSON]) async throws -> (NoteDocument, String?) { try await Self.passage(library, q) }
    private static func passage(_ library: Library, _ q: [String: JSON]) async throws -> (NoteDocument, String?) {
        let r: Both<NoteDocument, Was> = try await library.call("excerpt", .object(q)); return (r.a, r.b.was)
    }
    private struct Both<A: Decodable, B: Decodable>: Decodable { let a: A, b: B; init(from d: Decoder) throws { a = try A(from: d); b = try B(from: d) } }
    private final class Version { var id: String; init(_ s: String) { id = s } }
    /// Command-Z puts this passage back as it was in that version, with the id that citations use. The rest of the note stays as it is.
    private func reversible(_ name: String, _ id: String, in s: NoteSession, _ was: String?) { if let was { Self.reverse(library, name, id, note: s.id, Version(was)) } }
    private static func reverse(_ library: Library, _ name: String, _ id: String, note: String, _ held: Version) {
        let undo = App.shared.undo
        undo.registerUndo(withTarget: App.shared) { _ in MainActor.assumeIsolated {
            // Registered at once, so this becomes Redo.
            reverse(library, name, id, note: note, held)
            StepQueue.add {
                let s = try await library.session(note); defer { library.release(s) }
                guard await s.flush() else { return }
                let (now, was) = try await passage(library, ["id": .string(note), "excerpt": .string(id), "asIn": .string(held.id)])
                s.take(now); if let was { held.id = was }
            }
        } }
        undo.setActionName(name)
    }
    /// Marks the selected passage. With nothing selected it switches the highlighter on or off instead, and while it
    /// is on each passage is marked as soon as it is selected.
    @objc func highlightSelection(_ sender: Any?) {
        guard area.activePages?.selectedLines != nil else { if !(sender is PagesController) { highlighting.toggle(); area.flash(highlighting ? "Highlighter on. Select text to mark it." : "Highlighter off") }; return }
        perform { [self] in _ = try await addPassage("Highlight"); if highlighting { area.activePages?.paper.clearSelection() } }
    }
    @objc func underlineSelection(_ sender: Any?) { perform { [self] in _ = try await addPassage("Underline") } }
    @objc func finishReattach(_ sender: Any?) { perform { [self] in if let (_, id) = try await addPassage("Highlight") { area.activePages?.chosen = id } } }
    @objc func quoteSelection(_ sender: Any?) { perform { [self] in if let (_, id) = try await addPassage("Highlight") { quote(id) } } }
    func removePassage(_ id: String, in s: NoteSession) {
        perform { [self] in
            guard await s.flush() else { return }
            let (now, was) = try await passage(["id": .string(s.id), "excerpt": .string(id), "remove": true]); s.take(now)
            reversible("Remove Highlight", id, in: s, was)
        }
    }
    func changePassage(_ id: String, in s: NoteSession, _ fields: [String: JSON]) {
        perform { [self] in
            guard await s.flush() else { return }
            let (now, was) = try await passage(fields.merging(["id": .string(s.id), "excerpt": .string(id)]) { $1 }); s.take(now)
            reversible("Change Highlight", id, in: s, was)
        }
    }
    /// Puts a quotation with its link in the open draft, or asks which note to use.
    func quote(_ excerpt: String, includeQuote: Bool = true) {
        if let e = area.textEditor, e.text.isEditable { insertCitation(excerpt, quote: includeQuote, in: e); return }
        pickNote("Quote in", "Quote", drafts: true) { [self] id in
            perform { [self] in
                area.showBeside(try await library.session(id), at: nil, writing: true)
                if let e = area.besideEditor { insertCitation(excerpt, quote: includeQuote, in: e) }
            }
        }
    }
    private func insertCitation(_ excerpt: String, quote: Bool, in e: EditorController) {
        perform { [self] in
            let a: TextAnswer = try await library.call("citation", ["excerpt": .string(excerpt), "quote": .bool(quote), "into": .string(e.session.id)])
            if quote { e.text.insertBlock(a.text.trimmingCharacters(in: .newlines)) } else { e.text.replace(e.text.selectedRange(), with: a.text) }
        }
    }
    @objc func insertCitation(_ sender: Any?) {
        guard let e = area.activeEditor else { return }
        let passages = PassagePicker.Model(library: library)
        sheet(PassagePicker(model: passages) { [self] id, quote in dismissSheet(); if let id { e.focusText(); insertCitation(id, quote: quote, in: e) } }, NSSize(width: 560, height: 460))
    }
    @objc func insertBibliography(_ sender: Any?) {
        guard let e = area.activeEditor else { return }
        perform { [self] in
            let a: TextAnswer = try await library.call("bibliography", ["text": .string(e.liveText), "into": .string(e.session.id)])
            e.text.replace(NSRange(location: (e.liveText as NSString).length, length: 0), with: a.text)
            if let n = a.missing, n > 0 { Prompt.tell("Some sources are incomplete", "\(n) source\(n == 1 ? " is" : "s are") missing an author, year or citation key. Add them in the source\u{2019}s Info.", in: view.window) }
        }
    }
    /// Turns the selected words into a link to a web address, or adds the address by itself.
    @objc func addLink(_ sender: Any?) {
        guard let e = area.activeEditor, e.text.isEditable else { return }
        let range = e.text.selectedRange(), words = (e.text.string as NSString).substring(with: range)
        let copied = NSPasteboard.general.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let offered = copied.hasPrefix("https://") || copied.hasPrefix("http://") ? copied : ""
        Prompt.text("Add Link", "https://", offered, "Add", message: words.isEmpty ? "Type or paste a web address." : "Link \u{201c}\(words.count > 60 ? String(words.prefix(60)) + "\u{2026}" : words)\u{201d} to a web address.", in: view.window) { address in
            var target = address.replacingOccurrences(of: " ", with: "%20").replacingOccurrences(of: ")", with: "%29")
            if !target.contains(":") { target = "https://" + target }
            guard (e.text.string as NSString).length >= NSMaxRange(range) else { return }
            e.focusText(); e.text.breakUndoCoalescing()
            let label = (words.isEmpty ? address : words).replacingOccurrences(of: "]", with: "\\]").replacingOccurrences(of: "\n", with: " ")
            e.text.replace(range, with: "[\(label)](\(target))"); e.text.undoManager?.setActionName("Add Link"); e.text.breakUndoCoalescing()
        }
    }
    @objc func insertLink(_ sender: Any?) {
        guard let e = area.activeEditor else { return }
        pickNote("Link to a note", "Insert Link") { [self] id in
            perform { [self] in let a: TextAnswer = try await library.call("doclink", ["to": .string(id), "id": .string(e.session.id)]); e.focusText(); e.text.replace(e.text.selectedRange(), with: a.text) }
        }
    }

    // Handwriting ----------------------------------------------------------------------------

    private var inkSession: NoteSession? { area.activeInk?.session ?? area.activePages?.session }
    @objc func recognizeHandwriting(_ sender: Any?) {
        guard let s = inkSession else { return }
        let ids = selectedInk.map(\.id)
        perform { [self] in
            let lines: HandwritingLines = try await library.call("lines", ["id": .string(s.id), "strokes": JSON(ids)])
            let found = await Recognizer.read(lines.images.compactMap { Data(base64Encoded: $0) }, languages: nil)
            if found.isEmpty { await sayIfUnavailable() }
            sheet(TranscriptSheet(image: Data(base64Encoded: lines.whole).flatMap(NSImage.init(data:)), text: found.isEmpty ? lines.text : found.joined(separator: "\n"), suggestions: lines.suggestions, recognized: true) { [self] text in dismissSheet(); if let text { saveTranscript(text, ids, s) } }, NSSize(width: 520, height: 420))
        }
    }
    @objc func editTranscript(_ sender: Any?) {
        guard let s = inkSession else { return }
        let ids = selectedInk.map(\.id)
        perform { [self] in
            let lines: HandwritingLines = try await library.call("lines", ["id": .string(s.id), "strokes": JSON(ids)])
            sheet(TranscriptSheet(image: Data(base64Encoded: lines.whole).flatMap(NSImage.init(data:)), text: lines.text, suggestions: [], recognized: false) { [self] text in dismissSheet(); if let text { saveTranscript(text, ids, s) } }, NSSize(width: 520, height: 420))
        }
    }
    private func saveTranscript(_ text: String, _ ids: [String], _ s: NoteSession) {
        perform { [self] in guard await s.flush() else { return }; s.take(try await library.call("transcripts", ["id": .string(s.id), "strokes": JSON(ids), "text": .string(text)])); inspector.flash("Transcript saved") }
    }
    @objc func insertDrawing(_ sender: Any?) {
        guard let first = selectedInk.first, let source = inkSession else { return }
        let words = selectedInk.compactMap(\.transcript).joined(separator: " "), link = "[\(words.isEmpty ? "Handwriting from \(source.title.replacingOccurrences(of: "]", with: ")"))" : words)](folio://stroke/\(first.id))"
        func insert(_ e: EditorController) { if source.document.localOnly && !e.session.document.localOnly { present(HelperError(code: "private", message: "This handwriting stays on this Mac. Use a note that is also kept on this Mac.")) } else { e.text.insertBlock(link) } }
        if let e = area.textEditor, e.session !== source || area.mode == .both { insert(e); return }
        pickNote("Insert drawing in", "Insert", drafts: true) { [self] id in perform { [self] in area.showBeside(try await library.session(id), at: nil, writing: true); if let e = area.besideEditor { insert(e) } } }
    }
    private func selectedArea() -> ([InkShape], CGRect)? {
        guard let c = area.activeInk?.canvas, let s = c.selection else { return nil }
        return (c.selectedShapes, c.world(s.rect, in: c.sheets[s.sheet]))
    }
    @objc func exportSelectionSVG(_ sender: Any?) { if let (shapes, box) = selectedArea(), let s = area.activeInk?.session { leaving(s) { [self] in save("Drawing", .svg) { try InkExport.svg(shapes, box).write(to: $0, atomically: true, encoding: .utf8) } } } }
    @objc func exportSelectionPNG(_ sender: Any?) {
        let ink = selectedArea().flatMap { InkExport.png($0.0, $0.1) }
        if let data = ink ?? area.activePages?.areaImage(), let s = ink != nil ? area.activeInk?.session : area.activePages?.session { leaving(s) { [self] in save("Selection", .png) { try data.write(to: $0, options: .atomic) } } }
    }
    @objc func saveFrame(_ sender: Any?) {
        guard let s = inkSession, let (_, box) = selectedArea() else { return }
        Prompt.text("Save frame", "Name", "Frame \(s.document.frames.count + 1)", "Save", in: view.window) { [self] name in
            let next = s.document.frames + [InkFrame(name: name, x: box.minX, y: box.minY, width: box.width, height: box.height)]
            Task { await s.patch(["frames": .array(next.map(\.json))]); inspector.documentMoved() }
        }
    }
    /// An empty transcript can still be typed into, but it must not look as if there was nothing to read.
    private func sayIfUnavailable() async {
        if (try? await Recognizer.works()) != true { inspector.flash("macOS text recognition isn\u{2019}t working right now. Type the words, or reopen Folio and try again.") }
    }
    @objc func recognizePage(_ sender: Any?) {
        guard let p = area.activePages, let page = p.paper.document?.page(at: p.page) else { return }
        let s = p.session, index = p.page, map = PageMap(page), k: CGFloat = 2.5
        let image = page.thumbnail(of: NSSize(width: map.shown.width * k, height: map.shown.height * k), for: .cropBox)
        perform { [self] in
            guard let cg = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return }
            let found = await Recognizer.read(cg)
            if found.isEmpty { await sayIfUnavailable() }
            sheet(TranscriptSheet(image: image, text: found.joined(separator: "\n"), suggestions: [], recognized: true, page: index + 1) { [self] text in
                dismissSheet()
                if let text { perform { [self] in guard await s.flush() else { return }; s.take(try await library.call("recognized", ["id": .string(s.id), "page": .int(index), "text": .string(text)])); inspector.flash("Page text saved for search") } }
            }, NSSize(width: 560, height: 520))
        }
    }

    // Research -------------------------------------------------------------------------------

    @objc func askAboutSelection(_ sender: Any?) { showInspector(.assistant); inspector.assistant.begin() }
    @objc func compareSources(_ sender: Any?) { showInspector(.assistant); inspector.assistant.beginCompare() }
    @objc func showEvidenceBoard(_ sender: Any?) { showEvidence(project: scope.project ?? session?.document.project ?? "Inbox") }
    func showEvidence(project: String) { sheet(EvidenceBoard(library: library, project: project) { [self] uri in dismissSheet(); if let uri { follow(uri, beside: false) } }, NSSize(width: 900, height: 560)) }
    @objc func rememberInProject(_ sender: Any?) {
        guard let open = session else { return }
        // The words, their project, their link and their privacy come from one note: the one they are selected in, which may be the one beside.
        let picked = area.activeEditor?.selection ?? "", text = picked.isEmpty ? (area.activePages?.selectedText ?? "") : picked
        let s = (picked.isEmpty ? area.activePages?.session : area.activeEditor?.session) ?? open
        guard !text.isEmpty else { Prompt.tell("Select something to remember", "Choose a sentence or two. It\u{2019}s kept in \u{201c}\(s.document.project)\u{201d} and can be added to a question later.", in: view.window); return }
        perform { [self] in
            let d = try await library.create(title: String(text.prefix(60)), text: text + "\n\n[Source](folio://doc/\(s.id))", in: .project(s.document.project), tags: [Tag.memory], localOnly: s.document.localOnly)
            _ = d; inspector.flash("Remembered in \(s.document.project)")
        }
    }
    @objc func showHistory(_ sender: Any?) {
        guard let s = session else { return }
        perform { [self] in
            guard await s.flush() else { return }
            let v: Versions = try await library.call("history", ["id": .string(s.id)])
            sheet(HistorySheet(title: s.title, versions: v.versions) { [self] revision in
                dismissSheet()
                if let revision { perform { [self] in guard await s.flush() else { return }; s.take(try await library.call("restore", ["id": .string(s.id), "revision": .string(revision)])); inspector.flash("Version restored") } }
            }, NSSize(width: 820, height: 540))
        }
    }
    @objc func showConflicts(_ sender: Any?) {
        perform { [self] in
            guard await library.flushAll() else { return }
            let c: Conflicts = try await library.call("conflicts")
            if c.items.isEmpty { Prompt.tell("No conflicts", "Every note has one current version.", in: view.window); return }
            sheet(ConflictSheet(items: c.items, resolve: { [self] id, keep, heads in
                do { let d: NoteDocument = try await library.call("resolve", ["id": .string(id), "keep": .string(keep), "heads": JSON(heads)]); library.openSession(id)?.take(d); library.adopt(try await library.call("library") as LibrarySnapshot); return nil }
                catch { return (error as? HelperError)?.message ?? error.localizedDescription }
            }) { [self] in dismissSheet() }, NSSize(width: 860, height: 560))
        }
    }
    @objc func showRecovered(_ sender: Any?) {
        let found = library.recoverable
        guard !found.isEmpty else { Prompt.tell("Nothing to recover", "All of your writing is saved.", in: view.window); return }
        sheet(RecoverySheet(drafts: found) { [self] draft, keep in
            if let draft {
                if keep { perform { [self] in let d = try await library.create(kind: .draft, title: "Recovered \u{00b7} \(draft.title)", text: draft.text, in: .project(draft.project), localOnly: draft.localOnly); draft.discard(in: library.profile); open(d.id) } } else { draft.discard(in: library.profile) }
            }
            dismissSheet()
        }, NSSize(width: 620, height: 420))
    }

    // Finding a note -------------------------------------------------------------------------

    @objc func quickOpen(_ sender: Any?) { pickNote("Open a note", "Open") { [self] id in open(id) } }
    @objc func showCommands(_ sender: Any?) { sheet(CommandSheet(commands: CommandList.all(in: view.window)) { [self] c in dismissSheet(); if let c { DispatchQueue.main.async { if !NSApp.sendAction(c.action, to: c.target, from: c.item), let t = c.found { _ = t.perform(c.action, with: c.item) } } } }, NSSize(width: 520, height: 400)) }
    func pickPaper(_ title: String, _ papers: [NoteItem], _ then: @escaping (String) -> Void) {
        sheet(NotePicker(title: title, action: "Link", notes: papers.sorted { $0.stamp > $1.stamp }, offersNew: false) { [self] choice in
            dismissSheet()
            if case .note(let id) = choice { then(id) }
        }, NSSize(width: 460, height: 420))
    }
    private func pickNote(_ title: String, _ action: String, drafts: Bool = false, _ then: @escaping (String) -> Void) {
        let current = session?.id
        sheet(NotePicker(title: title, action: action, notes: library.items.filter { !$0.deleted && $0.id != current && (!drafts || ($0.kind == .note || $0.kind == .draft) && !$0.tags.contains("folio-space")) }.sorted { $0.stamp > $1.stamp }, offersNew: drafts) { [self] choice in
            dismissSheet()
            switch choice {
            case .note(let id): then(id)
            case .new: perform { [self] in then(try await library.create(kind: .draft, title: "Untitled", in: .project(session?.document.project ?? "Inbox"), localOnly: session?.document.localOnly ?? false).id) }
            case nil: break
            }
        }, NSSize(width: 480, height: 420))
    }
    func sheet<V: View>(_ content: V, _ size: NSSize) {
        dismissSheet()
        let c = NSHostingController(rootView: content.frame(width: size.width, height: size.height))
        // A sheet's window has no visible title, but VoiceOver and the Window list read one.
        c.title = String(describing: V.self).components(separatedBy: "<").first.map { name in name.reduce(into: "") { out, ch in if ch.isUppercase, !out.isEmpty { out.append(" ") }; out.append(ch) } } ?? "Folio"
        presentAsSheet(c); sheetController = c
    }
    func dismissSheet() { if let c = sheetController { dismiss(c); sheetController = nil } }
}

import SwiftUI
import Vision

enum Recognizer {
    struct NotRead: Error {}
    /// Each line with its place, or an error when the recognizer itself failed. A failure is not a page without words.
    static func lines(_ image: CGImage, languages: [String]? = nil, priority: TaskPriority = .utility) async throws -> [(String, CGRect)] {
        try await Task.detached(priority: priority) {
            let r = VNRecognizeTextRequest(); r.recognitionLevel = .accurate; r.usesLanguageCorrection = true; r.automaticallyDetectsLanguage = true
            if let languages { r.recognitionLanguages = languages }
            try VNImageRequestHandler(cgImage: image).perform([r])
            guard let results = r.results else { throw NotRead() }
            return results.compactMap { o in o.topCandidates(1).first.map { ($0.string, o.boundingBox) } }
        }.value
    }
    typealias Reader = (CGImage) async throws -> [(String, CGRect)]
    private static let log = Logger(subsystem: "studio.folio.mac", category: "recognizer")
    /// Recognition itself is not working: its model cannot be loaded, for a while, on first use or on a busy Mac.
    struct Unavailable: LocalizedError { var errorDescription: String? { "macOS text recognition isn\u{2019}t working right now." } }
    /// The same, but an empty answer is believed, and a failure blamed on the picture, only when the recognizer can read a
    /// control picture with known words. If it cannot, no picture is at fault and the answer is Unavailable.
    static func sure(_ image: CGImage, read: Reader = { try await Recognizer.lines($0) }) async throws -> [(String, CGRect)] {
        var failure: Error?
        do { let found = try await read(image); if !found.isEmpty { return found } } catch { failure = error }
        if (try? await works(read)) == true { if let failure { throw failure }; return [] }
        log.notice("Text recognition is unavailable: \(failure.map { String(describing: $0) } ?? "no words and no error, also for the control picture", privacy: .public)")
        throw Unavailable()
    }
    /// Reads a picture with known words.
    static func works(_ read: Reader = { try await Recognizer.lines($0) }) async throws -> Bool {
        guard let control else { return true }
        return try await read(control).contains { $0.0.localizedCaseInsensitiveContains("reading") }
    }
    static let control: CGImage? = {
        let size = CGSize(width: 640, height: 160)
        guard let c = CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        c.setFillColor(CGColor(gray: 1, alpha: 1)); c.fill(CGRect(origin: .zero, size: size))
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: "Reading this page", attributes: [.font: NSFont.systemFont(ofSize: 60), .foregroundColor: NSColor.black]))
        c.textPosition = CGPoint(x: 40, y: 55); CTLineDraw(line, c)
        return c.makeImage()
    }()
    static func read(_ image: CGImage, languages: [String]? = nil) async -> [String] {
        ((try? await lines(image, languages: languages, priority: .userInitiated)) ?? []).map(\.0)
    }
    static func read(_ images: [Data], languages: [String]?) async -> [String] {
        var out: [String] = []
        for d in images { if let i = NSBitmapImageRep(data: d)?.cgImage { out.append(await read(i, languages: languages).joined(separator: " ")) } }
        return out.filter { !$0.isEmpty }
    }
}

/// The note laid out for paper, without any editing marks.
final class PrintView: NSView {
    override var isFlipped: Bool { true }
    static func make(title: String, editor: EditorController, width: CGFloat) -> NSView {
        let text = WritingView.make()
        text.styler.type = Typography(face: Preferences.type.face, size: 11.5); text.styler.math = editor.text.styler.math; text.styler.figure = editor.text.styler.figure
        text.revealsMarkup = false; text.appearance = NSAppearance(named: .aqua)
        let head = NSTextField(wrappingLabelWithString: title); head.font = Typography(face: Preferences.type.face, size: 11.5).font(22, .bold); head.textColor = .black
        let h = head.sizeThatFits(NSSize(width: width, height: 600)).height
        text.frame = NSRect(x: 0, y: h + 14, width: width, height: 100); text.applyType(); text.load(editor.liveText)
        text.textLayoutManager?.ensureLayout(for: text.textLayoutManager!.documentRange); text.sizeToFit()
        let page = PrintView(frame: NSRect(x: 0, y: 0, width: width, height: h + 14 + text.frame.height)); page.appearance = NSAppearance(named: .aqua)
        head.frame = NSRect(x: 0, y: 0, width: width, height: h); page.addSubview(head); page.addSubview(text)
        return page
    }
}
