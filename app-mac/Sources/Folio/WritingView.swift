import AppKit

/// The note's text. Plain Markdown in storage, styled only where it is drawn.
final class WritingView: NSTextView, NSTextContentStorageDelegate, NSTextLayoutManagerDelegate, NSTextStorageDelegate {
    let styler = MarkdownStyler()
    private var fences = Fences("")
    private var activeLine = NSRange(location: 0, length: 0)
    var openLink: ((String, Bool) -> Void)?
    var importFiles: (([URL]) -> Bool)?
    var revealsMarkup = true
    private var content: NSTextContentStorage { textContentStorage! }

    static func make() -> WritingView {
        let content = NSTextContentStorage(), layout = NSTextLayoutManager()
        let container = NSTextContainer(size: CGSize(width: 600, height: CGFloat.greatestFiniteMagnitude))
        container.widthTracksTextView = true
        container.lineFragmentPadding = 0
        content.addTextLayoutManager(layout)
        layout.textContainer = container
        let view = WritingView(frame: CGRect(x: 0, y: 0, width: 600, height: 400), textContainer: container)
        content.delegate = view; layout.delegate = view; view.textStorage?.delegate = view
        view.retained = (content, layout)
        view.isVerticallyResizable = true; view.autoresizingMask = [.width]
        view.maxSize = CGSize(width: CGFloat.greatestFiniteMagnitude, height: .greatestFiniteMagnitude)
        view.isRichText = false; view.allowsUndo = true; view.usesFindBar = true; view.isIncrementalSearchingEnabled = true
        view.drawsBackground = false
        view.isAutomaticLinkDetectionEnabled = false
        view.isAutomaticQuoteSubstitutionEnabled = NSSpellChecker.isAutomaticQuoteSubstitutionEnabled
        view.isAutomaticDashSubstitutionEnabled = false
        view.isContinuousSpellCheckingEnabled = true
        view.isGrammarCheckingEnabled = false
        view.setAccessibilityLabel("Note text")
        view.applyType()
        return view
    }
    private var retained: (NSTextContentStorage, NSTextLayoutManager)?

    func applyType() {
        let p = NSMutableParagraphStyle(); p.lineHeightMultiple = 1.22
        typingAttributes = [.font: styler.type.body, .foregroundColor: NSColor.labelColor, .paragraphStyle: p]
        font = styler.type.body
        insertionPointColor = NSColor.folioAccent
        restyle()
    }
    /// The note's title, to recognise a first line that only repeats it.
    var noteTitle = "" { didSet { if oldValue != noteTitle, let t = textStorage, t.length > 0 { restyle((t.string as NSString).lineRange(for: NSRange(location: 0, length: 0))) } } }
    private func repeatsTitle(_ line: String) -> Bool {
        let l = line.trimmingCharacters(in: .whitespacesAndNewlines)
        return !noteTitle.isEmpty && l.hasPrefix("# ") && l.dropFirst(2).trimmingCharacters(in: .whitespaces) == noteTitle
    }
    func load(_ text: String) {
        fences = Fences(text as NSString)
        string = text
        // Start below a first line that repeats the title, on the first line of writing.
        var start = 0
        let s = text as NSString
        if s.length > 0, repeatsTitle(s.substring(with: s.lineRange(for: NSRange(location: 0, length: 0)))) {
            start = NSMaxRange(s.lineRange(for: NSRange(location: 0, length: 0)))
            while start < s.length, s.character(at: start) == 10 { start += 1 }
        }
        activeLine = NSRange(location: NSNotFound, length: 0)
        waiting = nil; undoReach = 0
        setSelectedRange(NSRange(location: start, length: 0))
        restyle()
    }
    /// A change that arrived while an input method was composing. It is applied once composition ends.
    private var waiting: (base: String, next: String)?
    /// Undo in this view records absolute positions. Everything the stack can touch lies before this offset, so a
    /// change that arrives after it leaves every recorded position valid and the stack can stay.
    private(set) var undoReach = 0
    private var applying = false

    /// Shows text that changed elsewhere (another device, or the library merging a save). Only the characters that
    /// differ are replaced, so the caret, the selection, the scroll position and the rest of the layout stay where
    /// they were. While an input method is composing nothing is replaced: the change waits for the composition to end.
    /// The undo stack stays when the change lies after everything it refers to, and is cleared otherwise, because
    /// undoing at shifted positions would damage the text. The change itself is never added to the undo stack.
    func update(to next: String) { apply(next, mirror: false) }
    /// The same note typed in another window. That window owns the undo stack, so it is never cleared from here.
    func mirror(_ next: String) { undoReach = 0; apply(next, mirror: true) }

