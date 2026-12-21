package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.PathParser
import folio.design.Symbols
import folio.design.Tint

/**
 * The instruments of the shelf: white ceramic bodies standing upright, their points towards the paper. The same by day and by night. One unit is one unit of the
 * agreed drawing, the origin the middle of the key. Drawn for Folio and given by its owner; no other source. A test draws the agreed drawing beside this one and compares them.
 */
internal object Porcelain {
    const val PEN = 0; const val MARKER = 1; const val PENCIL = 2; const val RUBBER = 3
    /** The yellow the marker was drawn with. Other inks take the place of its five shades. */
    private const val YELLOW = 0xF7CE49
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val box = RectF(); private val outlines = HashMap<String, Path>()
    private fun outline(d: String) = outlines.getOrPut(d) { PathParser.createPathFromPathData(d) }
    /** #RRGGBB or #RRGGBBAA, as drawings on the web write it. */
    private val shades = HashMap<String, Int>()
    private fun hex(s: String) = shades.getOrPut(s) { read(s) }
    private fun read(s: String): Int { val v = s.drop(1).toLong(16); return if (s.length == 7) (v or 0xff000000).toInt() else ((v shr 8) or ((v and 0xff) shl 24)).toInt() }
    private fun across(r: Float, vararg shades: String) = LinearGradient(-r, 0f, r, 0f, IntArray(shades.size) { hex(shades[it]) }, null, Shader.TileMode.CLAMP)

    private val barrel by lazy { LinearGradient(-9f, 0f, 9f, 0f, intArrayOf(hex("#AEB8C0"), hex("#D9DFE3"), hex("#F7F8F8"), hex("#FFFFFF"), hex("#E5E9EC"), hex("#ADB8C2")), floatArrayOf(0f, .12f, .33f, .55f, .82f, 1f), Shader.TileMode.CLAMP) }
    private val metal by lazy { across(9f, "#84909E", "#D5DCE2", "#FAFCFD", "#B1BCC5", "#E5EBEF", "#84909B") }
    private val wood by lazy { across(7f, "#AD7951", "#D8B184", "#EACBA4", "#BE9065") }
    private val brass by lazy { across(7f, "#AD8C49", "#EAD5A8", "#BE9D5C") }
    private val rubber by lazy { across(10f, "#D39D91", "#E7B5A8", "#F1CCBE", "#E7B2A3", "#CC9286") }
    private val yellow by lazy { across(10f, "#C69B25", "#F0BF38", "#FFDF6D", "#F7CE49", "#CA9C26") }
    private var tinted: Pair<Int, Shader>? = null
    private fun chisel(ink: Int): Shader {
        val c = ink or (0xff shl 24); if (intArrayOf(16, 8, 0).all { kotlin.math.abs((c ushr it and 255) - (YELLOW ushr it and 255)) <= 16 }) return yellow
        tinted?.let { if (it.first == c) return it.second }
        val black = 0xff shl 24; val white = -1
        return LinearGradient(-10f, 0f, 10f, 0f, intArrayOf(Tint.mix(c, black, .2), Tint.mix(c, black, .03), Tint.mix(c, white, .3), c, Tint.mix(c, black, .18)), null, Shader.TileMode.CLAMP).also { tinted = c to it }
    }

    private const val EDGE = "#4A5D7565"

