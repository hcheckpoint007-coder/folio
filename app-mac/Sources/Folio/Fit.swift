import SwiftUI

/// Two counts of the same people, held still while what they leave open moves. The library works everything out, with the
/// same rules and the same words as the tablet; this only shows it. Trying things writes nothing.
struct PairedCounts: Decodable, Identifiable {
    let id, label, passage: String?; let source, title, cite: String; let page: Int; let quote: String
    let people, what, first, second, net: String; let total, before, after: Int; let held: [String]
    let marks: [Mark]?; let records, offered: [Record]?; let statements: [EvidenceReport.Sentence]?; let says, warns: [String: String]?
    /// Which counts these are. A form filled in for one pair is never shown over another.
    var key: String { "\(source)|\(page)|\(quote)|\(total)|\(before)|\(after)" }
    struct Mark: Decodable, Identifiable { let id, doc, title, text, why: String; let read, standing: String?; let sure: Bool? }
    struct Record: Decodable { let id, label: String?; let source, title, cite: String; let page: Int; let quote: String; let quantity, name: String?; let count, total: Int?
        var key: String { "\(source)|\(page)|\(quote)|\(count ?? -1)|\(quantity ?? "")" }
        var place: String { "\(cite), p. \(label ?? "\(page + 1)")" } }
    var place: String { "\(cite), p. \(label ?? "\(page + 1)")" }
}
struct FitReport: Decodable {
    let title, caution, legend: String; let total: Int; let refused: [String]
    let low, high, both: Int?; let told: String?; let settled: Bool?; let rows: [Row]?; let claims: [Claim]?; let look: Look?; let safe, also: String?; let fixes: [Fix]?
    struct Row: Decodable, Hashable { let name, sign, words: String; let count: Int }
    struct Claim: Decodable, Hashable { let text: String; let holds: Bool }
    struct Look: Decodable { let ask, why, easier, easierWhy: String }
    struct Fix: Decodable, Hashable { let doc, title, phrase, to: String; let start: Int; let text: String? }
}
struct ReadingsReport: Decodable {
    let about, caution, none: String; let ruled: Bool; let left: String?; let choices: [Choice]; let conclusions: [Conclusion]; let fixes: [FitReport.Fix]
    struct Choice: Decodable, Hashable { let ask: String; let decides: Bool; let options: [Option] }
    struct Option: Decodable, Hashable { let text, key: String }
    struct Conclusion: Decodable, Hashable { let text, ways: String; let holds: Bool? }
}
struct TaughtCheck: Decodable, Identifiable { let id, name, when, look, say, instead, except, example, portable: String; let words, on: Bool }
struct CaughtWords: Decodable, Hashable { let recipe, phrase, say: String; let start: Int; let instead: String? }

@MainActor @Observable final class FitModel {
    @ObservationIgnored unowned let evidence: EvidenceModel
    init(_ e: EvidenceModel) { evidence = e }
    private(set) var counts: String?
    private(set) var report: FitReport?
    private(set) var problem: String?
    var without: Set<String> = [] { didSet { if without != oldValue { ask(nil) } } }
    @ObservationIgnored private var turn = 0
    func begin(_ id: String) { counts = id; report = nil; problem = nil; if without.isEmpty { ask(nil) } else { without = [] } }
    func stop() { turn += 1; counts = nil; report = nil; without = [] }
    func again() { if counts != nil { ask(report?.both) } }
    func move(to both: Int) { ask(both) }
    private func ask(_ both: Int?) {
        guard let c = counts, let l = evidence.workspace?.library else { return }
        turn += 1; let mine = turn
        Task {
            var p: [String: JSON] = ["id": .string(evidence.note), "counts": .string(c), "without": JSON(Array(without))]; if let both { p["both"] = .string("\(both)") }
            do { let r: FitReport = try await l.call("fit", .object(p)); if mine == turn { report = r; problem = nil } }
            catch { if mine == turn { report = nil; problem = (error as? HelperError)?.message ?? "These counts could not be read." } }
        }
    }
}

