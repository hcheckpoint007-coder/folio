import SwiftUI
import AppKit

enum SettingsPane: String, CaseIterable { case general = "General", editor = "Editor", appearance = "Appearance", assistant = "AI", tablet = "Tablet", data = "Data"
    var symbol: String { switch self { case .general: "gearshape"; case .editor: "text.cursor"; case .appearance: "textformat.size"; case .assistant: "sparkles"; case .tablet: "ipad.landscape"; case .data: "internaldrive" } }
}
@MainActor final class SettingsTabs: NSTabViewController {
    init(library: Library) {
        super.init(nibName: nil, bundle: nil); tabStyle = .toolbar; canPropagateSelectedChildViewControllerTitle = true
        for p in SettingsPane.allCases {
            let c = NSHostingController(rootView: SettingsView(pane: p, library: library).frame(width: 540).fixedSize(horizontal: true, vertical: true)); c.sizingOptions = .preferredContentSize; c.title = p.rawValue
            let i = NSTabViewItem(viewController: c); i.label = p.rawValue; i.image = NSImage(systemSymbolName: p.symbol, accessibilityDescription: nil); addTabViewItem(i)
        }
    }
    required init?(coder: NSCoder) { fatalError() }
}
private struct SettingsView: View { let pane: SettingsPane, library: Library
    var body: some View { Group { switch pane { case .general: GeneralPane(library: library); case .editor: EditorPane(); case .appearance: AppearancePane(); case .assistant: AssistantPane(library: library); case .tablet: TabletPane(library: library); case .data: DataPane(library: library) } }.formStyle(.grouped).scrollDisabled(true) }
}

private struct GeneralPane: View { let library: Library
    @State private var project = Preferences.inbox
    var body: some View { Form {
        Picker("New notes go in", selection: $project) { ForEach(Array(Set(library.projects + ["Inbox", project])).sorted(), id: \.self) { Text($0).tag($0) } }.onChange(of: project) { Preferences.inbox = project }
        Text("Used when a project isn\u{2019}t selected in the sidebar.").font(.callout).foregroundStyle(.secondary)
    } }
}
private struct EditorPane: View {
    @State private var markup = Preferences.revealsMarkup
    @State private var spelling = Preferences.spelling
    var body: some View { Form {
        Toggle("Show formatting marks on the line you\u{2019}re editing", isOn: $markup).onChange(of: markup) { Preferences.revealsMarkup = markup }
        Toggle("Check spelling while typing", isOn: $spelling).onChange(of: spelling) { Preferences.spelling = spelling }
        Text("Notes are stored as Markdown, so they read the same on your tablet.").font(.callout).foregroundStyle(.secondary)
    } }
}
private struct AppearancePane: View {
    @State private var look = Preferences.appearance
    @State private var face = Preferences.type.face
    @State private var size = Double(Preferences.type.size)
    @State private var width = Double(Preferences.measure)
    var body: some View { Form {
        Picker("Appearance", selection: $look) { Text("Match System").tag("system"); Text("Light").tag("light"); Text("Dark").tag("dark") }.onChange(of: look) { Preferences.appearance = look }
        Section("Text") {
            Picker("Typeface", selection: $face) { ForEach(Typography.Face.allCases, id: \.self) { Text($0.name).tag($0) } }
            LabeledContent("Size") { HStack { Slider(value: $size, in: 13...36, step: 1).frame(width: 200); Text("\(Int(size)) pt").monospacedDigit().frame(width: 44, alignment: .trailing) } }
            LabeledContent("Line width") { HStack { Slider(value: $width, in: 520...900, step: 20).frame(width: 200); Text("\(Int(width)) pt").monospacedDigit().frame(width: 52, alignment: .trailing) } }
            Text("Recall works because retrieving a memory changes it.").font(Font(Typography(face: face, size: size).font(size, .regular))).frame(maxWidth: .infinity, minHeight: 60, alignment: .leading).lineLimit(2)
        }
    }.onChange(of: face) { Preferences.type.face = face }.onChange(of: size) { Preferences.type.size = size }.onChange(of: width) { Preferences.measure = width } }
}

