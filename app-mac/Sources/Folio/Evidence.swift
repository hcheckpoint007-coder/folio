import SwiftUI
import PDFKit

/// What a note or draft rests on: values confirmed from papers, the sentences and marks that use them, and
/// editions that now say something else. All of it is worked out by the library on this Mac, without a model.
struct EvidenceReport: Decodable {
    let corrections: [Correction]; let threads: [Thread]; let unconfirmed: [Values]?
    let counts, pairs: [PairedCounts]?; let asked: [Sentence]?; let caught: [CaughtWords]?; let checks: [TaughtCheck]?; let quarrels: [String]?
    struct Values: Decodable, Identifiable {
        let id: String?; let source, title, cite: String; let page: Int; let label: String?; let quote: String; let rects: [PageRect]; let pdf: String?
        let firstLabel, secondLabel, first, second, firstValue, secondValue, time, sample, gap, gapWords: String; let missing: Bool
        let limits: String?; let index: Int?
        var place: String { "\(cite), p. \(label ?? "\(page + 1)")" }
    }
    struct Flag: Decodable, Hashable { let check, phrase, why, evidence: String; let start: Int; let suggestion, kept: String?; let teach: Bool? }
    struct Edit: Decodable, Hashable { let before, after: String; let start: Int }
    struct Sentence: Decodable, Identifiable { let doc, title, text: String; let start: Int; let flags: [Flag]; let edits: [Edit]?; let note: String?; let passage: String?
        var id: String { "\(doc)/\(start)" }
        var open: [Flag] { flags.filter { $0.kept == nil } }
    }
    struct Correction: Decodable, Identifiable { let id, topic: String; let old, new: Values; let touches: [Sentence] }
    struct Rule: Decodable, Hashable { let text: String; let holds: Bool?; let edge, on: String? }
    struct Thread: Decodable, Identifiable { let id, topic: String; let columns, proposed: [Values]; let questions: [String]; let rules: [Rule]; let outdated: [Outdated]; let statements: [Sentence] }
    struct Outdated: Decodable, Hashable { let text, from, now: String }
}
struct EvidenceTrial: Decodable {
    let columns: [EvidenceReport.Values]; let notes: [Note]; let statements: [Said]; let untouched: Int
    struct Note: Decodable, Hashable { let text, note: String; let lost: Bool }
    struct Said: Decodable, Hashable { let text, note: String; let lost: Bool }
}
private struct Step: Decodable { let step: String; let library: LibrarySnapshot; let changed: [String] }

@MainActor @Observable final class EvidenceModel {
    @ObservationIgnored weak var workspace: WorkspaceController?
    private(set) var report: EvidenceReport?
    private(set) var problem: String?
    private(set) var trial: EvidenceTrial?
    /// The comparison being tried, the papers left out and the values supposed. Held here only; never written.
    private(set) var trying: String?
    var without: Set<String> = [] { didSet { if without != oldValue { run() } } }
    var values: [String: String] = [:] { didSet { if values != oldValue { run() } } }
    private(set) var note = ""
    /// Goes up with every new report, so that what hangs on it is read again.
    private(set) var stamp = ""
    /// A change the person just made on purpose, offered once as a check.
    var lesson: [String: JSON]?
    @ObservationIgnored private(set) lazy var fit = FitModel(self)
    @ObservationIgnored let sums = SumsModel()
    @ObservationIgnored private var turn = 0

    func load(_ id: String) async {
        // A view that is on its way out may still ask for the note it showed. What is open decides.
        guard let library = workspace?.library, workspace?.inspector.session.map({ $0.id == id }) ?? true else { return }
        if note != id { note = id; report = nil; problem = nil; stop(); fit.stop(); lesson = nil } // Nothing read for the last note stays beside this one.
        sums.workspace = workspace; await sums.load(id, hidden: workspace?.inspector.session?.document.localOnly ?? false); guard note == id else { return }
        do { let r: EvidenceReport = try await library.call("evidence", ["id": .string(id)]); if note == id { report = r; problem = nil; stamp = UUID().uuidString; fit.again() } }
        catch { if (error as? HelperError)?.code != "cancelled" { problem = (error as? HelperError)?.message ?? "The evidence could not be read." } }
        if let t = trying, report?.threads.contains(where: { $0.id == t }) != true { stop() } else if trying != nil { run() }
    }
    func begin(_ thread: String) { without = []; values = [:]; trying = thread; run() }
    func restore() { without = []; values = [:] }
    func stop() { trying = nil; trial = nil; without = []; values = [:] }
    private func run() {
        guard let t = trying, let library = workspace?.library else { return }
        turn += 1; let mine = turn
        Task {
            let next: EvidenceTrial? = try? await library.call("trial", ["id": .string(note), "evidence": .string(t), "without": JSON(Array(without)), "values": .object(values.mapValues(JSON.string))])
            if mine == turn, trying == t, let next { trial = next }
        }
    }

