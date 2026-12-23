package studio.folio.tablet

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.os.SystemClock
import android.view.View
import androidx.core.content.edit
import folio.GalleryFilter
import folio.GalleryScope
import folio.Store
import folio.ink.HandwritingIndex
import folio.ink.RecognizedLine
import folio.ink.current
import folio.ink.fingerprint
import folio.ink.indexableLines
import folio.ink.reviewedInk
import java.util.WeakHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Languages the shipped recognizer reads on this tablet, as offered by Transcribe. */
internal val SEARCH_LANGUAGES = listOf("en-US" to "English", "te" to "Telugu")

/**
 * Optional background reading of unreviewed handwriting, so search can find it. Uses the recognizer Folio
 * already ships, only with languages already installed; it never downloads, uploads or changes a note.
 *
 * Work waits until writing has paused, reads one line at a time on its own low-priority thread, stops
 * as soon as the document changes again, and records a whole pass at once. At most [LIMIT] documents
 * wait; past that a library sweep picks up the rest later.
 */
internal class InkIndexer(
    private val context: Context,
    private val store: Store,
    private val index: HandwritingIndex,
    private val prefs: SharedPreferences
) {
    private val pending = LinkedHashSet<String>()
    private var sweep = false
    @Volatile private var lastChange = 0L
    @Volatile private var generation = 0
    @Volatile var state = "Idle"
        private set
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
        allowCoreThreadTimeOut(true)
    }
    private var running = false

    val languages: Set<String> get() = prefs.getStringSet(LANGUAGES, emptySet()).orEmpty()
    val paused: Boolean get() = prefs.getBoolean(PAUSED, false)
    val enabled get() = languages.isNotEmpty()

    /** Called after every local save. Cheap: it only notes the time and the document. */
    fun changed(doc: String?) {
        lastChange = SystemClock.uptimeMillis()
        if (!enabled || paused || doc == null) return
        synchronized(pending) {
            pending.remove(doc)
            if (pending.size >= LIMIT) sweep = true else pending.add(doc)
        }
        kick()
    }

    fun sweepLibrary() {
        if (!enabled || paused) return
        synchronized(pending) { sweep = true }
        kick()
    }

    fun setLanguage(tag: String, on: Boolean) {
        val next = if (on) languages + tag else languages - tag
        prefs.edit { putStringSet(LANGUAGES, next) }
        generation++
        sweepLibrary()
    }

    fun pause(on: Boolean) {
        prefs.edit { putBoolean(PAUSED, on) }
        generation++
        if (!on) sweepLibrary()
    }

    fun rebuild() {
        generation++
        worker.execute { runCatching { index.clearRecognized() } }
        sweepLibrary()
    }

    fun deleteAll() {
        prefs.edit { putStringSet(LANGUAGES, emptySet()); putBoolean(PAUSED, false) }
        generation++
        synchronized(pending) { pending.clear(); sweep = false }
        worker.execute { runCatching { index.clearRecognized() } }
    }

    private fun kick() {
        synchronized(pending) {
            if (running) return
            running = true
        }
        worker.execute(::drain)
    }

    private fun drain() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            while (true) {
                val gen = generation
                if (!enabled || paused) return
                if (!waitForQuiet(gen)) return
                val next = synchronized(pending) {
                    pending.firstOrNull()?.also { pending.remove(it) } ?: if (sweep) { sweep = false; SWEEP } else null
                } ?: return
                if (next == SWEEP) sweepOnce(gen) else read(next, gen)
            }
        } catch (_: Exception) {
            state = "Stopped after an error. Rebuild to try again."
        } finally {
            synchronized(pending) { running = false }
            state = if (paused) "Paused" else if (state.startsWith("Stopped")) state else "Up to date"
            if (synchronized(pending) { pending.isNotEmpty() || sweep } && enabled && !paused) kick()
        }
    }

    /** Never read while the person writes. Returns false when cancelled. */
    private fun waitForQuiet(gen: Int): Boolean {
        while (SystemClock.uptimeMillis() - lastChange < QUIET) {
            if (gen != generation) return false
            state = "Waiting for writing to pause"
            Thread.sleep(400)
        }
        return gen == generation
    }

    private fun sweepOnce(gen: Int) {
        state = "Checking library"
        for (scope in listOf(GalleryScope.ACTIVE, GalleryScope.ARCHIVE)) {
            for (entry in store.gallery(GalleryFilter(scope = scope)).entries) {
                if (gen != generation) return
                if (languages.any { index.indexedAt(entry.id, recognizer(it)) != entry.head })
                    synchronized(pending) { if (pending.size < LIMIT) pending.add(entry.id) else sweep = true }
            }
        }
        tidy()
    }

    /** Notes in Trash or deleted for good leave no readings or recorded selections behind. */
    private fun tidy() {
        val known = index.known()
        if (known.isEmpty()) return
        val trash = store.gallery(GalleryFilter(scope = GalleryScope.TRASH)).entries.mapTo(HashSet()) { it.id }
        for (id in known) if (id in trash || store.headId(id) == null) index.purge(id)
    }

    /** Runs even with reading switched off, so a deleted note's derived data does not linger. */
    fun tidyLater() = worker.execute { runCatching { tidy() } }

    private fun read(id: String, gen: Int) {
        val head = store.headId(id)
        val doc = store.getWhole(id)
        if (head != null && doc == null) return  // Damaged here. What was read of it before stays.
        if (head == null || doc == null || doc.deleted) { index.purge(id); return }
        for (tag in languages) {
            val recognizer = recognizer(tag)
            if (index.indexedAt(id, recognizer) == head) continue
            if (!Cursive.installed(context, tag)) continue
            state = "Reading ${doc.title}"
            val covered = doc.reviewedInk(index.memberships(id))
            val valid = doc.current(index.lines(id)).filter { it.recognizer == recognizer }.mapTo(HashSet()) { it.key }
            val lines = (0 until doc.pages).flatMap { page -> doc.indexableLines(page, covered) }
            val kept = HashSet<String>()
            val added = ArrayList<RecognizedLine>()
            Cursive.client(context, tag).use { client ->
                for (line in lines) {
                    if (!waitForQuiet(gen)) return
                    // A newer revision cancels this pass; the change that made it queues the next one.
                    if (store.headId(id) != head) return
                    val prints = line.map { it.fingerprint() }
                    val key = recognizer + "|" + prints.joinToString(",")
                    if (key in valid) { kept += key; continue }
                    val text = runCatching { Cursive.readLine(client, line) }.getOrDefault(emptyList())
                        .take(3).joinToString("\n")
                    if (text.isBlank()) continue
                    added += RecognizedLine(id, head, line.first().page, line.map { it.id }, prints, recognizer, text)
                }
            }
            if (gen != generation || store.headId(id) != head) return
            index.update(id, head, recognizer, kept, added)
        }
    }

    companion object {
        private const val LANGUAGES = "inkSearch.languages"
        private const val PAUSED = "inkSearch.paused"
        private const val LIMIT = 64
        private const val QUIET = 3000L
        private const val SWEEP = "\u0000sweep"
        fun recognizer(tag: String) = "mlkit-digital-ink:$tag:1"
    }
}

