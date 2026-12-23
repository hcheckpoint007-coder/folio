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
    /** Answers kept on this tablet, and the record of requests. Apart from the library, so neither is synced, exported or backed up. */
    internal val shelfOfAnswers by lazy { folio.answer.Shelf(File(noBackupFilesDir, "answers/$profileName")) }
    /** Passages a person does not want to see again for a project. */
    internal val leftOut by lazy { folio.answer.LeftOut(File(noBackupFilesDir, "answers/$profileName.left")) }
    /** How far Folio may go for an answer. It never moves up by itself. */
    internal var reach: folio.answer.Reach
        get() = folio.answer.Reach.entries.firstOrNull { it.name == prefs.getString("ai.reach", null) } ?: folio.answer.Reach.BALANCED
        set(v) { prefs.edit().putString("ai.reach", v.name).apply() }
    /** A pen on the page, or ink not yet settled: nothing else may take the screen's time now. */
    internal fun sheetBusy() = ::sheet.isInitialized && (sheet.inputActive || sheet.unsettled > 0)
    internal fun height(d: Doc) = pageHeight
    internal val purse by lazy { folio.answer.Purse(File(noBackupFilesDir, "answers/$profileName.purse")) }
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
            // An import that is still running is let finish; the library closes after both.
            runCatching { heavy.awaitTermination(20, TimeUnit.MINUTES) }
            if (this@MainActivity::store.isInitialized) store.close()
        }
    }
    private val pages = Executors.newSingleThreadExecutor()
    /** Reading in a paper or an archive. It has a thread of its own, so that handwriting never waits behind it to be saved. */
    private val heavy = Executors.newSingleThreadExecutor()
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
    /** For a handwritten note, as long as its paper is now. */
    var pageHeight = PAGE_HEIGHT
        get() = if (doc.kind == Kind.NOTE && ::sheet.isInitialized && sheet.holds(doc.id, page)) sheet.paperHeight else field
    var textMode = false
    var preview = false
    var focusMode = false
    var split: Doc? = null
    /** The continuous view while it is open. */
    var pageList: PageList? = null
    var splitNumber = 0
    lateinit var desk: LinearLayout
    lateinit var bar: Header
    private var roomFor = androidx.core.graphics.Insets.NONE
    private fun giveRoom(v: View) {
        val p = roomFor; if (v.paddingLeft == p.left && v.paddingTop == p.top && v.paddingRight == p.right && v.paddingBottom == p.bottom || v !== desk) return
        // It also waits until what was written last has reached the page: the live ink layer cannot be resized while it still draws.
        if (::sheet.isInitialized && sheet.isAttachedToWindow && (sheet.inputActive || sheet.handing)) { v.postDelayed({ giveRoom(v) }, 60); return }
        v.setPadding(p.left, p.top, p.right, p.bottom)
    }
    /** The header, while there is one. */
    internal val header get() = if (::bar.isInitialized && bar.parent != null) bar else null
    lateinit var stageFrame: FrameLayout
    internal val rooms by lazy { Rooms(this) }
    internal var drawer: Drawer? = null
    internal var said: View? = null
    /** True until the shelf has come up once. Only a fresh start shows it, never a return or a screen made anew. */
    internal var reveals = false
    /** The way one reads in the language Folio is shown in. */
    internal val reading get() = resources.configuration.layoutDirection
    internal fun panelWidth() = if (::stageFrame.isInitialized && stageFrame.width > 0) stageFrame.width else if (split == null) resources.displayMetrics.widthPixels else resources.displayMetrics.widthPixels / 2
    internal fun side() = if (collapsed) "mini" else prefs.getString(dockKey(), "bottom") ?: "bottom"
    lateinit var bottom: LinearLayout
    lateinit var panel: FrameLayout
    /** Everything below the header of a draft, and what may lie over it. */
    lateinit var panelStage: FrameLayout
    internal val staged get() = ::panelStage.isInitialized
    /** The sheet that lies over the edge of the page. There is one, whatever it shows. */
    internal val leaf by lazy { Leaf(this) }
    /** What stands at the far end of the header, and the column of a draft. They step aside for the sheet. */
    internal var column: View? = null
    /** The windows that stand over this one, also those on their way out. */
    internal val sheets = ArrayList<Sheet>()
    lateinit var sheet: InkPage
    /** The library is open and the page is shown: what Learn Folio waits for before it stands its card on the page. */
    /** Which library this screen works in, and whether it is practice: what every outgoing AI operation declares and the gate checks. */
    internal val vaultName get() = profileName
    internal val policyContext get() = if (this is PracticeActivity) folio.policy.Context.PRACTICE else folio.policy.Context.PRODUCTION
    internal val libraryOpen get() = ::store.isInitialized && ::sheet.isInitialized && ::panel.isInitialized
    private var left: InkPage? = null
    /** The passive reference pane beside a draft, if shown. Read-only access for citations. */
    internal val referencePane: InkPage? get() = left
    var overflowAnchor: View? = null
    var creationAnchor: View? = null
    var librarySheet: android.app.Dialog? = null
    var creatingNote = false
    var inspector: PopupWindow? = null
    var inspectorAnchor: View? = null
    internal var quickInks: InkStrip? = null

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
            PenTrace.pointer("window", event, "panel=${inspector != null} text=$textMode")
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && inspector != null) {
            val bounds = android.graphics.Rect()
            if (inspectorAnchor?.getGlobalVisibleRect(bounds) != true ||
                !bounds.contains(event.x.toInt(), event.y.toInt())) dismissInspector()
        }
        // Beside the quick inks the same touch closes them and goes on to the page.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) quickInks?.let { strip ->
            val box = android.graphics.Rect(); fun on(v: View) = v.getGlobalVisibleRect(box) && box.contains(event.x.toInt(), event.y.toInt())
            if (!on(strip) && !on(strip.anchor)) strip.leave()
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) drawer?.let { d ->
            val box = android.graphics.Rect(); fun on(v: View?) = v != null && v.getGlobalVisibleRect(box) && box.contains(event.x.toInt(), event.y.toInt())
            if (!on(d) && !on(header?.library)) d.leave()
        }
        return super.dispatchTouchEvent(event)
    }

    /** The evidence beside the page, while it is open. */
    internal var evidence: EvidencePanel? = null
    /** Why the active page takes no ink right now, in the words shown to a pen that tries. */
    internal fun lockNote() = if (markupOn) null else "Markup is off"

    lateinit var directAI: AiConnections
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
    /** What the archive just written could not hold, in words. */
    @Volatile internal var exportLacks: String? = null
    var reattach: Excerpt? = null
    private var opening = true
    internal var failed = false
    private var dirtyText = false
    private val queue = ArrayDeque<Doc>()
    private var writing = false
    private val writes get() = synchronized(queue) { queue.size + if (writing) 1 else 0 }
    private var localBase: Doc? = null
    private var persisted: Doc? = null
    /** The test fixture says no, so that what it measures is at rest. */
    protected open val startsFresh get() = true
    /** What is on the screen is what is on the disk. */
    internal fun stored() = !failed && writes == 0 && !dirtyText && persisted === doc
    private var typingSince = 0L
    private class Change(val document: Doc, val page: Int, val views: PageViews? = null)
    private val undo = ArrayDeque<Change>()
    private val redo = ArrayDeque<Change>()
    var copiedInk: Pair<String, List<Stroke>>? = null
    private var afterSave: (() -> Unit)? = null
    private var refreshWaits = false
    private val saveText = Runnable { flush() }

    /** Coming back, the library reads its own AI switch again: another screen of the same app, such as Learn Folio, may have run in between. */
    override fun onResume() { super.onResume(); if (profileName == "library" && libraryOpen) readOutside() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // A practice notebook whose deletion was interrupted is finished off here, before anything could open it.
        // An unfinished practice deletion, or an old practice generation a late writer left behind: removed again, never the current one.
        if (profileName == "library" && (Practice.pending(this) != null || Practice.old(this).isNotEmpty())) Thread { Practice.erase(applicationContext, Practice.pending(applicationContext)) }.start()
        settings.night = nightNow()
        reveals = state == null && startsFresh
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
        // Restored after the process ended: the share was handled when it arrived, so it is not saved twice. One that never got as far as an open library still is.
        val fresh = state == null || state.getBoolean("opening")
        if (state != null && fresh) early += (if (Build.VERSION.SDK_INT >= 33) state.getParcelableArrayList("early", Intent::class.java)
            else @Suppress("DEPRECATION") state.getParcelableArrayList<Intent>("early")).orEmpty()
        val shared = if (fresh) sharedItem(intent) else null
        work({
            store = Store(libraryRoot())
            val prior = prefs.getString("last", null)?.let(store::getWhole)?.takeUnless { it.deleted }
            val value = if (sample) store.sample() else prior ?: store.firstActive() ?: blankNote().doc
            val otherId = if (sample) {
                if (intent.getBooleanExtra("split", false)) "sample-paper" else null
            } else prefs.getString("split.${value.id}", null)
            value to otherId?.let(store::getWhole)?.takeIf { !it.deleted && it.kind == Kind.PDF }
        }, failure = {
            dialog("Library unavailable", label("Folio could not open this library. Check available storage and try again. Your files have been left in place."), "Retry") { recreate() }
        }) { value ->
            services = Services(this, store, profileName == "library" && !BuildConfig.TRIAL) { refresh() }
            if (shown) services.foreground(true)
            readOutside()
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
            if (shared != null) receiveShared(shared)
            if (fresh && intent.action == QUICK_NOTE) quickCreate()
            // Opened from the launcher: start where everything is in view. Anything asked for by name opens directly.
            else if (fresh && shared == null && early.isEmpty() && !sample && profileName == "library" && intent.action == Intent.ACTION_MAIN && prefs.getBoolean("startHome", true)) home()
            if (profileName == "library" || BuildConfig.TRIAL) offerQuickNoteShortcut()
            heldAnswer?.let { (code, uri) -> heldAnswer = null; answered(code, uri) }
            early.toList().also { early.clear() }.forEach(::take)
        }
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        settings.night = nightNow(config)
        if (!opening && ::sheet.isInitialized) {
            rememberCursor()
            val anchor = inspector?.contentView?.tag
            sheet.remember()
            render()
            sheets.toList().forEach(Sheet::refit)
            if (anchor != null) panel.post {
                val view = shelf?.findViewWithTag<View>(anchor) ?: return@post
                val index = if (anchor == "eraser") -1 else prefs.getInt("favorite",0)
                inspectNib(view,index,anchor == "width")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Kept until the library is open, also where opening has to be tried again.
        if (opening) { early += intent; return }
        take(intent)
    }
    private val early = ArrayList<Intent>()
    private fun take(intent: Intent) {
        sharedItem(intent)?.let { receiveShared(it) }
        if (intent.action == QUICK_NOTE) quickCreate()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (!opening) {
            outState.putString("resumeId",doc.id)
            outState.putBoolean("focus",focusMode)
            outState.putString("tool",settings.mode.name)
        } else { outState.putBoolean("opening", true); outState.putParcelableArrayList("early", ArrayList(early)) }
        super.onSaveInstanceState(outState)
    }

    private var shown = false

    override fun onStart() {
        super.onStart()
        shown = true
        if (::services.isInitialized) services.foreground(true)
        pageList?.refill()
    }

    /** What an open window lets go of when nobody looks. Each takes its own away when it closes. */
    internal val spare = ArrayList<() -> Unit>()

    /** Folio is out of sight. Pictures that can be made again are let go, so that Android has less reason to end it. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shown || level < android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        if (::sheet.isInitialized) { sheet.pdf?.release(); sheet.release() }
        left?.let { it.pdf?.release(); it.release() }
        pageList?.release()
        spare.toList().forEach { it() }
    }

    override fun onStop() {
        shown = false
        if (::services.isInitialized) services.foreground(false)
        super.onStop()
    }

    override fun onPause() {
        if (libraryOpen) runCatching { leaveCheckpoint() }
        if (!opening) {
            rememberCursor()
            prefs.edit().putBoolean("partialBarrel", settings.partialBarrel)
                .putString("paperTone",settings.paperTone.name).putString("paperRule",settings.paperRule.name)
                .putInt("ruleSpacing",settings.ruleSpacing).apply()
            // From here the live layer may be torn down: keep the stroke without calling into it.
            sheet.leave("the app left the screen")
            sheet.remember()
            left?.remember()
            flush()
        }
        super.onPause()
    }

    /** Waits, up to [ms] each, for this screen's own background work to end: used before its profile's files are removed. */
    internal fun awaitQuiet(ms: Long) { for (e in listOf(pages, heavy, db)) { e.shutdown(); runCatching { e.awaitTermination(ms, TimeUnit.MILLISECONDS) } } }

    override fun onDestroy() {
        // No window may outlive this one, so nothing fades here.
        (inspector as? Popover)?.drop()
        sheets.toList().forEach(Sheet::drop)
        (librarySheet as? Full)?.drop()
        // Its dismissal is told later, or not at all when this screen is made anew: it is closed here.
        pageList?.let { (it.panel as? Full)?.drop(); it.close() }
        if (staged) leaf.drop()
        if (::directAI.isInitialized) directAI.close()
        if (::services.isInitialized) services.close()
        if (::sheet.isInitialized) sheet.pdf?.close()
        left?.pdf?.close()
        closeRuns()
        pages.shutdown()
        heavy.shutdown()
        db.shutdown()
        super.onDestroy()
    }

    fun <T> work(
        task: () -> T,
        failure: (Exception) -> Unit = { notice("Could not finish. Check the file, permissions and free space.") },
        long: Boolean = false,
        done: (T) -> Unit
    ) {
        try {
            (if (long) heavy else db).execute {
                val value = try { task() } catch (error: Exception) {
                    main.post { if (!isDestroyed) failure(error) }
                    return@execute
                } catch (error: OutOfMemoryError) {
                    // One picture that is too large ends that task, not Folio.
                    main.post { if (!isDestroyed) failure(java.io.IOException("Not enough memory", error)) }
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
    private fun busyWriting() = rooms.inquiry.typing(rooms.at) || !mayRefresh(::sheet.isInitialized && (sheet.inputActive || sheet.unsettled > 0),
        editor?.text?.let { android.view.inputmethod.BaseInputConnection.getComposingSpanStart(it) >= 0 } == true)

    /** Show what another device changed. A stroke in progress or a word being composed always finishes first. */
    fun refresh() {
        if (opening || isDestroyed) return
        main.removeCallbacks(laterRefresh)
        if (busyWriting()) { main.postDelayed(laterRefresh, 250); return }
        flush()
        // Something a person asked for may already wait for this save. It goes first and is never replaced.
        if (!failed && (writes > 0 || persisted !== doc)) { refreshWaits = true; return }
        saved {
            val active = doc
            work({ store.get(active.id) to store.conflicts().size }) { (next, conflicts) ->
                if (busyWriting()) { main.postDelayed(laterRefresh, 250); return@work }
                if (doc === active && next != null && next != active) {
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
        open(next, page, withPaper = split, at = splitNumber, stay = true)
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
             at: Int = 0, modifiedAt: Long = 0L, /** The same note, only newer: one stays in the workspace one is in. */ stay: Boolean = false, onShown: (() -> Unit)? = null) {
        // Leaving a note keeps where the person was, for Resume and Catch me up.
        if (libraryOpen && value.id != doc.id) runCatching { leaveCheckpoint() }
        if (writes > 0 || dirtyText || failed || (persisted != null && persisted !== doc)) {
            saved { open(value, target, offset, withPaper, at, modifiedAt, stay, onShown) }
            return
        }
        if (::sheet.isInitialized && sheet.deferNavigation {
                open(value, target, offset, withPaper, at, modifiedAt, stay, onShown)
            }) return
        val reuse = value.id != doc.id && (value.kind == Kind.NOTE || value.kind == Kind.CANVAS) &&
            withPaper == null && offset == null && value.pdfHash == null && preparePaperChange()
        librarySheet?.dismiss(); drawer?.leave()
        val home = !(stay && value.id == doc.id)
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
        // Per project, on this device only: what was open last, for Resume. Nothing of it enters the document.
        prefs.edit().putString("last", doc.id).putInt("page.${doc.id}", page).putString(resumeKey(doc.project), doc.id).apply()
        textMode = offset != null || prefs.getBoolean("text.${doc.id}", value.kind == Kind.DRAFT)
        preview = offset == null && textMode && prefs.getBoolean("preview.${doc.id}", false)
        split = withPaper
        splitNumber = at
        focusMode = false
        // The page is kept and only gets another note: then the workspaces are still there and have to change places.
        if (home) { if (reuse && !textMode) { if (!rooms.go(Room.WRITE, true)) rooms.home() } else rooms.home() }
        settings.mode = Mode.WRITE
        noteTime = modifiedAt
        if (reuse && !textMode) {
            prefs.edit().remove("split.${value.id}").apply()
            if (noteTime > 0L) refreshDate() else status?.text = ""
            titleView?.apply {
                text = value.title.ifBlank { "Untitled" }
            }
            header?.say()
            changePaper()
            evidence?.follow()
            refreshSums()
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

    /** Highlights made only for something written on a page, by passage. */
    internal val ownMarks = HashMap<String, OwnMark>()
    internal val sumsLater = Runnable { if (!isFinishing) sums() }

    fun edit(next: Doc, record: Boolean = true, freehand: Boolean = false, priorViews: PageViews? = null, targetPage: Int? = null) {
        require(next.id == doc.id)
        // A note made private, or no longer private, stops every AI operation that was about it.
        if (next.localOnly != doc.localOnly) folio.policy.Generations.privacyChanged()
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
                text = next.title.ifBlank { "Untitled" }
            }
            header?.say()
        }
        enqueue(freehand || !record && previous.strokes !== next.strokes)
        if (previous.localOnly != next.localOnly) evidence?.follow()
        refreshSums()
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
        refreshWaits = false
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
            } catch (e: Throwable) {
                // Too little memory to write it now is a failed save, with Retry, and not the end of Folio and of what is on the page.
                if (e !is Exception && e !is OutOfMemoryError) throw e
                null
            }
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
                    if (refreshWaits) { refreshWaits = false; refresh() }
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
        val before = doc
        edit(next.document, record = false, targetPage = if (structural) next.page else null)
        settleMarks(before, doc)
    }

    var undoButton: View? = null
    var redoButton: View? = null

    fun updateState() {
        if (failed && saveProblem == null && ::panel.isInitialized) {
            saveProblem = button("Could not save · Retry") { statusAction() }.apply {
                setTextColor(colors.danger)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                background = round(colors.surface,12,colors.danger)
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
                failed -> colors.danger
                else -> colors.soft
            }
            if (currentTextColor != tint) setTextColor(tint)
            val spoken = if (failed) "Retry. Unable to save" else "$label. Pair and sync"
            if (contentDescription != spoken) contentDescription = spoken
            accessibilityLiveRegion = if (failed) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        header?.say()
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
    private fun preparePaperChange() = otherView() == null && !textMode && !focusMode && split == null &&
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
        // The line beside the ink belongs to one page only.
        if (leaf.open) leafGoal()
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
            view.onUnlock = { if (!markupOn) setMarkup(true) }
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
                stageFrame.getLocationInWindow(a); view.getLocationInWindow(b)
                (a[1] + (header?.tall ?: 0) - b[1]).toFloat()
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
        view.onLink = { if (it.link?.startsWith("folio://excerpt/") == true) openEvidence(it.link!!.substringAfterLast('/')) else inkLinks(listOf(it)) }
        view.onLinks = { inkLinks(it) }
        view.onResult = { openSum(it) }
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
            // A keyboard that goes while a pen is down would make the page another size under it and cut the stroke short. It waits for the pen to lift.
            roomFor = padding; giveRoom(v)
            insets
        }
        if (!focusMode) otherView()?.let { (title, show) -> desk.mount(viewSwitch(title, show), FILL) }
        // The page paints its entire background. Only the text and split
        // layouts need a desk layer underneath.
        val body = row().apply { if (textMode || split != null) setBackgroundColor(colors.desk) }
        // The page, the shelf and the panel beside them are things for the hand and stay where they are in every language. What is read turns round:
        // the header, the workspaces and what stands in a panel.
        panelStage = FrameLayout(this).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR; addView(body, FrameLayout.LayoutParams(FILL, FILL)) }
        desk.mount(panelStage, FILL, 0, 1f)
        column = null; said = null; drawer = null
        val write = Stage(this); panel = write; stageFrame = FrameLayout(this).apply { addView(write, FrameLayout.LayoutParams(FILL, FILL)) }
        panel.apply { setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener { override fun onChildViewAdded(parent: View, child: View) { standAside(child, false) }; override fun onChildViewRemoved(parent: View, child: View) {} }) }
        val companion = split
        prefs.edit().putString("split.${doc.id}", companion?.id).apply()
        if (companion != null) prefs.edit().putInt("page.${companion.id}", splitNumber).apply()
        if (companion != null && resources.configuration.screenWidthDp >= TWO_PANES) {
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
                var wish = ratio
                /** Only the last wish counts, and not while a pen writes on either side. */
                fun resize(at: Float) {
                    wish = at; if (sheet.inputActive || this@MainActivity.left?.inputActive == true) { postDelayed({ if (wish == at) resize(at) }, 60); return }
                    (reader.layoutParams as LinearLayout.LayoutParams).weight = at
                    (stageFrame.layoutParams as LinearLayout.LayoutParams).weight = 1f - at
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
            body.mount(stageFrame, 0, FILL, 1f - ratio)
        } else body.mount(stageFrame, 0, FILL, 1f)
        sheet = if (textMode) InkPage(this, settings) else pane(doc, page, false)
        bottom = row()
        if (!focusMode) { glassHeader(); refreshDate() }
        if (textMode) {
            textSurface()
            // A board has its own tools. What sets text in a draft has no place under it.
            if (onBoard) { if (focusMode) panel.addView(icon(Icon.EXPAND) { toggleFocus() }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END)) }
            else if (!focusMode) {
                val tray = Glass(this, folio.design.Glass.Surface.WORKSPACE); tray.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(this@MainActivity.bottom) }, FrameLayout.LayoutParams(FILL, FILL))
                panel.addView(tray, FrameLayout.LayoutParams(WRAP, dp(62), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(30); marginStart = dp(13); marginEnd = dp(13) })
                bottomBar()
            } else panel.addView(icon(Icon.EXPAND) { toggleFocus() },
                FrameLayout.LayoutParams(dp(48),dp(48),Gravity.END))
        } else {
            panel.setBackgroundColor(colors.desk)
            panel.addView(sheet,FrameLayout.LayoutParams(FILL,FILL))
            sheet.over = { shelf?.invalidate(); quickInks?.invalidate(); header?.seen() }
            if(focusMode) panel.addView(icon(Icon.EXPAND) { toggleFocus() },FrameLayout.LayoutParams(dp(48),dp(48),Gravity.END))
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
        rooms.attach(stageFrame, write)
        evidence?.attach(true)
        refreshSums()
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
            drawer?.open == true -> drawer?.leave()
            rooms.at != Room.WRITE -> rooms.go(Room.WRITE)
            selectionBar != null -> { clearSelection(); sheet.requestFocus() }
            evidence?.back() == true -> Unit // Back leads out of the panel, one step at a time, and to the page.
            focusMode -> toggleFocus()
            // Back from a cited passage returns to the draft, from a search match to the results.
            else -> if (!returnToWriting() && !backToResults()) home()
        }
    }

    // Legacy releases only. API 33+ registers the platform callback in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = leaveSurface()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!opening && keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (dismissInspector()) return true
            if (selectionBar == null && evidence?.back() == true) { sheet.requestFocus(); return true }
            if (selectionBar == null && focusMode) { toggleFocus(); return true }
            if (selectionBar != null) { clearSelection(); sheet.requestFocus(); return true }
            if (drawer?.open == true || rooms.at != Room.WRITE) { leaveSurface(); return true }
        }
        // In another workspace the page is not to be seen, so no key may change it.
        val away = rooms.at != Room.WRITE
        if (!opening && !away) {
            val target = currentFocus as? InkPage ?: sheet.takeUnless { textMode }
            val action = PageAction.shortcut(event)
            if (target != null && action != null && target.execute(action)) return true
        }
        if (!opening && (event.isCtrlPressed || event.isMetaPressed)) {
            when (keyCode) {
                KeyEvent.KEYCODE_Z -> if (!away) undo(event.isShiftPressed) else if (!event.isShiftPressed) (rooms.stage(Room.EXPLORE) as? ExploreRoom)?.takeIf { rooms.at == Room.EXPLORE }?.takeBack()
                KeyEvent.KEYCODE_Y -> if (!away) undo(true)
                KeyEvent.KEYCODE_N -> quickCreate()
                KeyEvent.KEYCODE_C -> if (!away && !textMode && sheet.selected.isNotEmpty()) copySelection()
                    else return super.onKeyDown(keyCode,event)
                KeyEvent.KEYCODE_V -> if (!away && !textMode && copiedInk != null) pasteSelection()
                    else return super.onKeyDown(keyCode,event)
                KeyEvent.KEYCODE_P -> library()
                KeyEvent.KEYCODE_F -> if (event.isShiftPressed) library() else { if (away) rooms.go(Room.WRITE); find() }
                KeyEvent.KEYCODE_S -> flush()
                KeyEvent.KEYCODE_K -> more()
                KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3 -> if (!focusMode) rooms.go(Room.entries[keyCode - KeyEvent.KEYCODE_1])
                KeyEvent.KEYCODE_T -> {
                    focusMode = false; rooms.home()
                    toggleText()
                    (editor ?: sheet).requestFocus()
                }
                else -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Says how many pages fit in one PDF copy, and leads back to where the pages are chosen. */
    private fun copyTooLong(limit: CopyTooLong, left: String?) {
        val file = when (left) {
            "removed" -> "No file was saved."
            "kept" -> "The existing file was not changed."
            else -> "Delete the empty file that was left."
        }
        val pages = if (limit.fits < 2) "Page ${limit.first + 1} fits" else "Pages ${limit.first + 1} to ${limit.first + limit.fits} fit"
        dialog("Too many pages for one copy", label("This tablet does not have enough memory to copy these pages at once. $pages. Make the rest as another copy. $file"), "Choose pages") { exports() }
    }

    /** The voice note was asked for before the microphone was allowed, so it opens now. */
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MICROPHONE && !opening && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) voiceNote()
    }

    /** What was picked while Folio had to start again behind the picker. It waits here until the library is open. */
    internal var heldAnswer: Pair<Int, Uri>? = null
        private set

    private fun answered(code: Int, uri: Uri) {
        if (opening) { heldAnswer = code to uri; return }
        when (code) {
            9620 -> services.readQr(uri)
            9621 -> services.offerBackupFolder(uri)
            PICK_ARCHIVE -> importArchive(uri)
            PICK_BACKUP -> findBackups(uri)
        }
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
            9620, 9621, PICK_ARCHIVE, PICK_BACKUP -> answered(requestCode, uri)
            PICK_PDF -> if (destination != null && !opening) receivePaper(uri, destination)
                else notice("Import paused. Choose the destination and PDF again. No file was added.")
            EXPORT -> if (output != null) work({
                exportLacks = null
                // Told as a failure of the writing, so that what is said about the file stays true.
                writeExport(uri) { out -> try { output(out) } catch (error: OutOfMemoryError) { throw java.io.IOException("Not enough memory", error) } }
            }, long = true, failure = { error ->
                val tooLong = error.cause as? CopyTooLong
                if (tooLong != null) copyTooLong(tooLong, error.message)
                else notice(when (error.message) {
                    "removed" -> "Export failed. No file was saved. Check free space and try again."
                    "kept" -> "Export failed. The existing file was not changed."
                    else -> "Export failed. Delete the incomplete file, then try again."
                })
            }) { exportLacks?.let { exportLacks = null; dialog("Exported, but not everything", label(it)) } ?: notice("Export complete") }
            else notice("Export interrupted. Your original is safe. Choose Save a copy again.")
        }
    }
}
