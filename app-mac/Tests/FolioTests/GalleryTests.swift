import AppKit
import XCTest
@testable import Folio

/// The pictures of notes in the gallery take a bounded amount of memory.
@MainActor final class GalleryTests: XCTestCase {
    private final class Counting: NSCache<NSString, NSImage> { var costs: [Int] = []
        override func setObject(_ obj: NSImage, forKey key: NSString, cost g: Int) { costs.append(g); super.setObject(obj, forKey: key, cost: g) } }

    func testPicturesAreCountedByTheirBytesAgainstALimit() throws {
        XCTAssertEqual(CardItem.cache.totalCostLimit, 64 << 20)
        let c = try XCTUnwrap(CGContext(data: nil, width: 300, height: 400, bitsPerComponent: 8, bytesPerRow: 1200, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        let image = NSImage(cgImage: try XCTUnwrap(c.makeImage()), size: NSSize(width: 300, height: 400)), cache = Counting()
        CardItem.keep(image, "one", in: cache)
        XCTAssertEqual(cache.costs, [300 * 400 * 4])
    }
    /// A drawn page is pixels with a cost of its own, and stands the right way up.
    func testAnInkPageIsKeptAsPixelsTheRightWayUp() throws {
        // One dot near the top left of the page.
        let dot = [Float(100), 100].withUnsafeBytes { Data($0) }.base64EncodedString()
        let page = InkPage(x: 0, y: 0, width: 768, height: 1024, strokes: [.init(id: "a", tool: "PEN", color: -16_777_216, width: 80, loops: nil, points: dot, link: nil, transcript: nil)])
        let image = try XCTUnwrap(CardItem.picture(page, dark: false)), cg = try XCTUnwrap(image.cgImage(forProposedRect: nil, context: nil, hints: nil))
        XCTAssertEqual(image.size, NSSize(width: 300, height: 400)); XCTAssertGreaterThanOrEqual(CardItem.bytes(image), 600 * 800 * 4)
        let map = NSBitmapImageRep(cgImage: cg)
        XCTAssertGreaterThan(map.colorAt(x: 78, y: 78)?.alphaComponent ?? 0, 0.9); XCTAssertLessThan(map.colorAt(x: 78, y: 722)?.alphaComponent ?? 1, 0.1)
        XCTAssertNil(CardItem.picture(InkPage(x: 0, y: 0, width: 0, height: 0, strokes: []), dark: false))
    }
}