private struct AssistantPane: View { let library: Library
    @State private var provider = Provider(rawValue: Preferences.store.string(forKey: "provider") ?? "") ?? .claude
    @State private var model = ""
    @State private var key = ""
    @State private var saved = false
    @State private var problem: String?
    @State private var limit = Preferences.store.object(forKey: "answerLimit") as? Int ?? 1024
    @State private var local: [String]?
    @State private var usage: [String] = []
    @State private var asksRemove = false
    private struct Models: Decodable { let models: [String] }
    private struct Usage: Decodable { let rows: [String] }
    var body: some View { Form {
        Section {
            Picker("Service", selection: $provider) { ForEach(Provider.allCases) { Text($0.name).tag($0) } }
            if provider.cloud {
                if saved { LabeledContent("API key") { HStack { Text("Saved in your keychain").foregroundStyle(.secondary); Button("Remove\u{2026}") { asksRemove = true } } } }
                else { SecureField("API key", text: $key).onSubmit(save); HStack { if let page = provider.keyPage { Link("Get a key from \(provider.company)", destination: page) }; Spacer(); Button("Save Key", action: save).disabled(key.trimmingCharacters(in: .whitespaces).isEmpty) } }
                TextField("Model", text: $model, prompt: Text("Model name")).onSubmit { provider.model = model }
            } else if provider == .ollama {
                if let local, !local.isEmpty { Picker("Model", selection: $model) { ForEach(local, id: \.self) { Text($0).tag($0) } } } else { Text(local == nil ? "Looking for Ollama\u{2026}" : "Ollama isn\u{2019}t running on this Mac, or has no models installed.").foregroundStyle(.secondary) }
            }
            if let problem { Text(problem).foregroundStyle(.red) }
        } footer: { Text(provider.cloud ? "Only the selection you choose to ask about is sent. A saved key isn\u{2019}t checked until you send a question. \(provider.company) bills your key." : provider == .ollama ? "Questions stay on this Mac." : "Shows sample answers so you can try the flow. Nothing is sent.").font(.callout).foregroundStyle(.secondary) }
        Section { Picker("Longest answer", selection: $limit) { Text("Short").tag(512); Text("Medium").tag(1024); Text("Long").tag(4096) }.onChange(of: limit) { Preferences.store.set(limit, forKey: "answerLimit") }
            LabeledContent("Usage on this Mac") { HStack { Text(summary).foregroundStyle(.secondary); if !usage.isEmpty { Button("Clear") { Task { let _: Nothing? = try? await library.call("usageClear"); usage = [] } } } } } }
    }
    .task(id: provider) { Preferences.store.set(provider.rawValue, forKey: "provider"); model = provider.model; key = ""; problem = nil; saved = provider.cloud && KeyStore.has(provider)
        if provider == .ollama { let m: Models? = try? await library.call("models", timeout: 8); local = m?.models ?? []; if !(local ?? []).contains(model) { model = local?.first ?? "" } }
        if let u: Usage = try? await library.call("usage") { usage = u.rows } }
    .onChange(of: model) { if !model.isEmpty { provider.model = model.trimmingCharacters(in: .whitespaces) } }
    .alert("Remove the \(provider.name) key?", isPresented: $asksRemove) { Button("Remove", role: .destructive) { KeyStore.remove(provider); saved = KeyStore.has(provider) }; Button("Cancel", role: .cancel) {} } message: { Text("It\u{2019}s deleted from this Mac\u{2019}s keychain. It stays valid until you revoke it with \(provider.company).") }
    }
    private var summary: String { let n = usage.reduce(into: (0, 0)) { t, r in let c = r.split(separator: "\t", omittingEmptySubsequences: false); if c.count >= 5 { t.0 += Int(c[3]) ?? 0; t.1 += Int(c[4]) ?? 0 } }; return usage.isEmpty ? "None" : "\(usage.count) answer\(usage.count == 1 ? "" : "s"), \(n.0.formatted()) tokens in, \(n.1.formatted()) out" }
    private func save() { let k = key.trimmingCharacters(in: .whitespacesAndNewlines); guard !k.isEmpty else { return }; do { try KeyStore.save(k, for: provider); key = ""; saved = true; problem = nil } catch { problem = error.localizedDescription } }
}