    private func apply(_ next: String, mirror: Bool) {
        guard let storage = textStorage, !applying else { return }
        if hasMarkedText() {
            let marked = markedRange(), now = storage.string as NSString
            let base = marked.location == NSNotFound ? now as String : now.replacingCharacters(in: marked, with: "")
            waiting = (waiting?.base ?? base, next)
            return
        }
        waiting = nil
        guard next != storage.string, let change = TextDiff(storage.string as NSString, next as NSString) else { return }
        replace(change, with: next as NSString, keepsUndo: mirror)
    }

    private func replace(_ change: TextDiff, with next: NSString, keepsUndo: Bool) {
        guard let storage = textStorage else { return }
        applying = true; defer { applying = false }
        let selection = selectedRanges.map { $0.rangeValue }
        // The first visible line stays where it is on screen when the change is above it.
        let anchor = visibleAnchor(for: change)
        content.performEditingTransaction { storage.replaceCharacters(in: change.old, with: NSAttributedString(string: next.substring(with: change.new), attributes: typingAttributes)) }
        setSelectedRanges(selection.map { NSValue(range: change.map($0)) }, affinity: selectionAffinity, stillSelecting: false)
        if let anchor { keep(anchor, after: change) }
        if let undo = undoManager, !keepsUndo {
            if !undo.canUndo && !undo.canRedo { undoReach = 0 }
            else if change.old.location < undoReach { undo.removeAllActions(); undoReach = 0 }
        }
        breakUndoCoalescing()
    }

    /// Applies a change that waited for an input method, merged with what the composition added.
    private func applyWaiting() {
        guard let w = waiting, !hasMarkedText(), !applying, let storage = textStorage else { return }
        waiting = nil
        let base = w.base as NSString, now = storage.string as NSString
        guard let remote = TextDiff(base, w.next as NSString) else { return }
        guard let local = TextDiff(base, now) else { replace(remote, with: w.next as NSString, keepsUndo: false); return }
        // Where both changed the same characters, what was just typed stays. Its save keeps the other version in history.
        let before = NSMaxRange(remote.old) < local.old.location, after = remote.old.location > NSMaxRange(local.old)
        guard before || after else { return }
        let shift = after ? local.new.length - local.old.length : 0
        let at = NSRange(location: remote.old.location + shift, length: remote.old.length)
        let inserted = (w.next as NSString).substring(with: remote.new) as NSString
        let merged = now.replacingCharacters(in: at, with: inserted as String) as NSString
        replace(TextDiff(old: at, new: NSRange(location: at.location, length: inserted.length)), with: merged, keepsUndo: false)
    }

    override func unmarkText() { super.unmarkText(); if waiting != nil { DispatchQueue.main.async { [weak self] in self?.applyWaiting() } } }

    override func shouldChangeText(in range: NSRange, replacementString string: String?) -> Bool {
        let ok = super.shouldChangeText(in: range, replacementString: string)
        if ok && !applying {
            let length = (string as NSString?)?.length ?? 0
            let shifted = undoReach >= NSMaxRange(range) ? undoReach + length - range.length : undoReach
            undoReach = max(shifted, range.location + length)
        }
        return ok
    }

    /// The first visible character and how far the top of the view is below its line, when a change lies above it.
    private struct Anchor { let index: Int, offset: CGFloat }
    private func visibleAnchor(for change: TextDiff) -> Anchor? {
        guard let clip = enclosingScrollView?.contentView, (textStorage?.length ?? 0) > 0, clip.bounds.minY > 0 else { return nil }
        let top = characterIndexForInsertion(at: NSPoint(x: textContainerOrigin.x + 1, y: clip.bounds.minY + 1))
        guard top != NSNotFound, change.old.location < top, let y = lineTop(top) else { return nil }
        return Anchor(index: top, offset: clip.bounds.minY - y)
    }
    /// Puts the same character back at the same height. Lines below an edit keep their old frames until a layout pass
    /// reaches them, so the stretch from the change to that character is laid out again before it is measured.
    private func keep(_ anchor: Anchor, after change: TextDiff) {
        let index = change.map(anchor.index)
        guard let clip = enclosingScrollView?.contentView, let layout = textLayoutManager,
              let from = content.location(content.documentRange.location, offsetBy: change.new.location),
              let to = content.location(content.documentRange.location, offsetBy: min(index + 1, textStorage?.length ?? 0)),
              let stretch = NSTextRange(location: from, end: to) else { return }
        layout.invalidateLayout(for: stretch)
        layout.ensureLayout(for: stretch)
        guard let y = lineTop(index) else { return }
        clip.scroll(to: NSPoint(x: clip.bounds.minX, y: max(0, y + anchor.offset)))
        enclosingScrollView?.reflectScrolledClipView(clip)
    }
    /// The top of the line holding `index`, in this view's coordinates, as currently laid out.
    func lineTop(_ index: Int) -> CGFloat? {
        guard let layout = textLayoutManager, let at = content.location(content.documentRange.location, offsetBy: min(index, textStorage?.length ?? 0)) else { return nil }
        layout.ensureLayout(for: NSTextRange(location: at))
        guard let fragment = layout.textLayoutFragment(for: at) else { return nil }
        let line = fragment.textLineFragment(for: at, isUpstreamAffinity: false)
        return fragment.layoutFragmentFrame.minY + (line?.typographicBounds.minY ?? 0) + textContainerOrigin.y
    }
    /// Asks layout to rebuild paragraphs without touching their characters.
    func restyle(_ range: NSRange? = nil) {
        guard let storage = textStorage, storage.length > 0 else { return }
        let r = NSIntersectionRange(range ?? NSRange(location: 0, length: storage.length), NSRange(location: 0, length: storage.length))
        content.performEditingTransaction { storage.edited(.editedAttributes, range: r, changeInLength: 0) }
    }

