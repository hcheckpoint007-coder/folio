package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.answer.Act
import folio.compute.Algebra
import folio.compute.Exact
import folio.compute.Poly
import folio.compute.Refused
import folio.compute.Written

/**
 * Solve, Graph and Check my work, done on this device with exact fractions and no model. What the handwriting was read as stands beside it and can be
 * corrected or typed by hand; nothing is sent anywhere. An expression is simplified, never solved; an equation is solved; y = … is studied and drawn.
 */
internal fun MainActivity.workLocally(act: Act, lines: List<String>, into: Doc? = null, then: (String) -> Unit = {}) {
    val box = column()
    // The note as it is now: a result goes only into this one, and only while it still reads the same.
    var opened = into?.let { flush(); if (doc.id == it.id) doc else it }
    /** What would be kept: nothing while a line cannot be read. */
    var block: String? = null; var asRead = emptyList<String>()
    val read = field(if (act == Act.CHECK_WORK) "Each line of working on its own line" else "What you wrote, for example y = x² + 2x + 1", lines.joinToString("\n"), multi = true).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; contentDescription = "What Folio read. Correct it here"
    }
    box.mount(label(if (lines.any { it.isNotBlank() }) "Read as, correct it if needed" else "Type what you wrote; Folio has not read this handwriting", 13, colors.soft), FILL)
    box.mount(read, FILL)
    val out: TextView = label("", 15).apply { setTextIsSelectable(true); ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
    val graph = Graph(this).apply { told = { out.text = it; if (block != null) block = workedBlock(act, asRead, "With the dials moved: $it") } }
    val dials = column()
    box.mount(out, FILL); box.mount(graph, FILL, dp(240)); box.mount(dials, FILL)
    val keep = button("Keep in note") { val from = opened; val b = block; if (from != null && b != null) keepWorked(from, b)?.let { opened = it } }
    if (opened != null) box.mount(keep, FILL)
    fun show() {
        val text = read.text.toString(); val all = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var unread = false
        val worked = runCatching { work(act, all, graph, dials) { unread = true } }
        val said = worked.getOrElse { e -> graph.visibility = View.GONE; dials.removeAllViews(); (e as? Refused)?.why ?: "This could not be read. Write one line such as y = x² + 2x + 1." }
        // A lesson counts this as done only when there was a result, not when the line could not be read.
        if (worked.isSuccess) practiceSaw("work:${act.name}")
        asRead = all; block = if (worked.isSuccess && !unread) workedBlock(act, all, said) else null
        keep.visibility = if (block == null) View.GONE else View.VISIBLE
        out.text = said; then(said)
    }
    read.doAfterTextChanged { show() }
    show()
    dialog(act.label, box, null) {}
}

/** A result as it stands in a note: what was asked, the lines as they were read, and what came of them. */
internal fun workedBlock(act: Act, lines: List<String>, said: String) = "${act.label} · worked out on this tablet\n${lines.joinToString("\n")}\n$said"

/**
 * Puts [block] at the end of the typed text of the note, as one step for Undo. Gives the note as it then is, or null when nothing was added: the note is gone
 * or another one is open, it changed since [from], or the same block is in it already.
 */
private fun MainActivity.keepWorked(from: Doc, block: String): Doc? {
    flush()
    if (doc.id != from.id || store.get(from.id)?.deleted != false) { notice("That note is no longer here. Nothing was added."); return null }
    if ("\n$block\n" in "\n${doc.text}\n") { notice("This is in the note already."); return null }
    if (doc != from) { notice("The note changed since this was opened. Nothing was added. Open it again from the note."); return null }
    edit(doc.copy(text = (if (doc.text.isBlank()) "" else doc.text.trimEnd() + "\n\n") + block + "\n"))
    notice("Added to your note. Undo takes it out.")
    return doc
}

