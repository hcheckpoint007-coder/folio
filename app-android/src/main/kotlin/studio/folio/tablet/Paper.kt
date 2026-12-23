package studio.folio.tablet

import androidx.core.graphics.createBitmap
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import folio.*
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import kotlin.math.*

internal fun File.openPaper() = PdfRenderer(ParcelFileDescriptor.open(this, ParcelFileDescriptor.MODE_READ_ONLY))

internal fun PdfRenderer.Page.heightWorld(): Float = PAGE_WIDTH * height / width.coerceAtLeast(1)

internal fun PdfRenderer.Page.readText(): String =
    if (Build.VERSION.SDK_INT >= 35) textContents.joinToString("\n") { it.text } else ""

internal fun PdfRenderer.Page.passage(doc: Doc, region: Rect): Excerpt {
    val pageText = doc.pageText.getOrNull(index).orEmpty()
    val selection = if (Build.VERSION.SDK_INT >= 35) {
        fun boundary(x: Float, y: Float) =
            SelectionBoundary(android.graphics.Point((x * width).toInt(), (y * height).toInt()))
        runCatching {
            selectContent(boundary(region.left, region.top), boundary(region.right, region.bottom))
                ?.selectedTextContents.orEmpty()
        }.getOrDefault(emptyList())
    } else emptyList()
    val quote = if (Build.VERSION.SDK_INT >= 35) selection.joinToString("\n") { it.text } else ""
    val rects = if (Build.VERSION.SDK_INT >= 35) selection.flatMap { it.bounds }.map {
        Rect((it.left / width).coerceIn(0f, 1f), (it.top / height).coerceIn(0f, 1f),
            (it.right / width).coerceIn(0f, 1f), (it.bottom / height).coerceIn(0f, 1f))
    }.filter { it.left < it.right && it.top < it.bottom } else emptyList()
    val offset = if (quote.isBlank()) -1 else pageText.indexOf(quote)
    val context = if (offset == -1) "" else pageText.substring(max(0, offset - 96), min(pageText.length, offset + quote.length + 96))
    return Excerpt(sourceId = doc.id, hash = requireNotNull(doc.pdfHash), page = index,
        label = (index + 1).toString(), rects = rects.ifEmpty { listOf(region) }, quote = quote, context = context)
}

/** The lines whose middle lies inside a box drawn on the page, whatever order the file keeps its words in. */
internal fun PdfRenderer.Page.boxed(doc: Doc, region: Rect): Excerpt {
    val lines = doc.pageText.getOrNull(index).orEmpty().ifBlank { readText() }.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val inside = lines.distinct().flatMap { line ->
        find(line).filter { (it.left + it.right) / 2 in region.left..region.right && (it.top + it.bottom) / 2 in region.top..region.bottom }.map { line to it }
    }.sortedWith(compareBy({ it.second.top }, { it.second.left }))
    if (inside.isEmpty()) return passage(doc, region)
    return Excerpt(sourceId = doc.id, hash = requireNotNull(doc.pdfHash), page = index, label = (index + 1).toString(),
        rects = inside.map { it.second }, quote = inside.joinToString("\n") { it.first })
}

internal fun PdfRenderer.Page.find(query: String): List<Rect> {
    if (Build.VERSION.SDK_INT < 35 || query.isBlank()) return emptyList()
    return searchText(query).flatMap { result ->
        result.bounds.map { Rect(it.left / width, it.top / height, it.right / width, it.bottom / height) }
    }
}

internal fun PdfRenderer.Page.thumbnail(): Bitmap {
    val ratio = min(170f / width, 224f / height)
    return createBitmap(max(1, (width * ratio).toInt()), max(1, (height * ratio).toInt()), Bitmap.Config.ARGB_8888).also {
        it.eraseColor(android.graphics.Color.WHITE)
        render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    }
}

/** Each pane requests at most one tile at a time on a serial worker. Select a
 * resolution whose visible set fits the byte budget, even on high-density tablets. */
