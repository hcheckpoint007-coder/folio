import SwiftUI
import UniformTypeIdentifiers

/// Everything that leaves, before it does. Quoted words go only when that is ticked.
struct ReasoningSheet: View {
    let model: AssistantModel; let done: () -> Void
    private struct Leaves: Decodable { let leaves: [String] }
    @State private var quotes = false
    @State private var leaves: [String] = []
    @State private var trouble: String?
    private func request(_ path: String? = nil) -> JSON { var p: [String: JSON] = ["answer": .string(model.doc?.id ?? ""), "sections": JSON(model.picked), "quotes": .string("\(quotes)")]; if let path { p["path"] = .string(path) }; return .object(p) }
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Save a File Others Can Check").font(.headline)
            Text("An explanation to read, and every number that goes into it. Nobody needs Folio to open it or to work it out again.").foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            if let trouble { Label(trouble, systemImage: "exclamationmark.triangle").foregroundStyle(.folioDanger).fixedSize(horizontal: false, vertical: true) } else {
                Text("This is everything that leaves:").font(.callout).foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: 4) { ForEach(leaves, id: \.self) { Text("\u{2022} \($0)").fixedSize(horizontal: false, vertical: true) } }
                if model.doc?.sources.contains(where: { !$0.own }) == true { Toggle("Include the quoted words of the sources", isOn: $quotes) }
            }
            HStack { Spacer(); Button("Cancel", action: done).keyboardShortcut(.cancelAction); Button("Save\u{2026}") { let m = model; done(); m.export(quotes: quotes) }.keyboardShortcut(.defaultAction).disabled(trouble != nil || leaves.isEmpty) }
        }.padding(20).frame(width: 420)
            .task(id: quotes) { do { let x: Leaves = try await model.library.call("reasoning", request(), timeout: 30); leaves = x.leaves } catch { trouble = (error as? HelperError)?.message ?? error.localizedDescription } }
    }
}
extension AssistantModel {
    /// The finding, the passages it names and where it was asked, beside each other. The board only points at them.
    func onBoard() { guard let d = doc, let s = session, let w = workspace else { return }; let ids = picked, library = library
        struct Items: Decodable { struct Item: Decodable { let link, name: String }; let items: [Item] }
        func put(_ board: String?) { Task { do { var p: [String: JSON] = ["id": .string(s.id), "answer": .string(d.id), "sections": JSON(ids)]; if let board { p["board"] = .string(board) }; let n: NoteDocument = try await library.call("boardGather", .object(p), timeout: 30); library.adopt(n); change("kept", "", ["sections": JSON(ids), "doc": .string(n.id)]); w.openBeside(id: n.id, at: nil) } catch { w.present(error) } } }
        Task { let x: Items? = try? await library.call("boards", ["id": .string(s.id)], timeout: 10); guard let items = x?.items, !items.isEmpty else { put(nil); return }; let m = NSMenu(); m.addItem(ActionItem("A New Board") { put(nil) }); m.addItem(.separator()); for i in items { m.addItem(ActionItem(i.name) { put(i.link) }) }; if let v = w.view.window?.contentView { m.popUp(positioning: nil, at: v.convert(v.window!.mouseLocationOutsideOfEventStream, from: nil), in: v) } } }
    func export(quotes: Bool) { guard let d = doc, let w = workspace else { return }; let ids = picked, library = library
        w.save("\(d.title.prefix(40)) \u{2013} reasoning", .zip) { url in struct Leaves: Decodable { let leaves: [String] }; let _: Leaves = try await library.call("reasoning", .object(["answer": .string(d.id), "sections": JSON(ids), "quotes": .string("\(quotes)"), "path": .string(url.path)]), timeout: 60) } }
}

