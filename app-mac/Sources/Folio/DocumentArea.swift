import AppKit
import SwiftUI

enum PageMode: String { case text, pages, both }

/// The open note: its text, its pages, or both, and optionally a second note beside it.
@MainActor final class DocumentArea: NSViewController, NSSplitViewDelegate {
    private let library: Library
    unowned let workspace: WorkspaceController
    private let split = NSSplitView(), empty = EmptyState(), banner = Banner()
    private let besideTitle = NSTextField(labelWithString: "")
    private(set) var session: NoteSession?
    private(set) var beside: NoteSession?
    private(set) var mode = PageMode.text
    private(set) var editor: EditorController?
    private(set) var pages: PagesController?
    private(set) var ink: InkController?
    private(set) var board: BoardController?
    private(set) var besideEditor: EditorController?
    private(set) var besidePages: PagesController?
    private(set) var besideInk: InkController?
    private(set) var besideBoard: BoardController?
    /// Recently open editors keep their undo history, selection and place.
    private var recent: [EditorController] = []

    init(library: Library, workspace: WorkspaceController) { self.library = library; self.workspace = workspace; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }

    private final class Ground: NSView {
        override var isOpaque: Bool { true }
        override func draw(_ dirty: NSRect) { NSColor.textBackgroundColor.setFill(); dirty.fill() }
    }
    override func loadView() {
        view = Ground()
        split.isVertical = true; split.dividerStyle = .thin; split.delegate = self; split.autosaveName = "FolioDocumentArea"
        for v in [split, empty] { v.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(v)
            NSLayoutConstraint.activate([v.leadingAnchor.constraint(equalTo: view.leadingAnchor), v.trailingAnchor.constraint(equalTo: view.trailingAnchor), v.topAnchor.constraint(equalTo: view.topAnchor), v.bottomAnchor.constraint(equalTo: view.bottomAnchor)]) }
        banner.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(banner)
        NSLayoutConstraint.activate([banner.centerXAnchor.constraint(equalTo: view.centerXAnchor), banner.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -18), banner.widthAnchor.constraint(lessThanOrEqualTo: view.widthAnchor, constant: -40)])
        NotificationCenter.default.addObserver(self, selector: #selector(changed(_:)), name: .documentChanged, object: nil)
        NotificationCenter.default.addObserver(forName: .textRecovered, object: nil, queue: .main) { [weak self] n in
            MainActor.assumeIsolated { if let s = n.object as? NoteSession { self?.flash("This note changed elsewhere. Your text is in \u{201c}Recovered \u{00b7} \(s.title)\u{201d}.") } }
        }
        showNothing(0)
    }

    private static func key(_ id: String) -> String { "view " + id }
    private func preferredMode(_ s: NoteSession) -> PageMode {
        if let kept = Preferences.store.string(forKey: Self.key(s.id)).flatMap(PageMode.init), kept == .text || hasPages(s) { return kept }
        let d = s.document
        return d.kind == .pdf || d.kind == .canvas || d.isBoard || (d.hasInk && d.text.isEmpty) ? .pages : .text
    }
    func hasPages(_ s: NoteSession) -> Bool { s.document.isBoard || s.document.kind == .pdf || s.document.kind == .canvas || s.document.hasInk }
    var canChangeMode: Bool { session.map(hasPages) ?? false }

    private func text(_ s: NoteSession) -> EditorController {
        if let known = recent.first(where: { $0.session === s }) { return known }
        let e = EditorController(s, workspace: workspace); e.selectionChanged = { [weak workspace] in workspace?.selectionMoved() }
        recent.append(e)
        return e
    }
    private func trim() {
        while recent.count > 8, let i = recent.firstIndex(where: { $0 !== editor && $0 !== besideEditor && $0 !== board?.editor && $0 !== besideBoard?.editor }) { recent.remove(at: i).close() }
    }