internal class PdfTiles(
    private val file: File, private val index: Int, private val worker: ExecutorService,
    private val surface: InkPage, private val failed: () -> Unit
) {
    private data class Tile(val level: Int, val x: Int, val y: Int)
    private val cache = object : LruCache<Tile, Bitmap>(22 * 1024 * 1024) {
        override fun sizeOf(key: Tile, value: Bitmap): Int = value.allocationByteCount
    }
    private var renderer: PdfRenderer? = null
    private var page: PdfRenderer.Page? = null
    private val main = Handler(Looper.getMainLooper())
    private var height = 0f
    private var waiting = false
    private var overview: Bitmap? = null
    @Volatile private var closed = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun open(ready: (Float) -> Unit) {
        worker.execute {
            try {
                renderer = file.openPaper()
                val p = requireNotNull(renderer).openPage(index)
                page = p
                val h = p.heightWorld()
                main.post {
                    if (!closed) {
                        height = h
                        ready(h)
                    }
                }
            } catch (_: Exception) {
                main.post { if (!closed) failed() }
            }
        }
    }

    fun draw(c: Canvas, viewport: RectF, zoom: Float) {
        if (closed || height == 0f || !viewport.intersect(0f, 0f, PAGE_WIDTH, height)) return
        resting = false
        var level = ceil(log2(zoom)).toInt().coerceIn(-2, 5)
        while (level > -2) {
            val tileWidth = 512f / 2f.pow(level)
            val cols = ceil(viewport.right / tileWidth) - floor(viewport.left / tileWidth)
            val rows = ceil(viewport.bottom / tileWidth) - floor(viewport.top / tileWidth)
            if (rows * cols <= 18f) break
            level--
        }
        val ratio = 2f.pow(level)
        val span = 512f / ratio
        var needed: Tile? = null
        val right = min(ceil(PAGE_WIDTH / span).toInt(), ceil(viewport.right / span).toInt())
        val bottom = min(ceil(height / span).toInt(), ceil(viewport.bottom / span).toInt())
        val columns = (viewport.left / span).toInt() until right
        val lines = (viewport.top / span).toInt() until bottom
        val ready = cache.snapshot()
        if (lines.any { y -> columns.any { x -> Tile(level, x, y) !in ready } }) {
            // Zooming changes the tile size. Show the sharpest earlier copy until each tile arrives.
            overview?.let { c.drawBitmap(it, null, RectF(0f, 0f, PAGE_WIDTH, height), paint) }
            for ((tile, image) in ready.entries.filter { it.key.level != level }.sortedBy { it.key.level }) {
                val old = 512f / 2f.pow(tile.level)
                c.drawBitmap(image, null, RectF(tile.x * old, tile.y * old, (tile.x + 1) * old, (tile.y + 1) * old), paint)
            }
        }
        for (y in lines) {
            for (x in columns) {
                val tile = Tile(level, x, y)
                val image = cache.get(tile)
                if (image == null) {
                    if (needed == null) needed = tile
                } else c.drawBitmap(image, null, RectF(x * span, y * span, (x + 1) * span, (y + 1) * span), paint)
            }
        }
        if (needed == null && overview == null && !waiting) return requestOverview()
        // Decode one row just below the visible page while the reader is stationary.
        // Restrict prefetch to remaining slots so a large display never evicts live tiles.
        if (needed == null && bottom * span < height) {
            for (x in (viewport.left / span).toInt() until min(right, (viewport.left / span).toInt() + 3)) {
                val tile = Tile(level, x, bottom)
                if (cache.get(tile) == null) { needed = tile; break }
            }
        }
        if (!waiting && needed != null) request(needed, ratio)
    }

    private fun request(tile: Tile, ratio: Float) = render(512, 512, ratio, tile.x * 512f, tile.y * 512f) { if (!resting) cache.put(tile, it) }

    // One small copy of the whole page, at most about 3 MB, rendered after the visible tiles.
    private fun requestOverview() {
        val ratio = min(640f / PAGE_WIDTH, 1200f / height)
        render(max(1, (PAGE_WIDTH * ratio).toInt()), max(1, (height * ratio).toInt()), ratio, 0f, 0f) { overview = it }
    }

    private fun render(w: Int, h: Int, ratio: Float, left: Float, top: Float, keep: (Bitmap) -> Unit) {
        waiting = true
        worker.execute {
            if (closed) return@execute
            try {
                val p = requireNotNull(page)
                val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                val matrix = Matrix().apply {
                    setScale(PAGE_WIDTH * ratio / p.width, PAGE_WIDTH * ratio / p.width)
                    postTranslate(-left, -top)
                }
                p.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                main.post {
                    if (!closed) {
                        keep(bitmap)
                        waiting = false
                        surface.redraw()
                    }
                }
            } catch (_: Exception) { main.post { if (!closed) failed() } }
            catch (_: OutOfMemoryError) { main.post { if (!closed) failed() } }
        }
    }

    val heldBytes get() = cache.size()
    val hasOverview get() = overview != null

    /** Nobody looks: only the small copy of the page stays. Drawing asks for the tiles again and shows that copy until they come. */
    fun release() {
        if (overview == null) return
        resting = true
        cache.evictAll()
        // The last drawing still holds the tiles. This one replaces it when the page is seen again.
        surface.redraw()
    }
    private var resting = false

    fun close() {
        if (closed) return
        closed = true
        cache.evictAll()
        worker.execute {
            page?.close()
            renderer?.close()
        }
    }
}

