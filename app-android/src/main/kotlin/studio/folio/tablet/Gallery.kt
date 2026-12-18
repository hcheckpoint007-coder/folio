package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.text.StaticLayout
import android.text.TextPaint
import android.view.KeyEvent
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.format.DateUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.ink.currentIn
import folio.GalleryEntry
import folio.GalleryScope
import folio.GalleryFilter
import folio.Kind
import folio.searchTerms

private const val ARCHIVED = "folio-archived"

private data class Preview(
    val bitmap: Bitmap?, val title: String, val path: String, val detail: String, val snippet: String
)

private fun MainActivity.loadPreview(entry: GalleryEntry, searching: Boolean, query: String = ""): Preview {
    val hit = requireNotNull(store.galleryHit(entry))
    val item = hit.doc
    val path = listOf(item.project, item.notebook).filter(String::isNotBlank).joinToString(" / ")
    val type = when (item.kind) {
        Kind.NOTE -> "Note"
        Kind.CANVAS -> "Canvas"
        Kind.PDF -> "PDF"
        Kind.DRAFT -> "Draft"
    }
    val now = System.currentTimeMillis()
    val time = if (kotlin.math.abs(now - entry.stamp) < DateUtils.MINUTE_IN_MILLIS) "Just now"
        else DateUtils.getRelativeTimeSpanString(entry.stamp, now, DateUtils.MINUTE_IN_MILLIS).toString()
    val detail = listOfNotNull(type, hit.page?.let { "p. ${it + 1}" },
        if (item.pinned) "Pinned" else null, if (QUEUE_TAG in item.tags) "Queued" else null,
        if (item.localOnly) "Local only" else null, time).joinToString("   ·   ")
    // A document found only by this tablet's automatic reading says so, and where.
    val automatic = if (!searching || item.deleted || hit.page != null || hit.offset != null) null
        else inkMatches(item, query).firstOrNull()?.takeIf { it.target.source == folio.ink.InkSource.RECOGNIZED }
    val page = hit.page ?: automatic?.target?.page
    val number = (page ?: prefs.getInt("page.${item.id}", 0)).coerceIn(0, item.pages - 1)
    val image = try { preview(item, number) } catch (_: Exception) { null }
    val snippet = automatic?.let { "Unreviewed handwriting, p. ${it.target.page + 1}: “${it.text.replace('\n', ' ').take(120)}”" } ?: hit.snippet
    return Preview(image, item.title, path, if (automatic != null) "$detail   ·   p. ${automatic.target.page + 1}" else detail,
        if (searching && !item.deleted) snippet else "")
}

/** True when the query matches what names the document rather than anything on its pages. */
private fun Doc.namedBy(query: String): Boolean {
    val terms = searchTerms(query)
    val names = listOf(title, project, notebook, source.author, source.citeKey, source.doi) + tags
    return terms.isNotEmpty() && terms.any { t -> names.any { it.contains(t, ignoreCase = true) } }
}

private fun LinearLayout.showPreview(value: Preview) {
    (getChildAt(0) as ImageView).setImageBitmap(value.bitmap)
    val labels = getChildAt(1) as LinearLayout
    (labels.getChildAt(0) as TextView).text = value.title
    (labels.getChildAt(1) as TextView).text = value.detail
    (labels.getChildAt(2) as TextView).text = value.path
    (labels.getChildAt(3) as? TextView)?.text = value.snippet
    describeButton(value.title, value.path, value.detail, value.snippet)
}