    // Display --------------------------------------------------------------------------

    func textContentStorage(_ textContentStorage: NSTextContentStorage, textParagraphWith range: NSRange) -> NSTextParagraph? {
        guard let source = textStorage?.attributedSubstring(from: range) else { return nil }
        let active = revealsMarkup && isEditable && (NSLocationInRange(activeLine.location, range) || activeLine.location == range.location || NSIntersectionRange(activeLine, range).length > 0)
        // Other Folio apps repeat the title as the first heading. It is already shown above, so that line stays out of sight
        // until the caret is on it. The stored text is not changed.
        if range.location == 0, repeatsTitle(source.string), !(active && window?.firstResponder === self) {
            let hidden = NSMutableParagraphStyle(); hidden.minimumLineHeight = 0.01; hidden.maximumLineHeight = 0.01
            let out = NSMutableAttributedString(attributedString: source)
            out.addAttributes([.font: NSFont.systemFont(ofSize: 0.01), .foregroundColor: NSColor.clear, .paragraphStyle: hidden], range: NSRange(location: 0, length: out.length))
            return NSTextParagraph(attributedString: out)
        }
        let fenced = fences.state(range)
        var heading = false
        if fenced == nil, !active, source.string.drop(while: { $0 == " " || $0 == "\t" }).hasPrefix("|") {
            // A table row is a heading when the row of dashes comes right after it.
            let all = string as NSString, next = NSMaxRange(range)
            heading = next < all.length && Table.isRule(all.substring(with: all.lineRange(for: NSRange(location: next, length: 0))))
            styler.measure = max(200, (textContainer?.size.width ?? 580) - (textContainer?.lineFragmentPadding ?? 0) * 2)
        }
        return NSTextParagraph(attributedString: styler.display(source, fenced: fenced, active: active, heading: heading))
    }
    func textLayoutManager(_ m: NSTextLayoutManager, textLayoutFragmentFor location: NSTextLocation, in element: NSTextElement) -> NSTextLayoutFragment {
        FolioFragment(textElement: element, range: element.elementRange)
    }
    nonisolated func textStorage(_ storage: NSTextStorage, didProcessEditing mask: NSTextStorageEditActions, range: NSRange, changeInLength delta: Int) {
        guard mask.contains(.editedCharacters) else { return }
        MainActor.assumeIsolated {
            let text = storage.string as NSString
            let touched = text.substring(with: NSRange(location: range.location, length: min(range.length, text.length - range.location)))
            guard !fences.ranges.isEmpty || touched.contains("`") || delta < 0 else { return }
            let next = Fences(text)
            let moved = next.ranges.count != fences.ranges.count
            fences = next
            // A fence opened or closed above changes how everything below it reads.
            if moved { DispatchQueue.main.async { [weak self] in self?.restyle(NSRange(location: range.location, length: storage.length - range.location)) } }
        }
    }