    /// Changes words a person chose to change. [lesson] is the sentence they stood in, if this could become a check.
    func change(_ doc: String, _ start: Int, _ phrase: String, _ to: String, lesson sentence: String? = nil) {
        lesson = sentence.map { ["doc": .string(doc), "phrase": .string(phrase), "to": .string(to), "sentence": .string($0)] }
        write("changeWords", ["id": .string(doc), "start": .int(start), "phrase": .string(phrase), "to": .string(to)], "Change Wording")
    }

    /// Runs one step that writes, and makes Command-Z take all of it back at once.
    func write(_ op: String, _ p: [String: JSON], _ name: String) {
        guard let w = workspace else { return }
        w.perform { [self] in
            guard await w.library.flushAll() else { return }
            let s: Step = try await w.library.call(op, .object(p))
            await w.library.reload(s.library)
            Self.reverse(Holder(s.step), name, w.library)
            w.inspector.flash(name)
            await load(note)
        }
    }
    /// Makes Command-Z take back a step that was already written.
    static func undoable(_ step: String, _ name: String, _ w: WorkspaceController) { reverse(Holder(step), name, w.library) }
    private final class Holder { var step: String; init(_ s: String) { step = s } }
    private static func reverse(_ held: Holder, _ name: String, _ library: Library) {
        let undo = App.shared.undo
        undo.registerUndo(withTarget: App.shared) { _ in MainActor.assumeIsolated {
            // Registered at once, so this becomes Redo.
            reverse(held, name, library)
            StepQueue.add {
                guard await library.flushAll() else { return }
                let s: Step = try await library.call("takeBack", ["step": .string(held.step)])
                held.step = s.step
                await library.reload(s.library)
                NotificationCenter.default.post(name: .libraryChanged, object: library)
            }
        } }
        undo.setActionName(name)
    }
}

