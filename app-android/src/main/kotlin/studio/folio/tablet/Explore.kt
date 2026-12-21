package studio.folio.tablet

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import folio.Doc
import folio.Kind
import folio.Revision
import folio.design.Glass as Optics
import folio.motion.Role
import folio.motion.Springs
import folio.research.*
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What Explore keeps while one is somewhere else, and while the screen is built anew. */
internal class Sight { /** The note it is about. */ var of: String? = null; var time = false; var center: String? = null; var chosen: String? = null; var zoom = 1f; var panX = 0f; var panY = 0f; var list = false; var then: String? = null; val undo = ArrayDeque<Map<String, Pair<Double, Double>>>() }

/** A reading surface beside a workspace: 350 wide, 12 from the side, from under the header to 15 above the edge. With little width it lies at the bottom. */
@SuppressLint("ViewConstructor")
internal class SidePane(private val app: MainActivity, /** How far it is open, for what has to make way. */ private val seen: (Float) -> Unit = {}) : FrameLayout(app) {
    val content = app.column().apply { setPadding(app.dp(22), app.dp(22), app.dp(22), app.dp(24)) }
    private val move = Moving(this, Role.PANEL, .003, 0.0) { t -> val a = t.toFloat(); alpha = a.coerceIn(0f, 1f); if (beside) translationX = (1 - a) * (width + app.dp(25)) * if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1 else translationY = (1 - a) * app.dp(60); visibility = if (a < .01f) INVISIBLE else VISIBLE; seen(a.coerceIn(0f, 1f)) }
    private var beside = true; var open = false; private set
    init {
        background = app.round(app.colors.surface, 30); elevation = app.dp(8).toFloat(); clipToOutline = true; val tone = if (app.settings.night) 0xff000000.toInt() else 0xff203751.toInt(); outlineAmbientShadowColor = tone; outlineSpotShadowColor = tone
        addView(ScrollView(app).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; addView(content) }, LayoutParams(FILL, FILL)); visibility = INVISIBLE; alpha = 0f
    }
    fun places(wide: Boolean, below: Int) { beside = wide; layoutParams = if (wide) LayoutParams(app.dp(350), FILL, Gravity.END).apply { topMargin = app.dp(89); bottomMargin = app.dp(15); marginEnd = app.dp(12) } else LayoutParams(FILL, WRAP, Gravity.BOTTOM).apply { marginStart = app.dp(12); marginEnd = app.dp(12); bottomMargin = below } }
    override fun onMeasure(w: Int, h: Int) { super.onMeasure(w, if (beside) h else MeasureSpec.makeMeasureSpec(min(MeasureSpec.getSize(h), app.dp(300)), MeasureSpec.AT_MOST)) }
    override fun dispatchTouchEvent(e: MotionEvent) = open && super.dispatchTouchEvent(e)
    @SuppressLint("ClickableViewAccessibility") override fun onTouchEvent(e: MotionEvent) = true
    fun show(on: Boolean, now: Boolean = false) { open = on; importantForAccessibility = if (on) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; if (now) move.jump(if (on) 1.0 else 0.0) else move.to(if (on) 1.0 else 0.0) }
}