extension Color { static func fit(_ sign: String) -> (Color, Color) { switch sign {
    case "=": (Color(nsColor: .init(name: nil) { $0.night ? .init(red: 0.24, green: 0.35, blue: 0.33, alpha: 1) : .init(red: 0.69, green: 0.78, blue: 0.75, alpha: 1) }), Color(nsColor: .labelColor))
    case "+": (.folioAccent, .white)
    case "\u{2212}": (Color(red: 0.66, green: 0.29, blue: 0.16), .white)
    default: (Color(nsColor: .quaternaryLabelColor), Color(nsColor: .secondaryLabelColor)) } } }
private extension NSAppearance { var night: Bool { bestMatch(from: [.aqua, .darkAqua]) == .darkAqua } }

/// Up to a hundred signs in rows of ten, or one bar for a larger group. The places mean nothing; the table beside it says the same.
private struct Histories: View {
    let rows: [FitReport.Row]; let total: Int
    var body: some View {
        Group {
            if total <= 100 {
                Canvas { c, size in
                    let cell = size.width / 10; var i = 0
                    for r in rows { let (a, b) = Color.fit(r.sign); let sign = c.resolve(Text(r.sign).font(.system(size: cell * 0.5, weight: .semibold)).foregroundStyle(b))
                        for _ in 0..<r.count { let p = CGPoint(x: (CGFloat(i % 10) + 0.5) * cell, y: (CGFloat(i / 10) + 0.5) * cell)
                            c.fill(Path(ellipseIn: CGRect(x: p.x - cell * 0.4, y: p.y - cell * 0.4, width: cell * 0.8, height: cell * 0.8)), with: .color(a)); c.draw(sign, at: p); i += 1 } }
                }.frame(width: 210, height: CGFloat((total + 9) / 10) * 21)
            } else {
                Canvas { c, size in
                    var x: CGFloat = 0
                    for r in rows { let w = CGFloat(Double(r.count) / Double(max(1, total))) * size.width; let (a, b) = Color.fit(r.sign); c.fill(Path(CGRect(x: x, y: 0, width: w, height: size.height)), with: .color(a))
                        if w > 14 { c.draw(c.resolve(Text(r.sign).font(.callout.weight(.semibold)).foregroundStyle(b)), at: CGPoint(x: x + w / 2, y: size.height / 2)) }; x += w }
                }.frame(height: 34).clipShape(.rect(cornerRadius: 6))
            }
        }.frame(maxWidth: .infinity).accessibilityHidden(true)
    }
}

