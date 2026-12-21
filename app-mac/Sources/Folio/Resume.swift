import AppKit

/// F5: where work in one project was left on this Mac. Kept in this Mac's preferences, never in a note,
/// so layout does not travel to another device and no revision is made for it.
struct ResumePlace: Codable, Equatable {
    struct Pane: Codable, Equatable {
        var note: String
        var page: Int? = nil, zoom: Double? = nil, caret: Int? = nil
        @MainActor func destination(_ s: NoteSession) -> Destination? {
            page.map { Destination(id: s.id, title: s.title, kind: s.document.kind, page: min($0, max(0, s.document.pages - 1)), excerpt: nil, stroke: nil) }
        }
    }
    var main: Pane
    var beside: Pane? = nil

    /// A caret for text that may have changed since: inside it, and never inside one letter.
    static func caret(_ saved: Int, in text: String) -> Int {
        let t = text as NSString, at = min(max(0, saved), t.length)
        return at == 0 || at == t.length ? at : t.rangeOfComposedCharacterSequence(at: at).location
    }
    @MainActor private static func key(_ project: String) -> String { "resume." + project.trimmingCharacters(in: .whitespaces).lowercased() }
    @MainActor static func keep(_ place: ResumePlace, for project: String) { Preferences.store.set(try? JSONEncoder().encode(place), forKey: key(project)) }
    @MainActor static func last(in project: String) -> ResumePlace? { Preferences.store.data(forKey: key(project)).flatMap { try? JSONDecoder().decode(ResumePlace.self, from: $0) } }
}

extension DocumentArea {
    func resumePlace() -> ResumePlace? {
        guard let session else { return nil }
        func pane(_ id: String, _ e: EditorController?, _ p: PagesController?, _ i: InkController?) -> ResumePlace.Pane {
            ResumePlace.Pane(note: id, page: p?.page ?? i?.page, zoom: (p?.chosenZoom ?? i?.chosenZoom).map(Double.init), caret: e?.text.selectedRange().location)
        }
        return ResumePlace(main: pane(session.id, editor, pages, ink), beside: beside.map { pane($0.id, besideEditor, besidePages, besideInk) })
    }
    func apply(_ place: ResumePlace) {
        func put(_ p: ResumePlace.Pane, _ e: EditorController?, _ pages: PagesController?, _ ink: InkController?) {
            if let page = p.page { pages?.resume(page: page, zoom: p.zoom.map { CGFloat($0) }); ink?.resume(page: page, zoom: p.zoom.map { CGFloat($0) }) }
            if let caret = p.caret, let e { e.reveal(ResumePlace.caret(caret, in: e.text.string)) }
        }
        if let second = place.beside, beside?.id == second.note { put(second, besideEditor, besidePages, besideInk) }
        put(place.main, editor, pages, ink)
    }
}

extension WorkspaceController {
    @objc func resumeProject(_ sender: Any?) {
        rememberPlace()
        let places = library.projects.compactMap { p in ResumePlace.last(in: p).flatMap { place in
            library[place.main.note].flatMap { n in n.deleted || n.project != p ? nil : (p, place, n) } } }
        guard !places.isEmpty else { inspector.flash("Nothing to resume yet."); return }
        sheet(NotePicker(title: "Resume a project", action: "Resume", notes: places.map(\.2).sorted { $0.stamp > $1.stamp }, offersNew: false) { [self] choice in
            dismissSheet()
            if case .note(let id) = choice, let (project, place, _) = places.first(where: { $0.2.id == id }) { resume(project, place) }
        }, NSSize(width: 460, height: 420))
    }
}
