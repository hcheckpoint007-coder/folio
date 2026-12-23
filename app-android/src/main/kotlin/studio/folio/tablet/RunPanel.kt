package studio.folio.tablet

import android.widget.ScrollView
import androidx.core.view.ViewCompat
import folio.Doc
import folio.Kind
import folio.run.Instruction
import folio.run.Job
import folio.run.Part
import folio.run.Snapshot
import folio.run.State
import folio.uid
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Runs in this process, by id. After the app is killed this is empty and runs come back from their files, paused. */
private class Held(val job: Job, val alive: AtomicBoolean, val by: MainActivity)
private val jobs = HashMap<String, Held>()
/** For tests only: called on the worker before each part, so a test can hold a page in flight. */
/** The sheet showing each run, if any: redrawn on every change of the run. */
private val shown = HashMap<String, Pair<MainActivity, () -> Unit>>()
@Volatile internal var runGate: ((String) -> Unit)? = null

private fun MainActivity.runDir() = File(store.root, "runs")
private fun Doc.parts(): List<Part> = pageWords().mapIndexed { i, t ->
    val head = t.lines().map { it.trim() }.firstOrNull { it.startsWith("#") }?.trimStart('#', ' ')
    Part(pageIds.getOrNull(i) ?: "p$i", "Page ${i + 1}" + (head?.let { " · $it" } ?: ""), Integer.toHexString(t.hashCode()) + ":" + t.length) }
/** Chapters by their top-level headings, numbered from 1; pages before the first heading belong to none. */
private fun Doc.chapters(): Map<Int, List<String>> { val out = LinkedHashMap<Int, MutableList<String>>(); var n = 0
    pageWords().forEachIndexed { i, t -> if (t.lines().any { it.trim().startsWith("# ") }) n++; if (n > 0) out.getOrPut(n) { ArrayList() } += pageIds.getOrNull(i) ?: "p$i" }; return out }
private fun MainActivity.sourcesNow(s: Snapshot) = store.get(s.doc)?.parts()?.associate { it.id to it.source }.orEmpty()

/** This screen is going: its runs hold its library. Each is on its file, and comes back from there paused. Those of another screen, such as the library behind Learn Folio, go on. */
internal fun MainActivity.closeRuns() { forgetRuns(); shown.values.removeAll { it.first === this } }
/** Every run of this screen is cut off from its file and forgotten, as when the app is ended. */
internal fun MainActivity.forgetRuns() { synchronized(jobs) { jobs.values.filter { it.by === this }.forEach { it.alive.set(false) }; jobs.values.removeAll { it.by === this } } }

private fun MainActivity.job(s: Snapshot): Job = synchronized(jobs) {
    jobs[s.id]?.takeIf { it.by === this }?.job ?: run {
        jobs[s.id]?.alive?.set(false)
        val alive = AtomicBoolean(true); val file = File(runDir(), "${s.id}.json"); val pool = java.util.concurrent.ThreadPoolExecutor(1, 1, 10, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }
        // A finished or stopped run needs no file: it holds words of the note, so none is left behind.
        // One that was cut off saves nothing more and says so: what cannot write its receipt must not be kept.
        Job(s, { check(alive.get()) { "its screen was closed" }; run { if (it.state == State.KEPT || it.state == State.STOPPED) { file.delete(); pool.shutdown() } else Job.write(file, it) } }, { part, _ -> runGate?.invoke(part.id)
            val d = store.get(s.doc) ?: error("the note is gone"); val text = d.parts().map { it.id }.zip(d.pageWords()).toMap()[part.id] ?: error("that page is gone")
            folio.work.Shapes.writeDeck(folio.work.Shapes.deck(text)).trim().ifBlank { "# ${folio.work.Shapes.EMPTY}" } }, pool,
            { if (alive.get()) runOnUiThread { shown[s.id]?.second?.invoke() } }).also { jobs[s.id] = Held(it, alive, this) }
    }
}

/** Turn a long note into a presentation page by page, with Pause, Stop, Change instruction and Resume. Nothing is written until Keep. */
internal fun MainActivity.presentationRun(source: Doc = doc) {
    val s = Snapshot(uid(), "Turn into a presentation", source.id, "One slide set per page, from its headings and lines", source.parts())
    Job.write(File(runDir(), "${s.id}.json"), s); showRun(s, start = true)
}

