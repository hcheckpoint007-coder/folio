package studio.folio.tablet

import android.view.Gravity
import android.widget.ScrollView
import androidx.core.content.edit
import folio.Doc
import folio.resume.CatchUps
import folio.resume.Checkpoint
import folio.resume.Lead
import org.json.JSONObject

/**
 * Catch me up, on the tablet and without a model. Two things are kept per note in this library only: where the person was when they left (page and
 * place), and the revision they last reviewed, which only moves when they say so. Opening a note never asks for a recap and never moves the baseline.
 */
private fun key(id: String) = "checkpoint.$id"

internal fun MainActivity.checkpoint(id: String): Checkpoint? = prefs.getString(key(id), null)?.let { s -> runCatching { JSONObject(s).let { j ->
    Checkpoint(id, j.optString("rev").ifBlank { null }, j.optInt("page"), if (j.has("offset")) j.getInt("offset") else null, j.optString("goal").ifBlank { null }, j.optLong("at"),
        j.optString("pageId").ifBlank { null }, j.optString("group").ifBlank { null }) } }.getOrNull() }

private fun MainActivity.keepCheckpoint(c: Checkpoint) = prefs.edit { putString(key(c.doc), JSONObject().apply {
    c.revision?.let { put("rev", it) }; put("page", c.page); c.offset?.let { put("offset", it) }; c.goal?.let { put("goal", it) }; put("at", c.at)
    c.pageId?.let { put("pageId", it) }; c.group?.let { put("group", it) } }.toString()) }

/** On leaving a note: where the person was. The baseline revision is set once, and after that only by Mark reviewed. */
internal fun MainActivity.leaveCheckpoint() {
    if (!libraryOpen || prefs.getBoolean("catchup.off", false)) return
    val d = doc; if (d.deleted) return
    val was = checkpoint(d.id); val offset = if (textMode) editor?.selectionStart else null
    val rev = was?.revision ?: runCatching { store.headId(d.id) }.getOrNull()
    // The page by its own id, and the last group of strokes written on it, so a sketch can be returned to after the pages move.
    val group = d.strokes.filter { it.page == page && it.group != null }.maxByOrNull { it.order }?.group
    keepCheckpoint(Checkpoint(d.id, rev, page, offset, was?.goal, System.currentTimeMillis(), d.pageIds.getOrNull(page), group))
}

internal fun MainActivity.catchUpAvailable(id: String) = !prefs.getBoolean("catchup.off", false) && checkpoint(id) != null

