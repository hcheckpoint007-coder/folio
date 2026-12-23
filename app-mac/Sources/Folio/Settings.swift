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

/// The models a service offers. Opening Settings or choosing another service asks no one: a list comes only when the person asks for it.
@MainActor @Observable final class ModelLists {
    typealias Found = [(id: String, name: String)]
    private struct Models: Decodable { let models: [String] }
    private(set) var found: Found?
    private(set) var loading = false
    private(set) var problem: String?
    @ObservationIgnored private let ask: @MainActor (Provider) async throws -> Found
    /// A list that arrives after another service was chosen is dropped.
    @ObservationIgnored private var turn = 0
    init(ask: @escaping @MainActor (Provider) async throws -> Found) { self.ask = ask }
    func forget() { turn += 1; found = nil; loading = false; problem = nil }
    func load(_ p: Provider) async {
        turn += 1; let t = turn; loading = true; problem = nil
        do { let list = try await ask(p); if t == turn { found = list; loading = false } }
        catch { if t == turn { problem = error.localizedDescription; loading = false } }
    }
    static func fetch(_ p: Provider, _ library: Library) async throws -> Found {
        if p == .plan { return try await PlanAccount.models(library) }
        let m: Models = try await library.call(p == .ollama ? "models" : "routerModels", timeout: p == .ollama ? 8 : 25)
        return m.models.map { (id: $0, name: $0 == "openrouter/free" ? "Free models, picked automatically" : $0) }
    }
}

