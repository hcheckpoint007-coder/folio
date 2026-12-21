package studio.folio.tablet

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import androidx.core.view.ViewCompat
import folio.*
import folio.research.*
import java.text.DateFormat
import java.util.Date
import studio.folio.tablet.EvidencePanel.Step

/** How a sentence or a calculated line came to say what it says, read from the versions this note already has. */
internal fun MainActivity.sentencePast() {
    val at = editor?.selectionStart?.takeIf { it >= 0 } ?: run { notice("Put the cursor in a sentence first."); return }
    saved { showEvidence { past(Step.Past(doc.id, at, null, null)) } }
}

internal fun EvidencePanel.past(next: Step.Past) { step = next; tale = null; load { read(next) } }

private fun EvidencePanel.read(s: Step.Past) {
    val visit = visit; val docs = docs; val view = view; val app = host
    app.work({ val history = app.store.history(s.doc); val head = app.store.headId(s.doc)
        if (s.line != null) story(history, head, s.line, docs, view) { app.store.history(it) } else story(history, head, s.at, docs, view) { app.store.history(it) }
    }, { if (visit == this.visit && step === s) { tale = s to null; draw() } }, long = true) { if (visit == this.visit && step === s) { tale = s to it; draw() } }
}

internal fun EvidencePanel.drawPast(s: Step.Past) {
    s.back?.let { back(it) }
    val told = tale?.takeIf { it.first === s }; val t = told?.second
    if (told == null) { text("Reading the earlier versions of this note\u2026", shade = colors.soft); return }
    if (t == null) { text("Put the cursor in a sentence, and choose this again.", shade = colors.soft); return }
    text("\u201c${t.words}\u201d", 18, serif = true)
    // What is true today stands apart from what was written then.
    if (t.doubts.isEmpty()) text(if (s.line != null) "Today: nothing it rests on has changed." else if (t.moments.any { it.sources.isNotEmpty() }) "Today: nothing Folio checks speaks against it." else "Today: it names no source.", 14, colors.soft, top = 8)
    else { section("Today"); for (d in t.doubts) text(d, 15, colors.warn, top = 4) }
    section("How it came to this")
    val day = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    for (m in t.moments) {
        content.mount(View(host).apply { setBackgroundColor(colors.rule) }, FILL, 1)
        val date = if (m.turn == Turn.KEPT) DateFormat.getDateInstance().format(Date(m.at)) else if (m.at == 0L) "" else day.format(Date(m.at))
        text(SpannableStringBuilder(m.turn.title).apply { setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); if (date.isNotEmpty()) append("   $date"); if (m.arrived) append(", from another device") }, 13, colors.soft, top = 12).apply { ViewCompat.setAccessibilityHeading(this, true) }
        when (m.turn) {
            Turn.SOURCED, Turn.UNSOURCED -> Unit
            Turn.WRITTEN, Turn.CONFIRMED, Turn.KEPT -> text(m.now, 16, serif = true)
            else -> { if (m.was.isNotEmpty()) text(SpannableStringBuilder(m.was).apply { setSpan(StrikethroughSpan(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }, 15, colors.soft, true).apply { contentDescription = "Before: ${m.was}" }; text(m.now, 16, serif = true).apply { contentDescription = "After: ${m.now}" } }
        }
        if (m.turn == Turn.WRITTEN && m.sources.isEmpty()) text("Without a source.", 13, colors.soft)
        for (b in m.sources) { if (b.quote.isNotEmpty() && m.turn != Turn.EDITION) text("\u201c${b.quote}\u201d", 14, colors.ink, true, top = 4); text(b.place, 13, colors.soft) }
        m.version?.takeIf { it != t.head }?.let { v -> content.mount(host.button("See the note as it was") { host.asItWas(s.doc, v) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(0, 0, dp(12), 0); contentDescription = "See the note as it was: ${m.turn.title}, $date" }) }
    }
    if (t.cut) text("This note has more versions than are read here. Earlier ones are under History and recovery.", 13, colors.soft, top = 14)
    if (s.line == null) text("Earlier words are found by how alike they are and by their sources.", 13, colors.soft, top = 14)
}

private fun MainActivity.asItWas(id: String, version: String) {
    if (doc.id != id) return work({ store.get(id) }) { it?.let { d -> open(d); asItWas(id, version) } }
    work({ store.headIds(id) to store.history(id).first { it.id == version } }, { notice("This version cannot be read.") }) { (heads, r) -> compareWithNow(doc, heads, r) }
}
