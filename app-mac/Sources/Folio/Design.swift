import SwiftUI

/// How Folio looks, in one place, with the names and values the tablet uses (core, folio.design.Token): ivory, graphite and sapphire, type that does
/// the work of boxes. Everything else is the Mac's own: its controls, its sidebar, its spacing and its text sizes.
extension NSColor {
    private static func folio(_ name: String, _ light: UInt32, _ dark: UInt32) -> NSColor {
        func c(_ v: UInt32) -> NSColor { NSColor(srgbRed: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1) }
        return NSColor(name: NSColor.Name(name)) { $0.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? c(dark) : c(light) }
    }
    /// Links, marks and the one thing to press. A person who chose an accent colour for all their apps keeps it.
    static var folioAccent: NSColor { UserDefaults.standard.object(forKey: "AppleAccentColor") == nil ? folioAction : .controlAccentColor }
    /// Around the paper, between panes, behind windows.
    static let folioWorkspace = folio("FolioWorkspace", 0xECEBE7, 0x101216)
    /// The page to read and write on.
    static let folioPaper = folio("FolioPaper", 0xF9F8F4, 0x171B22)
    /// Inspectors, and what stands in for glass.
    static let folioRaised = folio("FolioRaised", 0xFFFEFB, 0x252B35)
    /// Wells, groups and quiet blocks inside another surface.
    static let folioInset = folio("FolioInset", 0xF1F0EC, 0x202630)
    static let folioText = folio("FolioText", 0x20232B, 0xEDEFF3)
    static let folioSecondary = folio("FolioSecondary", 0x555E6D, 0xAAB4C4)
    /// The one action or selection that matters.
    static let folioAction = folio("FolioAction", 0x244FA3, 0xA6C5FF)
    static let folioOnAction = folio("FolioOnAction", 0xFFFFFF, 0x101D35)
    static let folioSelection = folio("FolioSelection", 0xE3EBFA, 0x263955)
    /// Decoration only: nothing depends on seeing it.
    static let folioRule = folio("FolioRule", 0xDBDCD9, 0x353D48)
    /// Edges one has to see.
    static let folioBoundary = folio("FolioBoundary", 0x787E86, 0x8A98AC)
    static let folioFocus = folio("FolioFocus", 0x1747A2, 0xB5D2FF)
    static let folioSuccess = folio("FolioSuccess", 0x176554, 0x83D9BD)
    /// Not settled, out of date, or with a cost to look at.
    static let folioWarning = folio("FolioWarning", 0x885311, 0xF1C178)
    /// It destroys, it failed, or two versions stand against each other.
    static let folioDanger = folio("FolioDanger", 0xA43140, 0xFF9EAA)
    /// What is only supposed, and the second line of a graph.
    static let folioPlum = folio("FolioPlum", 0x704784, 0xD2B1EC)
    /// What lies around a page, under the name the older screens use.
    static var folioDesk: NSColor { folioWorkspace }
}
extension Color {
    static var folioAccent: Color { Color(nsColor: .folioAccent) }
    static var folioWarning: Color { Color(nsColor: .folioWarning) }
    static var folioDanger: Color { Color(nsColor: .folioDanger) }
    static var folioSuccess: Color { Color(nsColor: .folioSuccess) }
    static var folioPlum: Color { Color(nsColor: .folioPlum) }
    static var folioInset: Color { Color(nsColor: .folioInset) }
    static var folioWorkspace: Color { Color(nsColor: .folioWorkspace) }
    static var folioPaper: Color { Color(nsColor: .folioPaper) }
    static var folioRaised: Color { Color(nsColor: .folioRaised) }
    static var folioText: Color { Color(nsColor: .folioText) }
    static var folioSecondary: Color { Color(nsColor: .folioSecondary) }
    static var folioAction: Color { Color(nsColor: .folioAction) }
    static var folioRule: Color { Color(nsColor: .folioRule) }
    static var folioBoundary: Color { Color(nsColor: .folioBoundary) }
}
extension ShapeStyle where Self == Color {
    /// Not settled, out of date, or with a cost to look at.
    static var folioWarning: Color { Color(nsColor: .folioWarning) }
    /// It destroys, it failed, or two versions stand against each other.
    static var folioDanger: Color { Color(nsColor: .folioDanger) }
}
