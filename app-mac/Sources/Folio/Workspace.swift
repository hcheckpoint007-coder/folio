import AppKit
import SwiftUI
import UniformTypeIdentifiers

/// One window on the library.
@MainActor final class WorkspaceController: NSSplitViewController, NSToolbarDelegate, NSSearchFieldDelegate, NSMenuItemValidation, NSToolbarItemValidation, NSWindowDelegate {
    let library: Library
    private(set) var scope = Scope.all
    private(set) var selection: [String] = []
    private(set) lazy var sidebar = SidebarController(library: library, workspace: self)
    private(set) lazy var list = NotesListController(library: library, workspace: self)
    private(set) lazy var area = DocumentArea(library: library, workspace: self)
    private(set) lazy var rooms = RoomsController(area: area, workspace: self)
    let inspector: InspectorModel
    private var sidebarItem: NSSplitViewItem!, listItem: NSSplitViewItem!, areaItem: NSSplitViewItem!, inspectorItem: NSSplitViewItem!
    private weak var searchItem: NSSearchToolbarItem?
    private var opening: Task<Void, Never>?
    private var focused: (sidebar: Bool, list: Bool, inspector: Bool)?
    private var yielded = Set<String>()
    private var focusToolbar: Bool?
    /// The highlighter stays on between selections, like the one in Preview.
    var highlighting = false { didSet { highlightItem?.image = NSImage(systemSymbolName: "highlighter", accessibilityDescription: "Highlight")?.withSymbolConfiguration(.init(paletteColors: [highlighting ? .controlAccentColor : .labelColor])); highlightItem?.toolTip = highlighting ? "Stop Highlighting" : "Highlight Selected Text, or Click to Keep Highlighting" } }
    private weak var highlightItem: NSToolbarItem?
    private(set) var asTool: PassagePopover?
    var sheetController: NSViewController?
    var session: NoteSession? { area.session }
    var secondSession: NoteSession? { area.beside }
    private var back: [(String, Destination?)] = []

    init(library: Library) { self.library = library; inspector = InspectorModel(library: library); super.init(nibName: nil, bundle: nil); inspector.workspace = self }
    required init?(coder: NSCoder) { fatalError() }

    // Layout -------------------------------------------------------------------------------

