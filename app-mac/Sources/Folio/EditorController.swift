import AppKit

/// Settings that shape the page. Stored per app, never in the library.
@MainActor enum Preferences {
    /// A library opened with `--profile` keeps separate preferences, so a test never changes the real ones.
    static let store: UserDefaults = App.profileArgument.flatMap { UserDefaults(suiteName: "studio.folio.mac.preview.profile" + $0.path.replacingOccurrences(of: "/", with: "-")) } ?? .standard
    static var inbox: String { get { store.string(forKey: "newNotes") ?? "Inbox" } set { store.set(newValue, forKey: "newNotes") } }
    static var type: Typography {
        get { Typography(face: Typography.Face(rawValue: store.string(forKey: "editorFace") ?? "") ?? .system, size: max(13, min(36, store.object(forKey: "editorSize") as? Double ?? 17))) }
        set { store.set(newValue.face.rawValue, forKey: "editorFace"); store.set(Double(newValue.size), forKey: "editorSize"); NotificationCenter.default.post(name: .typeChanged, object: nil) }
    }
    static var measure: CGFloat { get { max(520, min(900, store.object(forKey: "editorWidth") as? Double ?? 580)) } set { store.set(Double(newValue), forKey: "editorWidth"); NotificationCenter.default.post(name: .typeChanged, object: nil) } }
    /** Never spend additional money: on unless the person turned it off. Sent with every question; the shared core refuses anything that may cost. */
    static var neverSpend: Bool { get { store.object(forKey: "neverSpend") as? Bool ?? true } set { store.set(newValue, forKey: "neverSpend") } }
    static var revealsMarkup: Bool { get { store.object(forKey: "revealsMarkup") as? Bool ?? true } set { store.set(newValue, forKey: "revealsMarkup"); NotificationCenter.default.post(name: .typeChanged, object: nil) } }
    static var spelling: Bool { get { store.object(forKey: "checksSpelling") as? Bool ?? true } set { store.set(newValue, forKey: "checksSpelling"); NotificationCenter.default.post(name: .typeChanged, object: nil) } }
    static var appearance: String { get { store.string(forKey: "appearance") ?? "system" } set { store.set(newValue, forKey: "appearance"); applyAppearance() } }
    static func applyAppearance() { NSApp.appearance = appearance == "light" ? NSAppearance(named: .aqua) : appearance == "dark" ? NSAppearance(named: .darkAqua) : nil }
}
extension Notification.Name { static let typeChanged = Notification.Name("FolioTypeChanged") }

/// The title above the text. Return and Down move into the note.
final class TitleField: NSTextField {
    var moveToBody: (() -> Void)?
    init() {
        super.init(frame: .zero)
        isBordered = false; drawsBackground = false; focusRingType = .none; isEditable = true; isSelectable = true
        placeholderString = "Title"; lineBreakMode = .byWordWrapping; maximumNumberOfLines = 0; cell?.wraps = true; cell?.isScrollable = false
        setAccessibilityLabel("Title")
    }
    required init?(coder: NSCoder) { fatalError() }
}

@MainActor final class EditorController: NSViewController, NSTextViewDelegate, NSTextFieldDelegate, TextSource {
    let session: NoteSession
    unowned let workspace: WorkspaceController
    let scroll = NSScrollView()
    let text = WritingView.make()
    private let dateLabel = NSTextField(labelWithString: "")
    let titleField = TitleField()
    private var laidOut: CGSize = .zero
    private var formulas: [String: FigureImage?] = [:]
    private var figures: [String: FigureImage?] = [:]
    var selectionChanged: (() -> Void)?

    init(_ session: NoteSession, workspace: WorkspaceController) {
        self.session = session; self.workspace = workspace
        super.init(nibName: nil, bundle: nil)
    }
    required init?(coder: NSCoder) { fatalError() }

