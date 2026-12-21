package studio.folio.tablet

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupWindow
import folio.motion.Role
import folio.motion.Springs
import kotlin.math.roundToInt

/** A surface that opens out of the place it came from. Only its outline moves: what is on it stands still from the first frame, and is not scaled or laid out again. */
internal class Growth(private val v: View, private val corner: Float, private val inner: View? = null) {
    /** Where it begins, in its own coordinates. */
    val start = Rect(); private var p = 1f
    init { v.outlineProvider = object : ViewOutlineProvider() { override fun getOutline(view: View, o: Outline) = trace(view.width, view.height, o) }; v.clipToOutline = true }
    fun from(anchor: Rect?) { val at = IntArray(2); v.getLocationOnScreen(at); val a = anchor ?: Rect(at[0] + v.width / 2, at[1] + v.height / 2, at[0] + v.width / 2, at[1] + v.height / 2)
        start.set((a.left - at[0]).coerceIn(0, v.width), (a.top - at[1]).coerceIn(0, v.height), (a.right - at[0]).coerceIn(0, v.width), (a.bottom - at[1]).coerceIn(0, v.height)) }
    fun show(value: Double) { val x = value.toFloat(); p = x.coerceIn(0f, 1f); v.alpha = (x * 5f).coerceIn(0f, 1f); inner?.alpha = ((x - .2f) / .5f).coerceIn(0f, 1f); v.invalidateOutline() }
    private fun trace(w: Int, h: Int, o: Outline) {
        fun at(a: Int, b: Int) = (a + (b - a) * p).roundToInt()
        val l = at(start.left, 0); val t = at(start.top, 0); val r = maxOf(at(start.right, w), l); val b = maxOf(at(start.bottom, h), t); o.setRoundRect(l, t, r, b, minOf(corner, (r - l) / 2f, (b - t) / 2f).coerceAtLeast(0f)); o.alpha = 1f
    }
}

/** A small window at a tool. It opens out of the tool and goes back into it, also when it is sent back while it opens. The page has the pen at once. */
internal class Popover(private val app: MainActivity, content: View, w: Int, h: Int, private val from: Rect?) : PopupWindow(content, w, h, true) {
    private var open: Moving? = null; private var leaving = false
    /** Turned from the short to the long form it only changes its content. Nothing opens anew. */
    var still = false
    // isShowing stays the system's own word. PopupWindow asks it before it changes or removes its window, so saying "no" too early would leave the window there for good.
    override fun showAtLocation(parent: View, gravity: Int, x: Int, y: Int) {
        super.showAtLocation(parent, gravity, x, y); val v = (contentView.parent as? View) ?: contentView; if (Motion.still || still) return; v.alpha = 0f
        v.addOnLayoutChangeListener(object : View.OnLayoutChangeListener { override fun onLayoutChange(a: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) { if (r <= l || b <= t) return; v.removeOnLayoutChangeListener(this)
            val g = Growth(v, app.dp(14).toFloat(), contentView); g.from(from); open = Moving(v, Role.PANEL, .0015, 0.0) { g.show(it) }; g.show(0.0); open!!.to(1.0) } })
    }
    override fun dismiss() {
        if (leaving) return; val o = open; if (!super.isShowing() || o == null || Motion.still || !contentView.isAttachedToWindow) { super.dismiss(); return }
        // What reaches it in the moment until the system knows belongs to the page.
        isTouchable = false; isFocusable = false; setTouchInterceptor { _, e -> app.passOn(e); true }; update(); leaving = true; o.to(0.0) { drop() }
    }
    fun drop() { leaving = true; open?.let(Motion::stop); super.dismiss() }
}

