package folio.ink

import folio.Stroke
import folio.Tool
import kotlin.math.*

/**
 * Digital ink models expect one line. Partition on actual whitespace in transformed
 * page coordinates, never on pauses between pen contacts. Keep stroke order within a
 * line, including later dots and crossbars. Ambiguous layouts stay together.
 */
object HandwritingLines {
    private data class Span(val stroke: Stroke, val top: Float, val bottom: Float) {
        val height get() = bottom - top
        val center get() = (top + bottom) * .5f
    }

    /** Interactive reading keeps the defaults. A background index reads whole pages, so it allows more. */
    fun split(strokes: List<Stroke>, maxLines: Int = 8, maxStrokes: Int = 500): List<List<Stroke>> {
        val samples = strokes.filter { it.tool != Tool.HIGHLIGHTER && it.samples.isNotEmpty() }
            .sortedBy { it.order }
        if (samples.isEmpty()) return emptyList()
        if (samples.size !in 2..maxStrokes || samples.any { it.page != samples.first().page }) return listOf(samples)
        val spans = samples.map { stroke ->
            var top = Float.POSITIVE_INFINITY
            var bottom = Float.NEGATIVE_INFINITY
            for (p in stroke.samples) {
                val y = p.y * stroke.scale + stroke.dy
                top = min(top, y)
                bottom = max(bottom, y)
            }
            Span(stroke, top, bottom)
        }
        val heights = spans.map { it.height }.sorted()
        val h = heights[heights.size * 3 / 4]
        if (h < .01f || !h.isFinite()) return listOf(samples)
        val bands = mutableListOf<Pair<Float, Float>>()
        for (s in spans.filter { it.height >= .36f * h }.sortedBy { it.top }) {
            val last = bands.lastOrNull()
            if (last == null || s.top - last.second > .23f * h) {
                bands.add(s.top to s.bottom)
            } else if (s.bottom > last.second) bands[bands.lastIndex] = last.first to s.bottom
        }
        if (bands.size !in 2..maxLines) return listOf(samples)
        val lines = List(bands.size) { mutableListOf<Stroke>() }
        for (s in spans) {
            val best = bands.indices.minBy { i ->
                val (top, bottom) = bands[i]
                max(0f, max(top - s.center, s.center - bottom))
            }
            lines[best].add(s.stroke)
        }
        return lines
    }

    // Offer alternatives for one line at a time. Never silently omit a line that failed.
    fun alternatives(lines: List<List<String>>, limit: Int = 5): List<String> {
        if (lines.isEmpty() || lines.any { it.isEmpty() }) return emptyList()
        val first = lines.map { it.first() }
        val results = linkedSetOf(first.joinToString("\n"))
        for (rank in 1 until limit) for (i in lines.indices) {
            val text = lines[i].getOrNull(rank) ?: continue
            results.add(first.toMutableList().apply { set(i, text) }.joinToString("\n"))
            if (results.size == limit) return results.toList()
        }
        return results.toList()
    }
}
