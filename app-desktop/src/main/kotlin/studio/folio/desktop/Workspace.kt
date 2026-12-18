package studio.folio.desktop

import folio.Doc
import folio.Excerpt
import folio.Kind
import java.awt.*
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*
import javax.swing.border.MatteBorder

internal fun Doc.mark() = when (kind) {
    Kind.PDF -> Mark.PDF
    Kind.DRAFT -> Mark.DRAFT
    Kind.CANVAS -> Mark.INK
    Kind.NOTE -> Mark.NOTE
}
private fun String.fit(n: Int) = if (length > n) take(n-1)+"…" else this
private fun gap(h: Int) = Box.createVerticalStrut(h)
private fun small(s: String) = label(s, Design.faint, Design.ui.deriveFont(Font.BOLD,11f)).pad(0,8)
private fun wrap(value: String, face: Font, color: Color, width: Int) = JTextArea(value).apply {
    font = face
    foreground = color
    isOpaque = false
    isEditable = false
    // Descriptive copy stays in the accessibility tree without trapping Tab.
    // Interactive quotations explicitly restore focus and add activation keys.
    isFocusable = false
    lineWrap = true
    wrapStyleWord = true
    border = null
    alignmentX = 0f
    setSize(width,Short.MAX_VALUE.toInt())
    maximumSize = Dimension(Int.MAX_VALUE,preferredSize.height+4)
}

internal fun Desk.rebuild() {
    flush()
    tabs.values.forEach { it.visiblePage?.remember(); it.visiblePage=null }
    val panel = box()
    val tab = editor
    val d = doc
    if (d == null) focus = false
    val aside = splitId?.let { tabs[it] }
    if (!focus) {
        if (sidebar && widthClass() >= 1 && (aside == null || widthClass() == 2)) panel.add(library(),BorderLayout.WEST)
    }
    val center = box()
    if (!focus) center.add(titleBar(),BorderLayout.NORTH)
    val main = box()
    if (d == null || tab == null) main.add(welcome())
    else {
        main.add(toolbar(tab),BorderLayout.NORTH)
        val view = tab.content()
        if (aside != null && !focus) {
            val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT,aside.pageView(),view)
            split.leftComponent.minimumSize = Dimension(250,150)
            split.rightComponent.minimumSize = Dimension(240,150)
            split.border = null
            split.dividerSize = 6
            split.resizeWeight = .47
            split.isContinuousLayout = true
            split.describe("Document divider","Shift Left and Shift Right resize the panes.")
            split.focusRing(inset=0)
            fun resizeBy(step: Int) {
                val lower=split.minimumDividerLocation
                val upper=split.maximumDividerLocation
                if (lower<=upper) split.dividerLocation=(split.dividerLocation+step).coerceIn(lower,upper)
            }
            split.key("shift LEFT","Move divider left") { resizeBy(-24) }
            split.key("shift RIGHT","Move divider right") { resizeBy(24) }
            main.add(split)
            later { split.setDividerLocation(.47) }
        } else main.add(view)
    }
    center.add(main)
    if (!focus) {
        status.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val bottom = box().pad(6,16)
        bottom.add(status,BorderLayout.WEST)
        val footer = if (d == null) "⌘K   Commands" else if (tab?.mode == Mode.PAGE) {
            if (d.kind == Kind.PDF) "${d.excerpts.size} excerpts" else "${d.strokes.size} strokes"
        } else if (tab?.mode == Mode.READ) "Reading view" else "Markdown"
        bottom.add(row(words,label("   ·   $footer",Design.sub,Design.ui.deriveFont(12f))),BorderLayout.EAST)
        center.add(box().apply { add(rule(),BorderLayout.NORTH); add(bottom) },BorderLayout.SOUTH)
    }
    panel.add(center)
    if (!focus && widthClass()==2 && aside==null && d!=null)
        inspector?.let { panel.add(details(it),BorderLayout.EAST) }
    if (frame.focusTraversalPolicy !is WorkspaceTraversal) frame.focusTraversalPolicy=WorkspaceTraversal()
    frame.contentPane = panel
    frame.title = if (d == null) "Folio" else "${d.title.fit(55)}  —  Folio"
    updateStatus()
    frame.revalidate()
    frame.repaint()
    if (tab?.mode == Mode.WRITE) later { tab.source.requestFocusInWindow() }
    if (tab?.mode == Mode.READ) later { tab.reader.requestFocusInWindow() }
}

