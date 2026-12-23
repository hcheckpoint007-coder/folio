import AppKit
import ImageIO
import UniformTypeIdentifiers

/// A picture becomes a one-page paper, as on the tablet. Its pixels are drawn again, turned the way they are shown,
/// so the place, camera and dates stored in the file do not come along. The same limits as the tablet's share sheet.
enum ImagePaper {
    static let extensions: Set<String> = ["png", "jpg", "jpeg", "heic", "heif", "webp", "gif", "tif", "tiff"]
    static let maxBytes = 25 * 1024 * 1024, maxPixels = 50_000_000, longSide = 4096
    struct Refused: LocalizedError { let errorDescription: String? }

    /// Writes the picture in `data` as a one-page PDF. Nothing is left at `url` when it cannot.
    /// A picture too large to take is refused by its size, before it is read into memory.
    static func data(_ file: URL) throws -> Data {
        guard (try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) <= maxBytes else { throw Refused(errorDescription: "The image is larger than 25 MB.") }
        return try Data(contentsOf: file)
    }
    static func write(_ data: Data, to url: URL) throws {
        guard data.count <= maxBytes else { throw Refused(errorDescription: "The image is larger than 25 MB.") }
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let p = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = p[kCGImagePropertyPixelWidth] as? Int, let h = p[kCGImagePropertyPixelHeight] as? Int, w > 0, h > 0
        else { throw Refused(errorDescription: "This file is not an image Folio can read.") }
        guard w <= maxPixels / h else { throw Refused(errorDescription: "The image has more than 50 million pixels.") }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: min(longSide, max(w, h))]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { throw Refused(errorDescription: "This file is not an image Folio can read.") }
        // On white paper, and as JPEG inside the PDF: a photo stays a few megabytes instead of tens.
        guard let sheet = CGContext(data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                    bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { throw Refused(errorDescription: "The image could not be drawn.") }
        let all = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        sheet.setFillColor(CGColor(gray: 1, alpha: 1)); sheet.fill(all); sheet.draw(image, in: all)
        let jpeg = NSMutableData()
        guard let flat = sheet.makeImage(), let out = CGImageDestinationCreateWithData(jpeg, UTType.jpeg.identifier as CFString, 1, nil) else { throw Refused(errorDescription: "The image could not be drawn.") }
        CGImageDestinationAddImage(out, flat, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
        guard CGImageDestinationFinalize(out), let provider = CGDataProvider(data: jpeg),
              let small = CGImage(jpegDataProviderSource: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent) else { throw Refused(errorDescription: "The image could not be drawn.") }
        let scale = 842 / CGFloat(max(image.width, image.height))
        var page = CGRect(x: 0, y: 0, width: max(1, CGFloat(image.width) * scale), height: max(1, CGFloat(image.height) * scale))
        guard let pdf = CGContext(url as CFURL, mediaBox: &page, nil) else { throw Refused(errorDescription: "The image could not be saved. Check free space.") }
        pdf.beginPDFPage(nil); pdf.draw(small, in: page); pdf.endPDFPage(); pdf.closePDF()
    }

    /// A picture on a pasteboard that is not also text or a file: a screenshot, or Copy Image in a browser.
    static func pasted(_ board: NSPasteboard) -> Data? {
        for type in [NSPasteboard.PasteboardType.png, .init(UTType.jpeg.identifier), .init(UTType.heic.identifier), .tiff] { if let d = board.data(forType: type) { return d } }
        return nil
    }
}

extension WorkspaceController {
    /// Makes papers of picture files and imports them like any PDF. The temporary files are gone afterwards.
    /// Each picture is read when its turn comes and let go before the next, however many are dropped at once.
    func importPictures(_ files: [(name: String, read: @Sendable () throws -> Data)], into project: String) {
        perform { [self] in
            let folder = FileManager.default.temporaryDirectory.appending(path: "folio-images-\(UUID().uuidString)", directoryHint: .isDirectory)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: folder) }
            var last: String?, failed: [String] = []
            for (i, f) in files.enumerated() {
                let clean = f.name.components(separatedBy: CharacterSet(charactersIn: "/:")).joined(separator: "-").trimmingCharacters(in: .whitespacesAndNewlines)
                let url = folder.appending(path: "\(i)", directoryHint: .isDirectory).appending(path: String((clean.isEmpty ? "Image" : clean).prefix(120)) + ".pdf")
                do {
                    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                    let read = f.read
                    try await Task.detached { try autoreleasepool { try ImagePaper.write(try read(), to: url) } }.value
                    let r: Imported = try await library.call("import", ["path": .string(url.path), "project": .string(project)], timeout: 600)
                    last = r.id ?? last
                } catch { failed.append("\(f.name): \((error as? HelperError)?.message ?? error.localizedDescription)") }
            }
            library.adopt(try await library.call("library") as LibrarySnapshot)
            if let last { open(last) }
            if !failed.isEmpty { Prompt.tell(failed.count == 1 ? "One image was not added" : "\(failed.count) images were not added", failed.joined(separator: "\n"), in: view.window) }
        }
    }

    /// A pasted picture has no name and no place yet, so it is shown before it is saved.
    func capture(picture: Data, into project: String) {
        guard let window = view.window, let image = NSImage(data: picture) else { inspector.flash("This is not an image Folio can read."); return }
        let alert = NSAlert(); alert.messageText = "Save Image"
        let shared = library.protected.contains(project)
        alert.informativeText = "Saved in \(project) as a one-page paper. Place and camera details in the image are not kept. " + (shared ? "Private project: stays on this Mac, out of sync and shared exports." : "Syncs to your paired devices.")
        let title = NSTextField(string: "Pasted image"); title.setAccessibilityLabel("Title"); title.widthAnchor.constraint(equalToConstant: 320).isActive = true
        let preview = NSImageView(image: image); preview.imageScaling = .scaleProportionallyDown; preview.setAccessibilityLabel("The image to save")
        preview.widthAnchor.constraint(equalToConstant: 320).isActive = true; preview.heightAnchor.constraint(equalToConstant: 180).isActive = true
        let stack = NSStackView(views: [preview, title]); stack.orientation = .vertical; stack.spacing = 8; stack.frame = NSRect(x: 0, y: 0, width: 320, height: 214)
        alert.accessoryView = stack; alert.addButton(withTitle: "Save"); alert.addButton(withTitle: "Cancel"); alert.window.initialFirstResponder = title
        alert.beginSheetModal(for: window) { [self] in if $0 == .alertFirstButtonReturn { importPictures([(title.stringValue, { picture })], into: project) } }
    }
}
