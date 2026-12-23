package studio.folio.tablet

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.util.LruCache
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.graphics.createBitmap
import folio.*
import java.text.DateFormat
import java.util.Date

/**
 * History and conflicting copies, shown as drawings. A version opens as a preview first. Recovery never
 * writes over a newer change, another device's copy, or a local-only setting.
 */
internal fun MainActivity.history() = saved {
    val current = doc
    work({ Triple(store.headIds(current.id), store.history(current.id).take(30), store.device) }) { (heads, revisions, device) ->
        if (doc !== current) return@work
        val entries = mutableListOf<Pair<String, () -> Unit>>()
        entries.add("Save snapshot" to { edit(current) })
        for (r in revisions) {
            val where = if (r.device == device) "this tablet" else "another device"
            entries.add("${DateFormat.getDateTimeInstance().format(Date(r.timestamp))}   ·   $where   ·   ${r.doc.strokes.size} strokes" to {
                compareWithNow(current, heads, r)
            })
        }
        choices("History", entries)
    }
}

private class Side(val doc: Doc, val ids: List<String>, val name: String)

/** Pairs and differences are worked out on the worker: a long notebook can hold many thousand strokes. */
private class Comparison(val then: Side, val now: Side) {
    val map = pairPages(then.doc, then.ids, now.doc, now.ids)
    val diffs = map.pairs.associateWith { diffPages(then.doc, now.doc, it) }
}

internal fun MainActivity.compareWithNow(current: Doc, heads: List<String>, revision: Revision) = saved {
    if (doc !== current) { notice("The note changed. Open History again."); return@saved }
    work({
        Comparison(Side(revision.doc, store.pageIds(revision), "Then"), Side(current, store.pageIds(current), "Now"))
    }) { comparison ->
        if (doc !== current) { notice("The note changed. Open History again."); return@work }
        compare("Version from ${DateFormat.getDateTimeInstance().format(Date(revision.timestamp))}", comparison,
            recovery = Recovery(revision, heads))
    }
}

/** What the person may do from a history preview. Absent for conflicting copies: Library resolves those. */
internal class Recovery(val revision: Revision, val heads: List<String>)

private const val OVERLAY_ADDED = 0x5531a76b
internal const val OVERLAY_REMOVED = 0x55d0453a
private const val OVERLAY_CHANGED = 0x553d7fe0