internal fun Desk.showInspector(section: Panel = inspector ?: Panel.SOURCES) {
    if (widthClass() < 2 || splitId != null) {
        val dialog = JDialog(frame,"Document details",false)
        dialog.dismissWithEscape()
        dialog.contentPane = details(section,dialog)
        dialog.setSize(336,minOf(frame.height,760))
        dialog.setLocationRelativeTo(frame)
        dialog.isVisible = true
    } else { inspector = if (inspector==section) null else section; rebuild() }
}

private fun Desk.titleBar(): JPanel {
    val bar = box(Design.desk).apply { markRegion("Document tabs") }
    bar.add(action("",Mark.LEFT,"Toggle library") {
        if (widthClass() == 0 || (splitId != null && widthClass() == 1)) {
            val popup = JPopupMenu()
            popup.add(library().apply { preferredSize=Dimension(234,frame.height-100) })
            popup.show(frame.rootPane,0,0)
        } else { sidebar = !sidebar; rebuild() }
    }.apply { preferredSize=Dimension(44,40) },BorderLayout.WEST)
    val strip = box(Design.desk).apply { layout = BoxLayout(this,BoxLayout.X_AXIS) }
    tabs.keys.toList().forEach { id ->
        val d = docs[id]?.takeUnless { it.deleted } ?: return@forEach
        val selected = id == current
        val cell = box(if (selected) Design.paper else Design.desk)
        cell.maximumSize = Dimension(230,44)
        val limit = if (tabs.size > 3 || widthClass() == 0) 14 else 23
        cell.add(action(d.title.fit(limit),d.mark(),d.title) { open(id) }.apply {
            isSelected=selected
            foreground = if (selected) Design.accent else Design.sub
            horizontalAlignment = SwingConstants.LEFT
        })
        cell.add(action("",Mark.X,"Close tab ${d.title}") { closeTab(id) },BorderLayout.EAST)
        strip.add(cell)
    }
    strip.add(action("",Mark.PLUS,"New tab  ⌘T") { quickOpen(false) })
    val tabsPane = scroll(strip,true)
    tabsPane.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_NEVER
    tabsPane.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
    tabsPane.preferredSize = Dimension(150,43)
    bar.add(tabsPane)
    bar.add(action("",Mark.RIGHT,"Toggle inspector",inspector!=null && widthClass()==2 && doc!=null && splitId==null) {
        if (doc != null) showInspector()
    }.apply { preferredSize=Dimension(44,40); isEnabled=doc!=null },BorderLayout.EAST)
    val selected = tabs.keys.indexOf(current)
    if (selected >= 0) later { strip.getComponent(selected).bounds.let { strip.scrollRectToVisible(it) } }
    return bar
}

private fun Desk.toolbar(tab: Editor): JPanel {
    val bar = box().apply { markRegion("Document tools") }
    if (focus) {
        bar.add(action("Exit focus",Mark.FOCUS,"Exit focus   Esc") { focus=false; rebuild() },BorderLayout.EAST)
        return bar.pad(10,18,0,18)
    }
    val d = tab.d
    val hasPage = d.kind == Kind.CANVAS || d.kind == Kind.PDF || d.strokes.isNotEmpty()
    val left = row(
        action("Write",hint="Edit Markdown",active=tab.mode==Mode.WRITE) { tab.switchTo(Mode.WRITE) },
        action("Read",hint="Read formatted draft",active=tab.mode==Mode.READ) { tab.switchTo(Mode.READ) }
    )
    if (hasPage) left.add(action(if (d.kind==Kind.PDF) "PDF" else "Ink",active=tab.mode==Mode.PAGE) { tab.switchTo(Mode.PAGE) })
    bar.add(left,BorderLayout.WEST)
    val more = action("",Mark.MORE,"Document actions") { documentMenu() }
    val buttons = row()
    if (splitId == null || widthClass()==2) {
        if (tab.mode != Mode.PAGE) buttons.add(action("Ask",hint="Ask about selection") { tab.ask() })
        else if (widthClass() != 0) buttons.add(action("Split notes",Mark.LEFT) {
            splitId=d.id
            tab.switchTo(Mode.WRITE)
        })
        buttons.add(action("",Mark.FOCUS,"Focus mode") { focus=true; rebuild() })
    }
    buttons.add(more)
    bar.add(buttons,BorderLayout.EAST)
    return box().apply { add(bar.pad(7,10)); add(rule(),BorderLayout.SOUTH) }
}

