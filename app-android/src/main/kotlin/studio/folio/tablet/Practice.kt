package studio.folio.tablet

import android.content.Context
import android.content.Intent
import java.io.File
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import folio.Doc
import folio.Hand
import folio.Kind
import folio.compute.Algebra
import folio.compute.Written

/**
 * Learn Folio: eight short lessons in the real editor, on a practice notebook of its own. It has its own library and its own settings; it cannot see the
 * person's notes, is never paired or synced, has no AI connection, opens no address and charges nothing. Every example it shows first is labelled
 * Prepared example. Progress is kept here only, and Delete practice removes all of it.
 */
internal class PracticeActivity : MainActivity() {
    override val profileName get() = "practice"
    /** Each practice notebook in a generation of its own; see [Practice]. */
    override fun libraryRoot() = Practice.root(this)
    override val startsFresh get() = false
    internal var coach: Coach? = null
    /** What the person has just done that a lesson waits for: a local action, a dial moved. Cleared by the lesson that read it. */
    internal val seen = HashSet<String>()
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { if (isDestroyed) return; coach?.check(); ticker.postDelayed(this, 250) } }

    override fun onCreate(state: Bundle?) {
        // An interrupted deletion is finished before the practice library is opened again: nothing of it comes back.
        Practice.pending(this)?.let { Practice.erase(this, it) }
        super.onCreate(state)
        ticker.post(object : Runnable { override fun run() {
            if (isDestroyed) return
            if (!libraryOpen) { ticker.postDelayed(this, 100); return }
            val c = Coach(this@PracticeActivity); coach = c; c.start(if (state == null && intent.hasExtra(LESSON)) intent.getIntExtra(LESSON, -1) else prefs.getInt("lesson", -1)); tick.run()
        } })
    }
    /** Set by Delete practice notebook: when this screen has closed, the practice library, its index and its settings are removed. Nothing else. */
    internal var wipe = false
    override fun onDestroy() {
        ticker.removeCallbacksAndMessages(null); super.onDestroy()
        if (wipe) {
            // Marked first, so that an interruption finishes it at the next start; then this screen's own work is waited for, so that nothing it had
            // queued can write a file back after it is removed.
            val token = Practice.markDeletion(this)
            val app = applicationContext; Thread { awaitQuiet(3000); if (token != null) Practice.erase(app, token) else Practice.erase(app) }.start()
        }
    }
    /** The card is looked at only while the screen is in front: nothing ticks in the background. */
    override fun onPause() { ticker.removeCallbacks(tick); super.onPause() }
    override fun onResume() { super.onResume(); if (coach != null) { ticker.removeCallbacks(tick); ticker.post(tick) } }
    /** Opened again while open: the same notebook, at the lesson asked for. */
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (intent.hasExtra(LESSON)) coach?.start(intent.getIntExtra(LESSON, -1)) }
    fun saw(what: String) { seen += what }
    /**
     * Runs [act] once the lesson's own note [id] is the one open. A lesson's note opens a moment after the lesson does; a tap in that moment waits for it
     * rather than acting on another note.
     */
    fun inNote(id: String, act: PracticeActivity.() -> Unit) {
        val until = android.os.SystemClock.uptimeMillis() + 4000
        ticker.post(object : Runnable { override fun run() {
            if (isDestroyed) return
            if (libraryOpen && doc.id == id) act() else if (android.os.SystemClock.uptimeMillis() < until) ticker.postDelayed(this, 80) else notice("The lesson is still opening. Try again in a moment.")
        } })
    }

    companion object {
        const val LESSON = "lesson"
        /** Opens Learn Folio at a lesson, or at the list with -1. */
        fun open(from: Context, lesson: Int = -1) = from.startActivity(Intent(from, PracticeActivity::class.java).putExtra(LESSON, lesson)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
}

/**
 * A lesson step: what to do, a way to do it without a pen, what to put in the card when it comes ([show]), and how Folio knows it was done.
 * [show] runs only when the step is reached, so a field or a question belongs to its own step.
 */
internal class Step(val say: String, val alternative: Pair<String, PracticeActivity.() -> Unit>? = null, val result: String = "",
                    val show: PracticeActivity.(Coach) -> Unit = {}, val done: PracticeActivity.() -> Boolean)

internal class Lesson(val title: String, val goal: String, val seed: PracticeActivity.() -> Unit, val steps: PracticeActivity.(Coach) -> List<Step>)

private const val SAID = "said"

/** The card that stands above the page: one instruction at a time, what happened, and Back, Skip, Restart, Replay and Resume later. */
internal class Coach(private val app: PracticeActivity) {
    private var holder: ScrollView? = null
    private val card = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; setPadding(app.dp(18), app.dp(14), app.dp(18), app.dp(12)); background = app.round(app.colors.surface, 22, app.colors.rule); elevation = app.dp(6).toFloat() }
    private var lesson = -1; private var step = 0; private var steps = emptyList<Step>()
    /** What the step on show has put in the card: a field, a choice, what happened. */
    val extra = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
    private val prefs get() = app.prefs
    val current get() = lesson

    fun start(at: Int) {
        stand()
        if (at !in lessons.indices) list() else begin(at, prefs.getInt("step.$at", 0))
    }
    /** The eight lessons, each with whether it was finished here. None has to be finished for anything else to work. */
    fun list() {
        lesson = -1; prefs.edit { putInt("lesson", -1) }; card.removeAllViews(); extra.removeAllViews()
        card.addView(app.label("Learn Folio", Scale.TITLE, app.colors.ink, true).apply { ViewCompat.setAccessibilityHeading(this, true) })
        card.addView(app.label("Eight short lessons on a practice notebook. Nothing here touches your notes, connects to an AI or costs anything.", Scale.SMALL, app.colors.soft).apply { setPadding(0, app.dp(4), 0, app.dp(10)) })
        lessons.forEachIndexed { i, l -> card.addView(app.button("${i + 1}. ${l.title}${if (prefs.getBoolean("done.$i", false)) " · done" else ""}") { begin(i, prefs.getInt("step.$i", 0)) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }) }
        card.addView(app.button("Delete practice notebook") { app.dialog("Delete practice notebook?", app.label("The practice notes and lesson progress are removed. Your own notes are not touched."), "Delete") { wipe() } }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
        card.addView(app.button("Close") { app.finish() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
    }
    private fun begin(at: Int, from: Int) {
        lesson = at; prefs.edit { putInt("lesson", at) }; val l = lessons[at]
        if (!prefs.getBoolean("seeded.$at", false) || from == 0) { l.seed(app); prefs.edit { putBoolean("seeded.$at", true) } }
        app.seen.clear(); steps = l.steps(app, this); go(from.coerceIn(0, steps.size))
    }
    // Each step listens only for what happens while it is shown: Back and Replay never find an old answer waiting.
    private fun go(n: Int) {
        // What the last step found stays in view on the next one: the answer is not taken away the moment it is given.
        val found = (0 until extra.childCount).map { extra.getChildAt(it) }.lastOrNull { it.tag == SAID }?.let { (it as TextView).text.toString() }
        step = n; app.seen.clear(); prefs.edit { putInt("step.$lesson", n) }; extra.removeAllViews()
        found?.let { extra.addView(app.label(it, Scale.SMALL, app.colors.soft)) }
        steps.getOrNull(n)?.show?.invoke(app, this); draw()
    }
    private fun draw() {
        if (lesson < 0) return; val l = lessons[lesson]; card.removeAllViews()
        card.addView(app.label("Learn Folio · Lesson ${lesson + 1} of 8 · Practice notebook", Scale.CAPTION, app.colors.soft))
        card.addView(app.label(l.title, Scale.TITLE, app.colors.ink, true).apply { ViewCompat.setAccessibilityHeading(this, true); setPadding(0, app.dp(2), 0, 0) })
        card.addView(app.label(l.goal, Scale.SMALL, app.colors.soft).apply { setPadding(0, app.dp(2), 0, app.dp(8)) })
        if (step >= steps.size) {
            prefs.edit { putBoolean("done.$lesson", true) }
            card.addView(app.label("Lesson done. It works the same on your own pages whenever you choose to try it there.", Scale.BODY).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) })
            if (lesson + 1 < lessons.size) card.addView(app.primary("Next lesson") { begin(lesson + 1, 0) })
            card.addView(LinearLayout(app).apply { addView(app.button("All lessons") { list() }); addView(app.button("Replay") { begin(lesson, 0) }) })
            return
        }
        val s = steps[step]
        card.addView(app.label("Step ${step + 1} of ${steps.size}", Scale.CAPTION, app.colors.accent))
        card.addView(app.label(s.say, Scale.BODY).apply { setPadding(0, app.dp(2), 0, app.dp(6)); ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) })
        (extra.parent as? android.view.ViewGroup)?.removeView(extra); card.addView(extra)
        s.alternative?.let { (name, act) -> card.addView(app.button(name) { act(app) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }) }
        card.addView(LinearLayout(app).apply {
            addView(app.button("Back") { if (step > 0) go(step - 1) else list() })
            addView(app.button("Skip") { go(step + 1) })
            addView(app.button("Replay") { go(step) })
        })
        card.addView(LinearLayout(app).apply {
            addView(app.button("Restart") { begin(lesson, 0) })
            addView(app.button("Resume later") { app.finish() })
        })
    }
    /** The card stands on the page again wherever the page was built anew, as it is when a note opens as text. */
    private fun stand() {
        val h = holder ?: ScrollView(app).apply { addView(card); contentDescription = "Learn Folio" }.also { holder = it }
        if (h.parent === app.panel && h.isAttachedToWindow) return
        (h.parent as? android.view.ViewGroup)?.removeView(h)
        // Beside the page where there is room, so the example and the card are both seen; above the shelf where there is not.
        val wide = app.resources.configuration.screenWidthDp >= 900
        app.panel.addView(h, if (wide) FrameLayout.LayoutParams(app.dp(320), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = app.dp(76); marginEnd = app.dp(16) }
            else FrameLayout.LayoutParams(minOf(app.dp(560), app.resources.displayMetrics.widthPixels - app.dp(24)), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = app.dp(SHELF + 48) })
    }
    /** Looked at four times a second: when the step is done, its result is said and the next one comes. */
    fun check() {
        stand()
        if (lesson < 0 || step >= steps.size) return
        val s = steps[step]
        if (runCatching { s.done(app) }.getOrDefault(false)) { if (s.result.isNotEmpty()) app.notice(s.result); go(step + 1) }
    }
    /** Puts a line of words into the card for the step on show. */
    fun say(text: String): TextView = app.label(text, Scale.BODY).also { it.tag = SAID; extra.addView(it); ViewCompat.setAccessibilityLiveRegion(it, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
    fun field(hint: String, value: String, tag: String): EditText = app.field(hint, value).also { it.tag = tag; extra.addView(it, LinearLayout.LayoutParams(FILL, WRAP)) }
    fun typed(tag: String) = extra.findViewWithTag<EditText>(tag)?.text?.toString()?.trim().orEmpty()
    fun choose(question: String, options: List<String>, right: Int, why: String, wrong: String, ok: () -> Unit) {
        extra.addView(app.label(question, Scale.BODY).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        val answer = app.label("", Scale.SMALL, app.colors.soft).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
        options.forEachIndexed { i, o -> extra.addView(app.button(o) { if (i == right) { answer.text = "Yes. $why"; ok() } else answer.text = "Not quite. $wrong" }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }) }
        extra.addView(answer)
    }
    private fun wipe() {
        app.wipe = true; app.notice("The practice notebook and its progress are deleted as Learn Folio closes."); app.finish()
    }

    companion object {
        /** Prepared example strokes, written as a hand would, with what they say already accepted. */
        fun written(text: String, y: Float, id: String) = Hand.write(text, 70f, y, 3f, id).let { s -> s.mapIndexed { i, st -> if (i == 0) st.copy(transcript = text) else st } }
        private fun PracticeActivity.put(d: Doc) { work({ store.save(d) }) { open(it.doc, modifiedAt = it.timestamp) } }
        private fun PracticeActivity.mine(id: String) = doc.id == id
        private fun PracticeActivity.tagged(tag: String): View? {
            fun all(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            return all(panel).firstOrNull { it.tag == tag }
        }
        private const val MORNING = "Morning count, 7:00 to 8:00\n\n180 visits in 60 minutes: three visits per minute.\n"
        private const val AFTERNOON = "Afternoon count, 14:00 to 15:00\n\n60 visits in 60 minutes: one visit per minute.\n"
        private val stop = setOf("how", "many", "what", "the", "per", "does", "is", "of", "and", "are")

        val lessons = listOf(
            Lesson("Write naturally", "Write, choose a pen, erase, undo, and see that nothing was lost.",
                seed = { put(Doc(id = "practice-write", title = "Lesson 1 · Write")) }) { _ ->
                // Kept with the progress, so a restart of the screen does not forget them.
                fun first() = prefs.getString("l1.first", null)
                fun before() = prefs.getInt("l1.before", 0)
                var preset = settings.preset
                listOf(
                    Step("Write “Three visits per minute” anywhere on the page with your pen or finger.", "Write it for me" to { inNote("practice-write") { edit(doc.copy(strokes = doc.strokes + written("Three visits per minute", 220f, "w"))) } },
                        "Written. It is saved as you write.") { mine("practice-write") && doc.strokes.isNotEmpty() },
                    Step("Choose another pen: tap the marker on the shelf at the bottom.", "Choose another pen for me" to { val other = if (settings.preset == favorite(2)) "favorite0" else "favorite2"; tagged(other)?.performClick() ?: run { settings.preset = favorite(if (other == "favorite2") 2 else 0) } },
                        show = { prefs.edit { putString("l1.first", doc.strokes.firstOrNull()?.id) }; preset = settings.preset }) { settings.preset != preset },
                    Step("Erase one mark: choose the eraser on the shelf and rub over part of what you wrote.", "Erase the last mark for me" to { inNote("practice-write") { edit(doc.copy(strokes = doc.strokes.dropLast(1))) } },
                        "Erased.", show = { prefs.edit { putInt("l1.before", doc.strokes.size) } }) { mine("practice-write") && doc.strokes.size < before() },
                    Step("Now undo: tap the curved arrow at the top right.", "Undo for me" to { undo() }, "Undo brought it back.") { mine("practice-write") && doc.strokes.size >= before() },
                    Step("Your first mark is still there: undo never loses what you wrote.", "Next" to { seen += "next" }) { "next" in seen && doc.strokes.any { it.id == first() } },
                )
            },
            Lesson("Circle to understand", "Circle an equation and see what Folio can do with it on this tablet.",
                seed = { put(Doc(id = "practice-circle", title = "Lesson 2 · Prepared example", strokes = written("y = x² + 2x + 1", 220f, "eq"))) }) { _ ->
                listOf(
                    Step("Prepared example: y = x² + 2x + 1. Draw around it with the lasso (hold the six dots on the shelf and choose Lasso), or tap Select it for me.", "Select it for me" to { inNote("practice-circle") { selection(doc.strokes) } }) { mine("practice-circle") && ("selected" in seen || sheet.selected.isNotEmpty()) },
                    Step("Three actions appear for an equation: Explain, Solve and Graph. Tap Solve.", "Solve it for me" to { workLocally(folio.answer.Act.SOLVE, listOf("y = x² + 2x + 1")) },
                        "Solved here, with no model.") { "work:SOLVE" in seen },
                    Step("(x + 1)² is the same expression, only simpler: simplifying is not solving. Solving asks where y = 0, which is only at x = −1, a double root. The lowest point is (−1, 0). Now tap Graph and drag a dial.",
                        "Graph it for me" to { workLocally(folio.answer.Act.GRAPH, listOf("y = x² + 2x + 1")) }) { "dial" in seen },
                )
            },
            Lesson("Ask your notebook", "Ask a question of your own notes and see the line that answers it.",
                seed = { put(Doc(id = "practice-feeder", title = "Lesson 3 · Feeder notes", kind = Kind.DRAFT, text = "Feeder notes\n\nThe feeder receives three visits per minute.\nThe feeder hangs by the kitchen window.\n")) }) { c ->
                // The real search of this practice library finds the note; the line that holds every word that matters is the answer, and it is highlighted.
                fun ask(q: String, then: (String?) -> Unit) = saved { work({ store.search(q, 20) }) { hits ->
                    val terms = q.lowercase().split(Regex("[^a-z]+")).filter { it.length > 2 && it !in stop }.map { it.removeSuffix("s") }
                    val d = hits.map { it.doc }.firstOrNull { it.id == "practice-feeder" } ?: store.get("practice-feeder")
                    val line = d?.text?.lines()?.firstOrNull { l -> terms.isNotEmpty() && terms.all { t -> t in l.lowercase() } }
                    if (line != null && d != null && mine(d.id)) { val at = d.text.indexOf(line); locateText(at, at + line.length) }
                    then(line) } }
                listOf(
                    Step("This practice note says how often birds visit. Ask it “How many visits per minute?”: tap Find in my notes.", "Find in my notes" to { inNote("practice-feeder") {
                        ask("How many visits per minute?") { l -> c.say(if (l != null) "Your notes say: “$l” It is highlighted in the note." else "Nothing in your notes answers this."); if (l != null) seen += "asked" } } }) { "asked" in seen },
                    Step("Change “three” to “four” in the note, then tap Find in my notes again. The answer follows the note.", "Find in my notes" to { inNote("practice-feeder") {
                        ask("How many visits per minute?") { l -> c.say("Your notes say: “$l”"); if (l?.contains("four") == true) seen += "fresh" } } }) { "fresh" in seen },
                    Step("Now ask something the note does not say: “What colour is the feeder?”", "Find in my notes" to { inNote("practice-feeder") {
                        ask("What colour is the feeder?") { l -> c.say(if (l == null) "Nothing in your notes says what colour it is. Folio does not guess." else "Your notes say: “$l”"); if (l == null) seen += "unanswered" } } }) { "unanswered" in seen },
                )
            },
            Lesson("Learn from mistakes", "Find a wrong step yourself, with a hint before the answer.",
                seed = { put(Doc(id = "practice-mistake", title = "Lesson 4 · Prepared example", strokes = written("2(x + 3) = 10", 180f, "m1") + written("2x + 3 = 10", 270f, "m2"))) }) { c ->
                listOf(
                    Step("Prepared example: someone worked 2(x + 3) = 10 into 2x + 3 = 10. Select both lines and tap Check my work.", "Check it for me" to { workLocally(folio.answer.Act.CHECK_WORK, listOf("2(x + 3) = 10", "2x + 3 = 10")) }) { "work:CHECK_WORK" in seen },
                    Step("Folio found the line that does not follow. Can you say what went wrong?", "Give me a hint" to { c.say("Hint: multiply the 2 by every term inside the brackets.") },
                        show = { c.choose("What went wrong in the second line?", listOf("The 2 was not multiplied by the 3", "The 10 should have been halved", "The x should have gone"), 0,
                            "2(x + 3) means 2 × x plus 2 × 3.", "Look at what the 2 multiplies.") { seen += "named" } }) { "named" in seen },
                    Step("Write the correct second line yourself, then tap Check.", "Check" to {
                        val typed = c.typed("try")
                        val step = if (typed.contains("=")) runCatching { Algebra.step(Algebra.read("2(x + 3) = 10"), Algebra.read(typed)) }.getOrNull() else null; val ok = step == Algebra.Step.Follows
                        if (ok) { val (l, r) = Algebra.substitute(Algebra.read("2(x + 3) = 10") as Written.Equation, folio.compute.Exact.of(2)); c.say("Right: 2x + 6 = 10, so x = 2. Check by putting 2 back in: 2(2 + 3) = $l, and the right side is $r."); seen += "fixed" }
                        else if (step is Algebra.Step.Unsure) c.say("Folio cannot tell whether that line follows. Expand 2(x + 3) and write an equation.")
                        else c.say("That line does not follow yet. Expand 2(x + 3) again.") }, show = { c.field("Your second line", "", "try") }) { "fixed" in seen },
                )
            },
            Lesson("Research anything", "Compare two sources and see why a claim is not supported.",
                seed = { work({ store.save(Doc(id = "practice-morning", title = "Prepared example · Morning count", kind = Kind.DRAFT, text = MORNING)); store.save(Doc(id = "practice-afternoon", title = "Prepared example · Afternoon count", kind = Kind.DRAFT, text = AFTERNOON)) }) { open(it.doc) } }) { c ->
                listOf(
                    Step("Two prepared records count visits at different times. Open the morning record.", "Open the morning record" to { work({ store.get("practice-morning") }) { it?.let { d -> open(d) } } }) { mine("practice-morning") },
                    Step("Now open the afternoon record.", "Open the afternoon record" to { work({ store.get("practice-afternoon") }) { it?.let { d -> open(d) } } }) { mine("practice-afternoon") },
                    Step("Compare the two time windows.", show = { c.choose("Someone wrote: “The rate is always constant.” Is that supported?", listOf("Yes, both give the same rate", "No: they cover different hours and give different rates", "Yes, because the morning count is larger"), 1,
                        "Three per minute from 7 to 8, one per minute from 14 to 15. Two windows cannot show it is always constant, and these two already differ.", "Look at the hours and the rate in each record.") { seen += "judged" } }) { "judged" in seen },
                    Step("Outside practice Folio can also look for papers and pages, but only when you approve it: you see what is sent and where before anything leaves, and each source is shown before it is used. Nothing is searched online in practice.", "Next" to { seen += "online" }) { "online" in seen },
                )
            },
            Lesson("Keep what matters", "Put one finding in your notes once, with a link back to where it came from.",
                seed = { work({ store.save(Doc(id = "practice-morning", title = "Prepared example · Morning count", kind = Kind.DRAFT, text = MORNING)) }) { put(Doc(id = "practice-summary", title = "Lesson 6 · My summary", kind = Kind.DRAFT, text = "My summary\n\n")) } }) { c ->
                val keep = "The morning count averaged three visits per minute (Prepared example · Morning count, 7:00 to 8:00)."
                listOf(
                    Step("From the morning record: “180 visits in 60 minutes: three visits per minute.” Below it is in other words, with its source. It goes into Lesson 6 · My summary. Change the words if you like, then tap Insert once.", "Insert once" to { val words = c.typed("keep").ifBlank { keep }; inNote("practice-summary") {
                        if (!doc.text.contains("folio://doc/practice-morning")) edit(doc.copy(text = doc.text + words + "\nSource: folio://doc/practice-morning\n")) } },
                        show = { c.field("In your words", keep, "keep") }) { mine("practice-summary") && doc.text.contains("folio://doc/practice-morning") },
                    Step("Inserted once. Now undo it with the curved arrow at the top.", "Undo for me" to { undo() }) { mine("practice-summary") && !doc.text.contains("folio://doc/practice-morning") },
                    Step("Gone, and the summary is as it was. Redo brings the finding back.", "Redo for me" to { undo(forward = true) }) { mine("practice-summary") && doc.text.contains("folio://doc/practice-morning") },
                    Step("The finding links back to its source. Open it.", "Open the source" to { work({ store.get("practice-morning") }) { it?.let { d -> open(d) } } }) { mine("practice-morning") },
                )
            },
            Lesson("Test yourself", "Answer from memory first, then see why.",
                seed = { put(Doc(id = "practice-quiz", title = "Lesson 7 · Reviewed facts", kind = Kind.DRAFT, text = "Reviewed facts\n\nThe feeder receives three visits per minute, at a constant rate.\n")) }) { c ->
                fun quiz(q: String, right: Int, why: String, tag: String) = Step(q, "Check" to {
                    val n = c.typed(tag).toIntOrNull()
                    prefs.edit { putInt("attempts.$tag", prefs.getInt("attempts.$tag", 0) + 1) }
                    if (n == right) { c.say("Yes, $right. $why"); seen += tag } else c.say(if (n == null) "Write a whole number." else "Not $n. $why Try once more.") },
                    show = { c.field("Your answer", "", tag).inputType = android.text.InputType.TYPE_CLASS_NUMBER }) { tag in seen }
                listOf(
                    quiz("At a constant three visits per minute, how many visits are there in six minutes?", 18, "Three each minute for six minutes is 3 × 6 = 18.", "q1"),
                    quiz("A new one: at four visits per minute, how many in five minutes?", 20, "Four each minute for five minutes is 4 × 5 = 20.", "q2"),
                    Step("Outside practice, Test me makes questions from your own notes, and Flashcards brings each card back before you would forget it. Your answers here stay in practice.", "Next" to { seen += "t" }) { "t" in seen },
                )
            },
            Lesson("Connect your AI", "See where an answer can come from and what it can cost, before connecting anything.",
                seed = { put(Doc(id = "practice-ai", title = "Lesson 8 · Prepared example", kind = Kind.DRAFT, text = "Where answers can come from (prepared example)\n\n" +
                    "On this device: free; nothing leaves the tablet.\nMy Mac, once paired: your words go to your own Mac, which may pass them on to a service that can charge you.\n" +
                    "Included benefits: some plans include API use. It is checked for each account and never assumed.\n" +
                    "Free cloud allowance: free within its limits; your words go to that provider.\nSeparately billed API: charged to that account.\n" +
                    "Optional intermediaries such as OpenRouter: billed separately from any subscription you already have.\n")) }) { c ->
                listOf(
                    Step("Prepared example, offline: the note lists six places an answer can come from and what each can cost. Read it.", "Next" to { seen += "read" }) { "read" in seen },
                    Step("Signing in only shows who you are. It does not show that your plan covers questions from Folio: that is checked separately, and until then Folio says “Signed in · access unverified”.",
                        show = { c.choose("You are signed in to OpenRouter and have a Gemini subscription. Who pays for a Gemini question asked through OpenRouter?", listOf("My Gemini subscription", "My OpenRouter account, separately", "Nobody"), 1,
                            "OpenRouter bills separately from a Gemini subscription.", "OpenRouter is a separate account with its own billing.") { seen += "billing" } }) { "billing" in seen },
                    Step("Finish with Continue offline. To connect a real AI later, leave practice and open Settings → AI connections. Nothing was connected and nothing was spent in this lesson.", "Continue offline" to { seen += "offline" }) { "offline" in seen },
                )
            },
        )
    }
}

/**
 * Removing the practice notebook: its library, its derived index and its settings, and nothing else. Each practice notebook lives in a generation of
 * its own (files/practice/practice-<id>, derived/practice-<id>), so a late writer of an erased one can only write into its own erased generation, and
 * an erase still running can never reach a notebook opened since: it removes every generation except the current one.
 */
internal object Practice {
    private fun marker(c: Context) = File(c.filesDir, "practice.deleted")
    private fun genFile(c: Context) = File(c.filesDir, "practice.gen")
    private fun fresh() = "practice-" + java.util.UUID.randomUUID().toString().take(12)
    fun deletionPending(c: Context) = marker(c).exists()
    /** The generation a practice notebook opens now. */
    @Synchronized fun generation(c: Context): String = runCatching { genFile(c).readText().trim() }.getOrNull()?.takeIf { it.matches(Regex("practice-[0-9a-f-]{12}")) }
        ?: fresh().also { genFile(c).writeText(it) }
    /** Where the current generation keeps its notes. */
    fun root(c: Context) = File(File(c.filesDir, "practice"), generation(c))
    /**
     * Marks a deletion with a token of its own and moves to a new generation at once, so the next practice notebook starts clean with no previous
     * answers, whatever the erase still has to do. Settings and answers, shared by generations, are cleared here, before anything new can open.
     */
    @Synchronized fun markDeletion(c: Context): String? = java.util.UUID.randomUUID().toString().takeIf { t -> runCatching {
        marker(c).writeText(t); genFile(c).writeText(fresh())
        c.getSharedPreferences("folio-practice", Context.MODE_PRIVATE).edit().clear().commit()
        listOf("practice", "practice.left", "practice.purse").map { File(File(c.noBackupFilesDir, "answers"), it) }.filter { it.name.startsWith("practice") }.forEach { it.deleteRecursively() }
    }.isSuccess }
    /** The deletion pending now, by its token. */
    fun pending(c: Context): String? = runCatching { marker(c).readText() }.getOrNull()
    /** Generations on disk other than the current one, and the single-folder layout of earlier versions. */
    fun old(c: Context): List<File> { val now = generation(c)
        val lib = File(c.filesDir, "practice").listFiles()?.filter { it.name != now }.orEmpty()
        val derived = File(c.noBackupFilesDir, "derived").listFiles { f -> f.name == "practice" || (f.name.startsWith("practice-") && f.name != now) }.orEmpty().toList()
        return lib + derived }
    /**
     * Removes every practice generation but the current one. Safe to run late, twice, or after a restart: it never reaches the current generation.
     * The mark goes only when every old part is really gone; a part that could not be removed is tried again at the next start.
     */
    @Synchronized fun erase(c: Context, token: String? = null): Boolean {
        val m = marker(c)
        if (token != null && m.exists() && runCatching { m.readText() }.getOrNull() != token) return false
        old(c).forEach { it.deleteRecursively() }
        // The current generation goes too when no practice notebook was opened since: then nothing remains.
        val cur = root(c); if (cur.exists() && cur.walkTopDown().none { it.isFile }) cur.deleteRecursively()
        File(c.filesDir, "practice").takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        val done = old(c).isEmpty()
        if (done) m.delete()
        return done
    }
}

/** For the lessons: a local action was taken, or a dial was moved. Only the practice notebook listens. */
internal fun MainActivity.practiceSaw(what: String) { (this as? PracticeActivity)?.saw(what) }
