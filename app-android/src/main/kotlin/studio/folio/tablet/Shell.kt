package studio.folio.tablet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import folio.design.Glass as Optics
import folio.Kind
import folio.design.Tint
import folio.design.Token
import folio.motion.Role
import folio.motion.Springs
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** The three places work happens in. The header stays; what is under it changes. */
internal enum class Room(val title: String) { WRITE("Write"), RESEARCH("Research"), EXPLORE("Explore") }

/** A part of the window that can step aside for another. From that moment it takes no touch, no focus and is not read aloud, however much of it is still to be seen. */
internal open class Stage(context: Context) : FrameLayout(context) {
    var open = true
        set(v) {
            if (field == v) return; if (!v) { val e = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0); super.dispatchTouchEvent(e); e.recycle(); }; field = v
            importantForAccessibility = if (v) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; descendantFocusability = if (v) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
            // Closed first, or the focus would come straight back to the first thing in here.
            if (!v) findFocus()?.clearFocus()
        }
    override fun dispatchTouchEvent(e: MotionEvent) = open && super.dispatchTouchEvent(e)
    override fun dispatchHoverEvent(e: MotionEvent) = open && super.dispatchHoverEvent(e)
    override fun dispatchGenericMotionEvent(e: MotionEvent) = open && super.dispatchGenericMotionEvent(e)
}

/**
 * Goes from one workspace to another. Each has its own spring for how far it is here, so a change of mind at any moment goes on from what is seen. A workspace
 * that has been opened keeps its place, its words and where it was scrolled to.
 */
internal class Rooms(private val app: MainActivity) : Motion.Mover {
    private val here = Springs(3, Role.WORKSPACE); private val side = DoubleArray(3); private val stages = arrayOfNulls<Stage>(3); private var frame: FrameLayout? = null
    var at = Room.WRITE
        private set
    val inquiry = Inquest()
    val sight = Sight()
    val settled get() = here.settled(.004)
    /** From 0 to 1, how far [r] is here. */
    fun seen(r: Room) = here.at[r.ordinal].coerceIn(0.0, 1.0).toFloat()
    fun stage(r: Room) = stages[r.ordinal]

    /** The screen was built anew. The workspace one was in is there at once. */
    fun attach(to: FrameLayout, write: Stage) {
        (stages[Room.RESEARCH.ordinal] as? ResearchRoom)?.leave(); Motion.stop(this); frame = to; stages.fill(null); stages[0] = write
        if (app.focusMode) at = Room.WRITE
        if (at != Room.WRITE) build(at); here.jump(*DoubleArray(3) { if (it == at.ordinal) 1.0 else 0.0 }); for (r in Room.entries) stages[r.ordinal]?.let { it.open = r == at }; show(); rest()
    }
    private fun build(r: Room) { if (stages[r.ordinal] != null) return; val s: Stage = if (r == Room.RESEARCH) ResearchRoom(app, inquiry) else ExploreRoom(app, sight); stages[r.ordinal] = s; s.layoutDirection = app.reading; s.alpha = 0f; frame!!.addView(s, frame!!.indexOfChild(app.bar).let { if (it < 0) frame!!.childCount else it }, FrameLayout.LayoutParams(FILL, FILL)) }