internal fun PenSettings.paperSnapshot() = PenSettings().also {
    it.paperTone = paperTone
    it.night = night
    it.paperRule = paperRule
    it.ruleSpacing = ruleSpacing
}

// Shared page-space overlays for the page strip, export preview and PDF copy.
// Only the page strip adapts ink for viewing on dark paper.
private fun Canvas.drawContents(
    doc: Doc, index: Int, height: Float, paper: PenSettings?, adaptInk: Boolean, strokes: List<Stroke>
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (doc.kind != Kind.PDF) {
        drawColor(paper?.paperColor(doc.kind) ?: android.graphics.Color.WHITE)
        paper?.drawRuling(this, doc.kind, RectF(0f, 0f, PAGE_WIDTH, height), 1f)
    }
    for (e in doc.excerpts) if (e.page == index && e.hash == doc.pdfHash && e.sourceId == doc.id) {
        for (r in e.rects) {
            val underline = e.style.equals("Underline", true)
            paint.color = if (underline) 0xc8b84c27.toInt() else 0x58faca2d
            drawRect(r.left * PAGE_WIDTH, if (underline) r.bottom * height - 2f else r.top * height,
                r.right * PAGE_WIDTH, r.bottom * height, paint)
        }
    }
    val path = android.graphics.Path()
    val night = adaptInk && paper?.darkPaper(doc.kind) == true
    strokes.sortedWith(compareBy(Stroke::order, Stroke::id)).forEach { trace(this, it, paint, path, night) }
}

internal fun pagePreview(
    file: File?, value: Doc, index: Int, paper: PenSettings?, adaptInk: Boolean = false
): Bitmap {
    val bitmap = file?.openPaper()?.use { pdf ->
        pdf.openPage(index).use { it.thumbnail() }
    } ?: createBitmap(288, 384)
    Canvas(bitmap).apply {
        val scale = bitmap.width / PAGE_WIDTH
        scale(scale, scale)
        drawContents(value, index, bitmap.height / scale, paper, adaptInk, value.strokes.filter { it.page == index })
    }
    return bitmap
}

/** The pages from [first] on do not fit in memory together. The first [fits] of them do. */
internal class CopyTooLong(val first: Int, val fits: Int) : Exception()

/** An eighth of this device's memory, within limits: what the page pictures of one PDF copy may take together. */
internal fun copyRoom(): Long {
    val memory = Os.sysconf(OsConstants._SC_PHYS_PAGES) * Os.sysconf(OsConstants._SC_PAGESIZE)
    return (memory / 8).coerceIn(256L * 1024 * 1024, 768L * 1024 * 1024)
}

private fun copyRatio(w: Int, h: Int) = min(2f, 2400f / max(w, h))

