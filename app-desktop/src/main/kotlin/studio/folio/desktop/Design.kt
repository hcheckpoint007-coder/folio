package studio.folio.desktop

import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import javax.swing.*
import javax.swing.border.EmptyBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

internal object Design {
    var dark = false
    fun tone(day: Int, night: Int) = Color(if (dark) night else day)
    val desk get() = tone(0xf0efeb, 0x151817)
    val paper get() = tone(0xfffefa, 0x202422)
    val ink get() = tone(0x202622, 0xecefe9)
    val sub get() = tone(0x555f5b, 0xb8c0bc)
    val faint get() = tone(0x59645c, 0xa4b0a7)
    val accent get() = tone(0x17675c, 0x88d6bd)
    val mint get() = tone(0xd8ede6, 0x20473c)
    val rule get() = tone(0xdddcd5, 0x38403b)
    val hover get() = tone(0xe7e7e0, 0x303832)
    val ochre get() = tone(0x9b521d, 0xf0b680)
    val ui get() = UIManager.getFont("Label.font")?.deriveFont(Font.PLAIN,13f) ?: Font("Dialog", 0, 13)
    fun serif(size: Int, style: Int = 0) = Font("Serif", style, size)
}

internal fun quality(graphics: Graphics): Graphics2D = (graphics.create() as Graphics2D).apply {
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
}

internal enum class Mark(vararg val paths: IntArray) {
    BOOK(intArrayOf(3,4,9,2,12,4,15,2,21,4,21,20,15,18,12,20,9,18,3,20,3,4),intArrayOf(12,5,12,19)),
    NOTE(intArrayOf(6,3,18,3,18,21,6,21,6,3),intArrayOf(4,7,8,7),intArrayOf(4,12,8,12),intArrayOf(4,17,8,17)),
    PDF(intArrayOf(5,2,14,2,19,7,19,22,5,22,5,2),intArrayOf(14,2,14,7,19,7),intArrayOf(9,12,15,12),intArrayOf(9,16,13,16)),
    DRAFT(intArrayOf(4,6,4,20,18,20),intArrayOf(9,15,10,11,19,2,22,5,13,14,9,15)),
    PLUS(intArrayOf(5,12,19,12),intArrayOf(12,5,12,19)),
    FIND(intArrayOf(15,15,21,21)),
    X(intArrayOf(6,6,18,18),intArrayOf(18,6,6,18)),
    BACK(intArrayOf(15,5,8,12,15,19)),
    NEXT(intArrayOf(9,5,16,12,9,19)),
    LEFT(intArrayOf(3,4,21,4,21,20,3,20,3,4),intArrayOf(9,4,9,20)),
    RIGHT(intArrayOf(3,4,21,4,21,20,3,20,3,4),intArrayOf(15,4,15,20)),
    FOCUS(intArrayOf(3,9,3,4,8,4),intArrayOf(16,4,21,4,21,9),intArrayOf(3,15,3,20,8,20),intArrayOf(16,20,21,20,21,15)),
    PIN(intArrayOf(8,4,16,4,16,11,19,15,5,15,8,11,8,4),intArrayOf(12,15,12,21)),
    CHECK(intArrayOf(4,13,9,18,20,6)),
    MARK(intArrayOf(6,3,18,3,18,21,12,16,6,21,6,3)),
    INK(intArrayOf(3,19,7,7,18,4,20,6,17,17,5,21,3,19,11,11)),
    MORE, MINUS(intArrayOf(5,12,19,12)),
    SYNC(intArrayOf(4,11,8,6,19,6,15,2),intArrayOf(20,13,16,18,5,18,9,22)),
    BIN(intArrayOf(4,6,20,6),intArrayOf(9,3,15,3),intArrayOf(6,6,7,21,17,21,18,6))
}

internal fun glyph(mark: Mark, size: Int = 17) = object : Icon {
    override fun getIconWidth() = size
    override fun getIconHeight() = size
    override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
        val a = quality(g)
        a.translate(x, y)
        a.scale(size/24.0,size/24.0)
        a.color = c.foreground
        a.stroke = BasicStroke(1.85f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        mark.paths.forEach { coords ->
            val line = Path2D.Double()
            line.moveTo(coords[0].toDouble(),coords[1].toDouble())
            for (i in 2 until coords.size step 2) line.lineTo(coords[i].toDouble(),coords[i+1].toDouble())
            a.draw(line)
        }
        if (mark == Mark.FIND) a.drawOval(3,3,13,13)
        if (mark == Mark.MORE) for (i in 5..19 step 7) a.fillOval(i-2,10,4,4)
        a.dispose()
    }
}

internal fun label(s: String, color: Color = Design.sub, face: Font = Design.ui) = JLabel().apply {
    putClientProperty("html.disable", true)
    text = s
    foreground = color
    font = face
    alignmentX = 0f
}