struct CountsView: View {
    let counts: PairedCounts; let evidence: EvidenceModel; let note: String
    @State private var stuck = false
    @State private var typed = ""
    @State private var recording = false
    @State private var practising = false
    private var fit: FitModel { evidence.fit }
    private var open: Bool { fit.counts == counts.id }
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Caption(open ? "What else fits" : "Evidence")
            if practising { PracticeView(counts: counts.id ?? "", evidence: evidence) { practising = false } }
            else if open { if let r = fit.report { trying(r) } else if let p = fit.problem { Text(p).foregroundStyle(.secondary); Button("Done") { fit.stop() } } else { ProgressView().controlSize(.small) } }
            else { reading }
        }
    }

    @ViewBuilder private var reading: some View {
        Text("What the counts show").font(.system(.title2, design: .serif))
        ForEach(counts.marks ?? []) { m in
            VStack(alignment: .leading, spacing: 4) {
                if !m.text.isEmpty { Text("\u{201c}\(m.text)\u{201d}").font(.system(.body, design: .serif).italic()) }
                if let read = m.read { Text("Read as: \(read)").font(.caption).foregroundStyle(.secondary) }
                if let s = m.standing { Text(s).font(.body.weight(.medium)).foregroundStyle(m.sure == true ? AnyShapeStyle(.primary) : AnyShapeStyle(.folioWarning)) }
                Text(m.why).font(.callout).fixedSize(horizontal: false, vertical: true)
                Button("Show the Handwriting") { evidence.workspace?.follow("folio://stroke/\(m.id)", beside: m.doc != note) }.buttonStyle(.link).font(.callout).help("In \u{201c}\(m.title)\u{201d}")
            }
        }
        Grid(alignment: .trailing, horizontalSpacing: 14, verticalSpacing: 8) {
            line(counts.first, "\(counts.before.formatted()) of \(counts.total.formatted())"); line(counts.second, "\(counts.after.formatted()) of \(counts.total.formatted())"); Divider()
            GridRow { Text("Net change").foregroundStyle(.secondary).gridColumnAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading); Text(counts.net).fontWeight(.medium) }.font(.callout)
        }
        Button(counts.place) { evidence.workspace?.follow("folio://excerpt/\(counts.id ?? "")", beside: true) }.buttonStyle(.link).font(.caption).help(counts.quote)
        ForEach((counts.records ?? []).indices, id: \.self) { i in let r = counts.records![i]
            VStack(alignment: .leading, spacing: 4) { Caption("From another record"); Quotation(r.quote)
                HStack(spacing: 12) { Button(r.place) { evidence.workspace?.follow("folio://excerpt/\(r.id ?? "")", beside: true) }; Button("Stop Using It") { evidence.write("dropRecord", ["passage": .string(r.id ?? "")], "Stop Using Record") } }.buttonStyle(.link).font(.callout) } }
        if let r = counts.offered?.first { RecordView(counts: counts, found: r, evidence: evidence).id(r.key) }
        ForEach(counts.statements ?? []) { SentenceView(sentence: $0, evidence: evidence, note: note) }
        Button("What Else Fits?") { stuck = false; recording = false; fit.begin(counts.id ?? "") }.controlSize(.large).help("See every history that fits the same two totals. Nothing is saved.")
    }
    private func line(_ name: String, _ value: String) -> some View {
        GridRow { Text(name.prefix(1).uppercased() + name.dropFirst()).font(.callout).foregroundStyle(.secondary).gridColumnAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading); Text(value).font(.system(.title3, design: .serif)) }.accessibilityElement(children: .combine)
    }

    @ViewBuilder private func trying(_ r: FitReport) -> some View {
        Text(r.title).font(.system(.title2, design: .serif)).fixedSize(horizontal: false, vertical: true)
        if !r.caution.isEmpty { Text(r.caution).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
        ForEach(r.refused, id: \.self) { Text($0).foregroundStyle(.folioWarning).fixedSize(horizontal: false, vertical: true) }
        if let rows = r.rows, let low = r.low, let high = r.high, let both = r.both {
            Histories(rows: rows, total: r.total)
            Grid(alignment: .trailing, horizontalSpacing: 10, verticalSpacing: 7) { ForEach(rows, id: \.name) { row in GridRow {
                Text(row.sign).font(.caption.weight(.bold)).foregroundStyle(Color.fit(row.sign).1).frame(width: 17, height: 17).background(Color.fit(row.sign).0, in: .circle).accessibilityHidden(true)
                Text(row.name).gridColumnAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading); Text(row.words).font(.system(.title3, design: .serif)).monospacedDigit() }.accessibilityElement(children: .combine) } }
            if let t = r.told { Text(t).fixedSize(horizontal: false, vertical: true) }
            ForEach(r.claims ?? [], id: \.self) { Text($0.text).font(.callout).foregroundStyle($0.holds ? AnyShapeStyle(.secondary) : AnyShapeStyle(.folioWarning)).fixedSize(horizontal: false, vertical: true) }
            if low < high, let stopped = rows.first(where: { $0.sign == "\u{2212}" }) {
                // Fewest changes on the left: more counted both times means fewer who stopped.
                Slider(value: Binding(get: { Double(high - both) }, set: { fit.move(to: high - Int($0.rounded())) }), in: 0...Double(high - low), step: max(1, (Double(high - low) / 1000).rounded(.down))) { Text(stopped.name) }
                    .labelsHidden().accessibilityLabel(stopped.name).accessibilityValue(stopped.words)
                HStack { Button("Fewest Changes") { fit.move(to: high) }; Spacer()
                    if r.total > 100 { TextField(stopped.name, text: $typed, prompt: Text(stopped.words)).frame(width: 80).multilineTextAlignment(.trailing).accessibilityLabel("\(stopped.name), exactly how many")
                        .onSubmit { if let n = Int(typed.replacingOccurrences(of: ",", with: "")), case let b = counts.before - n, (low...high).contains(b) { fit.move(to: b) }; typed = "" }; Spacer() }
                    Button("Most Changes") { fit.move(to: low) } }.buttonStyle(.link)
            }
            Text(r.legend).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
        ForEach((counts.records ?? []).indices, id: \.self) { i in let c = counts.records![i]
            Toggle("Leave out \(c.cite)", isOn: Binding(get: { fit.without.contains(c.source) }, set: { if $0 { fit.without.insert(c.source) } else { fit.without.remove(c.source) } })) }
        if let l = r.look {
            Caption("What should I look up?"); Text(l.ask).font(.system(.title3, design: .serif)).fixedSize(horizontal: false, vertical: true); Text(l.why).font(.callout).fixedSize(horizontal: false, vertical: true)
            if let found = counts.offered?.first { RecordView(counts: counts, found: found, evidence: evidence).id(found.key) }
            else { Text("Bring the record into this project and Folio will offer it here for checking.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            if stuck { Caption("Easier to find out"); Text(l.easier).font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true); Text(l.easierWhy).font(.callout).fixedSize(horizontal: false, vertical: true) }
            else { Button("I Can\u{2019}t Get This Record") { stuck = true }.buttonStyle(.link) }
        }
        if let s = r.safe {
            Caption("What wording survives?"); Text(s).font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true)
            if let a = r.also { Text(a).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            if fit.without.isEmpty { ForEach(r.fixes ?? [], id: \.self) { f in if !f.to.isEmpty { Button("Use It in \u{201c}\(f.title)\u{201d}") { evidence.change(f.doc, f.start, f.phrase, f.to) } } } }
            else { Text("A record is left out for now, so nothing is changed from here.").font(.callout).foregroundStyle(.secondary) }
        }
        HStack { Button("Work It Out Yourself") { practising = true }.buttonStyle(.link); Spacer(); Button("Done") { fit.stop() }.keyboardShortcut(.cancelAction) }
    }
}

/// A number from another paper. Whether it is about the same people is the person's to say.
private struct RecordView: View {
    let counts: PairedCounts; let found: PairedCounts.Record; let evidence: EvidenceModel
    @State private var same = false
    @State private var number = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Caption("A record about the same \(counts.people)"); Quotation(found.quote)
            Button(found.place) { evidence.workspace?.follow("folio://doc/\(found.source)", beside: true) }.buttonStyle(.link).font(.caption)
            HStack { Text(found.name ?? ""); Spacer(); TextField("How many", text: $number).frame(width: 80).multilineTextAlignment(.trailing).accessibilityLabel("\(found.name ?? ""), how many") }
            Toggle("About the same \(counts.total.formatted()) \(counts.people), counted the same way", isOn: $same).fixedSize(horizontal: false, vertical: true)
            if !same { Text("Folio cannot check that for you. Use it only if you know.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            Button("Use This Record") { evidence.write("confirmRecord", ["id": .string(found.source), "page": .int(found.page), "quote": .string(found.quote), "counts": .string(counts.id ?? ""), "quantity": .string(found.quantity ?? ""), "count": .string(number), "of": .string(found.total.map(String.init) ?? "")], "Use Record") }.disabled(!same || number.isEmpty)
        }.onAppear { if number.isEmpty, let n = found.count { number = "\(n)" } }
    }
}

/// The three numbers, what they count, and the three things that have to be true. None of those is decided here.
struct ConfirmCounts: View {
    let found: PairedCounts; let evidence: EvidenceModel
    @State private var people = ""; @State private var total = ""; @State private var what = ""
    @State private var first = ""; @State private var before = ""; @State private var second = ""; @State private var after = ""
    @State private var held: Set<String> = []
    @State private var outlook: Outlook?
    private struct Outlook: Decodable { let text: String; let wrong, ready: Bool }
    private static let asks = [("MATCHED", "The same people both times"), ("MEANING", "It meant the same both times"), ("COMPLETE", "Everyone was counted both times")]
    private var given: [String: JSON] { ["people": .string(people), "total": .string(total), "what": .string(what), "first": .string(first), "before": .string(before), "second": .string(second), "after": .string(after), "held": JSON(held.sorted())] }
    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            Text("\(found.before.formatted()) and \(found.after.formatted()) of \(found.total.formatted())").font(.system(.title3, design: .serif)); Quotation(found.quote)
            pair("Who was counted", $people, $total); TextField("What was counted", text: $what); pair("First time", $first, $before); pair("Second time", $second, $after)
            ForEach(Self.asks, id: \.0) { key, ask in
                Toggle(ask, isOn: Binding(get: { held.contains(key) }, set: { if $0 { held.insert(key) } else { held.remove(key) } }))
                if let w = found.warns?[key] { Text("The passage says \u{201c}\(w)\u{201d}").font(.caption).foregroundStyle(.folioWarning).fixedSize(horizontal: false, vertical: true) } else if let w = found.says?[key] { Text("The passage says \u{201c}\(w)\u{201d}").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            }
            if let o = outlook { Text(o.text).font(.callout).foregroundStyle(o.wrong ? AnyShapeStyle(.folioWarning) : AnyShapeStyle(.secondary)).fixedSize(horizontal: false, vertical: true) }
            Button("Use These Counts") { var p = given; p["id"] = .string(found.source); p["page"] = .int(found.page); p["quote"] = .string(found.quote); if let old = found.passage { p["passage"] = .string(old) }; evidence.write("confirmCounts", p, "Confirm Counts") }.disabled(outlook?.ready != true)
        }.textFieldStyle(.roundedBorder)
        .onAppear { if people.isEmpty { people = found.people; total = "\(found.total)"; what = found.what; first = found.first; before = "\(found.before)"; second = found.second; after = "\(found.after)" } }
        .task(id: [people, total, what, first, before, second, after] + held.sorted()) { if let l = evidence.workspace?.library, let o: Outlook = try? await l.call("outlook", .object(given)) { outlook = o } }
    }
    private func pair(_ hint: String, _ name: Binding<String>, _ n: Binding<String>) -> some View { HStack { TextField(hint, text: name); TextField("0", text: n).frame(width: 72).multilineTextAlignment(.trailing).accessibilityLabel("\(hint), how many") } }
}

/// One sentence of a draft, with what its sources do not say and what could be done about each.
struct SentenceView: View {
    let sentence: EvidenceReport.Sentence; let evidence: EvidenceModel; let note: String
    var body: some View { let s = sentence
        VStack(alignment: .leading, spacing: 8) {
            Caption("In \u{201c}\(s.title)\u{201d}")
            Text(marked).font(.system(.body, design: .serif)).lineSpacing(3).fixedSize(horizontal: false, vertical: true)
            if s.flags.isEmpty, let n = s.note { Text(n).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            ForEach(s.open, id: \.self) { f in
                VStack(alignment: .leading, spacing: 4) {
                    (Text(f.phrase).bold() + Text("  \(f.why)")).font(.callout).fixedSize(horizontal: false, vertical: true)
                    if let to = f.suggestion { Button { evidence.change(s.doc, f.start, f.phrase, to, lesson: f.teach == true ? s.text : nil) } label: { Text("Change to \u{201c}\(to)\u{201d}").multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true) } }
                    HStack(spacing: 12) {
                        if s.doc == note { Button("Show") { evidence.workspace?.area.activeEditor?.reveal(f.start, length: (f.phrase as NSString).length) }.accessibilityLabel("Show \(f.phrase) in the draft") }
                        Button("Keep as Written") { evidence.write("keepWords", ["id": .string(s.doc), "evidence": .string(f.evidence), "phrase": .string(f.phrase)], "Keep as Written") }.accessibilityLabel("Keep \(f.phrase) as written")
                    }
                }.buttonStyle(.link).font(.callout)
            }
            if s.doc == note { Button("How This Changed") { evidence.sums.tell(start: s.start) }.buttonStyle(.link).font(.callout) }
            let kept = s.flags.filter { $0.kept != nil }
            if !kept.isEmpty { Text("Kept as written: " + kept.map { "\u{201c}\($0.phrase)\u{201d}" }.joined(separator: ", ")).font(.caption).foregroundStyle(.secondary) }
        }
    }
    private var marked: AttributedString {
        var out = AttributedString(sentence.text)
        for f in sentence.open { if let r = out.range(of: f.phrase) { out[r].underlineStyle = NSUnderlineStyle(rawValue: NSUnderlineStyle.single.rawValue | NSUnderlineStyle.patternDot.rawValue); out[r].underlineColor = .systemOrange } }
        return out
    }
}

/// The same sentence in every way its sources allow, and the words that stay true in all of them.
struct ReadingsView: View {
    let thread: String; let note: String; let evidence: EvidenceModel; let done: () -> Void
    @State private var skipped: Set<String> = []
    @State private var report: ReadingsReport?
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let r = report {
                Text(r.about).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                ForEach(r.choices, id: \.self) { c in Caption(c.ask + (c.decides ? "  This decides it." : ""))
                    ForEach(c.options, id: \.self) { o in Toggle(o.text, isOn: Binding(get: { !skipped.contains(o.key) }, set: { if $0 { skipped.remove(o.key) } else { skipped.insert(o.key) } })) } }
                Caption(r.conclusions.isEmpty ? "Nothing left to read" : "What each reading concludes")
                ForEach(r.conclusions, id: \.self) { c in VStack(alignment: .leading, spacing: 2) { Text(c.text).font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true)
                    if r.ruled { Text(c.holds.map { $0 ? "Your rule passes." : "Your rule does not pass." } ?? "Your rule cannot be checked.").font(.callout).foregroundStyle(c.holds == false ? AnyShapeStyle(.folioWarning) : AnyShapeStyle(.secondary)) }
                    if !c.ways.isEmpty { Text(c.ways).font(.caption).foregroundStyle(.secondary) } } }
                if let l = r.left { Text(l).font(.callout).foregroundStyle(.folioWarning) }
                Text(r.caution).font(.caption).foregroundStyle(.secondary)
                Caption("What wording survives?")
                if r.fixes.isEmpty { Text(r.none).fixedSize(horizontal: false, vertical: true) }
                ForEach(r.fixes, id: \.self) { f in Text(f.text ?? "").font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true); Button("Use It in \u{201c}\(f.title)\u{201d}") { evidence.change(f.doc, f.start, f.phrase, f.to) } }
            } else { ProgressView().controlSize(.small) }
            HStack { Spacer(); Button("Done", action: done).keyboardShortcut(.cancelAction) }
        }.task(id: [evidence.stamp] + skipped.sorted()) { if let l = evidence.workspace?.library { report = try? await l.call("readings", ["id": .string(note), "evidence": .string(thread), "skipped": JSON(skipped.sorted())]) } }
    }
}