/**
 * Flatten only the selected source pages. Rasterize PDF backgrounds, retain vector ink.
 * Android holds the picture of every page until the whole copy is written. When they would take more than [room]
 * nothing is drawn or written, and [CopyTooLong] says how many pages fit. Pages are never made less sharp for it.
 */
internal fun flatten(
    file: File?, value: Doc, output: OutputStream,
    range: IntRange = 0 until value.pages, paper: PenSettings? = null, room: Long = copyRoom()
) {
    require(!range.isEmpty() && range.first >= 0 && range.last < value.pages)
    require(value.kind != Kind.PDF || file != null)
    val byPage = value.strokes.groupBy(Stroke::page)
    file?.openPaper().use { pdf ->
        if (pdf != null) {
            var needed = 0L
            for (index in range) {
                needed += pdf.openPage(index).use { p ->
                    val ratio = copyRatio(p.width, p.height)
                    4L * max(1, (p.width * ratio).toInt()) * max(1, (p.height * ratio).toInt())
                }
                if (needed > room) throw CopyTooLong(range.first, index - range.first)
            }
        }
        val out = android.graphics.pdf.PdfDocument()
        try {
            var count = 0
            for (index in range) {
                if (value.kind == Kind.NOTE && pdf == null) {
                    // A long page is printed on as many sheets as it needs, divided between lines of writing.
                    for (sheet in value.sheets(index)) {
                        val page = out.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(PAGE_WIDTH.toInt(), PAGE_HEIGHT.toInt(), ++count).create())
                        try {
                            page.canvas.translate(0f, -sheet.start); page.canvas.clipRect(0f, sheet.start, PAGE_WIDTH, sheet.start + PAGE_HEIGHT)
                            page.canvas.drawContents(value, index, sheet.start + PAGE_HEIGHT, paper, false, value.inkOn(index, sheet))
                        } finally { out.finishPage(page) }
                    }
                    continue
                }
                pdf?.openPage(index).use { p ->
                    val w = p?.width ?: PAGE_WIDTH.toInt()
                    val h = p?.height ?: PAGE_HEIGHT.toInt()
                    val page = out.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(w, h, ++count).create())
                    try {
                        val canvas = page.canvas
                        if (p != null) {
                            val ratio = copyRatio(w, h)
                            val image = createBitmap(max(1, (w * ratio).toInt()), max(1, (h * ratio).toInt()))
                            image.eraseColor(android.graphics.Color.WHITE)
                            p.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            canvas.drawBitmap(image, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), null)
                        }
                        canvas.scale(w / PAGE_WIDTH, w / PAGE_WIDTH)
                        canvas.drawContents(value, index, PAGE_WIDTH * h / w, paper, false, byPage[index].orEmpty())
                    } finally {
                        out.finishPage(page)
                    }
                }
            }
            out.writeTo(output)
        } finally { out.close() }
    }
}

/** Crop to the bounding box and mask all gaps between the selected page rectangles. */
internal fun PdfRenderer.Page.selectedImage(regions: List<Rect>): Bitmap {
    require(regions.isNotEmpty() && regions.size <= 4096)
    val box = RectF()
    for (r in regions) box.union(r.left*width,r.top*height,r.right*width,r.bottom*height)
    require(box.width()>0 && box.height()>0)
    val scale = min(4f,1280f / max(box.width(),box.height()))
    val image = createBitmap(max(1,ceil(box.width()*scale).toInt()),
        max(1,ceil(box.height()*scale).toInt()),Bitmap.Config.ARGB_8888)
    image.eraseColor(android.graphics.Color.WHITE)
    val transform = Matrix().apply { setTranslate(-box.left,-box.top); postScale(scale,scale) }
    render(image,null,transform,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    val path = android.graphics.Path()
    for (r in regions) path.addRect((r.left*width-box.left)*scale,(r.top*height-box.top)*scale,
        (r.right*width-box.left)*scale,(r.bottom*height-box.top)*scale,android.graphics.Path.Direction.CW)
    Canvas(image).apply {
        clipOutPath(path)
        drawColor(android.graphics.Color.WHITE)
    }
    return image
}
