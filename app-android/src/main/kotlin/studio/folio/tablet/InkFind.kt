package studio.folio.tablet

import android.content.Context
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import folio.Doc
import folio.Hit
import folio.Rect
import folio.ink.HandwritingIndex
import folio.ink.HandwritingLines
import folio.ink.InkMatch
import folio.ink.InkSource
import folio.ink.Resolved
import folio.ink.inkMatches
import folio.ink.resolve
import folio.searchTerms
import java.io.File
import java.util.WeakHashMap

/**
 * Derived handwriting data for each library profile, kept in no-backup storage beside, never inside,
 * the library. Auto backup excludes every domain already; this folder is also outside the store root, so
 * library archives, dated backups and sync never see it.
 */
internal object LocalInk {
    private val open = HashMap<String, HandwritingIndex>()

    fun file(context: Context, profile: String) =
        File(context.noBackupFilesDir, "derived/$profile/handwriting.sqlite")

    @Synchronized fun index(context: Context, profile: String): HandwritingIndex =
        open.getOrPut(profile) { HandwritingIndex(file(context.applicationContext, profile)) }
}

internal val MainActivity.handwriting: HandwritingIndex get() = LocalInk.index(this, store.root.name)

/** Every ink match for a search in one document. Runs on the worker: it reads the local index. */
internal fun MainActivity.inkMatches(doc: Doc, query: String): List<InkMatch> {
    val terms = searchTerms(query)
    if (terms.isEmpty()) return emptyList()
    val index = handwriting
    return doc.inkMatches(terms, index.memberships(doc.id), index.lines(doc.id))
}

/** Records which strokes a reviewed transcript describes, on this device only. */
internal fun MainActivity.rememberTranscript(docId: String, anchor: String, transcript: String, members: Collection<String>) {
    val index = handwriting
    work({ index.remember(docId, anchor, transcript, members) }, failure = {}) {}
}

private class InkSession(
    val doc: String, var matches: List<InkMatch>, var index: Int, val query: String, val position: Int
) {
    var view: View? = null
    var text: TextView? = null
    var detail: TextView? = null
    var flash: List<Rect> = emptyList()
}

private val sessions = WeakHashMap<MainActivity, InkSession>()

/** Opens a search result at the handwriting it found, with previous and next for repeated matches. */
internal fun MainActivity.openInk(hit: Hit, matches: List<InkMatch>, query: String, position: Int) {
    endInkSession()
    val start = matches.indexOfFirst { it.target.anchor == hit.ink?.anchor }.coerceAtLeast(0)
    val session = InkSession(hit.doc.id, matches, start, query, position)
    sessions[this] = session
    open(hit.doc, matches[start].target.page) { revealInk() }
}

/** Back from a search result returns to the same search, scrolled where it was. */
internal fun MainActivity.backToResults(): Boolean {
    val session = sessions[this] ?: return false
    endInkSession()
    if (session.doc != doc.id) return false
    library(session.query, session.position)
    return true
}

/** Which match is shown and how many there are, or null when no search result is open. */
internal fun MainActivity.inkPosition(): Pair<Int, Int>? = sessions[this]?.let { it.index to it.matches.size }

internal fun MainActivity.endInkSession() {
    val session = sessions.remove(this) ?: return
    (session.view?.parent as? ViewGroup)?.removeView(session.view)
    if (session.flash.isNotEmpty() && runCatching { sheet }.getOrNull()?.flash === session.flash) sheet.flash = emptyList()
}

internal fun MainActivity.stepInk(by: Int) {
    val session = sessions[this] ?: return
    if (session.doc != doc.id) { endInkSession(); return }
    session.index = (session.index + by).mod(session.matches.size)
    revealInk()
}

private fun MainActivity.revealInk() {
    val session = sessions[this] ?: return
    if (session.doc != doc.id) { endInkSession(); return }
    val match = session.matches[session.index]
    // Read the strokes from the revision open now: they may have moved, changed page or gone.
    val shown = doc.resolve(match.target)
    if (shown == null) { refreshMatches(session); return }
    if (shown.page != page) { gotoPage(shown.page) { highlight(session, match, shown) }; return }
    highlight(session, match, shown)
}

/** The ink went away. Read the matches again; never land on unrelated ink. */
private fun MainActivity.refreshMatches(session: InkSession) {
    val current = doc
    work({ inkMatches(current, session.query) }) { fresh ->
        if (sessions[this] !== session || doc !== current) return@work
        if (fresh.isEmpty()) {
            // Offer the page it was on, and only on request: other ink there is not the match.
            val was = session.matches[session.index].target.page.coerceIn(0, doc.pages - 1)
            showNavigator(session, "Not found any more", "It was on p. ${was + 1}. Tap here to open that page.")
            (session.text?.parent as? View)?.clickable { if (sessions[this] === session) gotoPage(was) }
            notice("That handwriting changed after the search. Nothing is highlighted.")
            return@work
        }
        session.matches = fresh
        session.index = session.index.coerceAtMost(fresh.lastIndex)
        notice("Search results updated")
        revealInk()
    }
}

