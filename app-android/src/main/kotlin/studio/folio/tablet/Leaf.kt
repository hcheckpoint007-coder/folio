package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Outline
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import folio.motion.Role
import folio.motion.Springs
import kotlin.math.abs
import kotlin.math.roundToInt

/** Narrower than this, the sheet comes up from below instead of lying over the side of the page. */
private const val BESIDE = 840
private const val WIDE = 362
/** The panel itself: 350 wide, 12 from the side, from under the header to 15 above the edge, its corners 30. */
private const val PANEL = 350
private const val ASIDE = 12
/** What a column of text needs to keep its lines as they are. */
private const val COLUMN = 744

/**
 * A second sheet of paper over the edge of the page: an answer, a source, a calculation. It slides over the page, and the page keeps its size, its
 * place and its line breaks under it. What stands in the way, the controls of the header, the tray and the column of a draft, steps aside by as much as
 * it must and comes back. A finger can take the sheet at its head at any time, also on its way.
 */
@SuppressLint("ViewConstructor")
internal class Leaf(private val app: MainActivity) : FrameLayout(app), Motion.Mover {
    /** How far it is still away from lying fully open, in pixels. */
    private val slide = Springs(1, Role.PANEL)
    var beside = true; private set
    private var inside: View? = null; private var foot: View? = null; private var scroll: View? = null
    private var leaving = false; private var tall = false; private var told = -1f
    private var down = 0f; private var across = 0f; private var start = 0.0; private var held = false; private var pace: VelocityTracker? = null
    private val slop = ViewConfiguration.get(app).scaledTouchSlop
    /** The part that can be taken hold of. */
    var head: View? = null
    val open get() = inside != null && !leaving
    val settled get() = !held && slide.settled(.5)
    /** Width or height of the whole sheet. */
    private val span get() = if (beside) (if (width > 0) width else app.dp(PANEL)) + app.dp(25) else if (height > 0) height else tallest()
    /** From 0, away, to 1, open. */
    val progress get() = if (inside == null) 0f else ((span - slide.at[0]) / (span - rest()).coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)
    /** What it covers once it has come to rest: from the right, or from below. */
    val overRight get() = if (open && beside) app.dp(WIDE) else 0
    val overBottom get() = if (open && !beside) (span - rest()).roundToInt() else 0

