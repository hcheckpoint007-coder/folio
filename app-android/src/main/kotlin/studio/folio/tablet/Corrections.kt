package studio.folio.tablet

import android.widget.CheckBox
import android.widget.ScrollView
import folio.Doc
import folio.correct.Anchor
import folio.correct.Correcting
import folio.correct.Links
import folio.correct.Quantities
import folio.correct.Ripple
import folio.correct.Said
import folio.correct.Use
import folio.correct.UseBook
import java.io.File

/** What is kept beside the notes: only the record that takes the last correction back. The links themselves stand on their notes. */
internal val MainActivity.useBook get() = UseBook(File(store.root, "links/uses.json"))
private fun MainActivity.noteNow(id: String): Doc? = if (id == doc.id) doc else store.get(id)
internal val MainActivity.correcting get() = Correcting(::noteNow, { (store.linked() + doc).distinctBy { it.id } }, useBook)
internal fun MainActivity.links(): List<Use> { moveOldLinks(); return correcting.links() }
/** Once: links that 3.3 to 3.5 kept in a file go onto their notes. */
private fun MainActivity.moveOldLinks() { if (useBook.all().isEmpty()) return
    for (d in correcting.moveOld()) if (d.id == doc.id) edit(d) else store.save(d); useBook.retire() }

/** Work out a written plan's total (“15 copies at ₹8 each”) into the note, linked so a corrected quantity or price recalculates it. */
internal fun MainActivity.workOutTotal(source: Doc = doc) { val made = try { Links.total(source) } catch (e: Said) { return notice(e.message!!) }
    if (source.id == doc.id) edit(made) else work({ store.save(made) }) {}; notice(made.text.trimEnd().lines().last()) }

/**
 * Correct a number: choose it, say whether the reading was wrong, the plan changed, or it is only a what-if, then review every linked use before
 * anything changes. Only links Folio recorded are followed; the same number written elsewhere stays as it is.
 */
internal fun MainActivity.correctNumber(source: Doc = doc) {
    val text = Links.numbers(source); val qs = Quantities.of(text); val uses = links()
    if (qs.isEmpty()) return notice("There is no number on this page to correct.")
    val box = column()
    box.mount(label("Choose the number to correct. Only what Folio made from it is offered for change.", Scale.SMALL, colors.soft), FILL)
    for (q in qs) { val n = uses.count { it.from.doc == source.id && it.from.key == q.key }
        box.mount(button("${q.value}  ·  “${q.text.trim().take(60)}”" + if (n > 0) "  ·  $n linked" else "") { sheets.lastOrNull()?.dismiss(); correctOne(source, q) }
            .apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL; contentDescription = "Correct ${q.value} in ${q.text.trim()}" }, FILL) }
    dialog("Correct a number", ScrollView(this).apply { addView(box) })
}

private fun MainActivity.correctOne(source: Doc, q: Quantities.Q) {
    val ink = Links.inInk(source, q.line); val box = column()
    box.mount(label("“${q.text.trim()}”" + if (ink) "\nAs read from your handwriting. The ink stays as you wrote it." else "", Scale.TITLE), FILL)
    val value = field("Correct value", q.value).apply {
        // A comma is let in, so that it can be asked about. The keyboard's own filter would drop it and make 1250 of “12,50”.
        keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,")
        setRawInputType(android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL); contentDescription = "Correct value" }
    box.mount(value, FILL)
    fun go(kind: String) { val v = value.text.toString().trim()
        if (Quantities.tokens(v).singleOrNull()?.value != v) return notice("Write one number, like 12.")
        if (Quantities.twoWays(q, v)) return notice("“$v” can be read two ways. Write it like 12.50.")
        if (Quantities.same(v, q.value)) return notice("That is the number already written.")
        sheets.lastOrNull()?.dismiss(); reviewCorrection(source, Anchor(source.id, q.key, q.value), v, kind) }
    box.mount(row().apply {
        if (ink) mount(primary("Fix the reading") { go("reading") }) else mount(primary("Change the plan") { go("plan") })
        mount(button("Try a different value") { go("what-if") })
    }, FILL)
    box.mount(label(if (ink) "Fix the reading corrects how Folio read it. Try a different value only shows what would change." else "Change the plan rewrites this line; history keeps the old one. Try a different value only shows what would change.", 12, colors.soft), FILL)
    dialog("Correct ${q.value}", box)
}

