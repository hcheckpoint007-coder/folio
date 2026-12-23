package studio.folio.tablet

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import folio.*
import folio.Point
import folio.assistant.Studio
import folio.assistant.unaddressed
import folio.ink.HandwritingLines
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/*
 * The AI studio: things to do with a note, a paper or the whole library, each shown in full before it is sent.
 * Every feature goes through AiJob below, so the same rules hold for all: nothing leaves before Send, private notes are
 * never included, and a note that changed meanwhile stops the request. Answers are turned into cards, maps, marks and
 * links by folio.assistant.Studio, which is tested without a device.
 */

internal const val CARDS = "flashcards"

/** Something to ask. `sources` are the notes it was made from; all must still be the same, and not private, when it is sent. */
internal class AiJob(val title: String, val question: String, val text: String?, val sources: List<Doc>,
                     val picture: (() -> Bitmap)? = null, val web: Boolean = false, val hint: String = "", val questions: List<Pair<String, String>> = emptyList(),
                     val show: (MainActivity.(LinearLayout, String) -> Unit)? = null) {
    /** Closes the window this is asked in, for an answer that leads somewhere else. */
    var close: () -> Unit = {}
}

/** What this note says, as text: typed, printed in the paper, and handwriting a person has transcribed. */
internal fun Doc.aiText(): String = (listOf(text) + pageText.mapIndexed { i, t -> if (t.isBlank()) "" else "Page ${i + 1}\n$t" } +
    strokes.filter { it.transcript.isNotBlank() }.sortedWith(compareBy(Stroke::page, Stroke::order)).map { it.transcript }.distinct().joinToString("\n"))
    .filter { it.isNotBlank() }.joinToString("\n\n").let(::unaddressed)

/** A model's answer set by Folio: headings, tables, formulas and figures, and nothing it wrote as code for them. */
internal fun MainActivity.typeset(box: LinearLayout, text: String, by: AiChoice) {
    val a = folio.answer.Answer("shown-here", "", doc = "", route = by.label).reading(text, true); val v = AnswerView(this, object : AnswerView.On { override fun source(alias: String) {}; override fun touched(id: String) {}; override fun tools(id: String): View? = null
    override fun decide(id: String, take: Boolean) {} })
    box.removeAllViews(); for (s in a.sections) for (b in s.now.blocks) { box.mount(View(this), 1, dp(Space.S)); box.mount(v.block(b, a), FILL) }
}

private const val AI_ROOM = 34_000

private fun MainActivity.shareable(d: Doc) = !d.localOnly && !d.deleted && !store.isProtected(d.project)

