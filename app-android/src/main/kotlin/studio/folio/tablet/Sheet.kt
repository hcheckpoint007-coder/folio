package studio.folio.tablet

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Outline
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import folio.motion.Role
import kotlin.math.abs
import kotlin.math.roundToInt

/** What was pressed last, and where it is on the screen. What opens because of it grows out of it and goes back into it. */
internal object Origin {
    private val at = Rect(); private var time = 0L
    fun note(v: View) { val p = IntArray(2); v.getLocationOnScreen(p); at.set(p[0], p[1], p[0] + v.width, p[1] + v.height); time = SystemClock.uptimeMillis() }
    /** A menu that leads to another one hands on its own origin, so that the second stands where the first stood. */
    fun put(r: Rect?) { if (r != null) { at.set(r); time = SystemClock.uptimeMillis() } }
    fun of(v: View?): Rect? = if (v == null || !v.isShown || v.width == 0) null else { val p = IntArray(2); v.getLocationOnScreen(p); Rect(p[0], p[1], p[0] + v.width, p[1] + v.height) }
    /** Only what was pressed just now. Something that opens later has no origin. */
    fun recent() = if (time > 0 && SystemClock.uptimeMillis() - time < 700 && !at.isEmpty) Rect(at) else null
}

/** The four ways in which something stands over the page, each with one reason. */
internal enum class Stand { /** A few things to choose from, next to what was pressed. */ MENU, /** Something to work through, at the side. */ SIDE, /** The same on a narrow screen. */ BELOW, /** A short question that waits for its answer. */ ASK }

/**
 * A window of Folio. How far it is open is one number on a spring, so it can be closed while it opens and goes back from where it is. As soon as it is
 * on its way out the page has the pen again. [from] is what it grows out of.
 */
internal class Sheet(private val app: MainActivity, theme: Int, private var form: Stand, val from: Rect?) : AlertDialog(app, theme) {
    private var open: Moving? = null; private var leaving = false; private var shape = 0f; private var corner = 0f; private var placed = false
    private val start = Rect(); private val decor get() = window!!.decorView
    /** Where it can be taken hold of and pushed out. */
    var head: View? = null
    val shown get() = open?.value ?: 0.0