private fun Desk.library(): JPanel {
    val side = box(Design.desk).apply { markRegion("Library") }
    side.preferredSize = Dimension(232,200)
    side.border = MatteBorder(0,0,0,1,Design.rule)
    val head = column(Design.desk).pad(20,14,8,14)
    head.add(label("Folio",Design.ink,Design.serif(28,Font.BOLD)).apply {
        icon = glyph(Mark.BOOK,25); iconTextGap=10
    }.pad(0,7))
    head.add(gap(20))
    head.add(action("New note",Mark.PLUS,"New note in Inbox   ⌘N",primary=true) { newDoc() }.fillRow(36))
    head.add(gap(8))
    head.add(action("Search library     ⇧⌘F",Mark.FIND) { quickOpen(true) }.fillRow(34))
    head.add(action("Reading queue",Mark.MARK) { collection(folio.assistant.QUEUE) }.fillRow(34))
    head.add(action("Evidence board",Mark.BOOK) { evidence() }.fillRow(34))
    head.add(gap(8))
    head.add(rule())
    side.add(head,BorderLayout.NORTH)
    val list = column(Design.desk).pad(6,12)
    fun item(d: Doc) {
        list.add(action(d.title,d.mark(),d.title,d.id==current) { open(d.id) }.fillRow(34).apply {
            if (d.pinned) icon=glyph(Mark.PIN)
        })
    }
    val pinned = live.filter { it.pinned }
    if (pinned.isNotEmpty()) {
        list.add(small("PINNED"))
        list.add(gap(5))
        pinned.take(20).forEach(::item)
        list.add(gap(18))
    }
    val groups = live.filterNot { it in pinned.take(20) }.groupBy { it.project }
    if (groups.isEmpty() && pinned.isEmpty()) {
        list.add(small("LIBRARY"))
        list.add(gap(8))
        list.add(action("Import PDF…",Mark.PDF) { chooseImport() }.fillRow(32))
    }
    groups.entries.take(30).forEach { (project,items) ->
        list.add(small(project.uppercase().fit(26)))
        list.add(gap(6))
        items.take(24).forEach(::item)
        if (items.size>24) list.add(action("All ${items.size} documents…") { quickOpen(true,"project:\"$project\"") }.fillRow(33))
        list.add(gap(18))
    }
    side.add(scroll(list))
    val foot = column(Design.desk).pad(12,14)
    foot.add(rule())
    foot.add(gap(8))
    foot.add(action("Trash",Mark.BIN) { trash() }.fillRow(32))
    foot.add(action("Pair & sync",Mark.SYNC) { afterSave { services.sync() } }.fillRow(32))
    side.add(foot,BorderLayout.SOUTH)
    return side
}

private fun Desk.welcome(): JPanel {
    val outer = box(layout=GridBagLayout())
    val body = column().pad(18,22)
    body.add(label("F   O   L   I   O",Design.accent,Design.ui.deriveFont(Font.BOLD,12f)))
    body.add(gap(20))
    body.add(label(if(live.isEmpty()) "Start a notebook" else "Open a document",Design.ink,Design.serif(34,Font.BOLD)))
    body.add(gap(10))
    body.add(label("Write offline or drop a PDF here to begin."))
    body.add(gap(24))
    body.add(action("New note    ⌘N",Mark.PLUS,primary=true) { newDoc() }.fillRow(38))
    body.add(gap(6))
    if (live.isNotEmpty()) body.add(action("Quick open    ⌘P",Mark.FIND) { quickOpen(false) }.fillRow(36))
    body.add(action("Import PDF or archive…",Mark.PDF) { chooseImport() }.fillRow(36))
    body.add(gap(22))
    body.add(rule())
    body.add(gap(10))
    body.add(action("Explore the sample workspace",Mark.BOOK) { loadSample() }.fillRow(36))
    outer.add(body)
    return outer
}

