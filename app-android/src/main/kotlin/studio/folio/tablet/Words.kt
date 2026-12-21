package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import folio.motion.Role
import folio.motion.Springs

/**
 * A few words in a line, one of which holds. Where they fit, the one lens of the app lies under the word that holds and can be slid to another; letting go
 * decides. With very large type they scroll instead, and a line under the word goes from word to word. The control outlives the screen around it being drawn again, so that the line never starts anew.
 */
@SuppressLint("ViewConstructor")
internal class Words(private val app: MainActivity, private val size: Int, hint: String, private val gap: Int = 9) : HorizontalScrollView(app), Motion.Mover {
    private val rail = Springs(2, Role.PEN); private var names = emptyList<String>(); private var chosen = -1; private var laid = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val line = object : LinearLayout(app) {
        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(c, l, t, r, b); aim(!laid || c); laid = true }
        override fun dispatchDraw(c: Canvas) { super.dispatchDraw(c); if (chosen >= 0 && rail.at[1] > rail.at[0]) { paint.color = app.colors.accent; val y = height - app.dp(10).toFloat(); val h = app.dp(2).toFloat(); c.drawRoundRect(rail.at[0].toFloat(), y, rail.at[1].toFloat(), y + h, h / 2, h / 2, paint) } }
    }
    private val about = hint; private var slots: Slots? = null; private var acts = emptyList<() -> Unit>()
    private fun fits(n: List<String>): Boolean { val p = Paint().apply { textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics) }; return n.sumOf { p.measureText(it).toDouble() } + n.size * app.dp(12) <= app.dp(306) * 1.1 }
    init { isHorizontalScrollBarEnabled = false; contentDescription = hint; isFocusable = false; overScrollMode = OVER_SCROLL_NEVER; addView(line) }

    /** With the lens nothing scrolls: the places share the width there is, and every word is to be seen. */
    override fun onMeasure(w: Int, h: Int) { super.onMeasure(w, h); val c = getChildAt(0); if (slots != null && c != null && MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED) c.measure(MeasureSpec.makeMeasureSpec(measuredWidth - paddingLeft - paddingRight, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(c.measuredHeight, MeasureSpec.EXACTLY)) }
    fun set(list: List<Triple<String, Boolean, () -> Unit>>): Words {
        (parent as? ViewGroup)?.removeView(this); val same = names == list.map { it.first }; names = list.map { it.first }
        acts = list.map { it.third }; chosen = list.indexOfFirst { it.second }
        if (!same) { removeAllViews(); slots = null; if (chosen >= 0 && fits(names)) { val (box, s) = app.well(names, about, { chosen }, if (size <= Scale.CAPTION) 36 else 42) { n -> acts.getOrNull(n)?.invoke() }; slots = s; isFillViewport = true; addView(box, LayoutParams(FILL, WRAP)) } else addView(line) }
        slots?.let { it.aim(chosen); return this }
        if (!same) { line.removeAllViews(); laid = false; list.forEachIndexed { i, (name, _, _) -> line.addView(app.button(name) {}.apply { textSize = size.toFloat(); typeface = Typeface.DEFAULT; setPadding(if (i == 0) 0 else app.dp(gap), 0, app.dp(gap), 0); minWidth = 0; minimumWidth = app.dp(36) }, LinearLayout.LayoutParams(WRAP, app.dp(48))) } }
        list.forEachIndexed { i, (_, on, go) -> (line.getChildAt(i) as TextView).apply { setOnClickListener { Origin.note(this); go() }; setTextColor(if (on) app.colors.ink else app.colors.soft); ViewCompat.setStateDescription(this, if (on) "Chosen" else null) } }
        chosen = list.indexOfFirst { it.second }; if (laid) aim(false); return this
    }
    private fun aim(now: Boolean) {
        val v = line.getChildAt(chosen) as? TextView ?: run { line.invalidate(); return }; val l = v.left + v.paddingLeft.toDouble(); val r = v.right - v.paddingRight.toDouble()
        if (now || Motion.still || rail.at[1] <= rail.at[0]) { Motion.stop(this); rail.jump(l, r); line.invalidate() } else { rail.aim(l, r); Motion.run(this) }
    }
    override fun step(seconds: Double): Boolean { rail.step(seconds); val more = !rail.settled(.3); if (!more) rail.finish(); line.invalidate(); return more }
}

