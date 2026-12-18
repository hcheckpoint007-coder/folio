package studio.folio.desktop

import folio.*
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
    private val docs = LinkedHashMap<String, Doc>()
    private val stamps = HashMap<String, Long>()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "Folio library") }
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
    /** Automatic and requested backups, one at a time and never on the library's own queue. */
    private val backups = Executors.newSingleThreadScheduledExecutor { Thread(it, "Folio backup").apply { isDaemon = true } }
    /** Dated copies live beside the library folder, never inside it, so losing that folder does not lose them. */
    internal val backupFolder: File = profile.absoluteFile.let { File(it.parentFile, it.name + " Backups") }

    init {
        reload()
        // Changes waiting for the tablet move without any other event, so their count is looked at now and then.
        // Only a status that differs from the last one sent becomes an event.
        link.every(2) { if (link.paired) publishSync() }
        backups.scheduleWithFixedDelay({ runCatching { if (Backups.due(backupFolder)) Backups.write(store, backupFolder) }
            .onFailure { System.err.println("Folio helper: automatic backup failed (${it.javaClass.simpleName}).") } },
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
                    "import" -> "That file could not be read. The original was not changed."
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
        val work = writer.submit(Callable(task)); var interrupted = false
        try {
            while (true) try { return work.get() } catch (_: InterruptedException) { interrupted = true }
        } catch (e: ExecutionException) { throw e.cause ?: e }
        finally { if (interrupted) Thread.currentThread().interrupt() }
    }

    // These run beside the library queue so a long one never delays a save.
    private val independent = setOf("ask", "models", "import", "anchor", "locate", "recognizable", "math", "export", "pdfinfo",
        "backup", "backups", "restoreBackup")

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
        "edit" -> edit(p)
        "bulk" -> bulk(p)
        "duplicate" -> {
            val d = current(p.need("id")); val next = uid()
            commit(d.copy(id = next, title = d.title + " copy", pinned = false,
                strokes = d.strokes.map { it.copy(id = uid()) },
                excerpts = d.excerpts.map { it.copy(id = uid(), sourceId = next) }), null)
        }
        "snapshot" -> current(p.need("id")).let { store.save(it, it); changed(it.id) }
        "search" -> buildJsonObject { putJsonArray("hits") { store.search(p.need("q")).forEach { hit -> obj {
            put("id", hit.doc.id); put("title", hit.doc.title); put("snippet", hit.snippet)
            hit.page?.let { put("page", it) }; put("kind", hit.doc.kind.name); put("project", hit.doc.project)
        } } } }
        "history" -> history(p.need("id"))
        "restore" -> {
            val id = p.need("id"); val now = current(id)
            val old = store.history(id).firstOrNull { it.id == p.need("revision") }?.doc ?: throw Refused("That version is no longer available.")
            commit(old.copy(deleted = false), now)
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
        "ink" -> ink(current(p.need("id")), p.number("page") ?: 0, p.number("frame"))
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
        "math" -> buildJsonObject { formula(p.need("source"), p.number("size") ?: 17, p.flag("display") ?: false)?.let { (data, w, h) ->
            put("png", data); put("width", w); put("height", h) } }
        "choices" -> buildJsonObject { putJsonArray("items") {
            sourceChoices(current(p.need("id")), docs.values.toList(), p.text("q").orEmpty()).take(24).forEach { c -> obj {
                put("excerpt", c.passage.id); put("title", c.source.title); put("label", c.passage.label); put("quote", c.passage.quote); put("score", c.score)
            } }
        } }
        "models" -> buildJsonObject { putJsonArray("models") { Assistant.installed().forEach { add(it) } } }
        "ask" -> ask(p, cancel, part)
        "answer" -> answer(p)
        "usage" -> buildJsonObject { putJsonArray("rows") { File(profile, "usage.tsv").takeIf { it.isFile }?.readLines().orEmpty().takeLast(100).reversed().forEach { add(it) } } }
        "usageClear" -> { File(profile, "usage.tsv").delete(); buildJsonObject { } }
        "sync" -> linkStatus()
        "invite" -> { link.invite(p.need("address")); publishSync() }
        "revoke" -> { link.revoke(); publishSync() }
        "pause" -> { link.pause(); publishSync() }
        "resume" -> { link.resume(); publishSync() }
        "nudge" -> { link.nudge(); publishSync() }
        "backups" -> backupList()
        "backup" -> {
            try { backups.submit(Callable { Backups.write(store, backupFolder) }).get() } catch (e: ExecutionException) { throw e.cause ?: e }
            backupList()
        }
        "restoreBackup" -> restoreBackup(p.need("name"), File(p.need("into")))
        else -> throw Refused("Unknown request $op", "request")
    }

    // Views -------------------------------------------------------------------------------

    private fun JsonObjectBuilder.summary(d: Doc) {
        put("id", d.id); put("title", d.title); put("kind", d.kind.name); put("project", d.project); put("notebook", d.notebook)
        put("tags", JsonArray(d.tags.map(::JsonPrimitive))); put("pinned", d.pinned); put("deleted", d.deleted); put("localOnly", d.localOnly)
        put("stamp", stamps[d.id] ?: 0L); put("pages", d.pages); put("strokes", d.strokes.size); put("excerpts", d.excerpts.size)
        put("snippet", d.preview()); put("author", d.source.author); put("year", d.source.date)
    }
    private fun library() = buildJsonObject {
        putJsonArray("items") { docs.values.forEach { d -> obj { summary(d) } } }
        put("conflicts", store.conflicts().map { it.doc.id }.distinct().size)
        putJsonArray("protected") { docs.values.map { it.project }.distinct().filter(store::isProtected).forEach { add(it) } }
    }
    private fun view(d: Doc, token: String = remember(d)) = buildJsonObject {
        summary(d); put("token", token); put("text", d.text); put("protected", store.isProtected(d.project))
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
    private fun history(id: String) = buildJsonObject { putJsonArray("versions") {
        store.history(id).take(150).forEach { r -> obj { revision(r); put("text", r.doc.text.take(20_000)); put("trashed", r.doc.deleted); put("strokes", r.doc.strokes.size) } }
    } }

    // Files -------------------------------------------------------------------------------

    private fun import(p: JsonObject, cancel: Cancel): JsonObject {
        val file = File(p.need("path")); val project = p.text("project")?.ifBlank { null } ?: "Inbox"
        return when (file.extension.lowercase()) {
            "folio" -> onLibrary { val n = file.inputStream().buffered().use { store.importArchive(it) }; reload(); buildJsonObject { put("records", n) } }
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
            else -> throw Refused("Choose a PDF, Markdown, text or .folio file.")
        }
    }
    private fun export(p: JsonObject): JsonObject {
        val target = File(p.need("path")).absoluteFile; val kind = p.need("kind")
        val (d, all) = onLibrary { p.text("id")?.let(::current) to docs.values.toList() }
        val temp = File.createTempFile(".folio-", ".part", target.parentFile)
        try {
            temp.outputStream().buffered().use { out ->
                when (kind) {
                    "archive" -> store.exportArchive(out)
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
        return buildJsonObject { put("bytes", target.length()) }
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
        put("x", world?.x ?: 0f); put("y", world?.y ?: 0f); put("width", world?.width ?: PAGE_WIDTH); put("height", world?.height ?: 1024f)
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
        return commit(d.transcribed(d.strokes.filter { it.id in ids }, p.need("text")), d)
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
        if (p.flag("remove") == true) return commit(d.copy(excerpts = d.excerpts.filter { it.id != id }), d)
        val base = old ?: Excerpt(sourceId = d.id, hash = d.pdfHash ?: throw Refused("This note has no PDF."), page = p.number("page") ?: 0,
            label = p.text("label") ?: "${(p.number("page") ?: 0) + 1}", rects = emptyList())
        val placed = if (p["rects"] == null) base else base.copy(sourceId = d.id, hash = d.pdfHash!!, page = p.number("page") ?: base.page,
            label = p.text("label") ?: base.label, rects = p["rects"]!!.jsonArray.map { rect(it.jsonObject) },
            quote = p.text("quote") ?: base.quote, context = p.text("context") ?: base.context)
        val next = placed.copy(comment = p.text("comment") ?: placed.comment, role = p.text("role") ?: placed.role,
            claim = p.text("claim") ?: placed.claim, style = p.text("style") ?: placed.style)
        val list = if (old == null) d.excerpts + next else d.excerpts.map { if (it.id == old.id) next else it }
        return JsonObject(commit(d.copy(excerpts = list), d) + ("excerpt" to JsonPrimitive(next.id)))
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
                to?.let { put("id", it.id); put("title", it.title); it.excerpts.firstOrNull { e -> e.id == m.groupValues[4] }?.let { e -> put("page", e.page); put("pageLabel", e.label); put("quote", e.quote); put("role", e.role) } }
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
    private fun ask(p: JsonObject, cancel: Cancel, part: (JsonObject) -> Unit): JsonObject {
        val chosen = p.list("evidence").orEmpty()
        val (d, sources) = onLibrary { current(p.need("id")) to chosen.map(::passage) }
        // "from" names every note the selection or picture was taken from. It can be another note than the one
        // being written in, such as a paper open beside it, and its privacy counts just the same.
        val private = onLibrary { p.list("from").orEmpty().map(::current).any { it.localOnly || store.isProtected(it.project) } }
        val request = Request(selection = p.text("selection").orEmpty(), question = p.need("question"), provider = Provider.valueOf(p.need("provider")),
            model = p.text("model").orEmpty(), png = p.text("png"), evidence = sources.associate { (_, e) -> e.id to e.quote },
            maxTokens = p.number("maxTokens") ?: 512, localOnly = private || d.localOnly || sources.any { it.first.localOnly }, hardCostCap = p.flag("hardCap") ?: false)
        request.validate()
        val answer = Assistant.run(request, p.text("key").orEmpty(), cancel) { part(buildJsonObject { put("text", it) }) }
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
        val s = hostStatus(store, link.paired, link.watchers, paused)
        put("state", s.link.name); put("label", s.label("your tablet", ::clock))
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
        putJsonArray("items") { all.forEach { f -> obj { put("name", f.name); put("time", f.lastModified()); put("size", f.length()) } } }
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
        val records = Backups.restore(backup, target)
        return buildJsonObject { put("records", records); put("folder", target.path) }
    }

    override fun close() {
        running.values.forEach { it.cancel.stop() }
        jobs.shutdownNow()
        link.close()
        // A backup that has started is finished, so it never holds the library open after it closed.
        backups.shutdown()
        backups.awaitTermination(60, TimeUnit.SECONDS)
        store.close()
    }
}

/** One line for a list row: the first sentence of writing, or what the pages hold. */
internal fun Doc.preview(): String {
    val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("```") && it != title && !it.startsWith("$$") }
        ?.replace(reference) { it.groupValues[1] }?.replace(Regex("^(>|[-*+]|\\d+\\.)\\s+(\\[[ xX]]\\s+)?"), "")?.replace(Regex("[*_`$]"), "")
    if (!line.isNullOrBlank()) return line.take(180)
    strokes.firstOrNull { it.transcript.isNotBlank() }?.let { return it.transcript.take(180) }
    if (pdfHash != null) return listOf(source.author, source.date).filter(String::isNotBlank).joinToString(" · ").ifBlank { "$pages page" + if (pages == 1) "" else "s" }
    // Nothing to show is reported as nothing, so the app can tell an untouched note from one with a line of writing.
    return if (strokes.isNotEmpty()) "Handwriting" else ""
}