private fun Desk.details(section: Panel, dialog: JDialog? = null): JPanel {
    val side = box().apply {
        markRegion("Inspector")
        preferredSize=Dimension(302,200)
        border = MatteBorder(0,1,0,0,Design.rule)
    }
    val tabs = row(gap=0).pad(7,8)
    for ((key,name) in listOf(Panel.OUTLINE to "Outline",Panel.SOURCES to "Sources",Panel.LINKS to "Links")) {
        tabs.add(action(name,active=section==key) {
            if (dialog != null) {
                dialog.contentPane=details(key,dialog)
                dialog.revalidate()
                dialog.repaint()
            } else { inspector=key; rebuild() }
        })
    }
    side.add(box().apply { add(tabs); add(rule(),BorderLayout.SOUTH) },BorderLayout.NORTH)
    val list = column().pad(20,14)
    val d = doc ?: return side
    fun link(name: String, mark: Mark = Mark.PDF, run: () -> Unit) {
        list.add(action(name,mark,run=run).fillRow(33))
    }
    fun sectionTitle(s: String) { list.add(small(s)); list.add(gap(8)) }
    fun hint(s: String) { list.add(wrap(s,Design.ui,Design.sub,245).pad(0,8)) }
    when (section) {
        Panel.OUTLINE -> {
            sectionTitle("IN THIS DOCUMENT")
            val headings = heading.findAll(d.text).toList()
            headings.forEach { h -> link("  ".repeat(h.groupValues[1].length-1)+h.groupValues[2],Mark.DRAFT) { open(d.id,h.range.first) } }
            if (headings.isEmpty()) hint("Add a Markdown heading with # to start an outline.")
            if (d.pdfHash != null || d.strokes.isNotEmpty()) {
                list.add(gap(20))
                sectionTitle("PAGES")
                d.bookmarks.sorted().forEach { page -> link("Bookmark · ${page+1}",Mark.MARK) { open(d.id,page=page) } }
                if (d.pdfHash!=null) list.add(pagePicker(d,editor?.page ?: 0))
                else repeat(minOf(d.pages,120)) { page ->
                    link("${page+1}    ${d.pageText.getOrNull(page)?.lineSequence()?.firstOrNull().orEmpty()}",d.mark()) { open(d.id,page=page) }
                }
            }
            list.add(gap(20))
            link("Version history",Mark.NOTE) { history() }
        }
        Panel.LINKS -> {
            sectionTitle("LINKED DOCUMENTS")
            val links = referenced(d.text,live)
            links.forEach { link(it.title,it.mark()) { open(it.id) } }
            if (links.isEmpty()) hint("Insert a document link to connect these notes.")
            list.add(gap(24))
            val pins = d.strokes.mapNotNull { it.link }.distinct().mapNotNull { live.target(it) }
            if (pins.isNotEmpty()) {
                sectionTitle("PINNED TO INK")
                pins.forEach { item ->
                    link(item.title,item.mark()) { open(item.id) }
                    hint(item.text.substringAfterLast("\n\n").take(160))
                }
                list.add(gap(10))
            }
            sectionTitle("BACKLINKS")
            val refs = live.filter { src -> src != d && d in referenced(src.text,live) }
            refs.forEach { link(it.title,it.mark()) { open(it.id) } }
            if (refs.isEmpty()) hint("No references to this document yet.")
            list.add(gap(20))
            link("Insert link…",Mark.PLUS) { insertLink() }
        }
        Panel.SOURCES -> {
            val papers = live.filter { it.pdfHash != null }.sortedBy { if(it.id == d.id) 0 else if (it.project == d.project) 1 else 2 }
            sectionTitle("RESEARCH LIBRARY")
            if (!d.localOnly) {
                link("Compare project sources…",Mark.FIND) { compareSources() }
                link("Project memory…",Mark.BOOK) { collection(folio.assistant.MEMORY) }
            }
            if (papers.isEmpty()) {
                hint("Import a paper, then drag across a passage to save it here.")
                list.add(gap(12))
            }
            papers.take(25).forEach { paper ->
                link(paper.title) { open(paper.id,aside=paper.id!=d.id) }
                if (paper.missing().isNotEmpty()) {
                    list.add(action("Missing · ${paper.missing()}") { properties(paper.id) }.fillRow(31).apply { foreground=Design.ochre })
                }
                if (paper.excerpts.isEmpty()) hint("Select a passage on the page to cite it.")
                paper.excerpts.take(32).forEach { e ->
                    list.add(gap(13))
                    list.add(excerptCard(paper,e))
                    list.add(gap(12))
                    list.add(rule())
                }
                list.add(gap(14))
            }
            link("Import paper…",Mark.PLUS) { chooseImport() }
        }
    }
    side.add(scroll(list))
    return side
}

