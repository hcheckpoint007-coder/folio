import SwiftUI

/// Lines of handwriting that were confirmed on the tablet, worked out by the same library with the same words. Trying a
/// value here writes nothing, on this Mac or anywhere.
struct SumsReport: Decodable {
    let lines: [Line]
    struct Line: Decodable, Identifiable { let id, title, says: String; let page: Int; let result, tried: String; let moved: Bool; let why, filled, number, unit: String?; let rests: [String]
        let doubt, cite, label, quote, source: String?; let sourcePage: Int?
        var key: String { title.count == 1 ? title : title.lowercased() } }
}
struct PastReport: Decodable {
    let words: String; let cut: Bool; let doubts: [String]; let moments: [Moment]
    struct Moment: Decodable { let turn, title: String; let at: Double; let was, now: String; let arrived: Bool; let version: String?; let sources: [Source] }
    struct Source: Decodable { let place, quote: String }
}

@MainActor @Observable final class SumsModel {
    @ObservationIgnored weak var workspace: WorkspaceController?
    private(set) var report: SumsReport?
    private(set) var past: PastReport?
    private(set) var problem: String?
    /// What is supposed for each name. Held here only.
    private(set) var trying: [String: String] = [:]
    /// Goes up when the values are put back, so that the fields show the page again.
    private(set) var round = 0
    @ObservationIgnored private var note = ""
    @ObservationIgnored private var hidden = false
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var asked = 0
    private struct Ask { let line: String?; let start: Int }

    /// Nothing read for another note, or while this one was private, stays.
    func load(_ id: String, hidden now: Bool = false) async {
        if note != id || hidden != now { asked += 1; note = id; hidden = now; report = nil; trying = [:]; round += 1; past = nil; problem = nil }
        await run()
    }
    func suppose(_ l: SumsReport.Line, _ text: String) {
        let t = text.trimmingCharacters(in: .whitespaces); let same = Decimal(string: t) == l.number.flatMap { Decimal(string: $0) }
        let next = t.isEmpty || same || Decimal(string: t) == nil ? nil : t
        if trying[l.title] != next { trying[l.title] = next; Task { await run() } }
    }
    func restore() { trying = [:]; round += 1; Task { await run() } }
    private func run() async {
        guard let l = workspace?.library, !note.isEmpty else { return }; turn += 1; let mine = turn, id = note
        let r: SumsReport? = try? await l.call("sums", ["id": .string(id), "trying": .object(trying.mapValues { .string($0) })])
        if mine == turn, id == note { report = r }
    }

    func tell(line: String? = nil, start: Int = 0) {
        guard let l = workspace?.library, !note.isEmpty else { return }; asked += 1; let mine = asked, id = note; problem = nil
        Task {
            await workspace?.inspector.session?.flush()
            var p: [String: JSON] = ["id": .string(id), "start": .string("\(start)")]; if let line { p["line"] = .string(line) }
            do { let r: PastReport = try await l.call("past", .object(p)); if mine == asked, id == note { past = r } }
            catch { if mine == asked, id == note { past = nil; problem = (error as? HelperError)?.message ?? "The earlier versions could not be read." } }
        }
    }
    func close() { asked += 1; past = nil; problem = nil }
}

