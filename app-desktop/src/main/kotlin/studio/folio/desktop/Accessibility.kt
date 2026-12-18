package studio.folio.desktop

import folio.Doc
import folio.Rect
import java.awt.*
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.accessibility.*
import javax.swing.*
import javax.swing.border.AbstractBorder
import javax.swing.text.JTextComponent
import kotlin.math.roundToInt

internal fun <T : JComponent> T.describe(name: String, help: String? = null): T = apply {
    accessibleContext.accessibleName=name
    if (help!=null) accessibleContext.accessibleDescription=help
}

internal fun JComponent.key(stroke: String, title: String, task: () -> Unit) {
    val id = "folio.$stroke"
    inputMap.put(requireNotNull(KeyStroke.getKeyStroke(stroke)),id)
    actionMap.put(id,object : AbstractAction(title) {
        override fun actionPerformed(event: ActionEvent?) = task()
    })
}

internal class FocusRing(private val outline: Boolean=false, private val inset: Int=3) : AbstractBorder() {
    override fun getBorderInsets(c: Component, insets: Insets) = insets.apply { set(inset,inset,inset,inset) }
    override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, w: Int, h: Int) {
        if (!c.hasFocus() && !outline) return
        val r=if (c is JComponent) c.visibleRect else Rectangle(x,y,w,h)
        if (r.width<6 || r.height<6) return
        val a=quality(g)
        a.color=if (c.hasFocus()) Design.accent else Design.faint
        a.stroke=BasicStroke(if (c.hasFocus()) 2f else 1f)
        a.drawRoundRect(r.x+1,r.y+1,r.width-3,r.height-3,6,6)
        a.dispose()
    }
}

internal fun JComponent.focusRing(outline: Boolean=false, inset: Int=3) {
    border=FocusRing(outline,inset)
    isFocusable=true
    if (getClientProperty("folio.focus")!=null) return
    putClientProperty("folio.focus",true)
    addFocusListener(object : FocusAdapter() {
        override fun focusGained(e: FocusEvent) { repaint() }
        override fun focusLost(e: FocusEvent) { repaint() }
    })
}

internal fun JComponent.markRegion(region: String) {
    putClientProperty("folio.region",region)
    if (accessibleContext.accessibleName.isNullOrEmpty()) accessibleContext.accessibleName=region
}

internal fun JComponent.descendants(): Sequence<JComponent> = sequence {
    yield(this@descendants)
    for (child in components) if (child is JComponent) yieldAll(child.descendants())
}

/** Keep Tab within each logical panel before moving to the next. Position-based
 * traversal would alternate between library, document and inspector rows. */
internal class WorkspaceTraversal : ContainerOrderFocusTraversalPolicy() {
    override fun accept(c: Component): Boolean {
        if (!c.isShowing || !c.isEnabled || !c.isFocusable) return false
        return when (c) {
            is AbstractButton -> c.getClientProperty("folio.button")==true
            is JTextComponent, is JList<*>, is JComboBox<*>, is PageSurface, is JSplitPane -> true
            else -> false
        }
    }
}

internal fun JDialog.dismissWithEscape() {
    rootPane.registerKeyboardAction({ dispose() }, KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW)
}

/** Walk real, currently visible regions in the order of the component tree.
 * Empty, disabled and hidden panels do not claim an F6 stop. */
internal fun JComponent.regionTargets(owner: Component?, backward: Boolean): List<JComponent> {
    val stops=descendants().filter { it.getClientProperty("folio.region")!=null && it.isShowing && it.isEnabled }
        .mapNotNull { region ->
            val first=region.descendants().firstOrNull {
                it.isShowing && it.isEnabled && it.isFocusable &&
                    (it is AbstractButton || it is JTextComponent || it.getClientProperty("folio.focus")!=null)
            }
            first?.let { region to it }
        }.toList()
    val at=stops.indexOfLast { (region,_) ->
        owner===region || (owner!=null && SwingUtilities.isDescendingFrom(owner,region))
    }
    val origin=if (at<0 && backward) 0 else at
    return (1..stops.size).map { i -> stops[Math.floorMod(origin+if(backward) -i else i,stops.size)].second }
}

internal fun Desk.cycleRegion(backward: Boolean) {
    val owner=KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    val root=frame.contentPane as? JComponent ?: return
    for (target in root.regionTargets(owner,backward)) if (target.requestFocusInWindow()) return
}