/** The same note seen among everything it is tied to, or along its own past. */
@SuppressLint("ViewConstructor")
internal class ExploreRoom(private val app: MainActivity, private val s: Sight) : Stage(app), Place {
    private val place = FrameLayout(app); private val side: SidePane = SidePane(app) { t -> aside(t) }; private val wide get() = resources.configuration.screenWidthDp >= 770 && app.split == null
    private val pill = object : Glass(app, Optics.Surface.WORKSPACE) { init { contentDescription = "Explore" } }
    private val slots = Slots(app, listOf("Space", "Time"), "Space or time", true, chosen = { if (s.time) 1 else 0 }) { n -> s.time = n == 1; face(); true }
    private val arrange = act("Arrange", Sign.ARRANGE) { field?.arrange() }; private val other = act("Show as a list", Sign.LINES) { s.list = !s.list; face() }
    private var field: Field? = null; private var of: Doc? = null; private var turn = 0
    init {
        accessibilityPaneTitle = "Explore"; setBackgroundColor(app.colors.desk); addView(place, LayoutParams(FILL, FILL)); addView(side); side.places(wide, app.dp(108))
        val line = app.row().apply { setPadding(app.dp(6), 0, app.dp(6), 0); gravity = Gravity.CENTER_VERTICAL }; line.addView(slots, LinearLayout.LayoutParams(0, app.dp(54), 1f)); line.addView(arrange, LinearLayout.LayoutParams(app.dp(48), app.dp(54))); line.addView(other, LinearLayout.LayoutParams(app.dp(48), app.dp(54))); pill.addView(line, LayoutParams(FILL, FILL))
        addView(pill, LayoutParams(FILL, app.dp(62), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = app.dp(30) })
    }
    override fun onMeasure(w: Int, h: Int) { (pill.layoutParams as LayoutParams).width = min(app.dp(304), MeasureSpec.getSize(w) - app.dp(26)); super.onMeasure(w, h) }
    /** The instruments stand in the middle of what is left free. */
    private fun aside(t: Float) { if (wide) pill.translationX = -app.dp(181) * t * if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1 }
    private fun act(name: String, sign: Sign, go: () -> Unit) = ImageView(app).apply { setImageDrawable(SignDrawable(sign, app.colors.ink, app.dp(20))); scaleType = ImageView.ScaleType.CENTER; contentDescription = name; tooltipText = name; isFocusable = true; buttonRole(); gives(.88f); setOnClickListener { go() } }

    /** What is open may have changed since. Where one was stays, as long as it is the same note. */
    override fun arrive() { val now = app.doc; if (of === now && place.childCount > 0) return; if (s.of != now.id) { s.of = now.id; s.center = null; s.chosen = null; s.then = null; s.undo.clear(); s.zoom = 1f; s.panX = 0f; s.panY = 0f }; of = now; face() }
    init { arrive() }

