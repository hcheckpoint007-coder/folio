package studio.folio.tablet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ListView
import androidx.core.graphics.createBitmap
import folio.Doc
import folio.Kind
import folio.Stroke
import folio.depth
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * F5: every page of a notebook or paper in one vertical scroll, for reading. It never takes ink, so no
 * stroke can cross from one page to the next: touching a page, with a finger or the pen, opens that page in
 * the normal page view. Only the pages on screen exist as views; their pictures are made on one
 * background thread and kept within a fixed amount of memory. Pages, their numbers and exports do not change.
 */
internal fun MainActivity.continuousView() {
    if (doc.kind == Kind.CANVAS || doc.pages < 2) { notice("This document has a single page."); return }
    saved {
        val shown = doc
        val ids = store.pageIds(shown)
        val list = PageList(this, shown) { index, done ->
            dismissThen(done) {
                // The notebook may have changed while it was read here: find the same sheet, not the same number.
                val now = doc
                val at = ids.getOrNull(index)?.let { store.pageIds(now).indexOf(it) }?.takeIf { it >= 0 } ?: index
                if (now.id == shown.id) { if (textMode) open(now, target = at) else gotoPage(at.coerceIn(0, now.pages - 1)) } else open(shown, target = index)
            }
        }
        val root = column()
        val bar = row().apply { setPadding(dp(10), dp(22), dp(24), dp(10)); gravity = android.view.Gravity.CENTER_VERTICAL }
        val place = label("", 14, colors.soft).apply { trimLine() }
        lateinit var close: () -> Unit; bar.mount(Ring(this, "Close continuous view", Sign.BACK) { close() }, dp(48), dp(48)); bar.mount(View(this), dp(8), 1)
        bar.mount(label(shown.title.ifBlank { "Untitled" }, 17, colors.ink, true).apply { trimLine(); androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }, 0, WRAP, 1f)
        bar.mount(place)
        root.setBackgroundColor(colors.desk)
        root.mount(bar, FILL)
        root.mount(list, FILL, 0, 1f)
        val panel = surfacePanel(root, false)
        close = { panel.dismiss() }
        list.panel = panel
        list.moved = { first, last -> place.text = if (first == last) "Page ${first + 1} of ${shown.pages}" else "Pages ${first + 1}\u2013${last + 1} of ${shown.pages}" }
        panel.setOnDismissListener { list.close() }
        pageList = list
        panel.show()
        list.start(page)
    }
}

private fun dismissThen(dismiss: () -> Unit, then: () -> Unit) { dismiss(); then() }

/** The list behind the continuous view. Android's own list gives recycling, TalkBack, keyboard and the fast scroller. */
internal class PageList(private val activity: MainActivity, private val doc: Doc, private val open: (Int, () -> Unit) -> Unit) : ListView(activity) {
    var panel: android.app.Dialog? = null
    var moved: (Int, Int) -> Unit = { _, _ -> }
    private val settings = activity.settings
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Folio continuous pages").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val ink: Map<Int, List<Stroke>> by lazy { doc.strokes.groupBy { it.page }.mapValues { (_, s) -> s.sortedWith(compareBy(Stroke::order, Stroke::id)) } }
    private var paper: PdfRenderer? = null
    private var heights = FloatArray(doc.pages) { doc.depth(it) }
    @Volatile private var wanted = IntRange.EMPTY
    @Volatile private var closed = false
    /** At most this much memory in page pictures, whatever the length of the document. */
    val budget = (Runtime.getRuntime().maxMemory() / 4).coerceIn(24L * 1024 * 1024, 96L * 1024 * 1024).toInt()
    private val pictures = object : LruCache<Int, Bitmap>(budget) { override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount }
    private val asked = HashSet<Int>()
    val heldBytes get() = pictures.size()
    var drawn = 0; private set
    private val gap = activity.dp(16)
    private var penPage = -1

