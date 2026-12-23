import AppKit

/// Groups notes the way Finder and Notes do: pinned first, then by how recent they are.
enum Recency {
    static func title(_ date: Date, now: Date = Date(), calendar: Calendar = .current) -> String {
        if calendar.isDate(date, inSameDayAs: now) { return "Today" }
        if let y = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(date, inSameDayAs: y) { return "Yesterday" }
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: date), to: calendar.startOfDay(for: now)).day ?? 0
        if days < 0 { return "Today" }
        if days <= 7 { return "Previous 7 Days" }
        if days <= 30 { return "Previous 30 Days" }
        if calendar.isDate(date, equalTo: now, toGranularity: .year) { return date.formatted(.dateTime.month(.wide)) }
        return date.formatted(.dateTime.year())
    }
    static func stamp(_ date: Date, now: Date = Date()) -> String {
        switch title(date, now: now) {
        case "Today": return date.formatted(date: .omitted, time: .shortened)
        case "Yesterday": return "Yesterday"
        case "Previous 7 Days": return date.formatted(.dateTime.weekday(.wide))
        default: return date.formatted(date: .numeric, time: .omitted)
        }
    }
}

@MainActor final class NotesListController: NSViewController, NSTableViewDataSource, NSTableViewDelegate, NSMenuDelegate {
    enum Row: Equatable { case group(String), note(NoteItem), hit(SearchHits.Hit, NoteItem)
        var id: String? { switch self { case .group: nil; case .note(let n): n.id; case .hit(_, let n): n.id } } }
    private let library: Library
    unowned let workspace: WorkspaceController
    let table = ListTable()
    private let scroll = NSScrollView(), empty = EmptyState()
    private lazy var gallery = GalleryController(library: library, list: self, workspace: workspace)
    private(set) var rows: [Row] = []
    private(set) var searching = ""
    private var hits: [SearchHits.Hit] = []
    private var search: Task<Void, Never>?
    private var applying = false
    private(set) var showsGallery = Preferences.store.bool(forKey: "showsGallery")

    init(library: Library, workspace: WorkspaceController) { self.library = library; self.workspace = workspace; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }

