import XCTest
import AppKit
@testable import Folio

/// A note changed elsewhere (the tablet, or a merge in the library) while it is open on the Mac.
@MainActor final class LiveRefreshTests: XCTestCase {
    private var window: NSWindow!
    private let none = NSRange(location: NSNotFound, length: 0)
    private func view(_ text: String, scrolling: Bool = false) -> WritingView {
        let v = WritingView.make()
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 700, height: 300), styleMask: [.titled], backing: .buffered, defer: true); window.isReleasedWhenClosed = false
        if scrolling {
            let scroll = NSScrollView(frame: NSRect(x: 0, y: 0, width: 700, height: 300)); scroll.hasVerticalScroller = true
            v.frame = NSRect(x: 0, y: 0, width: 700, height: 300); scroll.documentView = v; window.contentView = scroll
        } else {
            window.contentView = NSView(frame: NSRect(x: 0, y: 0, width: 700, height: 300)); v.frame = window.contentView!.bounds; window.contentView!.addSubview(v)
        }
        v.load(text); window.makeFirstResponder(v); return v
    }
    private func length(_ s: String) -> Int { (s as NSString).length }
    private func caret(_ v: WritingView, after needle: String) { let r = (v.string as NSString).range(of: needle); v.setSelectedRange(NSRange(location: NSMaxRange(r), length: 0)) }

    // The difference itself ------------------------------------------------------------------

    func testDifferenceKeepsWholeTeluguCharacters() {
        // Only the vowel sign of the last letter differs, but a caret must never land inside "గు".
        let a = "తెలుగు గమనిక" as NSString, b = "తెలుగూ గమనిక" as NSString
        let d = TextDiff(a, b)!
        XCTAssertEqual(a.rangeOfComposedCharacterSequence(at: d.old.location).location, d.old.location)
        XCTAssertEqual(a.rangeOfComposedCharacterSequences(for: d.old), d.old)
        XCTAssertEqual(b.rangeOfComposedCharacterSequences(for: d.new), d.new)
        XCTAssertEqual(a.replacingCharacters(in: d.old, with: b.substring(with: d.new)), b as String)
        XCTAssertNil(TextDiff(a, a))
    }
    func testDifferenceMapsPositions() {
        let d = TextDiff("one two three" as NSString, "one 2 three" as NSString)!
        XCTAssertEqual(d.old, NSRange(location: 4, length: 3)); XCTAssertEqual(d.new, NSRange(location: 4, length: 1))
        XCTAssertEqual(d.map(2), 2); XCTAssertEqual(d.map(10), 8); XCTAssertEqual(d.map(6), 5)
        XCTAssertEqual(d.map(NSRange(location: 8, length: 5)), NSRange(location: 6, length: 5))
    }

    // The editor ------------------------------------------------------------------------------

    func testAChangeBeforeTheCaretMovesItWithTheText() {
        let v = view("alpha\nbeta\ngamma\n"); caret(v, after: "gam")
        v.update(to: "first line from the tablet\nalpha\nbeta\ngamma\n")
        XCTAssertEqual(v.selectedRange(), NSRange(location: length("first line from the tablet\nalpha\nbeta\ngam"), length: 0))
    }
    func testAChangeAfterTheCaretLeavesIt() {
        let v = view("alpha\nbeta\ngamma\n"); caret(v, after: "alp")
        v.update(to: "alpha\nbeta\ngamma\ndelta from the tablet\n")
        XCTAssertEqual(v.selectedRange(), NSRange(location: 3, length: 0)); XCTAssertEqual(v.string, "alpha\nbeta\ngamma\ndelta from the tablet\n")
    }
    func testTeluguChangesBeforeAndAfterTheCaret() {
        let text = "తెలుగు గమనిక\nరెండవ వరుస\n"
        let v = view(text); caret(v, after: "గమ")
        let before = "కొత్త వాక్యం\n"
        v.update(to: before + text)
        XCTAssertEqual(v.selectedRange().location, length(before + "తెలుగు గమ"))
        v.update(to: before + text + "చివరి మాట\n")
        XCTAssertEqual(v.selectedRange().location, length(before + "తెలుగు గమ"))
        XCTAssertEqual(v.string, before + text + "చివరి మాట\n")
    }
    func testASelectionKeepsItsLength() {
        let v = view("keep this phrase selected\n"); let r = (v.string as NSString).range(of: "this phrase"); v.setSelectedRange(r)
        v.update(to: "Note: keep this phrase selected\n")
        XCTAssertEqual(v.selectedRange(), NSRange(location: r.location + 6, length: r.length))
        XCTAssertEqual((v.string as NSString).substring(with: v.selectedRange()), "this phrase")
    }
    func testNothingIsReplacedWhileComposingAndTheChangeFollowsTheComposition() {
        let v = view("one two\n"); caret(v, after: "two")
        v.setMarkedText("ka", selectedRange: NSRange(location: 2, length: 0), replacementRange: none); XCTAssertTrue(v.hasMarkedText())
        v.update(to: "zero one two\n")
        // The composition is untouched: same text, still marked.
        XCTAssertEqual(v.string, "one twoka\n"); XCTAssertTrue(v.hasMarkedText())
        v.insertText("か", replacementRange: none); XCTAssertFalse(v.hasMarkedText())
        XCTAssertEqual(v.string, "zero one twoか\n")
        XCTAssertEqual(v.selectedRange(), NSRange(location: length("zero one twoか"), length: 0))
    }
    func testTeluguCompositionWithAChangeAfterIt() {
        let v = view("గమనిక\nచివర\n"); caret(v, after: "గమనిక")
        v.setMarkedText("తె", selectedRange: NSRange(location: 2, length: 0), replacementRange: none)
        v.update(to: "గమనిక\nచివర మార్పు\n")
        XCTAssertEqual(v.string, "గమనికతె\nచివర\n")
        v.insertText("తెలుగు", replacementRange: none)
        XCTAssertEqual(v.string, "గమనికతెలుగు\nచివర మార్పు\n")
        XCTAssertEqual(v.selectedRange().location, length("గమనికతెలుగు"))
    }
    func testACancelledCompositionStillGetsTheChange() {
        let v = view("one\n"); caret(v, after: "one")
        v.setMarkedText("ka", selectedRange: NSRange(location: 2, length: 0), replacementRange: none)
        v.update(to: "one\ntwo\n")
        v.insertText("", replacementRange: none); v.unmarkText()
        let done = expectation(description: "applied"); DispatchQueue.main.async { done.fulfill() }; wait(for: [done], timeout: 2)
        XCTAssertEqual(v.string, "one\ntwo\n")
    }
    func testUndoStaysForAChangeAfterTheTypingAndGoesForOneBefore() {
        let v = view("alpha\n"); caret(v, after: "alpha")
        v.insertText(" beta", replacementRange: none); XCTAssertTrue(v.undoManager?.canUndo ?? false)
        v.update(to: "alpha beta\nfrom the tablet\n")
        XCTAssertTrue(v.undoManager?.canUndo ?? false)
        v.undoManager?.undo(); XCTAssertEqual(v.string, "alpha\nfrom the tablet\n")
        v.undoManager?.redo(); XCTAssertEqual(v.string, "alpha beta\nfrom the tablet\n")
        caret(v, after: "beta"); v.insertText(" gamma", replacementRange: none)
        v.update(to: "Top\n" + v.string)
        XCTAssertFalse(v.undoManager?.canUndo ?? true); XCTAssertEqual(v.string, "Top\nalpha beta gamma\nfrom the tablet\n")
    }
    func testTheVisibleLineStaysPutWhenTextArrivesAbove() {
        let lines = (1...400).map { "Line \($0) of the reading notes" }.joined(separator: "\n") + "\n"
        let v = view(lines, scrolling: true)
        let clip = v.enclosingScrollView!.contentView
        let target = (v.string as NSString).range(of: "Line 200 ").location
        guard let y = v.lineTop(target) else { return XCTFail("No layout") }
        clip.scroll(to: NSPoint(x: 0, y: y)); v.enclosingScrollView!.reflectScrolledClipView(clip)
        XCTAssertEqual(clip.bounds.minY, y, accuracy: 1)
        let added = (1...30).map { "From the tablet \($0)" }.joined(separator: "\n") + "\n"
        v.update(to: added + lines)
        // Measured after a full layout pass, as the window would draw it.
        let content = v.textLayoutManager!.textContentManager!; v.textLayoutManager!.ensureLayout(for: content.documentRange)
        guard let moved = v.lineTop(target + length(added)) else { return XCTFail("No layout") }
        XCTAssertEqual(clip.bounds.minY, moved, accuracy: 1)
        XCTAssertGreaterThan(moved, y)
    }
}
