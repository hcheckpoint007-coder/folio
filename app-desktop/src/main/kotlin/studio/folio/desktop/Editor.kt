package studio.folio.desktop

import folio.Doc
import folio.Kind
import java.awt.*
import java.awt.event.*
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.text.*
import javax.swing.undo.CompoundEdit
import javax.swing.undo.UndoManager
import kotlin.math.max

internal enum class Mode { WRITE, READ, PAGE }
internal class Display(val index: Int, val frame: folio.Frame?, val ink: List<folio.Stroke>, val hash: String?, val dark: Boolean,
                       val page: Page, val overlay: java.awt.image.BufferedImage?)

internal class Editor(private val desk: Desk, seed: Doc) {
    val id = seed.id
    val d get() = desk.docs.getValue(id)
    var mode = when {
        seed.pdfHash != null || seed.strokes.isNotEmpty() || seed.kind == Kind.CANVAS -> Mode.PAGE
        else -> Mode.WRITE
    }
    var page = 0
    var flash: String? = null
    var zoom = 1.0
    var count = wordCount(seed.text)
    // Styled paragraph views scale poorly on very large drafts. Keep the same editable
    // UTF-16 Document contract while using Swing's wrapped plain view for long source.
    val source: JTextComponent = if (seed.text.length >= 65_536) JTextArea().apply {
        lineWrap=true
        wrapStyleWord=true
        tabSize=4
    } else JTextPane()
    // Keep the styled reader and its native UI delegates off the first source-layout path.
    val reader: JTextPane by lazy { createReader() }
    private val title = textField(seed.title)
    private val undo = UndoManager().apply { limit = 1200 }
    private val titles = UndoManager()
    private var group: CompoundEdit? = null
    private val generation = AtomicInteger()
    private var pendingOffset: Int? = null
    private val scroll = scroll(source)
    private val readerScroll by lazy { scroll(reader) }
    var visiblePage: PageView? = null
    var frame: folio.Frame? = null
    val positions = mutableMapOf<Int,Point>()