/** Expose commands as native Java Accessibility actions, with the exact
 * same bindings and validation as keyboard users. Do not expose raw points. */
internal open class PageSurface(val textSize: Int=18) : JPanel() {
    private var actions: List<Pair<String,Action>> = emptyList()
    fun exposeCommands(keys: List<String>) {
        actions=keys.map { stroke ->
            val id=inputMap[KeyStroke.getKeyStroke(stroke)]
            val action=checkNotNull(actionMap[id])
            action.getValue(Action.NAME).toString() to action
        }
    }
    override fun getAccessibleContext(): AccessibleContext {
        if (accessibleContext==null) accessibleContext=object : AccessibleJPanel(), AccessibleAction {
            override fun getAccessibleRole()=AccessibleRole.CANVAS
            override fun getAccessibleAction(): AccessibleAction=this
            override fun getAccessibleActionCount()=actions.size
            override fun getAccessibleActionDescription(i: Int)=actions.getOrNull(i)?.first
            override fun doAccessibleAction(i: Int): Boolean {
                val (name,action)=actions.getOrNull(i) ?: return false
                if (!isEnabled || !action.isEnabled) return false
                val run={
                    if (isEnabled && action.isEnabled) action.actionPerformed(ActionEvent(this@PageSurface,ActionEvent.ACTION_PERFORMED,name))
                }
                if (SwingUtilities.isEventDispatchThread()) run() else later(run)
                return true
            }
        }
        return accessibleContext
    }
}

/** Styled reading documents are replaced as a unit after preview rendering.
 * A link retained by a screen reader must never activate in a newer document. */
internal class ReadingSurface : JTextPane() {
    var openReference: ((Int,Boolean)->Unit)?=null
    private var indexed: javax.swing.text.Document?=null
    private var links=emptyList<ReadingTarget>()
    init {
        addPropertyChangeListener("document") {
            indexed=null
            links=emptyList()
        }
    }

    private fun references(): List<ReadingTarget> {
        val current=styledDocument
        if (current!==indexed) {
            val result=mutableListOf<ReadingTarget>()
            current.render {
                var index=0
                while(index<current.length) {
                    val element=current.getCharacterElement(index)
                    val target=readingTarget(index)
                    if (target!=null && (target.kind=="jump" || target.kind=="folio" && target.value.toString().startsWith("folio://"))) {
                        result.add(target)
                    }
                    index=target?.end ?: element.endOffset
                }
            }
            indexed=current
            links=result
        }
        return links
    }

    override fun getAccessibleContext(): AccessibleContext {
        if (accessibleContext==null) accessibleContext=object : AccessibleJEditorPane(), AccessibleHypertext {
            override fun getLinkCount()=references().size
            override fun getLinkIndex(charIndex: Int)=references().indexOfFirst { charIndex in it.start until it.end }
            override fun getLink(index: Int): AccessibleHyperlink? {
                val link=references().getOrNull(index) ?: return null
                val snapshot=document
                val label=snapshot.getText(link.start,link.end-link.start).trim().ifBlank { "Linked figure" }
                return object : AccessibleHyperlink() {
                    override fun isValid()=document===snapshot && openReference!=null
                    override fun getStartIndex()=link.start
                    override fun getEndIndex()=link.end
                    override fun getAccessibleActionCount()=if (link.kind=="jump") 1 else 2
                    override fun getAccessibleActionDescription(i: Int)=when {
                        i==0 -> "Open $label"
                        i==1 && link.kind!="jump" -> "Open $label beside draft"
                        else -> null
                    }
                    override fun getAccessibleActionObject(i: Int)=if (i in 0 until accessibleActionCount) link.value else null
                    override fun getAccessibleActionAnchor(i: Int)=if (i in 0 until accessibleActionCount) label else null
                    override fun doAccessibleAction(i: Int): Boolean {
                        if (!isValid || i !in 0 until accessibleActionCount) return false
                        val run={ if (isValid) openReference?.invoke(link.start,i==1); Unit }
                        if (SwingUtilities.isEventDispatchThread()) run() else later(run)
                        return true
                    }
                }
            }
        }
        return accessibleContext
    }
}

