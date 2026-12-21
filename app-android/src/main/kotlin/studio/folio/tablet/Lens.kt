package studio.folio.tablet

import folio.research.withoutHeld
import folio.research.with
import folio.research.space
import folio.research.newSpace
import android.graphics.Bitmap
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import folio.*
import folio.answer.*
import folio.answer.Answer
import folio.answer.Source
import folio.research.inquire
import java.io.ByteArrayOutputStream

/** What is being asked about: these strokes or these words, in this document. It never grows by itself. */
internal class Subject(val doc: Doc, val page: Int, val ink: List<Stroke>, val text: String, /** Where the words end in a typed document. */ val end: Int?)

/**
 * Asking about what is selected, beside the page. First it looks on this tablet, for nothing. A model is asked only when the
 * person presses the button that says where the words go and what it can cost. The answer is a set of sections to read, change,
 * question and keep; the page changes only when some of them are kept, in one step that Undo takes back.
 */
internal class Lens(private val p: EvidencePanel, private val app: MainActivity) {
    private val colors get() = app.colors
    private fun dp(v: Int) = app.dp(v)

    private var about: Subject? = null
    private var question = ""; private var words = ""; private var depth = Depth.QUICK
    private var choice: AiChoice? = null; private var options = emptyList<AiChoice>(); private var unchecked: AiProvider? = null; private var looking = true
    /** Passages found here for this question. Only ticked ones go with it. */
    private var passages = emptyList<Source>(); private var ticked = emptySet<String>()
    /** What was said before about the same selection, when the person asks on. It ends with the panel. */
    private var talk = ""; private var after = ""
    /** Documents the conversation so far was made from. They count for privacy like any other. */
    private var said = emptySet<String>()
    /** What is on its way: a new answer, the rest of one, or one section again. */
    private enum class Going { ANSWER, REST, SECTION }
    private var going = Going.ANSWER
    /** Ticked by the person for this question. It is a request of its own kind, so it is never on by itself. */
    private var web = false
    private var offer = ""
    internal var answer: Answer? = null; private set
    private var changed = emptySet<String>(); private var view: AnswerView? = null
    private var busy: String? = null; private var rest = ""; private var problem: String? = null; private var turn = 0; private var round = 1
    private var picked = emptySet<String>(); private var acting: String? = null; private var editing: String? = null; private var typed = ""; private var pending: Pair<String, Rework>? = null
    private var placing = false; private var shows = false; private var writing = false; private var crop: Bitmap? = null; private var look: Bitmap? = null; private var composing = true

    val open get() = p.step is EvidencePanel.Step.Ask
    internal val busyNow get() = busy != null
    private fun mine(t: Int, s: Subject) = t == turn && about === s && app.evidence === p && app.doc.id == s.doc.id

    fun begin(s: Subject, ask: String, search: Boolean = false, depth: Depth = Depth.QUICK) {
        forget(); about = s; question = ask; composing = true; web = search; this.depth = depth
        // Words that were read stand on one stroke and may speak for a whole line. They are taken only when all of that line is
        // selected; otherwise they are offered, so that nothing the person did not select goes out by itself.
        val read = s.ink.sortedBy { it.order }.filter { it.transcript.isNotBlank() }; val ids = s.ink.map { it.id }.toSet()
        val whole = read.all { r -> r.group != null && s.doc.strokes.none { it.group == r.group && it.id !in ids } }; val text = read.map { it.transcript.trim() }.distinct().joinToString(" ")
        words = if (s.ink.isEmpty()) s.text else if (whole) text else ""; offer = if (whole) "" else text
        p.step = EvidencePanel.Step.Ask(s); p.load(); connections(); val t = turn
        if (s.ink.isNotEmpty()) {
            val dark = app.settings.night; app.work({ inkPayload(s.ink, null) to s.ink.quote(dark) }, {}) { (it, seen) -> if (mine(t, s)) { crop = it; look = seen; redraw(); if (app.page == s.page && !app.textMode) Travel(app, seen, app.onStage(s.ink.extent()), { quote?.takeIf { v -> v.isAttachedToWindow } }).go() } else it.recycle() }
            // Writing that can be read here without doubt is offered as words, to be corrected like any other.
            if (words.isBlank() && offer.isEmpty()) app.work({ Handwriting.suggest(s.ink).takeIf { it.uncertain == 0 }?.text.orEmpty() }, {}) { if (mine(t, s) && words.isBlank() && it.isNotBlank()) { words = it; redraw() } }
        }
    }
    /** Nothing of it stays in hand once it is closed or another note is open. A request on its way is stopped. */
    fun forget() {
        turn++; if (busy != null) { app.directAI.cancel(); if (going != Going.SECTION && answer?.route != HERE) shelve(Finish.STOPPED) }
        about = null; wording = null; answer = null; view = null; passages = emptyList(); ticked = emptySet(); picked = emptySet(); acting = null; editing = null; pending = null; placing = false; busy = null; problem = null; rest = ""; crop = null; look = null; changed = emptySet(); shows = false; writing = false; round = 1; talk = ""; after = ""; said = emptySet(); web = false
    }
    private fun redraw() { if (open && editing == null) p.draw() }
    private fun connections() { looking = true; app.directAI.prepare { if (open) { looking = false; unchecked = it; options = app.directAI.choices(); choice = options.firstOrNull { c -> c.provider == choice?.provider && c.model == choice?.model } ?: options.firstOrNull(); redraw() } } }

    /** From the project's own history on this tablet. Nothing is asked of a model. */
    private fun thought(s: Subject) { val t = ++turn; busy = "Looking at what stood here before"; p.draw(); app.work({ val docs = app.store.list(); folio.answer.before(app.store.get(s.doc.id)!!, docs, app.store.history(s.doc.id).minOf { it.timestamp }, { app.store.history(it) }).also { app.shelfOfAnswers.save(it) } }, { if (mine(t, s)) fail("This could not be put together.") }) { a -> if (mine(t, s)) { busy = null; open(a) } } }
    private fun column(a: Answer, id: String) { val f = app.field("Like dose, age or how it was measured", "", false); val t = turn; val s = about ?: return
        app.dialog("Compare what else?", f, "Add the column", aside = false) { val name = f.text.toString().trim(); if (name.isNotEmpty()) app.work({ a.column(id, name, app.store.list().withoutHeld().filter { s.doc.localOnly || !it.localOnly }, System.currentTimeMillis()) }, {}) { if (mine(t, s) && answer?.id == a.id) { answer = it; shelve(it.finish); refresh(); p.draw() } } } }

    // ---- A paragraph of one's own, word by word

    /** [text] is what is suggested or typed. Nothing in the draft changes before Apply, and then in one step. */
    private class Wording(val old: String, val text: String, val by: String?) { val r = folio.research.Rewording(old, text); var takes = r.safe }
    private var wording: Wording? = null
    private fun reword(s: Subject, w: Wording) { val c = p.content
        say("Your words", Scale.CAPTION); say(w.old, Scale.SMALL, colors.ink, serif = true); say(if (w.by == null) "New wording" else "New wording · suggested by ${w.by}", Scale.CAPTION, top = Space.M)
        val f = app.field("Write it more exactly", w.text, true); f.maxLines = 8; f.setTag(R.id.answer_section, "reword"); c.mount(f, FILL); c.mount(app.button("Compare") { wording = Wording(w.old, f.text.toString().trim(), w.by.takeIf { f.text.toString().trim() == w.text }); p.draw() })
        problem?.let { say(it, Scale.SMALL, colors.danger, live = true) }
        w.r.changes.forEachIndexed { i, x -> val on = i in w.takes; c.mount(app.check((if (x.old.isBlank()) "Add “${x.new.trim()}”" else if (x.new.isBlank()) "Leave out “${x.old.trim()}”" else "“${x.old.trim()}” becomes “${x.new.trim()}”") + if (x.loses.isEmpty()) "" else "\nThis would lose ${x.loses.joinToString(", ") { it.take(40) }}", on) { w.takes = if (on) w.takes - i else w.takes + i; p.draw() }, FILL) }
        if (w.r.changes.isNotEmpty()) { say("It will read", Scale.CAPTION, top = Space.M); say(w.r.with(w.takes), Scale.BODY, colors.ink, serif = true) } else if (w.by != null) say("Nothing has to change, it says.", Scale.SMALL, colors.ink, top = Space.S)
        val m = choice; if (m != null && !s.doc.localOnly && reach != Reach.LOCAL) { val used = passages.filter { it.alias in ticked }; val out = Prompt.revise(w.old, used); val cost = app.directAI.cost(m, out.question, out.material, false); val no = blocked(s)
            say("Sends this paragraph${if (used.isEmpty()) "" else " and ${used.size} ${if (used.size == 1) "passage" else "passages"}"} to ${route(m)}. It comes back here to be compared.", Scale.CAPTION, top = Space.M)
            c.mount(app.button("Suggest fewer claims · ${cost.words}") { val got = StringBuilder(); going = Going.SECTION; request(s, m, out, false, used, "Waiting for ${m.provider.label}", {}, { t, whole -> if (whole) got.append(t) }) { busy = null; wording = Wording(w.old, got.toString().trim().removeSurrounding("\""), route(m)); p.draw() } }.apply { isEnabled = no == null || no == ""; alpha = if (isEnabled) 1f else .45f }) }
        if (w.takes.isNotEmpty()) p.foot.mount(app.primary("Apply ${w.takes.size} ${if (w.takes.size == 1) "change" else "changes"}") { applied(s, w) }, FILL) }
    private fun applied(s: Subject, w: Wording) { app.flush(); val now = app.doc; val end = s.end ?: return; val at = end - s.text.length; val here = now.id == s.doc.id && at >= 0 && now.text.regionMatches(at, s.text, 0, s.text.length)
        // The same words may stand twice in a draft. Only the place that was selected is changed, and only while it is unchanged.
        if (!here) return app.notice("Those words changed since. Select them again."); val text = w.r.with(w.takes); app.edit(now.copy(text = now.text.replaceRange(at, end, text))); val back = stepBack(); wording = null; p.step = EvidencePanel.Step.Review; p.tell("Changed. Undo brings your words back.") { if (!back()) app.notice("The page changed since. Use Undo at the top, step by step.") }; p.close() }