    /** A document was opened: that is done in Write. */
    fun home() { at = Room.WRITE }
    private var wanted: Room? = null; private var tries = 0
    private fun whenSettled() { val to = wanted ?: return; if (app.sheet.inputActive) { wanted = null; app.header?.ways?.aim(at.ordinal); return }; if (app.sheet.handing && tries++ < 60) { app.sheet.postDelayed(::whenSettled, 16); return }; wanted = null; cross(to, false) }
    /** False while a pen is on the page: nothing under a stroke ever moves. */
    fun go(to: Room, now: Boolean = false): Boolean {
        wanted = null; if (to == at) return true; if (frame == null || app.sheet.inputActive) return false
        // Strokes that are just being handed over to the page are let arrive first. It takes a few frames.
        if (at == Room.WRITE && !now && !app.textMode && app.sheet.handing) { wanted = to; tries = 0; app.header?.ways?.aim(to.ordinal); app.sheet.hurry(); app.sheet.postDelayed(::whenSettled, 16); return true }
        cross(to, now); return true
    }
    private fun cross(to: Room, now: Boolean) {
        val old = at; app.dismissInspector(); if (old == Room.WRITE) { app.clearSelection(); app.rememberCursor() }
        (app.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(app.panelStage.windowToken, 0)
        build(to); at = to; app.prefs.edit { putString("room", to.name) }
        for (r in Room.entries) { val i = r.ordinal; if (here.at[i] < .001 || here.at[i] > .999 && abs(here.speed[i]) < .01) side[i] = sign((i - if (r == to) old.ordinal else to.ordinal).toDouble()).let { if (it == 0.0) 1.0 else it }; stages[i]?.let { it.open = r == to; if (r == to || r == old) it.visibility = View.VISIBLE } }
        here.aim(*DoubleArray(3) { if (it == to.ordinal) 1.0 else 0.0 }); (stages[to.ordinal] as? Place)?.arrive(); app.header?.arrive(to)
        app.panelStage.announceForAccessibility(to.title)
        if (now || Motion.still) { here.finish(); show(); rest() } else { for (s in stages) if (s != null && s.visibility == View.VISIBLE) s.setLayerType(View.LAYER_TYPE_HARDWARE, null); Motion.run(this) }
    }
    override fun step(seconds: Double): Boolean { here.step(seconds); val more = !here.settled(.004); if (!more) here.finish(); show(); if (!more) rest(); return more }
    private fun show() {
        val way = 75 * app.resources.displayMetrics.density; val rtl = if (app.reading == View.LAYOUT_DIRECTION_RTL) -1 else 1
        for (i in 0..2) { val s = stages[i] ?: continue; val a = here.at[i].coerceIn(0.0, 1.0).toFloat(); s.alpha = a; s.translationX = (side[i] * way * (1 - a)).toFloat() * rtl }
        app.header?.follow()
    }
    private fun rest() { for (i in 0..2) { val s = stages[i] ?: continue; s.setLayerType(View.LAYER_TYPE_NONE, null); if (i != at.ordinal) s.visibility = View.INVISIBLE else s.translationX = 0f } }
}
/** What a workspace has to do when one comes to it. */
internal interface Place { fun arrive() }

/** One round key: a circle of 44 in a target of 48, its sign 20. */
@SuppressLint("ViewConstructor")
internal class Ring(app: MainActivity, name: String, sign: Sign, weight: Float = 1.65f, act: () -> Unit) : Glass(app, Optics.Surface.HEADER) {
    private val art = SignDrawable(sign, app.colors.ink, app.dp(20), weight); private var press: Moving? = null; private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    init { press = Moving(this, Role.PRESS, .004) { pane.press = it.toFloat().coerceIn(0f, 1f); invalidate() }; contentDescription = name; tooltipText = name; isFocusable = true; isClickable = true; buttonRole(); setOnClickListener { Origin.note(this); act() } }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); val i = host.dp(2).toFloat(); body(i, i, w - i, h - i) }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas); val half = host.dp(10); val x = width / 2; val y = height / 2; art.setBounds(x - half, y - half, x + half, y + half); art.draw(canvas)
        if (isFocused && !isInTouchMode) { line.color = host.colors.focus; line.strokeWidth = host.dp(2).toFloat(); canvas.drawCircle(x.toFloat(), y.toFloat(), tray.width() / 2 - line.strokeWidth * 1.5f, line) }
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); press?.to(if (isPressed) 1.0 else 0.0); invalidate() }
}

/**
 * Places side by side in one capsule, with one lens that lies over the one in use: Write, Research and Explore, or Space and Time. A tap sends the lens there; a finger can also slide it, and
 * only letting go decides. While it travels it grows a little longer, and it is exactly its place wide again when it rests.
 */
