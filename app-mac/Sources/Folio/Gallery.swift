import AppKit
import PDFKit

@MainActor final class GalleryController: NSViewController, NSCollectionViewDataSource, NSCollectionViewDelegate, NSMenuDelegate {
    private let library: Library
    private unowned let list: NotesListController
    private unowned let workspace: WorkspaceController
    private let grid = CardGrid()
    private var notes: [NoteItem] = []
    private var applying = false
    init(library: Library, list: NotesListController, workspace: WorkspaceController) { self.library = library; self.list = list; self.workspace = workspace; super.init(nibName: nil, bundle: nil) }
    required init?(coder: NSCoder) { fatalError() }
    override func loadView() {
        let item = NSCollectionLayoutItem(layoutSize: .init(widthDimension: .fractionalWidth(1), heightDimension: .fractionalHeight(1)))
        grid.collectionViewLayout = NSCollectionViewCompositionalLayout { _, environment in
            let columns = max(1, Int((environment.container.contentSize.width - 16) / 176)), group = NSCollectionLayoutGroup.horizontal(layoutSize: .init(widthDimension: .fractionalWidth(1), heightDimension: .absolute(214)), subitem: item, count: columns)
            group.interItemSpacing = .fixed(18)
            let section = NSCollectionLayoutSection(group: group); section.interGroupSpacing = 18; section.contentInsets = .init(top: 18, leading: 22, bottom: 22, trailing: 22); return section
        }
        grid.opened = { [unowned self] in workspace.openFromGallery() }
        grid.dataSource = self; grid.delegate = self; grid.isSelectable = true; grid.allowsMultipleSelection = true; grid.backgroundColors = [.clear]
        grid.register(CardItem.self, forItemWithIdentifier: .init("card")); grid.setAccessibilityLabel("Notes")
        let menu = NSMenu(); menu.delegate = self; grid.menu = menu
        let scroll = NSScrollView(); scroll.documentView = grid; scroll.hasVerticalScroller = true; scroll.autohidesScrollers = true; scroll.drawsBackground = false; view = scroll
    }
    func reload(_ next: [NoteItem]) {
        guard list.showsGallery, next != notes else { if !list.showsGallery, !notes.isEmpty { notes = []; grid.reloadData() }; return }
        notes = next; grid.reloadData(); select(workspace.selection)
    }
    func select(_ ids: [String]) {
        guard list.showsGallery else { return }
        let paths = Set(notes.indices.filter { ids.contains(notes[$0].id) }.map { IndexPath(item: $0, section: 0) })
        if grid.selectionIndexPaths != paths { applying = true; grid.selectionIndexPaths = paths; applying = false }
    }
    func collectionView(_ v: NSCollectionView, numberOfItemsInSection section: Int) -> Int { notes.count }
    func collectionView(_ v: NSCollectionView, itemForRepresentedObjectAt path: IndexPath) -> NSCollectionViewItem {
        let item = v.makeItem(withIdentifier: .init("card"), for: path) as! CardItem
        item.show(notes[path.item], library: library); return item
    }
    private func changed() { if !applying { list.picked(grid.selectionIndexPaths.sorted().map { notes[$0.item].id }) } }
    func collectionView(_ v: NSCollectionView, didSelectItemsAt paths: Set<IndexPath>) { changed() }
    func collectionView(_ v: NSCollectionView, didDeselectItemsAt paths: Set<IndexPath>) { changed() }
    func collectionView(_ v: NSCollectionView, pasteboardWriterForItemAt path: IndexPath) -> NSPasteboardWriting? { let i = NSPasteboardItem(); i.setString(notes[path.item].id, forType: .folioNotes); return i }
    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        guard let event = NSApp.currentEvent, let path = grid.indexPathForItem(at: grid.convert(event.locationInWindow, from: nil)) else { return }
        if !grid.selectionIndexPaths.contains(path) { grid.selectionIndexPaths = [path]; changed() }
        NoteMenu.fill(menu, for: workspace.selection, library: library, workspace: workspace)
    }
}

