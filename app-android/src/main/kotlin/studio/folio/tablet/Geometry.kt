package studio.folio.tablet

import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import folio.Point
import folio.Sample
import folio.Stroke
import folio.Tool
import folio.uid
import kotlin.math.*

internal const val RECENT_STROKES = 64
internal const val PAGE_WIDTH = 768f
internal const val PAGE_HEIGHT = 1024f

internal fun Stroke.world(p: Sample) = Point(p.x * scale + dx, p.y * scale + dy)

internal fun Stroke.bounds(): RectF {
    val rect = RectF()
    var empty = true
    fun add(x: Float, y: Float) {
        if (empty) rect.set(x, y, x, y) else rect.union(x, y)
        empty = false
    }
    for (path in outlines) if (path.size >= 3) for (p in path) add(p.x, p.y)
    if (empty) {
        for (p in samples) add(p.x, p.y)
        rect.inset(-width, -width)
    }
    rect.set(rect.left * scale + dx, rect.top * scale + dy, rect.right * scale + dx, rect.bottom * scale + dy)
    return rect
}

internal fun Collection<Stroke>.extent(): RectF = RectF().also { box ->
    for (s in this) box.union(s.bounds())
    box.inset(-8f, -8f)
}

// Bound both the number of buckets touched by a pathological stroke and the query cost at far zoom.
internal class InkIndex {
    private val cells = HashMap<Long, MutableList<Stroke>>()
    private val large = ArrayList<Stroke>()
    private val boxes = HashMap<String, RectF>()
    private val all = ArrayList<Stroke>()
    private val order = compareBy(Stroke::order, Stroke::id)
    private var lastViewport: RectF? = null
    private var visible = mutableListOf<Stroke>()
    val size get() = all.size
    fun boundsFor(s: Stroke): RectF = boxes.getValue(s.id)
    // Hardware display lists are recorded in world coordinates. Reserve a margin so
    // small pans and zooms can reuse the same ordered list, including its clip bounds.
    // Selection and eraser queries continue to use exact, unexpanded rectangles.
    private val area = RectF()
    fun drawingArea(view: RectF): RectF {
        if (!area.contains(view) || area.width() > view.width() * 2 || area.height() > view.height() * 2) {
            area.set(view)
            area.inset(-view.width() * .15f, -view.height() * .15f)
        }
        return area
    }
    private fun cell(x: Float) = floor(x / 160f).toInt()
    private inline fun traverse(r: RectF, use: (Long) -> Unit): Boolean {
        val right = cell(r.right)
        val left = cell(r.left)
        val top = cell(r.top)
        val bottom = cell(r.bottom)
        if (right.toLong() - left > 100 || bottom.toLong() - top > 100 ||
            (right.toLong() - left + 1) * (bottom.toLong() - top + 1) > 384) return false
        for (x in left..right) for (y in top..bottom) {
            use((x.toLong() shl 32) xor (y.toLong() and 0xffffffff))
        }
        return true
    }
    fun add(s: Stroke) {
        val box = s.bounds()
        all.add(s)
        boxes[s.id] = box
        lastViewport?.let { viewport ->
            if (RectF.intersects(viewport, box)) {
                if (visible.isEmpty() || order.compare(visible.last(), s) < 0) visible.add(s)
                else lastViewport = null
            }
        }
        if (!traverse(box) { cells.getOrPut(it) { arrayListOf() }.add(s) }) large.add(s)
    }
    // Insertion order is shared by all buckets, even when display order differs.
    fun removeLast(s: Stroke): Boolean {
        if (all.lastOrNull() !== s) return false
        val box = boxes.remove(s.id) ?: return false
        all.removeAt(all.lastIndex)
        if (!traverse(box) { key ->
            val bucket = cells.getValue(key)
            bucket.removeAt(bucket.lastIndex)
            if (bucket.isEmpty()) cells.remove(key)
        }) large.removeAt(large.lastIndex)
        lastViewport?.let {
            if (RectF.intersects(it, box)) {
                if (visible.lastOrNull() === s) visible.removeAt(visible.lastIndex)
                else lastViewport = null
            }
        }
        return true
    }