    /** One step back inside: out of placing, out of editing, from an answer to the question. False when there is nothing left to leave. */
    fun back(): Boolean = when {
        wording != null -> { if (busy != null) stop(); wording = null; problem = null; p.draw(); true }
        editing != null -> { editing = null; p.draw(); true }
        pending != null -> { pending = null; refresh(); true }
        placing -> { placing = false; p.draw(); true }
        acting != null -> { acting = null; refresh(); true }
        busy != null -> { stop(); true }
        answer != null && !composing -> { composing = true; answer = null; view = null; picked = emptySet(); problem = null; p.draw(); true }
        else -> false
    }

    // ---- What goes out

    private fun selected(s: Subject): Source? = words.trim().takeIf { it.isNotEmpty() }?.let { if (s.ink.isEmpty() && s.doc.kind == Kind.PDF) Source("E1", it, folio.research.citeLabel(s.doc) + ", p. ${s.page + 1}", s.doc.id, page = s.page) else Source("E1", it, if (s.ink.isEmpty()) "${s.doc.title}, the words you selected" else "${s.doc.title}, your handwriting", s.doc.id, own = true) }
    private fun sources(s: Subject): List<Source> { val own = selected(s); val more = passages.filter { it.alias in ticked }; return (listOfNotNull(own) + more).mapIndexed { i, x -> x.copy(alias = "E${i + 1}") } }
    private fun picture(s: Subject) = s.ink.isNotEmpty() && choice?.vision == true && (words.isBlank() || showsDrawing(s))
    /** Words that were read are sent as words. The picture goes along only where strokes have no words. */
    private fun showsDrawing(s: Subject) = s.ink.any { it.transcript.isBlank() }
    private fun prompt(s: Subject) = Prompt.ask(question.ifBlank { "Explain" }, depth, sources(s), picture(s), talk, searching)
    private fun key(s: Subject, d: Depth, model: String) = Shelf.key(s.doc.id, Shelf.question(question), d.name, if (s.ink.isEmpty()) "" else s.ink.joinToString { it.id + it.hashCode() }, sources(s).joinToString("\u0001") { it.doc + it.head + it.text }, model, talk, if (searching) "web" else "")
    private val searching get() = web && choice?.provider == AiProvider.ROUTER
    private fun today() = android.text.format.DateUtils.formatDateTime(app, System.currentTimeMillis(), android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_YEAR or android.text.format.DateUtils.FORMAT_ABBREV_ALL)
    private fun route(c: AiChoice) = "${c.provider.label} · ${c.display}"

    /** Checked when pressing Send, right before it leaves and again when it comes back. Writing elsewhere on the page does not matter; what was asked about does. */
    /** The operation each answer of this panel came from, kept so that it is asked once more before the answer goes into a note. */
    private val sentFor = HashMap<String, folio.policy.Outbound>()
    /** What a question is about, as the gate sees it: which strokes or words, and what they say; read again at every step. */
    private fun aboutOf(s: Subject): AiAbout {
        fun which(ink: List<folio.Stroke>) = ink.map { it.id }.sorted().joinToString(",").hashCode().toString()
        fun what(ink: List<folio.Stroke>) = ink.map { it.hashCode() }.joinToString(",").hashCode().toString()
        val selection = if (s.ink.isNotEmpty()) which(s.ink) else "text:${s.end}:${s.text.length}"
        val revision = if (s.ink.isNotEmpty()) what(s.ink) else s.text.hashCode().toString()
        return AiAbout(s.doc.id, selection, revision) {
            val now = if (app.doc.id == s.doc.id) app.doc else app.store.get(s.doc.id)
            if (now == null || now.deleted) AiNow(false, false, null, null) else if (s.ink.isNotEmpty()) {
                val have = now.strokes.associateBy { it.id }; val ink = s.ink.mapNotNull { have[it.id] }
                AiNow(true, now.localOnly, if (ink.size == s.ink.size) which(ink) else "missing", what(ink))
            } else {
                val still = s.text.isBlank() || s.text in now.text || now.pageText.any { s.text in it }
                AiNow(true, now.localOnly, if (still) selection else "changed", if (still) revision else "changed")
            }
        }
    }
    /** Before an answer goes into a note: the operation it came from must still be allowed as it was made. */
    // An answer with no operation of this session (opened again from the shelf) is text already kept on this tablet: putting it into a note contacts
    // nothing, and its own privacy rules (shareable) still apply where it goes, so it is allowed here.
    private fun mayPut(a: Answer): Boolean {
        val s = about ?: return true
        // What was asked about must still read as it did: a selected stroke changed or gone makes the answer stale, whatever else allows it.
        if (changedSince(s)) { refuseStale(); return false }
        val o = sentFor[a.id] ?: return true
        val v = app.directAI.mayApply(o, aboutOf(s)); if (v is folio.policy.Verdict.Deny) {
            // Said on its own, apart from the answer, which stays where it is: nothing was written and nothing is resent.
            app.dialog("Nothing was added", app.label(v.reason.says + " Your answer is still here; nothing was written and nothing was sent again.")); return false }; return true
    }
    /** The handwriting asked about no longer reads as it did: a stroke moved, changed or gone. */
    private fun changedSince(s: Subject): Boolean { if (s.ink.isEmpty()) return false
        val page = (if (app.doc.id == s.doc.id) app.doc else app.store.get(s.doc.id))?.strokes?.associateBy { it.id } ?: return true
        return s.ink.any { page[it.id] != it } }
    private fun refuseStale() = app.dialog("Nothing was added", app.label("What you asked about has changed. Select it again. Your answer is still here; nothing was written and nothing was sent again."))
    private fun allowed(s: Subject, used: List<Source>): Boolean {
        val now = app.store.get(s.doc.id) ?: return false
        if (now.localOnly || now.deleted || app.store.isProtected(now.project)) return false
        if (s.ink.isNotEmpty()) { val have = now.strokes.associateBy { it.id }; if (s.ink.any { have[it.id] != it }) return false }
        fun open(id: String) = app.store.get(id)?.let { d -> !d.localOnly && !d.deleted && !app.store.isProtected(d.project) } == true
        return (said + (answer?.from ?: emptyList())).all(::open) && used.filter { it.url.isEmpty() && !it.own }.all { x -> open(x.doc) && (x.head.isEmpty() || app.store.headId(x.doc) == x.head) }
    }

    // ---- Asking

    /** On this tablet only: exact passages, for any note, private or not. */
    fun look() {
        leftHere = null; val s = about ?: return; if (busy != null) return; val t = ++turn; busy = "Looking in your papers and notes"; problem = null; p.draw(); val q = listOf(question.takeIf { it.lowercase() !in plain }.orEmpty(), words).filter { it.isNotBlank() }.joinToString(" ").ifBlank { question }
        app.work({ val docs = app.store.list(); val head = app.store.headId(s.doc.id).orEmpty(); val heads = docs.associate { it.id to app.store.headId(it.id).orEmpty() }
            Local.answer(inquire(q, docs, s.doc.localOnly).let { i -> i.copy(question = question.ifBlank { words }) }, s.doc, head, { heads[it] }, app.leftOut.keys(s.doc.project)).copy(about = words.take(2000)).also { app.shelfOfAnswers.save(it) } }, { if (mine(t, s)) { busy = null; problem = "Your library could not be searched. Nothing was changed."; p.draw() } }, long = true) { a ->
            if (!mine(t, s)) return@work
            busy = null; passages = a.sources; ticked = if (s.doc.localOnly) emptySet() else a.sources.filter { x -> p.docs.firstOrNull { it.id == x.doc }?.localOnly != true }.map { it.alias }.toSet(); open(a) }
    }
    fun open(a: Answer) { answer = a; composing = false; placing = false; picked = emptySet(); acting = null; problem = null; view = null; stale(a); p.draw() }
    private fun stale(a: Answer) { val s = about ?: return; val t = turn; app.work({ a.changed { app.store.headId(it) } }, {}) { if (mine(t, s) && answer?.id == a.id && it != changed) { changed = it; refresh() } } }

