package studio.folio.tablet

import androidx.core.content.edit
import androidx.core.graphics.withMatrix
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import folio.*
import android.graphics.PointF
import folio.design.Token
import folio.motion.Role
import folio.motion.Springs
import kotlin.math.*

/** Longer than the gap between strokes in a word, shorter than a pause to think. */
internal const val WRITING_PAUSE = 320L
private const val MAX_LIVE = 24

/** How far the paper can be pulled away from the top, so that its first line comes out from under the header on any screen. */
private const val TOP_ROOM = 132

/** Blank paper kept below the writing: more than a screen of it, whichever way the tablet is held. */
private const val BLANK = 1600f

internal class InkPage @JvmOverloads constructor(context: Context, val settings: PenSettings = PenSettings()) : FrameLayout(context) {
    private val dry = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            if (canvas.isHardwareAccelerated) recordings++
            drawPage(canvas)
        }
    }
    internal var recordings = 0
        private set
    // Draws nothing. Invalidating it asks for a frame without repainting any of the page.
    private val frame = View(context)
    // Give transient pointer feedback a separate display list. Moving the
    // cursor or lasso must not rerecord the PDF and every visible stroke.
    private val preview = object : View(context) {
        override fun onDraw(canvas: Canvas) = drawPreview(canvas)
    }
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val previewPath = Path()
    private val eraser = EraserFx({ paperInk(it.color, it.tool, settings.darkPaper(doc.kind)) }) { preview.postInvalidateOnAnimation() }
    // Before the live layer exists. See InkGeometry.
    private val geometry = InkGeometry.start()
    // AndroidX owns the live layer, its surface and its children, and picks how to draw them for
    // the device. The page never hides it, changes it or looks inside it.
    private val wet = InProgressStrokesView(context)
    private val pending = HashMap<InProgressStrokeId, String>()
    private var navigation: (() -> Unit)? = null
    internal val unsettled get() = pending.size
    /** From the first point of a stroke until the frame that shows it on the page has been displayed. That long the live layer draws, and nobody may resize it or take it away. */
    internal val handing get() = pending.isNotEmpty() || landing > 0 || live != null
    /** Asks for what is still on the live layer now, and not after the usual pause. */
    internal fun hurry() { if (pointer < 0 && live == null) settle() }

    // Strokes written in quick succession stay with AndroidX until the next short pause and then
    // move to the page together. Moving each one at pen-up redrew the page in the middle of a
    // word. Every stroke is saved at pen-up either way; only where it is drawn changes.
    // Anything but more writing asks for them at once.
    //
    // This is the handoff AndroidX documents. It reports finished strokes and goes on showing
    // them in its own view until removeFinishedStrokes. The page draws them and removes them
    // there in the same frame, so a stroke is never missing and never drawn twice.
    private val handed = LinkedHashSet<InProgressStrokeId>()
    private var landing = 0
    private var lifted = 0L
    // Strokes the page shows that the live layer has not yet been told to drop, and whether it
    // was left holding a stroke that never ended. Both wait for the window to come back.
    private val stale = HashSet<InProgressStrokeId>()
    private var abandoned = false
    private var urgent = false
    // One hand-over for a burst of writing. See LiveHold.
    private val hold = LiveHold(wet)
    private fun holdOpen(tool: Tool) = !urgent && navigation == null && tool != Tool.HIGHLIGHTER && pending.size < MAX_LIVE - 1
    private val pause = Runnable {
        // A pen that is down again re-arms this when it lifts.
        if (!hold.held) retire() else if (pointer < 0) settle()
    }
    private fun settle() {
        hold.end()
        if (pending.isEmpty()) return
        urgent = true
        retire()
    }
    private fun retire() {
        removeCallbacks(pause)
        if (handed.isNotEmpty()) {
            val ids = handed.toSet()
            handed.clear()
            val shown = ids.mapNotNullTo(HashSet()) { pending.remove(it) }
            showFinished(shown)
            wet.removeFinishedStrokes(ids)
            PenTrace.count(PenTrace.Stage.DRY, shown.size)
            // The move is complete only once the frame that shows it has gone to the display.
            // Until then the live layer is still working and must not be taken away.
            landing++
            var counted = false
            val landed = Runnable { if (!counted) { counted = true; if (landing > 0) landing-- } }
            if (isHardwareAccelerated && isAttachedToWindow) {
                viewTreeObserver.registerFrameCommitCallback(landed)
                invalidate()
                // A window that stops drawing never commits that frame. Do not wait for it for ever.
                postDelayed(landed, 250)
            } else post(landed)
        }
        if (pending.isEmpty()) urgent = false
        if (pending.isEmpty() && navigation != null) {
            // Wait for the frame that shows the page's copy before any teardown.
            val resume = Runnable(::navigate)
            if (isHardwareAccelerated) {
                viewTreeObserver.registerFrameCommitCallback(resume)
                invalidate()
            } else postOnAnimation(resume)
        }
    }

    // Keep the SurfaceView attached until AndroidX has transferred its last
    // stroke. Only the latest navigation request for this sheet is relevant.
    fun deferNavigation(action: () -> Unit): Boolean {
        live?.let { active ->
            // Discard incomplete input without closing a renderer with a draw
            // queued. Finish only on the wet layer to obtain its handoff
            // callback. Never add this segment to the document or undo stack.
            active.wetId?.let { id ->
                pending[id] = active.stroke.id
                active.finishSegment()
                live = null
            }
            PenTrace.lost("left the page during a contact")
            cancel()
        }
        navigation = if (pending.isEmpty()) null else action
        settle()
        removeCallbacks(handoffLimit)
        if (navigation != null) postDelayed(handoffLimit, 1200)
        return navigation != null
    }
    // The strokes are saved already. A handoff that never reports must not swallow the request.
    private val handoffLimit = Runnable { if (navigation != null) releaseWet() }
    private fun releaseWet() {
        removeCallbacks(pause)
        handed.clear()
        urgent = false
        landing = 0
        hold.end()
        if (pending.isNotEmpty()) {
            wet.removeFinishedStrokes(pending.keys.toSet())
            pending.clear()
            look()
        }
        post(::navigate)
    }
    private fun navigate() {
        if (!isAttachedToWindow || pending.isNotEmpty()) return
        if (inputActive) { postDelayed(::navigate, 120); return }
        val action = navigation ?: return
        navigation = null
        removeCallbacks(handoffLimit)
        action()
    }
    private val cache = DryCache()
    /** Blocks of finished ink kept ready to draw. */
    internal val inkBlocks get() = cache.held
    /**
     * Nobody looks: the recordings of finished ink go, and the next drawing makes them again from the strokes. Strokes, those still on
     * their way to the page and the selection are not touched, and during a gesture nothing is.
     */
    internal fun release() {
        if (inputActive || live != null) return
        cache.clear()
        look()
    }
    private val fresh = FreshInk()
    private val pageBrush = PageBrush()
    private val links = linkedMapOf<String, Stroke>()
    /** Passages cited by handwriting on this page, in the order their marks stand: a footnote number each. */
    private val notes = linkedMapOf<String, Int>()
    /** What each affected mark would say while something is being tried. Drawn beside the ink, never over it. */
    var callouts = emptyList<Callout>()
    /** What confirmed lines come to, in the margin of this page. */
    var results = emptyList<SumMark>()
        set(v) { val said = field.map { it.said } != v.map { it.said }; field = v; if (said) describe() }
    /** The same while a value is only being tried: these stand in for the results and are gone with the trial. */
    var trials = emptyList<SumMark>()
    /** The note the results belong to. */
    var resultsOf = ""
    var onResult: (String) -> Unit = {}
    private var accessibilityText = ""
    private var hasTranscript = false
    private var lastPercent = -1
    private var lastSelection = -1
    private var lastCount = -1
    val writingStroke get() = live != null
    /** A pen, finger, eraser or ruler gesture is under way. The note must not be replaced under it. */
    val inputActive get() = pointer >= 0 || guide.pointer >= 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val density = resources.displayMetrics.density
    private val guide = StraightEdge(density)
    private val guidePage = RectF()
    internal val guideCenter get() = guide.center
    private val showGuide get() = settings.mode == Mode.RULER && !readOnly && !calibration
    private val transform = Matrix()
    private val pagePrefs = context.getSharedPreferences("views", Context.MODE_PRIVATE)
    var onContact: () -> Unit = {}
    var onWritten: () -> Unit = {}
    private var wrote = false
    var onEdit: (Doc) -> Unit = {}
    var onSelection: (List<Stroke>) -> Unit = {}
    var onRegion: (Rect) -> Unit = {}
    var onExcerpt: (Excerpt) -> Unit = {}
    var onLink: (Stroke) -> Unit = {}
    var onPage: ((Int) -> Unit)? = null
    var onLinks: ((List<Stroke>) -> Unit)? = null
    var onZoom: (Float) -> Unit = {}
    var onError: (String) -> Unit = {}
    var readOnly = false
        set(value) {
            if (field != value) explained = false
            field = value
        }
    /** Why this page takes no ink, for a pen that tries. Null where reading is the whole purpose. */
    var lockNote: String? = null
    /** Returns the host to a writing pen. Offered beside the pan tool's hint when set. */
    var onWrite: (() -> Unit)? = null
    /** Makes this page take ink again. Offered beside `lockNote` when set. */
    var onUnlock: (() -> Unit)? = null
    var calibration = false
    var pdf: PdfTiles? = null
    var afterPaper: (() -> Unit)? = null
    var selected = emptySet<String>()
        set(value) {
            if (field == value) return
            field = value
            settle()
            updatePageState()
            look()
        }
    /** Places an AI check pointed to, each with its colour. Drawn over the page while the bar that explains them is open. */
    var marks = emptyList<Pair<Rect, Int>>()
        set(value) { field = value; look() }
    var flash = emptyList<Rect>()
        set(value) { field = value; look() }
    private var doc = Doc()
    private var number = 0
    private var pageH = PAGE_HEIGHT
    /** How far down the writing on this page goes, so that there is always blank paper under it. */
    private var inkEnd = 0f
    internal val paperHeight get() = pageH
    internal fun holds(id: String, page: Int) = doc.id == id && number == page
    private var free = false
    private var grid = InkIndex()
    private var zoom = 1f
    val zoomPercent get() = (zoom / base * 100).roundToInt()
    private var base = 1f
    private var tx = 0f
    private var ty = 0f
    private var order = 0L
    private val viewKey get() = "${doc.id}.$number"

    init {
        addView(dry)
        addView(preview)
        preview.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(wet)
        addView(frame, LayoutParams(1, 1))
        frame.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        dry.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        wet.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setWillNotDraw(false)
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Writing page. Pinch to zoom, drag with two fingers to pan"
        wet.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
                // Ink from before a paper change has no page to move to.
                val stray = strokes.keys.filterNotTo(HashSet()) { it in pending }
                if (stray.isNotEmpty()) wet.removeFinishedStrokes(stray)
                for (id in strokes.keys) if (id !in stray) handed.add(id)
                removeCallbacks(pause)
                if (urgent || pointer < 0 && navigation != null) retire()
                else if (handed.isNotEmpty()) {
                    // The pause is counted from the pen leaving the glass, not from this report,
                    // which follows it by a few frames.
                    val wait = WRITING_PAUSE - (android.os.SystemClock.uptimeMillis() - lifted)
                    if (pointer >= 0) postDelayed(pause, WRITING_PAUSE) else if (wait <= 0) retire() else postDelayed(pause, wait)
                }
            }
        })
    }

    // The page leaves pending strokes out while they are on the wet layer. Add just those,
    // unless something else already needs the page to be recorded again. The wet copy is
    // hidden with the next frame and Android skips a frame that changes nothing, so a stroke
    // out of sight and a cancelled one also repaint the page.
    private fun showFinished(ids: Set<String>) {
        val night = settings.darkPaper(doc.kind)
        val finished = doc.strokes.asReversed().asSequence().take(256).filter { it.id in ids }.toList()
        val local = isHardwareAccelerated && !dry.isDirty && selected.isEmpty() &&
            finished.isNotEmpty() && finished.size == ids.size && finished.asReversed().all {
                val box = grid.boundsFor(it)
                it.page == number && it.link == null && onScreen(box) && fresh.add(it, box, night)
            }
        if (local) frame.invalidate() else look()
    }

    private val screenBox = RectF()
    private fun onScreen(box: RectF): Boolean {
        transform.mapRect(screenBox, box)
        return screenBox.right > 1 && screenBox.bottom > 1 && screenBox.left < width - 1 && screenBox.top < height - 1
    }

    // Android takes the live layer's surface when the screen that shows it goes away, and AndroidX
    // then closes its renderer at once, whatever its own thread is doing. If that thread is in the
    // middle of something (the end of a stroke, a hand-over, the clearing that follows one by half
    // a second) the two collide in native code and the app closes. Nothing public lets the page
    // wait for that thread. What the page can do is give it no new work once the screen is
    // leaving: from the pause on it shows every stroke itself, starts no hand-over and asks
    // nothing of the live layer until the screen is back. Every stroke is in the note already.
    private val host = object : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(activity: android.app.Activity) { if (activity === context) leaveLiveLayer("screen paused") }
        override fun onActivityResumed(activity: android.app.Activity) { if (activity === context) returnLiveLayer() }
        override fun onActivityStopped(activity: android.app.Activity) { if (activity === context) leaveLiveLayer("screen stopped") }
        override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) = Unit
        override fun onActivityStarted(activity: android.app.Activity) = Unit
        override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: android.app.Activity) = Unit
    }
    /** The app is leaving the screen. Same as the activity callback, safe to call twice. */
    fun leave(why: String) = leaveLiveLayer(why)
    /**
     * AndroidX Ink 1.0.0 closes the live layer's renderers as soon as its surface is destroyed, without
     * waiting for a draw it may still have queued: one is issued 500 ms after every hand-over. A surface
     * destroyed in that half second crashes the app (SIGSEGV in DrawFrameTask, or "pthread_mutex_lock
     * called on a destroyed mutex" in CanvasInProgres). On Android 14 and later the platform can keep a
     * SurfaceView's surface while the window is only hidden. This sets that public lifecycle on the
     * SurfaceView the live layer contains; it changes nothing else there, and without one it does nothing.
     * MEASURED, 18 Dec 2026, Android 16 emulator, software rendering, 8 runs each: going home straight
     * after a hand-over crashed 8 of 8 without it and 5 of 8 with it; leaving the screen 7 of 8 and 4 of 8.
     * It does not stop the crash: the window's own renderer teardown still races the queued draw.
     */
    private var liveSurfaceKept = false
    private fun keepLiveSurface() {
        if (liveSurfaceKept || android.os.Build.VERSION.SDK_INT < 34) return
        fun visit(v: View) {
            if (v is android.view.SurfaceView) {
                v.setSurfaceLifecycle(android.view.SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
                liveSurfaceKept = true
            } else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(wet)
    }

    private fun leaveLiveLayer(why: String) {
        if (inputActive) {
            val active = live
            if (pointer >= 0 && stylus && active != null) {
                // Keep what the pen wrote, built from its own samples: the live layer is going away and
                // must not be called. Its unfinished copy is cancelled when the screen is back.
                if (active.wetId != null) abandoned = true
                live = null
                pointer = -1
                val stroke = active.finished()
                PenTrace.note("$why: kept the stroke written so far")
                cancel()
                add(stroke)
            } else {
                // The stream ends without an UP. Leave nothing half drawn.
                PenTrace.lost(why)
                if (live?.wetId != null) abandoned = true
                live = null
                cancel()
            }
        }
        if (hold.held) { abandoned = true; hold.forget() }
        removeCallbacks(pause)
        if (pending.isNotEmpty()) {
            // The live layer drops its copies when the screen is back.
            stale += pending.keys
            pending.clear()
            handed.clear()
            look()
            post(::navigate)
        }
        urgent = false
        landing = 0
    }
    private fun returnLiveLayer() {
        if (abandoned) { abandoned = false; wet.cancelUnfinishedStrokes() }
        if (stale.isNotEmpty()) {
            val ids = stale.toSet()
            stale.clear()
            wet.removeFinishedStrokes(ids)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (context.applicationContext as? android.app.Application)?.registerActivityLifecycleCallbacks(host)
        // Let the first page draw, then prepare the low-latency surface before pen down.
        if (!readOnly && !calibration) postOnAnimation {
            if (isAttachedToWindow && !readOnly && live == null) { wet.eagerInit(); keepLiveSurface() }
        }
    }

    // Leaving the app right after pen-up can destroy the wet surface before it
    // reports the handoff. The stroke is already saved, so show the dry copy.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            leaveLiveLayer("window hidden")
            return
        }
        // A window can come back without a resume.
        returnLiveLayer()
        if (live != null || pending.isEmpty() && navigation == null) return
        releaseWet()
    }

    override fun onDetachedFromWindow() {
        (context.applicationContext as? android.app.Application)?.unregisterActivityLifecycleCallbacks(host)
        // The live layer left the window before this view and has closed. Do not call into it.
        if (inputActive) { PenTrace.lost("page removed during a contact"); live = null; cancel() }
        stale.clear()
        hold.forget()
        abandoned = false
        cache.clear()
        navigation = null
        removeCallbacks(handoffLimit)
        removeCallbacks(pause)
        removeCallbacks(hideHint)
        // Nothing is left to take a hint down later, so it does not come back with the view.
        hint = null
        hintAction = null
        super.onDetachedFromWindow()
    }

    override fun onDrawForeground(canvas: Canvas) {
        super.onDrawForeground(canvas)
        if (showGuide) guide.draw(canvas, settings.darkPaper(doc.kind))
        drawHint(canvas)
        if (!isFocused || isInTouchMode) return
        paint.color = accent
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density * 3
        canvas.drawRect(2 * density, 2 * density, width - 2 * density, height - 2 * density, paint)
    }

    override fun performClick(): Boolean {
        if (context is MainActivity && !calibration) {
            super.performClick()
            (context as MainActivity).pageMenu(this)
            return true
        }
        val first = links.values.firstOrNull() ?: return super.performClick()
        super.performClick()
        onLink(first)
        return true
    }

    fun commands(): List<PageAction> = if (calibration) emptyList() else PageAction.entries.filter { command ->
        when (command) {
            PageAction.READ -> context is MainActivity &&
                (hasTranscript || !doc.pageText.getOrNull(number).isNullOrBlank() || doc.text.isNotBlank())
            PageAction.LINKS -> links.isNotEmpty() && onLinks != null
            PageAction.SUMS -> results.isNotEmpty() && resultsOf == doc.id
            PageAction.SELECT -> !readOnly && grid.size > 0
            PageAction.NEXT -> onPage != null && number < doc.pages - 1
            PageAction.PREVIOUS -> onPage != null && number > 0
            else -> true
        }
    }

    fun readableText(): String = buildString {
        doc.pageText.getOrNull(number)?.let { appendLine(it) }
        for (s in doc.strokes) if (s.page == number && s.transcript.isNotBlank()) appendLine(s.transcript)
        if (doc.text.isNotBlank()) append("\nDocument notes\n").append(doc.text)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (isClickable && context is MainActivity) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Page actions"))
        }
        for (command in commands()) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(command.action, command.caption))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val command = PageAction.entries.firstOrNull { it.action == action }
        return if (command != null) execute(command) else super.performAccessibilityAction(action, arguments)
    }

    fun execute(command: PageAction): Boolean {
        if (pointer >= 0 || navigation != null || command !in commands()) return false
        // Ink still on the live layer would not follow the page. Let it land, then act.
        if (pending.isNotEmpty()) return deferNavigation { execute(command) }
        when (command) {
            PageAction.READ -> (context as MainActivity).readPage(this)
            PageAction.LINKS -> onLinks?.invoke(links.values.toList())
            PageAction.SUMS -> onResult("")
            PageAction.SELECT -> {
                val box = visibleBox()
                val visible = if (free || box.intersect(0f, 0f, PAGE_WIDTH, pageH)) grid.visible(box)
                    else emptyList()
                val groups = visible.mapNotNull { it.group }.toSet()
                val items = if (groups.isEmpty()) visible.toList() else {
                    val hits = visible.mapTo(hashSetOf()) { it.id }
                    doc.strokes.filter { it.page == number && (it.id in hits || it.group in groups) }
                }
                selected = items.mapTo(linkedSetOf()) { it.id }
                onSelection(items)
            }
            PageAction.NEXT -> onPage?.invoke(number + 1)
            PageAction.PREVIOUS -> onPage?.invoke(number - 1)
            PageAction.RESET -> resetView()
            else -> {
                when (command) {
                    PageAction.LEFT -> tx += width * .65f
                    PageAction.RIGHT -> tx -= width * .65f
                    PageAction.UP -> ty += height * .65f
                    PageAction.DOWN -> ty -= height * .65f
                    else -> {
                        val factor = if (command == PageAction.ZOOM_IN) 1.25f else .8f
                        val target = (zoom * factor).coerceIn(base * .03f, base * 10)
                        tx = width / 2f - (width / 2f - tx) * target / zoom
                        ty = height / 2f - (height / 2f - ty) * target / zoom
                        zoom = target
                    }
                }
                updateTransform()
            }
        }
        return true
    }

    private fun updatePageState() {
        if (calibration) return
        val percent = (zoom / base * 100).roundToInt()
        if (percent == lastPercent && selected.size == lastSelection && grid.size == lastCount) return
        lastPercent = percent
        lastSelection = selected.size
        lastCount = grid.size
        val state = resources.getString(R.string.page_size, percent) + ", " +
            if (selected.isEmpty()) resources.getQuantityString(R.plurals.stroke_count, grid.size, grid.size)
            else resources.getQuantityString(R.plurals.page_selected, selected.size, selected.size)
        androidx.core.view.ViewCompat.setStateDescription(this, state)
    }

    // A finished stroke can still be visible on AndroidX Ink's authoring
    // layer until the handoff callback. Never carry that layer to another
    // page while it owns pixels or an input stream.
    fun canChangePaper() = isAttachedToWindow && isLaidOut && !calibration &&
        pdf == null && afterPaper == null && pending.isEmpty() && landing == 0 && live == null &&
        pointer < 0 && fingers == 0 && guide.pointer < 0 && !moving

    fun show(value: Doc, page: Int, height: Float = PAGE_HEIGHT, force: Boolean = false) {
        // A handwritten note has no bottom edge to run into: its paper grows with the writing. A note that was divided
        // into pages keeps them, each as long as what is on it.
        val grows = value.kind == Kind.NOTE && value.pdfHash == null && !calibration
        val reset = force || value.id != doc.id || page != number || !grows && height != pageH
        if (reset) {
            remember()
            if (inputActive) PenTrace.lost("note replaced during a contact")
            cancel()
            selected = emptySet()
            stay(); lent = null; slackX = 0f; slackY = 0f; if (value.id != doc.id || page != number) askedBox = null
            flash = emptyList()
        }
        val appendedOnly = !reset && value.strokes.size == doc.strokes.size + 1 &&
            value.strokes.lastOrNull() === appended
        if (reset || value.strokes !== doc.strokes) {
            if (appendedOnly) grid.add(value.strokes.last())
            else if (reset || !updateTail(value.strokes)) {
                cache.clear()
                links.clear()
                grid = InkIndex()
                for (s in value.strokes) if (s.page == page) {
                    grid.add(s)
                    s.link?.let { url -> links.putIfAbsent(if (url.startsWith("folio://excerpt/")) url + "#" + s.group.orEmpty() else url, s) }
                }
                notes.clear()
                links.values.filter { it.link!!.startsWith("folio://excerpt/") }.sortedBy { it.bounds().top }.forEach { notes.putIfAbsent(it.link!!, notes.size + 1) }
                accessibilityText = value.strokes.asSequence().filter { it.page == page && it.transcript.isNotBlank() }
                    .take(24).joinToString(" ") { it.transcript.take(160) }.take(2000)
                hasTranscript = accessibilityText.isNotEmpty()
                isClickable = !calibration && (context is MainActivity || links.isNotEmpty())
                order = value.strokes.maxOfOrNull { it.order } ?: 0
            }
            appended = null
        }
        val sameLabel = appendedOnly && value.title == doc.title && value.pages == doc.pages &&
            value.pageText === doc.pageText
        doc = value
        number = page
        free = value.kind == Kind.CANVAS || calibration
        if (grows) {
            fun end(s: Stroke) = if (s.page == page) s.bounds().bottom else 0f
            inkEnd = if (appendedOnly) max(inkEnd, end(value.strokes.last())) else value.strokes.maxOfOrNull(::end) ?: 0f
            val length = if (value.pages == 1) max(inkEnd, PAGE_HEIGHT - BLANK / 2) + BLANK else max(PAGE_HEIGHT, inkEnd + 48f)
            // Undo takes the ink back and not the paper: nothing on screen may jump.
            pageH = if (reset) length else max(pageH, length)
        } else pageH = height
        if (!sameLabel) {
            describe()
        }
        updatePageState()
        if (reset) restore()
        // A pending stroke is already on the authoring surface. Draw it once,
        // with the listener's atomic swap, instead of repainting an unchanged page.
        if (!appendedOnly || value.strokes.last().id !in pending.values) {
            settle()
            look()
        }
    }

    // Undo/redo keeps the original immutable stroke instances. Never infer an
    // unchanged prefix from IDs alone (a move can retain every ID).
    private fun updateTail(next: List<Stroke>): Boolean {
        val prior = doc.strokes
        if (abs(prior.size - next.size) != 1) return false
        val adding = next.size > prior.size
        val tail = if (adding) next.last() else prior.last()
        if (tail.page != number || tail.link != null || tail.transcript.isNotBlank()) return false
        for (i in 0 until min(prior.size, next.size)) if (prior[i] !== next[i]) return false
        if (adding) {
            grid.add(tail)
            order = max(order, tail.order)
        } else {
            if (!grid.removeLast(tail)) return false
            cache.trim()
        }
        return true
    }

    private var appended: Stroke? = null
    private fun add(s: Stroke) {
        appended = s
        wrote = true
        PenTrace.count(PenTrace.Stage.COMMITTED)
        onEdit(doc.copy(strokes = doc.strokes + s))
    }

    private val flushPage get() = doc.kind == Kind.NOTE && !calibration
    // The centered timestamp has room over the blank first line in landscape.
    // Shorter lines in portrait would otherwise start under the navigation buttons.
    private fun origin(w: Int, h: Int) = when {
        calibration -> 0f
        // On a phone, in a narrow window and upright the paper begins below the header. Where there is width it runs to the edge and the header floats over it.
        flushPage && w < density * 550 -> density * 124f
        flushPage && (w < h || w < density * 770) -> density * 78f
        flushPage -> 0f
        else -> density * 16
    }
    private val topInset get() = origin(width,height)
    private var viewportChanged = false
    fun remember() = remember(width, height)

    private fun remember(w: Int, h: Int) {
        if (!viewportChanged || calibration || w <= 0 || h <= 0) return
        viewportChanged = false; val at = own()
        pagePrefs.edit { putFloat("z$viewKey", zoom / base)
            .putFloat("x$viewKey", (w / 2f - at.x) / zoom)
            .putFloat("top$viewKey", (origin(w,h) - at.y) / zoom) }
    }

    private fun restore() {
        if (width <= 0 || height <= 0) return
        resetView()
        if (calibration || !pagePrefs.contains("z$viewKey")) return
        zoom = base * pagePrefs.getFloat("z$viewKey", 1f)
        tx = width / 2f - pagePrefs.getFloat("x$viewKey", 384f) * zoom
        ty = topInset - pagePrefs.getFloat("top$viewKey", 0f) * zoom
        updateTransform()
    }

    private val relay = Runnable { if (handing) keepForNow() else requestLayout() }
    private fun keepForNow() { removeCallbacks(relay); postDelayed(relay, 40) }
    /** Whoever makes the page another size: while strokes are being handed over the live layer keeps the size it has. It gets the new one right after. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (!handing || !wet.isLaidOut || wet.width == 0 || wet.width == r - l && wet.height == b - t) { super.onLayout(changed, l, t, r, b); return }
        for (i in 0 until childCount) { val v = getChildAt(i); if (v !== wet) v.layout(0, 0, v.measuredWidth, v.measuredHeight) }
        keepForNow(); hurry()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // The keyboard or an inset can resize the page mid-stroke: keep the ink written so far.
        if (inputActive) interrupt("page resized") else cancel()
        guide.resize(w, h)
        // Where the reader has the page counts, not where it went for a while to make room.
        own().let { stay(); lent = null; tx = it.x; ty = it.y }
        if (w <= 0 || h <= 0) {
            remember(oldw, oldh)
            return
        }
        if (oldw <= 0 || oldh <= 0) restore() else {
            // Match remember/restore even through split drag or a dock change.
            val x = (oldw / 2f - tx) / zoom
            val y = (origin(oldw,oldh) - ty) / zoom
            val relative = zoom / base
            base = fitScale()
            zoom = base * relative
            tx = w / 2f - x * zoom
            ty = topInset - y * zoom
            updateTransform()
        }
        // A page that was made again, or has another size, still has the sheet lying over it.
        cover?.let { room(it, now = true) }
    }

    private fun fitScale(): Float {
        if (flushPage) return max(1, width) / PAGE_WIDTH
        val margin = if (width / density < 600) 12 else 44
        return if (calibration) density else max(1f, min(width - margin * density, height * 1.12f)) / PAGE_WIDTH
    }

    fun resetView() {
        base = fitScale()
        zoom = base
        ty = topInset
        tx = if (calibration || flushPage) 0f else (width - PAGE_WIDTH * zoom) / 2f
        updateTransform()
    }

    fun visibleBox() = RectF(-tx / zoom, -ty / zoom, (width - tx) / zoom, (height - ty) / zoom)
    /** Brings the paper back under the pen without changing a zoom that still fits. */
    fun recenter() {
        if (free || calibration || width <= 0 || height <= 0) return
        if (zoom < base) return resetView()
        val w = PAGE_WIDTH * zoom
        val h = pageH * zoom
        tx = if (w <= width) (width - w) / 2f else tx.coerceIn(width - w, 0f)
        ty = if (h <= height - topInset) topInset else ty.coerceIn(height - h, topInset)
        updateTransform()
    }
    /** Moves the page just far enough to see [all], or at least [least], above what covers the bottom of it. The size stays. */
    fun bring(all: RectF, least: RectF, covered: Int) {
        val pad = 12f * density; val free = height - covered - pad; if (free <= pad * 2 || width <= 0) return
        val want = if (all.height() * zoom <= free - pad) all else least
        val top = want.top * zoom + ty; val bottom = want.bottom * zoom + ty; val left = want.left * zoom + tx; val right = want.right * zoom + tx
        val dy = if (bottom > free) maxOf(free - bottom, pad - top) else if (top < pad) pad - top else 0f
        val wide = width - coverX
        val dx = if (right > wide - pad) maxOf(wide - pad - right, pad - left) else if (left < 0f) pad - left else 0f
        if ((dx != 0f || dy != 0f) && !inputActive) glideTo(tx + dx, ty + dy)
    }

    /** The ink that is being asked about has a thin line beside it. The same line stands beside it where the sheet quotes it. */
    private var askedBox: RectF? = null
    private val asked = Moving(this, Role.FADE, .01) { look() }
    /** What lies over the page, as it was last said. A page that has no size yet takes it up as soon as it has one. */
    private class Cover(val right: Int, val bottom: Int, val keep: RectF?) { fun same(o: Cover?) = o != null && right == o.right && bottom == o.bottom && keep == o.keep }
    private var cover: Cover? = null
    /** Whoever shows the page through itself, such as the glass of the shelf, has to be drawn again together with it. */
    var over: (() -> Unit)? = null
    private fun look() { dry.invalidate(); over?.invoke() }
    private var coverX = 0f
    private var coverY = 0f
    /** How much further than usual the paper hangs off, because it was there when the sheet left. It only ever gets less, so the paper never jumps back. */
    private var slackX = 0f
    private var slackY = 0f
    /** Where the page was before it made room, and where it went. It goes back only if nobody has moved it since. */
    private var lent: Pair<PointF, PointF>? = null
    private val glide = Springs(2, Role.WORKSPACE)
    private val glider = Motion.Mover { seconds ->
        glide.step(seconds); val more = !glide.settled(.3); if (!more) glide.finish()
        tx = glide.at[0].toFloat(); ty = glide.at[1].toFloat(); updateTransform(byGlide = true); if (!more) arrived(); more
    }
    private var uncover = false
    private val gliding get() = !glide.settled(.3)
    /** The place the reader gave the page, also while it makes room or is on its way back. */
    private fun own(): PointF { val l = lent; return if (l != null && (gliding || abs(l.second.x - tx) < 1f && abs(l.second.y - ty) < 1f)) l.first else if (gliding) PointF(glide.goal[0].toFloat(), glide.goal[1].toFloat()) else PointF(tx, ty) }
    /** Nothing lies over the page any more. The paper stays exactly where it is at [x], [y]. */
    private fun release(x: Float, y: Float) {
        uncover = false; coverX = 0f; coverY = 0f; lent = null; if (!flushPage || width <= 0 || height <= 0) return
        slackX = max(0f, NoteViewport.lowest(width.toFloat(), PAGE_WIDTH * zoom, 96 * density) - x); slackY = max(0f, NoteViewport.lowest(height.toFloat(), pageH * zoom, TOP_ROOM * density) - y)
    }
    private fun arrived() { if (uncover) release(tx, ty) }
    private fun glideTo(x: Float, y: Float, now: Boolean = false) {
        if (!gliding) glide.jump(tx.toDouble(), ty.toDouble()); glide.aim(x.toDouble(), y.toDouble())
        if (now || Motion.still || !isAttachedToWindow) { Motion.stop(glider); glide.finish(); tx = x; ty = y; updateTransform(byGlide = true); arrived() } else Motion.run(glider)
    }
    /** The page stays where it is seen now, because the pen or a finger is down or because someone else moves it from here on. */
    private fun stay() { if (!gliding) return; Motion.stop(glider); val x = glide.at[0]; val y = glide.at[1]; glide.jump(x, y); lent = null; if (uncover) release(x.toFloat(), y.toFloat()) }
    /**
     * Something lies over this much of the right side and of the bottom. The page keeps its size and its place under it. Only when [keep], the ink it is
     * about, would be hidden does the page move, and then just far enough. With nothing over it any more it goes back, unless someone moved it. While the
     * pen is down the page does not move at all, and it does not catch up on that later: by then it has been written on where it is.
     */
    fun under(right: Int, bottom: Int, keep: RectF?) { val c = Cover(right, bottom, keep); if (c.same(cover)) return; cover = c; if (width > 0 && height > 0) room(c, false) }
    private fun room(c: Cover, now: Boolean) {
        val keep = c.keep; val some = c.right > 0 || c.bottom > 0
        if (keep != null && some) { if (askedBox != keep) { askedBox = keep; if (now) asked.jump(1.0) else asked.jump(0.0) }; asked.to(1.0) } else if (askedBox != null) asked.to(0.0) { askedBox = null }
        if (!some) {
            if (coverX == 0f && coverY == 0f) return
            if (inputActive) { release(tx, ty); return }
            uncover = true; val back = lent?.takeIf { gliding || abs(it.second.x - tx) < 1f && abs(it.second.y - ty) < 1f }?.first
            val x = back?.x ?: if (flushPage) NoteViewport.limit(tx, width.toFloat(), PAGE_WIDTH * zoom, 96 * density) else tx
            val y = back?.y ?: if (flushPage) NoteViewport.limit(ty, height.toFloat(), pageH * zoom, TOP_ROOM * density) else ty
            glideTo(x, y, now); return
        }
        uncover = false; coverX = c.right.toFloat(); coverY = c.bottom.toFloat(); if (keep == null || keep.isEmpty || inputActive) return
        val x0 = if (gliding) glide.goal[0].toFloat() else tx; val y0 = if (gliding) glide.goal[1].toFloat() else ty
        val pad = 16f * density; val w = width - coverX; val h = height - coverY; val l = (keep.left - 14f) * zoom + x0; val r = keep.right * zoom + x0; val t = keep.top * zoom + y0; val b = keep.bottom * zoom + y0
        val dx = if (r > w - pad) maxOf(w - pad - r, pad - l).coerceAtMost(0f) else 0f
        val dy = if (b > h - pad) maxOf(h - pad - b, topInset + pad - t).coerceAtMost(0f) else 0f
        if (dx == 0f && dy == 0f) return
        // A note's paper cannot go further than its edge allows. What is remembered is where it will really be.
        val x = if (flushPage) NoteViewport.limit(x0 + dx, width.toFloat(), PAGE_WIDTH * zoom, 96 * density, coverX) else x0 + dx; val y = if (flushPage) NoteViewport.limit(y0 + dy, height.toFloat(), pageH * zoom, TOP_ROOM * density, coverY) else y0 + dy
        val from = lent?.first ?: PointF(x0, y0); lent = from to PointF(x, y); glideTo(x, y, now)
    }

    fun focus(box: RectF) {
        if (width <= 0 || height <= 0) { post { if (isAttachedToWindow) focus(box) }; return }
        zoom = (.88f * min(width / max(1f, box.width()), height / max(1f, box.height()))).coerceIn(base * .03f, base * 6)
        tx = width / 2f - zoom * box.centerX()
        ty = height / 2f - zoom * box.centerY()
        updateTransform()
    }

    fun locate(regions: List<Rect>) {
        if (regions.isEmpty()) return
        val box = RectF()
        for (r in regions) box.union(r.pageBox())
        box.inset(-100f, -180f)
        focus(box)
        flash = regions
        postDelayed({ if (regions === flash) flash = emptyList() }, 1800)
    }

    private fun updateTransform(byGlide: Boolean = false) {
        // Whoever else moves the page, a finger, a zoom or another page, has the last word.
        if (!byGlide && gliding) stay()
        viewportChanged = true
        // A note is one sheet. Keep it where it can be written on after any pan, pinch, resize or
        // restored view, with enough slack to pull a line out from under a dock.
        if (flushPage && width > 0 && height > 0) {
            tx = NoteViewport.limit(tx, width.toFloat(), PAGE_WIDTH * zoom, 96 * density, max(coverX, slackX))
            ty = NoteViewport.limit(ty, height.toFloat(), pageH * zoom, TOP_ROOM * density, max(coverY, slackY))
            slackX = if (coverX > 0f) 0f else min(slackX, max(0f, NoteViewport.lowest(width.toFloat(), PAGE_WIDTH * zoom, 96 * density) - tx))
            slackY = if (coverY > 0f) 0f else min(slackY, max(0f, NoteViewport.lowest(height.toFloat(), pageH * zoom, TOP_ROOM * density) - ty))
        }
        transform.setScale(zoom, zoom)
        transform.postTranslate(tx, ty)
        settle()
        if ((zoom / base * 100).roundToInt() != lastPercent) onZoom(zoom / base)
        updatePageState()
        look()
        if (hover != null || track.isNotEmpty()) preview.invalidate()
    }

    fun redraw() {
        settle()
        look()
    }

    private fun Rect.pageBox() = RectF(left * PAGE_WIDTH, top * pageH, right * PAGE_WIDTH, bottom * pageH)

    private val accent get() = Token.ACTION.of(settings.darkPaper(doc.kind))

    // A step from the paper towards black on light paper and towards white on dark paper.
    private fun offPaper(paper: Int, amount: Float): Int {
        val to = if (android.graphics.Color.luminance(paper) > .5f) 0 else 255
        fun mix(v: Int) = (v + (to - v) * amount).roundToInt()
        return android.graphics.Color.rgb(mix(android.graphics.Color.red(paper)),
            mix(android.graphics.Color.green(paper)), mix(android.graphics.Color.blue(paper)))
    }
    private fun drawPage(c: Canvas) {
        val night = settings.night
        val view = visibleBox()
        val inkNight = settings.darkPaper(doc.kind)
        val paper = settings.paperColor(doc.kind)
        // Paper and what is not paper never look the same, whatever paper colour was chosen:
        // only the paper takes ink.
        c.drawColor(if (free) paper else if (flushPage) offPaper(paper, .075f)
            else if (night) Token.WORKSPACE.of(true) else Token.WORKSPACE.of(false))
        c.save()
        c.concat(transform)
        paint.style = Paint.Style.FILL
        if (!free && !flushPage) {
            val edge = density / zoom
            paint.color = 0x0a16181c
            c.drawRect(-edge * 2, 0f, PAGE_WIDTH + edge * 2, pageH + edge * 3, paint)
            paint.color = 0x1416181c
            c.drawRect(-edge * .5f, -edge * .5f, PAGE_WIDTH + edge * .5f, pageH + edge, paint)
        }
        if (flushPage) {
            val edge = density / zoom
            paint.color = offPaper(paper, .2f)
            c.drawRect(-edge, -edge, PAGE_WIDTH + edge, pageH + edge, paint)
        }
        if (!free) {
            c.clipRect(0f, 0f, PAGE_WIDTH, pageH)
            c.drawColor(paper)
            if (doc.kind == Kind.PDF) pdf?.draw(c, view, zoom)
        }
        if (!calibration) settings.drawRuling(c, doc.kind, view, zoom, paint)
        for (e in doc.excerpts) if (e.page == number && e.hash == doc.pdfHash && e.sourceId == doc.id) {
            for (r in e.rects) {
                val rect = r.pageBox()
                paint.color = 0x58faca2d
                if (e.style.equals("Underline", true)) {
                    rect.top = rect.bottom - 2f
                    paint.color = 0xc8b84c27.toInt()
                }
                c.drawRect(rect, paint)
            }
        }
        val viewport = grid.drawingArea(view)
        val visible = grid.visible(viewport)
        val first = if (selected.isEmpty()) cache.draw(c, visible, inkNight, pending.values, viewport) else 0
        for (index in first until visible.size) {
            val s = visible[index]
            if (s.id in pending.values) continue
            if (s.id in selected && moving) {
                c.save()
                c.translate(moveX, moveY)
            }
            if (c.isHardwareAccelerated && selected.isEmpty() && index - first < RECENT_STROKES) {
                cache.drawRecent(c, index, s, inkNight)
            } else trace(c, s, paint, path, inkNight)
            if (moving && s.id in selected) c.restore()
        }
        if (c.isHardwareAccelerated) fresh.attach(c)
        // One badge per destination. Never include these controls in ink exports.
        for (s in links.values) {
            val note = notes[s.link]
            if (note != null) { drawNote(c, markBounds(s), note); continue }
            val box = grid.boundsFor(s)
            if (!RectF.intersects(view, box)) continue
            val r = 8f * density / zoom
            val x = box.right
            val y = box.top
            paint.style = Paint.Style.FILL
            paint.color = accent
            c.drawCircle(x, y, r, paint)
            paint.color = paper
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f * density / zoom
            c.drawLine(x - r * .4f, y + r * .4f, x + r * .4f, y - r * .4f, paint)
            c.drawLine(x - r * .35f, y - r * .4f, x + r * .4f, y - r * .4f, paint)
            c.drawLine(x + r * .4f, y + r * .35f, x + r * .4f, y - r * .4f, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = (accent and 0xffffff) or 0x59000000
        for (r in flash) c.drawRect(r.pageBox(), paint)
        for ((r, color) in marks) { paint.color = color; c.drawRoundRect(r.pageBox(), 6f, 6f, paint) }
        if (callouts.isEmpty()) { for (r in results) if (r.page == number && trials.none { it.id == r.id }) drawResult(c, r); for (r in trials) if (r.page == number) drawResult(c, r) }
        askedBox?.let { b -> val a = asked.value.toFloat(); if (a > .01f) { paint.style = Paint.Style.FILL; paint.color = (accent and 0xffffff) or ((a * 255).toInt().coerceIn(0, 255) shl 24); val w = 2f * density / zoom; val mid = b.centerY(); val half = (b.height() / 2 + 4) * (.35f + .65f * a); c.drawRect(b.left - 12f - w, mid - half, b.left - 12f, mid + half, paint) } }
        for (callout in callouts) drawCallout(c, callout)
        c.restore()
        selectionBounds()?.let { drawSelection(c, it) }
    }

    /** All the ink of one linked mark, so its number stands after the last word and not inside it. */
    private fun markBounds(s: Stroke): RectF = s.group?.let { g -> doc.strokes.filter { it.group == g && it.page == number } }
        ?.takeIf { it.isNotEmpty() }?.extent() ?: grid.boundsFor(s)

    /** A small raised number, like a footnote's. */
    private fun drawNote(c: Canvas, box: RectF, note: Int) {
        val one = density / zoom
        paint.style = Paint.Style.FILL
        paint.color = accent
        paint.textSize = 13f * one
        paint.typeface = noteFace
        paint.textAlign = Paint.Align.LEFT
        c.drawText(note.toString(), box.right + 2f * one, box.top + 11f * one, paint)
        paint.typeface = null
    }

    private fun describe() {
        val description = if (calibration) "Temporary pressure test pad" else buildString {
            append(doc.title).append(", page ").append(number + 1).append(" of ").append(doc.pages)
            if (links.isNotEmpty()) append(". Linked notes available")
            if (accessibilityText.isNotEmpty()) append(". ").append(accessibilityText)
            if (resultsOf == doc.id) results.filter { it.page == number }.take(12).forEach { append(". ").append(it.said) }
            doc.pageText.getOrNull(number)?.let { append(". ").append(it.take(3000)) }
        }
        if (contentDescription != description) contentDescription = description
    }

    /** The size of the page, but never too small to read when a whole page stands on a small screen. */
    private val resultSize get() = max(RESULT_SIZE, minOf(12f * resources.displayMetrics.density * resources.configuration.fontScale / zoom, RESULT_SIZE * 2.2f))
    private fun drawResult(c: Canvas, r: SumMark) {
        paint.style = Paint.Style.FILL; paint.textAlign = Paint.Align.LEFT; paint.textSize = resultSize; paint.typeface = noteFace
        paint.color = if (r.doubt) Token.WARNING.of(settings.darkPaper(doc.kind)) else accent
        c.drawText(r.text, r.x, r.baseline, paint)
        if (r.tried) {
            val one = density / zoom; val box = RectF(r.x, r.baseline - resultSize, r.x + paint.measureText(r.text), r.baseline + 4f).apply { inset(-6f, -4f) }
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.2f * one; paint.pathEffect = DashPathEffect(floatArrayOf(5f * one, 4f * one), 0f); c.drawRoundRect(box, 6f, 6f, paint); paint.pathEffect = null; paint.style = Paint.Style.FILL
        }
        paint.typeface = null
    }
    private fun resultAt(x: Float, y: Float): SumMark? {
        paint.textSize = resultSize; paint.typeface = noteFace; val give = 14f * density / zoom
        return results.firstOrNull { r -> r.page == number && RectF(r.x, r.baseline - resultSize, r.x + paint.measureText(r.text), r.baseline + 4f).apply { inset(-give, -give) }.contains((x - tx) / zoom, (y - ty) / zoom) }.also { paint.typeface = null }
    }

    private fun drawCallout(c: Canvas, callout: Callout) {
        val one = density / zoom
        val shade = if (callout.lost) Token.WARNING.of(settings.darkPaper(doc.kind)) else accent
        val box = RectF(callout.box).apply { inset(-7f * one, -5f * one) }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * one
        paint.color = shade
        paint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * one, 4f * one), 0f)
        c.drawRoundRect(box, 8f * one, 8f * one, paint)
        paint.pathEffect = null
        paint.textSize = 14f * one
        paint.typeface = noteFace
        val wide = paint.measureText(callout.text)
        val view = visibleBox()
        // Under the mark, moved left if it would leave the page.
        val left = minOf(box.left, minOf(view.right, if (free) view.right else PAGE_WIDTH) - wide - 22f * one).coerceAtLeast(view.left + 4f * one)
        val tag = RectF(left, box.bottom + 5f * one, left + wide + 18f * one, box.bottom + 31f * one)
        paint.style = Paint.Style.FILL
        paint.color = settings.paperColor(doc.kind)
        c.drawRoundRect(tag, 7f * one, 7f * one, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = one
        paint.color = shade
        c.drawRoundRect(tag, 7f * one, 7f * one, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        c.drawText(callout.text, tag.left + 9f * one, tag.top + 18f * one, paint)
        paint.typeface = null
    }
    private val noteFace = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)

    /** Where the last few marks on this page are on screen, so popups can leave them visible. */
    fun recentBounds(): RectF? {
        val box = RectF()
        doc.strokes.asReversed().asSequence().filter { it.page == number }.take(4).forEach { box.union(it.bounds()) }
        if (box.isEmpty) return null
        transform.mapRect(box)
        return box.takeIf { it.intersect(0f, 0f, width.toFloat(), height.toFloat()) }
    }

    fun selectionBounds(): RectF? {
        if (selected.isEmpty()) return null
        val box = RectF()
        for (s in doc.strokes) if (s.page == number && s.id in selected) box.union(grid.boundsFor(s))
        if (box.isEmpty) return null
        if (moving) box.offset(moveX, moveY)
        transform.mapRect(box)
        box.inset(-6 * density, -6 * density)
        return box
    }

    private val dash = DashPathEffect(floatArrayOf(5 * density, 4 * density), 0f)
    private fun drawSelection(c: Canvas, box: RectF) {
        val radius = 4 * density
        paint.color = accent
        paint.strokeWidth = 1.5f * density
        paint.style = Paint.Style.STROKE
        paint.pathEffect = dash
        c.drawRoundRect(box, radius, radius, paint)
        paint.pathEffect = null
        paint.style = Paint.Style.FILL
        fun handle(x: Float, y: Float) {
            paint.color = settings.paperColor(doc.kind)
            c.drawCircle(x, y, radius + density * 1.5f, paint)
            paint.color = accent
            c.drawCircle(x, y, radius, paint)
        }
        handle(box.left, box.top)
        handle(box.right, box.bottom)
    }

    /** True while ink under the eraser fades or erased ink dissolves. */
    internal val erasing get() = eraser.active
    /** Where a place on the page is in this view. */
    internal fun screenPoint(x: Float, y: Float): android.graphics.PointF =
        floatArrayOf(x, y).also(transform::mapPoints).let { android.graphics.PointF(it[0], it[1]) }

    private fun drawPreview(c: Canvas) {
        if (hover == null && track.isEmpty() && !eraser.active) return
        c.withMatrix(transform) { drawToolFeedback(this) }
    }

    // Keep View density (pixels per dp) separate from Canvas.density (dpi).
    private fun drawToolFeedback(c: Canvas) {
        val inkNight = settings.darkPaper(doc.kind)
        val paint = previewPaint
        if (!free) c.clipRect(0f, 0f, PAGE_WIDTH, pageH)
        val erasing = live == null && track.isNotEmpty() && (gesture == Mode.ERASE || gesture == Mode.CUT)
        if (erasing || eraser.active) eraser.draw(c, if (erasing) track else emptyList(), eraseRadius, accent, settings.paperColor(doc.kind))
        if (track.isNotEmpty() && live == null && !erasing) {
            val start = track.first()
            val end = track.last()
            paint.color = accent
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * density / zoom
            paint.strokeCap = Paint.Cap.ROUND
            when {
                moving -> Unit
                gesture == Mode.EXCERPT -> c.drawRect(RectF(start.x, start.y, end.x, end.y).apply { sort() }, paint)
                gesture == Mode.LASSO -> c.drawPath(previewPath, paint)
                else -> {
                    paint.color = paperInk(preset.color, preset.tool, inkNight)
                    paint.strokeWidth = preset.width
                    c.drawLine(start.x, start.y, end.x, end.y, paint)
                }
            }
        }
        hover?.let {
            paint.color = accent
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f * density / zoom
            c.drawCircle(it.x, it.y, if (hoverErase) eraseRadius else max(4 * density / zoom, settings.preset.width / 2), paint)
        }
    }

    private var hover: Point? = null
    private var ignoreTouchBefore = 0L
    private var restingHandBefore = 0L
    private var resting = false
    private var blockedTouch = false
    private var hoverErase = false
    private var live: LiveStroke? = null
    private val track = ArrayList<Point>()
    private var pointer = -1
    private var stylus = false
    private var pressure = false
    private var tilt = false
    private var orientation = false
    private var gesture = Mode.WRITE
    private var contactMode = Mode.WRITE
    private var barrelMode: Mode? = null
    private var gamma = settings.gamma
    private var preset = settings.preset
    private var startTime = 0L
    private var lastMs = 0L
    private var moving = false
    private var moveX = 0f
    private var moveY = 0f
    private val eraseRadius get() = 12 * density / zoom

    private fun MotionEvent.isPen(i: Int) =
        getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS || getToolType(i) == MotionEvent.TOOL_TYPE_ERASER

    private fun MotionEvent.erasing(i: Int) = getToolType(i) == MotionEvent.TOOL_TYPE_ERASER ||
        (settings.barrel && isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY))

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!event.isPen(0)) return super.onHoverEvent(event)
        val prior = hover
        val wasErasing = hoverErase
        hover = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT || pointer >= 0) null
            else Point((event.x - tx) / zoom, (event.y - ty) / zoom)
        hoverErase = event.erasing(0) || settings.mode == Mode.CUT || settings.mode == Mode.ERASE
        if (hover != prior || wasErasing != hoverErase) preview.invalidate()
        return true
    }

    // A pen that lands where nothing can be written gets one quiet line saying why, with the way
    // back when there is one. Nothing is ever drawn at the edge in place of the missed stroke.
    private var hint: String? = null
    private var hintAction: (() -> Unit)? = null
    private var hintAt = -10_000L
    private var explained = false
    private val hintBox = RectF()
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hideHint = Runnable { if (hint != null) { hint = null; hintAction = null; invalidate() } }
    internal val hintShown get() = hint
    internal val hintTarget get() = RectF(hintBox)
    /** Where the host's top controls end, in this view's coordinates. Hints are placed below it. */
    var chromeBottom: () -> Float = { 0f }
    private fun hint(now: Long, text: String, label: String? = null, action: (() -> Unit)? = null) {
        if (calibration || now - hintAt < 3000) return
        hintAt = now
        hint = if (label != null && action != null) "$text  ·  $label" else text
        hintAction = action
        removeCallbacks(hideHint)
        postDelayed(hideHint, 3200)
        announceForAccessibility(if (label != null && action != null) "$text. $label is available." else text)
        placeHint()
        invalidate()
    }
    // The whole pill is the target, and the target is never smaller than a fingertip.
    private fun placeHint(): Float {
        val text = hint ?: return 0f
        hintPaint.style = Paint.Style.FILL
        hintPaint.textSize = 14 * density * resources.configuration.fontScale.coerceIn(1f, 1.6f)
        hintPaint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        val tall = max(40 * density, hintPaint.textSize * 2.2f)
        val wide = min(width - 24 * density, hintPaint.measureText(text) + 32 * density)
        // Below the window's own controls, which float over the page.
        val top = (max(topInset, chromeBottom()) + 12 * density).coerceIn(0f, max(0f, height - tall))
        val left = (width - wide) / 2f
        val more = max(0f, 48 * density - tall) / 2
        hintBox.set(left, top - more, left + wide, top + tall + more)
        return more
    }
    private fun drawHint(canvas: Canvas) {
        val text = hint ?: return
        val more = placeHint()
        val dark = settings.darkPaper(doc.kind)
        val pad = 16 * density
        val top = hintBox.top + more
        val tall = hintBox.height() - more * 2
        hintPaint.color = (folio.design.Token.TEXT.of(dark) and 0xffffff) or 0xf4000000.toInt()
        canvas.drawRoundRect(hintBox.left, top, hintBox.right, top + tall, tall / 2, tall / 2, hintPaint)
        hintPaint.color = folio.design.Token.PAPER.of(dark)
        val shown = android.text.TextUtils.ellipsize(text, android.text.TextPaint(hintPaint), hintBox.width() - pad * 2,
            android.text.TextUtils.TruncateAt.END).toString()
        val base = top + tall / 2 - (hintPaint.ascent() + hintPaint.descent()) / 2
        val split = shown.lastIndexOf("\u00b7")
        if (hintAction == null || shown != text || split < 0) canvas.drawText(shown, hintBox.left + pad, base, hintPaint)
        else {
            // The part that acts is in the accent colour, so it reads as a button.
            val said = shown.substring(0, split + 1)
            canvas.drawText(said, hintBox.left + pad, base, hintPaint)
            hintPaint.color = folio.design.Token.ACTION.of(!dark)
            canvas.drawText(shown.substring(split + 1), hintBox.left + pad + hintPaint.measureText(said), base, hintPaint)
        }
    }
    // A hand that came down before the pen may have dragged the page. Put it back where it was.
    private var held: FloatArray? = null
    private var solo = true
    // A hand that settles before the pen nudges the page; a finger that scrolls it moves it far.
    // Only the nudge is undone when the pen lands. A contact the system withdraws as a palm is
    // undone whatever its length.
    private fun revertPan(nudge: Float = Float.MAX_VALUE) {
        val was = held ?: return
        held = null
        if (!solo || tx == was[0] && ty == was[1] && zoom == was[2]) return
        if (zoom != was[2] && nudge < Float.MAX_VALUE || hypot(tx - was[0], ty - was[1]) > nudge) return
        tx = was[0]; ty = was[1]; zoom = was[2]
        PenTrace.note("pan by a resting hand undone")
        updateTransform()
    }
    private fun state() = "tool=${settings.mode} editable=${!readOnly} focus=${hasWindowFocus()} " +
        "owner=${if (pointer >= 0) (if (stylus) "pen" else "touch") else if (guide.pointer >= 0) "ruler" else "none"} " +
        "blocked=$blockedTouch held=${pending.size}"
    /**
     * The window is going away, or the page is being replaced, while a contact may be under way.
     * A pen stroke keeps what has been written so far, exactly as a contact whose end never
     * arrived does; anything else ends with its reason recorded. Nothing is dropped silently.
     */
    fun interrupt(reason: String) {
        // Only ink is kept. A half-finished erase, lasso or passage gesture ends, with its reason recorded.
        if (pointer >= 0 && stylus && live != null) {
            PenTrace.note("$reason: kept the stroke written so far")
            live?.finishSegment()
            finishGesture()
            cancel()
            return
        }
        if (inputActive) PenTrace.lost(reason)
        cancel()
    }

    /**
     * The page is about to be replaced by a rebuild. Returns the pen stroke written so far, finished
     * but not saved, for the host to add to the note as it is after the rebuild; never saves it
     * against this page's older copy of the note. Anything else ends with its reason recorded.
     */
    fun takeStroke(reason: String): Stroke? {
        val active = live
        if (pointer >= 0 && stylus && active != null) {
            live = null
            pointer = -1
            active.finishSegment()
            val stroke = active.finished()
            PenTrace.note("$reason: kept the stroke written so far")
            PenTrace.count(PenTrace.Stage.COMMITTED)
            cancel()
            return stroke
        }
        if (inputActive) PenTrace.lost(reason)
        cancel()
        return null
    }

    fun cancel() {
        eraser.clear()
        // Strokes already finished must still reach the page after the next pause.
        if (handed.isNotEmpty()) { removeCallbacks(pause); postDelayed(pause, WRITING_PAUSE) }
        if (android.os.Build.VERSION.SDK_INT >= 30) requestUnbufferedDispatch(0)
        fingers = 0
        wrote = false
        if (guide.pointer >= 0) {
            guide.release(cancel = true)
            invalidate()
        }
        blockedTouch = true
        if (moving) look()
        if (track.isNotEmpty() || hover != null) preview.invalidate()
        hover = null
        live?.cancel()
        live = null
        pointer = -1
        track.clear()
        moving = false
        previewPath.rewind()
    }

    private fun contactTool(e: MotionEvent, i: Int): Mode = when {
        e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER -> Mode.ERASE
        e.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY) -> barrelMode ?: contactMode
        else -> contactMode
    }

    private fun begin(e: MotionEvent, i: Int, continuing: Boolean = false) {
        require(e.getX(i).isFinite() && e.getY(i).isFinite())
        // A contact can reach the page before the resume that would have told the live layer.
        if (abandoned || stale.isNotEmpty()) returnLiveLayer()
        val x = (e.getX(i) - tx) / zoom
        val y = (e.getY(i) - ty) / zoom
        // Switching tools in the margin continues the same contact, so keep its ink.
        if (!free && !continuing && (x !in 0f..PAGE_WIDTH || y !in 0f..pageH)) {
            blockedTouch = true
            PenTrace.lost("outside the page")
            hint(e.eventTime, "Outside the page", "Recenter") { recenter() }
            return
        }
        explained = false
        if (e.isPen(i)) PenTrace.count(PenTrace.Stage.ACCEPTED)
        removeCallbacks(pause)
        pointer = e.getPointerId(i)
        startTime = e.eventTime
        lastMs = 0
        stylus = e.isPen(i)
        if (stylus) ignoreTouchBefore = startTime + 120
        if (!continuing) {
            preset = settings.preset
            gamma = settings.gamma
            contactMode = settings.mode
            barrelMode = when {
                !stylus || !settings.barrel -> null
                settings.partialBarrel -> Mode.CUT
                else -> Mode.ERASE
            }
        }
        gesture = contactTool(e, i)
        // Not ink, and not lost: the pen check lists these so every contact is accounted for.
        if (stylus && gesture != Mode.WRITE) PenTrace.lost(when (gesture) {
            Mode.ERASE -> "used the eraser"; Mode.CUT -> "used the partial eraser"; Mode.LASSO -> "used the lasso"
            Mode.EXCERPT -> "selected a passage"; else -> "used another tool"
        })
        val device = e.device
        pressure = stylus && (device?.getMotionRange(MotionEvent.AXIS_PRESSURE) != null || e.getPressure(i) > 0)
        tilt = stylus && (device?.getMotionRange(MotionEvent.AXIS_TILT) != null || e.getAxisValue(MotionEvent.AXIS_TILT, i) != 0f)
        orientation = stylus && (device?.getMotionRange(MotionEvent.AXIS_ORIENTATION) != null || e.getOrientation(i) != 0f)
        if (gesture == Mode.LASSO && selected.isNotEmpty()) {
            moving = selectionBounds()?.apply { inset(-16 * density, -16 * density) }
                ?.contains(e.getX(i), e.getY(i)) == true
        }
        keepLiveSurface()
        if (gesture == Mode.WRITE && preset.tool != Tool.HIGHLIGHTER) {
            val dpi = resources.displayMetrics.xdpi.takeIf { it.isFinite() && it > 1f } ?: density * 160
            val cm = 2.54f * zoom / dpi
            live = LiveStroke(wet, stroke(), Matrix(transform), stylus, gamma, cm,
                pageBrush.get(preset, settings.darkPaper(doc.kind)))
            if (holdOpen(preset.tool)) hold.begin()
        }
        consume(e, i, false, continuing)
        // Given to the live layer, or to the preview for tools that have no live ink.
        if (stylus && !continuing && pointer >= 0 && (live == null || live?.wetId != null)) PenTrace.count(PenTrace.Stage.WET)
    }

    private fun stroke() = Stroke(
        tool = preset.tool, color = preset.color, page = number, order = ++order, width = preset.width
    )

    private fun consume(event: MotionEvent, i: Int, finish: Boolean, currentOnly: Boolean = false) {
        for (h in (if (currentOnly) event.historySize else 0)..event.historySize) {
            val current = h == event.historySize
            // Historical events precede the new button state. Do not bridge
            // across a tool switch or change the user's persistent selection.
            if (current && !finish && stylus && contactMode == Mode.WRITE && contactTool(event, i) != gesture) {
                live?.finishSegment()
                finishGesture()
                begin(event, i, continuing = true)
                return
            }
            fun axis(axis: Int): Float {
                val raw = if (current) event.getAxisValue(axis, i) else event.getHistoricalAxisValue(axis, i, h)
                if (axis == MotionEvent.AXIS_X || axis == MotionEvent.AXIS_Y) require(raw.isFinite())
                return if (raw.isFinite()) raw else 0f
            }
            val screenX = axis(MotionEvent.AXIS_X)
            val screenY = axis(MotionEvent.AXIS_Y)
            val projected = if (gesture == Mode.RULER) {
                if (!free) guidePage.set(tx, ty, tx + PAGE_WIDTH * zoom, ty + pageH * zoom)
                guide.project(screenX, screenY, if (free) null else guidePage) ?: continue
            } else null
            var x = ((projected?.x ?: screenX) - tx) / zoom
            var y = ((projected?.y ?: screenY) - ty) / zoom
            if (!free) {
                x = x.coerceIn(0f, PAGE_WIDTH)
                y = y.coerceIn(0f, pageH)
            }
            val time = if (current) event.eventTime else event.getHistoricalEventTime(h)
            lastMs = max(lastMs, time - startTime)
            if (live != null) {
                live!!.add(Sample(x, y, lastMs,
                    if (pressure) axis(MotionEvent.AXIS_PRESSURE).coerceIn(0f, 1f) else null,
                    if (tilt) axis(MotionEvent.AXIS_TILT) else null,
                    if (orientation) axis(MotionEvent.AXIS_ORIENTATION) else null
                ), current && finish)
            } else {
                if (gesture == Mode.CUT || gesture == Mode.ERASE || gesture == Mode.LASSO) {
                    if (track.isEmpty()) previewPath.moveTo(x,y)
                    previewPath.lineTo(x,y)
                }
                track += Point(x, y)
                if (gesture == Mode.ERASE) fadeTouched()
                moveX = x - track.first().x
                moveY = y - track.first().y
            }
        }
        live?.flush()
        if (!finish) {
            if (live == null) (if (moving) dry else preview).invalidate()
            return
        }
        if (stylus) {
            ignoreTouchBefore = event.eventTime + 120
            restingHandBefore = event.eventTime + 1500
        }
        finishGesture()
        if (wrote) {
            wrote = false
            onWritten()
        }
    }

    private fun finishGesture() {
        val active = live
        // Clear first: handing the stroke on can rebuild the page, which must not find it still open.
        live = null
        pointer = -1
        if (active != null) {
            pending[requireNotNull(active.wetId)] = active.stroke.id
            lifted = android.os.SystemClock.uptimeMillis()
            if (hold.held) {
                removeCallbacks(pause)
                postDelayed(pause, WRITING_PAUSE)
            }
            add(active.finished())
            // A highlighter belongs under the writing, and a long run would make the live layer slow.
            if (active.stroke.tool == Tool.HIGHLIGHTER || pending.size >= MAX_LIVE) settle()
        } else completeGesture()
        live = null
        track.clear()
        previewPath.rewind()
        pointer = -1
        if (moving) look()
        moving = false
        if (active == null) preview.invalidate()
    }

    /** Fades the strokes the last piece of the eraser's path crossed. They go when it is lifted. */
    private fun fadeTouched() {
        val last = track.subList(max(0, track.size - 2), track.size)
        val box = RectF(last.first().x, last.first().y, last.first().x, last.first().y).apply { union(last.last().x, last.last().y); inset(-eraseRadius, -eraseRadius) }
        eraser.touch(grid.visible(box).filter { !eraser.touches(it.id) && it.cut(last, eraseRadius, false).isEmpty() })
    }

    private fun completeGesture() {
        if (track.isEmpty()) return
        val start = track.first()
        val end = track.last()
        val bounds = RectF(start.x, start.y, start.x, start.y)
        for (p in track) bounds.union(p.x, p.y)
        when (gesture) {
            Mode.EXCERPT -> {
                if (bounds.width() < 2 || bounds.height() < 2) return
                onRegion(Rect(bounds.left / PAGE_WIDTH, bounds.top / pageH, bounds.right / PAGE_WIDTH, bounds.bottom / pageH))
            }
            Mode.LASSO -> {
                if (moving) {
                    if (moveX == 0f && moveY == 0f) return
                    onEdit(doc.copy(strokes = doc.strokes.map {
                        if (it.id in selected) it.copy(dx = it.dx + moveX, dy = it.dy + moveY) else it
                    }))
                } else {
                    bounds.inset(-10f, -10f)
                    val hits = grid.visible(bounds).filter { it.intersects(track) }
                    val groups = hits.mapNotNull { it.group }.toSet()
                    val ids = hits.map { it.id }.toSet()
                    val all = doc.strokes.filter { it.page == number && (it.id in ids || it.group in groups) }
                    selected = all.map { it.id }.toSet()
                    onSelection(all)
                }
            }
            Mode.ERASE, Mode.CUT -> {
                bounds.inset(-eraseRadius, -eraseRadius)
                val near = grid.visible(bounds).associateBy { it.id }
                val gone = ArrayList<Pair<Point, Int>>()
                val night = settings.darkPaper(doc.kind)
                val edit = doc.strokes.flatMap { s ->
                    if (s.id !in near) return@flatMap listOf(s)
                    s.cut(track, eraseRadius, gesture == Mode.CUT).also { left ->
                        s.lost(left, eraseRadius, track, gesture == Mode.ERASE).mapTo(gone) { it to paperInk(s.color, s.tool, night) }
                    }
                }
                eraser.release(gone, track.toList(), accent, density / zoom)
                if (edit != doc.strokes) onEdit(doc.copy(strokes = edit))
            }
            else -> add(stroke().copy(samples = listOf(Sample(start.x, start.y), Sample(end.x, end.y, lastMs)).distinct()))
        }
    }

    private var fingers = 0
    private var firstId = -1
    private var lastId = -1
    private var canTap = false
    private var centerX = 0f
    private var centerY = 0f
    private var span = 0f
    private var touchX = 0f
    private var touchY = 0f

    private fun pan(e: MotionEvent) {
        val count = min(e.pointerCount, 2)
        val first = e.getPointerId(0)
        val last = e.getPointerId(count - 1)
        val x = (e.getX(0) + e.getX(count - 1)) / 2
        val y = (e.getY(0) + e.getY(count - 1)) / 2
        val distance = hypot(e.getX(0) - e.getX(count - 1), e.getY(0) - e.getY(count - 1))
        require(x.isFinite() && y.isFinite() && distance.isFinite())
        // A hand settling between strokes drifts a little. Scrolling travels further.
        val settling = resting && count == 1 && hypot(x - touchX, y - touchY) < 24 * density
        if (!settling) resting = false
        if (!settling && e.actionMasked == MotionEvent.ACTION_MOVE && fingers == count && first == firstId && last == lastId &&
            pending.isEmpty() && !calibration) {
            val target = if (span <= 2 || distance <= 2) zoom else (zoom * distance / span).coerceIn(base * .03f, base * 10)
            tx = x - (centerX - tx) * target / zoom
            ty = y - (centerY - ty) * target / zoom
            zoom = target
            updateTransform()
        }
        fingers = count
        firstId = first
        lastId = last
        centerX = x
        centerY = y
        span = distance
    }

    private fun linkAt(x: Float, y: Float): Stroke? = links.values.firstOrNull { s ->
        val b = if (s.link in notes) markBounds(s) else grid.boundsFor(s)
        hypot(x - (b.right * zoom + tx) - (if (s.link in notes) 8 * density else 0f), y - (b.top * zoom + ty)) < 24 * density
    }

    /**
     * A pen contact handed over from the focus strip, already mapped into this view. While one is under
     * way the page ignores its own touches (a palm or finger beside the strip), which would otherwise
     * end the forwarded stroke.
     */
    fun dispatchForwarded(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) forwarding = true
        inForward = true
        try { return dispatchTouchEvent(e) } finally {
            inForward = false
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) forwarding = false
        }
    }
    private var forwarding = false
    private var inForward = false
    private var ignoringOwn = false

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) stay()
        if (!inForward) {
            if (forwarding) ignoringOwn = true
            if (ignoringOwn) {
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) ignoringOwn = false
                return true
            }
        }
        if (!PenTrace.on) return route(e)
        val action = e.actionMasked
        if (e.isPen(e.actionIndex) && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN))
            PenTrace.count(PenTrace.Stage.CANVAS)
        val handled = route(e)
        // What the page made of the event: who owns the contact now, and whether it was refused.
        PenTrace.pointer("page", e, state())
        return handled
    }
    private fun route(e: MotionEvent): Boolean {
        val i = e.actionIndex
        val id = e.getPointerId(i)
        val action = e.actionMasked
        val pen = e.isPen(i)
        if (action == MotionEvent.ACTION_CANCEL) {
            if (inputActive) PenTrace.lost("stream cancelled by the system")
            revertPan()
            cancel()
            return true
        }
        if (action == MotionEvent.ACTION_DOWN) {
            // Only a finger or a mouse uses the pill. A pen that lands on it writes, as everywhere on the paper.
            if (hint != null && !pen && hintBox.contains(e.x, e.y)) {
                val act = hintAction
                hideHint.run()
                cancel()
                act?.invoke()
                return true
            }
            cancel()
            solo = true
            held = if (pen) null else floatArrayOf(tx, ty, zoom)
            onContact()
            blockedTouch = false
            canTap = true
            touchX = e.x
            touchY = e.y
            resting = !pen && e.eventTime < restingHandBefore
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        try {
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.pointerCount > 1) canTap = false
                    if (!pen && e.pointerCount > 1) solo = false
                    if (pointer >= 0 && stylus) {
                        // A palm or a finger never takes a stroke from the pen. A pen contact while
                        // the tracked one is gone means its end was never delivered: keep that ink
                        // and start the new stroke once.
                        val old = e.findPointerIndex(pointer)
                        if (!pen || old >= 0 && old != i) return true
                        PenTrace.note("a new pen contact replaced one that never ended")
                        live?.finishSegment()
                        finishGesture()
                    }
                    val touch = e.getToolType(i) == MotionEvent.TOOL_TYPE_FINGER
                    if (!pen && (blockedTouch || touch && (e.eventTime < ignoreTouchBefore || e.getTouchMajor(i) > 52f * density))) {
                        cancel()
                        return true
                    }
                    // Holding the ruler with one hand while drawing keeps it where it was moved.
                    if (pen && guide.pointer >= 0) {
                        guide.release(cancel = false)
                        invalidate()
                    }
                    if (pointer >= 0 || guide.pointer >= 0) cancel()
                    blockedTouch = false
                    if (touch && e.pointerCount == 1 && showGuide && guide.begin(id, e.x, e.y)) {
                        canTap = false
                        return true
                    }
                    if (touch && e.pointerCount == 1 && linkAt(e.x, e.y) != null) {
                        pan(e)
                        return true
                    }
                    val mode = settings.mode
                    val fingerDraws = settings.finger || mode == Mode.EXCERPT || mode == Mode.LASSO
                    if (!readOnly && mode != Mode.PAN &&
                        (pen || e.pointerCount == 1 && (touch && fingerDraws || e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE))) {
                        if (pen) {
                            revertPan(48 * density)
                            // requestUnbufferedDispatch(event) honours only ACTION_DOWN and MOVE. A pen that lands
                            // after a resting palm arrives as POINTER_DOWN, so ask by source instead.
                            if (action == MotionEvent.ACTION_POINTER_DOWN && android.os.Build.VERSION.SDK_INT >= 30)
                                requestUnbufferedDispatch(android.view.InputDevice.SOURCE_CLASS_POINTER)
                            else requestUnbufferedDispatch(e)
                        }
                        begin(e, i)
                        if (live == null) settle()
                    } else {
                        // The pen moves the page here by design. Say so once, with the way back.
                        if (pen && !explained) {
                            if (readOnly) lockNote?.let {
                                explained = true
                                PenTrace.lost("page takes no ink")
                                hint(e.eventTime, it, "Turn on", onUnlock)
                            } else if (mode == Mode.PAN) {
                                explained = true
                                PenTrace.lost("pan tool")
                                hint(e.eventTime, "Pan tool is on", "Write", onWrite)
                            }
                        }
                        settle()
                        pan(e)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (blockedTouch) return true
                    if (guide.pointer >= 0) {
                        val index = e.findPointerIndex(guide.pointer)
                        if (index < 0 || e.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER ||
                            e.getTouchMajor(index) > 52f * density) cancel()
                        else {
                            guide.move(e.getX(index), e.getY(index), width, height)
                            invalidate()
                        }
                    } else if (pointer < 0) {
                        if ((0 until e.pointerCount).any { e.getToolType(it) == MotionEvent.TOOL_TYPE_FINGER &&
                                e.getTouchMajor(it) > 52f * density }) { revertPan(); cancel() }
                        else pan(e)
                    } else {
                        val index = e.findPointerIndex(pointer)
                        if (index == -1 || e.isPen(index) != stylus) { PenTrace.lost("tracked pointer vanished"); cancel() }
                        else if (!stylus && e.getTouchMajor(index) > 52f * density) cancel()
                        else consume(e, index, false)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    if (blockedTouch) return true
                    if (id == guide.pointer) {
                        if (e.flags and MotionEvent.FLAG_CANCELED != 0 || e.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER ||
                            e.getTouchMajor(i) > 52f * density) cancel()
                        else {
                            guide.move(e.getX(i), e.getY(i), width, height)
                            guide.release(cancel = false)
                            invalidate()
                        }
                    } else if (id == pointer) {
                        if (e.flags and MotionEvent.FLAG_CANCELED != 0 || pen != stylus ||
                            !pen && e.getTouchMajor(i) > 52f * density) {
                            PenTrace.lost(if (e.flags and MotionEvent.FLAG_CANCELED != 0) "pointer cancelled by the system" else "contact changed kind")
                            cancel()
                        } else consume(e, i, true)
                        if (stylus) blockedTouch = true
                    } else if (pointer >= 0 && action == MotionEvent.ACTION_UP) {
                        // The last pointer left and the tracked one was never reported up.
                        // Keep what was drawn instead of leaving a stroke open for ever.
                        PenTrace.note("stream ended without the tracked pointer")
                        live?.finishSegment()
                        finishGesture()
                        blockedTouch = true
                    } else if (action == MotionEvent.ACTION_UP && canTap && fingers == 1 &&
                        e.flags and MotionEvent.FLAG_CANCELED == 0 &&
                        hypot(e.x - touchX, e.y - touchY) < 6 * density) {
                        val linked = linkAt(e.x, e.y)
                        if (linked != null) {
                            fingers = 0
                            onLink(linked)
                            return true
                        }
                        resultAt(e.x, e.y)?.let { fingers = 0; onResult(it.id); return true }
                        doc.excerpts.lastOrNull { excerpt ->
                            excerpt.hash == doc.pdfHash && excerpt.sourceId == doc.id && excerpt.page == number &&
                                excerpt.rects.any { it.pageBox().contains((e.x - tx) / zoom, (e.y - ty) / zoom) }
                        }?.let(onExcerpt)
                    }
                    if (!pen && e.flags and MotionEvent.FLAG_CANCELED != 0) revertPan()
                    else if (action == MotionEvent.ACTION_UP) held = null
                    fingers = 0
                    if (pointer < 0) remember()
                }
            }
        } catch (_: IllegalArgumentException) {
            cancel()
            onError("Invalid input sample. Please repeat that stroke.")
        }
        return true
    }
}