@SuppressLint("SetTextI18n")
internal fun MainActivity.aiStudio() {
    flush()
    val box = column()
    lateinit var popup: android.app.AlertDialog
    val rows = ArrayList<View>(); var group = -1
    fun flush() { if (rows.isNotEmpty()) box.mount(ruled(rows.toList()), FILL); rows.clear() }
    fun head(name: String) { flush(); group++; box.mount(label(name, Scale.CAPTION, colors.soft).apply { setPadding(dp(Space.XS), dp(if (group == 0) 2 else Space.L), 0, dp(Space.S)); isAccessibilityHeading = true }, FILL); box.mount(View(this).apply { setBackgroundColor(colors.rule) }, FILL, 1) }
    fun go(title: String, about: String, action: () -> Unit) { rows += featureCard(title, about, studioSigns[title] ?: Sign.SPARK) { popup.dismiss(); action() } }
    val ink = !textMode && doc.strokes.any { it.page == page }
    // One short example beside Ask Folio, until it is skipped; after that Learn Folio stays in Settings and under How does this work?
    if (this !is PracticeActivity && !prefs.getBoolean("learn.skipped", false)) {
        box.mount(row().apply {
            mount(button("Try a 30-second example") { popup.dismiss(); PracticeActivity.open(this@aiStudio, 1) }, 0, WRAP, 1f)
            mount(button("Skip") { prefs.edit { putBoolean("learn.skipped", true) }; popup.dismiss(); aiStudio() })
        }, FILL)
    }
    head("This ${if (doc.kind == Kind.PDF) "paper" else "note"}")
    go("Ask Folio", "What would you like to understand? Ask about the page, the whole note, or what you circle") { askAbout() }
    if (ink) go("Check my work on the page", "Marks the handwritten lines that need another look") { checkOnPage() }
    if (ink) go("Turn handwriting into text", "Reads this page and saves it as a draft you can edit") { handwritingToText() }
    if (doc.kind != Kind.PDF) go("Tidy up", "A clean version with headings and lists, as a new draft") { tidy() }
    go("Title and tags", "Suggests a name and a few tags; you choose") { nameIt() }
    go("Teach me this page", "Read, hide, recall and see it again, from this page's own sentences. Works offline") { teachMe() }
    go("Organize this notebook", "An index of every page under its headings; duplicates flagged, nothing deleted") { organizeNotebook() }
    go("Make this look professional", "A clean copy beside the original, keeping every word") { makeProfessional() }
    go("Turn into a presentation", "One editable slide per heading, to present or keep") { makePresentation() }
    go("Catch me up", "Where you stopped, what changed since you last reviewed this note, and the next step") { catchUp() }
    go("Make checklist", "Rows of what is to be done, who and when only where the page says. Kept once, Undo takes it back") { makeChecklist(doc.studyText(), doc) }
    if (Studio.claims(doc.text).isNotEmpty()) go("Check my sources", "Does each quoted passage support the sentence that cites it?") { checkCitations() }
    if (split != null) go("What did I miss?", "Compares your notes with the paper open beside them") { whatDidIMiss() }
    head("Learn")
    go("Flashcards", "Cards made here from your words, to change and keep. Folio brings each back just before you would forget it") { flashcardsFrom(doc.studyText(), doc) }
    go("Test me", "Questions from your words with hints, marked here as you go") { testMe(doc.studyText(), doc) }
    go("Teach it back", "You explain, the AI plays a curious student and finds the gaps") { teachBack() }
    go("Listen as a conversation", "Two voices talk the material through. The tablet reads it aloud") { makeTalk() }
    go("Prepare for the exam", "A timed plan from your chapters and the minutes you have, with breaks and recall. Works offline") { examPlan() }
    go("Review due cards", "The cards from all your decks that are due today. Works offline") { reviewDue() }
    head("Research")
    go("Find in my notes", "Finds the exact passage you remember, amounts and dates included, and opens it. Works without AI, and nothing is sent") { findDetail() }
    go("Research this", "Answers from your own library, with links to the pages") { askLibrary(false) }
    go("Connect to previous notes", "Other notes that share uncommon words with this one, both excerpts shown, linked both ways if you choose") { connectNotes() }
    go("Find contradictions", "Where notes and papers in this project disagree") { askLibrary(true) }
    go("Compare papers", "A table of question, method, results and limits") { comparePapers() }
    go("Search the web", "An answer with links. Charged to your account") { searchWeb() }
    head("Create")
    go("Explain with an animation", "A constant rate played out, or a curve with dials, from Folio's own catalog. Works offline") {
        val text = doc.studyText(); val rate = Regex("(\\d+(?:\\.\\d+)?)\\s+\\w+\\s+(?:per|a|each)\\s+minute", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        val curve = text.lines().firstOrNull { l -> runCatching { folio.compute.Algebra.read(l.trim()) }.getOrNull() is folio.compute.Written.Curve }
        choices("Explain with an animation", listOfNotNull("A constant rate" + (rate?.let { " ($it a minute)" } ?: "") to { animateRate(rate ?: 3.0, 6.0) },
            "A curve with dials" + (curve?.let { " ($it)" } ?: "") to { workLocally(folio.answer.Act.GRAPH, listOf(curve?.trim() ?: "y = x² + 2x + 1"), doc.takeIf { curve != null }) },
            "A tank emptying at a constant rate" to { animateTank() }))
    }
    go("Mind map", "A map of the headings and bookmarks you can move, zoom and open from, with an outline beside it. Works offline") { mindMapOffline() }
    go("Mind map with AI", "Draws the ideas as a map you can move and write on") { makeMap() }
    go("Unfinished work", "Long work you paused, or that was interrupted. It waits for you; nothing restarts by itself") { unfinishedWork() }
    go("Change these cards", "Make saved cards shorter or change one answer, by asking once. Works offline") { changeCards() }
    go("Correct a number", "Fix a misread or changed number and review everything Folio made from it, before anything changes") { correctNumber() }
    if (useBook.kept() != null) go("Take back the last correction", "The number and every change kept with it, as one step. Writing made since stays") { undoCorrection() }
    go("Work out the total", "“15 copies at ₹8 each” becomes a total that follows a corrected number") { workOutTotal() }
    go("Voice note", "Speak, and the tablet writes it down without sending the sound anywhere") { voiceNote() }
    head("Help")
    go("How does this work?", "What each feature does, when to use it and what it can cost, with a lesson to try it") { if (this is PracticeActivity) coach?.list() else helpSearch() }
    head("Connection")
    go("AI account", "Sign in, choose a model, see usage") { directAI.show() }
    flush()
    popup = dialog("Ask Folio", android.widget.ScrollView(this).apply { addView(box) })
}
private val studioSigns = mapOf("Ask Folio" to Sign.SPARK, "Check my work on the page" to Sign.CHECK, "Turn handwriting into text" to Sign.TEXT, "Tidy up" to Sign.LINES, "Title and tags" to Sign.TAG, "Check my citations" to Sign.QUOTE, "What did I miss?" to Sign.MISSED,
    "Flashcards" to Sign.CARDS, "Test me" to Sign.QUIZ, "Check my sources" to Sign.CHECK, "Find in my notes" to Sign.FIND, "Research this" to Sign.QUOTE, "How does this work?" to Sign.TEACH, "Teach it back" to Sign.TEACH, "Listen as a conversation" to Sign.LISTEN, "Review due cards" to Sign.CLOCK, "Ask all my notes" to Sign.LIBRARY, "Find contradictions" to Sign.CLASH,
    "Compare papers" to Sign.COMPARE, "Search the web" to Sign.GLOBE, "Mind map" to Sign.MAP, "Voice note" to Sign.MIC, "AI account" to Sign.PERSON)

// ---- One way to ask

/** The text or, when nothing is typed, the handwriting on this page. Null, with a word about it, when there is nothing to send. */
private class Material(val text: String?, val picture: (() -> Bitmap)?, val hint: String)
private fun MainActivity.material(): Material? {
    val source = doc
    if (!shareable(source)) { notice("This note stays on this tablet."); return null }
    val all = source.aiText()
    val here = source.strokes.filter { it.page == page && it.transcript.isBlank() }
    val picture = if (here.isEmpty()) null else ({ inkPayload(here, source.pdfHash?.let(store::blob)) })
    if (all.isBlank() && picture == null) { notice("Write something first."); return null }
    return Material(all.take(AI_ROOM).ifBlank { null }, picture, listOfNotNull(
        "Only the first part fits in one request.".takeIf { all.length > AI_ROOM }, "Handwriting on other pages is included only where you have transcribed it.".takeIf { picture != null && source.pages > 1 }).joinToString(" "))
}
private fun MainActivity.about(title: String, question: String, show: (MainActivity.(LinearLayout, String) -> Unit)? = null) {
    val m = material() ?: return
    runAi(AiJob(title, question, m.text, listOf(doc), m.picture, hint = m.hint, show = show))
}

/** Saves a generated text as a draft beside its source, clearly named as generated. */
internal fun MainActivity.keepDraft(title: String, text: String, from: Doc, tags: List<String> = emptyList(), /** Every note the answer was made from. */ used: List<Doc> = listOf(from), done: (Doc) -> Unit = {}) {
    val safe = folio.assistant.inert(text).replace("<", "＜")
    val saved = Doc(title = title.take(120), kind = Kind.DRAFT, project = from.project, tags = tags,
        text = "> AI · Generated from “${from.title.replace("[", "(").replace("]", ")")}”. Check it before you rely on it.\n\n$safe\n")
    // The note as it is now, not as it was when the question was asked: it may have become private meanwhile.
    work({ check((used + from).all { d -> shareable(d) && store.get(d.id)?.let(::shareable) == true }); store.save(saved) }, { notice("This note stays on this tablet.") }) { notice("Saved as a new draft: ${saved.title}"); done(saved) }
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.runAi(job: AiJob) {
    val box = column()
    val need = label("", 14, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val target = button("") {}.apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
    val question = field("Question", job.question, true)
    val what = label("", 13, colors.soft)
    val sent = label(job.text.orEmpty(), 13, colors.soft).apply { setTextIsSelectable(true); visibility = View.GONE }
    val send = primary("Send") {}; val stop = button("Stop") {}; val connect = primary("Connect an account") {}
    val answer = label("", 16).apply { setTextIsSelectable(true); visibility = View.GONE }
    val result = column(); val after = row()
    val see = button("See what is sent") { sent.visibility = if (sent.visibility == View.GONE) View.VISIBLE else View.GONE }
    // Other things worth asking about the same words. The question can still be changed.
    val ready = row().apply { for ((name, words) in job.questions) mount(button(name) { question.setText(words) }.apply { setPadding(0, 0, dp(18), 0); textSize = 14f }) }
    val others = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(ready) }
    val allow = button("Allow unknown cost") {}.apply { visibility = View.GONE }
    // Also for an answer that was stopped or broke off: what had arrived can be just as wrong.
    var answeredBy = "unknown"; val report = button("Report this answer") { reportAnswer(answer.text.toString(), answeredBy) }
    for (v in listOf(target, others, question, what, see, sent, need, allow, connect, send, stop, result, answer, after, report)) box.mount(v, FILL)
    val popup = dialog(job.title, box); job.close = { popup.dismiss() }
    val speaker = Speaker(this)
    var options = directAI.choices(); var choice = options.firstOrNull(); var token = 0; var active = false; var complete = false
    var heads: Map<String, String?>? = null; var trouble: String? = null
    fun open() = popup.isShowing && !isDestroyed
    fun cost(c: AiChoice) = directAI.cost(c, question.text.toString(), job.text, job.picture != null && c.vision, job.web)
    fun unpriced(c: AiChoice) = cost(c).let { it.most == null && !it.plan } && !purse.allows(c.provider.label)
    fun usable(c: AiChoice) = (job.text != null || job.picture == null || c.vision) && (!job.web || c.provider == AiProvider.ROUTER)
    fun unchanged() = heads?.all { (id, head) -> head != null && store.headId(id) == head && store.get(id)?.let(::shareable) == true } == true
    fun update() {
        val c = choice
        connect.visibility = if (c == null) View.VISIBLE else View.GONE
        for (v in listOf(target, question, what)) v.visibility = if (c == null) View.GONE else View.VISIBLE
        others.visibility = if (c == null || active || job.questions.isEmpty()) View.GONE else View.VISIBLE
        see.visibility = if (!job.text.isNullOrEmpty()) View.VISIBLE else View.GONE
        target.text = "To ${c?.label}"
        val picture = job.picture != null && c?.vision == true
        what.text = listOf("Send shares ${listOfNotNull("${job.text?.length ?: 0} characters of text".takeIf { job.text != null }, "a picture of the handwriting on this page".takeIf { picture }, "this question").joinToString(", ")} with ${c?.provider?.company}.",
            if (job.sources.size > 1) "It comes from ${job.sources.size} notes and papers." else "", job.hint, if (job.web) "Web search is charged to your OpenRouter account, also with a free model." else "", c?.let { "Cost: ${cost(it).words}." } ?: "").filter { it.isNotEmpty() }.joinToString(" ")
        val block = when { c == null -> if (job.web) "Connect an account that can search." else "Sign in once and the answer appears here. There is no key to type."
            !usable(c) -> if (job.web) "Web search needs the OpenRouter account." else "This model reads text only. Choose one that reads images."
            heads == null && trouble == null -> "Checking…"
            unpriced(c) -> "${c.provider.label} does not say beforehand what a request costs."; else -> null }
        allow.visibility = if (c != null && !active && heads != null && trouble == null && unpriced(c)) View.VISIBLE else View.GONE
        send.visibility = if (c != null && !active && block == null && trouble == null) View.VISIBLE else View.GONE
        stop.visibility = if (active) View.VISIBLE else View.GONE
        after.visibility = if (complete && !active) View.VISIBLE else View.GONE
        report.visibility = if (Reports.address != null && !active && answer.text.isNotBlank()) View.VISIBLE else View.GONE
        for (v in listOf(target, question)) v.isEnabled = !active
        if (!active) { need.text = trouble ?: block ?: if (complete) need.text else ""; need.visibility = if (need.text.isEmpty()) View.GONE else View.VISIBLE }
    }
    fun reload() { options = directAI.choices(); choice = options.firstOrNull { it.provider == choice?.provider && it.model == choice?.model } ?: options.firstOrNull(::usable) ?: options.firstOrNull(); update() }
    target.setOnClickListener { choices("Send to", options.filter(::usable).map { c -> c.label to { choice = c; trouble = null; update() } } + ("AI connections" to { directAI.show { if (open()) reload() } })) }
    allow.setOnClickListener { choice?.let { runCatching { purse.allow(it.provider.label, true) } }; trouble = null; update() }
    connect.setOnClickListener { allowOutside { directAI.show { if (open()) directAI.prepare { if (open()) reload() } } } }
    stop.setOnClickListener { token++; directAI.cancel(); active = false; need.text = getString(R.string.ai_stopped_notice); send.text = "Try again"; update(); need.visibility = View.VISIBLE }
    send.setOnClickListener {
        val c = choice ?: return@setOnClickListener
        val asked = question.text.toString()
        if (active || asked.isBlank()) return@setOnClickListener
        val serial = ++token
        active = true; complete = false; trouble = null; answeredBy = c.label; answer.text = ""; result.removeAllViews(); need.text = getString(R.string.ai_check_source); need.visibility = View.VISIBLE; update()
        fun fail(why: String) { active = false; trouble = null; need.text = why; send.text = "Try again"; update(); need.text = why; need.visibility = View.VISIBLE }
        work({
            check(unchanged())
            if (job.picture == null || !c.vision) null else job.picture.invoke().let { image -> try { ByteArrayOutputStream().use { out -> check(image.compress(Bitmap.CompressFormat.PNG, 100, out)); out.toByteArray() } } finally { image.recycle() } }
        }, { if (open() && serial == token) fail(getString(R.string.ai_send_block)) }) { png ->
            if (!open() || serial != token) return@work
            need.text = getString(R.string.ai_waiting_for, c.provider.label)
            val raw = StringBuilder(); var drawn = 0L
            // What this job is about, as the gate sees it: its first note, and whether every note it read is still as it was.
            val about = job.sources.firstOrNull()?.let { d -> val was = (job.text ?: "").hashCode().toString()
                AiAbout(d.id, "job:${job.title}", was) { val now = if (doc.id == d.id) doc else store.get(d.id)
                    if (now == null || now.deleted) AiNow(false, false, null, null) else AiNow(true, now.localOnly, "job:${job.title}", if (unchanged()) was else "changed") } }
            directAI.ask(c, asked, job.text, png, ::unchanged, { part ->
                if (open() && serial == token) { if (raw.isEmpty()) need.text = getString(R.string.ai_generated_by, c.label); raw.append(part); answer.text = raw
                    if (job.show == null) { val now = android.os.SystemClock.uptimeMillis(); if (now - drawn > 110) { drawn = now; typeset(result, raw.toString(), c) } } else answer.visibility = View.VISIBLE } else if (serial == token) directAI.cancel()
            }, web = job.web, about = about) { error ->
                if (open() && serial == token) {
                    if (error != null || answer.text.isBlank()) fail(error ?: AiIssue.INCOMPLETE.detail) else {
                        active = false; complete = true; send.text = "Ask again"
                        val show = job.show
                        if (show != null) { result.removeAllViews(); runCatching { show(result, answer.text.toString()) } } else typeset(result, answer.text.toString(), c)
                        answer.visibility = if (result.childCount > 0) View.GONE else View.VISIBLE
                        update(); need.text = "${getString(R.string.ai_generated_by, c.label)} Check it before you rely on it."; need.visibility = View.VISIBLE
                    }
                }
            }
        }
    }
    after.mount(button("Copy") { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Generated answer", answer.text)) })
    after.mount(button("Save as draft") { job.sources.firstOrNull()?.let { keepDraft("${job.title} · ${it.title}", answer.text.toString(), it, used = job.sources) } ?: keepDraft(job.title, answer.text.toString(), doc) }, 0, WRAP, 1f)
    after.mount(button("Listen") { if (speaker.speaking) speaker.stop() else speaker.say(listOf(true to answer.text.toString())) })
    popup.setOnDismissListener { token++; speaker.close(); directAI.cancel() }
    update()
    directAI.prepare { if (open()) reload() }
    saved { work({ job.sources.associate { s -> s.id to if (store.get(s.id)?.let(::shareable) == true) store.headId(s.id) else null } }) {
        if (open()) { heads = it; if (it.values.any { h -> h == null }) trouble = getString(R.string.ai_private_issue); update() } } }
}

/** An answer whose [n] open the passage they name. */
internal fun MainActivity.linked(answer: String, passages: List<Studio.Passage>, close: () -> Unit = {}): SpannableString = SpannableString(answer).apply {
    for ((range, at) in Studio.pointers(answer, passages.size)) setSpan(object : ClickableSpan() {
        override fun onClick(widget: View) { val p = passages[at]; close(); openPassageOf(p) }
    }, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}
internal fun MainActivity.openPassageOf(p: Studio.Passage) = saved {
    work({ store.get(p.doc)?.takeUnless { it.deleted } }) { d ->
        if (d == null) notice("That note is no longer here.")
        else open(d, p.page, p.offset) { if (d.kind == Kind.PDF && p.page != null) flashMatch(p.text.take(60).substringBeforeLast(' ')) }
    }
}

// ---- This note

private fun MainActivity.tidy() = about("Tidy up", "Rewrite this note as clean Markdown: a short title line, headings, lists, and tables where they help. Keep every fact and number, correct spelling, and add nothing new.")

private fun MainActivity.handwritingToText() {
    val source = doc; val here = source.strokes.filter { it.page == page }
    if (!shareable(source)) return notice("This note stays on this tablet.")
    runAi(AiJob("Handwriting to text", "Copy the handwriting in the picture exactly as typed text, in the language it is written in. Keep line breaks, lists and headings. Write formulas in LaTeX between $ signs. Write [?] for a word you cannot read. Reply with the text only.",
        null, listOf(source), { inkPayload(here) }, hint = "Only page ${page + 1}."))
}

private fun MainActivity.nameIt() {
    val source = doc
    about("Title and tags", "Suggest a title of at most eight words and three to five short tags for this note. Reply with exactly two lines:\nTitle: ...\nTags: ..., ..., ...") { box, answer ->
        val names = Studio.names(answer) ?: return@about
        val title = field("Title", names.title.ifBlank { source.title })
        box.mount(title, FILL)
        val boxes = names.tags.map { tag -> CheckBox(this).apply { text = tag; isChecked = true; setTextColor(colors.ink) } }
        boxes.forEach { box.mount(it, FILL) }
        box.mount(primary("Use these") {
            if (doc !== source) return@primary notice("The note changed. Nothing was renamed.")
            edit(source.copy(title = title.text.toString().trim().ifBlank { source.title }, tags = (source.tags + boxes.filter { it.isChecked }.map { it.text.toString() }).distinct()))
            notice("Updated. Use Undo to take it back.")
        }, FILL)
    }
}

/** The page with a number beside every handwritten line. The model answers with numbers, and Folio knows where each one is. */
internal fun numberedInk(lines: List<List<Stroke>>): Bitmap {
    val ink = lines.flatten(); val box = ink.extent(); val plain = ink.raster(box)
    val ratio = plain.width / box.width(); val side = (46 * ratio).toInt()
    val out = try {
        createBitmap(plain.width + side, plain.height).also { Canvas(it).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(plain, side.toFloat(), 0f, null) } }
    } finally { plain.recycle() }
    val c = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffc62828.toInt(); textSize = 20f * ratio; typeface = Typeface.DEFAULT_BOLD }
    lines.forEachIndexed { i, line -> val b = line.extent(); c.drawText("L${i + 1}", 4f * ratio, ((b.centerY() - box.top) * ratio + 7f * ratio).coerceIn(20f * ratio, out.height - 2f), paint) }
    return out
}
internal fun MainActivity.checkOnPage() {
    val source = doc; val at = page; val height = pageHeight
    if (!shareable(source)) return notice("This note stays on this tablet.")
    val lines = HandwritingLines.split(source.strokes.filter { it.page == at && it.tool != Tool.HIGHLIGHTER }, maxLines = 60, maxStrokes = 20_000).ifEmpty { return notice("There is no handwriting on this page.") }
    runAi(AiJob("Check my work", "The picture shows my handwritten work. Each line has a red number such as L3. Check the reasoning, calculations, spelling and facts. For every line that has a problem, reply with one line: \"L3 FIX: what is wrong and a hint, without giving the full solution\". If you are not sure, use \"L3 UNSURE: why\". If everything is right, reply \"L1 GOOD: all correct\". Write nothing else.",
        null, listOf(source), { numberedInk(lines) }, hint = "Only the handwriting on page ${at + 1}, with line numbers added.") { box, answer ->
        val marks = Studio.marks(answer, lines.size)
        if (marks.isEmpty()) return@AiJob
        val places = marks.map { m -> val b = lines[m.number - 1].extent(); m to Rect(((b.left - 6) / PAGE_WIDTH).coerceIn(0f, 1f), (b.top - 4) / height, ((b.right + 6) / PAGE_WIDTH).coerceIn(0f, 1f), (b.bottom + 4) / height) }
        box.mount(primary("Show on the page") { aiPopupClose(box); if (doc === source && page == at) showMarks(places) else notice("The page changed. Check it again.") }, FILL)
        marks.forEach { box.mount(label("${sign(it.verdict)}  Line ${it.number}: ${it.note}", 15), FILL) }
    })
}
private fun sign(v: Studio.Verdict) = when (v) { Studio.Verdict.GOOD -> "✓"; Studio.Verdict.FIX -> "✗"; Studio.Verdict.UNSURE -> "?" }
/** Closes the panel a result is shown in. */
private fun aiPopupClose(v: View) { (v.rootView.getTag(R.id.ai_popup) as? android.app.Dialog)?.dismiss() }

/** Steps through the marks on the page itself, each with its note. They go away with the bar, and never become part of the note. */
@SuppressLint("SetTextI18n")
internal fun MainActivity.showMarks(places: List<Pair<Studio.Mark, Rect>>) {
    if (places.isEmpty()) return
    val source = doc; val at = page; var i = 0
    val bar = row().apply { background = round(colors.paper, 14, colors.rule); elevation = dp(6).toFloat(); setPadding(dp(8), dp(4), dp(4), dp(4)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val words = label("", 15)
    fun end() { (bar.parent as? android.view.ViewGroup)?.removeView(bar); runCatching { sheet.marks = emptyList() } }
    fun show() {
        if (doc !== source || page != at) return end()
        val (m, r) = places[i]
        words.text = "${i + 1} of ${places.size} · ${sign(m.verdict)} ${m.note}"
        sheet.marks = places.map { (k, where) -> where to when (k.verdict) { Studio.Verdict.GOOD -> 0x402e7d32; Studio.Verdict.FIX -> 0x50c62828; Studio.Verdict.UNSURE -> 0x50b26a00 } }
        sheet.locate(listOf(r))
    }
    bar.mount(words, 0, WRAP, 1f)
    if (places.size > 1) { bar.mount(button("Back") { i = (i + places.size - 1) % places.size; show() }); bar.mount(button("Next") { i = (i + 1) % places.size; show() }) }
    bar.mount(icon(Icon.CLOSE) { end() })
    panel.addView(bar, android.widget.FrameLayout.LayoutParams(min(dp(620), max(dp(280), freeWidth() - dp(24))), WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = belowTopBar() })
    bar.contentDescription = "What the check found"
    bar.postDelayed(object : Runnable { override fun run() { if (bar.parent == null) return; if (doc !== source || page != at) end() else bar.postDelayed(this, 500) } }, 500)
    show()
}

private fun MainActivity.checkCitations() {
    val source = doc
    if (!shareable(source)) return notice("This note stays on this tablet.")
    val claims = Studio.claims(source.text)
    work({
        val all = (listOf(source) + store.list()).flatMap { d -> d.excerpts.map { it.id to (d to it) } }.toMap()
        claims.map { c -> Triple(c, all[c.excerpt]?.takeIf { (d, e) -> shareable(d) && !store.held().holds(d.id) && !store.held().passage(e.id) }?.second, all[c.excerpt]?.first) }
    }) { found ->
        val usable = found.filter { it.second?.quote?.isNotBlank() == true }
        if (usable.isEmpty()) return@work notice("The cited passages have no text to compare.")
        val text = usable.mapIndexed { i, (c, e) -> "C${i + 1}\nMy sentence: ${c.text}\nThe cited passage: “${e!!.quote.take(1200)}”" }.joinToString("\n\n")
        runAi(AiJob("Check my sources", "For each citation, decide whether the cited passage supports my sentence. Judge only by the passage given. Reply with one line each: \"C1 SUPPORTED: why\", \"C1 PARTLY: what goes beyond the passage\", \"C1 NOT SUPPORTED: why\" or \"C1 CANNOT TELL: why\".",
            text.take(AI_ROOM), (listOf(source) + usable.mapNotNull { it.third }).distinctBy { it.id }, hint = if (usable.size < found.size) "${found.size - usable.size} citations without readable text are left out." else "") { box, answer ->
            Studio.marks(answer, usable.size).forEach { m -> box.mount(button("${sign(m.verdict)}  “${usable[m.number - 1].first.text.take(80)}”\n${m.note}") {
                aiPopupClose(box); if (doc === source) open(source, null, usable[m.number - 1].first.offset) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setTextColor(colors.ink) }, FILL) }
        })
    }
}

private fun MainActivity.whatDidIMiss() {
    val other = split ?: return
    val paper = if (other.kind == Kind.PDF) other else doc; val notes = if (paper === other) doc else other
    if (!shareable(paper) || !shareable(notes)) return notice("This note stays on this tablet.")
    val held = store.held(); if (held.holds(paper.id) || paper.excerpts.any { held.passage(it.id) }) return notice("You are holding this result back. Open it from what you expected first.")
    val printed = paper.pageText.mapIndexed { i, t -> if (t.isBlank()) "" else "P${i + 1}\n$t" }.filter { it.isNotEmpty() }.joinToString("\n\n")
    if (printed.isBlank()) return notice("The paper beside your notes has no readable text.")
    val mine = notes.aiText(); val ink = notes.strokes.filter { it.page == (if (notes === doc) page else 0) && it.transcript.isBlank() }
    if (mine.isBlank() && ink.isEmpty()) return notice("Write some notes first.")
    runAi(AiJob("What did I miss?", "Compare my notes with the paper. List up to eight important points in the paper that my notes leave out or get wrong, most important first. Reply with one line each: \"P4 MISSING: the point\" or \"P4 WRONG: what my notes say and what the paper says\", where P4 is the page it is on.",
        "MY NOTES\n${mine.ifBlank { "(see the picture)" }.take(10_000)}\n\nTHE PAPER\n${printed.take(AI_ROOM - 11_000)}", listOf(notes, paper), if (ink.isEmpty()) null else ({ inkPayload(ink) }),
        hint = if (printed.length > AI_ROOM - 11_000) "Only the first part of the paper fits." else "") { box, answer ->
        Studio.marks(answer, paper.pages).forEach { m -> box.mount(button("p. ${m.number} · ${m.note}") { aiPopupClose(box); openPassageOf(Studio.Passage(paper.id, paper.title, m.number - 1, null, "")) }
            .apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setTextColor(colors.ink) }, FILL) }
    })
}

// ---- Learn

private fun MainActivity.teachBack() {
    val source = doc; val m = material() ?: return
    askSelection(ink = if (m.text == null) source.strokes.filter { it.page == page } else emptyList(), text = m.text.orEmpty(),
        ask = "Play a curious student who has read this but not understood it. Ask me one question at a time, from the basics to the deepest point. When I answer, say in two sentences what was right and what was missing, then ask the next question. Start with your first question now.")
}

internal fun MainActivity.makeCards() {
    val source = doc
    about("Flashcards", "Make up to 15 study flashcards from this. Each tests one idea. Use only what is here. Write each as two lines:\nQ: ...\nA: ...") { box, answer ->
        val cards = Studio.cards(answer); if (cards.isEmpty()) return@about
        box.mount(primary("Study ${cards.size} cards now") { study(cards, false) }, FILL)
        box.mount(button("Save this deck") { keepDraft("Cards · ${source.title}", Studio.write(cards), source, listOf(CARDS)) }, FILL)
        cards.take(4).forEach { box.mount(label("${it.front}\n— ${it.back}", 14, colors.soft), FILL) }
        if (cards.size > 4) box.mount(label("and ${cards.size - 4} more", 13, colors.soft), FILL)
    }
}

private val today get() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()))
private fun MainActivity.memories(): HashMap<String, Studio.Memory> = HashMap<String, Studio.Memory>().also { out ->
    runCatching { val j = JSONObject(prefs.getString("ai.recall", "{}")!!); for (k in j.keys()) j.getString(k).split(':').let { out[k] = Studio.Memory(it[0].toInt(), it[1].toLong()) } } }

private fun Map<String, Studio.Memory>.of(c: Studio.Card) = this[c.key] ?: this[c.was]

/** Every card of every saved deck that is due, the longest waiting first. Decks are ordinary drafts, so they sync; when a card is due is kept on this tablet. */
internal fun MainActivity.dueCards(): List<Studio.Card> {
    val seen = memories(); val now = today
    return store.gallery(GalleryFilter("tag:$CARDS", kind = Kind.DRAFT)).entries.mapNotNull { store.getWhole(it.id) }.flatMap { Studio.cards(it.text) }.distinctBy { it.key }
        .filter { (seen.of(it)?.due ?: 0) <= now }.sortedBy { seen.of(it)?.due ?: Long.MAX_VALUE }
}
internal fun MainActivity.reviewDue() = saved { work({ dueCards() }) { cards ->
    if (cards.isEmpty()) dialog("Nothing is due", label("Save a deck from Flashcards and its cards appear here when it is time to see them again.")) else study(cards.take(30), true) } }

/** One card at a time. Grades decide when it comes back. */
@SuppressLint("SetTextI18n")
internal fun MainActivity.study(cards: List<Studio.Card>, remember: Boolean) {
    val seen = memories(); val waiting = ArrayDeque(cards); var shown = false; var good = 0
    val box = column(); val count = label("", 13, colors.soft); val front = label("", 20); val back = label("", 18, colors.accent)
    front.setPadding(0, dp(24), 0, dp(16)); back.setPadding(0, 0, 0, dp(20)); back.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    val flip = primary("Show answer") {}; val grades = row()
    for (v in listOf(count, front, back, flip, grades)) box.mount(v, FILL)
    val popup = dialog("Study", box)
    fun show() {
        val c = waiting.firstOrNull()
        if (c == null) { count.text = ""; front.text = "Done. $good of ${cards.size} known."; back.visibility = View.GONE; flip.visibility = View.GONE; grades.visibility = View.GONE; return }
        count.text = "${waiting.size} to go"; front.text = c.front; back.text = c.back
        back.visibility = if (shown) View.VISIBLE else View.GONE; flip.visibility = if (shown) View.GONE else View.VISIBLE; grades.visibility = if (shown) View.VISIBLE else View.GONE
    }
    flip.setOnClickListener { shown = true; show() }
    for ((name, grade) in listOf("Again" to Studio.Grade.AGAIN, "Hard" to Studio.Grade.HARD, "Good" to Studio.Grade.GOOD, "Easy" to Studio.Grade.EASY)) grades.mount(button(name) {
        val c = waiting.removeFirstOrNull() ?: return@button
        if (grade == Studio.Grade.AGAIN) waiting.addLast(c) else good++
        seen[c.key] = Studio.after(seen.of(c) ?: Studio.Memory(), grade, today)
        prefs.edit { putString("ai.recall", JSONObject().apply { seen.forEach { (k, m) -> put(k, "${m.step}:${m.due}") } }.toString()) }
        shown = false; show()
    }, 0, WRAP, 1f)
    show()
    if (!remember) popup.setOnDismissListener { if (waiting.isEmpty()) notice("Save the deck to see these cards again when they are due.") }
}

internal fun MainActivity.makeQuiz() = about("Test me", "Write eight multiple-choice questions about this, from easy to hard, with four options each and one right answer. Use only what is here. Use exactly this form:\nQ1: ...\nA) ...\nB) ...\nC) ...\nD) ...\nAnswer: B\nWhy: one sentence") { box, answer ->
    val quiz = Studio.quiz(answer); if (quiz.isNotEmpty()) box.mount(primary("Start the quiz · ${quiz.size} questions") { playQuiz(quiz) }, FILL)
}
@SuppressLint("SetTextI18n")
internal fun MainActivity.playQuiz(quiz: List<Studio.Question>) {
    val source = doc; val box = column(); var i = 0; var score = 0; val missed = ArrayList<Studio.Question>(); dialog("Test me", box)
    fun show() {
        box.removeAllViews()
        val q = quiz.getOrNull(i)
        if (q == null) {
            box.mount(label("$score of ${quiz.size} right", 22), FILL)
            if (missed.isNotEmpty()) box.mount(button("Make cards from what I missed") { keepDraft("Cards · missed in ${source.title}", Studio.write(missed.map { Studio.Card(it.text, it.options[it.right] + if (it.why.isEmpty()) "" else "\n${it.why}") }), source, listOf(CARDS)) }, FILL)
            return
        }
        box.mount(label("Question ${i + 1} of ${quiz.size}", 13, colors.soft), FILL); box.mount(label(q.text, 18).apply { setPadding(0, dp(10), 0, dp(10)) }, FILL)
        val verdict = label("", 15).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }; val buttons = ArrayList<View>()
        q.options.forEachIndexed { k, text -> box.mount(button("${'A' + k}.  $text") {
            buttons.forEach { it.isEnabled = false }
            if (k == q.right) score++ else missed += q
            verdict.text = (if (k == q.right) "✓ Right. " else "✗ It is ${'A' + q.right}. ") + q.why; verdict.setTextColor(if (k == q.right) colors.accent else colors.warn)
            box.mount(primary(if (i + 1 < quiz.size) "Next" else "See the result") { i++; show() }, FILL)
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; buttons += this }, FILL) }
        box.mount(verdict, FILL)
    }
    show()
}

private fun MainActivity.makeTalk() = about("Listen as a conversation", "Write a lively conversation of about 24 turns between two people who talk this material through: A knows it well, B asks what a listener would ask. Cover the main ideas, give examples from the text, and end with a short recap. Use only what is here. Start every line with \"A:\" or \"B:\".") { box, answer ->
    val turns = Studio.talk(answer); if (turns.size < 2) return@about
    val speaker = Speaker(this)
    box.mount(primary("Play") {}.apply { setOnClickListener { if (speaker.speaking) { speaker.stop(); text = "Play" } else { speaker.say(turns) { text = "Play" }; text = "Stop" } } }, FILL)
    box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener { override fun onViewAttachedToWindow(v: View) {} ; override fun onViewDetachedFromWindow(v: View) = speaker.close() })
    turns.forEach { (first, said) -> box.mount(label("${if (first) "A" else "B"}  $said", 15, if (first) colors.ink else colors.accent), FILL) }
}