    fun send() {
        val s = about ?: return; val c = choice ?: return; if (busy != null || blocked(s) != null) return
        val k = key(s, depth, route(c)); val anew = fresh; fresh = false; val t = ++turn; busy = "Looking whether this was answered before"; p.draw()
        app.work({ if (anew) null else app.shelfOfAnswers.same(k) }, { if (mine(t, s)) { busy = null; ask(s, c, k) } }) { before -> if (!mine(t, s)) return@work; busy = null
            // The very same request was answered before. Opening that asks nobody.
            if (before != null) { runCatching { app.purse.again(c.provider.label, c.model) }; open(before); rest = "Opened from this tablet. Nothing was sent."; p.draw() } else ask(s, c, k) }
    }
    private fun ask(s: Subject, c: AiChoice, k: String) {
        round = 1; val search = searching; val day = today(); val used = sources(s); val a = Answer(uid(), question.ifBlank { "Explain" }, depth, s.doc.id, sources = used, route = route(c), made = System.currentTimeMillis(), finish = Finish.STOPPED, about = words, key = k, from = said.toList()); going = Going.ANSWER
        request(s, c, prompt(s), picture(s), used, "Waiting for ${c.provider.label}", start = { answer = a; app.directAI.sent?.let { o -> sentFor[a.id] = o }; composing = false; view = null; picked = emptySet(); p.draw() }, grow = { t, whole -> val pages = if (search) Web.sources(app.directAI.pages, used.size + 1, day) else emptyList(); answer = if (pages.isEmpty() && !search) a.reading(t, whole, a.made) else a.copy(sources = used + pages).reading(Web.cite(t, pages), whole, a.made) }, web = search) {
            shelve(Finish.WHOLE)
            if (reach == Reach.DEEP) against(s, c, answer!!.sources) else finished()
        }
    }
    private var fresh = false
    private fun against(s: Subject, c: AiChoice, used: List<Source>) { val a = answer ?: return; round = 2; going = Going.REST; val first = a.next
        request(s, c, Prompt.against(a), false, used, "Second of two requests: what speaks against this", {}, { t, whole -> answer = (answer ?: a).resumed(t, whole, System.currentTimeMillis(), first, route(c)) }) { shelve(Finish.WHOLE); finished() } }
    private fun onward() { val s = about ?: return; val c = choice ?: return; val a = answer ?: return; if (editing != null) return; going = Going.REST; val first = a.next
        request(s, c, Prompt.onward(a), false, a.sources, "Going on with ${c.provider.label}", {}, { t, whole -> answer = (answer ?: a).resumed(t, whole, System.currentTimeMillis(), first, route(c)) }) { shelve(Finish.WHOLE); finished() } }
    private fun again(id: String, how: Rework) { val s = about ?: return; val c = choice ?: return; val a = answer ?: return; val part = a[id] ?: return; pending = null; acting = null; going = Going.SECTION
        request(s, c, Prompt.again(a, part, how), false, a.sources, "${how.title}: waiting for ${c.provider.label}", {}, { t, whole -> if (whole) answer = (answer ?: a).propose(id, Reader.read(t).blocks, how.why, System.currentTimeMillis(), route = route(c)) }) { shelve(answer!!.finish); finished() } }

    /** The one way out. [grow] takes the words so far; the page, the caret and the place being read never move. */
    private fun request(s: Subject, c: AiChoice, out: Prompt, withPicture: Boolean, used: List<Source>, says: String, start: () -> Unit, grow: (String, Boolean) -> Unit, web: Boolean = false, done: () -> Unit) {
        val t = ++turn; busy = says; problem = null; rest = ""; val image = crop.takeIf { withPicture }; var first = true; val text = StringBuilder(); var drawn = 0L
        p.draw()
        app.work({ check(allowed(s, used)); image?.let { b -> ByteArrayOutputStream().use { o -> check(b.compress(Bitmap.CompressFormat.PNG, 100, o)); o.toByteArray() } } }, { if (mine(t, s)) fail("What you asked about has changed or is private now. Select it again.") }) { png ->
            if (!mine(t, s)) return@work
            app.directAI.ask(c, out.question, out.material.ifBlank { null }, png, { allowed(s, used) }, { part ->
                if (!mine(t, s)) return@ask
                if (first) { if (!there(s)) return@ask moved(); first = false; start() }; text.append(part); val now = android.os.SystemClock.uptimeMillis()
                // Often enough to follow, seldom enough that a pen on the page never waits for it.
                if (now - drawn > 110 && !app.sheetBusy()) { drawn = now; grow(text.toString(), false); refresh() }
            }, web, aboutOf(s)) { error ->
                if (!mine(t, s)) return@ask
                if (error != null && first) return@ask fail(error)
                if (!there(s)) return@ask moved()
                grow(text.toString(), error == null)
                // A section that did not come leaves the answer it belongs to as it was.
                if (error != null) { if (going != Going.SECTION) shelve(Finish.FAILED); fail(error) } else { busy = null; done() }
            }
        }
    }
    /** What was asked about is still there, unchanged and not private. Looked at again when the answer begins and when it ends. */
    private fun there(s: Subject): Boolean { val now = app.doc; if (now.id != s.doc.id || now.localOnly != s.doc.localOnly || now.deleted) return false
        if (s.ink.isEmpty()) return s.text.isBlank() || s.text in now.text || now.pageText.any { s.text in it } || s.text.lines().filter { it.isNotBlank() }.take(1).all { it in now.text || now.pageText.any { t -> it in t } || now.strokes.any { k -> it in k.transcript } || it.startsWith("Page ") }
        val have = now.strokes.associateBy { it.id }; return s.ink.all { have[it.id] == it } }
    private fun moved() { app.directAI.cancel(); turn++; answer = null; view = null; composing = true; fail("What you asked about has changed. Select it again.") }
    private fun finished() { busy = null; val n = answer?.shown?.size ?: 0; rest = if (n == 1) "The answer is here, in one section." else "The answer is here, in $n sections."; p.draw(); answer?.let(::stale) }
    private fun fail(why: String) { busy = null; problem = why; p.draw() }
    fun stop() { if (busy == null) return; turn++; app.directAI.cancel(); busy = null; if (going != Going.SECTION) shelve(Finish.STOPPED); problem = if (going == Going.SECTION) "Stopped. The answer is as it was." else "Stopped. What had come in is kept."; p.draw() }
    private fun shelve(how: Finish) { val a = answer?.takeIf { it.sections.isNotEmpty() } ?: return; val b = a.copy(finish = if (a.route == HERE) Finish.WHOLE else how); answer = b; app.work({ app.shelfOfAnswers.save(b) }, {}) {} }

    private val reach get() = app.reach
    /** Why it cannot be sent, in words that say what to do. */
    private fun blocked(s: Subject): String? { val c = choice ?: return ""; val out = prompt(s)
        return when {
            s.doc.localOnly -> "This note stays on this tablet, so it is not sent to any AI."
            reach == Reach.LOCAL -> "Folio is set to use only what is on this tablet."
            s.ink.isNotEmpty() && words.isBlank() && !c.vision -> "This model reads words only. Write above what your handwriting says, or choose a model that reads pictures."
            s.ink.isNotEmpty() && words.isBlank() && crop == null -> "Preparing the picture…"
            out.question.length > 4000 -> "The question is too long. Shorten it."
            words.length > ROOM || out.material.length > 48_000 -> "This is too much for one question. Select less, or leave out a passage."
            else -> { val cost = app.directAI.cost(c, out.question, out.material, picture(s), searching); if (cost.most == null && !cost.plan && !app.purse.allows(c.provider.label)) { if (c.provider == AiProvider.ROUTER && options.none { it.provider == AiProvider.ROUTER && it.price != null }) PRICES else UNPRICED } else null }
        } }

    // ---- Drawing