internal fun readablePage(doc: Doc,index: Int): String = buildString {
    if (index==0 && doc.pdfHash==null && doc.text.isNotBlank()) appendLine(doc.text)
    doc.pageText.getOrNull(index)?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
    val ink=doc.strokes.filter { it.page==index }
    if (ink.isNotEmpty()) {
        appendLine("\nInk · ${ink.size} strokes")
        val words=ink.map { it.transcript.trim() }.filter { it.isNotBlank() }.distinct()
        appendLine(words.joinToString("\n").ifBlank { "No reviewed transcript on this page." })
    }
    doc.attached(index).forEachIndexed { i,e ->
        appendLine("\nExcerpt ${i+1} · ${e.role}")
        if (e.quote.isNotBlank()) appendLine(e.quote)
        if (e.comment.isNotBlank()) appendLine("Comment · ${e.comment}")
    }
}.trim().ifEmpty { "No readable text on this page. Use Recognize Page Text in Research to review a local transcription." }

/** Comparable keyboard path for the image-backed PDF/ink surface. Coordinates stay
 * normalized so selection, zoom and page rotation use the pointer code's exact path. */
internal fun installPageAccess(
    canvas: JComponent, doc: Doc, index: Int, turn: (Int)->Unit, zoom: (Double)->Unit,
    select: (Rect?)->Unit, open: (Rect)->Unit
) {
    val page="${doc.title}, page ${index+1} of ${doc.pages}"
    val help="T reads page text. Arrows move a selection. Shift resizes it. Option adjusts precisely. " +
        "N and P select excerpts. Return opens actions. Page Up and Page Down turn pages. Plus and minus zoom."
    canvas.describe(page,help)
    canvas.markRegion("Page")
    canvas.focusRing(inset=0)
    val excerpts=doc.attached(index).filter { it.rects.isNotEmpty() }
    var at=-1
    val start=Rect(.18f,.14f,.7f,.23f)
    var region: Rect?=null
    fun update(rect: Rect?,message: String?=null) {
        region=rect
        select(rect)
        if (rect!=null) {
            val width=canvas.width-32
            val height=canvas.height-36
            if (width>0 && height>0) {
                val bounds=rect.area(width.toFloat(),height.toFloat()).bounds
                bounds.translate(16,16); bounds.grow(8,8)
                canvas.scrollRectToVisible(bounds)
            }
        }
        val status=message ?: rect?.let {
            fun pct(n: Float)=(n*100).roundToInt()
            "Selection ${pct(it.left)}, ${pct(it.top)} to ${pct(it.right)}, ${pct(it.bottom)} percent."
        }.orEmpty()
        canvas.accessibleContext.accessibleDescription="$status $help".trim()
    }
    fun adjust(dx: Int,dy: Int,resize: Boolean,amount: Float) {
        val r=region ?: start
        if (resize) update(r.copy(right=(r.right+dx*amount).coerceIn(minOf(1f,r.left+.005f),1f),
            bottom=(r.bottom+dy*amount).coerceIn(minOf(1f,r.top+.005f),1f)))
        else {
            val x=(dx*amount).coerceIn(-r.left,1-r.right)
            val y=(dy*amount).coerceIn(-r.top,1-r.bottom)
            update(Rect(r.left+x,r.top+y,r.right+x,r.bottom+y))
        }
    }
    fun excerpt(delta: Int) {
        if (excerpts.isEmpty()) { update(null,"No saved excerpts."); return }
        at=if (at<0 && delta<0) excerpts.lastIndex else Math.floorMod(at+delta,excerpts.size)
        val e=excerpts[at]
        update(Rect(e.rects.minOf { it.left },e.rects.minOf { it.top },e.rects.maxOf { it.right },e.rects.maxOf { it.bottom }),
            "Excerpt ${at+1} of ${excerpts.size}. ${e.quote} ${e.comment}")
    }
    for ((name,dx,dy) in listOf(Triple("LEFT",-1,0),Triple("RIGHT",1,0),Triple("UP",0,-1),Triple("DOWN",0,1))) {
        for (modifier in listOf("","shift ","alt ","alt shift ")) {
            val verb=if ("shift" in modifier) "Resize region" else "Move region"
            canvas.key(modifier+name,"$verb ${name.lowercase()}") { adjust(dx,dy,"shift" in modifier,if ("alt" in modifier) .0025f else .025f) }
        }
    }
    canvas.key("N","Next excerpt") { excerpt(1) }
    canvas.key("P","Previous excerpt") { excerpt(-1) }
    canvas.key("PAGE_UP","Previous page") { turn(-1) }
    canvas.key("PAGE_DOWN","Next page") { turn(1) }
    canvas.key("EQUALS","Zoom in") { zoom(1.18) }
    canvas.key("shift EQUALS","Zoom in") { zoom(1.18) }
    canvas.key("MINUS","Zoom out") { zoom(1.0/1.18) }
    canvas.key("SPACE","Start region") { update(start) }
    canvas.key("ENTER","Region actions") { val r=region ?: start; update(r); open(r) }
    canvas.key("ESCAPE","Clear selection") { update(null) }
    canvas.key("T","Read available page text") {
        val area=JTextArea(readablePage(doc,index),18,42).apply {
            font=Design.serif((canvas as? PageSurface)?.textSize ?: 18)
            lineWrap=true; wrapStyleWord=true; isEditable=false; caretPosition=0
            background=Design.paper; foreground=Design.ink
            describe(page)
            focusRing()
        }
        val dialog=JDialog(SwingUtilities.getWindowAncestor(canvas),page,Dialog.ModalityType.APPLICATION_MODAL)
        dialog.contentPane=scroll(area)
        dialog.dismissWithEscape()
        val screen=GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        dialog.setSize(minOf(760,screen.width-40),minOf(560,screen.height-60))
        dialog.setLocationRelativeTo(canvas)
        later { area.requestFocusInWindow() }
        dialog.isVisible=true
    }
    (canvas as? PageSurface)?.exposeCommands(buildList {
        add("T")
        add("ENTER")
        if (index>0) add("PAGE_UP")
        if (index+1<doc.pages) add("PAGE_DOWN")
        if (excerpts.isNotEmpty()) { add("N"); add("P") }
        add("EQUALS"); add("MINUS"); add("SPACE")
        for (key in listOf("UP","DOWN","LEFT","RIGHT")) { add(key); add("shift $key") }
        add("ESCAPE")
    })
}