    init {
        divider = null; dividerHeight = 0; isFastScrollEnabled = true; selector = android.graphics.Color.TRANSPARENT.let { android.graphics.drawable.ColorDrawable(it) }
        contentDescription = "All pages of ${doc.title.ifBlank { "this document" }}"
        setOnItemClickListener { _, _, index, _ -> show(index) }
        setOnScrollListener(object : OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) { if (visible > 0) { moved(first, first + visible - 1); want(first, first + visible - 1) } }
        })
    }

    /** Measures the pages of a PDF, which may all differ, then shows the list at `page`. */
    fun start(page: Int) = worker.execute {
        if (doc.kind == Kind.PDF) runCatching {
            val pdf = activity.store.blob(requireNotNull(doc.pdfHash)).openPaper()
            paper = pdf
            heights = FloatArray(doc.pages) { i -> if (i < pdf.pageCount) pdf.openPage(i).use { it.heightWorld() } else doc.depth(i) }
        }
        ink.size
        main.post { if (!closed) { adapter = Pages(); setSelection(page.coerceIn(0, doc.pages - 1)) } }
    }

    private var resting = false
    /** Nobody looks: the pictures go, and [refill] makes those on the screen again. */
    fun release() { resting = true; wanted = IntRange.EMPTY; pictures.evictAll(); (0 until childCount).forEach { getChildAt(it).invalidate() } }
    fun refill() { resting = false; if (childCount > 0) want(firstVisiblePosition, lastVisiblePosition) }

    /** Its thread has ended, and with it the renderer. */
    val ended get() = worker.isTerminated

    fun close() {
        if (closed) return
        closed = true; wanted = IntRange.EMPTY
        // The renderer is closed on its own thread, after any page it is drawing.
        worker.execute { runCatching { paper?.close() }; paper = null }
        worker.shutdown()
        pictures.evictAll()
        if (activity.pageList === this) activity.pageList = null
    }

    private fun show(index: Int) { if (!closed) open(index) { panel?.dismiss() } }

    // The pen belongs to writing. Here it neither scrolls nor draws: it opens the page it touched.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS && e.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER) return super.dispatchTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> penPage = pointToPosition(e.x.toInt(), e.y.toInt())
            MotionEvent.ACTION_UP -> if (penPage != INVALID_POSITION) { val at = penPage; penPage = -1; show(at) }
            MotionEvent.ACTION_CANCEL -> penPage = -1
        }
        return true
    }

    private val pageWidth get() = (width - 2 * gap).coerceIn(1, activity.dp(900))

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        // Turned or resized: pictures made for the old width would look soft.
        if (oldW != 0 && w != oldW) { pictures.evictAll(); post { if (childCount > 0) want(firstVisiblePosition, lastVisiblePosition) } }
    }

    private fun want(first: Int, last: Int) {
        if (closed || resting) return
        wanted = max(0, first - 1)..minOf(doc.pages - 1, last + 1)
        // What is on screen first, then one page either way.
        for (i in (first..last) + (first - 1) + (last + 1)) if (i in 0 until doc.pages && pictures[i] == null && asked.add(i)) {
            val w = pageWidth
            worker.execute {
                // A fast scroll passes many pages. Those that have gone by are not drawn at all.
                val picture = if (closed || i !in wanted) null else runCatching { picture(i, w) }.getOrNull()
                main.post {
                    asked.remove(i)
                    if (closed) return@post
                    if (picture != null && !resting) { drawn++; pictures.put(i, picture); (0 until childCount).map(::getChildAt).filterIsInstance<PageRow>().firstOrNull { it.index == i }?.invalidate() }
                    else if (i in wanted && childCount > 0) want(firstVisiblePosition, lastVisiblePosition)
                }
            }
        }
    }

    private fun picture(index: Int, width: Int): Bitmap {
        val height = heights[index]
        // A very long page is drawn smaller, never cut off or stretched.
        val scale = minOf(minOf(width, 1600) / PAGE_WIDTH, 6400f / height)
        val out = createBitmap((PAGE_WIDTH * scale).roundToInt(), (height * scale).roundToInt().coerceIn(1, 6400))
        val canvas = Canvas(out)
        canvas.drawColor(settings.paperColor(doc.kind))
        paper?.takeIf { index < it.pageCount }?.openPage(index)?.use { page ->
            val fit = out.width.toFloat() / page.width.coerceAtLeast(1)
            page.render(out, null, Matrix().apply { setScale(fit, fit) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
        canvas.scale(scale, scale)
        val box = RectF(0f, 0f, PAGE_WIDTH, height)
        settings.drawRuling(canvas, doc.kind, box, scale)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        for (e in doc.excerpts) if (e.page == index && e.sourceId == doc.id && e.hash == doc.pdfHash) for (r in e.rects) {
            val underline = e.style.equals("Underline", true)
            pen.color = if (underline) 0xc8b84c27.toInt() else 0x58faca2d
            canvas.drawRect(r.left * PAGE_WIDTH, if (underline) r.bottom * height - 3f else r.top * height, r.right * PAGE_WIDTH, r.bottom * height, pen)
        }
        val path = Path(); val night = settings.darkPaper(doc.kind)
        for (s in ink[index].orEmpty()) trace(canvas, s, pen, path, night)
        return out
    }

    private inner class Pages : BaseAdapter() {
        override fun getCount() = doc.pages
        override fun getItem(position: Int) = position
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = ((convertView as? PageRow) ?: PageRow(activity)).also {
            it.index = position
            it.contentDescription = "Page ${position + 1} of ${doc.pages}" + (ink[position]?.size ?: 0).let { n -> if (n == 0) "" else ", $n stroke${if (n == 1) "" else "s"}" } + ". Open to write"
            it.requestLayout(); it.invalidate()
        }
    }

    /** One page, as a sheet with space around it. Until its picture is ready it shows the empty paper. */
    private inner class PageRow(context: Context) : View(context) {
        var index = 0
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val area = RectF()
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            val sheet = (w - 2 * gap).coerceIn(1, activity.dp(900))
            setMeasuredDimension(w, (sheet * heights[index] / PAGE_WIDTH).roundToInt() + gap)
        }
        override fun onDraw(c: Canvas) {
            val sheet = pageWidth.toFloat(); val left = (width - sheet) / 2
            area.set(left, gap / 2f, left + sheet, height - gap / 2f)
            val picture = pictures[index]
            if (picture != null) { paint.color = -0x1000000; c.drawBitmap(picture, null, area, paint) }
            else { paint.color = settings.paperColor(doc.kind); c.drawRect(area, paint) }
        }
    }
}