internal fun action(
    title: String, mark: Mark? = null, hint: String = title,
    active: Boolean = false, primary: Boolean = false, run: () -> Unit
) = object : JButton() {
    init {
        putClientProperty("html.disable", true)
        text = title
        font = Design.ui.deriveFont(if (active || primary) Font.BOLD else Font.PLAIN)
        if (mark != null) icon = glyph(mark)
        iconTextGap = 7
        border = EmptyBorder(6, if (title.isEmpty()) 7 else 10, 6, if (title.isEmpty()) 7 else 10)
        foreground = if (primary) Design.paper else if (active) Design.accent else Design.ink
        isRolloverEnabled = true
        isBorderPainted = false
        isContentAreaFilled = false
        isOpaque = false
        isFocusPainted = false
        toolTipText = if (hint.startsWith("<html>",ignoreCase=true)) " "+hint else hint
        getAccessibleContext().accessibleName = if (title.isBlank() || hint.contains(title,true)) hint else "$title · $hint"
        putClientProperty("folio.button",true)
        isSelected=active
        isFocusable=true
        key("ENTER","Activate") { doClick(0) }
        addFocusListener(object : java.awt.event.FocusAdapter() {
            override fun focusGained(e: java.awt.event.FocusEvent) {
                scrollRectToVisible(Rectangle(0,0,width,height))
                repaint()
            }
            override fun focusLost(e: java.awt.event.FocusEvent) { repaint() }
        })
        alignmentX = 0f
        addActionListener { run() }
    }
    override fun paintComponent(g: Graphics) {
        val a = quality(g)
        a.color = when {
            primary -> Design.accent
            active || model.isPressed -> Design.mint
            model.isRollover -> Design.hover
            else -> Color(0,true)
        }
        a.fillRoundRect(1,1,width-2,height-2,10,10)
        if (hasFocus()) {
            a.color = if (primary) Design.paper else Design.accent
            a.stroke=BasicStroke(2f)
            val inset=if(primary) 3 else 1
            a.drawRoundRect(inset,inset,width-2*inset-1,height-2*inset-1,8,8)
        }
        a.dispose()
        super.paintComponent(g)
    }
}

internal fun <T : JComponent> T.fillRow(height: Int) = apply {
    maximumSize = Dimension(Int.MAX_VALUE,height)
    preferredSize = Dimension(preferredSize.width,height)
    alignmentX = 0f
    if (this is AbstractButton) horizontalAlignment = SwingConstants.LEFT
}
internal fun <T : JComponent> T.pad(t: Int, l: Int, b: Int = t, r: Int = l) = apply {
    border = EmptyBorder(t,l,b,r)
}
internal fun box(color: Color = Design.paper, layout: LayoutManager = BorderLayout()) =
    JPanel(layout).apply { background = color; alignmentX = 0f }
internal fun row(vararg parts: Component, gap: Int = 2) =
    box(layout = FlowLayout(FlowLayout.LEFT, gap, 0)).apply {
        isOpaque = false
        parts.forEach { add(it) }
    }
internal fun column(color: Color = Design.paper) = object : JPanel(), Scrollable {
    init { layout = BoxLayout(this,BoxLayout.Y_AXIS); background = color; alignmentX = 0f }
    override fun getPreferredScrollableViewportSize() = preferredSize
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = 18
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = r.height
} as JPanel
internal fun scroll(content: JComponent, horizontal: Boolean = false) = JScrollPane(content).apply {
    border = null
    viewport.background = content.background
    isOpaque = false
    verticalScrollBar.unitIncrement = 18
    if (!horizontal) horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
}
// Folio paints its own border and backgrounds. Skip Aqua's heavyweight native
// search-field painter while retaining JTextField's model, IME and key map.
internal fun textField(value: String = "", columns: Int = 16): JTextField = object : JTextField(value,columns) {
    override fun updateUI() { setUI(javax.swing.plaf.basic.BasicTextFieldUI()) }
}.apply {
    foreground = Design.ink
    caretColor = Design.ink
    background = Design.paper
    selectionColor = Design.mint
    selectedTextColor = Design.ink
    font = Design.ui
    focusRing(outline=true,inset=2)
    border = BorderFactory.createCompoundBorder(border,EmptyBorder(4,6,4,6))
}
internal fun JTextComponent.onEdit(run: () -> Unit) {
    document.addDocumentListener(object : DocumentListener {
        override fun changedUpdate(e: DocumentEvent) {}
        override fun removeUpdate(e: DocumentEvent) = run()
        override fun insertUpdate(e: DocumentEvent) = run()
    })
}
internal fun JComponent.onClick(run: (MouseEvent) -> Unit) {
    addMouseListener(object : MouseAdapter() { override fun mouseClicked(e: MouseEvent) = run(e) })
}
internal fun rule() = box(Design.rule).apply { preferredSize = Dimension(1,1); maximumSize = Dimension(Int.MAX_VALUE,1) }
