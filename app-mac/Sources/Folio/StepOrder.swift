import AppKit

/// Which undo list Command-Z belongs to. Each note keeps its own typing and the app keeps everything else, such as an accepted number or a move to
/// another project. With the caret in a note, Command-Z takes back whichever of the two was done last.
@MainActor final class StepOrder {
    private struct Step { weak var list: UndoManager? }
    private var done: [Step] = [], undone: [Step] = []
    private var watching: [NSObjectProtocol] = []
    /// Called for each new step, before the next one can join it.
    var made: ((UndoManager) -> Void)?

    init() {
        on(.NSUndoManagerDidCloseUndoGroup) { o, m in
            guard m.groupingLevel == 0, !m.isUndoing, !m.isRedoing else { return }
            o.done.append(Step(list: m)); if o.done.count > 1000 { o.done.removeFirst(500) }
            o.undone.removeAll { $0.list == nil || $0.list === m }; o.made?(m)
        }
        on(.NSUndoManagerDidUndoChange) { o, m in o.move(m, from: \.done, to: \.undone) }
        on(.NSUndoManagerDidRedoChange) { o, m in o.move(m, from: \.undone, to: \.done) }
    }
    deinit { watching.forEach(NotificationCenter.default.removeObserver) }
    private func on(_ name: Notification.Name, _ then: @escaping @MainActor (StepOrder, UndoManager) -> Void) {
        watching.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: nil) { [weak self] n in
            guard Thread.isMainThread, let m = n.object as? UndoManager else { return }
            MainActor.assumeIsolated { if let self { then(self, m) } }
        })
    }
    private func move(_ m: UndoManager, from: ReferenceWritableKeyPath<StepOrder, [Step]>, to: ReferenceWritableKeyPath<StepOrder, [Step]>) {
        if let i = self[keyPath: from].lastIndex(where: { $0.list === m }) { self[keyPath: from].remove(at: i) }
        self[keyPath: to].append(Step(list: m))
    }
    /// Of a note's list and the app's, the one whose step comes next.
    func next(_ note: UndoManager, _ app: UndoManager, redo: Bool = false) -> UndoManager {
        func can(_ m: UndoManager) -> Bool { redo ? m.canRedo : m.canUndo }
        for s in (redo ? undone : done).reversed() { if let m = s.list, m === note || m === app, can(m) { return m } }
        return can(note) ? note : app
    }
}

/// Steps taken back or made again, one at a time and in the order they were asked for: a quick second Command-Z never overtakes the first. They need no
/// window: a step made in one that is closed since is taken back as well.
@MainActor enum StepQueue {
    private static var last: Task<Void, Never>?
    /// When everything asked for so far is done.
    static func done() async { await last?.value }
    static func add(_ work: @escaping @MainActor () async throws -> Void) {
        let before = last
        last = Task { await before?.value
            do { try await work() } catch is CancellationError {} catch { App.shared.front?.present(error) } }
    }
}

extension WritingView {
    private func list(redo: Bool) -> UndoManager? { undoManager.map { App.shared.order.next($0, App.shared.undo, redo: redo) } }
    @objc func undo(_ sender: Any?) { breakUndoCoalescing(); if let m = list(redo: false), m.canUndo { m.undo() } }
    @objc func redo(_ sender: Any?) { if let m = list(redo: true), m.canRedo { m.redo() } }
    /// The menu names the step that would be taken back. Nil for every other command.
    func validatesUndo(_ item: NSValidatedUserInterfaceItem) -> Bool? {
        let redo = item.action == #selector(redo(_:)); guard redo || item.action == #selector(undo(_:)) else { return nil }
        guard let m = list(redo: redo) else { return false }
        (item as? NSMenuItem)?.title = redo ? m.redoMenuItemTitle : m.undoMenuItemTitle
        return redo ? m.canRedo : m.canUndo
    }
}
