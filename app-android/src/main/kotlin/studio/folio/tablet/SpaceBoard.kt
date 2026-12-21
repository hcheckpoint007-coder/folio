package studio.folio.tablet

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import folio.Doc
import folio.Kind
import folio.research.*
import folio.research.Space as Board

/** A board opens as a board. For someone who hears the screen it opens as its list, which says the same. */
internal val MainActivity.onBoard get() = textMode && doc.space() != null && !prefs.getBoolean("list.${doc.id}", getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true)
internal fun MainActivity.showBoard(on: Boolean) { flush(); prefs.edit { putBoolean("list.${doc.id}", !on) }; render() }

/** One of many, found by typing. */
internal fun MainActivity.pickOne(title: String, items: List<Pair<String, () -> Unit>>) {
    val box = column(); val list = column(); lateinit var d: AlertDialog
    fun show(q: String) { list.removeAllViews(); val words = q.lowercase().split(' ').filter { it.isNotBlank() }; val fit = items.filter { (n, _) -> words.all { it in n.lowercase() } }
        for ((n, go) in fit.take(60)) list.mount(button(n) { d.dismiss(); go() }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, FILL); if (fit.isEmpty()) list.mount(label("Nothing with these words.", 14, colors.soft)); if (fit.size > 60) list.mount(label("${fit.size - 60} more. Type to find one.", 13, colors.soft)) }
    box.mount(field("Find", "").apply { doAfterTextChanged { show(it.toString()) } }, FILL); box.mount(list, FILL); show(""); d = dialog(title, box)
}
private fun MainActivity.askWords(title: String, hint: String, value: String, then: (String) -> Unit) { val f: EditText = field(hint, value, true); dialog(title, f, "Done", aside = false) { f.text.toString().trim().takeIf { it.isNotEmpty() }?.let(then) } }