    override func setSelectedRanges(_ ranges: [NSValue], affinity: NSSelectionAffinity, stillSelecting: Bool) {
        super.setSelectedRanges(ranges, affinity: affinity, stillSelecting: stillSelecting)
        if !stillSelecting { updateActiveLine() }
    }
    private func updateActiveLine() {
        guard revealsMarkup, !hasMarkedText(), let storage = textStorage else { return }
        let text = storage.string as NSString
        let line = text.lineRange(for: NSRange(location: min(selectedRange().location, text.length), length: min(selectedRange().length, max(0, text.length - selectedRange().location))))
        guard line != activeLine else { return }
        let old = activeLine; activeLine = line
        for r in [old, line] {
            let safe = NSIntersectionRange(r, NSRange(location: 0, length: text.length))
            if safe.length > 0 { let full = text.lineRange(for: safe); if needsReveal(text.substring(with: full)) { restyle(full) } }
        }
    }
    private func needsReveal(_ line: String) -> Bool {
        if Block.parse(line.trimmingCharacters(in: .newlines)).0 != .body { return true }
        return !Inline.spans(line).isEmpty
    }
    override func didChangeText() {
        // A composition that just ended is merged with the change that waited for it before anyone reads the text.
        if waiting != nil, !hasMarkedText() { applyWaiting() }
        super.didChangeText(); updateActiveLine()
    }
    /// Markers revealed in the current paragraph would otherwise stay after the window loses the editor.
    override func resignFirstResponder() -> Bool {
        let ok = super.resignFirstResponder()
        if ok { let old = activeLine; activeLine = NSRange(location: NSNotFound / 2, length: 0); restyle(old) }
        return ok
    }
    override func becomeFirstResponder() -> Bool { let ok = super.becomeFirstResponder(); if ok { updateActiveLine() }; return ok }

    // Links, tasks ---------------------------------------------------------------------

    private func target(at point: CGPoint) -> (line: NSRange, text: String, index: Int)? {
        guard let storage = textStorage, storage.length > 0 else { return nil }
        let i = characterIndexForInsertion(at: point)
        guard i <= storage.length else { return nil }
        let text = storage.string as NSString, line = text.lineRange(for: NSRange(location: min(i, text.length), length: 0))
        guard let box = rect(of: line), box.insetBy(dx: -4, dy: 0).contains(point) || point.y >= box.minY && point.y <= box.maxY else { return nil }
        return (line, text.substring(with: line).trimmingCharacters(in: .newlines), i - line.location)
    }
    private func rect(of range: NSRange) -> CGRect? {
        guard let layout = textLayoutManager, let start = content.location(content.documentRange.location, offsetBy: range.location),
              let end = content.location(start, offsetBy: range.length), let r = NSTextRange(location: start, end: end) else { return nil }
        var box = CGRect.null
        layout.enumerateTextSegments(in: r, type: .standard, options: []) { _, f, _, _ in box = box.union(f); return true }
        return box.isNull ? nil : box.offsetBy(dx: textContainerOrigin.x, dy: textContainerOrigin.y)
    }
    func link(at point: CGPoint) -> String? {
        guard let hit = target(at: point) else { return nil }
        if case .figure(let id) = Block.parse(hit.text).0 { return "folio://stroke/\(id)" }
        for span in Inline.spans(hit.text) {
            if case .link(let uri) = span.kind, let box = rect(of: NSRange(location: hit.line.location + span.content.location, length: span.content.length)), box.insetBy(dx: -1, dy: -2).contains(point) { return uri }
        }
        return nil
    }
    private func taskMarker(at point: CGPoint) -> NSRange? {
        guard let hit = target(at: point), case .task(let depth, _) = Block.parse(hit.text).0 else { return nil }
        let x = textContainerOrigin.x + styler.type.size * 1.5 * CGFloat(depth + 1)
        guard point.x >= x - 28, point.x <= x - 2 else { return nil }
        let open = (hit.text as NSString).range(of: "[")
        return NSRange(location: hit.line.location + open.location + 1, length: 1)
    }
    override func mouseDown(with event: NSEvent) {
        let point = convert(event.locationInWindow, from: nil)
        if let mark = taskMarker(at: point), let storage = textStorage {
            replace(mark, with: (storage.string as NSString).substring(with: mark) == " " ? "x" : " ", select: selectedRange()); return
        }
        if event.clickCount == 1, !event.modifierFlags.contains(.shift), let uri = link(at: point) {
            openLink?(uri, event.modifierFlags.contains(.command)); return
        }
        super.mouseDown(with: event)
    }
    override func mouseMoved(with event: NSEvent) {
        let point = convert(event.locationInWindow, from: nil)
        if link(at: point) != nil || taskMarker(at: point) != nil { NSCursor.pointingHand.set() } else { super.mouseMoved(with: event) }
    }
    @objc func openLinkAtInsertion(_ sender: Any?) { if let uri = linkAtInsertion { openLink?(uri, false) } else { NSSound.beep() } }
    @objc func openLinkBeside(_ sender: Any?) { if let uri = linkAtInsertion { openLink?(uri, true) } else { NSSound.beep() } }
    var linkAtInsertion: String? {
        guard let storage = textStorage, storage.length > 0 else { return nil }
        let text = storage.string as NSString, line = text.lineRange(for: NSRange(location: min(selectedRange().location, text.length), length: 0))
        let shown = text.substring(with: line).trimmingCharacters(in: .newlines)
        let spans = Inline.spans(shown).compactMap { s -> (NSRange, String)? in if case .link(let u) = s.kind { (s.whole, u) } else { nil } }
        let at = selectedRange().location - line.location
        return (spans.first { $0.0.location <= at && NSMaxRange($0.0) >= at } ?? (spans.count == 1 ? spans.first : nil))?.1
    }