    fun visible(rect: RectF): List<Stroke> {
        if (rect == lastViewport) return visible
        val found = LinkedHashMap<String, Stroke>()
        fun collect(strokes: List<Stroke>?) {
            strokes?.forEach { s ->
                if (s.id !in found && RectF.intersects(boxes.getValue(s.id), rect)) found[s.id] = s
            }
        }
        if (traverse(rect) { collect(cells[it]) }) collect(large) else collect(all)
        lastViewport = RectF(rect)
        visible = found.values.toMutableList().apply { sortWith(order) }
        return visible
    }
}

/**
 * Cache immutable blocks as hardware display lists. Reuse the same prefix while a
 * page grows. A changing tail, selected strokes and pending wet ink stay dynamic.
 * Translation and zoom remain world transforms, never baked into exported paths.
 */
internal class DryCache {
    private val blocks = arrayListOf<android.graphics.RenderNode>()
    private val blockCosts = IntArray(192)
    private val step = RECENT_STROKES
    private val tail = arrayOfNulls<Outline>(step)
    private var previous: List<Stroke>? = null
    private var previousNight = false
    private var vertices = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    val held get() = blocks.size

    fun clear() {
        for (block in blocks) block.discardDisplayList()
        blocks.clear()
        tail.fill(null)
        previous = null
        vertices = 0
    }

    // Rewinding a shared Path for every stroke also forces the renderer to
    // process a new geometry generation each time. Keep the short, changing
    // tail stable between handoffs. A replacement may retain the same ID.
    private class Outline(val stroke: Stroke, val path: Path)
    fun drawRecent(c: Canvas, index: Int, s: Stroke, night: Boolean) {
        val slot = index % step
        val hit = tail[slot]
        val outline = if (hit?.stroke === s) hit.path else {
            if (s.outlines.isEmpty() || s.outlines.size > 32 || s.samples.size > 1024 ||
                s.outlines.sumOf { it.size } > 1024 || s.outlines.none { it.size >= 3 }) {
                trace(c, s, paint, path, night)
                return
            }
            Path().also {
                it.appendOutline(s)
                tail[slot] = Outline(s, it)
            }
        }
        trace(c, s, paint, path, night, outline)
    }

    // Trim immediately on removal, even if the next edit replaces the stroke
    // before another frame draws. A size check during draw would miss that case.
    fun trim() {
        val retained = (previous?.size ?: 0) / step
        while (blocks.size > retained) {
            val index = blocks.lastIndex
            vertices -= blockCosts[index]
            blocks.removeAt(index).discardDisplayList()
        }
    }

    fun draw(c: Canvas, strokes: List<Stroke>, night: Boolean, pending: Collection<String>, view: RectF): Int {
        if (!c.isHardwareAccelerated || strokes.size < step) return 0
        if (previous !== strokes || previousNight != night) {
            clear()
            previous = strokes
            previousNight = night
        }
        val startX = floor(view.left).toInt()
        val startY = floor(view.top).toInt()
        val endX = ceil(view.right).toInt()
        val endY = ceil(view.bottom).toInt()
        if (endX <= startX || endY <= startY) return 0
        while (blocks.size < blockCosts.size && (blocks.size + 1) * step <= strokes.size) {
            val from = blocks.size * step
            var cost = 0
            var blocked = false
            for (i in from until from + step) {
                val s = strokes[i]
                if (s.id in pending) { blocked = true; break }
                cost += s.outlines.sumOf { it.size } + s.samples.size
            }
            if (blocked || vertices + cost > 400_000) break
            blockCosts[blocks.size] = cost
            vertices += cost
            val block = android.graphics.RenderNode("Folio ink")
            block.setPosition(startX, startY, endX, endY)
            val recording = block.beginRecording()
            try {
                recording.translate(-startX.toFloat(), -startY.toFloat())
                for (i in from until from + step) trace(recording, strokes[i], paint, path, night)
            } finally { block.endRecording() }
            blocks.add(block)
        }
        if (blocks.any { !it.hasDisplayList() }) { clear(); return 0 }
        for (block in blocks) c.drawRenderNode(block)
        return blocks.size * step
    }
}