// Folio's interface text is written inline throughout; it is not yet translated.
@android.annotation.SuppressLint("SetTextI18n")
private fun MainActivity.compare(title: String, comparison: Comparison, recovery: Recovery?) {
    val then = comparison.then
    val now = comparison.now
    val map = comparison.map
    var pairs = map.pairs
    val diffs = HashMap(comparison.diffs)
    fun diff(p: PagePair) = diffs.getOrPut(p) { diffPages(then.doc, now.doc, p) }
    val box = column()
    val changedPages = pairs.filter { !diff(it).same }
    val textChanged = then.doc.text != now.doc.text || then.doc.title != now.doc.title
    box.mount(label(when {
        changedPages.isEmpty() && !textChanged -> "${then.name} and ${now.name.lowercase()} have the same ink on every page and the same text."
        changedPages.isEmpty() -> "The ink is the same on every page. The text differs."
        else -> "${changedPages.size} of ${pairs.size} pages differ. Strokes are matched by identity and content, including where they sit."
    }, 14, colors.soft), FILL)
    if (!map.certain) box.mount(label("Pages were added or removed without names, so some pages cannot be paired for certain. " +
        "Choose which page to compare instead of trusting the position.", 14, colors.warn), FILL)
    val tabs = row()
    box.mount(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, FILL)
    val images = row().apply { gravity = Gravity.TOP }
    val thenImage = ImageView(this).apply { adjustViewBounds = true; background = round(colors.desk, 8) }
    val nowImage = ImageView(this).apply { adjustViewBounds = true; background = round(colors.desk, 8) }
    val thenLabel = label(then.name, 13, colors.soft)
    val nowLabel = label(now.name, 13, colors.soft)
    for ((caption, image) in listOf(thenLabel to thenImage, nowLabel to nowImage)) {
        val side = column().apply { setPadding(dp(4), dp(8), dp(4), 0) }
        side.mount(caption, FILL)
        side.mount(image, FILL)
        images.mount(side, 0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    box.mount(images, FILL)
    val legend = label("", 13, colors.soft)
    box.mount(legend, FILL)
    var overlays = true
    val toggle = button("Hide changes") {}
    box.mount(toggle)
    if (then.doc.text != now.doc.text && then.doc.text.isNotBlank()) {
        box.mount(label("${then.name} text", 13, colors.soft).apply { isAccessibilityHeading = true }, FILL)
        box.mount(label(then.doc.text.take(1600), 15, colors.ink, true), FILL)
    }
    val actions = column()
    box.mount(actions, FILL)
    val width = (resources.displayMetrics.widthPixels.coerceAtMost(dp(496)) - dp(64)) / 2
    val rendered = PairPictures()
    val release = { rendered.evictAll() }
    var shown: PagePair? = null
    var serial = 0
    lateinit var dialog: AlertDialog
    lateinit var show: (PagePair) -> Unit
    fun pageName(p: PagePair): String {
        val before = p.before
        val after = p.after
        return when {
            after == null -> "Removed p. ${(before ?: 0) + 1}"
            before == null && p.match != PageMatch.UNCERTAIN -> "New p. ${after + 1}"
            before == null -> "p. ${after + 1} · unpaired"
            before != after -> "p. ${after + 1} (was ${before + 1})"
            else -> "p. ${after + 1}"
        }
    }
    fun tabsFor(selected: PagePair) {
        tabs.removeAllViews()
        val listed = if (pairs.size <= 24) pairs else (pairs.filter { !diff(it).same } + selected).distinct().take(40)
        for (p in listed) {
            val d = diff(p)
            tabs.mount(button("${pageName(p)} · ${d.describe().lowercase()}", p == selected) { show(p) }.apply {
                contentDescription = "${pageName(p)}, ${d.describe()}"
                if (p != selected) setTextColor(if (d.same) colors.soft else colors.accent)
            })
        }
        if (!map.certain && selected.after != null) tabs.mount(button("Choose page…") {
            choices("Compare ${pageName(selected)} with", (0 until then.doc.pages).map { i ->
                "${then.name} page ${i + 1} · ${then.doc.strokes.count { it.page == i }} strokes" to {
                    val manual = PagePair(i, selected.after, PageMatch.UNCERTAIN)
                    pairs = pairs.map { if (it.after == selected.after) manual else it }
                    show(manual)
                }
            })
        })
    }
    fun describe(p: PagePair, d: InkDiff) {
        legend.text = if (!overlays) d.describe() else listOfNotNull(
            d.removed.size.takeIf { it > 0 }?.let { "red: $it removed" },
            d.added.size.takeIf { it > 0 }?.let { "green: $it added" },
            (d.changed.size + d.moved.size).takeIf { it > 0 }?.let { "blue: $it redrawn or moved" }
        ).joinToString(" · ").ifEmpty { d.describe() }
        val before = p.before
        val after = p.after
        thenImage.contentDescription = if (before == null) "${then.name}: no such page"
            else "${then.name}, page ${before + 1}. ${d.removed.size} strokes later removed, ${d.changed.size + d.moved.size} later changed."
        nowImage.contentDescription = if (after == null) "${now.name}: page removed"
            else "${now.name}, page ${after + 1}. ${d.added.size} strokes added, ${d.changed.size + d.moved.size} changed."
    }
    fun actionsFor(p: PagePair, d: InkDiff) {
        actions.removeAllViews()
        if (recovery == null) return
        val conflicted = recovery.heads.size != 1
        if (conflicted) {
            actions.mount(label("Conflicting copies are waiting in Library. Choose one there first; until then, only a separate copy is safe.", 14, colors.warn), FILL)
        }
        // Ink on a paper lands on the same paper only; notes have none.
        if (!conflicted && then.doc.pdfHash == now.doc.pdfHash) {
            val target = p.after ?: page
            val older = p.before?.let { b -> then.doc.strokes.filter { it.page == b } }.orEmpty()
            if (older.isNotEmpty() && target in 0 until now.doc.pages) actions.mount(button("Copy ink into page ${target + 1}…") {
                val options = mutableListOf<Pair<String, () -> Unit>>()
                if (d.removed.isNotEmpty()) options += "Removed ink · ${d.removed.size} strokes" to {
                    copyBack(now.doc, then.doc, recovery, d.removed, target) { dialog.dismiss() }
                }
                val earlier = (d.changed + d.moved).map { it.first }
                if (earlier.isNotEmpty()) options += "Earlier form of changed ink, alongside the current · ${earlier.size} strokes" to {
                    copyBack(now.doc, then.doc, recovery, earlier, target) { dialog.dismiss() }
                }
                options += "All ink from that page · ${older.size} strokes" to {
                    copyBack(now.doc, then.doc, recovery, older, target) { dialog.dismiss() }
                }
                choices("Copy ink from this version", options)
            }.apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }, FILL)
        }
        actions.mount(button("Restore as a separate copy") {
            dialog.dismiss()
            restoreCopy(then.doc, now.doc, recovery.revision.timestamp)
        }.apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }, FILL)
        if (!conflicted) actions.mount(button("Restore this whole version…") {
            dialog("Restore the whole version?", label("Every page, the text, the passages, the title and the details return to this version as a new revision. " +
                "Passages added since then leave this note, and drafts that cite them will show them as missing. What is here now stays in History."), "Restore") {
                dialog.dismiss()
                revalidated(now.doc, recovery.heads) {
                    val item = then.doc
                    edit(item.copy(deleted = false, localOnly = item.localOnly || doc.localOnly))
                }
            }
        }.apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }, FILL)
    }
    show = { p ->
        shown = p
        val token = ++serial
        val d = diff(p)
        tabsFor(p)
        describe(p, d)
        actionsFor(p, d)
        val key = "${p.before}:${p.after}:$overlays"
        val ready = rendered[key]
        if (ready != null) { thenImage.setImageBitmap(ready.first); nowImage.setImageBitmap(ready.second) }
        else {
            thenImage.setImageDrawable(null); nowImage.setImageDrawable(null)
            val marks = overlays
            work({
                val frame = frame(then.doc, p.before, now.doc, p.after)
                val gone = if (marks) (d.removed.associate { it.id to OVERLAY_REMOVED } +
                    (d.changed + d.moved).associate { it.first.id to OVERLAY_CHANGED }) else emptyMap()
                val fresh = if (marks) (d.added.associate { it.id to OVERLAY_ADDED } +
                    (d.changed + d.moved).associate { it.second.id to OVERLAY_CHANGED }) else emptyMap()
                pageImage(then.doc, p.before, gone, frame, width) to pageImage(now.doc, p.after, fresh, frame, width)
            }, failure = { legend.text = "Preview unavailable. The versions are unchanged." }) { images ->
                rendered.put(key, images)
                if (token == serial && dialog.isShowing) {
                    thenImage.setImageBitmap(images.first)
                    nowImage.setImageBitmap(images.second)
                }
            }
        }
    }
    toggle.setOnClickListener {
        overlays = !overlays
        toggle.text = if (overlays) "Hide changes" else "Show changes"
        shown?.let(show)
    }
    dialog = dialog(title, ScrollView(this).apply { addView(box) })
    spare += release
    dialog.setOnDismissListener { spare -= release; rendered.evictAll() }
    val start = pairs.firstOrNull { it.after == page && !diff(it).same } ?: changedPages.firstOrNull()
        ?: pairs.firstOrNull { it.after == page } ?: pairs.first()
    show(start)
}