    override func loadView() {
        scroll.documentView = text
        scroll.hasVerticalScroller = true; scroll.autohidesScrollers = true; scroll.drawsBackground = true
        scroll.backgroundColor = .textBackgroundColor
        scroll.automaticallyAdjustsContentInsets = true
        dateLabel.font = .systemFont(ofSize: 11); dateLabel.textColor = .secondaryLabelColor; dateLabel.alignment = .left
        text.addSubview(dateLabel); text.addSubview(titleField)
        titleField.delegate = self
        text.delegate = self
        text.styler.math = { [weak self] source, display in self?.formula(source, display) }
        text.styler.figure = { [weak self] id in self?.drawing(id) }
        text.openLink = { [weak self] uri, beside in self?.workspace.follow(uri, beside: beside) }
        text.importFiles = { [weak self] files in self?.workspace.importFiles(files) ?? false }
        view = scroll
        NotificationCenter.default.addObserver(self, selector: #selector(typeChanged), name: .typeChanged, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(documentChanged), name: .documentChanged, object: session)
        typeChanged()
        text.noteTitle = session.title
        // What was typed and could not be saved is only in the session. It is shown again, never the older saved text.
        text.load(session.liveText)
        session.attach(self); session.users += 1
        refresh()
    }
    func close() { session.detach(self); session.users -= 1; session.library.release(session); NotificationCenter.default.removeObserver(self) }

    // Text source ----------------------------------------------------------------------
    var liveText: String { text.string }
    func replaceText(_ next: String) { text.update(to: next) }
    func mirrorText(_ next: String) { text.mirror(next) }

    @objc private func typeChanged() {
        let type = Preferences.type
        text.styler.type = type; text.revealsMarkup = Preferences.revealsMarkup
        text.isContinuousSpellCheckingEnabled = Preferences.spelling
        titleField.font = (type.face == .system ? Typography(face: .serif, size: type.size) : type).font(max(28, min(32, type.size * 1.72)), .semibold)
        formulas = [:]
        text.applyType()
        laidOut = .zero; view.needsLayout = true
    }
    @objc private func documentChanged() { refresh() }
    private func refresh() {
        let d = session.document
        if titleField.currentEditor() == nil { titleField.stringValue = session.title == "Untitled" ? "" : session.title }
        let trashed = d.deleted
        text.isEditable = !trashed; titleField.isEditable = !trashed
        dateLabel.stringValue = Date(timeIntervalSince1970: d.stamp / 1000).formatted(date: .long, time: .shortened)
        view.needsLayout = true
    }

    override func viewDidLayout() {
        super.viewDidLayout()
        let width = scroll.contentSize.width
        guard width > 40 else { return }
        let column = min(Preferences.measure, width - 64), side = floor((width - column) / 2)
        let fit = titleField.sizeThatFits(NSSize(width: column + 4, height: 1000)).height
        let head = 34 + ceil(fit) + 18
        let next = CGSize(width: side, height: head)
        dateLabel.frame = CGRect(x: side, y: 16, width: column, height: 15)
        titleField.frame = CGRect(x: side - 2, y: 34, width: column + 4, height: ceil(fit))
        if next != laidOut { laidOut = next; text.textContainerInset = NSSize(width: side, height: head) }
        text.minSize = NSSize(width: 0, height: scroll.contentSize.height)
        if abs(text.frame.width - width) > 0.5 { text.setFrameSize(NSSize(width: width, height: max(text.frame.height, scroll.contentSize.height))) }
    }

    // Title ------------------------------------------------------------------------------
    func controlTextDidChange(_ n: Notification) {
        let next = titleField.stringValue.isEmpty ? "Untitled" : titleField.stringValue, old = session.title
        // A first line that repeated the old title follows the new one, as the other Folio apps expect.
        let all = text.string as NSString, first = all.lineRange(for: NSRange(location: 0, length: 0))
        let line = all.substring(with: first).trimmingCharacters(in: .newlines)
        if line == "# " + old, next != old { text.replace(NSRange(location: first.location, length: (line as NSString).length), with: "# " + next) }
        session.retitle(next); text.noteTitle = next; view.needsLayout = true
    }
    func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
        switch selector {
        case #selector(NSResponder.insertNewline(_:)), #selector(NSResponder.insertTab(_:)):
            view.window?.makeFirstResponder(text); text.setSelectedRange(NSRange(location: 0, length: 0)); return true
        case #selector(NSResponder.moveDown(_:)) where textView.selectedRange().location >= (textView.string as NSString).length:
            view.window?.makeFirstResponder(text); text.setSelectedRange(NSRange(location: 0, length: 0)); return true
        default: return false
        }
    }