/**
 * Strokes finished since the page was last recorded, each in its own display list
 * with tight bounds. The page refers to these nodes from the start, so filling one
 * repaints that stroke's area and leaves the page, palette and header alone.
 * Every recording of the page draws all saved ink itself and empties them again.
 */
internal class FreshInk(capacity: Int = 96) {
    private val nodes = Array(capacity) { android.graphics.RenderNode("New ink") }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    var used = 0
        private set

    fun attach(c: Canvas) {
        for (i in 0 until used) nodes[i].discardDisplayList()
        used = 0
        for (node in nodes) c.drawRenderNode(node)
    }

    fun add(s: Stroke, box: RectF, night: Boolean): Boolean {
        if (used == nodes.size) return false
        val left = floor(box.left).toInt() - 2
        val top = floor(box.top).toInt() - 2
        val node = nodes[used]
        node.setPosition(left, top, ceil(box.right).toInt() + 2, ceil(box.bottom).toInt() + 2)
        val canvas = node.beginRecording()
        try {
            canvas.translate(-left.toFloat(), -top.toFloat())
            trace(canvas, s, paint, path, night)
        } finally { node.endRecording() }
        used++
        return true
    }
}

internal fun Path.appendOutline(s: Stroke) {
    for (line in s.outlines) {
        if (line.size < 3) continue
        moveTo(line.first().x, line.first().y)
        for (v in line) lineTo(v.x, v.y)
        close()
    }
}

internal fun trace(ctx: Canvas, s: Stroke, paint: Paint, path: Path, night: Boolean = false,
                   outline: Path? = null) {
    ctx.withSave {
        ctx.translate(s.dx, s.dy)
        ctx.scale(s.scale, s.scale)
        paint.color = paperInk(s.color, s.tool, night)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = s.width
        paint.style = Paint.Style.FILL
        if (outline != null) {
            ctx.drawPath(outline, paint)
        } else if (s.outlines.any { it.size >= 3 }) {
            path.rewind()
            path.appendOutline(s)
            ctx.drawPath(path, paint)
        } else if (s.samples.isNotEmpty() && s.samples.all { it.x == s.samples[0].x && it.y == s.samples[0].y }) {
            // A tap is a down and an up in one place. A path of no length is not sure to show.
            ctx.drawCircle(s.samples.first().x, s.samples.first().y, s.width / 2, paint)
        } else if (s.samples.isNotEmpty()) {
            paint.style = Paint.Style.STROKE
            path.rewind()
            path.moveTo(s.samples.first().x, s.samples.first().y)
            for (p in s.samples) path.lineTo(p.x, p.y)
            ctx.drawPath(path, paint)
        }
    }
}

// Dark paper has light handwriting. Keep its highlights translucent without
// changing the stored annotation, the original PDF or a light export.
internal fun paperInk(color: Int, tool: Tool, dark: Boolean): Int = when {
    !dark -> color
    tool == Tool.HIGHLIGHTER -> (color and 0xffffff) or (((color ushr 24) * 3 / 10) shl 24)
    else -> displayColor(color, true)
}

internal fun displayColor(color: Int, night: Boolean): Int {
    if (!night) return color
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color, hsv)
    hsv[1] *= .67f
    hsv[2] = max(.88f, hsv[2])
    // Very saturated navy and violet remain dark even at high HSV value.
    // Cap saturation for these hues to keep fine strokes legible over highlights.
    if (hsv[0] in 206f..295f) {
        hsv[1] = min(hsv[1], .33f)
        hsv[2] = max(hsv[2], .98f)
    }
    return android.graphics.Color.HSVToColor(color ushr 24, hsv)
}

private fun side(a: Point, b: Point, c: Point) =
    (b.x - a.x) * (c.y - a.y) - (c.x - a.x) * (b.y - a.y)

