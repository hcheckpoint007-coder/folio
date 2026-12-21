package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import folio.Doc
import folio.work.MindMap
import kotlinx.serialization.json.Json
import java.io.File

/** A map drawn from the pages: drag to pan, pinch or the buttons to zoom, tap to choose, drag a branch onto another to move it, arrows to move by keyboard. */
internal class MapView(private val app: MainActivity, var root: MindMap.Node, private val moved: (String, String) -> Boolean, private val chose: (MindMap.Node?) -> Unit) : View(app) {
    var zoom = 1f; private var panX = 0f; private var panY = 0f
    var selected: String? = null; set(v) { field = v; chose(v?.let { MindMap.find(root, it) }); invalidate() }
    private val boxes = LinkedHashMap<String, RectF>()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG); private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val d = resources.displayMetrics.density
    init { isFocusable = true; isFocusableInTouchMode = true; contentDescription = "Mind map. Use the outline for a list of every branch." }

    private fun measure() {
        boxes.clear(); val col = 190 * d; val rowH = 30 * d
        for (a in MindMap.layout(root)) {
            ink.textSize = (if (a.depth == 0) 17 else if (a.depth == 1) 15 else 13) * d
            val w = ink.measureText(a.node.label.take(40)) + 16 * d; val cx = a.side * a.depth * col; val cy = a.row * rowH
            boxes[a.node.id] = RectF(cx - w / 2, cy - 11 * d, cx + w / 2, cy + 11 * d)
        }
    }
    override fun onDraw(c: Canvas) {
        measure(); c.save(); c.translate(width / 2f + panX, height / 2f + panY); c.scale(zoom, zoom)
        line.color = app.colors.rule; line.strokeWidth = 1.4f * d
        fun links(n: MindMap.Node) { val a = boxes[n.id] ?: return; for (k in n.children) { boxes[k.id]?.let { b -> c.drawLine(a.centerX(), a.centerY(), b.centerX(), b.centerY(), line) }; links(k) } }
        links(root)
        for ((id, r) in boxes) { val n = MindMap.find(root, id) ?: continue
            ink.color = if (id == selected) app.colors.accent else if (n.unheaded) app.colors.inset else app.colors.paper; c.drawRoundRect(r, 9 * d, 9 * d, ink)
            line.color = if (id == selected) app.colors.accent else app.colors.rule; c.drawRoundRect(r, 9 * d, 9 * d, line)
            ink.color = if (id == selected) app.colors.paper else if (n.unheaded) app.colors.soft else app.colors.ink
            ink.textSize = (if (id == "root") 17 else 14) * d; c.drawText(n.label.take(40), r.left + 8 * d, r.centerY() + 5 * d, ink) }
        dragging?.let { (_, x, y) -> ink.color = app.colors.accent; c.drawCircle(x, y, 6 * d, ink) }
        c.restore()
    }
    private fun at(x: Float, y: Float): String? { val mx = (x - width / 2f - panX) / zoom; val my = (y - height / 2f - panY) / zoom
        return boxes.entries.lastOrNull { it.value.contains(mx, my) }?.key }
    private val pinch = ScaleGestureDetector(app, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean { zoom = (zoom * g.scaleFactor).coerceIn(.25f, 3f); invalidate(); return true } })
    private var last = 0f to 0f; private var dragging: Triple<String, Float, Float>? = null; private var downAt = 0L; private var down: String? = null
    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e); if (pinch.isInProgress) { dragging = null; return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { last = e.x to e.y; downAt = e.eventTime; down = at(e.x, e.y); parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                val n = down
                if (n != null && n != "root" && (dragging != null || e.eventTime - downAt > 350)) dragging = Triple(n, (e.x - width / 2f - panX) / zoom, (e.y - height / 2f - panY) / zoom)
                else { panX += e.x - last.first; panY += e.y - last.second }
                last = e.x to e.y; invalidate() }
            MotionEvent.ACTION_UP -> { val drag = dragging; dragging = null
                if (drag != null) { at(e.x, e.y)?.takeIf { it != drag.first }?.let { to -> if (moved(drag.first, to)) selected = drag.first } }
                else if (e.eventTime - downAt < 300) selected = at(e.x, e.y)
                invalidate() }
        }
        return true
    }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val id = selected ?: return super.onKeyDown(code, e)
        val way = when { code == KeyEvent.KEYCODE_DPAD_UP && e.isAltPressed -> MindMap.Way.UP; code == KeyEvent.KEYCODE_DPAD_DOWN && e.isAltPressed -> MindMap.Way.DOWN
            code == KeyEvent.KEYCODE_TAB && e.isShiftPressed -> MindMap.Way.OUT; code == KeyEvent.KEYCODE_TAB -> MindMap.Way.IN; else -> null }
        if (way != null) { app.mapStep(id, way); return true }
        val order = MindMap.outline(root).map { it.second.id }; val i = order.indexOf(id)
        when (code) { KeyEvent.KEYCODE_DPAD_DOWN -> selected = order.getOrNull(i + 1) ?: id; KeyEvent.KEYCODE_DPAD_UP -> selected = order.getOrNull(i - 1) ?: id
            KeyEvent.KEYCODE_ENTER -> app.mapOpen(id); else -> return super.onKeyDown(code, e) }
        return true
    }
}

