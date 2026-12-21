import SwiftUI

/// Practice on the numbers of an answer, then on new ones. Small hints come first, and what was shown without help is told apart from the rest.
struct PracticeSheet: View {
    let model: AssistantModel; let done: () -> Void
    struct Task_: Decodable, Equatable { let skill, title, from, ask, worked: String; let n: [Int]; let hints: [String] }
    struct Memory: Decodable, Equatable { let place, quote: String }
    private struct Start: Decodable { let tasks: [Task_]; let memory: [Memory] }
    private struct Says: Decodable { let says: [String]; let right: Bool?; let slip: String? }
    private struct Record: Decodable { struct One: Decodable { let what, says: String }; let project: String; let note: String?; let standing: [One] }
    @State private var tasks: [Task_] = []; @State private var memory: [Memory] = []; @State private var task: Task_?; @State private var recall: Memory?
    @State private var typed = ""; @State private var steps = ""; @State private var hints = 0; @State private var help = "NONE"; @State private var says: [String] = []; @State private var right: Bool?; @State private var open = false; @State private var record: Record?; @State private var slipped: String?
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack { Text("Practise").font(.headline); Spacer(); if tasks.count + memory.count > 1 { Menu(recall.map { "From Memory: \($0.place)" } ?? task?.title ?? "") { ForEach(tasks, id: \.skill) { t in Button(t.title) { pick(t) } }; Divider(); ForEach(memory, id: \.place) { m in Button("From Memory: \(m.place)") { pick(m) } } }.fixedSize() } }
            if let m = recall { remember(m) } else if let t = task { ask(t) } else { Text("There is nothing to work out in this answer yet.").foregroundStyle(.secondary) }
            Divider(); kept
            HStack { Spacer(); Button("Done", action: done).keyboardShortcut(.cancelAction) }
        }.padding(20).frame(width: 480)
            .task { if let x: Start = try? await model.library.call("exercises", ["answer": .string(model.doc?.id ?? "")], timeout: 15) { tasks = x.tasks; memory = x.memory; task = x.tasks.first; if task == nil { recall = x.memory.first } }; record = await ask(nil) }
    }
    private func pick(_ t: Task_) { task = t; recall = nil; clear() }
    private func pick(_ m: Memory) { recall = m; task = nil; clear() }
    private func clear() { typed = ""; steps = ""; hints = 0; help = "NONE"; says = []; right = nil; open = false; slipped = nil }
    @ViewBuilder private func ask(_ t: Task_) -> some View {
        Text(t.ask).font(.system(.title3, design: .serif)).fixedSize(horizontal: false, vertical: true).textSelection(.enabled); Text(t.from.isEmpty ? "New numbers" : "From \u{201c}\(t.from)\u{201d}").font(.caption).foregroundStyle(.secondary)
        HStack { TextField("Your answer", text: $typed).textFieldStyle(.roundedBorder).frame(width: 160).onSubmit { check(t) }; Button("Check") { check(t) }.keyboardShortcut(.defaultAction).disabled(right == true) }
        ForEach(says, id: \.self) { Text($0).foregroundStyle(right == false ? AnyShapeStyle(.folioDanger) : AnyShapeStyle(.primary)).fixedSize(horizontal: false, vertical: true) }
        if right != true { ForEach(t.hints.prefix(hints), id: \.self) { Text($0).font(.callout) }; Button(hints == 0 ? "A Small Hint" : hints < t.hints.count ? "Another Hint" : "Show How It Is Worked Out") { if hints < t.hints.count { hints += 1; if help == "NONE" { help = "HINT" } } else { help = "SHOWN"; says = [t.worked]; right = nil } }.buttonStyle(.link)
            DisclosureGroup("Work It Out Here") { TextEditor(text: $steps).font(.body.monospacedDigit()).frame(height: 70).overlay(RoundedRectangle(cornerRadius: 5).stroke(.quaternary)).accessibilityLabel("Your steps, one sum on each line"); HStack { Button("Find the First Step That Does Not Hold") { Task { let x: Says? = try? await model.library.call("exerciseJudge", ["steps": .string(steps)], timeout: 10); slipped = x?.says.first } }; if let slipped { Text(slipped).font(.callout).fixedSize(horizontal: false, vertical: true) } } }.font(.callout) }
        Button("The Same with New Numbers") { Task { if let n: Task_ = try? await model.library.call("exerciseFresh", .object(request(t, ["seed": .string("\(Int.random(in: 1...9_999_999))")])), timeout: 10) { task = n; clear() } } }
    }
    @ViewBuilder private func remember(_ m: Memory) -> some View {
        Text("What does \(m.place) report?").font(.system(.title3, design: .serif)).fixedSize(horizontal: false, vertical: true); Text("Write it from memory, in your own words. Then look.").font(.callout).foregroundStyle(.secondary)
        TextEditor(text: $typed).font(.body).frame(height: 70).overlay(RoundedRectangle(cornerRadius: 5).stroke(.quaternary)).accessibilityLabel("From memory")
        if !open { Button("Look") { Task { let x: Says? = try? await model.library.call("exerciseJudge", ["quote": .string(m.quote), "typed": .string(typed)], timeout: 10); says = x?.says ?? []; open = true } }.keyboardShortcut(.defaultAction) } else {
            Text("\u{201c}\(m.quote.trimmingCharacters(in: .whitespacesAndNewlines))\u{201d}").font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true).textSelection(.enabled); ForEach(says, id: \.self) { Text($0).font(.callout).foregroundStyle($0.hasPrefix("Does not") ? AnyShapeStyle(.folioDanger) : AnyShapeStyle(.secondary)) }
            Text("Did you have it? Only you can say.").font(.callout); HStack { ForEach([("I Had It", true), ("Partly", false), ("Not Yet", false)], id: \.0) { n, ok in Button(n) { note("From memory: \(m.place)", ok, n == "Partly" ? "partly" : ""); clear() } } } }
    }
    @ViewBuilder private var kept: some View {
        if let r = record, let note = r.note { Text("What you have shown in \(r.project)").font(.caption).foregroundStyle(.secondary); if r.standing.isEmpty { Text("Nothing yet.").font(.callout) }; ForEach(r.standing.prefix(5), id: \.what) { x in VStack(alignment: .leading, spacing: 1) { Text(x.what).font(.callout); Text(x.says).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) } }
            HStack { Button("Read or Correct It") { done(); model.workspace?.openBeside(id: note, at: nil) }; Button("Forget It") { Task { record = await ask("forget") } } }.controlSize(.small) }
        else { HStack { Text("Nothing about your practice is kept.").font(.caption).foregroundStyle(.secondary); Button("Keep a Record in \(record?.project ?? "This Project")") { Task { record = await ask("keep") } }.controlSize(.small) } }
    }
    private func request(_ t: Task_, _ more: [String: JSON]) -> [String: JSON] { more.merging(["skill": .string(t.skill), "n": .array(t.n.map { .int($0) }), "from": .string(t.from)]) { $1 } }
    private func check(_ t: Task_) { guard right != true else { return }; Task { guard let x: Says = try? await model.library.call("exerciseJudge", .object(request(t, ["typed": .string(typed)])), timeout: 10) else { return }; says = x.says; right = x.right; if let ok = x.right { note(t.title, ok, "\(t.n.map(String.init).joined(separator: ", ")) \u{2192} \(typed)" + (x.slip?.isEmpty == false ? ": \(x.slip!)" : "")); if x.slip?.isEmpty == false, help == "NONE" { help = "HINT" } } } }
    private func note(_ what: String, _ ok: Bool, _ words: String) { guard record?.note != nil else { return }; Task { record = await ask("add", ["what": .string(what), "right": .string("\(ok)"), "help": .string(help), "note": .string(words)]) } }
    private func ask(_ what: String?, _ more: [String: JSON] = [:]) async -> Record? { guard let s = model.session else { return nil }; var p = more; p["id"] = .string(s.id); if let d = model.doc { p["answer"] = .string(d.id) }; if let what { p["do"] = .string(what) }; let r: Record? = try? await model.library.call("exerciseRecord", .object(p), timeout: 15); if what != nil, let s: LibrarySnapshot = try? await model.library.call("library") { await model.library.reload(s) }; return r }
}
