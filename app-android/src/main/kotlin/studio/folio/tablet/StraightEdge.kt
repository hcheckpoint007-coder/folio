package studio.folio.tablet

import android.graphics.Canvas
import androidx.core.graphics.withTranslation
import android.graphics.Paint
import android.graphics.RectF
import folio.Point
import kotlin.math.*

/** A screen-space drafting guide. The ruler itself never becomes page content. */
internal class StraightEdge(private val pixelScale: Float) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 14f * pixelScale
        strokeCap = Paint.Cap.ROUND
    }
    private var cx = 0f
    private var cy = 0f
    private var angle = 0f
    private var reach = 0f
    private var radius = 0f
    private var savedX = 0f
    private var savedY = 0f
    private var savedAngle = 0f
    private var downX = 0f
    private var downY = 0f
    private var rotating = false
    val center get() = Point(cx, cy)
    var pointer = -1
        private set

    fun resize(width: Int, height: Int) {
        reach = min(352f * pixelScale, width * .42f)
        radius = min(28f * pixelScale, min(reach / 3f, height * .1f))
        cx = width * .5f
        cy = height * .5f + radius
    }

    fun begin(id: Int, x: Float, y: Float): Boolean {
        val dx = x - cx
        val dy = y - cy
        val along = dx * cos(angle) + dy * sin(angle)
        val across = dy * cos(angle) - dx * sin(angle)
        if (abs(along) > reach || abs(across) > radius) return false
        pointer = id
        downX = x
        downY = y
        savedX = cx
        savedY = cy
        savedAngle = angle
        rotating = abs(along) > reach - 2 * radius
        return true
    }

    fun move(x: Float, y: Float, width: Int, height: Int) {
        require(x.isFinite() && y.isFinite())
        if (rotating) {
            val next = savedAngle + atan2(y - cy, x - cx) - atan2(downY - cy, downX - cx)
            val quarter = PI.toFloat() / 2f
            val snap = round(next / quarter) * quarter
            angle = if (abs(next - snap) < .035f) snap else next
        } else {
            cx = (savedX + x - downX).coerceIn(radius, width - radius)
            cy = (savedY + y - downY).coerceIn(radius, height - radius)
        }
    }

    fun release(cancel: Boolean) {
        if (pointer >= 0 && cancel) {
            cx = savedX
            cy = savedY
            angle = savedAngle
        }
        pointer = -1
    }

    // Clip the line parameter, not the resulting pair of coordinates. This
    // keeps both endpoints collinear even at an oblique page intersection.
    fun project(x: Float, y: Float, page: RectF?): Point? {
        val ux = cos(angle)
        val uy = sin(angle)
        val ox = cx + radius * uy
        val oy = cy - radius * ux
        var low = -reach
        var high = reach
        fun clip(origin: Float, direction: Float, start: Float, end: Float): Boolean {
            if (abs(direction) < .000001f) return origin in start..end
            val a = (start - origin) / direction
            val b = (end - origin) / direction
            low = max(low, min(a, b))
            high = min(high, max(a, b))
            return low <= high
        }
        if (page != null && (!clip(ox, ux, page.left, page.right) ||
                !clip(oy, uy, page.top, page.bottom))) return null
        val t = ((x - ox) * ux + (y - oy) * uy).coerceIn(low, high)
        return Point(ox + t * ux, oy + t * uy)
    }

    fun draw(c: Canvas, dark: Boolean) {
        c.withTranslation(cx,cy) {
            val degrees = angle * 180 / PI.toFloat()
            c.rotate(degrees)
            ink.style = Paint.Style.FILL
            ink.color = if (dark) 0xab474c55.toInt() else 0x9be4e7ec.toInt()
            c.drawRoundRect(-reach, -radius, reach, radius, 5 * pixelScale, 5 * pixelScale, ink)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = pixelScale
            ink.color = if (dark) 0xb6ffffff.toInt() else 0x82141a20.toInt()
            c.drawRoundRect(-reach, -radius, reach, radius, 5 * pixelScale, 5 * pixelScale, ink)
            val step = pixelScale * 6
            val count = ((reach - 5 * pixelScale) / step).toInt()
            for (n in -count..count) {
                val length = if (n % 5 == 0) .45f else .22f
                c.drawLine(n * step, -radius, n * step, radius * (length - 1), ink)
            }
            ink.strokeWidth = pixelScale * 1.7f
            for (side in -1..1 step 2) {
                val x = side * (reach - radius)
                val r = radius * .35f
                val y = radius * .14f
                c.drawArc(x - r, y - r, x + r, y + r, -90f, 285f, false, ink)
                c.drawLine(x, y - r, x + r * .4f, y - r * 1.4f, ink)
                c.drawLine(x, y - r, x + r * .4f, y - r * .6f, ink)
            }
            ink.style = Paint.Style.FILL
            ink.color = if (dark) 0xfff9f9f9.toInt() else 0xff32363c.toInt()
            c.drawText("${degrees.roundToInt().mod(360)}°", 0f, radius * .35f, ink)
        }
    }
}