struct AssistantPane: View { let library: Library
    private let has: (Provider) -> Bool
    @State private var lists: ModelLists
    /// Tests stand in for the keychain and for the services.
    init(library: Library, has: @escaping (Provider) -> Bool = { KeyStore.has($0) }, ask: (@MainActor (Provider) async throws -> ModelLists.Found)? = nil) {
        let real: @MainActor (Provider) async throws -> ModelLists.Found = { try await ModelLists.fetch($0, library) }
        self.library = library; self.has = has; _lists = State(initialValue: ModelLists(ask: ask ?? real))
    }
    @State private var provider = Provider.starting
    @State private var model = ""
    @State private var key = ""
    @State private var saved = false
    @State private var problem: String?
    @State private var usage: [String] = []
    @State private var asksRemove = false
    private struct Usage: Decodable { let rows: [String] }
    @State private var strict = !OutsideAI.allowed
    @State private var neverSpend = Preferences.neverSpend
    var body: some View { Form {
        Section {
            Toggle("Never contact AI services", isOn: Binding(get: { strict }, set: { on in Task { if on { await OutsideAI.set(false, library); strict = true } else { strict = !(await OutsideAI.ask(library)) } } }))
            Toggle("Never spend additional money", isOn: Binding(get: { neverSpend }, set: { neverSpend = $0; Preferences.neverSpend = $0 }))
        } footer: { Text(strict ? "Folio makes no request to any AI service: no questions, no sign-in refreshes, no model lists. Looking in your own papers and a model on this Mac still work." : "Folio contacts the account you connect only when you press Send, Sign In, Sign Out or Load Models.").foregroundStyle(.secondary) }
        Section {
            Picker("Service", selection: $provider) { ForEach(Provider.allCases) { Text($0.name).tag($0) } }
            if provider.cloud {
                if provider == .plan { if saved { LabeledContent("Account") { HStack { Text("Using ChatGPT plan").foregroundStyle(.secondary); Link("Manage usage", destination: PlanAccount.manage); Button("Sign Out\u{2026}") { asksRemove = true } } } } else { PlanButton(library: library) { saved = KeyStore.has(.plan); Task { await loadModels() } } } }
                else if provider == .router { if saved { LabeledContent("Account") { HStack { Text("Connected").foregroundStyle(.secondary); Button("Disconnect\u{2026}") { asksRemove = true } } } } else { RouterButton(library: library) { saved = KeyStore.has(.router) } } }
                else if saved { LabeledContent("API key") { HStack { Text("Saved in your keychain").foregroundStyle(.secondary); Button("Remove\u{2026}") { asksRemove = true } } } }
                else { SecureField("API key", text: $key).onSubmit(save); HStack { if let page = provider.keyPage { Link("Get a key from \(provider.company)", destination: page) }; Spacer(); Button("Save Key", action: save).disabled(key.trimmingCharacters(in: .whitespaces).isEmpty) } }
                if provider == .plan { if saved { modelRows } }
                else if provider == .router { modelRows }
                else { TextField("Model", text: $model, prompt: Text("Model name")).onSubmit { provider.model = model } }
            } else if provider == .ollama {
                modelRows
            }
            if let problem { Text(problem).foregroundStyle(.folioDanger) }
        } footer: { Text(provider == .plan ? "Only the selection you choose to ask about is sent, to OpenAI. It counts toward your ChatGPT plan\u{2019}s limits. Plus and Pro plans can be used this way." : provider == .router ? "Only the selection you choose to ask about is sent. It goes to OpenRouter, which passes it to the model\u{2019}s maker. OpenRouter is a separate account with its own billing, never a Claude or Gemini subscription. Free models have a daily limit; others are charged to your OpenRouter account." : provider.cloud ? "Only the selection you choose to ask about is sent. A saved key isn\u{2019}t checked until you send a question. \(provider.company) bills your key." : provider == .ollama ? "Questions stay on this Mac." : "Shows sample answers so you can try the flow. Nothing is sent.").font(.callout).foregroundStyle(.secondary) }
        Section {
            LabeledContent("Usage on this Mac") { HStack { Text(summary).foregroundStyle(.secondary); if !usage.isEmpty { Button("Clear") { Task { let _: Nothing? = try? await library.call("usageClear"); usage = [] } } } } } }
    }
    .task(id: provider) { Preferences.store.set(provider.rawValue, forKey: "provider"); model = provider.model; key = ""; problem = nil; lists.forget(); saved = provider.cloud && has(provider)
        if let u: Usage = try? await library.call("usage") { usage = u.rows } }
    // Asking for a first answer can turn this on from elsewhere, and this window stays open behind it.
    .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification).receive(on: DispatchQueue.main)) { _ in if strict == OutsideAI.allowed { strict = !OutsideAI.allowed }; if neverSpend != Preferences.neverSpend { neverSpend = Preferences.neverSpend } }
    .onChange(of: model) { if !model.isEmpty { provider.model = model.trimmingCharacters(in: .whitespaces) } }
    .alert(provider == .plan ? "Sign out of ChatGPT in Folio?" : provider == .router ? "Disconnect the AI account?" : "Remove the \(provider.name) key?", isPresented: $asksRemove) { Button(provider == .plan ? "Sign Out" : "Remove", role: .destructive) { if provider == .plan { Task { await PlanAccount.signOut(library); saved = false; lists.forget(); model = "" } } else { KeyStore.remove(provider) }; saved = KeyStore.has(provider) }; Button("Cancel", role: .cancel) {} } message: { Text(provider == .plan ? "The sign-in is ended at OpenAI and deleted from this Mac\u{2019}s keychain. If Folio can\u{2019}t reach OpenAI, or isn\u{2019}t allowed to contact AI services, end it in ChatGPT under Settings." : provider == .router ? "The connection is deleted from this Mac\u{2019}s keychain. To end it at OpenRouter too, delete the key named Folio at openrouter.ai/settings/keys." : "It\u{2019}s deleted from this Mac\u{2019}s keychain. It stays valid until you revoke it with \(provider.company).") }
    }
    /// The model chosen before stays usable without a list.
    @ViewBuilder private var modelRows: some View {
        if let found = lists.found, !found.isEmpty { Picker("Model", selection: $model) { ForEach(offered(found), id: \.id) { Text($0.name).tag($0.id) } } }
        else if provider == .router { TextField("Model", text: $model, prompt: Text("Model name")).onSubmit { provider.model = model } }
        else if !model.isEmpty { LabeledContent("Model") { Text(model).foregroundStyle(.secondary) } }
        HStack { Button("Load Models") { Task { await loadModels() } }.disabled(lists.loading); if lists.loading { ProgressView().controlSize(.small) } }
        if provider == .ollama { if lists.problem != nil || lists.found?.isEmpty == true { Text("Ollama isn\u{2019}t running on this Mac, or has no models installed.").foregroundStyle(.secondary) } }
        else if let why = lists.problem { Text(why).foregroundStyle(.folioDanger) }
    }
    private func offered(_ found: ModelLists.Found) -> ModelLists.Found { model.isEmpty || found.contains(where: { $0.id == model }) ? found : [(id: model, name: model)] + found }
    private func loadModels() async {
        let p = provider
        if p.cloud { let yes = await OutsideAI.ask(library); strict = !yes; guard yes else { return } }
        await lists.load(p)
        guard p == provider, p != .router, let found = lists.found, let first = found.first else { return }
        if !found.contains(where: { $0.id == model }) { model = first.id }
    }
    private var summary: String { let n = usage.reduce(into: (0, 0)) { t, r in let c = r.split(separator: "\t", omittingEmptySubsequences: false); if c.count >= 5 { t.0 += Int(c[3]) ?? 0; t.1 += Int(c[4]) ?? 0 } }; return usage.isEmpty ? "None" : "\(usage.count) answer\(usage.count == 1 ? "" : "s"), \(n.0.formatted()) tokens in, \(n.1.formatted()) out" }
    private func save() { let k = key.trimmingCharacters(in: .whitespacesAndNewlines); guard !k.isEmpty else { return }; do { try KeyStore.save(k, for: provider); key = ""; saved = true; problem = nil } catch { problem = error.localizedDescription; return }
        // A saved key is not permission to use it. Saying no keeps the key and contacts no one.
        Task { strict = !(await OutsideAI.ask(library)) } }
}

