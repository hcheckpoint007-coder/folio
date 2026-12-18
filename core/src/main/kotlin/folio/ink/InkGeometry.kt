package folio.ink

import folio.Point
import folio.Stroke
import kotlin.math.max
import kotlin.math.min

/** An axis-aligned extent in page units, after a stroke's own move and scale. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = max(0f, right - left)
    val height get() = max(0f, bottom - top)
    val area get() = width * height
    fun shifted(dy: Float) = Box(left, top + dy, right, bottom + dy)
    fun grown(by: Float) = Box(left - by, top - by, right + by, bottom + by)
    /** True when the two touch or come closer than `margin`. */
    fun near(other: Box, margin: Float = 0f) = left < other.right + margin && other.left < right + margin &&
        top < other.bottom + margin && other.top < bottom + margin
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
    fun contains(other: Box) = other.left >= left && other.right <= right && other.top >= top && other.bottom <= bottom
    fun union(other: Box) = Box(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))
}

/** The points a stroke is drawn through, on its page. Outlines stand in for strokes kept without samples. */
fun Stroke.pagePoints(): List<Point> {
    val raw = if (samples.isNotEmpty()) samples.map { Point(it.x, it.y) } else outlines.flatten()
    return raw.map { Point(it.x * scale + dx, it.y * scale + dy) }
}

/** The extent of the ink, including half the nib width. Null for a stroke with nothing to draw. */
fun Stroke.box(): Box? {
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    fun take(x: Float, y: Float) {
        val px = x * scale + dx
        val py = y * scale + dy
        if (!px.isFinite() || !py.isFinite()) return
        left = min(left, px); right = max(right, px)
        top = min(top, py); bottom = max(bottom, py)
    }
    if (samples.isNotEmpty()) for (s in samples) take(s.x, s.y)
    else for (outline in outlines) for (p in outline) take(p.x, p.y)
    if (!left.isFinite()) return null
    val half = (width * scale / 2f).coerceIn(0f, 64f)
    return Box(left - half, top - half, right + half, bottom + half)
}
