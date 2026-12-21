package studio.folio.tablet

import android.widget.CheckBox
import android.widget.ScrollView
import folio.Doc
import folio.study.FollowUp

/** Change cards already made, by asking once: the request is read without a model, contradictions are asked about, each field can be refused. */
internal fun MainActivity.changeCards(source: Doc = doc) {
    if (FollowUp.blocks(source.text).second.isEmpty()) return notice("This note has no cards. Open a deck saved from Flashcards.")
    val box = column(); val said = field("What should change?", "").apply { contentDescription = "What should change" }
    box.mount(label("For example “make these cards shorter, keep the formula, change just the second answer”.", 12, colors.soft), FILL)
    box.mount(said, FILL); box.mount(primary("Show the changes") { sheets.lastOrNull()?.dismiss(); proposeCards(source.id, said.text.toString(), null) }, FILL)
    dialog("Change these cards", box)
}

private fun MainActivity.proposeCards(id: String, request: String, answerOnly: Boolean?) {
    val now = (if (doc.id == id) doc else store.get(id)) ?: return notice("This deck is no longer here.")
    when (val p = FollowUp.plan(now.text, request, answerOnly)) {
        is FollowUp.Unclear -> notice(p.question).also { dialog("Change these cards", label(p.question)) }
        is FollowUp.Ask -> dialog("One question first", column().apply {
            mount(label(p.question, Scale.TITLE), FILL)
            mount(primary(p.choices.first()) { sheets.lastOrNull()?.dismiss(); proposeCards(id, request, true) }, FILL)
            mount(button(p.choices.last()) { sheets.lastOrNull()?.dismiss() }, FILL) })
        is FollowUp.Edits -> {
            val box = column(); val chosen = p.edits.toMutableSet()
            box.mount(label(if (p.edits.isEmpty()) "Nothing would change." else "${p.edits.size} field${if (p.edits.size == 1) "" else "s"} would change. Untick any you want left as they are.", Scale.TITLE), FILL)
            for (e in p.edits) {
                val card = column().apply { background = round(colors.inset, 14); setPadding(dp(Space.M), dp(Space.S), dp(Space.M), dp(Space.S)) }
                card.mount(row().apply { mount(CheckBox(this@proposeCards).apply { isChecked = true; contentDescription = "Change ${e.field.label}"
                    setOnCheckedChangeListener { _, on -> if (on) chosen += e else chosen -= e } }); mount(label(e.field.label, Scale.CONTROL), 0, WRAP, 1f) }, FILL)
                card.mount(label("Was: ${e.old}", 14, colors.soft), FILL); card.mount(label("Now: ${e.new}", 15), FILL)
                box.mount(card, FILL); box.mount(android.view.View(this), FILL, dp(Space.S))
            }
            if (p.kept.isNotEmpty()) box.mount(label("Left as they are: " + p.kept.joinToString(), 12, colors.soft), FILL)
            if (p.edits.isNotEmpty()) box.mount(primary("Keep selected") {
                // The deck must still be open and unchanged since the changes were shown; otherwise nothing is applied and nothing is resent.
                if (doc.id != id) { sheets.lastOrNull()?.dismiss(); dialog("Nothing was changed", label("You are now in another note. Open the deck and ask again.")); return@primary }
                val out = FollowUp.apply(doc.text, chosen.toList())
                    ?: run { sheets.lastOrNull()?.dismiss(); dialog("Nothing was changed", label("These cards changed after the changes were shown. Show the changes again.")); return@primary }
                edit(doc.copy(text = out)); sheets.lastOrNull()?.dismiss(); notice("Changed ${chosen.size} field${if (chosen.size == 1) "" else "s"}. Undo takes them back.")
            }, FILL)
            dialog("Change these cards", ScrollView(this).apply { addView(box) })
        }
    }
}