internal fun MainActivity.catchUp(id: String = doc.id) {
    val cp = checkpoint(id) ?: return notice("Nothing to catch up on yet: Folio keeps your place when you leave a note.")
    work({ val now = store.get(id) ?: error("gone"); val before = cp.revision?.let { r -> runCatching { store.history(id).firstOrNull { it.id == r }?.doc }.getOrNull() }
        // Notes this one links to, as they were when the person left and as they are now: a source that changed under a draft.
        val sources = Regex("folio://doc/([\\w-]+)").findAll(now.text).map { it.groupValues[1] }.distinct().take(12).mapNotNull { sid ->
            val src = store.get(sid)?.takeIf { !it.deleted } ?: return@mapNotNull null
            runCatching { store.history(sid).filter { it.timestamp <= cp.at }.maxByOrNull { it.timestamp }?.doc }.getOrNull() to src }.toList()
        Triple(now, before, CatchUps.of(cp, before, now, sources)) }, { notice("This note is no longer here.") }) { (now, _, c) ->
        val box = column()
        fun go(lead: Lead) = when (lead) {
            is Lead.Place -> open(now, target = lead.page) { lead.offset?.let { o -> if (textMode && o <= (editor?.text?.length ?: 0)) locateText(o, o) } }
            is Lead.Compare -> dialog("Before and after", column().apply { mount(label("Before", 12, colors.soft), FILL); mount(label(lead.before.ifBlank { "(nothing)" }, 15), FILL)
                mount(label("Now", 12, colors.soft), FILL); mount(label(lead.after.ifBlank { "(removed)" }, 15), FILL) })
            is Lead.Zoom -> open(now, target = lead.page) { zoomToGroup(lead.group) }
            is Lead.Actions -> makeChecklist(now.text, now)
            is Lead.Sum -> dialog("How it was worked out", label(lead.inputs.joinToString("\n") + "\n= " + lead.result + "\nWorked on this tablet with exact numbers. No tax, fees or occupancy are assumed."))
        }
        for (s in listOfNotNull(c.stopped, c.changed, c.next)) box.mount(button(s.text) { sheets.lastOrNull()?.dismiss(); go(s.lead) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; isAllCaps = false }, FILL)
        box.mount(label(when { !c.earlier -> "Earlier revision unavailable: showing your place only."; c.nothingChanged -> "No changes found since you last reviewed."; else -> "Suggested from: ${c.signal}." }, 12, colors.soft), FILL)
        c.next?.let { n -> box.mount(primary("Resume") { sheets.lastOrNull()?.dismiss(); go(n.lead) }, FILL) }
        // What a correction left for review: the exact fields, each still saying the old number until the person looks.
        val left = flaggedFor(now)
        if (left.isNotEmpty()) { val src = store.get(left.first().from.doc)
            val now = src?.let { folio.correct.Quantities.find(folio.correct.Links.numbers(it), left.first().from.key) }
            box.mount(label("${left.size} linked item${if (left.size == 1) "" else "s"} still need${if (left.size == 1) "s" else ""} review: " + left.joinToString { "${it.label} (${it.field.take(40)})" }, 14, colors.accent), FILL)
            if (src != null && now != null && !folio.correct.Quantities.same(now.value, left.first().from.value))
                box.mount(primary("Review them") { sheets.lastOrNull()?.dismiss(); reviewCorrection(src, left.first().from, now.value, "plan", left.map { it.id }.toSet()) }, FILL) }
        if (c.changes.isNotEmpty()) box.mount(button("See all changes (${c.changes.size})") { dialog("All changes", label(c.changes.joinToString("\n\n") { (a, b) -> "– ${a ?: "(new)"}\n+ ${b ?: "(removed)"}" })) }, FILL)
        box.mount(row().apply {
            mount(button("Mark reviewed") { val at = checkpoint(id) ?: cp; keepCheckpoint(at.copy(revision = store.headId(id) ?: at.revision)); notice("Marked reviewed. Changes from now on will be shown next time."); sheets.lastOrNull()?.dismiss() })
            mount(button("Continue here…") { val f = field("Your next step, in your words", cp.goal.orEmpty()); dialog("Continue here", f, "Keep") { keepCheckpoint((checkpoint(id) ?: cp).copy(goal = f.text.toString().trim().ifBlank { null })) } })
        }, FILL)
        box.mount(row().apply {
            mount(button("Wrong place") { sheets.lastOrNull()?.dismiss(); open(now) })
            mount(button("Forget checkpoint") { prefs.edit { remove(key(id)) }; sheets.lastOrNull()?.dismiss() })
            mount(button("Turn off") { prefs.edit { putBoolean("catchup.off", true) }; sheets.lastOrNull()?.dismiss(); notice("Catch me up is off. Resume at last position still works.") })
        }, FILL)
        dialog("Catch me up · ${now.title}", ScrollView(this).apply { addView(box) })
    }
}

/** Brings one group of strokes into view, as finding handwriting does, without saying anything about what it shows. */
internal fun MainActivity.zoomToGroup(group: String) {
    val strokes = doc.strokes.filter { it.group == group && it.page == page }
    if (strokes.isEmpty()) return notice("That drawing is no longer here.")
    val u = strokes.extent(); var tries = 0
    sheet.post(object : Runnable { override fun run() {
        if ((sheet.width == 0 || !sheet.isLaidOut) && tries++ < 20) { sheet.postDelayed(this, 16); return }
        val w = maxOf(u.width() * 1.4f, 160f); val h = maxOf(u.height() * 1.4f, 160f)
        sheet.focus(android.graphics.RectF(u.centerX() - w / 2, u.centerY() - h / 2, u.centerX() + w / 2, u.centerY() + h / 2))
    } })
}
