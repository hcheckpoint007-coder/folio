package folio

import androidx.sqlite.SQLiteConnection
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections

/** Keep a page of small search results from evicting the active pen document.
 * A tiny delta can inherit a very large document, so a payload size check
 * alone is insufficient to classify it as small.
 */
private class RevisionCache {
    private class Recent(private val limit: Int) : LinkedHashMap<String, Revision>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Revision>?) = size > limit
    }

    private val small = Recent(128)
    private val large = Recent(4)
    /** The present state of every document the last listing read, for as long as there is memory to spare. Nothing here is needed, and nothing but a listing may rely on it: an entry can go at any moment. */
    private var listed = emptyMap<String, java.lang.ref.SoftReference<Revision>>()
    /** What recent searches found, on the same terms. A search meets many handwritten notes at once, far more than [large] may hold. */
    private val hits = object : LinkedHashMap<String, java.lang.ref.SoftReference<Revision>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, java.lang.ref.SoftReference<Revision>>?) = size > 256
    }
    fun clear() { small.clear(); large.clear(); listed = emptyMap(); hits.clear() }
    /** Decodes a found document only when neither a search nor a listing has it from before. Revisions never change, so none can be stale. */
    fun found(id: String, read: (String) -> Revision?): Revision? {
        val known = this[id] ?: hits[id]?.get() ?: listed[id]?.get() ?: read(id) ?: return null
        hits[id] = java.lang.ref.SoftReference(known); return known
    }
    fun listed(id: String) = listed[id]?.get() ?: this[id]
    /** Reads only what has changed since the last listing. One that can no longer be read is passed over. What is no longer current is let go, so it does not grow while someone writes. */
    fun listing(heads: List<String>, read: (String) -> Revision?): List<Revision> {
        val all = heads.mapNotNull { listed[it]?.get() ?: read(it) }
        listed = all.associate { it.id to java.lang.ref.SoftReference(it) }; return all
    }
    operator fun get(id: String) = large[id] ?: small[id]
    operator fun contains(id: String) = id in large || id in small
    fun retain(revision: Revision, bytes: Int) {
        val doc = revision.doc
        val entries = if (bytes <= 4096 && doc.strokes.isEmpty() && doc.pageText.isEmpty() &&
            doc.text.length <= 2048) small else large
        entries[revision.id] = revision
    }
}

/** What a copy of the library does not hold: documents whose PDF is gone or damaged, and those of which a stored change is damaged, by id. */
class LeftOut(val papers: Set<String> = emptySet(), val damaged: Set<String> = emptySet()) { val none get() = papers.isEmpty() && damaged.isEmpty() }

/** One owner per profile. Call from a worker. Streams remain owned by the caller. */
private class Tally(val epoch: Long, val row: Long, val count: Int, val sum: ByteArray, val blobs: Set<String>)

/** What a library would sync, in a few bytes, plus the PDFs it holds whole and in part. */
internal class Brief(val count: Int, val sum: ByteArray, val present: List<String>, val partial: List<String>, val missing: Boolean) {
    /** Equal on two devices exactly when they hold the same changes. */
    fun level(): ByteArray = java.nio.ByteBuffer.allocate(36).putInt(count).put(sum).array()
    fun digest(): ByteArray = java.security.MessageDigest.getInstance("SHA-256").run {
        update(level())
        for (hash in present) { update(hash.toByteArray()); update(0) }
        update(1)
        for (part in partial) { update(part.toByteArray()); update(0) }
        digest()
    }
}

class Store internal constructor(val root: File, forceFallback: Boolean) : Closeable {
    constructor(root: File) : this(root, false)

