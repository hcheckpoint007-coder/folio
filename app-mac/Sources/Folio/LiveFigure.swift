import Charts
import SwiftUI

/// A figure as the library process worked it out. This side draws it and passes on what a person changes; it calculates nothing.
struct LiveFigure: Decodable, Equatable {
    struct Control: Decodable, Equatable, Identifiable { let name, label, exact: String; let value, low, high, step: Double; var id: String { name }; var title: String { label.count == 1 ? label : label.prefix(1).uppercased() + label.dropFirst() } }
    struct Track: Decodable, Equatable { let name: String; let x: [Double]; let y: [Double?] }
    struct Mark: Decodable, Equatable { let x, y: Double; let words: String }
    struct Axis: Decodable, Equatable { let low, high: Double; let words: String; let ticks: [Double]; let labels: [String]; func label(_ v: Double) -> String { ticks.firstIndex { abs($0 - v) < 1e-9 * max(1, abs(v)) }.map { labels[$0] } ?? "" } }
    struct Line: Decodable, Equatable { let text: String; let moved, limit: Bool }
    let kind, title, offer, text, spoken: String; let percent, zooms: Bool; let math: MathTree?; let controls: [Control]; let tracks: [Track]; let marks: [Mark]; let names: [String]; let across, up: Axis; let table: [[String]]; let says: [Line]
}

/// Where a figure asks for its numbers, and where it keeps the values a person chose.
struct LiveHost {
    let work: ([String: JSON]) async throws -> LiveFigure
    var keep: ((_ block: Int, _ figure: LiveFigure) -> Void)?
}
private struct LiveHostKey: EnvironmentKey { static let defaultValue: LiveHost? = nil }
extension EnvironmentValues { var liveHost: LiveHost? { get { self[LiveHostKey.self] } set { self[LiveHostKey.self] = newValue } } }