    override func loadView() {
        table.addTableColumn(NSTableColumn(identifier: .init("note"))); table.headerView = nil; table.style = .inset
        table.allowsMultipleSelection = true; table.allowsEmptySelection = true; table.intercellSpacing = NSSize(width: 0, height: 0)
        table.dataSource = self; table.delegate = self; table.backgroundColor = .clear; table.floatsGroupRows = false
        table.target = self; table.doubleAction = #selector(openInWindow(_:))
        table.setAccessibilityLabel("Notes"); table.setDraggingSourceOperationMask([.move, .copy], forLocal: true); table.setDraggingSourceOperationMask(.copy, forLocal: false)
        table.registerForDraggedTypes([.fileURL])
        table.onDelete = { [weak self] in self?.workspace.moveToTrash(nil) }
        table.onReturn = { [weak self] in self?.workspace.focusEditor() }
        let menu = NSMenu(); menu.delegate = self; table.menu = menu
        scroll.documentView = table; scroll.hasVerticalScroller = true; scroll.autohidesScrollers = true; scroll.drawsBackground = false
        view = NSView()
        addChild(gallery)
        for v in [scroll, gallery.view, empty] { v.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(v)
            NSLayoutConstraint.activate([v.leadingAnchor.constraint(equalTo: view.leadingAnchor), v.trailingAnchor.constraint(equalTo: view.trailingAnchor), v.topAnchor.constraint(equalTo: view.topAnchor), v.bottomAnchor.constraint(equalTo: view.bottomAnchor)]) }
        NotificationCenter.default.addObserver(self, selector: #selector(reload), name: .libraryChanged, object: library)
        showGallery(showsGallery)
        reload()
    }
    func showGallery(_ on: Bool) { showsGallery = on; Preferences.store.set(on, forKey: "showsGallery"); updateEmpty(); gallery.reload(notes) }
    private var notes: [NoteItem] { rows.compactMap { switch $0 { case .note(let n), .hit(_, let n): n; case .group: nil } } }

    // Contents ---------------------------------------------------------------------------

    private func build() -> [Row] {
        if !searching.isEmpty { return hits.compactMap { h in library[h.id].map { Row.hit(h, $0) } } }
        let scope = workspace.scope
        // The Inbox lists what arrived, newest first, under the day it arrived.
        let inbox = scope.project?.caseInsensitiveCompare("Inbox") == .orderedSame
        func arrived(_ n: NoteItem) -> Date { n.added.map { Date(timeIntervalSince1970: $0 / 1000) } ?? n.date }
        let items = !inbox ? library.notes(in: scope) : library.notes(in: scope).sorted {
            $0.pinned != $1.pinned ? $0.pinned : arrived($0) > arrived($1) }
        var out: [Row] = [], last = ""
        for n in items {
            let group = n.pinned && scope != .trash ? "Pinned" : Recency.title(inbox ? arrived(n) : n.date)
            if group != last { out.append(.group(group)); last = group }
            out.append(.note(n))
        }
        return out
    }
    @objc func reload() {
        let next = build(), old = rows
        guard next != old else { updateEmpty(); return }
        let keep = workspace.selection
        applying = true; defer { applying = false }
        let a = old.map { $0.id ?? "\u{0}" + ($0.groupTitle ?? "") }, b = next.map { $0.id ?? "\u{0}" + ($0.groupTitle ?? "") }
        rows = next
        if a == b {
            let changed = IndexSet(next.indices.filter { next[$0] != old[$0] })
            for i in changed { if let cell = table.view(atColumn: 0, row: i, makeIfNecessary: false) as? NoteCell { fill(cell, next[i]) } }
        } else if Set(a).count == a.count, Set(b).count == b.count, abs(a.count - b.count) < 12, !a.isEmpty, view.window != nil {
            // Move only what moved, so the list never flashes or loses its place.
            let diff = b.difference(from: a)
            table.beginUpdates()
            for change in diff {
                switch change {
                case .remove(let i, _, _): table.removeRows(at: [i], withAnimation: NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? [] : .effectFade)
                case .insert(let i, _, _): table.insertRows(at: [i], withAnimation: NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? [] : .effectGap)
                }
            }
            table.endUpdates()
            for i in next.indices { if let cell = table.view(atColumn: 0, row: i, makeIfNecessary: false) as? NoteCell { fill(cell, next[i]) } }
        } else { table.reloadData() }
        select(keep)
        updateEmpty(); gallery.reload(notes)
        // Commands act on the selection, so of several notes only those a search still shows stay in it.
        if keep.count > 1 { let seen = Set(next.compactMap(\.id)), left = keep.filter(seen.contains); if left.count < keep.count { workspace.select(left, at: nil) } }
    }
    func select(_ ids: [String], scroll: Bool = false) {
        let set = Set(ids), indexes = IndexSet(rows.indices.filter { rows[$0].id.map(set.contains) ?? false })
        if table.selectedRowIndexes != indexes { let was = applying; applying = true; table.selectRowIndexes(indexes, byExtendingSelection: false); applying = was }
        if scroll, let i = indexes.first { table.scrollRowToVisible(i) }
        gallery.select(ids)
    }
    /// The row that should be open after these notes leave the list.
    func neighbour(of ids: [String]) -> String? {
        let gone = Set(ids)
        guard let last = rows.lastIndex(where: { $0.id.map(gone.contains) ?? false }) else { return nil }
        return rows[(last + 1)...].first { $0.id != nil && !gone.contains($0.id!) }?.id ?? rows[..<last].last { $0.id != nil && !gone.contains($0.id!) }?.id
    }
    private func updateEmpty() {
        let none = notes.isEmpty
        scroll.isHidden = none || showsGallery; gallery.view.isHidden = none || !showsGallery; empty.isHidden = !none
        guard none else { return }
        if !searching.isEmpty { empty.show("magnifyingglass", "No Results", "Nothing matches \u{201c}\(searching)\u{201d}."); return }
        if library.state == .opening { empty.show("", "", ""); return }
        switch workspace.scope {
        case .trash: empty.show("trash", "Trash Is Empty", "Deleted notes stay here until you restore them.")
        case .pinned: empty.show("pin", "No Pinned Notes", "Pin a note to keep it at the top.")
        case .queue: empty.show("text.book.closed", "Nothing to Read", "Add a paper from its menu and it waits here.")
        case .papers: empty.show("doc.richtext", "No Papers", "Drop a PDF here to read and annotate it.", ("Import\u{2026}", #selector(WorkspaceController.importDocuments(_:)), workspace))
        default: empty.show("note.text", "No Notes", "Start writing, or drop a PDF here.", ("New Note", #selector(WorkspaceController.newNote(_:)), workspace))
        }
    }

    // Search -----------------------------------------------------------------------------

    func find(_ text: String) {
        let q = text.trimmingCharacters(in: .whitespacesAndNewlines)
        search?.cancel(); searching = q
        if q.isEmpty { hits = []; reload(); workspace.resultsMoved(); return }
        search = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(90))
            guard !Task.isCancelled, let self else { return }
            for s in [workspace.session, workspace.secondSession].compactMap({ $0 }) { await s.flush() }
            var params: [String: JSON] = ["q": .string(q)]
            if ScanReader.enabled { params["recognizer"] = .string(ScanReader.recognizer) }
            if InkReader.enabled { params["ink"] = .string(InkReader.recognizer) }
            guard let found: SearchHits = try? await library.call("search", .object(params)), !Task.isCancelled else { return }
            hits = found.hits; reload(); workspace.resultsMoved()
        }
    }

    // Table ------------------------------------------------------------------------------

    func numberOfRows(in t: NSTableView) -> Int { rows.count }
    func tableView(_ t: NSTableView, isGroupRow row: Int) -> Bool { rows[row].id == nil }
    func tableView(_ t: NSTableView, shouldSelectRow row: Int) -> Bool { rows[row].id != nil }
    func tableView(_ t: NSTableView, heightOfRow row: Int) -> CGFloat { rows[row].id == nil ? 28 : 66 }
    func tableView(_ t: NSTableView, viewFor column: NSTableColumn?, row: Int) -> NSView? {
        if case .group(let title) = rows[row] {
            let cell = NSTableCellView(), text = NSTextField(labelWithString: title)
            text.font = .systemFont(ofSize: 12, weight: .semibold); text.textColor = .secondaryLabelColor; text.translatesAutoresizingMaskIntoConstraints = false
            cell.addSubview(text); cell.textField = text
            NSLayoutConstraint.activate([text.leadingAnchor.constraint(equalTo: cell.leadingAnchor, constant: 8), text.bottomAnchor.constraint(equalTo: cell.bottomAnchor, constant: -4)])
            return cell
        }
        let id = NSUserInterfaceItemIdentifier("note")
        let cell = t.makeView(withIdentifier: id, owner: nil) as? NoteCell ?? { let c = NoteCell(); c.identifier = id; return c }()
        fill(cell, rows[row]); return cell
    }
    private func fill(_ cell: NoteCell, _ row: Row) {
        switch row {
        case .note(let n): cell.show(n, snippet: n.snippet, project: workspace.scope.project == nil, trashed: workspace.scope == .trash)
        case .hit(let h, let n): cell.show(n, snippet: h.shownSnippet, project: true, trashed: false, page: h.page, query: searching)
        case .group: break
        }
    }
    func tableViewSelectionDidChange(_ notification: Notification) {
        guard !applying else { return }
        let ids = table.selectedRowIndexes.compactMap { rows[$0].id }
        var target: Destination?
        if ids.count == 1, case .hit(let h, _)? = table.selectedRowIndexes.first.map({ rows[$0] }) { target = h.destination }
        workspace.select(ids, at: target)
    }
    func picked(_ ids: [String]) { workspace.select(ids, at: nil) }
    @objc func openInWindow(_ sender: Any?) { if let id = rows[safe: table.clickedRow]?.id { workspace.openWindow(id) } }

    func tableView(_ t: NSTableView, rowActionsForRow row: Int, edge: NSTableView.RowActionEdge) -> [NSTableViewRowAction] {
        guard let id = rows[row].id, let n = library[id] else { return [] }
        if edge == .leading {
            if n.deleted { return [] }
            let pin = NSTableViewRowAction(style: .regular, title: n.pinned ? "Unpin" : "Pin") { [workspace] _, _ in t.rowActionsVisible = false; workspace.setPinned([id], !n.pinned) }
            pin.backgroundColor = .systemOrange; pin.image = NSImage(systemSymbolName: n.pinned ? "pin.slash.fill" : "pin.fill", accessibilityDescription: nil); return [pin]
        }
        let action = NSTableViewRowAction(style: n.deleted ? .regular : .destructive, title: n.deleted ? "Restore" : "Trash") { [workspace] _, _ in t.rowActionsVisible = false; n.deleted ? workspace.restore([id]) : workspace.trash([id]) }
        action.image = NSImage(systemSymbolName: n.deleted ? "arrow.uturn.backward" : "trash.fill", accessibilityDescription: nil); return [action]
    }

    // Menu and drag ----------------------------------------------------------------------

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        let row = table.clickedRow
        guard let id = rows[safe: row]?.id else { return }
        if !table.selectedRowIndexes.contains(row) { table.selectRowIndexes([row], byExtendingSelection: false) }
        NoteMenu.fill(menu, for: workspace.selection.isEmpty ? [id] : workspace.selection, library: library, workspace: workspace)
    }
    func tableView(_ t: NSTableView, pasteboardWriterForRow row: Int) -> NSPasteboardWriting? {
        guard let id = rows[row].id else { return nil }
        let item = NSPasteboardItem()
        let ids = t.selectedRowIndexes.contains(row) ? t.selectedRowIndexes.compactMap { rows[$0].id } : [id]
        item.setString(ids.joined(separator: "\n"), forType: .folioNotes)
        if let n = library[id] { item.setString(NoteLink.text(title: n.shownTitle, id: id, private: n.localOnly), forType: .string) }
        return item
    }
    func tableView(_ t: NSTableView, validateDrop info: NSDraggingInfo, proposedRow row: Int, proposedDropOperation op: NSTableView.DropOperation) -> NSDragOperation {
        guard info.draggingPasteboard.types?.contains(.fileURL) == true, info.draggingSource as? NSTableView !== t else { return [] }
        t.setDropRow(-1, dropOperation: .on); return .copy
    }
    func tableView(_ t: NSTableView, acceptDrop info: NSDraggingInfo, row: Int, dropOperation: NSTableView.DropOperation) -> Bool {
        guard let files = info.draggingPasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL] else { return false }
        return workspace.importFiles(files)
    }
}
extension NotesListController.Row { var groupTitle: String? { if case .group(let t) = self { t } else { nil } } }
extension Array { subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil } }

