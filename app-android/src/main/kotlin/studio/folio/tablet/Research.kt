package studio.folio.tablet

import folio.research.withoutHeld
import android.app.AlertDialog
import android.widget.*
import folio.*

/** The same citation link every Folio release writes; shared with the desktop helper through core. */
internal fun Doc.reference(e: Excerpt): String = folio.research.citation(this, e)

internal fun MainActivity.flashMatch(query: String) {
    val source = doc
    val index = page
    val hash = source.pdfHash ?: return
    work({ store.blob(hash).openPaper().use { pdf -> pdf.openPage(index).use { it.find(query) } } }) { rects ->
        if (doc.id == source.id && page == index) locateOnPaper(rects)
    }
}

/** Marks places on the page that is open, once its paper is drawn. */
internal fun MainActivity.locateOnPaper(rects: List<Rect>) {
    if (sheet.readOnly) sheet.afterPaper = { sheet.locate(rects) } else sheet.locate(rects)
}

internal fun MainActivity.openPassage(source: Doc, e: Excerpt) {
    if (source.pdfHash != e.hash || source.id != e.sourceId || e.page !in 0 until source.pages || e.rects.isEmpty()) {
        dialog("Unresolved source", label("The original location is missing. Open this paper and drag over the correct passage."), "Reattach") {
            open(source) {
                if (textMode) toggleText()
                reattach = e
                chooseMode(Mode.EXCERPT)
            }
        }
        return
    }
    open(source, e.page) {
        if (textMode) toggleText()
        sheet.afterPaper = { sheet.locate(e.rects) }
    }
}

internal fun MainActivity.selectPassage(r: Rect) {
    val source = doc
    val hash = source.pdfHash ?: return
    val at = page
    work({ store.blob(hash).openPaper().use { pdf -> pdf.openPage(at).use { it.passage(source, r) } } }) { excerpt ->
        if (doc.id != source.id || page != at) return@work
        val prior = reattach
        reattach = null
        editPassage(if (prior != null) excerpt.copy(id = prior.id, claim = prior.claim, comment = prior.comment, role = prior.role) else excerpt)
    }
}

private fun MainActivity.editPassage(e: Excerpt) {
    val box = column()
    val quote = field("Source text · verify against page", e.quote, true)
    val comment = field("Your observation", e.comment, true)
    val claim = field("Claim", e.claim)
    val label = field("Printed page label", e.label)
    box.mount(this.label(if (e.quote.isBlank()) "Region only. Enter the exact text manually if needed." else "Review selected source text", 13, colors.soft))
    box.mount(quote, FILL)
    box.mount(label, FILL)
    box.mount(comment, FILL)
    box.mount(claim, FILL)
    var role = e.role
    val roles = row()
    fun drawRoles() {
        roles.removeAllViews()
        for (name in listOf("Support", "Conflict", "Question")) {
            roles.mount(button(name, name == role) { role = name; drawRoles() })
        }
    }
    drawRoles()
    box.mount(HorizontalScrollView(this).apply { addView(roles) }, FILL)
    val underline = CheckBox(this).apply {
        setText(R.string.underline)
        isChecked = e.style.equals("Underline", true)
        setTextColor(colors.ink)
    }
    box.mount(underline)
    dialog("Passage · page ${e.page + 1}", box, "Save") {
        if (doc.id != e.sourceId) { notice("Reopen this paper to save."); return@dialog }
        val next = e.copy(quote = quote.text.toString(), comment = comment.text.toString(), role = role,
            label = label.text.toString().ifBlank { e.label }, claim = claim.text.toString(),
            style = if (underline.isChecked) "Underline" else "Highlight")
        edit(doc.copy(excerpts = doc.excerpts.filterNot { it.id == e.id } + next))
    }
}