/// Moving a slider works everything out again on this Mac. Nothing is sent, and nothing is saved until the values are kept.
struct LiveFigureView: View {
    let start: LiveFigure, block: Int
    @Environment(\.liveHost) private var host
    @State private var now: LiveFigure?
    @State private var drafts: [String: String] = [:]
    @State private var slides: [String: Double] = [:]
    @State private var ends: [String: ClosedRange<Double>] = [:]
    @State private var trouble: String?
    @State private var numbers = false
    @State private var all = false
    @State private var asked = 0
    @State private var waiting: [String: JSON]?
    @State private var busy = false
    @FocusState private var field: String?
    private var live: LiveFigure { now ?? start }
    private var other: Bool { live.text != start.text }
    private var first: [LiveFigure.Control] { let c = live.controls.filter { $0.name != "from" && $0.name != "to" }; return c.count > 4 ? [] : c }
    private var rest: [LiveFigure.Control] { live.controls.filter { c in !first.contains { $0.name == c.name } } }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !live.title.isEmpty { Text(live.title).font(.callout) }
            if let m = live.math { MathView(tree: m, spoken: live.offer) }
            LivePicture(d: live)
            VStack(alignment: .leading, spacing: 4) { ForEach(Array(live.says.enumerated()), id: \.offset) { _, l in Text(l.moved ? "Now: \(l.text)" : l.text).font(.callout.weight(l.moved ? .semibold : .regular)).foregroundStyle(l.limit ? AnyShapeStyle(.secondary) : AnyShapeStyle(.primary)).fixedSize(horizontal: false, vertical: true) } }.textSelection(.enabled)
            if host != nil {
                ForEach(first) { row($0) }
                if let trouble { Label(trouble, systemImage: "exclamationmark.triangle").font(.callout).foregroundStyle(.folioDanger).fixedSize(horizontal: false, vertical: true) }
                HStack {
                    if live.zooms { Button { ask(["zoom": "in"]) } label: { Image(systemName: "plus.magnifyingglass") }.help("Zoom In").accessibilityLabel("Zoom in"); Button { ask(["zoom": "out"]) } label: { Image(systemName: "minus.magnifyingglass") }.help("Zoom Out").accessibilityLabel("Zoom out") }
                    if other { Button("Reset") { now = nil; drafts = [:]; slides = [:]; trouble = nil; asked += 1; waiting = nil }; if let keep = host?.keep { Button("Keep These Values") { keep(block, live) } } }
                }.controlSize(.small)
                if !rest.isEmpty { DisclosureGroup(live.kind == "graph" ? "Change the Axis" : "Change the Values", isExpanded: $all) { VStack(spacing: 6) { ForEach(rest) { row($0) } }.padding(.top, 4) }.font(.callout) }
            }
            DisclosureGroup("Show the Numbers", isExpanded: $numbers) { ScrollView(.horizontal) { Grid(alignment: .trailing, horizontalSpacing: 14, verticalSpacing: 4) { ForEach(Array(live.table.enumerated()), id: \.offset) { i, r in GridRow { ForEach(Array(r.enumerated()), id: \.offset) { k, t in Text(t).gridColumnAlignment(k == 0 ? .leading : .trailing).foregroundStyle(i == 0 ? AnyShapeStyle(.secondary) : AnyShapeStyle(.primary)) } } } }.font(.callout).monospacedDigit().textSelection(.enabled).padding(.top, 4) } }.font(.callout)
        }.onChange(of: start.text) { now = nil; drafts = [:]; slides = [:]; trouble = nil }
    }
    private func row(_ c: LiveFigure.Control) -> some View {
        let range = range(c)
        return HStack(spacing: 8) {
            Text(c.title).font(.callout).frame(width: c.label.count < 4 ? 22 : 108, alignment: .leading).lineLimit(2).accessibilityHidden(true)
            Slider(value: Binding(get: { slides[c.name] ?? c.value }, set: { v in let s = (((v - range.lowerBound) / c.step).rounded() * c.step + range.lowerBound); slides[c.name] = s; ask(["name": .string(c.name), "value": .string(Self.written(s))]) }), in: range) { on in if !on { slides[c.name] = nil } }
                .controlSize(.small).accessibilityLabel(c.title).accessibilityValue(c.exact)
            TextField(c.title, text: Binding(get: { field == c.name ? drafts[c.name] ?? c.exact : c.exact }, set: { drafts[c.name] = $0 })).labelsHidden().multilineTextAlignment(.trailing).frame(width: 62).focused($field, equals: c.name).accessibilityLabel("\(c.title), exact value")
                .onSubmit { typed(c) }.onChange(of: field) { old, _ in if old == c.name { typed(c) } }
        }
    }
    /// The ends stay where they were drawn unless the value lies outside them, so the handle does not run from the pointer.
    private func range(_ c: LiveFigure.Control) -> ClosedRange<Double> { let first = start.controls.first { $0.name == c.name } ?? c; let low = min(first.low, c.value), high = max(first.high, c.value); return low < high ? low...high : low...(low + 1) }
    private func typed(_ c: LiveFigure.Control) { guard let t = drafts[c.name], t != c.exact else { return }; drafts[c.name] = nil; ask(["name": .string(c.name), "value": .string(t)]) }
    static func written(_ v: Double) -> String { let t = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), v); return t.contains(".") ? String(t.reversed().drop { $0 == "0" }.reversed()).trimmingCharacters(in: CharacterSet(charactersIn: ".")) : t }

    /// One at a time, and of those that come while it works only the last.
    private func ask(_ change: [String: JSON]) {
        guard let host else { return }; if busy { waiting = change; return }; busy = true; let n = asked
        var p = change; p["kind"] = .string(start.kind); p["text"] = .string(start.text); p["now"] = .string(live.text)
        Task { do { let x = try await host.work(p); if n == asked { now = x; trouble = nil } } catch { if n == asked { trouble = (error as? HelperError)?.message ?? error.localizedDescription } }; busy = false; if let w = waiting { waiting = nil; ask(w) } }
    }
}

