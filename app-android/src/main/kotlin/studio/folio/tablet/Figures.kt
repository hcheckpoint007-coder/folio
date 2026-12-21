package studio.folio.tablet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.view.View
import folio.answer.Block
import folio.answer.Layers
import folio.answer.Reader
import folio.answer.Tex
import kotlin.math.abs
import kotlin.math.max

/* Formulas, charts and diagrams of an answer, drawn by Folio itself. Nothing is loaded and nothing a model wrote is run. */

/** A formula laid out with the tablet's serif. [up] and [down] are its reach above and below the line it stands on. */
internal class MathBox(tree: Tex, size: Float, private val shade: Int, private val least: Float) {
    private class Box(val w: Float, val up: Float, val down: Float, val draw: (Canvas, Float, Float) -> Unit)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = shade }
    private val serif = Typeface.SERIF; private val slant = Typeface.create(Typeface.SERIF, Typeface.ITALIC); private val heavy = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    // Before the layout, which needs it.
    // The distances TeX uses: five, four and three eighteenths of an em, and none in an exponent.
    private val relations = "=<>≤≥≠≈→←⇒⇔∈∉⊂⊆∝≡∼≃⟶↦≪≫∣⊥∥≜"; private val operators = "×÷±∓∪∩+−∧∨⊕⊗⊙·∖∗∘"
    private var tight = false
    private val box = lay(tree, size)
    val width get() = box.w; val up get() = box.up; val down get() = box.down
    fun draw(c: Canvas, x: Float, base: Float) = box.draw(c, x, base)

    private fun face(f: Tex.Face) = when (f) { Tex.Face.ITALIC -> slant; Tex.Face.BOLD -> heavy; else -> serif }
    private fun text(t: String, f: Typeface, size: Float, rise: Float = 0f): Box { paint.typeface = f; paint.textSize = size; val w = paint.measureText(t); val m = paint.fontMetrics
        return Box(w + if (f === slant) size * .04f else 0f, -m.ascent * .86f + rise, m.descent * .8f - rise) { c, x, b -> paint.typeface = f; paint.textSize = size; paint.style = Paint.Style.FILL; c.drawText(t, x, b - rise, paint) } }
    private fun small(size: Float) = max(size * .72f, least)
    private fun script(t: Tex, size: Float): Box { val was = tight; tight = true; return try { lay(t, small(size)) } finally { tight = was } }
    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, w: Float) { paint.style = Paint.Style.STROKE; paint.strokeWidth = w; c.drawLine(x1, y1, x2, y2, paint); paint.style = Paint.Style.FILL }

    private fun row(parts: List<Box>): Box = Box(parts.sumOf { it.w.toDouble() }.toFloat(), parts.maxOfOrNull { it.up } ?: 0f, parts.maxOfOrNull { it.down } ?: 0f) { c, x, b -> var at = x; for (p in parts) { p.draw(c, at, b); at += p.w } }
    private fun gap(w: Float) = Box(w, 0f, 0f) { _, _, _ -> }
    private fun lay(t: Tex, size: Float): Box = when (t) {
        is Tex.Word -> if (t.text in setOf("∑", "∏", "⋃", "⋂")) text(t.text, serif, size * 1.5f, -size * .12f) else if (t.text.length == 1 && t.text in "∫∬∮") text(t.text, serif, size * 1.55f, -size * .15f) else text(t.text, face(t.face), size)
        is Tex.Space -> gap(t.ems * size)
        is Tex.Row -> row(t.of.flatMapIndexed { i, x ->
            val apart = if (x !is Tex.Word || x.face != Tex.Face.SIGN || x.text.length != 1) 0f else if (x.text in relations) 5 / 18f else if (x.text in operators) 4 / 18f else 0f; val before = t.of.take(i).lastOrNull { it !is Tex.Space }
            val alone = before == null || before is Tex.Word && before.face == Tex.Face.SIGN && before.text !in ")]}!|"
            val b = lay(x, size)
            if (apart > 0 && !(alone && (x as Tex.Word).text in "−+±")) { if (tight) listOf(b) else listOf(gap(size * apart), b, gap(size * apart)) } else if (x is Tex.Word && x.text.length > 1 && x.face == Tex.Face.UPRIGHT && x.text.all(Char::isLetter) && t.of.getOrNull(i + 1) is Tex.Word) listOf(b, gap(size * .14f)) else if (x is Tex.Word && x.text in ",;" && x.text.isNotEmpty() && !tight) listOf(b, gap(size * 3 / 18f)) else listOf(b) })
        is Tex.Over -> { val s = max(size * .9f, least); val a = lay(t.top, s); val u = lay(t.under, s); val w = maxOf(a.w, u.w) + size * .3f; val axis = size * .28f; val thick = max(1f, size * .055f); val g = size * .16f
            Box(w, axis + g + a.down + a.up, u.up + u.down + g - axis) { c, x, b -> line(c, x + size * .06f, b - axis, x + w - size * .06f, b - axis, thick); a.draw(c, x + (w - a.w) / 2, b - axis - g - a.down); u.draw(c, x + (w - u.w) / 2, b - axis + g + u.up) } }
        is Tex.Root -> { val o = lay(t.of, size); val n = t.index?.let { lay(it, small(size)) }; val thick = max(1f, size * .055f); val hook = size * .5f; val g = size * .12f; val lead = maxOf(0f, (n?.w ?: 0f) - hook * .4f); val top = o.up + g
            Box(lead + hook + o.w + size * .1f, top + thick + size * .06f, o.down + size * .04f) { c, x, b -> val x0 = x + lead
                paint.style = Paint.Style.STROKE; paint.strokeWidth = thick; paint.strokeJoin = Paint.Join.ROUND
                c.drawPath(Path().apply { moveTo(x0 + size * .04f, b - o.up * .38f); lineTo(x0 + hook * .34f, b - o.up * .5f); lineTo(x0 + hook * .62f, b + o.down); lineTo(x0 + hook * .92f, b - top); lineTo(x0 + hook + o.w + size * .08f, b - top) }, paint); paint.style = Paint.Style.FILL
                n?.draw(c, x, b - o.up * .62f); o.draw(c, x0 + hook, b) } }
        is Tex.Script -> { val o = lay(t.base, size); val s = small(size); val u = t.up?.let { script(it, size) }; val d = t.down?.let { script(it, size) }
            if (!t.beside) { val w = maxOf(o.w, u?.w ?: 0f, d?.w ?: 0f); val g = size * .1f
                Box(w + size * .14f, o.up + (u?.let { it.up + it.down + g } ?: 0f), o.down + (d?.let { it.up + it.down + g } ?: 0f)) { c, x, b -> o.draw(c, x + (w - o.w) / 2, b); u?.draw(c, x + (w - u.w) / 2, b - o.up - g - u.down); d?.draw(c, x + (w - d.w) / 2, b + o.down + g + d.up) } }
            else { val rise = max(o.up - s * .5f, size * .38f); val drop = max(o.down * .7f, size * .1f) + s * .18f; val w = maxOf(u?.w ?: 0f, d?.w ?: 0f)
                Box(o.w + w + size * .05f, maxOf(o.up, u?.let { it.up + rise } ?: 0f), maxOf(o.down, d?.let { it.down + drop + s * .12f } ?: 0f)) { c, x, b -> o.draw(c, x, b); u?.draw(c, x + o.w + size * .03f, b - rise); d?.draw(c, x + o.w + size * .01f, b + drop + s * .12f) } } }
        is Tex.Fence -> { val o = lay(t.of, size); val a = fence(t.open, o.up, o.down, size, true); val z = fence(t.close, o.up, o.down, size, false); row(listOf(a, o, z)) }
        is Tex.Grid -> { val cells = t.rows.map { r -> r.map { lay(it, size) } }; val cols = cells.maxOfOrNull { it.size } ?: 0; val ws = FloatArray(cols) { k -> cells.maxOf { it.getOrNull(k)?.w ?: 0f } }; val between = if (t.aligned) size * .12f else size * .9f; val lead = size * .42f
            val ups = cells.map { r -> r.maxOfOrNull { it.up } ?: size * .7f }; val downs = cells.map { r -> r.maxOfOrNull { it.down } ?: size * .2f }; val tall = ups.sum() + downs.sum() + lead * maxOf(0, cells.size - 1); val w = ws.sum() + between * maxOf(0, cols - 1)
            val o = Box(w, tall / 2 + size * .28f, tall / 2 - size * .28f) { c, x, b -> var y = b - size * .28f - tall / 2
                cells.forEachIndexed { i, r -> y += ups[i]; var at = x; r.forEachIndexed { k, cell -> cell.draw(c, when { !t.aligned -> at + (ws[k] - cell.w) / 2; k % 2 == 0 -> at + ws[k] - cell.w; else -> at }, y); at += ws[k] + between }; y += downs[i] + lead } }
            if (t.open.isEmpty() && t.close.isEmpty()) o else row(listOf(fence(t.open, o.up, o.down, size, true), o, fence(t.close, o.up, o.down, size, false))) }
        is Tex.Mark -> { val o = lay(t.of, size); Box(o.w, o.up + size * .16f, o.down) { c, x, b -> o.draw(c, x, b); val y = b - o.up + size * .02f; val thick = max(1f, size * .05f); val m = x + o.w / 2
            when (t.sign) { "‾" -> line(c, x + size * .04f, y, x + o.w - size * .04f, y, thick); "→" -> { line(c, x, y, x + o.w, y, thick); line(c, x + o.w, y, x + o.w - size * .14f, y - size * .09f, thick); line(c, x + o.w, y, x + o.w - size * .14f, y + size * .09f, thick) }
                "^" -> { line(c, m - size * .14f, y + size * .04f, m, y - size * .08f, thick); line(c, m, y - size * .08f, m + size * .14f, y + size * .04f, thick) }
                "~" -> { paint.style = Paint.Style.STROKE; paint.strokeWidth = thick; c.drawPath(Path().apply { moveTo(m - size * .16f, y + size * .02f); cubicTo(m - size * .06f, y - size * .12f, m + size * .06f, y + size * .12f, m + size * .16f, y - size * .02f) }, paint); paint.style = Paint.Style.FILL }
                else -> { c.drawCircle(if (t.sign == "¨") m - size * .08f else m, y, thick, paint); if (t.sign == "¨") c.drawCircle(m + size * .08f, y, thick, paint) } } } }
    }
    private fun fence(sign: String, up: Float, down: Float, size: Float, left: Boolean): Box {
        if (sign.isEmpty()) return gap(size * .04f)
        if (up + down < size * 1.35f || sign !in setOf("(", ")", "[", "]", "{", "}", "|", "‖", "⌊", "⌋", "⌈", "⌉", "⟨", "⟩")) return text(sign, serif, size)
        val w = size * .36f; val thick = max(1f, size * .06f); val t0 = up + size * .06f; val b0 = down + size * .06f
        return Box(w, t0, b0) { c, x, b -> paint.style = Paint.Style.STROKE; paint.strokeWidth = thick; val top = b - t0; val end = b + b0; val mid = (top + end) / 2; fun X(v: Float) = if (left) x + w * v else x + w * (1 - v)
            val p = Path(); when (sign) {
                "(", ")" -> { p.moveTo(X(.86f), top); p.cubicTo(X(.1f), top + (end - top) * .28f, X(.1f), end - (end - top) * .28f, X(.86f), end) }
                "[", "]" -> { p.moveTo(X(.84f), top); p.lineTo(X(.3f), top); p.lineTo(X(.3f), end); p.lineTo(X(.84f), end) }
                "⌊", "⌋" -> { p.moveTo(X(.3f), top); p.lineTo(X(.3f), end); p.lineTo(X(.84f), end) }; "⌈", "⌉" -> { p.moveTo(X(.84f), top); p.lineTo(X(.3f), top); p.lineTo(X(.3f), end) }
                "{", "}" -> { p.moveTo(X(.9f), top); p.cubicTo(X(.3f), top, X(.75f), mid, X(.12f), mid); p.cubicTo(X(.75f), mid, X(.3f), end, X(.9f), end) }
                "⟨", "⟩" -> { p.moveTo(X(.8f), top); p.lineTo(X(.25f), mid); p.lineTo(X(.8f), end) }
                "‖" -> { p.moveTo(X(.35f), top); p.lineTo(X(.35f), end); p.moveTo(X(.65f), top); p.lineTo(X(.65f), end) }
                else -> { p.moveTo(X(.5f), top); p.lineTo(X(.5f), end) } }
            c.drawPath(p, paint); paint.style = Paint.Style.FILL }
    }
}