final class CardItem: NSCollectionViewItem {
    private let card = NSView(), picture = NSImageView(), text = NSTextField(wrappingLabelWithString: ""), name = NSTextField(labelWithString: ""), date = NSTextField(labelWithString: "")
    private var load: Task<Void, Never>?
    /// Pictures already made. An edited note leaves its old picture behind, so together they may take only so much.
    static let cache: NSCache<NSString, NSImage> = { let c = NSCache<NSString, NSImage>(); c.totalCostLimit = 64 << 20; return c }()
    static func keep(_ image: NSImage, _ key: NSString, in cache: NSCache<NSString, NSImage> = CardItem.cache) { cache.setObject(image, forKey: key, cost: bytes(image)) }
    /// What the picture's pixels take in memory.
    static func bytes(_ image: NSImage) -> Int { image.representations.reduce(0) { sum, r in
        if let b = r as? NSBitmapImageRep { return sum + b.bytesPerRow * b.pixelsHigh }
        // A picture made from pixels says how many it would have on this display. What counts is how many there are.
        return sum + (r.cgImage(forProposedRect: nil, context: nil, hints: nil).map { $0.bytesPerRow * $0.height } ?? r.pixelsWide * r.pixelsHigh * 4) } }
    /// The ink of a page as pixels, sharp on a Retina display. The strokes themselves are not kept.
    static func picture(_ page: InkPage, dark: Bool) -> NSImage? {
        guard page.bounds.width > 0, page.bounds.height > 0 else { return nil }
        let k = 300 / page.bounds.width, size = NSSize(width: 300, height: max(1, min(400, page.bounds.height * k)))
        guard let c = CGContext(data: nil, width: 600, height: Int((size.height * 2).rounded(.up)), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        // From the top left, as the page counts.
        c.translateBy(x: 0, y: CGFloat(c.height)); c.scaleBy(x: 2 * k, y: -2 * k); c.translateBy(x: -page.x, y: -page.y)
        page.strokes.compactMap(InkShape.init).forEach { $0.draw(in: c, dark: dark) }
        return c.makeImage().map { NSImage(cgImage: $0, size: size) }
    }
    override func loadView() {
        view = NSView(); card.wantsLayer = true; card.layer?.cornerRadius = 8; card.layer?.cornerCurve = .continuous; card.layer?.borderWidth = 1; card.layer?.masksToBounds = true
        picture.imageScaling = .scaleProportionallyUpOrDown; picture.imageAlignment = .alignTop
        text.font = .systemFont(ofSize: 8.5); text.maximumNumberOfLines = 12; text.lineBreakMode = .byWordWrapping; text.isSelectable = false
        name.font = .systemFont(ofSize: 12, weight: .medium); name.alignment = .center; name.lineBreakMode = .byTruncatingTail
        date.font = .systemFont(ofSize: 11); date.textColor = .secondaryLabelColor; date.alignment = .center
        for v in [card, name, date] { v.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(v) }
        for v in [picture, text] { v.translatesAutoresizingMaskIntoConstraints = false; card.addSubview(v) }
        for v in [name, text] { v.setContentCompressionResistancePriority(.defaultLow, for: .horizontal); v.setContentCompressionResistancePriority(.defaultLow, for: .vertical) }
        picture.setContentCompressionResistancePriority(.defaultLow, for: .horizontal); picture.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        NSLayoutConstraint.activate([
            card.topAnchor.constraint(equalTo: view.topAnchor), card.leadingAnchor.constraint(equalTo: view.leadingAnchor), card.trailingAnchor.constraint(equalTo: view.trailingAnchor), card.heightAnchor.constraint(equalToConstant: 142),
            picture.topAnchor.constraint(equalTo: card.topAnchor), picture.bottomAnchor.constraint(equalTo: card.bottomAnchor), picture.leadingAnchor.constraint(equalTo: card.leadingAnchor), picture.trailingAnchor.constraint(equalTo: card.trailingAnchor),
            text.topAnchor.constraint(equalTo: card.topAnchor, constant: 9), text.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 10), text.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -10), text.bottomAnchor.constraint(lessThanOrEqualTo: card.bottomAnchor, constant: -6),
            name.topAnchor.constraint(equalTo: card.bottomAnchor, constant: 7), name.leadingAnchor.constraint(equalTo: view.leadingAnchor), name.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            date.topAnchor.constraint(equalTo: name.bottomAnchor, constant: 1), date.centerXAnchor.constraint(equalTo: view.centerXAnchor),
        ])
    }
    override func prepareForReuse() { super.prepareForReuse(); load?.cancel(); picture.image = nil; text.stringValue = "" }
    override var isSelected: Bool { didSet { paint() } }
    override var highlightState: NSCollectionViewItem.HighlightState { didSet { paint() } }
    private func paint() {
        view.effectiveAppearance.performAsCurrentDrawingAppearance {
            card.layer?.backgroundColor = NSColor.textBackgroundColor.cgColor
            card.layer?.borderColor = (isSelected || highlightState == .forSelection ? NSColor.folioAccent : NSColor.separatorColor).cgColor; card.layer?.borderWidth = isSelected ? 2.5 : 1
        }
        name.textColor = isSelected ? NSColor.folioAccent : .labelColor
    }
    func show(_ n: NoteItem, library: Library) {
        name.stringValue = n.shownTitle; date.stringValue = Recency.stamp(n.date); view.setAccessibilityLabel(n.shownTitle); paint()
        guard n.kind == .pdf || n.strokes > 0 else { text.stringValue = NoteCell.clean(n.snippet); return }
        if n.covered == true { text.stringValue = "Held back until you open it"; return }
        let dark = view.effectiveAppearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua, key = "\(n.id) \(n.stamp) \(dark)" as NSString
        if let image = Self.cache.object(forKey: key) { picture.image = image; return }
        text.stringValue = NoteCell.clean(n.snippet)
        load = Task { [weak self] in
            var image: NSImage?
            if n.kind == .pdf { if let d: NoteDocument = try? await library.call("open", ["id": .string(n.id)]), let url = d.pdfURL { image = await Task.detached { PDFDocument(url: url)?.page(at: 0)?.thumbnail(of: NSSize(width: 300, height: 400), for: .cropBox) }.value } }
            else if let page: InkPage = try? await library.call("ink", ["id": .string(n.id), "page": 0]) {
                image = Self.picture(page, dark: dark)
            }
            guard !Task.isCancelled, let self, let image else { return }
            Self.keep(image, key); picture.image = image; text.stringValue = ""
        }
    }
}

/// The grid of cards. A double click or Return opens the chosen card.
final class CardGrid: NSCollectionView {
    var opened: (() -> Void)?
    override func mouseDown(with event: NSEvent) {
        super.mouseDown(with: event)
        if event.clickCount == 2, selectionIndexPaths.count == 1 { opened?() }
    }
    override func keyDown(with event: NSEvent) {
        if event.keyCode == 36 || event.keyCode == 76, selectionIndexPaths.count == 1 { opened?() } else { super.keyDown(with: event) }
    }
}