    func show(_ s: NoteSession, at target: Destination? = nil, mode wanted: PageMode? = nil) {
        if s !== session || wanted != nil && wanted != mode {
            closePages()
            session = s; mode = wanted ?? preferredMode(s)
            if target?.page != nil || target?.excerpt != nil || target?.stroke != nil, mode == .text, hasPages(s) { mode = .pages }
            editor = mode == .pages ? nil : text(s)
            if mode != .text { if s.document.isBoard { board = BoardController(s, editor: editor ?? text(s), workspace: workspace) } else if s.document.kind == .pdf { pages = PagesController(s, workspace: workspace, target: target) } else { ink = InkController(s, workspace: workspace, stroke: target?.stroke) } }
            ink?.group = target?.strokes ?? []
            pages?.pageChanged = { [weak workspace] in workspace?.pageMoved() }; ink?.pageChanged = { [weak workspace] in workspace?.pageMoved() }
            layout(); trim()
        } else if let target { pages?.show(target); if let stroke = target.stroke { ink?.find(stroke, target.strokes ?? []) } else if let p = target.page { ink?.go(to: p) } }
        updateBanner()
    }
    private func closePages() { board?.close(); board = nil; pages?.close(); ink?.close(); pages?.view.removeFromSuperview(); ink?.view.removeFromSuperview(); pages?.removeFromParent(); ink?.removeFromParent(); pages = nil; ink = nil }
    func setMode(_ next: PageMode) {
        guard let s = session, hasPages(s) || next == .text else { return }
        Preferences.store.set(next.rawValue, forKey: Self.key(s.id))
        if next == .both, beside != nil { closeBeside() }
        let destination = mode == .text ? nil : (pages?.page ?? ink?.page).map { Destination(id: s.id, title: "", kind: s.document.kind, page: $0, excerpt: nil, stroke: nil) }
        show(s, at: next == .text ? nil : destination, mode: next)
    }
    /// [writing] asks for its text, whatever it was last shown as, because something is about to be put into it.
    func showBeside(_ s: NoteSession, at target: Destination?, writing: Bool = false) {
        closeBeside()
        guard s !== session else { if hasPages(s) { setMode(.both); if let target { show(s, at: target) } }; return }
        if mode == .both { setMode(session.map { $0.document.kind == .note || $0.document.kind == .draft } ?? true ? .text : .pages) }
        beside = s
        if !writing, target?.page != nil || preferredMode(s) != .text {
            if s.document.isBoard { besideBoard = BoardController(s, editor: text(s), workspace: workspace) } else if s.document.kind == .pdf { besidePages = PagesController(s, workspace: workspace, target: target) } else { besideInk = InkController(s, workspace: workspace, stroke: target?.stroke) }
        } else { besideEditor = text(s) }
        layout()
    }
    @objc func closeBeside() {
        guard beside != nil else { return }
        besidePages?.close(); besideInk?.close(); besideBoard?.close()
        beside = nil; besidePages = nil; besideInk = nil; besideBoard = nil; besideEditor = nil
        layout(); workspace.besideClosed()
    }
    func showNothing(_ count: Int) {
        closePages(); session = nil; editor = nil
        layout()
        if count > 1 { empty.show("square.on.square", "\(count) Notes Selected", "Drag them to a project, or use the Note menu.") }
        else if case .failed(let e) = library.state { empty.show("exclamationmark.triangle", e.code == "locked" ? "This Library Is Open Elsewhere" : "Folio Can\u{2019}t Open This Library", e.message, ("Try Again", #selector(WorkspaceController.reopenLibrary(_:)), workspace)) }
        else if library.state == .opening { empty.show("", "", "") }
        else { empty.show("note.text", "No Note Selected", "") }
        updateBanner()
    }
    func release() { closeBeside(); closePages(); recent.forEach { $0.close() }; recent = []; session = nil; editor = nil }
    func forget(_ ids: [String]) { recent.removeAll { e in if ids.contains(e.session.id), e !== editor, e !== besideEditor { e.close(); return true }; return false } }

    private func layout() {
        split.arrangedSubviews.forEach { split.removeArrangedSubview($0); $0.removeFromSuperview() }
        children.forEach { $0.removeFromParent() }
        func add(_ c: NSViewController, header: NoteSession? = nil) {
            addChild(c)
            guard let header else { split.addArrangedSubview(c.view); return }
            let close = NSButton(image: NSImage(systemSymbolName: "xmark", accessibilityDescription: "Close side note")!, target: self, action: #selector(closeBeside)); close.isBordered = false; close.contentTintColor = .secondaryLabelColor; close.toolTip = "Close Side Note"
            besideTitle.stringValue = header.title; besideTitle.font = .systemFont(ofSize: 12, weight: .semibold); besideTitle.lineBreakMode = .byTruncatingTail; besideTitle.setContentCompressionResistancePriority(.defaultLow, for: .horizontal); besideTitle.setContentHuggingPriority(.defaultLow, for: .horizontal)
            let swap = NSButton(image: NSImage(systemSymbolName: "macwindow", accessibilityDescription: "Open in new window")!, target: self, action: #selector(popOut)); swap.isBordered = false; swap.contentTintColor = .secondaryLabelColor; swap.toolTip = "Open in New Window"
            let head = NSStackView(views: [besideTitle, swap, close]); head.spacing = 10; head.edgeInsets = NSEdgeInsets(top: 7, left: 14, bottom: 7, right: 12)
            let line = NSBox(); line.boxType = .separator
            let column = NSStackView(views: [head, line, c.view]); column.orientation = .vertical; column.spacing = 0; column.alignment = .width
            c.view.setContentHuggingPriority(.defaultLow, for: .vertical)
            let holder = NSView(); column.translatesAutoresizingMaskIntoConstraints = false; holder.addSubview(column)
            NSLayoutConstraint.activate([column.topAnchor.constraint(equalTo: holder.safeAreaLayoutGuide.topAnchor), column.bottomAnchor.constraint(equalTo: holder.bottomAnchor), column.leadingAnchor.constraint(equalTo: holder.leadingAnchor), column.trailingAnchor.constraint(equalTo: holder.trailingAnchor)])
            split.addArrangedSubview(holder)
        }
        if let pages { add(pages) }
        if let ink { add(ink) }
        if let board { add(board) }
        if let editor { add(editor) }
        if let beside, let c = besidePages ?? besideInk ?? besideBoard ?? besideEditor { add(c, header: beside) }
        let count = split.arrangedSubviews.count
        split.isHidden = count == 0; empty.isHidden = count > 0
        // Two pages side by side need room for both: the side columns step aside before either is squeezed.
        workspace.panesChanged(max(1, count))
        if count == 2 { split.layoutSubtreeIfNeeded(); let w = split.bounds.width; if w > 100 { split.setPosition(w * 0.52, ofDividerAt: 0) } }
    }
    @objc private func popOut() { if let s = beside { closeBeside(); workspace.openWindow(s.id) } }
    func splitView(_ v: NSSplitView, constrainMinCoordinate p: CGFloat, ofSubviewAt i: Int) -> CGFloat { p + 280 }
    func splitView(_ v: NSSplitView, constrainMaxCoordinate p: CGFloat, ofSubviewAt i: Int) -> CGFloat { p - 280 }

    // Failures stay visible until they are fixed -----------------------------------------
    @objc private func changed(_ n: Notification) {
        guard let s = n.object as? NoteSession else { return }
        // A note that is no longer on screen can still fail to save. That must be seen too.
        guard s === session || s === beside else { updateBanner(); return }
        if s === beside { besideTitle.stringValue = s.title }
        updateBanner(); workspace.documentMoved()
    }
    func updateBanner() {
        if let s = [session, beside].compactMap({ $0 }).first(where: { if case .failed = $0.save { true } else { false } }), case .failed(let message) = s.save {
            banner.show("exclamationmark.triangle.fill", message, "Try Again") { Task { await s.flush() } }
        } else if let other = library.unsavedSessions.first(where: { $0 !== session && $0 !== beside }) {
            banner.show("exclamationmark.triangle.fill", "\u{201c}\(other.title)\u{201d} has changes that aren\u{2019}t saved.", "Show") { [weak self] in self?.workspace.open(other.id) }
        } else if session?.document.conflict == true {
            banner.show("arrow.triangle.branch", "Two versions of this note were kept.", "Review") { [weak self] in self?.workspace.showConflicts(nil) }
        } else if session?.document.deleted == true, let id = session?.id {
            banner.show("trash", "This note is in Trash.", "Restore") { [weak self] in self?.workspace.restore([id]) }
        } else { banner.isHidden = true }
    }
    private let toast = Banner()
    private var toastEnd: Task<Void, Never>?
    private func place() {
        guard toast.superview == nil else { return }
        toast.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(toast)
        NSLayoutConstraint.activate([toast.centerXAnchor.constraint(equalTo: view.centerXAnchor), toast.bottomAnchor.constraint(equalTo: banner.topAnchor, constant: -8)])
    }
    /// Said first, so that VoiceOver hears it, and then seen coming.
    private func say(_ symbol: String, _ message: String, _ action: String? = nil, _ then: (() -> Void)? = nil) { let fresh = toast.isHidden; toast.show(symbol, message, action, then); if fresh, !motionStill { toast.alphaValue = 0 }; appear(toast, true) }
    /// A short confirmation that leaves by itself.
    func flash(_ message: String) { place(); toastEnd?.cancel(); say("checkmark", message); toastEnd = Task { try? await Task.sleep(for: .seconds(2.2)); if !Task.isCancelled { appear(toast, false) } } }
    func offer(_ message: String, _ action: String, _ then: @escaping () -> Void) { place(); toastEnd?.cancel(); say("text.quote", message, action) { [toast] in appear(toast, false); then() }; toastEnd = Task { try? await Task.sleep(for: .seconds(14)); if !Task.isCancelled { appear(toast, false) } } }
    func progress(_ message: String?) { place(); toastEnd?.cancel(); if let message { say("arrow.down.doc", message) } else { appear(toast, false) } }
    var textEditor: EditorController? { editor ?? besideEditor }
    /// The editor that has the caret, or the one on screen.
    var activeEditor: EditorController? {
        let first = view.window?.firstResponder as? NSView
        if let e = besideEditor, let first, first.isDescendant(of: e.view) { return e }
        return editor ?? besideEditor
    }
    var activePages: PagesController? {
        let first = view.window?.firstResponder as? NSView
        if let p = besidePages, let first, first.isDescendant(of: p.view) { return p }
        return pages ?? besidePages
    }
    var activeInk: InkController? { ink ?? besideInk }
}

final class Banner: NSVisualEffectView {
    private let icon = NSImageView(), text = NSTextField(wrappingLabelWithString: ""), button = NSButton(title: "", target: nil, action: nil)
    private var act: (() -> Void)?
    init() {
        super.init(frame: .zero)
        material = .popover; blendingMode = .withinWindow; state = .active; wantsLayer = true; layer?.cornerRadius = 10; layer?.cornerCurve = .continuous; layer?.masksToBounds = true
        button.target = self; button.action = #selector(press); button.bezelStyle = .push; text.font = .systemFont(ofSize: 12); icon.contentTintColor = .secondaryLabelColor
        let s = NSStackView(views: [icon, text, button]); s.spacing = 10; s.edgeInsets = NSEdgeInsets(top: 9, left: 14, bottom: 9, right: 12); s.translatesAutoresizingMaskIntoConstraints = false; addSubview(s)
        NSLayoutConstraint.activate([s.topAnchor.constraint(equalTo: topAnchor), s.bottomAnchor.constraint(equalTo: bottomAnchor), s.leadingAnchor.constraint(equalTo: leadingAnchor), s.trailingAnchor.constraint(equalTo: trailingAnchor), text.widthAnchor.constraint(lessThanOrEqualToConstant: 440)])
        isHidden = true
    }
    required init?(coder: NSCoder) { fatalError() }
    @objc private func press() { act?() }
    func show(_ symbol: String, _ message: String, _ action: String? = nil, _ then: (() -> Void)? = nil) {
        icon.image = NSImage(systemSymbolName: symbol, accessibilityDescription: nil); text.stringValue = message; button.title = action ?? ""; button.isHidden = action == nil; act = then
        if isHidden { isHidden = false; NSAccessibility.post(element: self, notification: .announcementRequested, userInfo: [.announcement: message, .priority: NSAccessibilityPriorityLevel.high.rawValue]) }
    }
}