    // Editing ----------------------------------------------------------------------------

    /// One undoable change, however it was asked for.
    func replace(_ range: NSRange, with text: String, select: NSRange? = nil) {
        guard shouldChangeText(in: range, replacementString: text) else { return }
        textStorage?.replaceCharacters(in: range, with: text)
        didChangeText()
        setSelectedRange(select ?? NSRange(location: range.location + (text as NSString).length, length: 0))
    }
    func insertBlock(_ text: String) {
        let all = string as NSString, at = selectedRange()
        let start = at.location == 0 || all.character(at: at.location - 1) == 10 ? "" : (NSMaxRange(all.lineRange(for: at)) == at.location ? "\n" : "\n\n")
        breakUndoCoalescing(); replace(at, with: start + text + "\n\n"); breakUndoCoalescing()
    }
    private func wrap(_ open: String, _ close: String? = nil) {
        let close = close ?? open, r = selectedRange(), s = string as NSString
        let o = (open as NSString).length, c = (close as NSString).length
        if r.location >= o, NSMaxRange(r) + c <= s.length, s.substring(with: NSRange(location: r.location - o, length: o)) == open, s.substring(with: NSRange(location: NSMaxRange(r), length: c)) == close,
           !(open == "*" && r.location >= 2 && s.substring(with: NSRange(location: r.location - 2, length: 2)) == "**" && !(r.location >= 3 && s.substring(with: NSRange(location: r.location - 3, length: 3)) == "***")) {
            replace(NSRange(location: r.location - o, length: r.length + o + c), with: s.substring(with: r), select: NSRange(location: r.location - o, length: r.length)); return
        }
        replace(r, with: open + s.substring(with: r) + close, select: NSRange(location: r.location + o, length: r.length))
    }
    @objc func toggleStrong(_ sender: Any?) { wrap("**") }
    @objc func toggleEmphasis(_ sender: Any?) { wrap("*") }
    @objc func toggleCode(_ sender: Any?) { wrap("`") }
    @objc func toggleStrikethrough(_ sender: Any?) { wrap("~~") }
    /// False inside code, formulas and link addresses, where a dictionary has nothing useful to say.
    func isProse(_ range: NSRange) -> Bool {
        let all = string as NSString
        guard NSMaxRange(range) <= all.length else { return true }
        let line = all.lineRange(for: NSRange(location: range.location, length: 0))
        if fences.state(line) != nil { return false }
        let text = all.substring(with: line), local = NSRange(location: range.location - line.location, length: range.length)
        for span in Inline.spans(text) {
            switch span.kind {
            case .code, .math: if NSIntersectionRange(span.whole, local).length > 0 { return false }
            case .link:
                let address = NSRange(location: NSMaxRange(span.content), length: NSMaxRange(span.whole) - NSMaxRange(span.content))
                if NSIntersectionRange(address, local).length > 0 { return false }
            default: break
            }
        }
        return true
    }
    @objc func insertInlineFormula(_ sender: Any?) { wrap("$") }
    @objc func insertDisplayFormula(_ sender: Any?) { insertBlock("$$x = y$$") }
    @objc func insertTable(_ sender: Any?) { insertBlock("| Item | Detail |\n| --- | --- |\n|  |  |") }
    @objc func insertCodeBlock(_ sender: Any?) {
        let s = (string as NSString).substring(with: selectedRange())
        insertBlock("```\n\(s)\n```")
    }
    @objc func insertFootnote(_ sender: Any?) {
        var n = 1; while string.contains("[^\(n)]") { n += 1 }
        let at = selectedRange(); undoManager?.beginUndoGrouping()
        replace(NSRange(location: at.location + at.length, length: 0), with: "[^\(n)]")
        let end = (string as NSString).length
        replace(NSRange(location: end, length: 0), with: "\n\n[^\(n)]: ")
        undoManager?.endUndoGrouping()
    }
    private static let leading = try! NSRegularExpression(pattern: "^([ \\t]*)(#{1,6}[ \\t]+|>[ \\t]?|[-*+][ \\t]+\\[[ xX]\\][ \\t]+|[-*+][ \\t]+|\\d{1,9}[.)][ \\t]+)?")
    /// Gives every selected line the same kind, or removes it when they all have it already.
    private func setPrefix(_ prefix: (Int) -> String, matches: (Block) -> Bool) {
        let s = string as NSString, range = s.lineRange(for: selectedRange())
        var lines = s.substring(with: range).components(separatedBy: "\n")
        let trailing = lines.count > 1 && lines.last == ""; if trailing { lines.removeLast() }
        let remove = lines.allSatisfy { $0.isEmpty || matches(Block.parse($0).0) } && lines.contains { !$0.isEmpty }
        var n = 0
        let next = lines.map { line -> String in
            if line.isEmpty && lines.count > 1 { return line }
            n += 1
            let m = Self.leading.firstMatch(in: line, range: NSRange(location: 0, length: (line as NSString).length))!
            let indent = (line as NSString).substring(with: m.range(at: 1))
            return indent + (remove ? "" : prefix(n)) + (line as NSString).substring(from: NSMaxRange(m.range))
        }.joined(separator: "\n") + (trailing ? "\n" : "")
        let length = (next as NSString).length - (trailing ? 1 : 0)
        replace(range, with: next, select: selectedRange().length == 0 ? NSRange(location: range.location + length, length: 0) : NSRange(location: range.location, length: length))
    }
    @objc func makeTitleStyle(_ sender: Any?) { setPrefix({ _ in "# " }) { $0 == .heading(1) } }
    @objc func makeHeadingStyle(_ sender: Any?) { setPrefix({ _ in "## " }) { $0 == .heading(2) } }
    @objc func makeSubheadingStyle(_ sender: Any?) { setPrefix({ _ in "### " }) { $0 == .heading(3) } }
    @objc func makeBodyStyle(_ sender: Any?) { setPrefix({ _ in "" }) { _ in false } }
    @objc func toggleQuoteStyle(_ sender: Any?) { setPrefix({ _ in "> " }) { $0 == .quote } }
    @objc func toggleBulletStyle(_ sender: Any?) { setPrefix({ _ in "- " }) { if case .bullet = $0 { true } else { false } } }
    @objc func toggleNumberStyle(_ sender: Any?) { setPrefix({ "\($0). " }) { if case .ordered = $0 { true } else { false } } }
    @objc func toggleTaskStyle(_ sender: Any?) { setPrefix({ _ in "- [ ] " }) { if case .task = $0 { true } else { false } } }
    var currentBlock: Block {
        let s = string as NSString, line = s.lineRange(for: NSRange(location: min(selectedRange().location, s.length), length: 0))
        return fences.state(line) ?? Block.parse(s.substring(with: line).trimmingCharacters(in: .newlines)).0
    }
    var currentInline: [Inline.Kind] {
        let s = string as NSString, line = s.lineRange(for: NSRange(location: min(selectedRange().location, s.length), length: 0)), at = selectedRange().location - line.location
        return Inline.spans(s.substring(with: line)).filter { $0.content.location <= at && NSMaxRange($0.content) >= at }.map(\.kind)
    }