private fun MainActivity.highlight(session: InkSession, match: InkMatch, shown: Resolved) {
    if (sessions[this] !== session) return
    // One soft band per line of the selection: never a claim about individual words.
    val lines = HandwritingLines.split(shown.strokes, maxLines = 64, maxStrokes = 20_000).ifEmpty { listOf(shown.strokes) }
    val boxes = lines.map { it.extent() }
    val union = RectF().apply { boxes.forEach(::union) }
    var tries = 0
    val reveal = object : Runnable { override fun run() {
        if (sessions[this@highlight] !== session || doc.id != session.doc) return
        // Wait for the page to be laid out so the visible area is real.
        if ((sheet.width == 0 || !sheet.isLaidOut) && tries++ < 20) { sheet.postDelayed(this, 16); return }
        // A paper's sheet height is known only once it has opened, so measure here.
        val height = pageHeight
        val rects = boxes.map { b -> Rect(b.left / PAGE_WIDTH, b.top / height, b.right / PAGE_WIDTH, b.bottom / height) }
        val visible = sheet.visibleBox()
        if (!visible.contains(union)) {
            // Keep the current zoom when the ink fits; zoom out only as far as it takes.
            val w = maxOf(visible.width() * .88f, union.width() * 1.2f)
            val h = maxOf(visible.height() * .88f, union.height() * 1.2f)
            sheet.focus(RectF(union.centerX() - w / 2, union.centerY() - h / 2, union.centerX() + w / 2, union.centerY() + h / 2))
        }
        session.flash = rects
        sheet.flash = rects
        sheet.postDelayed({ if (sheet.flash === rects) sheet.flash = emptyList() }, 2400)
    } }
    if (doc.pdfHash != null && !paperReady) sheet.afterPaper = { reveal.run() } else sheet.post(reveal)
    val (title, detail) = describe(session, match, shown)
    showNavigator(session, title, detail)
}

private fun describe(session: InkSession, match: InkMatch, shown: Resolved): Pair<String, String> {
    val title = "${session.index + 1} of ${session.matches.size} · p. ${shown.page + 1}"
    val quote = "“${match.text.replace('\n', ' ').take(48)}”"
    val detail = when (match.target.source) {
        InkSource.REVIEWED_GROUP ->
            if (shown.partial) "$quote · reviewed · some of its ink was erased" else "$quote · reviewed selection"
        InkSource.REVIEWED_ANCHOR -> "$quote · reviewed · first stroke shown"
        InkSource.RECOGNIZED -> "$quote · read automatically · not checked"
    }
    return title to detail
}

private fun MainActivity.showNavigator(session: InkSession, title: String, detail: String) {
    val view = session.view ?: buildNavigator(session).also { session.view = it }
    session.text?.text = title
    session.detail?.text = detail
    if (view.parent !== panel) {
        (view.parent as? ViewGroup)?.removeView(view)
        panel.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = belowTopBar() })
    }
}

private fun MainActivity.buildNavigator(session: InkSession): View {
    val bar = row().apply {
        background = round(colors.surface, 22, colors.rule)
        elevation = dp(4).toFloat()
        setPadding(dp(4), 0, dp(4), 0)
        accessibilityPaneTitle = "Search matches"
    }
    val many = session.matches.size > 1
    if (many) bar.mount(icon(Icon.PREV) { stepInk(-1) }.apply { contentDescription = "Previous match"; tooltipText = contentDescription })
    // Read aloud whenever the match changes, including when ink went away.
    val words = column().apply {
        setPadding(dp(8), dp(4), dp(8), dp(4))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    session.text = label("", 14, colors.ink).apply { trimLine() }
    session.detail = label("", 12, colors.soft).apply { trimLine(); maxWidth = dp(300) }
    words.mount(session.text!!)
    words.mount(session.detail!!)
    bar.mount(words, LinearLayout.LayoutParams.WRAP_CONTENT)
    if (many) bar.mount(icon(Icon.NEXT) { stepInk(1) }.apply { contentDescription = "Next match"; tooltipText = contentDescription })
    bar.mount(button("Results") { backToResults() }.apply {
        contentDescription = "Back to search results for ${session.query}"
    })
    bar.mount(icon(Icon.CLOSE) { endInkSession() }.apply { contentDescription = "Close search matches"; tooltipText = contentDescription })
    // Leave quietly when another document replaces this one without rebuilding the page.
    val watch = object : Runnable {
        override fun run() {
            if (sessions[this@buildNavigator] !== session) return
            if (doc.id != session.doc || !bar.isAttachedToWindow) { endInkSession(); return }
            bar.postDelayed(this, 1000)
        }
    }
    bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { v.postDelayed(watch, 1000) }
        override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(watch) }
    })
    return bar
}