    /** [ink] colours the point and the band of the pen and the tip of the marker. Pencil and eraser have none. */
    fun draw(c: Canvas, kind: Int, ink: Int, /** The monoline has a second, narrow band. */ second: Boolean = false) {
        fun fill(p: Path, s: Shader?, color: Int) { paint.style = Paint.Style.FILL; paint.shader = s; paint.color = if (s != null) -1 else color; c.drawPath(p, paint); paint.shader = null }
        fun line(p: Path, color: String, w: Float) { paint.style = Paint.Style.STROKE; paint.shader = null; paint.color = hex(color); paint.strokeWidth = w; c.drawPath(p, paint) }
        fun shape(d: String, s: Shader? = null, color: Int? = null, edge: String? = null, w: Float = 1f) { val p = outline(d); if (s != null || color != null) fill(p, s, color ?: 0); if (edge != null) line(p, edge, w) }
        fun bar(x: Float, y: Float, w: Float, h: Float, r: Float, s: Shader, edge: String? = null, t: Float = 1f) {
            box.set(x, y, x + w, y + h); paint.style = Paint.Style.FILL; paint.shader = s; paint.color = -1; c.drawRoundRect(box, r, r, paint); paint.shader = null
            if (edge != null) { paint.style = Paint.Style.STROKE; paint.color = hex(edge); paint.strokeWidth = t; c.drawRoundRect(box, r, r, paint) }
        }
        val pigment = ink or (0xff shl 24)
        when (kind) {
            PEN -> {
                shape("M-8 40V-7Q-8 -10 -6.3 -12L-2.8 -22H2.8L6.3 -12Q8 -10 8 -7V40Z", barrel, edge = EDGE, w = .55f)
                shape("M-2.8 -22L-1.1 -26.5Q0 -28 1.1 -26.5L2.8 -22Z", color = pigment, edge = "#20335055", w = .4f)
                shape("M-6.4 -12Q0 -10.7 6.4 -12", edge = "#97A4AF", w = .7f)
                shape("M-8 1H8V7H-8Z", color = pigment)
                shape("M-6.5 1H-3.6V7H-6.5Z", color = hex("#FFFFFF28"))
                shape("M-7.5 7.7H7.5", edge = "#FFFFFFA0", w = .7f)
                if (second) shape("M-8 9.6H8V11.4H-8Z", color = pigment)
                shape("M-5.2 -6V-1M-5.2 11V34", edge = "#FFFFFF95", w = .8f)
            }
            MARKER -> {
                val tip = chisel(ink)
                shape("M-10 38V-6Q-10 -10 -7 -13H7Q10 -10 10 -6V38Z", barrel, edge = EDGE, w = .55f)
                shape("M-8 -11L-6 -17H6L8 -11Z", color = hex("#454D56"))
                shape("M-5.8 -16V-22L5.8 -26V-16Z", tip, edge = "#96711B88", w = .45f)
                shape("M-5 -21.5L5 -25", edge = "#FFF1A4", w = .8f)
                bar(-9.8f, -4f, 19.6f, 10f, 1.4f, tip)
                shape("M-7.5 -3H-3V5H-7.5Z", color = hex("#FFF5AB40"))
                shape("M-6 10V34", edge = "#FFFFFF95")
            }
            PENCIL -> {
                shape("M-7.2 -7L-1.7 -22H1.7L7.2 -7V36H-7.2Z", wood, edge = "#8B6D4D66", w = .5f)
                shape("M-2 -21L-.5 -26.5Q0 -27.7 .5 -26.5L2 -21Z", color = hex("#353F4C"))
                shape("M-7.2 -7L-4.8 -10L-1.5 -7.8L1.5 -10L4.8 -7.8L7.2 -10V38H-7.2Z", color = hex("#425365"), edge = "#23303A55", w = .45f)
                shape("M-4.8 -10L-1.5 -7.8V38H-4.8Z", color = hex("#71808D"))
                shape("M-1.5 -7.8L1.5 -10V38H-1.5Z", color = hex("#56687A"))
                shape("M4.8 -7.8L7.2 -10V38H4.8Z", color = hex("#283749"))
                shape("M-7.2 6H7.2V8H-7.2Z", brass)
            }
            else -> {
                bar(-10.2f, -21f, 20.4f, 58f, 5f, rubber, "#985F5040", .5f)
                shape("M-9.8 -4H9.8V38H-9.8Z", barrel, edge = EDGE, w = .45f)
                bar(-10.2f, -6f, 20.4f, 7f, 1.15f, metal, "#707B8433", .5f)
                shape("M-9 -4.2H9M-9 -1.1H9", edge = "#5B64704F", w = .55f)
                shape("M-7 -16Q-6 -19 -2 -19H5", edge = "#FFFFFF80", w = .85f)
            }
        }
    }

