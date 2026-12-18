package studio.folio.desktop

import folio.Doc
import folio.Hit
import folio.Kind
import java.awt.*
import java.awt.event.*
import javax.swing.*
import javax.swing.text.JTextComponent

private data class Command(val group: String, val name: String, val key: String, val task: () -> Unit)
private fun Desk.commands(): List<Command> = buildList {
    var group = "File"
    fun item(name: String, key: String = "", task: () -> Unit) { add(Command(group,name,key,task)) }
    item("New Note","meta N") { newDoc() }
    item("New Draft","meta shift N") { newDoc(Kind.DRAFT) }
    item("Open Tab…","meta T") { quickOpen(false) }
    item("Quick Open…","meta P") { quickOpen(false) }
    item("Import PDF or Archive…","meta O") { chooseImport() }
    item("Save","meta S") { retry() }
    item("Save Snapshot","meta shift S") { flush(); doc?.let { change(it) } }
    item("Export Workspace…") { archive() }
    item("Export Markdown…") { exportDraft(false) }
    item("Export Portable Markdown…") { exportPortable() }
    item("Export Draft with Sources…") { exportDraft(true) }
    item("Export Annotated PDF…") { annotatedPdf() }
    item("Export Flattened Pages…") { exportPages() }
    item("Print or Save as PDF…","meta shift P") { printCurrent() }
    item("Close Tab","meta W") { if (current != null) closeTab() else close() }
    group = "Edit"
    item("Undo","meta Z") { editor?.undo() }
    item("Redo","meta shift Z") { editor?.undo(true) }
    fun active() = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner as? JTextComponent
    item("Cut","meta X") { active()?.cut() }
    item("Copy","meta C") { active()?.copy() }
    item("Paste","meta V") { active()?.paste() }
    item("Select All","meta A") { active()?.selectAll() }
    item("Find and Replace…","meta F") { find() }
    item("Search Library…","meta shift F") { quickOpen(true) }
    item("Move Section Up","meta alt UP") { rearrange(-1) }
    item("Move Section Down","meta alt DOWN") { rearrange(1) }
    item("Insert Document Link…","meta L") { insertLink() }
    item("Insert Bibliography") { bibliography() }
    group = "View"
    item("Commands…","meta K") { palette() }
    item("Toggle Library","meta 1") { sidebar=!sidebar; rebuild() }
    item("Toggle Inspector","meta 2") { showInspector() }
    item("Focus Mode","meta shift F11") { focus=!focus; rebuild() }
    item("Switch Appearance","meta shift D") { Design.dark=!Design.dark; rebuild() }
    item("View Source","meta 3") { editor?.switchTo(Mode.WRITE) }
    item("Reading View","meta 4") { editor?.switchTo(Mode.READ) }
    item("Page View","meta 5") { editor?.switchTo(Mode.PAGE) }
    item("Larger Text","meta EQUALS") { typeSize=(typeSize+1).coerceAtMost(36); rebuild() }
    item("Smaller Text","meta MINUS") { typeSize=(typeSize-1).coerceAtLeast(13); rebuild() }
    item("Actual Text Size","meta 0") { typeSize=18; rebuild() }
    item("Double Text Size") { typeSize=36; rebuild() }
    item("Next Panel","F6") { cycleRegion(false) }
    item("Previous Panel","shift F6") { cycleRegion(true) }
    item("Keyboard Navigation…") {
        alert("""Use F6 and Shift F6 to move between panels. Control Tab leaves a text editor.
            |Focus the split divider and use Shift Left or Right to resize the panes.
            |In source, use Control Return for links and Shift F10 for editing tools.
            |In reading view, Tab steps through references, headings and tasks.
            |Option Up and Down move between headings. Return activates a reference or task.
            |On a page, T opens readable text. Page Up and Down turn pages. + and − zoom.
            |N and P select excerpts. Space starts a region. Arrows move, Shift resizes,
            |and Option adjusts precisely. Return opens actions. Escape clears the selection.""".trimMargin())
    }
    item("Next Tab","meta shift CLOSE_BRACKET") { cycle(1) }
    item("Previous Tab","meta shift OPEN_BRACKET") { cycle(-1) }
    item("Close Split") { splitId=null; rebuild() }
    group = "Research"
    item("Document Details…","meta I") { doc?.let { properties(it.id) } }
    item("Pin or Unpin") { flush(); doc?.let { change(it.copy(pinned=!it.pinned)); rebuild() } }
    item("Ask About Selection…","meta shift A") { editor?.ask() }
    item("Recognize Page Text…") { recognizePage() }
    item("Evidence Board…","meta shift E") { evidence() }
    item("Version History…") { history() }
    item("Review Conflicts…") { reviewConflicts() }
    item("Reading Queue…") { collection(folio.assistant.QUEUE) }
    item("Add or Remove from Reading Queue") { toggleReading() }
    item("Keep Project on This Mac…") { protect() }
    item("Compare Project Sources…") { compareSources() }
    item("Remember in Project…") { rememberProject() }
    item("Project Memory…") { collection(folio.assistant.MEMORY) }
    item("Generated Notes…") { collection(folio.assistant.GENERATED) }
    item("Pause to Check…") { toggleReview() }
    item("Duplicate") { duplicate() }
    item("Move to Trash","meta BACK_SPACE") { remove() }
    item("Restore from Trash…") { trash() }
    item("Pair and Sync…") { afterSave { services.sync() } }
    item("Rebuild Search Index") { afterSave { submit("Rebuild search index",true,{store.rebuildIndex()}) { alert("Index rebuilt locally.") } } }
    item("Load Sample Workspace") { loadSample() }
    item("Keyboard Shortcuts…") { remap() }
}