@SuppressLint("ViewConstructor")
internal class Slots(private val app: MainActivity, private val names: List<String>, private val about: String, /** Lies in a piece of glass that is there already. */ private val bare: Boolean = false, /** In a panel: how high the well is seen. What can be touched is 48. */ private val high: Int = 46,
    private val chosen: () -> Int, private val pick: (Int) -> Boolean) : Glass(app, Optics.Surface.NAVIGATION) {
    private val lens = Pane(this, Optics.Surface.NAVIGATION_LENS).apply { shade = false }; private val at = Springs(1, Role.PANEL)
    private val glide = Motion.Mover { s -> at.step(s); val more = !at.settled(.002); if (!more) at.finish(); invalidate(); for (w in ways) w.invalidate(); more }
    private val press = Moving(this, Role.PRESS, .004) { pane.press = it.toFloat().coerceIn(0f, 1f); lens.lift = pane.press; invalidate() }
    private val plain = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ways = names.indices.map { Way(it) }; private val slop = ViewConfiguration.get(app).scaledTouchSlop
    private var from = 0f; private var fromY = 0f; private var sliding = false; private var offset = 0f; private var direct = false; private var pace: VelocityTracker? = null
    /** Where the lens is, counted in places, also between two. */
    internal val lensAt get() = at.at[0]
    internal val lensWide get() = wide(at.at[0].toFloat()) + if (bare) 0f else min(10f, abs(at.speed[0].toFloat()) * 1.05f) * d
    private val d = resources.displayMetrics.density; private val last get() = names.lastIndex
    /** Where each place begins, and the end of the last, from the reading side. Over the page all are equal. In a panel each is as wide as its word asks for. */
    private var edges = FloatArray(names.size + 1)
    private fun measured(w: Int) { val rim = (if (bare) 4 else 5) * d; val room = w - 2 * rim; edges[0] = rim
        if (!bare) for (i in names.indices) edges[i + 1] = rim + room / names.size * (i + 1)
        else { val p = type(); val own = names.map { p.measureText(it) }; val spare = (room - own.sum()) / names.size; for (i in names.indices) edges[i + 1] = edges[i] + own[i] + spare } }
    private fun mid(i: Int) = (edges[i] + edges[i + 1]) / 2
    private fun mid(p: Float): Float { val i = p.toInt().coerceIn(0, max(0, last - 1)); val j = min(i + 1, last); return mid(i) + (mid(j) - mid(i)) * (p - i) }
    private fun wide(p: Float): Float { val i = p.toInt().coerceIn(0, max(0, last - 1)); val j = min(i + 1, last); val a = edges[i + 1] - edges[i]; return a + (edges[j + 1] - edges[j] - a) * (p - i).coerceIn(0f, 1f) }
    /** Which place, also between two, lies at [x]. */
    private fun index(x: Float): Float { if (last == 0) return 0f; var i = 0; while (i < last - 1 && x > mid(i + 1)) i++; return i + (x - mid(i)) / (mid(i + 1) - mid(i)) }
    private fun type() = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, 600, false); textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics) }
    init { contentDescription = about; for (w in ways) addView(w); at.jump(chosen().toDouble()); if (bare) { elevation = 0f; outlineProvider = null; clipToOutline = false } }
    /** In a row that scrolls it asks for what its words need. */
    private fun natural(): Int { val p = type(); return (names.sumOf { p.measureText(it).toDouble() } + names.size * 24 * d + 8 * d).roundToInt() }
    override fun onMeasure(w: Int, h: Int) { super.onMeasure(if (bare && MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED) MeasureSpec.makeMeasureSpec(natural(), MeasureSpec.EXACTLY) else w, h); measured(measuredWidth); ways.forEachIndexed { i, v -> v.measure(MeasureSpec.makeMeasureSpec((edges[i + 1] - edges[i]).roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)) } }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) { measured(width); ways.forEachIndexed { i, v -> val a = if (rtl) width - edges[i + 1] else edges[i]; val z = if (rtl) width - edges[i] else edges[i + 1]; v.layout(a.roundToInt(), 0, z.roundToInt(), height) } }
    /** On the very first opening it settles in from a little to the side. */
    fun begin() { if (Motion.still || at.at[0] != 0.0) return; at.jump(.52); at.aim(0.0); Motion.run(glide) }
    private val rtl get() = layoutDirection == LAYOUT_DIRECTION_RTL
    fun aim(r: Int) { for (w in ways) w.isSelected = w.n == r; if (sliding) return; if (Motion.still || !isLaidOut) { at.jump(r.toDouble()); invalidate(); for (w in ways) w.invalidate() } else { at.aim(r.toDouble()); Motion.run(glide) } }
    override fun onDraw(canvas: Canvas) {
        if (!bare) super.onDraw(canvas); val wide = lensWide; val c = mid(at.at[0].toFloat()).coerceIn(edges[0] + wide / 2, max(edges[0] + wide / 2, edges[names.size] - wide / 2)); val x = if (rtl) width - c else c
        lens.vx = (at.speed[0] * (edges[names.size] - edges[0]) / names.size / d).toFloat() * if (rtl) -1 else 1
        // In a panel it is a plain raised piece in a well. Glass is for what lies over the page.
        if (bare) { plain.color = app.colors.surface; plain.setShadowLayer(5 * d, 0f, 1.5f * d, if (app.settings.night) 0x66000000 else 0x2a203751); val up = (height - high * d) / 2 + 4 * d; val r = height / 2f - up; canvas.drawRoundRect(x - wide / 2, up, x + wide / 2, height - up, r, r, plain) }
        else lens.draw(canvas, x - wide / 2, 5 * d, x + wide / 2, height - 5 * d, app.settings.night, app.tier(), page(), app.ground(), pane)
    }
    /** From the reading side. */
    private fun along(x: Float) = if (rtl) width - x else x
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { pace?.recycle(); pace = VelocityTracker.obtain(); press.to(1.0) }; pace?.addMovement(e); if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) press.to(0.0)
        return super.dispatchTouchEvent(e).also { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { pace?.recycle(); pace = null } }
    }
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { from = e.x; fromY = e.y; sliding = false } else if (e.actionMasked == MotionEvent.ACTION_MOVE && abs(e.x - from) > slop && abs(e.x - from) > abs(e.y - fromY)) { slide(e); return true }
        return false
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) { MotionEvent.ACTION_MOVE -> if (sliding || abs(event.x - from) > slop) slide(event); MotionEvent.ACTION_UP -> if (sliding) letGo(event); MotionEvent.ACTION_CANCEL -> if (sliding) { sliding = false; aim(chosen()) } }; return true
    }
    private fun slide(e: MotionEvent) {
        if (!sliding) { sliding = true; parent.requestDisallowInterceptTouchEvent(true); val down = along(from); val lies = mid(at.at[0].toFloat()); direct = abs(down - lies) < lensWide / 2; offset = if (direct) lies - down else 0f }
        val now = index(along(e.x) + offset); val to = now.coerceIn(0f, last.toFloat()).toDouble(); if (!direct && abs(at.at[0] - to) < .06) direct = true
        if (direct) { pace?.computeCurrentVelocity(1000); val v = (pace?.xVelocity ?: 0f) * names.size / (edges[names.size] - edges[0]) * if (rtl) -1 else 1; Motion.stop(glide); at.jump(to); at.push(if (to == 0.0 || to == last.toDouble()) 0.0 else v.toDouble()); invalidate(); for (w in ways) w.invalidate() } else { at.aim(to); Motion.run(glide) }
    }
    private fun letGo(e: MotionEvent) {
        sliding = false; pace?.computeCurrentVelocity(1000); val v = (pace?.xVelocity ?: 0f) / d * if (rtl) -1 else 1; val to = (index(along(e.x) + offset) + v * .000085f).roundToInt().coerceIn(0, last)
        if (to == chosen() || !pick(to)) aim(chosen())
    }
    @SuppressLint("ViewConstructor")
    private inner class Way(val n: Int) : View(app) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }; private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        init { tag = "way.${names[n]}"; contentDescription = names[n]; tooltipText = names[n]; isFocusable = true; isClickable = true; isSelected = chosen() == n; buttonRole(); setOnClickListener { Origin.note(this); if (bare || chosen() != n) pick(n) } }
        override fun onDraw(c: Canvas) {
            val near = (1 - abs(at.at[0] - n)).coerceIn(0.0, 1.0); ink.typeface = Typeface.create(Typeface.DEFAULT, if (near > .5) 600 else 500, false); ink.color = Tint.mix(app.colors.ink, app.colors.accent, near)
            // With very large type the words share what room there is, and no word is cut.
            ink.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics); val tight = if (bare) (names.sumOf { ink.measureText(it).toDouble() }.toFloat() / (edges[names.size] - edges[0] - names.size * 12 * d)) else names.maxOf { ink.measureText(it) } / (width - 14 * d); if (tight > 1) ink.textSize /= tight
            val f = ink.fontMetrics; c.drawText(names[n], width / 2f, height / 2f - (f.ascent + f.descent) / 2, ink)
            if (isFocused && !isInTouchMode) { line.color = app.colors.focus; line.strokeWidth = 2 * d; val i = 7 * d; c.drawRoundRect(i, i, width - i, height - i, 20 * d, 20 * d, line) }
        }
        override fun onFocusChanged(g: Boolean, direction: Int, r: android.graphics.Rect?) { super.onFocusChanged(g, direction, r); invalidate() }
        override fun onKeyDown(k: Int, e: KeyEvent): Boolean { val to = if (k == KeyEvent.KEYCODE_DPAD_LEFT) -1 else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else 0; if (to != 0) { ways.getOrNull(n + if (rtl) -to else to)?.let { it.requestFocus(); return true } }; return super.onKeyDown(k, e) }
    }
}

