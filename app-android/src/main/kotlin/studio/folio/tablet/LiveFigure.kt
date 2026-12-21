package studio.folio.tablet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.InputType
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import folio.answer.Block
import folio.answer.Live
import folio.compute.Exact
import folio.compute.Refused

/**
 * A figure with its values to try out. Moving a slider works out everything again on this tablet; nothing is sent and nothing is saved.
 * Values stay only when the person keeps them, and the figure as it was then stays beside them.
 */
@SuppressLint("ViewConstructor")
internal class LiveFigure(private val app: MainActivity, private val start: Live, private val look: Look, now: Live?, table: (List<List<String>>) -> View, formula: (String) -> View, private val changed: (Live) -> Unit, private val keep: ((Live) -> Unit)?) : LinearLayout(app) {
    private val colors get() = app.colors
    private var live = now ?: start
    private val picture = LivePicture(app, look); private val says = app.column(); private val numbers = app.column(); private val table = table; private var open = false; private var all = false
    private val rows = ArrayList<Row>(); private val trouble = app.label("", Scale.SMALL, colors.danger).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val back = app.button("Reset") { set(start) }; private val kept = app.button("Keep these values") { keep?.invoke(live) }; private val more: TextView; private val flip: TextView; private val rest = app.column()
    private class Row(val name: String, val bar: SeekBar, val box: EditText) { var control: Live.Control? = null }
    private val ends = HashMap<String, Pair<Exact, Exact>>()
    init {
        orientation = VERTICAL; if (start.title.isNotBlank()) mount(app.label(start.title, Scale.SMALL, colors.ink).apply { setPadding(0, 0, 0, app.dp(Space.XS)) }, FILL)
        if (start.tex.isNotBlank()) mount(formula(start.tex), FILL); mount(picture, FILL); mount(says, FILL)
        val first = start.controls.filter { it.name != "from" && it.name != "to" }.let { c -> if (c.size > 4) emptyList() else c }; for (c in first) mount(row(c), FILL); mount(trouble, FILL)
        for (c in start.controls) if (first.none { it.name == c.name }) rest.mount(row(c), FILL)
        more = app.button("") { all = !all; draw() }; flip = app.button("") { open = !open; draw() }
        val tools = app.row().apply { if (start.zoomed(true) !== start) { mount(app.button("Zoom in") { set(live.zoomed(true)) }.apply { contentDescription = "Zoom in" }); mount(app.button("Zoom out") { set(live.zoomed(false)) }.apply { contentDescription = "Zoom out" }) }; mount(back); mount(kept) }
        mount(android.widget.HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = false; addView(tools) }, FILL); if (rest.childCount > 0) { mount(more); mount(rest, FILL) }; mount(flip); mount(numbers, FILL); draw()
    }
    private fun set(next: Live) { live = next; trouble.visibility = View.GONE; changed(live); draw() }
    private fun change(name: String, v: Exact) { try { set(live.with(name, v)) } catch (e: Refused) { trouble.text = e.why; trouble.visibility = View.VISIBLE; for (r in rows) if (r.name != name) show(r) } }
    private fun name(c: Live.Control) = if (c.label.length == 1) c.label else c.label.replaceFirstChar { it.uppercase() }

    @SuppressLint("ClickableViewAccessibility")
    private fun row(c: Live.Control): View { val bar = SeekBar(app).apply { max = STEPS; contentDescription = name(c); minimumHeight = app.dp(48); setPadding(app.dp(14), app.dp(12), app.dp(14), app.dp(12)) }
        val box = EditText(app).apply { tag = c.name; setSingleLine(); textSize = Scale.near(Scale.SMALL).toFloat(); setTextColor(colors.ink); gravity = Gravity.END or Gravity.CENTER_VERTICAL; contentDescription = "${name(c)}, exact value"; inputType = InputType.TYPE_CLASS_PHONE; imeOptions = EditorInfo.IME_ACTION_DONE; minHeight = app.dp(44); setSelectAllOnFocus(true); background = app.round(colors.desk, Corner.CHIP); setPadding(app.dp(8), 0, app.dp(8), 0) }
        val r = Row(c.name, bar, box); rows += r
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onStartTrackingTouch(b: SeekBar) {}; override fun onStopTrackingTouch(b: SeekBar) {}
            override fun onProgressChanged(b: SeekBar, p: Int, person: Boolean) { if (person) r.control?.let { k -> change(k.name, at(k, p)) } } })
        // A slider inside a panel that scrolls keeps the finger once it has been taken hold of.
        bar.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        fun typed() { val k = r.control ?: return; if (box.text.toString() == written(k.value)) return; try { change(k.name, Live.number(box.text.toString())) } catch (e: Refused) { trouble.text = e.why; trouble.visibility = View.VISIBLE } }
        box.setOnEditorActionListener { _, _, _ -> typed(); true }; box.setOnFocusChangeListener { _, on -> if (!on) typed() }
        return app.row().apply { mount(app.label(name(c), Scale.SMALL, colors.ink).apply { maxLines = 2; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, app.dp(if (c.label.length < 4) 28 else 108), WRAP); mount(bar, 0, WRAP, 1f); mount(box, app.dp(76), app.dp(44)); setPadding(0, app.dp(2), 0, app.dp(2)) } }
    /** Whole steps from the lowest value, so that the slider lands on round numbers. */
    private fun at(c: Live.Control, p: Int): Exact { val steps = ((c.high - c.low) / c.step).decimal(java.math.MathContext.DECIMAL64).toDouble(); return (c.low + c.step * Exact.of(Math.round(p.toDouble() / STEPS * steps))).let { if (it > c.high) c.high else it } }
    private fun written(v: Exact) = Live.say(v, 6).removePrefix("≈ ")
    private fun show(r: Row) { val c = live.controls.firstOrNull { it.name == r.name } ?: return; r.control = c.copy(low = first(r.name, c).first, high = first(r.name, c).second); val k = r.control!!; val span = (k.high - k.low).decimal(java.math.MathContext.DECIMAL64).toDouble()
        if (!r.bar.isPressed) r.bar.progress = if (span == 0.0) 0 else Math.round((k.value - k.low).decimal(java.math.MathContext.DECIMAL64).toDouble() / span * STEPS).toInt(); if (!r.box.hasFocus() || r.bar.isPressed) r.box.setText(written(k.value)); r.bar.stateDescriptionOf(written(k.value)) }
    /** The ends of a slider stay where they were when it was drawn, unless the value lies outside them. */
    private fun first(name: String, c: Live.Control): Pair<Exact, Exact> { val e = ends[name]; if (e != null && c.value >= e.first && c.value <= e.second && !c.whole) return e; return (c.low to c.high).also { ends[name] = it } }
    private fun SeekBar.stateDescriptionOf(t: String) { if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = t else contentDescription = "${contentDescription.toString().substringBefore(", now")}, now $t" }

    private fun draw() { val d = live.drawn; picture.show(d); val other = live.source() != start.source(); for (r in rows) show(r); says.removeAllViews(); val moved = if (other) live.changed(start) else emptySet()
        (d.says + d.warns).forEachIndexed { i, t -> says.mount(app.label(if (i in moved) "Now: $t" else t, Scale.SMALL, if (i >= d.says.size) colors.soft else colors.ink).apply { setPadding(0, app.dp(Space.XS), 0, 0); if (i in moved) setTypeface(typeface, android.graphics.Typeface.BOLD) }, FILL) }
        back.visibility = if (other) View.VISIBLE else View.GONE; kept.visibility = if (other && keep != null) View.VISIBLE else View.GONE
        more.text = if (all) "Fewer values" else if (start is folio.answer.Graph) "Change the axis" else "Change the values"; rest.visibility = if (all) View.VISIBLE else View.GONE
        flip.text = if (open) "Hide the numbers" else "Show the numbers"; numbers.removeAllViews(); if (open) numbers.mount(table(d.table), FILL) }
    private companion object { const val STEPS = 1000 }
}