/// The picture: a curve with its notable points, or bars beside each other. The same is said in words and stands in a table.
struct LivePicture: View {
    let d: LiveFigure
    private func shade(_ i: Int) -> AnyShapeStyle { [AnyShapeStyle(Color.folioAccent), AnyShapeStyle(Color.primary.opacity(0.28)), AnyShapeStyle(Color.primary.opacity(0.7)), AnyShapeStyle(Color.folioAccent.opacity(0.45)), AnyShapeStyle(Color.primary.opacity(0.15))][i % 5] }
    private func words(_ v: Double) -> String { let t = abs(v) < 1e-9 ? "0" : v.formatted(.number.precision(.significantDigits(1...4)).locale(Locale(identifier: "en_US_POSIX"))); return t.replacingOccurrences(of: "-", with: "\u{2212}") + (d.percent ? "%" : "") }
    private struct Dot: Identifiable { let id: Int; let x, y: Double }
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if !d.up.words.isEmpty { Text(d.up.words).font(.caption).foregroundStyle(.secondary) }
            Chart {
                if d.names.isEmpty {
                    if d.up.low <= 0, d.up.high >= 0 { RuleMark(y: .value("", 0)).lineStyle(StrokeStyle(lineWidth: 1)).foregroundStyle(.secondary) }
                    if d.across.low <= 0, d.across.high >= 0 { RuleMark(x: .value("", 0)).lineStyle(StrokeStyle(lineWidth: 1)).foregroundStyle(.secondary) }
                    ForEach(dots) { LineMark(x: .value(d.across.words, $0.x), y: .value(d.up.words, $0.y)).lineStyle(StrokeStyle(lineWidth: 2.5, lineJoin: .round)).foregroundStyle(Color.folioAccent) }
                    ForEach(Array(d.marks.enumerated()), id: \.offset) { _, m in PointMark(x: .value("", m.x), y: .value("", m.y)).symbolSize(44).foregroundStyle(Color.folioAccent).annotation(position: .automatic, spacing: 3, overflowResolution: .init(x: .fit(to: .plot), y: .fit(to: .plot))) { Text(m.words).font(.caption) } }
                } else {
                    ForEach(Array(d.tracks.enumerated()), id: \.offset) { k, t in ForEach(Array(t.y.enumerated()), id: \.offset) { i, v in if let v { BarMark(x: .value("", d.names[i]), y: .value("", v)).position(by: .value("", t.name)).foregroundStyle(shade(k)).annotation(position: .top, spacing: 2) { Text(words((v * 10).rounded() / 10)).font(.caption2).monospacedDigit() } } } }
                }
            }
            .modifier(CurveScale(d: d)).chartYScale(domain: d.up.low...d.up.high).chartYAxis { AxisMarks(position: .leading, values: d.up.ticks) { v in AxisGridLine(); AxisValueLabel { if let x = v.as(Double.self) { Text(d.up.label(x) + (d.percent ? "%" : "")) } } } }
            .chartLegend(.hidden).frame(height: 210)
            if d.tracks.count > 1 { HStack(spacing: 14) { ForEach(Array(d.tracks.enumerated()), id: \.offset) { k, t in HStack(spacing: 5) { RoundedRectangle(cornerRadius: 2).fill(shade(k)).frame(width: 14, height: 10); Text(t.name).font(.caption) } } } }
        }.accessibilityElement(children: .ignore).accessibilityLabel((d.names.isEmpty ? "Graph. " : "Bar chart. ") + d.spoken)
    }
    private var dots: [Dot] { guard let t = d.tracks.first else { return [] }; return zip(t.x, t.y).enumerated().compactMap { i, p in p.1.map { Dot(id: i, x: p.0, y: $0) } } }
    private struct CurveScale: ViewModifier { let d: LiveFigure
        func body(content: Content) -> some View { if d.names.isEmpty { content.chartXScale(domain: d.across.low...d.across.high).chartXAxis { AxisMarks(values: d.across.ticks) { v in AxisGridLine(); AxisValueLabel { if let x = v.as(Double.self) { Text(d.across.label(x)) } } } }.clipped() } else { content.chartXAxis { AxisMarks { AxisValueLabel() } } } } }
}
