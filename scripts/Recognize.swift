import Foundation
import Vision

// No filenames, URLs or commands are accepted. Input is the rendered page, output is derived UTF-8.
do {
    let page = FileHandle.standardInput.readDataToEndOfFile()
    guard !page.isEmpty && page.count <= 32 * 1024 * 1024 else { exit(2) }
    let request = VNRecognizeTextRequest()
    request.recognitionLevel = .accurate
    request.usesLanguageCorrection = true
    if #available(macOS 13, *) { request.automaticallyDetectsLanguage = true }
    try VNImageRequestHandler(data: page, options: [:]).perform([request])
    let lines = request.results?.compactMap { observation in observation.topCandidates(1).first?.string } ?? []
    FileHandle.standardOutput.write(Data(lines.joined(separator: "\n").utf8))
} catch {
    FileHandle.standardError.write(Data("Page recognition failed.\n".utf8))
    exit(1)
}