internal fun MainActivity.passageDetails(source: Doc, e: Excerpt) {
    val box = column()
    box.mount(label("${source.title}  ·  p. ${e.label}", 14, colors.accent))
    box.mount(label(e.quote.ifEmpty { "Region without text" }, 18, colors.ink, true).apply {
        setPadding(0, dp(12), 0, dp(12))
        setTextIsSelectable(true)
    }, FILL)
    if (e.comment.isNotBlank()) box.mount(label("Observation\n${e.comment}", 15, colors.soft), FILL)
    if (source.source.author.isBlank() || source.source.date.isBlank()) box.mount(label("Missing author or date", 13, colors.warn))
    lateinit var popup: AlertDialog
    fun action(name: String, handler: () -> Unit) = box.mount(button(name) { popup.dismiss(); handler() }, FILL)
    // Beside a draft: insert at the caret saved now, leaving the reference page and zoom alone.
    val point = writingPoint()
    if (point != null && doc.id != source.id) {
        if (source.localOnly && !doc.localOnly) box.mount(label(getString(R.string.cite_private_blocked), 13, colors.warn), FILL)
        else for (form in folio.research.InsertForm.entries) folio.research.insertion(form, source, e)?.let { value ->
            action("Insert ${form.title.lowercase()}") { if (place(point, doc, value)) rememberCite(e.id) }
        }
    }
    action("Go to original") { openCited(source, e) }
    if (doc.id == e.sourceId) action("Edit passage") { editPassage(e) }
    if (source.id == e.sourceId && source.pdfHash == e.hash && e.rects.isNotEmpty()) {
        action("Ask about this image region") {
            work({ store.blob(e.hash).openPaper().use { pdf ->
                pdf.openPage(e.page).use { it.selectedImage(e.rects) }
            } }) { selection -> services.ask(source, "", selection) }
        }
    }
    if (e.quote.isNotBlank()) {
        action("Ask about the quotation") { services.ask(source, e.quote) }
        action("Create cited draft") {
            create(Doc(kind = Kind.DRAFT, title = e.claim.ifBlank { "Reading notes" }, project = source.project,
                localOnly = source.localOnly,
                text = "> ${e.quote.replace("\n", "\n> ")}\n\n${source.reference(e)}\n\n${e.comment}"))
        }
    }
    popup = dialog(e.claim.ifBlank { e.role }, box)
}

internal fun MainActivity.evidence() {
    val active = doc
    work({ store.list().withoutHeld().filter { it.project == active.project }.flatMap { s -> s.excerpts.map { s to it } } }) { pairs ->
        if (pairs.isEmpty()) {
            dialog("Evidence", label("Open a PDF and choose Select passage. Drag over the text, then add your observation and claim."))
            return@work
        }
        lateinit var popup: AlertDialog
        val table = column()
        for ((claim, items) in pairs.groupBy { it.second.claim }) {
            table.mount(label(claim.ifBlank { "No claim yet" }, 18, colors.ink, true).apply { isAccessibilityHeading = true })
            val cells = row().apply { gravity = android.view.Gravity.TOP }
            for (name in listOf("Support", "Conflict", "Question")) {
                val cell = column()
                cell.setPadding(dp(4), dp(10), dp(4), dp(16))
                cell.mount(label(name, 13, colors.accent).apply { isAccessibilityHeading = true })
                for ((s, e) in items.filter { it.second.role == name }) {
                    val text = e.comment.ifBlank { e.quote }.ifBlank { "Region" }
                    cell.mount(label("$text\n${s.title}, p. ${e.label}", 14).apply {
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                        minHeight = dp(48)
                        clickable { popup.dismiss(); passageDetails(s, e) }
                    }, FILL)
                }
                cells.mount(cell, dp(158))
            }
            table.mount(cells)
        }
        popup = dialog("Evidence · ${active.project}", HorizontalScrollView(this).apply { addView(table) })
    }
}