internal fun Desk.menu(): JMenuBar {
    val bar = JMenuBar()
    commands().groupBy { it.group }.forEach { (name,entries) ->
        val menu = JMenu(name)
        entries.forEach { c ->
            val key = prefs.getProperty("key."+c.name,c.key)
            menu.add(JMenuItem(c.name).apply {
                if (key.isNotBlank()) accelerator = KeyStroke.getKeyStroke(key)
                addActionListener { c.task() }
            })
        }
        bar.add(menu)
    }
    frame.rootPane.registerKeyboardAction({
        if (focus) { focus=false; rebuild() }
        else if (splitId!=null) { splitId=null; rebuild() }
    },KeyStroke.getKeyStroke("ESCAPE"),JComponent.WHEN_IN_FOCUSED_WINDOW)
    return bar
}
private fun Desk.cycle(delta: Int) {
    val keys = tabs.keys.toList()
    if (keys.isNotEmpty()) open(keys[Math.floorMod(keys.indexOf(current)+delta,keys.size)])
}

private fun Desk.remap() {
    val all = commands()
    val picker = JComboBox(all.map { it.name }.toTypedArray())
    picker.describe("Command")
    val key = textField().describe("Shortcut")
    fun update() { val c = all[picker.selectedIndex]; key.text = prefs.getProperty("key."+c.name,c.key) }
    picker.addActionListener { update() }
    update()
    if (!confirm("Keyboard shortcuts",arrayOf(picker,"Example   meta shift E     ·     clear to disable",key))) return
    val c = all[picker.selectedIndex]
    val raw = key.text.trim()
    val parsed = KeyStroke.getKeyStroke(raw)
    if (raw.isNotEmpty() && (parsed == null || parsed.modifiers==0)) return alert("Use a modifier and a key, such as meta shift E.")
    if (parsed!=null && all.any { it!=c && parsed==KeyStroke.getKeyStroke(prefs.getProperty("key."+it.name,it.key)) })
        return alert("That shortcut belongs to another command.")
    prefs["key."+c.name]=raw
    frame.jMenuBar=menu()
}

private fun Desk.palette() {
    val all = commands()
    val dialog = JDialog(frame,"Commands",true)
    val field = textField()
    val list = JList<String>()
    var choices = all
    fun update() {
        choices = all.filter { it.name.contains(field.text,true) }
        list.setListData(choices.map { it.name+"     "+prefs.getProperty("key."+it.name,it.key).replace("meta ","⌘").replace("shift ","⇧") }.toTypedArray())
        list.selectedIndex=0
    }
    fun choose() {
        val c = choices.getOrNull(list.selectedIndex) ?: return
        dialog.dispose()
        later(c.task)
    }
    field.onEdit { update() }
    list.onClick { if(it.clickCount==2) choose() }
    chooser(dialog,field,list,::choose)
    update()
    dialog.isVisible=true
}