    override func validateUserInterfaceItem(_ item: NSValidatedUserInterfaceItem) -> Bool { validatesUndo(item) ?? super.validateUserInterfaceItem(item) }
    override func validateMenuItem(_ item: NSMenuItem) -> Bool { validatesUndo(item) ?? super.validateMenuItem(item) }
    override func insertNewline(_ sender: Any?) {
        let s = string as NSString, at = selectedRange(), line = s.lineRange(for: NSRange(location: at.location, length: 0))
        let text = s.substring(with: line).trimmingCharacters(in: .newlines)
        guard at.length == 0, fences.state(line) == nil else { super.insertNewline(sender); return }
        let (block, marker) = Block.parse(text)
        let prefix: String
        switch block {
        case .bullet, .quote: prefix = (text as NSString).substring(to: marker)
        case .task: prefix = (text as NSString).substring(to: marker).replacingOccurrences(of: "[x]", with: "[ ]").replacingOccurrences(of: "[X]", with: "[ ]")
        case .ordered:
            let head = (text as NSString).substring(to: marker), digits = head.filter(\.isNumber)
            prefix = head.replacingOccurrences(of: digits, with: "\((Int(digits) ?? 0) + 1)")
        default: super.insertNewline(sender); return
        }
        guard at.location - line.location >= marker else { super.insertNewline(sender); return }
        // Return on an empty item ends the list.
        if (text as NSString).length == marker { replace(NSRange(location: line.location, length: marker), with: ""); return }
        breakUndoCoalescing(); replace(at, with: "\n" + prefix)
    }
    private func indent(by step: Int) -> Bool {
        let s = string as NSString, at = selectedRange(), line = s.lineRange(for: NSRange(location: at.location, length: 0))
        switch Block.parse(s.substring(with: line).trimmingCharacters(in: .newlines)).0 { case .bullet, .ordered, .task: break; default: return false }
        if step > 0 { replace(NSRange(location: line.location, length: 0), with: "  ", select: NSRange(location: at.location + 2, length: at.length)); return true }
        let spaces = min(2, s.substring(with: line).prefix { $0 == " " }.count)
        if spaces > 0 { replace(NSRange(location: line.location, length: spaces), with: "", select: NSRange(location: max(line.location, at.location - spaces), length: at.length)) }
        return true
    }
    override func insertTab(_ sender: Any?) { if !indent(by: 1) { super.insertTab(sender) } }
    override func insertBacktab(_ sender: Any?) { if !indent(by: -1) { window?.selectPreviousKeyView(sender) } }