struct EvidencePanel: View {
    let model: InspectorModel
    let session: NoteSession
    private var evidence: EvidenceModel { model.evidence }
    @State private var teaching = false
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                if evidence.sums.past != nil || evidence.sums.problem != nil { PastView(past: evidence.sums.past, problem: evidence.sums.problem, sums: evidence.sums) }
                else if let r = evidence.report {
                    SumsView(sums: evidence.sums, note: session.id)
                    ForEach(r.corrections) { CorrectionView(correction: $0, evidence: evidence).id($0.id) }
                    if let l = evidence.lesson { if teaching { CheckForm(evidence: evidence, note: session.id, seed: l) { teaching = false; evidence.lesson = nil } }
                        else { HStack { Text("Changed.").foregroundStyle(.secondary); Button("Use This Check Again\u{2026}") { teaching = true }.buttonStyle(.link); Spacer(); Button("Not Now") { evidence.lesson = nil }.buttonStyle(.link) }.font(.callout) } }
                    ForEach(r.counts ?? []) { CountsView(counts: $0, evidence: evidence, note: session.id).id($0.id) }
                    ForEach(r.threads) { ThreadView(thread: $0, evidence: evidence, note: session.id) }
                    ForEach(r.asked ?? []) { s in VStack(alignment: .leading, spacing: 10) { SentenceView(sentence: s, evidence: evidence, note: session.id); if let p = s.passage { AccountsView(passage: p, note: session.id, evidence: evidence) } } }
                    if r.caught?.isEmpty == false || r.quarrels?.isEmpty == false || r.checks?.contains(where: { !$0.on }) == true { ChecksView(report: r, evidence: evidence, note: session.id) }
                    if let p = r.pairs, !p.isEmpty { VStack(alignment: .leading, spacing: 14) { Caption("The same people, counted twice"); ForEach(p, id: \.key) { ConfirmCounts(found: $0, evidence: evidence) } } }
                    if let more = r.unconfirmed, !more.isEmpty { unconfirmed(more) }
                    if r.corrections.isEmpty, r.threads.isEmpty, r.unconfirmed?.isEmpty ?? true, r.counts?.isEmpty ?? true, r.pairs?.isEmpty ?? true, r.asked?.isEmpty ?? true, r.caught?.isEmpty ?? true, evidence.sums.report?.lines.isEmpty ?? true {
                        ContentUnavailableView { Label("No Evidence Linked", systemImage: "scalemass") } description: {
                            Text("Cite a passage whose numbers you have confirmed, or link handwriting to one on your tablet. Open a paper here to confirm its numbers.") }
                    }
                } else if let p = evidence.problem { ContentUnavailableView("Evidence Unavailable", systemImage: "exclamationmark.triangle", description: Text(p)) }
            }
            .padding(.horizontal, 18).padding(.vertical, 16).frame(maxWidth: .infinity, alignment: .leading)
        }
        .task(id: session.id) { await evidence.load(session.id) }
        .onReceive(NotificationCenter.default.publisher(for: .libraryChanged)) { _ in Task { await evidence.load(session.id) } }
    }
    private func unconfirmed(_ list: [EvidenceReport.Values]) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Caption("Numbers in this paper")
            ForEach(list.indices, id: \.self) { i in let v = list[i]
                VStack(alignment: .leading, spacing: 6) {
                    Text("\(v.first) and \(v.second)").font(.system(.title3, design: .serif))
                    Text([v.firstLabel, v.secondLabel].filter { !$0.isEmpty }.joined(separator: ", ") + (v.firstLabel.isEmpty && v.secondLabel.isEmpty ? "" : " \u{00b7} ") + v.time).font(.callout).foregroundStyle(.secondary)
                    Quotation(v.quote)
                    ConfirmValues(values: v, evidence: evidence)
                }
            }
        }
    }
}

/// Keeps a passage's numbers. A name Folio could not read is asked for; it is never made up.
private struct ConfirmValues: View {
    let values: EvidenceReport.Values; let evidence: EvidenceModel
    @State private var first = ""
    @State private var second = ""
    private func given(_ read: String, _ typed: String) -> String { read.isEmpty ? typed.trimmingCharacters(in: .whitespaces) : read }
    var body: some View {
        let v = values, a = given(v.firstLabel, first), b = given(v.secondLabel, second)
        if v.firstLabel.isEmpty { TextField("Who or what was \(v.first)?", text: $first).textFieldStyle(.roundedBorder) }
        if v.secondLabel.isEmpty { TextField("Who or what was \(v.second)?", text: $second).textFieldStyle(.roundedBorder) }
        Button("Use These Values") { evidence.write("confirmValues", ["id": .string(v.source), "page": .int(v.page), "index": .int(v.index ?? 0), "first": .string(a), "second": .string(b)], "Confirm Values") }
            .disabled(a.isEmpty || b.isEmpty).help("Keeps these numbers with this passage, so notes and drafts that cite it can be checked against them.")
    }
}

struct Caption: View { let text: String; init(_ t: String) { text = t }
    var body: some View { Text(text).font(.subheadline.weight(.medium)).foregroundStyle(.secondary).accessibilityAddTraits(.isHeader) } }
struct Quotation: View { let text: String; init(_ t: String) { text = t.replacingOccurrences(of: "\n", with: " ") }
    var body: some View { Text("\u{201c}\(text)\u{201d}").font(.system(.callout, design: .serif)).fixedSize(horizontal: false, vertical: true)
        .padding(.leading, 10).overlay(alignment: .leading) { Rectangle().fill(.tertiary).frame(width: 2) } } }

// MARK: A corrected edition

