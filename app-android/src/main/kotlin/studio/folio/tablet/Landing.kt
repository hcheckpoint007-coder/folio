package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import folio.motion.Role
import folio.motion.Springs

/**
 * What was kept is written down, and one sees where: a small mark goes from what was pressed to the new passage and leaves a line in its margin for a moment.
 * It comes only once the note is safely stored. If it cannot be stored, or was taken back meanwhile, nothing is shown.
 */
internal fun MainActivity.landed(where: () -> RectF?) {
    val made = doc; val from = Origin.recent()?.let { r -> val p = IntArray(2); panelStage.getLocationOnScreen(p); RectF(r).apply { offset(-p[0].toFloat(), -p[1].toFloat()) } }; var tries = 0
    lateinit var look: Runnable; look = Runnable {
        if (isDestroyed || failed || doc !== made && doc.id != made.id) return@Runnable
        if (!stored()) { if (tries++ < 60) panel.postDelayed(look, 50); return@Runnable }
        val to = where() ?: return@Runnable; if (to.bottom < 0 || to.top > panelStage.height) return@Runnable
        panelStage.addView(Landing(this, from, to, doc), FrameLayout.LayoutParams(FILL, FILL))
    }; panel.post(look)
}

@SuppressLint("ViewConstructor")
internal class Landing(private val app: MainActivity, from: RectF?, private val to: RectF, private val made: folio.Doc) : View(app), Motion.Mover {
    private val d = resources.displayMetrics.density; private val at = Springs(2, Role.PANEL); private val line = Springs(1, Role.FADE); private var stay = 1.1; private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = app.colors.accent; strokeCap = Paint.Cap.ROUND }
    private val x = maxOf(to.left - 12 * d, 5 * d)
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; elevation = 4 * d; outlineProvider = null
        if (from == null || Motion.still) { at.jump(x.toDouble(), to.centerY().toDouble()); line.jump(1.0) } else { at.jump(from.centerX().toDouble(), from.centerY().toDouble()); at.aim(x.toDouble(), to.centerY().toDouble()); line.jump(0.0) }
        Motion.run(this)
    }
    override fun step(seconds: Double): Boolean {
        val there = at.settled(1.5); if (!there) at.step(seconds) else at.finish()
        // Taken back, it has nothing to point at any more.
        if (app.doc !== made && app.doc.id == made.id || app.doc.id != made.id) stay = 0.0
        if (there) { if (stay > 0) { line.aim(1.0); stay -= seconds } else line.aim(0.0); if (Motion.still) line.finish() else line.step(seconds) }
        if (there && stay <= 0 && line.settled(.01) && line.goal[0] == 0.0) { (parent as? ViewGroup)?.let { v -> v.post { v.removeView(this) } }; return false }
        invalidate(); return true
    }
    override fun onDetachedFromWindow() { Motion.stop(this); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val a = line.at[0].toFloat().coerceIn(0f, 1f); val half = to.height() / 2 * a
        if (a > 0) { p.alpha = (230 * a).toInt(); p.strokeWidth = 3 * d; c.drawLine(x, to.centerY() - half, x, to.centerY() + half, p) }
        if (a < .5f && stay > 0) { p.alpha = 255; c.drawCircle(at.at[0].toFloat(), at.at[1].toFloat(), 4 * d, p) }
    }
}
/** The lines of a draft from [start] to [end], as they are seen. */
internal fun MainActivity.linesSeen(start: Int, end: Int): RectF? {
    val e = editor ?: return null; val l = e.layout ?: return null; val a = l.getLineForOffset(start.coerceIn(0, e.length())); val b = l.getLineForOffset(end.coerceIn(0, e.length())); val p = IntArray(2); val q = IntArray(2); e.getLocationInWindow(p); panelStage.getLocationInWindow(q)
    val x = (p[0] - q[0] + e.totalPaddingLeft).toFloat(); val y = p[1] - q[1] + e.totalPaddingTop - e.scrollY; return RectF(x, (y + l.getLineTop(a)).toFloat(), x + l.width, (y + l.getLineBottom(b)).toFloat())
}