/// A table to draw up. Any table that fits is right, and the answer is shown only after two hints.
private struct PracticeView: View {
    let counts: String; let evidence: EvidenceModel; let done: () -> Void
    private struct Task_: Decodable { let task: String; let rows, hints: [String]; let says: String?; let fits: Bool?; let more: Bool }
    @State private var seed: Int?
    @State private var cells = ["", "", "", ""]
    @State private var help = 0
    @State private var report: Task_?
    @State private var said: (String, Bool)?
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Draw up a table that fits").font(.system(.title2, design: .serif))
            if let r = report {
                Text(r.task).fixedSize(horizontal: false, vertical: true)
                ForEach(r.rows.indices, id: \.self) { i in HStack { Text(r.rows[i]); Spacer(); TextField("", text: $cells[i]).textFieldStyle(.roundedBorder).frame(width: 84).multilineTextAlignment(.trailing).accessibilityLabel("\(r.rows[i]), your number") } }
                if let s = said { Text(s.0).foregroundStyle(s.1 ? AnyShapeStyle(.primary) : AnyShapeStyle(.folioWarning)).fixedSize(horizontal: false, vertical: true) }
                ForEach(r.hints, id: \.self) { Text($0).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
                Button("Check My Table") { Task { await ask(checking: true) } }.disabled(cells.contains { Int($0.replacingOccurrences(of: ",", with: "")) == nil })
                HStack(spacing: 12) { if r.more { Button(help < 2 ? "Give Me a Hint" : "Show One Answer") { help += 1; Task { await ask(checking: false) } } }
                    Button("Another One") { seed = Int.random(in: 1...1_000_000); cells = ["", "", "", ""]; help = 0; said = nil; Task { await ask(checking: false) } } }.buttonStyle(.link)
            }
            HStack { Spacer(); Button("Done", action: done).keyboardShortcut(.cancelAction) }
        }.task { await ask(checking: false) }
    }
    private func ask(checking: Bool) async {
        guard let l = evidence.workspace?.library else { return }
        var p: [String: JSON] = ["help": .int(help), "answer": JSON(cells)]; if let seed { p["seed"] = .string("\(seed)") } else { p["counts"] = .string(counts) }
        if let r: Task_ = try? await l.call("practice", .object(p)) { report = r; if checking, let s = r.says { said = (s, r.fits == true) } }
    }
}