/** Undo and redo as one piece of 98 by 42, each with half of a 98 by 48 target. */
@SuppressLint("ViewConstructor")
internal class Steps(app: MainActivity) : Glass(app, Optics.Surface.UNDO) {
    val undo = Key("Undo", Sign.UNDO, 2.5f) { app.undo() }; val redo = Key("Redo", Sign.REDO, -2.5f) { app.undo(true) }
    init { addView(undo, LayoutParams(app.dp(49), FILL)); addView(redo, LayoutParams(app.dp(49), FILL, Gravity.END)) }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); val i = host.dp(3).toFloat(); body(0f, i, w.toFloat(), h - i) }
    @SuppressLint("ViewConstructor")
    inner class Key(name: String, sign: Sign, private val shift: Float, act: () -> Unit) : View(host) {
        private val art = SignDrawable(sign, host.colors.ink, host.dp(19))
        init { tag = name; contentDescription = name; tooltipText = name; isFocusable = true; isClickable = true; buttonRole(); gives(.88f); setOnClickListener { act() } }
        override fun onDraw(c: Canvas) { val h = host.dp(19) / 2; val x = width / 2 + (shift * resources.displayMetrics.density).roundToInt() * if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1; art.alpha = if (isEnabled) 255 else 90; art.setBounds(x - h, height / 2 - h, x + h, height / 2 + h); art.draw(c); if (isFocused && !isInTouchMode) { val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = host.colors.focus; strokeWidth = host.dp(2).toFloat() }; c.drawCircle(x.toFloat(), height / 2f, host.dp(17).toFloat(), p) } }
        override fun setEnabled(e: Boolean) { super.setEnabled(e); invalidate() }
    }
}