    // Text -------------------------------------------------------------------------------
    func textDidChange(_ notification: Notification) { session.typed(in: self); selectionChanged?() }
    func textViewDidChangeSelection(_ notification: Notification) { selectionChanged?() }
    func undoManager(for view: NSTextView) -> UndoManager? { session.undo }
    /// Spelling marks stay out of code, formulas and link addresses.
    func textView(_ view: NSTextView, shouldSetSpellingState value: Int, range: NSRange) -> Int {
        value != 0 && !((view as? WritingView)?.isProse(range) ?? true) ? 0 : value
    }
    func textView(_ view: NSTextView, menu: NSMenu, for event: NSEvent, at index: Int) -> NSMenu? {
        let point = view.convert(event.locationInWindow, from: nil)
        var at = 0
        if let uri = text.link(at: point) {
            for (title, beside) in [("Open Link", false), ("Open Link Beside", true)] {
                let item = NSMenuItem(title: title, action: #selector(openFromMenu(_:)), keyEquivalent: ""); item.target = self
                item.representedObject = uri; item.tag = beside ? 1 : 0; menu.insertItem(item, at: at); at += 1
            }
        }
        if view.selectedRange().length > 0 {
            menu.insertItem(withTitle: "Ask Folio\u{2026}", action: #selector(WorkspaceController.askAboutSelection(_:)), keyEquivalent: "", at: at); at += 1
        }
        if at > 0 { menu.insertItem(.separator(), at: at) }
        return menu
    }
    @objc private func openFromMenu(_ item: NSMenuItem) { if let uri = item.representedObject as? String { workspace.follow(uri, beside: item.tag == 1) } }

    func focusTitle() { view.window?.makeFirstResponder(titleField); titleField.currentEditor()?.selectAll(nil) }
    func focusText() { view.window?.makeFirstResponder(text) }
    func reveal(_ offset: Int, length: Int = 0) {
        let all = (text.string as NSString).length, at = max(0, min(offset, all)), r = NSRange(location: at, length: max(0, min(length, all - at)))
        text.setSelectedRange(r); text.scrollRangeToVisible(r); focusText()
        if r.length > 0 { text.showFindIndicator(for: r) }
    }
    var selection: String { (text.string as NSString).substring(with: text.selectedRange()) }

    // Figures ----------------------------------------------------------------------------
    private struct MathImage: Decodable { let png: String?; let width, height: Double? }
    private func formula(_ source: String, _ display: Bool) -> FigureImage? {
        let size = Int(Preferences.type.size.rounded()), key = "\(display)|\(size)|\(source)"
        if let known = formulas[key] { return known }
        formulas[key] = .some(nil)
        Task {
            guard let answer: MathImage = try? await session.library.call("math", ["source": .string(source), "size": .int(size), "display": .bool(display)]),
                  let png = answer.png, let data = Data(base64Encoded: png), let image = NSImage(data: data), let w = answer.width, let h = answer.height else { return }
            image.size = NSSize(width: w, height: h); image.isTemplate = true
            formulas[key] = FigureImage(size: image.size) { context, box, appearance in
                // The glyph shapes come as a mask, so a formula follows the text colour.
                guard let mask = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return }
                context.translateBy(x: box.minX, y: box.maxY); context.scaleBy(x: 1, y: -1)
                context.clip(to: CGRect(origin: .zero, size: box.size), mask: mask)
                appearance.performAsCurrentDrawingAppearance { context.setFillColor(NSColor.labelColor.cgColor) }
                context.fill(CGRect(origin: .zero, size: box.size))
            }
            text.restyle()
        }
        return nil
    }
    private func drawing(_ id: String) -> FigureImage? {
        if let known = figures[id] { return known }
        figures[id] = .some(nil)
        Task {
            guard let figure: InkFigure = try? await session.library.call("figure", ["stroke": .string(id)]) else { return }
            let shapes = figure.strokes.compactMap(InkShape.init), box = figure.bounds
            let scale = min(1, min(560 / box.width, 420 / box.height))
            figures[id] = FigureImage(size: CGSize(width: box.width * scale, height: box.height * scale)) { context, frame, appearance in
                let dark = appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua, k = frame.width / box.width
                context.translateBy(x: frame.minX, y: frame.minY); context.scaleBy(x: k, y: k); context.translateBy(x: -box.minX, y: -box.minY)
                for shape in shapes { shape.draw(in: context, dark: dark) }
            }
            text.restyle()
        }
        return nil
    }
    func forgetFigures() { figures = [:]; text.restyle() }
}