    private val db: SQLiteConnection = database(root)
    private val privacy = ProjectPrivacy(db)
    @Volatile internal var privacyEpoch = 0L
        private set
    private val cache = RevisionCache()
    private var syncManifest: Manifest? = null
    private var tally: Tally? = null
    private val transfers = Any()
    val device: String
    /** The file under backups that holds the database as the previous release left it, if this start upgraded it. */
    val upgradeBackup: String?
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val pageNames = object : LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 512
    }

    init {
        try {
            upgradeBackup = db.keepBeforeUpgrade(root, 3)
            db.migrate(forceFallback, ::project)
            privacy.reload()
            cache.clear()
            device = db.strings("SELECT value FROM settings WHERE name='device'").single()
            cleanInterruptedTransfers()
        } catch (e: Throwable) {
            db.close()
            throw e
        }
    }

    /** Called after each change made on this device, never for one received from another. Keep it quick. */
    fun onLocalChange(listener: () -> Unit): Closeable {
        listeners.add(listener)
        return Closeable { listeners.remove(listener) }
    }
    private val relays = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()
    /**
     * Called after changes arrived from one paired device, with that device's name here. They are now owed to
     * every other paired device, so whatever syncs with those has something to do. Keep it quick.
     */
    fun onRelayed(listener: (String) -> Unit): Closeable {
        relays.add(listener)
        return Closeable { relays.remove(listener) }
    }
    private fun <T> T.announced(): T = also { for (l in listeners) runCatching { l() } }

    private fun <T> commit(block: () -> T): T {
        syncManifest = null
        try {
            return db.write(block)
        } catch (failure: Throwable) {
            syncManifest = null
            tally = null
            cache.clear()
            try { privacy.reload() } catch (reload: Throwable) { failure.addSuppressed(reload) }
            throw failure
        }
    }

    @Synchronized
    override fun close() {
        syncManifest = null
        cache.clear()
        db.close()
    }

    /** Every document that can be read. One that is damaged is left out here and named by [unreadable]: it never takes the others with it. */
    @Synchronized
    fun list(includeDeleted: Boolean = false): List<Doc> {
        val condition = if (includeDeleted) "" else "WHERE deleted=0"
        return db.strings("SELECT head FROM library $condition ORDER BY pinned DESC,stamp DESC,doc")
            .let { heads -> cache.listing(heads, ::whole) }.map { it.doc }
    }
    /** Documents that can no longer be read here, because something they were made from is damaged, by id. Reads every document [list] has not. */
    @Synchronized
    fun unreadable(): List<String> = db.rows("SELECT DISTINCT heads.doc,coalesce(library.head,'') FROM heads LEFT JOIN library ON library.doc=heads.doc ORDER BY heads.doc") { getText(0) to getText(1) }
        .filter { (id, head) -> if (head.isEmpty()) heads(id).none { whole(it) != null } else cache.listed(head) == null && whole(head) == null }.map { it.first }
    /** As [get], or null when the document is damaged here. For work that goes through many of them. */
    @Synchronized
    fun getWhole(id: String): Doc? = headId(id)?.let(::whole)?.doc

    @Synchronized
    fun get(id: String): Doc? = db.strings("SELECT head FROM library WHERE doc=?", id)
        .singleOrNull()?.let { read(it).doc }

    /**
     * Documents whose PDF is no longer in the library folder, by id. Their notes stay here; exports,
     * backups and sync hold them back (and keep them owed) until the file is put back or imported again.
     */
    @Synchronized fun missingFiles(): List<String> =
        db.rows("SELECT DISTINCT doc, pdf FROM journal WHERE pdf IS NOT NULL") { getText(0) to getText(1) }
            .filter { faulty(it.second) }.map { it.first }.distinct().sorted()
    /** PDFs that were read through: the state of the file then, and whether it was what its name says. */
    private val looked = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
    private fun File.state() = lastModified() * 31 + length()
    /** True when the library has this PDF as it was imported. Reads the file, but not again while it stays as it is. */
    internal fun holds(hash: String): Boolean {
        val file = blob(hash); if (!file.isFile) return false
        val state = file.state(); looked[hash]?.let { if (it.first == state) return it.second }
        return (runCatching { file.contentsHash() }.getOrNull() == hash).also { looked[hash] = state to it }
    }
    /** Read the file again the next time: it turned out to be something else than it was. */
    internal fun doubt(hash: String) { looked.remove(hash) }
    /** As [holds], and reads the file now. One found damaged is no longer listed to a paired device, so the next exchange brings it whole. */
    internal fun sound(hash: String): Boolean { doubt(hash); return holds(hash) }
    /** A PDF that is gone, or was found damaged. Never reads the file, so it can be asked often. */
    private fun faulty(hash: String): Boolean { val file = blob(hash); return !file.isFile || looked[hash]?.let { !it.second && it.first == file.state() } == true }
    /** The time a new revision records. Tests set a device's clock wrong on purpose; nothing else changes it. */
    internal var clock: () -> Long = System::currentTimeMillis
    /** When each document was first saved on any device, from its oldest revision. */
    @Synchronized fun addedAt(ids: Collection<String>): Map<String, Long> =
        ids.associateWith { id -> db.rows("SELECT min(stamp) FROM journal WHERE doc=?", id) { getLong(0) }.singleOrNull() ?: 0L }
            .filterValues { it > 0 }
    /** True when SQLite finds the library database whole. */
    @Synchronized fun intact(): Boolean = db.strings("PRAGMA integrity_check") == listOf("ok")
    /** Every revision of a document that needs one of `hashes`: one made from such a revision cannot be taken without it either. */
    @Synchronized internal fun revisionsUsing(hashes: Set<String>): Set<String> =
        hashes.flatMapTo(HashSet()) { db.strings("SELECT id FROM journal WHERE doc IN (SELECT doc FROM journal WHERE pdf=?)", it) }
    /** These revisions and every one made from them, directly or not. */
    @Synchronized internal fun madeFrom(ids: Set<String>): Set<String> {
        val all = HashSet<String>(); val next = ArrayDeque(ids)
        while (next.isNotEmpty()) { val id = next.removeLast(); if (all.add(id)) next.addAll(db.strings("SELECT child FROM edges WHERE parent=?", id)) }
        return all
    }
    /**
     * Documents whose past is damaged but which can still be read as they stand: each as one whole change that follows the last
     * ones in front of the damage. A copy then holds what a person sees now, also when the way there is lost.
     */
    @Synchronized internal fun standing(held: Set<String>, lost: Set<String>): List<Pair<String, ByteArray>> {
        val docs = held.mapNotNullTo(sortedSetOf<String>()) { db.strings("SELECT doc FROM journal WHERE id=?", it).singleOrNull() }
        return docs.flatMap { heads(it) }.filter { it in held }.mapNotNull { head -> runCatching {
            val now = read(head)
            if (now.doc.pdfHash in lost) null else {
                val front = LinkedHashSet<String>(); val seen = HashSet<String>(); val next = ArrayDeque(listOf(head))
                while (next.isNotEmpty()) { val at = next.removeLast(); if (seen.add(at)) if (at in held) next.addAll(db.strings("SELECT parent FROM edges WHERE child=?", at)) else front.add(at) }
                Change.create(Revision("", now.doc, front.take(1024), now.device, now.timestamp), Edit.SNAPSHOT, null).encode().let { it.checksum() to it }
            }
        }.getOrNull() }
    }
    @Synchronized
    fun headId(id: String): String? = db.strings("SELECT head FROM library WHERE doc=?", id).singleOrNull()

    /** Every current head of a document. More than one means copies are waiting for a person to choose. */
    @Synchronized
    fun headIds(id: String): List<String> = heads(id)

    @Synchronized
    fun lastModified(id: String): Long = db.rows("SELECT stamp FROM library WHERE doc=?", id) { getLong(0) }.singleOrNull() ?: 0L

    @Synchronized
    fun gallery(options: GalleryFilter = GalleryFilter()): GalleryResult = db.gallery(options)

    /** Never act on a stale result after a sync, restore or change of head. */
    @Synchronized
    fun galleryHit(entry: GalleryEntry): Hit? {
        val head = db.strings("SELECT head FROM library WHERE doc=?", entry.id).singleOrNull() ?: return null
        if (head != entry.head) return null
        return (cache.found(head, ::whole) ?: return null).doc.hit(entry.terms).let { if (entry.terms.isEmpty()) it else held().mask(it) }
    }

    @Synchronized
    fun firstActive(): Doc? = db.strings("""SELECT head FROM library
        WHERE deleted=0 ORDER BY pinned DESC,stamp DESC,doc""").firstNotNullOfOrNull(::whole)?.doc

    /**
     * What predictions hold back now. Worked out again after every save, also after every few strokes, so only the predictions
     * themselves are opened for it and never the rest of the library.
     */
    @Synchronized
    fun held(): folio.research.Held = holding ?: folio.research.Held(db.strings("SELECT head FROM library WHERE deleted=0 AND instr(tags,?)>0", "\n${folio.research.PREDICTED}\n").mapNotNull { whole(it)?.doc }).also { holding = it }

    /** The notes that hold something Folio made from a number elsewhere. Opened one by one, never the whole library. */
    @Synchronized fun linked(): List<Doc> = db.strings("SELECT head FROM library WHERE deleted=0 AND instr(tags,?)>0", "\n${folio.correct.Links.TAG}").mapNotNull { whole(it)?.doc }

    /** The best [most] hits; ask for no more than will be shown. A result that a prediction holds back says so and shows none of its words. */
    @Synchronized
    fun search(query: String, most: Int = 100): List<Hit> { val hits = db.find(query, most) { id -> cache.found(id, ::whole)?.doc }; if (hits.isEmpty()) return hits; val held = held(); return if (held.none) hits else hits.map(held::mask) }

    /** One-way, profile-wide protection. Already shared copies remain on their devices. */
    @Synchronized
    fun protectProject(project: String) = commit { protect(setOf(project)) }

    @Synchronized
    fun isProtected(project: String): Boolean = privacy.includes(project)

    private fun protect(projects: Set<String>) {
        if (projects.all(privacy::includes)) return
        // Stop a concurrent transfer before scanning what can be a large history.
        privacyEpoch++
        if (privacy.protect(projects)) cache.clear()
    }

    private fun Revision.restricted(): Revision {
        val visible = privacy.enforce(doc)
        return if (visible === doc) this else copy(doc = visible)
    }

    @Synchronized
    fun rebuildIndex() = commit {
        // A damaged note has nothing to be listed from any more but its row here, so it keeps that.
        val (lost, sound) = db.strings("SELECT DISTINCT doc FROM heads").partition { id -> heads(id).none { whole(it) != null } }
        val known = lost.associateWith { id -> runCatching { db.strings("SELECT words.body FROM library JOIN words ON words.rowid=library.rowid WHERE library.doc=?", id).singleOrNull() }.getOrNull() }
        db.runSql("DELETE FROM words")
        for (id in db.strings("SELECT doc FROM library").toSet() - lost.toSet()) db.runSql("DELETE FROM library WHERE doc=?", id)
        for ((id, body) in known) if (body != null) db.runSql("INSERT INTO words(rowid,body) SELECT rowid,? FROM library WHERE doc=?", body, id)
        sound.forEach(::project)
    }

    @Synchronized
    fun history(id: String): List<Revision> {
        val all = db.strings("SELECT id FROM journal WHERE doc=? ORDER BY rowid DESC", id)
        val ids = if (id in torn) lostOf(id).let { lost -> all.filter { it !in lost } } else all
        return object : AbstractList<Revision>() {
            // Reuse ancestors reconstructed on the way to the current page. This
            // avoids replaying the same delta chain for every previous version.
            private val window = mutableMapOf<String, Revision>()
            private var cost = 0
            private fun retain(revision: Revision, encoded: Int) {
                val size = encoded + revision.doc.strokes.size * 8
                if (window.size >= MAX_DEPTH + 1 || cost + size > 4 * 1024 * 1024) {
                    window.clear()
                    cost = 0
                }
                if (size <= 4 * 1024 * 1024) {
                    window[revision.id] = revision
                    cost += size
                }
            }
            override val size = ids.size
            override fun get(index: Int) = synchronized(this@Store) {
                val id = ids[index]
                window[id]?.restricted() ?: try { read(id, retain = ::retain) } catch (e: IllegalArgumentException) { torn(id); throw e }
            }
        }
    }

    @Synchronized
    fun conflicts(): List<Revision> = db.strings("""SELECT id FROM heads WHERE doc IN
        (SELECT doc FROM heads GROUP BY doc HAVING count(*)>1) ORDER BY doc,id""").map { it to whole(it) }.let { all ->
        // A choice needs both versions: a document of which one is damaged is no choice to put to anyone.
        val torn = all.filter { it.second == null }.mapNotNullTo(HashSet()) { (id, _) -> db.strings("SELECT doc FROM journal WHERE id=?", id).singleOrNull() }
        all.mapNotNull { it.second }.filter { it.doc.id !in torn }
    }

    private fun heads(id: String) = db.strings("SELECT id FROM heads WHERE doc=? ORDER BY id", id)

    @Volatile private var holding: folio.research.Held? = null
    private fun project(id: String, base: Revision? = null) {
        holding = null
        val current = heads(id).mapNotNull(::whole)
        if (current.isEmpty()) return
        // Keep an edit visible when the other branch deleted it. Ties are hash ordered.
        db.index(current.firstOrNull { !it.doc.deleted } ?: current.first(), base)
    }

    /** Documents of which some change was found damaged since the library was opened. Their versions are then listed without it. */
    private val torn: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Synchronized internal fun torn(revision: String) { db.strings("SELECT doc FROM journal WHERE id=?", revision).singleOrNull()?.let(torn::add) }
    /** The changes of a document that can no longer be read: the damaged ones, and each written as a difference to one of those. */
    private fun lostOf(doc: String): Set<String> {
        val lost = HashSet<String>()
        for ((id, depth) in db.rows("SELECT id,depth FROM journal WHERE doc=? ORDER BY rowid", doc) { getText(0) to getInt(1) })
            if (payload(id).checksum() != id || depth > 0 && db.strings("SELECT parent FROM edges WHERE child=?", id).any { it in lost }) lost.add(id)
        return lost
    }
    /** [read], or null when this revision or one it was made from is damaged. A failure of the storage itself is still thrown. */
    private fun whole(id: String): Revision? = try { read(id) } catch (_: IllegalArgumentException) { torn(id); null } catch (_: IllegalStateException) { torn(id); null } catch (_: NoSuchElementException) { null }

    private fun read(id: String, retain: ((Revision, Int) -> Unit)? = null): Revision {
        cache[id]?.let { return it }
        // Look up only IDs while walking back to the checkpoint. Replay forward
        // so a long draft never needs every intermediate JSON buffer at once.
        val chain = ArrayDeque<String>()
        var current = id
        while (current !in cache) {
            check(chain.size <= MAX_DEPTH) { "Broken checkpoint chain" }
            chain.addFirst(current)
            val parent = db.strings("""SELECT parent FROM journal JOIN edges ON child=id
                WHERE id=? AND depth>0""", current).singleOrNull() ?: break
            current = parent
        }
        var latest = cache[current]
        for (next in chain) {
            val bytes = payload(next)
            val change = Change.decode(bytes, next)
            if (change.removed != null) check(change.parents.single() == latest?.id) { "Broken checkpoint link" }
            val revision = change.expand(next, latest?.doc).restricted()
            // Replaying many ancestors of one page must not evict the other
            // pages from a search result. History owns a separate replay window.
            if (next == id) cache.retain(revision, bytes.size)
            retain?.invoke(revision, bytes.size)
            latest = revision
        }
        return checkNotNull(latest)
    }

    fun save(doc: Doc): Revision = synchronized(this) { commit {
        val parent = db.strings("SELECT head FROM library WHERE doc=?", doc.id).singleOrNull()?.let(::read)
        saveAgainst(doc, parent)
    } }.announced()

    /** Save against what the editor actually read, even if another peer has since arrived. */
    fun save(doc: Doc, base: Doc): Revision = synchronized(this) { saveFrom(doc, base) }.announced()
    /** Several documents that change for one reason: all are written, each from what it was based on, or none is. */
    fun save(changes: List<Pair<Doc, Doc>>): List<Revision> = synchronized(this) {
        commit {
            for ((_, base) in changes) check(get(base.id) == base) { "“${base.title}” changed since this was proposed." }
            changes.map { (doc, base) -> saveOn(doc, base) }
        }
    }.announced()
    /** The same, with documents that are new. They appear together with the changes they belong to, or not at all. */
    fun save(changes: List<Pair<Doc, Doc>>, fresh: List<Doc>): List<Revision> = synchronized(this) {
        commit {
            for ((_, base) in changes) check(get(base.id) == base) { "“${base.title}” changed since this was proposed." }
            for (d in fresh) check(get(d.id) == null) { "“${d.title}” is already there." }
            changes.map { (doc, base) -> saveOn(doc, base) } + fresh.map { saveAgainst(it, null) }
        }
    }.announced()
    private fun saveFrom(doc: Doc, base: Doc): Revision = commit { saveOn(doc, base) }
    private fun saveOn(doc: Doc, base: Doc): Revision {
        require(doc.id == base.id)
        val visibleBase = privacy.enforce(base)
        val parent = heads(doc.id).firstNotNullOfOrNull { whole(it)?.takeIf { r -> r.doc == visibleBase } }
            ?: history(doc.id).let { all -> all.indices.asSequence().mapNotNull { runCatching { all[it] }.getOrNull() }.firstOrNull { it.doc == visibleBase } }
        return saveAgainst(doc, parent)
    }

    // A notebook that names its pages keeps naming them, even when an editor built the new version
    // from parts and left the names out.
    private fun named(doc: Doc, parent: Revision?): Doc {
        val ids = parent?.doc?.pageIds.orEmpty()
        if (doc.pageIds.isNotEmpty() || ids.isEmpty() || doc.pdfHash != null) return doc
        return doc.copy(pageIds = if (doc.pages <= ids.size) ids.take(doc.pages) else ids + List(doc.pages - ids.size) { uid() })
    }

    /** The names of this document's sheets in order. They stay with a sheet when it moves. */
    @Synchronized
    fun pageIds(doc: Doc): List<String> {
        if (doc.pageIds.isNotEmpty()) return doc.pageIds
        val visible = privacy.enforce(doc)
        val revision = heads(doc.id).firstNotNullOfOrNull { whole(it)?.takeIf { r -> r.doc == visible } }
            ?: runCatching { history(doc.id).firstOrNull { it.doc == visible } }.getOrNull()
        return revision?.let { pageIds(it.id) }?.takeIf { it.size == doc.pages } ?: List(doc.pages) { uid() }
    }

    /** The names of a stored revision's sheets, so an earlier version is compared sheet by sheet. */
    @Synchronized
    fun pageIds(revision: Revision): List<String> = pageIds(revision.id)

    /** Insert, duplicate, move or delete a page so that ink, bookmarks and page text stay with their sheet. */
    fun changePages(doc: Doc, operation: PageEdit, from: Int, target: Int = from): Doc =
        doc.changePages(operation, from, target, pageIds(doc))

    // A revision from before page names takes its parent's names while the page count is unchanged.
    // Otherwise the names start at that revision: nothing says which sheet was added or removed.
    @Synchronized
    internal fun pageIds(revision: String): List<String> {
        val waiting = ArrayList<kotlin.Pair<String, Int>>()
        var current = revision
        var result: List<String>
        while (true) {
            val known = pageNames[current]
            if (known != null) { result = known; break }
            val read = runCatching { wire.decodeFromString(Change.serializer(), payload(current).decodeToString()) }; val change = read.getOrNull()
            if (change == null) {
                // Behind a readable change stands a damaged one. The names then start at the readable one.
                val last = waiting.removeLastOrNull() ?: throw read.exceptionOrNull()!!
                current = last.first; result = legacyPageIds(last.first, last.second); break
            }
            if (change.data.pageIds.isNotEmpty()) { result = change.data.pageIds; break }
            if (change.parents.size == 1) {
                waiting.add(current to change.data.pages)
                current = change.parents.single()
                continue
            }
            result = change.parents.mapNotNull { runCatching { pageIds(it) }.getOrNull() }.filter { it.size == change.data.pages }.distinct().singleOrNull()
                ?: legacyPageIds(current, change.data.pages)
            break
        }
        pageNames[current] = result
        for ((id, pages) in waiting.asReversed()) if (result.size != pages) result = legacyPageIds(id, pages)
        pageNames[revision] = result
        return result
    }

    private fun saveAgainst(source: Doc, parent: Revision?): Revision {
        val doc = named(source, parent)
        val edit = when {
            parent == null -> Edit.CREATE
            doc == parent.doc -> Edit.SNAPSHOT
            parent.doc.deleted != doc.deleted -> if (doc.deleted) Edit.TRASH else Edit.RESTORE
            else -> Edit.WRITE
        }
        val saved = record(doc, listOfNotNull(parent?.id), edit, device, clock())
        val result = reconcile(doc.id) ?: saved
        project(doc.id, parent)
        return result
    }

    fun resolve(doc: Doc, expected: Set<String>? = null): Revision = synchronized(this) { commit {
        val ids = heads(doc.id)
        require(ids.isNotEmpty() && (expected == null || expected == ids.toSet())) {
            "The versions changed. Review them again."
        }
        record(doc, ids, Edit.RESOLVE, device, clock()).also { project(doc.id) }
    } }.announced()

    private fun record(doc: Doc, parents: List<String>, edit: Edit, author: String, stamp: Long): Revision {
        require(parents.size <= 1024)
        doc.validate()
        val base = if (parents.size == 1 && depth(parents.single()) < MAX_DEPTH) read(parents.single()).doc else null
        val bytes = Change.create(Revision("", privacy.enforce(doc), parents, author, stamp), edit, base).encode()
        val id = bytes.checksum()
        if (exists(id)) return read(id)
        return append(id, bytes, Change.decode(bytes, id)).also {
            // The same transaction that writes a change lists it for every paired device.
            if (!it.doc.localOnly) db.runSql("INSERT OR IGNORE INTO delivery SELECT peer,? FROM peers", id)
        }
    }

    private fun depth(id: String) = db.rows("SELECT depth FROM journal WHERE id=?", id) { getInt(0) }.single()

    private fun append(id: String, bytes: ByteArray, change: Change, staged: Set<String> = emptySet()): Revision {
        val key = change.data.id
        val parents = change.parents
        parents.forEach {
            require(db.strings("SELECT doc FROM journal WHERE id=?", it).singleOrNull() == key) {
                "Revision parent missing or from another document"
            }
        }
        val delta = change.removed != null
        val depth = if (delta) depth(parents.single()) + 1 else 0
        require(depth <= MAX_DEPTH)
        val newlyPrivate = privacy.includes(change.data.project) && privacy.includeDocument(key)
        if (newlyPrivate) cache.clear()
        val saved = change.expand(id, if (delta) read(parents.single()).doc else null).restricted()
        val doc = saved.doc
        if (newlyPrivate || doc.localOnly && db.strings(
                "SELECT id FROM journal WHERE doc=? AND private=1 LIMIT 1", key
            ).isEmpty()) privacyEpoch++
        doc.validate()
        require(doc.pdfHash == null || doc.pdfHash in staged || blob(doc.pdfHash).isFile) { "Missing PDF attachment" }
        db.runSql("INSERT INTO journal VALUES(?,?,?,?,?,?,?,?)",
            id, key, change.stamp, doc.localOnly, doc.pdfHash, depth, bytes, doc.pageIds.isNotEmpty())
        for (parent in parents) {
            db.runSql("INSERT INTO edges VALUES(?,?)", id, parent)
            db.runSql("DELETE FROM heads WHERE id=?", parent)
        }
        db.runSql("INSERT INTO heads VALUES(?,?)", key, id)
        cache.retain(saved, bytes.size)
        return saved
    }

    private fun reconcile(key: String): Revision? {
        val ids = heads(key)
        if (ids.size != 2) return null
        val a = whole(ids.first()) ?: return null
        val b = whole(ids.last()) ?: return null
        val merged = if (a.doc == b.doc) a.doc else {
            // Only a unique nearest common ancestor is safe for an automatic 3-way merge.
            val ancestors = db.rows("""SELECT e.child,e.parent FROM edges e
                JOIN journal j ON j.id=e.child WHERE j.doc=?""", key) {
                getText(0) to getText(1)
            }.groupBy({ it.first }, { it.second })
            fun reachable(start: String): Set<String> {
                val seen = mutableSetOf<String>()
                val queue = ArrayDeque(listOf(start))
                while (queue.isNotEmpty()) {
                    val next = queue.removeLast()
                    if (seen.add(next)) queue.addAll(ancestors[next].orEmpty())
                }
                return seen
            }
            val common = reachable(a.id).intersect(reachable(b.id))
            val older = common.flatMapTo(hashSetOf()) { ancestors[it].orEmpty() }
            val base = (common - older).singleOrNull() ?: return null
            val named = a.doc.pageIds.isNotEmpty() || b.doc.pageIds.isNotEmpty()
            mergeDocs((whole(base) ?: return null).doc, a.doc, b.doc, if (named) listOf(base, a.id, b.id).map(::pageIds) else null) ?: return null
        }
        return record(merged, ids, Edit.MERGE, "merge", maxOf(a.timestamp, b.timestamp))
    }

    fun blob(hash: String): File {
        require(digestPattern.matches(hash)) { "Invalid attachment hash" }
        return File(File(root, "blobs"), hash)
    }

    fun putBlob(input: InputStream): String = writeBlob(input)

    @Synchronized
    fun sample(): Doc = commit {
        val entries = sampleDocuments(::putBlob)
        for (doc in entries) {
            if (get(doc.id) == null) {
                record(doc, emptyList(), Edit.CREATE, "sample", 1_767_225_600_000L)
                project(doc.id)
            }
        }
        get(entries.first().id)!!
    }

    /** Adds the synthetic demo study (see Demo) beside whatever is there. Returns its draft. */
    fun demo(): Doc = commit {
        for (doc in Demo.documents(::putBlob)) {
            if (get(doc.id) == null) {
                record(doc, emptyList(), Edit.CREATE, "sample", 1_797_552_000_000L)
                project(doc.id)
            }
        }
        get("demo-attention")!!
    }

    /** Adds the fictional memory study (see Study) beside whatever is there. Returns its notes. */
    fun study(): Doc = commit {
        for (doc in Study.documents(::putBlob)) if (get(doc.id) == null) {
            record(doc, emptyList(), Edit.CREATE, "sample", 1_797_638_400_000L)
            project(doc.id)
        }
        get("study-notes")!!
    }

    /** Adds the fictional school record beside whatever is there. Returns its notes. */
    fun school(): Doc = addSample(School.documents(::putBlob), School.NOTES)
    /** Adds the case about a reason nobody recorded. Returns its draft. */
    fun report(): Doc = addSample(Report.documents(::putBlob), "report-draft")
    /** Handwriting that works itself out, with a value from a paper. */
    fun season(): Doc = addSample(Season.documents(::putBlob), "season-notes")
    private fun addSample(docs: List<Doc>, open: String): Doc = commit {
        for (doc in docs) if (get(doc.id) == null) { record(doc, emptyList(), Edit.CREATE, "sample", 1_797_638_400_000L); project(doc.id) }
        get(open)!!
    }
    /** Adds the matched results to the school record, as if the office had just sent them. Null until the record is there. */
    fun schoolMatched(): Doc? = synchronized(this) {
        if (get(School.TOTALS) == null) return null
        get(School.MATCHED) ?: save(School.matched(::putBlob)).doc
    }

    /** Adds the corrected edition of the sample's first paper, as if it had just arrived. Null until the study is there. */
    fun studyCorrection(): Doc? = synchronized(this) {
        if (get("study-paper-a") == null) return null
        get(Study.FIXED) ?: save(Study.corrected(::putBlob)).doc
    }

    /** Returns what was left out. The caller says so: a copy without it is not the whole library. */
    fun exportArchive(output: OutputStream, known: Set<String> = emptySet(), sync: Boolean = false): LeftOut {
        var left = LeftOut()
        writeArchive(output, known, sync) { lost, damaged -> left = synchronized(this) { LeftOut(
            lost.flatMapTo(sortedSetOf()) { db.strings("SELECT DISTINCT doc FROM journal WHERE pdf=?", it) },
            damaged.mapNotNullTo(sortedSetOf()) { db.strings("SELECT doc FROM journal WHERE id=?", it).singleOrNull() }) } }
        return left
    }
    /** What a copy made just now does not hold, in words, or null when it holds everything. */
    fun leftOut(left: LeftOut, copy: String = "Backed up"): String? {
        fun names(ids: Collection<String>) = ids.take(3).joinToString(", ") { "\u201c${called(it)}\u201d" } + if (ids.size > 3) " and ${ids.size - 3} more" else ""
        return listOfNotNull(
            if (left.papers.isEmpty()) null else "$copy, except ${names(left.papers)}: the PDF file is missing or damaged. Import the PDF again to include it.",
            if (left.damaged.isEmpty()) null else "$copy, except what is damaged in ${names(left.damaged)}. The last backup made before that is kept."
        ).joinToString(" ").ifEmpty { null }
    }
    /** What to call a document in a message, also one that can no longer be read: then as it was called when it last could, or by the first words the search still knows of it. */
    @Synchronized
    fun called(id: String): String = (getWhole(id) ?: db.strings("SELECT id FROM journal WHERE doc=? ORDER BY rowid DESC", id).firstNotNullOfOrNull(::whole)?.doc).let { d -> if (d != null) d.title.ifBlank { null } else
        db.rows("SELECT substr(words.body,1,4000),library.project,library.tags FROM library JOIN words ON words.rowid=library.rowid WHERE library.doc=?", id) { Triple(getText(0), getText(1), getText(2).lines()) }.singleOrNull()
            ?.let { (body, project, tags) -> body.words(project, tags) }?.replace(Regex("\\s+"), " ")?.trim()?.let { if (it.length > 40) it.take(40).substringBeforeLast(' ') + "\u2026" else it }?.ifBlank { null } } ?: "Untitled"
    /** Everything a paired device did not list. Like the two below, returns what was held back: for a missing PDF, or damaged here. */
    internal fun exportSync(output: OutputStream, known: Set<String>): Set<String> = writeArchive(output, known, true)
    /** For a device on a release from before page names: notebooks that name their pages stay here. */
    internal fun exportLegacy(output: OutputStream, known: Set<String>): Set<String> = writeArchive(output, known, true, legacy = true)
    /** Exactly the changes in `owed` that `known` does not list, with the PDFs they need. */
    internal fun exportOwed(output: OutputStream, owed: Owed, known: Set<String>): Set<String> = writeArchive(output, known, true, only = owed)

    /** `from` is the paired device that sent it: what it sent is then owed to every other paired device. */
    fun importArchive(input: InputStream, sync: Boolean = false, from: String? = null): Int = synchronized(transfers) {
        receiveArchive(input, sync, from = from)
    }.also { count -> if (count > 0 && from != null) for (l in relays) runCatching { l(from) } }
    internal fun importBackup(input: InputStream, placed: Set<String>, lost: MutableSet<String>? = null, left: MutableMap<String, String>? = null, fetch: ((String) -> Boolean)? = null): Int = synchronized(transfers) {
        receiveArchive(input, false, placed, lost = lost, left = left, fetch = fetch)
    }
    /** The newest change of each document. */
    @Synchronized internal fun newest(): Map<String, String> = db.rows("SELECT doc,head FROM library") { getText(0) to getText(1) }.toMap()
    /**
     * True for a note that was kept on this device at some time. It never syncs again, also with that switched off:
     * its history holds what was private. A copy of it has a history of its own and does sync.
     */
    @Synchronized fun staysHere(id: String): Boolean = db.strings("SELECT id FROM journal WHERE doc=? AND private=1 LIMIT 1", id).isNotEmpty()

    fun inventory(): Set<String> = inventory(false)
    @Synchronized
    internal fun inventory(legacy: Boolean): Set<String> {
        val data = manifest(true, legacy)
        val partial = partialInventory()
        if (data.blobs.isEmpty() && partial.isEmpty()) return data.revisions
        val privateHashes = if (partial.isEmpty()) emptySet() else db.strings("""SELECT DISTINCT pdf FROM journal
            WHERE pdf IS NOT NULL AND doc IN (SELECT doc FROM journal WHERE private=1)""").toSet()
        val present = data.blobs.filter { !faulty(it) }
        return data.revisions + present + partial.filterNot { it.substringBefore('@') in privateHashes }
    }

    /** Revisions left on the other device at the last pull due to local-only history. */
    /** Changes the last exchange brought that could not be added, because the note they belong to is damaged here. */
    @Synchronized
    fun asideSyncChanges(): Int = db.strings("SELECT value FROM settings WHERE name='aside'").singleOrNull()?.toInt() ?: 0
    @Synchronized
    fun deferredSyncChanges(): Int =
        db.strings("SELECT value FROM settings WHERE name='deferred'").singleOrNull()?.toInt() ?: 0

    @Synchronized
    internal fun manifest(sync: Boolean, legacy: Boolean = false): Manifest {
        if (legacy) {
            require(sync)
            val ids = linkedSetOf<String>()
            val blobs = linkedSetOf<String>()
            db.prepare("""SELECT id,pdf FROM journal WHERE doc NOT IN
                (SELECT doc FROM journal WHERE private=1 OR paged=1) ORDER BY rowid""").use { statement ->
                while (statement.step()) {
                    ids.add(statement.getText(0))
                    if (!statement.isNull(1)) blobs.add(statement.getText(1))
                }
            }
            return Manifest(ids, blobs, emptySet(), privacyEpoch)
        }
        // This profile has one writer. Cache the immutable set of revision
        // hashes between commits, never file presence or resume offsets.
        if (sync) syncManifest?.let { return it }
        val filter = if (sync) "WHERE doc NOT IN (SELECT doc FROM journal WHERE private=1)" else ""
        val ids = linkedSetOf<String>()
        val blobs = linkedSetOf<String>()
        db.prepare("SELECT id,pdf FROM journal $filter ORDER BY rowid").use { statement ->
            while (statement.step()) {
                ids.add(statement.getText(0))
                if (!statement.isNull(1)) blobs.add(statement.getText(1))
            }
        }
        val data = Manifest(Collections.unmodifiableSet(ids), Collections.unmodifiableSet(blobs),
            if (sync) emptySet() else privacy.snapshot(), privacyEpoch)
        if (sync && ids.size + blobs.size <= 16_384) syncManifest = data
        return data
    }

    // ---- Paired devices. A change stays listed for a device until that device has confirmed holding it.
    @Synchronized fun registerPeer(peer: String) = db.write {
        if (db.strings("SELECT peer FROM peers WHERE peer=?", peer).isEmpty()) {
            db.runSql("INSERT INTO peers VALUES(?,0,0)", peer)
            // A device that has just been paired is owed everything written so far. Its first
            // confirmed exchange clears what it turns out to hold already.
            db.runSql("""INSERT OR IGNORE INTO delivery SELECT ?, id FROM journal
                WHERE doc NOT IN (SELECT doc FROM journal WHERE private=1)""", peer)
        }
    }
    // What the last exchange with each device held back for a missing PDF. Kept only while the library is open:
    // the next exchange finds it again, and a status that lacks it only counts these changes as waiting.
    private val heldBack = HashMap<String, Set<String>>()
    /** Records what an exchange with `peer` held back. True when that is not what the one before it did. */
    @Synchronized internal fun heldBack(peer: String, ids: Set<String>): Boolean = heldBack.put(peer, ids).orEmpty() != ids
    /** True when `peer` is owed something, and all of it was held back for a missing PDF. Looks at no file, so a status can ask often. */
    /** True when something is held back from this device because a PDF is not here, rather than for a damaged change. */
    @Synchronized internal fun heldForPdf(peer: String): Boolean {
        val held = heldBack[peer].orEmpty(); if (held.isEmpty()) return false
        val papers = missingFiles().toHashSet()
        return papers.isNotEmpty() && held.any { id -> db.strings("SELECT doc FROM journal WHERE id=?", id).singleOrNull() in papers }
    }
    @Synchronized internal fun onlyHeldBack(peer: String): Boolean {
        val held = heldBack[peer].orEmpty()
        if (held.isEmpty()) return false
        val waiting = db.strings("SELECT revision FROM delivery WHERE peer=?", peer)
        return waiting.isNotEmpty() && waiting.all { it in held }
    }
    @Synchronized fun forgetPeer(peer: String) = db.write {
        heldBack.remove(peer)
        db.runSql("DELETE FROM delivery WHERE peer=?", peer)
        db.runSql("DELETE FROM peers WHERE peer=?", peer)
    }
    /** Lists changes for `peer` again that it was once thought to have been sent. */
    @Synchronized internal fun owe(peer: String, ids: Collection<String>) = db.write {
        for (id in ids) db.runSql("INSERT OR IGNORE INTO delivery SELECT ?, id FROM journal WHERE id=?", peer, id)
    }
    /** The changes `id` was made from. */
    @Synchronized internal fun parentsOf(id: String): List<String> = db.strings("SELECT parent FROM edges WHERE child=?", id)
    /** The changes `peer` has not confirmed, oldest first. A note kept on this device since is left out. */
    @Synchronized internal fun owed(peer: String): Owed {
        val epoch = privacyEpoch
        return Owed(db.rows("""SELECT j.id,j.pdf FROM delivery d JOIN journal j ON j.id=d.revision
            WHERE d.peer=? AND j.doc NOT IN (SELECT doc FROM journal WHERE private=1) ORDER BY j.rowid""", peer) {
            getText(0) to if (isNull(1)) null else getText(1)
        }, epoch)
    }

    @Synchronized internal fun setting(name: String): String? = db.strings("SELECT value FROM settings WHERE name=?", name).singleOrNull()
    @Synchronized internal fun setting(name: String, value: String) = db.write { db.runSql("INSERT OR REPLACE INTO settings VALUES (?,?)", name, value) }
    /** Changes that arrived by a relay. Their PDFs were fetched and placed first; each is checked against its hash. */
    internal fun importRelay(input: InputStream, placed: Set<String>): Int = synchronized(transfers) { receiveArchive(input, true, placed) }

    /** The summary and the list of what `peer` is owed, as of one moment: a save cannot fall between the two. */
    @Synchronized internal fun snapshot(peer: String): kotlin.Pair<Brief, Owed> = brief() to owed(peer)

    /** A small marker a paired device keeps between exchanges, such as "compare everything next time". */
    @Synchronized internal fun flag(name: String): Boolean = db.strings("SELECT value FROM settings WHERE name=?", name).singleOrNull() == "1"
    @Synchronized internal fun flag(name: String, on: Boolean) {
        if (flag(name) != on) db.write { db.runSql("INSERT OR REPLACE INTO settings VALUES (?,?)", name, if (on) "1" else "0") }
    }

    /**
     * A fixed-size summary of everything this library would sync. It is kept up to date from the changes
     * added since it was last asked for, so an exchange costs the same in a library of any age.
     */
    @Synchronized internal fun brief(): Brief {
        val top = db.rows("SELECT coalesce(max(rowid),0) FROM journal") { getLong(0) }.single()
        var t = tally?.takeIf { it.epoch == privacyEpoch && it.row <= top }
        if (t == null || t.row < top) {
            var count = t?.count ?: 0
            val sum = t?.sum?.copyOf() ?: ByteArray(32)
            val blobs = HashSet(t?.blobs ?: emptySet())
            db.rows("""SELECT id,pdf FROM journal WHERE rowid>? AND doc NOT IN
                (SELECT doc FROM journal WHERE private=1)""", t?.row ?: 0L) {
                // A change is named by the SHA-256 of its bytes, so the names add up to a hash of the set.
                val id = getText(0)
                var carry = 0
                for (i in 31 downTo 0) {
                    val byte = Character.digit(id[2 * i], 16) * 16 + Character.digit(id[2 * i + 1], 16)
                    val total = (sum[i].toInt() and 0xff) + byte + carry
                    sum[i] = total.toByte()
                    carry = total ushr 8
                }
                count++
                if (!isNull(1)) blobs.add(getText(1))
            }
            t = Tally(privacyEpoch, top, count, sum, blobs)
            tally = t
        }
        val present = t.blobs.filter { !faulty(it) }.sorted()
        val waiting = partialInventory()
        val hidden = if (waiting.isEmpty()) emptySet() else db.strings("""SELECT DISTINCT pdf FROM journal
            WHERE pdf IS NOT NULL AND doc IN (SELECT doc FROM journal WHERE private=1)""").toSet()
        return Brief(t.count, t.sum, present, waiting.filterNot { it.substringBefore('@') in hidden }.sorted(), present.size != t.blobs.size)
    }

    /** How many local changes this device has not confirmed, when it last confirmed any, and when it last sent any. */
    @Synchronized fun peerState(peer: String): PeerState? =
        db.rows("SELECT confirmed,received,(SELECT count(*) FROM delivery WHERE peer=?1) FROM peers WHERE peer=?1", peer) {
            PeerState(getInt(2), getLong(0), getLong(1))
        }.singleOrNull()
    /** `held` is what the device is known to hold: its own list, or what it confirmed receiving. An older
     * confirmation cannot clear a newer change, because only the named revisions are cleared. */
    @Synchronized
    internal fun confirm(peer: String, held: Set<String>, received: Int, now: Long = System.currentTimeMillis()) = db.write {
        val waiting = db.strings("SELECT revision FROM delivery WHERE peer=?", peer)
        if (waiting.isNotEmpty()) {
            // A note that has since been kept on this device is no longer owed to anyone.
            val kept = db.strings("SELECT id FROM journal WHERE doc IN (SELECT doc FROM journal WHERE private=1)").toHashSet()
            for (id in waiting) if (id in held || id in kept) db.runSql("DELETE FROM delivery WHERE peer=? AND revision=?", peer, id)
        }
        db.runSql("UPDATE peers SET confirmed=?, received=CASE WHEN ?>0 THEN ? ELSE received END WHERE peer=?", now, received, now, peer)
    }

    /** How many stored changes were read. Tests count this work instead of timing it. */
    internal var payloadReads = 0L
        private set
    @Synchronized
    internal fun payload(id: String): ByteArray {
        payloadReads++
        return db.rows("SELECT payload FROM journal WHERE id=?", id) { getBlob(0) }.single()
    }

    private fun exists(id: String) = db.strings("SELECT id FROM journal WHERE id=?", id).isNotEmpty()

    @Synchronized
    internal fun applyBundle(
        records: Map<String, Incoming>, sync: Boolean, staged: Set<String>, policies: Set<String>,
        installFiles: (Set<String>) -> Unit, from: String? = null, load: (String) -> ByteArray
    ): Int = commit {
        require(!sync || policies.isEmpty())
        if (policies.isNotEmpty()) protect(policies)
        val privateDocs = if (sync) {
            val ids = db.strings("SELECT DISTINCT doc FROM journal WHERE private=1").toMutableSet()
            for (incoming in records.values) if (privacy.includes(incoming.project)) ids.add(incoming.doc)
            ids
        } else emptySet()
        val unseen = records.filterKeys { !exists(it) }
        val pending = unseen.filterValues { it.doc !in privateDocs }
        // A formerly shared document may be local-only here and still editable there.
        // Do not acknowledge its revisions or disclose a private ID to the other device.
        val edited = linkedSetOf<String>()
        // What is damaged here and whole in an archive a person imports is put right. A revision is named by its bytes, so these are the ones that were written.
        val mended = if (sync) emptyList() else records.keys.filter { exists(it) && payload(it).checksum() != it }
        for (id in mended) {
            val bytes = load(id); val data = Change.decode(bytes, id).data; edited.add(data.id); db.runSql("UPDATE journal SET payload=? WHERE id=?", bytes, id)
            // While it was damaged nobody could see that it once stood in a protected project.
            if (privacy.includes(data.project) && privacy.includeDocument(data.id)) privacyEpoch++
        }
        if (mended.isNotEmpty()) { cache.clear(); torn.clear(); pageNames.clear() }
        // Received changes to a document whose own past is damaged here cannot be applied. They are set aside, and all others are taken.
        val aside = HashSet<String>()
        // Topological replay permits a child to arrive before either of its parents.
        val waiters = mutableMapOf<String, MutableList<String>>()
        val missing = mutableMapOf<String, Int>()
        val ready = ArrayDeque<String>()
        for ((id, info) in pending) {
            val dependencies = info.parents.filter { it in pending }
            if (dependencies.isEmpty()) ready.add(id)
            else {
                missing[id] = dependencies.size
                for (p in dependencies) waiters.getOrPut(p) { arrayListOf() }.add(id)
            }
        }
        var count = 0
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst()
            val bytes = load(id)
            val change = Change.decode(bytes, id)
            require(!sync || (!change.data.localOnly && change.data.id !in privateDocs))
            val stuck = sync && (change.parents.any { it in aside } || change.removed != null && whole(change.parents.single()) == null)
            if (stuck) aside.add(id) else {
            append(id, bytes, change, staged)
            // What a person imports from an archive is new to every paired device, like anything they write.
            if (!sync && !change.data.localOnly) db.runSql("INSERT OR IGNORE INTO delivery SELECT peer,? FROM peers", id)
            // Received from one paired device: owed to every other one, never back to its sender.
            else if (sync && from != null && !change.data.localOnly)
                db.runSql("INSERT OR IGNORE INTO delivery SELECT peer,? FROM peers WHERE peer <> ?", id, from)
            edited.add(change.data.id)
            count++
            }
            for (child in waiters[id].orEmpty()) {
                val total = missing.getValue(child) - 1
                if (total == 0) ready.add(child) else missing[child] = total
            }
        }
        require(count + aside.size == pending.size) { "Revision cycle in archive" }
        if (sync) { db.runSql("INSERT OR REPLACE INTO settings VALUES ('deferred',?)", (unseen.size - pending.size).toString())
            db.runSql("INSERT OR REPLACE INTO settings VALUES ('aside',?)", aside.size.toString()) }
        // Do not publish a staged file until every imported revision and edge validates.
        installFiles(privateDocs)
        for (key in edited) {
            reconcile(key)
            project(key)
        }
        count + mended.size
    }
}