private struct TabletPane: View { let library: Library
    @State private var problem: String?
    @State private var asks = false
    @State private var address = ""
    var body: some View { let s = library.sync
        Form {
            Section { LabeledContent("Status", value: s?.status ?? "Unavailable")
                if let i = s?.invitation { LabeledContent("Invitation") { HStack { Text(i).font(.caption.monospaced()).lineLimit(2).truncationMode(.middle).textSelection(.enabled); Button("Copy") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(i, forType: .string); for kind in ["org.nspasteboard.ConcealedType", "org.nspasteboard.TransientType"] { NSPasteboard.general.setString("", forType: NSPasteboard.PasteboardType(kind)) } } } }; if let f = s?.fingerprint { LabeledContent("Check on the tablet") { Text(f).font(.caption.monospaced()).lineLimit(2).textSelection(.enabled) } } }
                if let a = s?.addresses, a.count > 1 { Picker("Network address", selection: $address) { ForEach(a, id: \.self) { Text($0).tag($0) } } }
                HStack { Spacer(); if s?.paired ?? false { Button("Disconnect\u{2026}") { asks = true } }; Button("New Invitation") { run("invite", ["address": .string(address.isEmpty ? s?.addresses.first ?? "" : address)]) }.disabled(s?.addresses.isEmpty ?? true) }
                if let problem { Text(problem).foregroundStyle(.red) }
            } footer: { Text("Your Mac and tablet talk directly on your own network. An invitation works once and ends after five minutes. Notes marked \u{201c}Keep on this Mac\u{201d} never sync.").font(.callout).foregroundStyle(.secondary) }
            if let s, s.state != nil, s.paired || s.upgradeBackup != nil {
                Section {
                    if s.paired {
                        LabeledContent("Sync", value: s.text)
                        LabeledContent("Last confirmed by the tablet", value: SyncDiagnostics.when(s.confirmed))
                        LabeledContent("Changes waiting", value: (s.pending ?? 0).formatted())
                        LabeledContent("Last change received", value: SyncDiagnostics.when(s.received))
                        LabeledContent("Conflicts", value: (s.conflicts ?? 0).formatted())
                        LabeledContent("Tablet listening now", value: s.watching == true ? "Yes" : "No")
                    }
                    if let kept = s.upgradeBackup { LabeledContent("Copy kept before the last upgrade") { Text(kept).font(.caption.monospaced()).lineLimit(1).truncationMode(.middle).textSelection(.enabled) } }
                    HStack {
                        Button("Export Diagnostics\u{2026}") { SyncDiagnostics.export(s) }
                        Spacer()
                        if s.paired {
                            Button(s.paused == true ? "Resume Sync" : "Pause Sync") { run(s.paused == true ? "resume" : "pause", [:]) }.help(s.paused == true ? "Start syncing with the tablet again." : "Stop syncing with the tablet until you resume.")
                            Button("Sync Now") { run("nudge", [:]) }.disabled(s.watching != true || s.paused == true).help(s.paused == true ? "Sync is paused on this Mac." : s.watching == true ? "Ask the tablet to sync now." : "The tablet syncs when it next connects.")
                        }
                    }
                } header: { Text("Diagnostics") } footer: { Text("A change counts as synced only once the tablet confirms it holds it. Exported diagnostics hold counts, times and versions only, never note titles, text, addresses or keys.").font(.callout).foregroundStyle(.secondary) }
            }
        }.onAppear { address = s?.addresses.first ?? "" }
        .alert("Disconnect the tablet?", isPresented: $asks) { Button("Disconnect", role: .destructive) { run("revoke", [:]) }; Button("Cancel", role: .cancel) {} } message: { Text("Notes already on both devices stay there. You\u{2019}ll need a new invitation to connect again.") }
    }
    private func run(_ op: String, _ p: JSON) { Task { do { library.setSync(try await library.call(op, p)); problem = nil } catch { problem = error.localizedDescription } } }
}

/// What "Export Diagnostics" writes: counts, times and versions. Nothing that names a note, a place or a secret.
enum SyncDiagnostics {
    static func when(_ ms: Double?) -> String { SyncStatus.date(ms)?.formatted(date: .abbreviated, time: .shortened) ?? "Never" }
    static func report(_ s: SyncStatus, now: Date = Date(), bundle: Bundle = .main) -> Data {
        let iso = ISO8601DateFormatter()
        func time(_ ms: Double?) -> Any { SyncStatus.date(ms).map { iso.string(from: $0) } ?? NSNull() }
        let info = bundle.infoDictionary ?? [:]
        let fields: [String: Any] = [
            "generated": iso.string(from: now),
            "app": (info["CFBundleShortVersionString"] as? String ?? "unknown") + " (" + (info["CFBundleVersion"] as? String ?? "?") + ")",
            "macOS": ProcessInfo.processInfo.operatingSystemVersionString,
            "state": s.link.rawValue, "paired": s.paired, "listening": s.listening, "paused": s.paused ?? false, "tabletListening": s.watching ?? false,
            "changesWaiting": s.pending ?? 0, "conflicts": s.conflicts ?? 0,
            "lastConfirmed": time(s.confirmed), "lastReceived": time(s.received),
            "copyKeptBeforeUpgrade": s.upgradeBackup != nil,
        ]
        return (try? JSONSerialization.data(withJSONObject: fields, options: [.prettyPrinted, .sortedKeys])) ?? Data()
    }
    @MainActor static func export(_ s: SyncStatus) {
        let panel = NSSavePanel(); panel.nameFieldStringValue = "Folio Sync Diagnostics.json"; panel.allowedContentTypes = [.json]
        let data = report(s)
        panel.begin { response in
            guard response == .OK, let url = panel.url else { return }
            do { try data.write(to: url, options: .atomic) } catch { NSAlert(error: error).runModal() }
        }
    }
}