    init {
        source.text = seed.text
        source.caretPosition = 0
        source.accessibleContext.accessibleName = "Markdown source"
        title.accessibleContext.accessibleName = "Document title"
        source.accessibleContext.accessibleDescription = "Control Return opens a citation at the caret. Control Tab leaves the editor. F6 moves between panels."
        source.markRegion("Writing")
        source.key("ctrl ENTER","Follow source reference") { sourceLink(source.caretPosition,false) }
        source.key("meta ENTER","Open source reference beside draft") { sourceLink(source.caretPosition,true) }
        source.key("shift F10","Show editing commands") {
            val at=source.modelToView2D(source.caretPosition)?.bounds ?: Rectangle()
            source.componentPopupMenu.show(source,at.x,at.y+at.height)
        }
        source.enableInputMethods(true)
        source.document.addUndoableEditListener { e ->
            val edit = e.edit
            if ((edit as? DocumentEvent)?.type != DocumentEvent.EventType.CHANGE)
                (group ?: undo).addEdit(edit)
        }
        title.document.addUndoableEditListener(titles)
        source.onEdit(desk::dirty)
        title.onEdit(desk::dirty)
        title.addActionListener { desk.flush(); desk.rebuild() }
        title.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) { desk.flush() }
        })
        source.onClick { e ->
            if (e.isPopupTrigger || source.selectedText != null || e.button != MouseEvent.BUTTON1) return@onClick
            sourceLink(source.viewToModel2D(e.point),e.isMetaDown)
        }
        source.componentPopupMenu = JPopupMenu().apply {
            listOf("Cut" to source::cut,"Copy" to source::copy,"Paste" to source::paste,
                "Ask about selection…" to ::ask).forEach { (name,fn) -> add(name).addActionListener { fn() } }
            addSeparator()
            val formats=JMenu("Insert Markdown")
            fun choice(name: String, run: () -> Unit) {
                formats.add(name).addActionListener { run() }
            }
            fun block(name: String, template: String) = choice(name) {
                source.caretPosition=source.selectionEnd
                insert((if (source.caretPosition>0) "\n\n" else "")+template+"\n\n")
            }
            choice("Inline equation") { insert("\$"+(source.selectedText ?: "x^2")+"\$") }
            choice("Display equation") {
                insert("\n\n\$\$\n"+(source.selectedText ?: "\\frac{a}{b}")+"\n\$\$\n\n")
            }
            block("Table","| Column | Value |\n| :--- | ---: |\n| Item | 1 |")
            block("Task","- [ ] ")
            block("Caption",": Caption")
            choice("Footnote") {
                val text=source.text
                val id=generateSequence(1) { it+1 }.first { "[^$it]" !in text }
                val point=source.selectionEnd
                val body="[^$id]"
                val note="\n\n$body: "
                source.caretPosition=point
                group = CompoundEdit()
                try {
                    source.replaceSelection(body)
                    source.caretPosition=source.document.length
                    source.replaceSelection(note)
                } finally { finishGroup() }
                desk.flush()
                source.requestFocusInWindow()
            }
            add(formats)
        }
        val old = source.transferHandler
        source.transferHandler = object : TransferHandler() {
            override fun canImport(s: TransferSupport) = s.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor) || old.canImport(s)
            override fun importData(s: TransferSupport): Boolean {
                if (s.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor)) return desk.fileDrop().importData(s)
                return old.importData(s)
            }
            override fun exportToClipboard(c: JComponent, clip: java.awt.datatransfer.Clipboard, action: Int) =
                old.exportToClipboard(c,clip,action)
        }
    }

    private fun sourceLink(pos: Int, aside: Boolean) {
        if (pos !in 0..source.document.length) return
        val root = source.document.defaultRootElement
        val para = root.getElement(root.getElementIndex(pos))
        val start=para.startOffset
        val line=source.document.getText(start,minOf(para.endOffset,source.document.length)-start)
        val link=reference.findAll(line).find { pos-start in it.range } ?: return
        desk.follow(link.groupValues[2],aside)
    }

    private fun createReader() = readingPane().apply {
        isEditable=false
        describe("Reading view","Tab moves through headings, links, tasks and equations. Return activates. F6 moves between panels.")
        markRegion("Reading")
        fun activate(at: Int,aside: Boolean) {
            val target=readingTarget(at) ?: return
            when(target.kind) {
                "jump" -> {
                    val offset=document.getProperty(target.value) as? Int ?: return
                    caretPosition=offset
                    modelToView2D(offset)?.bounds?.let { scrollRectToVisible(it) }
                }
                "task" -> toggleTask(target.value as Int)
                "folio" -> desk.follow(target.value as String,aside)
            }
        }
        openReference={ offset,aside -> if (desk.editor===this@Editor && mode==Mode.READ) activate(offset,aside) }
        onClick { event ->
            if (selectedText==null && event.button==MouseEvent.BUTTON1) activate(viewToModel2D(event.point),event.isMetaDown)
        }
        key("ENTER","Activate reference or task") { activate(selectionStart,false) }
        key("meta ENTER","Open beside draft") { activate(selectionStart,true) }
        key("TAB","Next reading item") { if(!stepReadingTarget(false)) transferFocus() }
        key("shift TAB","Previous reading item") { if(!stepReadingTarget(true)) transferFocusBackward() }
        key("alt DOWN","Next heading") { stepReadingTarget(false,true) }
        key("alt UP","Previous heading") { stepReadingTarget(true,true) }
        setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS,setOf(KeyStroke.getKeyStroke("ctrl TAB")))
        setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS,setOf(KeyStroke.getKeyStroke("ctrl shift TAB")))
    }

    fun toggleTask(offset: Int) {
        if (desk.editor !== this || mode!=Mode.READ || offset !in 1 until source.document.length-1) return
        val marker = source.document.getText(offset-1,3)
        if (marker.lowercase() !in setOf("[ ]","[x]")) return
        val caret = source.caretPosition
        source.select(offset,offset+1)
        replaceSelection(if (marker=="[ ]") "x" else " ")
        source.caretPosition=caret
        desk.flush()
        desk.rebuild()
    }

    fun rename(value: String) { if (title.text != value) { title.text = value; titles.discardAllEdits() } }

    // Count the same runs as Java's default non-whitespace regex, without
    // allocating a match result per word on every autosave.
    fun wordCount(value: String): Int {
        var words=0
        var inside=false
        for (c in value) {
            if (c==' ' || c in '\t'..'\r') inside=false
            else if (!inside) { words++; inside=true }
        }
        return words
    }

    fun snapshot() {
        val text = source.document.getText(0,source.document.length)
        count = wordCount(text)
        val next = d.copy(title = title.text.ifBlank { "Untitled" },text = text)
        if (next != d) desk.change(next)
    }

    fun undo(forward: Boolean = false) {
        val manager = if (title.hasFocus()) titles else undo
        if (mode != Mode.WRITE && manager === undo) { mode = Mode.WRITE; desk.rebuild() }
        if (forward && manager.canRedo()) manager.redo() else if (!forward && manager.canUndo()) manager.undo()
    }

    fun moveTo(offset: Int) {
        val i = offset.coerceIn(0,source.document.length)
        pendingOffset = i
        source.caretPosition = i
    }
    fun insert(text: String) {
        if (mode != Mode.WRITE) { mode = Mode.WRITE; desk.rebuild() }
        replaceSelection(text)
        source.requestFocusInWindow()
        desk.flush()
    }

    private fun replaceSelection(text: String) {
        group = CompoundEdit()
        try { source.replaceSelection(text) }
        finally { finishGroup() }
    }

    private fun finishGroup() {
        group?.let { it.end(); if (it.isSignificant) undo.addEdit(it) }
        group = null
    }

    fun ask() {
        val field = if (mode == Mode.READ) reader else source
        if (mode==Mode.PAGE) return desk.alert("Drag across the page, then choose Ask about region.")
        val selection = field.selectedText ?: return desk.alert("Select a passage in the editor or drag across your page first.")
        val from = field.document.createPosition(field.selectionStart)
        val to = field.document.createPosition(field.selectionEnd)
        desk.flush()
        val protected = mode != Mode.WRITE || reference.containsMatchIn(selection) ||
            source.document.getText(0,from.offset).substringAfterLast('\n').trimStart().startsWith('>') ||
            selection.lines().any { it.trimStart().startsWith('>') }
        val evidence = (listOf(d)+referenced(selection,desk.live)).filter { !it.localOnly || d.localOnly }.flatMap { item ->
            item.excerpts.filter { item.resolves(it) && it.quote.isNotBlank() && selection.contains(it.quote) }
        }.distinctBy { it.id }
        val context = d.copy(excerpts=evidence)
        if (protected) desk.services.ask(context,selection)
        else desk.services.ask(context,selection) { replacement ->
            if (desk.editor !== this || from.offset > to.offset ||
                source.document.getText(from.offset,to.offset-from.offset) != selection)
                desk.alert("The original selection changed. Review it again before replacing.")
            else { source.select(from.offset,to.offset); insert(replacement) }
        }
    }

    fun switchTo(next: Mode) {
        desk.flush()
        if (next == Mode.PAGE && desk.splitId == id) desk.splitId = null
        mode = next
        desk.rebuild()
    }
    fun repaintTheme() {
        val fields = if (mode==Mode.READ) listOf(source,reader,title) else listOf(source,title)
        for (field in fields) {
            field.background = Design.paper
            field.foreground = Design.ink
            field.caretColor = Design.accent
            field.selectionColor = Design.mint
            field.selectedTextColor = Design.ink
        }
        source.font = Design.serif(desk.typeSize)
        title.font = Design.serif(desk.typeSize+14,Font.BOLD)
        title.focusRing()
        if (mode==Mode.READ) reader.font = source.font
        if (source !is JTextPane) return
        val spacing = SimpleAttributeSet()
        StyleConstants.setLineSpacing(spacing,.32f)
        if (StyleConstants.getLineSpacing(source.styledDocument.getParagraphElement(0).attributes) != .32f)
            source.styledDocument.setParagraphAttributes(0,source.document.length,spacing,false)
    }

    fun pageView(): JComponent {
        val index = page
        val snap = d
        val view = PageView(desk,this,snap,index)
        visiblePage = view
        val c = desk.pageCache[id]
        val selectedFrame = frame
        val dark = Design.dark
        if (c != null && c.index == index && c.hash == snap.pdfHash && c.frame == selectedFrame &&
            c.ink === snap.strokes && (c.dark == dark || c.overlay == null)) {
            view.loaded(c)
        } else desk.submit("Open page",work = {
            val file=snap.pdfHash?.let(desk.store::blob)
            val sheet=if (file==null) loadPage(snap,index,null,selectedFrame)
                else desk.pdfSurfaces.read(file,index,paths(snap.strokes.filter { it.page==index }))
            Display(index,selectedFrame,snap.strokes,snap.pdfHash,dark,sheet,sheet.prepareDisplay(dark))
        }) {
            if (visiblePage === view) {
                desk.pageCache[id] = it
                view.loaded(it)
            }
        }
        return view.root
    }

    fun content(): JComponent {
        repaintTheme()
        val n = generation.incrementAndGet()
        if (mode == Mode.PAGE) return pageView()
        val read = mode == Mode.READ
        val field = if (read) reader else source
        val pane = if (read) readerScroll else scroll
        val oldScroll = pane.verticalScrollBar.value
        val result = box()
        val header = box().pad(28,0,14,0)
        if (!desk.focus) {
            val trail = listOf(d.project,d.notebook,d.kind.name.lowercase().replaceFirstChar(Char::uppercase)).filter { it.isNotBlank() }
            header.add(label(trail.joinToString("   /   "),Design.accent,Design.ui.deriveFont(12f)).pad(0,0,12,0),BorderLayout.NORTH)
            val titleInSource = d.text.lineSequence().firstOrNull()?.trim() == "# ${d.title}"
            if (!titleInSource) {
                header.add(title,BorderLayout.CENTER)
                header.add(rule(),BorderLayout.SOUTH)
            }
            result.add(header,BorderLayout.NORTH)
        }
        field.focusRing()
        pane.viewport.background = Design.paper
        result.add(pane,BorderLayout.CENTER)
        val area = object : JPanel(BorderLayout()) {
            override fun getInsets(): Insets {
                val margin = max(if (width < 480) 18 else 40,(width-desk.typeSize*36)/2)
                return Insets(if (desk.focus) 26 else 0,margin,14,margin)
            }
        }
        area.background = Design.paper
        area.add(result)
        fun restore() = later {
            if (generation.get() == n) {
                pane.verticalScrollBar.value = oldScroll
                val offset = pendingOffset
                if (!read && offset != null) {
                    field.modelToView2D(offset)?.bounds?.let { field.scrollRectToVisible(it) }
                    pendingOffset = null
                }
            }
        }
        if (read) {
            val snap = d.text
            val docs = desk.live
            val size = desk.typeSize
            val remaining = desk.frame.width - (if (desk.sidebar && desk.widthClass()>0) 232 else 0)
            val space = when {
                desk.focus -> remaining
                desk.splitId!=null -> remaining/2
                desk.inspector!=null && desk.widthClass()==2 -> remaining-302
                else -> remaining
            }
            val lineWidth = (space-100).coerceIn(180,560)
            desk.submit("Prepare reading view",work = { preview(snap,docs,size,lineWidth) }) {
                if (generation.get() == n) { reader.styledDocument = it; reader.caretPosition = 0; restore() }
            }
        } else restore()
        return area
    }
}