/** Copies chosen strokes back as one undoable edit, after checking nothing changed meanwhile. */
internal fun MainActivity.copyBack(current: Doc, source: Doc, recovery: Recovery, ink: List<Stroke>, target: Int, done: () -> Unit) {
    revalidated(current, recovery.heads) {
        val risky = ambiguousLinks(ink, source, doc)
        fun go() {
            val copies = copyInk(ink, doc, target)
            done()
            edit(doc.copy(strokes = doc.strokes + copies), targetPage = target)
            notice("Copied ${copies.size} strokes into page ${target + 1}. Undo removes them.")
        }
        if (risky.isEmpty()) go() else {
            val box = column()
            box.mount(label("${risky.size} of these strokes link to ink or passages that this note no longer has. " +
                "After copying, those links would point at nothing.", 14, colors.soft), FILL)
            box.mount(button("Restore as a separate copy instead") {
                done()
                restoreCopy(source, doc, recovery.revision.timestamp)
            }.apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }, FILL)
            // A sync can land while this question is open: check again before writing.
            dialog("Some links may not work", box, "Copy anyway") { revalidated(current, recovery.heads) { go() } }
        }
    }
}

/** Runs `action` only if the note on screen and its single stored head are exactly what was previewed. */
private fun MainActivity.revalidated(previewed: Doc, heads: List<String>, action: () -> Unit) = saved {
    if (doc !== previewed) { notice("This note changed while you compared. Open History again."); return@saved }
    work({ store.headIds(previewed.id) }) { live ->
        if (doc !== previewed || live != heads || live.size != 1) {
            notice("This note changed on this or another device. Open History again to compare with the latest.")
            return@work
        }
        action()
    }
}