internal data class ReadingTarget(val start: Int, val end: Int, val kind: String, val value: Any, val title: String)

/** Traversal uses actual character attributes, including the stripped footnote/task markers. */
internal fun JTextPane.readingTarget(offset: Int): ReadingTarget? {
    if (offset !in 0 until document.length) return null
    val e=styledDocument.getCharacterElement(offset)
    val style=e.attributes
    val kind=listOf("task","jump","folio","heading","formula").firstOrNull { style.isDefined(it) } ?: return null
    val value=style.getAttribute(kind)
    // Bold and italic runs inside a single link must not become extra Tab stops.
    var start=e.startOffset
    var end=minOf(e.endOffset,document.length)
    if (kind=="folio" || kind=="heading") {
        fun same(element: javax.swing.text.Element): Boolean {
            val attrs=element.attributes
            return attrs.getAttribute(kind)==value && (kind!="heading" ||
                element.parentElement===e.parentElement && !attrs.isDefined("folio") &&
                    !attrs.isDefined("task") && !attrs.isDefined("jump") && !attrs.isDefined("formula"))
        }
        while (start>0) {
            val prior=styledDocument.getCharacterElement(start-1)
            if (!same(prior)) break
            start=prior.startOffset
        }
        while (end<document.length) {
            val next=styledDocument.getCharacterElement(end)
            if (!same(next)) break
            end=minOf(next.endOffset,document.length)
        }
    }
    val text=document.getText(start,minOf(180,end-start)).trim()
    val title=when(kind) {
        "task" -> if ('☑' in text) "Checked task. Return to uncheck." else "Unchecked task. Return to check."
        "jump" -> if (value.toString().startsWith("note-back:")) "Back to reference $text" else "Footnote $text"
        "heading" -> "Heading level $value. $text"
        "formula" -> "Equation $value"
        else -> "Link $text. Return to open. Command Return to open beside draft."
    }
    return ReadingTarget(start,end,kind,value,title)
}

internal fun JTextPane.stepReadingTarget(back: Boolean, headings: Boolean=false): Boolean {
    var pos=if (back) selectionStart-1 else selectionEnd
    if (selectionStart==selectionEnd && back) pos=(readingTarget(pos+1)?.start ?: (pos+1))-1
    while (pos in 0 until document.length) {
        val target=readingTarget(pos)
        if (target!=null && (!headings || target.kind=="heading")) {
            select(target.start,minOf(target.end,document.length))
            caret.isSelectionVisible=true
            accessibleContext.accessibleDescription=target.title
            modelToView2D(target.start)?.bounds?.let { scrollRectToVisible(it) }
            return true
        }
        val element=styledDocument.getCharacterElement(pos)
        pos=if (back) (target?.start ?: element.startOffset)-1 else target?.end ?: element.endOffset
    }
    return false
}
