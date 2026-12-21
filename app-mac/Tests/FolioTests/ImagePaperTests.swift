import XCTest
import PDFKit
import ImageIO
import UniformTypeIdentifiers
@testable import Folio

@MainActor final class ImagePaperTests: XCTestCase {
    private var url: URL!
    override func setUp() { url = FileManager.default.temporaryDirectory.appending(path: "folio-image-\(UUID().uuidString).pdf") }
    override func tearDown() { try? FileManager.default.removeItem(at: url) }

    /// A picture that is red on its left half as stored, with the place and turn a phone would add.
    private func photo(_ w: Int, _ h: Int, orientation: Int = 1, type: UTType = .jpeg) -> Data {
        let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        c.setFillColor(CGColor(gray: 1, alpha: 1)); c.fill(CGRect(x: 0, y: 0, width: w, height: h)); c.setFillColor(CGColor(srgbRed: 1, green: 0, blue: 0, alpha: 1)); c.fill(CGRect(x: 0, y: 0, width: w / 2, height: h))
        let data = NSMutableData(); let out = CGImageDestinationCreateWithData(data, type.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(out, c.makeImage()!, [kCGImagePropertyOrientation: orientation, kCGImagePropertyGPSDictionary: [kCGImagePropertyGPSLatitude: 17.385, kCGImagePropertyGPSLatitudeRef: "N"],
            kCGImagePropertyTIFFDictionary: [kCGImagePropertyTIFFModel: "SecretCam 9"]] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(out)); return data as Data
    }
    private func isRed(_ p: PDFPage, _ x: CGFloat, _ y: CGFloat) -> Bool {
        let rep = NSBitmapImageRep(cgImage: p.thumbnail(of: NSSize(width: 200, height: 200), for: .mediaBox).cgImage(forProposedRect: nil, context: nil, hints: nil)!)
        let c = rep.colorAt(x: Int(x * CGFloat(rep.pixelsWide - 1)), y: Int(y * CGFloat(rep.pixelsHigh - 1)))!.usingColorSpace(.sRGB)!
        return c.redComponent > 0.8 && c.greenComponent < 0.3
    }

    func testAPhotoBecomesOnePageTheRightWayUpWithoutItsPlaceOrCamera() throws {
        let data = photo(1200, 800, orientation: 6); XCTAssertNotNil(data.range(of: Data("SecretCam 9".utf8)))
        try ImagePaper.write(data, to: url)
        let doc = try XCTUnwrap(PDFDocument(url: url)); XCTAssertEqual(doc.pageCount, 1)
        let page = doc.page(at: 0)!, size = page.bounds(for: .mediaBox).size
        XCTAssertEqual(size.height, 842, accuracy: 1); XCTAssertEqual(size.width, 842 * 800 / 1200, accuracy: 2, "turned upright")
        XCTAssertTrue(isRed(page, 0.5, 0.1), "what was left is now on top"); XCTAssertFalse(isRed(page, 0.5, 0.9))
        let pdf = try Data(contentsOf: url); XCTAssertNil(pdf.range(of: Data("SecretCam".utf8))); XCTAssertNil(pdf.range(of: Data("GPS".utf8)))
        XCTAssertLessThan(pdf.count, 400_000)
    }
    func testWhatIsNotAPictureOrIsTooLargeLeavesNothingBehind() {
        for (bad, why) in [(Data("not an image".utf8), "not an image"), (Data(), "not an image"), (Data(count: ImagePaper.maxBytes + 1), "larger than 25 MB")] {
            XCTAssertThrowsError(try ImagePaper.write(bad, to: url)) { XCTAssertTrue($0.localizedDescription.contains(why), $0.localizedDescription) }
            XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
        }
    }
    func testAPastedPictureIsTakenOnlyWhenThereIsNoText() {
        let board = NSPasteboard(name: .init("folio-picture-\(UUID().uuidString)")); defer { board.releaseGlobally() }
        board.clearContents(); board.setData(photo(20, 20, type: .png), forType: .png)
        XCTAssertNil(WorkspaceController.sharedText(board)); XCTAssertNotNil(ImagePaper.pasted(board))
        board.clearContents(); XCTAssertNil(ImagePaper.pasted(board))
    }
}
