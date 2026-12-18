package folio.ink

import folio.Sample
import folio.Stroke
import folio.Tool
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthetic but realistic ink, built from the motions people make: cursive words, dots and
 * crossbars, equations, graphs, hatching, shading and deliberate scribbles. Seeded, so every run
 * draws the same ink.
 */
internal class InkFixtures(seed: Int = 7) {
    private val random = Random(seed)
    private var order = 0L
    private fun jitter(amount: Float) = (random.nextFloat() - .5f) * 2f * amount

    fun stroke(points: List<Pair<Float, Float>>, tool: Tool = Tool.PEN, group: String? = null, page: Int = 0, width: Float = 2f) =
        Stroke(
            id = "s${order + 1}", page = page, tool = tool, width = width, order = ++order, group = group,
            samples = points.mapIndexed { i, (x, y) -> Sample(x, y, i * 8L, .5f + .3f * sin(i / 5f)) },
            transcript = ""
        )

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 24) =
        (0..n).map { i -> val t = i / n.toFloat(); (x0 + (x1 - x0) * t + jitter(.3f)) to (y0 + (y1 - y0) * t + jitter(.3f)) }

    /** One cursive word: a joined line of loops, then a dot and a crossbar as separate strokes. */
    fun word(x: Float, baseline: Float, letters: Int, height: Float = 18f, group: String? = null): List<Stroke> {
        val width = letters * height * .7f
        val points = (0..letters * 16).map { i ->
            val t = i / (letters * 16f)
            val px = x + width * t + 3f * sin(t * letters * 2 * PI.toFloat())
            val py = baseline - height * .5f * (1 - cos(t * letters * 2 * PI.toFloat())) + jitter(.4f)
            px to py
        }
        return listOf(
            stroke(points, group = group),
            stroke(line(x + width * .3f, baseline - height * 1.2f, x + width * .3f + .6f, baseline - height * 1.2f + .6f, 3), group = group),
            stroke(line(x + width * .55f, baseline - height * .9f, x + width * .75f, baseline - height * .9f, 8), group = group)
        )
    }

    /** Lines of words, `spacing` apart, starting with a baseline at `top`. */
    fun paragraph(lines: Int, top: Float, spacing: Float = 40f, left: Float = 60f): List<List<Stroke>> =
        (0 until lines).map { row ->
            var x = left
            buildList {
                repeat(4) { addAll(word(x, top + row * spacing, 3 + (row + it) % 4)); x += 110f }
            }
        }

    /** A deliberate scribble across an area, going back and forth along x and drifting down. */
    fun scribble(left: Float, top: Float, right: Float, bottom: Float, passes: Int = 10): Stroke {
        val points = mutableListOf<Pair<Float, Float>>()
        for (p in 0 until passes) {
            val y = top + (bottom - top) * p / (passes - 1f)
            val (from, to) = if (p % 2 == 0) left to right else right to left
            for (i in 0..12) points.add((from + (to - from) * i / 12f + jitter(2f)) to (y + jitter(3f)))
        }
        return stroke(points)
    }

    /** Back-and-forth shading inside a circle, touching its edge. */
    fun shadedCircle(cx: Float, cy: Float, r: Float): List<Stroke> {
        val circle = stroke((0..64).map { i -> val a = i / 64f * 2 * PI.toFloat(); (cx + r * cos(a)) to (cy + r * sin(a)) })
        val points = mutableListOf<Pair<Float, Float>>()
        val rows = 14
        for (row in 0 until rows) {
            val y = cy - r + 2 * r * (row + .5f) / rows
            val half = kotlin.math.sqrt((r * r - (y - cy) * (y - cy)).coerceAtLeast(0f))
            val (from, to) = if (row % 2 == 0) (cx - half) to (cx + half) else (cx + half) to (cx - half)
            for (i in 0..10) points.add((from + (to - from) * i / 10f) to (y + jitter(.5f)))
        }
        return listOf(circle, stroke(points))
    }

    /** A box with back-and-forth shading filling it. */
    fun shadedBox(left: Float, top: Float, right: Float, bottom: Float): List<Stroke> {
        val outline = stroke(line(left, top, right, top) + line(right, top, right, bottom) + line(right, bottom, left, bottom) + line(left, bottom, left, top))
        return listOf(outline, scribble(left + 2, top + 3, right - 2, bottom - 3, passes = 12))
    }

    fun hatching(left: Float, top: Float, size: Float, lines: Int = 10) =
        (0 until lines).map { i -> val o = i * size / lines; stroke(line(left + o, top + size, left + o + size * .4f, top)) }

    fun equation(x: Float, baseline: Float): List<Stroke> = listOf(
        stroke(line(x, baseline - 16, x + 12, baseline)), stroke(line(x + 12, baseline - 16, x, baseline)), // x
        stroke(line(x + 14, baseline - 26, x + 22, baseline - 26) + line(x + 22, baseline - 26, x + 14, baseline - 18)), // superscript 2
        stroke(line(x + 34, baseline - 8, x + 50, baseline - 8)), stroke(line(x + 42, baseline - 16, x + 42, baseline)), // +
        stroke(line(x + 60, baseline - 16, x + 64, baseline)), // y stem
        stroke(line(x + 76, baseline - 11, x + 92, baseline - 11)), stroke(line(x + 76, baseline - 5, x + 92, baseline - 5)) // =
    )

    /** A line graph with axes: the line rises and falls many times as it moves right. */
    fun graph(left: Float, bottom: Float): List<Stroke> = listOf(
        stroke(line(left, bottom, left + 300, bottom)), stroke(line(left, bottom, left, bottom - 160)),
        stroke((0..60).map { i -> (left + i * 5f) to (bottom - 80 - 60 * sin(i / 2.2f) + jitter(.5f)) })
    )

    /** A coil, like a drawn spring: loops that move steadily right. */
    fun coil(left: Float, y: Float, loops: Int = 10) = stroke((0..loops * 20).map { i ->
        val a = i / 20f * 2 * PI.toFloat()
        (left + i * 1.6f + 9 * cos(a)) to (y + 9 * sin(a))
    })

    fun underline(left: Float, right: Float, y: Float) = stroke(line(left, y, right, y + 1, 30))

    /** A strike-through that goes over a word once and comes back once. */
    fun doubleStrike(left: Float, right: Float, y: Float) = stroke(line(left, y, right, y - 2, 30) + line(right, y - 2, left, y + 3, 30))
}
