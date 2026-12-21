package studio.folio.tablet

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import folio.*
import androidx.core.widget.doAfterTextChanged
import folio.research.*

/**
 * Research, as three things on one page: the question, what one's own papers and notes say about it, and the note that is
 * being made of it. It runs on this tablet and sends nothing. What is found is a candidate; only what is kept is written down.
 */
internal fun MainActivity.research(question: String = ""): Unit = saved {
    endInkSession(); if (focusMode) toggleFocus(); if (question.isNotBlank()) rooms.inquiry.begin(question)
    if (rooms.at == Room.RESEARCH) (rooms.stage(Room.RESEARCH) as? Place)?.arrive() else rooms.go(Room.RESEARCH)
}

/** What has been asked and what is kept so far. It stays while one writes, and while the screen is built anew. */
internal class Inquest {
    var everywhere: Boolean? = null; var asked = ""; var answer: Inquiry? = null; var differs: List<Contrast> = emptyList(); var due = false; /** What stands in the field, asked or not. */ var draft = ""; /** Where the caret was when the screen was taken down, or -1. */ var caret = -1; private var typed = 0L; fun type(t: String) { if (t != draft) { draft = t; typed = android.os.SystemClock.uptimeMillis() } }
    /** Someone is in the middle of a question. */
    fun typing(r: Room) = r == Room.RESEARCH && android.os.SystemClock.uptimeMillis() - typed < 1500; /** Written down last, and what it was before. */ var made: Made? = null; var open: String? = null
    /** The passages, each with what its reader makes of it. */
    val kept = LinkedHashMap<String, Pair<Found, String>>()
    class Made(val now: Doc, val was: Doc, val papers: List<Pair<Doc, Doc>>)
    fun begin(q: String) { draft = q; if (q != asked || answer == null) { asked = q; answer = null; differs = emptyList(); due = true } }
}

/** Research beside Write: the question, the exact passages one's own papers and notes hold on it, and the note that is being made of them. */
internal class ResearchRoom(private val app: MainActivity, private val s: Inquest) : Stage(app), Place {
    private val look: () -> Unit
    init { accessibilityPaneTitle = "Research"; setBackgroundColor(app.colors.paper); look = app.researchView(this, s) }
    override fun arrive() = look()
    /** The screen is about to be made anew. */
    fun leave() { findViewWithTag<EditText>("question")?.let { if (it.hasFocus()) s.caret = it.selectionEnd } }
}

/** What this note itself asks: its questions, then its headings, then what it is called. Nothing is invented. */
private fun openings(d: Doc): List<String> {
    val lines = (d.text.lineSequence() + d.strokes.asSequence().map { it.transcript }.filter { it.isNotBlank() }.distinct()).map { readable(it.trim()) }.filter { it.length in 8..140 }.toList()
    val asked = lines.flatMap { l -> Regex("[^.!?]*\\?").findAll(l).map { it.value.trim() } }.filter { it.length >= 8 }; val heads = d.text.lineSequence().filter { it.startsWith("#") }.map { readable(it).trim() }.filter { it.length >= 4 }
    return (asked + heads + listOfNotNull(d.title.takeIf { it.isNotBlank() && it != "Untitled" && it != "Quick note" })).distinctBy { it.lowercase() }.take(4)
}