    private fun face() { slots.aim(if (s.time) 1 else 0); arrange.visibility = if (s.time || s.list) GONE else VISIBLE; other.visibility = if (s.time) GONE else VISIBLE; other.contentDescription = if (s.list) "Show as a map" else "Show as a list"; other.tooltipText = other.contentDescription; place.removeAllViews(); field = null; if (s.time) { side.show(false); past() } else space() }
    private fun paper(title: String, about: String, vararg ways: Pair<String, () -> Unit>) { val c = app.column().apply { gravity = Gravity.CENTER; setPadding(app.dp(32), 0, app.dp(32), app.dp(40)) }; c.addView(app.label(title, Scale.PAGE, app.colors.ink, true).apply { gravity = Gravity.CENTER }); c.addView(app.label(about, Scale.BODY, app.colors.soft).apply { gravity = Gravity.CENTER; maxWidth = app.dp(460); setPadding(0, app.dp(10), 0, app.dp(14)) }); for ((n, go) in ways) c.addView(app.button(n) { go() }, LinearLayout.LayoutParams(WRAP, WRAP))
        c.setPadding(app.dp(32), (app.header?.tall ?: 0) + app.dp(12), app.dp(32), app.dp(112)); place.addView(ScrollView(app).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(c, LayoutParams(FILL, WRAP)) }, LayoutParams(FILL, FILL)) }

    // ---- Space
    private fun space() {
        val open = app.doc; val mine = ++turn; val middle = s.center ?: open.id
        app.work({ val all = app.store.list().map { if (it.id == open.id) open else it }; all.firstOrNull { it.id == middle }?.let { relations(it, all) } ?: relations(open, all) }, { paper("This could not be read", "Your notes are unchanged. Try again.", "Try again" to { space() }) }) { r ->
            if (mine != turn || s.time || !isAttachedToWindow) return@work; place.removeAllViews()
            if (r.docs.size == 1) { side.show(false); arrange.visibility = GONE; other.visibility = GONE; paper("“${r.docs[0].title}” stands alone", "Nothing links to it, and it links to nothing yet. Link a word or a line of handwriting to another note, or put it on a board, and it shows here.", "Find related passages" to { app.research(r.docs[0].title) }, "Open a board" to { boards() }); return@work }
            if (s.list) list(r) else { val f = Field(app, r, s, { wide && side.open }) { choose(r, it) }; field = f; place.addView(f, LayoutParams(FILL, FILL)) }
            choose(r, s.chosen?.takeIf { id -> r[id] != null }, true)
        }
    }
    /** The last change of the map, on the map that is there now. */
    fun takeBack() { val f = field; if (f != null) f.back() else s.undo.removeLastOrNull()?.let { was -> app.prefs.edit().putString("sight.${s.center ?: app.doc.id}", JSONObject().apply { for ((id, p) in was) put(id, org.json.JSONArray(listOf(p.first, p.second))) }.toString()).apply() } }
    private fun boards() = app.work({ app.store.list().filter { it.space() != null } }) { all -> app.choices("Boards", all.map { b -> b.title to { app.open(b) } } + ("New board" to { app.open(newSpace("New board", app.doc.project, app.doc.localOnly)) })) }
    /** The tie as it is seen from [id]. Handwriting is many strokes and one link, so it is not counted. */
    private fun said(t: Tie, r: Relations, id: String): String { val out = t.from == id; val other = "“${r[if (out) t.to else t.from]?.title}”"; val often = if (t.times > 1 && t.why != Why.INK) ", ${t.times} times" else ""
        return when (t.why) { Why.LINK -> if (out) "Links to $other" else "Linked from $other"; Why.INK -> if (out) "Its handwriting links to $other" else "Handwriting in $other links here"; Why.CITES -> if (out) "Cites $other" else "Cited in $other"; Why.CARD -> if (out) "Has a card for $other" else "On the board $other" } + often }
    private fun list(r: Relations) {
        val c = app.column().apply { setPadding(app.dp(24), app.dp(112), app.dp(24), app.dp(120)) }; c.addView(app.label("“${r.docs[0].title}” and what it is tied to", Scale.TITLE, app.colors.ink, true).apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true); setPadding(0, 0, 0, app.dp(10)) })
        for (d in r.docs.drop(1)) c.addView(app.button(d.title + "\n" + r.of(d.id).filter { it.from == r.center || it.to == r.center }.joinToString(" · ") { said(it, r, d.id) }) { choose(r, d.id) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(FILL, WRAP))
        if (r.more > 0) c.addView(app.label("${r.more} more are tied to it.", Scale.SMALL, app.colors.soft))
        place.addView(ScrollView(app).apply { clipToPadding = false; addView(c, LayoutParams(FILL, WRAP)); if (wide) setPadding(0, 0, app.dp(370), 0) }, LayoutParams(FILL, FILL))
    }
    private fun choose(r: Relations, id: String?, now: Boolean = false) {
        s.chosen = id; field?.mark(id); val d = id?.let { r[it] }; if (d == null) { side.show(false, now); return }
        val c = side.content; c.removeAllViews(); val colors = app.colors
        c.mount(app.label(d.title, Scale.TITLE, colors.ink, true).apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }, FILL)
        c.mount(app.label(listOfNotNull(when (d.kind) { Kind.PDF -> "Paper"; Kind.DRAFT -> if (d.space() != null) "Board" else "Draft"; Kind.CANVAS -> "Canvas"; else -> "Note" }, d.project.takeIf { it != "Inbox" }, if (d.localOnly) "Only on this tablet" else null).joinToString("  ·  "), Scale.CAPTION, colors.soft).apply { setPadding(0, app.dp(3), 0, app.dp(10)) }, FILL)
        for (t in r.of(d.id)) { c.mount(app.label(said(t, r, d.id), Scale.SMALL, colors.ink).apply { setPadding(0, app.dp(10), 0, 0) }, FILL); if (t.words.isNotBlank()) c.mount(app.label("“${t.words}”", Scale.SMALL, colors.soft, true).apply { setPadding(0, app.dp(3), 0, 0) }, FILL) }
        c.mount(View(app), 1, app.dp(18)); if (d.id != app.doc.id) c.mount(app.primary("Open") { app.work({ app.store.get(d.id)?.takeUnless { it.deleted } }) { if (it == null) app.notice("That note is no longer here.") else { app.open(it) } } }, FILL) else c.mount(app.primary("Back to writing") { app.rooms.go(Room.WRITE) }, FILL)
        if (d.id != r.center) c.mount(app.button("Look from here") { s.center = d.id; s.chosen = null; s.panX = 0f; s.panY = 0f; s.undo.clear(); space() }, FILL) else if (d.id != app.doc.id) c.mount(app.button("Back to “${app.doc.title.take(30)}”") { s.center = null; s.chosen = null; s.panX = 0f; s.panY = 0f; s.undo.clear(); space() }, FILL)
        c.mount(app.button("Close") { choose(r, null) }, FILL); side.show(true, now); (c.parent as View).scrollTo(0, 0); if (!now) side.content.getChildAt(0)?.let { v -> v.announceForAccessibility(d.title) }
    }

    // ---- Time
    private fun past() {
        val d = app.doc; val mine = ++turn
        app.work({ Triple(app.store.history(d.id).take(200).sortedBy { it.timestamp }, app.store.headIds(d.id), app.store.device) }, { paper("The history could not be read", "The note itself is unchanged.") }) { (all, heads, device) -> if (mine != turn || !s.time || !isAttachedToWindow) return@work; place.removeAllViews(); if (all.size < 2) paper("Its past begins here", "Folio keeps every saved state of this note on this tablet. Once it has changed you can go back through it here.") else place.addView(Times(app, d, all, heads, device, s), LayoutParams(FILL, FILL)) }
    }
}