private fun Point.near(a: Point, b: Point, radius: Float): Boolean {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val t = (((x - a.x) * dx + (y - a.y) * dy) / max(.0000001f, dx * dx + dy * dy)).coerceIn(0f, 1f)
    val sx = x - (a.x + t * dx)
    val sy = y - (a.y + t * dy)
    return sx * sx + sy * sy <= radius * radius
}

internal fun Stroke.intersects(polygon: List<Point>): Boolean {
    if (samples.isEmpty() || polygon.isEmpty()) return false
    var a = world(samples.first())
    if (polygon.size < 3) return samples.indices.any { i ->
        polygon.first().near(world(samples[max(0, i - 1)]), world(samples[i]), 8 + width * scale / 2)
    }
    var inside = false
    var c = polygon.last()
    for (d in polygon) {
        if ((c.y > a.y) != (d.y > a.y) && a.x < (d.x - c.x) * (a.y - c.y) / (d.y - c.y) + c.x) inside = !inside
        c = d
    }
    if (inside) return true
    for (p in samples) {
        val b = world(p)
        c = polygon.last()
        for (d in polygon) {
            if (side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0 ||
                a.near(c, d, width * scale / 2)) return true
            c = d
        }
        a = b
    }
    return false
}

private fun blend(a: Sample, b: Sample, t: Float): Sample = Sample(
    a.x + t * (b.x - a.x), a.y + t * (b.y - a.y), a.ms + ((b.ms - a.ms) * t).toLong(),
    if (a.pressure != null && b.pressure != null) a.pressure!! + t * (b.pressure!! - a.pressure!!) else a.pressure,
    a.tilt, a.orientation
)

// Split sparse straight lines as well as dense handwriting. Splits retain local coordinates and
// transforms. Regenerate the filled path for a cut stroke instead of retaining stale outlines.
internal fun Stroke.cut(eraser: List<Point>, radius: Float, partial: Boolean): List<Stroke> {
    val threshold = radius + width * scale / 2
    val result = ArrayList<Stroke>()
    var changed = false
    val run = ArrayList<Sample>()
    fun emit() {
        if (run.isEmpty()) return
        val start = run.first().ms
        val fragment = copy(
            id = if (result.isEmpty()) id else uid(), samples = run.map { it.copy(ms = it.ms - start) },
            outlines = emptyList(), transcript = if (result.isEmpty()) transcript else ""
        )
        result += fragment.withOutline()
        run.clear()
    }
    for (i in samples.indices) {
        val p = samples[max(0, i - 1)]
        val q = samples[i]
        val count = ceil(hypot(q.x - p.x, q.y - p.y) * scale / threshold * 2).toInt().coerceIn(1, 4096)
        for (j in 1..count) {
            val s = if (j == count) q else blend(p, q, j.toFloat() / count)
            val v = world(s)
            if (eraser.indices.any { v.near(eraser[max(0, it - 1)], eraser[it], threshold) }) {
                if (!partial) return emptyList()
                changed = true
                emit()
            } else run.add(s)
        }
    }
    if (!changed) return listOf(this)
    emit()
    return result
}

