package studio.folio.tablet

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.edit
import folio.Doc
import folio.Kind
import folio.ink.Scribble

/** Off unless the person turns it on in Writing and appearance. */
internal val MainActivity.scribbleErase get() = prefs.getBoolean("scribbleErase", false)

internal fun MainActivity.toggleScribbleErase() {
    val on = !scribbleErase
    prefs.edit { putBoolean("scribbleErase", on) }
    notice(if (on) "Scribbling over writing now offers to erase it. Nothing is erased until you choose Erase."
        else "Scribble to erase is off. Scribbles stay as ink.")
}

// Found by tag, so no view outlives its window.
private const val OFFER = "scribble-offer"

internal fun MainActivity.dismissScribbleOffer() {
    panel.findViewWithTag<View>(OFFER)?.let { panel.removeView(it) }
}

/**
 * Called after an edit has been saved. When it added one stroke that is a confident scribble over
 * earlier handwriting, offers to erase what it covers. The stroke is already ink and stays ink
 * unless the person confirms, so live writing is never delayed and a refusal costs nothing.
 */
internal fun MainActivity.considerScribble(before: Doc, after: Doc) {
    // Writing on answers an open offer with "keep".
    if (after.strokes.size > before.strokes.size && pageReady && panel.findViewWithTag<View>(OFFER) != null) {
        // Clear only what Show selected, never a selection the person made.
        (panel.findViewWithTag<View>(OFFER)?.getTag(R.id.scribble_targets) as? Set<*>)?.let { if (sheet.selected == it) sheet.selected = emptySet() }
        dismissScribbleOffer()
    }
    if (!scribbleErase || textMode || after.id != before.id || after.kind == Kind.PDF) return
    val known = before.strokes.mapTo(HashSet()) { it.id }
    val added = after.strokes.filter { it.id !in known }
    if (added.size != 1 || after.strokes.size != before.strokes.size + 1) return
    val stroke = added.single()
    val candidate = Scribble.candidate(stroke, after.strokes.filter { it.page == stroke.page }) ?: return
    dismissScribbleOffer()
    val targets = after.strokes.filter { it.id in candidate.targets }
    val transcribed = targets.any { it.transcript.isNotBlank() }
    val question = label("Erase ${targets.size} ${if (targets.size == 1) "stroke" else "strokes"} under this scribble?", 15).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(dp(4), dp(8), dp(4), 0)
    }
    val actions = row().apply { gravity = Gravity.CENTER_VERTICAL }
    val chip = column().apply {
        tag = OFFER
        setTag(R.id.scribble_targets, candidate.targets)
        background = round(colors.surface, 16, colors.rule)
        elevation = dp(4).toFloat()
        setPadding(dp(12), 0, dp(4), dp(2))
        accessibilityPaneTitle = "Scribble to erase"
        mount(question)
        mount(actions)
    }
    actions.apply {
        mount(button("Show") {
            // The person sees exactly what would go before anything goes.
            sheet.selected = candidate.targets
            question.text = "Selected ink and the scribble will be erased if you choose Erase."
        })
        mount(button("Erase", true) {
            dismissScribbleOffer()
            sheet.selected = emptySet()
            val current = doc
            // Only if the page still holds this scribble and every stroke it covers, unchanged.
            val still = current.id == after.id && current.strokes.any { it == stroke } &&
                targets.all { t -> current.strokes.any { it == t } }
            if (!still) { notice("The page changed. Nothing was erased."); return@button }
            val gone = candidate.targets + stroke.id
            edit(current.copy(strokes = current.strokes.filterNot { it.id in gone }))
            notice(if (transcribed) "Erased, with its transcription. Undo restores both." else "Erased. Undo restores it.")
        })
        mount(button("Keep scribble") { sheet.selected = emptySet(); dismissScribbleOffer() })
    }
    // No timer: the offer stays until it is answered or the next stroke is written, and unanswered
    // the scribble simply stays ink.
    panel.addView(chip, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
        topMargin = belowTopBar()
    })
    chip.minimumHeight = dp(52)
    chip.post { if (chip.width > panel.width - dp(24)) chip.layoutParams = (chip.layoutParams as FrameLayout.LayoutParams).apply { width = panel.width - dp(24) } }
}
