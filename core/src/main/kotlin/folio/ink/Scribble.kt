package folio.ink

import folio.Point
import folio.Stroke
import folio.Tool
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Recognises a deliberate scribble drawn over earlier handwriting, so the person can be offered
 * to erase what it covers. Deliberately conservative: anything it is unsure of stays ink.
 *
 * A candidate must go back and forth along its own main direction at least six times, each pass
 * spanning most of its length, with a path several times longer than it is wide. Every stroke it
 * offers to erase was written before it, lies almost entirely inside the area the scribble covers,
 * is smaller than that area and is not part of a group that would be left half erased. Underlines,
 * strike-throughs, crossed letters, equations, graphs, hatching, coils and shading of empty paper
 * or of a whole shape do not qualify. Nothing here runs while the pen is down.
 */
object Scribble {
    data class Candidate(val scribble: String, val targets: Set<String>)

    const val MIN_PASSES = 6
    private const val MIN_SAMPLES = 24
    private const val MIN_LENGTH = 12f

    /** The back-and-forth passes along the main direction, as lengths in page units. */
    internal fun passes(points: List<Point>): Pair<List<Float>, Float> {
        if (points.size < 3) return emptyList<Float>() to 0f
        val mx = points.map { it.x }.average().toFloat()
        val my = points.map { it.y }.average().toFloat()
        var xx = 0.0; var yy = 0.0; var xy = 0.0
        for (p in points) {
            val dx = p.x - mx; val dy = p.y - my
            xx += dx * dx; yy += dy * dy; xy += dx * dy
        }
        val angle = 0.5 * atan2(2 * xy, xx - yy)
        val ux = cos(angle).toFloat(); val uy = sin(angle).toFloat()
        val along = points.map { it.x * ux + it.y * uy }
        val extent = along.max() - along.min()
        if (extent < MIN_LENGTH) return emptyList<Float>() to extent
        val hysteresis = .15f * extent
        val legs = mutableListOf<Float>()
        var direction = 0
        var turn = along.first()
        var far = along.first()
        for (u in along) {
            when (direction) {
                0 -> if (abs(u - turn) >= hysteresis) { direction = if (u > turn) 1 else -1; far = u }
                1 -> if (u > far) far = u else if (far - u >= hysteresis) {
                    legs.add(far - turn); turn = far; far = u; direction = -1
                }
                else -> if (u < far) far = u else if (u - far >= hysteresis) {
                    legs.add(turn - far); turn = far; far = u; direction = 1
                }
            }
        }
        if (direction != 0) legs.add(abs(far - turn))
        return legs to extent
    }

    private fun cross(o: Point, a: Point, b: Point) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    internal fun hull(points: List<Point>): List<Point> {
        val sorted = points.distinct().sortedWith(compareBy<Point> { it.x }.thenBy { it.y })
        if (sorted.size < 3) return sorted
        val lower = mutableListOf<Point>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.lastIndex)
            lower.add(p)
        }
        val upper = mutableListOf<Point>()
        for (p in sorted.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.lastIndex)
            upper.add(p)
        }
        return lower.dropLast(1) + upper.dropLast(1)
    }

    private fun inside(hull: List<Point>, p: Point): Boolean {
        if (hull.size < 3) return false
        for (i in hull.indices) if (cross(hull[i], hull[(i + 1) % hull.size], p) < 0) return false
        return true
    }

    private fun area(hull: List<Point>): Float {
        var sum = 0f
        for (i in hull.indices) {
            val a = hull[i]; val b = hull[(i + 1) % hull.size]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }

    /** `page` is every stroke on the scribble's page; the scribble itself may be among them. */
    fun candidate(scribble: Stroke, page: List<Stroke>): Candidate? {
        if (scribble.tool == Tool.HIGHLIGHTER || scribble.samples.size < MIN_SAMPLES) return null
        val points = scribble.pagePoints()
        val (legs, extent) = passes(points)
        if (legs.size < MIN_PASSES || legs.count { it >= .5f * extent } < MIN_PASSES) return null
        var length = 0f
        for (i in 1 until points.size) length += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        if (length < 4.5f * extent) return null
        val shape = hull(points)
        val covered = area(shape)
        val box = scribble.box() ?: return null
        if (covered <= 0f) return null
        val reach = box.grown(.06f * extent)
        val eligible = page.filter {
            it.id != scribble.id && it.page == scribble.page && it.order < scribble.order && it.samples.isNotEmpty()
        }
        val targets = eligible.filter { stroke ->
            val b = stroke.box() ?: return@filter false
            if (!reach.contains(b) || b.area > .85f * box.area) return@filter false
            val inks = stroke.pagePoints()
            inks.count { inside(shape, it) } >= .8f * inks.size
        }.toMutableList()
        // Never leave a group half erased.
        val chosen = targets.mapTo(HashSet()) { it.id }
        val partial = eligible.filter { it.group != null && it.id !in chosen }.mapNotNullTo(HashSet()) { it.group }
        targets.removeAll { it.group != null && it.group in partial }
        if (targets.isEmpty()) return null
        // The scribble must be over the ink it would erase, not over empty paper with a stray mark.
        val union = targets.mapNotNull { it.box() }.reduce(Box::union)
        if (union.area < .35f * covered) return null
        return Candidate(scribble.id, targets.mapTo(LinkedHashSet()) { it.id })
    }
}
