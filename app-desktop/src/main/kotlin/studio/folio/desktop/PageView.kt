package studio.folio.desktop

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Rect
import java.awt.*
import java.awt.event.*
import java.awt.datatransfer.StringSelection
import java.awt.geom.Rectangle2D
import javax.imageio.ImageIO
import javax.swing.*
import kotlin.math.*

internal class PageView(
    private val desk: Desk,
    private val editor: Editor,
    private val doc: Doc,
    private val index: Int
) {
    val root = box(Design.desk)
    private val scroller = scroll(box(Design.desk),true)
    private var page: Page? = null
    private var selection: Rect? = null
    private var overlay: java.awt.image.BufferedImage? = null
    private var matches: List<Rect> = emptyList()
    private val excerpts = doc.attached(index)
    private var flash = editor.flash
    private val pageNumber = action("${index+1} / ${doc.pages}",hint="Jump to a physical page") {
        if (doc.kind==Kind.CANVAS) {
            frames()
            return@action
        }
        val raw = JOptionPane.showInputDialog(desk.frame,"Physical page (1–${doc.pages})",(index+1).toString())
        raw?.toIntOrNull()?.let { go(it-1) }
    }
    private val percent = action("Fit",hint = "Fit page width") { zoom(1.0) }
    private val canvas = object : PageSurface(desk.typeSize) {
        override fun getPreferredSize(): Dimension {
            val w = widthForZoom()
            return Dimension(w+32,(w*(page?.height ?: 1024f)/PAGE_WIDTH).roundToInt()+36)
        }
        override fun paintComponent(graphics: Graphics) {
            val p = page ?: return
            val g = quality(graphics)
            val w = widthForZoom()
            val x = (width-w)/2
            val h = (w*p.height/PAGE_WIDTH).roundToInt()
            g.color = Design.rule
            g.fillRect(x-1,15,w+2,h+3)
            g.translate(x,16)
            g.clipRect(0,0,w,h)
            val scale = w/PAGE_WIDTH.toDouble()
            g.scale(scale,scale)
            p.render(g,excerpts,Design.dark,flash,overlay)
            if (matches.isNotEmpty()) {
                g.color=Color(249,189,37,108)
                for (match in matches) g.fill(match.area(PAGE_WIDTH,p.height))
            }
            selection?.let { r ->
                g.color = Color(30,160,140,58)
                g.fill(r.area(PAGE_WIDTH,p.height))
                g.color = Color(0x17675c)
                g.stroke = BasicStroke((1.3/scale).toFloat())
                g.draw(r.area(PAGE_WIDTH,p.height))
            }
            g.dispose()
        }
    }
    private fun widthForZoom() = ((scroller.viewport.extentSize.width-32).coerceIn(180,1000)*editor.zoom).roundToInt()
    private var resumeKeyboard = false
    private fun go(i: Int, keyboard: Boolean = false) {
        if (i in 0 until doc.pages) {
            editor.page = i
            editor.flash = null
            desk.rebuild()
            if (keyboard) editor.visiblePage?.let { next ->
                next.resumeKeyboard = true
                if (next.page != null) later { if (next.canvas.isShowing) next.canvas.requestFocusInWindow() }
            }
        }
    }
    private fun zoom(value: Double, cursor: Point? = null) {
        val oldWidth = widthForZoom()
        val at = scroller.viewport.viewPosition
        val mid = cursor ?: Point(at.x+scroller.viewport.width/2,at.y+scroller.viewport.height/2)
        editor.zoom = value.coerceIn(.55,4.0)
        val ratio = widthForZoom().toDouble()/oldWidth
        percent.text = if (editor.zoom==1.0) "Fit" else "${(editor.zoom*100).roundToInt()}%"
        percent.describe("Fit page width, current "+percent.text)
        canvas.revalidate()
        later {
            scroller.horizontalScrollBar.value = (at.x+mid.x*(ratio-1)).toInt()
            scroller.verticalScrollBar.value = (at.y+mid.y*(ratio-1)).toInt()
            canvas.repaint()
        }
    }

    init {
        val bookmark = index in doc.bookmarks
        val top = row(
            action("",Mark.BACK,"Previous page") { go(index-1) }.apply { isEnabled=index>0 },
            pageNumber,
            action("",Mark.NEXT,"Next page") { go(index+1) }.apply { isEnabled=index+1<doc.pages },
            action("",Mark.MARK,if (bookmark) "Remove bookmark" else "Bookmark page",bookmark) {
                desk.flush()
                val latest = editor.d
                desk.change(latest.copy(bookmarks=if (bookmark) latest.bookmarks-index else latest.bookmarks+index))
                desk.rebuild()
            },
            action("",Mark.MINUS,"Zoom out") { zoom(editor.zoom/1.18) },
            percent,
            action("",Mark.PLUS,"Zoom in") { zoom(editor.zoom*1.18) }
        ).pad(6,8)
        if (desk.splitId == doc.id) top.add(action("",Mark.X,"Close split") { desk.splitId=null; desk.rebuild() })
        if (editor.zoom != 1.0) percent.text = "${(editor.zoom*100).roundToInt()}%"
        percent.describe("Fit page width, current "+percent.text)
        val header = box().apply { add(top); add(rule(),BorderLayout.SOUTH) }
        root.add(header,BorderLayout.NORTH)
        root.add(label("Opening page…").apply { horizontalAlignment=SwingConstants.CENTER })
        root.add(label(if (doc.pdfHash == null) "Drag across ink to select, transcribe or export."
            else "Drag across a passage to highlight, cite or ask.",Design.sub,Design.ui.deriveFont(12f))
            .pad(8,16),BorderLayout.SOUTH)
        canvas.isOpaque=false
        canvas.cursor = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
        scroller.viewport.background = Design.desk
        scroller.viewport.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) { canvas.revalidate(); canvas.repaint() }
        })
        scroller.addMouseWheelListener { e ->
            if (e.isMetaDown || e.isControlDown) {
                val p = SwingUtilities.convertPoint(scroller,e.point,canvas)
                zoom(editor.zoom*1.07.pow(-e.preciseWheelRotation),p)
                e.consume()
            }
        }
        canvas.addMouseListener(object : MouseAdapter() {
            var start = Point()
            init {
                canvas.addMouseMotionListener(object : MouseMotionAdapter() {
                    override fun mouseDragged(e: MouseEvent) {
                        val p = page ?: return
                        val w = widthForZoom()
                        fun x(px: Int) = ((px-(canvas.width-w)/2)/w.toFloat()).coerceIn(0f,1f)
                        fun y(py: Int) = ((py-16)*PAGE_WIDTH/(p.height*w)).coerceIn(0f,1f)
                        selection = Rect(x(min(start.x,e.x)),y(min(start.y,e.y)),x(max(start.x,e.x)),y(max(start.y,e.y)))
                        canvas.repaint()
                    }
                })
            }
            override fun mousePressed(e: MouseEvent) { canvas.requestFocusInWindow(); start=e.point; selection=null; flash=null; matches=emptyList(); canvas.repaint() }
            override fun mouseReleased(e: MouseEvent) {
                val p = page ?: return
                val rect = selection
                if (rect == null || start.distance(e.point) < 5 || rect.left == rect.right || rect.top == rect.bottom) {
                    val w = widthForZoom()
                    val x = (e.x-(canvas.width-w)/2)/w.toDouble()
                    val y = (e.y-16)*PAGE_WIDTH/(p.height*w)
                    val hit = excerpts.lastOrNull { it.rects.any { r -> r.area(1f,1f).contains(x,y.toDouble()) } }
                    if (hit != null) desk.editExcerpt(doc,hit,true)
                    return
                }
                actions(p,rect,e.point)
            }
        })
        installPageAccess(canvas,doc,index,{ go(index + it,keyboard=true) },{ zoom(editor.zoom * it) },
            { selection=it; canvas.repaint() }) { rect ->
            page?.let { actions(it,rect,Point(canvas.visibleRect.centerX.toInt(),canvas.visibleRect.centerY.toInt())) }
        }
    }

    fun showMatch(rects: List<Rect>) {
        matches = rects
        val sheet = page ?: return
        val first = rects.firstOrNull() ?: return
        later {
            scroller.verticalScrollBar.value=(first.top*sheet.height*widthForZoom()/PAGE_WIDTH).toInt()-90
            canvas.repaint()
        }
    }

    fun remember() {
        if (page != null) editor.positions[index] = scroller.viewport.viewPosition
    }

    fun loaded(display: Display) {
        val p = display.page
        overlay=display.overlay
        page = p
        pageNumber.text = if (doc.kind==Kind.CANVAS) p.label.take(14) else "${p.label} / ${doc.pages}"
        pageNumber.accessibleContext.accessibleName = "Jump to page, current " + pageNumber.text
        scroller.setViewportView(canvas)
        (root.layout as BorderLayout).getLayoutComponent(BorderLayout.CENTER)?.let { root.remove(it) }
        root.add(scroller)
        root.revalidate()
        root.repaint()
        if (resumeKeyboard) {
            resumeKeyboard = false
            later {
                val owner=KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                if (canvas.isShowing && (owner == null || owner === desk.frame.rootPane || !owner.isShowing ||
                    SwingUtilities.isDescendingFrom(owner,root))) canvas.requestFocusInWindow()
            }
        }
        if (matches.isNotEmpty()) { showMatch(matches); return }
        val target = flash ?: run {
            editor.positions[index]?.let { at -> later {
                scroller.horizontalScrollBar.value=at.x; scroller.verticalScrollBar.value=at.y
            } }
            return
        }
        later {
            val r = excerpts.find { it.id == target }?.rects?.firstOrNull()
            val focusY = if (r != null) r.top*p.height else p.marks.find { it.stroke.id == target }?.shape?.bounds2D?.y?.toFloat() ?: 0f
            scroller.verticalScrollBar.value = (focusY*widthForZoom()/PAGE_WIDTH).toInt()-90
            once(2700) { flash=null; if (editor.flash == target) editor.flash=null; canvas.repaint() }
        }
    }

    private fun frames() {
        val dialog = JDialog(desk.frame,"Canvas frames",true)
        dialog.dismissWithEscape()
        val list = column().pad(12,12)
        fun show(f: folio.Frame?) {
            dialog.dispose()
            editor.frame=f
            editor.zoom=1.0
            page=null
            editor.positions.remove(index)
            desk.rebuild()
        }
        list.add(action("Fit all ink",Mark.FOCUS) { show(null) }.fillRow(36))
        doc.frames.forEach { f ->
            list.add(action(f.name,Mark.MARK) { show(f) }.fillRow(36))
        }
        val currentPage = page
        if (currentPage != null) {
            list.add(action("Export this view as PNG…") {
                dialog.dispose()
                desk.export("frame.png") { ImageIO.write(currentPage.raster(emptyList()),"png",it) }
            }.fillRow(36))
            list.add(action("Export this view as SVG…") {
                dialog.dispose()
                desk.export("frame.svg") { it.write(currentPage.svg(fullPage).toByteArray()) }
            }.fillRow(36))
        }
        dialog.contentPane=scroll(list)
        dialog.setSize(400,340)
        dialog.setLocationRelativeTo(desk.frame)
        dialog.isVisible=true
    }

    private fun actions(p: Page, rect: Rect, point: Point) {
        val marks = p.selected(rect)
        val menu = JPopupMenu()
        fun add(name: String, task: () -> Unit) { menu.add(name).addActionListener { task() } }
        fun extract(done: (String) -> Unit) {
            val hash = doc.pdfHash
            if (hash == null) done(marks.joinToString(" ") { it.stroke.transcript }.trim())
            else desk.submit("Extract passage",work = { passage(desk.store.blob(hash),index,rect) },done=done)
        }
        if (doc.pdfHash != null) {
            fun select(style: String, old: Excerpt? = null) = desk.submit("Extract passage",work = {
                anchor(desk.store.blob(doc.pdfHash!!),index,rect)
            }) { selected ->
                val item = Excerpt(sourceId=doc.id,hash=doc.pdfHash!!,page=index,label=p.label,
                    quote=selected.quote,context=selected.context,rects=selected.rects,style=style)
                if (old == null) desk.editExcerpt(doc,item,false)
                else if (desk.confirm("Reattach this source?","Replace the original region and quotation on this link? Existing draft text will stay unchanged.")) {
                    desk.editExcerpt(doc,item.copy(id=old.id,comment=old.comment,role=old.role,claim=old.claim),true)
                    desk.reattach=null
                }
            }
            val old = desk.reattach?.takeIf { it.first == doc.id }?.second
            if (old != null && old in doc.excerpts) {
                add("Reattach passage here…") { select(old.style,old) }
                add("Cancel reattachment") { desk.reattach=null }
                menu.addSeparator()
            }
            add("Highlight and cite…") { select("Highlight") }
            add("Underline and cite…") { select("Underline") }
            add("Copy selected text") {
                extract { text -> if (text.isBlank()) desk.alert("No selectable text here. Save the region and add a comment.")
                    else Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text),null) }
            }
        }
        if (doc.kind==Kind.CANVAS && p.world!=null) {
            add("Save as frame…") {
                val name = JOptionPane.showInputDialog(desk.frame,"Frame name") ?: return@add
                val area = rect.area(p.world.width,p.world.height)
                val frame = folio.Frame(name.ifBlank { "Frame ${doc.frames.size+1}" },p.world.x+area.x,p.world.y+area.y,area.width,area.height)
                desk.flush()
                val latest = editor.d
                desk.change(latest.copy(frames=latest.frames+frame))
                desk.rebuild()
            }
        }
        if (marks.isNotEmpty()) {
            val strokes = marks.map { it.stroke }
            add("Recognize handwriting on this Mac…") { desk.inkTranscript(doc,strokes,true) }
            add("Edit ink transcript…") { desk.inkTranscript(doc,strokes,false) }
            add("Insert live ink page in draft…") {
                desk.insertInDraft("[Ink · ${doc.title.replace(']',')')}](folio://stroke/${marks.first().stroke.id})",doc)
            }
            if (doc.pdfHash == null) add("Export ink selection as SVG…") {
                desk.export("ink.svg") { out -> out.write(p.svg(rect).toByteArray()) }
            }
        }
        add("Ask about region…") {
            val pin: ((Doc) -> Boolean)? = if (marks.isEmpty()) null else { response ->
                desk.pinResponse(doc,marks.map { it.stroke.id }.toSet(),response)
            }
            desk.submit("Crop selection",work = { p.raster(excerpts,rect) }) { image ->
                desk.services.ask(editor.d,"",image,pin=pin)
            }
        }
        add("Export selection as PNG…") {
            desk.export("selection.png") { out -> ImageIO.write(p.raster(excerpts,rect),"png",out) }
        }
        menu.show(canvas,point.x,point.y)
    }
}