/// Two wordings change by change. Each can be taken or left, and the draft changes once, in one step.
struct RewordSheet: View {
    let model: AssistantModel; let done: () -> Void
    private struct Change: Decodable { let old, new: String; let take: Bool; let loses: [String] }
    private struct Compared: Decodable { let changes: [Change]; let result: String }
    @State private var text = ""
    @State private var by: String?
    @State private var compared: Compared?
    @State private var takes: Set<Int>?
    @State private var cost: AssistantModel.Sends?
    @State private var priced = ""
    @State private var busy = false
    @State private var trouble: String?
    /// The request on its way. It ends with the sheet.
    @State private var asking: Task<Void, Never>?
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Say It More Exactly").font(.headline)
            Text(model.selection).font(.system(.body, design: .serif)).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
            Text(by.map { "New wording \u{00b7} suggested by \($0)" } ?? "New wording").font(.caption).foregroundStyle(.secondary)
            TextEditor(text: $text).font(.body).frame(minHeight: 80, maxHeight: 140).padding(4).background(Color(nsColor: .textBackgroundColor), in: RoundedRectangle(cornerRadius: 6)).accessibilityLabel("New wording")
            if let c = compared, !c.changes.isEmpty {
                ScrollView { VStack(alignment: .leading, spacing: 6) { ForEach(Array(c.changes.enumerated()), id: \.offset) { i, x in
                    Toggle(isOn: Binding(get: { x.take }, set: { on in var t = Set(c.changes.indices.filter { c.changes[$0].take }); if on { t.insert(i) } else { t.remove(i) }; takes = t })) { VStack(alignment: .leading, spacing: 2) { Text(words(x)); if !x.loses.isEmpty { Text("This would lose \(x.loses.map { String($0.prefix(40)) }.joined(separator: ", "))").font(.caption).foregroundStyle(.folioDanger) } } } } }.frame(maxWidth: .infinity, alignment: .leading) }.frame(maxHeight: 170)
                Text("It will read").font(.caption).foregroundStyle(.secondary); Text(c.result).font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true)
            } else if by != nil, !busy { Text("Nothing has to change, it says.") }
            if let trouble { Label(trouble, systemImage: "exclamationmark.triangle").font(.callout).foregroundStyle(.folioDanger).fixedSize(horizontal: false, vertical: true) }
            if let cost, !cost.private { HStack { Button("Suggest Fewer Claims \u{00b7} \(cost.cost)") { suggest() }.disabled(busy || !cost.known || model.blocked || model.needsSetup); if busy { ProgressView().controlSize(.small) }; Text("Sends these words to \(cost.to).").font(.caption).foregroundStyle(.secondary) } }
            HStack { Spacer(); Button("Cancel") { asking?.cancel(); done() }.keyboardShortcut(.cancelAction); let n = compared?.changes.filter(\.take).count ?? 0
                Button(n == 1 ? "Apply 1 Change" : "Apply \(n) Changes") { if let r = compared?.result, model.reworded(r) { done() } else { trouble = "Those words changed since. Select them again." } }.keyboardShortcut(.defaultAction).disabled(n == 0 || busy) }
        }.padding(20).frame(width: 520).onAppear { text = model.selection; price() }.onDisappear { asking?.cancel() }
            .task(id: "\(text)|\(takes?.sorted().description ?? "")") { try? await Task.sleep(for: .milliseconds(150)); guard !Task.isCancelled else { return }; var p: [String: JSON] = ["old": .string(model.selection), "new": .string(text)]; if let takes { p["takes"] = JSON(takes.sorted().map(String.init)) }; compared = try? await model.library.call("reword", .object(p), timeout: 10) }
            .onChange(of: text) { takes = nil }
            .onChange(of: model.provider) { price() }
            .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification)) { _ in price() }
    }
    private func words(_ c: Change) -> String { let a = c.old.trimmingCharacters(in: .whitespaces), b = c.new.trimmingCharacters(in: .whitespaces); return a.isEmpty ? "Add \u{201c}\(b)\u{201d}" : b.isEmpty ? "Leave out \u{201c}\(a)\u{201d}" : "\u{201c}\(a)\u{201d} becomes \u{201c}\(b)\u{201d}" }
    /// What the button sends and costs, asked again when Settings names another service or model while this is open.
    private func price() {
        let c = model.choice; guard c != priced else { return }
        priced = c; cost = nil; guard let p = model.revision() else { return }
        Task { let x: AssistantModel.Sends? = try? await model.library.call("sends", .object(p), timeout: 10); if priced == c { cost = x } }
    }
    private func suggest() { busy = true; trouble = nil; asking = Task { do { let x = try await model.revised(priced: priced); text = x.text; by = x.route } catch { trouble = (error as? HelperError)?.message ?? error.localizedDescription }; busy = false } }
}