/** A formula inside a line of text. */
internal class MathSpan(source: String, private val size: Float, shade: Int, least: Float) : ReplacementSpan() {
    private val box = MathBox(Tex.read(source), size, shade, least)
    override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int { if (fm != null) { p.getFontMetricsInt(fm); fm.ascent = minOf(fm.ascent, -(box.up + size * .06f).toInt()); fm.top = minOf(fm.top, fm.ascent); fm.descent = maxOf(fm.descent, (box.down + size * .06f).toInt()); fm.bottom = maxOf(fm.bottom, fm.descent) }; return kotlin.math.ceil(box.width + size * .06f).toInt() }
    override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) = box.draw(c, x + size * .03f, y.toFloat())
}

@SuppressLint("ViewConstructor")
internal class MathView(context: Context, source: String, size: Float, shade: Int, least: Float) : View(context) {
    private val box = MathBox(Tex.read(source), size, shade, least); private val edge = size * .2f
    init { contentDescription = "Formula: " + Tex.plain(source); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(maxOf(resolveSize(0, w).takeIf { MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED } ?: 0, kotlin.math.ceil(box.width + 2 * edge).toInt()), kotlin.math.ceil(box.up + box.down + 2 * edge).toInt())
    override fun onDraw(c: Canvas) = box.draw(c, edge, edge + box.up)
}

/** Colours and distances a figure needs, so that it can be drawn without knowing the app. */
internal class Look(val ink: Int, val soft: Int, val rule: Int, val accent: Int, val paper: Int, val dp: (Int) -> Int, val sp: Float)

/** A bar or line chart of the numbers in a section. Each series is told apart by its name and its dashes, not by colour alone. */
@SuppressLint("ViewConstructor")
internal class ChartView(context: Context, private val b: Block, private val look: Look) : View(context) {
    private val names = b.rows[0].drop(1); private val series = b.rows.drop(1).map { r -> r[0] to r.drop(1).map { Reader.figure(it) ?: 0.0 } }
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * look.sp; color = look.soft }; private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shades = listOf(look.accent, look.ink, look.soft, look.accent, look.ink, look.soft)
    private val dashes = listOf(null, null, null, floatArrayOf(6f, 4f), floatArrayOf(6f, 4f), floatArrayOf(2f, 4f)).map { d -> d?.let { DashPathEffect(it.map { v -> v * look.dp(1) }.toFloatArray(), 0f) } }
    private val low: Double; private val high: Double; private val step: Double
    init {
        val all = series.flatMap { it.second }; var a = minOf(0.0, all.min()); var z = maxOf(0.0, all.max()); if (a == z) z = a + 1
        // A line may start above nothing only when everything lies far from it. Bars always stand on nothing, or their lengths would mislead.
        if (b.level == 1 && a == 0.0 && all.min() > z * .6) a = all.min() - (z - all.min()) * .25
        val raw = (z - a) / 4; val ten = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(raw))); step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * ten }.first { it >= raw }
        low = kotlin.math.floor(a / step + 1e-9) * step; high = kotlin.math.ceil(z / step - 1e-9) * step
        contentDescription = (if (b.level == 1) "Line chart" else "Bar chart") + (if (b.text.isBlank()) "" else ", ${b.text}") + ". " + series.joinToString(". ") { (n, v) -> "$n: " + v.mapIndexed { i, x -> "${names[i]} ${show(x)}" }.joinToString(", ") }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private fun show(v: Double) = java.math.BigDecimal(v).setScale(if (abs(v) >= 100 || v == Math.rint(v)) 0 else if (step >= .1) 1 else 3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('-', '−')
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(resolveSize(look.dp(300), w), look.dp(190) + (series.size * 18 * look.sp).toInt() + look.dp(10))
    override fun onDraw(c: Canvas) {
        val line = 16 * look.sp; val unit = b.items.getOrNull(1)?.text.orEmpty(); val top = if (unit.isBlank()) line * .7f else line * 1.5f; val legend = series.size * 18 * look.sp + look.dp(10)
        words.color = look.soft; if (unit.isNotBlank()) c.drawText(unit, 0f, line * .8f, words)
        val marks = generateSequence(low) { it + step }.takeWhile { it <= high + step * .01 }.toList(); val left = marks.maxOf { words.measureText(show(it)) } + look.dp(8); val right = width - look.dp(8).toFloat(); val bottom = height - legend - line * 1.5f
        fun y(v: Double) = bottom - ((v - low) / (high - low) * (bottom - top)).toFloat()
        for (m in marks) { paint.color = if (m == 0.0) look.soft else look.rule; paint.strokeWidth = 1f; paint.pathEffect = null; paint.style = Paint.Style.STROKE; c.drawLine(left, y(m), right, y(m), paint); c.drawText(show(m), left - look.dp(6) - words.measureText(show(m)), y(m) + words.textSize * .35f, words) }
        val slot = (right - left) / names.size; val every = maxOf(1, kotlin.math.ceil((names.maxOf { words.measureText(it) } + look.dp(6)) / slot).toInt())
        names.forEachIndexed { i, n -> if (i % every == 0) { val w = words.measureText(n); c.drawText(n, (left + slot * (i + .5f) - w / 2).coerceIn(0f, maxOf(0f, width - w)), bottom + line, words) } }
        series.forEachIndexed { k, (_, v) ->
            paint.color = shades[k]
            if (b.level == 1) { paint.style = Paint.Style.STROKE; paint.strokeWidth = look.dp(2).toFloat(); paint.pathEffect = dashes[k]; val p = Path(); v.forEachIndexed { i, x -> val px = left + slot * (i + .5f); if (i == 0) p.moveTo(px, y(x)) else p.lineTo(px, y(x)) }; c.drawPath(p, paint); paint.pathEffect = null
                v.forEachIndexed { i, x -> dot(c, k, left + slot * (i + .5f), y(x)) } }
            else { val room = slot * .72f; val one = room / series.size; v.forEachIndexed { i, x -> val x0 = left + slot * i + (slot - room) / 2 + one * k; val r = RectF(x0 + 1, minOf(y(x), y(0.0)), x0 + one - 1, maxOf(y(x), y(0.0))); paint.style = if (k < 3) Paint.Style.FILL else Paint.Style.STROKE; paint.strokeWidth = look.dp(1).toFloat(); c.drawRect(r, paint)
                if (names.size * series.size <= 12) { val t = show(x); c.drawText(t, x0 + one / 2 - words.measureText(t) / 2, y(x) - look.dp(3), words) } } }
        }
        series.forEachIndexed { k, (n, _) -> val at = height - legend + look.dp(10) + (k + .75f) * 18 * look.sp; paint.color = shades[k]; if (b.level == 1) { paint.style = Paint.Style.STROKE; paint.strokeWidth = look.dp(2).toFloat(); paint.pathEffect = dashes[k]; c.drawLine(left, at - look.dp(4), left + look.dp(22), at - look.dp(4), paint); paint.pathEffect = null; dot(c, k, left + look.dp(11), at - look.dp(4)) } else { paint.style = if (k < 3) Paint.Style.FILL else Paint.Style.STROKE; c.drawRect(left + look.dp(6), at - look.dp(9), left + look.dp(17), at + look.dp(1), paint) }
            words.color = look.ink; c.drawText(android.text.TextUtils.ellipsize(n, words, width - left - look.dp(30), android.text.TextUtils.TruncateAt.END).toString(), left + look.dp(28), at, words); words.color = look.soft }
    }
    private fun dot(c: Canvas, k: Int, x: Float, y: Float) { val r = look.dp(4).toFloat(); paint.style = Paint.Style.FILL; when (k % 3) { 0 -> c.drawCircle(x, y, r, paint); 1 -> c.drawRect(x - r * .85f, y - r * .85f, x + r * .85f, y + r * .85f, paint); else -> c.drawPath(Path().apply { moveTo(x, y - r * 1.15f); lineTo(x + r * 1.1f, y + r * .85f); lineTo(x - r * 1.1f, y + r * .85f); close() }, paint) } }
}

