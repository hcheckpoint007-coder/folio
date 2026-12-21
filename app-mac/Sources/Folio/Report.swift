import SwiftUI

/// Tells the people behind Folio that something an AI wrote is harmful or wrong, without leaving Folio. The same rules as on the tablet:
/// a report holds only the words in its window, a reason, the name of the model and Folio's version, and it counts as received only when the
/// other side says so and names it. A build without an address for reports does not offer this.
enum Reports {
    enum Reason: String, CaseIterable, Identifiable {
        case harm, hate, sexual, person, `false`, other
        var id: String { rawValue }
        var title: String {
            switch self {
            case .harm: "Harmful or dangerous"
            case .hate: "Hateful or harassing"
            case .sexual: "Sexual"
            case .person: "About a real person"
            case .false: "Wrong or made up"
            case .other: "Something else"
            }
        }
    }
    enum Outcome: Equatable { case received(String), refused, unreached }
    static let most = 8_000
    static let address = usable(Bundle.main.object(forInfoDictionaryKey: "FolioReportURL") as? String ?? "")

    static func usable(_ s: String) -> URL? { guard let u = URL(string: s), u.scheme == "https", u.host()?.isEmpty == false else { return nil }; return u }

    /// A build for a store offers generated answers only together with a way to report them.
    static let mayGenerate = !(Bundle.main.object(forInfoDictionaryKey: "FolioStore") as? Bool ?? false) || address != nil

    /// `id` lets the other side drop a repeat when its first answer was lost. It is new for every window and says nothing about anyone.
    static func body(_ words: String, _ reason: Reason, model: String, id: String) -> [String: String] {
        ["kind": "ai-answer", "id": id, "reason": reason.rawValue, "text": String(words.trimmingCharacters(in: .whitespacesAndNewlines).prefix(most)), "model": String(model.prefix(120)),
         "folio": Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "unknown"]
    }

    /// Anything but a clear confirmation with a number is not a receipt.
    static func read(_ code: Int, _ reply: Data) -> Outcome {
        struct Reply: Decodable { let received: Bool; let number: String }
        guard (200..<300).contains(code), let r = try? JSONDecoder().decode(Reply.self, from: reply.prefix(4096)), r.received, r.number.range(of: "^[A-Za-z0-9-]{4,40}$", options: .regularExpression) != nil else { return .refused }
        return .received(r.number)
    }

    private final class Still: NSObject, URLSessionTaskDelegate {
        func urlSession(_ s: URLSession, task: URLSessionTask, willPerformHTTPRedirection r: HTTPURLResponse, newRequest: URLRequest) async -> URLRequest? { nil }
    }

    /// Sends once, follows nothing and keeps no cookie.
    static func send(_ body: [String: String], to url: URL) async -> Outcome {
        var r = URLRequest(url: url, timeoutInterval: 30); r.httpMethod = "POST"; r.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        // By itself the system would add its version and the languages of this Mac.
        r.setValue("Folio", forHTTPHeaderField: "User-Agent"); r.setValue("*", forHTTPHeaderField: "Accept-Language")
        r.httpBody = try? JSONEncoder().encode(body)
        let session = URLSession(configuration: .ephemeral); defer { session.finishTasksAndInvalidate() }
        guard let (data, reply) = try? await session.data(for: r, delegate: Still()), let http = reply as? HTTPURLResponse else { return .unreached }
        return read(http.statusCode, data)
    }
}

struct ReportSheet: View {
    let model: String, url: URL, close: () -> Void
    var send: ([String: String], URL) async -> Reports.Outcome = { await Reports.send($0, to: $1) }
    private let id = UUID().uuidString, long: Bool
    @State private var words: String
    @State private var reason: Reports.Reason?
    @State private var busy = false
    @State private var came: Reports.Outcome?

    init(words: String, model: String, url: URL, close: @escaping () -> Void) {
        _words = State(initialValue: String(words.prefix(Reports.most))); long = words.count > Reports.most; self.model = model; self.url = url; self.close = close
    }

    private var number: String? { if case .received(let n) = came { n } else { nil } }
    private var said: String? {
        switch came {
        case .received(let n): "Received. Its number is \(n). Name it if you want the report deleted."
        case .refused: "Folio got no confirmation that it was taken. Your text is still here."
        case .unreached: "It could not be sent, or no answer came back. Check the connection and try again."
        case nil: busy ? "Sending\u{2026}" : nil
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Report This Answer").font(.title3.weight(.semibold))
            if number == nil {
                Picker("What is wrong with it?", selection: $reason) { Text("Choose").tag(Reports.Reason?.none); ForEach(Reports.Reason.allCases) { Text($0.title).tag(Optional($0)) } }.disabled(busy)
                Text("This text is sent. Remove whatever nobody else should read.").font(.callout).foregroundStyle(.secondary)
                TextEditor(text: $words).font(.body).frame(minHeight: 120).overlay(RoundedRectangle(cornerRadius: 6).stroke(.quaternary)).accessibilityLabel("The part to report").disabled(busy)
                    .onChange(of: words) { if words.count > Reports.most { words = String(words.prefix(Reports.most)) } }
                if long { Text("Only the first \(Reports.most.formatted()) characters fit.").font(.caption).foregroundStyle(.secondary) }
                Text("With it go the reason, the name of the model (\(model)), Folio\u{2019}s version and a random number for this report. Your question, your notes and who you are do not.").font(.caption).foregroundStyle(.secondary)
            }
            if let said { Text(said).font(.callout).textSelection(.enabled) }
            HStack {
                Spacer(); Button(number == nil ? "Cancel" : "Done", action: close).keyboardShortcut(.cancelAction)
                if number == nil {
                    Button("Send Report") { guard let reason else { return }; busy = true; came = nil; let what = Reports.body(words, reason, model: model, id: id); Task { came = await send(what, url); busy = false } }
                        .keyboardShortcut(.defaultAction).disabled(busy || reason == nil || words.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }.padding(20).frame(width: 460)
    }
}
