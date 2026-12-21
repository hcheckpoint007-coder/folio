package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import folio.design.Tint
import folio.design.Token

/**
 * The instruments as the shelf shows them: small, leaning a little, drawn in units of the design around the middle of their key. A barrel in the colour of
 * the words, a band and a tip in the very ink they write with. Each can be told from the others by its shape alone.
 */
internal object Marks {
    /** The lean of an instrument that lies in the shelf. Alone in the small circle it stands upright. */
    const val LEAN = .34f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path(); private val dash = DashPathEffect(floatArrayOf(3.1f, 2.7f), 0f)
    private fun shape(build: Path.() -> Unit): Path { path.rewind(); path.build(); return path }

    /** [kind]: 0 fountain pen, 1 fine pen, 2 marker, 3 eraser, 4 lasso, 5 ruler, 6 pencil, 7 text. [c] is already moved to the middle and scaled to units. */
    fun draw(c: Canvas, kind: Int, ink: Int, dark: Boolean, lean: Float) {
        val line = Token.TEXT.of(dark); val metal = if (dark) 0xffc9d1dd.toInt() else 0xff9aa2ae.toInt(); val s = c.save()
        // Near white or near black ink would be lost on the glass, so its band and tip get a thin edge.
        val faint = Tint.contrast(ink or (0xff shl 24), if (dark) 0xff2a3547.toInt() else 0xfff9fcff.toInt()) < 1.6
        fun fill(color: Int, build: Path.() -> Unit) { p.style = Paint.Style.FILL; p.color = color; c.drawPath(shape(build), p) }
        fun pigment(build: Path.() -> Unit) { fill(ink or (0xff shl 24), build); if (faint) { p.style = Paint.Style.STROKE; p.strokeWidth = .7f; p.color = Token.BOUNDARY.of(dark); c.drawPath(path, p) } }
        when (kind) {
            0, 1, 6 -> { c.rotate(Math.toDegrees(lean.toDouble()).toFloat()); val w = if (kind == 1) 4.4f else 5.4f
                fill(line) { addRoundRect(-w, -11f, w, 4.2f, 2.2f, 2.2f, Path.Direction.CW) }
                pigment { addRect(-w, -3.4f, w, .6f, Path.Direction.CW) }
                when (kind) {
                    // A split metal nib with a little of the ink at its point.
                    0 -> { fill(metal) { moveTo(-w, 4.2f); lineTo(w, 4.2f); cubicTo(w * .9f, 7f, 1.5f, 9.4f, 0f, 12.6f); cubicTo(-1.5f, 9.4f, -w * .9f, 7f, -w, 4.2f); close() }; p.style = Paint.Style.STROKE; p.strokeWidth = .9f; p.color = line; c.drawLine(0f, 7f, 0f, 11f, p); pigment { moveTo(-1.5f, 9.8f); lineTo(1.5f, 9.8f); lineTo(0f, 13f); close() } }
                    1 -> { fill(metal) { moveTo(-w, 4.2f); lineTo(w, 4.2f); lineTo(1.3f, 9.6f); lineTo(-1.3f, 9.6f); close() }; pigment { addRoundRect(-1.1f, 9f, 1.1f, 13f, 1f, 1f, Path.Direction.CW) } }
                    // Sharpened wood and a point of the lead.
                    else -> { fill(if (dark) 0xffd9b98c.toInt() else 0xffcfa873.toInt()) { moveTo(-w, 4.2f); lineTo(w, 4.2f); lineTo(0f, 12.8f); close() }; pigment { moveTo(-1.9f, 9.8f); lineTo(1.9f, 9.8f); lineTo(0f, 13f); close() }; p.style = Paint.Style.STROKE; p.strokeWidth = .7f; p.color = if (dark) 0x55101216 else 0x55ffffff; c.drawLine(-1.8f, -10f, -1.8f, -4f, p); c.drawLine(1.8f, -10f, 1.8f, -4f, p) }
                }
            }
            2 -> { c.rotate(Math.toDegrees(lean.toDouble()).toFloat()); fill(line) { addRoundRect(-6f, -11f, 6f, 2.4f, 2.4f, 2.4f, Path.Direction.CW) }; pigment { addRect(-6f, -4.4f, 6f, -.4f, Path.Direction.CW) }; fill(metal) { moveTo(-6f, 2.4f); lineTo(6f, 2.4f); lineTo(4.4f, 6.2f); lineTo(-4.4f, 6.2f); close() }; pigment { moveTo(-4.2f, 6.2f); lineTo(4.2f, 6.2f); lineTo(4.2f, 9.4f); lineTo(-4.2f, 12.8f); close() } }
            3 -> { c.rotate(-38f); p.style = Paint.Style.STROKE; p.strokeWidth = 1.7f; p.color = line; c.drawPath(shape { addRoundRect(-11f, -6.2f, 11f, 6.2f, 3f, 3f, Path.Direction.CW) }, p); fill(line) { addRoundRect(0f, -6.2f, 11f, 6.2f, 3f, 3f, Path.Direction.CW) } }
            4 -> { p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f; p.color = line; p.pathEffect = dash; c.drawPath(shape { addOval(-11f, -9.5f, 11f, 4.5f, Path.Direction.CW) }, p); p.pathEffect = null; c.drawPath(shape { moveTo(-5.6f, 3.6f); cubicTo(-9f, 6f, -5.5f, 8.5f, -7.5f, 11.5f) }, p) }
            5 -> { c.rotate(-38f); p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; p.color = line; c.drawPath(shape { addRoundRect(-12f, -4.8f, 12f, 4.8f, 1.6f, 1.6f, Path.Direction.CW) }, p); for (i in -2..2) c.drawLine(i * 4f, -4.8f, i * 4f, if (i % 2 == 0) .2f else -2f, p) }
            else -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = line; c.drawPath(shape { moveTo(-8.6f, -6f); lineTo(-8.6f, -9.4f); lineTo(8.6f, -9.4f); lineTo(8.6f, -6f); moveTo(0f, -9.4f); lineTo(0f, 9.6f); moveTo(-3.6f, 9.6f); lineTo(3.6f, 9.6f) }, p) }
        }
        c.restoreToCount(s)
    }
}