private struct TabletPane: View { let library: Library
    @State private var problem: String?
    @State private var asks = false
    @State private var renaming: SyncStatus.Device?
    @State private var newName = ""
    @State private var revoking: SyncStatus.Device?
    @State private var address = ""
    var body: some View { let s = library.sync
        Form {
            Section { LabeledContent("Status", value: s?.status ?? "Unavailable")
                if let why = s?.problem { Label(why, systemImage: "exclamationmark.triangle").foregroundStyle(.folioDanger) }
                if let i = s?.invitation { LabeledContent("Invitation") { HStack { Text(i).font(.caption.monospaced()).lineLimit(2).truncationMode(.middle).textSelection(.enabled); Button("Copy") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(i, forType: .string); for kind in ["org.nspasteboard.ConcealedType", "org.nspasteboard.TransientType"] { NSPasteboard.general.setString("", forType: NSPasteboard.PasteboardType(kind)) } } } }; if let f = s?.fingerprint { LabeledContent("Check on the tablet") { Text(f).font(.caption.monospaced()).lineLimit(2).textSelection(.enabled) } } }
                if let a = s?.addresses, a.count > 1 { Picker("Network address", selection: $address) { ForEach(a, id: \.self) { Text($0).tag($0) } } }
                HStack { Spacer(); if s?.paired ?? false { Button((s?.devices?.count ?? 1) > 1 ? "Disconnect All\u{2026}" : "Disconnect\u{2026}") { asks = true } }; Button("New Invitation") { run("invite", ["address": .string(address.isEmpty ? s?.addresses.first ?? "" : address)]) }.disabled(s?.addresses.isEmpty ?? true) }
                if let problem { Text(problem).foregroundStyle(.folioDanger) }
            } footer: { Text("Your Mac and tablet talk directly on your own network. An invitation works once and ends after five minutes. Notes marked \u{201c}Keep on this Mac\u{201d} never sync.").font(.callout).foregroundStyle(.secondary) }
            if let devices = s?.devices, !devices.isEmpty {
                Section {
                    ForEach(devices) { d in
                        LabeledContent {
                            HStack(spacing: 12) {
                                Button("Rename\u{2026}") { newName = d.name; renaming = d }
                                Button("Revoke\u{2026}") { revoking = d }
                            }
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(d.name)
                                Text(d.pending > 0 ? "\(d.pending) waiting \u{00b7} last confirmed \(SyncDiagnostics.when(d.confirmed))" : "Last confirmed \(SyncDiagnostics.when(d.confirmed))")
                                    .font(.callout).foregroundStyle(.secondary)
                            }
                        }.accessibilityElement(children: .contain)
                    }
                } header: { Text("Paired devices") } footer: { Text("Each device has its own key and its own record of what it has received. Revoking one leaves the others paired.").font(.callout).foregroundStyle(.secondary) }
            }
            if let s, s.state != nil, s.paired || s.upgradeBackup != nil {
                Section {
                    if s.paired {
                        LabeledContent("Sync", value: s.text)
                        LabeledContent((s.devices?.count ?? 1) > 1 ? "Last confirmed by every device" : "Last confirmed by the tablet", value: SyncDiagnostics.when(s.confirmed))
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
        .alert("Rename this device?", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Name", text: $newName)
            Button("Rename") { if let d = renaming { run("renameDevice", ["id": .string(d.id), "name": .string(newName)]) }; renaming = nil }
            Button("Cancel", role: .cancel) { renaming = nil }
        } message: { Text("The name is only a label on this Mac.") }
        .alert("Revoke \(revoking?.name ?? "this device")?", isPresented: Binding(get: { revoking != nil }, set: { if !$0 { revoking = nil } })) {
            Button("Revoke", role: .destructive) { if let d = revoking { run("revokeDevice", ["id": .string(d.id)]) }; revoking = nil }
            Button("Cancel", role: .cancel) { revoking = nil }
        } message: { Text("It can no longer connect to this Mac. Its notes stay on it. Other paired devices are not affected.") }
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

private struct BackupList: Decodable { let folder: String; let last: Double; let due: Bool; let items: [Item]; var missing: [String]? = nil; var damaged: [String]? = nil; var trouble: String? = nil; var verified: String? = nil; var place: Place? = nil
    struct Place: Decodable { let folder: String; let last: Double; let error: String }
    struct Item: Decodable, Hashable { let name: String; let time: Double; let size: Double }
}
/// What the first copy into a chosen folder would do, in plain words.
struct PlacePlan: Decodable {
    let bytes: Double, files: Int, keeps: Int, removes: [String], documents: Int, free: Double
    let `private`: Int
    var preview: String {
        func size(_ b: Double) -> String { ByteCountFormatter.string(fromByteCount: Int64(b), countStyle: .file) }
        var s = "The whole library with its history: \(documents) document\(documents == 1 ? "" : "s"), \(size(bytes)) to copy now. After that, each daily backup is copied too, and the newest \(keeps) are kept."
        if `private` > 0 { s += " This includes \(`private`) private document\(`private` == 1 ? "" : "s"), and the files are not encrypted: anyone who can open that folder can read them." }
        else { s += " The files are not encrypted: anyone who can open that folder can read them." }
        if !removes.isEmpty { s += " \(removes.count) older cop\(removes.count == 1 ? "y" : "ies") Folio made there would be removed." }
        if free < bytes { s += " There may not be enough space: \(size(free)) is free." }
        return s
    }
}
private struct Restored: Decodable { let records: Int; let folder: String; let left: [String]?; let damaged: [String]? }
private struct DataPane: View { let library: Library
    @State private var note: String?
    @State private var busy = false
    @State private var backups: BackupList?
    @State private var readScans = ScanReader.enabled
    @State private var readInk = InkReader.enabled
    @ObservedObject private var recognition = RecognitionHealth.shared
    @State private var checking = false
    @State private var checkNote = ""
    private struct Checked: Decodable { let ok: Bool; let summary: String }
    private func checkCopy() {
        checking = true; checkNote = "Checking\u{2026}"
        Task { do { let r: Checked = try await library.call("checkBackup", ["name": .string(chosen)], timeout: 900)
                    checkNote = (r.ok ? "Whole. " : "Not whole. ") + r.summary; await load() }
               catch { checkNote = (error as? HelperError)?.message ?? "The check did not finish." }
               checking = false }
    }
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
            if let trouble = backups?.trouble, !trouble.isEmpty { Label("The last daily backup could not be made. \(trouble)", systemImage: "exclamationmark.triangle").foregroundStyle(.secondary).font(.callout) }
            if let damaged = backups?.damaged, !damaged.isEmpty {
                Label("Partly damaged in this library, so the newest backup lacks some of it: \(damaged.joined(separator: ", ")). The last backup made before that is kept.", systemImage: "exclamationmark.triangle").foregroundStyle(.secondary).font(.callout)
            }
            if let place = backups?.place {
                LabeledContent("Also copied to") { HStack { Text(place.folder).lineLimit(1).truncationMode(.middle).textSelection(.enabled).help(place.folder); Button("Stop Copying") { stopCopying() } } }
                if place.error.isEmpty { Text("Last copied there: \(SyncDiagnostics.when(place.last)).").font(.caption).foregroundStyle(.secondary) }
                else { Label("Not copied: \(place.error). Folio tries again every hour.", systemImage: "exclamationmark.triangle").font(.callout).foregroundStyle(.secondary) }
            // In the sandbox the library process could not reach that folder again after a restart.
            } else if !Boxed.on { LabeledContent("Second copy") { Button("Copy to a Folder\u{2026}") { choosePlace() }.disabled(busy)
                .help("Also copies each backup to a folder you choose, such as an external drive. You see what would be copied first.") } }
            if let missing = backups?.missing, !missing.isEmpty {
                Label("Left out because the PDF file is missing: \(missing.joined(separator: ", ")). Import the PDF again to include it.", systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.secondary).font(.callout)
            }
            if let items = backups?.items, !items.isEmpty {
                Picker("Restore from", selection: $chosen) { ForEach(items, id: \.name) { Text(SyncDiagnostics.when($0.time)).tag($0.name) } }
                LabeledContent("Check") { Button("Check This Copy") { checkCopy() }.disabled(chosen.isEmpty || checking)
                    .help("Restores the copy into a temporary folder, compares it with this library and deletes the temporary folder. The library is not changed.") }
                if !checkNote.isEmpty { Text(checkNote).font(.callout).foregroundStyle(.secondary).textSelection(.enabled) }
                if let v = backups?.verified { Text("Last copy checked and found whole: \(items.first { $0.name == v }.map { SyncDiagnostics.when($0.time) } ?? v). Daily rotation keeps it.").font(.caption).foregroundStyle(.secondary) }
                if !Boxed.on { LabeledContent("Restore") { Button("Restore Copy\u{2026}") { restore() }.disabled(chosen.isEmpty) } }
            }
        } header: { Text("Backups") } footer: { Text("Folio makes a dated copy of this library once a day and keeps the seven newest, beside the library folder. Restoring puts a copy in a new, empty folder you choose. A restore never changes this library.").font(.callout).foregroundStyle(.secondary) }
        Section {
            Toggle("Read scanned pages on this Mac", isOn: Binding(get: { ScanReader.enabled }, set: { ScanReader.enabled = $0; readScans = $0 }))
                .help("Pages with no text of their own are read with on-device text recognition, one at a time. Readings stay on this Mac: they are not synced, backed up or written into the PDF.")
            if readScans { LabeledContent("Scanned page readings") { Button("Forget Readings") { run("readingsClear", "Readings forgotten. Pages are read again while this is on.") } } }
            Toggle("Read handwriting on this Mac", isOn: Binding(get: { InkReader.enabled }, set: { InkReader.enabled = $0; readInk = $0 }))
                .help("Handwriting nobody has transcribed is read with on-device text recognition, a few lines at a time, so search can find it. Readings stay on this Mac and can be wrong. Apple\u{2019}s recognizer does not read Telugu.")
            if readInk { LabeledContent("Handwriting readings") { Button("Forget Readings") { run("inkClear", "Readings forgotten. Handwriting is read again while this is on.") } } }
            if readScans || readInk, let message = recognition.message {
                Label(message, systemImage: "exclamationmark.triangle").font(.callout).foregroundStyle(.secondary)
            }
        }
        Section { LabeledContent("Search index") { Button("Rebuild") { run("reindex", "Search index rebuilt.") } }
            LabeledContent("Sample notes") { Button("Add Samples") { run("sample", "Samples added.") } }
            LabeledContent("Demo study") { Button("Add Demo Study") { run("demo", "Demo study added in Cognitive Science, AI Research and Writing.") }.help("Adds invented notes, a paper and a draft for trying Folio. Your own notes are not changed.") }
            LabeledContent("Memory study") { Button("Add Memory Study") { run("study", "Memory study added. Open \u{201c}What lasts\u{201d} and choose Go \u{203a} Show Evidence.") }
                Button("Deliver Its Correction") { run("studyCorrection", "A corrected paper arrived in Memory study.") } }.help("Two invented papers, handwritten notes and a draft for trying how evidence is linked and corrected. Your own notes are not changed.")
            LabeledContent("School record") { Button("Add School Record") { run("school", "School record added. Open \u{201c}Letter to parents\u{201d} and choose Go \u{203a} Show Evidence.") }
                Button("Deliver Matched Results") { run("schoolMatched", "The matched results arrived in School record.") } }.help("Invented totals from two tests, a handwritten claim and a letter, for trying what two totals can and cannot show.")
            LabeledContent("Seed for the winter") { Button("Add It") { run("season", "Added. Open \u{201c}Seed for the winter\u{201d} and choose Go \u{203a} Show Evidence.") } }.help("Handwriting that works itself out, with one value from a paper.")
            LabeledContent("A postponed report") { Button("Add It") { run("report", "Added. Open \u{201c}Why the report was late\u{201d} and choose Go \u{203a} Show Evidence.") } }.help("Two invented passages and a draft that gives a reason neither of them records.")
            if busy { ProgressView().controlSize(.small) } else if let note { Text(note).foregroundStyle(.secondary) }
        }
    }.disabled(busy).task { await load() } }
    private func run(_ op: String, _ done: String) { busy = true; Task { do { if ["sample", "demo", "study", "studyCorrection", "school", "schoolMatched", "report", "season"].contains(op) { await library.reload(try await library.call(op, timeout: 120)) } else { let _: Nothing = try await library.call(op, timeout: 600) }; note = done } catch { note = error.localizedDescription }; busy = false } }
    private func load() async { if let b: BackupList = try? await library.call("backups") { adopt(b) } }
    private func adopt(_ b: BackupList) { backups = b; if !b.items.contains(where: { $0.name == chosen }) { chosen = b.items.first?.name ?? "" } }
    private func backUp() { busy = true; Task { do { adopt(try await library.call("backup", timeout: 900)); note = "Backup written." } catch { note = error.localizedDescription }; busy = false } }
    private func stopCopying() { Task { do { adopt(try await library.call("backupPlaceOff")); note = "Copying stopped. The copies already there were kept." } catch { note = error.localizedDescription } } }
    private func choosePlace() {
        let panel = NSOpenPanel(); panel.canChooseFiles = false; panel.canChooseDirectories = true; panel.canCreateDirectories = true
        panel.prompt = "Choose"; panel.message = "Choose where Folio also keeps its backups. It makes a folder of its own there."
        guard panel.runModal() == .OK, let into = panel.url else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let p: PlacePlan = try await library.call("backupPlacePlan", ["into": .string(into.path)], timeout: 900)
                let alert = NSAlert(); alert.messageText = "Copy backups to \u{201c}\(into.lastPathComponent)\u{201d}?"; alert.informativeText = p.preview
                alert.addButton(withTitle: "Copy Backups Here"); alert.addButton(withTitle: "Cancel")
                guard alert.runModal() == .alertFirstButtonReturn else { return }
                adopt(try await library.call("backupPlaceSet", ["into": .string(into.path)], timeout: 3600))
                note = backups?.place.map { $0.error.isEmpty ? "Copied and checked." : "Not copied: \($0.error)." }
            } catch { note = error.localizedDescription }
        }
    }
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
                    let left = r.left ?? []
                    note = "Restored into \u{201c}\(URL(fileURLWithPath: r.folder).lastPathComponent)\u{201d}. This library wasn\u{2019}t changed."
                        + (left.isEmpty ? "" : " \(left.count == 1 ? "One paper was" : "\(left.count) papers were") left out because the PDF is damaged or missing in this backup: \(left.joined(separator: "; ")).")
                        + ((r.damaged ?? []).isEmpty ? "" : " Something was already damaged when this backup was made, in: \((r.damaged ?? []).joined(separator: "; ")). An earlier backup may have it whole.") }
                catch { note = error.localizedDescription }; busy = false }
        }
    }
}
