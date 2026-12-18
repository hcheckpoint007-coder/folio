package studio.folio.desktop

import folio.*
import java.awt.*
import java.awt.event.*
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.*
import java.util.concurrent.*
import javax.swing.*
import kotlin.system.exitProcess

internal fun later(task: () -> Unit) = SwingUtilities.invokeLater(task)
internal fun once(ms: Int, task: () -> Unit) = Timer(ms) { task() }.apply { isRepeats = false; start() }

fun main(args: Array<String>) {
    System.setProperty("apple.laf.useScreenMenuBar","true")
    System.setProperty("apple.awt.application.name","Folio")
    System.setProperty("apple.awt.application.appearance","system")
    // Do not let PDFBox log source-controlled strings to native console logs.
    System.setProperty("org.apache.commons.logging.Log","org.apache.commons.logging.impl.NoOpLog")
    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
    fun argument(key: String) = args.indexOf(key).takeIf { it >= 0 }?.let {
        requireNotNull(args.getOrNull(it+1)?.takeUnless { s -> s.startsWith("--") }) { "$key requires a path" }
    }
    val profile = argument("--profile")?.let(::File) ?: File(System.getProperty("user.home"),"Library/Application Support/Folio")
    val record = argument("--record")?.let(::File)
    val capture = record ?: argument("--capture")?.let(::File)
    require(capture == null || ("--profile" in args && "--sample" in args && (!profile.exists() || profile.list()?.isEmpty()==true) && (!capture.exists() || capture.list()?.isEmpty()==true))) {
        "Use --sample with a new --profile and a new output folder for capture."
    }
    var lock: FileChannel? = null
    try {
        profile.mkdirs()
        lock = FileChannel.open(File(profile,".folio.lock").toPath(),CREATE,WRITE)
        checkNotNull(lock.tryLock()) { "Library already open" }
        val store = Store(profile)
        val sample = if ("--sample" in args) store.sample() else null
        val docs = store.list(true)
        val prefs = Settings.load(profile)
        later {
            Design.dark = "--dark" in args || prefs["theme"] == "night"
            val desk = Desk(store,docs,prefs) { lock.close() }
            desk.start(sample?.id,capture,record!=null)
        }
    } catch (e: Exception) {
        lock?.close()
        val msg = if (e.message == "Library already open") "This library is already open in another Folio window."
            else "Could not open this library. Check its folder permissions and available disk space. Your files have been left in place."
        System.err.println("Folio startup failed (${e.javaClass.simpleName}).")
        if (capture == null) JOptionPane.showMessageDialog(null,msg,"Folio",JOptionPane.ERROR_MESSAGE)
        exitProcess(1)
    }
}

