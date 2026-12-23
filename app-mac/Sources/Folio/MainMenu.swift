import AppKit

@MainActor enum MainMenu {
    private typealias W = WorkspaceController
    private typealias T = WritingView
    private static func item(_ title: String, _ action: Selector?, _ key: String = "", _ m: NSEvent.ModifierFlags = .command, tag: Int = 0, symbol: String? = nil, target: AnyObject? = nil) -> NSMenuItem {
        let i = NSMenuItem(title: title, action: action, keyEquivalent: key); i.keyEquivalentModifierMask = key.isEmpty ? [] : m; i.tag = tag; i.target = target
        if let symbol { i.image = NSImage(systemSymbolName: symbol, accessibilityDescription: nil) }
        return i
    }
    private static func menu(_ title: String, _ items: [NSMenuItem?]) -> NSMenu { let m = NSMenu(title: title); for i in items { m.addItem(i ?? .separator()) }; return m }
    private static func sub(_ title: String, _ items: [NSMenuItem?], symbol: String? = nil) -> NSMenuItem { let i = item(title, nil, symbol: symbol); i.submenu = menu(title, items); return i }
    private static func arrow(_ key: Int) -> String { String(UnicodeScalar(key)!) }
    private static let up = arrow(NSUpArrowFunctionKey), down = arrow(NSDownArrowFunctionKey), back = "\u{8}"