    /// Moves a heading with everything under it past its neighbour.
    @objc func moveSectionUp(_ sender: Any?) { moveSection(-1) }
    @objc func moveSectionDown(_ sender: Any?) { moveSection(1) }
    private func moveSection(_ step: Int) {
        let s = string as NSString, heads = Outline.headings(string)
        let at = selectedRange().location
        guard let here = heads.lastIndex(where: { $0.offset <= at }) else { NSSound.beep(); return }
        let level = heads[here].level
        func end(_ i: Int) -> Int { heads[(i + 1)...].first { $0.level <= heads[i].level }?.offset ?? s.length }
        let peer = step < 0 ? heads[..<here].lastIndex { $0.level <= level } : heads[(here + 1)...].firstIndex { $0.level <= level }
        guard let peer, heads[peer].level == level else { NSSound.beep(); return }
        let (a, b) = step < 0 ? (peer, here) : (here, peer)
        let first = NSRange(location: heads[a].offset, length: heads[b].offset - heads[a].offset), second = NSRange(location: heads[b].offset, length: end(b) - heads[b].offset)
        var one = s.substring(with: first), two = s.substring(with: second)
        if !two.hasSuffix("\n") { two += "\n\n"; while one.hasSuffix("\n") { one.removeLast() } }
        // The caret may have stood in the empty lines that were taken off the end.
        let caret = min(at - heads[here].offset + (step < 0 ? heads[a].offset : heads[a].offset + (two as NSString).length), heads[a].offset + ((two + one) as NSString).length)
        breakUndoCoalescing()
        replace(NSUnionRange(first, second), with: two + one, select: NSRange(location: caret, length: 0))
        scrollRangeToVisible(selectedRange())
    }

    // Paste and drop ---------------------------------------------------------------------

    override var readablePasteboardTypes: [NSPasteboard.PasteboardType] { [.string, .rtf, .html, .fileURL] }
    override func paste(_ sender: Any?) {
        let board = NSPasteboard.general
        if let files = board.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL], !files.isEmpty, importFiles?(files) == true { return }
        if board.types?.contains(.string) == true, let data = board.data(forType: .rtf) ?? board.data(forType: .html),
           let rich = try? NSAttributedString(data: data, options: [.documentType: board.data(forType: .rtf) != nil ? NSAttributedString.DocumentType.rtf : .html, .characterEncoding: String.Encoding.utf8.rawValue], documentAttributes: nil) {
            let text = RichPaste.markdown(rich)
            if text != board.string(forType: .string) { breakUndoCoalescing(); replace(selectedRange(), with: text); breakUndoCoalescing(); return }
        }
        breakUndoCoalescing(); pasteAsPlainText(sender); breakUndoCoalescing()
    }
    override func performDragOperation(_ info: NSDraggingInfo) -> Bool {
        if let files = info.draggingPasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL], !files.isEmpty, importFiles?(files) == true { return true }
        return super.performDragOperation(info)
    }
}

