package studio.folio.tablet

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.assistant.Studio
import folio.study.Card
import folio.study.Cards
import folio.study.From
import folio.study.Level
import folio.study.Question
import folio.study.TestMe
import org.json.JSONObject

/**
 * Saves cards made on this tablet as a deck: an ordinary draft tagged as cards, saying truthfully that no AI made it, and as private as the note it came
 * from. Its cards come back in Review due cards.
 */
internal fun MainActivity.keepDeck(title: String, text: String, from: Doc) {
    val deck = Doc(title = title.take(120), kind = folio.Kind.DRAFT, project = from.project, tags = listOf(CARDS), localOnly = from.localOnly,
        text = "> Made on this tablet from “${from.title.replace("[", "(").replace("]", ")")}”, without an AI.\n\n${text.replace("<", "＜")}\n")
    work({ store.save(folio.correct.Links.made(from, deck, deck.text, folio.correct.How.REVIEW, "Practice card")) }, { notice("The deck could not be saved. Your cards are still here; try again.") }) { notice("Saved. Its cards come back in Review due cards when it is time.") }
}

/** The words of a note to study from: its typed text, and the words read from its handwriting. */
internal fun Doc.studyText(): String = (listOf(text) + strokes.map { it.transcript }.filter { it.isNotBlank() }).filter { it.isNotBlank() }.joinToString("\n")

/**
 * Flashcards made on this tablet from what was selected: each from the person's own words or exact arithmetic, with where it came from. Every card can be
 * changed, deleted or added to before it is studied now or saved as a deck that comes back when due. A model is offered only as an extra, and only where
 * one may be used.
 */