internal fun Desk.documentMenu() {
    val popup = JPopupMenu()
    val names = setOf("Document Details…","Pin or Unpin","Insert Document Link…","Version History…","Duplicate",
        "Move to Trash","Export Draft with Sources…","Export Annotated PDF…","Export Flattened Pages…","Recognize Page Text…","Print or Save as PDF…","Switch Appearance")
    commands().filter { it.name in names }.forEach { c -> popup.add(c.name).addActionListener { c.task() } }
    val p = MouseInfo.getPointerInfo()?.location ?: frame.locationOnScreen
    SwingUtilities.convertPointFromScreen(p,frame.rootPane)
    popup.show(frame.rootPane,maxOf(2,p.x-popup.preferredSize.width),p.y)
}

internal fun Desk.confirm(title: String, content: Any) = JOptionPane.showConfirmDialog(
    frame,content,title,JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION

private fun Desk.chooser(dialog: JDialog, field: JTextField, list: JList<*>, choose: () -> Unit) {
    val container = box().pad(14,14)
    field.describe("Filter","Up and Down move through results. Return chooses a result.")
    list.describe("Results")
    list.focusRing()
    list.background=Design.paper
    list.foreground=Design.ink
    list.selectionBackground=Design.mint
    list.selectionForeground=Design.accent
    list.fixedCellHeight=32
    list.selectionMode=ListSelectionModel.SINGLE_SELECTION
    field.addActionListener { choose() }
    field.addKeyListener(object : KeyAdapter() {
        override fun keyPressed(e: KeyEvent) {
            if (e.keyCode==KeyEvent.VK_UP || e.keyCode==KeyEvent.VK_DOWN) {
                val delta = if (e.keyCode==KeyEvent.VK_UP) -1 else 1
                val i = (list.selectedIndex+delta).coerceIn(0,maxOf(0,list.model.size-1))
                list.selectedIndex=i
                list.ensureIndexIsVisible(i)
                e.consume()
            }
        }
    })
    val enter = KeyStroke.getKeyStroke("ENTER")
    list.registerKeyboardAction({choose()},enter,JComponent.WHEN_FOCUSED)
    dialog.dismissWithEscape()
    container.add(field,BorderLayout.NORTH)
    container.add(scroll(list).apply { border=BorderFactory.createEmptyBorder(8,0,0,0) })
    dialog.contentPane=container
    dialog.setSize(560,410)
    dialog.setLocationRelativeTo(frame)
    later { field.requestFocusInWindow() }
}

internal fun Desk.quickOpen(search: Boolean, query: String = "", pick: ((Doc) -> Unit)? = null) {
    flush()
    val dialog = JDialog(frame,if (search) "Search library" else "Quick open",true)
    val field = textField(query)
    val list = JList<Hit>()
    val help = label(if (search) "Filters   project:   type:   author:   tag:   after:   before:" else "Type a title or tag  ·  Return to open")
    val message = label("")
    fun show(items: List<Hit>) {
        list.setListData(items.toTypedArray())
        message.text = if(items.isEmpty()) "No matches" else "${items.size} results"
        list.selectedIndex=0
    }
    var version = 0
    var timer: Timer? = null
    fun update() {
        val q = field.text.trim()
        val n = ++version
        timer?.stop()
        if (search && q.isNotBlank()) {
            message.text="Searching locally…"
            timer = once(140) {
                submit("Search library",true,{ store.search(q) }) { if (version==n) show(it) }
            }
        } else show(live.asSequence().filter {
            it.title.contains(q,true) || it.tags.any { tag -> tag.contains(q,true) }
        }.take(100).map { Hit(it,it.project) }.toList())
    }
    fun choose() {
        val hit = list.selectedValue ?: return
        dialog.dispose()
        if (pick != null) { pick(hit.doc); return }
        val d = hit.doc
        val page = hit.page
        val term = field.text.split(" ").firstOrNull { !it.contains(':') && it.length>1 }.orEmpty()
        val match = d.excerpts.find { it.page==page && term.isNotBlank() &&
            (it.quote.contains(term,true) || it.comment.contains(term,true) || it.claim.contains(term,true)) }
        val ink = d.strokes.find { it.page==page && term.isNotBlank() && it.transcript.contains(term,true) }
        open(d.id,hit.offset,page,highlight=match?.id ?: ink?.id)
        if (page!=null && match==null && term.isNotBlank()) showMatch(d,page,term)
    }
    chooser(dialog,field,list,::choose)
    list.fixedCellHeight = 54
    list.cellRenderer = ListCellRenderer { _,hit,_,selected,_ ->
        box(if(selected) Design.mint else Design.paper).pad(6,10).apply {
            describe(hit.doc.title,hit.snippet)
            add(label(hit.doc.title,Design.ink,Design.ui.deriveFont(Font.BOLD)),BorderLayout.NORTH)
            add(label(hit.snippet,Design.sub,Design.ui.deriveFont(12f)))
        }
    }
    field.onEdit { update() }
    list.onClick { if (it.clickCount==2) choose() }
    val footer = column()
    footer.add(help.pad(8,0))
    footer.add(message)
    if (search) {
        val save = action("Save search") { if(field.text.isNotBlank()) { prefs["saved.query"]=field.text; message.text="Saved this search on this Mac" } }
        val saved = action("Recall saved search") { field.text=prefs.getProperty("saved.query","") }
        footer.add(row(save,saved))
    }
    dialog.contentPane.add(footer,BorderLayout.SOUTH)
    update()
    dialog.isVisible=true
}

private fun Desk.find() {
    val tab = editor ?: return
    val pdf = tab.mode == Mode.PAGE && tab.d.pdfHash != null
    val field = textField().describe("Find in document")
    val replace = textField().describe("Replace with")
    val state = label("")
    val dialog = JDialog(frame,if(pdf) "Find in PDF" else "Find and replace",false)
    dialog.dismissWithEscape()
    val body = column().pad(15,18)
    fun next() {
        if (editor !== tab) { dialog.dispose(); return }
        val q = field.text
        if (q.isEmpty()) return
        if (pdf) {
            val pages = tab.d.pageText
            if (pages.isEmpty()) { state.text="No searchable text"; return }
            val hit = (1..pages.size).map { (it+tab.page)%pages.size }.find { folded(pages[it]).contains(folded(q)) }
            if (hit == null) state.text="No matches" else {
                open(tab.id,page=hit)
                showMatch(tab.d,hit,q)
                state.text = "Match on page ${hit+1}"
            }
        } else {
            if (tab.mode != Mode.WRITE) tab.switchTo(Mode.WRITE)
            val source = tab.source
            val i = source.text.indexOf(q,source.selectionEnd,true).takeIf { it>=0 } ?: source.text.indexOf(q,0,true)
            if (i>=0) {
                source.select(i,i+q.length)
                source.caret.isSelectionVisible=true
                source.modelToView2D(i)?.bounds?.let { source.scrollRectToVisible(it) }
                state.text="Match at character ${i+1}"
            } else state.text="No matches"
        }
    }
    body.add(field)
    field.addActionListener { next() }
    if (!pdf) { body.add(label("Replace with")); body.add(replace) }
    val actions = row(action("Next") { next() })
    if (!pdf) actions.add(action("Replace") {
        if (editor===tab && tab.source.selectedText?.equals(field.text,true)==true) tab.insert(replace.text)
        next()
    })
    body.add(actions)
    body.add(state)
    dialog.contentPane=body
    dialog.setSize(360,210)
    dialog.setLocationRelativeTo(frame)
    dialog.isVisible=true
}
private fun Desk.rearrange(delta: Int) {
    val tab = editor ?: return
    val s = tab.source.text
    val spans = heading.findAll(s).map { it.range.first }.toList()+s.length
    val i = spans.indexOfLast { it <= tab.source.caretPosition }.coerceAtMost(spans.size-2)
    if (i < 0 || i+delta !in 0 until spans.size-1) return
    val first = minOf(i,i+delta)
    val left = s.substring(spans[first],spans[first+1])
    val right = s.substring(spans[first+1],spans[first+2])
    tab.source.select(spans[first],spans[first+2])
    tab.insert(right+(if (right.endsWith('\n')) "" else "\n")+left)
    tab.moveTo(if (delta>0) spans[first]+right.length else spans[first])
}