/**
 * What stays above every workspace: Library, the name of what is open, the three ways, undo, Ask and everything else. All of it stands at measured places, and
 * the room between belongs to the page.
 */
@SuppressLint("ViewConstructor")
internal class Header(private val app: MainActivity) : FrameLayout(app) {
    val library = Ring(app, "Library and search", Sign.LIBRARY) { app.quickLibrary() }
    val ask = Ring(app, "Ask Folio", Sign.SPARK) { app.askAi() }
    val more = Ring(app, "Settings and more actions", Sign.GEAR) { app.more() }
    val ways = Slots(app, Room.entries.map { it.title }, "Workspaces", chosen = { app.rooms.at.ordinal }) { app.rooms.go(Room.entries[it]) }; val steps = Steps(app)
    val name = app.label("", 14).apply { trimLine(); typeface = Typeface.create(Typeface.DEFAULT, 600, false); includeFontPadding = false }
    val note = app.label("", 11, app.colors.soft).apply { trimLine(); textSize = 10.5f; includeFontPadding = false }
    val title = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; isFocusable = true; buttonRole(); addView(name, LinearLayout.LayoutParams(FILL, WRAP)); addView(note, LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = app.dp(2) }); gives(.98f) }
    private val d = resources.displayMetrics.density
    /** What the header takes from the top of the page. Below that it lets every touch through to what is under it. */
    val tall get() = ((if (phone(if (width > 0) width else app.panelWidth())) 122 else 76) * d).roundToInt()
    init {
        clipChildren = false; clipToPadding = false
        title.setOnClickListener { if (app.saveProblem != null) app.statusAction() else app.metadata() }; title.setOnLongClickListener { pages(); true }
        androidx.core.view.ViewCompat.addAccessibilityAction(title, "Pair and sync") { _, _ -> app.statusAction(); true }; if (resources.configuration.fontScale >= 1.4f) note.visibility = GONE
        if (!app.textMode && app.doc.kind != folio.Kind.CANVAS) androidx.core.view.ViewCompat.addAccessibilityAction(title, "Pages") { _, _ -> pages(); true }
        // They stand on the side of the library key, whatever language the name is in.
        for (v in listOf(name, note)) v.textAlignment = TEXT_ALIGNMENT_VIEW_START
        name.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; note.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        for (v in listOf(library, title, ways, steps, ask, more)) addView(v)
    }
    private fun pages() { if (app.textMode || app.doc.kind == folio.Kind.CANVAS) return; app.rooms.go(Room.WRITE); app.pagePicker() }
    private fun phone(w: Int) = w < 550 * d
    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); fun exact(v: View, a: Float, b: Float) = v.measure(MeasureSpec.makeMeasureSpec(a.roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(b.roundToInt(), MeasureSpec.EXACTLY))
        for (v in listOf(library, ask, more)) exact(v, 48 * d, 48 * d); exact(ways, min(327 * d, w - 24 * d), 54 * d); exact(steps, 98 * d, 48 * d); val (a, b) = words(w); exact(title, max(0f, b - a), 48 * d); setMeasuredDimension(w, MeasureSpec.getSize(hs))
    }
    /** Where undo begins, if the header has room for it. */
    private fun stepsAt(w: Int): Float? { val right = w - (if (phone(w)) 87 else 89) * d - 22 * d - 10 * d - 98 * d; val free = if (phone(w)) 34 * d + 22 * d + 8 * d else w / 2f + min(327 * d, w - 24 * d) / 2 + 10 * d; return right.takeIf { it >= free } }
    private fun words(w: Int): Pair<Float, Float> { val a = 66 * d; val b = if (phone(w)) (stepsAt(w) ?: (w - 109 * d)) - 8 * d else w / 2f - min(327 * d, w - 24 * d) / 2 - 14 * d; return if (b - a < 44 * d) a to a else a to min(b, a + 420 * d) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val phone = phone(w); val y = (if (phone) 35 else 46) * d; val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun put(v: View, cx: Float, cy: Float) { val x = if (rtl) w - cx else cx; val left = (x - v.measuredWidth / 2f).roundToInt(); val top = (cy - v.measuredHeight / 2f).roundToInt(); v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight) }
        put(library, 34 * d, y); put(more, w - 34 * d, y); put(ask, w - (if (phone) 87 else 89) * d, y); put(ways, w / 2f, (if (phone) 94 else 46) * d); val (a, e) = words(w); title.visibility = if (e > a) VISIBLE else INVISIBLE; put(title, (a + e) / 2, y)
        val at = stepsAt(w); lost = at == null && !app.textMode && app.comfortable && !app.collapsed && app.markupOn
        // Without room up here undo stands beside the shelf, on the side the shelf leaves free.
        // The shelf lies the same way in every language, so this place is not turned round.
        if (at != null) put(steps, at + 49 * d, y) else { val x = if (!app.textMode && app.side() == "right") 57 * d else w - 57 * d; // In a narrow window the shelf needs the whole width, and undo stands above its end.
            over = !app.textMode && !app.collapsed && app.markupOn && !app.comfortable && app.side() == "bottom" && w / 2f + min(SHELF_LONG * d, w - 18 * d) / 2 + 8 * d > w - 106 * d
            put(steps, if (rtl) w - x else x, b - t - (if (over) 98 + SHELF / 2 + 8 + 24 else 98) * d) }
    }
    fun arrive(to: Room) { ways.aim(to.ordinal); steps.undo.isClickable = to == Room.WRITE; steps.redo.isClickable = to == Room.WRITE; library.invalidate(); ask.invalidate(); more.invalidate(); steps.invalidate() }
    /** Undo belongs to the page and goes with it. */
    fun follow() { val a = app.rooms.seen(Room.WRITE); steps.alpha = a; steps.visibility = if (a < .01f || lost || over && app.quickInks?.open == true) INVISIBLE else VISIBLE }
    /** The large shelf has undo of its own and needs the room beside it. */
    private var lost = false
        set(v) { if (field != v) { field = v; post { follow() } } }
    /** Undo stands above the shelf, where the quick inks come up too. It makes way for them. */
    private var over = false
        set(v) { if (field != v) { field = v; post { follow() } } }
    /** What lies under the keys has changed. */
    fun seen() { if (app.tier() != Tier.FULL) return; library.invalidate(); ask.invalidate(); more.invalidate(); ways.invalidate(); steps.invalidate() }
    /** The two lines: what is open, and when it was written or what is the matter with it. */
    fun say() {
        title.contentDescription = resources.getString(R.string.open_details, app.doc.title); val state = listOfNotNull(note.contentDescription?.toString()?.removeSuffix(". Pair and sync"), note.text?.toString()?.takeIf { it.isNotBlank() && note.contentDescription?.startsWith(it) != true }).joinToString(". ")
        if (androidx.core.view.ViewCompat.getStateDescription(title) != state) androidx.core.view.ViewCompat.setStateDescription(title, state)
        // A paper keeps its own colours, so it can be white in a dark room and pass right under these words.
        if ((title.background != null) != (app.doc.kind == Kind.PDF)) title.background = if (app.doc.kind == Kind.PDF) Plate() else null
        title.invalidate()
    }
    /** What the two lines stand on over a paper: just as wide as they are. */
    private inner class Plate : android.graphics.drawable.Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val wide = listOf(name, note).maxOf { v -> v.layout?.let { l -> if (v.text.isNullOrBlank() || l.lineCount == 0) 0f else l.getLineWidth(0) } ?: 0f }.coerceAtMost(title.width.toFloat()); if (wide <= 0f) return
            val top = name.top - 6 * d; val bottom = (if (note.text.isNullOrBlank()) name.bottom else note.bottom) + 6 * d; val from = if (layoutDirection == LAYOUT_DIRECTION_RTL) title.width - wide else 0f
            p.color = (Token.RAISED.of(app.settings.night) and 0xffffff) or (0xF0 shl 24); c.drawRoundRect(from - 9 * d, top, from + wide + 9 * d, bottom, 11 * d, 11 * d, p)
        }
        override fun setAlpha(a: Int) = Unit
        override fun setColorFilter(f: android.graphics.ColorFilter?) = Unit
        @Deprecated("Android asks for it") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
}

