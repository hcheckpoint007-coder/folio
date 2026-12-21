package studio.folio.tablet

import folio.Point
import folio.Stroke
import folio.Tool
import kotlin.math.*

/**
 * Small, offline, print-letter recognizer. Original pen diagrams in a 6 × 8 grid.
 * Score both directions of a contour distance transform, independent of stroke
 * order, speed, pressure or direction. No font, model download or saved training set.
 * Suggestions are never indexed until reviewed.
 */
internal object Handwriting {
    data class Suggestion(val text: String, val uncertain: Int)
    private const val SIDE = 25
    private const val TOTAL = SIDE * SIDE
    private val letters by lazy {
        listOf(
            'A' to "08 30 68/15 55", 'B' to "08 00 40 61 63 44 04/44 65 67 48 08",
            'C' to "61 40 20 02 06 28 48 67", 'D' to "00 08 38 57 66 62 51 30 00",
            'E' to "60 00 08 68/04 54", 'F' to "60 00 08/04 54",
            'G' to "61 40 20 02 06 28 58 66 64 34", 'H' to "00 08/60 68/04 64",
            'I' to "00 60/30 38/08 68", 'J' to "10 60/50 56 48 28 06",
            'K' to "00 08/60 04 68", 'L' to "00 08 68", 'M' to "08 00 35 60 68",
            'N' to "08 00 68 60", 'O' to "20 40 61 67 48 28 07 01 20",
            'P' to "08 00 40 61 63 44 04", 'Q' to "20 40 62 66 48 28 06 02 20/35 68",
            'R' to "08 00 40 61 63 44 04/34 68", 'S' to "61 40 20 01 03 54 66 57 38 18 07",
            'T' to "00 60/30 38", 'U' to "00 06 28 48 66 60", 'V' to "00 38 60",
            'W' to "00 18 34 58 60", 'X' to "00 68/60 08", 'Y' to "00 34 60/34 38",
            'Z' to "00 60 08 68",
            '0' to "20 31 46 38 18 06 02 20", '0' to "20 40 62 66 48 28 06 02 20/60 08",
            '1' to "30 38", '1' to "12 30 38", '1' to "12 30 38/18 58",
            '2' to "02 10 40 61 63 08 68", '2' to "02 20 40 61 53 08 68",
            '3' to "00 60 24 54 66 57 38 18 07", '3' to "01 20 40 61 63 34 55 67 48 18 07",
            '4' to "40 05 65/50 58", '4' to "00 05 65/50 58",
            '5' to "60 10 04 34 55 66 48 18 07", '6' to "50 20 02 06 18 48 66 54 24 05",
            '7' to "00 60 18", '7' to "00 60 18/14 54",
            '8' to "34 13 01 20 40 61 53 34 15 06 18 48 66 55 34",
            '9' to "64 44 24 03 01 20 40 61 67 48 18",
            '+' to "04 64/31 37", '-' to "04 64", '=' to "02 62/06 66",
            '/' to "60 08", '(' to "50 22 14 26 58", ')' to "10 42 54 46 18"
        ).map { (symbol, shape) ->
            symbol to contour(shape.split('/').map { line ->
                line.split(' ').map { Point(it[0].digitToInt().toFloat(), it[1].digitToInt().toFloat()) }
            })
        }
    }

    private class Field(val pixels: List<Int>, val distances: IntArray) {
        private fun average(other: Field) = pixels.sumOf { other.distances[it] }.toFloat() / max(1, pixels.size)
        fun difference(other: Field) = (average(other) + other.average(this)) / 6
    }

