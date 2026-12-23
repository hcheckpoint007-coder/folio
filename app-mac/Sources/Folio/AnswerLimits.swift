import SwiftUI

/// How far Folio may go for an answer, what it may cost, and what it did cost. Nothing here contacts a service.
struct AnswerLimits: View {
    struct State: Decodable { struct Reach: Decodable, Identifiable { let id, title, says: String }; struct Row: Decodable, Identifiable { let id, route, model, cost: String; let at: Double; let input, output: Int?; let ms: Double? }
        let reach: String; let reaches: [Reach]; let one, month: Double?; let monthText, spent: String?; let answers: Int; let record: [Row] }
    let library: Library
    let close: () -> Void
    @SwiftUI.State private var state: State?
    @SwiftUI.State private var one = 0.25
    @SwiftUI.State private var month = 5.0
    @SwiftUI.State private var asks: String?
    var body: some View {
        VStack(spacing: 0) {
            Form {
                if let s = state {
                    Section("How far Folio may go") { Picker("Reach", selection: Binding(get: { s.reach }, set: { set(["reach": .string($0)]) })) { ForEach(s.reaches) { r in VStack(alignment: .leading) { Text(r.title); Text(r.says).font(.caption).foregroundStyle(.secondary) }.tag(r.id) } }.pickerStyle(.radioGroup).labelsHidden() }
                    Section { TextField("Most for one request", value: $one, format: .currency(code: "USD")); TextField("Most for a month", value: $month, format: .currency(code: "USD"))
                    } header: { Text("What it may cost") } footer: { Text(s.spent.map { "\($0) of \(s.monthText ?? "") is used or set aside this month. Plans you already pay for are not counted here." } ?? "The record of requests can\u{2019}t be read, so nothing that costs money is sent. Clear it to begin again.").foregroundStyle(.secondary) }
                    Section { if s.record.isEmpty { Text("Nothing has been sent yet.").foregroundStyle(.secondary) }
                        ForEach(s.record.prefix(30)) { r in LabeledContent { Text(r.cost) } label: { Text(r.model.isEmpty ? r.route : "\(r.route) \u{00b7} \(r.model)").lineLimit(1); Text(Date(timeIntervalSince1970: r.at / 1000).formatted(date: .abbreviated, time: .shortened) + (r.input.map { " \u{00b7} \($0) in, \(r.output ?? 0) out" } ?? "")).font(.caption).foregroundStyle(.secondary) } }
                        HStack { Button("Clear the Record\u{2026}") { asks = "record" }; Button("Clear \(s.answers) Saved Answers\u{2026}") { asks = "answers" }.disabled(s.answers == 0) }
                    } header: { Text("Record of requests") } footer: { Text("Answers are kept on this Mac so that opening one again costs nothing. Neither they nor this record are synced, exported or backed up.").foregroundStyle(.secondary) }
                } else { ProgressView() }
            }.formStyle(.grouped)
            HStack { Spacer(); Button("Done") { if let o = state?.one, let m = state?.month, o != one || m != month { set(["one": .string("\(max(0, one))"), "month": .string("\(max(0, month))")]) }; close() }.keyboardShortcut(.defaultAction) }.padding(14)
        }.frame(width: 460, height: 560).onAppear { set([:]) }
            .confirmationDialog(asks == "answers" ? "Clear the saved answers?" : "Clear the record of requests?", isPresented: Binding(get: { asks != nil }, set: { if !$0 { asks = nil } })) { Button("Clear", role: .destructive) { if let a = asks { set(["clear": .string(a)]) } } } message: { Text(asks == "answers" ? "What you kept in your notes stays there. This can\u{2019}t be undone." : "What this month has cost stays as one line, so your limit still holds.") }
    }
    private func set(_ p: [String: JSON]) { Task { if let s: State = try? await library.call("aiLimits", .object(p)) { if state == nil { one = s.one ?? one; month = s.month ?? month }; state = s } } }
}