private val mapJson = Json { ignoreUnknownKeys = true }
private var mapState: MapState? = null
private class MapState(val source: Doc, var root: MindMap.Node, val file: File, val undo: ArrayDeque<MindMap.Node> = ArrayDeque(), var view: MapView? = null, var outline: LinearLayout? = null, var refresh: () -> Unit = {})

/** Mind map without a model: from the headings and bookmarks, rearranged as the person left it, every branch opening its page. */
internal fun MainActivity.mindMapOffline(source: Doc = doc) {
    val file = File(store.root, "maps/${source.id}.json")
    val built = MindMap.build(source.title, source.pageWords(), source.pageIds, source.bookmarks)
    val (root, missing) = runCatching { mapJson.decodeFromString(MindMap.Edits.serializer(), file.readText()) }.getOrNull()?.let { MindMap.restore(built, it) } ?: (built to emptyList())
    if (root.children.isEmpty()) return notice("This note has no pages to map yet.")
    val st = MapState(source, root, file); mapState = st
    val box = column(); val chosen = label("Tap a branch to choose it. Hold and drag it onto another to move it.", 12, colors.soft)
    val view = MapView(this, root, { id, to -> mapMove(id, to) }) { n -> chosen.text = n?.let { "${it.label}" + (it.page?.let { p -> " · page ${p + 1}" } ?: "") + "  ·  Enter or Open goes there" } ?: "Nothing chosen" }
    st.view = view
    val outline = column(); st.outline = outline
    st.refresh = { view.root = st.root; view.invalidate(); outline.removeAllViews()
        for ((depth, n) in MindMap.outline(st.root).drop(1)) outline.mount(row().apply {
            mount(android.view.View(this@mindMapOffline), dp(16 * (depth - 1)), 1)
            mount(button(n.label.take(50) + (n.page?.let { " · p. ${it + 1}" } ?: "")) { mapOpen(n.id) }.apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL; contentDescription = "Level $depth, ${n.label}, open" }, 0, WRAP, 1f)
            mount(button("↑") { mapStep(n.id, MindMap.Way.UP) }.apply { contentDescription = "Move ${n.label} up" })
            mount(button("↓") { mapStep(n.id, MindMap.Way.DOWN) }.apply { contentDescription = "Move ${n.label} down" })
            mount(button("→") { mapStep(n.id, MindMap.Way.IN) }.apply { contentDescription = "Move ${n.label} in" })
            mount(button("←") { mapStep(n.id, MindMap.Way.OUT) }.apply { contentDescription = "Move ${n.label} out" })
        }, FILL) }
    if (missing.isNotEmpty()) box.mount(label("${missing.size} branch${if (missing.size == 1) " you placed is" else "es you placed are"} no longer in the note, so not shown.", 12, colors.accent), FILL)
    box.mount(row().apply {
        mount(button("Zoom out") { view.zoom = (view.zoom / 1.25f).coerceAtLeast(.25f); view.invalidate() })
        mount(button("Zoom in") { view.zoom = (view.zoom * 1.25f).coerceAtMost(3f); view.invalidate() })
        mount(button("Open") { view.selected?.let(::mapOpen) ?: notice("Choose a branch first.") })
        mount(button("Undo") { st.undo.removeLastOrNull()?.let { st.root = it; mapSave(); st.refresh() } ?: notice("Nothing to undo.") })
    }, FILL)
    box.mount(view, FILL, dp(420)); box.mount(chosen, FILL)
    box.mount(label("Outline", Scale.CAPTION, colors.soft), FILL); box.mount(outline, FILL)
    st.refresh()
    dialog("Mind map · ${source.title}", ScrollView(this).apply { addView(box) }).setOnDismissListener { if (mapState === st) mapState = null }
    view.requestFocus()
}
private fun MainActivity.mapSave() { val st = mapState ?: return
    runCatching { st.file.parentFile?.mkdirs(); val tmp = File(st.file.path + ".new"); tmp.writeText(mapJson.encodeToString(MindMap.Edits.serializer(), MindMap.edits(st.root))); if (!tmp.renameTo(st.file)) { st.file.delete(); tmp.renameTo(st.file) } } }
internal fun MainActivity.mapMove(id: String, to: String): Boolean { val st = mapState ?: return false; val before = MindMap.copy(st.root)
    if (!MindMap.move(st.root, id, to)) { notice("A branch cannot go inside itself."); return false }
    st.undo += before; mapSave(); st.refresh(); return true }
internal fun MainActivity.mapStep(id: String, way: MindMap.Way) { val st = mapState ?: return; val before = MindMap.copy(st.root)
    if (MindMap.step(st.root, id, way)) { st.undo += before; mapSave(); st.refresh(); st.view?.selected = id } }
/** Opens the page a branch came from, found by the page's own id, so it is right even after the pages were reordered. */
internal fun MainActivity.mapOpen(id: String) { val st = mapState ?: return; val n = MindMap.find(st.root, id) ?: return
    val now = store.get(st.source.id) ?: return notice("This note is no longer here.")
    val page = n.pageId?.let { pid -> now.pageIds.indexOf(pid).takeIf { it >= 0 } } ?: n.page ?: 0
    sheets.toList().forEach { it.dismiss() }; open(now, target = page) }
