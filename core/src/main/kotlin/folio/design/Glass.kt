package folio.design

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The agreed glass, worked out on the processor, pixel by pixel. No screen is ever drawn with this: it is the judge for what the graphics chip draws, on
 * made-up pictures. All lengths are physical pixels, [density] of them to one unit of the design.
 */
object Glass {
    /** How strongly one kind of surface tints and bends what is behind it. */
    enum class Surface(val light: Double, val dark: Double, val bend: Double = 1.0, /** It moves inside another piece of glass and is a little denser. */ val child: Boolean = false) {
        DEFAULT(.13, .16), HEADER(.26, .29), NAVIGATION(.22, .27), NAVIGATION_LENS(.33, .26, 1.14, true), SHELF(.24, .32), TOOL(.29, .25, 1.12, true), PALETTE(.28, .28), UNDO(.25, .25), WORKSPACE(.33, .33),
        SUGGESTION(.23, .23), FIELD(.30, .30), KEEP(.30, .30), NOTEBOOK(.30, .30), INSPECTION(.035, .035, 1.12)
    }
    const val STRENGTH = .86; const val DEPTH = .28; const val LIGHT = .72; const val INDEX = 1.49
    /** What glass tends towards where it is tinted. */
    fun target(dark: Boolean): IntArray = if (dark) intArrayOf(64, 81, 108) else intArrayOf(249, 252, 255)

    class Look(val surface: Surface, val dark: Boolean, val density: Double, /** Corner of a panel. A circle or a pill has none of its own. */ val corner: Double? = null, val vx: Double = 0.0, val press: Double = 0.0, val strength: Double = STRENGTH, val depth: Double = DEPTH, val light: Double = LIGHT) {
        val tint get() = (if (dark) surface.dark else surface.light) + if (surface.child) .11 else .0
        /** Null where nothing is read on the glass. Otherwise how bright (dark) or how dim (light) it may become at most behind words: see [legible]. */
        val bound: Double? get() = if (surface == Surface.INSPECTION) null else if (dark) (if (surface.child) .0965 else .15) else (if (surface.child) .61 else .34)
        val power get() = strength * if (surface == Surface.SHELF) 1 + .10 * press else surface.bend
    }
    /**
     * The words on the glass keep 4.5:1 whatever passes beneath: a white paper in a dark room, a black scan on a light desk. Where the tinted picture is too
     * bright or too dark for that, it is tinted further, just as much as needed and at once. Over ordinary pages nothing changes. [v] and [goal] run from 0 to 1;
     * brightness is the weighted sum of squares, close enough to the real one and the same on every chip.
     */
    fun legible(v: DoubleArray, goal: DoubleArray, bound: Double, dark: Boolean) {
        var a = .0; var b = .0; var now = .0
        for (k in 0..2) { val e = goal[k] - v[k]; a += WEIGHT[k] * e * e; b += 2 * WEIGHT[k] * v[k] * e; now += WEIGHT[k] * v[k] * v[k] }
        val miss = bound - now; if (if (dark) miss >= 0 else miss <= 0) return
        val root = sqrt(max(.0, b * b + 4 * a * miss)); val more = (2 * miss / (if (dark) b - root else b + root)).coerceIn(.0, 1.0)
        for (k in 0..2) v[k] += (goal[k] - v[k]) * more
    }
    private val WEIGHT = doubleArrayOf(.2126, .7152, .0722)
    /** Where a point lies: how far inside the edge, and which way is out. */
    class Place(val d: Double, val nx: Double, val ny: Double)
    fun place(u: Double, v: Double, w: Int, h: Int, corner: Double?): Place {
        if (corner == null) { val r = h / 2.0; val m = max(0.0, (w - h) / 2.0); val ax = u - u.coerceIn(-m, m); val len = sqrt(ax * ax + v * v); return Place(r - len, if (len > 0) ax / len else .0, if (len > 0) v / len else .0) }
        val bx = w / 2.0; val by = h / 2.0; val r = corner.coerceIn(1e-6, min(bx, by)); val qx = abs(u) - (bx - r); val qy = abs(v) - (by - r); val zx = max(qx, 0.0); val zy = max(qy, 0.0); val len = sqrt(zx * zx + zy * zy); val d = r - len - min(max(qx, qy), 0.0)
        return if (len > 0) Place(d, sign(u) * zx / len, sign(v) * zy / len) else if (qx >= qy) Place(d, sign(u), .0) else Place(d, .0, sign(v))
    }
    /** How far the picture behind is moved at that point, before the colours part. */
    fun shift(p: Place, u: Double, v: Double, band: Double, power: Double, middle: Double = 1.0): Pair<Double, Double> { val t = (1 - p.d / band).coerceIn(.0, 1.0); val edge = t * t * (3 - 2 * t); val theta = asin(min(.998, .997 * t)); val bent = theta - asin(sin(theta) / INDEX); val o = power * band * .78 * tan(bent) * edge; return p.nx * o + u * .023 * power * middle to p.ny * o + v * .023 * power * middle }