/** Places side by side inside a panel, with the well they lie in. */
internal fun MainActivity.well(names: List<String>, about: String, at: () -> Int, high: Int = 44, pick: (Int) -> Unit): Pair<FrameLayout, Slots> {
    val box = FrameLayout(this).apply { background = android.graphics.drawable.InsetDrawable(round(colors.desk, high / 2), 0, dp((48 - high) / 2), 0, dp((48 - high) / 2)) }; lateinit var s: Slots; s = Slots(this, names, about, true, high, at) { n -> pick(n); s.aim(at()); true }
    box.addView(s, FrameLayout.LayoutParams(FILL, dp(48))); return box to s
}

/**
 * The head of a surface that is not a workspace, such as Home or the library. Its round keys and its middle stand exactly where the header has them, so
 * that coming from the page only what is between changes.
 */
@SuppressLint("ViewConstructor")
internal class Crown(app: MainActivity, private val left: View, private val middle: View?, private val right: List<View>) : FrameLayout(app) {
    private val d = resources.displayMetrics.density
    init { clipChildren = false; for (v in listOfNotNull(left, middle) + right) addView(v) }
    private fun phone(w: Int) = w < 550 * d
    /** What it takes from the top. */
    fun tall(w: Int) = ((if (phone(w) && middle != null) 126 else 82) * d).roundToInt()
    override fun onMeasure(ws: Int, hs: Int) { val w = MeasureSpec.getSize(ws); fun exact(v: View, a: Float, b: Float) = v.measure(MeasureSpec.makeMeasureSpec(a.roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(b.roundToInt(), MeasureSpec.EXACTLY))
        exact(left, 48 * d, 48 * d); for (v in right) exact(v, 48 * d, 48 * d); middle?.let { exact(it, min(if (w >= 770 * d) 400 * d else 327 * d, if (phone(w)) w - 24 * d else w - 2 * (62 + 55 * right.size) * d), 54 * d) }; setMeasuredDimension(w, tall(w)) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val y = (if (phone(w)) 35 else 46) * d; val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun put(v: View, cx: Float, cy: Float) { val x = if (rtl) w - cx else cx; val a = (x - v.measuredWidth / 2f).roundToInt(); val o = (cy - v.measuredHeight / 2f).roundToInt(); v.layout(a, o, a + v.measuredWidth, o + v.measuredHeight) }
        put(left, 34 * d, y); right.forEachIndexed { i, v -> put(v, w - (34 + 55 * i) * d, y) }; middle?.let { put(it, w / 2f, (if (phone(w)) 94 else 46) * d) }
    }
}