/// Writing down what is expected before a result is opened. The result stays closed in what Folio finds until then.
struct ExpectSheet: View {
    let model: AssistantModel; let done: () -> Void
    private struct Item: Decodable, Hashable { let link, name: String }
    private struct Items: Decodable { let items: [Item] }
    @State private var words = ""; @State private var about = ""; @State private var mind = ""; @State private var items: [Item] = []; @State private var held: Set<String> = []; @State private var rests: Set<String> = []; @State private var trouble: String?; @State private var busy = false
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("What I Expect").font(.headline)
            Text("Write it before you open the result. It\u{2019}s kept word for word, with today\u{2019}s date.").foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            Form { TextField("I expect", text: $words, prompt: Text("the gap to be at least 5 percentage points"), axis: .vertical).lineLimit(2...4); TextField("About whom, what and when", text: $about); TextField("What would change my mind", text: $mind) }
            Text("The result to keep closed").font(.callout)
            if items.isEmpty { Text("There\u{2019}s no paper with a passage here yet.").foregroundStyle(.secondary) } else { picker($held) ; DisclosureGroup("What It Rests On") { picker($rests) }.font(.callout) }
            Text("Until you open it from this note, its words are left out of answers, searches, comparisons and suggestions. You can still open the paper yourself.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            if let trouble { Label(trouble, systemImage: "exclamationmark.triangle").font(.callout).foregroundStyle(.folioDanger) }
            HStack { Spacer(); Button("Cancel", action: done).keyboardShortcut(.cancelAction); Button("Keep This") { keep() }.keyboardShortcut(.defaultAction).disabled(busy || held.isEmpty || words.trimmingCharacters(in: .whitespaces).isEmpty) }
        }.padding(20).frame(width: 480).onAppear { words = model.selection }
            .task { guard let s = model.session else { return }; let x: Items? = try? await model.library.call("holdable", ["id": .string(s.id)], timeout: 20); items = x?.items ?? [] }
    }
    private func picker(_ set: Binding<Set<String>>) -> some View { ScrollView { VStack(alignment: .leading, spacing: 4) { ForEach(items, id: \.link) { i in Toggle(i.name, isOn: Binding(get: { set.wrappedValue.contains(i.link) }, set: { if $0 { set.wrappedValue.insert(i.link) } else { set.wrappedValue.remove(i.link) } })) } }.frame(maxWidth: .infinity, alignment: .leading).padding(8) }.frame(height: 110).background(.quaternary.opacity(0.4), in: RoundedRectangle(cornerRadius: 6)) }
    private func keep() { guard let s = model.session else { return }; busy = true
        Task { do { let n: NoteDocument = try await model.library.call("expect", .object(["id": .string(s.id), "words": .string(words), "about": .string(about), "mind": .string(mind), "held": JSON(Array(held)), "rests": JSON(Array(rests.subtracting(held)))]), timeout: 30); model.library.adopt(n); done(); model.workspace?.open(n.id) } catch { trouble = (error as? HelperError)?.message ?? error.localizedDescription }; busy = false } }
}