/** Cards that stand for passages, notes and handwriting elsewhere. Every change is one step of this note, and moves or changes nothing but this note. */
@SuppressLint("ViewConstructor")
internal class SpaceBoard(private val app: MainActivity) : FrameLayout(app) {
    private val id = app.doc.id; private val canvas = BoardCanvas(app, this); private val bar = app.row()
    var space: Board = app.doc.space()!!; private set
    private var read: String? = null
    var faces: Map<String, Board.Face> = emptyMap(); private set
    var hints: List<Board.Hint> = emptyList(); private set
    var chosen: String? = null; var line: Pair<String, String>? = null; private var joining: String? = null; private var suggest = false
    init { setBackgroundColor(app.colors.desk); addView(canvas, LayoutParams(FILL, FILL))
        addView(HorizontalScrollView(app).apply { isHorizontalScrollBarEnabled = false; background = app.round(app.colors.surface, 16, app.colors.rule); elevation = app.dp(3).toFloat(); addView(bar) }, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(app.dp(12), 0, app.dp(12), app.dp(14)) }); sync() }
    private val follow = android.view.ViewTreeObserver.OnPreDrawListener { if (app.doc.id == id && app.doc.text != read) sync(); true }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(follow) }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnPreDrawListener(follow); super.onDetachedFromWindow() }

    private fun sync() { val d = app.doc; read = d.text; space = d.space() ?: return; if (chosen?.let { space[it] } == null) chosen = null; line = line?.takeIf { l -> space.lines.any { it.from == l.first && it.to == l.second } }; tools(); canvas.invalidate()
        app.work({ val docs = app.store.list(); val s = d.space()!!; s.faces(docs, d.localOnly).associateBy { it.card.id } to s.hints(docs, d.localOnly) }, {}) { (f, h) -> if (app.doc.id == id && app.doc.text == read) { faces = f; hints = h; canvas.forget(); canvas.invalidate(); tools() } } }
    fun change(s: Board) { if (app.doc.id != id || s == space) return; app.edit(app.doc.with(s)); sync() }
    fun visibleHints() = if (suggest) hints else emptyList()

    fun touched(card: String?, at: Pair<String, String>?) { val from = joining; if (from != null) { joining = null; if (card != null && card != from) join(from, card) else { app.notice("Nothing was connected."); tools() }; return }; chosen = card; line = if (card == null) at else null; tools(); canvas.invalidate() }
    private fun join(a: String, b: String) { val old = space.lines.firstOrNull { it.from == a && it.to == b || it.from == b && it.to == a }; app.askWords("Why do these belong together?", "Because…", old?.why.orEmpty()) { change(space.connect(a, b, it)); chosen = null; line = a to b; tools() }; tools() }
    private fun name(id: String) = space[id]?.words?.take(40).orEmpty()

    /** What can be done with what is chosen, in words, at one place. */
    private fun tools() { bar.removeAllViews(); fun tool(n: String, on: Boolean = false, go: () -> Unit) = bar.mount(app.button(n, on) { go() })
        val c = chosen?.let { space[it] }; val l = line
        when {
            joining != null -> { bar.mount(app.label("Touch the card it belongs to", Scale.SMALL, app.colors.ink).apply { setPadding(app.dp(14), 0, app.dp(6), 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }); tool("From a list") { val a = joining!!; app.pickOne("Connect with", space.cards.filter { it.id != a }.map { b -> b.words.take(90) to { joining = null; join(a, b.id) } }) }; tool("Cancel") { joining = null; tools() } }
            c != null -> { if (c.link != null) tool("Open") { app.flush(); app.follow(c.link!!) } else tool("Change the words") { app.askWords("Your finding", "What did you find?", c.words) { change(space.reword(c.id, it)) } }; tool("Connect…") { joining = c.id; tools() }; tool("Take off the board") { change(space.remove(c.id)); app.notice("Taken off. What it stands for stays where it is.") }; tool("Done") { touched(null, null) } }
            l != null -> { val x = space.lines.firstOrNull { it.from == l.first && it.to == l.second }; if (x == null) { line = null; return tools() }; bar.mount(app.label(x.why, Scale.SMALL, app.colors.ink).apply { maxWidth = app.dp(320); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(app.dp(14), 0, app.dp(6), 0) }); tool("Change") { join(x.from, x.to) }; tool("Disconnect") { change(space.disconnect(x.from, x.to)) }; tool("Done") { touched(null, null) } }
            else -> { tool("Add") { add() }; tool("Show all") { canvas.fit() }; if (hints.isNotEmpty() || suggest) tool(if (suggest) "Hide suggestions" else "${hints.size} ${if (hints.size == 1) "suggestion" else "suggestions"}", suggest) { suggest = !suggest; tools(); canvas.invalidate() }
                if (suggest && hints.isNotEmpty()) tool("Accept…") { app.choices("Connect which?", hints.map { h -> "${name(h.from)} — ${h.why} — ${name(h.to)}" to { change(space.connect(h.from, h.to, h.why)) } }) } } } }
    private fun add() = app.choices("Add to the board", listOf("A finding of my own" to { app.askWords("Your finding", "What did you find?", "") { put(null, it) } }, "A passage or a paper" to { pick(true) }, "A note or a draft" to { pick(false) }))
    private fun pick(papers: Boolean) { val d = app.doc; app.work({ val docs = app.store.list(); if (papers) holdable(docs, d.localOnly, d.project) else docs.filter { !it.deleted && it.kind != Kind.PDF && it.id != d.id && (d.localOnly || !it.localOnly) }.sortedByDescending { it.project == d.project }.map { "folio://doc/${it.id}" to it.title.ifBlank { "Untitled" } } }, {}) { l -> if (app.doc.id != id) return@work
        if (l.isEmpty()) app.notice("There is nothing to add yet.") else app.pickOne(if (papers) "A passage or a paper" else "A note or a draft", l.map { (k, n) -> n to { put(k, n) } }) } }
    private fun put(link: String?, words: String) { val (x, y) = canvas.middle(); try { val (s, c) = space.add(link, words, x - Board.WIDE / 2, y - Board.HIGH / 2); if (s == space) app.notice("It is on the board already.") else change(s); chosen = c; canvas.show(c); tools() } catch (e: IllegalArgumentException) { app.notice(e.message!!) } }
}