final class ListTable: NSTableView {
    var onDelete: (() -> Void)?, onReturn: (() -> Void)?
    override func keyDown(with event: NSEvent) {
        switch event.keyCode {
        case 51, 117: if !selectedRowIndexes.isEmpty { onDelete?() } else { super.keyDown(with: event) }
        case 36, 76: onReturn?()
        default: super.keyDown(with: event)
        }
    }
}

final class NoteCell: NSTableCellView {
    private let title = NSTextField(labelWithString: ""), date = NSTextField(labelWithString: ""), snippet = NSTextField(labelWithString: ""), foot = NSTextField(labelWithString: "")
    private let icons = NSStackView()
    init() {
        super.init(frame: .zero)
        title.font = .systemFont(ofSize: 14, weight: .semibold); title.lineBreakMode = .byTruncatingTail
        date.font = .systemFont(ofSize: 12); snippet.font = .systemFont(ofSize: 12); snippet.textColor = .secondaryLabelColor; snippet.lineBreakMode = .byTruncatingTail
        foot.font = .systemFont(ofSize: 11); foot.textColor = .secondaryLabelColor; foot.lineBreakMode = .byTruncatingTail
        icons.spacing = 4
        for v in [title, date, snippet, foot] { v.maximumNumberOfLines = 1; v.usesSingleLineMode = true; v.cell?.truncatesLastVisibleLine = true }
        for v in [title, snippet, foot] { v.setContentCompressionResistancePriority(.defaultLow, for: .horizontal) }
        date.setContentCompressionResistancePriority(.required, for: .horizontal); date.setContentHuggingPriority(.required, for: .horizontal)
        let second = NSStackView(views: [date, snippet]); second.spacing = 7; second.alignment = .firstBaseline
        let third = NSStackView(views: [foot]); third.spacing = 5
        let first = NSStackView(views: [title, icons]); first.spacing = 6; first.distribution = .fill; title.setContentHuggingPriority(.defaultLow, for: .horizontal)
        let column = NSStackView(views: [first, second, third]); column.orientation = .vertical; column.alignment = .leading; column.spacing = 2; column.translatesAutoresizingMaskIntoConstraints = false
        addSubview(column)
        NSLayoutConstraint.activate([column.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10), column.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -8), column.centerYAnchor.constraint(equalTo: centerYAnchor),
            first.widthAnchor.constraint(equalTo: column.widthAnchor), second.widthAnchor.constraint(lessThanOrEqualTo: column.widthAnchor), third.widthAnchor.constraint(lessThanOrEqualTo: column.widthAnchor)])
        textField = title
    }
    required init?(coder: NSCoder) { fatalError() }
    private static let link = try! NSRegularExpression(pattern: "\\[([^\\]\\n]*)\\]\\([^)\\n]*\\)"), marks = try! NSRegularExpression(pattern: "(^|\\s)(#{1,6}|>|[-*+]|\\d+[.)]|\\[[ xX]\\])(?=\\s)|[*_`$]{1,2}|~~")
    /// One plain line for a row: what the words say, without the marks that format them.
    static func clean(_ text: String) -> String {
        var t = text.replacingOccurrences(of: "\n", with: " ").replacingOccurrences(of: "|", with: " ")
        t = link.stringByReplacingMatches(in: t, range: NSRange(location: 0, length: (t as NSString).length), withTemplate: "$1")
        t = marks.stringByReplacingMatches(in: t, range: NSRange(location: 0, length: (t as NSString).length), withTemplate: "$1")
        return t.split(separator: " ", omittingEmptySubsequences: true).joined(separator: " ")
    }
    func show(_ n: NoteItem, snippet text: String, project: Bool, trashed: Bool, page: Int? = nil, query: String = "") {
        title.stringValue = n.shownTitle; date.stringValue = Recency.stamp(n.date)
        let text = NoteCell.clean(text)
        let line = text.isEmpty ? (n.kind == .pdf ? [n.author, n.year].filter { !$0.isEmpty }.joined(separator: ", ") : n.strokes > 0 ? "Handwriting" : "No additional text") : text
        if query.isEmpty { snippet.stringValue = line } else {
            let cut = NSMutableParagraphStyle(); cut.lineBreakMode = .byTruncatingTail
            let s = NSMutableAttributedString(string: line, attributes: [.font: NSFont.systemFont(ofSize: 12), .foregroundColor: NSColor.secondaryLabelColor, .paragraphStyle: cut])
            for word in query.split(separator: " ") { let r = (line as NSString).range(of: String(word), options: [.caseInsensitive, .diacriticInsensitive])
                if r.location != NSNotFound { s.addAttributes([.font: NSFont.systemFont(ofSize: 12, weight: .semibold), .foregroundColor: NSColor.labelColor], range: r) } }
            snippet.attributedStringValue = s
        }
        var parts: [String] = []
        if project { parts.append(n.project) }
        if n.kind == .pdf { parts.append(page.map { "Page \($0 + 1)" } ?? "\(n.pages) page\(n.pages == 1 ? "" : "s")") } else if n.kind == .draft { parts.append("Draft") } else if n.kind == .canvas { parts.append("Canvas") }
        if n.excerpts > 0 { parts.append("\(n.excerpts) passage\(n.excerpts == 1 ? "" : "s")") }
        foot.stringValue = parts.joined(separator: "  \u{00b7}  "); foot.superview?.isHidden = parts.isEmpty
        icons.views.forEach { $0.removeFromSuperview() }
        for (on, name, label) in [(n.strokes > 0, "scribble", "Handwriting"), (n.queued, "text.book.closed", "In reading queue"), (n.localOnly, "lock", "Kept on this Mac"), (n.pinned && !trashed, "pin.fill", "Pinned")] where on {
            let v = NSImageView(image: NSImage(systemSymbolName: name, accessibilityDescription: label)!); v.contentTintColor = .secondaryLabelColor; v.symbolConfiguration = .init(pointSize: 10, weight: .regular); icons.addArrangedSubview(v)
        }
        setAccessibilityLabel(([n.shownTitle, date.stringValue, line] + parts + (n.pinned ? ["Pinned"] : [])).joined(separator: ", "))
        tint()
    }
    override var backgroundStyle: NSView.BackgroundStyle { didSet { tint() } }
    private func tint() {
        let on = backgroundStyle == .emphasized
        title.textColor = on ? .alternateSelectedControlTextColor : .labelColor
        let soft: NSColor = on ? .alternateSelectedControlTextColor.withAlphaComponent(0.85) : .secondaryLabelColor
        date.textColor = on ? soft : .labelColor; snippet.textColor = soft; foot.textColor = soft
        icons.views.compactMap { $0 as? NSImageView }.forEach { $0.contentTintColor = soft }
    }
}

