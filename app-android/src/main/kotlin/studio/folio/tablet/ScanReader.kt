package studio.folio.tablet

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Process
import android.os.SystemClock
import android.view.View
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import folio.*
import folio.Rect
import folio.research.MachineHit
import folio.research.PageReadings
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** Words found on one page, with the place of each line on the page as shown, from 0 to 1. */
internal class PageWords(val lines: List<Pair<String, Rect>>)

/** Reads the picture of a page with the model inside the app. */
internal object ScannedPage {
    const val RECOGNIZER = "mlkit-text-latin:16.0.1"
    /** About 200 dots per inch on an A4 page: small print stays readable and one page fits in memory. */
    private const val LONG_SIDE = 2400

    fun client(context: Context): TextRecognizer {
        Cursive.init(context)
        return TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun picture(file: File, index: Int): Bitmap = file.openPaper().use { pdf -> pdf.openPage(index).use { page ->
        val fit = LONG_SIDE.toFloat() / max(page.width, page.height).coerceAtLeast(1)
        createBitmap(max(32, (page.width * fit).toInt()), max(32, (page.height * fit).toInt())).also {
            try {
                it.eraseColor(Color.WHITE)
                page.render(it, null, Matrix().apply { setScale(fit, fit) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } catch (e: Exception) { it.recycle(); throw e }
        }
    } }

    fun read(client: TextRecognizer, image: Bitmap): PageWords {
        val found = Tasks.await(client.process(InputImage.fromBitmap(image, 0)), 60, TimeUnit.SECONDS)
        val w = image.width.toFloat(); val h = image.height.toFloat()
        return PageWords(found.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            val place = Rect((box.left / w).coerceIn(0f, 1f), (box.top / h).coerceIn(0f, 1f), (box.right / w).coerceIn(0f, 1f), (box.bottom / h).coerceIn(0f, 1f))
            val text = line.text.replace('\n', ' ').trim()
            if (text.isEmpty() || place.left >= place.right || place.top >= place.bottom) null else text to place
        })
    }
}

/**
 * Reads PDF pages that have no text of their own, so search finds them. Off until the person turns it on. One page at a
 * time, only while nobody writes. Readings stay on this tablet, outside the library, sync and backup, and never become
 * part of the document. The Mac does the same with its own recognizer and keeps its own readings.
 */
internal class ScanReader(private val context: Context, private val store: Store, val readings: PageReadings, private val prefs: SharedPreferences,
    private val read: (File, Int) -> PageWords = reader(context)) {
    /** What is known about a paper at one revision: its file, and whether every page of it has been looked at. */
    private class Paper(val head: String, val hash: String?, var done: Boolean = false)
    private val papers = HashMap<String, Paper>()
    private val failed = HashMap<String, Int>()
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }
    private var running = false
    private var again = false
    @Volatile private var lastChange = 0L
    @Volatile private var generation = 0
    @Volatile var state = "Idle"
        private set

    val enabled: Boolean get() = prefs.getBoolean(ENABLED, false)

    fun turn(on: Boolean) { prefs.edit { putBoolean(ENABLED, on) }; generation++; if (on) start() }
    /** Called after every local save. Reading waits until writing has paused. */
    fun changed(paper: Boolean) { lastChange = SystemClock.uptimeMillis(); if (paper) start() }
    fun start() {
        if (!enabled) return
        synchronized(failed) { if (running) { again = true; return }; running = true; again = false }
        worker.execute(::drain)
    }
    /** Turns reading off and forgets everything that was read. */
    fun forget() {
        prefs.edit { putBoolean(ENABLED, false) }; generation++
        worker.execute { runCatching { readings.clear() }; synchronized(papers) { papers.clear() }; synchronized(failed) { failed.clear() } }
    }

    private fun drain() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var waiting = 0
        try {
            val gen = generation
            for (scope in listOf(GalleryScope.ACTIVE, GalleryScope.ARCHIVE)) for (entry in store.gallery(GalleryFilter(kind = Kind.PDF, scope = scope)).entries) {
                if (paper(entry)?.done != false) continue
                val doc = store.getWhole(entry.id) ?: continue
                var whole = true
                for ((_, page) in readings.wanted(listOf(doc), ScannedPage.RECOGNIZER, Int.MAX_VALUE)) {
                    if (!quiet(gen)) return
                    val hash = requireNotNull(doc.pdfHash); val key = "$hash $page"
                    if (synchronized(failed) { (failed[key] ?: 0) >= TRIES }) { whole = false; waiting++; continue }
                    val file = store.blob(hash)
                    if (!file.isFile) { whole = false; waiting++; break }  // Its file has not arrived from the other device yet.
                    state = "Reading ${doc.title}, page ${page + 1}"
                    val words = try { read(file, page) } catch (e: Throwable) {
                        if (e !is Exception && e !is OutOfMemoryError) throw e
                        synchronized(failed) { failed[key] = (failed[key] ?: 0) + 1 }; whole = false; waiting++; continue
                    }
                    if (gen != generation) return
                    readings.put(hash, page, 0, ScannedPage.RECOGNIZER, words.lines.joinToString("\n") { it.first }, words.lines.map { it.second })
                }
                if (whole) paper(entry)?.done = true
            }
            state = if (waiting == 0) "Up to date" else "$waiting ${if (waiting == 1) "page" else "pages"} could not be read yet"
        } catch (e: Exception) {
            android.util.Log.w("Folio", "Reading scanned pages stopped", e)
            state = "Stopped after an error. Folio tries again the next time it starts."
        } finally {
            // The model is large. It is closed on the thread that reads, so never while a page is being read.
            runCatching { (read as? AutoCloseable)?.close() }
            val more = synchronized(failed) { running = false; again }
            if (more) start()
        }
    }

