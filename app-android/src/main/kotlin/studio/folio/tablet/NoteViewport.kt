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
    /** The furthest the paper can hang off to the left or above with nothing lying over the view. */
    fun lowest(view: Float, paper: Float, margin: Float): Float = if (view <= 0f || paper <= 0f) 0f else min(view - paper, 0f) - min(min(max(0f, margin), view * .2f), paper * .5f)
    /** [covered] is the far part of the view that something lies over. What is under it can be brought out from there. */
    fun limit(offset: Float, view: Float, paper: Float, margin: Float, covered: Float = 0f): Float {
        if (!view.isFinite() || !paper.isFinite() || view <= 0f || paper <= 0f) return 0f
        val spare = view - paper
        val room = min(min(if (margin.isFinite()) max(0f, margin) else 0f, view * .2f), paper * .5f)
        return if (offset.isFinite()) offset.coerceIn(min(spare - covered.coerceIn(0f, view), 0f) - room, max(spare, 0f) + room) else spare / 2
    }
}