/** The picture itself: a curve with its notable points, or bars beside each other. What it shows is also said in words and in a table. */
@SuppressLint("ViewConstructor")
internal class LivePicture(context: Context, private val look: Look) : View(context) {
    private var d: Live.Drawn? = null; private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * look.sp }; private val path = Path(); private val dash = DashPathEffect(floatArrayOf(look.dp(6).toFloat(), look.dp(4).toFloat()), 0f)
    fun show(next: Live.Drawn) { d = next; contentDescription = (if (next.names.isEmpty()) "Graph. " else "Bar chart. ") + next.spoken; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES; requestLayout(); invalidate() }
    private val legend get() = d!!.let { if (it.tracks.size < 2) 0f else it.tracks.size * 18 * look.sp + look.dp(8) }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(resolveSize(look.dp(300), w), look.dp(if (d!!.names.isEmpty()) 230 else 200) + legend.toInt())
    override fun onDraw(c: Canvas) { val d = d ?: return; val line = 16 * look.sp; val bottom = height - legend - line * 1.5f; val top = line * 1.5f; fun t(v: Double, of: Live.Axis = d.up) = of.label(v) + if (d.percent) "%" else ""
        val left = (d.up.ticks.maxOfOrNull { words.measureText(t(it)) } ?: 0f) + look.dp(8); val right = width - look.dp(10).toFloat(); fun x(v: Double) = left + ((v - d.across.low) / (d.across.high - d.across.low) * (right - left)).toFloat()
        fun y(v: Double) = bottom - ((v - d.up.low) / (d.up.high - d.up.low) * (bottom - top)).toFloat()
        words.color = look.soft; if (d.up.words.isNotBlank()) c.drawText(d.up.words, 0f, line * .85f, words); paint.style = Paint.Style.STROKE; paint.pathEffect = null
        for (v in d.up.ticks) { paint.color = if (v == 0.0) look.soft else look.rule; paint.strokeWidth = look.dp(1) * if (v == 0.0) 1f else .6f; c.drawLine(left, y(v), right, y(v), paint); c.drawText(t(v), left - look.dp(6) - words.measureText(t(v)), y(v) + 4 * look.sp, words) }
        if (d.names.isEmpty()) { var until = -1f
            for (v in d.across.ticks) { paint.color = if (v == 0.0) look.soft else look.rule; paint.strokeWidth = look.dp(1) * if (v == 0.0) 1f else .6f; c.drawLine(x(v), top, x(v), bottom, paint); val name = d.across.label(v); val w = words.measureText(name); val at = (x(v) - w / 2).coerceIn(0f, width - w); if (at > until) { c.drawText(name, at, bottom + line, words); until = at + w + look.dp(6) } }
            c.drawText(d.across.words, right - words.measureText(d.across.words), bottom + line * 1.5f - 2, words); c.save(); c.clipRect(left, top, right, bottom)
            for (k in d.tracks) { path.rewind(); var pen = false; for ((px, py) in k.points) { if (py == null) pen = false else if (!pen) { path.moveTo(x(px), y(py)); pen = true } else path.lineTo(x(px), y(py)) }; paint.color = look.accent; paint.strokeWidth = look.dp(5) / 2f; paint.strokeJoin = Paint.Join.ROUND; c.drawPath(path, paint) }; c.restore()
            val taken = ArrayList<RectF>(); for (m in d.marks) { paint.style = Paint.Style.FILL; paint.color = look.paper; c.drawCircle(x(m.x), y(m.y), look.dp(6).toFloat(), paint); paint.color = look.accent; c.drawCircle(x(m.x), y(m.y), look.dp(4).toFloat(), paint); words.color = look.ink; val w = words.measureText(m.words)
                // Beside, above or below the point, wherever nothing is written yet. With no room the words below the figure say it.
                val spots = listOf(look.dp(8).toFloat() to -look.dp(8).toFloat(), -w - look.dp(8) to -look.dp(8).toFloat(), look.dp(8).toFloat() to line, -w - look.dp(8) to line).map { (dx, dy) -> RectF(x(m.x) + dx, y(m.y) + dy - line * .8f, x(m.x) + dx + w, y(m.y) + dy + line * .2f) }
                (if (m.words == "lowest") spots.drop(2) + spots.take(2) else spots).firstOrNull { s -> s.left >= left && s.right <= width && s.top >= 0 && s.bottom <= bottom && taken.none { RectF.intersects(it, s) } }?.let { s -> taken += s; c.drawText(m.words, s.left, s.bottom - line * .2f, words) } }
        } else { val slot = (right - left) / d.names.size; val room = slot * .76f; val one = room / d.tracks.size; val shades = listOf(look.accent, look.ink, look.soft, look.accent, look.ink)
            d.names.forEachIndexed { i, n -> val s = TextUtils.ellipsize(n, words, slot - look.dp(4), TextUtils.TruncateAt.END).toString(); c.drawText(s, left + slot * (i + .5f) - words.measureText(s) / 2, bottom + line, words) }; if (d.across.words.isNotBlank()) c.drawText(d.across.words, right - words.measureText(d.across.words), line * .85f, words)
            d.tracks.forEachIndexed { k, s -> for ((i, v) in s.points.withIndex()) { val x0 = left + slot * i + (slot - room) / 2 + one * k; val h = v.second; if (h == null) { words.color = look.soft; c.drawText("none", x0, bottom - look.dp(4), words); continue }
                val r = RectF(x0 + 1, y(h), x0 + one - 1, bottom); fill(c, r, shades[k], k); val say = Live.tick(Math.round(h * 10) / 10.0); words.color = look.ink; if (words.measureText(say) < one + look.dp(4)) c.drawText(say, r.centerX() - words.measureText(say) / 2, r.top - look.dp(3), words) } }
            d.tracks.forEachIndexed { k, s -> val at = height - legend + look.dp(8) + (k + .75f) * 18 * look.sp; fill(c, RectF(left, at - look.dp(10), left + look.dp(18), at), shades[k], k); words.color = look.ink; c.drawText(TextUtils.ellipsize(s.name, words, width - left - look.dp(28), TextUtils.TruncateAt.END).toString(), left + look.dp(26), at, words) }; words.color = look.soft } }
    /** The second kind of bar is an outline and the fourth a dashed one, so that no one has to tell two colours apart. */
    private fun fill(c: Canvas, r: RectF, shade: Int, k: Int) { paint.color = shade; paint.pathEffect = null; if (k == 0 || k == 2) { paint.style = Paint.Style.FILL; c.drawRect(r, paint) } else { paint.style = Paint.Style.STROKE; paint.strokeWidth = look.dp(2).toFloat(); if (k > 2) paint.pathEffect = dash; c.drawRect(RectF(r.left + look.dp(1), r.top + look.dp(1), r.right - look.dp(1), r.bottom), paint) }; paint.pathEffect = null }
}