private struct CorrectionView: View {
    let correction: EvidenceReport.Correction
    let evidence: EvidenceModel
    @State private var skipped: Set<String> = []
    @State private var later = false
    var body: some View {
        let c = correction
        VStack(alignment: .leading, spacing: 12) {
            Caption("Newer edition")
            Text("\(c.new.cite) changes a number you used").font(.system(.title3, design: .serif)).fixedSize(horizontal: false, vertical: true)
            if later { Button("Review Now") { later = false } } else {
                region("Before", c.old, [c.old.first, c.old.second].filter { ![c.new.first, c.new.second].contains($0) }, struck: true)
                region("Now", c.new, [c.new.first, c.new.second].filter { ![c.old.first, c.old.second].contains($0) }, struck: false)
                HStack(spacing: 6) { Text("Difference").foregroundStyle(.secondary); Text(c.old.gap).strikethrough().foregroundStyle(.secondary); Image(systemName: "arrow.right").font(.caption).foregroundStyle(.secondary).accessibilityLabel("becomes"); Text(c.new.gap).fontWeight(.medium) }.font(.callout)
                ForEach(c.touches) { s in
                    VStack(alignment: .leading, spacing: 6) {
                        Toggle(isOn: Binding(get: { !skipped.contains(s.id) }, set: { if $0 { skipped.remove(s.id) } else { skipped.insert(s.id) } })) { Text("In \u{201c}\(s.title)\u{201d}").font(.callout).foregroundStyle(.secondary) }.disabled(s.edits?.isEmpty ?? true)
                        Text(revised(s)).font(.system(.body, design: .serif)).lineSpacing(3).fixedSize(horizontal: false, vertical: true)
                        let left = s.flags.filter { f in f.kept == nil && !(s.edits ?? []).contains { $0.start == f.start } }
                        if !left.isEmpty { Text("Still yours to decide: " + left.map { "\u{201c}\($0.phrase)\u{201d}" }.joined(separator: ", ")).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
                    }
                }
                HStack {
                    Button("Accept Change") { accept(c.touches.filter { !skipped.contains($0.id) }, "Accept Corrected Number") }.keyboardShortcut(.return, modifiers: .command).buttonStyle(.borderedProminent)
                        .help("Uses the new values and changes only the marked words. Command-Z takes all of it back.")
                    Button("Keep My Words") { accept([], "Note Newer Edition") }.help("Keeps your sentence as it is and notes that the paper has a newer edition.")
                    Spacer(minLength: 0)
                    Button("Later") { later = true }.buttonStyle(.link)
                }
            }
        }
    }
    private func accept(_ s: [EvidenceReport.Sentence], _ name: String) {
        evidence.write("acceptCorrection", ["id": .string(correction.id), "sentences": .array(s.map { ["doc": .string($0.doc), "start": .int($0.start)] })], name)
    }
    private func region(_ when: String, _ v: EvidenceReport.Values, _ mark: [String], struck: Bool) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline) { Text(when).font(.callout.weight(.medium)); Text(v.place).font(.callout).foregroundStyle(.secondary); Spacer()
                Button("Open") { if let id = v.id { evidence.workspace?.follow("folio://excerpt/\(id)", beside: true) } else { evidence.workspace?.openBeside(id: v.source, at: Destination(id: v.source, title: v.title, kind: .pdf, page: v.page, excerpt: nil, stroke: nil)) } }.buttonStyle(.link).accessibilityLabel("Open \(v.place)") }
            SourceRegion(pdf: v.pdf, page: v.page, rects: v.rects, marks: mark, struck: struck, spoken: v.quote)
        }
    }
    /// The sentence as it would read, with what goes struck out and what comes in its place.
    private func revised(_ s: EvidenceReport.Sentence) -> AttributedString {
        var out = AttributedString(s.text)
        guard !skipped.contains(s.id) else { return out }
        for e in s.edits ?? [] {
            guard let at = out.range(of: e.before) else { continue }
            var old = AttributedString(e.before); old.strikethroughStyle = .single; old.foregroundColor = .secondary
            var new = AttributedString(" " + e.after); new.foregroundColor = .folioAccent; new.font = .system(.body, design: .serif).weight(.semibold)
            out.replaceSubrange(at, with: old + new)
        }
        return out
    }
}