/** The words for [act] on these lines, and the curve and its dials where there is one. [unread] is told when one line of several could not be read. */
private fun MainActivity.work(act: Act, lines: List<String>, graph: Graph, dials: LinearLayout, unread: () -> Unit = {}): String {
    if (lines.isEmpty()) throw Refused("Type a line to work with.")
    graph.visibility = View.GONE; dials.removeAllViews()
    if (act == Act.CHECK_WORK) {
        if (lines.size < 2) throw Refused("Check my work compares each line with the one before. Write at least two lines.")
        val read = lines.map(Algebra::read)
        var unsure: String? = null
        for (i in 1 until read.size) when (val s = Algebra.step(read[i - 1], read[i])) {
            Algebra.Step.Follows -> {}
            is Algebra.Step.Wrong -> return "Line ${i + 1} does not follow from line $i. ${s.why}"
            is Algebra.Step.Unsure -> if (unsure == null) unsure = "Folio cannot tell whether line ${i + 1} follows from line $i. ${s.why}"
        }
        return unsure ?: "Each line follows from the one before."
    }
    // Several lines, each its own: every one is worked and named, and only the first is drawn.
    if (lines.size > 1) {
        val each = lines.mapIndexed { n, l -> "Line ${n + 1}, $l: " + runCatching { work(act, listOf(l), graph, dials) }.getOrElse { e -> unread(); (e as? Refused)?.why ?: "not read." } }
        // What is drawn, and its dials, belong to the first line.
        runCatching { work(act, listOf(lines.first()), graph, dials) }
        return each.joinToString("\n\n")
    }
    return when (val w = Algebra.read(lines.first())) {
        is Written.Expression -> {
            val f = Algebra.factor(w.p)
            "An expression, so it is simplified rather than solved: ${w.p.written()}" + (f?.let { " = $it" } ?: "") + ". Set it equal to something to solve it."
        }
        is Written.Equation -> when (val s = Algebra.solve(w.left, w.right)) {
            is Algebra.Solution.Values -> {
                val n = w.unknown; val x = s.x; val check = x.joinToString("; ") { v -> val (l, r) = Algebra.substitute(w, v); "$n = $v gives $l = $r" }
                "$n = ${x.joinToString(" or $n = ")}${if (s.double) " (a double root)" else ""}. Check by substitution: $check."
            }
            Algebra.Solution.Every -> "Every ${w.unknown} makes the two sides equal."
            Algebra.Solution.None -> "No real ${w.unknown} makes the two sides equal."
            is Algebra.Solution.Irrational -> "The roots are not fractions: the square root of ${s.discriminant} is needed. Folio does not round them here."
        }
        is Written.Inequality -> "It holds for ${Algebra.describe(Algebra.solve(w), w.unknown)}. Checked on this tablet at every boundary and between them."
        is Written.Curve -> {
            if (w.p.degree > 2) throw Refused("Only curves up to x² are drawn here.")
            fun about(p: Poly): String { val st = Algebra.study(p); val roots = st.roots
                val r = when (roots) { is Algebra.Solution.Values -> if (roots.double) "It touches the x-axis once, at x = ${roots.x[0]} (a double root, where ${w.name} = 0)." else "It crosses the x-axis at x = ${roots.x.joinToString(" and x = ")}."
                    Algebra.Solution.None -> "It never meets the x-axis."; Algebra.Solution.Every -> "It lies along the x-axis."; is Algebra.Solution.Irrational -> "It crosses the x-axis where the roots are not fractions." }
                return "${w.name} = ${p.written()}" + (st.factored?.let { " = $it" } ?: "") + ". " + r + (st.vertex?.let { (x, y) -> " Its turning point is ($x, $y); it opens ${st.opens}." } ?: "") }
            graph.visibility = View.VISIBLE; graph.p = w.p
            if (act == Act.GRAPH) { val k = w.p.c.toMutableList().also { while (it.size < 3) it.add(Exact.ZERO) }
                for ((i, name) in listOf(2 to "x²", 1 to "x", 0 to "number").map { it }) {
                    val v = k[i].decimal(java.math.MathContext.DECIMAL64).toDouble()
                    val bar = SeekBar(this).apply { max = 200; progress = ((v + 10) * 10).toInt().coerceIn(0, 200); contentDescription = "Number before $name" }
                    val tag = label("$name: ${k[i]}", 13, colors.soft)
                    bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (!user) return; practiceSaw("dial"); k[i] = Exact.of(java.math.BigDecimal(p - 100).movePointLeft(1)); val q = Poly(k); graph.p = q; tag.text = "$name: ${k[i]}"; graph.told(about(q)) }
                        override fun onStartTrackingTouch(s: SeekBar) {}
                        override fun onStopTrackingTouch(s: SeekBar) {}
                    })
                    dials.mount(tag, FILL); dials.mount(bar, FILL)
                }
            }
            about(w.p)
        }
    }
}

/** y against x around what matters: the roots and the turning point. Axes, the curve, and a dot where it meets the x-axis. */
internal class Graph(private val app: MainActivity) : View(app) {
    /** Where what the dials changed is said in words. */
    var told: (String) -> Unit = {}
    var p: Poly = Poly.ZERO
        set(v) { field = v; contentDescription = "Graph of y = ${v.written()}"; invalidate() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val w = width.toFloat(); val h = height.toFloat(); if (w < 10 || h < 10) return
        fun f(x: Double) = p.c.foldRight(0.0) { k, acc -> acc * x + k.decimal(java.math.MathContext.DECIMAL64).toDouble() }
        val st = runCatching { Algebra.study(p) }.getOrNull()
        val mid = st?.vertex?.first?.decimal(java.math.MathContext.DECIMAL64)?.toDouble() ?: 0.0
        val x0 = mid - 5; val x1 = mid + 5
        val ys = (0..100).map { f(x0 + (x1 - x0) * it / 100) }; val vy = st?.vertex?.second?.decimal(java.math.MathContext.DECIMAL64)?.toDouble()
        // The x-axis and the turning point are always in view; a curve that runs far beyond them is cut at the edge rather than squeezing them flat.
        val key = listOfNotNull(0.0, vy); var lo = minOf(ys.min(), key.min()) - 1; var hi = maxOf(ys.max(), key.max()) + 1
        if (hi - lo > 40) { lo = key.min() - 10; hi = key.max() + 10 }
        fun sx(x: Double) = ((x - x0) / (x1 - x0) * w).toFloat()
        fun sy(y: Double) = (h - (y - lo) / (hi - lo) * h).toFloat()
        line.color = app.colors.rule; line.strokeWidth = d; c.drawLine(0f, sy(0.0), w, sy(0.0), line); if (x0 < 0 && x1 > 0) c.drawLine(sx(0.0), 0f, sx(0.0), h, line)
        path.rewind(); for (i in 0..200) { val x = x0 + (x1 - x0) * i / 200; val y = sy(f(x)).coerceIn(-h, 2 * h); if (i == 0) path.moveTo(sx(x), y) else path.lineTo(sx(x), y) }
        line.color = app.colors.accent; line.strokeWidth = 2.5f * d; c.drawPath(path, line)
        line.style = Paint.Style.FILL; (st?.roots as? Algebra.Solution.Values)?.x?.forEach { r -> c.drawCircle(sx(r.decimal(java.math.MathContext.DECIMAL64).toDouble()), sy(0.0), 4 * d, line) }; line.style = Paint.Style.STROKE
    }
}