/// Checks this project was taught. They point things out here and nowhere else.
struct ChecksView: View {
    let report: EvidenceReport; let evidence: EvidenceModel; let note: String
    @State private var editing: String?
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Caption("Your own checks")
            ForEach(report.quarrels ?? [], id: \.self) { Text($0).font(.callout).foregroundStyle(.folioWarning).fixedSize(horizontal: false, vertical: true) }
            ForEach(report.caught ?? [], id: \.self) { h in
                VStack(alignment: .leading, spacing: 4) { (Text(h.phrase).bold() + Text("  \(h.say)")).font(.callout).fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 12) { if let to = h.instead { Button("Change to \u{201c}\(to)\u{201d}") { evidence.change(note, h.start, h.phrase, to) } }
                        Button("Show") { evidence.workspace?.area.activeEditor?.reveal(h.start, length: (h.phrase as NSString).length) }; Button("Edit Check") { editing = h.recipe } }.buttonStyle(.link).font(.callout) } }
            ForEach((report.checks ?? []).filter { !$0.on }) { c in HStack { Text("\(c.name) is paused").font(.callout).foregroundStyle(.secondary); Button("Edit Check") { editing = c.id }.buttonStyle(.link).font(.callout) } }
            if let id = editing, let c = report.checks?.first(where: { $0.id == id }) { CheckForm(evidence: evidence, note: note, seed: ["recipe": .string(id)], check: c) { editing = nil }.id(id) }
        }
    }
}

