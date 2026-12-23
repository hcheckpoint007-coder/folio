import XCTest
import AppKit
@testable import Folio

@MainActor final class WritingTests: XCTestCase {
    private var window: NSWindow!
    private func view(_ text: String) -> WritingView {
        let v = WritingView.make()
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 700, height: 500), styleMask: [.titled], backing: .buffered, defer: true); window.isReleasedWhenClosed = false
        window.contentView = NSView(frame: NSRect(x: 0, y: 0, width: 700, height: 500)); v.frame = window.contentView!.bounds; window.contentView!.addSubview(v)
        v.load(text); window.makeFirstResponder(v); return v
    }
    private func at(_ v: WritingView, _ needle: String, length: Int = 0) { let r = (v.string as NSString).range(of: needle); v.setSelectedRange(NSRange(location: r.location, length: length)) }

    func testTextIsNeverChangedByStyling() {
        let text = "# Title\n\nBody with **bold**, *italic*, `code`, $x^2$ and [a link](folio://doc/1).\n\n- [x] Done\n- item\n\n> Quoted\n\n```\nlet a = 1\n```\n"
        let v = view(text); v.layoutManagerCheck(); XCTAssertEqual(v.string, text)
        v.setSelectedRange(NSRange(location: 30, length: 0)); v.applyType(); XCTAssertEqual(v.string, text); XCTAssertFalse(v.undoManager?.canUndo ?? false)
    }
    func testTypingTeluguCombiningMarksAndEmoji() {
        let v = view(""); for s in ["పరీక్ష", " e\u{301}", " 👩🏽‍🔬", "\n"] { v.insertText(s, replacementRange: NSRange(location: NSNotFound, length: 0)) }
        XCTAssertEqual(v.string, "పరీక్ష e\u{301} 👩🏽‍🔬\n")
    }
    func testComposingTextIsLeftAlone() {
        let v = view("ab\n"); v.setSelectedRange(NSRange(location: 2, length: 0))
        v.setMarkedText("ka", selectedRange: NSRange(location: 2, length: 0), replacementRange: NSRange(location: NSNotFound, length: 0)); XCTAssertTrue(v.hasMarkedText())
        v.setMarkedText("か", selectedRange: NSRange(location: 1, length: 0), replacementRange: NSRange(location: NSNotFound, length: 0)); v.insertText("か", replacementRange: NSRange(location: NSNotFound, length: 0))
        XCTAssertEqual(v.string, "abか\n"); XCTAssertFalse(v.hasMarkedText())
    }
    func testReturnContinuesAndEndsLists() {
        let v = view("- [x] one"); v.setSelectedRange(NSRange(location: 9, length: 0)); v.insertNewline(nil); XCTAssertEqual(v.string, "- [x] one\n- [ ] ")
        v.insertNewline(nil); XCTAssertEqual(v.string, "- [x] one\n")
        let n = view("2. two"); n.setSelectedRange(NSRange(location: 6, length: 0)); n.insertNewline(nil); XCTAssertEqual(n.string, "2. two\n3. ")
    }
    func testStylesToggleAndUndoInOneStep() {
        let v = view("one\ntwo\n"); v.allowsUndo = true
        v.setSelectedRange(NSRange(location: 0, length: 7)); v.toggleBulletStyle(nil); XCTAssertEqual(v.string, "- one\n- two\n")
        v.undoManager?.undo(); XCTAssertEqual(v.string, "one\ntwo\n"); v.undoManager?.redo(); XCTAssertEqual(v.string, "- one\n- two\n")
        v.setSelectedRange(NSRange(location: 2, length: 3)); v.toggleStrong(nil); XCTAssertEqual(v.string, "- **one**\n- two\n"); v.toggleStrong(nil); XCTAssertEqual(v.string, "- one\n- two\n")
    }
    func testAnOutsideChangeKeepsTheCaret() {
        let v = view("alpha\nbeta\ngamma"); at(v, "gamma"); v.update(to: "alpha plus\nbeta\ngamma"); XCTAssertEqual(v.selectedRange().location, ("alpha plus\nbeta\n" as NSString).length); XCTAssertEqual(v.string, "alpha plus\nbeta\ngamma")
    }
    func testSectionsMoveWithTheirText() {
        let v = view("# A\n\na\n\n## A1\n\n# B\n\nb\n"); at(v, "# B"); v.moveSectionUp(nil); XCTAssertEqual(v.string.components(separatedBy: "\n").filter { !$0.isEmpty }, ["# B", "b", "# A", "a", "## A1"])
        v.moveSectionDown(nil); XCTAssertEqual(v.string.components(separatedBy: "\n").filter { !$0.isEmpty }, ["# A", "a", "## A1", "# B", "b"])
    }
    /// The caret stood in the empty lines at the end of a section that is now the last one.
    func testMovingASectionDownNeverPutsTheCaretPastTheEnd() {
        let v = view("# A\n\n# B"); v.setSelectedRange(NSRange(location: 4, length: 0)); v.moveSectionDown(nil)
        XCTAssertEqual(v.string, "# B\n\n# A"); XCTAssertLessThanOrEqual(NSMaxRange(v.selectedRange()), (v.string as NSString).length)
    }
    func testOutlineIgnoresHeadingsInsideCode() { XCTAssertEqual(Outline.headings("# One\n```\n# not\n```\n## Two\n").map(\.title), ["One", "Two"]) }

    /// Typing in a long note has to stay well inside one frame.
    func testTypingInALongNote() {
        let para = "Recall **strengthens** memory, see [the paper](folio://doc/1) and $x^2$ for the rest of this sentence.\n\n"
        let v = view(String(repeating: "## Section\n\n" + para + "- [ ] item\n\n", count: 2500)); v.setSelectedRange(NSRange(location: (v.string as NSString).length / 2, length: 0))
        var times: [Double] = []
        for _ in 0..<200 { let t = CACurrentMediaTime(); v.insertText("a", replacementRange: NSRange(location: NSNotFound, length: 0)); times.append((CACurrentMediaTime() - t) * 1000) }
        times.sort(); print("TYPING \((v.string as NSString).length) units: median \(times[100]) ms, p95 \(times[190]) ms, max \(times[199]) ms"); XCTAssertLessThan(times[190], 8)
    }
}
private extension WritingView { func layoutManagerCheck() { textLayoutManager?.ensureLayout(for: textLayoutManager!.documentRange); XCTAssertNotNil(textLayoutManager, "TextKit 2 is in use") } }