    fun draw() {
        val s = about ?: return; p.foot.removeAllViews(); val a = answer
        val w = wording; if (w != null) reword(s, w) else if (composing || a == null) compose(s) else if (placing) place(s, a) else read(s, a)
        p.foot.visibility = if (p.foot.childCount > 0) View.VISIBLE else View.GONE
    }
    private fun say(t: CharSequence, size: Int = Scale.SMALL, shade: Int = colors.soft, serif: Boolean = false, top: Int = 0, live: Boolean = false) = app.label("", size, shade, serif).apply { text = t; gravity = Gravity.START; setPadding(0, dp(top), 0, dp(2)); if (live) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }.also { p.content.mount(it, FILL) }
    private val ready by lazy { Words(app, Scale.CONTROL, "Ready questions") }; private val deep by lazy { Words(app, Scale.CAPTION, "How deep the answer goes", 7) }
    /** Quick answer, Step by step and Deep explanation, and More for the other five. Choosing one only chooses; nothing is asked until the button is pressed. */
    private fun depths(pick: (Depth) -> Unit): View = deep.set(Depth.main.map { d -> Triple(d.title, d == depth) { pick(d) } } +
        Triple(if (depth.primary) "More ways" else depth.title, !depth.primary) { app.choices("More ways to explain", Depth.more.map { d -> (if (d == depth) "✓ ${d.title}" else d.title) to { pick(d) } }) })
    private var quote: ImageView? = null