struct CheckForm: View {
    let evidence: EvidenceModel; let note: String; let seed: [String: JSON]; var check: TaughtCheck?; let done: () -> Void
    private struct Preview: Decodable { let check: TaughtCheck; let hits, warnings: [String]; let more: Int; let valid: Bool }
    @State private var preview: Preview?
    @State private var look = ""; @State private var say = ""; @State private var instead = ""; @State private var except = ""
    @State private var ready = false
    private func given(_ more: [String: JSON] = [:]) -> [String: JSON] { var p = seed; p["id"] = .string(note); if ready { p["look"] = .string(look); p["say"] = .string(say); p["instead"] = .string(instead); p["except"] = .string(except) }; return p.merging(more) { $1 } }
    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            Text("A check in your words").font(.system(.title3, design: .serif))
            if let p = preview {
                Text("When \(p.check.when).").font(.callout)
                if p.check.words { TextField("Words to look for, separated by |", text: $look) }
                TextField("What it should tell you", text: $say, axis: .vertical); if p.check.words { TextField("Suggest instead", text: $instead) }; TextField("Not when the words around say", text: $except)
                if !p.check.example.isEmpty { Caption("Learned from"); Quotation(p.check.example); Text("Kept only in this check\u{2019}s note.").font(.caption).foregroundStyle(.secondary) }
                Caption("What it would flag now"); if p.hits.isEmpty { Text("Nothing in this project right now.").font(.callout).foregroundStyle(.secondary) } else { ForEach(p.hits, id: \.self) { Text($0).font(.callout) }; if p.more > 0 { Text("and \(p.more) more").font(.callout).foregroundStyle(.secondary) } }
                ForEach(p.warnings, id: \.self) { Text($0).font(.callout).foregroundStyle(.folioWarning) }
                HStack(spacing: 12) {
                    Button(check == nil ? "Use This Check" : "Save") { evidence.write("saveCheck", given(["on": "true"]), "Save Check"); done() }.disabled(!p.valid)
                    if let c = check { if c.on { Button("Pause") { evidence.write("saveCheck", given(["on": "false"]), "Pause Check"); done() } }; Button("Remove", role: .destructive) { evidence.write("saveCheck", given(["remove": "true"]), "Remove Check"); done() }
                        Button("Copy Without My Example") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(p.check.portable, forType: .string) } }
                    Button("Cancel", action: done)
                }
            }
        }.textFieldStyle(.roundedBorder).task(id: [look, say, instead, except]) {
            guard let l = evidence.workspace?.library, let p: Preview = try? await l.call("previewCheck", .object(given())) else { return }
            preview = p; if !ready { look = p.check.look; say = p.check.say; instead = p.check.instead; except = p.check.except; ready = true }
        }
    }
}