final class GeometryTests: XCTestCase {
    /// The displayed, turned crop has its origin at the top left. Every corner must land on the right page point.
    func testRotatedCropCorners() {
        let crop = CGRect(x: 30, y: 80, width: 400, height: 600)
        func corner(_ turn: Int, _ x: Double, _ y: Double) -> CGPoint { let m = PageMap(crop: crop, rotation: turn); return CGPoint(x: x * m.shown.width, y: y * m.shown.height).applying(m.toPage) }
        let tl = CGPoint(x: 30, y: 680), tr = CGPoint(x: 430, y: 680), bl = CGPoint(x: 30, y: 80), br = CGPoint(x: 430, y: 80)
        for (turn, topLeft, topRight, bottomLeft) in [(0, tl, tr, bl), (90, bl, tl, br), (180, br, bl, tr), (270, tr, br, tl)] { XCTAssertEqual(corner(turn, 0, 0), topLeft, "\(turn)"); XCTAssertEqual(corner(turn, 1, 0), topRight, "\(turn)"); XCTAssertEqual(corner(turn, 0, 1), bottomLeft, "\(turn)") }
    }
    func testRecencyGroups() {
        var c = Calendar(identifier: .gregorian); c.timeZone = TimeZone(identifier: "Asia/Kolkata")!
        let now = c.date(from: DateComponents(year: 2026, month: 12, day: 18, hour: 9))!
        func title(_ d: Int) -> String { Recency.title(c.date(byAdding: .day, value: -d, to: now)!, now: now, calendar: c) }
        XCTAssertEqual([0, 1, 3, 20].map(title), ["Today", "Yesterday", "Previous 7 Days", "Previous 30 Days"])
    }
}