/// Keeps bold, italic, links, headings and lists from other apps, as text every Folio can read.
enum RichPaste {
    static func markdown(_ rich: NSAttributedString) -> String {
        var out = ""
        let s = rich.string as NSString
        s.enumerateSubstrings(in: NSRange(location: 0, length: s.length), options: .byParagraphs) { _, range, _, _ in
            var line = ""
            let style = range.length > 0 ? rich.attribute(.paragraphStyle, at: range.location, effectiveRange: nil) as? NSParagraphStyle : nil
            let size = range.length > 0 ? (rich.attribute(.font, at: range.location, effectiveRange: nil) as? NSFont)?.pointSize ?? 12 : 12
            let heading = style?.headerLevel ?? 0 > 0 ? style!.headerLevel : (size >= 20 ? 1 : 0)
            rich.enumerateAttributes(in: range) { attributes, r, _ in
                var t = s.substring(with: r).replacingOccurrences(of: "\u{fffc}", with: "")
                guard !t.trimmingCharacters(in: .whitespaces).isEmpty else { line += t; return }
                let traits = (attributes[.font] as? NSFont)?.fontDescriptor.symbolicTraits ?? []
                let lead = t.prefix { $0 == " " }, tail = t.reversed().prefix { $0 == " " }
                t = t.trimmingCharacters(in: .whitespaces)
                if heading == 0 && traits.contains(.bold) { t = "**\(t)**" }
                if traits.contains(.italic) { t = "*\(t)*" }
                if let link = attributes[.link] { t = "[\(t)](\((link as? URL)?.absoluteString ?? "\(link)"))" }
                line += lead + t + String(tail)
            }
            if let list = style?.textLists.last {
                let depth = (style?.textLists.count ?? 1) - 1
                line = line.replacingOccurrences(of: "^\\s*(?:[•◦▪⁃-]|\\d+[.)])?\\s*", with: "", options: .regularExpression)
                let ordered = list.markerFormat.rawValue.contains("decimal")
                line = String(repeating: "  ", count: depth) + (ordered ? "1. " : "- ") + line
            }
            if heading > 0 && !line.isEmpty { line = String(repeating: "#", count: min(heading, 6)) + " " + line }
            out += line + "\n"
        }
        while out.hasSuffix("\n") && !rich.string.hasSuffix("\n") { out.removeLast() }
        return out
    }
}

struct Outline {
    struct Heading: Identifiable, Equatable { let level: Int; let title: String; let offset: Int; var id: Int { offset } }
    private static let pattern = try! NSRegularExpression(pattern: "^(#{1,6})[ \\t]+(.+)$", options: .anchorsMatchLines)
    static func headings(_ text: String) -> [Heading] {
        guard text.contains("#") else { return [] }
        let s = text as NSString, fences = Fences(s)
        return pattern.matches(in: text, range: NSRange(location: 0, length: s.length)).compactMap { m in
            fences.state(m.range) == nil ? Heading(level: m.range(at: 1).length, title: plain(s.substring(with: m.range(at: 2))), offset: m.range.location) : nil
        }
    }
    static func plain(_ line: String) -> String {
        var s = line
        for span in Inline.spans(line).sorted(by: { $0.whole.location > $1.whole.location }) { if case .math = span.kind { continue }
            if let r = Range(span.whole, in: s), let c = Range(span.content, in: s) { s.replaceSubrange(r, with: String(s[c])) } }
        return s
    }
    static func words(_ text: String) -> Int { var n = 0; text.enumerateSubstrings(in: text.startIndex..., options: [.byWords, .substringNotRequired]) { _, _, _, _ in n += 1 }; return n }
}

/// The one run of characters that differs between two texts: the common start and end are kept. Both ends fall on
/// whole characters, so a change never splits a Telugu conjunct, an accented letter or an emoji.
struct TextDiff: Equatable {
    /// The changed characters in the old text, and what replaces them in the new one.
    let old: NSRange, new: NSRange
    init(old: NSRange, new: NSRange) { self.old = old; self.new = new }
    init?(_ a: NSString, _ b: NSString) {
        guard !a.isEqual(to: b as String) else { return nil }
        let shortest = min(a.length, b.length)
        var start = 0
        while start < shortest, a.character(at: start) == b.character(at: start) { start += 1 }
        if start < a.length { start = min(start, a.rangeOfComposedCharacterSequence(at: start).location) }
        if start < b.length { start = min(start, b.rangeOfComposedCharacterSequence(at: start).location) }
        var end = 0
        while end < shortest - start, a.character(at: a.length - 1 - end) == b.character(at: b.length - 1 - end) { end += 1 }
        // Shrink the common end until it starts on a whole character in both texts.
        var settled = false
        while !settled && end > 0 {
            settled = true
            for t in [a, b] where t.length - end < t.length {
                let r = t.rangeOfComposedCharacterSequence(at: t.length - end)
                if r.location < t.length - end { end = max(0, t.length - NSMaxRange(r)); settled = false }
            }
        }
        old = NSRange(location: start, length: a.length - start - end)
        new = NSRange(location: start, length: b.length - start - end)
    }
    /// Where a position in the old text is in the new one. A position inside the changed run keeps its distance from
    /// the start of the run, as far as the new run reaches.
    func map(_ location: Int) -> Int {
        if location <= old.location { return location }
        if location >= NSMaxRange(old) { return location + new.length - old.length }
        return new.location + min(location - old.location, new.length)
    }
    func map(_ range: NSRange) -> NSRange {
        let start = map(range.location), end = max(start, map(NSMaxRange(range)))
        return NSRange(location: start, length: end - start)
    }
}
