import SwiftUI

enum Tool: String, Identifiable { case catchUp, correct, total, checklist; var id: String { rawValue } }

/// The number and word tools on iPhone and iPad: the same rules as on the tablet and the Mac, worked out here with no account and no network.
struct ToolSheet: View {
    @Environment(Library.self) private var library
    @Environment(\.dismiss) private var dismiss
    let tool: Tool; let id: String; let start: (Tool) -> Void
    @State private var said: String?
    @State private var chosen: Quantities.Q?; @State private var value = ""; @State private var plan: [Change]?; @State private var lost: [Use] = []; @State private var whatIf = false; @State private var on: Set<String> = []
    @State private var rows: [Todo] = []; @State private var keep: Set<String> = []
    private var doc: Doc? { library.note(id) }
    var body: some View {
        NavigationStack {
            List { if let said { Text(said).font(.headline).accessibilityIdentifier("said") } else if let d = doc { switch tool { case .correct: correct(d); case .checklist: checklist(d); case .catchUp: catchUp(d); case .total: EmptyView() } } }
                .navigationTitle(["catchUp": "Catch me up", "correct": "Correct a number", "total": "Total", "checklist": "Make checklist"][tool.rawValue]!).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }.onAppear { if tool == .total, said == nil { said = library.workOutTotal(id) }
            if tool == .checklist, let d = doc { let all = Checklist.from(d.numbers.components(separatedBy: "\n" + Checklist.head)[0]); let have = Set((d.text.components(separatedBy: Checklist.head).dropFirst().first ?? "").rows.map { $0.trimmed.dropping(["- [ ] ", "- [x] "]).components(separatedBy: " · ")[0] })
                rows = all.filter { !$0.keepable || !have.contains($0.action) }; keep = Set(rows.filter(\.keepable).map(\.id)); if rows.isEmpty { said = "There is nothing new on this page to make a checklist from." } } }
    }

    @ViewBuilder private func correct(_ d: Doc) -> some View {
        if let q = chosen, let plan { let a = Anchor(doc: id, key: q.key, value: q.value)
            Section { Text(plan.isEmpty ? "Nothing Folio made uses this number." : "\(plan.count) linked use\(plan.count == 1 ? "" : "s") · Review changes").font(.headline); Text("\(q.value) → \(value)").foregroundStyle(.secondary) }
            ForEach(plan) { c in Section { if whatIf { Text(c.use.label) } else { Toggle(c.use.label + (c.use.doc == id ? "" : " · " + (library.note(c.use.doc)?.title ?? "")), isOn: Binding { on.contains(c.id) } set: { if $0 { on.insert(c.id) } else { on.remove(c.id) } }) }
                Text("Was: " + c.oldField.dropping(["- [ ] ", "- [x] ", "- "])).foregroundStyle(.secondary); Text("Now: " + c.newField.dropping(["- [ ] ", "- [x] ", "- "])); Text(c.reason).font(.footnote).foregroundStyle(.secondary) } }
            if !lost.isEmpty { Text("Could not be worked out again, and stay\(lost.count == 1 ? "s" : "") as \(lost.count == 1 ? "it is" : "they are"): " + lost.map { "\($0.label) (\($0.field.prefix(40)))" }.joined(separator: ", ")).font(.footnote).accessibilityIdentifier("lost") }
            if whatIf { Text("Nothing has changed. This was only a what-if.").foregroundStyle(.secondary) }
            else { Button("Keep selected") { let left = plan.count - on.count; said = library.keep(a, value, plan, on) ?? "\(q.value) is now \(value). Kept \(on.count) change\(on.count == 1 ? "" : "s")" + (left > 0 ? "; \(left) left flagged for review." : ".") }.bold() }
        } else if let q = chosen { let ink = q.line < d.readings.reduce(0) { $0 + $1.1.rows.count }
            Section { Text("“\(q.text.trimmed)”"); if ink { Text("As read from the handwriting. The ink stays as it was written.").font(.footnote).foregroundStyle(.secondary) }; TextField("Correct value", text: $value).keyboardType(.numbersAndPunctuation).accessibilityIdentifier("value") }
            let one = Quantities.tokens(value.trimmed).count == 1 && Quantities.tokens(value.trimmed)[0].0 == value.trimmed, two = one && Quantities.twoWays(q, value.trimmed), good = one && !two && !Quantities.same(value.trimmed, q.value)
            if two { Text("“\(value.trimmed)” can be read two ways. Write it like 12.50.").font(.footnote).accessibilityIdentifier("two-ways") }
            else if !one, !value.trimmed.isEmpty { Text("Write one number, like 1250 or 12.50.").font(.footnote).accessibilityIdentifier("one-number") }
            Button(ink ? "Fix the reading" : "Change the plan") { look(q, false) }.disabled(!good); Button("Try a different value") { look(q, true) }.disabled(!good)
        } else { let qs = Quantities.of(d.numbers), links = library.links
            if qs.isEmpty { Text("There is no number on this page to correct.") }
            ForEach(qs, id: \.key) { q in let n = links.filter { $0.from.doc == id && $0.from.key == q.key }.count; Button { chosen = q; value = q.value } label: { VStack(alignment: .leading) { Text(q.value).font(.headline); Text("“\(q.text.trimmed)”" + (n > 0 ? " · \(n) linked" : "")).font(.footnote).foregroundStyle(.secondary) } }.accessibilityIdentifier("number-\(q.line)-\(q.value)") }
            if library.canTakeBack { Button("Take back the last correction") { said = library.takeBack() } } }
    }
    private func look(_ q: Quantities.Q, _ only: Bool) { value = value.trimmed; whatIf = only; let a = Anchor(doc: id, key: q.key, value: q.value), p = library.review(a, value); plan = p; lost = library.lost(a, value); on = Set(p.filter { !$0.needsReview }.map(\.id)) }

