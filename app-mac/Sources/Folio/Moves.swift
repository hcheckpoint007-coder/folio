import SwiftUI

/// How things move in Folio. The names and the numbers are the tablet's (core, folio.motion.Role), so that both feel like one app. A movement has no
/// fixed length: turned round on its way it goes on from where it is, with the speed it has.
enum Role: String, CaseIterable {
    case press, pen, toolbar, panel, workspace, floating, fade
    var pull: Double { switch self { case .press, .pen, .panel, .floating, .fade: 350; case .toolbar: 330; case .workspace: 205 } }
    var drag: Double { switch self { case .toolbar: 24; default: 29 } }
    var spring: Animation { Animation(Reference(pull: pull, drag: drag)) }
}
/// The agreed reference movement: in steps of a sixtieth of a second it pulls, slows and moves, and what is seen between two steps lies between them.
/// SwiftUI adds a new movement to one that is still under way. The movement is linear, so the sum is exactly the old one turned round without a jerk.
struct Reference: CustomAnimation {
    let pull: Double, drag: Double
    func state(at time: TimeInterval) -> (place: Double, speed: Double, done: Bool) {
        let step = 1.0 / 60, slow = exp(-drag * step); var x = 0.0, v = 0.0, left = time / step
        while left >= 1 { v = (v + (1 - x) * pull * step) * slow; x += v * step; left -= 1; if abs(1 - x) < 0.0015, abs(v) < 0.008 { return (1, 0, true) } }
        let w = (v + (1 - x) * pull * step) * slow; return (x + w * step * left, v + (w - v) * left, false)
    }
    func animate<V: VectorArithmetic>(value: V, time: TimeInterval, context: inout AnimationContext<V>) -> V? { let s = state(at: time); return s.done ? nil : value.scaled(by: s.place) }
    func velocity<V: VectorArithmetic>(value: V, time: TimeInterval, context: AnimationContext<V>) -> V? { value.scaled(by: state(at: time).speed) }
}
/// Someone asked for less motion. Then everything is simply where it belongs.
@MainActor var motionStill: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }
@MainActor func move(_ role: Role, _ change: () -> Void) { if motionStill { change() } else { withAnimation(role.spring, change) } }

/// A few words in a line, one of which holds. Nothing is boxed: the word that holds is darker and has a line under it, and that line goes from word to word.
struct WordRow<Value: Hashable>: View {
    let name: String, items: [(Value, String)]; let chosen: Value?; var font = Font.callout, gap = 14.0; let pick: (Value) -> Void
    @Namespace private var space
    var body: some View {
        // Where the words do not fit, as with very large text, the same choice is a menu.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: gap) { ForEach(items.indices, id: \.self) { i in word(items[i].0, items[i].1) } }
            Picker(name, selection: Binding<Value?>(get: { chosen }, set: { if let v = $0 { pick(v) } })) { ForEach(items.indices, id: \.self) { Text(items[$0].1).tag(Optional(items[$0].0)) } }.pickerStyle(.menu).fixedSize()
        }.accessibilityElement(children: .contain).accessibilityLabel(name)
    }
    private func word(_ v: Value, _ t: String) -> some View {
        let on = v == chosen
        return Button { move(.pen) { pick(v) } } label: {
            Text(t).font(font).foregroundStyle(on ? .primary : .secondary).padding(.vertical, 5).contentShape(Rectangle())
                .overlay(alignment: .bottom) { if on { Capsule().fill(Color.folioAccent).frame(height: 2).matchedGeometryEffect(id: "line", in: space) } }
        }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// What was chosen on the page, quoted: a thin line beside it, as on the tablet.
struct Quoted<Content: View>: View { @ViewBuilder let content: Content
    var body: some View { HStack(alignment: .top, spacing: 10) { Rectangle().fill(Color.folioAccent).frame(width: 2); VStack(alignment: .leading, spacing: 6) { content }.frame(maxWidth: .infinity, alignment: .leading) }.fixedSize(horizontal: false, vertical: true) }
}

/// A line to write on, without a box. It turns to the accent while it is written on.
struct WrittenLine: ViewModifier { let on: Bool
    func body(content: Content) -> some View { content.textFieldStyle(.plain).padding(.vertical, 5).overlay(alignment: .bottom) { Rectangle().fill(on ? AnyShapeStyle(Color.folioAccent) : AnyShapeStyle(.separator)).frame(height: on ? 2 : 1) } }
}

/// A view of AppKit's that comes or goes. Asked again on its way it goes on from what is seen then, and what was asked first no longer counts.
@MainActor func appear(_ view: NSView, _ on: Bool) {
    if motionStill { view.alphaValue = 1; view.isHidden = !on; return }
    if on, view.isHidden { view.alphaValue = 0; view.isHidden = false } else if !on, view.isHidden { return }
    NSAnimationContext.animate(Role.fade.spring) { view.alphaValue = on ? 1 : 0 } completion: { if view.alphaValue < 0.01 { view.isHidden = true; view.alphaValue = 1 } }
}