/** A full window of Folio, such as Home. It fades over the page behind it, and does not keep the page waiting while it goes. */
internal class Full(private val app: MainActivity, theme: Int) : Dialog(app, theme) {
    /** With these only a piece of the window is to be seen, and it opens out of [origin]. */
    var piece: View? = null; var origin: View? = null
    private var seen: Moving? = null; private var leaving = false
    override fun isShowing() = super.isShowing() && !leaving
    override fun show() { super.show(); val v = window!!.decorView; if (Motion.still) return; val one = piece; if (one != null) { grow(one); return }; seen = Moving(v, Role.FADE, .004, 0.0) { v.alpha = it.toFloat().coerceIn(0f, 1f) }; v.alpha = 0f; seen!!.to(1.0) }
    private fun grow(one: View) { one.alpha = 0f; one.addOnLayoutChangeListener(object : View.OnLayoutChangeListener { override fun onLayoutChange(a: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) { if (r <= l || b <= t) return; one.removeOnLayoutChangeListener(this)
        one.post { val g = Growth(one, app.dp(Corner.SHEET).toFloat(), (one as? android.view.ViewGroup)?.getChildAt(0)); g.from(Origin.of(origin)); seen = Moving(one, Role.PANEL, .0015, 0.0) { g.show(it) }; g.show(0.0); if (leaving) drop() else seen!!.to(1.0) } } }) }
    /** While a page unfolds out of it, it stays until that is done, whoever closes it. */
    var held = false
    override fun dismiss() { if (leaving || held) return; val s = seen; val v = window?.decorView; if (!super.isShowing() || s == null || Motion.still || v?.isAttachedToWindow != true) { super.dismiss(); return }
        leaving = true; window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE); s.to(0.0) { drop() } }
    /** At once. What is behind looks the same by now. */
    fun drop() { leaving = true; seen?.let(Motion::stop); if (window?.decorView?.parent != null) super.dismiss() }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean { if (!leaving) return super.dispatchTouchEvent(ev); app.passOn(ev); return true }
}

/** A contact that reached a window on its way out belongs to the page under it. */
internal fun MainActivity.passOn(ev: MotionEvent) { val p = IntArray(2); window.decorView.getLocationOnScreen(p); val e = MotionEvent.obtain(ev); e.offsetLocation(ev.rawX - ev.x - p[0], ev.rawY - ev.y - p[1]); dispatchTouchEvent(e); e.recycle() }

/**
 * The little page on Home becomes the page itself: it goes to the very place, and to the very size, at which the note is open by then. [page] says
 * where that is as soon as it is known, and can still change its answer while the picture is on its way.
 */
@SuppressLint("ViewConstructor")
internal class Unfold(private val app: MainActivity, private val stage: FrameLayout, picture: Bitmap, private val from: RectF, private val page: () -> RectF?, private val seen: (Float) -> Unit, private val done: () -> Unit) : Motion.Mover {
    private val way = Springs(1, Role.WORKSPACE).apply { jump(0.0); aim(1.0) }
    private val w = picture.width; private val h = picture.height; private val clip = Rect(); private var to = RectF()
    private val copy = ImageView(app).apply { setImageBitmap(picture); scaleType = ImageView.ScaleType.FIT_XY; pivotX = 0f; pivotY = 0f; elevation = app.dp(8).toFloat(); outlineProvider = null; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    /** How much of the picture is seen in the small one: it shows the top of the page. */
    private val part = (from.height() / (from.width() / w) / h).coerceIn(.05f, 1f)
    fun go() { to = guess(); stage.addView(copy, FrameLayout.LayoutParams(w, h)); frame(); Motion.run(this) }
    private fun guess() = RectF(0f, 0f, stage.width.toFloat(), stage.width * h / w.toFloat())
    override fun step(seconds: Double): Boolean {
        if (copy.parent == null || !stage.isAttachedToWindow) return false
        val known = page(); if (known != null) to = if (known.isEmpty) guess() else known
        way.step(seconds); val there = way.settled(.002); if (there) way.finish(); frame(); if (there && known != null) { done(); return false }; return true
    }
    private fun frame() {
        val p = way.at[0].toFloat(); val k = from.width() / w + (to.width() / w - from.width() / w) * p; copy.scaleX = k; copy.scaleY = k; copy.translationX = from.left + (to.left - from.left) * p; copy.translationY = from.top + (to.top - from.top) * p
        clip.set(0, 0, w, (h * (part + (1f - part) * p.coerceIn(0f, 1f))).roundToInt()); copy.clipBounds = clip; seen(p)
    }
}