internal class Settings : java.util.Properties() {
    companion object {
        fun load(profile: File) = Settings().also { settings ->
            val file = File(profile,"mac.properties")
            if (file.isFile) runCatching { file.inputStream().use { settings.load(it) } }
        }
    }
    fun save(profile: File) {
        val file = File(profile,"mac.properties")
        val temp = File.createTempFile("settings-",".tmp",profile)
        try {
            temp.outputStream().use { store(it,"Folio window preferences") }
            java.nio.file.Files.move(temp.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }
}

internal enum class Panel { OUTLINE, SOURCES, LINKS }

internal class Desk(val store: Store, initial: List<Doc>, val prefs: Settings, private val release: () -> Unit) {
    val frame = JFrame("Folio")
    val docs = initial.associateByTo(linkedMapOf()) { it.id }
    val live get() = docs.values.filterNot { it.deleted }
    val tabs = linkedMapOf<String,Editor>()
    val pageCache = object : LinkedHashMap<String,Display>(4,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,Display>?) = size > 3
    }
    var current: String? = null
    val doc get() = docs[current]?.takeUnless { it.deleted }
    val editor get() = tabs[current]
    var sidebar = true
    var inspector: Panel? = Panel.SOURCES
    var focus = false
    var splitId: String? = null
    var typeSize = prefs.getProperty("type","18").toIntOrNull()?.coerceIn(13,36) ?: 18
    var conflicts = emptyList<Revision>()
    var reattach: Pair<String,Excerpt>? = null
    val services = Services(frame,store,{ reload() }) { live }
    private val review = folio.assistant.ReviewGate()
    private val pauseTimer = Timer(3500) {
        val tab = editor ?: return@Timer
        if (closing || !frame.isActive || tab.mode != Mode.WRITE || !review.enabled(tab.id)) return@Timer
        val caret = tab.source.caretPosition
        val raw = tab.source.document
        val offset = (caret-1400).coerceAtLeast(0)
        val paragraph = raw.getText(offset,caret-offset).substringAfterLast("\n").trim()
        if (paragraph.length < 12 || !review.offer(tab.id,System.nanoTime()/1_000_000L)) return@Timer
        reviewOffer = tab.id to paragraph
        updateStatus()
    }.apply { isRepeats = false }
    private var reviewOffer: Pair<String,String>? = null
    fun toggleReview() {
        val tab = editor ?: return alert("Open a note first.")
        if (review.enabled(tab.id)) {
            review.enable(null)
            pauseTimer.stop()
            reviewOffer=null
            updateStatus()
        } else if (confirm("Pause to check this note?",
            "After 3.5 seconds of inactivity, offer to review the last paragraph (up to 1,400 characters).\n" +
                "At most once per minute. Nothing is sent automatically. Choose this command again to disable.")) {
            review.enable(tab.id)
            reviewOffer=null
            updateStatus()
        }
    }
    val status = action("",hint="Save and review status") {
        val offer=reviewOffer
        val origin=doc
        when {
            failed.isNotEmpty() -> retry()
            conflicts.isNotEmpty() -> reviewConflicts()
            offer!=null && origin?.id==offer.first -> {
                reviewOffer=null
                flush()
                services.ask(origin,offer.second)
            }
            else -> flush()
        }
    }.pad(2,4)
    val words = label("")
    val pdfSurfaces=PdfSurfaces()
    private val baseline = initial.associateByTo(mutableMapOf()) { it.id }
    private val pending = linkedMapOf<String,Doc>()
    private val saving = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()
    private var closing = false
    private var writing = false
    private var capture: File? = null
    private var resized: Timer? = null
    private val queue = ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue(128))
    private val jobs = ThreadPoolExecutor(2,2,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue(32))
    private var loading = 0
    private var reloadNo = 0
    private var serial = 0L
    private val debounce = Timer(420) { flush() }.apply { isRepeats = false }
    private val maxDelay = Timer(1800) { flush() }.apply { isRepeats = false }