/// The exact part of a page, with the figures that matter marked on it.
struct SourceRegion: View {
    let pdf: String?, page: Int, rects: [PageRect], marks: [String], struck: Bool, spoken: String
    @State private var image: NSImage?
    var body: some View {
        Group {
            if let image { Image(nsImage: image).resizable().aspectRatio(contentMode: .fit) }
            else { Text(rects.isEmpty ? "This place could not be found in the paper." : " ").font(.callout).foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 44) }
        }
        .background(.white).clipShape(RoundedRectangle(cornerRadius: 6)).overlay { RoundedRectangle(cornerRadius: 6).strokeBorder(.separator) }
        .accessibilityElement().accessibilityLabel(spoken)
        .task(id: "\(pdf ?? "")\(page)\(rects.count)") { if let pdf, !rects.isEmpty { let (r, m, s, p) = (rects, marks, struck, page); image = await Task.detached { Self.draw(pdf, p, r, m, s) }.value } }
    }
    nonisolated static func draw(_ path: String, _ index: Int, _ rects: [PageRect], _ marks: [String], _ struck: Bool) -> NSImage? {
        guard let page = PDFDocument(url: URL(fileURLWithPath: path))?.page(at: index) else { return nil }
        let turned = page.rotation % 180 != 0, box = page.bounds(for: .cropBox), size = turned ? CGSize(width: box.height, height: box.width) : box.size
        let part = rects.dropFirst().reduce(rects[0].rect(in: size)) { $0.union($1.rect(in: size)) }.insetBy(dx: -10, dy: -8).intersection(CGRect(origin: .zero, size: size))
        guard part.width > 1, part.height > 1 else { return nil }
        let scale = 3.0, out = CGSize(width: part.width * scale, height: part.height * scale)
        guard let c = CGContext(data: nil, width: Int(out.width), height: Int(out.height), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        c.setFillColor(CGColor(gray: 1, alpha: 1)); c.fill(CGRect(origin: .zero, size: out))
        c.scaleBy(x: scale, y: scale); c.translateBy(x: -part.minX, y: -(size.height - part.maxY))
        // Marks are placed from the page's own text, so a digit is underlined where it is printed.
        if page.rotation == 0, let text = page.string as NSString? {
            for m in marks {
                var from = 0
                while from < text.length {
                    let at = text.range(of: m, range: NSRange(location: from, length: text.length - from)); if at.location == NSNotFound { break }
                    from = NSMaxRange(at)
                    guard let b = page.selection(for: at)?.bounds(for: page).offsetBy(dx: -box.minX, dy: -box.minY), CGRect(x: part.minX, y: size.height - part.maxY, width: part.width, height: part.height).intersects(b) else { continue }
                    c.setFillColor(struck ? CGColor(srgbRed: 0.72, green: 0.3, blue: 0.2, alpha: 0.16) : CGColor(srgbRed: 0.09, green: 0.4, blue: 0.36, alpha: 0.2))
                    c.fill(b.insetBy(dx: -1.5, dy: -1))
                }
            }
        }
        page.draw(with: .cropBox, to: c)
        return c.makeImage().map { NSImage(cgImage: $0, size: part.size) }
    }
}

// MARK: One comparison