    static func styles() -> NSMenu { menu("Format", styleItems(keys: false)) }
    private static func styleItems(keys: Bool) -> [NSMenuItem?] {
        func s(_ t: String, _ a: Selector, _ k: String, _ m: NSEvent.ModifierFlags = [.command, .shift]) -> NSMenuItem { item(t, a, keys ? k : "", m) }
        return [s("Title", #selector(T.makeTitleStyle(_:)), "t"), s("Heading", #selector(T.makeHeadingStyle(_:)), "h"), s("Subheading", #selector(T.makeSubheadingStyle(_:)), "j"), s("Body", #selector(T.makeBodyStyle(_:)), "b"), nil,
                s("Bulleted List", #selector(T.toggleBulletStyle(_:)), "7"), s("Numbered List", #selector(T.toggleNumberStyle(_:)), "9"), s("Checklist", #selector(T.toggleTaskStyle(_:)), "l"), s("Block Quote", #selector(T.toggleQuoteStyle(_:)), "'", .command), nil,
                s("Bold", #selector(T.toggleStrong(_:)), "b", .command), s("Italic", #selector(T.toggleEmphasis(_:)), "i", .command), s("Strikethrough", #selector(T.toggleStrikethrough(_:)), "x"), s("Code", #selector(T.toggleCode(_:)), "c", [.command, .control])]
    }
    static func insertions() -> NSMenu { menu("Insert", insertItems(keys: false)) }
    private static func insertItems(keys: Bool) -> [NSMenuItem?] {
        [item("Link\u{2026}", #selector(W.addLink(_:)), keys ? "k" : "", symbol: "link"), item("Link to Note\u{2026}", #selector(W.insertLink(_:)), keys ? "l" : "", symbol: "doc.text"), item("Citation\u{2026}", #selector(W.insertCitation(_:)), keys ? "l" : "", [.command, .option], symbol: "quote.opening"), item("Bibliography", #selector(W.insertBibliography(_:)), symbol: "books.vertical"), nil,
         item("Table", #selector(T.insertTable(_:)), keys ? "t" : "", [.command, .control], symbol: "tablecells"), item("Inline Formula", #selector(T.insertInlineFormula(_:)), keys ? "e" : "", [.command, .option], symbol: "function"), item("Display Formula", #selector(T.insertDisplayFormula(_:)), symbol: "sum"),
         item("Code Block", #selector(T.insertCodeBlock(_:)), symbol: "curlybraces"), item("Footnote", #selector(T.insertFootnote(_:)), symbol: "textformat.superscript")]
    }

    static func install() {
        let app = NSApp!, name = "Folio Preview", find = #selector(NSResponder.performTextFinderAction(_:))
        let services = NSMenu(title: "Services"), recent = item("Services", nil); recent.submenu = services; app.servicesMenu = services
        let move = NSMenuItem(title: "Move to Project", action: nil, keyEquivalent: ""); let projects = NSMenu(title: "Move to Project"); projects.delegate = ProjectMenu.shared; move.submenu = projects
        let windows = menu("Window", [item("Minimize", #selector(NSWindow.performMiniaturize(_:)), "m"), item("Zoom", #selector(NSWindow.performZoom(_:))), nil, item("Bring All to Front", #selector(NSApplication.arrangeInFront(_:)))])
        let help = menu("Help", [item("Folio Keyboard Shortcuts", #selector(App.showShortcuts(_:)), "/", symbol: "keyboard", target: App.shared)])
        let bar = NSMenu()
        for m in [
            menu(name, [item("About \(name)", #selector(App.showAbout(_:)), target: App.shared), nil, item("Settings\u{2026}", #selector(App.openSettings(_:)), ",", target: App.shared), nil, recent, nil,
                item("Hide \(name)", #selector(NSApplication.hide(_:)), "h"), item("Hide Others", #selector(NSApplication.hideOtherApplications(_:)), "h", [.command, .option]), item("Show All", #selector(NSApplication.unhideAllApplications(_:))), nil, item("Quit \(name)", #selector(NSApplication.terminate(_:)), "q")]),
            menu("File", [item("New Note", #selector(W.newNote(_:)), "n"), item("New Draft", #selector(W.newDraft(_:)), "n", [.command, .shift]), item("New Project\u{2026}", #selector(W.newProject(_:))), item("New Window", #selector(App.newWindow(_:)), "n", [.command, .option], target: App.shared), item("New Tab", #selector(NSResponder.newWindowForTab(_:)), "t"), nil,
                item("Open Quickly\u{2026}", #selector(W.quickOpen(_:)), "o", [.command, .shift]), item("Import\u{2026}", #selector(W.importDocuments(_:)), "o"), item("Paste as New Note", #selector(W.pasteAsNote(_:)), "v", [.command, .option]),
                sub("New from Template", [item("Paper Review", #selector(W.newPaperReview(_:))), item("Comparison\u{2026}", #selector(W.newComparison(_:))), item("Draft Outline", #selector(W.newOutline(_:)))]), nil,
                item("Close", #selector(NSWindow.performClose(_:)), "w"), item("Save", #selector(W.saveDocument(_:)), "s"), item("Save Version", #selector(W.saveVersion(_:)), "s", [.command, .shift]), item("Duplicate", #selector(W.duplicateNote(_:))), nil,
                sub("Export", [item("Markdown\u{2026}", #selector(W.exportMarkdown(_:))), item("Draft with Sources\u{2026}", #selector(W.exportDraft(_:))), item("Annotated PDF\u{2026}", #selector(W.exportAnnotated(_:))), item("Pages as Images\u{2026}", #selector(W.exportPages(_:))), nil, item("BibTeX\u{2026}", #selector(W.exportBibTeX(_:))), item("CSL-JSON\u{2026}", #selector(W.exportCSL(_:))), nil, item("Note for iPad\u{2026}", #selector(W.exportNote(_:))), item("Library Archive\u{2026}", #selector(W.exportArchive(_:)))]), nil,
                item("Print\u{2026}", #selector(W.printDocument(_:)), "p")]),
            menu("Edit", [item("Undo", Selector(("undo:")), "z"), item("Redo", Selector(("redo:")), "z", [.command, .shift]), nil,
                item("Cut", #selector(NSText.cut(_:)), "x"), item("Copy", #selector(NSText.copy(_:)), "c"), item("Paste", #selector(NSText.paste(_:)), "v"), item("Paste and Match Style", #selector(NSTextView.pasteAsPlainText(_:)), "v", [.command, .option, .shift]), item("Delete", #selector(NSText.delete(_:))), item("Select All", #selector(NSResponder.selectAll(_:)), "a"), nil,
                sub("Find", [item("Find\u{2026}", find, "f", tag: NSTextFinder.Action.showFindInterface.rawValue), item("Find and Replace\u{2026}", find, "f", [.command, .option], tag: NSTextFinder.Action.showReplaceInterface.rawValue), item("Find Next", find, "g", tag: NSTextFinder.Action.nextMatch.rawValue), item("Find Previous", find, "g", [.command, .shift], tag: NSTextFinder.Action.previousMatch.rawValue), item("Use Selection for Find", find, "e", tag: NSTextFinder.Action.setSearchString.rawValue), item("Jump to Selection", #selector(NSTextView.centerSelectionInVisibleArea(_:)), "j")]),
                item("Search Library", #selector(W.searchLibrary(_:)), "f", [.command, .shift]),
                sub("Spelling and Grammar", [item("Show Spelling and Grammar", #selector(NSText.showGuessPanel(_:)), ":"), item("Check Document Now", #selector(NSText.checkSpelling(_:)), ";"), nil, item("Check Spelling While Typing", #selector(NSTextView.toggleContinuousSpellChecking(_:))), item("Check Grammar With Spelling", #selector(NSTextView.toggleGrammarChecking(_:)))]),
                sub("Transformations", [item("Make Upper Case", #selector(NSResponder.uppercaseWord(_:))), item("Make Lower Case", #selector(NSResponder.lowercaseWord(_:))), item("Capitalize", #selector(NSResponder.capitalizeWord(_:)))]),
                sub("Speech", [item("Start Speaking", #selector(NSTextView.startSpeaking(_:))), item("Stop Speaking", #selector(NSTextView.stopSpeaking(_:)))])]),
            menu("Insert", insertItems(keys: true)),
            menu("Format", styleItems(keys: true) + [nil, item("Move Section Up", #selector(T.moveSectionUp(_:)), up, [.command, .option]), item("Move Section Down", #selector(T.moveSectionDown(_:)), down, [.command, .option]), nil, item("Open Link", #selector(T.openLinkAtInsertion(_:)), "\r", .control), item("Open Link Beside", #selector(T.openLinkBeside(_:)), "\r")]),
            menu("View", [item("Write", #selector(W.changeRoom(_:)), "1", [.command, .control], tag: 0), item("Research", #selector(W.changeRoom(_:)), "2", [.command, .control], tag: 1), item("Explore", #selector(W.changeRoom(_:)), "3", [.command, .control], tag: 2), nil, item("as List", #selector(W.showList(_:)), "1"), item("as Gallery", #selector(W.showGallery(_:)), "2"), nil, item("Text", #selector(W.showText(_:)), "3"), item("Pages", #selector(W.showPages(_:)), "4"), item("Pages and Text", #selector(W.showBoth(_:)), "5"), nil,
                item("Show Sidebar", #selector(NSSplitViewController.toggleSidebar(_:)), "s", [.command, .control]), item("Hide Notes List", #selector(W.toggleNotesList(_:)), "l", [.command, .control]), item("Show Inspector", #selector(NSSplitViewController.toggleInspector(_:)), "i", [.command, .option]), item("Enter Focus Mode", #selector(W.toggleFocus(_:)), "\r", [.command, .shift]), nil,
                item("Actual Size", #selector(W.actualSize(_:)), "0"), item("Zoom In", #selector(W.zoomIn(_:)), "+"), item("Zoom Out", #selector(W.zoomOut(_:)), "-"), nil,
                sub("Appearance", [item("Match System", #selector(App.useSystemAppearance(_:)), target: App.shared), item("Light", #selector(App.useLightAppearance(_:)), target: App.shared), item("Dark", #selector(App.useDarkAppearance(_:)), target: App.shared)]),
                item("Commands\u{2026}", #selector(W.showCommands(_:)), "p", [.command, .shift]), nil, item("Show Toolbar", #selector(NSWindow.toggleToolbarShown(_:)), "t", [.command, .option]), item("Customize Toolbar\u{2026}", #selector(NSWindow.runToolbarCustomizationPalette(_:))), nil,
                item("Enter Full Screen", #selector(NSWindow.toggleFullScreen(_:)), "f", [.command, .control])]),
            menu("Go", [item("Back", #selector(W.goBack(_:)), "["), item("Resume Project\u{2026}", #selector(W.resumeProject(_:)), "r", [.command, .option]), nil, item("Next Page", #selector(W.nextPage(_:)), down, .option), item("Previous Page", #selector(W.previousPage(_:)), up, .option), item("Go to Page\u{2026}", #selector(W.goToPage(_:)), "g", [.command, .option]), item("Bookmark This Page", #selector(W.toggleBookmark(_:)), "d"), nil, item("Contents", #selector(W.showContents(_:)), "3", [.command, .option]), item("Links and Sources", #selector(W.showLinks(_:)), "4", [.command, .option]), item("Show Evidence", #selector(W.showEvidence(_:)), "5", [.command, .option]), item("Close Side Note", #selector(W.closeSideNote(_:)), "w", [.command, .control])]),
            menu("Note", [item("Show Info", #selector(W.showInfo(_:)), "i", [.command, .control]), nil, item("Pin Note", #selector(W.togglePinned(_:)), "p", [.command, .option]), item("Add to Reading Queue", #selector(W.toggleQueue(_:)), "d", [.command, .shift]), item("Archive", #selector(W.toggleArchive(_:))), move, nil, item("Open in New Window", #selector(W.openInNewWindow(_:))), item("Open Beside\u{2026}", #selector(W.openBeside(_:))), item("Copy Link", #selector(W.copyLink(_:)), "c", [.command, .option]), nil,
                item("Versions\u{2026}", #selector(W.showHistory(_:))), item("Review Conflicts\u{2026}", #selector(W.showConflicts(_:))), item("Recovered Text\u{2026}", #selector(W.showRecovered(_:))), nil, item("Move to Trash", #selector(W.moveToTrash(_:)), back), item("Put Back", #selector(W.restoreSelected(_:)), back, [.command, .shift])]),
            menu("Workflows", W.flows.map { title, name in if name.isEmpty { return nil }; let i = item(title, #selector(W.startFlow(_:))); i.representedObject = name; return i }),
            menu("Research", [item("Ask Folio", #selector(W.askAboutSelection(_:)), "a", [.command, .shift]), item("Review Queue\u{2026}", #selector(W.showReviewQueue(_:))), item("How This Sentence Changed", #selector(W.showSentenceHistory(_:))), item("Compare Sources", #selector(W.compareSources(_:))), item("Evidence Board\u{2026}", #selector(W.showEvidenceBoard(_:)), "e", [.command, .shift]), item("Remember in Project", #selector(W.rememberInProject(_:))), nil,
                item("Highlight Passage", #selector(W.highlightSelection(_:)), "h", [.command, .control]), item("Underline Passage", #selector(W.underlineSelection(_:)), "u", [.command, .control]), item("Quote in a Note\u{2026}", #selector(W.quoteSelection(_:)), "'", [.command, .shift]), item("Select an Area", #selector(W.toggleAreaSelection(_:))), item("Recognize Page Text\u{2026}", #selector(W.recognizePage(_:))), nil,
                sub("Handwriting", [item("Recognize\u{2026}", #selector(W.recognizeHandwriting(_:))), item("Edit Transcript\u{2026}", #selector(W.editTranscript(_:))), item("Insert in a Draft\u{2026}", #selector(W.insertDrawing(_:))), item("Save as Frame\u{2026}", #selector(W.saveFrame(_:))), nil, item("Export as SVG\u{2026}", #selector(W.exportSelectionSVG(_:))), item("Export as PNG\u{2026}", #selector(W.exportSelectionPNG(_:)))])]),
            windows, help
        ] { let i = NSMenuItem(title: m.title, action: nil, keyEquivalent: ""); i.submenu = m; bar.addItem(i) }
        app.mainMenu = bar; app.windowsMenu = windows; app.helpMenu = help
    }
}
/// The current projects, read when the menu opens.
@MainActor final class ProjectMenu: NSObject, NSMenuDelegate {
    static let shared = ProjectMenu()
    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        for p in App.shared.library.projects { let i = NSMenuItem(title: p, action: #selector(WorkspaceController.moveToProject(_:)), keyEquivalent: ""); i.representedObject = p; i.state = App.shared.front?.session?.document.project == p ? .on : .off; menu.addItem(i) }
        menu.addItem(.separator()); menu.addItem(NSMenuItem(title: "New Project\u{2026}", action: #selector(WorkspaceController.moveToNewProject(_:)), keyEquivalent: ""))
    }
}