    private fun compose(s: Subject) {
        val c = p.content
        // The sheet opens on what it is about, quoted from the page, with the words Folio read in it.
        look?.let { b -> val v = ImageView(app).apply { setImageBitmap(b); scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true; maxHeight = dp(64); contentDescription = "What you selected" }; quote = v; c.mount(View(app), 1, dp(Space.XS)); c.mount(app.quoted(v), FILL) }
        if (s.ink.isEmpty() && s.text.isBlank()) say("About nothing selected. Only your question goes along.", Scale.CAPTION)
        else if (s.ink.isEmpty()) c.mount(app.quoted(app.label(words.trim().let { if (it.length > 260 && !shows) it.take(260).trimEnd() + "…" else it }, Scale.BODY, colors.ink, true).apply { gravity = Gravity.START }, FILL), FILL)
        else { val f = app.written("What your handwriting says", words, Scale.BODY, false, 3); f.setTextColor(colors.soft); f.doAfterTextChanged { words = it.toString(); later() }; f.setTag(R.id.answer_section, "words"); c.mount(f, FILL)
            if (offer.isNotEmpty() && words.isBlank()) c.mount(app.quiet("Use “${offer.take(40)}${if (offer.length > 40) "…" else ""}”") { words = offer; offer = ""; p.draw() }.apply { contentDescription = "Use the words read before: $offer" }, FILL) }
        if (after.isNotEmpty()) { val r = app.row(); r.mount(app.label("After “$after”. What was said goes along.", Scale.CAPTION, colors.soft), 0, WRAP, 1f); r.mount(app.button("Start anew") { talk = ""; after = ""; said = emptySet(); p.draw() }); c.mount(r, FILL) }
        c.mount(View(app), 1, dp(Space.L))
        val q = app.written("What would you like to understand?", question, Scale.TITLE, true, 5); q.setTag(R.id.answer_section, "question"); q.doAfterTextChanged { question = it.toString(); later() }; c.mount(q, FILL)
        c.mount(ready.set(listOf("Explain" to "Explain", "Challenge" to "What speaks against this, and what would settle it?", "Check" to "Check this step by step. Name the first step that does not hold, and say what you cannot judge.").map { (n, w) -> Triple(n, question == w) { question = w; p.draw() } } + Triple("More", false) { more() }), FILL)
        c.mount(View(app), 1, dp(Space.S)); c.mount(depths { depth = it; p.draw() }, FILL)
        // What is written here can be drawn without asking anyone.
        for (l in folio.answer.Live.found(words)) c.mount(app.quiet(l.offer) { val a = folio.answer.Live.answer(l, uid(), l.name, s.doc.id, HERE, System.currentTimeMillis()).copy(head = app.store.headId(s.doc.id).orEmpty(), about = words); passages = emptyList(); ticked = emptySet(); open(a); shelve(Finish.WHOLE) })
        val here = app.quiet("Look in my papers and notes") { look() }
        problem?.let { say(it, Scale.SMALL, colors.danger, top = Space.S, live = true) }
        if (choice == null || s.doc.localOnly || reach == Reach.LOCAL) p.foot.mount(app.primary("Look in my papers and notes") { look() }, FILL) else c.mount(here)
        foot(s)
        if (choice == null || s.doc.localOnly || reach == Reach.LOCAL) connect(s)
        earlier(s)
    }
    /** The way out to a model, always with where it goes and what it can cost on the button itself. */
    /** Deep asks twice. The second request reads at most this answer and the same passages again. */
    private fun both(c: AiChoice, out: Prompt, first: AiConnections.Cost): AiConnections.Cost = if (reach != Reach.DEEP || first.plan || first.most == null) first else { val second = app.directAI.cost(c, "x".repeat(40_000), out.material, false); if (second.most == null) second else AiConnections.Cost(first.most + second.most, false) }
    private fun foot(s: Subject) {
        val c = choice ?: return; if (s.doc.localOnly || reach == Reach.LOCAL) return; val out = prompt(s); val cost = app.directAI.cost(c, out.question, out.material, picture(s), searching).let { both(c, out, it) }; val box = p.content
        val who = (app.button("${route(c)}  ▾") { app.choices("Ask which model?", options.map { m -> m.label + (if (m.price?.free == true) " · free" else "") to { choice = m; p.draw() } } + ("AI connections" to { app.directAI.show { connections() } })) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0); typeface = Typeface.DEFAULT; setTextColor(colors.ink); maxLines = 2; contentDescription = "Model: ${route(c)}. Change" })
        val what = buildList { if (picture(s)) add("a picture of your handwriting"); if (words.isNotBlank()) add(if (s.ink.isEmpty()) "the words you selected" else "what your handwriting says"); val n = ticked.size; if (n > 0) add(if (n == 1) "one passage" else "$n passages"); add("your question"); if (talk.isNotEmpty()) add("what was said before") }
        val sends = "Sends ${joined(what)} to ${c.provider.company}." + if (reach == Reach.DEEP) " Deep: up to two requests." else ""
        // A web search is charged by OpenRouter even with a free model, so it is not offered while Never spend additional money is on.
        if (c.provider == AiProvider.ROUTER && !app.directAI.noSpend) box.mount(CheckBox(app).apply { text = "Search the web too. The question goes to OpenRouter’s search, which charges for it."; textSize = Scale.CAPTION.toFloat(); setTextColor(colors.ink); isChecked = web; minHeight = dp(48); setOnCheckedChangeListener { _, on -> web = on; p.draw() } }, FILL)
        if (passages.isNotEmpty()) for (x in passages) { val private = p.docs.firstOrNull { it.id == x.doc }?.localOnly == true
            box.mount(CheckBox(app).apply { text = "${x.place}: “${x.text.take(70).trim()}…”"; textSize = Scale.CAPTION.toFloat(); setTextColor(colors.ink); isChecked = x.alias in ticked; isEnabled = !private; minHeight = dp(48); setOnCheckedChangeListener { _, on -> ticked = if (on) ticked + x.alias else ticked - x.alias; p.draw() } }, FILL) }
        box.mount(app.button(if (shows) "Hide what is sent" else "See exactly what is sent") { shows = !shows; p.draw() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; textSize = Scale.SMALL.toFloat(); setPadding(0, 0, dp(12), 0) })
        if (shows) box.mount(app.label(out.shown, Scale.CAPTION, colors.ink).apply { setTextIsSelectable(true); gravity = Gravity.START; background = app.round(colors.desk, Corner.CONTROL); setPadding(dp(12), dp(10), dp(12), dp(10)) }, FILL)
        val no = blocked(s)
        if (no == UNPRICED) { say("${c.provider.label} does not say beforehand what a request costs.", Scale.SMALL, colors.ink, top = Space.S); box.mount(app.button("Allow unknown cost for ${c.provider.label}") { try { app.purse.allow(c.provider.label, true) } catch (e: OverLimit) { problem = e.message }; p.draw() }) }
        else if (no == PRICES) { say("Folio does not know what OpenRouter charges now.", Scale.SMALL, colors.ink, top = Space.S); box.mount(app.button("Check prices") { busy = "Asking OpenRouter for its prices"; p.draw(); app.directAI.check(AiProvider.ROUTER) { e -> if (open) { busy = null; problem = e; connections(); p.draw() } } }) }
        else if (!no.isNullOrEmpty()) say(no, Scale.SMALL, colors.ink, top = Space.S)
        val sent = app.label(sends, Scale.CAPTION, colors.soft).apply { gravity = Gravity.START; setPadding(0, dp(Space.XS), 0, 0) }
        if (busy != null) { working(); p.foot.mount(sent, FILL) } else { p.foot.mount(app.row().apply { mount(who, 0, WRAP, 1f); mount(app.primary("Ask · ${cost.words}") { send() }.apply { isEnabled = no == null; alpha = if (no == null) 1f else .45f; setPadding(dp(Space.L), dp(4), dp(Space.L), dp(4)) }) }, FILL)
            p.foot.mount(sent, FILL) }
    }
    private fun connect(s: Subject) { if (looking) return; val w = unchecked
        if (s.doc.localOnly) { say("This note stays on this tablet. It is never sent to an AI.", Scale.CAPTION, top = Space.M); return }
        if (reach == Reach.LOCAL) { say("Folio is set to use only what is on this tablet. You can change that in AI connections.", Scale.CAPTION, top = Space.M); p.content.mount(app.button("AI connections") { app.directAI.show { connections() } }); return }
        say(if (w == null) "To have it explained as well, connect ChatGPT, Claude, Gemini or a free model. Sign in once; there is no key to type." else "${w.label} is connected. Check access to load its models. Nothing from your notes is sent.", Scale.CAPTION, top = Space.M)
        p.content.mount(app.button(if (w == null) "Connect an account" else "Check access") { if (w == null) app.allowOutside { app.directAI.show { connections() } } else { busy = "Contacting ${w.label}"; p.draw(); app.directAI.check(w) { e -> if (open) { busy = null; problem = e; connections(); p.draw() } } } }) }
    private val redo = Runnable { if (open && composing && editing == null) { val at = p.content.findFocus()?.getTag(R.id.answer_section); val sel = (p.content.findFocus() as? EditText)?.selectionEnd; keep = at to sel; p.draw(); keep = null to null } }
    private var keep: Pair<Any?, Int?> = null to null
    /** What is sent and what it costs follow the typing, once it pauses. The caret stays where it was. */
    private fun later() { app.main.removeCallbacks(redo); app.main.postDelayed(redo, 700) }
    fun settled() { val (tag, at) = keep; if (tag == null) return; fun find(v: View): EditText? = if (v is EditText && v.getTag(R.id.answer_section) == tag) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        find(p.content)?.let { it.requestFocus(); it.setSelection((at ?: 0).coerceIn(0, it.length())) } }

    private fun more() { fun own() = runCatching { org.json.JSONArray(app.prefs.getString("ai.questions", "[]")).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
        fun save(l: List<String>) = app.prefs.edit { putString("ai.questions", org.json.JSONArray(l.take(30)).toString()) }
        val mine = own(); val now = question.trim()
        val s = about; val draft = s != null && s.end != null && s.text.isNotBlank() && app.doc.id == s.doc.id && s.doc.kind != Kind.PDF
        app.choices("Ask", (if (s != null && s.doc.kind == Kind.PDF) listOf("What did I think before this paper?" to { thought(s) }) else emptyList()) + (if (s != null) listOf("Write down what I expect first" to { p.step = EvidencePanel.Step.Expect(words); p.draw() }) else emptyList()) + (if (draft) listOf("Say it more exactly, word by word" to { wording = Wording(s!!.text, s.text, null); p.draw() }) else emptyList()) + mine.map { q -> "★ ${q.take(70)}" to { question = q; p.draw() } } + AI_ACTIONS.filter { it.second.isNotEmpty() }.map { (n, w) -> n to { question = w; p.draw() } } +
            (if (now.length > 3 && now !in mine && AI_ACTIONS.none { it.second == now }) listOf("Keep this question for next time" to { save(listOf(now) + mine); app.notice("Kept. Find it under More.") }) else emptyList()) +
            (if (mine.isNotEmpty()) listOf("Remove a kept question" to { app.choices("Remove which?", mine.map { q -> q.take(70) to { save(own() - q) } }) }) else emptyList())) }
    private var shelf: Pair<String, List<Answer>>? = null; private var leftHere: List<LeftOut.One>? = null
    /** What was asked here before. Opening one sends nothing. */
    private fun earlier(s: Subject) { val have = shelf; if (have?.first != s.doc.id) { shelf = s.doc.id to emptyList(); val t = turn; app.work({ app.shelfOfAnswers.prune { it.isEmpty() || app.store.get(it) != null }; app.shelfOfAnswers.of(s.doc.id).take(12) }, {}) { if (mine(t, s)) { shelf = s.doc.id to it; if (it.isNotEmpty()) redraw() } }; return }
        if (have.second.isEmpty()) return; say("Earlier answers", Scale.CAPTION, top = Space.L)
        for (a in have.second.take(4)) p.content.mount(app.label("", Scale.SMALL).apply { text = android.text.SpannableStringBuilder(a.title.take(80)).apply { val at = length; append("\n${a.depth.title} · ${a.route} · ${day(a.made)}"); setSpan(android.text.style.ForegroundColorSpan(colors.soft), at, length, 0) }; gravity = Gravity.START or Gravity.CENTER_VERTICAL; minHeight = dp(52); setPadding(0, dp(6), 0, dp(6)); clickable { question = a.question; depth = a.depth; passages = a.sources.filter { it.head.isNotEmpty() }; open(a); rest = "Opened from this tablet. Nothing was sent." ; p.draw() } }, FILL) }
    private fun day(at: Long) = android.text.format.DateUtils.formatDateTime(app, at, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_ALL)
    private fun joined(l: List<String>) = if (l.size == 1) l[0] else l.dropLast(1).joinToString(", ") + " and " + l.last()
    private fun working() { val r = app.row(); r.mount(app.label(busy!!, Scale.SMALL, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 0, WRAP, 1f); p.newest = app.button("Newest") { p.toEnd() }.apply { contentDescription = "Go to the newest part"; typeface = Typeface.DEFAULT; visibility = View.INVISIBLE; alpha = 0f }; r.mount(p.newest!!); r.mount(app.button("Stop") { stop() }); p.foot.mount(r, FILL); p.follows() }

    // ---- Reading

    private fun read(s: Subject, a: Answer) {
        p.content.mount(app.label(a.title, Scale.TITLE, colors.ink, true).apply { gravity = Gravity.START; maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, 0, 0, dp(2)); clickable { if (busy == null) back() }; contentDescription = "Question: ${a.title}. Change it" }, FILL)
        say("${a.route} · ${day(a.made)}", Scale.CAPTION)
        if (!a.grounded && busy == null && a.route != HERE) say("From the model’s general knowledge. Nothing here was compared with your papers.", Scale.CAPTION, colors.ink)
        // A depth that is there opens at once. One that is not is offered, and asked for only by the button.
        if (busy == null) p.content.mount(depths { d -> if (d != a.depth) { depth = d; val c = choice; val k = if (c == null) null else key(s, d, route(c)); val t = turn; app.work({ k?.let { app.shelfOfAnswers.same(it) } }, {}) { have -> if (!mine(t, s)) return@work; if (have != null) { open(have); rest = "Opened from this tablet. Nothing was sent."; p.draw() } else { composing = true; answer = null; view = null; p.draw() } } } }, FILL)
        val v = view ?: AnswerView(app, object : AnswerView.On {
            override fun source(alias: String) = this@Lens.source(alias)
            override fun touched(id: String) { if (busy != null || editing != null) return; acting = if (acting == id) null else id; pending = null; refresh() }
            override fun tools(id: String) = this@Lens.tools(id)
            override fun decide(id: String, take: Boolean) { val now = answer ?: return; val part = now[id] ?: return; val n = part.waiting ?: return; answer = if (take) now.choose(id, n) else now.dismiss(id); shelve(now.finish); refresh() }
            override val keeps get() = true
            override fun keep(b: folio.answer.Block, now: folio.answer.Live) { val a = answer ?: return; if (busy != null) return; answer = a.tried(b, now, System.currentTimeMillis()); shelve(a.finish); refresh() }
        }).also { view = it }
        (v.list.parent as? android.view.ViewGroup)?.removeView(v.list); p.content.mount(v.list, FILL); put()
        problem?.let { say(it, Scale.SMALL, colors.danger, top = Space.S, live = true) }
        if (busy == null) {
            if (editing == null && a.finish != Finish.WHOLE && a.route != HERE && choice != null && !s.doc.localOnly && reach != Reach.LOCAL && a.sections.isNotEmpty()) { val c = choice!!; val out = Prompt.onward(a); val cost = app.directAI.cost(c, out.question, out.material, false)
                say("Going on sends the question, what is here and its passages to ${route(c)}.", Scale.CAPTION, top = Space.S); p.content.mount(app.button("Go on · ${cost.words}") { onward() }) }
            val gone = a.sections.filter { it.removed }; if (gone.isNotEmpty()) p.content.mount(app.quiet(if (gone.size == 1) "Bring back the removed section" else "Bring back ${gone.size} removed sections") { answer = gone.fold(a) { x, g -> x.restore(g.id) }; shelve(a.finish); refresh(); p.draw() })
            if (a.route == HERE && a.sources.isNotEmpty() && !s.doc.localOnly && reach != Reach.LOCAL) p.content.mount(app.quiet(if (choice == null) "Connect an account to have this put together" else "Have a model put this together") { composing = true; answer = null; view = null; p.draw() })
            if (a.route == HERE) { val gone2 = leftHere; if (gone2 == null) { val t = turn; app.work({ app.leftOut.all(s.doc.project) }, {}) { if (mine(t, s)) { leftHere = it; if (it.isNotEmpty()) p.draw() } } }
                else if (gone2.isNotEmpty()) p.content.mount(app.quiet(if (gone2.size == 1) "One passage is left out" else "${gone2.size} passages are left out") { app.choices("Bring back which?", gone2.map { g -> "${g.place}: ${g.words.take(60)}" to { app.work({ app.leftOut.back(s.doc.project, g.key) }) { leftHere = null; look() } } }) }) }
            // A formula that stands in a source can be tried out with numbers. Folio works them out; no model is asked.
            if (editing == null) for (l in folio.answer.Live.found(a.sources.joinToString("\n") { it.text }).filter { l -> a.sections.none { x -> x.versions.any { v -> l.block() in v.blocks } } }) p.content.mount(app.quiet(l.offer) { answer = a.adding(l.block(), System.currentTimeMillis()); shelve(a.finish); p.draw() })
            val tasks = folio.research.Exercise.from(a.shown.flatMap { it.now.blocks }, a.title); val told = a.sources.filter { !it.own && it.passage != null }.map { it.place to it.text }.take(6)
            if (editing == null && (tasks.isNotEmpty() || told.isNotEmpty())) p.content.mount(app.quiet("Practise with this") { val t = turn; app.work({ a.grounds.any { id -> app.store.get(id)?.let { it.localOnly || app.store.isProtected(it.project) } ?: true } }, {}) { shut -> if (mine(t, s)) p.go(EvidencePanel.Step.Study(tasks, told, p.step, shut)) } })
            if (a.sources.isNotEmpty()) { say("Sources", Scale.CAPTION, top = Space.L); for (x in a.sources) p.content.mount(app.label("${x.alias}  ${x.place}" + if (x.alias in changed) " · changed since" else "", Scale.SMALL, if (x.alias in changed) colors.warn else colors.accent).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; minHeight = dp(48); clickable { source(x.alias) } }, FILL) }
            if (rest.isNotEmpty()) say(rest, Scale.CAPTION, live = true)
        }
        bottom(a)
    }
    private fun bottom(a: Answer) { p.foot.removeAllViews()
        if (busy != null) working() else { val n = picked.count { id -> a.shown.any { it.id == id } }
            if (n > 0) { val r = app.row(); r.mount(app.button("Clear") { picked = emptySet(); refresh() }); r.mount(app.primary(if (n == 1) "Keep 1 section" else "Keep $n sections") { placing = true; acting = null; p.draw() }, 0, WRAP, 1f); p.foot.mount(r, FILL) }
            // What usually comes next is always at hand, without a way to the end of the text first.
            else { val s = about; if (s != null && editing == null && a.route != HERE && choice != null) p.foot.mount(app.row().apply {
                if (!s.doc.localOnly) mount(app.quiet("Ask a follow-up") { talk = (talk + "\n\nQuestion: ${a.question}\nAnswer: ${a.plain(a.shown.map { it.id })}").trim().takeLast(14_000); said = said + a.grounds; after = a.title.take(60); question = ""; composing = true; answer = null; view = null; picked = emptySet(); p.draw() }, 0, WRAP, 1f) else mount(View(app), 0, 1, 1f)
                mount(app.button("Ask again") { fresh = true; depth = a.depth; composing = true; answer = null; view = null; p.draw() }.apply { typeface = Typeface.DEFAULT; setTextColor(colors.soft); setPadding(dp(12), 0, 0, 0) }) }, FILL) } }
        p.foot.visibility = if (p.foot.childCount > 0) View.VISIBLE else View.GONE }
    private fun put() { val a = answer ?: return; val v = view ?: return; v.chosen = picked; v.active = acting; v.doing = listOf(editing, pending); v.show(a, changed, busy != null && pending == null) }
    /** Draws what changed and leaves the rest, the scrolling included, as it is. */
    private fun refresh() { if (!open) return; if (answer == null || view == null || view!!.list.parent == null || placing) { p.draw(); return }; put(); bottom(answer!!) }

    private fun source(alias: String) { val a = answer ?: return; val s = about ?: return; val x = a.sources.firstOrNull { it.alias.equals(alias, true) } ?: return app.notice("$alias was not sent, so there is nothing to open.")
        // A page on the internet opens only when it is touched, over Folio, in the browser's own panel.
        if (x.url.isNotEmpty()) { if (Web.safe(x.url) == null || !app.directAI.browse(x.url)) app.notice("This page cannot be opened."); return }
        if (x.doc == s.doc.id && x.page == null) { if (s.ink.isNotEmpty()) app.sheet.focus(s.ink.extent()) else app.notice("These are the words you selected."); return }
        val d = p.docs.firstOrNull { it.id == x.doc } ?: return app.notice("This source is not here any more.")
        val mark = x.passage?.let { id -> d.excerpts.firstOrNull { it.id == id } }
        if (d.kind == Kind.PDF) p.go(EvidencePanel.Step.Original(d, mark?.page ?: x.page ?: 0, mark?.rects.orEmpty(), p.step)) else app.follow("folio://doc/${d.id}") }

    private fun tools(id: String): View { val a = answer!!; val s = a[id]!!
        if (editing == id) return app.column().apply { val f = app.field("Your wording", typed, true); f.maxLines = 14; f.setTag(R.id.answer_section, "edit"); f.doAfterTextChanged { typed = it.toString() }; mount(f, FILL)
            mount(app.row().apply { mount(app.primary("Save") { answer = (answer ?: a).edit(id, typed, System.currentTimeMillis()); editing = null; acting = null; shelve(answer!!.finish); refresh() }); mount(app.button("Cancel") { editing = null; refresh() }) }) }
        pending?.takeIf { it.first == id }?.let { (_, how) -> val c = choice!!; val out = Prompt.again(a, s, how); val cost = app.directAI.cost(c, out.question, out.material, false); val n = Check.cites(s.words).size
            return app.column().apply { mount(app.label("Sends this section${if (n == 0) "" else if (n == 1) " and the passage it names" else " and the $n passages it names"} to ${route(c)}.", Scale.CAPTION, colors.soft), FILL)
                mount(app.row().apply { mount(app.primary("${how.title} · ${cost.words}") { again(id, how) }); mount(app.button("Cancel") { pending = null; refresh() }) }) } }
        return HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = false; isFocusable = false; addView(app.row().apply {
            val group = a.under(id).map { it.id }; val on = group.all { it in picked }
            mount(app.button(if (on) "Chosen ✓" else "Keep", on) { picked = if (on) picked - group.toSet() else picked + group; acting = null; refresh() }.apply { contentDescription = if (on) "Do not keep this section" else if (group.size > 1) "Choose these ${group.size} sections to keep" else "Choose this section to keep" })
            mount(app.button("Edit") { typed = a.source(id); editing = id; refresh() })
            mount(app.button("Rework") { if (choice == null || about!!.doc.localOnly || reach == Reach.LOCAL) app.notice("Connect an account first. You can change the words yourself with Edit.") else app.choices("Ask about this section", Rework.entries.map { h -> h.title to { pending = id to h; refresh() } }) })
            mount(app.button("More") { app.choices("This section", buildList {
                if (s.versions.size > 1) add("Earlier wordings" to { app.choices("Which wording?", s.versions.mapIndexed { i, v -> (if (i == s.shown) "✓ " else "") + v.why.ifEmpty { "First answer" } + ": " + v.blocks.joinToString(" ") { Writer.plain(it) }.take(70) to { answer = a.choose(id, i); shelve(a.finish); refresh() } }) })
                add("Copy" to { app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Answer", a.plain(a.under(id).map { it.id }))); app.notice("Copied.") })
                val x = Check.cites(s.words).singleOrNull()?.let { c -> a.sources.firstOrNull { it.alias.equals(c, true) && it.doc.isNotEmpty() && !it.own } }
                if (s.now.blocks.any { b -> b.part == Part.TABLE && b.rows.drop(1).any { r -> Check.cites(r[0]).isNotEmpty() } }) add("Add a column…" to { column(a, id) })
                if (a.route == HERE && x != null && s.now.by == By.FOLIO) add("Leave this passage out from now on" to { val project = about!!.doc.project; app.work({ app.leftOut.add(project, x, System.currentTimeMillis()) }) { answer = answer?.remove(id); picked = picked - id; acting = null; shelve(a.finish); p.tell("Left out for ${project.ifBlank { "this project" }}") { app.work({ app.leftOut.back(project, x.key) }) { answer = answer?.restore(id); shelve(a.finish); p.draw() } } } })
                if (Reports.address != null && s.now.by == By.MODEL) add("Report this answer…" to { app.reportAnswer(a.plain(a.under(id).map { it.id }), a.makers(a.under(id).map { it.id }).ifBlank { "unknown" }) })
                add("Remove" to { answer = a.remove(id); picked = picked - id; acting = null; shelve(a.finish); refresh(); p.draw() }) }) })
        }) } }

    // ---- Keeping

    private class Place(val name: String, val says: String, val put: () -> Unit, val ready: Boolean = true)
    private var spot: Int = 0; private var plan: Pair<String, Doc>? = null; private var tried = ""
    private fun place(s: Subject, a: Answer) {
        val ids = a.shown.map { it.id }.filter { it in picked }; val now = app.doc; val tag = a.tag(ids); val here = now.tags.any { it.startsWith(tag) }
        p.content.mount(app.button("Back") { placing = false; p.draw() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) })
        say(if (ids.size == 1) "Keep one section" else "Keep ${ids.size} sections", Scale.ROW, colors.ink, serif = true)
        val places = ArrayList<Place>(); val inText = app.editor != null && now.kind != Kind.PDF
        if (inText) places += Place("In this ${if (now.kind == Kind.DRAFT) "draft" else "note"}", "After the paragraph with your cursor", { shareable(a, now) { intoText(a, ids, tag, here) } })
        if (app.editor == null && s.ink.isNotEmpty()) { val t = "$tag|${now.strokes.size}|${now.strokes.hashCode()}"
            if (tried != t) { tried = t; plan = null; val page = s.ink[0].page; app.withPrint(page) { print -> app.work({ runCatching { onPage(now, s, a, ids, print) }.getOrNull() }, {}) { if (tried == t && placing) { plan = it?.let { d -> t to d }; noRoom = it == null; p.draw() } } } }
            places += Place("On this page", if (noRoom) "There is no clear space for this much. Keep less, or use a new draft." else "Set in type near your handwriting. Nothing is covered.", { shareable(a, now) { ontoPage(s, a, ids, tag, here) } }, plan != null) }
        places += Place("In a new draft", "Called “${title(a)}”", { shareable(a, now) { asDraft(a, ids) } })
        places += Place("In another note", "At its end", { elsewhere(a, ids, tag) })
        places += Place("On a board", "With the passages it names and where it was asked, and why they belong together", { onBoard(s, a, ids) })
        places += Place("As a file others can check", "An explanation and every number that goes into it. No Folio needed to read it.", { exported(a, ids) })
        if (spot >= places.size) spot = 0
        places.forEachIndexed { i, x -> p.content.mount(RadioButton(app).apply { text = android.text.SpannableStringBuilder(x.name).apply { val at = length; append("\n${x.says}"); setSpan(android.text.style.ForegroundColorSpan(colors.soft), at, length, 0); setSpan(android.text.style.RelativeSizeSpan(.88f), at, length, 0) }; textSize = Scale.BODY.toFloat(); setTextColor(colors.ink); minHeight = dp(56); isChecked = i == spot; isEnabled = x.ready; alpha = if (x.ready) 1f else .5f; setOnClickListener { spot = i; p.draw() } }, FILL) }
        say("What is added", Scale.CAPTION, top = Space.M)
        p.content.mount(app.column().apply { background = app.round(colors.paper, Corner.CONTROL, colors.rule); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.M)); val v = AnswerView(app, object : AnswerView.On { override fun source(alias: String) = this@Lens.source(alias)
        override fun touched(id: String) {}; override fun tools(id: String): View? = null
        override fun decide(id: String, take: Boolean) {} })
            for (x in a.shown.filter { it.id in ids }) for (b in x.now.blocks) { mount(View(app), 1, dp(Space.S)); mount(v.block(b, a), FILL) }; if (a.shown.any { it.id in ids && it.now.by == By.MODEL }) mount(app.label("AI · ${a.makers(ids)}", Scale.CAPTION, colors.soft).apply { setPadding(0, dp(Space.S), 0, 0) }, FILL) }, FILL)
        val wrong = a.shown.filter { it.id in ids }.flatMap { Check.of(a, it) }.filter { it.kind == Remark.Kind.TROUBLE }.map { it.text }.distinct(); if (wrong.isNotEmpty()) say("! " + wrong.joinToString("\n! "), Scale.CAPTION, colors.warn, top = Space.S)
        if (here) say("These sections are in this document already.", Scale.CAPTION, colors.ink, top = Space.S)
        if (moved) { say("The page changed after this place was chosen. The place was worked out again; nothing was added yet.", Scale.CAPTION, colors.accent, top = Space.S); moved = false }
        p.foot.mount(app.primary(if (here && spot == 0) "Add again" else "Add") { if (!writing && places[spot].ready) { if (about?.let(::changedSince) == true) refuseStale() else places[spot].put() } }.apply { isEnabled = places[spot].ready; alpha = if (places[spot].ready) 1f else .45f }, FILL)
    }
    private var noRoom = false
    /** The page changed between choosing a place and Add: the place is worked out again and this is said, before anything is added. */
    private var moved = false
    private fun title(a: Answer) = a.title.ifBlank { "Answer" }
    private fun mark(tag: String, here: Boolean, tags: List<String>) = if (here) "$tag:${tags.count { it.startsWith(tag) } + 1}" else tag
    /** An answer is as private as the most private thing it was made from. Into a note that syncs it goes only when nothing in it is private. */
    private fun shareable(a: Answer, into: Doc, then: () -> Unit) { if (into.localOnly) return then(); writing = true; val s = about ?: return; val t = turn
        app.work({ a.grounds.all { id -> app.store.get(id)?.let { !it.localOnly && !app.store.isProtected(it.project) } == true } }, { writing = false }) { open -> writing = false; if (!mine(t, s)) return@work; if (open) then() else app.notice("This was made from a note that stays on this tablet, so it cannot go into one that syncs. Keep it in a private note.") } }
    /** Both in one step, and said where it can be taken back. A document that changed meanwhile is never written over. */
    private fun kept(a: Answer, ids: List<String>, doc: String, says: String, undo: () -> Boolean) {
        answer = a.keptIn(ids, doc); picked = emptySet(); placing = false; plan = null; tried = ""; shelve(a.finish)
        p.tell(says) { if (undo()) { answer = answer?.notKept(ids, doc); answer?.let { shelve(it.finish) } } else app.notice("The page changed since. Use Undo at the top, step by step."); p.draw() } }
    /** Takes back exactly this step: only while nothing came after it. */
    private fun stepBack(): () -> Boolean { val made = app.doc; return { if (app.doc == made) { app.undo(); true } else false } }
    private fun intoText(a: Answer, ids: List<String>, tag: String, here: Boolean) { if (!mayPut(a)) return; val e = app.editor ?: return; app.flush(); val now = app.doc; val at = e.selectionEnd.coerceIn(0, now.text.length).let { c -> now.text.indexOf('\n', c).let { if (it < 0) now.text.length else it } }
        val md = a.markdown(ids); val before = if (at == 0) "" else "\n\n"; val text = now.text.substring(0, at).trimEnd('\n') + before + md + "\n\n" + now.text.substring(at).trimStart('\n')
        app.edit(now.copy(text = text.trimEnd() + "\n", tags = now.tags + mark(tag, here, now.tags))); kept(a, ids, now.id, "Added to your ${if (now.kind == Kind.DRAFT) "draft" else "note"}", stepBack()); val begin = now.text.substring(0, at).trimEnd('\n').length + before.length; app.landed { app.linesSeen(begin, begin + md.trimEnd().length) } }
    private fun onPage(now: Doc, s: Subject, a: Answer, ids: List<String>, print: Print?): Doc? { val text = a.plain(ids); val model = a.shown.any { it.id in ids && it.now.by == By.MODEL }; val link = Check.cites(a.shown.filter { it.id in ids }.joinToString("\n") { it.words }).mapNotNull { c -> a.sources.firstOrNull { it.alias.uppercase() == c } }.distinctBy { it.alias }.singleOrNull()?.let { x -> if (x.passage != null) "folio://excerpt/${x.passage}" else if (x.doc != now.id && x.doc.isNotEmpty()) "folio://doc/${x.doc}" else null }
        // In a size that goes with handwriting where there is room for it, and in small columns beside it where there is not.
        val set = now.setUnder(s.ink.extent(), s.ink[0].page, text.lines().filter { it.isNotBlank() }, if (model) "AI · ${a.makers(ids)}" else "", link.orEmpty(), print)?.first ?: if (print != null) null else now.marginAnswer(s.ink, text, now.room(s.ink[0].page, null).coerceAtMost(app.height(now)), if (model) "AI · Generated" else null)
        return set?.let { d -> val old = now.strokes.map { it.id }.toSet(); d.copy(strokes = d.strokes.map { if (it.id in old) it else it.copy(link = link) }) } }
    private fun ontoPage(s: Subject, a: Answer, ids: List<String>, tag: String, here: Boolean) { if (!mayPut(a)) return; val made = plan ?: return; val now = app.doc; if (made.first != "$tag|${now.strokes.size}|${now.strokes.hashCode()}") { moved = true; p.draw(); return }
        val old = now.strokes.map { it.id }.toSet(); val added = made.second.strokes.filter { it.id !in old }; val put = mark(tag, here, now.tags); app.edit(now.copy(strokes = now.strokes + added, tags = now.tags + put)); val back = stepBack()
        // Written on since: only what was added goes, as a step of its own.
        if (added.isNotEmpty()) app.landed { app.onStage(added.extent()) }
        kept(a, ids, now.id, "Added to the page") { back() || app.doc.id == now.id && run { val ours = added.map { it.id }.toSet(); if (app.doc.strokes.none { it.id in ours }) false else { app.edit(app.doc.copy(strokes = app.doc.strokes.filterNot { it.id in ours }, tags = app.doc.tags - put)); true } } }; if (added.isNotEmpty() && app.page == added[0].page) app.sheet.bring(added.extent(), added.extent(), p.covers) }
    private fun asDraft(a: Answer, ids: List<String>) { if (!mayPut(a)) return; val s = about ?: return; writing = true; val model = a.shown.any { it.id in ids && it.now.by == By.MODEL }
        val d = Doc(title = title(a), kind = Kind.DRAFT, project = app.doc.project, localOnly = app.doc.localOnly, tags = listOf(a.tag(ids)) + if (model) listOf("generated") else emptyList(), text = "# ${a.title}\n\n${a.markdown(ids)}\n")
        val t = turn; app.work({ check(app.store.get(s.doc.id)?.localOnly == d.localOnly); app.store.save(d); d }, { writing = false; app.notice("Could not save. Nothing was added.") }) { made -> writing = false; if (!mine(t, s)) return@work; kept(a, ids, made.id, "Saved as the draft “${made.title}”") { app.work({ app.store.get(made.id)?.takeIf { it == made }?.let { app.store.save(it.copy(deleted = true), it); true } ?: false }, {}) { if (!it) app.notice("The draft changed since. Move it to the Trash yourself.") }; true } } }
    /** The finding, the passages it names and the question stand beside each other. The board only points at them. */
    private fun onBoard(s: Subject, a: Answer, ids: List<String>) { if (!mayPut(a)) return; val t = turn; val parts = a.shown.filter { it.id in ids }; val words = parts.joinToString(" ") { x -> x.now.blocks.joinToString(" ") { Writer.plain(it).replace('\n', ' ') } }.let { if (it.length <= 400) it else it.take(397).trimEnd() + "…" }
        val named = Check.cites(parts.joinToString("\n") { it.words }).mapNotNull { c -> a.sources.firstOrNull { it.alias.uppercase() == c } }.filter { !it.own && it.doc.isNotEmpty() }.map { x -> (if (x.passage != null) "folio://excerpt/${x.passage}" else "folio://doc/${x.doc}") to x.place }
        val question = (s.ink.firstOrNull { it.transcript.isNotBlank() } ?: s.ink.firstOrNull())?.let { "folio://stroke/${it.id}" to this.words.ifBlank { "Handwriting" } } ?: ("folio://doc/${s.doc.id}" to s.doc.title)
        app.work({ app.store.list().filter { !it.deleted && it.space() != null && it.localOnly == s.doc.localOnly }.sortedByDescending { it.project == s.doc.project } }, {}) { boards -> if (!mine(t, s)) return@work
            fun put(old: Doc?) { writing = true; app.work({ val private = a.grounds.any { id -> app.store.get(id)?.let { it.localOnly || app.store.isProtected(it.project) } ?: true }; val base = old?.let { checkNotNull(app.store.get(it.id)) } ?: newSpace("Board: ${s.doc.project}", s.doc.project, s.doc.localOnly || private); check(!private || base.localOnly) { "private" }
                val next = base.with(base.space()!!.gather(question, named, words)); if (old == null) app.store.save(next) else app.store.save(next, base); next }, { e -> writing = false; app.notice(if (e.message == "private") "This was made from a note that stays on this tablet, so it cannot go on a board that syncs. Use a new board." else "Could not add it. Nothing was changed.") }) { d -> writing = false; if (!mine(t, s)) return@work
                answer = a.keptIn(ids, d.id); picked = emptySet(); placing = false; shelve(a.finish); app.notice("On “${d.title}”"); p.draw(); if (old == null) app.follow("folio://doc/${d.id}") } }
            if (boards.isEmpty()) put(null) else app.pickOne("On which board?", listOf("A new board" to { put(null) }) + boards.map { b -> b.title to { put(b) } }) } }
    /** Read what leaves before it does. Quoted words go only when that is ticked. */
    private fun exported(a: Answer, ids: List<String>) { val s = about ?: return; val t = turn; writing = true
        app.work({ val docs = app.store.list(); fun shut(id: String) = app.store.get(id)?.let { it.localOnly || app.store.isProtected(it.project) } ?: true
        fun named(x: Source) = docs.firstOrNull { it.id == x.doc }?.let { d -> folio.research.citeLabel(d) + (x.page?.let { ", p. ${it + 1}" } ?: "") } ?: x.place
            fun made(q: Set<String>) = folio.answer.Reasoning.of(a, ids, ::named, ::shut, q, changed)
            made(emptySet()) to made(a.sources.filter { !it.own }.map { it.alias }.toSet()) }, { e -> writing = false; app.notice((e as? folio.compute.Refused)?.why ?: "This could not be put together.") }) { (plain, quoted) -> writing = false; if (!mine(t, s)) return@work
            val box = app.column(); val list = app.label("", Scale.SMALL, colors.ink).apply { gravity = Gravity.START }; fun show(r: folio.answer.Reasoning) { list.text = r.inventory.joinToString("\n") { "• $it" } }; show(plain); box.mount(app.label("This is everything that leaves:", Scale.SMALL, colors.soft), FILL); box.mount(list, FILL)
            val q = android.widget.CheckBox(app).apply { text = "Include the quoted words of the sources"; setTextColor(colors.ink); minHeight = dp(48); setOnCheckedChangeListener { _, on -> show(if (on) quoted else plain) } }; if (a.sources.any { !it.own }) box.mount(q, FILL)
            app.dialog("Save a file others can check", box, "Save", aside = false) { val r = if (q.isChecked) quoted else plain; app.export("application/zip", title(a).take(40) + " – reasoning.zip") { r.write(it) } } } }
    private fun elsewhere(a: Answer, ids: List<String>, tag: String) { if (!mayPut(a)) return; val s = about ?: return; val from = app.doc; val fit = p.docs.filter { it.id != from.id && !it.deleted && it.kind != Kind.PDF && it.kind != Kind.CANVAS && (it.localOnly == from.localOnly) && (it.text.isNotBlank() || it.kind == Kind.DRAFT) }.sortedByDescending { it.project == from.project }.take(40)
        if (fit.isEmpty()) return app.notice("There is no other note or draft with text yet.")
        app.choices("Add to which?", fit.map { d -> "${d.title} · ${d.project}" to { writing = true; val t = turn
            app.work({ val now = checkNotNull(app.store.get(d.id)); check(now.localOnly == from.localOnly && !now.deleted && (now.localOnly || a.grounds.all { id -> app.store.get(id)?.let { !it.localOnly && !app.store.isProtected(it.project) } == true })); if (now.tags.any { it.startsWith(tag) }) null else now to now.copy(text = now.text.trimEnd() + "\n\n" + a.markdown(ids) + "\n", tags = now.tags + tag).also { app.store.save(it, now) } }, { writing = false; app.notice("That note changed. Nothing was added.") }) { done -> writing = false; if (!mine(t, s)) return@work
                if (done == null) app.notice("These sections are in “${d.title}” already.") else kept(a, ids, d.id, "Added to “${d.title}”") { app.work({ app.store.get(d.id)?.takeIf { it == done.second }?.let { app.store.save(done.first, it) } ?: error("") }, { app.notice("“${d.title}” changed since. Remove the words there.") }) {}; true } } } }) }

    companion object { private const val ROOM = 32_000; private const val HERE = "On this device"; private const val UNPRICED = "unpriced"; private const val PRICES = "prices"; private val plain = AI_ACTIONS.map { it.first.lowercase() }.toSet() + setOf("", "what speaks against this, and what would settle it?") }
}