/// Two accounts a person imagines for a passage, and the question that would tell them apart.
struct AccountsView: View {
    let passage: String; let note: String; let evidence: EvidenceModel
    @State private var open = false
    @State private var one = ""; @State private var other = ""; @State private var ask = ""; @State private var ifOne = ""; @State private var ifOther = ""
    @State private var says = ""
    private struct Apart: Decodable { let text: String }
    private var given: [String: JSON] { ["id": .string(note), "passage": .string(passage), "one": .string(one), "other": .string(other), "ask": .string(ask), "ifOne": .string(ifOne), "ifOther": .string(ifOther)] }
    var body: some View {
        if !open { Button("What Else Could Explain It?") { open = true } } else {
            VStack(alignment: .leading, spacing: 8) {
                Text("Two ways it could have happened").font(.system(.title3, design: .serif)); Text("Write them yourself. They are imagined, not reported, and there may be others.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                TextField("One account", text: $one, axis: .vertical); TextField("Another account", text: $other, axis: .vertical); TextField("A question with a recorded answer", text: $ask, axis: .vertical)
                TextField("What you would find if the first is right", text: $ifOne); TextField("What you would find if the second is right", text: $ifOther)
                if !says.isEmpty { Text(says).font(.callout).fixedSize(horizontal: false, vertical: true) }
                HStack { Button("Keep as an Open Question") { evidence.write("keepQuestion", given, "Keep Open Question"); open = false }.disabled([one, other, ask].contains { $0.trimmingCharacters(in: .whitespaces).isEmpty }); Button("Cancel") { open = false } }
            }.textFieldStyle(.roundedBorder).task(id: [one, other, ask, ifOne, ifOther]) { if let l = evidence.workspace?.library, let a: Apart = try? await l.call("apart", .object(given)) { says = one.isEmpty || other.isEmpty ? "" : a.text } }
        }
    }
}
