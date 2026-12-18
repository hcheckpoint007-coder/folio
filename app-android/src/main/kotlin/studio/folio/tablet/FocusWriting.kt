package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.content.edit
import folio.Doc
import folio.Kind
import folio.PageEdit
import folio.ink.FocusStrip
import folio.ink.box
import kotlin.math.max

/**
 * The focus writing strip: a magnified band at the bottom of the screen showing one area of a line,
 * with that area outlined on the page. Pen input in the strip is mapped into the page and handed to
 * the page itself, so the page's own stroke stream, palm rejection, brush, live ink, saving and undo
 * apply unchanged. The strip only previews the contact under way and moves between contacts.
 */
internal class FocusStripView(private val host: MainActivity, startTop: Float? = null) : FrameLayout(host) {
    private val addPage: android.widget.TextView = host.button("Add a page") { addPageAndContinue() }.apply {
        visibility = View.GONE
        contentDescription = "This is the last line. Add a page and continue writing on it"
    }
    var window: FocusStrip.Window
    var auto = host.prefs.getBoolean("focusAuto", true)
    private val page: FocusStrip.Page
    private var picture: Bitmap? = null
    private var pictureOf: Any? = null
    private val preview = Path()
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG)
    private val toPage = Matrix()
    private var writing = false
    private var pendingAdvance: FocusStrip.Window? = null
    val target = TargetView()
    private val strip = Surface()

    init {
        val doc = host.doc
        val height: Float? = if (doc.kind == Kind.CANVAS) null else host.pageHeight
        page = FocusStrip.Page(left = 32f, right = PAGE_WIDTH - 32f, height = height,
            spacing = host.settings.ruleSpacing.coerceIn(16, 96).toFloat() * 1.5f)
        val visible = host.sheet.visibleBox()
        window = FocusStrip.start(page, startTop ?: max(visible.top + visible.height() * .3f, 48f), 220f)
        addView(strip, LayoutParams(FILL, FILL))
        val controls = host.column().apply {
            setPadding(host.dp(4), host.dp(4), host.dp(4), host.dp(4))
            mount(host.button("Next line") { nextLine() })
            lateinit var toggle: android.widget.TextView
            fun said() = if (auto) "Next line automatically: on" else "Next line automatically: off"
            toggle = host.button(said()) {
                auto = !auto
                host.prefs.edit { putBoolean("focusAuto", auto) }
                toggle.text = said()
                androidx.core.view.ViewCompat.setStateDescription(toggle, if (auto) "On" else "Off")
            }
            androidx.core.view.ViewCompat.setStateDescription(toggle, if (auto) "On" else "Off")
            toggle.maxWidth = host.dp(170)
            mount(toggle)
            mount(addPage)
            mount(host.button("Close") { if (!writing) host.closeFocusStrip() })
        }
        val left = host.prefs.getBoolean("focusControlsLeft", false)
        addView(controls, LayoutParams(WRAP, FILL, if (left) Gravity.START else Gravity.END))
        strip.setPadding(if (left) host.dp(180) else 0, 0, if (left) 0 else host.dp(180), 0)
        background = host.round(host.colors.surface, 18, host.colors.rule)
        elevation = host.dp(8).toFloat()
        accessibilityPaneTitle = "Focus writing"
        contentDescription = "Focus writing. Write in this strip. Your ink appears in the outlined area of the page."
    }

    private fun stripWidth() = (strip.width - strip.paddingLeft - strip.paddingRight).toFloat()

    private val opened = host.doc.id to host.page

    fun refresh() {
        // The strip belongs to one page of one note.
        if (host.doc.id to host.page != opened) { post { host.closeFocusStrip() }; return }
        pictureOf = null; strip.invalidate(); target.invalidate()
    }

    /** Shows the starting area on the page. */
    fun begin() = move(window)

    private fun move(next: FocusStrip.Window) {
        window = next
        val visible = host.sheet.visibleBox()
        // Keep the outlined area on screen; the page scrolls rather than the strip losing its target.
        if (!visible.contains(RectF(next.left, next.top, next.right, next.bottom))) host.sheet.focus(
            RectF(next.left - 40f, next.top - 120f, next.right + 40f, next.bottom + 240f))
        refresh()
    }

    fun nextLine() {
        if (writing) return
        val step = FocusStrip.nextLine(window, page)
        if (step.step == FocusStrip.Step.PAGE_END) askForPage() else move(step.window)
    }

    /** At the last line: offer a page inside the strip, never a dialog over the next pen-down. */
    private fun askForPage() {
        if (host.doc.kind == Kind.CANVAS) return
        addPage.visibility = View.VISIBLE
        addPage.announceForAccessibility("This is the last line. Add a page is available.")
    }

    private fun addPageAndContinue() {
        val source = host.doc
        val at = host.page
        addPage.visibility = View.GONE
        if (writing || host.sheet.inputActive) return
        // changePage opens the new page itself; the strip then reopens at its top.
        host.changePage(source, at, PageEdit.INSERT, at + 1)
        host.panel.post { if (host.page == at + 1) host.openFocusStrip(top = 48f) }
    }

    /** After a stroke is saved. Applied only once no contact is under way. */
    fun saved(before: Doc, after: Doc) {
        refresh()
        val known = before.strokes.mapTo(HashSet()) { it.id }
        val added = after.strokes.filter { it.id !in known && it.page == host.page }
        val written = added.mapNotNull { it.box() }.reduceOrNull { a, b -> a.union(b) } ?: return
        val earlier = before.strokes.filter { it.page == host.page }.mapNotNull { it.box() }
            .filter { it.bottom > window.top && it.top < window.bottom && it.left < window.right && it.right > window.left }
            .maxOfOrNull { it.right }
        val step = FocusStrip.afterContact(window, written, earlier, page, auto)
        when (step.step) {
            FocusStrip.Step.STAY -> pendingAdvance = null
            FocusStrip.Step.PAGE_END -> if (addPage.visibility != View.VISIBLE) askForPage()
            else -> if (writing || host.sheet.inputActive) pendingAdvance = step.window else move(step.window)
        }
    }

    inner class Surface : View(host) {
        init { isFocusable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

        override fun onDraw(canvas: Canvas) {
            val w = stripWidth()
            if (w <= 0f) return
            val scale = w / window.width
            canvas.save()
            canvas.translate(paddingLeft.toFloat(), 0f)
            canvas.drawColor(if (host.settings.night) 0xff22241f.toInt() else 0xfffffefa.toInt())
            val key = Triple(host.doc, window, w)
            if (pictureOf != key) {
                picture?.recycle()
                val area = RectF(window.left, window.top - window.height * .35f, window.right,
                    window.top - window.height * .35f + height / scale)
                val strokes = host.doc.strokes.filter { it.page == host.page }
                picture = if (strokes.isEmpty()) null else runCatching { strokes.raster(area) }.getOrNull()
                pictureOf = key
            }
            picture?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, w, height.toFloat()), null) }
            // The writing line.
            frame.color = host.colors.rule; frame.strokeWidth = 1f
            val base = window.height * .35f * scale + window.height * scale * .8f
            canvas.drawLine(0f, base, w, base, frame)
            if (picture == null && preview.isEmpty) {
                frame.color = host.colors.soft; frame.textSize = host.dp(15).toFloat()
                canvas.drawText("Write here. The ink goes into the outlined area of the page.", host.dp(16).toFloat(), base - host.dp(12), frame)
            }
            previewPaint.color = host.settings.preset.color
            previewPaint.strokeWidth = max(1.5f, host.settings.preset.width * scale * .6f)
            canvas.drawPath(preview, previewPaint)
            canvas.restore()
        }

        private var penId = -1
        private var penDown = 0L

        /**
         * Forwards only the pen, as a single-pointer stream of its own, to the page. A palm or finger
         * on the strip is never forwarded and never ends the pen's stroke; the pen is followed by its
         * pointer id, whichever index it has and whether it landed first or after a palm.
         */
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val action = e.actionMasked
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                val i = e.actionIndex
                val tool = e.getToolType(i)
                if (penId < 0 && (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER)) {
                    if (stripWidth() <= 0f) return true
                    penId = e.getPointerId(i)
                    penDown = e.eventTime
                    writing = true
                    pendingAdvance = null
                    if (action == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e)
                    else if (android.os.Build.VERSION.SDK_INT >= 30) requestUnbufferedDispatch(android.view.InputDevice.SOURCE_CLASS_POINTER)
                    preview.reset(); preview.moveTo(e.getX(i) - paddingLeft, e.getY(i))
                    forward(e, i, MotionEvent.ACTION_DOWN)
                }
                return true
            }
            if (penId < 0) return true
            val i = e.findPointerIndex(penId)
            when (action) {
                MotionEvent.ACTION_MOVE -> if (i >= 0) forward(e, i, MotionEvent.ACTION_MOVE)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == penId) {
                    val cancelled = e.flags and MotionEvent.FLAG_CANCELED != 0
                    forward(e, e.actionIndex, if (cancelled) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
                    ended()
                }
                MotionEvent.ACTION_CANCEL -> { forward(e, if (i >= 0) i else 0, MotionEvent.ACTION_CANCEL); ended() }
            }
            invalidate()
            return true
        }

        private fun ended() {
            penId = -1
            writing = false
            preview.reset()
            pendingAdvance?.let { next -> pendingAdvance = null; post { if (!writing && !host.sheet.inputActive) move(next) } }
        }

        private fun forward(e: MotionEvent, i: Int, action: Int) {
            val sheet = host.sheet
            val w = stripWidth()
            val visible = sheet.visibleBox()
            val pageScale = sheet.width / visible.width()
            val stripScale = w / window.width
            val top = window.top - window.height * .35f
            // strip local -> page -> page view local, one matrix for every sample and its history.
            toPage.reset()
            toPage.postTranslate(-paddingLeft.toFloat(), 0f)
            toPage.postScale(1f / stripScale, 1f / stripScale)
            toPage.postTranslate(window.left - visible.left, top - visible.top)
            toPage.postScale(pageScale, pageScale)
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = e.getToolType(i) })
            val coords = MotionEvent.PointerCoords()
            var out: MotionEvent? = null
            if (action == MotionEvent.ACTION_MOVE) for (h in 0 until e.historySize) {
                e.getHistoricalPointerCoords(i, h, coords)
                preview.lineTo(coords.x - paddingLeft, coords.y)
                out = out?.apply { addBatch(e.getHistoricalEventTime(h), arrayOf(coords), e.metaState) }
                    ?: MotionEvent.obtain(penDown, e.getHistoricalEventTime(h), action, 1, props, arrayOf(coords),
                        e.metaState, e.buttonState, 1f, 1f, e.deviceId, 0, e.source, 0)
            }
            e.getPointerCoords(i, coords)
            if (action == MotionEvent.ACTION_MOVE) preview.lineTo(coords.x - paddingLeft, coords.y)
            out = out?.apply { addBatch(e.eventTime, arrayOf(coords), e.metaState) }
                ?: MotionEvent.obtain(penDown, e.eventTime, action, 1, props, arrayOf(coords),
                    e.metaState, e.buttonState, 1f, 1f, e.deviceId, 0, e.source, 0)
            out.transform(toPage)
            try { sheet.dispatchForwarded(out) } finally { out.recycle() }
        }
    }

    /** The outline on the page of the area the strip shows. Draws only; touches pass through. */
    inner class TargetView : View(host) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private var seen = RectF()
        private var shownDoc: Doc? = null
        // Redraw only when the page has actually moved or zoomed, so an idle page draws nothing.
        private val redraw = ViewTreeObserver.OnPreDrawListener {
            val now = host.sheet.visibleBox()
            if (now != seen) { seen = now; invalidate() }
            // An undo, a sync or a change elsewhere replaces the note: show the strip as it now is.
            if (host.doc !== shownDoc) { shownDoc = host.doc; strip.invalidate() }
            true
        }
        init { isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        // The observer this view was attached with: by detach time the host may hold a new page.
        private var observer: ViewTreeObserver? = null
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            observer = viewTreeObserver.also { it.addOnPreDrawListener(redraw) }
        }
        override fun onDetachedFromWindow() {
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(redraw)
            observer = null
            super.onDetachedFromWindow()
        }
        override fun onTouchEvent(event: MotionEvent?) = false
        override fun onDraw(canvas: Canvas) {
            val sheet = host.sheet
            val visible = sheet.visibleBox()
            if (visible.width() <= 0f) return
            val s = sheet.width / visible.width()
            val r = RectF((window.left - visible.left) * s, (window.top - visible.top) * s,
                (window.right - visible.left) * s, (window.bottom - visible.top) * s)
            paint.color = host.colors.accent
            paint.strokeWidth = host.dp(2).toFloat()
            canvas.drawRoundRect(r, host.dp(6).toFloat(), host.dp(6).toFloat(), paint)
        }
    }
}