private fun MainActivity.restoreCopy(version: Doc, current: Doc?, stamp: Long) = saved {
    val name = "${version.title} (restored ${DateFormat.getDateInstance().format(Date(stamp))})"
    val copy = version.restoredCopy(current, name)
    work({ store.save(copy) }, failure = { notice("Could not restore a copy. Free some space and try again. Nothing changed.") }) {
        open(it.doc, modifiedAt = it.timestamp)
        notice("Opened the restored copy. The original is unchanged.")
    }
}

/** The page area to draw: the sheet, widened to any ink of either version that lies beyond it. */
private fun MainActivity.frame(a: Doc, pa: Int?, b: Doc, pb: Int?): RectF {
    val box = RectF(0f, 0f, PAGE_WIDTH, if (a.kind == Kind.PDF) pdfHeight(a, pa ?: 0) else pageHeight)
    val ink = a.strokes.filter { it.page == pa } + b.strokes.filter { it.page == pb }
    if (ink.isNotEmpty()) box.union(ink.extent())
    return box
}

private fun MainActivity.pdfHeight(item: Doc, number: Int): Float = runCatching {
    store.blob(requireNotNull(item.pdfHash)).openPaper().use { pdf -> pdf.openPage(number).use { it.heightWorld() } }
}.getOrDefault(PAGE_HEIGHT)

/** Pages compared before, to go back to. Very long pages make large pictures, so they are counted by size. */
internal class PairPictures(bytes: Int = 24 * 1024 * 1024) : LruCache<String, Pair<Bitmap, Bitmap>>(bytes) {
    override fun sizeOf(key: String, value: Pair<Bitmap, Bitmap>) = value.first.allocationByteCount + value.second.allocationByteCount
}

