package studio.folio.tablet

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.research.*
import java.time.LocalDate

/**
 * Practice on the numbers of one's own notes, then on new ones. Folio checks what it can work out and gives small hints first. What was
 * shown without help is told apart from the rest, and is written down only where the person asked for a record.
 */
internal class Studying(private val p: EvidencePanel, private val app: MainActivity) {
    private val colors get() = app.colors; private var from: EvidencePanel.Step.Study? = null; private var at = 0; private var now: Exercise? = null; private var typed = ""; private var hints = 0; private var help = Help.NONE; private var said: Exercise.Judged? = null; private var seed = 0L
    private fun closed(s: EvidencePanel.Step.Study, here: Doc) = s.private || here.localOnly || app.store.isProtected(here.project)
    private var memory: Pair<String, String>? = null; private var open = false; private var mine = ""; private var steps = ""; private var record: Doc? = null; private var looked = false
    private fun off(project: String) = app.prefs.getBoolean("practice.off.$project", false)

    fun draw(s: EvidencePanel.Step.Study) {
        if (from !== s) { from = s; at = 0; now = s.from.firstOrNull(); memory = if (now == null) s.memory.firstOrNull() else null; fresh(); looked = false; record = null }
        if (!looked) { looked = true; val here = app.doc; app.work({ app.store.list().record(here.project, closed(s, here)) }, {}) { if (from === s && app.doc.id == here.id) { record = it; if (it != null) p.draw() } } }
        if (s.from.size + s.memory.size > 1) p.content.mount(android.widget.HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = false; addView(app.row().apply { s.from.forEach { e -> mount(app.button(e.skill.title, memory == null && now?.skill == e.skill) { now = e; memory = null; fresh(); p.draw() }) }; s.memory.forEach { m -> mount(app.button("From memory: ${m.first.take(30)}", memory == m) { memory = m; now = null; fresh(); p.draw() }) } }) }, FILL)
        val m = memory; val e = now; if (m != null) recall(m) else if (e != null) ask(e); kept()
    }
    private fun fresh() { typed = ""; hints = 0; help = Help.NONE; said = null; mine = ""; open = false; steps = "" }

    private fun ask(e: Exercise) {
        p.text(e.ask, 20, colors.ink, true, top = 6); p.text(if (e.from.isBlank()) "New numbers" else "From “${e.from}”", 13, colors.soft, top = 2)
        val f = app.field("Your answer", typed, false).apply { inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_DONE; contentDescription = "Your answer"; tag = "practice" }; f.doAfterTextChanged { typed = it.toString() }; p.gap(8)
        p.content.mount(app.row().apply { mount(PenBox(app, "Write your answer with the pen") { if (f.text.toString() != it) f.setText(it) }, 0, app.dp(64), 1f); mount(View(app), app.dp(8), 1); mount(f, app.dp(130), WRAP) }, FILL); p.text("If Folio misreads your writing, correct it beside it.", 12, colors.soft, top = 2)
        fun check() { val j = e.judge(typed); said = j; if (j.right != null) note(e.skill.title, j.right == true, e.n.joinToString(", ") + " → " + typed.trim() + if (j.slip.isBlank()) "" else ": ${j.slip}"); if (j.slip.isNotBlank() && help == Help.NONE) help = Help.HINT; p.draw() }
        f.setOnEditorActionListener { _, _, _ -> check(); true }; p.gap(8); if (said?.right != true) p.content.mount(app.primary("Check") { check() }, FILL)
        said?.let { j -> p.text(j.says, 16, if (j.right == false) colors.warn else colors.ink, top = 10).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        if (said?.right != true) { for (h in e.hints.take(hints)) p.text(h, 15, colors.ink, top = 6)
            p.content.mount(app.button(if (hints == 0) "A small hint" else if (hints < e.hints.size) "Another hint" else "Show how it is worked out") { if (hints < e.hints.size) { hints++; if (help == Help.NONE) help = Help.HINT } else { help = Help.SHOWN; said = Exercise.Judged(null, e.worked) }; p.draw() })
            val g = app.field("Your steps, one sum on each line", steps, true); g.maxLines = 5; g.doAfterTextChanged { steps = it.toString() }; p.text("Work it out here if you like", 13, colors.soft, top = 8); p.content.mount(g, FILL); p.content.mount(app.button("Find the first step that does not hold") { val x = firstSlip(steps); app.notice(if (steps.isBlank()) "Write a step first, like 72 − 58 = 14." else if (x == null) "Every step Folio can work out comes out." else "Line ${x.first}: ${x.second}.") }) }
        p.content.mount(app.button("The same with new numbers") { seed = System.nanoTime() and 0xFFFFFF; now = e.fresh(seed); fresh(); p.draw() })
    }
    private fun recall(m: Pair<String, String>) {
        p.text("What does ${m.first} report?", 20, colors.ink, true, top = 6); p.text("Write it from memory, in your own words. Then look.", 14, colors.soft, top = 2); val f = app.field("From memory", mine, true); f.maxLines = 6; f.doAfterTextChanged { mine = it.toString() }; p.content.mount(f, FILL); p.gap(8)
        if (!open) return p.content.mount(app.primary("Look") { open = true; p.draw() }, FILL); p.text("“${m.second.trim()}”", 17, colors.ink, true, top = 6); for (t in recalled(mine, m.second)) p.text(t, 14, if (t.startsWith("Does not")) colors.warn else colors.soft, top = 4)
        p.text("Did you have it? Only you can say.", 14, colors.ink, top = 10); p.content.mount(app.row().apply { for ((n, ok) in listOf("I had it" to true, "Partly" to false, "Not yet" to false)) mount(app.button(n) { note("From memory: ${m.first}", ok, if (n == "Partly") "partly" else ""); app.notice(if (record == null) "Noted for now. Nothing is kept." else "Written down."); fresh(); p.draw() }) })
    }

    // ---- The record, only where someone asked for one

    private fun note(what: String, right: Boolean, words: String) { val r = record ?: return; val a = Attempt(LocalDate.now(), what, help, right, words); val s = from
        app.work({ val d = app.store.get(r.id)?.takeIf { it.isRecord } ?: return@work null; val n = d.recording(a); app.store.save(n, d); n }, { app.notice("This try could not be written down.") }) { if (from === s) { record = it; p.draw() } } }
    private fun kept() { val here = app.doc; val r = record; p.text("", 8)
        if (r == null) { if (off(here.project)) { p.content.mount(app.button("Keep a record in ${here.project} again") { app.prefs.edit { remove("practice.off.${here.project}") }; p.draw() }); return }
            p.text("Nothing about your practice is kept.", 13, colors.soft, top = 10); p.content.mount(app.row().apply { mount(app.button("Keep a record in ${here.project}") { val s = from; app.work({ val shut = s == null || closed(s, here); app.store.list().record(here.project, shut) ?: newRecord(here.project, shut).also { app.store.save(it) } }, {}) { if (from === s) { record = it; p.draw() } } }); mount(app.button("Never here") { app.prefs.edit { putBoolean("practice.off.${here.project}", true) }; p.draw() }) }); return }
        p.text("What you have shown in ${here.project}", 13, colors.soft, top = 14); val list = r.attempts().standing(LocalDate.now()); if (list.isEmpty()) p.text("Nothing yet.", 14); for (x in list.take(6)) { p.text(x.what, 14, top = 6); p.text(x.says + (x.due?.let { " Again ${if (it <= LocalDate.now()) "today" else "on $it"}." } ?: ""), 13, colors.soft) }
        p.content.mount(app.row().apply { mount(app.button("Read or correct it") { app.follow("folio://doc/${r.id}") }); mount(app.button("Forget it") { val s = from; app.work({ app.store.get(r.id)?.let { app.store.save(it.copy(deleted = true), it) } }, {}) { if (from === s) { record = null; app.notice("Forgotten. The note is in the Trash until you empty it."); p.draw() } } }) })
    }
}
