package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.*
import folio.*

// Keep a highlighter's separate annotation when a lasso crosses it.
internal fun List<Stroke>.transcriptionTargets(): List<Stroke> =
    filter { it.tool != Tool.HIGHLIGHTER }.ifEmpty { this }

internal fun MainActivity.clearSelection() {
    sayKind(emptySet(), null)
    sheet.selected = emptySet()
    selectionBar?.let { panel.removeView(it) }
    selectionBar = null
    shelf?.visibility = if(markupOn) View.VISIBLE else View.INVISIBLE
}

// Keep editable ink within this document. Copy never writes to a shared clipboard.
internal fun MainActivity.copySelection() {
    val items = doc.strokes.filter { it.id in sheet.selected }
    if (items.isEmpty()) return
    copiedInk = doc.id to items
    clearSelection()
    notice("Copied in this notebook. Use Writing tools → Paste ink.")
}

internal fun MainActivity.pasteSelection() {
    val (source, items) = copiedInk ?: return
    if (doc.id != source || textMode) return
    val area = sheet.visibleBox()
    val bounds = items.extent()
    val x = area.centerX() - bounds.centerX()
    val y = area.centerY() - bounds.centerY()
    val groups = mutableMapOf<String,String>()
    var order = doc.strokes.maxOfOrNull { it.order } ?: 0
    val added = items.map { s ->
        s.copy(id=uid(),page=page,dx=s.dx+x,dy=s.dy+y,order=++order,
            group=s.group?.let { groups.getOrPut(it) { uid() } })
    }
    clearSelection()
    edit(doc.copy(strokes=doc.strokes+added))
    chooseMode(Mode.LASSO)
    sheet.selected=added.map { it.id }.toSet()
    selection(added)
}