    override func viewDidLoad() {
        super.viewDidLoad()
        sidebarItem = NSSplitViewItem(sidebarWithViewController: sidebar); sidebarItem.minimumThickness = 190; sidebarItem.maximumThickness = 300
        listItem = NSSplitViewItem(contentListWithViewController: list); listItem.minimumThickness = 240; listItem.maximumThickness = 420; listItem.canCollapse = true; listItem.holdingPriority = .init(255)
        areaItem = NSSplitViewItem(viewController: rooms); areaItem.minimumThickness = 400
        inspectorItem = NSSplitViewItem(inspectorWithViewController: NSHostingController(rootView: InspectorView(model: inspector).tint(.folioAccent))); inspectorItem.minimumThickness = 290; inspectorItem.maximumThickness = 480; inspectorItem.isCollapsed = true; inspectorItem.canCollapse = true
        splitViewItems = [sidebarItem, listItem, areaItem, inspectorItem]
        NotificationCenter.default.addObserver(self, selector: #selector(libraryMoved), name: .libraryChanged, object: library)
        NotificationCenter.default.addObserver(self, selector: #selector(syncMoved), name: .syncChanged, object: library)
    }
    @objc private func syncMoved() { syncItem?.show(library.sync) }
    private var sized = false
    /// Column widths belong to the library that is open, so a test library never changes the everyday one.
    override func viewDidLayout() {
        super.viewDidLayout()
        guard !placed, view.bounds.width > 600 else { return }
        placed = true
        // The split view settles its own first layout after this call, so the saved widths go in on the next turn.
        DispatchQueue.main.async { [self] in
            let d = Preferences.store
            let side = min(300, max(190, d.object(forKey: "sidebarWidth") as? Double ?? 222)), list = min(420, max(240, d.object(forKey: "listWidth") as? Double ?? 296))
            splitView.setPosition(side, ofDividerAt: 0); splitView.setPosition(side + list + splitView.dividerThickness, ofDividerAt: 1)
            if let w = d.object(forKey: "inspectorWidth") as? Double, !inspectorItem.isCollapsed { splitView.setPosition(view.bounds.width - min(480, max(290, w)), ofDividerAt: 2) }
            sized = true
            if self.list.showsGallery { arrangeGallery() }
        }
    }
    private var placed = false
    override func splitViewDidResizeSubviews(_ notification: Notification) {
        super.splitViewDidResizeSubviews(notification)
        // Only a divider that was dragged sets a width. A window that got narrow for a while must not shrink it for good.
        guard sized, focused == nil, !fitting, notification.userInfo?["NSSplitViewDividerIndex"] != nil else { return }
        let d = Preferences.store
        if !sidebarItem.isCollapsed, sidebar.view.frame.width >= 190 { d.set(Double(sidebar.view.frame.width), forKey: "sidebarWidth") }
        if !listItem.isCollapsed, !list.showsGallery, list.view.frame.width >= 240 { d.set(Double(list.view.frame.width), forKey: "listWidth") }
        if !inspectorItem.isCollapsed, let v = inspectorItem.viewController.view as NSView?, v.frame.width >= 290 { d.set(Double(v.frame.width), forKey: "inspectorWidth") }
    }
    /// When the window cannot hold every column beside a usable page, columns step aside instead of being squeezed:
    /// the inspector first, then the sidebar, then the notes list. A column the person just opened stays, and the
    /// others make room for it. Each one returns by itself when there is space again.
    private var fitting = false
    /// How many pages the document area shows side by side. Each needs the room one page would.
    private var panes: CGFloat = 1
    func panesChanged(_ count: Int) { let n = CGFloat(count); if n != panes { panes = n; fit() } }
    /// The column just opened. Some versions of macOS widen the window while it opens, and that resize must not close it again.
    private var justOpened: NSSplitViewItem?
    private func hold(_ item: NSSplitViewItem) {
        justOpened = item
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in if self?.justOpened === item { self?.justOpened = nil } }
    }
    private func fit(keeping chosen: NSSplitViewItem? = nil) {
        let kept = chosen ?? justOpened
        guard focused == nil, !fitting, let width = view.window?.contentLayoutRect.width, width > 0 else { return }
        fitting = true; defer { fitting = false }
        let d = Preferences.store
        func wanted(_ key: String, _ standard: Double, _ low: Double, _ high: Double) -> CGFloat { CGFloat(min(high, max(low, d.object(forKey: key) as? Double ?? standard))) }
        // name, column, the width it takes, and the narrowest page it may leave.
        // Beside a second page, each page may go to 410 points before a column steps aside.
        let least: (CGFloat) -> CGFloat = { [panes] one in panes > 1 ? 410 * panes : one }
        var columns: [(String, NSSplitViewItem, CGFloat, CGFloat)] = [("inspector", inspectorItem, wanted("inspectorWidth", 340, 290, 480), least(440)),
            ("sidebar", sidebarItem, wanted("sidebarWidth", 222, 190, 300), least(440)), ("list", listItem, wanted("listWidth", 296, 240, 420), least(400))]
        // In the gallery the notes column is the page, or is put away while one note is read.
        let side = columns[1].2, listWidth = columns[2].2
        if list.showsGallery { columns.removeLast() }
        func page() -> CGFloat { width - columns.reduce(0) { $0 + ($1.1.isCollapsed ? 0 : $1.2) } }
        for (name, item, _, least) in columns where !item.isCollapsed && item !== kept && page() < least { item.isCollapsed = true; yielded.insert(name) }
        for (name, item, takes, least) in columns.reversed() where yielded.contains(name) && item.isCollapsed && page() - takes >= least + 24 { yielded.remove(name); item.isCollapsed = false }
        if !list.showsGallery, !listItem.isCollapsed || !sidebarItem.isCollapsed { regain(side, listWidth, page: least(440)) }
    }
    /// A column that was pressed narrower by the window goes back to the width that was chosen for it.
    private func regain(_ side: CGFloat, _ list: CGFloat, page: CGFloat) {
        guard sized else { return }
        let sideNow = sidebarItem.isCollapsed ? 0 : sidebar.view.frame.width, listNow = listItem.isCollapsed ? 0 : self.list.view.frame.width
        let spare = area.view.frame.width - page
        guard spare > 1 else { return }
        if !sidebarItem.isCollapsed, side - sideNow > 1 { splitView.setPosition(sideNow + min(side - sideNow, spare), ofDividerAt: 0) }
        else if !listItem.isCollapsed, list - listNow > 1 { splitView.setPosition((sidebarItem.isCollapsed ? 0 : sideNow + splitView.dividerThickness) + listNow + min(list - listNow, spare), ofDividerAt: 1) }
    }
    /// In the gallery the cards take the whole window. Opening a card shows that note alone, and the gallery is one
    /// step back: the same command or toolbar button that showed it.
    private(set) var readingFromGallery = false
    func arrangeGallery(reading: Bool? = nil) {
        guard sized else { return }
        if let reading { readingFromGallery = reading }
        areaItem.canCollapse = true
        if list.showsGallery {
            listItem.maximumThickness = NSSplitViewItem.unspecifiedDimension
            yielded.remove("list")
            if readingFromGallery { areaItem.isCollapsed = false; listItem.isCollapsed = true } else { listItem.isCollapsed = false; areaItem.isCollapsed = true }
        } else {
            let was = areaItem.isCollapsed || readingFromGallery
            readingFromGallery = false; listItem.maximumThickness = 420; areaItem.isCollapsed = false
            if was { listItem.isCollapsed = false }
        }
        fit(); refreshToolbar()
    }
    func windowDidResize(_ notification: Notification) { fit() }
    func windowDidEndLiveResize(_ notification: Notification) { keepFrame() }
    func windowDidMove(_ notification: Notification) { keepFrame() }
    /// The window opens where and as large as it was left, for the library that is open.
    private func keepFrame() {
        guard let w = view.window, w.isVisible, !w.styleMask.contains(.fullScreen), App.shared.front === self || App.shared.front == nil else { return }
        Preferences.store.set(w.frameDescriptor, forKey: "windowFrame")
    }
    func windowWillClose(_ notification: Notification) { rememberPlace(); keepFrame(); opening?.cancel(); area.release(); App.shared.closed(self) }
    /// What is typed in the search field or another field is its own: Command-Z in a note never answers for it, and in the field it never touches a note.
    private let fields = UndoManager()
    func windowWillReturnUndoManager(_ window: NSWindow) -> UndoManager? { if let t = window.firstResponder as? NSTextView, !(t is WritingView) { return fields }; return (window.firstResponder as? WritingView).flatMap { _ in area.activeEditor?.session.undo } ?? App.shared.undo }
    func window(_ window: NSWindow, willPositionSheet sheet: NSWindow, using rect: NSRect) -> NSRect { rect }

    @objc private func libraryMoved() {
        if library.state == .ready {
            let alive = selection.filter { library[$0].map { !searching && scope.holds($0) || searching || $0.id == session?.id } ?? false }
            if alive != selection { selection = alive }
            if session == nil, selection.isEmpty, !restored { restore() } else if session == nil, case .ready = library.state, selection.count == 1 { select(selection, at: nil) }
        } else if area.session == nil { area.showNothing(0) }
        title()
    }
    private var searching: Bool { !list.searching.isEmpty }
    private var restored = false
    var startsWith: String?
    /// Reopens the last place once the library is ready.
    private func restore() {
        restored = true
        if let id = startsWith, let n = library[id] { scope = .all; sidebar.select(scope); list.reload(); select([n.id], at: nil); return }
        if let data = Preferences.store.data(forKey: "lastScope"), let s = try? JSONDecoder().decode(Scope.self, from: data), s.project == nil || library.projects.contains(s.project!) { scope = s }
        sidebar.select(scope); list.reload()
        let last = Preferences.store.string(forKey: "lastNote")
        let id = library.notes(in: scope).contains { $0.id == last } ? last : library.notes(in: scope).first?.id
        if let id { select([id], at: nil); list.select([id], scroll: true) } else { area.showNothing(0) }
    }
    private func title() {
        guard let window = view.window else { return }
        window.title = searching ? "Search" : scope.title
        let n = searching ? list.rows.filter { $0.id != nil }.count : library.count(scope)
        window.subtitle = library.state == .ready ? (searching ? "\(n) result\(n == 1 ? "" : "s")" : "\(n) note\(n == 1 ? "" : "s")") : ""
        window.isDocumentEdited = [session, secondSession].compactMap { $0 }.contains { if case .failed = $0.save { true } else { false } }
        (view.window?.tab)?.title = session?.title ?? window.title
    }

    // Browsing -----------------------------------------------------------------------------

    func show(_ next: Scope) {
        if searching { searchItem?.searchField.stringValue = ""; list.find("") }
        guard next != scope else { sidebar.select(next); return }
        scope = next; sidebar.select(next); selection = []
        Preferences.store.set(try? JSONEncoder().encode(next), forKey: "lastScope")
        list.reload()
        if let id = session?.id, library[id].map(next.holds) ?? false { selection = [id]; list.select([id], scroll: true) }
        else if let first = library.notes(in: next).first { select([first.id], at: nil); list.select([first.id], scroll: true) }
        else { area.showNothing(0); inspector.show(nil) }
        title()
    }
    func select(_ ids: [String], at target: Destination?) {
        rememberPlace()
        selection = ids
        opening?.cancel()
        guard ids.count == 1, let id = ids.first else { area.showNothing(ids.count); inspector.show(nil); refreshToolbar(); return }
        if let s = library.openSession(id) { open(s, at: target); return }
        opening = Task { [weak self] in
            guard let self else { return }
            do { let s = try await library.session(id); if !Task.isCancelled, selection == [id] { open(s, at: target) } }
            catch { if !Task.isCancelled { present(error) } }
        }
    }
    /// Keeps where work in this project is, on this Mac only, before another note takes its place.
    func rememberPlace() { if let place = area.resumePlace(), let project = session?.document.project { ResumePlace.keep(place, for: project)
        // Also what Catch Me Up compares with later: the note as it was when it was first left.
        let l = library; Task { struct None: Decodable {}; let _: None? = try? await l.call("left", ["id": .string(place.main.note), "page": .int(place.main.page ?? 0)].merging(place.main.caret.map { ["offset": .int($0)] } ?? [:]) { $1 }.json) } } }
    /// Opens a project where it was left: the note, what was beside it, page, zoom and caret.
    func resume(_ project: String, _ place: ResumePlace) {
        opening?.cancel()
        perform { [self] in
            let s = try await library.session(place.main.note)
            let beside = place.beside.flatMap { library[$0.note]?.deleted == false ? $0 : nil }
            let second = if let beside { try await library.session(beside.note) } else { NoteSession?.none }
            if scope != .project(project) { rememberPlace(); scope = .project(project); sidebar.select(scope); Preferences.store.set(try? JSONEncoder().encode(scope), forKey: "lastScope") }
            if searching { searchItem?.searchField.stringValue = ""; list.find("") }
            list.reload(); selection = [s.id]; list.select([s.id], scroll: true)
            if list.showsGallery { arrangeGallery(reading: true) }
            area.closeBeside()
            open(s, at: place.main.destination(s))
            if let second, let beside { area.showBeside(second, at: beside.destination(second)); refreshToolbar() }
            area.apply(place)
        }
    }
    private func open(_ s: NoteSession, at target: Destination?) {
        area.show(s, at: target); inspector.show(s); Preferences.store.set(s.id, forKey: "lastNote"); title(); refreshToolbar(); rooms.documentMoved()
        // Going to a place in the note is something to see, so it is done where the note is.
        if target != nil { go(.write) }
    }
    /// Opens a note from anywhere, changing the list only when it is not already showing it.
    func open(_ id: String, at target: Destination? = nil) {
        guard let n = library[id] else { return }
        if let s = session { back.append((s.id, currentPlace)); if back.count > 50 { back.removeFirst() } }
        if !list.rows.contains(where: { $0.id == id }) { if searching { searchItem?.searchField.stringValue = ""; list.find("") }; if !scope.holds(n) { scope = n.deleted ? .trash : .all; sidebar.select(scope) }; list.reload() }
        select([id], at: target); list.select([id], scroll: true)
        if list.showsGallery, !readingFromGallery { arrangeGallery(reading: true) }
    }
    /// A card was opened with a double click or Return.
    func openFromGallery() { if session != nil || selection.count == 1 { arrangeGallery(reading: true); if let e = area.activeEditor { view.window?.makeFirstResponder(e.text) } } }
    private var currentPlace: Destination? { area.pages.map { Destination(id: $0.session.id, title: "", kind: .pdf, page: $0.page, excerpt: nil, stroke: nil) } }
    @objc func goBack(_ sender: Any?) { if let (id, place) = back.popLast() { let keep = back; open(id, at: place); back = keep } }
    func openBeside(id: String, at target: Destination? = nil) { perform { [self] in area.showBeside(try await library.session(id), at: target); refreshToolbar() } }
    func besideClosed() { refreshToolbar() }
    func openWindow(_ id: String) { App.shared.openWindow(note: id) }
    func focusEditor() { if let e = area.editor { e.focusText() } else if let p = area.pages { view.window?.makeFirstResponder(p.paper) } else if let i = area.ink { view.window?.makeFirstResponder(i.canvas) } }
    /// Follows a Folio link, or hands a web link to the browser.
    func follow(_ uri: String, beside: Bool) {
        if uri.hasPrefix("folio://") {
            perform { [self] in
                let d: Destination = try await library.call("resolveLink", ["uri": .string(uri)])
                let target = d.page == nil && d.excerpt == nil && d.stroke == nil ? nil : d
                if beside { openBeside(id: d.id, at: target) } else { open(d.id, at: target) }
            }
        } else if uri.hasPrefix("#") { if let h = Outline.headings(area.activeEditor?.liveText ?? "").first(where: { $0.title.lowercased().replacingOccurrences(of: " ", with: "-") == uri.dropFirst().lowercased() }) { area.activeEditor?.reveal(h.offset) } }
        else if let url = URL(string: uri), ["http", "https", "mailto"].contains(url.scheme?.lowercased() ?? "") { NSWorkspace.shared.open(url) }
        else { present(HelperError(code: "link", message: "Folio can\u{2019}t open \u{201c}\(uri)\u{201d}.")) }
    }

    func selectionMoved() { inspector.selectionMoved(); refreshToolbar() }
    func pageMoved() { inspector.pageMoved() }
    /// A place in the main note, which is the one the panels speak of. The caret may be in the note beside it.
    func reveal(_ offset: Int, length: Int = 0) { if area.editor == nil { showText(nil) }; area.editor?.reveal(offset, length: length) }
    func documentMoved() { title(); inspector.documentMoved(); refreshToolbar() }
    /// The search finished, so the window says how many notes it found.
    func resultsMoved() { title() }
    private weak var share: NSSharingServicePickerToolbarItem?
    private func refreshToolbar() {
        view.window?.toolbar?.validateVisibleItems()
        modeControl?.selectedSegment = area.mode == .text ? 0 : area.mode == .pages ? 1 : 2
        modeControl?.isEnabled = area.canChangeMode
        let kept = session?.document.localOnly == true
        share?.isEnabled = session != nil && !kept; share?.toolTip = kept ? "This note is kept on this Mac. To hand it over, export it from the File menu." : "Share"
        // What sets text has nothing to set in the other two workspaces, so it steps aside there.
        if #available(macOS 15, *) { for i in view.window?.toolbar?.items ?? [] where [Item.mode, Item.format, Item.task, Item.insert, Item.highlight].contains(i.itemIdentifier) { i.isHidden = rooms.room != .write } }
    }

    func perform(_ work: @escaping () async throws -> Void) { Task { do { try await work() } catch is CancellationError {} catch { present(error) } } }
    func present(_ error: Error) { if (error as? HelperError)?.code == "cancelled" { return }; Prompt.tell("That didn\u{2019}t work", (error as? HelperError)?.message ?? error.localizedDescription, in: view.window) }

    // Window -------------------------------------------------------------------------------

    func makeWindow() -> NSWindow {
        let window = NSWindow(contentViewController: self)
        window.styleMask = [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView]
        window.toolbarStyle = .unified; window.titlebarSeparatorStyle = .automatic; window.minSize = NSSize(width: 760, height: 480)
        window.setContentSize(NSSize(width: 1440, height: 868)); window.center()
        if App.shared.front == nil, let frame = Preferences.store.string(forKey: "windowFrame") { window.setFrame(from: frame) }
        window.tabbingMode = .automatic; window.tabbingIdentifier = "Folio"; window.delegate = self; window.isReleasedWhenClosed = false
        let toolbar = NSToolbar(identifier: "FolioMain"); toolbar.delegate = self; toolbar.displayMode = .iconOnly; toolbar.allowsUserCustomization = true; toolbar.autosavesConfiguration = true; toolbar.centeredItemIdentifiers = [Item.room]
        window.toolbar = toolbar
        // A toolbar that was arranged before there were workspaces gets the switch once. Whoever takes it out again keeps it out.
        if !Preferences.store.bool(forKey: "toolbarHasRooms") { Preferences.store.set(true, forKey: "toolbarHasRooms"); if !toolbar.items.contains(where: { $0.itemIdentifier == Item.room }) { toolbar.insertItem(withItemIdentifier: Item.room, at: toolbar.items.firstIndex { $0.itemIdentifier == Item.sync } ?? toolbar.items.count) } }
        title()
        return window
    }
    private weak var modeControl: NSSegmentedControl?
    private weak var roomControl: NSSegmentedControl?
    /// One way for the toolbar, the menu and everything else that leads somewhere.
    func go(_ r: Room) { rooms.go(r); roomControl?.selectedSegment = r.index; refreshToolbar() }
    @objc func changeRoom(_ sender: Any?) { let n = (sender as? NSSegmentedControl)?.selectedSegment ?? (sender as? NSMenuItem)?.tag ?? 0; go(Room.allCases[min(2, max(0, n))]) }
    private weak var syncItem: SyncToolbarItem?
    private enum Item { static let room = id("room"), sync = id("sync"), new = id("new"), view = id("view"), format = id("format"), task = id("task"), insert = id("insert"), mode = id("mode"), ask = id("ask"), share = id("share"), search = id("search"), divider = id("divider"), highlight = id("highlight")
        static func id(_ s: String) -> NSToolbarItem.Identifier { .init("studio.folio." + s) } }
    func toolbarDefaultItemIdentifiers(_ t: NSToolbar) -> [NSToolbarItem.Identifier] { [.toggleSidebar, .sidebarTrackingSeparator, .flexibleSpace, Item.view, Item.new, Item.divider, Item.mode, Item.format, Item.task, Item.insert, Item.highlight, .flexibleSpace, Item.room, .flexibleSpace, Item.sync, Item.ask, Item.share, Item.search, .inspectorTrackingSeparator, .flexibleSpace, .toggleInspector] }
    func toolbarAllowedItemIdentifiers(_ t: NSToolbar) -> [NSToolbarItem.Identifier] { toolbarDefaultItemIdentifiers(t) + [.space, .print] }
    func toolbar(_ t: NSToolbar, itemForItemIdentifier id: NSToolbarItem.Identifier, willBeInsertedIntoToolbar: Bool) -> NSToolbarItem? {
        func button(_ label: String, _ symbol: String, _ action: Selector, _ tip: String) -> NSToolbarItem {
            let i = NSToolbarItem(itemIdentifier: id); i.label = label; i.paletteLabel = label; i.toolTip = tip; i.image = NSImage(systemSymbolName: symbol, accessibilityDescription: label); i.isBordered = true; i.action = action; i.target = self; return i
        }
        func menu(_ label: String, _ symbol: String, _ tip: String, _ menu: NSMenu) -> NSToolbarItem {
            let i = NSMenuToolbarItem(itemIdentifier: id); i.label = label; i.paletteLabel = label; i.toolTip = tip; i.image = NSImage(systemSymbolName: symbol, accessibilityDescription: label); i.menu = menu; i.showsIndicator = false; return i
        }
        switch id {
        case Item.divider: return NSTrackingSeparatorToolbarItem(identifier: id, splitView: splitView, dividerIndex: 1)
        case Item.room:
            let c = NSSegmentedControl(labels: Room.allCases.map(\.rawValue), trackingMode: .selectOne, target: self, action: #selector(changeRoom(_:))); c.segmentDistribution = .fillEqually; c.selectedSegment = rooms.room.index; c.setAccessibilityLabel("Workspace")
            for (i, tip) in ["Your pages and drafts", "Questions and the passages that answer them", "What this note is tied to, and its past"].enumerated() { c.setToolTip(tip, forSegment: i); c.setWidth(86, forSegment: i) }
            let i = NSToolbarItem(itemIdentifier: id); i.label = "Workspace"; i.paletteLabel = "Workspace"; i.view = c; i.visibilityPriority = .high; roomControl = c; return i
        case Item.sync: let i = SyncToolbarItem(itemIdentifier: id); i.show(library.sync); syncItem = i; return i
        case Item.new: return button("New Note", "square.and.pencil", #selector(newNote(_:)), "New Note")
        case Item.view:
            let g = NSToolbarItemGroup(itemIdentifier: id, images: [NSImage(systemSymbolName: "list.bullet", accessibilityDescription: "List")!, NSImage(systemSymbolName: "square.grid.2x2", accessibilityDescription: "Gallery")!], selectionMode: .selectOne, labels: ["List", "Gallery"], target: self, action: #selector(changeListView(_:)))
            g.label = "View"; g.selectedIndex = list.showsGallery ? 1 : 0; return g
        case Item.mode:
            let c = NSSegmentedControl(images: [("text.justify.left", "Text"), ("doc.text.image", "Pages"), ("rectangle.split.2x1", "Pages and Text")].map { NSImage(systemSymbolName: $0.0, accessibilityDescription: $0.1)! }, trackingMode: .selectOne, target: self, action: #selector(changeMode(_:)))
            for (i, tip) in ["Text", "Pages", "Pages and Text"].enumerated() { c.setToolTip(tip, forSegment: i) }
            let i = NSToolbarItem(itemIdentifier: id); i.label = "Show"; i.view = c; modeControl = c; DispatchQueue.main.async { self.refreshToolbar() }; return i
        case Item.format: return menu("Format", "textformat", "Text styles", MainMenu.styles())
        case Item.task: return button("Checklist", "checklist", #selector(WritingView.toggleTaskStyle(_:)), "Make a Checklist").responder()
        case Item.insert: return menu("Insert", "plus", "Insert a link, citation, table or formula", MainMenu.insertions())
        case Item.highlight: let i = button("Highlight", "highlighter", #selector(highlightSelection(_:)), "Highlight Selected Text, or Click to Keep Highlighting"); highlightItem = i; return i
        case Item.ask: return button("Ask", "text.quote", #selector(askAboutSelection(_:)), "Ask About the Selection")
        case Item.share: let i = NSSharingServicePickerToolbarItem(itemIdentifier: id); i.label = "Share"; i.autovalidates = false; i.delegate = self; if willBeInsertedIntoToolbar { share = i }; DispatchQueue.main.async { self.refreshToolbar() }; return i
        case Item.search: let i = NSSearchToolbarItem(itemIdentifier: id); i.searchField.placeholderString = "Search"; i.searchField.delegate = self; i.searchField.setAccessibilityLabel("Search library"); i.preferredWidthForSearchField = 190; i.resignsFirstResponderWithCancel = true; searchItem = i; return i
        default: return nil
        }
    }
    func controlTextDidChange(_ n: Notification) { if let f = n.object as? NSSearchField { list.find(f.stringValue); title() } }
    func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
        switch selector {
        case #selector(NSResponder.insertNewline(_:)), #selector(NSResponder.moveDown(_:)):
            guard searching, let first = list.rows.first(where: { $0.id != nil })?.id else { return false }
            view.window?.makeFirstResponder(list.table); if selection.isEmpty || !list.rows.contains(where: { $0.id == selection.first }) { list.table.selectRowIndexes([0], byExtendingSelection: false); _ = first }; return true
        default: return false
        }
    }
    @objc private func changeListView(_ g: NSToolbarItemGroup) { list.showGallery(g.selectedIndex == 1); arrangeGallery(reading: false) }
    @objc private func changeMode(_ c: NSSegmentedControl) { area.setMode([.text, .pages, .both][c.selectedSegment]); refreshToolbar() }

    // View commands ------------------------------------------------------------------------

    @objc func searchLibrary(_ sender: Any?) { if focused != nil { toggleFocus(nil) }; searchItem?.beginSearchInteraction() }
    @objc func showList(_ sender: Any?) { list.showGallery(false); arrangeGallery(); view.window?.toolbar?.items.compactMap { $0 as? NSToolbarItemGroup }.first?.selectedIndex = 0 }
    @objc func showGallery(_ sender: Any?) { list.showGallery(true); arrangeGallery(reading: false); view.window?.toolbar?.items.compactMap { $0 as? NSToolbarItemGroup }.first?.selectedIndex = 1 }
    @objc func showText(_ sender: Any?) { area.setMode(.text); refreshToolbar() }
    @objc func showPages(_ sender: Any?) { area.setMode(.pages); refreshToolbar() }
    @objc func showBoth(_ sender: Any?) { area.setMode(.both); refreshToolbar() }
    @objc func closeSideNote(_ sender: Any?) { area.closeBeside() }
    /// Panels slide only when the window can be seen and motion is wanted. Otherwise they change at once.
    private func moving(_ item: NSSplitViewItem) -> NSSplitViewItem {
        let seen = view.window?.occlusionState.contains(.visible) == true && CGDisplayIsAsleep(CGMainDisplayID()) == 0
        return seen && !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? item.animator() : item
    }
    @objc func toggleNotesList(_ sender: Any?) {
        if list.showsGallery { arrangeGallery(reading: !readingFromGallery && session != nil); return }
        yielded.remove("list"); if listItem.isCollapsed { hold(listItem) } else { justOpened = nil }; moving(listItem).isCollapsed.toggle(); fit(keeping: listItem.isCollapsed ? nil : listItem)
    }
    override func toggleInspector(_ sender: Any?) {
        yielded.remove("inspector"); if inspectorItem.isCollapsed { hold(inspectorItem) } else { justOpened = nil }; moving(inspectorItem).isCollapsed.toggle(); fit(keeping: inspectorItem.isCollapsed ? nil : inspectorItem)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [inspector] in inspector.refresh() }
    }
    override func toggleSidebar(_ sender: Any?) { yielded.remove("sidebar"); if sidebarItem.isCollapsed { hold(sidebarItem) } else { justOpened = nil }; super.toggleSidebar(sender); fit(keeping: sidebarItem.isCollapsed ? nil : sidebarItem) }
    @objc func newProject(_ sender: Any?) { sidebar.newProject(sender) }
    func showInspector(_ tab: InspectorModel.Tab) { inspector.tab = tab; yielded.remove("inspector"); if inspectorItem.isCollapsed { hold(inspectorItem); moving(inspectorItem).isCollapsed = false }; fit(keeping: inspectorItem)
        // Two columns of numbers and a passage need more room than a list does.
        if tab == .evidence { DispatchQueue.main.async { [self] in if !inspectorItem.isCollapsed, inspectorItem.viewController.view.frame.width < 352 { splitView.setPosition(splitView.bounds.width - 352, ofDividerAt: 2) } } }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [inspector] in inspector.refresh() } }
    var inspectorShown: Bool { !inspectorItem.isCollapsed }
    @objc func toggleFocus(_ sender: Any?) {
        // Hold the sentence being written where it is while the columns around it move.
        if focused == nil, list.showsGallery, !readingFromGallery { guard session != nil else { return }; arrangeGallery(reading: true) }
        let editor = area.activeEditor
        if let f = focused {
            focused = nil; sidebarItem.isCollapsed = f.sidebar; listItem.isCollapsed = f.list; inspectorItem.isCollapsed = f.inspector
            if let bar = focusToolbar { view.window?.toolbar?.isVisible = bar; view.window?.toolbar?.autosavesConfiguration = true; focusToolbar = nil }
            view.window?.titleVisibility = .visible; fit()
        } else {
            focused = (sidebarItem.isCollapsed, listItem.isCollapsed, inspectorItem.isCollapsed); sidebarItem.isCollapsed = true; listItem.isCollapsed = true; inspectorItem.isCollapsed = true
            // Only the page is left: the toolbar and the title step back with the columns and return with them.
            // The toolbar remembers whether it is shown. Hiding it for focus mode must not be remembered, or quitting
            // from focus mode would open the next window without a toolbar.
            focusToolbar = view.window?.toolbar?.isVisible; view.window?.toolbar?.autosavesConfiguration = false
            view.window?.toolbar?.isVisible = false; view.window?.titleVisibility = .hidden
        }
        if let editor { view.window?.makeFirstResponder(editor.text); DispatchQueue.main.async { editor.text.scrollRangeToVisible(editor.text.selectedRange()) } }
    }
    var inFocus: Bool { focused != nil }
    override func cancelOperation(_ sender: Any?) { if focused != nil { toggleFocus(sender) } }
    @objc func zoomIn(_ sender: Any?) { zoom(1.18, 1) }
    @objc func zoomOut(_ sender: Any?) { zoom(1 / 1.18, -1) }
    private func zoom(_ factor: CGFloat, _ points: CGFloat) {
        let responder = view.window?.firstResponder as? NSView
        if let p = area.activePages, area.activeEditor == nil || responder?.isDescendant(of: p.view) == true { p.paper.zoom(by: factor, at: CGPoint(x: p.paper.bounds.midX, y: p.paper.bounds.midY)) }
        else if let i = area.activeInk, area.activeEditor == nil || responder?.isDescendant(of: i.view) == true { i.zoom(factor) }
        else { Preferences.type.size = max(13, min(36, Preferences.type.size + points)) }
    }
    @objc func actualSize(_ sender: Any?) {
        if area.activeEditor == nil, let p = area.activePages { p.paper.autoScales = true } else if area.activeEditor == nil, let i = area.activeInk { i.zoom(nil) } else { Preferences.type.size = 17 }
    }
    @objc func nextPage(_ sender: Any?) { if let p = area.activePages { p.paper.goToNextPage(sender) } else if let i = area.activeInk { i.go(to: i.page + 1) } }
    @objc func previousPage(_ sender: Any?) { if let p = area.activePages { p.paper.goToPreviousPage(sender) } else if let i = area.activeInk { i.go(to: max(0, i.page - 1)) } }
    @objc func goToPage(_ sender: Any?) {
        let count = area.activePages?.pageCount ?? area.activeInk?.canvas.sheets.count ?? 0
        Prompt.text("Go to page", "Page number", "\((area.activePages?.page ?? area.activeInk?.page ?? 0) + 1)", "Go", message: "1 to \(count)", in: view.window) { [self] t in
            guard let n = Int(t), (1...max(1, count)).contains(n) else { NSSound.beep(); return }
            area.activePages?.go(to: n - 1); area.activeInk?.go(to: n - 1)
        }
    }
    @objc func toggleBookmark(_ sender: Any?) {
        guard let s = area.activePages?.session ?? area.activeInk?.session, let page = area.activePages?.page ?? area.activeInk?.page else { return }
        var marks = s.document.bookmarks; if let i = marks.firstIndex(of: page) { marks.remove(at: i) } else { marks.append(page) }
        Task { await s.patch(["bookmarks": .array(marks.map(JSON.int))]); inspector.documentMoved() }
    }
    var pageIsBookmarked: Bool { guard let s = area.activePages?.session ?? area.activeInk?.session, let p = area.activePages?.page ?? area.activeInk?.page else { return false }; return s.document.bookmarks.contains(p) }
    @objc func toggleAreaSelection(_ sender: Any?) { area.activePages?.paper.selectsArea.toggle() }

    @objc override func performTextFinderAction(_ sender: Any?) {
        let tag = (sender as? NSMenuItem)?.tag ?? NSTextFinder.Action.showFindInterface.rawValue
        if area.activeEditor == nil, let p = area.activePages {
            switch NSTextFinder.Action(rawValue: tag) { case .nextMatch: p.findNext(1); case .previousMatch: p.findNext(-1); case .hideFindInterface: p.endFind(); default: p.beginFind() }
        } else if let e = area.activeEditor { e.focusText(); e.text.performTextFinderAction(sender) }
    }

    // Validation ---------------------------------------------------------------------------

    func validateToolbarItem(_ item: NSToolbarItem) -> Bool { item.action.map { allows($0, nil) } ?? true }
    func validateMenuItem(_ item: NSMenuItem) -> Bool { item.action.map { allows($0, item) } ?? true }
    override func validateUserInterfaceItem(_ item: NSValidatedUserInterfaceItem) -> Bool { (item.action == #selector(NSSplitViewController.toggleSidebar(_:)) || item.action == #selector(NSSplitViewController.toggleInspector(_:))) ? super.validateUserInterfaceItem(item) : item.action.map { allows($0, item as? NSMenuItem) } ?? true }
    private var picked: [NoteItem] { selection.compactMap { library[$0] } }
    /// Command-Delete belongs to the words being written: there it deletes to the start of the line, never the note.
    private var erasing: Bool { guard let e = NSApp.currentEvent, e.type == .keyDown, e.charactersIgnoringModifiers == "\u{7f}", let t = view.window?.firstResponder as? NSTextView else { return false }; return t.isEditable }
    private func allows(_ action: Selector, _ item: NSMenuItem?) -> Bool {
        let notes = picked, one = session?.document, live = !notes.isEmpty && notes.allSatisfy { !$0.deleted }, ready = library.state == .ready
        func title(_ t: String) { item?.title = t }
        func check(_ on: Bool) { item?.state = on ? .on : .off }
        switch action {
        case #selector(newNote(_:)), #selector(newDraft(_:)), #selector(importDocuments(_:)), #selector(exportArchive(_:)), #selector(searchLibrary(_:)), #selector(showConflicts(_:)), #selector(quickOpen(_:)): return ready
        case #selector(moveToTrash(_:)): return live && !erasing
        case #selector(moveToProject(_:)), #selector(moveToNewProject(_:)): return live
        case #selector(restoreSelected(_:)): return !notes.isEmpty && notes.allSatisfy(\.deleted)
        case #selector(togglePinned(_:)): title(live && notes.allSatisfy(\.pinned) ? "Unpin Note" : "Pin Note"); return live
        case #selector(toggleQueue(_:)): title(live && notes.allSatisfy(\.queued) ? "Remove from Reading Queue" : "Add to Reading Queue"); return live
        case #selector(toggleArchive(_:)): title(live && notes.allSatisfy(\.archived) ? "Move Out of Archive" : "Archive"); return live
        case #selector(duplicateNote(_:)), #selector(openInNewWindow(_:)), #selector(copyLink(_:)), #selector(showInfo(_:)), #selector(showHistory(_:)), #selector(saveVersion(_:)), #selector(rememberInProject(_:)), #selector(openBeside(_:)): return one != nil
        case #selector(compareSources(_:)), #selector(showEvidenceBoard(_:)), #selector(showLinks(_:)), #selector(showEvidence(_:)): return ready && (one != nil || scope.project != nil)
        case #selector(exportMarkdown(_:)), #selector(exportDraft(_:)): return one != nil
        case #selector(exportPages(_:)): return one != nil && area.canChangeMode
        case #selector(exportNote(_:)): return one != nil && one?.kind != .pdf
        case #selector(exportAnnotated(_:)), #selector(exportBibTeX(_:)), #selector(exportCSL(_:)): return one?.kind == .pdf
        case #selector(printDocument(_:)): return one != nil
        case #selector(insertLink(_:)), #selector(addLink(_:)), #selector(insertCitation(_:)), #selector(insertBibliography(_:)): return area.activeEditor?.text.isEditable ?? false
        case #selector(highlightSelection(_:)):
            check(highlighting); if area.activePages == nil, highlighting { highlighting = false }
            return area.activePages != nil
        case #selector(underlineSelection(_:)), #selector(quoteSelection(_:)): return area.activePages?.selectedLines != nil
        case #selector(askAboutSelection(_:)): return one != nil
        case #selector(recognizePage(_:)): return area.activePages != nil
        case #selector(recognizeHandwriting(_:)), #selector(editTranscript(_:)), #selector(insertDrawing(_:)), #selector(exportSelectionSVG(_:)): return !selectedInk.isEmpty
        case #selector(exportSelectionPNG(_:)): return !selectedInk.isEmpty || area.activePages?.paper.area != nil
        case #selector(saveFrame(_:)): return session?.document.kind == .canvas && area.activeInk?.canvas.selection != nil
        case #selector(showText(_:)): check(area.mode == .text); return one != nil
        case #selector(showPages(_:)): check(area.mode == .pages && area.canChangeMode); return area.canChangeMode
        case #selector(showBoth(_:)): check(area.mode == .both); return area.canChangeMode
        case #selector(showList(_:)): check(!list.showsGallery); return true
        case #selector(showGallery(_:)): check(list.showsGallery); return true
        case #selector(toggleNotesList(_:)): title(listItem.isCollapsed ? "Show Notes List" : "Hide Notes List"); return focused == nil
        case #selector(toggleFocus(_:)): title(focused == nil ? "Enter Focus Mode" : "Exit Focus Mode"); return one != nil || focused != nil
        case #selector(closeSideNote(_:)): return area.beside != nil
        case #selector(goBack(_:)): return !back.isEmpty
        case #selector(nextPage(_:)), #selector(previousPage(_:)), #selector(goToPage(_:)): return area.activePages != nil || area.activeInk != nil
        case #selector(toggleBookmark(_:)): title(pageIsBookmarked ? "Remove Bookmark" : "Bookmark This Page"); return area.activePages != nil || area.activeInk != nil
        case #selector(toggleAreaSelection(_:)): check(area.activePages?.paper.selectsArea ?? false); return area.activePages != nil
        case #selector(NSResponder.performTextFinderAction(_:)): return area.activeEditor != nil || area.activePages != nil
        default: return true
        }
    }
    var selectedInk: [InkShape] { area.activeInk?.canvas.selectedShapes ?? area.activePages?.selectedInk ?? [] }
    func showPassage(_ p: Passage, in s: NoteSession, from view: NSView, rect: CGRect) { asTool?.close(); let pop = PassagePopover(p, session: s, workspace: self); asTool = pop; pop.show(relativeTo: rect.intersection(view.bounds), of: view, preferredEdge: .maxY) }
}
extension NSToolbarItem { func responder() -> NSToolbarItem { target = nil; return self } }
extension WorkspaceController: NSSharingServicePickerToolbarItemDelegate {
    func items(for item: NSSharingServicePickerToolbarItem) -> [Any] { guard let s = session, !s.document.localOnly else { return [] }; return s.document.pdfURL.map { [$0] } ?? [s.title + "\n\n" + s.liveText] }
}

/// A quiet line in the toolbar saying where the tablet link stands. It opens Settings ▸ Tablet, or the
/// review sheet when two versions of a note are waiting for a choice. While there is
/// no tablet and never was, it is hidden rather than removed, so the toolbar's saved arrangement never changes.
@MainActor final class SyncToolbarItem: NSToolbarItem {
    private let button = NSButton(title: "", target: nil, action: nil)
    override init(itemIdentifier: NSToolbarItem.Identifier) {
        super.init(itemIdentifier: itemIdentifier)
        label = "Sync Status"; paletteLabel = "Sync Status"
        button.isBordered = false; button.imagePosition = .imageLeading; button.imageHugsTitle = true
        button.font = .systemFont(ofSize: NSFont.smallSystemFontSize); button.contentTintColor = .secondaryLabelColor
        button.lineBreakMode = .byTruncatingTail
        button.target = self; button.action = #selector(openTablet(_:))
        button.setAccessibilityRole(.button)
        button.widthAnchor.constraint(lessThanOrEqualToConstant: 240).isActive = true
        view = button
        visibilityPriority = .low
    }
    func show(_ status: SyncStatus?) {
        let text = status?.text ?? ""
        button.title = text
        button.image = status.flatMap { NSImage(systemSymbolName: $0.symbol, accessibilityDescription: nil) }
        reviewing = status?.link == .conflict
        // A state that needs the person stands out; everything else stays quiet.
        button.contentTintColor = status?.link == .conflict || status?.link == .denied ? .systemOrange : .secondaryLabelColor
        button.toolTip = status.map { reviewing ? "\($0.text). Review the notes that have two versions." : $0.problem.map { p in "\(p) Open Tablet settings." } ?? "\($0.text). Open Tablet settings." }
        button.setAccessibilityLabel(text.isEmpty ? "Sync status" : "Sync status: \(text)")
        isHidden = !(status?.showsInToolbar ?? false)
    }
    private var reviewing = false
    @objc private func openTablet(_ sender: Any?) {
        // "Review conflict" leads to the review, as its words promise.
        if reviewing, NSApp.sendAction(#selector(WorkspaceController.showConflicts(_:)), to: nil, from: sender) { return }
        App.shared.showSettings(.tablet)
    }
}
