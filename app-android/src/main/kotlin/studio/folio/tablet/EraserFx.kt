package studio.folio.tablet

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import folio.Point
import folio.Stroke
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * What the eraser looks like while it works. Ink it has touched fades at once, so nobody has to lift the pen to see what
 * will go; the trail is a short glow instead of a painted band; and what is erased breaks up into fine dots that drift off.
 * It only draws over the page. What is erased, and when, is decided in InkPage and does not wait for any of this.
 */
internal class EraserFx(private val ink: (Stroke) -> Int, private val redraw: () -> Unit) {
    private class Dot(val x: Float, val y: Float, val dx: Float, val dy: Float, val size: Float, val color: Int, val delay: Float)

    private val touched = LinkedHashMap<String, Stroke>()
    private var dots = emptyList<Dot>()
    private var leaving = emptyList<Stroke>()
    private var began = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    val active get() = touched.isNotEmpty() || dots.isNotEmpty() || leaving.isNotEmpty()
    fun touches(id: String) = id in touched
    fun touch(strokes: List<Stroke>) { for (s in strokes) if (touched.size < MOST_STROKES) touched[s.id] = s }
    fun clear() { touched.clear(); dots = emptyList(); leaving = emptyList() }

    /** The pen was lifted. `gone` is the erased ink as points on the page with its colour, `unit` one screen pixel there. */
    fun release(gone: List<Pair<Point, Int>>, track: List<Point>, accent: Int, unit: Float) {
        leaving = touched.values.toList(); touched.clear()
        dots = emptyList()
        if (!ValueAnimator.areAnimatorsEnabled() || gone.isEmpty() || track.isEmpty()) { leaving = emptyList(); return }
        val random = Random(gone.size)
        val keep = min(1f, MOST_DOTS / gone.size.toFloat())
        val path = if (track.size > 48) track.filterIndexed { i, _ -> i % (track.size / 48 + 1) == 0 } else track
        dots = gone.filter { random.nextFloat() < keep }.map { (p, color) ->
            // Dots leave in the order the eraser passed, away from its path and slightly upwards.
            val near = path.indices.minBy { hypot(path[it].x - p.x, path[it].y - p.y) }
            val ax = p.x - path[near].x; val ay = p.y - path[near].y; val far = hypot(ax, ay).coerceAtLeast(.01f)
            val push = unit * (10f + 22f * random.nextFloat()); val turn = random.nextFloat() * 2f * PI.toFloat()
            Dot(p.x, p.y, ax / far * push * .6f + cos(turn) * push * .5f, ay / far * push * .6f + sin(turn) * push * .5f - push * .55f,
                unit * (.8f + 1.5f * random.nextFloat()), if (random.nextInt(4) == 0) ColorUtils.blendARGB(color, accent, .75f) else color,
                .38f * near / max(1, path.size - 1) + .08f * random.nextFloat())
        }
        began = SystemClock.uptimeMillis()
    }

    /** Draws in page coordinates. `track` is where the eraser has been while it is down. */
    fun draw(c: Canvas, track: List<Point>, radius: Float, accent: Int, paper: Int) {
        val t = if (dots.isEmpty()) 1f else (SystemClock.uptimeMillis() - began) / LENGTH
        for (s in touched.values) veil(c, s, paper, .74f)
        if (t < 1f) {
            // The page repaints a moment after the lift. Until then the faded ink must not flash back.
            for (s in leaving) { veil(c, s, paper, .74f * (1f - smooth((t - .3f) / .5f))); cover(c, s, ink(s), .26f * (1f - smooth(t / .55f)), 0f) }
            paint.style = Paint.Style.FILL
            for (d in dots) {
                val age = ((t - d.delay) / (1f - .46f)).coerceIn(0f, 1f)
                if (age >= 1f) continue
                val go = 1f - (1f - age) * (1f - age)
                paint.color = ColorUtils.setAlphaComponent(d.color, (255 * .85f * (1f - smooth(age))).toInt())
                c.drawCircle(d.x + d.dx * go, d.y + d.dy * go, d.size * (1f - .55f * age), paint)
            }
            redraw()
        } else if (dots.isNotEmpty() || leaving.isNotEmpty()) { dots = emptyList(); leaving = emptyList() }
        if (track.isNotEmpty()) trail(c, track, radius, accent)
    }

    /** A glow that is widest at the pen and thins out behind it. */
    private fun trail(c: Canvas, track: List<Point>, radius: Float, accent: Int) {
        val end = track.last()
        paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND
        val length = radius * 7f; var gone = 0f; var i = track.size - 1
        while (i > 0 && gone < length) {
            val p = track[i]; val q = track[i - 1]; val left = 1f - gone / length
            paint.strokeWidth = radius * 1.5f * left
            paint.color = ColorUtils.setAlphaComponent(accent, (46 * left * left).toInt())
            c.drawLine(p.x, p.y, q.x, q.y, paint)
            gone += hypot(p.x - q.x, p.y - q.y); i--
        }
        paint.style = Paint.Style.FILL; paint.color = ColorUtils.setAlphaComponent(accent, 34)
        c.drawCircle(end.x, end.y, radius, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = radius * .1f; paint.color = ColorUtils.setAlphaComponent(accent, 170)
        c.drawCircle(end.x, end.y, radius, paint)
    }

    /** Covers a stroke with the paper's colour, a hair wider than the ink, so it looks faded without repainting the page. */
    private fun veil(c: Canvas, s: Stroke, paper: Int, strength: Float) = cover(c, s, paper, strength, .8f)

    private fun cover(c: Canvas, s: Stroke, color: Int, strength: Float, wider: Float) {
        if (strength <= .01f || s.samples.isEmpty()) return
        c.withSave {
            c.translate(s.dx, s.dy); c.scale(s.scale, s.scale)
            paint.color = ColorUtils.setAlphaComponent(color, (255 * strength).toInt())
            paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
            path.rewind()
            if (s.outlines.any { it.size >= 3 }) {
                path.appendOutline(s); paint.style = Paint.Style.FILL_AND_STROKE; paint.strokeWidth = wider
            } else {
                path.moveTo(s.samples.first().x, s.samples.first().y)
                for (p in s.samples) path.lineTo(p.x + if (s.samples.size == 1) .01f else 0f, p.y)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = s.width + wider
            }
            c.drawPath(path, paint)
        }
    }

    private fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    private companion object { const val LENGTH = 520f; const val MOST_DOTS = 460; const val MOST_STROKES = 400 }
}

private const val DOT_EVERY = 2.6f
/** Points of this ink, evenly spaced, that are no longer in `left`. */
internal fun Stroke.lost(left: List<Stroke>, radius: Float, track: List<Point>, whole: Boolean): List<Point> {
    if (left.size == 1 && left.single() == this) return emptyList()
    val points = ArrayList<Point>(); var carry = 0f
    for (i in samples.indices) {
        val p = samples[max(0, i - 1)]; val q = samples[i]; val length = hypot(q.x - p.x, q.y - p.y) * scale
        var at = if (i == 0) 0f else DOT_EVERY - carry
        if (i > 0 && length > 0f) while (at <= length && points.size < 700) { val k = at / length; points += Point((p.x + (q.x - p.x) * k) * scale + dx, (p.y + (q.y - p.y) * k) * scale + dy); at += DOT_EVERY }
        else if (i == 0) points += Point(q.x * scale + dx, q.y * scale + dy)
        carry = if (i == 0) 0f else length - (at - DOT_EVERY)
    }
    return if (whole) points else points.filter { p -> track.any { hypot(it.x - p.x, it.y - p.y) <= radius * 1.6f + width * scale } }
}