/** The map. A document is a card that stays upright and readable; what ties them is drawn behind. A card goes exactly with the finger, and its lines with it. */
@SuppressLint("ViewConstructor")
private class Field(private val app: MainActivity, private val r: Relations, private val s: Sight, private val aside: () -> Boolean, private val chose: (String?) -> Unit) : FrameLayout(app), Motion.Mover {
    private val d = resources.displayMetrics.density; private val spots = LinkedHashMap<String, Springs>(); private val cards = LinkedHashMap<String, View>(); private val key = "sight.${r.center}"; private val curve = Path(); private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val slop = ViewConfiguration.get(app).scaledTouchSlop; private val first = r.arranged(); private var downX = 0f; private var downY = 0f; private var panning = false; private val look = Springs(1, Role.PANEL)
    private val pinch = ScaleGestureDetector(app, object : ScaleGestureDetector.SimpleOnScaleGestureListener() { override fun onScale(g: ScaleGestureDetector): Boolean { val was = s.zoom; s.zoom = (was * g.scaleFactor).coerceIn(.45f, 2f); val k = s.zoom / was; val fx = g.focusX - midX(); val fy = g.focusY - midY(); s.panX = fx - (fx - s.panX) * k; s.panY = fy - (fy - s.panY) * k; stand(); return true } })
    init {
        setWillNotDraw(false); layoutDirection = LAYOUT_DIRECTION_LTR; contentDescription = "Map of ${r.docs.size} documents"; val kept = runCatching { JSONObject(app.prefs.getString(key, "{}")!!) }.getOrDefault(JSONObject())
        for (doc in r.docs) { val own = kept.optJSONArray(doc.id); val (x, y) = if (own != null) own.getDouble(0) to own.getDouble(1) else first.getValue(doc.id); spots[doc.id] = Springs(2, Role.PANEL).apply { jump(x, y) }; val c = card(doc); cards[doc.id] = c; addView(c, LayoutParams(app.dp(184), WRAP)) }
    }
    private fun midX() = (width - (if (aside()) app.dp(362) else 0) * if (app.reading == LAYOUT_DIRECTION_RTL) -1 else 1) / 2f
    private fun midY() = (app.dp(90) + height - app.dp(100)) / 2f
    @SuppressLint("ClickableViewAccessibility")
    private fun card(doc: Doc): View {
        val main = doc.id == r.center; val c = app.column().apply { tag = doc.id; setPadding(app.dp(14), app.dp(11), app.dp(14), app.dp(12)); minimumHeight = app.dp(60); background = app.round(app.colors.surface, 16); elevation = app.dp(if (main) 5 else 3).toFloat(); isFocusable = true; buttonRole() }
        c.addView(app.label(doc.title, Scale.SMALL, app.colors.ink, true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; textSize = if (main) 16f else 14.5f; typeface = Typeface.create(Typeface.SERIF, if (main) 600 else 500, false) })
        c.addView(app.label(when (doc.kind) { Kind.PDF -> "Paper"; Kind.DRAFT -> if (doc.space() != null) "Board" else "Draft"; Kind.CANVAS -> "Canvas"; else -> "Note" } + if (main) "  ·  in the middle" else "", Scale.NOTE, app.colors.soft).apply { textSize = 10.5f; trimLine() }); c.contentDescription = doc.title + ". " + r.of(doc.id).joinToString(". ") { t -> (if (t.from == doc.id) "" else "${r[t.from]?.title} ") + t.why.title.let { if (t.from == doc.id) it else it.replaceFirstChar(Char::lowercase) } + " " + if (t.to == doc.id) "it" else r[t.to]?.title.orEmpty() }
        c.setOnClickListener { chose(if (s.chosen == doc.id) null else doc.id) }; var dx = 0f; var dy = 0f; var held = false; val at = spots.getValue(doc.id)
        for ((name, x, y) in listOf(Triple("Move left", -40.0, 0.0), Triple("Move right", 40.0, 0.0), Triple("Move up", 0.0, -40.0), Triple("Move down", 0.0, 40.0))) androidx.core.view.ViewCompat.addAccessibilityAction(c, name) { _, _ -> keep(); at.aim(at.goal[0] + x, at.goal[1] + y); go(); save(); true }
        c.setOnTouchListener { v, e -> when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; held = false; v.isPressed = true; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> { if (!held && hypot(e.rawX - dx, e.rawY - dy) > slop) { held = true; keep(); v.isPressed = false; v.bringToFront() }; if (held) { val k = s.zoom * d; at.jump(at.at[0] + (e.rawX - dx) / k, at.at[1] + (e.rawY - dy) / k); dx = e.rawX; dy = e.rawY; stand() } }
            MotionEvent.ACTION_UP -> { v.isPressed = false; if (held) save() else v.performClick() }
            MotionEvent.ACTION_CANCEL -> { v.isPressed = false; if (held) save() } }; true }
        return c
    }
    private fun keep() { s.undo.addLast(spots.mapValues { (_, p) -> p.goal[0] to p.goal[1] }); while (s.undo.size > 30) s.undo.removeFirst() }
    private fun save() { app.prefs.edit().putString(key, JSONObject().apply { for ((id, p) in spots) put(id, org.json.JSONArray(listOf(p.goal[0], p.goal[1]))) }.toString()).apply() }
    /** Back into order, each from where it is. A note says so and takes it back. */
    fun arrange() { keep(); for ((id, p) in spots) first.getValue(id).let { (x, y) -> p.aim(x, y) }; app.prefs.edit().remove(key).apply(); s.panX = 0f; s.panY = 0f; go(); app.say("Arranged", "Undo") { (app.rooms.stage(Room.EXPLORE) as? ExploreRoom)?.takeBack() } }
    fun back() { val was = s.undo.removeLastOrNull() ?: return; for ((id, p) in spots) was[id]?.let { (x, y) -> p.aim(x, y) }; go(); save() }
    private fun go() { if (Motion.still) { for (p in spots.values) p.finish(); stand() } else Motion.run(this) }
    override fun step(seconds: Double): Boolean { var more = false; for (p in spots.values) { p.step(seconds); if (p.settled(.2)) p.finish() else more = true }; look.step(seconds); if (look.settled(.004)) look.finish() else more = true; stand(); return more }
    override fun onDetachedFromWindow() { Motion.stop(this); super.onDetachedFromWindow() }
    fun mark(id: String?) { for ((n, c) in cards) { c.isSelected = n == id; c.background = app.round(app.colors.surface, 16, if (n == id) app.colors.accent else null) }; if (id != null) look.jump(1.0); invalidate(); post { stand() } }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); stand() }
    private fun stand() { val k = s.zoom; for ((id, c) in cards) { val p = spots.getValue(id); val size = k.coerceIn(.72f, 1.15f); c.scaleX = size; c.scaleY = size; c.translationX = midX() + s.panX + (p.at[0] * k * d).toFloat() - c.width / 2f - c.left; c.translationY = midY() + s.panY + (p.at[1] * k * d).toFloat() - c.height / 2f - c.top }; invalidate() }
    override fun onDraw(canvas: Canvas) {
        fun mid(id: String) = cards.getValue(id).let { it.left + it.translationX + it.width / 2f to it.top + it.translationY + it.height / 2f }
        val seen = HashMap<Set<String>, Int>()
        for (pass in 0..1) for (t in r.ties) { val lit = s.chosen != null && (t.from == s.chosen || t.to == s.chosen); if (lit != (pass == 1)) continue; val n = seen.merge(setOf(t.from, t.to), 1, Int::plus)!!; val (ax, ay) = mid(t.from); val (bx, by) = mid(t.to); val bend = (if (n % 2 == 0) -1 else 1) * (.07f + .06f * (n / 2))
            curve.rewind(); curve.moveTo(ax, ay); curve.quadTo((ax + bx) / 2 - (by - ay) * bend, (ay + by) / 2 + (bx - ax) * bend, bx, by); line.color = if (lit) app.colors.accent else app.colors.faint; line.alpha = if (lit) 255 else if (s.chosen != null) 70 else 130; line.strokeWidth = (if (lit) 2f else 1.2f) * d; canvas.drawPath(curve, line) }
    }
    override fun onInterceptTouchEvent(e: MotionEvent) = e.pointerCount > 1
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; panning = false }
            MotionEvent.ACTION_MOVE -> { if (!panning && hypot(e.x - downX, e.y - downY) > slop) panning = true; if (panning && !pinch.isInProgress && e.pointerCount == 1) { s.panX += e.x - downX; s.panY += e.y - downY; stand() }; if (panning) { downX = e.x; downY = e.y } }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> { val i = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.actionIndex == 0) 1 else 0; downX = e.getX(i); downY = e.getY(i); panning = true }
            MotionEvent.ACTION_UP -> if (!panning) chose(null) }
        return true
    }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_SCROLL) { s.zoom = (s.zoom * if (e.getAxisValue(MotionEvent.AXIS_VSCROLL) > 0) 1.1f else .91f).coerceIn(.45f, 2f); stand(); return true }; return super.onGenericMotionEvent(e) }
}