/** Boxes and arrows from top to bottom. It can always be read as a list instead. */
@SuppressLint("ViewConstructor")
internal class DiagramView(context: Context, b: Block, private val look: Look) : View(context) {
    private val plan = Layers(b); private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * look.sp; color = look.ink }; private val small = TextPaint(words).apply { textSize = 12 * look.sp; color = look.soft }; private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var boxes = emptyArray<RectF>(); private var lines = emptyArray<StaticLayout>()
    init { contentDescription = "Diagram. " + plan.arrows.joinToString(". ") { (a, c, w) -> "${plan.names[a]} leads to ${plan.names[c]}" + if (w.isBlank()) "" else ", $w" }; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    private fun set(t: String, w: Int, p: TextPaint) = StaticLayout.Builder.obtain(t, 0, t.length, p, maxOf(1, w)).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(4).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
    override fun onMeasure(w: Int, h: Int) {
        val most = plan.rows.maxOfOrNull { it.size } ?: 1; val gap = look.dp(12); val least = look.dp(96); val wide = maxOf(if (MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED) 0 else MeasureSpec.getSize(w), most * least + (most - 1) * gap); val pad = look.dp(10)
        boxes = Array(plan.names.size) { RectF() }; val set = arrayOfNulls<StaticLayout>(plan.names.size); var y = look.dp(4).toFloat()
        for (r in plan.rows) { val each = minOf((wide - gap * (r.size - 1)) / r.size, look.dp(190)); val all = each * r.size + gap * (r.size - 1); var x = (wide - all) / 2f; for (i in r) set[i] = set(plan.names[i], each - 2 * pad, words); val tall = r.maxOf { set[it]!!.height } + 2f * pad
            for (i in r) { boxes[i].set(x, y, x + each, y + tall); x += each + gap }; y += tall + look.dp(if (plan.arrows.any { it.third.isNotBlank() }) 46 else 32) }
        lines = Array(set.size) { set[it]!! }; setMeasuredDimension(wide, (y - look.dp(if (plan.arrows.any { it.third.isNotBlank() }) 46 else 32) + look.dp(6)).toInt())
    }
    override fun onDraw(c: Canvas) {
        for ((a, z, w) in plan.arrows) { val from = boxes[a]; val to = boxes[z]; val down = to.top >= from.bottom; paint.color = look.soft; paint.style = Paint.Style.STROKE; paint.strokeWidth = look.dp(1) * 1.3f
            val x1: Float; val y1: Float; val x2: Float; val y2: Float; val p = Path()
            if (down) { x1 = from.centerX(); y1 = from.bottom; x2 = to.centerX(); y2 = to.top - look.dp(2); p.moveTo(x1, y1); p.cubicTo(x1, (y1 + y2) / 2, x2, (y1 + y2) / 2, x2, y2) }
            else { val side = if (to.left > from.right) 1 else -1; x1 = if (side > 0) from.right else from.left; y1 = from.centerY(); x2 = if (from.top == to.top) (if (side > 0) to.left else to.right) else (if (side > 0) to.right else to.left); y2 = to.centerY(); val out = if (from.top == to.top) (x1 + x2) / 2 else (if (side > 0) width - 2f else 2f); p.moveTo(x1, y1); p.cubicTo(out, y1, out, y2, x2, y2) }
            c.drawPath(p, paint); paint.style = Paint.Style.FILL; val s = look.dp(4).toFloat(); val head = Path(); if (down) { head.moveTo(x2, y2 + look.dp(2)); head.lineTo(x2 - s, y2 - s * 1.4f); head.lineTo(x2 + s, y2 - s * 1.4f) } else { val d = if (from.top == to.top && x2 > x1) -1 else 1; head.moveTo(x2, y2); head.lineTo(x2 + d * s * 1.4f, y2 - s); head.lineTo(x2 + d * s * 1.4f, y2 + s) }; head.close(); c.drawPath(head, paint)
            if (w.isNotBlank()) { val room = look.dp(150); val t = android.text.TextUtils.ellipsize(w, small, room.toFloat(), android.text.TextUtils.TruncateAt.END).toString(); val wide = small.measureText(t); val mx = ((x1 + x2) / 2 - wide / 2).coerceIn(0f, maxOf(0f, width - wide)); val my = if (down) (y1 + y2) / 2 else minOf(from.top, to.top) - look.dp(4); paint.color = look.paper; c.drawRect(mx - look.dp(3), my - small.textSize, mx + wide + look.dp(3), my + look.dp(4), paint); c.drawText(t, mx, my, small) } }
        boxes.forEachIndexed { i, r -> paint.color = look.paper; paint.style = Paint.Style.FILL; val k = look.dp(8).toFloat(); c.drawRoundRect(r, k, k, paint); paint.color = look.soft; paint.style = Paint.Style.STROKE; paint.strokeWidth = look.dp(1).toFloat(); c.drawRoundRect(r, k, k, paint)
            c.save(); c.translate(r.left + look.dp(10), r.centerY() - lines[i].height / 2f); lines[i].draw(c); c.restore() }
    }
}