    override fun isShowing() = super.isShowing() && !leaving
    override fun show() {
        create(); window!!.setWindowAnimations(0); place(); decor.alpha = 0f; app.sheets += this; super.show()
        val look = object : View.OnLayoutChangeListener { override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) { if (r <= l || b <= t) return; v.removeOnLayoutChangeListener(this); begin() } }
        decor.addOnLayoutChangeListener(look); head?.let(::takes)
    }
    private fun begin() {
        if (leaving) return
        if (form == Stand.MENU) settlePlace(); aimStart()
        open = Moving(decor, if (form == Stand.ASK) Role.FLOATING else Role.PANEL, .0015, 0.0, ::frame); frame(0.0); open!!.to(1.0)
    }
    /** Where it begins, in its own coordinates: the edge next to what was pressed. */
    private fun aimStart() { val p = IntArray(2); decor.getLocationOnScreen(p); val w = decor.width; val h = decor.height; val a = from ?: Rect(p[0] + w / 2, p[1] + h / 2, p[0] + w / 2, p[1] + h / 2)
        start.set((a.left - p[0]).coerceIn(0, w), (a.top - p[1]).coerceIn(0, h), (a.right - p[0]).coerceIn(0, w), (a.bottom - p[1]).coerceIn(0, h)) }
    private fun frame(v: Double) {
        val p = v.toFloat(); shape = p.coerceIn(0f, 1f)
        when (form) {
            Stand.MENU -> { decor.alpha = (p * 5f).coerceIn(0f, 1f); inner()?.alpha = ((p - .2f) / .5f).coerceIn(0f, 1f); decor.invalidateOutline() }
            Stand.SIDE -> { decor.alpha = p.coerceIn(0f, 1f); decor.translationX = (decor.width + app.dp(25)) * (1f - p) * if (app.reading == View.LAYOUT_DIRECTION_RTL) -1 else 1 }
            Stand.BELOW -> { decor.alpha = 1f; decor.translationY = decor.height * (1f - p) }
            Stand.ASK -> { decor.alpha = (p * 2.2f).coerceIn(0f, 1f); val k = .94f + .06f * p; decor.pivotX = start.exactCenterX(); decor.pivotY = start.exactCenterY(); decor.scaleX = k; decor.scaleY = k }
        }
    }
    private fun inner() = (decor as? android.view.ViewGroup)?.getChildAt(0)

    /** Goes back the way it came, from wherever it is. */
    override fun dismiss() = close(null)
    private fun close(push: Double?) {
        if (leaving) return; val o = open
        if (!super.isShowing() || o == null || Motion.still || !decor.isAttachedToWindow) { gone(); return }
        leaving = true; window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE); window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        o.to(0.0, push = push) { gone() }
    }
    /** The system needs a moment to learn that this window takes no more input. What the pen does in that moment belongs to the page already. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!leaving) return super.dispatchTouchEvent(ev); app.passOn(ev); return true
    }
    /** At once, for a screen that goes away. */
    fun drop() { open?.let(Motion::stop); gone() }
    private fun gone() { app.sheets -= this; leaving = true; if (window?.decorView?.parent != null) super.dismiss() }

    // ---- Place ----

    private fun bars() = ViewCompat.getRootWindowInsets(app.window.decorView)?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()) ?: androidx.core.graphics.Insets.NONE
    /** The free part of the app's own window, in screen coordinates. */
    private fun room(): Rect { val p = IntArray(2); val v = app.window.decorView; v.getLocationOnScreen(p); val b = bars(); val m = app.resources.displayMetrics
        return Rect(p[0] + b.left, p[1] + b.top, p[0] + (if (v.width > 0) v.width else m.widthPixels) - b.right, p[1] + (if (v.height > 0) v.height else m.heightPixels) - b.bottom) }
    private fun place() {
        val w = window ?: return; val room = room(); val c = app.resources.configuration; val colors = app.colors; val gap = app.dp(Space.S)
        corner = app.dp(when (form) { Stand.SIDE, Stand.BELOW -> 30; Stand.MENU -> 20; Stand.ASK -> 26 }).toFloat()
        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colors.surface)); w.setElevation(app.dp(10).toFloat())
        decor.outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = trace(v, o) }; decor.clipToOutline = true
        decor.foreground = if (app.settings.night) app.round(0, corner.toInt(), colors.rule).apply { cornerRadius = corner } else null
        w.setDimAmount(when (form) { Stand.MENU -> 0f; Stand.ASK -> if (app.settings.night) .34f else .08f; else -> 0f })
        when (form) {
            Stand.SIDE -> { w.setGravity((if (app.reading == View.LAYOUT_DIRECTION_RTL) Gravity.LEFT else Gravity.RIGHT) or Gravity.TOP); val top = app.dp(if (room.height() < app.dp(480)) 12 else 89); w.attributes = w.attributes.apply { x = app.dp(12); y = top }; w.setLayout(minOf((app.dp(350) * c.fontScale.coerceIn(1f, 1.4f)).toInt(), room.width() - app.dp(24)), room.height() - top - app.dp(15)); fill() }
            Stand.BELOW -> { w.setGravity(Gravity.BOTTOM); w.setLayout(minOf(room.width(), app.dp(640)), WRAP) }
            Stand.ASK -> { w.setGravity(Gravity.CENTER); w.setLayout(minOf(room.width() - app.dp(Space.XL), app.dp(440)), WRAP) }
            Stand.MENU -> {
                val a = from!!; val wide = minOf((app.dp(296) * c.fontScale.coerceIn(1f, 1.5f)).toInt(), room.width() - 2 * gap)
                decor.measure(View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(room.height() - 2 * gap, View.MeasureSpec.AT_MOST)); val tall = decor.measuredHeight
                val below = room.bottom - gap - a.bottom; val above = a.top - room.top - gap; val beside = minOf(below, above) < 0 || maxOf(below, above) < minOf(tall, app.dp(260))
                val high = if (beside) minOf(tall, room.height() - 2 * gap) else if (tall <= below || below >= above) minOf(tall, below - app.dp(4)) else minOf(tall, above - app.dp(4))
                val y = if (beside) (a.centerY() - high / 2).coerceIn(room.top + gap, maxOf(room.top + gap, room.bottom - gap - high)) else if (tall <= below || below >= above) a.bottom + app.dp(4) else a.top - app.dp(4) - high
                // It lines up with the side of what was pressed that is nearer to the edge, so that it opens towards the middle.
                val x = (if (beside) (if (a.centerX() > room.centerX()) a.left - app.dp(4) - wide else a.right + app.dp(4)) else if (a.width() > wide) a.right - wide else if (a.centerX() > room.centerX()) a.right - wide else a.left).coerceIn(room.left + gap, room.right - gap - wide)
                want.set(x, y, x + wide, y + high); w.setGravity(Gravity.TOP or Gravity.LEFT); val b = bars(); val p = IntArray(2); app.window.decorView.getLocationOnScreen(p)
                w.attributes = w.attributes.apply { this.x = want.left - p[0] - b.left; this.y = want.top - p[1] - b.top }; w.setLayout(wide, high)
            }
        }
        placed = true
    }
    private val want = Rect()
    /** Bars that come and go move where a window counts from. What matters is where it is seen. */
    private fun settlePlace() { val p = IntArray(2); decor.getLocationOnScreen(p); val w = window ?: return; if (abs(p[0] - want.left) > 1 || abs(p[1] - want.top) > 1) { w.attributes = w.attributes.apply { x += want.left - p[0]; y += want.top - p[1] } } }
    /** The content fills the sheet and its buttons stay at the foot, however little there is. */
    private fun fill() { (findViewById<View>(android.R.id.content) as? android.view.ViewGroup)?.getChildAt(0)?.let { it.layoutParams = it.layoutParams.apply { height = FILL } } }
    private fun trace(v: View, o: Outline) {
        val w = v.width; val h = v.height; val p = if (form == Stand.MENU && placed) shape else 1f; val r = corner
        if (form == Stand.BELOW) { o.setRoundRect(0, 0, w, h + r.toInt(), r); return }
        fun at(a: Int, b: Int) = (a + (b - a) * p).roundToInt()
        val l = at(start.left, 0); val t = at(start.top, 0); val e = at(start.right, w); val b = at(start.bottom, h); o.setRoundRect(l, t, maxOf(e, l), maxOf(b, t), minOf(r, (e - l) / 2f, (b - t) / 2f).coerceAtLeast(0f)); o.alpha = 1f
    }
    /** The screen has another shape now. A menu has lost what it belonged to; the others find their new place. */
    fun refit() { if (!super.isShowing()) return; if (form == Stand.MENU) { drop(); return }; if (form != Stand.ASK) form = if (app.resources.configuration.screenWidthDp >= 600) Stand.SIDE else Stand.BELOW; decor.translationX = 0f; decor.translationY = 0f; app.window.decorView.post { if (super.isShowing()) { place(); decor.post { open?.jump(open!!.goal) } } } }

    // ---- The finger ----

    /** A sheet at the side can be pushed out by its head. Under the finger it is where the finger is, and it leaves with the finger's speed. */
    @SuppressLint("ClickableViewAccessibility")
    private fun takes(v: View) {
        if (form != Stand.SIDE && form != Stand.BELOW) return; val slop = ViewConfiguration.get(app).scaledTouchSlop; var x0 = 0f; var held = false; var pace: VelocityTracker? = null; var first = 0.0
        v.setOnTouchListener { _, e -> val side = form == Stand.SIDE; val at = if (side) e.rawX else e.rawY; val size = (if (side) decor.width else decor.height).coerceAtLeast(1)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { x0 = at; held = false; pace?.recycle(); pace = VelocityTracker.obtain() }
            MotionEvent.obtain(e).let { it.offsetLocation(e.rawX - e.x, e.rawY - e.y); pace?.addMovement(it); it.recycle() }
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> { if (!held && abs(at - x0) > slop) { held = true; x0 = at; first = open?.value ?: 1.0 }; if (held) open?.jump((first - (at - x0) / size).let { if (it > 1) 1 + (it - 1) * .1 else it }) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (held) { pace?.computeCurrentVelocity(1000); val speed = (if (side) pace?.xVelocity else pace?.yVelocity) ?: 0f; val o = open; if (o != null) { if (e.actionMasked == MotionEvent.ACTION_UP && o.value - speed * .12 / size < .5) close(-speed.toDouble() / size) else o.to(1.0, push = -speed.toDouble() / size) } }; pace?.recycle(); pace = null }
            }; true }
    }
}

/** The buttons of a sheet, as the system's own window has them. */
internal fun Sheet.buttons(accept: String?, close: String, action: () -> Unit) { setButton(DialogInterface.BUTTON_NEGATIVE, close) { _, _ -> }; if (accept != null) setButton(DialogInterface.BUTTON_POSITIVE, accept) { _, _ -> action() } }