/** Builds it into [stage] and returns what is to be done whenever one comes back to it. */
private fun MainActivity.researchView(stage: FrameLayout, s: Inquest): () -> Unit {
    var here = doc; val unit = resources.displayMetrics.density; val config = resources.configuration; val across = panelWidth() / unit; val wide = across >= 770 && config.fontScale < 1.5f; val phone = across < 550; val edge = dp(if (phone) 23 else if (wide) maxOf(38f, (across - 1030) / 2 + 30).toInt() else 38)
    val desk = object { fun dismiss() { rooms.go(Room.WRITE) }; val isShowing get() = stage.isAttachedToWindow }
    fun line() = View(this).apply { setBackgroundColor(colors.rule) }
    var turn = 0; val boxes = HashMap<String, EditText>(); val kept = s.kept; var writing = false
    fun everywhere() = s.everywhere ?: (here.project == "Inbox")

    // ---- Question
    val page = column().apply { setPadding(edge, dp(if (phone) 130 else 112), dp(if (wide) 34 else if (phone) 23 else 38), dp(Space.XXL)) }
    val ask = EditText(this).apply {
        hint = "What do you want to find out?"; setText(s.draft); setTextColor(colors.ink); setHintTextColor(colors.soft); textSize = if (phone) 31f else if (wide) 40f else 34f; typeface = Typeface.SERIF; background = null; includeFontPadding = false
        letterSpacing = Scale.tracking(Scale.DISPLAY); setPadding(0, dp(Space.XS), 0, dp(Space.S)); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; imeOptions = EditorInfo.IME_ACTION_SEARCH
        maxLines = 3; setHorizontallyScrolling(false); contentDescription = "Your question"
    }
    ask.doAfterTextChanged { s.type(it.toString()) }; ask.tag = "question"
    if (s.caret >= 0) { val c = s.caret; s.caret = -1; ask.post { ask.requestFocus(); ask.setSelection(c.coerceAtMost(ask.length())); androidx.core.view.WindowCompat.getInsetsController(window, ask).show(androidx.core.view.WindowInsetsCompat.Type.ime()) } }
    page.mount(ask, FILL)
    val scope = row().apply { setPadding(0, 0, 0, dp(Space.S)) }; page.mount(scope, FILL); page.mount(line(), FILL, 1)
    var scopeOf: String? = null; var scopeWay: Slots? = null
    val found = column().apply { setPadding(0, dp(Space.L), 0, dp(Space.XXL)) }; page.mount(found, FILL)
    val main = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; addView(page) }
    stage.addView(main, FrameLayout.LayoutParams(FILL, FILL).apply { if (wide) marginEnd = dp(362) })
    // With room the note lies beside the passages as the panel Ask has too. Without, it follows under them.
    val note = if (wide) SidePane(this).also { side -> stage.addView(side); side.places(true, 0); side.show(true, true) }.content else column().apply { setPadding(0, dp(Space.XL), 0, dp(Space.XXL)) }.also { page.mount(line(), FILL, 1); page.mount(it, FILL) }

    lateinit var drawNote: () -> Unit; lateinit var drawFound: () -> Unit
    fun look() {
        val q = ask.text.toString().trim(); s.asked = q; s.due = false; if (q.isEmpty()) { s.answer = null; drawFound(); return }
        here = doc; val private = here.localOnly; val mine = ++turn; val only = if (everywhere()) null else here.project
        work({ inquire(q, store.list(), private, only).let { it to contrasts(it.found) } }) { (a, c) -> if (mine != turn || !desk.isShowing) return@work; s.answer = a; s.differs = c; drawFound(); found.announceForAccessibility("${a.found.size} findings") }
    }
    fun marked(q: String, words: List<String>) = SpannableString("“$q”").apply { for (m in Regex("[\\p{L}\\p{M}\\d]+").findAll(this)) if (words.any { w -> sameRoot(m.value, w) }) setSpan(StyleSpan(Typeface.BOLD), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    fun LinearLayout.words(t: CharSequence, size: Int, shade: Int = colors.ink, serif: Boolean = false, above: Int = 0) = label("", size, shade, serif).also { it.text = t; it.setPadding(0, dp(above), 0, 0); mount(it, FILL) }

    // ---- Evidence
    drawFound = {
        here = doc; found.removeAllViews(); val a = s.answer; val differs = s.differs
        // Made once for a project, so that its lens goes from one to the other and does not begin anew.
        if (scopeOf != here.project) { scopeOf = here.project; scope.removeAllViews(); val (box, s1) = well(listOf(here.project.take(26), "Everything here"), "Where to look", { if (everywhere()) 1 else 0 }) { n -> if (everywhere() != (n == 1)) { s.everywhere = n == 1; look(); drawFound() } }; scopeWay = s1; scope.mount(box, minOf(dp(340), (resources.displayMetrics.widthPixels - 2 * edge).coerceAtLeast(dp(220)))) }
        scopeWay?.aim(if (everywhere()) 1 else 0)
        if (a == null) {
            found.words("Ask in your own words. Folio looks through your papers and notes on this tablet and shows the exact passages. No AI takes part and nothing is sent.", Scale.BODY, colors.soft)
            fun heading(t: String) { found.words(t, Scale.CAPTION, colors.soft, above = Space.XL).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); isAccessibilityHeading = true } }
            fun way(sign: Sign?, name: CharSequence, serif: Boolean, go: () -> Unit) { val r = row().apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52); isFocusable = true; buttonRole(); gives(.985f); contentDescription = name; clickable { go() } }; if (sign != null) r.addView(android.widget.ImageView(this).apply { setImageDrawable(SignDrawable(sign, colors.soft, dp(20))) }, LinearLayout.LayoutParams(dp(34), dp(20)).apply { marginEnd = dp(6) }); r.mount(label("", if (serif) Scale.ROW else Scale.CONTROL, colors.ink, serif).also { it.text = name; it.maxLines = 2; it.ellipsize = android.text.TextUtils.TruncateAt.END }, 0, WRAP, 1f); found.mount(r, FILL); found.mount(line(), FILL, 1) }
            val open = openings(here); if (open.isNotEmpty()) { heading(if (here.text.contains('?')) "Left open in “${here.title.take(40)}”" else "From “${here.title.take(40)}”"); for (q in open) way(null, q, true) { ask.setText(q); look() } }
            heading("Where you stand"); way(Sign.QUOTE, "Sources and evidence of this note", false) { evidence() }; way(Sign.CARDS, "Review queue", false) { reviewQueuePanel() }; way(Sign.COMPARE, "Check a draft against its sources", false) { if (here.kind == Kind.DRAFT && here.text.isNotBlank()) sourceReview() else notice("Open a draft that cites something first.") }; if (here.kind == Kind.PDF) way(Sign.CLOCK, "Versions of this paper", false) { paperVersions() }
        } else {
            found.words(listOfNotNull("${a.found.size} ${if (a.found.size == 1) "passage" else "passages"} from ${a.looked} papers and notes", if (a.unread > 0) "${a.unread} ${if (a.unread == 1) "paper has" else "papers have"} no text to search" else null, if (a.generated > 0) "${a.generated} made by AI left out" else null).joinToString("  ·  "), Scale.CAPTION, colors.soft)
            if (a.found.isEmpty()) { found.words(if (a.words.isEmpty()) "Use a word that would stand in a paper." else "Nothing here speaks to this.", Scale.TITLE, serif = true, above = Space.L); found.words(if (everywhere()) "Try other words, or bring in a paper about it." else "Try other words, or look in everything.", Scale.BODY, colors.soft, above = Space.S) }
            if (differs.isNotEmpty()) { found.words("Where sources differ", Scale.ROW, serif = true, above = Space.XL).isAccessibilityHeading = true
                for (c in differs.take(4)) { found.words(c.tension.title, Scale.CONTROL, if (c.tension == Tension.CONFLICT) colors.danger else colors.ink, above = Space.M).typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); found.words("${c.a.place} and ${c.b.place}. ${c.why}", Scale.SMALL, colors.soft, above = 2) } }
            a.found.forEachIndexed { i, f ->
                val item = column().apply { setPadding(0, dp(Space.L), 0, dp(Space.XS)) }
                item.words(marked(f.quote.replace('\n', ' '), a.words), Scale.ROW, serif = true).setLineSpacing(dp(4).toFloat(), 1f)
                item.words(f.place + "  ·  " + f.standpoint.title, Scale.SMALL, colors.soft, above = Space.S)
                if (f.also.isNotEmpty()) item.words("The same words also stand in ${f.also.map { it.place }.distinct().take(3).joinToString(" and ")}. That is one finding, not two.", Scale.CAPTION, colors.soft, above = 2)
                f.cautions.takeIf { it.isNotEmpty() }?.let { item.words(it.joinToString(". ") + ".", Scale.CAPTION, if (f.doc.kind == Kind.PDF) colors.warn else colors.soft, above = 2) }
                val acts = row(); val has = f.key in kept
                acts.mount(button(if (has) "Kept" else "Keep", false) { if (f.key in kept) kept.remove(f.key) else kept[f.key] = f to ""; s.made = null; drawFound(); drawNote() }.apply { setPadding(0, 0, dp(Space.XL), 0); contentDescription = "${if (has) "Do not keep" else "Keep"} passage ${i + 1} from ${f.place}"; if (has) setTextColor(colors.soft) })
                acts.mount(button("Open") { desk.dismiss(); work({ store.get(f.doc.id)?.takeUnless { it.deleted } }) { now -> if (now == null) notice("That note is no longer here.") else { open(now, f.page ?: 0); if (now.kind == Kind.PDF) flashMatch(f.quote.take(60)) } } }.apply { setPadding(0, 0, dp(Space.L), 0); contentDescription = "Open ${f.place}" })
                item.mount(acts, FILL); found.mount(item, FILL); if (i < a.found.lastIndex) found.mount(line(), FILL, 1)
            }
        }
    }

    // ---- Editable knowledge
    fun commit(into: Doc?) {
        if (writing) return; writing = true // A second tap is not a second note.
        // As things are now, not as they were when the passages were found: the note may have been made private since, or no longer be.
        flush(); val open = doc; val q = s.asked.ifBlank { "Research" }; val chosen = kept.values.toList()
        work({
            val ready = chosen.map { (f, mine) -> val now = requireNotNull(store.get(f.doc.id)) { "gone" }
                // The passage has to stand where it was found.
                check(!now.deleted && (if (f.printed) now.pdfHash == f.doc.pdfHash else now.copy(excerpts = f.doc.excerpts, localOnly = f.doc.localOnly) == f.doc)) { "${f.place} changed since. Look again." }
                Chosen(f.copy(doc = now), mine, if (f.printed) runCatching { store.blob(now.pdfHash!!).openPaper().use { p -> p.openPage(f.page ?: 0).use { it.regionOf(f.quote) } } }.getOrDefault(emptyList()) else emptyList()) }
            val secret = ready.filter { it.found.doc.localOnly }; val base = into?.let { requireNotNull(store.get(it.id)) { "gone" } }
            // What has private words in it, or comes out of a private note, is private itself. It never goes into something that syncs.
            if (base != null) check(secret.isEmpty() && !open.localOnly || base.localOnly && into.localOnly) { "“${secret.firstOrNull()?.found?.doc?.title ?: open.title}” stays on this tablet, and “${base.title}” syncs. Make a note of its own instead." }
            val project = base?.project ?: open.project; val private = open.localOnly || secret.isNotEmpty(); val (papers, text) = compose(q, ready, project, private)
            if (base == null) { val fresh = inquiryNote(q, text, project, private); val saved = store.save(papers, listOf(fresh)).map { it.doc }; Inquest.Made(saved.last(), saved.last().copy(deleted = true), papers.mapIndexed { i, (_, was) -> was to saved[i] }) }
            else { val next = base.copy(text = base.text.trimEnd() + "\n\n$text\n"); val saved = store.save(papers + (next to base)).map { it.doc }; Inquest.Made(saved.last(), base, papers.mapIndexed { i, (_, was) -> was to saved[i] }) }
        }, { writing = false; notice((it as? IllegalStateException)?.message?.takeIf { m -> m.length < 170 } ?: "Could not save this. Nothing was changed.") }) { m ->
            // The screen may be built anew for the changed draft. What was done is remembered beside it and not in it.
            writing = false; s.made = m; kept.clear(); boxes.clear(); if (into != null && doc.id == m.now.id) refresh(); (rooms.stage(Room.RESEARCH) as? Place)?.arrive()
        }
    }
    fun takeBack(m: Inquest.Made) { work({ store.save(m.papers + (m.was to m.now)) }, { notice("This was changed since. Earlier versions are in its history.") }) { s.made = null; if (doc.id == m.now.id) refresh(); (rooms.stage(Room.RESEARCH) as? Place)?.arrive(); notice("Taken back") } }
    drawNote = {
        here = doc; note.removeAllViews(); val m = s.made
        if (m != null) {
            note.words("Written down", Scale.TITLE, serif = true); note.words("“${m.now.title}” in ${m.now.project}. Every quotation links to its place.", Scale.BODY, colors.soft, above = Space.S)
            note.mount(View(this), 1, dp(Space.L)); note.mount(primary("Open it") { desk.dismiss(); work({ store.get(m.now.id) }) { it?.let { d -> open(d) } } }, FILL); note.mount(button("Undo") { takeBack(m) }, FILL)
        } else if (kept.isEmpty()) {
            note.words("Your note", Scale.TITLE, serif = true); note.words("Keep the passages that matter. Say what you make of each, and Folio writes them down with their sources.", Scale.BODY, colors.soft, above = Space.S)
        } else {
            note.words("Your note", Scale.TITLE, serif = true); note.words("${kept.size} kept", Scale.CAPTION, colors.soft, above = 2)
            for ((key, pair) in kept.toMap()) { val (f, mine) = pair
                val box = boxes.getOrPut(key) { field("What you make of it, in your words", mine, true).apply { background = round(colors.inset, 14); setPadding(dp(14), dp(10), dp(14), dp(10)); doAfterTextChanged { t -> kept[key]?.let { (g, _) -> kept[key] = g to t.toString() } } } }
                note.mount(View(this), 1, dp(Space.L)); (box.parent as? android.view.ViewGroup)?.removeView(box); note.mount(box, FILL)
                note.words("“${f.quote.replace('\n', ' ')}”", Scale.SMALL, colors.ink, true, above = Space.S).apply { maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END }
                val foot = row(); foot.mount(label(f.place, Scale.CAPTION, colors.soft).apply { trimLine() }, 0, WRAP, 1f); foot.mount(button("Remove") { kept.remove(key); boxes.remove(key); drawFound(); drawNote() }.apply { textSize = Scale.CAPTION.toFloat(); setTextColor(colors.soft); contentDescription = "Remove passage from ${f.place}" }); note.mount(foot, FILL) }
            note.mount(View(this), 1, dp(Space.L)); note.mount(primary("Make a note") { commit(null) }, FILL)
            if (here.kind == Kind.DRAFT) note.mount(button("Add to “${here.title.take(32)}”") { commit(doc) }, FILL)
        }
    }
    ask.setOnEditorActionListener { _, _, _ -> (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(ask.windowToken, 0); look(); true }
    drawFound(); drawNote()
    return { if (here.id != doc.id && s.made?.now?.id != doc.id) s.made = null; here = doc; if (ask.text.toString() != s.draft) ask.setText(s.draft); if (s.due) look() else { drawFound(); drawNote() } }
}
