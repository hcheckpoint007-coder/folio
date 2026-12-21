import AppKit

@MainActor final class SidebarController: NSViewController, NSOutlineViewDataSource, NSOutlineViewDelegate, NSMenuDelegate, NSTextFieldDelegate {
    final class Node: NSObject { let scope: Scope?, title: String; var children: [Node] = []
        init(_ scope: Scope?, _ title: String, _ children: [Node] = []) { self.scope = scope; self.title = title; self.children = children } }
    private let library: Library
    unowned let workspace: WorkspaceController
    let outline = NSOutlineView()
    private var groups: [Node] = []
    private var counts: [Scope: Int] = [:]
    private var applying = false

    init(library: Library, workspace: WorkspaceController) { self.library = library; self.workspace = workspace; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }

    override func loadView() {
        let column = NSTableColumn(identifier: .init("main")); outline.addTableColumn(column); outline.outlineTableColumn = column
        outline.headerView = nil; outline.style = .sourceList; outline.floatsGroupRows = false; outline.rowSizeStyle = .default
        outline.dataSource = self; outline.delegate = self; outline.allowsEmptySelection = false
        outline.autosaveExpandedItems = false
        outline.setAccessibilityLabel("Library")
        outline.registerForDraggedTypes([.folioNotes, .fileURL, .string, .URL])
        let menu = NSMenu(); menu.delegate = self; outline.menu = menu
        let scroll = NSScrollView(); scroll.documentView = outline; scroll.hasVerticalScroller = true; scroll.autohidesScrollers = true; scroll.drawsBackground = false
        let add = NSButton(title: "New Project", image: NSImage(systemSymbolName: "plus.circle", accessibilityDescription: nil)!, target: self, action: #selector(newProject(_:)))
        add.isBordered = false; add.imagePosition = .imageLeading; add.contentTintColor = .secondaryLabelColor; add.font = .systemFont(ofSize: 12)
        add.attributedTitle = NSAttributedString(string: " New Project", attributes: [.foregroundColor: NSColor.secondaryLabelColor, .font: NSFont.systemFont(ofSize: 12)])
        view = NSView()
        for v in [scroll, add] { v.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(v) }
        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: view.topAnchor), scroll.leadingAnchor.constraint(equalTo: view.leadingAnchor), scroll.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scroll.bottomAnchor.constraint(equalTo: add.topAnchor, constant: -6),
            add.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 14), add.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -12),
        ])
        NotificationCenter.default.addObserver(self, selector: #selector(reload), name: .libraryChanged, object: library)
        reload()
    }

    @objc func reload() {
        var scopes: [Scope] = [.all, .pinned, .queue, .papers]
        for s in [Scope.memory, .generated, .archive] where library.count(s) > 0 { scopes.append(s) }
        scopes.append(.trash)
        let projects = library.projects
        let next = scopes + projects.map(Scope.project)
        counts = Dictionary(next.map { ($0, library.count($0)) }) { a, _ in a }
        let old = groups.flatMap { $0.children.compactMap(\.scope) }
        if next != old {
            groups = [Node(nil, "Library", scopes.map { Node($0, $0.title) }), Node(nil, "Projects", projects.map { Node(.project($0), $0) })]
            applying = true; outline.reloadData(); groups.forEach { outline.expandItem($0) }; applying = false
        } else { refreshCounts() }
        select(workspace.scope)
    }
    private func refreshCounts() {
        for row in 0..<outline.numberOfRows {
            if let node = outline.item(atRow: row) as? Node, let scope = node.scope, let cell = outline.view(atColumn: 0, row: row, makeIfNecessary: false) as? SidebarCell { cell.show(count: counts[scope] ?? 0, locked: scope.project.map(library.protected.contains) ?? false) }
        }
    }
    func select(_ scope: Scope) {
        guard let node = groups.flatMap(\.children).first(where: { $0.scope == scope }) else { return }
        let row = outline.row(forItem: node)
        if row >= 0, outline.selectedRow != row { applying = true; outline.selectRowIndexes([row], byExtendingSelection: false); applying = false }
    }

    func outlineView(_ v: NSOutlineView, numberOfChildrenOfItem item: Any?) -> Int { (item as? Node)?.children.count ?? (item == nil ? groups.count : 0) }
    func outlineView(_ v: NSOutlineView, child i: Int, ofItem item: Any?) -> Any { (item as? Node)?.children[i] ?? groups[i] }
    func outlineView(_ v: NSOutlineView, isItemExpandable item: Any) -> Bool { !((item as? Node)?.children.isEmpty ?? true) }
    func outlineView(_ v: NSOutlineView, isGroupItem item: Any) -> Bool { (item as? Node)?.scope == nil }
    func outlineView(_ v: NSOutlineView, shouldSelectItem item: Any) -> Bool { (item as? Node)?.scope != nil }
    func outlineView(_ v: NSOutlineView, viewFor column: NSTableColumn?, item: Any) -> NSView? {
        guard let node = item as? Node else { return nil }
        guard let scope = node.scope else {
            let cell = NSTableCellView(), text = NSTextField(labelWithString: node.title)
            text.translatesAutoresizingMaskIntoConstraints = false; cell.addSubview(text); cell.textField = text
            NSLayoutConstraint.activate([text.leadingAnchor.constraint(equalTo: cell.leadingAnchor), text.centerYAnchor.constraint(equalTo: cell.centerYAnchor)])
            return cell
        }
        let id = NSUserInterfaceItemIdentifier("row")
        let cell = v.makeView(withIdentifier: id, owner: nil) as? SidebarCell ?? { let c = SidebarCell(); c.identifier = id; return c }()
        cell.textField?.stringValue = node.title; cell.textField?.delegate = self; cell.textField?.isEditable = false
        cell.imageView?.image = NSImage(systemSymbolName: scope.symbol, accessibilityDescription: nil)
        cell.show(count: counts[scope] ?? 0, locked: scope.project.map(library.protected.contains) ?? false)
        return cell
    }
    func outlineViewSelectionDidChange(_ notification: Notification) {
        if !applying, let scope = (outline.item(atRow: outline.selectedRow) as? Node)?.scope { workspace.show(scope) }
    }

    // Projects ---------------------------------------------------------------------------

    private var clicked: Scope? { (outline.item(atRow: outline.clickedRow >= 0 ? outline.clickedRow : outline.selectedRow) as? Node)?.scope }
    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        func add(_ title: String, _ action: Selector) { menu.addItem(withTitle: title, action: action, keyEquivalent: "").target = self }
        if let project = clicked?.project {
            add("New Note", #selector(newNote(_:)))
            menu.addItem(.separator())
            add("Rename\u{2026}", #selector(rename(_:)))
            add("Evidence Board", #selector(evidence(_:)))
            if !library.protected.contains(project) { add("Keep Project on This Mac\u{2026}", #selector(protect(_:))) }
            menu.addItem(.separator())
            add("Move Notes to Trash\u{2026}", #selector(trash(_:)))
        } else { add("New Project\u{2026}", #selector(newProject(_:))) }
    }
    @objc private func newNote(_ sender: Any?) { if let scope = clicked { workspace.show(scope); workspace.newNote(sender) } }
    @objc private func evidence(_ sender: Any?) { if let p = clicked?.project { workspace.showEvidence(project: p) } }
    @objc func newProject(_ sender: Any?) {
        Prompt.text("New project", "Name", "", "Create", in: view.window) { [self] name in
            if !library.projects.contains(name) { library.addProject(name) }
            workspace.show(.project(name))
        }
    }
    @objc private func rename(_ sender: Any?) {
        guard let old = clicked?.project else { return }
        Prompt.text("Rename project", "Name", old, "Rename", in: view.window) { [self] name in
            guard name != old else { return }
            let ids = library.items.filter { $0.project == old }.map(\.id)
            if library.protected.contains(old) { workspace.present(HelperError(code: "protected", message: "\u{201c}\(old)\u{201d} is kept on this Mac, so it keeps its name.")); return }
            workspace.perform { [self] in
                library.forgetProject(old); library.addProject(name)
                if !ids.isEmpty { try await library.change(ids, ["project": .string(name)]) }
                workspace.show(.project(name))
            }
        }
    }
    @objc private func protect(_ sender: Any?) {
        guard let p = clicked?.project else { return }
        Prompt.confirm("Keep \u{201c}\(p)\u{201d} on this Mac?", "Its notes will never sync to a tablet or be sent to a cloud service. This can\u{2019}t be undone.", "Keep on This Mac", in: view.window) { [self] in
            workspace.perform { [self] in library.adopt(try await library.call("protect", ["project": .string(p)]) as LibrarySnapshot) }
        }
    }
    @objc private func trash(_ sender: Any?) {
        guard let p = clicked?.project else { return }
        let ids = library.items.filter { $0.project == p && !$0.deleted }.map(\.id)
        Prompt.confirm("Move \(ids.count) note\(ids.count == 1 ? "" : "s") to Trash?", "Notes in \u{201c}\(p)\u{201d} can be restored from Trash.", "Move to Trash", in: view.window) { [self] in library.forgetProject(p); workspace.trash(ids) }
    }

    // Drops ------------------------------------------------------------------------------

    func outlineView(_ v: NSOutlineView, validateDrop info: NSDraggingInfo, proposedItem item: Any?, proposedChildIndex index: Int) -> NSDragOperation {
        guard let scope = (item as? Node)?.scope, index == NSOutlineViewDropOnItemIndex else { return [] }
        if info.draggingPasteboard.types?.contains(.folioNotes) == true { switch scope { case .project, .trash, .pinned, .queue, .archive: return .move; default: return [] } }
        return scope.project != nil || scope == .all ? .copy : []
    }
    func outlineView(_ v: NSOutlineView, acceptDrop info: NSDraggingInfo, item: Any?, childIndex: Int) -> Bool {
        guard let scope = (item as? Node)?.scope else { return false }
        if let data = info.draggingPasteboard.string(forType: .folioNotes) { workspace.move(data.components(separatedBy: "\n"), to: scope); return true }
        if let files = info.draggingPasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL], !files.isEmpty { return workspace.importFiles(files, into: scope) }
        // Dropped text or a web link becomes a note in that project, after the same preview as Paste as New Note.
        if let text = WorkspaceController.sharedText(info.draggingPasteboard) { workspace.capture(text, into: scope.project ?? Preferences.inbox); return true }
        return false
    }
}

extension NSPasteboard.PasteboardType { static let folioNotes = NSPasteboard.PasteboardType("studio.folio.notes") }

final class SidebarCell: NSTableCellView {
    private let count = NSTextField(labelWithString: ""), lock = NSImageView()
    init() {
        super.init(frame: .zero)
        let image = NSImageView(), text = NSTextField(labelWithString: "")
        imageView = image; textField = text
        text.lineBreakMode = .byTruncatingTail; text.font = .systemFont(ofSize: 13)
        count.font = .monospacedDigitSystemFont(ofSize: 11, weight: .regular); count.textColor = .tertiaryLabelColor
        lock.image = NSImage(systemSymbolName: "lock", accessibilityDescription: "Kept on this Mac"); lock.contentTintColor = .tertiaryLabelColor; lock.symbolConfiguration = .init(pointSize: 10, weight: .regular)
        text.setContentCompressionResistancePriority(.defaultLow, for: .horizontal); text.setContentHuggingPriority(.defaultLow, for: .horizontal)
        let row = NSStackView(views: [image, text, lock, count]); row.spacing = 6; row.translatesAutoresizingMaskIntoConstraints = false; addSubview(row)
        NSLayoutConstraint.activate([row.leadingAnchor.constraint(equalTo: leadingAnchor), row.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -6), row.centerYAnchor.constraint(equalTo: centerYAnchor), image.widthAnchor.constraint(equalToConstant: 20)])
    }
    required init?(coder: NSCoder) { fatalError() }
    func show(count n: Int, locked: Bool) { count.stringValue = n == 0 ? "" : "\(n)"; lock.isHidden = !locked; setAccessibilityLabel("\(textField?.stringValue ?? ""), \(n) note\(n == 1 ? "" : "s")") }
}

/// Small standard sheets.
@MainActor enum Prompt {
    static func text(_ title: String, _ label: String, _ value: String, _ action: String, message: String = "", in window: NSWindow?, then: @escaping (String) -> Void) {
        let alert = NSAlert(); alert.messageText = title; alert.informativeText = message
        let field = NSTextField(frame: NSRect(x: 0, y: 0, width: 240, height: 24)); field.stringValue = value; field.placeholderString = label; field.setAccessibilityLabel(label)
        alert.accessoryView = field; alert.addButton(withTitle: action); alert.addButton(withTitle: "Cancel"); alert.window.initialFirstResponder = field
        run(alert, window) { if $0 == .alertFirstButtonReturn { let t = field.stringValue.trimmingCharacters(in: .whitespacesAndNewlines); if !t.isEmpty { then(t) } } }
    }
    static func confirm(_ title: String, _ message: String, _ action: String, destructive: Bool = false, in window: NSWindow?, then: @escaping () -> Void) {
        let alert = NSAlert(); alert.messageText = title; alert.informativeText = message
        alert.addButton(withTitle: action).hasDestructiveAction = destructive; alert.addButton(withTitle: "Cancel")
        run(alert, window) { if $0 == .alertFirstButtonReturn { then() } }
    }
    static func tell(_ title: String, _ message: String, in window: NSWindow?) { let a = NSAlert(); a.messageText = title; a.informativeText = message; run(a, window) { _ in } }
    private static func run(_ alert: NSAlert, _ window: NSWindow?, _ done: @escaping (NSApplication.ModalResponse) -> Void) {
        if let window, window.attachedSheet == nil { alert.beginSheetModal(for: window, completionHandler: done) } else { done(alert.runModal()) }
    }
}