private fun Desk.excerptCard(paper: Doc, e: Excerpt): JPanel {
    val card = column().pad(0,8)
    if (!paper.resolves(e)) {
        card.add(label("UNRESOLVED",Design.ochre,Design.ui.deriveFont(Font.BOLD,11f)))
        card.add(wrap(e.quote.take(160),Design.serif(16),Design.sub,245))
        card.add(action("Reattach…",Mark.MARK) {
            reattach=paper.id to e
            open(paper.id,page=e.page.coerceIn(0,paper.pages-1))
            alert("Drag over the corresponding passage on this edition, then choose Reattach passage here.")
        }.fillRow(34))
        return card
    }
    val color = if (e.role=="Conflict") Design.ochre else Design.accent
    card.add(label("${e.role.uppercase()}     /     P. ${e.label}",color,Design.ui.deriveFont(Font.BOLD,11f)))
    card.add(gap(9))
    val quote = wrap(if (e.quote.isBlank()) "Selected region" else "“${e.quote.fit(220)}”",Design.serif(17),Design.ink,245)
    quote.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    quote.describe("${e.role}, page ${e.label}","Return opens this passage. Command Return opens it beside the draft.")
    quote.focusRing(inset=0)
    quote.key("ENTER","Open passage") { follow("folio://excerpt/${e.id}",false) }
    quote.key("meta ENTER","Open passage beside draft") { follow("folio://excerpt/${e.id}",true) }
    quote.onClick { event -> follow("folio://excerpt/${e.id}",event.isMetaDown) }
    quote.transferHandler = object : TransferHandler() {
        override fun getSourceActions(c: JComponent) = if (paper.localOnly || docs[paper.id]?.localOnly != false) NONE else COPY
        override fun createTransferable(c: JComponent) = StringSelection(paper.citation(e))
    }
    quote.addMouseMotionListener(object : MouseAdapter() {
        override fun mouseDragged(event: MouseEvent) { quote.transferHandler.exportAsDrag(quote,event,TransferHandler.COPY) }
    })
    card.add(quote)
    if (e.comment.isNotBlank()) {
        card.add(gap(8))
        card.add(wrap(e.comment.fit(160),Design.ui,Design.sub,245))
    }
    card.add(gap(9))
    val controls = row(
        action("Quote",hint="Insert quotation with citation") { insertInDraft(paper.citation(e),paper) },
        action("Cite",hint="Insert linked paraphrase citation") { insertInDraft(paper.citation(e,false),paper) },
        action("Open",hint="Open beside draft") { follow("folio://excerpt/${e.id}",true) },
        action("",Mark.MORE,"Edit excerpt") { editExcerpt(paper,e,true) },gap=0)
    controls.maximumSize=Dimension(Int.MAX_VALUE,32)
    card.add(controls)
    card.maximumSize=Dimension(Int.MAX_VALUE,card.preferredSize.height)
    return card
}
