import AppKit

/// F1 on the Mac: text or a link the person pastes or drops becomes an Inbox note, after a preview.
/// The clipboard is read only when the command is chosen. Nothing is fetched or opened.
private struct CaptureParts: Decodable { let title: String; let quote: String; let url: String?; let `private`: Bool }

extension WorkspaceController {
    @objc func pasteAsNote(_ sender: Any?) {
        let board = NSPasteboard.general
        if let files = board.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL], !files.isEmpty {
            importFiles(files, into: .project(Preferences.inbox)); return
        }
        guard let text = Self.sharedText(board) else {
            if let picture = ImagePaper.pasted(board) { capture(picture: picture, into: Preferences.inbox) } else { NSSound.beep() }
            return
        }
        capture(text, into: Preferences.inbox)
    }

    /// Plain text, or a web link on its own, from a pasteboard. Files are handled as imports instead.
    static func sharedText(_ board: NSPasteboard) -> String? {
        if let s = board.string(forType: .string), !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return s }
        if let url = (board.readObjects(forClasses: [NSURL.self]) as? [URL])?.first, !url.isFileURL { return url.absoluteString }
        return nil
    }

    func capture(_ text: String, into project: String) {
        Task { [weak self] in
            guard let self else { return }
            let parts: CaptureParts
            do { parts = try await library.call("captureParts", ["text": .string(text), "project": .string(project)]) }
            catch { inspector.flash((error as? HelperError)?.message ?? "Nothing to save."); return }
            guard let window = view.window else { return }
            let alert = NSAlert()
            alert.messageText = parts.quote.isEmpty ? "Save Link" : "Save Passage"
            let quote = parts.quote.count > 400 ? String(parts.quote.prefix(400)) + "\u{2026}" : parts.quote
            alert.informativeText = [quote.isEmpty ? nil : "\u{201c}\(quote)\u{201d}",
                parts.url.map { "Source: \($0)" } ?? "No source link was shared.",
                "Saves in \(project). " + (parts.private ? "Private project: stays on this Mac, out of sync and shared exports." : "Syncs to your paired devices.")]
                .compactMap { $0 }.joined(separator: "\n\n")
            let title = NSTextField(string: parts.title); title.placeholderString = "Title"; title.setAccessibilityLabel("Title")
            let own = NSTextField(string: ""); own.placeholderString = "Your observation (optional)"; own.setAccessibilityLabel("Your observation")
            let stack = NSStackView(views: [title, own]); stack.orientation = .vertical; stack.alignment = .leading; stack.spacing = 8
            stack.frame = NSRect(x: 0, y: 0, width: 320, height: 56)
            [title, own].forEach { $0.widthAnchor.constraint(equalToConstant: 320).isActive = true }
            alert.accessoryView = stack
            alert.addButton(withTitle: "Save"); alert.addButton(withTitle: "Cancel")
            alert.window.initialFirstResponder = own
            guard await alert.beginSheetModal(for: window) == .alertFirstButtonReturn else { return }
            do {
                let saved: NoteDocument = try await library.call("capture", ["text": .string(text), "project": .string(project),
                    "title": .string(title.stringValue), "observation": .string(own.stringValue)])
                library.adopt(saved)
                select([saved.id], at: nil)
                inspector.flash("Saved to \(project)")
            } catch { inspector.flash((error as? HelperError)?.message ?? "Not saved.") }
        }
    }
}