// The list schedules just one visible thumbnail at a time on the existing worker.
// Never queue the whole library in front of an open or a save.
private fun MainActivity.preview(item: Doc, number: Int): Bitmap {
    val bitmap = createBitmap(348, 284)
    val canvas = Canvas(bitmap)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    val path = Path()
    val night = settings.darkPaper(item.kind)
    canvas.drawColor(settings.paperColor(item.kind))
    val scale = bitmap.width / PAGE_WIDTH
    canvas.scale(scale, scale)
    val view = RectF(0f, 0f, PAGE_WIDTH, bitmap.height / scale)
    settings.drawRuling(canvas, item.kind, view, scale)
    if (item.kind == Kind.PDF) {
        store.blob(requireNotNull(item.pdfHash)).openPaper().use { pdf ->
            pdf.openPage(number).use { page ->
                val height = page.heightWorld()
                val fit = bitmap.width.toFloat() / page.width.coerceAtLeast(1)
                page.render(bitmap, null, Matrix().apply { setScale(fit, fit) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                for (e in item.excerpts) if (e.page == number && e.sourceId == item.id && e.hash == item.pdfHash) {
                    for (r in e.rects) {
                        val underline = e.style.equals("Underline", true)
                        pen.color = if (underline) 0xc8b84c27.toInt() else 0x58faca2d
                        canvas.drawRect(r.left * PAGE_WIDTH, if (underline) r.bottom * height - 3f else r.top * height,
                            r.right * PAGE_WIDTH, r.bottom * height, pen)
                    }
                }
            }
        }
    }
    var ink = false
    for (s in item.strokes) if (s.page == number) {
        trace(canvas, s, pen, path, night)
        ink = true
    }
    if (!ink && item.kind != Kind.PDF) {
        pen.color = if (night) 0xffeceef0.toInt() else 0xff283141.toInt()
        val text = item.text.take(2048).trim()
        if (text.isEmpty()) {
            pen.alpha = 160
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = 4f
            pen.strokeJoin = Paint.Join.ROUND
            canvas.translate(PAGE_WIDTH / 2f, view.centerY())
            canvas.drawRoundRect(-38f, -74f, 38f, 20f, 10f, 10f, pen)
            canvas.drawLine(-20f, -46f, 20f, -46f, pen)
            canvas.drawLine(-20f, -28f, 7f, -28f, pen)
            pen.style = Paint.Style.FILL
            pen.textAlign = Paint.Align.CENTER
            pen.textSize = 30f
            canvas.drawText("Blank page", 0f, 80f, pen)
        } else {
            canvas.translate(56f, 64f)
            val clean = text.replace(Regex("""\[([^\]]+)]\(folio://[^)]+\)"""), "$1")
            val font = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pen.color
                typeface = Typeface.SERIF
            }
            var y = 64f
            for (line in clean.lineSequence()) {
                font.textSize = if (line.startsWith('#')) 48f else 32f
                val body = line.trimStart('#', ' ', '>')
                val paragraph = StaticLayout.Builder.obtain(body, 0, body.length, font, (PAGE_WIDTH - 112f).toInt())
                    .setIncludePad(false).setMaxLines(16).build()
                paragraph.draw(canvas)
                canvas.translate(0f, paragraph.height.toFloat())
                y += paragraph.height
                if (y > view.bottom) break
            }
        }
    }
    return bitmap
}

internal fun MainActivity.library(query: String = "", at: Int = -1): Unit = saved {
    endInkSession()
    if (librarySheet?.isShowing == true) return@saved
    val root = row().apply { accessibilityPaneTitle = "Library" }
    val menu = surfacePanel(root, false)
    librarySheet = menu
    val sidebar = column()
    val rail = ScrollView(this).apply { addView(sidebar) }
    val body = column().apply { setBackgroundColor(colors.surface) }
    root.mount(rail, dp(224), FILL)
    root.mount(body, 0, FILL, 1f)
    val heading = label("Library", 26).apply {
        trimLine()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isAccessibilityHeading = true
    }
    val search = field("Search notes, passages and ink", query).apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val summary = label("Opening library…", 13, colors.soft).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        isAccessibilityHeading = true
    }
    val grid = GridView(this).apply {
        verticalSpacing = dp(8)
        horizontalSpacing = dp(8)
        clipToPadding = false
        setPadding(0, dp(8), 0, dp(16))
    }
    var hits = emptyList<GalleryEntry>()
    var projects = emptyList<String>()
    var scope = "All documents"
    var folder: String? = null
    var kind: Kind? = null
    var alphabetical = prefs.getBoolean("alphabetical", false)
    var dense = prefs.getBoolean("dense", false)
    var collapsed = prefs.getBoolean("collapsed", false)
    var selecting = false
    val selection = mutableSetOf<String>()
    var serial = 0
    var position = if (at >= 0) at else if (query.isBlank()) prefs.getInt("libraryPosition", 0) else 0
    val thumbnails = LruCache<String, Preview>(32)
    val missing = mutableSetOf<String>()
    var computing = false
    fun active(token: Int) = menu.isShowing && librarySheet === menu && serial == token
    fun thumbnailsVisible() {
        if (computing || !menu.isShowing || !grid.isEnabled) return
        for (i in 0 until grid.childCount) {
            val row = grid.getChildAt(i) as LinearLayout
            val item = row.tag as GalleryEntry
            if (item !== hits.getOrNull(grid.firstVisiblePosition + i)) continue
            val image = row.getChildAt(0) as ImageView
            if (image.tag === item || item.head in missing) continue
            val ready = thumbnails[item.head]
            if (ready != null) {
                image.tag = item
                row.showPreview(ready)
                continue
            }
            val token = serial
            val searching = search.text.isNotBlank()
            computing = true
            val query = search.text.toString().trim()
            work({ loadPreview(item, searching, query) }, failure = {
                computing = false
                if (active(token)) {
                    missing += item.head
                    if (row.tag === item) row.showPreview(Preview(null, "Preview unavailable", "", "Tap Find to refresh", ""))
                }
                grid.post { thumbnailsVisible() }
            }) {
                computing = false
                if (active(token)) thumbnails.put(item.head, it)
                thumbnailsVisible()
            }
            return
        }
    }

    val actions = row()
    val filters = row()
    val conflictsButton = button("Review conflicting copies") { menu.dismiss(); conflicts() }.apply { visibility = View.GONE }
    val empty = label("", 16, colors.soft).apply { gravity = Gravity.CENTER; visibility = View.GONE }
    fun listMode() = dense || search.text.isNotBlank()
    fun layout() {
        val wide = root.width - root.paddingLeft - root.paddingRight >= dp(820) * resources.configuration.fontScale
        rail.visibility = if (wide && !collapsed) View.VISIBLE else View.GONE
        val margin = dp(if (wide) 28 else 12)
        body.setPadding(margin, dp(8), margin, 0)
        val count = if (listMode()) 1 else (grid.width / (dp(205) * resources.configuration.fontScale)).toInt().coerceIn(1, 6)
        if (grid.numColumns != count) grid.numColumns = count
    }
    fun showActions() {
        actions.removeAllViews()
        heading.text = if (selecting) "${selection.size} selected" else folder ?: scope
    }
    lateinit var load: () -> Unit
    lateinit var navigate: () -> Unit
    lateinit var tools: () -> Unit
    fun replace(items: List<GalleryEntry>, change: (Doc) -> Doc) {
        if (!menu.isShowing) return
        val token = ++serial
        grid.isEnabled = false
        val origin = doc
        work({
            for (item in items) {
                synchronized(store) {
                    val current = requireNotNull(store.galleryHit(item)).doc
                    store.save(change(current), current)
                }
            }
            val current = store.get(origin.id)
            if (current?.deleted == true) store.firstActive() ?: blankNote().doc
            else current
        }, failure = {
            notice("Some changes may not have saved. Review the library before retrying.")
            if (active(token)) load()
        }) { next ->
            if (!active(token)) return@work
            selecting = false
            selection.clear()
            if (origin === doc && next != null && items.any { it.id == origin.id }) {
                val query = search.text.toString()
                open(next) { library(query) }
            } else load()
        }
    }
    fun organizeLoaded(items: List<GalleryEntry>, first: Doc) {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (first.deleted) options.add("Restore" to { replace(items) { it.copy(deleted = false) } })
        else {
            if (items.size == 1) options.add("Rename" to {
                val title = field("Title", first.title)
                dialog("Rename", title, "Rename") {
                    val value = title.text.toString().trim()
                    if (value.isNotEmpty()) replace(items) { it.copy(title = value) }
                }
            })
            val pin = items.any { !it.pinned }
            options.add((if (pin) "Pin" else "Unpin") to { replace(items) { it.copy(pinned = pin) } })
            options.add("Move to…" to {
                val project = field("Project", first.project)
                val notebook = field("Notebook", first.notebook)
                val box = column()
                for (v in listOf(project, notebook)) {
                    box.mount(label(v.hint.toString(), 13, colors.soft).apply { identifyField(v) })
                    box.mount(v, FILL)
                }
                box.mount(label("Moving into a protected project keeps these documents local.", 13, colors.soft))
                dialog("Move ${items.size} to", box, "Move") {
                    val p = project.text.toString().trim().ifBlank { "Inbox" }
                    val n = notebook.text.toString().trim()
                    replace(items) { it.copy(project = p, notebook = n) }
                }
            })
            val archive = ARCHIVED !in first.tags
            options.add((if (archive) "Archive" else "Return to library") to {
                replace(items) { it.copy(tags = if (archive) it.tags + ARCHIVED else it.tags - ARCHIVED) }
            })
            options.add("Move to Trash" to {
                dialog("Move ${items.size} to Trash?", label("Restore documents from Trash in your library."), "Move") {
                    replace(items) { it.copy(deleted = true) }
                }
            })
        }
        choices(if (items.size == 1) first.title else "${items.size} documents", options)
    }
    fun organize(items: List<GalleryEntry>) {
        if (items.isEmpty()) { notice("Select documents first"); return }
        if (!grid.isEnabled || !menu.isShowing) return
        val token = serial
        work({ store.galleryHit(items.first())?.doc }) { first ->
            if (!active(token)) return@work
            if (first == null) { load(); return@work }
            organizeLoaded(items, first)
        }
    }
    fun choose(item: GalleryEntry) {
        if (!grid.isEnabled || !menu.isShowing) return
        if (selecting) {
            if (!selection.add(item.id)) selection.remove(item.id)
            tools()
            (grid.adapter as BaseAdapter).notifyDataSetChanged()
        } else if (scope == "Trash") organize(listOf(item))
        else {
            val q = search.text.toString().trim()
            val token = serial
            val at = grid.firstVisiblePosition
            // Read the head at tap time. Ink is named by stroke and found again in the revision that opens.
            work({ store.galleryHit(item)?.let { hit ->
                hit to if (q.isEmpty() || hit.offset != null || (hit.page != null && hit.ink == null)) emptyList()
                    else inkMatches(hit.doc, q)
            } }) { found ->
                if (!active(token)) return@work
                if (found == null) { load(); return@work }
                val (hit, ink) = found
                if (ink.isNotEmpty()) { openInk(hit, ink, q, at); return@work }
                if (q.isNotEmpty() && hit.offset == null && (hit.ink != null || hit.page == null && !hit.doc.namedBy(q))) {
                    // Found by an earlier reading or a stroke that has since changed. Read it again later.
                    notice("That handwriting changed since it was found. Opening the note without a highlight.")
                    inkIndexer.changed(hit.doc.id)
                }
                open(hit.doc, hit.page, hit.offset) {
                    if (q.isNotEmpty() && hit.page != null && hit.doc.kind == Kind.PDF) flashMatch(q)
                }
            }
        }
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = hits.size
        override fun getItem(position: Int) = hits[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val compact = listMode()
            val entry = if (compact) row() else column()
            val active = if (selecting) item.id in selection else item.id == doc.id
            entry.tag = item
            entry.setPadding(dp(12), dp(12), dp(12), dp(12))
            val image = ImageView(this@library).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = round(colors.desk, 8)
                elevation = dp(2).toFloat()
            }
            entry.mount(image, if (compact) dp(80) else FILL, dp(if (compact) 62 else 154))
            val info = column()
            info.setPadding(if (compact) dp(16) else 0, if (compact) 0 else dp(12), 0, 0)
            info.mount(label("Loading…", 16).apply {
                trimLine()
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, FILL)
            info.mount(label("", 13, if (active) colors.accent else colors.soft).apply { trimLine() }, FILL)
            info.mount(label("", 13, colors.soft).apply { trimLine() }, FILL)
            if (search.text.isNotBlank() && scope != "Trash")
                info.mount(label("", 14).apply { setLines(2) }, FILL)
            entry.mount(info, FILL)
            entry.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            thumbnails[item.head]?.let {
                image.tag = item
                entry.showPreview(it)
            }
            entry.clickable(if (active) colors.selected else 0) { choose(item) }
            entry.isFocusable = false
            entry.setOnLongClickListener { organize(listOf(item)); true }
            entry.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                    info.isSelected = active
                }
            }
            return entry
        }
    }
    grid.adapter = adapter
    grid.setOnItemClickListener { _, _, index, _ -> choose(hits[index]) }
    grid.setOnItemLongClickListener { _, _, index, _ -> organize(listOf(hits[index])); true }
    grid.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
            if (visible > 0) thumbnailsVisible()
        }
    })
    fun visit(location: String, project: String? = null) {
        scope = location
        folder = project
        position = 0
        kind = null
        if (search.text.isEmpty()) load() else search.setText("")
    }
    fun locations(): List<Pair<String, () -> Unit>> = listOf("All documents", "Pinned", "Reading queue", "Archive", "Trash")
        .map { it to { visit(it) } } + projects
        .map { it to { visit("All documents", it) } }
    navigate = {
        sidebar.removeAllViews()
        sidebar.setPadding(dp(16), dp(16), dp(16), dp(16))
        sidebar.mount(label("Folio", 25, colors.ink, true).apply { setPadding(dp(12), 0, 0, dp(24)) })
        for ((i, location) in locations().withIndex()) {
            if (i == 5) sidebar.mount(label("Projects", 13, colors.soft).apply {
                isAccessibilityHeading = true
                setPadding(dp(12), dp(24), 0, dp(8))
            })
            sidebar.mount(button(location.first, location.first == (folder ?: scope), location.second).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (!isSelected) {
                    setTextColor(colors.ink)
                    typeface = Typeface.DEFAULT
                }
                if (i >= 5) setPadding(dp(24), dp(4), dp(8), dp(4))
            }, FILL)
        }
        sidebar.mount(View(this), 1, dp(16))
        sidebar.mount(View(this).apply { setBackgroundColor(colors.rule) }, FILL, 1)
        sidebar.mount(button("Open sample workspace") { sample() }.apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(colors.soft)
            textSize = 14f
        }, FILL)
        services.statusLine()?.let { sidebar.mount(it, FILL) }
    }
    // Keep typed search terms in memory for this session. Only explicit saves persist.
    val recent = mutableListOf<String>()
    fun searches() {
        val entries = prefs.getStringSet("queries", emptySet()).orEmpty().toMutableSet()
        val options = mutableListOf<Pair<String, () -> Unit>>()
        val value = search.text.toString().trim()
        if (value.isNotEmpty()) options.add("Save this search" to {
            entries += value
            prefs.edit { putStringSet("queries", entries) }
        })
        for (q in (entries + recent)) options.add(q to { search.setText(q) })
        if (recent.isNotEmpty()) options.add("Clear recent searches" to { recent.clear() })
        if (entries.isNotEmpty()) options.add("Clear saved searches" to { prefs.edit { remove("queries") } })
        options.add("Search filters" to {
            dialog("Search filters", label("Use project:, type:, tag:, author:, after: or before:. Use YYYY-MM-DD for dates.\n\nHandwriting is searchable once transcribed. Handwriting search in Settings can also read unreviewed ink on this tablet."))
        })
        choices("Saved and recent searches", options)
    }
    val searchTask = Runnable { position = 0; load() }
    fun submit() {
        main.removeCallbacks(searchTask)
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) {
            recent.remove(q)
            recent.add(0, q)
            if (recent.size > 5) recent.removeAt(5)
        }
        position = 0
        load()
    }
    tools = {
        showActions()
        if (selecting) {
            actions.mount(button("Actions") { organize(hits.filter { it.id in selection }) })
            actions.mount(button("Done") {
                selecting = false
                selection.clear()
                tools()
                adapter.notifyDataSetChanged()
            })
        } else {
            actions.mount(primary("New") { quickCreate() }.apply {
                contentDescription = "New quick note in Inbox"
                setOnLongClickListener { creationPalette(this); true }
            })
            lateinit var disclosure: View
            disclosure = icon(Icon.DOWN) { creationPalette(disclosure) }.apply {
                contentDescription = "Creation options"
                tooltipText = contentDescription
            }
            actions.mount(disclosure)
        }
        filters.removeAllViews()
        // What is shown, how it is shown, then what can be done with it.
        val kinds = row().apply {
            background = round(colors.desk, 14)
            setPadding(dp(2), 0, dp(2), 0)
        }
        for ((k, name) in listOf(null to "All", Kind.NOTE to "Notes", Kind.DRAFT to "Drafts", Kind.PDF to "PDFs", Kind.CANVAS to "Canvases")) {
            kinds.mount(button(name, k == kind) {
                if (k == kind) return@button
                kind = k
                position = 0
                load()
            }.apply {
                contentDescription = if (k == null) "All types" else "$name only"
                background = android.graphics.drawable.InsetDrawable(background, dp(1), dp(4), dp(1), dp(4))
                setPadding(dp(12), dp(4), dp(12), dp(4))
                if (!isSelected) {
                    typeface = Typeface.DEFAULT
                    setTextColor(colors.soft)
                }
            })
        }
        filters.mount(kinds)
        filters.mount(View(this), dp(12), 1, 1f)
        fun setting(name: String, value: String, next: String, action: () -> Unit) = button("$name: $value", action = action).apply {
            contentDescription = "$name, $value. Change to $next"
            typeface = Typeface.DEFAULT
            setTextColor(colors.ink)
        }
        filters.mount(setting("View", if (dense) "List" else "Gallery", if (dense) "gallery" else "list") {
            dense = !dense
            prefs.edit { putBoolean("dense", dense) }
            layout()
            tools()
            adapter.notifyDataSetChanged()
        })
        filters.mount(setting("Sort", if (alphabetical) "Title" else "Recent", if (alphabetical) "recent" else "title") {
            alphabetical = !alphabetical
            prefs.edit { putBoolean("alphabetical", alphabetical) }
            load()
        })
        filters.mount(View(this), dp(6), 1)
        filters.mount(View(this).apply { setBackgroundColor(colors.rule) }, 1, dp(20))
        filters.mount(View(this), dp(6), 1)
        filters.mount(button("Select", selecting) {
            selecting = !selecting
            selection.clear()
            tools()
            adapter.notifyDataSetChanged()
        })
        filters.mount(button("Searches") { searches() })
    }
    load = {
        val q = search.text.toString().trim()
        val token = ++serial
        selecting = false
        selection.clear()
        layout()
        tools()
        grid.isEnabled = false
        summary.setText(R.string.gallery_busy)
        val trash = scope == "Trash"
        val selected = when (scope) {
            "Trash" -> GalleryScope.TRASH
            "Archive" -> GalleryScope.ARCHIVE
            "Pinned" -> GalleryScope.PINNED
            "Reading queue" -> GalleryScope.READING
            else -> GalleryScope.ACTIVE
        }
        val options = GalleryFilter(q, selected, folder, kind, alphabetical)
        work({
            // Automatic readings live in a local index. They only add documents, under the same filters.
            val terms = searchTerms(q)
            // Only readings of ink that is still there: erased words must not keep finding a note,
            // even while reading is paused and the index has not caught up.
            val local = if (q.isEmpty() || trash) emptySet() else runCatching {
                handwriting.docs(terms).filterTo(HashSet()) { id ->
                    val current = store.get(id) ?: return@filterTo false
                    handwriting.lines(id).any { line -> line.currentIn(current) && terms.all { line.text.contains(it, ignoreCase = true) } }
                }
            }.getOrDefault(emptySet())
            store.gallery(options.copy(recognized = local))
        }, failure = {
            if (active(token)) summary.setText(R.string.gallery_retry)
        }) { result ->
            if (active(token)) {
                grid.isEnabled = true
                projects = result.projects
                hits = result.entries
                conflictsButton.visibility = if (result.hasConflicts) View.VISIBLE else View.GONE
                thumbnails.evictAll()
                missing.clear()
                navigate()
                summary.text = when {
                    hits.isEmpty() && q.isNotEmpty() -> getString(R.string.no_results)
                    hits.isEmpty() -> "No documents"
                    q.isNotEmpty() && hits.size == 100 -> getString(R.string.first_results)
                    else -> resources.getQuantityString(R.plurals.library_results, hits.size, hits.size)
                }
                empty.text = when {
                    q.isNotEmpty() && trash -> "Search Trash by title."
                    q.isNotEmpty() -> "Try a shorter search or clear a filter.\nHandwriting is found once it is transcribed, or read on this tablet with Handwriting search."
                    trash -> "Trash is empty."
                    projects.isEmpty() -> "Tap New to start writing."
                    else -> "Nothing here yet."
                }
                empty.visibility = if (hits.isEmpty()) View.VISIBLE else View.GONE
                adapter.notifyDataSetChanged()
                grid.setSelection(position.coerceAtMost((hits.size - 1).coerceAtLeast(0)))
                grid.post { thumbnailsVisible() }
            }
        }
    }

    val top = row()
    top.mount(icon(Icon.SPLIT) {
        if (root.width - root.paddingLeft - root.paddingRight < dp(820) * resources.configuration.fontScale)
            choices("Browse", locations() + ("Open sample workspace" to { sample() }))
        else {
            collapsed = !collapsed
            prefs.edit { putBoolean("collapsed", collapsed) }
            layout()
        }
    }.apply { contentDescription = "Browse library"; tooltipText = contentDescription })
    top.mount(heading, 0, WRAP, 1f)
    top.mount(actions)
    top.mount(icon(Icon.CLOSE) { menu.dismiss() })
    body.mount(top, FILL)
    val line = row()
    line.mount(search, 0, WRAP, 1f)
    line.mount(icon(Icon.SEARCH) { submit() })
    body.mount(line, FILL)
    search.setOnEditorActionListener { _, _, _ -> submit(); true }
    search.doAfterTextChanged {
        ++serial
        grid.isEnabled = false
        main.removeCallbacks(searchTask)
        main.postDelayed(searchTask, 280)
    }
    body.mount(HorizontalScrollView(this).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        addView(filters)
    }, FILL)
    body.mount(conflictsButton, FILL)
    body.mount(summary, FILL)
    body.mount(empty, FILL)
    body.mount(grid, FILL, 0, 1f)
    grid.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ -> if (r - l != oldR - oldL) layout() }
    menu.setOnDismissListener {
        ++serial
        main.removeCallbacks(searchTask)
        if (librarySheet === menu) librarySheet = null
        if (scope == "All documents" && folder == null && kind == null && search.text.isBlank()) {
            prefs.edit { putInt("libraryPosition", grid.firstVisiblePosition) }
        }
    }
    menu.setOnKeyListener { _, key, event ->
        val shortcut = event.isCtrlPressed || event.isMetaPressed
        val action: () -> Unit = when {
            key == KeyEvent.KEYCODE_ESCAPE -> { { menu.cancel() } }
            shortcut && key == KeyEvent.KEYCODE_N -> { { quickCreate() } }
            shortcut && key == KeyEvent.KEYCODE_F -> { { search.requestFocus(); search.selectAll() } }
            else -> return@setOnKeyListener false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) action()
        true
    }
    menu.show()
    load()
}
