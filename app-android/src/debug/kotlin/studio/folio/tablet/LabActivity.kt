package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import folio.Doc
import folio.Hand
import folio.answer.Answer
import folio.answer.Source
import folio.motion.Role
import folio.motion.Springs

/**
 * The component laboratory: Folio's own controls on Folio's own page, with an invented note, to look at closely. Time runs at a tenth, a quarter, half
 * or full speed, or one frame at a time, and a movement can be turned round where one wants. It shows the real things, not copies of them. It is part
 * of debug builds only and has a library of its own: it cannot open anyone's notes, and nothing in it asks a model.
 */
internal class LabActivity : MainActivity() {
    override val startsFresh get() = false
    override val profileName get() = "lab"
    class Piece(val group: String, val name: String, val make: LabActivity.() -> View)
    private lateinit var strip: LinearLayout; private lateinit var shelfOfPieces: FrameLayout; private lateinit var told: TextView
    var long = false; private var turnAt = 0f; private var group = GROUPS.first()
    private val look = object : Motion.Mover { override fun step(seconds: Double) = false }
    private val words get() = if (long) "Wiederholungsabstände, ein besonders langes Wort, und noch einiges mehr, damit man sieht, was geschieht" else "Spacing helps"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Over whatever screen is drawn below, so that it stays when that one is drawn again.
        (window.decorView as FrameLayout).post { if (!isDestroyed) bench() }
    }
    override fun onDestroy() { Motion.speed = 1.0; Motion.byHand = false; super.onDestroy() }

    private fun surfaces(to: String?) { prefs.edit().apply { if (to == null) remove("glass") else putString("glass", to) }.apply(); header?.seen(); for (v in listOfNotNull(header?.library, header?.ask, header?.more, header?.ways, header?.steps, shelf, loupe)) v.invalidate() }
    internal var loupe: Loupe? = null
    private fun loupe() { val old = loupe; if (old != null) { (old.parent as? FrameLayout)?.removeView(old); loupe = null } else loupe = Loupe(this).also { panel.addView(it, FrameLayout.LayoutParams(dp(160), dp(160))) } }
    /** The optical circle of 160 over real marks. It goes with the finger and is thrown on by a fortieth of a second of its speed, never closer than 82 to an edge. */
    @android.annotation.SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    internal class Loupe(private val app: LabActivity) : Glass(app, folio.design.Glass.Surface.INSPECTION), Motion.Mover {
        val at = Springs(2, Role.FLOATING); private var dx = 0f; private var dy = 0f; private var pace: android.view.VelocityTracker? = null
        init { contentDescription = "Inspection lens"; at.jump(app.panel.width / 2.0, app.panel.height / 2.0); place() }
        private fun place() { translationX = at.at[0].toFloat() - app.dp(80); translationY = at.at[1].toFloat() - app.dp(80); invalidate() }
        override fun step(seconds: Double): Boolean { at.step(seconds); val more = !at.settled(.2); if (!more) at.finish(); place(); return more }
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) { pace?.recycle(); pace = android.view.VelocityTracker.obtain(); Motion.stop(this); dx = at.at[0].toFloat() - event.rawX; dy = at.at[1].toFloat() - event.rawY }
            val e = android.view.MotionEvent.obtain(event); e.offsetLocation(event.rawX - event.x, event.rawY - event.y); pace?.addMovement(e); e.recycle()
            when (event.actionMasked) { android.view.MotionEvent.ACTION_MOVE -> { at.jump((event.rawX + dx).toDouble(), (event.rawY + dy).toDouble()); place() }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { pace?.computeCurrentVelocity(1000); val vx = pace?.xVelocity ?: 0f; val vy = pace?.yVelocity ?: 0f; pace?.recycle(); pace = null; val rim = app.dp(82).toDouble()
                    at.aim((at.at[0] + vx * .025).coerceIn(rim, app.panel.width - rim), (at.at[1] + vy * .025).coerceIn(rim, app.panel.height - rim)); at.push(vx.toDouble(), vy.toDouble()); if (Motion.still) { at.finish(); place() } else Motion.run(this) } }
            return true }
    }
    private fun bench() {
        val root = window.decorView as FrameLayout; shelfOfPieces = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(colors.surface); isClickable = true; elevation = dp(30).toFloat() }
        root.addView(shelfOfPieces, FrameLayout.LayoutParams(FILL, FILL))
        strip = column().apply { setBackgroundColor(colors.desk); elevation = dp(31).toFloat(); setPadding(dp(8), dp(4), dp(8), dp(4)); contentDescription = "Laboratory" }
        fun line(vararg v: View) = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row().apply { v.forEach { mount(it) } }) }
        fun key(name: String, go: () -> Unit) = button(name, action = go).apply { textSize = 13f; setPadding(dp(8), 0, dp(8), 0); tag = "lab.$name" }
        val speed = Words(this, 13, "Speed"); fun speeds() { speed.set(listOf(.1, .25, .5, 1.0).map { s -> Triple("${s}x", !Motion.byHand && Motion.speed == s) { pace(s); speeds() } } + Triple("By hand", Motion.byHand) { Motion.byHand = true; speeds() }) }; speeds()
        val turns = Words(this, 13, "Turn round at"); fun turning() { turns.set(listOf(0f to "Never", .25f to "25 %", .5f to "50 %", .75f to "75 %").map { (at, n) -> Triple(n, turnAt == at) { turnAt = at; turning() } }) }; turning()
        told = label("", 12, colors.soft).apply { typeface = android.graphics.Typeface.MONOSPACE; maxLines = 1 }
        strip.addView(line(label("Time  ", 13, colors.soft), speed, key("One frame") { Motion.advance(1 / 60.0); tell() }, label("   Turn round  ", 13, colors.soft), turns))
        strip.addView(line(label("Tray  ", 13, colors.soft), key("Shelf") { dock("bottom") }, key("Rail left") { dock("left") }, key("Rail right") { dock("right") }, key("Small") { run({ minimize(true) }, { minimize(false) }, ::tray) }, label("   Sheet  ", 13, colors.soft),
            key("Open") { run({ showEvidence { inspect("") } }, { evidence?.close() }, { leaf.progress }) }, key("Close") { run({ evidence?.close() }, { showEvidence { inspect("") } }, { 1f - leaf.progress }) }, label("   Page  ", 13, colors.soft), key("Menu") { overflowAnchor?.performClick() }, key("Lens") { loupe() }, key("Glass") { surfaces(null) }, key("Tinted") { surfaces("tinted") }, key("Solid") { surfaces("solid") }, key("Light or dark") { settings.night = !settings.night; render(); again() }, key("Long words") { long = !long; show() }))
        strip.addView(line(*(listOf("Page") + GROUPS).map { g -> key(g) { group = g; show() } }.toTypedArray())); strip.addView(told)
        root.addView(strip, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM).apply { bottomMargin = androidx.core.view.ViewCompat.getRootWindowInsets(root)?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0 })
        root.viewTreeObserver.addOnPreDrawListener { if (Motion.moving) tell(); true }; group = "Page"
    }
    private fun again() { (strip.parent as? FrameLayout)?.removeView(strip); (shelfOfPieces.parent as? FrameLayout)?.removeView(shelfOfPieces); val g = group; bench(); group = g; show() }
    fun pace(s: Double) { Motion.byHand = false; Motion.speed = s; Motion.run(look) }
    private fun tray() = (shelf as? Palette)?.let { if (it.settled) 1f else it.drawn.let { r -> (maxOf(r.width(), r.height()) / maxOf(panel.width, 1)).coerceIn(0f, 1f) } } ?: 0f
    private fun dock(side: String) { val was = prefs.getString(dockKey(), "bottom") ?: "bottom"; run({ if (collapsed) minimize(false); setDock(side) }, { setDock(was) }, ::tray) }
    /** Begins, and turns round at the chosen share of the way. */
    private fun run(begin: () -> Unit, back: () -> Unit, progress: () -> Float) {
        begin(); val at = turnAt; if (at == 0f) return; val first = progress(); var last = first; var way = 0f
        Motion.run(object : Motion.Mover { override fun step(seconds: Double): Boolean { val now = progress(); way += kotlin.math.abs(now - last); last = now; if (now in at..(at + .24f) && way > .02f) { window.decorView.post { back() }; return false }; return Motion.moving && way < 4f } })
    }
    private fun tell() { val p = shelf as? Palette; val now = buildString { append(if (Motion.byHand) "by hand" else "${Motion.speed}x"); if (p != null) { val r = p.drawn; append("  tray ${r.left.toInt()},${r.top.toInt()} ${r.width().toInt()}x${r.height().toInt()}  pen ${p.pen.first.toInt()},${p.pen.second.toInt()}") }; if (leaf.open) append("  sheet ${"%.3f".format(leaf.progress)}"); sheets.lastOrNull()?.let { append("  window ${"%.3f".format(it.shown)}") } }; if (now != told.text.toString()) told.text = now }

    /** Shows the pieces of one group, or the page itself. */
    fun show(which: String = group) {
        group = which; shelfOfPieces.removeAllViews(); if (which == "Page") { shelfOfPieces.visibility = View.GONE; return }; shelfOfPieces.visibility = View.VISIBLE
        val list = column().apply { setPadding(dp(Space.XXL), dp(Space.XL), dp(Space.XXL), dp(220)) }
        list.mount(label(which, Scale.PAGE, colors.ink, true).apply { ViewCompat.setAccessibilityHeading(this, true) })
        for (p in PIECES.filter { it.group == which }) { list.mount(label(p.name, Scale.CAPTION, colors.soft).apply { setPadding(0, dp(Space.XL), 0, dp(Space.S)) }); list.mount(p.make(this)) }
        shelfOfPieces.addView(ScrollView(this).apply { addView(list) }, FrameLayout.LayoutParams(FILL, FILL))
    }

    /** One role: a mark that goes from side to side, with the line of its way under it. */
    private class Track(private val app: LabActivity, private val role: Role) : View(app), Motion.Mover {
        private val spring = Springs(1, role).apply { jump(0.0) }; private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val way = ArrayList<Float>()
        init { minimumHeight = app.dp(72); contentDescription = "${role.name.lowercase()}, pull ${role.pull.toInt()}, drag ${role.drag.toInt()}. Tap to send it to the other side"; app.run { this@Track.clickable { spring.aim(1 - spring.goal[0]); if (spring.settled(.001)) way.clear(); Motion.run(this@Track) } } }
        override fun step(seconds: Double): Boolean { spring.step(seconds); way += spring.at[0].toFloat(); if (way.size > 240) way.removeAt(0); invalidate(); return !spring.settled(.0008) }
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(resolveSize(app.dp(620), w), app.dp(72))
        override fun onDraw(c: Canvas) { val d = app.dp(1).toFloat(); val l = 190 * d; val r = width - 30 * d; p.style = Paint.Style.FILL; p.color = app.colors.ink; p.textSize = 14 * d; c.drawText(role.name.lowercase(), 0f, 30 * d, p); p.color = app.colors.soft; p.textSize = 12 * d; c.drawText("${role.pull.toInt()} / ${role.drag.toInt()}", 0f, 48 * d, p)
            p.color = app.colors.rule; c.drawRect(l, 39 * d, r, 40 * d, p); p.color = app.colors.accent; for ((i, v) in way.withIndex()) c.drawCircle(l + i * (r - l) / 240, 66 * d - v * 54 * d, 1.2f * d, p); c.drawCircle(l + (r - l) * spring.at[0].toFloat(), 39.5f * d, 7 * d, p) }
    }
    private fun answer(whole: Boolean, text: String = SAMPLE): View { val a = Answer("answer-0000lab1", "Does it last?", doc = doc.id, sources = listOf(Source("E1", "Retrieval practice: 72%. Rereading: 58%.", "Invented study A, p. 2", doc.id)), route = "Sample text", made = 1_766_000_000_000).reading(text, whole)
        return AnswerView(this, object : AnswerView.On { override fun source(alias: String) = notice("The source $alias would open here")
        override fun touched(id: String) {}; override fun tools(id: String): View? = null
        override fun decide(id: String, take: Boolean) {} }).also { it.show(a, emptySet(), !whole) }.list }
    /** Sample text that comes in as an answer does. No model is asked: it is the same text every time. */
    private fun arriving(): View { val box = column(); val view = AnswerView(this, object : AnswerView.On { override fun source(alias: String) {}; override fun touched(id: String) {}; override fun tools(id: String): View? = null
    override fun decide(id: String, take: Boolean) {} }); var at = 0
        val base = Answer("answer-0000lab2", "Does it last?", doc = doc.id, route = "Sample text", made = 1_766_000_000_000); val tick = object : Runnable { override fun run() { if (!box.isAttachedToWindow) return; at = minOf(SAMPLE.length, at + 24); view.show(base.reading(SAMPLE.take(at), at == SAMPLE.length), emptySet(), at < SAMPLE.length); if (at < SAMPLE.length) box.postDelayed(this, 110) } }
        box.mount(button("Let the sample come in") { at = 0; box.removeCallbacks(tick); box.post(tick) }); box.mount(view.list, FILL); return box }

    companion object {
        val GROUPS = listOf("Buttons", "Choosing", "Writing", "Pens", "Windows", "Answer", "Accounts", "States", "Found", "Motion")
        private val SAMPLE = "## What the two studies say\nRetrieval practice helped after one day. The gap was **14 percentage points** at 24 hours [E1].\n\n| Group | 24 hours | 7 days |\n|---|---:|---:|\n| Retrieval | 72% | 51% |\n| Rereading | 58% | 50% |\n\n- Longer intervals were not tested.\n\nCalc: 72% - 58% = 14 percentage points\n\nCaution: One study is not enough to rely on."
        private fun LabActivity.states(v: (Int) -> View) = row().apply { for (i in 0..3) mount(v(i).apply { when (i) { 1 -> isSelected = true; 2 -> isPressed = true; 3 -> isEnabled = false } }, WRAP, WRAP) }
        val PIECES = listOf(
            Piece("Buttons", "The one next step: at rest, chosen, pressed, not available") { states { primary(words) {} } },
            Piece("Buttons", "A step among others") { states { button(words) {} } }, Piece("Buttons", "In the voice of the text") { states { quiet(words) {} } },
            Piece("Buttons", "Signs") { states { icon(Icon.SEARCH) {} } }, Piece("Buttons", "Header") { row().apply { for (n in listOf("Undo", "Redo", "Attach PDF", "Markup", "Ask AI", "Share", "More actions", "Quick note")) addView(GlassButton(this@Piece, n) {}, LinearLayout.LayoutParams(dp(56), dp(56))) } },
            Piece("Buttons", "Switch") { column().apply { mount(switch(words, true), dp(360)); mount(switch(words, false), dp(360)) } },
            Piece("Choosing", "Words in a line") { var at = 0; val w = Words(this, 16, "Sample"); fun set() { w.set(listOf("Explain", "Challenge", "Check", words).mapIndexed { i, n -> Triple(n, i == at) { at = i; set() } }) }; set(); w },
            Piece("Choosing", "Model") { button("Stand-in model  ▾") { choices("Ask which model?", listOf("Stand-in model · free" to {}, "A larger stand-in" to {}, words to {}, "AI connections" to {})) } },
            Piece("Choosing", "Menu with groups") { button("Open") { groupedMenu("Sample", listOf("Share" to {}, "Find in document" to {}), listOf("Page" to listOf("Split view" to {}, words to {}), "Document" to listOf("Document details" to {}, "Export" to {}), "" to listOf("Move to Trash" to {}))) } },
            Piece("Writing", "A line to write on") { field("Title", words) }, Piece("Writing", "Empty") { field("What do you want to know?", "") }, Piece("Writing", "The question of a sheet") { written("What do you want to know?", words, Scale.TITLE, true, 4) },
            Piece("Writing", "Quoted from the page") { quoted(android.widget.ImageView(this).apply { setImageBitmap(Hand.write("spacing helps", 0f, 0f, 2f, "lab").quote(settings.night)); adjustViewBounds = true; maxHeight = dp(64) }) },
            Piece("Pens", "All pens, as the tray holds them") { row().apply { for (i in 0..6) addView(Tip(this@Piece, i, "bottom").apply { bind() }, LinearLayout.LayoutParams(dp(56), dp(96))) } },
            Piece("Pens", "Settings of a pen, short and long") { row().apply { mount(button("Open at this key") { show("Page"); shelf?.let { s -> s.post { s.findViewWithTag<View>("grip") }; inspectNib(s, prefs.getInt("favorite", 0)) } }) } },
            Piece("Windows", "Something to work through") { button("Document details") { metadata() } }, Piece("Windows", "A question") { button("Ask") { dialog("Delete the sample?", label("Only the invented one."), "Delete") {} } },
            Piece("Answer", "Whole") { answer(true) }, Piece("Answer", "Coming in") { arriving() }, Piece("Answer", "Only begun") { answer(false, SAMPLE.take(120)) },
            Piece("Accounts", "Connections, as they are on this device") { button("AI connections") { directAI.show() } }, Piece("Accounts", "Before anything outside is allowed") { button("Permission") { allowOutside {} } },
            Piece("States", "Waiting") { row().apply { mount(label("Waiting for the stand-in", Scale.SMALL, colors.soft), dp(260)); mount(button("Stop") {}) } }, Piece("States", "Trouble") { label("You seem to be offline. Nothing was sent. $words", Scale.SMALL, colors.warn) }, Piece("States", "Nothing found") { label("Nothing in your papers speaks about this yet.", Scale.BODY, colors.soft) }, Piece("States", "A short message") { button("Show") { notice("Added to the page") } },
            Piece("Found", "Passages") { column().apply { for (i in 1..3) mount(label("Invented study ${"ABC"[i - 1]}, p. ${i + 1}\n“After 24 hours, 40 participants recalled more.” $words", Scale.CONTROL).apply { clickable {} ; setPadding(0, dp(10), 0, dp(10)) }, dp(520)) } }, Piece("Found", "The real search") { button("Library and search") { library() } },
        ) + Role.entries.map { r -> Piece("Motion", r.name.lowercase()) { Track(this, r) } }
    }
}
