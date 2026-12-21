package studio.folio.tablet

import android.app.AlertDialog
import android.text.TextUtils
import android.view.View
import android.view.ViewTreeObserver
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import folio.*
import folio.research.Anchor
import folio.research.Candidate
import folio.research.CandidateKind
import folio.research.CiteResults
import folio.research.CiteScope
import folio.research.InsertForm
import folio.research.Shelf
import folio.research.anchor
import folio.research.CiteIndex
import folio.research.docLink
import folio.research.inkLink
import folio.research.insertion
import java.util.WeakHashMap

/**
 * Where the writer was: the draft, its exact text at that moment, the selection and the scroll.
 * Insertions apply only while the text is unchanged, so a sync or another edit cancels safely.
 */
internal class WritingPoint(val docId: String, val text: String, val start: Int, val end: Int,
                            val scroll: Int, val keyboard: Boolean) {
    val selected get() = end > start
}

internal fun MainActivity.writingPoint(): WritingPoint? {
    val input = editor ?: return null
    if (!textMode || preview) return null
    val a = input.selectionStart
    val b = input.selectionEnd
    val start = if (a < 0 || b < 0) input.length() else minOf(a, b)
    val end = if (a < 0 || b < 0) input.length() else maxOf(a, b)
    val keyboard = ViewCompat.getRootWindowInsets(input)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    return WritingPoint(doc.id, input.text.toString(), start, end, input.scrollY, keyboard)
}

/**
 * Inserts into the live editor without rebuilding it, so the scroll, keyboard and the reference
 * pane's page and zoom stay where they were. The insertion is one undo step.
 */
internal fun MainActivity.insertAt(point: WritingPoint, value: String, replace: Boolean = false): Boolean {
    val input = editor
    if (input == null || !textMode || preview || doc.id != point.docId || input.text.toString() != point.text) {
        notice(getString(R.string.cite_changed))
        return false
    }
    // End the current typing burst so undo removes exactly this insertion.
    flush()
    val from = if (replace) point.start else point.end
    // Fitted to what surrounds it: a citation at the start of a heading must not join the heading.
    val fitted = folio.research.fitInsertion(point.text.substring(0, from), point.text.substring(point.end), value)
    input.text.replace(from, point.end, fitted)
    val caret = from + fitted.length
    input.setSelection(caret)
    flush()
    prefs.edit { putInt("cursor.${point.docId}", caret) }
    input.requestFocus()
    input.post {
        val layout = input.layout ?: return@post
        val top = layout.getLineTop(layout.getLineForOffset(caret.coerceAtMost(input.length()))) + input.totalPaddingTop
        // Keep the page still unless the new caret would leave the view.
        if (top >= point.scroll && top + input.lineHeight <= point.scroll + input.height - input.totalPaddingBottom)
            input.scrollTo(0, point.scroll)
    }
    if (point.keyboard) WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
    return true
}

/** Inserts at the saved point, or appends when the draft is shown as a reading view. */
internal fun MainActivity.place(point: WritingPoint?, target: Doc, value: String, replace: Boolean = false): Boolean {
    if (point != null) return insertAt(point, value, replace)
    if (target !== doc) { notice("The draft changed. Open it and insert again."); return false }
    val text = target.text + value
    prefs.edit { putInt("cursor.${target.id}", text.length) }
    edit(target.copy(text = text))
    return true
}

/** Puts the caret, selection and scroll back exactly, clamped if the text changed meanwhile. */
internal fun MainActivity.restoreWritingPoint(point: WritingPoint) {
    val input = editor ?: return
    if (doc.id != point.docId) return
    val now = input.text.toString()
    val start: Int
    val end: Int
    if (now == point.text) { start = point.start; end = point.end }
    else { start = keepCaret(point.text, now, point.start); end = keepCaret(point.text, now, point.end) }
    input.setSelection(start.coerceIn(0, now.length), end.coerceIn(0, now.length))
    input.requestFocus()
    input.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (input.viewTreeObserver.isAlive) input.viewTreeObserver.removeOnPreDrawListener(this)
            val room = (input.layout?.height ?: 0) + input.totalPaddingTop + input.totalPaddingBottom - input.height
            input.scrollTo(0, point.scroll.coerceIn(0, room.coerceAtLeast(0)))
            return true
        }
    })
    if (point.keyboard) WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
}