internal fun MainActivity.selection(items: List<Stroke>) {
    if (items.isEmpty()) {
        clearSelection()
        notice("Draw around handwriting to select it.")
        return
    }
    selectionBar?.let { panel.removeView(it) }
    dismissInspector()
    shelf?.visibility = View.INVISIBLE
    val ids = items.map { it.id }.toSet()
    fun current() = doc.strokes.filter { it.id in ids }
    fun change(op: (Stroke) -> Stroke) {
        edit(doc.copy(strokes = doc.strokes.map { if (it.id in ids) op(it) else it }))
        clearSelection()
    }
    fun scale(factor: Float) {
        val box = current().extent()
        change {
            it.copy(scale = it.scale * factor,
                dx = box.centerX() + factor * (it.dx - box.centerX()),
                dy = box.centerY() + factor * (it.dy - box.centerY()))
        }
    }
    fun transcript() {
        val source = doc
        val strokes = current().transcriptionTargets()
        if (strokes.isEmpty()) return
        val targets = strokes.mapTo(hashSetOf()) { it.id }
        val existing = strokes.map { it.transcript }.filter { it.isNotBlank() }.joinToString(" ")
        work({ Handwriting.suggest(strokes) to folio.ink.PersonalInk.suggest(source,strokes) }) { (suggestion, learned) ->
            if (source !== doc) { notice("The page changed. Select the ink again."); return@work }
            val box = column()
            val message = when {
                suggestion.text.isBlank() -> "Select a short line of print or enter the text below."
                suggestion.uncertain > 0 -> "Check ${suggestion.uncertain} uncertain characters and any question marks."
                else -> "Check the suggestion before saving."
            }
            box.mount(label("Offline recognition · Latin capitals, digits and arithmetic. $message", 14, colors.soft), FILL)
            val note = field("Reviewed transcription", existing.ifBlank { learned.firstOrNull() ?: suggestion.text }, true)
            box.mount(label("Reviewed transcription", 14, colors.soft).apply { identifyField(note) }, FILL)
            box.mount(note, FILL)
            if (learned.isNotEmpty()) {
                box.mount(label("Similar connected words reviewed in this document",14,colors.soft), FILL)
                learned.forEach { value -> box.mount(button(value) { note.setText(value) }, FILL) }
            }
            if (suggestion.text.isNotBlank() && note.text.toString() != suggestion.text) {
                box.mount(button("Try “${suggestion.text.take(64)}”") { note.setText(suggestion.text) }, FILL)
            }
            if (strokes.size <= 500 && strokes.any { it.tool != Tool.HIGHLIGHTER }) {
                cursiveOptions(box,strokes,note)
            }
            dialog("Transcribe handwriting", box, "Save alongside ink") {
                if (source !== doc) { notice("The page changed. Select the ink again."); return@dialog }
                val reviewed = note.text.toString()
                change {
                    when (it.id) {
                        strokes.first().id -> it.copy(transcript = reviewed)
                        in targets -> if (it.transcript.isBlank()) it else it.copy(transcript = "")
                        else -> it
                    }
                }
                // The note keeps the text on its first stroke, exactly as before. Which strokes it covers is
                // a local fact for search highlighting: it never changes the document or its groups.
                rememberTranscript(source.id, strokes.first().id, reviewed, strokes.map { it.id })
            }
        }
    }
    fun ask() {
        val strokes = current()
        val source = doc
        work({ strokes.raster() }) {
            if (doc === source) services.ask(source, strokes.map { s -> s.transcript }.filter { s -> s.isNotBlank() }.joinToString("\n"), it,
                strokeIds = strokes.map { s -> s.id }.toSet())
        }
    }
    fun duplicate() {
        val group = if (items.size > 1) uid() else null
        var order = doc.strokes.maxOfOrNull { it.order } ?: 0
        edit(doc.copy(strokes = doc.strokes + current().map {
            it.copy(id = uid(), group = group, dx = it.dx + 24f, dy = it.dy + 24f, order = ++order)
        }))
        clearSelection()
    }
    val cited = items.firstNotNullOfOrNull { s -> s.link?.takeIf { it.startsWith("folio://excerpt/") } }
    val written = items.map { it.transcript }.filter { it.isNotBlank() }
    /** What this is: as the person said, or from the words already read and where it lies. */
    val kind = kindSaid(ids) ?: folio.answer.Selected.of(written.joinToString("\n"), ink = true, paper = doc.kind == Kind.PDF)
    fun act(a: folio.answer.Act) = when (a) {
        folio.answer.Act.SOLVE, folio.answer.Act.GRAPH, folio.answer.Act.CHECK_WORK -> workLocally(a, written.flatMap { it.lines() }, doc)
        folio.answer.Act.TO_TEXT -> transcript()
        folio.answer.Act.EVIDENCE -> explore(current())
        folio.answer.Act.TEST_ME -> testMe(written.joinToString("\n"), doc)
        folio.answer.Act.CHECKLIST -> makeChecklist(written.joinToString("\n"), doc)
        folio.answer.Act.RECAP, folio.answer.Act.CONTINUE -> catchUp()
        folio.answer.Act.FLASHCARDS -> flashcardsFrom(written.joinToString("\n"), doc)
        else -> askSelection(current(), ask = a.question.ifBlank { "Explain" }, depth = a.depth)
    }
    fun moreOptions() {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        // Ask, Link and the rest stay one step away; the kind can be said by the person where Folio cannot tell.
        actions.add("Ask Folio" to { askSelection(current()) })
        if (cited != null) actions.add("Evidence" to { openEvidence(cited.substringAfterLast('/')) })
        actions.add("Link" to { linkToSource(current()) })
        actions.add("Make checklist" to { makeChecklist(written.joinToString("\n"), doc) })
        actions.add("This is… (${kind.title.lowercase()})" to { choices("What is this?", folio.answer.Selected.entries.map { k -> k.title to { sayKind(ids, k); selection(current()) } }) })
        actions.add("Transcribe" to { transcript() })
        actions.add("Calculate…" to { calculate(current()) })
        actions.add("Explore in my papers and notes" to { explore(current()) })
        actions.add("Duplicate" to { duplicate() })
        actions.add("Ask offline or on your Mac" to { ask() })
        actions.add("Group" to { val group = uid(); change { it.copy(group = group) } })
        actions.add("Ungroup" to { change { it.copy(group = null) } })
        if (doc.pdfHash == null && doc.kind != Kind.PDF) actions.add("Make room…" to { makeRoom(current()) })
        actions.add("Enlarge 20%" to { scale(1.2f) })
        actions.add("Shrink 20%" to { scale(.8f) })
        actions.add("Recolor with current pen" to { change { it.copy(color = settings.preset.color) } })
        actions.add("Link to document" to {
            work({ store.list() }) { documents ->
                val eligible = documents.filter { it.id != doc.id && !it.deleted && (!it.localOnly || doc.localOnly) }
                if (eligible.isEmpty()) notice("Create another eligible note to link to this ink.")
                else choices("Link ink", eligible.map { target ->
                    target.title to { change { it.copy(link = "folio://doc/${target.id}") } }
                })
            }
        })
        if (current().any { it.link != null }) {
            actions.add("Open linked notes" to { inkLinks(current()) })
            actions.add("Remove links" to { change { it.copy(link = null) } })
        }
        actions.add("Export as PNG" to { leaving(doc) { exportInk(current(), false) } })
        actions.add("Export as SVG" to { leaving(doc) { exportInk(current(), true) } })
        actions.add("Delete selected ink" to {
            edit(doc.copy(strokes = doc.strokes.filterNot { it.id in ids }))
            clearSelection()
        })
        choices("Selection · ${items.size} strokes", actions)
    }
    // Three things worth doing with what this is, and the rest under More. Nothing is sent by any of them until Ask Folio's own button.
    val tools = row()
    for (a in kind.first) tools.mount(button(a.label) { act(a) }.apply { contentDescription = "${a.label} · ${kind.title.lowercase()}" })
    tools.mount(icon(Icon.COPY) { copySelection() })
    tools.mount(icon(Icon.TRASH) {
        edit(doc.copy(strokes = doc.strokes.filterNot { it.id in ids }))
        clearSelection()
    })
    tools.mount(icon(Icon.MENU) { moreOptions() }.apply { contentDescription = "More selection actions" })
    tools.mount(icon(Icon.CLOSE) { clearSelection() })
    val menu = HorizontalScrollView(this).apply {
        addView(tools)
        background = round(colors.surface, 16, colors.rule)
        elevation = dp(5).toFloat()
    }
    selectionBar = menu
    practiceSaw("selected")
    val placement = (sheet.layoutParams as FrameLayout.LayoutParams)
    val where = when {
        placement.topMargin > 0 -> Gravity.TOP
        placement.bottomMargin > 0 -> Gravity.BOTTOM
        items.extent().centerY() < sheet.visibleBox().centerY() -> Gravity.BOTTOM
        else -> Gravity.TOP
    }
    panel.addView(menu, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_HORIZONTAL or where).apply {
        setMargins(dp(8), maxOf(bar.height+dp(6),dp(12)), dp(8), dp(12))
    })
}

