package studio.folio.tablet

import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.Kind
import folio.research.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A box that reads as one sentence and can be ticked anywhere on it. */
internal fun MainActivity.check(words: String, on: Boolean, change: () -> Unit) = CheckBox(this).apply { text = words; isChecked = on; textSize = Scale.near(Scale.SMALL).toFloat(); setTextColor(colors.ink); minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { change() } }

/**
 * Writing down what is expected before a result is opened, and setting the two side by side afterwards. It is kept as a draft in the
 * person's own words. Folio never says that someone changed their mind; only they do.
 */
internal class Expecting(private val p: EvidencePanel, private val app: MainActivity) {
    private val colors get() = app.colors
    private var words = ""; private var about = ""; private var mind = ""; private var from: EvidencePanel.Step.Expect? = null; private var why = ""; private var fix = ""; private var fixing = false
    private var held = linkedMapOf<String, String>(); private var rests = linkedMapOf<String, String>(); private var shown: Pair<String, Compared>? = null; private var busy = false

    fun draw(s: EvidencePanel.Step.Expect) {
        if (from !== s) { from = s; words = s.words.trim(); about = ""; mind = ""; held = linkedMapOf(); rests = linkedMapOf(); why = ""; fix = ""; fixing = false; shown = null }
        if (app.doc.prediction() != null) kept(s) else form(s)
    }
    private fun field(hint: String, value: String, set: (String) -> Unit): EditText = app.field(hint, value, true).also { f -> f.maxLines = 4; f.doAfterTextChanged { set(it.toString()) }; p.text(hint, 13, colors.soft, top = 10); p.content.mount(f, FILL) }
    private fun form(s: EvidencePanel.Step.Expect) {
        p.text("Write it before you open the result. It is kept word for word, with today’s date.", 14, colors.soft)
        field("What I expect", words) { words = it }; field("About whom, what and when", about) { about = it }; field("What would change my mind", mind) { mind = it }
        list("The result to keep closed", held, "Choose the result"); list("What it rests on", rests, "Add a passage")
        if (held.isNotEmpty()) p.text("Until you open it here, its words are left out of answers, searches, comparisons and suggestions. You can still open the paper yourself.", 13, colors.soft, top = 10)
        p.gap(10); p.content.mount(app.primary("Keep this and the result closed") { keep(s) }.apply { isEnabled = !busy }, FILL)
    }
    private fun list(title: String, chosen: LinkedHashMap<String, String>, add: String) { p.text(title, 13, colors.soft, top = 12)
        for ((link, name) in chosen) p.content.mount(app.check(name, true) { chosen.remove(link); p.draw() }, FILL)
        p.content.mount(app.button(add) { val here = app.doc; app.work({ holdable(app.store.list(), here.localOnly, here.project).take(60) }, {}) { all -> if (app.doc.id != here.id || p.step !is EvidencePanel.Step.Expect) return@work; val left = all.filter { it.first !in held && it.first !in rests }
            if (left.isEmpty()) app.notice("There is no paper with a passage here yet.") else app.choices(title, left.map { (l, n) -> n to { chosen[l] = n; p.draw() } }) } }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0) }) }
    private fun dp(v: Int) = app.dp(v)
    private fun keep(s: EvidencePanel.Step.Expect) {
        if (busy) return; if (words.isBlank()) return app.notice("Write what you expect."); if (held.isEmpty()) return app.notice("Choose the result that stays closed."); busy = true; val here = app.doc; val today = LocalDate.now()
        val (w, a, m) = Triple(words, about, mind); val h = held.toList(); val r = rests.toList()
        app.work({ val docs = app.store.list(); val papers = h.mapNotNull { (l, _) -> val id = l.substringAfterLast('/'); docs.firstOrNull { d -> d.id == id || d.excerpts.any { it.id == id } } }
            // How long the paper has been here is said as it is. Nobody is told that they had not read it.
            val had = papers.minOfOrNull { d -> app.store.history(d.id).minOf { it.timestamp } }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
            prediction(w, a, m, r, h, had, today, here.project, here.localOnly || papers.any { it.localOnly || app.store.isProtected(it.project) }).also { app.store.save(it) } }, { busy = false; app.notice("This could not be kept. Nothing was lost; try again.") }) { d -> busy = false
            if (from !== s || app.doc.id != here.id) return@work; from = null; app.notice("Kept. The result stays closed."); app.follow("folio://doc/${d.id}") }
    }
    private fun kept(s: EvidencePanel.Step.Expect) { val d = app.doc; val c = shown?.takeIf { it.first == d.text }?.second
        if (c == null) { app.work({ d.compared(app.store.list()) }, {}) { if (it != null && app.doc.text == d.text && from === s) { shown = d.text to it; p.draw() } }; return }
        val x = c.prediction; p.text("You expected, on ${x.written}", 13, colors.soft); p.text(x.words, 17, serif = true); if (x.had != null) p.text("The result had been in this library since ${x.had}, so you may have read it before.", 13, colors.soft, top = 4)
        if (x.about.isNotBlank()) p.text("About: ${x.about}", 14, colors.soft, top = 4); if (x.mind.isNotBlank()) p.text("What would change your mind: ${x.mind}", 14, colors.soft, top = 2); for ((day, t) in x.corrections) p.text("Corrected on $day: $t", 14, top = 6)
        if (x.opened == null) { p.text("Closed: " + c.places.joinToString { it.second }, 14, top = 14); p.gap(8); p.content.mount(app.primary("Open the result") { change { it.opening(LocalDate.now(), "") } }, FILL) }
        else { p.text("The result, opened on ${x.opened}", 13, colors.soft, top = 14); if (c.result.isNotBlank()) p.text("“${c.result}”", 17, serif = true); p.text(c.places.joinToString { it.second }, 13, colors.soft, top = 2); p.text(c.verdict, 15, if (c.verdict.startsWith("Not as")) colors.warn else colors.ink, top = 8)
            for ((link, _) in c.places) p.content.mount(app.button("See it on its page") { app.follow(link) })
            p.text(when (x.changed) { null -> "Did it change your mind?"; true -> "You said it changed your mind" + (if (x.why.isBlank()) "." else ", because ${x.why}"); false -> "You said it did not change your mind" + if (x.why.isBlank()) "." else ", because ${x.why}" }, 15, top = 12)
            val f = app.field("Because… (if you want to say)", why, true); f.maxLines = 3; f.doAfterTextChanged { why = it.toString() }; p.content.mount(f, FILL)
            p.content.mount(app.row().apply { mount(app.button("Yes, it did", x.changed == true) { change { it.concluding(true, why) } }); mount(app.button("No", x.changed == false) { change { it.concluding(false, why) } }) }) }
        if (!fixing) p.content.mount(app.button("Correct what I expected") { fixing = true; p.draw() }) else { val f = app.field("What is corrected, and why", fix, true); f.doAfterTextChanged { fix = it.toString() }; p.text("What you wrote first stays. This goes below it with today’s date.", 13, colors.soft, top = 8); p.content.mount(f, FILL); p.content.mount(app.button("Add the correction") { if (fix.isBlank()) app.notice("Say what is corrected and why.") else { fixing = false; val t = fix; fix = ""; change { it.correcting(LocalDate.now(), t) } } }) }
        p.text("This is a note to yourself. It is not a registration and does not prove when something was known.", 12, colors.soft, top = 12)
    }
    /** One step in the draft, undone like any other. */
    private fun change(to: (Doc) -> Doc) { app.flush(); val d = app.doc; if (d.prediction() == null) return; app.edit(to(d)); shown = null; p.draw() }
}