struct SumsView: View {
    let sums: SumsModel; let note: String
    var body: some View {
        if let r = sums.report, !r.lines.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Caption("Calculations")
                ForEach(r.lines.filter { $0.number == nil }) { l in result(l) }
                let given = r.lines.filter { $0.number != nil }
                if !given.isEmpty {
                    Grid(alignment: .leading, horizontalSpacing: 10, verticalSpacing: 8) { ForEach(given) { Value(line: $0, sums: sums).id("\($0.id)\(sums.round)\($0.number ?? "")") } }
                }
                if !sums.trying.isEmpty { HStack { Text("Only tried. Nothing on the page changes.").font(.callout).foregroundStyle(.secondary); Spacer(); Button("Put Back") { sums.restore() } } }
            }
        }
    }
    /// A result is as doubtful as what it was worked out from.
    private func leaning(_ l: SumsReport.Line) -> String? {
        let bad = sums.report?.lines.filter { l.rests.contains($0.id) && $0.doubt != nil }.map(\.title) ?? []
        return bad.isEmpty ? nil : "It rests on \(bad.formatted(.list(type: .and))), which \(bad.count == 1 ? "needs" : "need") another look."
    }
    private func result(_ l: SumsReport.Line) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            HStack(alignment: .firstTextBaseline) {
                Text(l.title).font(.callout).foregroundStyle(.secondary); Spacer()
                Text(l.moved ? (l.tried.isEmpty ? "No result" : l.tried) : (l.result.isEmpty ? "?" : l.result)).font(.system(.title3, design: .serif)).foregroundStyle(l.moved ? AnyShapeStyle(Color.folioAccent) : l.result.isEmpty ? AnyShapeStyle(.folioWarning) : AnyShapeStyle(.primary)).textSelection(.enabled)
            }.accessibilityElement(children: .ignore).accessibilityLabel(l.title).accessibilityValue(l.moved ? "If so, \(l.tried.isEmpty ? "no result" : l.tried). The page says \(l.result)" : l.result.isEmpty ? "no result" : l.result)
            Text(l.says + (l.filled.map { "  =  \($0)" } ?? "")).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            if l.moved, !l.result.isEmpty { Text("The page says \(l.result).").font(.caption).foregroundStyle(.secondary) }
            ForEach([l.why, l.doubt, leaning(l)].compactMap { $0 }, id: \.self) { Text($0).font(.callout).foregroundStyle(.folioWarning).fixedSize(horizontal: false, vertical: true) }
            Button("How This Changed") { sums.tell(line: l.id) }.buttonStyle(.link).font(.callout).accessibilityLabel("How \(l.title) changed")
        }
    }
    private struct Value: View { let line: SumsReport.Line; let sums: SumsModel; @State private var text: String
        /// It starts with the number on the page, so that appearing is not taken for typing.
        init(line: SumsReport.Line, sums: SumsModel) { self.line = line; self.sums = sums; _text = State(initialValue: sums.trying[line.title] ?? line.number ?? "") }
        var body: some View {
            GridRow {
                VStack(alignment: .leading, spacing: 1) {
                    Text(line.title)
                    if let c = line.cite { Text("\(c), p. \(line.label ?? "")").font(.caption).foregroundStyle(.secondary).help(line.quote ?? "") }
                    if let d = line.doubt { Text(d).font(.caption).foregroundStyle(.folioWarning).fixedSize(horizontal: false, vertical: true) }
                }
                TextField("", text: $text).multilineTextAlignment(.trailing).frame(width: 84).accessibilityLabel("Try another number for \(line.title)").onChange(of: text) { sums.suppose(line, text) }
                Text(line.unit ?? "").foregroundStyle(.secondary)
            }
        }
    }
}

/// How a sentence or a line came to say what it says. Today's doubts stand apart from what was written then.
struct PastView: View {
    let past: PastReport?; let problem: String?; let sums: SumsModel
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Button { sums.close() } label: { Label("Back", systemImage: "chevron.left") }.buttonStyle(.link)
            if let p = past {
                Text("\u{201c}\(p.words)\u{201d}").font(.system(.title3, design: .serif)).fixedSize(horizontal: false, vertical: true).textSelection(.enabled)
                if p.doubts.isEmpty { Text("Today: nothing Folio checks speaks against it.").font(.callout).foregroundStyle(.secondary) }
                else { VStack(alignment: .leading, spacing: 4) { Caption("Today"); ForEach(p.doubts, id: \.self) { Text($0).font(.callout).foregroundStyle(.folioWarning).fixedSize(horizontal: false, vertical: true) } } }
                Caption("How it came to this")
                ForEach(p.moments.indices, id: \.self) { i in let m = p.moments[i]
                    VStack(alignment: .leading, spacing: 4) {
                        Divider()
                        (Text(m.title).bold() + Text(m.at > 0 ? "  " + Date(timeIntervalSince1970: m.at / 1000).formatted(date: .abbreviated, time: .shortened) : "") + Text(m.arrived ? ", from another device" : "")).font(.caption).foregroundStyle(.secondary).accessibilityAddTraits(.isHeader)
                        if !["sourced", "unsourced"].contains(m.turn) {
                            if !m.was.isEmpty { Text(m.was).strikethrough().font(.system(.callout, design: .serif)).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true).accessibilityLabel("Before: \(m.was)") }
                            Text(m.now).font(.system(.body, design: .serif)).fixedSize(horizontal: false, vertical: true).accessibilityLabel(m.was.isEmpty ? m.now : "After: \(m.now)")
                        }
                        if m.turn == "written", m.sources.isEmpty { Text("Without a source.").font(.caption).foregroundStyle(.secondary) }
                        ForEach(m.sources.indices, id: \.self) { j in let s = m.sources[j]; if !s.quote.isEmpty, m.turn != "edition" { Quotation(s.quote) }; Text(s.place).font(.caption).foregroundStyle(.secondary) }
                    }
                }
                if p.moments.contains(where: { $0.turn != "confirmed" && $0.turn != "value" }) { Text("Earlier words are found by how alike they are and by their sources.").font(.caption).foregroundStyle(.secondary) }
                if p.cut { Text("This note has more versions than are read here.").font(.caption).foregroundStyle(.secondary) }
            } else if let problem { Text(problem).foregroundStyle(.secondary) }
        }
    }
}