private class Return(val point: WritingPoint, val paperId: String, val beside: Boolean,
                     val previousSplit: Doc?, val previousAt: Int)

private val returns = WeakHashMap<MainActivity, Return>()

/**
 * Opens a cited passage beside the draft when the window is wide enough, otherwise in place.
 * Back then returns to the exact writing point. Unresolved passages keep the reattach flow.
 */
internal fun MainActivity.openCited(source: Doc, e: Excerpt) {
    val point = writingPoint()
    val wide = resources.configuration.screenWidthDp >= 650
    val drafting = textMode && doc.id != source.id
    if (anchor(source, e) == Anchor.VALID && drafting && wide && source.pdfHash != null) {
        val before = split
        val beforeAt = splitNumber
        if (before?.id == source.id && splitNumber == e.page && referencePane != null) {
            referencePane?.locate(e.rects)
            return
        }
        rememberCursor()
        split = source
        splitNumber = e.page
        render()
        point?.let(::restoreWritingPoint)
        val pane = referencePane
        if (pane != null) pane.afterPaper = { pane.locate(e.rects) }
        if (point != null && before?.id != source.id) returns[this] = Return(point, source.id, true, before, beforeAt)
        return
    }
    if (point != null) returns[this] = Return(point, source.id, false, split, splitNumber)
    openPassage(source, e)
}

/** Back after following a citation. Returns false when there is nothing to return to. */
internal fun MainActivity.returnToWriting(): Boolean {
    val back = returns.remove(this) ?: return false
    if (back.beside) {
        if (doc.id != back.point.docId || split?.id != back.paperId) return false
        // The writer may have kept typing beside the paper: keep where they are now.
        val now = writingPoint() ?: back.point
        rememberCursor()
        split = back.previousSplit
        splitNumber = back.previousAt
        render()
        restoreWritingPoint(now)
        return true
    }
    if (doc.id != back.paperId) return false
    saved {
        work({ store.get(back.point.docId) }) { draft ->
            if (draft == null || draft.deleted) { notice("The draft is no longer available."); return@work }
            open(draft, withPaper = back.previousSplit, at = back.previousAt) {
                if (!textMode) toggleText()
                restoreWritingPoint(back.point)
            }
        }
    }
    return true
}

private const val PAGE = 20

private fun MainActivity.recentCites(): List<String> =
    prefs.getString("cite.recent", "").orEmpty().split('\n').filter { it.isNotBlank() }

internal fun MainActivity.rememberCite(id: String) =
    prefs.edit { putString("cite.recent", (listOf(id) + recentCites().filter { it != id }).take(30).joinToString("\n")) }

private fun MainActivity.chosenSources(draft: String): Set<String> =
    prefs.getStringSet("cite.chosen.$draft", emptySet()).orEmpty().toSet()

/**
 * Insert: formatting commands plus a searchable, paginated picker of every eligible passage,
 * transcribed handwriting and document, scoped to the draft's project by default.
 */
internal fun MainActivity.citePicker() {
    val point = writingPoint()
    val target = doc
    work({ store.list() }) { all ->
        if (target !== doc && point == null) return@work
        showPicker(point, target, all)
    }
}