/** Unfinished runs of this library, from their files: each comes back paused and waits for the person. */
internal fun MainActivity.openRuns() = (runDir().listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f -> val s = Job.read(f) ?: return@mapNotNull null
    // Kept just before the app was killed, or its note is gone for good: nothing is left to do, so its file goes.
    if (store.get(s.doc) == null || Job.recover(s) { r -> store.get(r) != null }.state in setOf(State.KEPT, State.STOPPED)) { f.delete(); null } else s }
    .filter { store.get(it.doc)?.deleted == false }
internal fun MainActivity.unfinishedWork() {
    val open = openRuns()
    if (open.isEmpty()) return notice("No unfinished work.")
    if (open.size == 1) return showRun(open.single())
    choices("Unfinished work", open.map { s -> "${s.command} · ${store.get(s.doc)?.title} · ${s.done} of ${s.todo.size}" to { showRun(s) } })
}

private fun MainActivity.showRun(saved: Snapshot, start: Boolean = false) {
    val box = column(); val status = label("", Scale.TITLE).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
    val controls = row(); val list = column(); var draw: () -> Unit = {}
    val fromFile = !start && synchronized(jobs) { jobs[saved.id]?.by !== this }
    val snap = if (fromFile) Job.recover(saved) { r -> store.get(r) != null } else saved
    val job = job(snap); shown[snap.id] = this to { draw() }
    val title = store.get(snap.doc)?.title ?: "this note"
    draw = draw@{
        val s = job.now; val n = s.todo.size; controls.removeAllViews(); list.removeAllViews()
        val stale = if (s.state == State.REVIEW || s.state == State.PAUSED) job.stale(sourcesNow(s)) else emptyList()
        status.text = when (s.state) {
            State.RUNNING -> "Working on page ${(s.done + 1).coerceAtMost(n)} of $n"
            State.PAUSING -> "Pausing after page ${s.done + 1}…"
            State.PAUSED -> s.note.ifBlank { "Paused after ${s.done} of $n pages" }
            State.STOPPED -> "Stopped. Nothing more will be added."
            State.REVIEW -> if (s.note.isNotBlank()) s.note else if (stale.isEmpty()) "Ready to review: ${s.outputs.size} pages made" else "${stale.joinToString { it.label }} changed since ${if (stale.size == 1) "it was" else "they were"} read."
            State.KEEPING -> "Keeping…"; State.KEPT -> "Kept as a new note."
        }
        when (s.state) {
            State.RUNNING -> { controls.mount(button("Pause") { job.pause() }); controls.mount(button("Stop") { job.stop() }); controls.mount(button("Change instruction") { changeRun(job) }) }
            State.PAUSING -> controls.mount(button("Stop") { job.stop() })
            State.PAUSED -> { controls.mount(primary("Resume") { val changed = job.resume(sourcesNow(job.now)); if (changed.isNotEmpty()) notice("${changed.joinToString { it.label }} changed since ${if (changed.size == 1) "it was" else "they were"} read; reading again.") })
                controls.mount(button("Stop") { job.stop() }); controls.mount(button("Change instruction") { changeRun(job) }) }
            State.REVIEW -> { if (stale.isNotEmpty()) controls.mount(primary("Read changed pages again") { job.resume(sourcesNow(job.now)) })
                else controls.mount(primary("Keep") { keepRun(job, title) })
                controls.mount(button("Change instruction") { changeRun(job) }) }
            State.KEPT -> controls.mount(button("Open it") { s.receipt?.let(store::get)?.let { sheets.toList().forEach { d -> d.dismiss() }; open(it) } })
            else -> {}
        }
        if (s.skipped.isNotEmpty()) list.mount(label("Skipped: " + s.parts.filter { it.id in s.skipped }.joinToString { it.label }, 12, colors.soft), FILL)
        for (p in s.todo) { val o = s.output(p.id)
            val card = column().apply { background = round(colors.inset, 14); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
            card.mount(label(p.label + if (o?.edited == true) " · your words" else "", Scale.CONTROL), FILL)
            card.mount(label(o?.text?.take(600) ?: if (s.state == State.RUNNING && s.output(p.id) == null && s.todo.indexOf(p) == s.done) "Working on it…" else "Not made yet", 14, if (o == null) colors.soft else colors.ink), FILL)
            if (o != null && s.state !in setOf(State.KEPT, State.STOPPED, State.KEEPING)) card.mount(button("Edit") {
                val f = field("Slides for ${p.label}", o.text, multi = true)
                dialog("Edit ${p.label}", f, "Save") { job.edit(p.id, f.text.toString()) } }.apply { contentDescription = "Edit ${p.label}" }, FILL)
            list.mount(card, FILL); list.mount(android.view.View(this), FILL, dp(Space.S)) }
    }
    box.mount(label("“$title” · ${snap.command}", Scale.SMALL, colors.soft), FILL)
    box.mount(status, FILL); box.mount(controls, FILL); box.mount(list, FILL)
    draw()
    // The same controls by keyboard: Space pauses or resumes, Ctrl+. stops (final), I changes the instruction. They go through the same run.
    box.mount(label("Keyboard: Space pause or resume · Ctrl+. stop · I change instruction", 11, colors.soft), FILL)
    dialog(snap.command, ScrollView(this).apply { addView(box) }).setOnKeyListener { _, code, e -> runKey(job, code, e) }
    if (start) job.go()
}

/** Change instruction: read without a model, shown as a preview of what is skipped, made again and kept, applied only on the person's word. */
private fun MainActivity.changeRun(job: Job) {
    val s = job.now; val d = store.get(s.doc) ?: return; val box = column()
    val said = field("What should change?", "").apply { contentDescription = "New instruction" }
    val out = column()
    box.mount(label("For example “skip chapter 2”, “skip page 4” or “only pages 3 to 5”. Your edits stay.", 12, colors.soft), FILL); box.mount(said, FILL); box.mount(out, FILL)
    box.mount(primary("Preview") { out.removeAllViews()
        when (val r = Instruction.read(said.text.toString(), s.parts, d.chapters())) {
            is Instruction.Ask -> out.mount(label(r.question, 14, colors.accent), FILL)
            is Instruction.Scope -> { val p = job.preview(job.now.instruction, job.now.skipped + r.skipped)
                out.mount(label(buildString {
                    append(if (p.excluded.isEmpty()) "Nothing new is skipped." else "Will skip: " + p.excluded.joinToString { it.label } + ".")
                    if (p.dropped.isNotEmpty()) append("\nSlides already made for them are dropped: " + p.dropped.joinToString { it.label } + ".")
                    if (p.kept.isNotEmpty()) append("\nKept as made: " + p.kept.joinToString { it.label } + ".")
                }, 14), FILL)
                out.mount(primary("Apply") { job.change(p); sheets.lastOrNull()?.dismiss() }, FILL) }
        } }, FILL)
    dialog("Change instruction", box)
}

/** Keep writes one note, named by the run's receipt, so a second tap or a crash can never make two. */
private fun MainActivity.keepRun(job: Job, title: String) {
    val s = job.now; val d = store.get(s.doc) ?: return notice("This note is no longer here.")
    work({ job.keep(sourcesNow(s), { uid() }) { receipt, now ->
        if (store.get(receipt) == null) store.save(Doc(id = receipt, title = "Slides · $title".take(120), kind = Kind.DRAFT, project = d.project, localOnly = d.localOnly,
            text = now.todo.mapNotNull { p -> now.output(p.id)?.text }.joinToString("\n\n---\n\n") + "\n").let { folio.correct.Links.made(d, it, it.text, folio.correct.How.REVIEW, "Slide") }) } }) { ok ->
        if (!ok) { notice(job.now.note.ifBlank { "Some pages changed since they were read. Read them again before keeping." }); shown[s.id]?.second?.invoke() }
    }
}

/** Keyboard control of a run; true when the key was used. */
internal fun MainActivity.runKey(job: Job, code: Int, e: android.view.KeyEvent): Boolean {
    if (e.action != android.view.KeyEvent.ACTION_UP) return code in setOf(android.view.KeyEvent.KEYCODE_SPACE, android.view.KeyEvent.KEYCODE_PERIOD, android.view.KeyEvent.KEYCODE_I)
    val s = job.now.state
    return when {
        code == android.view.KeyEvent.KEYCODE_SPACE && s == State.RUNNING -> { job.pause(); true }
        code == android.view.KeyEvent.KEYCODE_SPACE && s == State.PAUSED -> { job.resume(sourcesNow(job.now)); true }
        code == android.view.KeyEvent.KEYCODE_PERIOD && e.isCtrlPressed -> { job.stop(); true }
        code == android.view.KeyEvent.KEYCODE_I && s in setOf(State.RUNNING, State.PAUSED, State.REVIEW) -> { changeRun(job); true }
        else -> false
    }
}