internal fun MainActivity.reviewCorrection(source: Doc, anchor: Anchor, value: String, kind: String, only: Set<String>? = null) {
    links(); val (plan, gone, others) = correcting.review(source, anchor, value, only)
    val chosen = plan.changes.filter { !it.needsReview }.map { it.use.id }.toMutableSet()
    val box = column(); val whatIf = kind == "what-if"
    val head = if (plan.changes.isEmpty()) "Nothing Folio made uses this number." else "${plan.changes.size} linked use${if (plan.changes.size == 1) "" else "s"} · Review changes"
    box.mount(label(if (whatIf) "If it were $value: $head" else head, Scale.TITLE), FILL)
    box.mount(label("${anchor.value} → $value" + (if (others > 0) " · the other ${anchor.value}${if (others > 1) "s" else ""} on this page ${if (others > 1) "are" else "is"} not linked and stay${if (others > 1) "" else "s"} as written" else ""), Scale.SMALL, colors.soft), FILL)
    if (gone > 0) box.mount(label("$gone earlier use${if (gone == 1) " is" else "s are"} no longer there or no longer match, so not shown.", 12, colors.accent), FILL)
    if (plan.cycle) box.mount(label("Some links lead back to themselves; each use is shown once.", 12, colors.accent), FILL)
    // Worked-out changes first (a recalculated total, a row that copies the number), wording to review after.
    for (c in plan.changes.sortedBy { it.needsReview }) {
        val card = column().apply { background = round(colors.inset, 14); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
        val target = store.get(c.use.doc)
        card.mount(row().apply {
            if (!whatIf) mount(CheckBox(this@reviewCorrection).apply { isChecked = c.use.id in chosen; contentDescription = "Keep the change to ${c.use.label}"
                setOnCheckedChangeListener { _, on -> if (on) chosen += c.use.id else chosen -= c.use.id } })
            mount(label(c.use.label + (target?.let { if (it.id == source.id) " · this note" else " · ${it.title}" } ?: ""), Scale.CONTROL), 0, WRAP, 1f)
        }, FILL)
        fun shown(t: String) = t.trim().removePrefix("- [ ] ").removePrefix("- [x] ").removePrefix("- ")
        card.mount(label("Was: ${shown(c.oldField)}", 14, colors.soft), FILL); card.mount(label("Now: ${shown(c.newField)}", 15), FILL)
        card.mount(label(c.reason + if (c.needsReview) " Left unticked: it stays flagged until you look." else "", 12, if (c.needsReview) colors.accent else colors.soft), FILL)
        if (target != null) card.mount(button("Open where it is") { sheets.toList().forEach { it.dismiss() }; open(target) }.apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL }, FILL)
        box.mount(card, FILL); box.mount(android.view.View(this), FILL, dp(Space.S))
    }
    if (whatIf) { box.mount(label("Nothing has changed. This was only a what-if.", 12, colors.soft), FILL); dialog("Try a different value", ScrollView(this).apply { addView(box) }); return }
    box.mount(label("Undo takes back the corrected number and every change you keep here, as one step.", 12, colors.soft), FILL)
    box.mount(primary("Keep selected") { keepCorrection(source, anchor, value, kind, plan, chosen.toSet(), only) }, FILL)
    dialog("Correct ${anchor.value} to $value", ScrollView(this).apply { addView(box) })
}

/** Keeps the chosen changes: every note is read again and checked, then all are saved, this one as an edit so the ordinary Undo knows it. */
private fun MainActivity.keepCorrection(source: Doc, anchor: Anchor, value: String, kind: String, plan: Ripple.Plan, chosen: Set<String>, only: Set<String>?) {
    val done = try { correcting.keep(plan, chosen) } catch (e: Correcting.Stale) { sheets.lastOrNull()?.dismiss(); notice(e.message!!); return noteNow(source.id)?.let { reviewCorrection(it, anchor, value, kind, only) } ?: Unit }
        catch (e: Said) { sheets.lastOrNull()?.dismiss(); return notice(e.message!!) }
    val here = doc.id; val others = done.notes.filter { it.id != here }
    // The other notes go in one step of the library, each on the revision just checked, so either all are written or none.
    work({ if (others.isNotEmpty()) store.save(others.map { it to (store.get(it.id) ?: error("gone")) }) }, { sheets.lastOrNull()?.dismiss(); notice("Could not save the linked notes. Nothing was changed.") }) {
        done.notes.firstOrNull { it.id == here }?.let { if (doc.id == here) edit(it) }
        useBook.keep(done.kept); sheets.lastOrNull()?.dismiss()
        val kept = done.kept.changes.size; val left = plan.changes.size - kept; val box = column()
        box.mount(label("${anchor.value} is now $value. Kept $kept change${if (kept == 1) "" else "s"}" + if (left > 0) "; $left left flagged for review. Catch me up brings them back." else ".", Scale.TITLE), FILL)
        box.mount(primary("Undo") { undoCorrection() }, FILL)
        dialog("Corrected", box)
    }
}

/** Takes back the last kept correction, also after a restart: the number, the kept changes and their links, leaving any writing made since. */
internal fun MainActivity.undoCorrection() {
    val (notes, missed) = try { correcting.undo() } catch (e: Said) { return notice(e.message!!) }
    val others = notes.filter { it.id != doc.id }
    work({ if (others.isNotEmpty()) store.save(others.map { it to (store.get(it.id) ?: error("gone")) }) }, { notice("Could not save the linked notes. Nothing was taken back.") }) {
        notes.firstOrNull { it.id == doc.id }?.let(::edit); useBook.keep(null); sheets.lastOrNull()?.dismiss()
        notice(if (missed.isEmpty()) "Taken back." else "Taken back, except ${missed.size} line${if (missed.size == 1) "" else "s"} written over since.")
    }
}

/** Uses left for review after a correction of [d]'s numbers, for Catch me up. */
internal fun MainActivity.flaggedFor(d: Doc) = links().let { correcting.flagged(d) }
