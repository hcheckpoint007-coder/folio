package folio

/** How much paper one printed page holds, in the units handwriting is kept in. */
const val SHEET = 1024f

private fun Stroke.reach(): ClosedFloatingPointRange<Float>? {
    var low = Float.POSITIVE_INFINITY; var high = Float.NEGATIVE_INFINITY
    fun add(y: Float, pad: Float) { if (y.isFinite()) { low = minOf(low, (y - pad) * scale + dy); high = maxOf(high, (y + pad) * scale + dy) } }
    for (o in outlines) for (p in o) add(p.y, 0f); if (low > high) for (p in samples) add(p.y, width)
    return if (low <= high) low..high else null
}

/**
 * A handwritten page is as long as what is on it, and never shorter than a sheet. Nothing is stored for this: every device
 * works out the same length from the same ink, and a note from before this reads as it always did.
 */
fun Doc.depth(page: Int): Float = if (kind != Kind.NOTE || pdfHash != null) SHEET
    else strokes.asSequence().filter { it.page == page }.mapNotNull { it.reach()?.endInclusive }.maxOrNull()?.let { if (it <= SHEET) SHEET else (kotlin.math.ceil((it + 48f) / 64f) * 64f) } ?: SHEET

/** Where a long page is divided to be printed: every sheet or a little before it, between two lines of writing wherever there is room to. */
fun Doc.sheets(page: Int): List<ClosedFloatingPointRange<Float>> {
    val end = depth(page); if (end <= SHEET) return listOf(0f..SHEET)
    val marks = strokes.filter { it.page == page }.mapNotNull { it.reach() }.sortedBy { it.start }
    val out = mutableListOf<ClosedFloatingPointRange<Float>>(); var top = 0f
    while (end - top > SHEET) {
        val limit = top + SHEET; var cut = limit; var clear = -1f
        // The widest gap in the last third of the sheet; a drawing taller than that is cut where the paper ends.
        var y = top + SHEET * .66f
        for (m in marks) { if (m.endInclusive < y) continue; if (m.start >= limit) break
            if (m.start > y && m.start - y > clear) { clear = m.start - y; cut = (m.start + y) / 2 }; y = maxOf(y, m.endInclusive) }
        if (y < limit && limit - y > clear) cut = limit
        out += top..cut; top = cut
    }
    return out + listOf(top..end)
}

/** What is written on one printed sheet of a long page. A stroke that crosses the cut is on both. */
fun Doc.inkOn(page: Int, sheet: ClosedFloatingPointRange<Float>): List<Stroke> = strokes.filter { s -> s.page == page && (s.reach()?.let { it.start < sheet.endInclusive && it.endInclusive > sheet.start } ?: true) }