    init { outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { val r = app.dp(30).toFloat(); o.setRoundRect(0, 0, v.width, v.height + if (beside) 0 else r.toInt(), r) } }; clipToOutline = true }

    private fun room() = (parent as? View)?.height?.takeIf { it > 0 } ?: app.resources.displayMetrics.heightPixels
    private fun tallest() = (room() * .86f).toInt()
    /** The place of rest: all of it, or a little more than half of the page when it comes from below. */
    private fun rest() = if (beside || tall || room() < app.dp(420)) 0.0 else tallest() - room() * .56
    /** From below it takes a share of the page, also when the keyboard makes the page smaller. */
    override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, if (beside) h else MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(h) * .86f).toInt(), MeasureSpec.EXACTLY))
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); if (beside || inside == null || held || oldh == 0 || h == oldh) return
        post { if (inside == null || held) return@post; val to = if (leaving) span.toDouble() else rest(); if (settled) { slide.jump(to); frame(); rested() } else slide.aim(to); if (!leaving) app.leafGoal() } }
    /** The handle, which says how tall the sheet stands. */
    var grip: View? = null
    private fun fitsBeside(): Boolean { val c = app.resources.configuration; return c.screenWidthDp >= BESIDE && (!app.textMode || app.onBoard || c.screenWidthDp - WIDE >= COLUMN * c.fontScale) }

    /** Shows [view]. Coming after another sheet, or while one is on its way out, it goes on from there. [now] is for a screen that was rebuilt around it. */
    fun show(stage: FrameLayout, view: View, scroll: View, foot: View, now: Boolean) {
        val was = beside; beside = fitsBeside(); val hidden = if (inside == null || was != beside || parent == null) null else slide.at[0]
        if (parent !== stage) { (parent as? ViewGroup)?.removeView(this); stage.addView(this) }
        if (inside !== view) { removeAllViews(); (view.parent as? ViewGroup)?.removeView(view); view.layoutDirection = app.reading; addView(view, LayoutParams(FILL, FILL)) }
        // Whatever stands around it may be new. It is told where the sheet is in any case.
        inside = view; this.scroll = scroll; this.foot = foot; leaving = false; told = -1f
        layoutParams = if (beside) LayoutParams(app.dp(PANEL), FILL, Gravity.END).apply { topMargin = app.dp(if (app.focusMode) ASIDE else 89); bottomMargin = app.dp(15); marginEnd = app.dp(ASIDE) } else LayoutParams(FILL, FILL, Gravity.BOTTOM)
        setBackgroundColor(app.colors.surface); elevation = app.dp(9).toFloat(); val tone = if (app.settings.night) 0xff000000.toInt() else 0xff203751.toInt(); outlineAmbientShadowColor = tone; outlineSpotShadowColor = tone
        foreground = if (beside && app.settings.night) app.round(0, 30, app.colors.rule) else null; visibility = VISIBLE; invalidateOutline()
        if (hidden == null) slide.jump((if (beside) app.dp(PANEL + 25) else tallest()).toDouble())
        aim(now)
    }
    /** Leaves the way it came, from wherever it is. The page has the pen again at once. */
    fun hide(push: Double? = null) { if (!open) return; leaving = true; go(span.toDouble(), push, false) }
    /** Nothing of it stays, at once. For a screen that is taken down. */
    fun drop() { Motion.stop(this); removeAllViews(); (parent as? ViewGroup)?.removeView(this); inside = null; leaving = false; told = -1f }
    private fun aim(now: Boolean, push: Double? = null) = go(rest(), push, now)
    private fun go(to: Double, push: Double?, now: Boolean) {
        held = false; slide.aim(to); if (push != null) slide.push(push); app.leafGoal()
        if (now || Motion.still || !isAttachedToWindow && parent == null) { slide.finish(); frame(); rested() } else { frame(); Motion.run(this) }
    }
    override fun step(seconds: Double): Boolean {
        if (held) return false
        slide.step(seconds); if (!slide.settled(.4)) { frame(); return true }
        slide.finish(); frame(); rested(); return false
    }
    private fun rested() {
        if (leaving) { drop(); app.leafMoved(0f); return }
        // What lies below the edge of the window can still be scrolled to.
        val hidden = if (beside) 0 else slide.at[0].roundToInt(); scroll?.let { if (it.paddingBottom != hidden) it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, hidden) }
        grip?.let { ViewCompat.setStateDescription(it, if (tall) "Tall" else "Half") }
    }
    private fun frame() {
        val x = slide.at[0].toFloat(); if (beside) { translationX = if (layoutDirection == LAYOUT_DIRECTION_RTL) -x else x; translationY = 0f; foot?.translationY = 0f } else { translationY = x; translationX = 0f; foot?.translationY = -minOf(x, rest().toFloat().coerceAtLeast(0f)) }
        val p = progress; alpha = if (beside) p else 1f; if (p != told) { told = p; app.leafMoved(p) }
    }

    // ---- The finger ----

    override fun dispatchTouchEvent(e: MotionEvent): Boolean = if (leaving) false else super.dispatchTouchEvent(e)
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = if (beside) e.rawX else e.rawY; across = if (beside) e.rawY else e.rawX; start = slide.at[0]; pace?.recycle(); pace = if (onHead(e)) VelocityTracker.obtain() else null; note(e) }
            MotionEvent.ACTION_MOVE -> { note(e); if (pace != null) { val d = abs((if (beside) e.rawX else e.rawY) - down); if (d > slop && d > abs((if (beside) e.rawY else e.rawX) - across)) { take(e); return true } } }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pace?.recycle(); pace = null }
        }
        return false
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        note(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (held) follow(e) else if (pace != null && abs((if (beside) e.rawX else e.rawY) - down) > slop) take(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (held) { pace?.computeCurrentVelocity(1000); val v = if (e.actionMasked == MotionEvent.ACTION_UP) (if (beside) pace?.xVelocity else pace?.yVelocity) ?: 0f else 0f; let(v.toDouble()) }; pace?.recycle(); pace = null }
        }
        return true
    }
    private fun onHead(e: MotionEvent) = head.let { h -> h != null && e.y <= h.bottom + app.dp(8) }
    private fun note(e: MotionEvent) { val p = pace ?: return; val c = MotionEvent.obtain(e); c.offsetLocation(e.rawX - e.x, e.rawY - e.y); p.addMovement(c); c.recycle() }
    /** The finger has it from where it is. The way to this point is not made up for. */
    private fun take(e: MotionEvent) { held = true; Motion.stop(this); start = slide.at[0]; down = if (beside) e.rawX else e.rawY; parent?.requestDisallowInterceptTouchEvent(true) }
    private fun follow(e: MotionEvent) { val raw = start + (if (beside) e.rawX else e.rawY) - down; slide.jump(if (raw < 0) raw * .18 else raw); frame() }
    /** It lands where its speed would carry it. */
    private fun let(v: Double) {
        val end = slide.at[0] + v * .12; val places = if (beside) listOf(0.0, span.toDouble()) else listOf(0.0, tallest() - room() * .56, span.toDouble()); val to = places.minBy { abs(it - end) }
        held = false; if (to == places.last()) { pushed = v; app.evidence?.close() ?: hide(v); return }
        tall = !beside && to == 0.0; aim(false, v)
    }
    private var pushed: Double? = null
    fun leave() { val v = pushed; pushed = null; hide(v) }
    /** More of it, or less, without a drag. */
    fun stretch() { if (beside) return; tall = !tall; aim(false) }
    val stretched get() = tall

}

