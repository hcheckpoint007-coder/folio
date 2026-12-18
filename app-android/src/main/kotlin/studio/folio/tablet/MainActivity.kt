package studio.folio.tablet

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import folio.*
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal open class MainActivity : Activity() {
    protected open val profileName = "library"
    /** Where this profile keeps its notes. */
    protected open fun libraryRoot() = File(filesDir, profileName)
    /** The page and its frame exist: the library has opened. */
    val pageReady get() = ::sheet.isInitialized && ::panel.isInitialized
    val prefs by lazy { getSharedPreferences(if (profileName == "library") "folio" else "folio-$profileName", MODE_PRIVATE) }
    val settings = PenSettings()
    var colors = Colors(false)
    lateinit var store: Store
    lateinit var services: Services
    val main = Handler(Looper.getMainLooper())
    private val db = object : ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(48)) {
        override fun terminated() {
            if (this@MainActivity::store.isInitialized) store.close()
        }
    }
    private val pages = Executors.newSingleThreadExecutor()
    // The editor owns its mutable buffer. Copy it once per save burst (or sooner
    // if an action asks for a snapshot), never once per keystroke in a long draft.
    private var pendingText: android.text.Editable? = null
    var doc = Doc()
        get() {
            if (Looper.myLooper() === Looper.getMainLooper()) pendingText?.let {
                field = field.copy(text = it.toString())
                pendingText = null
            }
            return field
        }
        private set
    var page = 0
        private set
    var pageHeight = PAGE_HEIGHT
    var textMode = false
    var preview = false
    var focusMode = false
    var split: Doc? = null
    var splitNumber = 0
    lateinit var desk: LinearLayout
    lateinit var bar: LinearLayout
    lateinit var bottom: LinearLayout
    lateinit var panel: FrameLayout
    lateinit var sheet: InkPage
    private var left: InkPage? = null
    /** The passive reference pane beside a draft, if shown. Read-only access for citations. */
    internal val referencePane: InkPage? get() = left
    var overflowAnchor: View? = null
    var creationAnchor: View? = null
    var librarySheet: android.app.Dialog? = null
    var creatingNote = false
    var inspector: PopupWindow? = null
    var inspectorAnchor: View? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // PopupWindow's OUTSIDE notification may precede its first layout.
        // Hit-test the actual DOWN against the current tool instead, without
        // consuming the event or dropping the first stylus sample.
        if (PenTrace.on) {
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                val tool = event.getToolType(event.actionIndex)
                if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) PenTrace.count(PenTrace.Stage.WINDOW)
            }
            PenTrace.pointer("window", event, "panel=${inspector != null} dialog=${selectionDialog != null} text=$textMode")
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && inspector != null) {
            val bounds = android.graphics.Rect()
            if (inspectorAnchor?.getGlobalVisibleRect(bounds) != true ||
                !bounds.contains(event.x.toInt(), event.y.toInt())) dismissInspector()
        }
        return super.dispatchTouchEvent(event)
    }

    internal var markupButton: View? = null
    /** Why the active page takes no ink right now, in the words shown to a pen that tries. */
    internal fun lockNote() = if (markupOn) null else "Markup is off"

    lateinit var directAI: AiConnections
    var selectionDialog: android.app.AlertDialog? = null

    private fun closeSelectionDialog() {
        val popup = selectionDialog ?: return
        selectionDialog = null
        directAI.cancel()
        popup.dismiss()
    }
    var markupOn = true
    var paperReady = true
    var noteTime = 0L
    var collapsed = false
    var autoHide = false
    var shelf: View? = null
    private var shownDocument = ""
    private var shownPage = -1
    var saveProblem: TextView? = null
    var selectionBar: View? = null
    var editor: EditText? = null
    var status: TextView? = null
    var count: TextView? = null
    var zoomText: TextView? = null
    var titleView: TextView? = null
    var pendingPaper: PaperDestination? = null
    var pendingOutput: ((OutputStream) -> Unit)? = null
    var reattach: Excerpt? = null
    private var opening = true
    private var failed = false
    private var dirtyText = false
    private val queue = ArrayDeque<Doc>()
    private var writing = false
    private val writes get() = synchronized(queue) { queue.size + if (writing) 1 else 0 }
    private var localBase: Doc? = null
    private var persisted: Doc? = null
    private var typingSince = 0L
    private class Change(val document: Doc, val page: Int, val views: PageViews? = null)
    private val undo = ArrayDeque<Change>()
    private val redo = ArrayDeque<Change>()
    var copiedInk: Pair<String, List<Stroke>>? = null
    private var afterSave: (() -> Unit)? = null
    private val saveText = Runnable { flush() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        settings.night = prefs.getBoolean("night", resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        // Launch extras come from other apps. Never let them add samples to the real library.
        val sample = BuildConfig.DEBUG && profileName != "library" && intent.getBooleanExtra("sample", false)
        if (sample) settings.night = intent.getBooleanExtra("night", false)
        markupOn=prefs.getBoolean("markup",true)
        collapsed=prefs.getBoolean("collapsed",false)
        autoHide=prefs.getBoolean("autoHide",false)
        settings.finger = prefs.getBoolean("finger", false)
        settings.barrel = prefs.getBoolean("barrel", true)
        settings.partialBarrel = prefs.getBoolean("partialBarrel", false)
        settings.paperTone = PaperTone.entries.firstOrNull { it.name == prefs.getString("paperTone", null) } ?: PaperTone.AUTO
        settings.paperRule = PaperRule.entries.firstOrNull { it.name == prefs.getString("paperRule", null) } ?: PaperRule.AUTO
        settings.ruleSpacing = prefs.getInt("ruleSpacing", 24).coerceIn(8,64)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                leaveSurface()
            }
        }
        settings.gamma = prefs.getFloat("gamma", .65f)
        settings.preset = favorite(prefs.getInt("favorite", 0))
        colors = Colors(settings.night)
        setContentView(label("Opening Folio…", 20, colors.accent, true).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(colors.desk)
        })
        val shared = if (state == null) sharedPdf(intent) else null
        work({
            store = Store(libraryRoot())
            val prior = prefs.getString("last", null)?.let(store::get)?.takeUnless { it.deleted }
            val value = if (sample) store.sample() else prior ?: store.firstActive() ?: blankNote().doc
            val otherId = if (sample) {
                if (intent.getBooleanExtra("split", false)) "sample-paper" else null
            } else prefs.getString("split.${value.id}", null)
            value to otherId?.let(store::get)?.takeIf { !it.deleted && it.kind == Kind.PDF }
        }, failure = {
            dialog("Library unavailable", label("Folio could not open this library. Check available storage and try again. Your files have been left in place."), "Retry") { recreate() }
        }) { value ->
            services = Services(this, store, profileName == "library" && !BuildConfig.TRIAL) { refresh() }
            if (shown) services.foreground(true)
            directAI = AiConnections(this, AiIdentity(this), profileName == "library")
            opening = false
            val companion = value.second
            val splitPage = if (sample || companion == null) 0
                else prefs.getInt("page.${companion.id}", 0).coerceIn(0, companion.pages - 1)
            open(value.first, withPaper = companion, at = splitPage)
            startInkIndex()
            if (state?.getString("resumeId") == value.first.id) {
                focusMode = state.getBoolean("focus")
                settings.mode = Mode.entries.firstOrNull { it.name == state.getString("tool") } ?: Mode.WRITE
                if (focusMode || settings.mode != Mode.WRITE) render()
            }
            if (shared != null) receivePaper(shared)
        }
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (!opening && ::sheet.isInitialized) {
            rememberCursor()
            val anchor = inspector?.contentView?.tag
            sheet.remember()
            render()
            if (anchor != null) panel.post {
                val view = shelf?.findViewWithTag<View>(anchor) ?: return@post
                val index = if (anchor == "eraser") -1 else prefs.getInt("favorite",0)
                inspectNib(view,index,anchor == "width")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedPdf(intent)?.let { if (!opening) receivePaper(it) }
    }

    private fun sharedPdf(intent: Intent): Uri? {
        if (intent.action != Intent.ACTION_SEND || intent.type != "application/pdf") return null
        val uri = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        return uri?.takeIf { it.scheme == "content" }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (!opening) {
            outState.putString("resumeId",doc.id)
            outState.putBoolean("focus",focusMode)
            outState.putString("tool",settings.mode.name)
        }
        super.onSaveInstanceState(outState)
    }

    private var shown = false

    override fun onStart() {
        super.onStart()
        shown = true
        if (::services.isInitialized) services.foreground(true)
    }

    override fun onStop() {
        shown = false
        if (::services.isInitialized) services.foreground(false)
        super.onStop()
    }

    override fun onPause() {
        if (!opening) {
            rememberCursor()
            prefs.edit().putBoolean("partialBarrel", settings.partialBarrel)
                .putString("paperTone",settings.paperTone.name).putString("paperRule",settings.paperRule.name)
                .putInt("ruleSpacing",settings.ruleSpacing).apply()
            sheet.interrupt("the app left the screen")
            sheet.remember()
            left?.remember()
            flush()
        }
        super.onPause()
    }

    override fun onDestroy() {
        closeSelectionDialog()
        dismissInspector()
        librarySheet?.dismiss()
        if (::directAI.isInitialized) directAI.close()
        if (::services.isInitialized) services.close()
        if (::sheet.isInitialized) sheet.pdf?.close()
        left?.pdf?.close()
        pages.shutdown()
        db.shutdown()
        super.onDestroy()
    }

    fun <T> work(
        task: () -> T,
        failure: (Exception) -> Unit = { notice("Could not finish. Check the file, permissions and free space.") },
        done: (T) -> Unit
    ) {
        try {
            db.execute {
                val value = try { task() } catch (error: Exception) {
                    main.post { if (!isDestroyed) failure(error) }
                    return@execute
                }
                main.post { if (!isDestroyed) done(value) }
            }
        } catch (busy: RejectedExecutionException) { failure(busy) }
    }

    private val laterRefresh = Runnable { refresh() }
    private var conflictsShown = 0

    /** True while a pen stroke is drawn or the keyboard is composing a word: the page must not change under it. */
    // Strokes still on the live layer count too: replacing the page then defers, and a deferred
    // replacement must never apply a copy fetched before the next stroke was saved.
    private fun busyWriting() = !mayRefresh(::sheet.isInitialized && (sheet.inputActive || sheet.unsettled > 0),
        editor?.text?.let { android.view.inputmethod.BaseInputConnection.getComposingSpanStart(it) >= 0 } == true)

    /** Show what another device changed. A stroke in progress or a word being composed always finishes first. */
    fun refresh() {
        if (opening || isDestroyed) return
        main.removeCallbacks(laterRefresh)
        if (busyWriting()) { main.postDelayed(laterRefresh, 250); return }
        saved {
            val active = doc
            work({ store.get(active.id) to store.conflicts().size }) { (next, conflicts) ->
                if (busyWriting()) { main.postDelayed(laterRefresh, 250); return@work }
                if (doc === active && next != null && next != active) {
                    closeSelectionDialog()
                    // Fetched for exactly this copy: if anything was saved meanwhile, fetch again instead.
                    if (next.deleted) library() else if (doc === active) reopen(next) else refresh()
                }
                // Say it once per new conflict, not after every exchange.
                if (conflicts > conflictsShown) notice("Conflicting copies retained. Review in Library.")
                conflictsShown = conflicts
            }
        }
    }

    /** Opens the newer copy of the open document where the person was: same page, caret and scroll. */
    private fun reopen(next: Doc) {
        val input = editor
        val before = doc.text
        val caret = input?.selectionEnd ?: -1
        val scroll = input?.scrollY ?: 0
        open(next, page, withPaper = split, at = splitNumber)
        val after = editor ?: return
        if (input == null || after === input || caret < 0) return
        after.setSelection(keepCaret(before, after.text.toString(), caret))
        after.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (after.viewTreeObserver.isAlive) after.viewTreeObserver.removeOnPreDrawListener(this)
                val room = (after.layout?.height ?: 0) + after.totalPaddingTop + after.totalPaddingBottom - after.height
                after.scrollTo(0, scroll.coerceIn(0, room.coerceAtLeast(0)))
                return true
            }
        })
    }

    fun open(value: Doc, target: Int? = null, offset: Int? = null, withPaper: Doc? = null,
             at: Int = 0, modifiedAt: Long = 0L, onShown: (() -> Unit)? = null) {
        if (writes > 0 || dirtyText || failed || (persisted != null && persisted !== doc)) {
            saved { open(value, target, offset, withPaper, at, modifiedAt, onShown) }
            return
        }
        if (::sheet.isInitialized && sheet.deferNavigation {
                open(value, target, offset, withPaper, at, modifiedAt, onShown)
            }) return
        val reuse = value.id != doc.id && (value.kind == Kind.NOTE || value.kind == Kind.CANVAS) &&
            withPaper == null && offset == null && value.pdfHash == null && preparePaperChange()
        librarySheet?.dismiss()
        if (::directAI.isInitialized) directAI.cancel()
        rememberCursor()
        undo.clear()
        redo.clear()
        reattach = null
        if (value.id != doc.id) copiedInk = null
        doc = value
        localBase = value
        persisted = value
        page = (target ?: prefs.getInt("page.${doc.id}", 0)).coerceIn(0, value.pages - 1)
        prefs.edit().putString("last", doc.id).putInt("page.${doc.id}", page).apply()
        textMode = offset != null || prefs.getBoolean("text.${doc.id}", value.kind == Kind.DRAFT)
        preview = offset == null && textMode && prefs.getBoolean("preview.${doc.id}", false)
        split = withPaper
        splitNumber = at
        focusMode = false
        settings.mode = Mode.WRITE
        noteTime = modifiedAt
        if (reuse && !textMode) {
            prefs.edit().remove("split.${value.id}").apply()
            if (noteTime > 0L) refreshDate() else status?.text = ""
            titleView?.apply {
                text = value.notebook.ifBlank { value.project }
                contentDescription = getString(R.string.open_details, value.title)
            }
            changePaper()
        } else render()
        if (noteTime == 0L) work({ store.lastModified(value.id) }) { time ->
            if(doc.id==value.id && noteTime==0L) { noteTime=time;refreshDate() }
        }
        if (offset != null) editor?.apply {
            requestFocus()
            setSelection(offset.coerceIn(0, length()))
        }
        onShown?.invoke()
    }

    fun create(value: Doc = Doc(title = "Quick note")) = saved {
        val active = doc
        work({ store.save(value) }) {
            if (active === doc) open(it.doc, modifiedAt = it.timestamp) else notice("Saved in ${it.doc.project}")
        }
    }

    private fun recordUndo(views: PageViews? = null) {
        if (undo.size >= 80) undo.removeFirst()
        undo.addLast(Change(doc, page, views))
        redo.clear()
    }

    fun edit(next: Doc, record: Boolean = true, freehand: Boolean = false, priorViews: PageViews? = null, targetPage: Int? = null) {
        require(next.id == doc.id)
        flush()
        keepDraft()
        if (record) recordUndo(priorViews)
        val previous = doc
        doc = next
        page = (targetPage ?: page).coerceIn(0, next.pages - 1)
        if (targetPage != null) prefs.edit().putInt("page.${doc.id}", page).apply()
        if (targetPage != null || previous.text != next.text || previous.pages != next.pages) render()
        else {
            sheet.show(next, page, pageHeight)
            if (previous.title != next.title || previous.project != next.project || previous.notebook != next.notebook) titleView?.apply {
                text = if(textMode) next.title else next.notebook.ifBlank { next.project }
                contentDescription = getString(R.string.open_details, next.title)
            }
        }
        enqueue(freehand || !record && previous.strokes !== next.strokes)
        if (freehand && ::services.isInitialized && !next.localOnly) services.afterInk(next)
    }

    fun typed(value: android.text.Editable) {
        val dirtyBefore = dirtyText
        if (!dirtyText) {
            keepDraft()
            recordUndo()
            typingSince = android.os.SystemClock.uptimeMillis()
        }
        dirtyText = true
        pendingText = value
        if (!dirtyBefore) updateState()
        main.removeCallbacks(saveText)
        main.postDelayed(saveText, minOf(280L, maxOf(0L, 1100L - (android.os.SystemClock.uptimeMillis() - typingSince))))
    }

    fun flush() {
        main.removeCallbacks(saveText)
        if (dirtyText) {
            dirtyText = false
            enqueue()
        }
    }

    // Keep one drain job in the executor. If storage falls behind, coalesce only the
    // newest snapshots. Every snapshot contains all finished edits up to that point.
    private fun enqueue(inkEdit: Boolean = false) {
        val submit = synchronized(queue) {
            if (queue.size >= 8) queue.removeLast()
            queue.addLast(doc)
            (!writing).also { writing = true }
        }
        if (submit) try {
            db.execute(::drain)
        } catch (_: RejectedExecutionException) {
            synchronized(queue) { writing = false }
            writeError()
            return
        }
        // Dispatch the durable write immediately. Sample the actual save state
        // before the next traversal, avoiding two toolbar layouts when a pen
        // commit finishes between frames. Slow writes still show Saving.
        if (!inkEdit) updateState()
        else if (!stateScheduled) {
            stateScheduled = true
            Choreographer.getInstance().postFrameCallback {
                stateScheduled = false
                if (!isDestroyed) updateState()
            }
        }
    }

    private var stateScheduled = false

    private fun writeError() {
        failed = true
        afterSave = null
        updateState()
        notice("Not saved. Keep Folio open, free space and tap Retry.")
    }

    private fun drain() {
        while (true) {
            val snapshot = synchronized(queue) {
                queue.removeFirstOrNull() ?: run { writing = false; return }
            }
            var savedAt=0L
            val result = try {
                val base = localBase
                val revision = if (base == null) store.save(snapshot) else store.save(snapshot, base)
                savedAt=revision.timestamp
                localBase = snapshot
                revision.doc
            } catch (_: Exception) { null }
            // A decoded revision can own a new list of thousands of equal
            // strokes. Do the deep comparison here, off the input thread.
            val reconciled = result != null && result != snapshot
            val done = synchronized(queue) { queue.isEmpty().also { if (it) writing = false } }
            main.post {
                if (isDestroyed) return@post
                if (result == null) {
                    if (snapshot === doc && done) writeError()
                    return@post
                }
                if (snapshot.id != doc.id) return@post
                persisted = snapshot
                if(savedAt/60000 != noteTime/60000) { noteTime=savedAt;refreshDate() }
                if (snapshot === doc && done) failed = false
                // The pending callback reads the newest write state before
                // traversal. Never defer the commit, retry or navigation.
                if (!stateScheduled) updateState()
                if (done && writes == 0 && !dirtyText && snapshot === doc) {
                    // The store holds the merged copy and the next save merges again, so waiting is safe.
                    if (reconciled && busyWriting()) main.postDelayed(laterRefresh, 250)
                    else if (reconciled) reopen(result)
                    val resume = afterSave
                    afterSave = null
                    resume?.invoke()
                }
            }
            if (done) return
        }
    }

    fun saved(action: () -> Unit) {
        flush()
        if (failed) {
            notice("Tap Retry before leaving this page.")
            return
        }
        if (writes > 0 || persisted !== doc) afterSave = action else action()
    }

    fun undo(forward: Boolean = false) {
        flush()
        val source = if (forward) redo else undo
        val target = if (forward) undo else redo
        val next = source.removeLastOrNull() ?: return
        target.addLast(Change(doc, page, next.views?.let { PageViews.read(this) }))
        clearSelection()
        next.views?.apply(this)
        val structural = next.views != null || next.document.pages != doc.pages
        edit(next.document, record = false, targetPage = if (structural) next.page else null)
    }

    var undoButton: View? = null
    var redoButton: View? = null

    fun updateState() {
        if (failed && saveProblem == null && ::panel.isInitialized) {
            saveProblem = button("Could not save · Retry") { statusAction() }.apply {
                setTextColor(colors.warn)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                background = round(colors.surface,12,colors.warn)
            }
            panel.addView(saveProblem,FrameLayout.LayoutParams(WRAP,WRAP,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        } else if (!failed && saveProblem != null) {
            panel.removeView(saveProblem)
            saveProblem = null
        }
        status?.apply {
            val label = when {
                failed -> "Retry"
                writes > 0 || dirtyText || persisted !== doc -> "Saving…"
                !wideToolbar() -> "Saved"
                else -> (if (::services.isInitialized) services.syncLabel() else null) ?: "Saved on this tablet"
            }
            if (textMode && text != label) text = label
            val tint = when {
                failed -> colors.warn
                !textMode && !settings.night -> 0xff737373.toInt()
                else -> colors.soft
            }
            if (currentTextColor != tint) setTextColor(tint)
            val spoken = if (failed) "Retry. Unable to save" else "$label. Pair and sync"
            if (contentDescription != spoken) contentDescription = spoken
            accessibilityLiveRegion = if (failed) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        fun View.showAvailability(active: Boolean) {
            if (isEnabled != active) isEnabled = active
            val opacity = if (active) 1f else if (textMode) .33f else .55f
            if (alpha != opacity) alpha = opacity
        }
        undoButton?.showAvailability(undo.isNotEmpty())
        redoButton?.showAvailability(redo.isNotEmpty())
        (shelf as? Palette)?.history(undo.isNotEmpty(),redo.isNotEmpty())
    }

    fun statusAction() {
        if (failed || persisted !== doc && writes == 0 && !dirtyText) enqueue() else saved { services.sync() }
    }

    // Replacing the content view destroys the low-latency SurfaceView.
    // Only retain a settled, single-pane handwriting layout.
    private fun preparePaperChange() = !textMode && !focusMode && split == null &&
        (doc.kind == Kind.NOTE || doc.kind == Kind.CANVAS) && doc.pdfHash == null &&
        ::sheet.isInitialized && shownDocument == doc.id && shownPage == page &&
        (shelf as? Palette)?.dragging != true && sheet.run {
            // Clear any remaining guide, pan or selection gesture.
            cancel()
            canChangePaper()
        }

    private fun changePaper() {
        // The recent-ink action is a child of the retained panel and belongs
        // only to its original page, even when the document is unchanged.
        services.hideOffer()
        closeSelectionDialog()
        dismissInspector()
        clearSelection()
        shownDocument = doc.id
        shownPage = page
        pageHeight = PAGE_HEIGHT
        paperReady = true
        sheet.readOnly = !markupOn
        sheet.lockNote = lockNote()
        // show saves the outgoing viewport, resets ink, selection and
        // accessibility state, and restores the incoming viewport.
        sheet.show(doc, page)
        sheet.invalidate()
        // The window content is kept, so name the new page for screen readers.
        sheet.accessibilityPaneTitle = "${doc.title}, page ${page + 1}"
        penShelf()
        updateState()
    }

    fun gotoPage(index: Int, onShown: (() -> Unit)? = null) {
        if (index !in 0 until doc.pages) return
        if (::sheet.isInitialized && sheet.deferNavigation { gotoPage(index, onShown) }) return
        val reuse = index != page && preparePaperChange()
        page = index
        prefs.edit().putInt("page.${doc.id}", index).apply()
        if (reuse) changePaper() else render()
        onShown?.invoke()
    }

    private fun pane(value: Doc, number: Int, passive: Boolean): InkPage {
        val view = InkPage(this, settings)
        view.readOnly = passive || !markupOn
        if (!passive) {
            // A pen that cannot write here is told why once, with the control that fixes it.
            view.lockNote = lockNote()
            view.onUnlock = { if (!markupOn) markupButton?.performClick() }
            view.onWrite = { chooseMode(Mode.WRITE) }
        }
        if (!passive) {
            view.onContact = { dismissInspector(); services.hideOffer() }
            view.onWritten = {
                if(autoHide && !collapsed && !focusMode && inspector==null && (shelf as? Palette)?.dragging==false)
                    minimize(true)
            }
            view.onEdit = {
                val before = doc
                edit(it, freehand = view.writingStroke)
                inkSaved(before, doc)
            }
            view.chromeBottom = {
                val a = IntArray(2); val b = IntArray(2)
                bar.getLocationInWindow(a); view.getLocationInWindow(b)
                (a[1] + bar.height - b[1]).toFloat()
            }
            view.onSelection = { items ->
                selection(items)
                selectionBar?.apply {
                    accessibilityPaneTitle = "Handwriting selection"
                    if (!isInTouchMode) requestFocus(View.FOCUS_FORWARD)
                }
            }
            view.onRegion = { selectPassage(it) }
            view.onZoom = { scale ->
                val percent = Math.round(scale * 100)
                zoomText?.apply {
                    text = getString(R.string.zoom, percent)
                    contentDescription = getString(R.string.zoom_control, percent)
                }
            }
            view.onError = { notice(it) }
        }
        // The active page can outlive many notebooks. Capture only a passive PDF.
        view.onExcerpt = if (passive) { excerpt -> passageDetails(value, excerpt) }
            else { excerpt -> passageDetails(doc, excerpt) }
        view.onLink = { inkLinks(listOf(it)) }
        view.onLinks = { inkLinks(it) }
        view.onPage = { index ->
            if (passive) {
                splitNumber = index
                render()
                left?.requestFocus()
            } else {
                gotoPage(index) { sheet.requestFocus() }
            }
        }
        view.show(value, number)
        if (!passive) paperReady = value.pdfHash == null
        if (value.pdfHash != null) {
            view.readOnly = true
            val tiles = PdfTiles(store.blob(requireNotNull(value.pdfHash)), number, pages, view) {
                view.readOnly = true
                notice("Could not open this PDF page. The original was kept.")
            }
            view.pdf = tiles
            tiles.open { h ->
                view.readOnly = passive || !markupOn
                if (!passive) { pageHeight = h;paperReady = true; view.lockNote = lockNote() }
                view.show(if (passive) value else doc, number, h, true)
                view.afterPaper?.invoke()
                view.afterPaper = null
            }
        }
        return view
    }

    fun rememberCursor() {
        editor?.let { prefs.edit().putInt("cursor.${doc.id}", it.selectionEnd.coerceAtLeast(0)).apply() }
    }

    fun render() {
        closeSelectionDialog()
        dismissInspector()
        val retained = if (::sheet.isInitialized && shownDocument == doc.id && shownPage == page && !textMode)
            sheet.selected else emptySet()
        shownDocument = doc.id
        shownPage = page
        saveProblem = null
        overflowAnchor = null
        creationAnchor = null
        undoButton = null
        redoButton = null
        status = null
        // Focus writing survives a rebuild of the same page (rotation, a resize, a toolbar change).
        val strip = if (pageReady) focusStrip?.let { Triple(doc.id, page, it.window.top) } else null
        if (strip != null) main.post {
            if (!isDestroyed && pageReady && focusStrip == null && doc.id == strip.first && page == strip.second && !textMode)
                openFocusStrip(top = strip.third)
        }
        if (::sheet.isInitialized) {
            // A stroke in progress joins the note as it is after the change that caused this rebuild.
            sheet.takeStroke("the page was rebuilt")?.let { kept ->
                main.post {
                    if (!isDestroyed && doc.strokes.none { it.id == kept.id } && kept.page in 0 until doc.pages)
                        edit(doc.copy(strokes = doc.strokes + kept))
                }
            }
            sheet.remember()
            sheet.pdf?.close()
        }
        left?.remember()
        left?.pdf?.close()
        left = null
        shelf = null
        selectionBar = null
        editor = null
        count = null
        zoomText = null
        pageHeight = PAGE_HEIGHT
        colors = Colors(settings.night)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            if (!textMode) {
                systemBarsBehavior=androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.statusBars())
            } else show(WindowInsetsCompat.Type.statusBars())
            isAppearanceLightStatusBars = !settings.night
            isAppearanceLightNavigationBars = !settings.night
        }
        desk = column().apply { setBackgroundColor(colors.surface) }
        ViewCompat.setOnApplyWindowInsetsListener(desk) { v, insets ->
            val padding = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        bar = row()
        if (textMode && !focusMode) {
            desk.mount(bar, FILL)
            desk.mount(View(this).apply { setBackgroundColor(colors.rule) }, FILL, 1)
        }
        // The page paints its entire background. Only the text and split
        // layouts need a desk layer underneath.
        val body = row().apply { if (textMode || split != null) setBackgroundColor(colors.desk) }
        desk.mount(body, FILL, 0, 1f)
        panel = FrameLayout(this)
        val companion = split
        prefs.edit().putString("split.${doc.id}", companion?.id).apply()
        if (companion != null) prefs.edit().putInt("page.${companion.id}", splitNumber).apply()
        if (companion != null && resources.configuration.screenWidthDp >= 650) {
            val ratio = prefs.getFloat("split", .47f)
            val reader = column()
            val strip = row()
            val caption = label(companion.title, 15, colors.ink, true).apply { trimLine() }
            caption.setPadding(dp(14), 0, dp(4), 0)
            strip.mount(caption, 0, WRAP, 1f)
            strip.mount(icon(Icon.PREV) { if (splitNumber > 0) { splitNumber--; render() } }.apply {
                contentDescription = "Previous reference page"
                isEnabled = splitNumber > 0
                if (!isEnabled) alpha = .35f
            })
            strip.mount(label("${splitNumber + 1} / ${companion.pages}", 13, colors.soft))
            strip.mount(icon(Icon.NEXT) { if (splitNumber < companion.pages - 1) { splitNumber++; render() } }.apply {
                contentDescription = "Next reference page"
                isEnabled = splitNumber < companion.pages - 1
                if (!isEnabled) alpha = .35f
            })
            strip.mount(icon(Icon.CLOSE) { split = null; render() }.apply { contentDescription = "Close reference pane" })
            reader.mount(strip, FILL)
            left = pane(companion, splitNumber, true)
            reader.mount(requireNotNull(left), FILL, 0, 1f)
            body.mount(reader, 0, FILL, ratio)
            val divide = View(this).apply {
                contentDescription = "Equalize panes"
                fun resize(at: Float) {
                    (reader.layoutParams as LinearLayout.LayoutParams).weight = at
                    (panel.layoutParams as LinearLayout.LayoutParams).weight = 1f - at
                    body.requestLayout()
                }
                clickable(colors.rule) {
                    resize(.5f)
                    prefs.edit().putFloat("split", .5f).apply()
                }
                fun adjust(delta: Float) {
                    val weight = (reader.layoutParams as LinearLayout.LayoutParams).weight
                    val target = (weight + delta).coerceIn(.32f, .68f)
                    resize(target)
                    prefs.edit().putFloat("split", target).apply()
                }
                ViewCompat.addAccessibilityAction(this, "Widen reference") { _, _ -> adjust(.08f); true }
                ViewCompat.addAccessibilityAction(this, "Narrow reference") { _, _ -> adjust(-.08f); true }
                setOnKeyListener { _, key, event ->
                    if (event.action != KeyEvent.ACTION_DOWN || !event.isShiftPressed) false
                    else when (key) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> { adjust(-.08f); true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { adjust(.08f); true }
                        else -> false
                    }
                }
                var origin = 0f
                var dragging = false
                setOnTouchListener { v, e ->
                    if (e.action == MotionEvent.ACTION_DOWN) {
                        origin = e.rawX
                        dragging = false
                    }
                    if (kotlin.math.abs(e.rawX - origin) > dp(4)) dragging = true
                    val position = IntArray(2)
                    body.getLocationOnScreen(position)
                    val at = ((e.rawX - position[0]) / body.width).coerceIn(.32f, .68f)
                    if (dragging) {
                        resize(at)
                        if (e.action == MotionEvent.ACTION_UP) prefs.edit().putFloat("split", at).apply()
                    } else if (e.action == MotionEvent.ACTION_UP) v.performClick()
                    true
                }
            }
            body.mount(divide, dp(12), FILL)
            body.mount(panel, 0, FILL, 1f - ratio)
        } else body.mount(panel, FILL, FILL)
        sheet = if (textMode) InkPage(this, settings) else pane(doc, page, false)
        bottom = row()
        if (textMode && !focusMode) topBar()
        if (textMode) {
            textSurface()
            if (!focusMode) {
                desk.mount(View(this).apply { setBackgroundColor(colors.rule) }, FILL, 1)
                desk.mount(HorizontalScrollView(this).apply { isFillViewport = true; addView(this@MainActivity.bottom) }, FILL)
                bottomBar()
            } else panel.addView(icon(Icon.EXPAND) { toggleFocus() },
                FrameLayout.LayoutParams(dp(48),dp(48),Gravity.END))
        } else {
            panel.setBackgroundColor(colors.desk)
            panel.addView(sheet,FrameLayout.LayoutParams(FILL,FILL))
            if(!focusMode) { glassHeader(); refreshDate() }
            else panel.addView(icon(Icon.EXPAND) { toggleFocus() },FrameLayout.LayoutParams(dp(48),dp(48),Gravity.END))
            panel.addOnLayoutChangeListener { v,l,t,r,b,ol,ot,or,ob ->
                if (v === panel && (r-l != or-ol || b-t != ob-ot)) penShelf()
            }
            penShelf()
            val items = if (retained.isEmpty()) emptyList() else doc.strokes.filter { it.page == page && it.id in retained }
            if (items.isNotEmpty()) {
                fun restoreSelection() {
                    sheet.selected = retained
                    selection(items)
                }
                if (doc.pdfHash != null) sheet.afterPaper = { restoreSelection() } else restoreSelection()
            }
        }
        updateState()
        setContentView(desk)
        ViewCompat.requestApplyInsets(desk)
    }

    fun toggleFocus() {
        rememberCursor()
        focusMode = !focusMode
        render()
    }

    fun leaveSurface() {
        if (opening || dismissInspector()) return
        when {
            selectionBar != null -> { clearSelection(); sheet.requestFocus() }
            focusMode -> toggleFocus()
            // Back from a cited passage returns to the draft, from a search match to the results.
            else -> if (!returnToWriting() && !backToResults()) library()
        }
    }

    // Legacy releases only. API 33+ registers the platform callback in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = leaveSurface()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!opening && keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (dismissInspector()) return true
            if (selectionBar == null && focusMode) { toggleFocus(); return true }
            if (selectionBar != null) { clearSelection(); sheet.requestFocus(); return true }
        }
        if (!opening) {
            val target = currentFocus as? InkPage ?: sheet.takeUnless { textMode }
            val action = PageAction.shortcut(event)
            if (target != null && action != null && target.execute(action)) return true
        }
        if (!opening && (event.isCtrlPressed || event.isMetaPressed)) {
            when (keyCode) {
                KeyEvent.KEYCODE_Z -> undo(event.isShiftPressed)
                KeyEvent.KEYCODE_Y -> undo(true)
                KeyEvent.KEYCODE_N -> quickCreate()
                KeyEvent.KEYCODE_C -> if (!textMode && sheet.selected.isNotEmpty()) copySelection()
                    else return super.onKeyDown(keyCode,event)
                KeyEvent.KEYCODE_V -> if (!textMode && copiedInk != null) pasteSelection()
                    else return super.onKeyDown(keyCode,event)
                KeyEvent.KEYCODE_P -> library()
                KeyEvent.KEYCODE_F -> if (event.isShiftPressed) library() else find()
                KeyEvent.KEYCODE_S -> flush()
                KeyEvent.KEYCODE_K -> more()
                KeyEvent.KEYCODE_T -> {
                    focusMode = false
                    toggleText()
                    (editor ?: sheet).requestFocus()
                }
                else -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        val output = pendingOutput
        val destination = pendingPaper
        if (requestCode == PICK_PDF) pendingPaper = null
        if (requestCode == EXPORT) pendingOutput = null
        if (resultCode != RESULT_OK || uri == null || uri.scheme != "content") return
        when (requestCode) {
            9620 -> services.readQr(uri)
            PICK_PDF -> if (destination != null && !opening) receivePaper(uri, destination)
                else notice("Import paused. Choose the destination and PDF again. No file was added.")
            PICK_ARCHIVE -> importArchive(uri)
            EXPORT -> if (output != null) work({
                writeExport(uri, output)
            }, failure = { error ->
                notice(when (error.message) {
                    "removed" -> "Export failed. No file was saved. Check free space and try again."
                    "kept" -> "Export failed. The existing file was not changed."
                    else -> "Export failed. Delete the incomplete file, then try again."
                })
            }) { notice("Export complete") }
            else notice("Export interrupted. Your original is safe. Choose Save a copy again.")
        }
    }
}