/** Opens the evidence beside the page, to link this handwriting to what it rests on. */
internal fun MainActivity.linkToSource(ink: List<Stroke>) {
    if (ink.isEmpty()) return
    clearSelection()
    showEvidence { link(ink) }
}

internal fun MainActivity.openEvidence(passage: String) = showEvidence { inspect(passage) }

internal fun MainActivity.showEvidence(then: EvidencePanel.() -> Unit) {
    val open = evidence
    if (open != null) { open.then(); return }
    val panel = EvidencePanel(this)
    dismissInspector()
    evidence = panel
    panel.then()
    panel.attach(false)
}

internal fun MainActivity.inkLinks(strokes: List<Stroke>) {
    val urls = strokes.mapNotNull { it.link }.distinct()
    if (urls.isEmpty()) return
    work({ store.list() }) { docs ->
        val links = urls.map { url ->
            val dest = docs.firstOrNull { url == "folio://doc/${it.id}" }
            val name = dest?.let { "${it.title}\n${it.text.trim().take(140)}" } ?: "Open linked location"
            name to { follow(url) }
        }
        choices("Linked to handwriting", links)
    }
}

internal fun MainActivity.exportInk(strokes: List<Stroke>, svg: Boolean) {
    if (strokes.isEmpty()) {
        notice("There is no handwriting here.")
        return
    }
    if (svg) export("image/svg+xml", "Ink.svg") { it.write(strokes.svg().toByteArray()) }
    else export("image/png", "Ink.png") { check(strokes.raster().compress(Bitmap.CompressFormat.PNG, 100, it)) }
}

internal fun MainActivity.frames() {
    val actions = mutableListOf<Pair<String, () -> Unit>>()
    actions.add("Save current view as a frame" to {
        val name = field("Frame name")
        val box = sheet.visibleBox()
        dialog("New frame", name, "Save") {
            val frame = Frame(name.text.toString().ifBlank { "Frame ${doc.frames.size + 1}" },
                box.left, box.top, box.width(), box.height())
            edit(doc.copy(frames = doc.frames + frame))
        }
    })
    for (frame in doc.frames) {
        val rect = RectF(frame.x, frame.y, frame.x + frame.width, frame.y + frame.height)
        actions.add(frame.name to {
            choices(frame.name, listOf(
                "Go to frame" to { sheet.focus(rect) },
                "Export frame as SVG" to {
                    val strokes = doc.strokes.filter { it.page == page }
                    leaving(doc) { export("image/svg+xml", "Frame.svg") { it.write(strokes.frameSvg(rect).toByteArray()) } }
                },
                "Export frame as PNG" to {
                    val strokes = doc.strokes.filter { it.page == page }
                    leaving(doc) { export("image/png", "Frame.png") { check(strokes.raster(rect).compress(Bitmap.CompressFormat.PNG, 100, it)) } }
                },
                "Remove frame" to { edit(doc.copy(frames = doc.frames - frame)) }
            ))
        })
    }
    choices("Canvas frames", actions)
}
