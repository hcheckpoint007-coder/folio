package studio.folio.desktop

import folio.capture.Capture
import folio.*
import folio.research.gist
import folio.research.withoutHeld
import folio.research.finding
import folio.research.keep
import folio.research.with
import folio.research.line
import folio.research.note
import folio.research.outlook
import folio.research.paired
import folio.research.task
import folio.research.tried
import folio.research.what
import folio.research.withLine
import folio.research.withoutRecord
import folio.research.worked
import folio.research.hints
import folio.research.fit
import folio.Frame
import folio.assistant.*
import folio.ink.*
import folio.transport.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.awt.image.BufferedImage
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/**
 * The library owner behind the native Mac app. One process per profile holds the store,
 * so the Swift side never opens the database. Requests arrive on stdin and leave on
 * stdout as length-prefixed JSON. There is no socket. Closing stdin ends the process.
 *
 * Documents stay in this process. The client receives a view and sends only the fields it
 * changed, together with a token for the version it was looking at. Ink, page text and any
 * field the client does not know about can therefore never be dropped or rewritten by it.
 */
internal const val PROTOCOL = 1
private const val MAX_FRAME = 64 * 1024 * 1024
private const val TOKENS_PER_NOTE = 24
private val json = Json { encodeDefaults = true }

fun main(args: Array<String>) {
    // Diagnostics must never corrupt the message stream.
    val output = DataOutputStream(BufferedOutputStream(FileOutputStream(FileDescriptor.out), 1 shl 16))
    System.setOut(System.err)
    System.setProperty("java.awt.headless", "true")
    val at = args.indexOf("--profile")
    val profile = args.getOrNull(at + 1)?.takeIf { at >= 0 }?.let(::File)
    if (profile == null) { System.err.println("Folio helper needs --profile."); exitProcess(64) }
    val wire = Wire(DataInputStream(BufferedInputStream(System.`in`, 1 shl 16)), output)
    var lock: FileChannel? = null
    val helper = try {
        profile.mkdirs()
        lock = FileChannel.open(File(profile, ".folio.lock").toPath(), CREATE, WRITE)
        if (lock.tryLock() == null) {
            wire.send(buildJsonObject { put("event", "failed"); put("code", "locked")
                put("error", "This library is already open in another Folio window.") })
            exitProcess(3)
        }
        Helper(profile, wire)
    } catch (e: Exception) {
        System.err.println("Folio helper failed (${e.javaClass.simpleName}).")
        wire.send(buildJsonObject { put("event", "failed"); put("code", "open")
            put("error", e.message?.takeIf { "newer release" in it }
                ?: "Could not open this library. Check its folder permissions and available disk space. Your files have been left in place.") })
        exitProcess(1)
    }
    try { helper.serve() } finally { helper.close(); lock?.close() }
    exitProcess(0)
}

internal class Wire(private val input: DataInputStream, private val output: DataOutputStream) {
    fun read(): JsonObject? {
        val size = try { input.readInt() } catch (_: EOFException) { return null }
        if (size !in 2..MAX_FRAME) throw IOException("Invalid message size")
        val bytes = ByteArray(size)
        try { input.readFully(bytes) } catch (_: EOFException) { return null }
        return json.parseToJsonElement(bytes.decodeToString()).jsonObject
    }
    @Synchronized fun send(message: JsonObject) {
        val bytes = message.toString().encodeToByteArray()
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }
}

internal class Refused(message: String, val code: String = "refused") : Exception(message)

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.need(key: String) = text(key) ?: throw Refused("Missing $key", "request")
private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.list(key: String) = (this[key] as? JsonArray)?.map { it.jsonPrimitive.content }
private fun JsonArrayBuilder.obj(build: JsonObjectBuilder.() -> Unit) = add(buildJsonObject(build))

/**
 * `port` and `secrets` exist for tests: the app always listens on the shared port and keeps the pairing in the Keychain.
 * `backupDelay` is how long after opening the first automatic backup check runs.
 */