private fun MainActivity.showPicker(point: WritingPoint?, target: Doc, all: List<Doc>) {
    var done = false
    lateinit var popup: AlertDialog
    val box = column()
    val replace = CheckBox(this).apply {
        text = getString(R.string.cite_replace_selection)
        textSize = 14f
        setTextColor(colors.ink)
        minHeight = dp(48)
        buttonTintList = android.content.res.ColorStateList.valueOf(colors.accent)
        visibility = if (point?.selected == true) View.VISIBLE else View.GONE
    }
    fun put(value: String, id: String? = null) {
        if (done) return
        done = true
        popup.dismiss()
        if (place(point, target, value, replace.isChecked) && id != null) rememberCite(id)
    }
    val tools = row()
    for ((name, value) in listOf("Task" to "\n- [ ] ", "Heading" to "\n## ", "List item" to "\n- ", "Quotation" to "\n> "))
        tools.mount(button(name) { put(value) })
    box.mount(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(tools)
    }, FILL)
    box.mount(replace, FILL)
    val search = field(getString(R.string.cite_search_hint))
    search.contentDescription = getString(R.string.cite_search_hint)
    box.mount(search, FILL)

    var allProjects = false
    var form = InsertForm.entries.getOrElse(prefs.getInt("cite.form", InsertForm.CITATION.ordinal)) { InsertForm.CITATION }
    val scope = row()
    val forms = row()
    val status = label("", 13, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val list = column()
    val more = button("") {}
    var results = CiteResults(emptyList(), 0)
    var shown = 0
    var generation = 0
    var index: CiteIndex? = null

    fun entry(c: Candidate): View {
        val item = column().apply { setPadding(dp(10), dp(8), dp(10), dp(8)) }
        val source = c.source
        val e = c.excerpt
        val anchor = c.anchor
        val meta = when (c.kind) {
            CandidateKind.PASSAGE -> listOf("Passage", source.title, "p. ${e!!.label}", e.role)
            CandidateKind.INK -> listOf("Handwriting", source.title)
            CandidateKind.DOCUMENT -> listOf("Link", source.title)
        }.filter { it.isNotBlank() }.joinToString(" · ")
        val body = when (c.kind) {
            CandidateKind.PASSAGE -> e!!.quote.ifBlank { e.comment }.ifBlank { "Region without text" }
            CandidateKind.INK -> c.stroke!!.transcript
            CandidateKind.DOCUMENT -> listOf(source.source.author, source.source.date).filter { it.isNotBlank() }
                .joinToString(" · ").ifBlank { source.project }
        }
        val wanted = e?.let { insertion(form, source, it) }
        val value = when (c.kind) {
            CandidateKind.PASSAGE -> wanted ?: requireNotNull(insertion(InsertForm.CITATION, source, e!!))
            CandidateKind.INK -> inkLink(c.stroke!!)
            CandidateKind.DOCUMENT -> docLink(source)
        }
        val flags = buildList {
            if (anchor != Anchor.VALID) add(anchor.title)
            if (c.kind == CandidateKind.PASSAGE && wanted == null) add(getString(R.string.cite_falls_back))
        }
        item.mount(label(meta, 13, if (anchor == Anchor.VALID) colors.accent else colors.warn).apply { trimLine() }, FILL)
        item.mount(label(body, 15, colors.ink).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }, FILL)
        if (flags.isNotEmpty()) item.mount(label(flags.joinToString(" · "), 13, colors.warn), FILL)
        item.minimumHeight = dp(48)
        val what = if (c.kind == CandidateKind.PASSAGE) (if (wanted == null) InsertForm.CITATION else form).title else meta.substringBefore(" · ")
        item.clickable { put(value, c.id) }
        item.contentDescription = getString(R.string.cite_insert_item, what, meta)
        if (e == null) return item
        val line = row().apply { gravity = android.view.Gravity.TOP }
        line.mount(item, 0, WRAP, 1f)
        line.mount(button(getString(R.string.cite_view)) {
            if (done) return@button
            done = true
            popup.dismiss()
            openCited(source, e)
        }.apply { contentDescription = getString(R.string.cite_view_description, source.title, e.label) })
        return line
    }

    fun showMore() {
        var previous = (results.items.getOrNull(shown - 1))?.first
        for ((shelf, c) in results.items.drop(shown).take(PAGE)) {
            if (shelf != previous) {
                list.mount(label(getString(when (shelf) {
                    Shelf.RECENT -> R.string.cite_recent
                    Shelf.PINNED -> R.string.cite_pinned
                    Shelf.CHOSEN -> R.string.cite_chosen
                    Shelf.PROJECT -> R.string.cite_project
                    Shelf.LIBRARY -> R.string.cite_library
                }), 13, colors.soft).apply {
                    isAccessibilityHeading = true
                    setPadding(dp(10), dp(14), 0, dp(2))
                }, FILL)
                previous = shelf
            }
            list.mount(entry(c), FILL)
            shown++
        }
        val left = results.items.size - shown
        more.text = getString(R.string.cite_more, minOf(left, PAGE), left)
        more.visibility = if (left > 0) View.VISIBLE else View.GONE
    }

    fun show(next: CiteResults) {
        results = next
        shown = 0
        list.removeAllViews()
        val count = resources.getQuantityString(R.plurals.cite_results, next.items.size, next.items.size)
        status.text = if (next.hiddenPrivate > 0) getString(R.string.cite_private_hidden, count, next.hiddenPrivate) else count
        if (next.items.isEmpty()) list.mount(label(getString(if (allProjects) R.string.cite_none else R.string.cite_none_project),
            15, colors.soft).apply { setPadding(dp(10), dp(12), dp(10), dp(12)) }, FILL)
        showMore()
    }

    fun refresh() {
        val ticket = ++generation
        val query = CiteScope(search.text.toString(), allProjects, recentCites(), chosenSources(target.id))
        // Searched on the single database worker, which also owns the index.
        work({ (index ?: CiteIndex(target, all).also { index = it }).search(query) }) { found ->
            if (ticket == generation && popup.isShowing) show(found)
        }
    }

    fun choose(parent: android.widget.LinearLayout, options: List<String>, selected: Int, pick: (Int) -> Unit) {
        parent.removeAllViews()
        options.forEachIndexed { index, name ->
            parent.mount(button(name, index == selected) {
                pick(index)
                choose(parent, options, index, pick)
                refresh()
            })
        }
    }
    choose(scope, listOf(getString(R.string.cite_this_project), getString(R.string.cite_all_projects)), 0) { allProjects = it == 1 }
    box.mount(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(scope) }, FILL)
    val formLine = row()
    formLine.mount(label(getString(R.string.cite_passages_as), 13, colors.soft).apply { setPadding(dp(10), 0, dp(4), 0) })
    formLine.mount(forms)
    choose(forms, listOf("Quote", "Citation", "Observation"), form.ordinal) {
        form = InsertForm.entries[it]
        prefs.edit { putInt("cite.form", it) }
    }
    box.mount(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(formLine) }, FILL)
    box.mount(status.apply { setPadding(dp(10), dp(6), dp(10), 0) }, FILL)
    box.mount(list, FILL)
    more.setOnClickListener { showMore() }
    more.visibility = View.GONE
    box.mount(more, FILL)
    box.mount(button(getString(R.string.cite_add_source)) {
        val others = all.filter { d ->
            !d.deleted && d.project != target.project && d.id != target.id && (!d.localOnly || target.localOnly) &&
                (d.excerpts.isNotEmpty() || d.pdfHash != null || d.strokes.any { it.transcript.isNotBlank() })
        }.sortedBy { it.title.lowercase() }
        if (others.isEmpty()) { notice(getString(R.string.cite_no_other_sources)); return@button }
        choices(getString(R.string.cite_add_source), others.map { d ->
            "${d.title} · ${d.project}" to {
                prefs.edit { putStringSet("cite.chosen.${target.id}", chosenSources(target.id) + d.id) }
                refresh()
            }
        })
    }, FILL)
    val runner = Runnable { refresh() }
    search.doAfterTextChanged {
        search.removeCallbacks(runner)
        search.postDelayed(runner, 150)
    }
    popup = dialog(getString(R.string.insert_title), box)
    refresh()
}