/** A page drawn from its strokes, on demand, with optional tinted boxes behind marked strokes. */
internal fun MainActivity.pageImage(item: Doc, number: Int?, marks: Map<String, Int>, box: RectF, width: Int): Bitmap {
    val w = width.coerceIn(120, 1200)
    val scale = w / box.width()
    val bitmap = createBitmap(w, (box.height() * scale).toInt().coerceIn(1, 4 * w))
    val canvas = Canvas(bitmap)
    canvas.drawColor(settings.paperColor(item.kind))
    if (number == null || number !in 0 until item.pages) return bitmap
    if (item.kind == Kind.PDF) runCatching {
        store.blob(requireNotNull(item.pdfHash)).openPaper().use { pdf ->
            pdf.openPage(number).use { page ->
                val fit = PAGE_WIDTH / page.width.coerceAtLeast(1) * scale
                page.render(bitmap, null, Matrix().apply { setScale(fit, fit); postTranslate(-box.left * scale, -box.top * scale) },
                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }
    canvas.scale(scale, scale)
    canvas.translate(-box.left, -box.top)
    settings.drawRuling(canvas, item.kind, box, scale)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    val tint = Paint().apply { style = Paint.Style.FILL }
    val path = Path()
    val night = settings.darkPaper(item.kind)
    for (s in item.strokes.filter { it.page == number }.sortedWith(compareBy(Stroke::order, Stroke::id))) {
        marks[s.id]?.let { color ->
            tint.color = color
            canvas.drawRect(s.bounds().apply { inset(-4f, -4f) }, tint)
        }
        trace(canvas, s, pen, path, night)
    }
    return bitmap
}

/** Conflicting copies, compared as drawings rather than counts. */
internal fun MainActivity.conflicts() {
    work({
        store.conflicts().groupBy { it.doc.id }.values.map { heads ->
            val first = heads.first()
            val ids = heads.map { store.pageIds(it) }
            val notes = heads.mapIndexed { n, h ->
                if (n == 0) "${h.doc.strokes.size} strokes · ${h.doc.excerpts.size} excerpts" else {
                    val map = pairPages(first.doc, ids[0], h.doc, ids[n])
                    val differing = map.pairs.map { it to diffPages(first.doc, h.doc, it) }.filter { !it.second.same }
                    val ink = if (differing.isEmpty()) "Same ink as copy 1" else "Differs from copy 1 on " +
                        differing.joinToString(", ") { (p, _) -> p.after?.let { "p. ${it + 1}" } ?: "removed p. ${p.before!! + 1}" } +
                        ": " + differing.map { it.second }.let { all ->
                            InkDiff(all.flatMap { it.added }, all.flatMap { it.removed }, all.flatMap { it.changed },
                                all.flatMap { it.moved }, all.flatMap { it.relabeled }, 0).describe().lowercase()
                        }
                    val text = if (h.doc.text != first.doc.text) " · text differs" else ""
                    ink + text + if (map.certain) "" else " · some pages cannot be paired"
                }
            }
            Triple(heads, ids, notes)
        }
    }) { groups ->
        choices("Compare versions", groups.map { (heads, ids, notes) ->
            heads.first().doc.title to {
                lateinit var dialog: AlertDialog
                val views = row().apply { gravity = Gravity.TOP }
                for ((n, head) in heads.withIndex()) {
                    val version = column()
                    val original = head.doc
                    version.setPadding(dp(8), 0, dp(8), 0)
                    version.mount(label("Copy ${n + 1} · ${if (original.deleted) "Trashed" else original.title}", 16, colors.accent), FILL)
                    version.mount(label(notes[n], 13, colors.soft), FILL)
                    version.mount(button("Keep this copy", true) {
                        dialog.dismiss()
                        work({ store.resolve(original, heads.map { it.id }.toSet()) }) {
                            if (original.deleted) library() else open(it.doc)
                        }
                    }, FILL)
                    if (n > 0) version.mount(button("Compare drawings") {
                        work({ Comparison(Side(heads[0].doc, ids[0], "Copy 1"), Side(original, ids[n], "Copy ${n + 1}")) }) {
                            compare("Copy 1 and copy ${n + 1}", it, recovery = null)
                        }
                    }, FILL)
                    version.mount(label(original.text, 15, colors.ink, true), FILL)
                    views.mount(version, dp(220))
                }
                dialog = dialog("Choose a copy · history is retained", HorizontalScrollView(this).apply { addView(views) })
            }
        })
    }
}

