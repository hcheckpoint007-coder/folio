package studio.folio.tablet

import kotlin.math.max
import kotlin.math.min

/**
 * Where a note's paper may sit in its view, along one axis. All values are view pixels.
 *
 * Paper larger than the view may show up to `margin` of surround past either edge, which is enough
 * to bring a line out from under a dock. Paper smaller than the view may hang off by the same
 * amount, but never by more than half of itself, so there is always paper to write on and the
 * middle of the view is on paper whenever the paper is at least as large as the view.
 */
internal object NoteViewport {
    fun limit(offset: Float, view: Float, paper: Float, margin: Float): Float {
        if (!view.isFinite() || !paper.isFinite() || view <= 0f || paper <= 0f) return 0f
        val spare = view - paper
        val room = min(min(if (margin.isFinite()) max(0f, margin) else 0f, view * .2f), paper * .5f)
        return if (offset.isFinite()) offset.coerceIn(min(spare, 0f) - room, max(spare, 0f) + room) else spare / 2
    }
}