    /** Which of the four an instrument of the shelf is, or null where a sign stands for it. */
    fun of(tool: Int): Int? = when (tool) { 0, 1 -> PEN; 2 -> MARKER; 6 -> PENCIL; 3 -> RUBBER; else -> null }
    fun sign(tool: Int) = when (tool) { 4 -> "Lasso"; 5 -> "Ruler"; else -> "Text" }

    /**
     * Where an instrument really is, and how large it may be. The drawing is not centred on its own origin, so it is painted once, unclipped, onto a surface
     * of its own; [cx] and [cy] are the middle of what was painted and [scale] the size that keeps it at most 88 high and 32 wide, with no painted point
     * farther than [REACH] from that middle. Drawn at [scale] about (cx, cy), the whole instrument, point and base, lies inside the lens of 112 with 8 to spare.
     */
    class Fit(val cx: Float, val cy: Float, val width: Float, val height: Float, val reach: Float, val scale: Float)
    /** The farthest a painted point may lie from its middle in the collapsed housing of 112. */
    const val REACH = 46f
    private val fits = HashMap<Int, Fit>()
    fun fit(kind: Int, second: Boolean = false): Fit = synchronized(fits) { fits.getOrPut(kind * 2 + if (second) 1 else 0) { measure(kind, second) } }
    private fun measure(kind: Int, second: Boolean): Fit {
        // Four pixels to a unit, 200 units square around the origin; any drawing of the shelf lies well inside.
        val k = 4f; val side = 800
        val b = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ALPHA_8)
        val c = Canvas(b); c.translate(side / 2f, side / 2f); c.scale(k, k); draw(c, kind, 0xFF1F4E8C.toInt(), second)
        val alpha = java.nio.ByteBuffer.allocate(side * side); b.copyPixelsToBuffer(alpha); b.recycle()
        var x0 = side; var y0 = side; var x1 = -1; var y1 = -1
        for (y in 0 until side) for (x in 0 until side) if ((alpha.get(y * side + x).toInt() and 0xff) > 8) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        check(x1 >= 0) { "instrument $kind paints nothing" }
        val cx = (x0 + x1 + 1) / 2f; val cy = (y0 + y1 + 1) / 2f
        var far = 0f
        for (y in y0..y1) for (x in x0..x1) if ((alpha.get(y * side + x).toInt() and 0xff) > 8) far = maxOf(far, kotlin.math.hypot(x + .5f - cx, y + .5f - cy))
        val w = (x1 + 1 - x0) / k; val h = (y1 + 1 - y0) / k; val reach = far / k
        val scale = minOf(88f / h, 32f / w, REACH / reach)
        return Fit((cx - side / 2f) / k, (cy - side / 2f) / k, w, h, reach, scale)
    }
    /** The instrument drawn whole about the origin, [height] units tall from tip to base, its proportions kept. Never clamped to the collapsed width. */
    fun painted(c: Canvas, kind: Int, ink: Int, second: Boolean, height: Float) {
        val f = fit(kind, second); val q = height / f.height; c.save(); c.scale(q, q); c.translate(-f.cx, -f.cy); draw(c, kind, ink, second); c.restore()
    }
    /** The instrument drawn whole about the origin at [size] times its fitted size. */
    fun fitted(c: Canvas, kind: Int, ink: Int, second: Boolean, size: Float) {
        val f = fit(kind, second); c.save(); c.scale(f.scale * size, f.scale * size); c.translate(-f.cx, -f.cy); draw(c, kind, ink, second); c.restore()
    }

    /** One of Folio's own signs around the origin, [size] wide. */
    fun symbol(c: Canvas, name: String, size: Float, color: Int) {
        val k = size / Symbols.GRID; c.save(); c.scale(k, k); c.translate(-Symbols.GRID / 2, -Symbols.GRID / 2)
        paint.style = Paint.Style.STROKE; paint.shader = null; paint.color = color; paint.strokeWidth = Symbols.WEIGHT; c.drawPath(outline(Symbols.paths.getValue(name)), paint); c.restore()
    }
}