    @ViewBuilder private func checklist(_ d: Doc) -> some View {
        Text("Made on this device from your words. Change anything before keeping it.").font(.footnote).foregroundStyle(.secondary)
        ForEach($rows) { $r in if r.keepable { Section { Toggle(isOn: Binding { keep.contains(r.id) } set: { if $0 { keep.insert(r.id) } else { keep.remove(r.id) } }) { TextField("Task", text: $r.action) }
            Text([r.owner.map { "Who: \($0)" }, r.due.map { "When: \($0)" }, r.change, "From: " + r.sources.joined(separator: " / ")].compactMap { $0 }.joined(separator: " · ")).font(.footnote).foregroundStyle(.secondary) } }
            else { Text((r.status == "QUESTION" ? "Question, not a task: " : "Not to be done: ") + r.action).foregroundStyle(.secondary) } }
        Button("Keep") { said = library.keepChecklist(id, rows.filter { keep.contains($0.id) && !$0.action.trimmed.isEmpty }) }.bold().disabled(keep.isEmpty)
    }

    @ViewBuilder private func catchUp(_ d: Doc) -> some View {
        if let was = library.leftText(id) { Text(CatchUp.said(was, d.text) ?? "No changes to the typed words since you last reviewed.")
            if let ink = library.inkSaid(d) { Text(ink).accessibilityIdentifier("ink-changed") } } else { Text("Nothing to compare with yet: Folio keeps your place when you leave a note.") }
        if let n = CatchUp.next(d.text) { Text("Next: \(n)").bold() }
        let left = library.flagged(d); if !left.isEmpty { Section { Text("\(left.count) linked item\(left.count == 1 ? " still needs" : "s still need") review: " + left.map { "\($0.label) (\($0.field.prefix(40)))" }.joined(separator: ", ")); Button("Correct a number") { start(.correct) } } }
        Button("Mark reviewed") { library.reviewed(d); said = "Marked reviewed. Changes from now on will be shown next time." }
    }
}