/** The same ink for looking at on Folio's own surface: without a ground of its own, and light where that surface is dark. */
internal fun Collection<Stroke>.quote(dark: Boolean): Bitmap {
    val shown = if (dark) map { it.copy(color = paperInk(it.color, it.tool, true)) } else this
    return shown.raster(ground = android.graphics.Color.TRANSPARENT)
}
internal fun Collection<Stroke>.raster(box: RectF = extent(), ground: Int = android.graphics.Color.WHITE): Bitmap {
    require(box.width().isFinite() && box.height().isFinite() && !box.isEmpty)
    val ratio = min(3f, 2048f / max(box.width(), box.height()))
    val bitmap = createBitmap(max(1, ceil(box.width() * ratio).toInt()), max(1, ceil(box.height() * ratio).toInt()), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(ground)
    canvas.scale(ratio, ratio)
    canvas.translate(-box.left, -box.top)
    canvas.clipRect(box)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val path = Path()
    sortedWith(compareBy(Stroke::order, Stroke::id)).forEach {
        if (RectF.intersects(box, it.bounds())) trace(canvas, it, paint, path)
    }
    return bitmap
}

// Clip real filled geometry before serialization. A viewBox or SVG clip-path alone
// leaks out-of-frame writing to anyone inspecting the exported file.
internal fun Collection<Stroke>.frameSvg(box: RectF): String = buildString {
    require(box.width().isFinite() && box.height().isFinite() && !box.isEmpty)
    append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${box.width()} ${box.height()}">""")
    val mask = Path().apply { addRect(0f, 0f, box.width(), box.height(), Path.Direction.CW) }
    val shape = Path()
    val paint = Paint().apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    for (s in this@frameSvg.sortedWith(compareBy(Stroke::order, Stroke::id))) {
        if (!RectF.intersects(box, s.bounds())) continue
        shape.reset()
        if (s.outlines.any { it.size >= 3 }) {
            for (loop in s.outlines) {
                if (loop.size < 3) continue
                shape.moveTo(loop.first().x, loop.first().y)
                for (p in loop) shape.lineTo(p.x, p.y)
                shape.close()
            }
        } else {
            val start = s.samples.firstOrNull() ?: continue
            if (s.samples.size == 1) shape.addCircle(start.x, start.y, s.width / 2, Path.Direction.CW)
            else {
                val center = Path().apply {
                    moveTo(start.x, start.y)
                    for (p in s.samples) lineTo(p.x, p.y)
                }
                paint.strokeWidth = s.width
                check(paint.getFillPath(center, shape))
            }
        }
        shape.transform(Matrix().apply {
            setScale(s.scale, s.scale)
            postTranslate(s.dx - box.left, s.dy - box.top)
        })
        check(shape.op(mask, Path.Op.INTERSECT))
        if (shape.isEmpty) continue
        val rgb = (s.color and 0xffffff).toString(16).padStart(6, '0')
        val winding = if (shape.fillType == Path.FillType.EVEN_ODD) "evenodd" else "nonzero"
        append("""<path fill="#$rgb" fill-rule="$winding" opacity="${(s.color ushr 24) / 255f}" d=" """)
        val flat = shape.approximate(.04f)
        for (i in flat.indices step 3) {
            // Equal cumulative lengths separated by a move indicate distinct contours.
            append(if (i == 0) "M" else if (flat[i] == flat[i - 3]) "ZM" else "L")
            append(flat[i + 1].coerceIn(0f, box.width())).append(',')
            append(flat[i + 2].coerceIn(0f, box.height())).append(' ')
        }
        append("Z\"/>")
    }
    append("</svg>")
}

internal fun Collection<Stroke>.svg(): String = buildString {
    val box = extent()
    append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="${box.left} ${box.top} ${box.width()} ${box.height()}">""")
    for (s in this@svg) {
        val rgb = (s.color and 0xffffff).toString(16).padStart(6, '0')
        append("""<g transform="translate(${s.dx} ${s.dy}) scale(${s.scale})" opacity="${(s.color ushr 24) / 255f}" fill="#$rgb">""")
        if (s.outlines.any { it.size >= 3 }) {
            append("""<path d=" """)
            for (line in s.outlines) {
                if (line.size < 3) continue
                append("M")
                line.forEach { append("${it.x},${it.y} ") }
                append("Z")
            }
            append("\"/>")
        } else if (s.samples.size == 1) {
            val p = s.samples.first()
            append("""<circle cx="${p.x}" cy="${p.y}" r="${s.width / 2}"/>""")
        } else {
            append("""<polyline fill="none" stroke="#$rgb" stroke-width="${s.width}" stroke-linecap="round" stroke-linejoin="round" points=" """)
            s.samples.forEach { append("${it.x},${it.y} ") }
            append("\"/>")
        }
        append("</g>")
    }
    append("</svg>")
}