private struct ThreadView: View {
    let thread: EvidenceReport.Thread
    let evidence: EvidenceModel
    let note: String
    @State private var rereading = false
    private var testing: Bool { evidence.trying == thread.id }
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Caption(testing ? "What if" : "Evidence")
            Text(thread.topic.prefix(1).uppercased() + thread.topic.dropFirst()).font(.system(.title2, design: .serif)).fixedSize(horizontal: false, vertical: true)
            if testing { Text("Nothing here changes your notes or your papers.").font(.callout).foregroundStyle(.secondary) }
            else { ForEach(thread.questions, id: \.self) { Text("\u{201c}\($0)\u{201d}").font(.system(.body, design: .serif).italic()) } }
            if testing { Picker("", selection: $rereading) { Text("Change a Number").tag(false); Text("What Else Fits?").tag(true) }.pickerStyle(.segmented).labelsHidden() }
            if testing, rereading { ReadingsView(thread: thread.id, note: note, evidence: evidence) { rereading = false; evidence.stop() } }
            else { table; if testing { test } else { reading } }
        }
    }

    private var table: some View {
        let shown = testing ? evidence.trial?.columns ?? thread.columns : thread.columns
        let count = shown.count + (testing ? 0 : thread.proposed.count)
        return Group { if count <= 2 { grid(shown) } else { ScrollView(.horizontal) { grid(shown).fixedSize() } } }
    }
    private func grid(_ shown: [EvidenceReport.Values]) -> some View {
        Grid(alignment: .trailing, horizontalSpacing: 14, verticalSpacing: 8) {
            GridRow { Text("").gridColumnAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading); ForEach(shown) { Text($0.time).font(.callout.weight(.medium)) } ; ForEach(thread.proposed.indices, id: \.self) { i in if !testing { Text(thread.proposed[i].time).font(.callout.weight(.medium)).foregroundStyle(.tint) } } }
            Divider()
            cells(thread.columns.first?.firstLabel ?? "", shown, 0); cells(thread.columns.first?.secondLabel ?? "", shown, 1)
            Divider()
            GridRow { Text("Difference").foregroundStyle(.secondary)
                ForEach(shown) { Text($0.missing ? "Not available" : $0.gap).fontWeight(.medium).foregroundStyle($0.missing ? AnyShapeStyle(.folioWarning) : AnyShapeStyle(.primary)) }
                ForEach(thread.proposed.indices, id: \.self) { i in if !testing { Text(thread.proposed[i].gap).fontWeight(.medium).foregroundStyle(.tint) } } }.font(.callout)
            GridRow { Text("Studied").foregroundStyle(.secondary); ForEach(shown) { Text($0.sample.isEmpty ? "Not stated" : $0.sample).foregroundStyle(.secondary) } ; ForEach(thread.proposed.indices, id: \.self) { i in if !testing { Text(thread.proposed[i].sample.isEmpty ? "Not stated" : thread.proposed[i].sample).foregroundStyle(.secondary) } } }.font(.caption)
            GridRow { Text("Source").foregroundStyle(.secondary)
                ForEach(shown) { v in Button(lines(v)) { evidence.workspace?.follow("folio://excerpt/\(v.id ?? "")", beside: true) }.buttonStyle(.link).multilineTextAlignment(.trailing).help(v.quote) }
                ForEach(thread.proposed.indices, id: \.self) { i in if !testing { Text(lines(thread.proposed[i])).foregroundStyle(.secondary) } } }.font(.caption)
        }.frame(maxWidth: .infinity)
    }
    private func lines(_ v: EvidenceReport.Values) -> String { v.place.replacingOccurrences(of: ", p. ", with: "\np.\u{00a0}") }
    private func cells(_ name: String, _ shown: [EvidenceReport.Values], _ row: Int) -> some View {
        GridRow { Text(name).font(.callout).foregroundStyle(.secondary)
            ForEach(shown) { v in
                let same = v.firstLabel.lowercased() == thread.columns.first?.firstLabel.lowercased(), i = same ? row : 1 - row
                let now = i == 0 ? v.first : v.second, was = thread.columns.first { $0.id == v.id }.map { i == 0 ? $0.first : $0.second }
                HStack(spacing: 5) {
                    if testing, let was, was != now { Text(was).strikethrough().font(.callout).foregroundStyle(.secondary).accessibilityLabel("originally \(was)") }
                    Text(now).strikethrough(v.missing).foregroundStyle(v.missing ? AnyShapeStyle(.secondary) : was != now && testing ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                }.font(.system(.title3, design: .serif))
            }
            ForEach(thread.proposed.indices, id: \.self) { i in if !testing { let p = thread.proposed[i]; Text((p.firstLabel.lowercased() == thread.columns.first?.firstLabel.lowercased()) == (row == 0) ? p.first : p.second).font(.system(.title3, design: .serif)).foregroundStyle(.tint) } }
        }
    }

    @ViewBuilder private var reading: some View {
        if let p = thread.proposed.first {
            VStack(alignment: .leading, spacing: 8) {
                Text("Folio found this in \(p.title). It is not part of your comparison until you add it.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                Quotation(p.quote + (p.limits.map { $0.isEmpty ? "" : " " + $0 } ?? ""))
                Button("Add to Comparison") { evidence.write("confirmValues", ["id": .string(p.source), "page": .int(p.page), "index": .int(p.index ?? 0)], "Add to Comparison") }
            }
        }
        ForEach(thread.outdated, id: \.self) { o in
            VStack(alignment: .leading, spacing: 3) { Caption("Written from the earlier edition"); Text("\u{201c}\(o.text)\u{201d}").font(.system(.body, design: .serif))
                Text("This rests on \(o.from). The edition you accepted gives \(o.now). Your ink stays as you wrote it.").font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
        }
        ForEach(thread.rules, id: \.self) { r in
            VStack(alignment: .leading, spacing: 3) { Caption("Your rule"); Text("\u{201c}\(r.text)\u{201d}").font(.system(.body, design: .serif))
                Text(r.holds.map { $0 ? "Passes" : "Does not pass" } ?? "Cannot be checked").font(.callout).foregroundStyle(r.holds == true ? AnyShapeStyle(.secondary) : AnyShapeStyle(.folioWarning)) }
        }
        ForEach(thread.statements) { SentenceView(sentence: $0, evidence: evidence, note: note) }
Button("Ask About This\u{2026}") { evidence.workspace?.inspector.assistant.beginEvidence(thread) }.buttonStyle(.link)
        Button("Test This Idea") { evidence.begin(thread.id) }.controlSize(.large)
            .help("See what would change without one of the papers, or if a number were different. Nothing is saved.")
    }
    @ViewBuilder private var test: some View {
        @Bindable var model = evidence
        VStack(alignment: .leading, spacing: 6) {
            Caption("Leave out a paper")
            ForEach(Dictionary(grouping: thread.columns, by: \.source).values.compactMap(\.first).sorted { $0.cite < $1.cite }, id: \.source) { v in
                Toggle(v.cite, isOn: Binding(get: { model.without.contains(v.source) }, set: { if $0 { model.without.insert(v.source) } else { model.without.remove(v.source) } }))
            }
        }
        ForEach(thread.columns.filter { !model.without.contains($0.source) }) { v in
            VStack(alignment: .leading, spacing: 6) {
                Caption("Suppose, at \(v.time)")
                ForEach(0..<2, id: \.self) { i in supposed(v, i, model) }
                if let edge = thread.rules.first(where: { $0.on == v.id })?.edge { Text("Your rule changes when \(v.firstLabel) is \(edge)%.").font(.caption).foregroundStyle(.secondary) }
            }
        }
        if let t = model.trial, !(model.without.isEmpty && model.values.isEmpty) {
            VStack(alignment: .leading, spacing: 8) {
                Caption("What that would change")
                ForEach(t.notes, id: \.self) { n in (Text(n.note).bold() + Text("  \u{201c}\(n.text)\u{201d}")).font(.callout).foregroundStyle(n.lost ? AnyShapeStyle(.folioWarning) : AnyShapeStyle(.primary)).fixedSize(horizontal: false, vertical: true) }
                ForEach(t.statements, id: \.self) { s in VStack(alignment: .leading, spacing: 2) { Text("\u{201c}\(s.text)\u{201d}").font(.system(.callout, design: .serif)); Text(s.note).font(.callout).foregroundStyle(s.lost ? AnyShapeStyle(.folioWarning) : AnyShapeStyle(.secondary)) }.fixedSize(horizontal: false, vertical: true) }
                Text(t.untouched == 1 ? "1 other linked item stays as it is." : "\(t.untouched) other linked items stay as they are.").font(.caption).foregroundStyle(.secondary)
            }
        }
        HStack { Button("Restore") { model.restore() }.disabled(model.without.isEmpty && model.values.isEmpty); Spacer(); Button("Done") { model.stop() }.keyboardShortcut(.cancelAction) }
    }
    private func supposed(_ v: EvidenceReport.Values, _ i: Int, _ model: EvidenceModel) -> some View {
        let key = "\(v.id ?? "")/\(i)", original = i == 0 ? v.firstValue : v.secondValue, name = i == 0 ? v.firstLabel : v.secondLabel
        let text = Binding(get: { model.values[key] ?? original }, set: { if $0 == original { model.values[key] = nil } else if Double($0) != nil { model.values[key] = $0 } })
        return HStack {
            Text(name).font(.callout).frame(width: 110, alignment: .leading).lineLimit(1)
            Slider(value: Binding(get: { Double(text.wrappedValue) ?? 0 }, set: { text.wrappedValue = String(Int($0.rounded())) }), in: 0...100).accessibilityLabel("Supposed value of \(name)").accessibilityValue("\(text.wrappedValue)%")
            TextField("", text: text).multilineTextAlignment(.trailing).frame(width: 52).accessibilityLabel("Supposed value of \(name), percent"); Text("%").foregroundStyle(.secondary)
        }
    }
}