    fun start(sampleId: String?, capture: File?, record: Boolean = false) {
        this.capture = capture
        frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        frame.minimumSize = Dimension(560,420)
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        frame.setSize(minOf(1360,screen.width),minOf(880,screen.height))
        frame.setLocationRelativeTo(null)
        frame.jMenuBar = menu()
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = close()
            override fun windowDeactivated(e: WindowEvent) = flush()
            override fun windowIconified(e: WindowEvent) = flush()
        })
        frame.addComponentListener(object : ComponentAdapter() {
            var old = widthClass()
            override fun componentResized(e: ComponentEvent) {
                val next = widthClass()
                if (next != old && capture == null) {
                    old = next
                    resized?.stop()
                    resized = once(90) { rebuild() }
                }
            }
        })
        if (Desktop.isDesktopSupported()) {
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER))
                desktop.setQuitHandler { _,response -> response.cancelQuit(); later { close() } }
        }
        val first = sampleId ?: prefs.getProperty("last")?.takeIf { docs[it]?.deleted == false } ?: live.firstOrNull()?.id
        if (first != null) open(first) else rebuild()
        frame.isVisible = true
        frame.transferHandler = fileDrop()
        submit("Check revision history",true, { store.conflicts() }) { conflicts = it; updateStatus() }
        if (capture != null) {
            if (record) recordSample(capture) else runCapture(capture)
        }
    }

    fun widthClass() = when {
        frame.width < 800 -> 0
        frame.width < 1060 -> 1
        else -> 2
    }

    fun alert(message: String, title: String = "Folio") {
        if (capture != null) {
            System.err.println("Capture interrupted by $title")
            exitProcess(2)
        }
        JOptionPane.showMessageDialog(frame,message,title,JOptionPane.PLAIN_MESSAGE)
    }

    /** Store writes share one queue. Slower PDF/formatting work cannot hold the save queue. */
    fun <T> submit(label: String, serially: Boolean = false, work: () -> T, done: (T) -> Unit) {
        if (closing) return
        loading++
        updateStatus()
        fun failure(e: Throwable) {
            loading--
            updateStatus()
            alert("$label failed (${e.javaClass.simpleName}). Check the selected file, permissions and free space.", "Needs attention")
        }
        try {
            (if (serially) queue else jobs).execute {
                val result = runCatching(work)
                later {
                    result.fold({ value ->
                        loading--
                        updateStatus()
                        if (!closing) done(value)
                    },::failure)
                }
            }
        } catch (e: RejectedExecutionException) { failure(e) }
    }

    fun dirty() {
        reviewOffer = null
        if (current?.let(review::enabled) == true) pauseTimer.restart()
        writing = true
        debounce.restart()
        if (!maxDelay.isRunning) maxDelay.start()
        updateStatus()
    }
    fun flush() {
        debounce.stop()
        maxDelay.stop()
        if (writing) {
            writing = false
            editor?.snapshot()
        }
        updateStatus()
    }

    fun change(d: Doc) {
        docs[d.id] = d
        pending[d.id] = d
        failed.remove(d.id)
        serial++
        enqueue(d.id)
        updateStatus()
    }

    private fun enqueue(id: String) {
        val snap = pending[id] ?: return
        if (!saving.add(id)) return
        val base = baseline[id]
        fun finished(result: Doc?) {
            saving.remove(id)
            if (result != null) {
                // The editor has only seen this snapshot. Using a merged result as its
                // base would let a queued edit erase a peer's newly arrived pen marks.
                val visible = if (result.localOnly && !snap.localOnly) snap.copy(localOnly=true) else snap
                baseline[id] = visible
                if (docs[id] === snap) docs[id] = visible
                if (pending[id] === snap) pending.remove(id) else enqueue(id)
                if (result != visible && !closing) later { if (!closing) afterSave { reload() } }
            } else {
                failed += id
                closing = false
                frame.isEnabled = true
                alert("This change is still in memory. Check free space and permissions, then use File → Save to retry. Keep Folio open.", "Couldn’t save locally")
            }
            updateStatus()
        }
        try {
            queue.execute {
                val result = runCatching { if (base == null) store.save(snap) else store.save(snap,base) }
                later { finished(result.getOrNull()?.doc) }
            }
        } catch (_: RejectedExecutionException) { finished(null) }
    }

    fun retry() {
        flush()
        failed.toList().forEach { failed.remove(it); enqueue(it) }
        updateStatus()
    }
    fun idle() = !writing && pending.isEmpty() && loading == 0

    /** Barrier for exports, archives, sync, history and shutdown. */
    fun afterSave(done: () -> Unit) {
        flush()
        if (failed.isNotEmpty()) { alert("Your latest changes are in memory. Use File → Save before continuing."); return }
        if (pending.isEmpty()) done() else once(60) { afterSave(done) }
    }

    fun reload(select: String? = null) {
        flush()
        val token = ++reloadNo
        val at = serial
        submit("Reload library",true,{ store.list(true) to store.conflicts() }) { (items,heads) ->
            if (token != reloadNo) return@submit
            flush()
            if (at != serial || pending.isNotEmpty()) {
                if (failed.isEmpty()) afterSave { reload(select) }
                return@submit
            }
            conflicts = heads
            items.forEach { item ->
                if (docs[item.id] != item) {
                    tabs.remove(item.id)
                    docs[item.id] = item
                    baseline[item.id] = item
                }
            }
            val id = select ?: current
            if (id != null && docs[id]?.deleted == false) open(id) else {
                current = null
                splitId = null
                live.firstOrNull()?.let { open(it.id) } ?: rebuild()
            }
        }
    }

    fun updateStatus() {
        status.foreground = if (failed.isEmpty() && conflicts.isEmpty()) Design.sub else Design.ochre
        status.font = Design.ui.deriveFont(12f)
        status.text = when {
            failed.isNotEmpty() -> "Save failed · ⌘S to retry"
            writing || pending.isNotEmpty() -> "Saving on this Mac…"
            conflicts.isNotEmpty() -> "Conflicts · review"
            loading > 0 -> "Working locally…"
            current != null && reviewOffer?.first == current -> "Saved locally · Review paragraph…"
            current?.let(review::enabled) == true -> "Saved locally · Pause check on"
            doc != null -> "Saved on this Mac"
            else -> "Local workspace"
        }
        status.describe(status.text,"Activate to retry saving or review pending work.")
        status.icon = if (pending.isEmpty() && !writing && loading == 0 && conflicts.isEmpty()) glyph(Mark.CHECK,14) else null
        words.foreground = Design.sub
        words.font = Design.ui.deriveFont(12f)
        words.text = editor?.let { "${it.count} words" } ?: ""
    }

    fun open(id: String, offset: Int? = null, page: Int? = null, aside: Boolean = false, highlight: String? = null) {
        flush()
        val target = docs[id]?.takeUnless { it.deleted } ?: return alert("This document is in the trash or unavailable.")
        val tab = tabs.getOrPut(id) { Editor(this, target) }
        if (aside && current != null && id != current && (target.pdfHash != null || target.strokes.isNotEmpty())) {
            splitId = id
        } else {
            current = id
            splitId = null
            if (offset != null) { tab.mode = Mode.WRITE; tab.moveTo(offset) }
            else if (page != null || highlight != null) tab.mode = Mode.PAGE
        }
        if (page != null) tab.page = page.coerceIn(0,target.pages-1)
        tab.flash = highlight
        rebuild()
    }

    fun follow(uri: String, aside: Boolean = false) {
        if (!uri.startsWith("folio://")) { alert("External links stay offline. Copy the URL from the Markdown source to open it elsewhere."); return }
        val id = uri.substringAfterLast('/')
        val d = live.target(uri) ?: return alert("Unresolved reference. Restore the source from Trash or reattach it from Sources.")
        val e = d.excerpts.find { uri.startsWith("folio://excerpt/") && it.id == id }
        val stroke = d.strokes.find { uri.startsWith("folio://stroke/") && it.id == id }
        open(d.id,page = e?.page ?: stroke?.page,aside = aside,highlight = e?.id ?: stroke?.id)
    }

    fun newDoc(kind: Kind = Kind.NOTE, text: String = "", title: String = "Untitled") {
        flush()
        val d = Doc(kind=kind,text=text,title=title)
        change(d)
        open(d.id)
    }
    fun closeTab(id: String? = current) {
        flush()
        tabs.remove(id)
        pageCache.remove(id)
        if (splitId == id || id == current) splitId = null
        if (current == id) current = tabs.keys.lastOrNull()
        rebuild()
    }

    fun close(after: () -> Unit = { exitProcess(0) }) {
        if (closing) return
        flush()
        if (failed.isNotEmpty()) return alert("Use File → Save to retry unsaved changes before closing.")
        pauseTimer.stop()
        closing = true
        frame.isEnabled = false
        fun finish() {
            if (!closing) return
            if (!idle()) { once(80,::finish); return }
            current?.let { prefs["last"] = it }
            prefs["theme"] = if (Design.dark) "night" else "day"
            prefs["type"] = typeSize.toString()
            services.close()
            jobs.shutdown()
            queue.execute {
                runCatching { prefs.save(store.root) }
                runCatching { pdfSurfaces.close() }
                store.close()
                release()
                later { frame.dispose(); after() }
            }
            queue.shutdown()
        }
        finish()
    }
}