/** A line to write on, as on paper: no box, only the line itself, which turns to the accent while it is written on. */
internal fun MainActivity.written(hintText: String, value: String, size: Int, serif: Boolean, lines: Int): EditText = EditText(this).apply {
    hint = hintText; textSize = size.toFloat(); setTextColor(colors.ink); setHintTextColor(colors.soft); if (serif) typeface = Typeface.SERIF; letterSpacing = Scale.tracking(size)
    minHeight = dp(48); minLines = 1; maxLines = lines; gravity = Gravity.START or Gravity.CENTER_VERTICAL; setText(value); setPadding(0, dp(Space.S), 0, dp(10))
    background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), Underline(colors.accent, dp(2))); addState(intArrayOf(), Underline(colors.rule, dp(1).coerceAtLeast(1))) }
}
internal class Underline(color: Int, private val h: Int) : android.graphics.drawable.ColorDrawable(color) { override fun draw(c: Canvas) { val save = c.save(); c.clipRect(bounds.left, bounds.bottom - h, bounds.right, bounds.bottom); super.draw(c); c.restoreToCount(save) } }

/** What one may do next, in the voice of the text and not louder than it. */
internal fun MainActivity.quiet(text: String, action: () -> Unit): TextView = button(text, action = action).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; typeface = Typeface.DEFAULT; textSize = Scale.CONTROL.toFloat(); setPadding(0, 0, dp(12), 0) }

/** What was chosen on the page, quoted: the thin line beside it is the same one that stands beside the ink on the page. */
internal fun MainActivity.quoted(v: View, w: Int = WRAP, h: Int = WRAP): LinearLayout = row().apply { gravity = Gravity.NO_GRAVITY
    addView(View(context).apply { setBackgroundColor(colors.accent) }, LinearLayout.LayoutParams(dp(2), FILL)); addView(v, LinearLayout.LayoutParams(w, h).apply { marginStart = dp(Space.M) }) }

/**
 * What was chosen on the page goes to the place where the sheet quotes it, so that both are seen to be the same thing. Only a picture travels. The ink
 * stays where it is, and the pen can write meanwhile. [to] is asked anew for each frame, because the sheet is on its way too.
 */
internal class Travel(private val app: MainActivity, picture: Bitmap, private val from: RectF, private val to: () -> ImageView?) : Motion.Mover {
    private val way = Springs(1, Role.WORKSPACE).apply { jump(0.0); aim(1.0) }; private val stage: FrameLayout = app.panelStage; private val w = picture.width.toFloat(); private val h = picture.height.toFloat()
    private val copy = ImageView(app).apply { setImageBitmap(picture); scaleType = ImageView.ScaleType.FIT_XY; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; pivotX = 0f; pivotY = 0f; elevation = app.dp(7).toFloat(); outlineProvider = null }
    fun go() { if (Motion.still || !stage.isAttachedToWindow || from.isEmpty) return; stage.addView(copy, FrameLayout.LayoutParams(w.toInt(), h.toInt())); to()?.alpha = 0f; step(0.0); Motion.run(this) }
    override fun step(seconds: Double): Boolean {
        val v = to(); if (v == null || !app.leaf.open) { v?.alpha = 1f; stage.removeView(copy); return false }
        if (v.width == 0) return true; v.alpha = 0f; way.step(seconds); val p = way.at[0].toFloat(); val a = IntArray(2); val b = IntArray(2); v.getLocationInWindow(a); stage.getLocationInWindow(b)
        val k = minOf((v.width - v.paddingLeft - v.paddingRight) / w, (v.height - v.paddingTop - v.paddingBottom) / h); val x = a[0] - b[0] + v.paddingLeft.toFloat(); val y = a[1] - b[1] + v.paddingTop.toFloat()
        val start = from.width() / w; copy.scaleX = start + (k - start) * p; copy.scaleY = from.height() / h + (k - from.height() / h) * p; copy.translationX = from.left + (x - from.left) * p; copy.translationY = from.top + (y - from.top) * p
        if (!way.settled(.002)) return true; v.alpha = 1f; stage.removeView(copy); return false
    }
}
