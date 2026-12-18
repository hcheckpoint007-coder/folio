package folio.ink

import folio.Stroke
import kotlin.math.max
import kotlin.math.min

/**
 * Opens or closes space between handwritten lines by moving whole strokes vertically.
 *
 * Nothing is reflowed, cropped or redrawn: each moved stroke keeps its samples, pressure, id,
 * group, link and transcript, and only its vertical offset changes, so one edit undoes it exactly.
 * A plan that would leave the page or bring ink into contact with ink that stays is reported and
 * cannot be applied. Callers must not offer this on PDF pages, whose ink annotates fixed text.
 */
object MakeRoom {
    enum class Scope {
        /** The selection and every stroke whose top is at or below the selection's top. */
        SELECTION_AND_BELOW,
        /** Only the selected strokes (and the rest of their groups). */
        SELECTION_ONLY
    }

    data class Plan(
        /** Page units. Positive opens space above the moved ink, negative closes it. */
        val delta: Float,
        /** The line where the space opens: the top of the selection. */
        val cut: Float,
        val moved: Set<String>,
        /** Strokes that cross the line and stay where they are. Shown, never split. */
        val crossing: Set<String>,
        /** Strokes, moved or not, that would come into contact that were apart before. */
        val collisions: Set<String>,
        /** Moved strokes that would leave a finite page. */
        val overflow: Set<String>
    ) {
        val possible get() = moved.isNotEmpty() && delta != 0f && collisions.isEmpty() && overflow.isEmpty()
    }

    private const val EDGE = .5f

    private fun movedSet(onPage: List<Stroke>, boxes: Map<String, Box>, selected: Set<String>, scope: Scope): Pair<Float, Set<String>>? {
        val chosen = onPage.filter { it.id in selected }
        val chosenBoxes = chosen.mapNotNull { boxes[it.id] }
        if (chosenBoxes.isEmpty()) return null
        val cut = chosenBoxes.minOf { it.top }
        // Letters on the selected line reach a little above or below one another. Take the line
        // along with the selection: a fraction of a typical letter's height, never a whole line.
        val heights = chosenBoxes.map { it.height }.sorted()
        val tolerance = max(EDGE, .35f * heights[heights.size / 2])
        val moved = chosen.mapTo(HashSet()) { it.id }
        if (scope == Scope.SELECTION_AND_BELOW) for (s in onPage) {
            val b = boxes[s.id] ?: continue
            if (b.top >= cut - tolerance) moved.add(s.id)
        }
        // A group moves whole or not at all.
        val groups = onPage.groupBy { it.group }.filterKeys { it != null }
        var grew = true
        while (grew) {
            grew = false
            for ((_, members) in groups) {
                if (members.any { it.id in moved } && members.any { it.id !in moved }) {
                    members.forEach { moved.add(it.id) }
                    grew = true
                }
            }
        }
        return cut to moved
    }

    /**
     * `spacing` is the clearance two strokes must keep, in page units. `pageHeight` is null for
     * an unbounded canvas.
     */
    fun plan(
        strokes: List<Stroke>, page: Int, selected: Set<String>, delta: Float, scope: Scope,
        pageHeight: Float?, spacing: Float = 1f
    ): Plan {
        val onPage = strokes.filter { it.page == page }
        val boxes = onPage.mapNotNull { s -> s.box()?.let { s.id to it } }.toMap()
        val (cut, moved) = movedSet(onPage, boxes, selected, scope)
            ?: return Plan(delta, 0f, emptySet(), emptySet(), emptySet(), emptySet())
        val still = onPage.filter { it.id !in moved }.mapNotNull { s -> boxes[s.id]?.let { s.id to it } }
        val crossing = if (scope == Scope.SELECTION_AND_BELOW)
            still.filter { (_, b) -> b.top < cut - EDGE && b.bottom > cut + EDGE }.mapTo(LinkedHashSet()) { it.first }
        else emptySet()
        val overflow = LinkedHashSet<String>()
        val collisions = LinkedHashSet<String>()
        for (id in moved) {
            val before = boxes[id] ?: continue
            val after = before.shifted(delta)
            if (pageHeight != null && (after.top < 0f || after.bottom > pageHeight)) overflow.add(id)
            for ((other, b) in still) {
                if (after.near(b, spacing) && !before.near(b, spacing)) {
                    collisions.add(id); collisions.add(other)
                }
            }
        }
        return Plan(delta, cut, moved, crossing, collisions, overflow)
    }

    /** Moves exactly the planned strokes. Throws if the plan cannot be applied. */
    fun apply(strokes: List<Stroke>, plan: Plan): List<Stroke> {
        require(plan.possible) { "This change would move ink off the page or onto other ink." }
        return strokes.map { if (it.id in plan.moved) it.copy(dy = it.dy + plan.delta) else it }
    }

    /** How far the moved ink can rise before it would touch ink above it or the top of the page. */
    fun closable(
        strokes: List<Stroke>, page: Int, selected: Set<String>, scope: Scope, finite: Boolean, spacing: Float = 1f
    ): Float {
        val onPage = strokes.filter { it.page == page }
        val boxes = onPage.mapNotNull { s -> s.box()?.let { s.id to it } }.toMap()
        val (_, moved) = movedSet(onPage, boxes, selected, scope) ?: return 0f
        val movedBoxes = moved.mapNotNull { boxes[it] }
        if (movedBoxes.isEmpty()) return 0f
        var room = if (finite) movedBoxes.minOf { it.top } else Float.MAX_VALUE
        for ((id, b) in boxes) {
            if (id in moved) continue
            for (m in movedBoxes) {
                // Contact that already exists is not new contact; plan() treats it the same way.
                if (m.near(b, spacing)) continue
                val sideBySide = m.left < b.right + spacing && b.left < m.right + spacing
                if (sideBySide && b.bottom <= m.top) room = min(room, m.top - b.bottom - spacing)
            }
        }
        return if (room == Float.MAX_VALUE) 0f else max(0f, room)
    }
}