    /** [behind] is the picture under the glass as opaque colours, [w] by [h] with [pad] more on every side. Returns the glass, its alpha not yet multiplied in. */
    fun draw(behind: IntArray, w: Int, h: Int, pad: Int, look: Look): IntArray {
        val bw = w + 2 * pad; val bh = h + 2 * pad; require(behind.size == bw * bh); val out = IntArray(w * h); val goal = target(look.dark); val band = (look.corner?.coerceAtMost(min(w, h) / 2.0) ?: (h / 2.0)) * look.depth
        val lx = (-.46 + look.vx * .00013).coerceIn(-.9, .65); val ly = -sqrt(1 - lx * lx); val middle = if (look.corner == null) 1.0 else .0
        val bound = look.bound; val glass = DoubleArray(3); val aim = DoubleArray(3) { goal[it] / 255.0 }
        fun at(x: Int, y: Int, s: Int) = behind[y.coerceIn(0, bh - 1) * bw + x.coerceIn(0, bw - 1)] ushr s and 255
        fun sample(x: Double, y: Double, s: Int): Double { val fx = x + pad - .5; val fy = y + pad - .5; val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt(); val ax = fx - x0; val ay = fy - y0; return (at(x0, y0, s) * (1 - ax) + at(x0 + 1, y0, s) * ax) * (1 - ay) + (at(x0, y0 + 1, s) * (1 - ax) + at(x0 + 1, y0 + 1, s) * ax) * ay }
        for (j in 0 until h) for (i in 0 until w) {
            val u = i + .5 - w / 2.0; val v = j + .5 - h / 2.0; val p = place(u, v, w, h, look.corner); if (p.d < -.5) continue
            val t = (1 - p.d / band).coerceIn(.0, 1.0); val edge = t * t * (3 - 2 * t); val (dx, dy) = shift(p, u, v, band, look.power, middle); val facing = p.nx * lx + p.ny * ly
            val c = (p.d - .92 * look.density) / (.85 * look.density); val crest = exp(-(c * c)); val glint = look.light * (crest * (.22 + .76 * max(.0, facing).pow(2) + .44 * max(.0, -facing).pow(4)) + .07 * edge); val shade = .09 * edge * max(.0, -facing)
            var rgb = 0
            for (k in 0..2) { val part = 1 + (1 - k) * .026 * edge; val seen = sample(i + .5 - dx * part, j + .5 - dy * part, 16 - 8 * k); glass[k] = (seen + (goal[k] - seen) * look.tint) / 255 }
            bound?.let { legible(glass, aim, it, look.dark) }
            for (k in 0..2) { val s = 16 - 8 * k; val value = glass[k] * 255 * (1 - shade); rgb = rgb or ((value + (255 - value) * glint.coerceIn(.0, .94)).roundToInt().coerceIn(0, 255) shl s) }
            out[j * w + i] = ((p.d + .5).coerceIn(.0, 1.0) * 255).roundToInt() shl 24 or rgb
        }
        return out
    }
}