/// In a note that holds an expectation: what was expected, and once it is open, the result beside it.
struct ExpectationCard: View {
    let model: AssistantModel
    struct State_: Decodable, Equatable { struct Place: Decodable, Equatable { let link, name: String }; struct Fix: Decodable, Equatable { let day, text: String }
        let none: Bool; let text, words, about, mind, written, had, opened, why, result, verdict: String?; let changed: Bool?; let places: [Place]?; let corrections: [Fix]? }
    @State private var now: State_?
    @State private var because = ""
    @State private var fix: String?
    private var live: String { model.workspace?.area.textEditor?.liveText ?? model.session?.document.text ?? "" }
    var body: some View {
        Group { if let x = now, !x.none { VStack(alignment: .leading, spacing: 8) {
            Text("You expected, on \(x.written ?? "")").font(.caption).foregroundStyle(.secondary); Text(x.words ?? "").font(.system(.title3, design: .serif)).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
            if let h = x.had { Text("The result had been in this library since \(h), so you may have read it before.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            if let m = x.mind, !m.isEmpty { Text("What would change your mind: \(m)").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            ForEach(x.corrections ?? [], id: \.text) { Text("Corrected on \($0.day): \($0.text)").font(.callout).fixedSize(horizontal: false, vertical: true) }
            if x.opened == nil { Text("Closed: \((x.places ?? []).map(\.name).joined(separator: ", "))").font(.callout); Button("Open the Result") { act(["do": "open"]) }.buttonStyle(.borderedProminent) } else {
                Divider(); Text("The result, opened on \(x.opened ?? "")").font(.caption).foregroundStyle(.secondary); if let r = x.result, !r.isEmpty { Text("\u{201c}\(r)\u{201d}").font(.system(.title3, design: .serif)).textSelection(.enabled).fixedSize(horizontal: false, vertical: true) }
                ForEach(x.places ?? [], id: \.link) { p in Button(p.name) { model.workspace?.follow(p.link, beside: true) }.buttonStyle(.link).font(.caption) }
                Text(x.verdict ?? "").font(.callout.weight(.medium)).fixedSize(horizontal: false, vertical: true)
                Text(x.changed == nil ? "Did it change your mind?" : x.changed == true ? "You said it changed your mind\(x.why?.isEmpty == false ? ", because \(x.why!)" : "")." : "You said it did not change your mind\(x.why?.isEmpty == false ? ", because \(x.why!)" : "").").font(.callout).fixedSize(horizontal: false, vertical: true)
                TextField("Because\u{2026} (if you want to say)", text: $because).textFieldStyle(.roundedBorder); HStack { Button("Yes, It Did") { act(["do": "mind", "yes": "true", "why": .string(because)]) }; Button("No") { act(["do": "mind", "yes": "false", "why": .string(because)]) } } }
            if let f = fix { TextField("What is corrected, and why", text: Binding(get: { f }, set: { fix = $0 }), axis: .vertical).textFieldStyle(.roundedBorder); HStack { Button("Add the Correction") { act(["do": "correct", "why": .string(f)]); fix = nil }.disabled(f.trimmingCharacters(in: .whitespaces).isEmpty); Button("Cancel") { fix = nil } } } else { Button("Correct What I Expected") { fix = "" }.buttonStyle(.link) }
            Text("This is a note to yourself. It is not a registration and does not prove when something was known.").font(.caption2).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }.padding(12).frame(maxWidth: .infinity, alignment: .leading).background(.quaternary.opacity(0.4), in: RoundedRectangle(cornerRadius: 10)) } }
            .task(id: live) { try? await Task.sleep(for: .milliseconds(250)); guard !Task.isCancelled, let s = model.session else { return }; now = try? await model.library.call("expected", ["id": .string(s.id), "text": .string(live)], timeout: 10) }
    }
    /// The new words go into the editor as one step, so Undo takes them back like any other.
    private func act(_ what: [String: JSON]) { guard let s = model.session else { return }; let before = live; Task { do { let x: State_ = try await model.library.call("expected", .object(what.merging(["id": .string(s.id), "text": .string(before)]) { $1 }), timeout: 10)
        guard let e = model.workspace?.area.textEditor, e.liveText == before, let t = x.text else { return }; e.text.breakUndoCoalescing(); e.text.replace(NSRange(location: 0, length: (before as NSString).length), with: t, select: NSRange(location: (t as NSString).length, length: 0)); e.text.undoManager?.setActionName("What I Expected"); now = x; because = "" } catch { model.workspace?.present(error) } } }
}