/** Where the sheet is going has changed: the tray and the page make room for it, or take theirs back. */
internal fun MainActivity.leafGoal() {
    if (!staged) return
    val ink = evidence?.about(); if (!textMode) { sheet.under(leaf.overRight, leaf.overBottom, ink); penShelf(); for (i in 0 until panel.childCount) standAside(panel.getChildAt(i), true) }
}

/** What is in its way moves with it, as one piece. Nothing is laid out again for that. The header stands above it and stays. */
internal fun MainActivity.leafMoved(p: Float) {
    if (!textMode) return; val over = if (leaf.beside) dp(WIDE).toFloat() else 0f
    column?.let { c -> val spare = (panel.width - c.width) / 2f; c.translationX = -(over - spare).coerceIn(0f, spare.coerceAtLeast(0f)) * p }
}

/** What stands at the far side of the page, in its middle or across all of it keeps to the part the sheet leaves free, also when it comes later. */
internal fun MainActivity.standAside(v: View, moving: Boolean) {
    val p = v.layoutParams as? FrameLayout.LayoutParams ?: return; if (textMode || v is InkPage || v is Palette || p.width == FILL && p.height == FILL) return
    val g = if (p.gravity == -1) 0 else p.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK; val middle = g and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL; val far = g and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK == Gravity.END
    if (!middle && !far && p.width != FILL) return
    val own = v.getTag(R.id.aside) as? Int ?: p.marginEnd.also { v.setTag(R.id.aside, it) }; val want = own + if (middle && p.width != FILL) leaf.overRight / 2 else leaf.overRight; if (p.marginEnd == want) return
    val was = v.left + v.translationX; p.marginEnd = want; v.layoutParams = p
    // It goes to its new place in one way with the sheet, and does not turn up there.
    if (moving && v.isLaidOut && !Motion.still) v.addOnLayoutChangeListener(object : View.OnLayoutChangeListener { override fun onLayoutChange(a: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) { v.removeOnLayoutChangeListener(this); if (p.width == FILL) return; val m = Moving(v, Role.PANEL, .3, (was - l).toDouble()) { v.translationX = it.toFloat() }; v.translationX = was - l; m.to(0.0) } })
}

/** A box on the page, where it is seen now, in the coordinates of what lies over the page. */
internal fun MainActivity.onStage(box: android.graphics.RectF): android.graphics.RectF { val a = IntArray(2); val b = IntArray(2); sheet.getLocationInWindow(a); panelStage.getLocationInWindow(b); val p = sheet.screenPoint(box.left, box.top); val q = sheet.screenPoint(box.right, box.bottom); return android.graphics.RectF(p.x, p.y, q.x, q.y).apply { offset((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat()) } }

/** The width of the page that nothing lies over once everything has come to rest. */
internal fun MainActivity.freeWidth() = (panel.width - leaf.overRight).coerceAtLeast(1)