private struct BackupList: Decodable { let folder: String; let last: Double; let due: Bool; let items: [Item]
    struct Item: Decodable, Hashable { let name: String; let time: Double; let size: Double }
}
private struct Restored: Decodable { let records: Int; let folder: String }
private struct DataPane: View { let library: Library
    @State private var note: String?
    @State private var busy = false
    @State private var backups: BackupList?
    @State private var chosen = ""
    var body: some View { Form {
        Section { LabeledContent("Library") { Button("Show in Finder") { NSWorkspace.shared.activateFileViewerSelecting([library.profile]) } }
            LabeledContent("Notes", value: library.items.filter { !$0.deleted }.count.formatted())
            LabeledContent("Archive") { Button("Export Archive\u{2026}") { App.shared.front?.view.window?.makeKeyAndOrderFront(nil); App.shared.front?.exportArchive(nil) } }
        } footer: { Text("An archive holds every note, paper, drawing and link. It opens in Folio on your Mac and tablet.").font(.callout).foregroundStyle(.secondary) }
        Section {
            LabeledContent("Location") { HStack { Text(backups?.folder ?? "\u{2014}").lineLimit(1).truncationMode(.middle).textSelection(.enabled).help(backups?.folder ?? ""); Button("Show in Finder") { reveal() }.disabled(backups == nil) } }
            LabeledContent("Last backup", value: backups.map { SyncDiagnostics.when($0.last).replacingOccurrences(of: "Never", with: "None yet") } ?? "\u{2014}")
            LabeledContent("Back up") { Button("Back Up Now") { backUp() } }
            if let items = backups?.items, !items.isEmpty {
                Picker("Restore from", selection: $chosen) { ForEach(items, id: \.name) { Text(SyncDiagnostics.when($0.time)).tag($0.name) } }
                LabeledContent("Restore") { Button("Restore Copy\u{2026}") { restore() }.disabled(chosen.isEmpty) }
            }
        } header: { Text("Backups") } footer: { Text("Folio makes a dated copy of this library once a day and keeps the seven newest, beside the library folder. Restoring puts a copy in a new, empty folder you choose. This library is never changed. This library is never changed by a restore.").font(.callout).foregroundStyle(.secondary) }
        Section { LabeledContent("Search index") { Button("Rebuild") { run("reindex", "Search index rebuilt.") } }
            LabeledContent("Sample notes") { Button("Add Samples") { run("sample", "Samples added.") } }
            if busy { ProgressView().controlSize(.small) } else if let note { Text(note).foregroundStyle(.secondary) }
        }
    }.disabled(busy).task { await load() } }
    private func run(_ op: String, _ done: String) { busy = true; Task { do { if op == "sample" { await library.reload(try await library.call(op, timeout: 120)) } else { let _: Nothing = try await library.call(op, timeout: 600) }; note = done } catch { note = error.localizedDescription }; busy = false } }
    private func load() async { if let b: BackupList = try? await library.call("backups") { adopt(b) } }
    private func adopt(_ b: BackupList) { backups = b; if !b.items.contains(where: { $0.name == chosen }) { chosen = b.items.first?.name ?? "" } }
    private func backUp() { busy = true; Task { do { adopt(try await library.call("backup", timeout: 900)); note = "Backup written." } catch { note = error.localizedDescription }; busy = false } }
    private func reveal() {
        guard let b = backups else { return }
        let folder = URL(fileURLWithPath: b.folder, isDirectory: true)
        if FileManager.default.fileExists(atPath: folder.path) { NSWorkspace.shared.activateFileViewerSelecting([folder]) }
        else { note = "No backup has been written yet. The folder is made with the first one." }
    }
    private func restore() {
        let name = chosen
        let panel = NSOpenPanel(); panel.canChooseDirectories = true; panel.canChooseFiles = false; panel.canCreateDirectories = true; panel.allowsMultipleSelection = false
        panel.prompt = "Restore Here"; panel.message = "Choose a new, empty folder. The copy opens there as a separate library."
        panel.begin { response in
            guard response == .OK, let url = panel.url else { return }
            busy = true
            Task { do { let r: Restored = try await library.call("restoreBackup", ["name": .string(name), "into": .string(url.path)], timeout: 900)
                    note = "Restored into \u{201c}\(URL(fileURLWithPath: r.folder).lastPathComponent)\u{201d}. This library wasn\u{2019}t changed." }
                catch { note = error.localizedDescription }; busy = false }
        }
    }
}