private val indexers = WeakHashMap<MainActivity, InkIndexer>()

internal val MainActivity.inkIndexer: InkIndexer
    get() = indexers.getOrPut(this) { InkIndexer(applicationContext, store, handwriting, prefs) }

/** Starts listening for local saves. Called once the library is open. Holds no activity alive. */
internal fun MainActivity.startInkIndex() {
    val owner = java.lang.ref.WeakReference(this)
    val handler = main
    var handle: java.io.Closeable? = null
    handle = store.onLocalChange {
        handler.post {
            val a = owner.get()
            if (a == null || a.isDestroyed) handle?.close() else { a.inkIndexer.changed(a.doc.id); a.scans.changed(a.doc.kind == folio.Kind.PDF) }
        }
    }
    handler.postDelayed({
        owner.get()?.takeUnless { it.isDestroyed }?.let { it.inkIndexer.tidyLater(); it.inkIndexer.sweepLibrary(); it.scans.start() }
    }, 15_000)
}

/** Model checks and downloads can take long: keep them off the save queue and the pen. */
private fun <T> MainActivity.offline(task: () -> T, failure: () -> Unit, done: (T) -> Unit) {
    Thread {
        val result = runCatching(task)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            result.fold(done) { failure() }
        }
    }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
}

/** Settings · Handwriting search: languages, pause, rebuild and delete, with what each one means. */
// Folio's interface text is written inline throughout; it is not yet translated.
@android.annotation.SuppressLint("SetTextI18n")
internal fun MainActivity.handwritingSearch() {
    val indexer = inkIndexer
    val box = column()
    box.mount(label("Folio can read handwriting you have not transcribed, on this tablet, so search finds it. " +
        "Readings stay here: they are never synced, backed up, exported or given to AI, and they never change a note. " +
        "Your reviewed transcriptions always come first.", 14, colors.soft), FILL)
    val status = label("Checking…", 14, colors.ink).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    box.mount(status, FILL)
    val languages = column()
    box.mount(languages, FILL)
    val controls = row()
    box.mount(controls, FILL)
    lateinit var refresh: () -> Unit
    refresh = {
        val index = handwriting
        offline({ Triple(index.readings(), index.documents(), SEARCH_LANGUAGES.map { (tag, _) ->
            runCatching { Cursive.installed(this, tag) }.getOrDefault(false) }) }, failure = {
            status.text = "Could not check the recognizer. Reviewed transcriptions are still searchable."
        }) { (lines, docs, installed) ->
            val mode = when {
                !indexer.enabled -> "Off"
                indexer.paused -> "Paused"
                else -> indexer.state
            }
            status.text = "$mode · $lines lines read in $docs documents"
            languages.removeAllViews()
            for ((i, pair) in SEARCH_LANGUAGES.withIndex()) {
                val (tag, name) = pair
                val on = tag in indexer.languages
                if (installed[i]) languages.mount(button(if (on) "$name: on" else "$name: off", on) {
                    indexer.setLanguage(tag, !on)
                    refresh()
                }.apply { contentDescription = "Read $name handwriting for search, ${if (on) "on" else "off"}" }, FILL)
                else languages.mount(button("Download $name model…") {
                    dialog("Download $name?", label("The handwriting model is downloaded once from Google and then works offline. " +
                        "Your ink is never uploaded."), "Download") {
                        status.text = "Downloading $name…"
                        offline({ Cursive.install(this, tag) }, failure = {
                            status.text = "Could not download. Check your connection. Nothing else changed."
                        }) { refresh() }
                    }
                }, FILL)
            }
            if (installed.none { it }) languages.mount(label("No handwriting model is installed. Search still finds reviewed transcriptions.", 13, colors.soft), FILL)
            controls.removeAllViews()
            if (indexer.enabled) {
                controls.mount(button(if (indexer.paused) "Resume" else "Pause") { indexer.pause(!indexer.paused); refresh() })
                controls.mount(button("Rebuild") { indexer.rebuild(); refresh() })
            }
            if (indexer.enabled || lines > 0) controls.mount(button("Delete readings") {
                dialog("Delete automatic readings?", label("Search will find only reviewed transcriptions until you turn a language on again. " +
                    "Your notes and transcriptions are not touched."), "Delete") { indexer.deleteAll(); refresh() }
            }.apply { setTextColor(colors.danger) })
        }
    }
    dialog("Handwriting search", android.widget.ScrollView(this).apply { addView(box) })
    refresh()
}