internal class Helper(
    private val profile: File, private val wire: Wire, port: Int = LocalLink.PORT, secrets: Secrets? = null,
    backupDelay: Long = 90_000L
) : Closeable {
    private val store = Store(profile)
    /** Machine readings of scanned pages, made only when the person turned reading on. Never synced or backed up. */
    private val readings by lazy { folio.research.PageReadings(File(profile, "derived/page-readings.db")) }
    private var readingsOpened = false
    private val docs = LinkedHashMap<String, Doc>()
    private val stamps = HashMap<String, Long>()
    @Volatile private var queue: Thread? = null
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "Folio library").also { t -> queue = t } }
    private val jobs = Executors.newFixedThreadPool(3) { Thread(it, "Folio work").apply { isDaemon = true } }
    private val running = ConcurrentHashMap<Long, Running>()
    /** One accepted request. It always gets exactly one answer, stopped or not. */
    private class Running(val interruptible: Boolean) { val cancel = Cancel(); var thread: Thread? = null }
    // What each editor last saw. A save is always compared with that exact document.
    // Tokens are kept per note, newest last. An editor's token is always one of the last few issued for its own
    // note, so work in other notes can never push it out, however long the editor sits idle.
    private val seen = HashMap<String, Doc>()
    private val issued = HashMap<String, ArrayDeque<String>>()
    private val sequence = AtomicLong()
    private val syncLock = Any()
    private var lastSync: JsonObject? = null
    private val link: LocalLink = LocalLink(store, port, secrets) { changes ->
        if (changes > 0) runCatching { writer.execute { reload(); wire.send(buildJsonObject { put("event", "changed"); put("library", library()) }); publishSync() } }
        else publishSync()
    }
    /** Why the last automatic backup failed. Empty when it did not. */
    @Volatile private var backupTrouble = ""
    private val told: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Says once what a person would otherwise only find in Settings. */
    private fun tell(what: String?) { if (what != null && told.add(what)) { runCatching { wire.send(buildJsonObject { put("event", "backup"); put("message", what) }) } } }
    /** Automatic and requested backups, one at a time and never on the library's own queue. */
    private val backups = java.util.concurrent.ScheduledThreadPoolExecutor(1) { Thread(it, "Folio backup").apply { isDaemon = true } }
        // What is only due later is not waited for when the library closes.
        .apply { executeExistingDelayedTasksAfterShutdownPolicy = false }
    /** Dated copies live beside the library folder, never inside it, so losing that folder does not lose them. */
    internal val backupFolder: File = profile.absoluteFile.let { File(it.parentFile, it.name + " Backups") }

    init {
        reload()
        // A damaged note is not in the list. Said once the window is there, so that nobody has to notice it by themselves.
        backups.schedule({ runCatching { tell(store.unreadable().takeIf { it.isNotEmpty() }?.let { gone -> gone.take(3).joinToString(", ") { "\u201c${store.called(it)}\u201d" } + (if (gone.size > 3) " and ${gone.size - 3} more" else "") +
            (if (gone.size == 1) " is" else " are") + " damaged in this library and cannot be opened. Your other notes are fine. A backup made before that can still have ${if (gone.size == 1) "it" else "them"}: import its file, or restore it into a new folder." }) } }, minOf(backupDelay, 5_000L), TimeUnit.MILLISECONDS)
        // Changes waiting for the tablet move without any other event, so their count is looked at now and then.
        // Only a status that differs from the last one sent becomes an event.
        link.every(2) { if (link.paired) publishSync() }
        backups.scheduleWithFixedDelay({ runCatching { if (Backups.due(backupFolder)) { Backups.write(store, backupFolder); tell(store.leftOut(Backups.left(backupFolder).left)) } }
            .onFailure { System.err.println("Folio helper: automatic backup failed (${it.javaClass.simpleName}).")
                backupTrouble = if (it is java.io.IOException) "Check free space on this Mac." else it.message ?: "Unexpected error."; tell("The daily backup could not be made. $backupTrouble") }
            .onSuccess { backupTrouble = "" }
            // Also when no new copy was due: a drive that was away last time gets the newest one now.
            copyToPlace() },
            backupDelay, 60 * 60 * 1000L, TimeUnit.MILLISECONDS)
    }

    private fun reload() {
        docs.clear(); stamps.clear()
        store.list(true).forEach { docs[it.id] = it; stamps[it.id] = store.lastModified(it.id) }
    }
    private fun remember(doc: Doc): String = synchronized(seen) {
        val mine = issued.getOrPut(doc.id) { ArrayDeque() }
        // A note that has not changed keeps the token it already has, so only real changes use up the few kept per note.
        mine.lastOrNull { seen[it] == doc } ?: sequence.incrementAndGet().toString().also { token ->
            seen[token] = doc; mine.addLast(token)
            while (mine.size > TOKENS_PER_NOTE) seen.remove(mine.removeFirst())
        }
    }
    private fun current(id: String) = docs[id] ?: throw Refused("This note is no longer in the library.", "missing")

    /** Reads until the app closes the pipe. Work already accepted is finished first. */
    fun serve() {
        var leaving: Long? = null
        while (true) {
            val message = try { wire.read() } catch (e: IOException) { System.err.println("Folio helper: ${e.message}"); null } ?: break
            val id = message["id"]?.jsonPrimitive?.longOrNull ?: continue
            val op = message.text("op") ?: continue
            val p = message["p"] as? JsonObject ?: JsonObject(emptyMap())
            if (op == "cancel") {
                // The request stays in its queue and answers "cancelled" when its turn comes. Taking it out of the queue
                // would leave the app waiting for an answer that never arrives. Work on the library is never interrupted
                // half way: it either has not started, or it finishes.
                running[p["target"]?.jsonPrimitive?.longOrNull ?: -1]?.let { synchronized(it) { it.cancel.stop(); if (it.interruptible) it.thread?.interrupt() } }
                continue
            }
            if (op == "bye") { leaving = id; break }
            val entry = Running(op in independent)
            running[id] = entry
            (if (op in independent) jobs else writer).execute { run(id, op, p, entry) }
        }
        // Requests to a model or a long search are stopped. Work on the library that was accepted is finished,
        // and only then is the app told it may close.
        running.values.forEach { synchronized(it) { if (it.interruptible) { it.cancel.stop(); it.thread?.interrupt() } } }
        jobs.shutdown()
        jobs.awaitTermination(5, TimeUnit.SECONDS)
        writer.shutdown()
        writer.awaitTermination(30, TimeUnit.SECONDS)
        leaving?.let { reply(it) { } }
    }

    private fun run(id: Long, op: String, p: JsonObject, entry: Running) {
        val cancel = entry.cancel
        try {
            synchronized(entry) { entry.thread = Thread.currentThread() }
            cancel.check()
            val result = handle(op, p, cancel) { part -> wire.send(buildJsonObject { put("id", id); put("part", part) }) }
            wire.send(buildJsonObject { put("id", id); put("ok", true); put("r", result) })
        } catch (_: CancellationException) { fail(id, "cancelled", "Stopped.") }
        catch (e: Refused) { fail(id, e.code, e.message!!) }
        catch (e: AssistantError) { fail(id, "assistant", e.message ?: "The request did not finish.") }
        catch (e: IllegalArgumentException) { fail(id, "invalid", e.message?.takeIf { it.length < 200 } ?: "That value is not valid.") }
        catch (_: java.nio.charset.CharacterCodingException) { fail(id, "invalid", "This text has a damaged character that cannot be stored. Nothing was changed. Remove it and try again.") }
        catch (_: RejectedExecutionException) { fail(id, "closing", "Folio is closing. Nothing was changed.") }
        catch (e: Throwable) {
            if (cancel.stopped()) fail(id, "cancelled", "Stopped.")
            else {
                System.err.println("Folio helper: $op failed (${e.javaClass.simpleName}).")
                fail(id, "failed", when (op) {
                    "edit", "bulk", "create" -> "Not saved. Keep this window open, free some space and try again."
                    "import" -> if (e.message == "Missing attachment") "This backup keeps its PDFs in the folder it lies in, and they could not be read from there. Nothing was added." else "That file could not be read. The original was not changed."
                    else -> e.message?.takeIf { e is IllegalStateException && it.length < 200 } ?: "That did not finish. Your library was not changed."
                })
            }
        } finally {
            running.remove(id)
            // The thread goes back to its pool without a leftover interruption, which would stop the next request.
            synchronized(entry) { entry.thread = null; Thread.interrupted() }
        }
    }
    private fun Cancel.stopped() = runCatching { check() }.isFailure
    private fun fail(id: Long, code: String, message: String) =
        wire.send(buildJsonObject { put("id", id); put("ok", false); put("code", code); put("error", message) })
    private fun reply(id: Long, build: JsonObjectBuilder.() -> Unit) =
        wire.send(buildJsonObject { put("id", id); put("ok", true); put("r", buildJsonObject(build)) })
    /** Runs on the library's own thread and waits for it. A stop request cannot abandon the wait: the answer says what happened. */
    private fun <T> onLibrary(task: () -> T): T {
        // Already there: waiting for itself would never end.
        if (Thread.currentThread() === queue) return task()
        val work = writer.submit(Callable(task)); var interrupted = false
        try {
            while (true) try { return work.get() } catch (_: InterruptedException) { interrupted = true }
        } catch (e: ExecutionException) { throw e.cause ?: e }
        finally { if (interrupted) Thread.currentThread().interrupt() }
    }

    // These run beside the library queue so a long one never delays a save.
    private val independent = setOf("ask", "look", "asked", "live", "past", "routerSignIn", "routerModels", "planSignIn", "planFresh", "planModels", "planEnd", "models", "import", "anchor", "locate", "recognizable", "math", "export", "pdfinfo",
        "backup", "backups", "restoreBackup", "checkBackup", "backupPlacePlan", "backupPlaceSet", "backupPlaceOff")

    private fun handle(op: String, p: JsonObject, cancel: Cancel, part: (JsonObject) -> Unit): JsonObject = when (op) {
        "hello" -> {
            if (p.number("version") != PROTOCOL) throw Refused("This app and its helper are different versions.", "version")
            buildJsonObject {
                put("version", PROTOCOL); put("profile", profile.absolutePath)
                put("library", library()); put("sync", linkStatus())
            }
        }
        "library" -> library()
        "open" -> {
            val d = current(p.need("id")); val heads = store.conflicts().filter { it.doc.id == d.id }
            // While two versions are kept, an editor that is on one of them stays on it. It names its version by token.
            val mine = p.text("token")?.let { t -> synchronized(seen) { seen[t] } }?.takeIf { own -> heads.any { it.doc == own } }
            JsonObject(view(mine ?: d) + ("conflict" to JsonPrimitive(heads.isNotEmpty())))
        }
        "create" -> create(p)
        "captureParts" -> captured(p).let { c -> buildJsonObject { put("title", c.title); put("quote", c.quote); c.url?.let { put("url", it) }
            put("private", store.isProtected(p.text("project")?.trim()?.ifBlank { null } ?: Capture.INBOX)) } }
        "capture" -> captured(p).let { c ->
            val project = p.text("project")?.trim()?.ifBlank { null } ?: Capture.INBOX
            commit(Capture.note(c, p.text("observation").orEmpty(), project, store.isProtected(project), title = p.text("title").orEmpty()), null)
        }
        "edit" -> edit(p)
        "bulk" -> bulk(p)
        "duplicate" -> {
            val d = current(p.need("id")); val next = uid()
            commit(d.copy(id = next, title = d.title + " copy", pinned = false,
                strokes = d.strokes.map { it.copy(id = uid()) },
                excerpts = d.excerpts.map { it.copy(id = uid(), sourceId = next) }), null)
        }
        "snapshot" -> current(p.need("id")).let { store.save(it, it); changed(it.id) }
        "search" -> buildJsonObject { putJsonArray("hits") {
            val hits = store.search(p.need("q"))
            hits.forEach { hit -> obj {
                put("id", hit.doc.id); put("title", hit.doc.title); put("snippet", hit.snippet)
                hit.page?.let { put("page", it) }; put("kind", hit.doc.kind.name); put("project", hit.doc.project)
                // Reviewed handwriting opens at its ink, not only at its page.
                hit.ink?.let { found ->
                    val words = p.need("q").lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    hit.doc.inkMatches(words, inkIndex().memberships(hit.doc.id)).map { it.target }.firstOrNull { it.anchor == found.anchor } ?: found
                }?.let { t -> put("stroke", t.anchor); putJsonArray("strokes") { t.strokes.forEach { add(it) } } }
                val page = hit.page
                if (page != null && hit.doc.kind == Kind.PDF)
                    put("source", if ("ocr-page-${page + 1}" in hit.doc.tags) "reviewed" else "embedded")
            } }
            // Scanned pages this Mac read, when reading is on: labelled, and only pages with no text of their own.
            p.text("recognizer")?.takeIf { it.isNotBlank() }?.let { recognizer ->
                val seen = hits.mapNotNullTo(HashSet()) { h -> h.page?.let { h.doc.id to it } }
                pageReadings().search(docs.values.toList().withoutHeld(), p.need("q").split(Regex("\\s+")), recognizer)
                    .filter { (it.doc.id to it.page) !in seen }.forEach { hit -> obj {
                        put("id", hit.doc.id); put("title", hit.doc.title); put("snippet", hit.snippet); put("page", hit.page)
                        put("kind", hit.doc.kind.name); put("project", hit.doc.project); put("source", "machine")
                        putJsonArray("rects") { hit.rects.forEach { add(json.encodeToJsonElement(Rect.serializer(), it)) } }
                    } }
            }
            // Handwriting this Mac read, when that is on. Reviewed transcripts were found above and always win.
            p.text("ink")?.takeIf { it.isNotBlank() }?.let { _ ->
                val terms = p.need("q").lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val index = inkIndex()
                for (id in index.docs(terms).take(50)) {
                    val d = docs[id]?.takeIf { !it.deleted }?.let { store.held().cover(it) } ?: continue
                    d.inkMatches(terms, index.memberships(id), index.lines(id)).filter { it.target.source == InkSource.RECOGNIZED }.take(20).forEach { m -> obj {
                        put("id", d.id); put("title", d.title); put("snippet", m.text.lineSequence().first()); put("page", m.target.page)
                        put("kind", d.kind.name); put("project", d.project); put("source", "ink")
                        put("stroke", m.target.anchor); putJsonArray("strokes") { m.target.strokes.forEach { add(it) } }
                    } }
                }
            }
        } }
        "readingQueue" -> buildJsonObject { putJsonArray("pages") {
            pageReadings().wanted(docs.values.toList(), p.need("recognizer"), p.number("limit") ?: 4)
                .forEach { (d, page) -> val hash = d.pdfHash!!; obj { put("id", d.id); put("page", page); put("hash", hash); put("pdf", store.blob(hash).path) } }
        } }
        "inkQueue" -> inkQueue(p.need("ink"), p.number("limit") ?: 6)
        "inkReadings" -> inkReadings(p.need("ink"), p["readings"]!!.jsonArray.associate { r -> r.jsonObject.need("key") to r.jsonObject.need("text") })
        "inkClear" -> { inkIndex().clearRecognized(); inkBlank.clear(); buildJsonObject { put("count", 0) } }
        "inkCount" -> buildJsonObject { put("count", inkIndex().readings()) }
        "pageReading" -> { pageReadings().put(p.need("hash"), p.number("page") ?: 0, p.number("rotation") ?: 0, p.need("recognizer"), p.text("text").orEmpty(),
                p["rects"]?.jsonArray?.map { rect(it.jsonObject) }.orEmpty())
            buildJsonObject { put("count", pageReadings().count()) } }
        "versions" -> versionsOf(current(p.need("id")))
        "template" -> {
            val t = folio.research.ResearchTemplate.entries.firstOrNull { it.name == p.need("template") } ?: throw Refused("Unknown template.", "request")
            val project = p.text("project")?.trim()?.ifBlank { null } ?: "Inbox"
            val inProject = docs.values.toList().withoutHeld().filter { it.project == project }
            val paper = p.text("paper")?.let { docs[it] }?.takeIf { it.kind == Kind.PDF }
            // The review of a private paper carries its title and link, so it starts private too.
            commit(t.create(project, store.isProtected(project) || paper?.localOnly == true, paper = paper,
                claim = p.text("claim").orEmpty(), projectDocs = inProject), null)
        }
        "reviewQueue" -> buildJsonObject { putJsonArray("items") {
            val project = p.text("project")
            val resolved = (p["resolved"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
            folio.research.reviewQueue(docs.values.toList().withoutHeld().filter { project == null || it.project == project }, resolved).take(300).forEach { i -> obj {
                put("key", i.key); put("kind", i.kind.name); put("kindTitle", i.kind.title); put("text", i.text); put("doc", i.doc.id); put("title", i.doc.title)
                put("offset", i.offset); i.excerptId?.let { put("excerpt", it) }
            } }
        } }
        "linkVersion" -> { val (a, b) = folio.research.linkVersions(current(p.need("id")), current(p.need("other")))
            commit(b, current(b.id)); commit(a, current(a.id)) }
        "unlinkVersion" -> current(p.need("id")).let { d -> commit(folio.research.unlinkVersions(d), d) }
        "reattach" -> reattach(current(p.need("from")), p.need("excerpt"), current(p.need("to")))
        "evidence" -> evidenceOf(current(p.need("id")))
        "trial" -> trial(p)
        "fit" -> fit(p)
        "sums" -> sums(p)
        "past" -> past(p)
        "outlook" -> outlook(p)
        "confirmCounts" -> keep(current(p.need("id")), p.number("page") ?: 0, p.need("quote"), p.text("passage"), (typed(p) ?: throw Refused("Fill in the three numbers and what was counted.")).line())
        "confirmRecord" -> confirmRecord(p)
        "dropRecord" -> docs.values.firstOrNull { d -> d.excerpts.any { it.id == p.need("passage") } }?.let { d -> step(listOf(d.copy(excerpts = d.excerpts.map { if (it.id == p.need("passage")) it.withoutRecord() else it }) to d)) } ?: throw Refused("This record is no longer linked.", "missing")
        "readings" -> readings(p)
        "practice" -> practice(p)
        "previewCheck" -> previewCheck(p)
        "saveCheck" -> saveCheck(p)
        "apart" -> buildJsonObject { put("text", folio.research.apart(p.text("ask").orEmpty(), p.text("ifOne").orEmpty(), p.text("ifOther").orEmpty())) }
        "keepQuestion" -> keepQuestion(p)
        "confirmValues" -> confirmValues(current(p.need("id")), p.number("page") ?: 0, p.number("index") ?: 0, p.text("first"), p.text("second"))
        "acceptCorrection" -> acceptCorrection(p)
        "changeWords" -> changeWords(current(p.need("id")), p.number("start") ?: -1, p.need("phrase"), p.need("to"))
        "keepWords" -> current(p.need("id")).let { d -> step(listOf(d.keep(p.need("evidence"), p.need("phrase"), java.time.LocalDate.now().toString()) to d)) }
        "takeBack" -> takeBack(p.need("step"))
        "flow" -> flows.run(p.need("name"), p.need("id"), (p["input"] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.content.orEmpty() }.orEmpty())
        "flows" -> buildJsonObject { putJsonArray("items") { Flows.NAMES.forEach { (n, t) -> obj { put("name", n); put("title", t) } } } }
        "left" -> { flows.left(p.need("id"), p.number("page") ?: 0, p.number("offset")); buildJsonObject { } }
        "readingsClear" -> { pageReadings().clear(); buildJsonObject { put("count", 0) } }
        "readingsCount" -> buildJsonObject { put("count", pageReadings().count()) }
        "history" -> history(p.need("id"))
        "restore" -> {
            val id = p.need("id"); val now = current(id)
            val old = store.history(id).firstOrNull { it.id == p.need("revision") }?.doc ?: throw Refused("That version is no longer available.")
            // What is kept on this Mac now stays kept here, also when it was not yet at the time of that version.
            commit(old.copy(deleted = false, localOnly = old.localOnly || now.localOnly), now)
        }
        "conflicts" -> buildJsonObject { putJsonArray("items") { store.conflicts().groupBy { it.doc.id }.forEach { (id, heads) -> obj {
            put("id", id); put("title", heads.first().doc.title)
            putJsonArray("versions") { heads.forEach { r -> obj { revision(r); put("text", r.doc.text.take(20_000)); put("strokes", r.doc.strokes.size); put("trashed", r.doc.deleted) } } }
        } } } }
        "resolve" -> {
            val id = p.need("id"); val heads = store.conflicts().filter { it.doc.id == id }
            val keep = heads.firstOrNull { it.id == p.need("keep") } ?: throw Refused("The versions changed. Review them again.")
            store.resolve(keep.doc, p.list("heads").orEmpty().toSet())
            changed(id)
        }
        "import" -> import(p, cancel)
        "export" -> export(p)
        // What is private in a file about to be made: the note itself, or notes a draft takes along with it.
        "exportHolds" -> current(p.need("id")).let { d -> buildJsonObject { put("own", d.localOnly); putJsonArray("sources") { if (p.need("kind") == "draft") referenced(d.text, docs.values.toList()).filter { it.localOnly && it.id != d.id }.forEach { add(it.title) } } } }
        // With a revision, the page as it was then.
        "ink" -> ink(p.text("revision")?.let { v -> store.history(p.need("id")).firstOrNull { it.id == v }?.doc ?: throw Refused("This version is no longer here.", "missing") } ?: current(p.need("id")), p.number("page") ?: 0, p.number("frame"))
        "figure" -> figure(p.need("stroke"))
        "transcripts" -> transcripts(p)
        "lines" -> lines(p)
        "pagetext" -> current(p.need("id")).let { d -> buildJsonObject { put("text", d.pageText.getOrNull(p.number("page") ?: 0).orEmpty()) } }
        "recognized" -> {
            val d = current(p.need("id")); val page = p.number("page") ?: 0
            val text = d.pageText.toMutableList().apply { while (size < d.pages) add("") }
            text[page] = p.need("text")
            commit(d.copy(pageText = text, tags = (d.tags + "ocr-page-${page + 1}").distinct()), d)
        }
        "anchor" -> anchored(p)
        "excerpt" -> excerpt(p)
        "locate" -> locateAll(p, cancel)
        "pdfinfo" -> onLibrary { current(p.need("id")) }.let { d -> buildJsonObject {
            val (places, _) = pdfNavigation(store.blob(d.pdfHash ?: throw Refused("This note has no PDF.")), 0)
            putJsonArray("places") { places.forEach { obj { put("name", it.name); put("page", it.index) } } }
        } }
        "links" -> links(current(p.need("id")))
        "resolveLink" -> destination(p.need("uri"))
        "doclink" -> current(p.need("to")).let { to -> guard(to, p.need("id")); buildJsonObject { put("text", "[${to.title.replace(']', ')')}](folio://doc/${to.id})") } }
        "citation" -> {
            val (d, e) = passage(p.need("excerpt"))
            guard(d, p.text("into"))
            buildJsonObject { put("text", d.citation(e, p.flag("quote") ?: true)) }
        }
        "bibliography" -> buildJsonObject {
            val sources = referenced(p.need("text"), docs.values.toList()).filter { it.pdfHash != null }
            if (sources.isEmpty()) throw Refused("Insert a citation from Sources first.")
            sources.forEach { guard(it, p.text("into")) }
            put("text", "\n\n## References\n\n" + sources.joinToString("\n\n") { it.bibliography() } + "\n")
            put("missing", sources.count { it.missing().isNotBlank() })
        }
        "cite" -> current(p.need("id")).let { d -> buildJsonObject { put("bibtex", d.bibtex()); put("csl", d.csl().toString()) } }
        "metadata" -> buildJsonObject {
            val (title, source) = try { metadata(p.need("text")) } catch (_: Exception) { throw Refused("That is not BibTeX or CSL-JSON.") }
            put("title", title); put("source", json.encodeToJsonElement(Source.serializer(), source))
        }
        "protect" -> { store.protectProject(p.need("project")); reload(); library() }
        "reindex" -> { store.rebuildIndex(); buildJsonObject { } }
        "sample" -> { store.sample(); reload(); library() }
        "demo" -> { store.demo(); reload(); library() }
        "study" -> { store.study(); reload(); library() }
        "school" -> { store.school(); reload(); library() }
        "schoolMatched" -> { store.schoolMatched() ?: throw Refused("Add the school record first."); reload(); library() }
        "report" -> { store.report(); reload(); library() }
        "season" -> { store.season(); reload(); library() }
        "studyCorrection" -> { store.studyCorrection() ?: throw Refused("Add the memory study first."); reload(); library() }
        "math" -> buildJsonObject { formula(p.need("source"), p.number("size") ?: 17, p.flag("display") ?: false)?.let { (data, w, h) ->
            put("png", data); put("width", w); put("height", h) } }
        "choices" -> buildJsonObject { putJsonArray("items") {
            sourceChoices(current(p.need("id")), docs.values.toList(), p.text("q").orEmpty()).take(24).forEach { c -> obj {
                put("excerpt", c.passage.id); put("title", c.source.title); put("label", c.passage.label); put("quote", c.passage.quote); put("score", c.score)
            } }
        } }
        "outside" -> { folio.assistant.Outside.allowed = p.flag("allowed") ?: false; buildJsonObject { put("allowed", folio.assistant.Outside.allowed) } }
        "models" -> buildJsonObject { putJsonArray("models") { Assistant.installed().forEach { add(it) } } }
        "ask" -> ask(p, cancel, part)
        "routerModels" -> buildJsonObject { putJsonArray("models") { Assistant.routed().forEach { add(it) } } }
        "routerSignIn" -> routerSignIn(cancel, part)
        "planSignIn" -> planSignIn(p, cancel, part)
        // The app keeps the account; this process only uses it. A new access token comes with a new refresh token, so the answer replaces the old one whole.
        "planFresh" -> folio.assistant.ChatGptPlan.fresh(plan(p)).let { a -> buildJsonObject { put("account", json.encodeToString(folio.assistant.PlanAccount.serializer(), a)); put("access", a.access); put("email", a.email) } }
        "planModels" -> buildJsonObject { putJsonArray("models") { folio.assistant.ChatGptPlan.models(plan(p)).forEach { (id, name) -> obj { put("id", id); put("name", name) } } } }
        "planEnd" -> buildJsonObject { put("ended", folio.assistant.Outside.allowed && folio.assistant.ChatGptPlan.end(plan(p))) }
        "answer" -> answer(p)
        // An answer as a document: the same sections, checks and limits as on the tablet.
        "look" -> answers.look(p); "asked" -> answers.ask(p, cancel, part); "answerDo" -> answers.change(p); "answersOf" -> answers.earlier(p); "answerOpen" -> answers.open(p); "answerKeep" -> answers.keep(p)
        "sends" -> answers.sends(p); "live" -> answers.figures(p); "reword" -> answers.reword(p); "reasoning" -> answers.export(p); "holdable" -> answers.holdable(p); "inquire" -> places.inquire(p); "writeDown" -> places.write(p); "around" -> places.around(p); "board" -> boards.look(p); "exercises" -> practising.start(p); "exerciseJudge" -> practising.judge(p); "exerciseFresh" -> practising.fresh(p); "exerciseRecord" -> practising.record(p); "boardDo" -> boards.change(p); "boardGather" -> boards.gather(p); "boards" -> boards.list(p); "expect" -> answers.expect(p); "expected" -> answers.expected(p); "drawing" -> answers.drawing(p); "aiLimits" -> answers.limits(p)
        // Questions asked beside a note are in the one list, answers written into one are in the other.
        "usage" -> buildJsonObject { putJsonArray("rows") { (File(profile, "usage.tsv").takeIf { it.isFile }?.readLines().orEmpty() + answers.used())
            .sortedByDescending { it.substringBefore('\t').toLongOrNull() ?: 0 }.take(100).forEach { add(it) } } }
        "usageClear" -> { File(profile, "usage.tsv").delete(); answers.limits(buildJsonObject { put("clear", "record") }); buildJsonObject { } }
        "sync" -> linkStatus()
        "invite" -> { link.invite(p.need("address")); publishSync() }
        "revoke" -> { link.revoke(); publishSync() }
        "revokeDevice" -> { link.revoke(p.need("id")); publishSync() }
        "renameDevice" -> { link.rename(p.need("id"), p.need("name")); publishSync() }
        "pause" -> { link.pause(); publishSync() }
        "resume" -> { link.resume(); publishSync() }
        "nudge" -> { link.nudge(); publishSync() }
        "backups" -> backupList()
        "backup" -> {
            try { backups.submit(Callable { Backups.write(store, backupFolder); backupTrouble = ""; copyToPlace() }).get() } catch (e: ExecutionException) { throw e.cause ?: e }
            backupList()
        }
        "backupPlacePlan" -> placePlan(File(p.need("into")))
        "backupPlaceSet" -> {
            val parent = placeParent(File(p.need("into")))
            backups.submit(Callable { saveChoice(Choice(parent.path, choice()?.takeIf { it.parent == parent.path }?.name ?: newPlaceName(), on = true)); copyToPlace() }).get()
            backupList()
        }
        "backupPlaceOff" -> { backups.submit(Callable { choice()?.let { saveChoice(it.copy(on = false, error = "")) } }).get(); backupList() }
        "restoreBackup" -> restoreBackup(p.need("name"), File(p.need("into")))
        "checkBackup" -> {
            val backup = Backups.list(backupFolder).firstOrNull { it.name == p.need("name") } ?: throw Refused("That backup is no longer there.", "missing")
            val scratch = File(System.getProperty("java.io.tmpdir"), "folio-check-" + uid())
            val r = backups.submit(Callable { Backups.check(backup, scratch, store) }).get()
            buildJsonObject { put("ok", r.ok); put("summary", r.summary); put("documents", r.documents); put("private", r.privateDocuments)
                put("missing", r.missingAttachments); put("differences", r.differences.size); r.problem?.let { put("problem", it) } }
        }
        else -> throw Refused("Unknown request $op", "request")
    }

    // Views -------------------------------------------------------------------------------

    private fun JsonObjectBuilder.summary(d: Doc) {
        put("id", d.id); put("title", d.title); put("kind", d.kind.name); put("project", d.project); put("notebook", d.notebook)
        put("tags", JsonArray(d.tags.map(::JsonPrimitive))); put("pinned", d.pinned); put("deleted", d.deleted); put("localOnly", d.localOnly)
        put("stamp", stamps[d.id] ?: 0L); put("pages", d.pages); put("strokes", d.strokes.size); put("excerpts", d.excerpts.size)
        // The Inbox is grouped by when each item arrived, not when it last changed.
        if (d.project.equals(Capture.INBOX, ignoreCase = true)) store.addedAt(listOf(d.id))[d.id]?.let { put("added", it) }
        // A small picture can give a result away before it is opened.
        if (d.kind == Kind.PDF && store.held().covers(d, 0)) put("covered", true)
        put("snippet", d.preview()); put("author", d.source.author); put("year", d.source.date)
    }
    /** F3: other versions of a paper (never by title), what differs, and which drafts cite each passage. */
    private fun versionsOf(paper: Doc): JsonObject = buildJsonObject {
        val all = docs.values.toList()
        putJsonArray("versions") { folio.research.versions(paper, all, { store.isProtected(it.project) || it.localOnly }).forEach { m -> obj {
            put("id", m.other.id); put("title", m.other.title); put("kind", m.kind.name); put("kindTitle", m.kind.title); put("reason", m.reason)
            putJsonArray("differences") { m.differences.forEach { f -> obj { put("field", f.field); put("here", f.here); put("there", f.there) } } }
        } } }
        putJsonArray("passages") { folio.research.citedPassages(paper, all).forEach { c -> obj {
            put("id", c.excerpt.id); put("quote", c.excerpt.quote); put("label", c.excerpt.label)
            putJsonArray("citedIn") { c.citedIn.forEach { d -> obj { put("id", d.id); put("title", d.title) } } }
        } } }
    }

    /** Moves one cited passage to another version, only if its quotation is found there; drafts follow. */
    private fun reattach(from: Doc, excerptId: String, to: Doc): JsonObject {
        val excerpt = from.excerpts.firstOrNull { it.id == excerptId } ?: throw Refused("That passage is no longer on this paper.", "missing")
        val labels = runCatching { to.pdfHash?.let { h -> org.apache.pdfbox.Loader.loadPDF(store.blob(h)).use { it.documentCatalog.pageLabels?.labelsByPageIndices?.toList() } } }.getOrNull()
        return when (val r = folio.research.reattach(excerpt, from, to, docs.values.toList()) { labels?.getOrNull(it) ?: (it + 1).toString() }) {
            is folio.research.Reattachment.Unresolved -> buildJsonObject { put("moved", false); put("reason", r.reason) }
            is folio.research.Reattachment.Moved -> {
                commit(r.target, to)
                for (d in r.drafts) commit(d, current(d.id))
                buildJsonObject { put("moved", true); put("excerpt", r.passage.id); put("label", r.passage.label); put("drafts", r.drafts.size) }
            }
        }
    }

    // ---- Evidence: what notes and drafts rest on, worked out here from the notes themselves. No model, no network.

    private fun evidence(forPrivate: Boolean) = folio.research.Evidence(docs.values.toList(), forPrivate = forPrivate)
    private fun rects(list: List<Rect>) = JsonArray(list.map { json.encodeToJsonElement(Rect.serializer(), it) })
    private fun JsonObjectBuilder.values(f: folio.research.Finding, gap: folio.research.Outcome = f.gap) {
        put("firstLabel", f.first.label); put("secondLabel", f.second.label); put("first", f.first.title); put("second", f.second.title)
        put("firstValue", folio.research.plain(f.first.value)); put("secondValue", folio.research.plain(f.second.value))
        put("time", f.window?.words ?: "Time not stated"); put("sample", f.sample); put("missing", gap is folio.research.Outcome.Missing)
        put("gap", (gap as? folio.research.Outcome.Value)?.short ?: gap.text); put("gapWords", gap.text)
    }
    private fun JsonObjectBuilder.place(source: Doc, page: Int, quote: String, at: List<Rect>) {
        put("source", source.id); put("title", source.title); put("cite", folio.research.citeLabel(source)); put("page", page); put("quote", quote); put("rects", rects(at))
        source.pdfHash?.let { put("pdf", store.blob(it).path) }
    }
    private fun JsonObjectBuilder.column(e: folio.research.Evidenced, f: folio.research.Finding = e.finding, gap: folio.research.Outcome = f.gap) {
        put("id", e.id); put("label", e.excerpt.label); place(e.source, e.excerpt.page, e.excerpt.quote, e.excerpt.rects); values(f, gap)
    }
    private fun plainWords(s: folio.research.Statement) = folio.research.folioLinks(s.doc.text).filter { it.start >= s.start && it.end <= s.end }.sortedByDescending { it.start }
        .fold(s.text) { t, l -> t.replaceRange(l.start - s.start, l.end - s.start, "(${l.caption})") }.trim()
    private fun JsonObjectBuilder.sentence(s: folio.research.Statement) {
        put("doc", s.doc.id); put("title", s.doc.title); put("start", s.start); put("text", plainWords(s)); put("note", s.note)
        putJsonArray("flags") { s.flags.forEach { f -> obj {
            put("check", f.check.title); put("phrase", f.phrase); put("start", f.start); put("why", f.why); put("evidence", f.evidence)
            f.suggestion?.let { put("suggestion", it); if (f.check == folio.research.Check.NUMBER && folio.research.Recipe.from(f.phrase, it, s.doc.project, s.text.trim()) != null) put("teach", true) }; f.kept?.let { put("kept", it) }
        } } }
    }
    private fun correctionId(c: folio.research.Correction) = "${c.old.id}|${c.paper.id}"

    private fun evidenceOf(d: Doc): JsonObject {
        val view = evidence(d.localOnly)
        val here = view.all.filter { it.source.id == d.id } + view.marks.filter { it.doc.id == d.id }.map { it.target } + view.statements.filter { it.doc.id == d.id }.flatMap { it.cites }
        val threads = here.map(view::current).distinctBy { it.finding.key to it.source.project }
        val waiting = folio.research.waiting(docs.values.toList(), view).filter { c -> threads.any { t -> t.finding.key == c.old.finding.key && t.source.project == c.old.source.project } || c.paper.id == d.id }
        return buildJsonObject {
            putJsonArray("corrections") { waiting.forEach { c -> obj {
                put("id", correctionId(c)); put("topic", c.old.finding.topic)
                putJsonObject("old") { column(c.old, c.told.first) }
                putJsonObject("new") { place(c.paper, c.page, c.proposal.quote, locate(store.blob(requireNotNull(c.paper.pdfHash)), c.page, c.proposal.quote.replace('\n', ' '))); values(c.told.second); put("label", (c.page + 1).toString()) }
                putJsonArray("touches") { c.touches.forEach { s -> obj { sentence(s); putJsonArray("edits") { c.edits(s).forEach { e -> obj { put("before", e.before); put("after", e.after); put("start", e.start) } } } } } }
            } } }
            putJsonArray("threads") { threads.forEach { t -> obj {
                val thread = view.thread(t)
                put("id", t.id); put("topic", t.finding.topic)
                putJsonArray("columns") { thread.forEach { e -> obj { column(e) } } }
                putJsonArray("proposed") { view.candidates(t.source.project, "", t.finding).take(2).forEach { l -> obj { place(l.source, l.page, l.proposal.quote, emptyList()); values(l.proposal.finding)
                    put("limits", l.proposal.limits); put("index", folio.research.proposals(l.source.pageText[l.page]).indexOfFirst { it.finding == l.proposal.finding }) } } }
                val marks = view.marks.filter { m -> thread.any { it.id == view.current(m.target).id } }
                putJsonArray("questions") { marks.filter { it.kind == folio.research.MarkKind.QUESTION }.forEach { add(it.text) } }
                putJsonArray("rules") { marks.filter { it.rule != null }.forEach { m -> obj {
                    val rule = requireNotNull(m.rule)
                    val now = view.current(m.target); val told = view.told(now)
                    put("text", m.text); rule.holds(told)?.let { put("holds", it) }
                    rule.boundary(told)?.let { put("edge", folio.research.plain(it)); put("on", now.id) }
                } } }
                putJsonArray("outdated") { marks.filter(view::outdated).forEach { m -> obj { put("text", m.text); put("from", m.target.place); put("now", view.told(view.current(m.target)).gap.text) } } }
                putJsonArray("statements") { view.statements.filter { s -> s.cites.any { c -> thread.any { it.id == view.current(c).id } } }.forEach { s -> obj { sentence(s) } } }
            } } }
            counts(d, view)
            if (d.kind == Kind.PDF) putJsonArray("unconfirmed") { d.pageText.forEachIndexed { page, text -> folio.research.proposals(text).forEachIndexed { i, found ->
                if (d.excerpts.none { e -> e.page == page && e.finding()?.key == found.finding.key }) obj { place(d, page, found.quote, emptyList()); values(found.finding); put("index", i) } } } }
        }
    }

    /** What would follow if papers were left out or a value were different. Answers, and changes nothing. */
    private fun trial(p: JsonObject): JsonObject {
        val e = evidence(forPrivate = true)[p.need("evidence")] ?: throw Refused("This passage is no longer linked.", "missing")
        val view = evidence(e.source.localOnly || current(p.need("id")).localOnly)
        val values = (p["values"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> v.jsonPrimitive.content.toBigDecimalOrNull()?.let { k to it } }.toMap()
        val result = view.test(e, folio.research.Scenario(p["without"]?.jsonArray.orEmpty().mapTo(hashSetOf()) { it.jsonPrimitive.content }, values))
        return buildJsonObject {
            putJsonArray("columns") { result.trials.forEach { t -> obj { column(t.evidence, t.finding, t.after) } } }
            putJsonArray("notes") { result.marks.forEach { m -> obj { put("text", m.mark.text); put("note", m.note); put("lost", m.lost) } } }
            putJsonArray("statements") { result.statements.forEach { s -> obj { put("text", plainWords(s.statement)); put("note", s.note); put("lost", s.lost) } } }
            put("untouched", result.untouched)
        }
    }

    /** What was handed out lately, so that a reply is read against the very words it answers and not against today's. */
    private val handed = LinkedHashMap<String, folio.assistant.Packet>()
    private val shared = object : Answering.Library {
        override fun doc(id: String) = onLibrary { current(id) }
        override fun all() = onLibrary { docs.values.toList() }
        override fun history(id: String) = onLibrary { store.history(id) }
        override fun since(id: String) = onLibrary { store.history(id).minOfOrNull { it.timestamp } }
        override fun passage(id: String) = onLibrary { this@Helper.passage(id) }
        override fun head(id: String) = onLibrary { store.headId(id) }
        override fun locked(project: String) = onLibrary { store.isProtected(project) }
        override fun save(next: Doc, base: Doc?) = onLibrary { commit(next, base) }
        override fun save(changes: List<Pair<Doc, Doc>>, fresh: Doc?) = onLibrary {
            val written = store.save(changes, listOfNotNull(fresh)); for (r in written) { val now = store.get(r.doc.id) ?: continue; docs[now.id] = now; stamps[now.id] = store.lastModified(now.id) }
            val last = written.last().doc; JsonObject(view(last) + ("sent" to JsonPrimitive(remember(last))) + ("conflict" to JsonPrimitive(false)))
        }
    }
    private val answers = Answering(profile, shared); private val boards = Boards(shared, answers::known); private val places = Places(shared) { d, page, quote -> d.pdfHash?.let { runCatching { locate(store.blob(it), page, quote) }.getOrNull() }.orEmpty() }; private val practising = Practising(shared, answers::known)

    // Two counts of the same people, what they leave open, and the checks a person taught.

    private fun JsonObjectBuilder.paired(c: folio.research.Paired) {
        put("people", c.people); put("total", c.total); put("what", c.what); put("first", c.first); put("before", c.before); put("second", c.second); put("after", c.after); put("net", (if (c.net > 0) "+" else "") + folio.research.grouped(c.net))
        putJsonArray("held") { c.held.forEach { add(it.name) } }
    }
    /** A check learned in a private draft is private: it never speaks up, or shows itself, beside a note that is not. */
    private fun recipes(forPrivate: Boolean) = docs.values.filter { forPrivate || !it.localOnly }.mapNotNull { d -> folio.research.Recipe.of(d)?.takeIf { it.project == d.project } }
    private fun JsonObjectBuilder.counts(d: Doc, view: folio.research.Evidence) {
        val stated = (view.counted.filter { it.source.id == d.id } + view.claims.filter { it.doc.id == d.id }.map { it.target } + view.statements.filter { it.doc.id == d.id }.flatMap { it.counts }).distinctBy { it.id }
        putJsonArray("counts") { stated.forEach { c -> val f = folio.research.Fitting(view, c); obj {
            put("id", c.id); put("label", c.excerpt.label); place(c.source, c.excerpt.page, c.excerpt.quote, c.excerpt.rects); paired(c.paired)
            putJsonArray("marks") { f.marks.forEach { m -> obj {
                put("id", m.id); put("doc", m.doc.id); put("title", m.doc.title); put("text", m.text)
                f.said(m)?.let { said -> val (standing, reason) = f.verdict(said); val why = listOf(reason, m.said.note).filter { it.isNotEmpty() }.joinToString(" "); put("read", f.spoken(said)); put("standing", standing.title); put("sure", standing == folio.research.Standing.REQUIRED); put("why", why) }
                    ?: put("why", m.said.note)
            } } }
            putJsonArray("records") { view.records(c).forEach { r -> obj { put("id", r.id); put("label", r.excerpt.label); place(r.source, r.excerpt.page, r.excerpt.quote, r.excerpt.rects) } } }
            putJsonArray("offered") { view.rowCandidates(c).take(3).forEach { l -> obj { place(l.source, l.page, l.proposal.quote, emptyList()); put("quantity", l.proposal.row.quantity.name); put("name", c.paired.name(l.proposal.row.quantity)); put("count", l.proposal.row.count); l.proposal.row.total?.let { put("total", it) } } } }
            putJsonArray("statements") { f.drafts.forEach { s -> obj { sentence(s) } } }
        } } }
        // Sentences that cite words only. Nothing is scored; a reason without a source is asked about.
        putJsonArray("asked") { view.statements.filter { s -> s.cites.isEmpty() && s.counts.isEmpty() && s.flags.isNotEmpty() && (s.doc.id == d.id || d.excerpts.any { it.id in s.passages }) }.forEach { s -> obj { sentence(s); s.passages.firstOrNull()?.let { put("passage", it) } } } }
        val mine = recipes(d.localOnly).filter { it.project == d.project }
        putJsonArray("caught") { folio.research.caught(d, mine).forEach { h -> obj { put("recipe", h.recipe.id); put("start", h.start); put("phrase", h.phrase); put("say", h.recipe.say); if (h.recipe.instead.isNotBlank()) put("instead", h.recipe.instead) } } }
        putJsonArray("checks") { mine.forEach { r -> obj { check(r) } } }
        putJsonArray("quarrels") { folio.research.quarrels(mine).forEach { (a, b) -> add("${a.name} and ${b.name} ask for opposite words. Pause one of them.") } }
        if (d.kind == Kind.PDF) putJsonArray("pairs") { d.pageText.forEachIndexed { page, text -> folio.research.pairedCounts(text).filter { p -> view.counted.none { it.source.id == d.id && it.excerpt.page == page && it.paired.before == p.paired.before && it.paired.after == p.paired.after } }.forEach { p -> obj {
            place(d, page, p.quote, emptyList()); paired(p.paired); folio.research.CountLead(d, page, p, 0).passage?.let { put("passage", it.id) }
            putJsonObject("says") { p.says.forEach { (c, w) -> put(c.name, w) } }; putJsonObject("warns") { p.warns.forEach { (c, w) -> put(c.name, w) } } } } } }
    }
    private fun JsonObjectBuilder.check(r: folio.research.Recipe) { put("id", r.id); put("name", r.name); put("words", r.op == folio.research.Op.WORDS); put("when", r.op.words); put("look", r.look.joinToString(" | ")); put("say", r.say); put("instead", r.instead); put("except", r.except); put("example", r.example); put("on", r.on); put("portable", r.portable()) }

    private fun counted(p: JsonObject): Pair<folio.research.Evidence, folio.research.Counted> {
        val source = docs.values.firstOrNull { d -> d.excerpts.any { it.id == p.need("counts") } } ?: throw Refused("These counts are no longer linked.", "missing")
        val view = evidence(source.localOnly || p.text("id")?.let { docs[it]?.localOnly } == true)
        return view to (view.counts(p.need("counts")) ?: throw Refused("These counts are no longer linked.", "missing"))
    }
    /** One history that fits, and everything the two counts allow. Answers, and changes nothing. */
    private fun fit(p: JsonObject): JsonObject {
        val (view, c) = counted(p); val f = folio.research.Fitting(view, c, p["without"]?.jsonArray.orEmpty().mapTo(hashSetOf()) { it.jsonPrimitive.content })
        return buildJsonObject {
            put("title", f.title); put("caution", f.caution); put("legend", f.legend); put("total", c.paired.total)
            putJsonArray("refused") { f.refused.forEach { add(it) } }
            f.open?.let { o ->
                val h = requireNotNull(f.history(p.text("both")?.toLongOrNull() ?: o.high))
                put("low", o.low); put("high", o.high); put("both", h.both); put("told", f.told(h)); put("settled", o.settled)
                putJsonArray("rows") { folio.research.FOUR.forEach { (q, sign) -> obj { put("name", c.paired.name(q)); put("sign", sign); put("count", h[q]); put("words", folio.research.grouped(h[q])) } } }
                putJsonArray("claims") { f.claims.forEach { (words, claim) -> obj { put("text", f.standsIn(words, claim, h)); put("holds", claim.holds(h)) } } }
                f.look?.let { l -> putJsonObject("look") { put("ask", l.ask); put("why", l.why); put("easier", l.easier); put("easierWhy", l.easierWhy) } }
                f.safe?.let { w -> put("safe", w.sentence + "."); w.also?.let { put("also", it) } }
                putJsonArray("fixes") { f.fixes.forEach { (s, x) -> obj { put("doc", s.doc.id); put("title", s.doc.title); put("start", x.start); put("phrase", x.phrase); put("to", x.suggestion ?: "") } } }
            }
        }
    }
    private fun heldIn(p: JsonObject) = p["held"]?.jsonArray.orEmpty().mapNotNull { h -> folio.research.Condition.entries.firstOrNull { it.name == h.jsonPrimitive.content } }.toSet()
    private fun typed(p: JsonObject) = folio.research.typedCounts(p.text("people").orEmpty(), p.text("total").orEmpty(), p.text("what").orEmpty(), p.text("first").orEmpty(), p.text("before").orEmpty(), p.text("second").orEmpty(), p.text("after").orEmpty(), heldIn(p))
    private fun outlook(p: JsonObject) = buildJsonObject { val (words, wrong) = typed(p)?.outlook() ?: ("Fill in the three numbers and what was counted." to false); put("text", words); put("wrong", wrong); put("ready", typed(p) != null) }

    /** Keeps a line with its passage in the paper, marking the place when the passage is new. */
    private fun keep(d: Doc, page: Int, quote: String, passage: String?, line: String): JsonObject {
        val old = d.excerpts.firstOrNull { it.id == passage } ?: d.excerpts.firstOrNull { it.page == page && it.hash == d.pdfHash && it.quote == quote && it.finding() == null }
        val e = (old ?: Excerpt(sourceId = d.id, hash = requireNotNull(d.pdfHash), page = page, label = (page + 1).toString(), rects = locate(store.blob(d.pdfHash!!), page, quote.replace('\n', ' ')), quote = quote)).withLine(line)
        return step(listOf(d.copy(excerpts = if (old == null) d.excerpts + e else d.excerpts.map { if (it.id == old.id) e else it }) to d))
    }
    private fun confirmRecord(p: JsonObject): JsonObject {
        val (_, c) = counted(p); val q = folio.research.Quantity.entries.firstOrNull { it.name == p.need("quantity") } ?: throw Refused("Folio cannot use this kind of record.")
        val row = folio.research.Row(q, p.text("count")?.trim()?.replace(",", "")?.toLongOrNull() ?: throw Refused("Enter the number the record gives."), p.text("of")?.toLongOrNull(), c.id)
        (c.paired.fit(listOf(row)) as? folio.research.Fit.Conflict)?.let { throw Refused(it.why.joinToString(" ")) }
        return keep(current(p.need("id")), p.number("page") ?: 0, p.need("quote"), null, row.line())
    }
    private fun readings(p: JsonObject): JsonObject {
        val e = evidence(forPrivate = true)[p.need("evidence")] ?: throw Refused("This passage is no longer linked.", "missing")
        val view = evidence(e.source.localOnly || current(p.need("id")).localOnly)
        val r = folio.research.Reread(view, view.current(e), p["skipped"]?.jsonArray.orEmpty().mapTo(hashSetOf()) { it.jsonPrimitive.content })
        return buildJsonObject {
            put("about", folio.research.Reread.ABOUT); put("caution", folio.research.Reread.CAUTION); put("ruled", r.rule != null); put("none", r.none); r.left?.let { put("left", it) }
            putJsonArray("choices") { r.readings.choices.forEachIndexed { i, c -> obj { put("ask", c.ask); put("decides", i in r.readings.decisive); putJsonArray("options") { c.options.forEachIndexed { o, t -> obj { put("text", t); put("key", r.key(i, o)) } } } } } }
            putJsonArray("conclusions") { r.conclusions.forEach { (said, holds, ways) -> obj { put("text", said); holds?.let { put("holds", it) }; put("ways", ways.filter { it.isNotBlank() }.joinToString("\n")) } } }
            putJsonArray("fixes") { r.fixes.forEach { (s, f, to) -> obj { put("doc", s.doc.id); put("title", s.doc.title); put("start", f.start); put("phrase", f.phrase); put("to", to); put("text", plainWords(s).replaceFirst(f.phrase, to)) } } }
        }
    }
    /** A table to draw up: the counts in front of the person, or fresh ones from a number. The answer is not sent with the question. */
    private fun practice(p: JsonObject): JsonObject {
        val seed = p.text("seed")?.toLongOrNull(); val a = if (seed != null) folio.research.fresh(seed) else counted(p).second.paired
        val given = p["answer"]?.jsonArray?.map { it.jsonPrimitive.content.trim().replace(",", "").toLongOrNull() }?.takeIf { l -> l.size == 4 && l.all { it != null } }?.let { (w, x, y, z) -> folio.research.History(w!!, x!!, y!!, z!!) }
        return buildJsonObject {
            put("task", a.task()); putJsonArray("rows") { folio.research.FOUR.forEach { add(a.name(it.first)) } }
            given?.let { h -> a.tried(h).let { put("says", it.says); put("fits", it.fits) } }
            val help = p.number("help") ?: 0; val hints = a.hints(given)
            putJsonArray("hints") { hints.take(help).forEach { add(it) }; if (help > hints.size) (a.fit() as? folio.research.Fit.Open)?.worked()?.let { h -> add("One of many: " + folio.research.FOUR.joinToString(", ") { (q, _) -> "${a.name(q).lowercase()} ${folio.research.grouped(h[q])}" } + ".") } }
            put("more", help <= hints.size)
        }
    }
    /** A check as it stands in the form: what it would flag now, and whether it repeats or contradicts another. Nothing is kept. */
    private fun checkOf(p: JsonObject): folio.research.Recipe {
        val d = (p.text("doc") ?: p.text("id"))?.let { docs[it] }; val old = p.text("recipe")?.ifBlank { null }?.let { k -> recipes(docs[p.text("id")]?.localOnly == true).firstOrNull { it.id == k } ?: throw Refused("This check was changed or removed.", "missing") }
        val base = old ?: folio.research.Recipe.from(p.need("phrase"), p.need("to"), requireNotNull(d).project, p.text("sentence").orEmpty()) ?: throw Refused("Folio cannot make a check from this change.")
        fun text(k: String, was: String) = p.text(k)?.trim()?.replace('\n', ' ') ?: was
        return base.copy(look = p.text("look")?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: base.look, say = text("say", base.say), instead = text("instead", base.instead), except = text("except", base.except), on = p.text("on")?.toBooleanStrictOrNull() ?: base.on)
    }
    private fun previewCheck(p: JsonObject): JsonObject {
        val shown = docs[p.text("id")]?.localOnly == true; val r = checkOf(p); val others = recipes(shown).filter { it.project == r.project && it.id != r.id }
        val hits = docs.values.filter { it.project == r.project && it.kind == Kind.DRAFT && !it.deleted && (shown || !it.localOnly) }.flatMap { d -> folio.research.caught(d, listOf(r.copy(on = true))).map { "“${it.phrase}” in “${d.title}”" } }
        return buildJsonObject { putJsonObject("check") { check(r) }; putJsonArray("hits") { hits.take(6).forEach { add(it) } }; put("more", maxOf(0, hits.size - 6)); put("valid", folio.research.Recipe.of(r.note()) != null)
            putJsonArray("warnings") { folio.research.repeats(r, others)?.let { add("You already have this check: ${it.name}.") }; folio.research.quarrels(others + r).forEach { (a, b) -> add("${a.name} and ${b.name} ask for opposite words.") } } }
    }
    private fun saveCheck(p: JsonObject): JsonObject {
        val r = checkOf(p); if (folio.research.Recipe.of(r.note()) == null) throw Refused("Say what to look for and what it should tell you.")
        if (r.id.isBlank()) return made(r.note(docs[p.text("doc") ?: p.need("id")]?.localOnly == true))
        val d = current(r.id); return step(listOf(d.copy(text = r.text, title = "Check · ${r.name}", deleted = p.text("remove") == "true") to d))
    }
    /** A new note whose making can be taken back: it starts in the Trash, so undo puts it there again. */
    private fun made(doc: Doc): JsonObject { val first = store.save(doc.copy(deleted = true)).doc; docs[first.id] = first; return step(listOf(first.copy(deleted = false) to first)) }
    private fun keepQuestion(p: JsonObject): JsonObject {
        val passage = docs.values.firstNotNullOfOrNull { d -> d.excerpts.firstOrNull { it.id == p.need("passage") }?.let { folio.research.citation(d, it) } } ?: throw Refused("This passage is no longer here.", "missing"); val d = current(p.need("id"))
        if (listOf("one", "other", "ask").any { p.text(it).isNullOrBlank() }) throw Refused("Write two accounts and a question first.")
        return made(folio.research.openQuestion(passage, d.project, d.localOnly, p.need("one"), p.need("other"), p.need("ask"), p.text("ifOne").orEmpty(), p.text("ifOther").orEmpty()))
    }

    // Steps that can be taken back once, while nothing they touched has changed since.
    private val steps = LinkedHashMap<String, List<Pair<Doc, Doc>>>()
    /** The offline workflows. Changed notes go in one step that can be taken back; a new note is made and opened. */
    private val flows by lazy { Flows(store.root, { docs[it] }, { docs.values.toList() }, { store.linked() }, store::headId, store::history) { changes, made ->
        if (made != null) { store.save(made); docs[made.id] = store.get(made.id)!!; stamps[made.id] = store.lastModified(made.id) }
        val done = changes.map { it to current(it.id) }.filter { (a, b) -> a != b }; val s = if (done.isEmpty()) buildJsonObject { put("library", library()) } else step(done)
        if (made == null) s else JsonObject(s + ("open" to JsonPrimitive(made.id))) } }
    private fun step(changes: List<Pair<Doc, Doc>>): JsonObject {
        val written = try { store.save(changes) } catch (stale: IllegalStateException) { throw Refused("Something changed while this was open. Look at it again.", "stale") }
        for (r in written) { docs[r.doc.id] = store.get(r.doc.id) ?: r.doc; stamps[r.doc.id] = store.lastModified(r.doc.id) }
        val key = uid()
        steps[key] = changes
        while (steps.size > 40) steps.remove(steps.keys.first())
        return buildJsonObject { put("step", key); put("library", library()); putJsonArray("changed") { changes.forEach { add(it.first.id) } } }
    }
    private fun takeBack(key: String): JsonObject {
        val changes = steps.remove(key) ?: throw Refused("This change can no longer be taken back here. Earlier versions are in History.", "stale")
        if (changes.any { (after, _) -> docs[after.id] != store.get(after.id) || docs[after.id] != after }) throw Refused("This was edited since. Earlier versions are in History.", "stale")
        return step(changes.map { (after, before) -> before to after })
    }

    private fun confirmValues(d: Doc, page: Int, index: Int, first: String?, second: String?): JsonObject {
        val read = folio.research.proposals(d.pageText.getOrNull(page).orEmpty()).getOrNull(index) ?: throw Refused("These numbers are no longer on the page.", "stale")
        // A name the reader left blank is for the person to give. Without both, the values could never be compared.
        val found = read.copy(finding = read.finding.copy(first = read.finding.first.copy(label = first?.trim()?.ifBlank { null } ?: read.finding.first.label), second = read.finding.second.copy(label = second?.trim()?.ifBlank { null } ?: read.finding.second.label)))
        if (!found.finding.named) throw Refused("Name both groups first.")
        val lead = folio.research.Lead(d, page, found, 0)
        val old = lead.passage
        val passage = old?.with(found.finding)?.let { if (it.claim.isBlank()) it.copy(claim = found.finding.topic) else it }
            ?: Excerpt(sourceId = d.id, hash = requireNotNull(d.pdfHash), page = page, label = (page + 1).toString(), rects = locate(store.blob(d.pdfHash!!), page, found.quote.replace('\n', ' ')),
                quote = found.quote, claim = found.finding.topic).with(found.finding, "")
        return step(listOf(d.copy(excerpts = if (old == null) d.excerpts + passage else d.excerpts.map { if (it.id == old.id) passage else it }) to d))
    }

    private fun acceptCorrection(p: JsonObject): JsonObject {
        val all = docs.values.toList()
        val c = folio.research.waiting(all, evidence(true)).firstOrNull { correctionId(it) == p.need("id") } ?: throw Refused("This correction is no longer waiting.", "stale")
        val chosen = p["sentences"]?.jsonArray.orEmpty().map { it.jsonObject.need("doc") to it.jsonObject.need("start").toInt() }.toSet()
        val at = locate(store.blob(requireNotNull(c.paper.pdfHash)), c.page, c.proposal.quote.replace('\n', ' '))
        return try { step(folio.research.accept(c, c.touches.filter { (it.doc.id to it.start) in chosen }, all, at)) }
        catch (stale: folio.research.Outdated) { throw Refused(stale.message ?: "Look at it again.", "stale") }
    }

    private fun changeWords(d: Doc, start: Int, phrase: String, to: String): JsonObject {
        if (start < 0 || !d.text.startsWith(phrase, start)) throw Refused("The draft changed. Look at it again.", "stale")
        return step(listOf(d.copy(text = d.text.replaceRange(start, start + phrase.length, to)) to d))
    }

    @Synchronized private fun pageReadings(): folio.research.PageReadings { readingsOpened = true; return readings }

    // ---- Handwriting read on this Mac, only when the person turned it on. Same index and rules as the tablet's.
    private val inkReader = lazy { HandwritingIndex(File(profile, "derived/ink.db")) }
    @Synchronized private fun inkIndex(): HandwritingIndex = inkReader.value
    /** Lines given out for reading, by key, with the strokes as they were. Lines read as nothing are not asked again until the next start. */
    private val inkAsked = HashMap<String, RecognizedLine>()
    private val inkBlank = HashSet<String>()

    /** Pictures of the next few unread lines of one note. A note is finished only when none of its lines is left. */
    private fun inkQueue(recognizer: String, limit: Int): JsonObject {
        val index = inkIndex()
        for (id in index.known()) if (docs[id]?.deleted != false) index.purge(id)
        for (d in docs.values.toList()) {
            if (d.deleted || d.strokes.isEmpty()) continue
            val head = store.headId(d.id) ?: continue
            if (index.indexedAt(d.id, recognizer) == head) continue
            val covered = d.reviewedInk(index.memberships(d.id))
            val valid = d.current(index.lines(d.id)).filter { it.recognizer == recognizer }.mapTo(HashSet()) { it.key }
            val next = ArrayList<Pair<RecognizedLine, List<Stroke>>>()
            for (page in d.strokes.mapTo(sortedSetOf()) { it.page }) {
                for (line in d.indexableLines(page, covered)) {
                    val r = RecognizedLine(d.id, head, page, line.map { it.id }, line.map { it.fingerprint() }, recognizer, "")
                    if (r.key !in valid && r.key !in inkBlank) next += r to line
                    if (next.size >= limit) break
                }
                if (next.size >= limit) break
            }
            if (next.isEmpty()) { index.update(d.id, head, recognizer, valid, emptyList()); continue }
            inkAsked.clear()
            return buildJsonObject { putJsonArray("lines") { next.forEach { (r, line) ->
                inkAsked[r.key] = r
                obj { put("key", r.key); put("image", png(handwritingImage(line))) }
            } } }
        }
        return buildJsonObject { putJsonArray("lines") { } }
    }

    private fun inkReadings(recognizer: String, read: Map<String, String>): JsonObject {
        val index = inkIndex()
        val lines = read.mapNotNull { (key, text) -> inkAsked.remove(key)?.takeIf { it.recognizer == recognizer }?.let {
            if (text.isBlank()) { inkBlank += key; null } else it.copy(text = text.trim()) } }
        for ((id, added) in lines.groupBy { it.doc }) {
            val d = docs[id]?.takeIf { !it.deleted } ?: continue
            val kept = d.current(index.lines(id)).filter { it.recognizer == recognizer }.mapTo(HashSet()) { it.key }
            // No revision is called finished here, so a Mac that stops half way goes on from the lines it has.
            index.update(id, "", recognizer, kept, d.current(added))
        }
        return buildJsonObject { put("count", index.readings()) }
    }

    private fun library() = buildJsonObject {
        putJsonArray("items") { docs.values.forEach { d -> obj { summary(d) } } }
        put("conflicts", store.conflicts().map { it.doc.id }.distinct().size)
        putJsonArray("protected") { docs.values.map { it.project }.distinct().filter(store::isProtected).forEach { add(it) } }
    }
    private fun view(d: Doc, token: String = remember(d)) = buildJsonObject {
        summary(d); put("token", token); put("text", d.text); put("protected", store.isProtected(d.project)); if (!d.localOnly && store.staysHere(d.id)) put("staysHere", true)
        d.pdfHash?.let { put("pdf", store.blob(it).absolutePath) }
        put("source", json.encodeToJsonElement(Source.serializer(), d.source))
        put("bookmarks", JsonArray(d.bookmarks.map(::JsonPrimitive)))
        putJsonArray("passages") { d.excerpts.forEach { e -> add(JsonObject(json.encodeToJsonElement(Excerpt.serializer(), e).jsonObject + ("resolved" to JsonPrimitive(d.resolves(e))))) } }
        putJsonArray("frames") { d.frames.forEach { add(json.encodeToJsonElement(Frame.serializer(), it)) } }
        putJsonArray("inkPages") { IntArray(d.pages).also { n -> d.strokes.forEach { n[it.page]++ } }.forEach { add(it) } }
        putJsonArray("transcripts") { d.strokes.filter { it.transcript.isNotBlank() }.forEach { s -> obj { put("stroke", s.id); put("page", s.page); put("text", s.transcript) } } }
    }
    private fun changed(id: String): JsonObject {
        val d = store.get(id) ?: throw Refused("This note is no longer in the library.", "missing")
        docs[id] = d; stamps[id] = store.lastModified(id)
        return view(d)
    }
    private fun JsonObjectBuilder.revision(r: Revision) {
        put("revision", r.id); put("stamp", r.timestamp); put("device", r.device); put("title", r.doc.title); put("snippet", r.doc.preview())
        put("words", r.doc.text.split(Regex("\\s+")).count { it.isNotBlank() })
    }

    // Writing -------------------------------------------------------------------------------

    /** [base] is the document the editor was looking at. The store keeps both versions when another device got there first. */
    private fun commit(next: Doc, base: Doc?): JsonObject {
        val written = if (base == null) store.save(next) else store.save(next, base)
        // "sent" lets an editor that kept typing continue from its own text.
        val mine = remember(next)
        val listed = store.get(next.id) ?: throw Refused("This note is no longer in the library.", "missing")
        docs[next.id] = listed; stamps[next.id] = store.lastModified(next.id)
        // The editor is answered with what it wrote, or the merge that contains it. When the store had to keep two
        // versions, the one the library lists may be the other one, and an editor must never be switched to that.
        val shown = written.doc
        val kept = shown != listed || store.conflicts().any { it.doc.id == next.id }
        return JsonObject(view(shown) + ("sent" to JsonPrimitive(mine)) + ("conflict" to JsonPrimitive(kept)))
    }
    /** Text or a link the person pasted or dropped, split as the tablet's share sheet splits it. Nothing is fetched. */
    private fun captured(p: JsonObject): Capture.Parts = try { Capture.parts(Capture.Incoming(p.text("text"), p.text("subject"))) }
        catch (e: Capture.Refused) { throw Refused(e.message ?: "Nothing to save.", "capture") }

    private fun create(p: JsonObject): JsonObject = commit(Doc(title = p.text("title") ?: "Untitled",
        kind = Kind.valueOf(p.text("kind") ?: "NOTE"), text = p.text("text").orEmpty(), project = p.text("project")?.ifBlank { null } ?: "Inbox",
        notebook = p.text("notebook").orEmpty(), tags = p.list("tags").orEmpty(), localOnly = p.flag("localOnly") ?: false), null)

    private fun Doc.patched(p: JsonObject): Doc = copy(
        title = p.text("title") ?: title, text = p.text("text") ?: text, project = p.text("project")?.trim()?.ifBlank { "Inbox" } ?: project,
        notebook = p.text("notebook") ?: notebook, tags = p.list("tags")?.map(String::trim)?.filter(String::isNotEmpty)?.distinct() ?: tags,
        pinned = p.flag("pinned") ?: pinned, deleted = p.flag("deleted") ?: deleted, localOnly = p.flag("localOnly") ?: localOnly,
        bookmarks = (p["bookmarks"] as? JsonArray)?.map { it.jsonPrimitive.int }?.distinct()?.sorted() ?: bookmarks,
        source = (p["source"] as? JsonObject)?.let { json.decodeFromJsonElement(Source.serializer(), it) } ?: source,
        frames = (p["frames"] as? JsonArray)?.map { json.decodeFromJsonElement(Frame.serializer(), it) } ?: frames)

    private fun edit(p: JsonObject): JsonObject {
        val base = synchronized(seen) { seen[p.need("token")] } ?: throw Refused("Reopen this note to continue. Your text is still in the editor.", "stale")
        if (base.id != p.need("id")) throw Refused("That edit belongs to another note.", "request")
        val patch = p["patch"]!!.jsonObject
        // A tag, pin or highlight added while the editor was open is not a competing version. When nothing this
        // edit touches has moved, it continues from the newest one. Otherwise the store keeps both.
        // An editor that is already on one of two kept versions stays on its own, so it is never moved to the other.
        val now = current(base.id)
        val ownBranch = now != base && store.conflicts().any { it.doc.id == base.id && it.doc == base }
        return if (now != base && !ownBranch && patch.keys.all { base.field(it) == now.field(it) }) commit(now.patched(patch), now)
            else commit(base.patched(patch), base)
    }
    private fun Doc.field(key: String): Any? = when (key) {
        "title" -> title; "text" -> text; "project" -> project; "notebook" -> notebook; "tags" -> tags; "pinned" -> pinned
        "deleted" -> deleted; "localOnly" -> localOnly; "bookmarks" -> bookmarks; "source" -> source; "frames" -> frames
        else -> throw Refused("Unknown field $key", "request")
    }
    private fun bulk(p: JsonObject): JsonObject {
        val patch = p["patch"]?.jsonObject ?: JsonObject(emptyMap())
        val add = p.list("addTags").orEmpty(); val drop = p.list("removeTags").orEmpty().toSet()
        p.list("ids").orEmpty().forEach { id ->
            val d = current(id)
            val next = d.patched(patch).let { it.copy(tags = (it.tags.filter { t -> t !in drop } + add).distinct()) }
            if (next != d) { store.save(next, d); changed(id) }
        }
        return library()
    }
    /** Every confirmed line of a note and what it comes to. [trying] is worked with and never written. */
    private fun sums(p: JsonObject): JsonObject {
        val d = current(p.need("id")); val w = folio.compute.Working(d); val ev = evidence(d.localOnly); val all = docs.values.toList()
        val trying = p["trying"]?.jsonObject.orEmpty().mapNotNull { (k, v) -> v.jsonPrimitive.content.trim().replace('\u2212', '-').toBigDecimalOrNull()?.takeIf { it.precision() < 40 && it.scale() in -30..30 }?.let { folio.compute.nameKey(k) to folio.compute.Exact.of(it) } }.toMap()
        val before = w.work(); val now = if (trying.isEmpty()) before else w.work(trying)
        fun words(r: folio.compute.Worked) = when (r) { is folio.compute.Worked.Known -> r.amount.said(); is folio.compute.Worked.Open -> "" }
        return buildJsonObject { putJsonArray("lines") { for (l in w.lines) obj {
            val a = before.getValue(l.id); val b = now.getValue(l.id); val from = folio.compute.origin(l, all, ev, d.localOnly); val given = l.formula?.given
            put("id", l.id); put("title", l.title); put("says", l.formula?.term?.plainly() ?: l.text); put("page", l.page); put("result", words(a)); put("tried", words(b)); put("moved", words(a) != words(b))
            (b as? folio.compute.Worked.Open)?.let { put("why", it.why) }; w.filled(l, now)?.let { put("filled", it) }
            given?.let { put("number", it.digits.replace(",", "").replace('\u2212', '-')); put("unit", it.unit) }
            putJsonArray("rests") { (a as? folio.compute.Worked.Known)?.rests.orEmpty().forEach { add(it) } }
            (from?.doubt ?: if (folio.compute.lost(l, all, d.localOnly)) "The passage this was taken from is no longer here." else if (l.state == folio.compute.LineState.CHANGED) "The writing changed after it was confirmed." else null)?.let { put("doubt", it) }
            from?.let { put("cite", folio.research.citeLabel(it.source)); put("label", it.excerpt.label); put("quote", it.excerpt.quote.trim()); put("source", it.source.id); put("sourcePage", it.excerpt.page) }
        } } }
    }

    /** How a sentence, or a calculated line, came to say what it says. */
    private fun past(p: JsonObject): JsonObject {
        // Read apart from saving: a long history never holds up a note that is being written.
        val (d, all) = onLibrary { current(p.need("id")).let { d -> d to docs.values.toList().withoutHeld().filter { d.localOnly || !it.localOnly } } }; val ev = folio.research.Evidence(all, forPrivate = d.localOnly); val h = store.history(d.id); val head = store.headId(d.id); val line = p.text("line")
        val s = (if (line != null) folio.research.story(h, head, line, all, ev) { store.history(it) } else folio.research.story(h, head, p.number("start") ?: 0, all, ev) { store.history(it) }) ?: throw Refused("There is no sentence here to follow back.", "missing")
        return buildJsonObject {
            put("words", s.words); put("cut", s.cut); putJsonArray("doubts") { s.doubts.forEach { add(it) } }
            putJsonArray("moments") { for (m in s.moments) obj {
                put("turn", m.turn.name.lowercase()); put("title", m.turn.title); put("at", m.at); put("was", m.was); put("now", m.now); put("arrived", m.arrived); m.version?.let { put("version", it) }
                putJsonArray("sources") { m.sources.forEach { b -> obj { put("place", b.place); put("quote", b.quote) } } }
            } }
        }
    }

    private fun history(id: String) = buildJsonObject { putJsonArray("versions") {
        store.history(id).take(150).forEach { r -> obj { revision(r); put("text", r.doc.text.take(20_000)); put("trashed", r.doc.deleted); put("strokes", r.doc.strokes.size) } }
    } }

    // Files -------------------------------------------------------------------------------

    private fun import(p: JsonObject, cancel: Cancel): JsonObject {
        val file = File(p.need("path")); val project = p.text("project")?.ifBlank { null } ?: "Inbox"
        return when (file.extension.lowercase()) {
            "folio" -> onLibrary {
                // A backup has its PDFs in the folder it lies in, so it is brought in from there.
                val place = FolderPlace(file.absoluteFile.parentFile); val back = if (file.name in Backups.copies(place)) Backups.bringBack(store, place, file.name) else null
                val n = back?.records ?: file.inputStream().buffered().use { store.importArchive(it) }
                reload(); buildJsonObject { put("records", n); if (back?.complete == false) put("told", back.summary) }
            }
            "pdf" -> {
                val hash = file.inputStream().buffered().use { store.putBlob(it) }
                cancel.check()
                val next = pdfDoc(store.blob(hash), hash, file.nameWithoutExtension)
                cancel.check()
                onLibrary {
                    val previous = docs.values.find { it.pdfHash == hash }
                    if (previous == null) commit(next.copy(project = project), null)
                    else buildJsonObject { put("existing", true); put("trashed", previous.deleted); put("id", previous.id) }
                }
            }
            "md", "markdown", "txt" -> {
                require(file.length() <= 16L * 1024 * 1024) { "Text files can be up to 16 MB." }
                onLibrary { commit(Doc(title = file.nameWithoutExtension, kind = Kind.DRAFT, text = file.readText(), project = project), null) }
            }
            // One note from an iPad or iPhone, merged from the revision it was made from.
            "json" -> onLibrary { val d = try { file.inputStream().use { folio.store.Handoff(store).read(it) } } catch (e: folio.correct.Said) { throw Refused(e.message!!) }; reload(); buildJsonObject { put("id", d.id) } }
            else -> throw Refused("Choose a PDF, Markdown, text, .folio or Folio note file.")
        }
    }
    private fun export(p: JsonObject): JsonObject {
        val target = File(p.need("path")).absoluteFile; val kind = p.need("kind")
        val (d, all) = onLibrary { p.text("id")?.let(::current) to docs.values.toList() }
        val temp = File.createTempFile(".folio-", ".part", target.parentFile); var left: String? = null
        try {
            temp.outputStream().buffered().use { out ->
                when (kind) {
                    "archive" -> left = store.leftOut(store.exportArchive(out), "Exported")
                    "note" -> out.write(try { folio.store.Handoff(store).write(d!!.id) } catch (e: folio.correct.Said) { throw Refused(e.message!!) })
                    "markdown" -> out.write(d!!.text.toByteArray())
                    "draft" -> draftBundle(d!!, all, store::blob, out)
                    "annotated" -> annotated(d!!, store.blob(d.pdfHash ?: throw Refused("This note has no PDF.")), out)
                    "pages" -> {
                        if (d!!.excerpts.any { !d.resolves(it) }) throw Refused("Reattach or review unresolved highlights before exporting pages.")
                        flattened(d, d.pdfHash?.let(store::blob), out)
                    }
                    "bibtex" -> out.write(d!!.bibtex().toByteArray())
                    "csl" -> out.write(JsonArray(listOf(d!!.csl())).toString().toByteArray())
                    else -> throw Refused("Unknown export", "request")
                }
            }
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { temp.delete() }
        return buildJsonObject { put("bytes", target.length()); left?.let { put("left", it) } }
    }

    // Ink -------------------------------------------------------------------------------

    private fun floats(count: Int, fill: (java.nio.FloatBuffer) -> Unit): String {
        val bytes = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
        fill(bytes.asFloatBuffer())
        return Base64.getEncoder().encodeToString(bytes.array())
    }
    /** Vector geometry in page units. A contour fills non-zero, otherwise the samples are a round centre line. */
    private fun JsonArrayBuilder.stroke(s: Stroke) = obj {
        put("id", s.id); put("tool", s.tool.name); put("color", s.color); put("width", s.width * s.scale)
        s.link?.let { put("link", it) }; if (s.transcript.isNotBlank()) put("transcript", s.transcript)
        val loops = s.outlines.filter { it.size >= 3 }
        if (loops.isNotEmpty()) {
            putJsonArray("loops") { loops.forEach { add(it.size) } }
            put("points", floats(loops.sumOf { it.size } * 2) { b -> loops.forEach { l -> l.forEach { b.put(it.x * s.scale + s.dx); b.put(it.y * s.scale + s.dy) } } })
        } else put("points", floats(s.samples.size * 2) { b -> s.samples.forEach { b.put(it.x * s.scale + s.dx); b.put(it.y * s.scale + s.dy) } })
    }
    private fun ink(d: Doc, page: Int, frame: Int?): JsonObject = buildJsonObject {
        val marks = d.strokes.filter { it.page == page }.sortedWith(compareBy<Stroke> { it.order }.thenBy { it.id })
        val world = if (d.kind == Kind.CANVAS) loadPage(d, page, null, frame?.let(d.frames::getOrNull)).world else null
        put("x", world?.x ?: 0f); put("y", world?.y ?: 0f); put("width", world?.width ?: PAGE_WIDTH); put("height", world?.height ?: d.depth(page))
        putJsonArray("strokes") { marks.forEach { stroke(it) } }
    }
    private fun figure(id: String): JsonObject {
        val d = docs.values.singleOrNull { d -> !d.deleted && d.strokes.any { it.id == id } } ?: throw Refused("This drawing is no longer in the library.", "missing")
        val page = d.strokes.first { it.id == id }.page
        val marks = d.strokes.filter { it.page == page }
        val box = paths(marks).map { it.shape.bounds2D }.reduce { a, b -> a.createUnion(b) }
        return buildJsonObject {
            put("id", d.id); put("title", d.title); put("page", page)
            put("x", box.x - 16); put("y", box.y - 16); put("width", box.width + 32); put("height", box.height + 32)
            putJsonArray("strokes") { marks.sortedWith(compareBy<Stroke> { it.order }.thenBy { it.id }).forEach { stroke(it) } }
        }
    }
    private fun png(image: BufferedImage) = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray().let { Base64.getEncoder().encodeToString(it) }
    private fun lines(p: JsonObject): JsonObject {
        val d = current(p.need("id")); val ids = p.list("strokes").orEmpty().toSet()
        val marks = d.strokes.filter { it.id in ids && it.tool != Tool.HIGHLIGHTER }
        if (marks.isEmpty()) throw Refused("Select some handwriting first.")
        return buildJsonObject {
            putJsonArray("images") { HandwritingLines.split(marks).ifEmpty { listOf(marks) }.forEach { add(png(handwritingImage(it))) } }
            put("whole", png(handwritingImage(marks)))
            putJsonArray("suggestions") { PersonalInk.suggest(d, marks).forEach { add(it) } }
            put("text", marks.map { it.transcript }.filter(String::isNotBlank).joinToString(" "))
        }
    }
    private fun transcripts(p: JsonObject): JsonObject {
        val d = current(p.need("id"))
        val ids = p.list("strokes").orEmpty().toSet()
        val next = d.transcribed(d.strokes.filter { it.id in ids }, p.need("text"))
        // Which strokes the transcript covers is remembered here, so a search can show all of them.
        next.strokes.firstOrNull { it.id in ids && it.transcript.isNotBlank() }?.let { runCatching { inkIndex().remember(d.id, it.id, it.transcript, ids) } }
        return commit(next, d)
    }

    // Sources -------------------------------------------------------------------------------

    private fun passage(id: String) = docs.values.firstNotNullOfOrNull { d -> d.excerpts.firstOrNull { it.id == id }?.let { d to it } }
        ?: throw Refused("This passage is no longer in the library.", "missing")
    /** Text from a source kept on this Mac must not enter a note that syncs. */
    private fun guard(source: Doc, into: String?) {
        if (source.localOnly && into != null && !current(into).localOnly)
            throw Refused("\u201c${source.title}\u201d stays on this Mac. Quote it in a note that is also kept on this Mac.", "private")
    }
    private fun rect(o: JsonObject) = json.decodeFromJsonElement(Rect.serializer(), o)

    private fun anchored(p: JsonObject): JsonObject {
        val d = onLibrary { current(p.need("id")) }
        val a = anchor(store.blob(d.pdfHash ?: throw Refused("This note has no PDF.")), p.number("page") ?: 0, p["rects"]!!.jsonArray.map { rect(it.jsonObject) })
        return buildJsonObject { put("quote", a.quote); put("context", a.context); put("rects", JsonArray(a.rects.map { json.encodeToJsonElement(Rect.serializer(), it) })) }
    }
    /** Adds, changes, reattaches or removes one passage of a PDF. */
    private fun excerpt(p: JsonObject): JsonObject {
        val d = current(p.need("id")); val id = p.text("excerpt"); val old = d.excerpts.firstOrNull { it.id == id }
        // Named with every change, so that undo can put this passage back as it was, with its own id, and leave the rest of the note alone.
        val was = store.headId(d.id)?.let { mapOf("was" to JsonPrimitive(it)) }.orEmpty()
        p.text("asIn")?.let { r ->
            val then = store.history(d.id).firstOrNull { it.id == r }?.doc ?: throw Refused("That version is no longer available. Nothing was changed.")
            val given = then.excerpts.firstOrNull { it.id == id }
            if (given != null && given.hash != d.pdfHash) throw Refused("The paper was replaced since. Nothing was changed.")
            val list = when { given == null -> d.excerpts.filter { it.id != id }; old != null -> d.excerpts.map { if (it.id == id) given else it }
                else -> d.excerpts.toMutableList().apply { add(then.excerpts.indexOf(given).coerceAtMost(size), given) } }
            return JsonObject(commit(d.copy(excerpts = list), d) + was)
        }
        if (p.flag("remove") == true) return JsonObject(commit(d.copy(excerpts = d.excerpts.filter { it.id != id }), d) + was)
        val base = old ?: Excerpt(sourceId = d.id, hash = d.pdfHash ?: throw Refused("This note has no PDF."), page = p.number("page") ?: 0,
            label = p.text("label") ?: "${(p.number("page") ?: 0) + 1}", rects = emptyList())
        val placed = if (p["rects"] == null) base else base.copy(sourceId = d.id, hash = d.pdfHash!!, page = p.number("page") ?: base.page,
            label = p.text("label") ?: base.label, rects = p["rects"]!!.jsonArray.map { rect(it.jsonObject) },
            quote = p.text("quote") ?: base.quote, context = p.text("context") ?: base.context)
        val next = placed.copy(comment = p.text("comment") ?: placed.comment, role = p.text("role") ?: placed.role,
            claim = p.text("claim") ?: placed.claim, style = p.text("style") ?: placed.style)
        val list = if (old == null) d.excerpts + next else d.excerpts.map { if (it.id == old.id) next else it }
        return JsonObject(commit(d.copy(excerpts = list), d) + was + ("excerpt" to JsonPrimitive(next.id)))
    }
    private fun locateAll(p: JsonObject, cancel: Cancel): JsonObject {
        val d = onLibrary { current(p.need("id")) }; val q = folded(p.need("q")).lowercase()
        val file = store.blob(d.pdfHash ?: throw Refused("This note has no PDF."))
        return buildJsonObject { putJsonArray("matches") {
            var found = 0
            if (q.isNotBlank()) for ((page, text) in d.pageText.withIndex()) {
                cancel.check()
                if (found >= 200 || q !in folded(text).lowercase()) continue
                val rects = locate(file, page, p.need("q"))
                if (rects.isNotEmpty()) { found++; obj { put("page", page); put("rects", JsonArray(rects.map { json.encodeToJsonElement(Rect.serializer(), it) })) } }
            }
        } }
    }
    private fun destination(uri: String): JsonObject {
        val d = docs.values.toList().target(uri) ?: throw Refused("This link no longer resolves. The linked item may be in Trash.", "missing")
        val id = uri.substringAfterLast('/')
        return buildJsonObject {
            put("id", d.id); put("title", d.title); put("kind", d.kind.name)
            d.excerpts.firstOrNull { it.id == id }?.let { put("page", it.page); put("excerpt", it.id) }
            d.strokes.firstOrNull { it.id == id }?.let { put("page", it.page); put("stroke", it.id) }
        }
    }
    private fun links(d: Doc): JsonObject {
        val all = docs.values.toList()
        val mine = setOf(d.id) + d.excerpts.map { it.id } + d.strokes.filter { it.link != null || it.transcript.isNotBlank() }.map { it.id }
        return buildJsonObject {
            putJsonArray("out") { reference.findAll(d.text).distinctBy { it.groupValues[2] }.forEach { m -> obj {
                val to = all.target(m.groupValues[2])
                put("label", m.groupValues[1]); put("uri", m.groupValues[2]); put("type", m.groupValues[3]); put("resolved", to != null)
                to?.let { put("id", it.id); put("title", it.title); it.excerpts.firstOrNull { e -> e.id == m.groupValues[4] }?.let { e -> put("page", e.page); put("pageLabel", e.label); if (!store.held().passage(e.id) && !store.held().holds(it.id)) put("quote", e.quote); put("role", e.role) } }
            } } }
            putJsonArray("back") { all.filter { !it.deleted && it.id != d.id && "folio://" in it.text }.forEach { other ->
                val hits = reference.findAll(other.text).filter { m -> m.groupValues[4] in mine || (m.groupValues[3] == "stroke" && d.strokes.any { it.id == m.groupValues[4] }) }.toList()
                if (hits.isNotEmpty()) obj { put("id", other.id); put("title", other.title); put("count", hits.size); put("label", hits.first().groupValues[1]) }
            } }
            putJsonArray("answers") { d.strokes.mapNotNull { it.link }.distinct().forEach { uri -> all.target(uri)?.let { to -> obj { put("id", to.id); put("title", to.title); put("uri", uri) } } } }
        }
    }
    private fun formula(source: String, size: Int, display: Boolean): Triple<String, Double, Double>? {
        val scale = 3
        val icon = mathIcon(source, size * scale, display, 720 * scale) ?: return null
        val image = BufferedImage(icon.iconWidth.coerceIn(1, 8000), icon.iconHeight.coerceIn(1, 4000), BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            icon.paintIcon(object : java.awt.Component() { }.apply { foreground = java.awt.Color.BLACK }, g, 0, 0)
        } finally { g.dispose() }
        return Triple(png(image), image.width / scale.toDouble(), image.height / scale.toDouble())
    }

    // Assistant -------------------------------------------------------------------------------

    /** Sends exactly the selection, the question and the passages the person ticked. Nothing else leaves this process. */
    /** Sends back the page to open, then waits for the browser. The key goes to the Mac app, which keeps it in the keychain; it is not stored here. */
    private fun plan(p: JsonObject) = json.decodeFromString(folio.assistant.PlanAccount.serializer(), p.need("account"))
    private fun planSignIn(p: JsonObject, cancel: Cancel, part: (JsonObject) -> Unit): JsonObject {
        folio.assistant.Outside.check()
        return folio.assistant.PlanSignIn(p.need("host"), p.text("account")?.let { plan(p) }).use { s ->
            val watch = kotlin.concurrent.thread(isDaemon = true, name = "plan-sign-in-cancel") {
                try { while (true) { cancel.check(); Thread.sleep(200) } } catch (_: InterruptedException) {} catch (_: java.util.concurrent.CancellationException) { s.close() }
            }
            try {
                part(buildJsonObject { put("text", s.page) })
                val a = try { s.await() } catch (e: folio.assistant.PlanSignIn.Declined) { cancel.check(); throw AssistantError(e.message.orEmpty()) }
                buildJsonObject { put("account", json.encodeToString(folio.assistant.PlanAccount.serializer(), a)); put("access", a.access); put("email", a.email) }
            } finally { watch.interrupt() }
        }
    }

    private fun routerSignIn(cancel: Cancel, part: (JsonObject) -> Unit): JsonObject = RouterSignIn().use { s ->
        val watch = kotlin.concurrent.thread(isDaemon = true, name = "sign-in-cancel") {
            try { while (true) { cancel.check(); Thread.sleep(200) } } catch (_: InterruptedException) {} catch (_: java.util.concurrent.CancellationException) { s.close() }
        }
        try {
            part(buildJsonObject { put("text", s.page) })
            val key = try { s.await() } catch (e: RouterSignIn.Declined) { cancel.check(); throw AssistantError(e.message.orEmpty()) }
                catch (e: RouterSignIn.Refused) { throw AssistantError(e.message.orEmpty()) }
            buildJsonObject { put("key", key) }
        } finally { watch.interrupt() }
    }

    private fun ask(p: JsonObject, cancel: Cancel, part: (JsonObject) -> Unit): JsonObject {
        val chosen = p.list("evidence").orEmpty()
        val (d, sources) = onLibrary { current(p.need("id")) to chosen.map(::passage) }
        // "from" names every note the selection or picture was taken from. It can be another note than the one
        // being written in, such as a paper open beside it, and its privacy counts just the same.
        val private = onLibrary { p.list("from").orEmpty().map(::current).any { it.localOnly || store.isProtected(it.project) } }
        val request = Request(selection = p.text("selection").orEmpty(), question = p.need("question"), provider = Provider.valueOf(p.need("provider")),
            model = p.text("model").orEmpty(), png = p.text("png"), evidence = sources.associate { (_, e) -> e.id to e.quote },
            maxTokens = p.number("maxTokens") ?: 512, localOnly = private || d.localOnly || sources.any { it.first.localOnly }, hardCostCap = p.flag("hardCap") ?: false, neverSpend = p.flag("neverSpend") ?: true)
        request.validate()
        // Permission can end while an answer is on its way: the switch, or a note that was made private. Then it stops here.
        val outside = request.provider.cloud;
        fun permitted() = folio.assistant.Outside.allowed && onLibrary { val from = p.list("from").orEmpty() + d.id + sources.map { it.first.id }; from.all { id -> docs[id]?.let { !it.localOnly && !it.deleted && !store.isProtected(it.project) } == true } }
        fun ended() = Refused("Stopped: this may no longer be sent to an AI service.", "stopped")
        val watch = folio.assistant.Watch(cancel) { !outside || permitted() }
        val answer = try { Assistant.run(request, p.text("key").orEmpty(), cancel, arrived = { watch.passes() }) { if (watch.passes()) part(buildJsonObject { put("text", it) }) } } catch (e: Exception) { if (watch.ended) throw ended() else throw e }
        if (watch.ended || outside && !permitted()) throw ended()
        if (request.provider != Provider.MOCK) usage(request, answer.usage)
        return buildJsonObject {
            put("text", answer.text); put("citations", JsonArray(answer.citations.map(::JsonPrimitive)))
            answer.usage.input?.let { put("input", it) }; answer.usage.output?.let { put("output", it) }
            put("editable", editable(request.selection) && request.png == null && request.evidence.isEmpty())
        }
    }
    @Synchronized private fun usage(r: Request, u: Usage) = File(profile, "usage.tsv")
        .appendText("${System.currentTimeMillis()}\t${r.provider.name}\t${r.model}\t${u.input ?: "?"}\t${u.output ?: "?"}\n")
    /** Saves a finished answer as its own note, optionally linked to the ink it explains. */
    private fun answer(p: JsonObject): JsonObject {
        val d = current(p.need("id"))
        // A saved answer is as private as the most private thing it was made from.
        val used = p.list("evidence").orEmpty().map(::passage)
        val private = d.localOnly || used.any { it.first.localOnly } || p.list("from").orEmpty().map(::current).any { it.localOnly || store.isProtected(it.project) }
        val request = Request(selection = p.text("selection").orEmpty(), question = p.need("question"), provider = Provider.valueOf(p.need("provider")),
            model = p.text("model").orEmpty(), evidence = used.associate { (_, e) -> e.id to e.quote }, localOnly = private)
        val note = Answer(p.need("text"), Usage(), p.list("citations").orEmpty()).asNote(d, request).let { if (private) it.copy(localOnly = true) else it }
        val saved = commit(note, null)
        p.list("strokes")?.takeIf { it.isNotEmpty() }?.let { ids -> commit(d.linkAnswer(ids.toSet(), note), d) }
        return saved
    }

    private fun linkStatus(): JsonObject = buildJsonObject {
        put("status", link.status); put("paired", link.paired); put("listening", link.listening)
        link.invitation?.let { put("invitation", it); put("fingerprint", Endpoint.parse(it).pin) }
        putJsonArray("addresses") { link.addresses().forEach { add(it) } }
        val paused = link.paused
        val devices = link.devices()
        val s = hostStatus(store, link.peers(), link.watchers, paused)
        val other = devices.singleOrNull()?.name?.takeIf { it != "Tablet" } ?: if (devices.size > 1) "your devices" else "your tablet"
        put("state", s.link.name); put("label", s.label(other, ::clock)); if (s.problem.isNotEmpty()) put("problem", s.problem)
        // One row per paired device: its own name, receipt and backlog. Nothing secret.
        putJsonArray("devices") {
            for (d in devices) add(buildJsonObject {
                val state = store.peerState(d.peer)
                put("id", d.id); put("name", d.name); put("since", d.since)
                put("pending", state?.pending ?: 0); put("confirmed", state?.confirmed ?: 0)
            })
        }
        put("pending", s.pending); put("confirmed", s.confirmed); put("received", s.received); put("conflicts", s.conflicts)
        put("watching", s.listening); put("paused", paused); put("port", link.boundPort)
        store.upgradeBackup?.let { put("upgradeBackup", it) }
    }
    private fun clock(at: Long): String = java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
        .withLocale(Locale.getDefault()).format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))

    /** The current status, also sent as a "sync" event when it differs from the last one sent. */
    private fun publishSync(): JsonObject {
        val now = linkStatus()
        val send = synchronized(syncLock) { (now != lastSync).also { lastSync = now } }
        if (send) runCatching { wire.send(buildJsonObject { put("event", "sync"); put("status", now) }) }
        return now
    }

    private fun backupList(): JsonObject = buildJsonObject {
        val all = Backups.list(backupFolder)
        put("folder", backupFolder.path)
        put("last", all.firstOrNull()?.lastModified() ?: 0L)
        put("due", Backups.due(backupFolder))
        Backups.verified(backupFolder)?.let { put("verified", it) }
        choice()?.takeIf { it.on }?.let { c -> put("place", buildJsonObject { put("folder", c.folder.path); put("last", c.last); put("error", c.error) }) }
        putJsonArray("items") { all.forEach { f -> obj { put("name", f.name); put("time", f.lastModified()); put("size", f.length()) } } }
        // Documents whose PDF file is missing: backups and sync leave them out until it is imported again.
        putJsonArray("missing") { store.missingFiles().forEach { add(store.called(it)) } }
        putJsonArray("damaged") { Backups.left(backupFolder).damaged.values.forEach { add(it) } }
        put("trouble", backupTrouble)
    }
    /** The folder the person chose for a second set of copies. Kept in this profile only, outside the library itself. */
    private data class Choice(val parent: String, val name: String, val on: Boolean, val last: Long = 0, val error: String = "") {
        val folder get() = File(parent, name)
    }
    private val choiceFile get() = File(profile, "backup-place.json")
    private fun choice(): Choice? = choiceFile.takeIf { it.isFile }?.let { f -> runCatching {
        val p = Json.parseToJsonElement(f.readText()).jsonObject
        Choice(p.need("parent"), p.need("name"), p.flag("on") == true, (p["last"] as? JsonPrimitive)?.longOrNull ?: 0, p.text("error").orEmpty())
    }.getOrNull() }
    private fun saveChoice(c: Choice) {
        val partial = File(profile, "backup-place.json.partial")
        partial.writeText(buildJsonObject { put("parent", c.parent); put("name", c.name); put("on", c.on); put("last", c.last); put("error", c.error) }.toString())
        check(partial.renameTo(choiceFile)) { "Could not remember the folder" }
    }
    /** A folder of its own, so two libraries sent to one drive never rotate each other's copies. */
    private fun newPlaceName() = "Folio Backups " + uid().take(6)

    private fun placeParent(into: File): File {
        val target = into.absoluteFile.canonicalFile
        if (!target.isDirectory) throw Refused("That folder is not there.", "missing")
        if (target.startsWith(profile.absoluteFile.canonicalFile) || target.startsWith(backupFolder.absoluteFile.canonicalFile))
            throw Refused("Choose a folder outside this library and its backups.")
        return target
    }

    /** Runs on the backup thread. A folder that cannot be reached is reported, never created again somewhere else. */
    private fun copyToPlace() {
        val c = choice()?.takeIf { it.on } ?: return
        val next = try {
            if (!File(c.parent).isDirectory) throw java.io.IOException("The folder is not there. Connect the drive or choose another folder")
            Backups.mirror(backupFolder, FolderPlace(c.folder))
            c.copy(last = System.currentTimeMillis(), error = "")
        } catch (e: Exception) { c.copy(error = e.message ?: e.javaClass.simpleName) }
        runCatching { saveChoice(next) }
    }

    private fun placePlan(into: File): JsonObject {
        val parent = placeParent(into)
        val plan = backups.submit(Callable {
            if (Backups.list(backupFolder).isEmpty()) Backups.write(store, backupFolder)
            Backups.plan(backupFolder, FolderPlace(File(parent, choice()?.takeIf { it.parent == parent.path }?.name ?: "Folio Backups")))!!
        }).get()
        return buildJsonObject {
            put("bytes", plan.bytes); put("files", plan.files); put("keeps", plan.keeps)
            putJsonArray("removes") { plan.removes.forEach { add(it) } }
            onLibrary { put("documents", docs.size); put("private", docs.values.count { it.localOnly || store.isProtected(it.project) }) }
            put("free", parent.usableSpace)
        }
    }

    /** Opens a backup as a new library in an empty folder the person chose. The open library is never written to. */
    private fun restoreBackup(name: String, into: File): JsonObject {
        val backup = Backups.list(backupFolder).firstOrNull { it.name == name } ?: throw Refused("That backup is no longer there.", "missing")
        // Through any links, so a folder that only looks as if it were elsewhere is seen for what it is.
        val target = into.absoluteFile.canonicalFile
        val live = profile.absoluteFile.canonicalFile
        if (target.startsWith(live) || live.startsWith(target)) throw Refused("Choose a new, empty folder outside this library.")
        if (target.startsWith(backupFolder.absoluteFile.canonicalFile)) throw Refused("Choose a folder outside the backups folder.")
        if (target.exists() && (!target.isDirectory || !target.list().isNullOrEmpty())) throw Refused("Choose a new, empty folder. Nothing was restored.")
        if (target.parentFile?.isDirectory != true) throw Refused("That folder cannot be created.")
        val r = Backups.restoreWhatIsWhole(backup, target)
        return buildJsonObject { put("records", r.records); put("folder", target.path); putJsonArray("left") { r.left.values.forEach { add(it.ifBlank { "Untitled" }) } }; putJsonArray("damaged") { r.damaged.values.forEach { add(it) } } }
    }

    override fun close() {
        running.values.forEach { it.cancel.stop() }
        jobs.shutdownNow()
        link.close()
        // A backup that has started is finished, so it never holds the library open after it closed.
        backups.shutdown()
        backups.awaitTermination(60, TimeUnit.SECONDS)
        if (readingsOpened) readings.close()
        if (inkReader.isInitialized()) inkReader.value.close()
        store.close()
    }
}

/** One line for a list row: the first sentence of writing, or what the pages hold. */
internal fun Doc.preview(): String {
    gist()?.let { return it.replace('\n', ' ').take(180) }
    val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("```") && it != title && !it.startsWith("$$") }
        ?.replace(reference) { it.groupValues[1] }?.replace(Regex("^(>|[-*+]|\\d+\\.)\\s+(\\[[ xX]]\\s+)?"), "")?.replace(Regex("[*_`$]"), "")
    if (!line.isNullOrBlank()) return line.take(180)
    strokes.firstOrNull { it.transcript.isNotBlank() }?.let { return it.transcript.take(180) }
    if (pdfHash != null) return listOf(source.author, source.date).filter(String::isNotBlank).joinToString(" · ").ifBlank { "$pages page" + if (pages == 1) "" else "s" }
    // Nothing to show is reported as nothing, so the app can tell an untouched note from one with a line of writing.
    return if (strokes.isNotEmpty()) "Handwriting" else ""
}