internal fun MainActivity.pagePicker() {
    val source = doc
    val at = page
    val marked = source.bookmarks.toSet()
    val paper = settings.paperSnapshot()
    val box = column()
    lateinit var popup: AlertDialog
    fun go(n: Int) {
        popup.dismiss()
        if (doc.id == source.id) gotoPage(n)
    }

    // Bound the number of bitmaps and decode current first. Queue just one
    // request so a dismissed picker never delays a save behind the whole strip.
    val range = maxOf(0, at - 5)..minOf(at + 5, source.pages - 1)
    val thumbs = row()
    val images = range.associateWith { n ->
        val image = ImageView(this).apply {
            background = round(colors.desk, 6, colors.rule)
            clipToOutline = true
        }
        val entry = column().apply {
            setPadding(dp(6), dp(8), dp(6), dp(4))
            mount(image, FILL, dp(120))
            mount(label(if (n in marked) "◆  ${n + 1}" else "${n + 1}", 14,
                if (n == at || n in marked) colors.accent else colors.soft).apply {
                gravity = android.view.Gravity.CENTER
                minHeight = dp(32)
            }, FILL)
            isSelected = at == n
            describeButton("Page ${n + 1}", if (n in marked) "Bookmarked" else "")
            clickable(if (at == n) colors.selected else 0) { go(n) }
        }
        thumbs.mount(entry, dp(102))
        image
    }
    box.mount(object : HorizontalScrollView(this) {
        init { addView(thumbs) }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val inset = maxOf(0, (MeasureSpec.getSize(widthSpec) - dp(102)) / 2)
            thumbs.setPadding(inset, 0, inset, 0)
            super.onMeasure(widthSpec, heightSpec)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (changed) scrollTo(thumbs.getChildAt(at - range.first).left - thumbs.paddingLeft, 0)
        }
    }, FILL)

    val nav = row().apply { gravity = android.view.Gravity.CENTER }
    fun arrow(symbol: Icon, target: Int) = icon(symbol) { go(target) }.apply {
        isEnabled = target in 0 until source.pages
        if (!isEnabled) alpha = .35f
    }
    nav.mount(arrow(Icon.PREV, at - 1))
    nav.mount(label("${at + 1} / ${source.pages}", 14).apply {
        setPadding(dp(8), 0, dp(8), 0)
        gravity = android.view.Gravity.CENTER
    }, 0, WRAP, 1f)
    nav.mount(arrow(Icon.NEXT, at + 1))
    nav.mount(icon(Icon.BOOKMARK, at in marked) {
        popup.dismiss()
        if (source === doc) edit(doc.copy(bookmarks = if (at in marked) doc.bookmarks - at else doc.bookmarks + at))
    })
    box.mount(nav, FILL)
    val number = pageNumber("Go to page")
    box.mount(number, FILL)
    if (source.kind != Kind.PDF && source.kind != Kind.CANVAS && source.pdfHash == null) {
        box.mount(row().apply {
            mount(button("Add page") {
                popup.dismiss()
                changePage(source, at, PageEdit.INSERT, source.pages)
            }, 0, WRAP, 1f)
            mount(button("Arrange page") {
                popup.dismiss()
                arrangePage(source, at)
            }, 0, WRAP, 1f)
        }, FILL)
    }
    val bookmarks = marked.filter { it in 0 until source.pages }.sorted()
    if (bookmarks.isNotEmpty()) {
        box.mount(label("Bookmarks", 13, colors.soft).apply { isAccessibilityHeading = true })
        val links = column()
        fun show(start: Int) {
            links.removeAllViews()
            if (start > 0) links.mount(button("Earlier bookmarks") { show(start - 6) }, FILL)
            for (n in bookmarks.subList(start, minOf(bookmarks.size, start + 6))) {
                links.mount(button("Bookmark · page ${n + 1}", n == at) { go(n) }, FILL)
            }
            if (start + 6 < bookmarks.size) links.mount(button("More bookmarks") { show(start + 6) }, FILL)
        }
        show(0)
        box.mount(links, FILL)
    }
    popup = dialog(resources.getQuantityString(R.plurals.page_total, source.pages, source.pages), box, "Go")
    popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        number.pageIndex(source.pages)?.let(::go)
    }
    val queue = range.sortedBy { kotlin.math.abs(it - at) }.iterator()
    fun load() {
        if (!popup.isShowing || !queue.hasNext()) return
        val n = queue.next()
        work({ pagePreview(source.pdfHash?.let(store::blob), source, n, paper, true) },
            failure = { if (popup.isShowing) notice("Page preview unavailable.") }) {
            if (popup.isShowing) images[n]?.setImageBitmap(it)
            load()
        }
    }
    load()
}
