import AppKit
import AVFoundation

/// Development checks. `--drive DIR` (only together with `--profile`, and refused when that names the everyday library) reads step
/// files from DIR, performs them on the app's own windows and saves pictures of those windows. Nothing outside the
/// app is read, and the app does not come to the front.
@MainActor final class Automation {
    struct Step: Decodable {
        var menu: [String]?; var list: Bool?; var type: String?; var key: String?
        var click: [Double]?; var count: Int?; var flags: String?; var drag: [[Double]]?
        var context: [Double]?; var choose: String?; var scroll: [Double]?
        var shot: String?; var scale: Double?; var wait: Double?; var size: [Double]?; var appearance: String?
        var window: String?; var dump: String?; var depth: Int?; var record: String?; var stop: Bool?
        var state: Bool?; var activate: Bool?; var quit: Bool?
    }
    private let folder: URL
    private var done = Set<String>()
    private var busy = false
    private var chosen: NSWindow?
    private var log: [String] = []
    private var writer: AVAssetWriter?
    private var input: AVAssetWriterInput?
    private var adaptor: AVAssetWriterInputPixelBufferAdaptor?
    private var frames: Timer?
    private var started = 0.0
    private var frameCount = 0
    private static let marker = 0x0F0110

    private var awake: NSObjectProtocol?
    init(folder: URL) {
        self.folder = folder
        // A window nobody is looking at is slowed down by the system, which would make every step look late.
        // This asks for normal speed while being checked. It does not keep the Mac or its display awake.
        awake = ProcessInfo.processInfo.beginActivity(options: .userInitiatedAllowingIdleSystemSleep, reason: "Folio is being checked")
        let t = Timer(timeInterval: 0.15, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.poll() } }
        RunLoop.main.add(t, forMode: .common)
    }
    private func poll() {
        guard !busy, let names = try? FileManager.default.contentsOfDirectory(atPath: folder.path) else { return }
        guard let next = names.filter({ $0.hasSuffix(".json") && !done.contains($0) && !names.contains($0 + ".done") && !names.contains($0 + ".started") }).sorted().first else { return }
        busy = true; done.insert(next); log = []
        FileManager.default.createFile(atPath: folder.appending(path: next + ".started").path, contents: nil)
        Task {
            do {
                let steps = try JSONDecoder().decode([Step].self, from: Data(contentsOf: folder.appending(path: next)))
                for (n, s) in steps.enumerated() { do { try await run(s) } catch { log.append("step \(n + 1) failed: \(error)"); break } }
            } catch { log.append("unreadable: \(error)") }
            do { try log.joined(separator: "\n").write(to: folder.appending(path: next + ".done"), atomically: true, encoding: .utf8) }
            // In the sandbox the steps can lie in the app itself, where nothing can be written.
            catch { FileHandle.standardError.write(Data("drive \(next): \(log.joined(separator: "\n"))\n".utf8)) }
            busy = false
        }
    }
    private struct Failure: Error, CustomStringConvertible { let description: String }

    private var main: NSWindow? { App.shared.front?.view.window }
    private var target: NSWindow? { if let c = chosen, c.isVisible { return c.attachedSheet ?? c }; return main?.attachedSheet ?? main }
    private func point(_ p: [Double], in w: NSWindow) -> CGPoint { CGPoint(x: p[0], y: w.frame.height - p[1]) }
    private func flags(_ s: String?) -> NSEvent.ModifierFlags {
        var f: NSEvent.ModifierFlags = []
        for part in (s ?? "").split(separator: "+") { switch part { case "cmd": f.insert(.command); case "shift": f.insert(.shift); case "alt", "option": f.insert(.option); case "ctrl": f.insert(.control); default: break } }
        return f
    }

    private func run(_ s: Step) async throws {
        if let w = s.wait { try await Task.sleep(for: .seconds(w)) }
        if let name = s.window {
            switch name {
            case "main": chosen = nil
            default:
                guard let w = NSApp.windows.first(where: { $0.isVisible && ($0.title.localizedCaseInsensitiveContains(name) || String(describing: type(of: $0)).localizedCaseInsensitiveContains(name)) }) else {
                    throw Failure(description: "no window \(name); open: \(NSApp.windows.filter(\.isVisible).map { "\($0.title)<\(type(of: $0))>" })") }
                chosen = w
            }
        }
        if s.activate == true { NSApp.activate(ignoringOtherApps: true); main?.makeKeyAndOrderFront(nil) }
        if let a = s.appearance { NSApp.appearance = a == "dark" ? NSAppearance(named: .darkAqua) : a == "light" ? NSAppearance(named: .aqua) : nil }
        if let size = s.size, let w = target { let top = w.frame.maxY, wide = max(size[0], w.minSize.width), tall = max(size[1], w.minSize.height); w.setFrame(CGRect(x: w.frame.minX, y: top - tall, width: wide, height: tall), display: true); log.append("size \(Int(w.frame.width))x\(Int(w.frame.height))") }
        if let path = s.menu { try menu(path, list: s.list == true) }
        if let p = s.click { try press([p], count: s.count ?? 1, flags: flags(s.flags)) }
        if let d = s.drag { try press(d, count: 1, flags: flags(s.flags)) }
        if let p = s.context { try context(p, choose: s.choose) }
        if let text = s.type { try typeText(text) }
        if let k = s.key { try key(k) }
        if let v = s.scroll { try scroll(v) }
        if s.state == true { state() }
        if let name = s.dump { try dump(name, depth: s.depth ?? 14) }
        if let name = s.record { try record(name, scale: s.scale ?? 1) }
        if s.stop == true { await stopRecording() }
        if let name = s.shot { try shot(name, scale: s.scale ?? 1) }
        if s.quit == true {
            await stopRecording(); log.append("quitting")
            if let n = done.max() { try? log.joined(separator: "\n").write(to: folder.appending(path: n + ".done"), atomically: true, encoding: .utf8) }
            // From the run loop, as the Quit command arrives. Inside a task, the wait for saving could never finish.
            NSApp.perform(#selector(NSApplication.terminate(_:)), with: nil, afterDelay: 0.05)
        }
        await Task.yield()
    }

    // MARK: Commands, the way the menu bar would send them

    private func item(_ path: [String]) throws -> NSMenuItem {
        var menu = NSApp.mainMenu, found: NSMenuItem?
        for title in path {
            menu?.update()
            // Titles such as Show and Hide are set when the menu opens, which only happens for the app in front.
            func plain(_ t: String) -> String { var t = t; for p in ["Show ", "Hide ", "Enter ", "Exit "] where t.hasPrefix(p) { t.removeFirst(p.count) }; return t.replacingOccurrences(of: "\u{2026}", with: "") }
            guard let i = menu?.items.first(where: { $0.title == title }) ?? menu?.items.first(where: { plain($0.title) == plain(title) }) else { throw Failure(description: "no menu item \(path); here: \(menu?.items.map(\.title) ?? [])") }
            found = i; menu = i.submenu
        }
        return found!
    }
    private func responders(_ w: NSWindow?) -> [AnyObject] {
        var chain: [AnyObject] = []; var r: NSResponder? = w?.firstResponder
        while let x = r { chain.append(x); r = x.nextResponder }
        if let w { if !chain.contains(where: { $0 === w }) { chain.append(w) }; if let d = w.delegate { chain.append(d) }; if let c = w.windowController { chain.append(c) } }
        if let parent = w?.sheetParent { chain += responders(parent) }
        chain.append(NSApp); if let d = NSApp.delegate { chain.append(d) }
        return chain
    }
    private func send(_ i: NSMenuItem) throws -> String {
        guard let action = i.action else { throw Failure(description: "\(i.title) has no action") }
        let receiver: AnyObject? = i.target ?? responders(target).first { $0.responds(to: action) }
        guard let receiver else { return "nobody takes \(i.title)" }
        if let v = receiver as? NSMenuItemValidation, !v.validateMenuItem(i) { return "\(i.title): unavailable" }
        if !(receiver is NSMenuItemValidation), let v = receiver as? NSUserInterfaceValidations, !v.validateUserInterfaceItem(i) { return "\(i.title): unavailable" }
        _ = receiver.perform(action, with: i)
        return "\(i.title) -> \(type(of: receiver))"
    }
    private func shortcut(_ i: NSMenuItem) -> String {
        guard !i.keyEquivalent.isEmpty else { return "" }
        let m = i.keyEquivalentModifierMask
        return (m.contains(.control) ? "⌃" : "") + (m.contains(.option) ? "⌥" : "") + (m.contains(.shift) || i.keyEquivalent != i.keyEquivalent.lowercased() ? "⇧" : "") + (m.contains(.command) ? "⌘" : "") + i.keyEquivalent.uppercased()
    }
    private func menu(_ path: [String], list: Bool) throws {
        if list {
            let m = path.isEmpty ? NSApp.mainMenu : try item(path).submenu
            m?.update()
            for i in m?.items ?? [] where !i.isSeparatorItem {
                var able = true
                if let a = i.action, i.submenu == nil {
                    let r: AnyObject? = i.target ?? responders(target).first { $0.responds(to: a) }
                    able = r != nil && ((r as? NSMenuItemValidation)?.validateMenuItem(i) ?? (r as? NSUserInterfaceValidations)?.validateUserInterfaceItem(i) ?? true)
                }
                log.append("\(able ? " " : "×") \(i.title)\(i.state == .on ? " ✓" : "")\(i.submenu != nil ? " ▸" : "") \(shortcut(i))\(i.isHidden ? " (hidden)" : "")\(i.isAlternate ? " (alternate)" : "")")
            }
        } else { log.append(try send(try item(path))) }
    }

    // MARK: Pointer

    private func event(_ t: NSEvent.EventType, _ p: CGPoint, _ w: NSWindow, count: Int, flags: NSEvent.ModifierFlags) -> NSEvent {
        NSEvent.mouseEvent(with: t, location: p, modifierFlags: flags, timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: w.windowNumber, context: nil,
                           eventNumber: Self.marker, clickCount: count, pressure: t == .leftMouseUp ? 0 : 1)!
    }
    private func hit(_ p: CGPoint, in w: NSWindow) throws -> NSView {
        guard let v = w.contentView?.superview?.hitTest(p) ?? w.contentView?.hitTest(p) else { throw Failure(description: "nothing at \(p)") }
        return v
    }
    private func press(_ points: [[Double]], count: Int, flags: NSEvent.ModifierFlags) throws {
        guard let w = target else { throw Failure(description: "no window") }
        let ps = points.map { point($0, in: w) }
        for n in 1...count {
            var view = try hit(ps[0], in: w)
            // A table decides from the event whether a label inside a row takes the press. Without a system event it is asked here.
            var up: NSView? = view.superview
            while let x = up { if let t = x as? NSTableView, view !== t { if !t.validateProposedFirstResponder(view, for: event(.leftMouseDown, ps[0], w, count: n, flags: flags)) { view = t }; break }; up = x.superview }
            if n == 1 { log.append("press \(type(of: view))") }
            if let b = view as? NSPopUpButton { log.append("pop-up: \(b.itemTitles) selected \(b.titleOfSelectedItem ?? "-")"); return }
            let later = ps.dropFirst().map { event(.leftMouseDragged, $0, w, count: n, flags: flags) } + [event(.leftMouseUp, ps.last!, w, count: n, flags: flags)]
            for e in later { NSApp.postEvent(e, atStart: false) }
            // The window gives the keyboard to what is pressed before the press arrives.
            if n == 1, view.acceptsFirstResponder, w.firstResponder !== view { w.makeFirstResponder(view) }
            view.mouseDown(with: event(.leftMouseDown, ps[0], w, count: n, flags: flags))
            // Whatever a tracking loop left behind goes to the same view, as the window would have sent it.
            while let e = NSApp.nextEvent(matching: [.leftMouseDragged, .leftMouseUp], until: .distantPast, inMode: .default, dequeue: true) {
                guard e.eventNumber == Self.marker else { continue }
                if e.type == .leftMouseDragged { view.mouseDragged(with: e) } else { view.mouseUp(with: e) }
            }
        }
    }
    private func context(_ p: [Double], choose: String?) throws {
        guard let w = target else { throw Failure(description: "no window") }
        let at = point(p, in: w); var view: NSView? = try hit(at, in: w)
        let e = event(.rightMouseDown, at, w, count: 1, flags: [])
        var menu: NSMenu?
        while let v = view, menu == nil { menu = v.menu(for: e); if menu == nil { view = v.superview } }
        guard let menu else { log.append("no context menu at \(p)"); return }
        menu.update()
        log.append("context: " + menu.items.map { $0.isSeparatorItem ? "|" : ($0.isEnabled ? "" : "×") + $0.title + ($0.submenu != nil ? "▸" : "") }.joined(separator: ", "))
        guard let choose else { return }
        var items = menu.items; var found: NSMenuItem?
        for part in choose.split(separator: ">").map({ $0.trimmingCharacters(in: .whitespaces) }) {
            found = items.first { $0.title == part }; found?.submenu?.update(); items = found?.submenu?.items ?? []
        }
        guard let found, found.isEnabled, let action = found.action else { throw Failure(description: "cannot choose \(choose)") }
        let receiver: AnyObject? = found.target ?? responders(w).first { $0.responds(to: action) }
        _ = receiver?.perform(action, with: found); log.append("chose \(choose) -> \(receiver.map { "\(type(of: $0))" } ?? "nobody")")
    }
    private func scroll(_ v: [Double]) throws {
        guard let w = target else { return }
        var view: NSView? = try hit(point(v, in: w), in: w)
        while let x = view, !(x is NSScrollView) { view = x.superview }
        guard let s = view as? NSScrollView, let doc = s.documentView else { log.append("nothing scrolls there"); return }
        let clip = s.contentView; var o = clip.bounds.origin
        o.y = min(max(o.y + (doc.isFlipped ? 1 : -1) * v[2], 0), max(0, doc.frame.height - clip.bounds.height + s.contentInsets.top))
        clip.scroll(to: o); s.reflectScrolledClipView(clip); log.append("scrolled to \(Int(o.y)) of \(Int(doc.frame.height))")
    }

    // MARK: Keyboard

    private func typeText(_ text: String) throws {
        guard let r = target?.firstResponder as? NSTextView else { throw Failure(description: "no text field has the cursor: \(String(describing: target?.firstResponder))") }
        r.insertText(text, replacementRange: NSRange(location: NSNotFound, length: 0))
    }
    private static let keys: [String: (UInt16, String)] = ["return": (36, "\r"), "tab": (48, "\t"), "space": (49, " "), "delete": (51, "\u{7f}"), "escape": (53, "\u{1b}"),
        "left": (123, "\u{f702}"), "right": (124, "\u{f703}"), "down": (125, "\u{f701}"), "up": (126, "\u{f700}"), "forwarddelete": (117, "\u{f728}"),
        "home": (115, "\u{f729}"), "end": (119, "\u{f72b}"), "pageup": (116, "\u{f72c}"), "pagedown": (121, "\u{f72d}")]
    private func key(_ combo: String) throws {
        guard let w = target else { throw Failure(description: "no window") }
        var parts = combo.split(separator: "+").map(String.init); let name = parts.removeLast(); let f = flags(parts.joined(separator: "+"))
        let (code, chars) = Self.keys[name] ?? (0, name)
        let shifted = f.contains(.shift) && Self.keys[name] == nil ? chars.uppercased() : chars
        var mask = f; if Self.keys[name] != nil, (123...126).contains(code) || code > 100 { mask.insert([.function, .numericPad]) }
        guard let e = NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: mask, timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: w.windowNumber, context: nil,
                                       characters: shifted, charactersIgnoringModifiers: chars, isARepeat: false, keyCode: code) else { throw Failure(description: "bad key \(combo)") }
        if f.contains(.command) || f.contains(.control) {
            if w.performKeyEquivalent(with: e) { log.append("\(combo) -> window"); return }
            if let i = find(in: NSApp.mainMenu, key: chars, flags: f) { log.append("\(combo): " + (try send(i))); return }
        }
        (w.firstResponder ?? w).keyDown(with: e)
    }
    private func find(in menu: NSMenu?, key: String, flags: NSEvent.ModifierFlags) -> NSMenuItem? {
        for i in menu?.items ?? [] {
            if let sub = i.submenu { sub.update(); if let f = find(in: sub, key: key, flags: flags) { return f }; continue }
            var want = i.keyEquivalentModifierMask.intersection([.command, .shift, .option, .control]); var k = i.keyEquivalent
            if k != k.lowercased() { want.insert(.shift); k = k.lowercased() }
            if !k.isEmpty, k == key.lowercased(), want == flags { return i }
        }
        return nil
    }

    // MARK: What is on screen

    private func state() {
        let w = target
        log.append("window \(w?.title ?? "-") \(Int(w?.frame.width ?? 0))x\(Int(w?.frame.height ?? 0)) key=\(w?.isKeyWindow ?? false) active=\(NSApp.isActive) first=\(w?.firstResponder.map { "\(type(of: $0))" } ?? "-")")
        log.append("windows: " + NSApp.windows.filter(\.isVisible).map { "\($0.title)<\(type(of: $0))> \(Int($0.frame.width))x\(Int($0.frame.height))" }.joined(separator: "; "))
        if let t = w?.firstResponder as? NSTextView { let r = t.selectedRange(); log.append("text \((t.string as NSString).length) units, selection \(r.location)+\(r.length)") }
    }
    private func dump(_ name: String, depth: Int) throws {
        guard let w = target else { throw Failure(description: "no window") }
        var lines: [String] = []
        func text(_ any: Any?) -> String { (any as? String).map { $0.replacingOccurrences(of: "\n", with: "⏎").prefix(70).description } ?? (any as? NSNumber)?.description ?? "" }
        func walk(_ e: Any, _ level: Int) {
            guard level <= depth, lines.count < 900, let a = e as? NSAccessibilityProtocol else { return }
            let role = a.accessibilityRole()?.rawValue.replacingOccurrences(of: "AX", with: "") ?? "?"
            let f = a.accessibilityFrame(), label = [text(a.accessibilityLabel()), text(a.accessibilityTitle()), text(a.accessibilityValue())].filter { !$0.isEmpty }
            if !(role == "Group" || role == "Unknown" || role == "?" || role == "SplitGroup" || role == "ScrollArea") || !label.isEmpty {
                lines.append(String(repeating: " ", count: min(level, 12)) + "\(role) [\(Int(f.minX - w.frame.minX)),\(Int(w.frame.maxY - f.maxY)) \(Int(f.width))x\(Int(f.height))] " + label.joined(separator: " | ") + (a.isAccessibilityEnabled() ? "" : " (off)") + (a.isAccessibilitySelected() ? " (selected)" : ""))
            }
            let kids = (a.accessibilityVisibleChildren() ?? a.accessibilityChildren() ?? [])
            for k in kids.isEmpty ? (a.accessibilityChildren() ?? []) : kids { walk(k, level + 1) }
        }
        walk(w, 0)
        try lines.joined(separator: "\n").write(to: folder.appending(path: name + ".txt"), atomically: true, encoding: .utf8)
        log.append("dump \(name): \(lines.count) lines")
    }

    private typealias Capture = @convention(c) (CGRect, UInt32, UInt32, UInt32) -> Unmanaged<CGImage>?
    private static let capture: Capture? = dlsym(UnsafeMutableRawPointer(bitPattern: -2), "CGWindowListCreateImage").map { unsafeBitCast($0, to: Capture.self) }
    private func belongs(_ w: NSWindow, to root: NSWindow) -> Bool {
        var x: NSWindow? = w
        while let y = x { if y === root { return true }; x = y.parent ?? y.sheetParent }
        return false
    }
    /// The chosen window with its sheets, popovers and menus, as the window server holds them.
    private func picture(scale: Double) -> CGImage? {
        guard let front = target else { return nil }
        let root = front.sheetParent ?? front
        let parts = NSApp.windows.filter { $0.isVisible && $0.alphaValue > 0 && (belongs($0, to: root) || ($0.level.rawValue > NSWindow.Level.normal.rawValue && $0.frame.intersects(root.frame) && $0.frame.width > 1)) }
            .sorted { $0.orderedIndex > $1.orderedIndex }
        let canvas = root.frame
        guard let c = CGContext(data: nil, width: Int(canvas.width * scale), height: Int(canvas.height * scale), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        c.scaleBy(x: scale, y: scale)
        // While the screen is locked or asleep the window server hands back empty pictures, so the app draws its own views.
        let locked = (CGSessionCopyCurrentDictionary() as? [String: Any])?["CGSSessionScreenIsLocked"] != nil || CGDisplayIsAsleep(CGMainDisplayID()) != 0
        drawnInProcess = locked
        for w in [root] + parts.filter({ $0 !== root }) {
            let place = w.frame.offsetBy(dx: -canvas.minX, dy: -canvas.minY)
            if locked {
                guard let v = w.contentView?.superview ?? w.contentView else { continue }
                // Nothing is being shown, so pending layout and drawing are finished first. Otherwise the picture can be a step behind.
                v.layoutSubtreeIfNeeded(); w.displayIfNeeded()
                guard let rep = v.bitmapImageRepForCachingDisplay(in: v.bounds) else { continue }
                v.cacheDisplay(in: v.bounds, to: rep)
                if let image = rep.cgImage { c.draw(image, in: place) }
                continue
            }
            // 8 = only this window; 1 | 8 = its own bounds at full resolution; 1 | 16 = at one pixel per point
            guard let image = Self.capture?(.null, 1 << 3, UInt32(w.windowNumber), scale > 1 ? 1 | 8 : 1 | 16)?.takeRetainedValue() else { continue }
            c.draw(image, in: place)
        }
        return c.makeImage()
    }
    private var drawnInProcess = false
    private func shot(_ name: String, scale: Double) throws {
        target?.displayIfNeeded(); CATransaction.flush()
        guard let image = picture(scale: scale) else { throw Failure(description: "no picture") }
        let rep = NSBitmapImageRep(cgImage: image)
        try rep.representation(using: .png, properties: [:])?.write(to: folder.appending(path: name + ".png"))
        log.append("shot \(name) \(image.width)x\(image.height)" + (drawnInProcess ? " drawn by the app (screen locked)" : ""))
    }

    // MARK: A recording of the window while steps run

    private func record(_ name: String, scale: Double) throws {
        guard writer == nil, let first = picture(scale: scale) else { throw Failure(description: "cannot record") }
        let url = folder.appending(path: name + ".mp4"); try? FileManager.default.removeItem(at: url)
        let w = try AVAssetWriter(outputURL: url, fileType: .mp4)
        let width = first.width / 2 * 2, height = first.height / 2 * 2
        let i = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: width, AVVideoHeightKey: height,
            AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: width * height * 4, AVVideoExpectedSourceFrameRateKey: 30]])
        i.expectsMediaDataInRealTime = true
        let a = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: i, sourcePixelBufferAttributes: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey as String: width, kCVPixelBufferHeightKey as String: height])
        w.add(i); guard w.startWriting() else { throw Failure(description: "recording did not start: \(String(describing: w.error))") }
        w.startSession(atSourceTime: .zero)
        writer = w; input = i; adaptor = a; started = CACurrentMediaTime(); frameCount = 0
        let t = Timer(timeInterval: 1.0 / 30, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.frame(scale: scale, width: width, height: height) } }
        RunLoop.main.add(t, forMode: .common); frames = t
        log.append("recording \(name) \(width)x\(height)")
    }
    private func frame(scale: Double, width: Int, height: Int) {
        guard let adaptor, let input, input.isReadyForMoreMediaData, let pool = adaptor.pixelBufferPool, let image = picture(scale: scale) else { return }
        var buffer: CVPixelBuffer?; CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer)
        guard let buffer else { return }
        CVPixelBufferLockBaseAddress(buffer, [])
        if let c = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: width, height: height, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpace(name: CGColorSpace.sRGB)!,
                             bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
            c.setFillColor(NSColor.windowBackgroundColor.cgColor); c.fill(CGRect(x: 0, y: 0, width: width, height: height))
            c.draw(image, in: CGRect(x: 0, y: height - image.height, width: image.width, height: image.height))
        }
        CVPixelBufferUnlockBaseAddress(buffer, [])
        adaptor.append(buffer, withPresentationTime: CMTime(seconds: CACurrentMediaTime() - started, preferredTimescale: 600)); frameCount += 1
    }
    private func stopRecording() async {
        guard let w = writer else { return }
        frames?.invalidate(); frames = nil; input?.markAsFinished()
        let seconds = CACurrentMediaTime() - started
        await w.finishWriting()
        log.append("recorded \(frameCount) frames in \(String(format: "%.1f", seconds)) s, \(w.status == .completed ? "saved" : "failed: \(String(describing: w.error))")")
        writer = nil; input = nil; adaptor = nil
    }
}