    private fun contour(lines: List<List<Point>>): Field {
        val left = lines.minOf { it.minOf(Point::x) }
        val top = lines.minOf { it.minOf(Point::y) }
        val w = lines.maxOf { it.maxOf(Point::x) } - left
        val h = lines.maxOf { it.maxOf(Point::y) } - top
        val longest = max(.0001f, max(w, h))
        val dx = 22f / (.6f * longest + .4f * w)
        val dy = 22f / (.6f * longest + .4f * h)
        val distance = IntArray(TOTAL) { 1000 }
        val pixels = ArrayList<Int>()
        for (line in lines) {
            var start = line.first()
            for (p in line) {
                val steps = ceil(max(abs(p.x - start.x) * dx, abs(p.y - start.y) * dy)).toInt().coerceIn(1, SIDE)
                for (i in 0..steps) {
                    val t = i.toFloat() / steps
                    val x = (12f + (start.x - left + (p.x - start.x) * t - w / 2) * dx).roundToInt().coerceIn(0, SIDE - 1)
                    val y = (12f + (start.y - top + (p.y - start.y) * t - h / 2) * dy).roundToInt().coerceIn(0, SIDE - 1)
                    val at = y * SIDE + x
                    if (distance[at] != 0) pixels.add(at)
                    distance[at] = 0
                }
                start = p
            }
        }
        // Two distance-transform sweeps. Orthogonal edges cost 3 and diagonals 4.
        for (direction in intArrayOf(1, -1)) {
            for (i in distance.indices) {
                val at = if (direction == 1) i else TOTAL - i - 1
                val row = at - direction * SIDE
                val first = at % SIDE == 0
                val last = at % SIDE == SIDE - 1
                var d = distance[at]
                if (if (direction > 0) !first else !last) d = min(d, distance[at - direction] + 3)
                if (row in distance.indices) {
                    d = min(d, distance[row] + 3)
                    if (!first) d = min(d, distance[row - 1] + 4)
                    if (!last) d = min(d, distance[row + 1] + 4)
                }
                distance[at] = d
            }
        }
        return Field(pixels, distance)
    }

    private class Mark(val line: List<Point>) {
        val left = line.minOf(Point::x)
        val top = line.minOf(Point::y)
        val right = line.maxOf(Point::x)
        val bottom = line.maxOf(Point::y)
        val middle = (top + bottom) / 2
    }

    /** [digits] says only numbers can stand here, so a 0 is never taken for an O nor a 5 for an S. */
    fun suggest(ink: List<Stroke>, digits: Boolean = false): Suggestion {
        val known = if (digits) letters.filter { it.first.isDigit() } else letters
        val marks = ink.filter { it.tool != Tool.HIGHLIGHTER && it.samples.isNotEmpty() }
        if (marks.isEmpty() || marks.size > 512 || marks.sumOf { it.samples.size.toLong() } > 100_000)
            return Suggestion("", 0)
        val all = marks.map { s -> Mark(s.samples.map { s.world(it) }) }
        val heights = all.map { it.bottom - it.top }.filter { it > .01f }.sorted().ifEmpty {
            listOf(all.maxOf { it.right - it.left })
        }
        val lineHeight = max(heights[heights.size * 3 / 4], 1f)
        val rows = mutableListOf<MutableList<Mark>>()
        // Assign full-height stems first. Crossbars at the cap line or baseline
        // (I, E, T, ...) must attach to the same row as their stem.
        for (mark in all.sortedByDescending { it.bottom - it.top }) {
            val row = rows.minByOrNull { abs(it.first().middle - mark.middle) }
            if (row == null || abs(mark.middle - row.first().middle) > lineHeight * .78f) rows.add(mutableListOf(mark))
            else row.add(mark)
        }
        rows.sortBy { it.first().middle }
        var uncertain = 0
        val result = rows.joinToString("\n") { row ->
            val glyphs = mutableListOf<MutableList<Mark>>()
            for (mark in row.sortedBy { it.left }) {
                val previous = glyphs.lastOrNull()
                if (previous == null || mark.left > previous.maxOf { it.right } + .045f * lineHeight)
                    glyphs.add(mutableListOf(mark))
                else previous.add(mark)
            }
            buildString {
                var edge: Float? = null
                for (glyph in glyphs) {
                    val x = glyph.minOf { it.left }
                    if (edge != null && x - edge > lineHeight * .52f) append(' ')
                    edge = glyph.maxOf { it.right }
                    if (edge - x < .14f * lineHeight && glyph.maxOf { it.bottom } - glyph.minOf { it.top } < .14f * lineHeight) {
                        append('.')
                        continue
                    }
                    val input = contour(glyph.map { it.line })
                    val scores = known.map { (name, field) -> name to field.difference(input) }.sortedBy { it.second }
                    val (letter, best) = scores.first()
                    if (best > 1.4f || scores.first { it.first != letter }.second - best < .22f) uncertain++
                    append(if (best > 2.5f) '?' else letter)
                }
            }.let { raw ->
                if (raw.any { it.isDigit() } && raw.none { it.isLetter() && it !in "IOX" })
                    raw.replace('O', '0').replace('I', '1').replace('X', '×') else raw
            }
        }
        return Suggestion(result, uncertain)
    }
}
