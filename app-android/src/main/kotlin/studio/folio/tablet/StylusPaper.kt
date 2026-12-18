package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import folio.Kind
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** View and rules are in page space. Keep the phase fixed through pan and zoom. */
internal fun PenSettings.drawRuling(
    c: Canvas, kind: Kind, view: RectF, zoom: Float, paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
) {
    if (kind == Kind.PDF || view.isEmpty) return
    val rule = when (paperRule) {
        PaperRule.AUTO -> if (kind == Kind.CANVAS) PaperRule.DOTS else PaperRule.PLAIN
        else -> paperRule
    }
    val step = ruleSpacing.coerceIn(8, 96).toFloat()
    val detail = ((step * zoom - 6f) / 10f).coerceIn(0f, 1f)
    if (rule == PaperRule.PLAIN || detail <= 0f) return
    val dots = rule == PaperRule.DOTS
    paint.style = Paint.Style.FILL
    paint.color = if (darkPaper(kind)) 0xffc2d5ee.toInt() else 0xff4c6680.toInt()
    paint.alpha = (detail * (if (dots) 76 else 39)).roundToInt()
    paint.strokeWidth = max(.65f, 1f / zoom)
    val left = floor(view.left / step) * step
    val top = floor(view.top / step) * step
    if (rule == PaperRule.GRID) {
        var x = left
        while (x < view.right && x + step > x) {
            c.drawLine(x, view.top, x, view.bottom, paint)
            x += step
        }
    }
    var y = top
    while (y < view.bottom && y + step > y) {
        if (dots) {
            var x = left
            while (x < view.right && x + step > x) {
                c.drawCircle(x, y, .87f, paint)
                x += step
            }
        } else c.drawLine(view.left, y, view.right, y, paint)
        y += step
    }
}