/// The same commands wherever a note is right-clicked.
@MainActor enum NoteMenu {
    static func fill(_ menu: NSMenu, for ids: [String], library: Library, workspace: WorkspaceController) {
        let notes = ids.compactMap { library[$0] }
        guard let first = notes.first else { return }
        func add(_ title: String, _ action: Selector, _ object: Any? = nil) { let i = menu.addItem(withTitle: title, action: action, keyEquivalent: ""); i.target = workspace; i.representedObject = object }
        if notes.allSatisfy(\.deleted) { add("Restore", #selector(WorkspaceController.restoreSelected(_:))); return }
        if notes.count == 1 {
            add("Open in New Window", #selector(WorkspaceController.openInNewWindow(_:)))
            add("Open Beside", #selector(WorkspaceController.openBeside(_:)), first.id)
            menu.addItem(.separator())
        }
        add(notes.allSatisfy(\.pinned) ? "Unpin" : "Pin", #selector(WorkspaceController.togglePinned(_:)))
        add(notes.allSatisfy(\.queued) ? "Remove from Reading Queue" : "Add to Reading Queue", #selector(WorkspaceController.toggleQueue(_:)))
        let move = menu.addItem(withTitle: "Move to", action: nil, keyEquivalent: ""), list = NSMenu()
        for p in library.projects { let i = list.addItem(withTitle: p, action: #selector(WorkspaceController.moveToProject(_:)), keyEquivalent: ""); i.target = workspace; i.representedObject = p
            i.state = notes.allSatisfy { $0.project == p } ? .on : .off; i.image = NSImage(systemSymbolName: "folder", accessibilityDescription: nil) }
        list.addItem(.separator()); list.addItem(withTitle: "New Project\u{2026}", action: #selector(WorkspaceController.moveToNewProject(_:)), keyEquivalent: "").target = workspace
        move.submenu = list
        menu.addItem(.separator())
        if notes.count == 1 {
            add("Get Info", #selector(WorkspaceController.showInfo(_:))); add("Duplicate", #selector(WorkspaceController.duplicateNote(_:)))
            add("Copy Link", #selector(WorkspaceController.copyLink(_:))); add("Version History\u{2026}", #selector(WorkspaceController.showHistory(_:)))
            menu.addItem(.separator())
        }
        add(notes.allSatisfy(\.archived) ? "Move Out of Archive" : "Archive", #selector(WorkspaceController.toggleArchive(_:)))
        add("Move to Trash", #selector(WorkspaceController.moveToTrash(_:)))
    }
}

final class EmptyState: NSView {
    private let image = NSImageView(), title = NSTextField(labelWithString: ""), detail = NSTextField(wrappingLabelWithString: ""), button = NSButton(title: "", target: nil, action: nil)
    init() {
        super.init(frame: .zero)
        image.symbolConfiguration = .init(pointSize: 34, weight: .light); image.contentTintColor = .tertiaryLabelColor
        title.font = .systemFont(ofSize: 17, weight: .semibold); title.textColor = .secondaryLabelColor
        detail.font = .systemFont(ofSize: 12); detail.textColor = .secondaryLabelColor; detail.alignment = .center
        button.bezelStyle = .push
        let s = NSStackView(views: [image, title, detail, button]); s.orientation = .vertical; s.spacing = 7; s.setCustomSpacing(14, after: detail); s.translatesAutoresizingMaskIntoConstraints = false; addSubview(s)
        NSLayoutConstraint.activate([s.centerXAnchor.constraint(equalTo: centerXAnchor), s.centerYAnchor.constraint(equalTo: centerYAnchor, constant: -20), s.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor, constant: -40), detail.widthAnchor.constraint(lessThanOrEqualToConstant: 250)])
    }
    required init?(coder: NSCoder) { fatalError() }
    func show(_ symbol: String, _ head: String, _ text: String, _ action: (String, Selector, AnyObject)? = nil) {
        image.image = symbol.isEmpty ? nil : NSImage(systemSymbolName: symbol, accessibilityDescription: nil); title.stringValue = head; detail.stringValue = text
        button.isHidden = action == nil; if let (t, s, o) = action { button.title = t; button.action = s; button.target = o }
    }
}

/// A link to a note, as text for another note or app.
enum NoteLink {
    /// The title of a note kept on this Mac is left out, because the link may be pasted into a note that syncs.
    static func text(title: String, id: String, private hidden: Bool) -> String {
        "[\(hidden ? "Note on this Mac" : title.replacingOccurrences(of: "]", with: ")"))](folio://doc/\(id))"
    }
}