internal fun MainActivity.flashcardsFrom(text: String, source: Doc) {
    if (text.isBlank()) return notice("There are no words to make cards from yet. Convert the handwriting to text first (More › Transcribe), or type them.")
    val cards = Cards.from(text, source.id, source.title).toMutableList()
    val box = column()
    fun draw() {
        box.removeAllViews()
        box.mount(label(if (cards.isEmpty()) "No card could be made from this on its own. Add your own below." else "${cards.size} cards, made on this tablet from your words. Change any of them.",
            Scale.SMALL, colors.soft).apply { setPadding(0, 0, 0, dp(Space.S)) }, FILL)
        cards.toList().forEachIndexed { i, c ->
            val card = column().apply { background = round(colors.inset, 16); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
            val front = field("Question", c.front, multi = true).apply { contentDescription = "Card ${i + 1}, question" }
            val back = field("Answer", c.back, multi = true).apply { contentDescription = "Card ${i + 1}, answer" }
            front.doAfterTextChanged { e -> cards.getOrNull(i)?.let { cards[i] = it.copy(front = e.toString()) } }
            back.doAfterTextChanged { e -> cards.getOrNull(i)?.let { cards[i] = it.copy(back = e.toString()) } }
            card.mount(front, FILL); card.mount(back, FILL)
            c.from?.takeIf { it.quote.isNotBlank() }?.let { f -> card.mount(label("From ${f.title}: “${f.quote.take(140)}”", 12, colors.soft), FILL) }
            card.mount(button("Delete this card") { cards.removeAt(i); draw() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
            box.mount(card, FILL); box.mount(View(this), FILL, dp(Space.S))
        }
        box.mount(button("Add a card") { cards += Card("", "", From(source.id, source.title, ""), Card.Kind.MANUAL); draw() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
        fun ready() = cards.filter { it.front.isNotBlank() && it.back.isNotBlank() }
        box.mount(row().apply {
            mount(primary("Study now") { val r = ready(); if (r.isEmpty()) notice("Write a question and an answer first.") else study(r.map { Studio.Card(it.front, it.back + (it.from?.takeIf { f -> f.quote.isNotBlank() }?.let { f -> "\n\nFrom your note: “${f.quote.take(200)}”" } ?: "")) }, false) }, 0, WRAP, 1f)
            mount(button("Save deck") { val r = ready(); if (r.isEmpty()) notice("Write a question and an answer first.") else keepDeck("Cards · ${source.title}", Cards.write(r), source) }, 0, WRAP, 1f)
        }, FILL)
        if (directAI.choices().isNotEmpty()) box.mount(button("Make more with AI") { makeCards() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
    }
    draw()
    dialog("Flashcards", ScrollView(this).apply { addView(box) })
}

/**
 * Test me: questions from what was selected, at the level chosen, with hints before the answer, an explanation from the note or the exact working, a
 * second try, the mistakes to look at again and how it went last time. Marked by rules on this tablet, and it says so: no model judges an answer here.
 */
internal fun MainActivity.testMe(text: String, source: Doc) {
    if (text.isBlank()) return notice("There are no words to ask about yet. Convert the handwriting to text first (More › Transcribe), or type them.")
    val box = column(); val key = "study.progress." + text.hashCode().toString(36)
    var questions = emptyList<Question>(); var i = 0; var right = 0; val missed = ArrayList<Question>(); var hint = 0; var tries = 0
    /** Progress is kept for a whole round only, never for a retry of the missed ones. */
    var whole = true
    fun say(t: String, size: Int = Scale.BODY, shade: Int = colors.ink) = box.mount(label(t, size, shade), FILL)
    fun last(): String? = runCatching { JSONObject(prefs.getString(key, "{}")!!).let { j -> if (!j.has("asked")) null else "Last time: ${j.getInt("right")} of ${j.getInt("asked")}. Best: ${j.optInt("best")} of ${j.getInt("asked")}." } }.getOrNull()
    lateinit var choose: () -> Unit
    lateinit var show: () -> Unit
    fun summary() {
        box.removeAllViews()
        val j = runCatching { JSONObject(prefs.getString(key, "{}")!!) }.getOrDefault(JSONObject())
        if (whole) prefs.edit { putString(key, j.put("asked", questions.size).put("right", right).put("best", if (j.optInt("asked") == questions.size) maxOf(right, j.optInt("best")) else right).toString()) }
        say("$right of ${questions.size} right", Scale.TITLE)
        say("Marked on this tablet by rules, not by an AI.", 12, colors.soft)
        if (missed.isNotEmpty()) {
            say("To look at again", Scale.CONTROL)
            for (q in missed) say("${q.prompt}\n— ${q.answer}\n${q.explain}", 14, colors.soft)
            box.mount(primary("Try the missed ones again") { questions = missed.toList(); missed.clear(); i = 0; right = 0; whole = false; show() }, FILL)
            box.mount(button("Make cards from what I missed") { keepDeck("Cards · missed in ${source.title}", Cards.write(missed.map { Card(it.prompt, it.answer, it.from) }), source) }, FILL)
        }
        box.mount(button("Start again") { choose() }, FILL)
    }
    show = show@{
        box.removeAllViews()
        val q = questions.getOrNull(i) ?: return@show summary()
        hint = 0; tries = 0
        say("Question ${i + 1} of ${questions.size} · marked on this tablet", 12, colors.soft)
        say(q.prompt, Scale.TITLE)
        val outcome = label("", Scale.BODY).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
        val hints = label("", 14, colors.soft)
        val next = primary(if (i + 1 < questions.size) "Next question" else "See how it went") { i++; show() }.apply { visibility = View.GONE }
        fun answered(m: TestMe.Mark, giveUp: Boolean = false) {
            when {
                m is TestMe.Mark.Right -> { if (tries == 0 && hint == 0) right++ else if (q !in missed) missed += q; outcome.text = "Right. ${q.explain}"; next.visibility = View.VISIBLE }
                giveUp -> { if (q !in missed) missed += q; outcome.text = "The answer: ${q.answer}. ${q.explain}"; next.visibility = View.VISIBLE }
                m is TestMe.Mark.Open -> outcome.text = "${m.why} This is not counted as a try. Write the steps between, or go on another way."
                m is TestMe.Mark.Step -> { tries++; outcome.text = "Line ${m.line} does not follow yet. ${m.why}" }
                m is TestMe.Mark.Wrong -> { tries++; outcome.text = if (q.kind == Question.Kind.WORKING) "Not yet. ${m.why}" else "Not yet. Try again, or ask for a hint." }
            }
        }
        when (q.kind) {
            Question.Kind.CHOICE -> for (o in q.options) box.mount(button(o) { if (next.visibility != View.VISIBLE) answered(TestMe.mark(q, o)) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
            else -> {
                val f = field(if (q.kind == Question.Kind.WORKING) "Each line of working on its own line" else "Your answer", "", multi = q.kind == Question.Kind.WORKING)
                box.mount(f, FILL)
                box.mount(primary("Check") { if (next.visibility != View.VISIBLE) answered(TestMe.mark(q, f.text.toString())) }, FILL)
            }
        }
        box.mount(row().apply {
            mount(button("Hint") { if (hint < q.hints.size) { hint++; hints.text = q.hints.take(hint).mapIndexed { n, h -> "${n + 1}. $h" }.joinToString("\n") } else hints.text = hints.text.toString() + "\nNo more hints: show the answer when you are ready." }, 0, WRAP, 1f)
            mount(button("Show the answer") { if (next.visibility != View.VISIBLE) answered(TestMe.Mark.Wrong(""), giveUp = true) }, 0, WRAP, 1f)
        }, FILL)
        box.mount(hints, FILL); box.mount(outcome, FILL); box.mount(next, FILL)
    }
    choose = {
        box.removeAllViews()
        say("How hard?", Scale.TITLE)
        last()?.let { say(it, 14, colors.soft) }
        for ((lv, about) in listOf(Level.EASY to "Easy · three choices", Level.MEDIUM to "Medium · four choices", Level.HARD to "Hard · write the answer")) box.mount(button(about) {
            questions = TestMe.make(text, source.id, source.title, lv); i = 0; right = 0; missed.clear(); whole = true
            if (questions.isEmpty()) { box.removeAllViews(); say("No question could be made from this. Questions come from sentences with a number or a key word, from definitions, and from equations."); box.mount(button("Back") { choose() }, FILL) } else show()
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
        if (directAI.choices().isNotEmpty()) box.mount(button("Make a quiz with AI instead") { makeQuiz() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FILL)
    }
    choose()
    dialog("Test me", ScrollView(this).apply { addView(box) })
}