    private fun quiet(gen: Int): Boolean {
        while (gen == generation && SystemClock.uptimeMillis() - lastChange < QUIET) { state = "Waiting for writing to pause"; Thread.sleep(400) }
        return gen == generation
    }

    private fun paper(entry: GalleryEntry): Paper? {
        synchronized(papers) { papers[entry.id]?.takeIf { it.head == entry.head }?.let { return it } }
        val fresh = Paper(entry.head, (store.get(entry.id) ?: return null).pdfHash)
        synchronized(papers) { papers[entry.id] = fresh }
        return fresh
    }

    /** Papers with a scanned page that holds every term. */
    fun documents(terms: List<String>): Set<String> {
        if (terms.isEmpty()) return emptySet()
        val files = readings.files(terms, ScannedPage.RECOGNIZER)
        if (files.isEmpty()) return emptySet()
        return GalleryScope.entries.filter { it == GalleryScope.ACTIVE || it == GalleryScope.ARCHIVE }
            .flatMap { store.gallery(GalleryFilter(kind = Kind.PDF, scope = it)).entries }
            .filter { paper(it)?.hash in files }.mapNotNull { store.getWhole(it.id) }
            // A page that has text of its own by now is found by that text, not by an older reading.
            .filter { readings.search(listOf(it), terms, ScannedPage.RECOGNIZER, 1).isNotEmpty() }.mapTo(HashSet()) { it.id }
    }

    fun matches(doc: Doc, query: String): List<MachineHit> =
        if (doc.kind != Kind.PDF) emptyList() else runCatching { readings.search(listOf(doc), searchTerms(query), ScannedPage.RECOGNIZER) }.getOrDefault(emptyList())

    companion object {
        private const val ENABLED = "scanSearch.on"
        private const val QUIET = 3000L
        private const val TRIES = 3
        /** One recognizer for a run of pages; made on first use, so nothing of it starts while reading is off. */
        private fun reader(context: Context): (File, Int) -> PageWords = PageReader { ScannedPage.client(context) }
        private val open = HashMap<String, PageReadings>()
        fun file(context: Context, profile: String) = File(context.noBackupFilesDir, "derived/$profile/page-readings.sqlite")
        @Synchronized fun readings(context: Context, profile: String): PageReadings =
            open.getOrPut(profile) { PageReadings(file(context.applicationContext, profile).apply { parentFile?.mkdirs() }) }
    }
}

/** Reads pages with one recognizer until it is closed. The next page after that makes a new one. For one thread only. */
internal class PageReader(private val make: () -> TextRecognizer) : (File, Int) -> PageWords, AutoCloseable {
    private var client: TextRecognizer? = null
    override fun invoke(file: File, page: Int): PageWords {
        val image = ScannedPage.picture(file, page)
        try { return ScannedPage.read(client ?: make().also { client = it }, image) } finally { image.recycle() }
    }
    override fun close() { client?.close(); client = null }
}

private val readers = WeakHashMap<MainActivity, ScanReader>()
internal val MainActivity.scans: ScanReader
    get() = synchronized(readers) { readers.getOrPut(this) { ScanReader(applicationContext, store, ScanReader.readings(this, store.root.name), prefs) } }

/** Shows where a scanned page holds the words. Without a place, only the page. */
internal fun MainActivity.showScanned(hit: MachineHit) {
    if (doc.id != hit.doc.id || page != hit.page) return
    notice(if (hit.rects.isEmpty()) "Read from the scan, not checked. The place on the page is not known." else "Read from the scan, not checked")
    if (hit.rects.isNotEmpty()) locateOnPaper(hit.rects)
}

/** Settings · Scanned page search. */
@android.annotation.SuppressLint("SetTextI18n")
internal fun MainActivity.scannedPageSearch() {
    val box = column()
    box.mount(label("Folio can read scanned PDF pages on this tablet, so search finds their words. The reading model is part of the app, so it works offline. " +
        "Readings can be wrong. They stay here: they are never synced, backed up or exported, and they never change the PDF.", 14, colors.soft), FILL)
    box.mount(label("It reads printed English and other languages in the Latin alphabet. It does not read Telugu.", 14, colors.soft), FILL)
    val status = label("Checking…", 14, colors.ink).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    box.mount(status, FILL)
    val controls = row()
    box.mount(controls, FILL)
    lateinit var show: () -> Unit
    show = {
        work({ scans.readings.count() }) { pages ->
            status.text = "${if (scans.enabled) scans.state else "Off"} · $pages ${if (pages == 1) "page" else "pages"} read"
            controls.removeAllViews()
            controls.mount(button(if (scans.enabled) "Reading: on" else "Reading: off", scans.enabled) { scans.turn(!scans.enabled); show() }
                .apply { contentDescription = "Read scanned pages for search, ${if (scans.enabled) "on" else "off"}" })
            if (pages > 0) controls.mount(button("Forget readings") {
                dialog("Forget readings?", label("Search stops finding words in scanned pages, and reading is turned off. Your PDFs and notes are not touched."), "Forget") { scans.forget(); show() }
            }.apply { setTextColor(colors.danger) })
        }
    }
    dialog("Scanned page search", android.widget.ScrollView(this).apply { addView(box) })
    show()
}
