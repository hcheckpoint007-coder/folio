import AppKit
import SwiftUI

@main enum Main {
    static func main() { MainActor.assumeIsolated { let app = NSApplication.shared; app.delegate = App.shared; app.setActivationPolicy(.regular); app.run() } }
}

@MainActor final class App: NSObject, NSApplicationDelegate, NSMenuItemValidation {
    static let shared = App()
    /// `--profile DIR` opens a separate library with its own preferences. Used for testing and demonstrations.
    nonisolated static let profileArgument: URL? = {
        let a = CommandLine.arguments
        guard let i = a.firstIndex(of: "--profile"), i + 1 < a.count else { return nil }
        // The folder is made first, because a path is only brought to one spelling once it exists.
        // Otherwise the first launch and the second would keep their settings in two places.
        let url = URL(fileURLWithPath: a[i + 1], isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url.standardizedFileURL
    }()
    /// The library a person works in.
    nonisolated static let everyday = URL.applicationSupportDirectory.appending(path: "Folio Preview", directoryHint: .isDirectory)
    let library = Library(profile: App.profileArgument ?? App.everyday)
    private(set) lazy var scans = ScanReader(library: library)
    private(set) lazy var inkReader = InkReader(library: library)
    let undo = UndoManager()
    private(set) lazy var order: StepOrder = { let o = StepOrder()
        // Words typed after such a step are a step of their own.
        o.made = { [weak self] m in guard let self, m === undo else { return }; for w in windows { w.area.textEditor?.text.breakUndoCoalescing(); w.area.besideEditor?.text.breakUndoCoalescing() } }
        return o }()
    private(set) var windows: [WorkspaceController] = []
    private var settings: NSWindow?, shortcuts: NSWindow?
    private var pendingFiles: [URL] = []
    private var offeredDrafts = false
    private var closing = false
    private var automation: Automation?
    /// `--drive DIR` runs interface checks on a separate library. It is ignored without `--profile`, and when that names the everyday library.
    nonisolated static let driveArgument: URL? = driven(by: CommandLine.arguments, profile: profileArgument, everyday: everyday)
    nonisolated static func driven(by a: [String], profile: URL?, everyday: URL) -> URL? {
        guard let profile, !same(profile, everyday), let i = a.firstIndex(of: "--drive"), i + 1 < a.count else { return nil }
        return URL(fileURLWithPath: a[i + 1], isDirectory: true).standardizedFileURL
    }
    /// Whether two paths lead to one folder, through links and whatever the spelling.
    nonisolated private static func same(_ a: URL, _ b: URL) -> Bool {
        let x = a.resolvingSymlinksInPath().standardizedFileURL, y = b.resolvingSymlinksInPath().standardizedFileURL
        if x.path == y.path { return true }
        guard let i = try? x.resourceValues(forKeys: [.fileResourceIdentifierKey]).fileResourceIdentifier, let j = try? y.resourceValues(forKeys: [.fileResourceIdentifierKey]).fileResourceIdentifier else { return false }
        return i.isEqual(j)
    }
    var front: WorkspaceController? { (NSApp.mainWindow?.contentViewController as? WorkspaceController) ?? NSApp.orderedWindows.lazy.compactMap { $0.contentViewController as? WorkspaceController }.first ?? windows.last }

    func applicationWillFinishLaunching(_ n: Notification) {
        // AppKit adds Enter Full Screen to the View menu by itself.
        NSWindow.allowsAutomaticWindowTabbing = true; MainMenu.install(); Preferences.applyAppearance() }
    func applicationDidFinishLaunching(_ n: Notification) {
        _ = order   // It has to see every step, also those from before the first Undo.
        openWindow()
        library.opened = { [weak self] in self?.libraryReady() }
        Task {
            await library.open(sample: CommandLine.arguments.contains("--sample"))
            if ScanReader.enabled { scans.start() }
            if InkReader.enabled { inkReader.start() }
        }
        if let folder = App.driveArgument { automation = Automation(folder: folder) } else { NSApp.activate() }
    }
    /// The library is open: at the start, after its process was started again, and after a failed opening that worked the next time.
    /// Files opened from the Finder meanwhile are imported now, and writing kept apart is offered back once.
    func libraryReady() {
        let files = pendingFiles; pendingFiles = []
        if !files.isEmpty { if front == nil { openWindow() }; front?.importFiles(files) }
        if !offeredDrafts, !library.recoverable.isEmpty { offeredDrafts = true; front?.showRecovered(nil) }
    }
    func applicationShouldHandleReopen(_ a: NSApplication, hasVisibleWindows: Bool) -> Bool { if !hasVisibleWindows { openWindow() }; return true }
    func applicationSupportsSecureRestorableState(_ a: NSApplication) -> Bool { true }
    func application(_ a: NSApplication, open urls: [URL]) { let files = urls.filter(\.isFileURL); if library.state == .ready { if front == nil { openWindow() }; front?.importFiles(files) } else { pendingFiles += files } }
    func applicationDockMenu(_ a: NSApplication) -> NSMenu? { let m = NSMenu(); let i = NSMenuItem(title: "New Note", action: #selector(dockNote(_:)), keyEquivalent: ""); i.target = self; m.addItem(i); return m }
    @objc private func dockNote(_ sender: Any?) { NSApp.activate(); if windows.isEmpty { openWindow() }; front?.view.window?.makeKeyAndOrderFront(nil); front?.newNote(nil) }

    /// Nothing quits until writing is on disk. If that fails the person decides, and the text is kept either way.
    func applicationShouldTerminate(_ a: NSApplication) -> NSApplication.TerminateReply {
        if closing { return .terminateNow }
        windows.forEach { $0.rememberPlace() }
        // With the library closed or restarting there is nothing to save into. Unsaved text goes into its safety copy,
        // and quitting is only offered as safe when that copy was really written.
        if library.helper == nil, library.keepDrafts() { return .terminateNow }
        Task {
            if library.helper != nil, await library.close() { closing = true; a.reply(toApplicationShouldTerminate: true); return }
            let kept = library.keepDrafts()
            let alert = NSAlert(); alert.messageText = "Some writing isn\u{2019}t saved"
            alert.informativeText = kept ? "Folio couldn\u{2019}t write to its library. If you quit now, your text is kept separately and offered back the next time you open Folio."
                : "Folio couldn\u{2019}t write to its library, and couldn\u{2019}t make a separate copy of your text either. If you quit now, that text is lost. Keep Folio open and copy it somewhere safe first."
            if !kept { alert.alertStyle = .critical }
            alert.addButton(withTitle: "Keep Folio Open"); alert.addButton(withTitle: kept ? "Quit" : "Quit and Lose Text")
            let quit = alert.runModal() == .alertSecondButtonReturn
            if quit { await library.helper?.shutdown(); closing = true }
            a.reply(toApplicationShouldTerminate: quit)
        }
        return .terminateLater
    }

    @discardableResult func openWindow(note: String? = nil, tabbedWith other: NSWindow? = nil) -> WorkspaceController {
        let w = WorkspaceController(library: library); w.startsWith = note
        let window = w.makeWindow(); windows.append(w)
        if let other { other.addTabbedWindow(window, ordered: .above) }
        else if let last = windows.dropLast().last?.view.window { window.setFrame(last.frame, display: false); window.cascadeTopLeft(from: NSPoint(x: last.frame.minX + 24, y: last.frame.maxY - 24)) }
        window.makeKeyAndOrderFront(nil)
        if library.state == .ready { NotificationCenter.default.post(name: .libraryChanged, object: library) }
        return w
    }
    func closed(_ w: WorkspaceController) { windows.removeAll { $0 === w }; if !closing { Task { await library.flushAll() } } }

    @objc func newWindow(_ sender: Any?) { openWindow() }
    @objc func showAbout(_ sender: Any?) {
        NSApp.orderFrontStandardAboutPanel(options: [.credits: NSAttributedString(string: "A preview of the native Mac app. It keeps its own library and doesn\u{2019}t touch notes in the installed Folio.", attributes: [.font: NSFont.systemFont(ofSize: 11), .foregroundColor: NSColor.secondaryLabelColor])])
    }
    @objc func useSystemAppearance(_ sender: Any?) { Preferences.appearance = "system" }
    @objc func useLightAppearance(_ sender: Any?) { Preferences.appearance = "light" }
    @objc func useDarkAppearance(_ sender: Any?) { Preferences.appearance = "dark" }
    func validateMenuItem(_ i: NSMenuItem) -> Bool {
        switch i.action {
        case #selector(useSystemAppearance(_:)): i.state = Preferences.appearance == "system" ? .on : .off
        case #selector(useLightAppearance(_:)): i.state = Preferences.appearance == "light" ? .on : .off
        case #selector(useDarkAppearance(_:)): i.state = Preferences.appearance == "dark" ? .on : .off
        default: break
        }
        return true
    }

    @objc func openSettings(_ sender: Any?) { showSettings(nil) }
    func showSettings(_ pane: SettingsPane?) {
        if settings == nil {
            let tabs = SettingsTabs(library: library), w = NSWindow(contentViewController: tabs)
            w.styleMask = [.titled, .closable]; w.toolbarStyle = .preference; w.isReleasedWhenClosed = false; w.tabbingMode = .disallowed; w.center(); settings = w
        }
        if let pane, let tabs = settings?.contentViewController as? NSTabViewController { tabs.selectedTabViewItemIndex = SettingsPane.allCases.firstIndex(of: pane) ?? 0 }
        settings?.makeKeyAndOrderFront(nil)
    }
    @objc func showShortcuts(_ sender: Any?) {
        let w = shortcuts ?? { let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 460, height: 560), styleMask: [.titled, .closable, .resizable], backing: .buffered, defer: true); w.title = "Keyboard Shortcuts"; w.isReleasedWhenClosed = false; w.tabbingMode = .disallowed; w.center(); return w }()
        w.contentViewController = NSHostingController(rootView: ShortcutList(commands: CommandList.all(enabledOnly: false).filter { !$0.shortcut.isEmpty }).tint(.folioAccent)); w.setContentSize(NSSize(width: 460, height: 560)); shortcuts = w; w.makeKeyAndOrderFront(nil)
    }
}
extension WorkspaceController {
    override func newWindowForTab(_ sender: Any?) { App.shared.openWindow(tabbedWith: view.window) }
    @objc func saveDocument(_ sender: Any?) {
        Task {
            if await library.flushAll() { inspector.flash("Saved on this Mac"); return }
            // The reason is shown in the bar at the bottom of the note, with Try Again.
            NSSound.beep(); area.updateBanner()
        }
    }
}
private struct ShortcutList: View { let commands: [Command]
    var body: some View {
        List { ForEach(Array(Dictionary(grouping: commands) { $0.path.components(separatedBy: " \u{203a} ")[0] }.sorted { $0.value[0].id < $1.value[0].id }), id: \.key) { group, items in Section(group) { ForEach(items) { c in LabeledContent(c.title, value: c.shortcut) } } }
            Section { Text("To change a shortcut, open System Settings, choose Keyboard, then Keyboard Shortcuts, then App Shortcuts, and add the command\u{2019}s name for Folio Preview.").font(.callout).foregroundStyle(.secondary) } }.frame(minWidth: 380, minHeight: 300)
    }
}