@SuppressLint("ViewConstructor")
internal class BoardCanvas(private val app: MainActivity, private val board: SpaceBoard) : View(app) {
    private val colors get() = app.colors; private val d = resources.displayMetrics.density; private val key = "board.${app.doc.id}"
    private var zoom = 1f; private var left = 0f; private var top = 0f; private var placed = false
    private var held: String? = null; private var dx = 0f; private var dy = 0f; private var moved = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }; private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f; typeface = Typeface.SERIF }; private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
    private val set = HashMap<String, StaticLayout>(); private val dash = DashPathEffect(floatArrayOf(7f, 5f), 0f)
    init { isFocusable = true; contentDescription = "Board. Show as a list says the same in words." }
    fun forget() { set.clear(); contentDescription = "Board with ${board.space.cards.size} cards and ${board.space.lines.size} connections. Show as a list says the same in words." }
    /** Screen to board and back. One board unit is one point at full size. */
    private fun bx(x: Float) = x / (zoom * d) + left
    private fun by(y: Float) = y / (zoom * d) + top
    /** The middle of a card on this view. */
    internal fun at(c: Board.Card) = (c.x + Board.WIDE / 2 - left) * zoom * d to (c.y + Board.HIGH / 2 - top) * zoom * d
    fun middle() = bx(width / 2f).toInt() to by(height / 2f).toInt()
    fun fit() { val c = board.space.cards; if (c.isEmpty() || width == 0) { zoom = 1f; left = -20f; top = -20f } else { val l = c.minOf { it.x } - 30f; val t = c.minOf { it.y } - 30f; val w = c.maxOf { it.x + Board.WIDE } + 30f - l; val h = c.maxOf { it.y + Board.HIGH } + 100f - t; zoom = minOf(width / d / w, height / d / h).coerceIn(LEAST, 1.2f); left = l - (width / d / zoom - w) / 2; top = t - (height / d / zoom - h) / 2 }; keep() }
    fun show(id: String) { val c = board.space[id] ?: return; if (c.x < bx(0f) || c.y < by(0f) || c.x + Board.WIDE > bx(width.toFloat()) || c.y + Board.HIGH > by(height.toFloat()) - 70) { left = c.x + Board.WIDE / 2f - width / d / zoom / 2; top = c.y + Board.HIGH / 2f - height / d / zoom / 2 }; keep() }
    private fun keep() { invalidate(); app.prefs.edit { putString(key, "$zoom,$left,$top") } }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (!placed && w > 0) { placed = true; val k = app.prefs.getString(key, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }; if (k?.size == 3) { zoom = k[0].coerceIn(LEAST, MOST); left = k[1]; top = k[2] } else fit() } }

    private fun box(c: Board.Card) = RectF(c.x + (if (c.id == held) dx else 0f), c.y + (if (c.id == held) dy else 0f), 0f, 0f).apply { right = left + Board.WIDE; bottom = top + Board.HIGH }
    override fun onDraw(c: Canvas) { val s = board.space; c.save(); c.scale(zoom * d, zoom * d); c.translate(-left, -top); val seen = RectF(bx(0f), by(0f), bx(width.toFloat()), by(height.toFloat())); val far = zoom < .42f
        for (l in s.lines) { val a = box(s[l.from]!!); val b = box(s[l.to]!!); if (!RectF.intersects(RectF(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)), seen)) continue; join(c, a, b, l.why, board.line == l.from to l.to, false, far) }
        for (h in board.visibleHints()) { val a = s[h.from]; val b = s[h.to]; if (a != null && b != null) join(c, box(a), box(b), "Suggested: ${h.why}", false, true, far) }
        if (far) { val cell = (150 / zoom).toInt().coerceAtLeast(Board.WIDE); for (heap in s.heaps(cell)) { val r = RectF(heap.minOf { it.x }.toFloat(), heap.minOf { it.y }.toFloat(), heap.maxOf { it.x + Board.WIDE }.toFloat(), heap.maxOf { it.y + Board.HIGH }.toFloat()); if (!RectF.intersects(r, seen)) continue; card(c, r, heap.any { it.id == board.chosen }); head.textSize = 13f / zoom; head.color = colors.ink; val t = if (heap.size == 1) (board.faces[heap[0].id]?.title ?: heap[0].words) else "${heap.size} cards"; c.save(); c.clipRect(r); c.drawText(TextUtils.ellipsize(t, head, r.width() - 12f / zoom, TextUtils.TruncateAt.END).toString(), r.left + 6f / zoom, r.top + 18f / zoom, head); c.restore(); head.textSize = 12f } }
        else for (x in s.cards) { val r = box(x); if (!RectF.intersects(r, seen)) continue; val f = board.faces[x.id]; card(c, r, x.id == board.chosen, f?.state); val shut = f != null && (f.state == Board.State.GONE || f.state == Board.State.CLOSED); head.color = if (shut) colors.warn else if (f?.state == Board.State.OWN) colors.accent else colors.soft
            c.drawText(TextUtils.ellipsize(f?.title ?: if (x.link == null) "Finding" else x.words, head, Board.WIDE - 24f, TextUtils.TruncateAt.END).toString(), r.left + 12, r.top + 22, head); body.color = if (shut) colors.soft else colors.ink; val t = set.getOrPut(x.id) { val w = f?.words ?: x.words; StaticLayout.Builder.obtain(w, 0, w.length, body, Board.WIDE - 24).setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(6).setEllipsize(TextUtils.TruncateAt.END).build() }; c.save(); c.translate(r.left + 12, r.top + 32); t.draw(c); c.restore() }
        c.restore(); if (s.cards.isEmpty()) { body.color = colors.soft; body.textSize = 17 * d; val t = "Nothing here yet. Add a passage, a note or a finding of your own."; val l = StaticLayout.Builder.obtain(t, 0, t.length, body, (width * .6f).toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER).build(); c.save(); c.translate(width * .2f, height * .4f); l.draw(c); c.restore(); body.textSize = 15f } }
    private fun card(c: Canvas, r: RectF, on: Boolean, state: Board.State? = null) { val round = 10f; paint.style = Paint.Style.FILL; paint.color = colors.paper; c.drawRoundRect(r, round, round, paint); paint.style = Paint.Style.STROKE; paint.color = if (on) colors.accent else colors.rule; paint.strokeWidth = maxOf(if (on) 2.4f else 1.2f, (if (on) 2f else 1f) / zoom); if (state == Board.State.GONE || state == Board.State.CLOSED) paint.pathEffect = dash; c.drawRoundRect(r, round, round, paint); paint.pathEffect = null; if (state == Board.State.OWN) { paint.style = Paint.Style.FILL; paint.color = colors.accent; c.drawRoundRect(RectF(r.left, r.top + 10, r.left + 3, r.bottom - 10), 2f, 2f, paint) } }
    /** Where a straight line between two cards leaves the one it starts from. */
    private fun edge(a: RectF, b: RectF): Pair<Float, Float> { val x = b.centerX() - a.centerX(); val y = b.centerY() - a.centerY(); val k = minOf(if (x == 0f) 9e9f else a.width() / 2 / Math.abs(x), if (y == 0f) 9e9f else a.height() / 2 / Math.abs(y)); return a.centerX() + x * k to a.centerY() + y * k }
    private fun join(c: Canvas, a: RectF, b: RectF, why: String, on: Boolean, hint: Boolean, far: Boolean) { if (RectF.intersects(a, b)) return; val (x, y) = edge(a, b); val (u, v) = edge(b, a); paint.style = Paint.Style.STROKE; paint.color = if (on) colors.accent else colors.soft; paint.strokeWidth = if (on) 2.4f else 1.4f; if (hint) paint.pathEffect = dash; c.drawLine(x, y, u, v, paint); paint.pathEffect = null
        val angle = Math.atan2((v - y).toDouble(), (u - x).toDouble()); for (t in listOf(angle + 2.7, angle - 2.7)) c.drawLine(u, v, (u + 9 * Math.cos(t)).toFloat(), (v + 9 * Math.sin(t)).toFloat(), paint)
        if (far) return; small.color = if (hint) colors.soft else colors.ink; val t = TextUtils.ellipsize(why, small, 170f, TextUtils.TruncateAt.END).toString(); val w = small.measureText(t); val mx = (x + u) / 2; val my = (y + v) / 2; paint.style = Paint.Style.FILL; paint.color = colors.desk; c.drawRoundRect(RectF(mx - w / 2 - 5, my - 10, mx + w / 2 + 5, my + 8), 6f, 6f, paint); c.drawText(t, mx - w / 2, my + 4, small) }

    private fun cardAt(x: Float, y: Float) = board.space.cards.lastOrNull { box(it).contains(bx(x), by(y)) }
    private fun lineAt(x: Float, y: Float): Pair<String, String>? { val p = bx(x); val q = by(y); return board.space.lines.minByOrNull { away(it, p, q) }?.takeIf { away(it, p, q) < 18 / zoom }?.let { it.from to it.to } }
    private fun away(l: Board.Line, p: Float, q: Float): Float { val a = box(board.space[l.from]!!); val b = box(board.space[l.to]!!); val (x, y) = edge(a, b); val (u, v) = edge(b, a); val n = (u - x) * (u - x) + (v - y) * (v - y); val t = if (n == 0f) 0f else (((p - x) * (u - x) + (q - y) * (v - y)) / n).coerceIn(0f, 1f); return Math.hypot((p - x - t * (u - x)).toDouble(), (q - y - t * (v - y)).toDouble()).toFloat() }
    private fun zoomBy(k: Float, x: Float, y: Float) { val px = bx(x); val py = by(y); zoom = (zoom * k).coerceIn(LEAST, MOST); left = px - x / (zoom * d); top = py - y / (zoom * d); invalidate() }
    private val pinch = ScaleGestureDetector(app, object : ScaleGestureDetector.SimpleOnScaleGestureListener() { override fun onScale(g: ScaleGestureDetector): Boolean { held = null; zoomBy(g.scaleFactor, g.focusX, g.focusY); return true }; override fun onScaleEnd(g: ScaleGestureDetector) = keep() })
    private val touch = GestureDetector(app, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { held = if (zoom < .42f) null else cardAt(e.x, e.y)?.id; dx = 0f; dy = 0f; moved = false; return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean { if (pinch.isInProgress || b.pointerCount > 1) { held = null; left += x / (zoom * d); top += y / (zoom * d) } else if (held != null) { moved = true; dx -= x / (zoom * d); dy -= y / (zoom * d) } else { left += x / (zoom * d); top += y / (zoom * d) }; invalidate(); return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean { performClick(); val c = cardAt(e.x, e.y); if (zoom < .42f && c != null) { zoomBy(.8f / zoom, e.x, e.y); keep() } else board.touched(c?.id, lineAt(e.x, e.y)); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { if (cardAt(e.x, e.y) == null) { zoomBy(if (zoom < 1f) 1f / zoom else .5f, e.x, e.y); keep() }; return true } })
    override fun performClick() = super.performClick()
    override fun onTouchEvent(e: MotionEvent): Boolean { pinch.onTouchEvent(e); touch.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { val h = held; val c = h?.let { board.space[it] }; held = null; if (c != null && moved && e.actionMasked == MotionEvent.ACTION_UP) board.change(board.space.move(c.id, c.x + Math.round(dx), c.y + Math.round(dy))); dx = 0f; dy = 0f; moved = false; keep() }; return true }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean { if (e.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(e); val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL); val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL); if (e.metaState and KeyEvent.META_CTRL_ON != 0) zoomBy(if (v > 0) 1.15f else .87f, e.x, e.y) else { left += h * 48 / zoom; top -= v * 48 / zoom }; keep(); return true }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean { when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> left -= 60 / zoom; KeyEvent.KEYCODE_DPAD_RIGHT -> left += 60 / zoom; KeyEvent.KEYCODE_DPAD_UP -> top -= 60 / zoom; KeyEvent.KEYCODE_DPAD_DOWN -> top += 60 / zoom; KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> zoomBy(1.2f, width / 2f, height / 2f); KeyEvent.KEYCODE_MINUS -> zoomBy(.83f, width / 2f, height / 2f); KeyEvent.KEYCODE_0 -> fit(); else -> return super.onKeyDown(code, e) }; keep(); return true }
    private companion object { const val LEAST = .08f; const val MOST = 3f }
}