/** The saved states of a note in order. The slider goes through them; going back to one is a step of its own, with a comparison first. */
@SuppressLint("ViewConstructor")
private class Times(private val app: MainActivity, private val doc: Doc, private val all: List<Revision>, private val heads: List<String>, private val device: String, private val s: Sight) : FrameLayout(app) {
    private val picture = ImageView(app).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }; private val words = app.label("", Scale.BODY, app.colors.ink, true).apply { setPadding(app.dp(28), app.dp(24), app.dp(28), app.dp(24)) }; private val read = ScrollView(app).apply { addView(words); background = app.round(app.colors.paper, 12); elevation = app.dp(4).toFloat() }
    private val whenWas = app.label("", Scale.ROW, app.colors.ink, true).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }; private val what = app.label("", Scale.CAPTION, app.colors.soft).apply { gravity = Gravity.CENTER }
    private val slide = SeekBar(app); @Volatile private var turn = 0; private var n = all.indexOfFirst { it.id == s.then }.let { if (it < 0) all.lastIndex else it }
    init {
        val tall = resources.configuration.screenHeightDp < 520; val c = app.column().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(app.dp(20), app.dp(if (resources.configuration.screenWidthDp < 550) 130 else 92), app.dp(20), app.dp(106)) }; val ink = doc.kind != Kind.DRAFT
        c.addView(if (ink) picture else read, LinearLayout.LayoutParams(if (ink) FILL else min(app.dp(680), resources.displayMetrics.widthPixels - app.dp(40)), 0, 1f)); if (!tall) { c.addView(whenWas, LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = app.dp(12) }); c.addView(what, LinearLayout.LayoutParams(FILL, WRAP)) }
        slide.max = all.lastIndex; slide.progress = n; slide.contentDescription = "Versions of ${doc.title}"; slide.progressTintList = ColorStateList.valueOf(app.colors.accent); slide.thumbTintList = ColorStateList.valueOf(app.colors.accent); slide.progressBackgroundTintList = ColorStateList.valueOf(app.colors.faint)
        slide.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) { n = v; put() }; override fun onStartTrackingTouch(b: SeekBar) { b.parent.requestDisallowInterceptTouchEvent(true) }; override fun onStopTrackingTouch(b: SeekBar) = Unit })
        val ends = app.row().apply { gravity = Gravity.CENTER_VERTICAL }; ends.addView(slide, LinearLayout.LayoutParams(0, app.dp(48), 1f)); ends.addView(app.button("Compare with now") { app.compareWithNow(doc, heads, all[n]) }.apply { tag = "compare" }); c.addView(ends, LinearLayout.LayoutParams(min(app.dp(720), resources.displayMetrics.widthPixels - app.dp(40)), WRAP)); addView(c, LayoutParams(FILL, FILL)); put()
    }
    private fun count(k: Int, one: String, many: String) = "$k ${if (k == 1) one else many}"
    private fun put() {
        val r = all[n]; s.then = r.id; val was = all.getOrNull(n - 1)?.doc; val now = r.doc; whenWas.text = if (n == all.lastIndex) "Now" else DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(Date(r.timestamp))
        val changes = if (was == null) listOf("The first saved state") else buildList { val old = was.strokes.mapTo(HashSet()) { it.id }; val new = now.strokes.mapTo(HashSet()) { it.id }; val plus = new.count { it !in old }; val minus = old.count { it !in new }; if (plus > 0) add("+ ${count(plus, "stroke", "strokes")}"); if (minus > 0) add("− ${count(minus, "stroke", "strokes")}"); if (now.text != was.text) { val w = words(now.text) - words(was.text); add(if (w > 0) "+ ${count(w, "word", "words")}" else if (w < 0) "− ${count(-w, "word", "words")}" else "text reworded") }; if (now.pages != was.pages) add(count(now.pages, "page", "pages")); if (now.title != was.title) add("renamed") }.ifEmpty { listOf("details changed") }
        what.text = (changes + (if (r.device == device) "on this tablet" else "on another device") + "${n + 1} of ${all.size}").joinToString("  ·  "); androidx.core.view.ViewCompat.setStateDescription(slide, "${whenWas.text}. ${what.text}"); findViewWithTag<View>("compare")?.let { it.isEnabled = n != all.lastIndex; it.alpha = if (it.isEnabled) 1f else .4f }
        if (doc.kind == Kind.DRAFT) { words.text = app.markdown(now.text.ifBlank { "Empty" }); return }
        // Only the newest wish is drawn. Versions the thumb has already passed are skipped.
        val mine = ++turn; val page = app.page.coerceIn(0, now.pages - 1); app.work({ if (mine != turn) null else { val low = now.strokes.filter { it.page == page }.maxOfOrNull { it.bounds().bottom } ?: 0f; app.pageImage(now, page, emptyMap(), RectF(0f, 0f, PAGE_WIDTH, (low + 60f).coerceIn(PAGE_WIDTH * .62f, PAGE_HEIGHT)), 1000) } }, { }) { if (it != null && mine == turn) picture.setImageDrawable(Page(it, app)) }
    }
    private fun words(t: String) = t.split(Regex("\\s+")).count { it.isNotBlank() }
    private class Page(b: android.graphics.Bitmap, app: MainActivity) : android.graphics.drawable.BitmapDrawable(app.resources, b) { private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = app.colors.rule; strokeWidth = 2f }; override fun draw(c: Canvas) { super.draw(c); c.drawRect(bounds, edge) } }
}