// ---- Research

/** Finds passages on this tablet first. Only those are sent, and the answer links back to them. */
@SuppressLint("SetTextI18n")
private fun MainActivity.askLibrary(disagree: Boolean) {
    val project = doc.project; val box = column(); var everywhere = false
    val question = field(if (disagree) "A topic, or leave empty for the whole project" else "What do you want to know?", "", true)
    box.mount(question, FILL)
    if (!disagree) box.mount(CheckBox(this).apply { text = "Search every project, not only “$project”"; setTextColor(colors.ink); setOnCheckedChangeListener { _, on -> everywhere = on } }, FILL)
    box.mount(label("Folio looks for matching passages on this tablet first. You see them before anything is sent. Private notes are never included.", 13, colors.soft), FILL)
    dialog(if (disagree) "Find contradictions" else "Research this", box, "Find passages") {
        val asked = question.text.toString().trim()
        if (asked.isEmpty() && !disagree) return@dialog notice("Type a question first.")
        saved { work({ libraryPassages(asked, if (everywhere) null else project) }) { (passages, docs) ->
            if (passages.isEmpty()) return@work notice("Nothing in your notes matches. Try other words.")
            val request = if (disagree) "These numbered passages come from my notes and papers${if (asked.isEmpty()) "" else " about “$asked”"}. Find places where two passages contradict or clearly differ. For each, say what each side claims and point to both with [n]. If they agree, say so. Use only these passages."
                else "$asked\n\nAnswer from the numbered passages only, which come from my own notes and papers. After each statement point to its passage with [n]. If they do not answer the question, say what is missing."
            lateinit var close: () -> Unit
            runAi(AiJob(if (disagree) "Contradictions" else "From your notes", request, Studio.numbered(passages), docs) { out, answer ->
                close = { aiPopupClose(out) }
                out.mount(label("", 16).apply { text = linked(answer, passages, close); movementMethod = LinkMovementMethod.getInstance(); setLinkTextColor(colors.accent) }, FILL)
                val used = Studio.pointers(answer, passages.size).map { it.second }.distinct()
                if (used.isEmpty()) out.mount(label("This answer names no passage. Treat it with care.", 14, colors.warn), FILL)
                used.forEach { n -> val p = passages[n]; out.mount(button("[${n + 1}] ${p.title}${p.page?.let { ", p. ${it + 1}" } ?: ""}") { close(); openPassageOf(p) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL) }
            })
        } }
    }
}
/** Runs on the worker. The best passages for a question, or for an empty one an even spread over the project. */
internal fun MainActivity.libraryPassages(question: String, project: String?): Pair<List<Studio.Passage>, List<Doc>> {
    val words = Studio.words(question); val votes = HashMap<String, Int>()
    if (words.isEmpty()) store.gallery(GalleryFilter(project = project)).entries.take(24).forEach { votes[it.id] = 1 }
    else for (w in words) for (e in store.gallery(GalleryFilter(w, project = project)).entries) votes.merge(e.id, 1, Int::plus)
    val docs = votes.entries.sortedByDescending { it.value }.take(40).mapNotNull { store.getWhole(it.key)?.let { d -> store.held().cover(d) } }.filter(::shareable)
    val pieces = docs.flatMap { Studio.pieces(it) }
    val best = if (words.isEmpty()) docs.flatMap { d -> pieces.filter { it.doc == d.id }.take(3) }.let { all -> var room = 22_000; all.filter { p -> (p.text.length <= room).also { if (it) room -= p.text.length } }.take(24) } else Studio.best(pieces, words)
    return best to docs.filter { d -> best.any { it.doc == d.id } }
}

private fun MainActivity.comparePapers() = saved {
    val project = doc.project
    work({ store.gallery(GalleryFilter(project = project, kind = Kind.PDF)).entries.take(60).mapNotNull { store.getWhole(it.id)?.let { d -> store.held().cover(d) } }.filter { shareable(it) && it.pageText.any(String::isNotBlank) } }) { papers ->
        if (papers.size < 2) return@work notice("This project needs at least two papers with readable text.")
        val box = column(); val ticks = papers.map { p -> CheckBox(this).apply { text = p.title; setTextColor(colors.ink); isChecked = papers.size <= 4 } }
        box.mount(label("Choose two to six papers.", 14, colors.soft), FILL); ticks.forEach { box.mount(it, FILL) }
        dialog("Compare papers", box, "Continue") {
            val chosen = papers.filterIndexed { i, _ -> ticks[i].isChecked }
            if (chosen.size !in 2..6) return@dialog notice("Choose two to six papers.")
            val each = AI_ROOM / chosen.size - 200
            // The beginning says what was asked and how; the end says what was found and its limits.
            val text = chosen.mapIndexed { i, p -> val t = p.pageText.joinToString("\n"); "[${i + 1}] ${p.title}${if (p.source.author.isBlank()) "" else " (${p.source.author} ${p.source.date})"}\n" + if (t.length <= each) t else t.take(each * 3 / 5) + "\n…\n" + t.takeLast(each * 2 / 5) }.joinToString("\n\n")
            runAi(AiJob("Compare papers", "Compare these papers in one Markdown table with a row for each paper and the columns: Paper, Question, Method, Sample, Main result, Limits. Name each paper with its number such as [1] and a short title. Write “not stated” where the text does not say. After the table add two sentences on where they agree and differ. Use only the text given.",
                text, chosen, hint = "Long papers are shortened to their beginning and end.") { out, answer -> out.mount(markdownTable(answer, chosen.map { Studio.Passage(it.id, it.title, 0, null, "") }) { aiPopupClose(out) }, FILL) })
        }
    }
}
/** The table of an answer as a real table, and the rest as text. */
internal fun MainActivity.markdownTable(answer: String, sources: List<Studio.Passage>, close: () -> Unit): View = column().apply {
    val rows = answer.lines().filter { it.trim().startsWith("|") && !it.trim().matches(Regex("""\|[\s:|-]+\|?""")) }.map { r -> r.trim().trim('|').split('|').map { it.trim().replace("**", "") } }
    if (rows.size > 1) mount(HorizontalScrollView(context).apply { addView(TableLayout(context).apply {
        rows.forEachIndexed { i, cells -> addView(TableRow(context).apply { cells.forEach { cell -> addView(label("", 14, if (i == 0) colors.soft else colors.ink).apply {
            text = linked(cell, sources, close); movementMethod = LinkMovementMethod.getInstance(); maxWidth = dp(220); setPadding(dp(8), dp(8), dp(8), dp(8)); if (i == 0) setTypeface(typeface, Typeface.BOLD) }) } }) }
    }) }, FILL)
    val rest = answer.lines().filterNot { it.trim().startsWith("|") }.joinToString("\n").trim()
    if (rest.isNotEmpty()) mount(label("", 15).apply { text = linked(rest, sources, close); movementMethod = LinkMovementMethod.getInstance() }, FILL)
}

/** The web is searched from the same panel as everything else: the question is typed there, and the answer names its pages. */
private fun MainActivity.searchWeb() = saved { showEvidence { lens.begin(Subject(doc, page, emptyList(), "", null), "", search = true) } }

// ---- Create

private fun MainActivity.makeMap() {
    val source = doc
    about("Mind map", "Turn this into a mind map. Reply with the central idea on the first line, then a nested list with \"- \" and two spaces of indentation for each level: three to seven main branches, at most three levels, at most six words for each item. Use only what is here.") { box, answer ->
        val root = Studio.outline(answer, source.title); if (root.children.isEmpty()) return@about
        box.mount(primary("Draw it on a new canvas") {
            val map = Doc(title = "Map · ${source.title}".take(120), kind = Kind.CANVAS, project = source.project, strokes = mapInk(root))
            work({ check(shareable(source) && store.get(source.id)?.let(::shareable) == true); store.save(map); store.get(map.id)!! }) { aiPopupClose(box); open(it) }
        }, FILL)
        box.mount(label(answer, 14, colors.soft), FILL)
    }
}
/** A line of print as ink: it can be moved, erased, recoloured and found by search like anything written by hand. */
internal fun printedInk(text: String, x: Float, baseline: Float, size: Float, color: Int, order: Long, group: String, page: Int = 0): Stroke? {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size }; val path = Path(); paint.getTextPath(text, 0, text.length, x, baseline, path)
    val cursor = PathMeasure(path, true); val outlines = ArrayList<List<Point>>(); val p = FloatArray(2)
    do { val n = ceil(cursor.length * 1.3f).toInt().coerceIn(3, 1000); if (cursor.length > 0) outlines += (0 until n).map { cursor.getPosTan(cursor.length * it / n, p, null); Point(p[0], p[1]) } } while (cursor.nextContour())
    if (outlines.isEmpty()) return null
    return Stroke(page = page, tool = Tool.PEN, width = 1f, color = color, order = order, group = group, samples = listOf(Sample(x, baseline), Sample(x + paint.measureText(text), baseline, 90)), transcript = text, outlines = outlines)
}
internal fun mapInk(root: Studio.Node): List<Stroke> {
    val colors = intArrayOf(0xff205898.toInt(), 0xff2e7d32.toInt(), 0xffb23a48.toInt(), 0xff7b4bb7.toInt(), 0xffb26a00.toInt(), 0xff00797a.toInt(), 0xff5d4037.toInt())
    val size = floatArrayOf(22f, 17f, 14f, 13f); val paint = Paint()
    val depth = HashMap<String, Int>(); fun walk(n: Studio.Node, d: Int) { depth[n.text] = max(d, depth[n.text] ?: 0); n.children.forEach { walk(it, d + 1) } }; walk(root, 0)
    val placed = Studio.place(root, 40f, 90f, { paint.textSize = size[min(3, depth[it] ?: 3)]; paint.measureText(it) + 8f }, row = 36f)
    val out = ArrayList<Stroke>(); var order = 1L; var branch = -1
    for (p in placed) {
        if (p.depth == 1) branch++
        val color = if (p.depth == 0) 0xff202622.toInt() else colors[branch.mod(colors.size)]; val group = uid()
        printedInk(p.text, p.x, p.y, size[min(3, p.depth)], color, order++, group)?.let { out += it }
        out += Stroke(tool = Tool.PEN, width = if (p.depth == 0) 2.6f else 1.4f, color = color, order = order++, group = group, samples = listOf(Sample(p.x, p.y + 7f), Sample(p.x + p.width - 8f, p.y + 7f, 60)))
        p.parent?.let { from ->
            val x0 = from.x + from.width - 8f; val y0 = from.y + 7f; val x1 = p.x; val y1 = p.y + 7f
            out += Stroke(tool = Tool.PEN, width = 1.4f, color = color, order = order++, samples = (0..24).map { i -> val t = i / 24f; val s = t * t * (3 - 2 * t); Sample(x0 + (x1 - x0) * t, y0 + (y1 - y0) * s, i * 8L) })
        }
    }
    return out
}