private const val STRIP = "focus-strip"
private const val TARGET = "focus-target"

internal val MainActivity.focusStrip get() = if (pageReady) panel.findViewWithTag<FocusStripView>(STRIP) else null

internal fun MainActivity.openFocusStrip(top: Float? = null) {
    if (textMode || doc.kind == Kind.PDF || doc.pdfHash != null) {
        notice("Focus writing works on notes and canvases.")
        return
    }
    closeFocusStrip()
    clearSelection()
    val strip = FocusStripView(this, top).apply { tag = STRIP }
    val target = strip.target.apply { tag = TARGET }
    panel.addView(target, FrameLayout.LayoutParams(FILL, FILL))
    panel.addView(strip, FrameLayout.LayoutParams(FILL, dp(196), Gravity.BOTTOM).apply {
        setMargins(dp(12), 0, dp(12), dp(12))
    })
    minimize(true)
    strip.post { strip.begin() }
}

internal fun MainActivity.closeFocusStrip() {
    if (!pageReady) return
    panel.findViewWithTag<View>(STRIP)?.let { panel.removeView(it) }
    panel.findViewWithTag<View>(TARGET)?.let { panel.removeView(it) }
}

/** Everything that follows a saved stroke, outside the input path. */
internal fun MainActivity.inkSaved(before: Doc, after: Doc) {
    // After the pen-up has been handled, never inside it.
    if (!pageReady) return
    panel.post {
        if (doc.id != after.id) return@post
        focusStrip?.saved(before, after)
        considerScribble(before, after)
    }
}
