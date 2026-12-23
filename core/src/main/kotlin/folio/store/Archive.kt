package folio

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

internal data class Manifest(
    val revisions: Set<String>, val blobs: Set<String>, val policies: Set<String>, val privacyEpoch: Long
)
internal data class Incoming(
    val offset: Long, val size: Int, val parents: List<String>, val doc: String, val pdfHash: String?, val project: String
)

private const val MAGIC = "FOLIO001"
private const val PROTECTED_MAGIC = "FOLIO002"
private const val MAX_BLOB = 256L * 1024 * 1024
private const val MAX_BUNDLE = 1024L * 1024 * 1024
private const val MAX_ITEMS = 1_000_000
// A release from before Folio 8.3 refuses more entries than this in one archive.
private const val OLDER_MAX_ITEMS = 100_000
private const val BUFFER = 64 * 1024
private const val BLOB = 1
private const val RECORD = 2
private const val POLICY = 3
private const val TEMP_PREFIX = "folio-transfer-"

private fun sha() = MessageDigest.getInstance("SHA-256")

private fun File.ensureDirectory() = apply {
    check(isDirectory || mkdirs()) { "Cannot create storage directory" }
}

private fun File.syncDirectory() = FileChannel.open(toPath(), StandardOpenOption.READ).use { it.force(true) }

/** Called only after obtaining exclusive ownership of this profile. */
internal fun Store.cleanInterruptedTransfers() {
    val pattern = Regex("${TEMP_PREFIX}[0-9-]+[.]tmp")
    root.listFiles().orEmpty().filter { pattern.matches(it.name) && it.isFile }.forEach { it.delete() }
}

internal fun File.contentsHash(): String {
    val digest = sha()
    DigestInputStream(inputStream(), digest).use { stream ->
        val buffer = ByteArray(BUFFER)
        while (stream.read(buffer) >= 0) Unit
    }
    return digest.digest().hexDigest()
}

private fun Store.install(file: File, hash: String) {
    val target = blob(hash)
    val dir = target.parentFile!!
    if (!dir.isDirectory) {
        dir.ensureDirectory()
        root.syncDirectory()
    }
    Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    // The rename must reach the filesystem before a durable journal record may refer to it.
    dir.syncDirectory()
}

/** Puts the PDF called `hash` in its place, also instead of a damaged one. False, and nothing changed, when `input` is not that PDF. */
internal fun Store.bringBlob(input: InputStream, hash: String): Boolean {
    val tmp = File.createTempFile(TEMP_PREFIX, ".tmp", root)
    try {
        val digest = sha()
        FileOutputStream(tmp).use { out -> DigestInputStream(input, digest).copyTo(out, BUFFER); out.fd.sync() }
        if (digest.digest().hexDigest() != hash) return false
        install(tmp, hash)
        return true
    } finally { tmp.delete() }
}

internal fun Store.writeBlob(input: InputStream): String {
    val tmp = File.createTempFile(TEMP_PREFIX, ".tmp", root)
    try {
        val digest = sha()
        FileOutputStream(tmp).use { stream ->
            var total = 0L
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_BLOB) { "Attachment exceeds 256 MiB" }
                digest.update(buffer, 0, n)
                stream.write(buffer, 0, n)
            }
            stream.fd.sync()
        }
        val hash = digest.digest().hexDigest()
        install(tmp, hash)
        return hash
    } finally {
        tmp.delete()
    }
}

internal fun Store.partialInventory(): Set<String> = File(root, "partial").listFiles().orEmpty().asSequence()
    .filter { it.isFile && digestPattern.matches(it.name) && it.length() in 1..MAX_BLOB }
    .map { "${it.name}@${it.length()}" }.toSet()

// No file names, compression, arbitrary paths, or SQLite content cross this boundary.
// The final digest detects accidental truncation and corruption of the framing.
// Peer authentication and confidentiality are provided separately by the transport.
/** Changes one device owes another, oldest first, each with the PDF it needs, as of `epoch`. */
internal class Owed(val entries: List<kotlin.Pair<String, String?>>, val epoch: Long) {
    val ids: Set<String> = entries.mapTo(LinkedHashSet(entries.size * 2)) { it.first }
}

private const val READ_ONCE = 8 * 1024 * 1024

// With `only`, exactly those changes are written, and the PDFs they use that `known` does not list.
// Otherwise everything `known` does not list is written.
// Returns the changes that were wanted but held back, for a missing PDF or because they are damaged here, so that nobody counts them as delivered.
internal fun Store.writeArchive(output: OutputStream, known: Set<String>, sync: Boolean, legacy: Boolean = false, only: Owed? = null, left: ((lost: Set<String>, damaged: Set<String>) -> Unit)? = null): Set<String> {
    val all = if (only == null) manifest(sync, legacy) else Manifest(emptySet(), emptySet(), emptySet(), only.epoch)
    fun checkPolicy() = check(privacyEpoch == all.privacyEpoch) { "Privacy changed during transfer. Retry." }
    checkPolicy()
    val wanted: Collection<String> = if (only == null) all.revisions - known else only.entries.map { it.first }.filter { it !in known }
    val needed: Set<String> = if (only == null) all.blobs - known
        else only.entries.filter { it.first !in known }.mapNotNullTo(LinkedHashSet()) { it.second } - known
    // A PDF whose file has gone missing or is damaged holds back only its own document, never the whole archive:
    // the receiver would refuse a change whose attachment it cannot get. It stays owed until the file is back.
    val lost = needed.filterTo(HashSet()) { checkPolicy(); !holds(it) }
    // A stored change whose bytes no longer are what was written holds back itself and what was made from it, which cannot be read without it.
    // The number of entries comes first, so this is known before anything is written. What is read here is kept for the writing, up to a few megabytes.
    val read = HashMap<String, ByteArray>(); var kept = 0; val damaged = HashSet<String>()
    for (id in wanted) {
        checkPolicy()
        val bytes = payload(id)
        if (bytes.checksum() != id) { damaged.add(id); torn(id) } else if (kept + bytes.size <= READ_ONCE) { read[id] = bytes; kept += bytes.size }
    }
    val held = (if (lost.isEmpty()) emptySet() else revisionsUsing(lost)) + (if (damaged.isEmpty()) emptySet() else madeFrom(damaged))
    left?.invoke(lost, damaged)
    // A copy for keeping holds such a document as it is now. A paired device waits for the changes themselves.
    val standing = if (sync || damaged.isEmpty()) emptyList() else standing(held, lost)
    for ((id, bytes) in standing) read[id] = bytes
    val revisions: Collection<String> = if (held.isEmpty()) wanted else wanted.filter { it !in held } + standing.map { it.first }
    val blobs: Set<String> = needed - lost
    val count = revisions.size + blobs.size + all.policies.size
    require(count <= if (legacy) OLDER_MAX_ITEMS else MAX_ITEMS) { "Too many archive entries" }
    val offsets = known.filter { '@' in it }.associate { it.substringBefore('@') to it.substringAfter('@').toLongOrNull() }
    val digest = sha()
    val stream = DataOutputStream(DigestOutputStream(output, digest))
    stream.writeBytes(if (all.policies.isEmpty()) MAGIC else PROTECTED_MAGIC)
    stream.writeInt(count)
    var total = 0L
    for (project in all.policies) {
        val bytes = project.encodeToByteArray()
        total += bytes.size
        stream.writeByte(POLICY)
        stream.writeBytes(bytes.checksum())
        stream.writeInt(bytes.size)
        stream.write(bytes)
    }
    for (hash in blobs) {
        checkPolicy()
        val file = blob(hash)
        val length = file.length()
        total += length
        require(length in 0..MAX_BLOB && total <= MAX_BUNDLE) { "Archive exceeds size limit" }
        val offset = offsets[hash]?.takeIf { sync && it in 0..length } ?: 0L
        stream.writeByte(BLOB)
        stream.writeBytes(hash)
        stream.writeLong(length)
        stream.writeLong(offset)
        val md = sha()
        DigestInputStream(file.inputStream(), md).use { source ->
            var position = 0L
            val buffer = ByteArray(BUFFER)
            while (position < length) {
                val read = source.read(buffer, 0, minOf(length - position, BUFFER.toLong()).toInt())
                if (read < 0) throw EOFException("Attachment truncated")
                val skip = (offset - position).coerceIn(0, read.toLong()).toInt()
                checkPolicy()
                stream.write(buffer, skip, read - skip)
                position += read
            }
        }
        if (md.digest().hexDigest() != hash) { doubt(hash); error("Attachment checksum mismatch") }
    }
    for (id in revisions) {
        val bytes = read.remove(id) ?: payload(id)
        checkPolicy()
        total += bytes.size
        require(total <= MAX_BUNDLE) { "Archive exceeds 1 GiB" }
        check(bytes.checksum() == id) { "Revision checksum mismatch" }
        stream.writeByte(RECORD)
        stream.writeBytes(id)
        stream.writeInt(bytes.size)
        var start = 0
        while (start < bytes.size) {
            checkPolicy()
            val n = minOf(BUFFER, bytes.size - start)
            stream.write(bytes, start, n)
            start += n
        }
    }
    stream.flush()
    checkPolicy()
    output.write(digest.digest())
    output.flush()
    return if (held.isEmpty()) emptySet() else wanted.filterTo(HashSet()) { it in held }
}

private fun DataInputStream.bytes(n: Int) = ByteArray(n).also(::readFully)

private fun streamBlob(stream: DataInputStream, file: File, hash: String, length: Long, offset: Long) {
    require(offset == 0L || file.length() == offset) { "Stale attachment checkpoint" }
    FileOutputStream(file, offset > 0).use { out ->
        var left = length - offset
        val buffer = ByteArray(BUFFER)
        while (left > 0) {
            val n = stream.read(buffer, 0, minOf(left, BUFFER.toLong()).toInt())
            if (n < 0) throw EOFException("Interrupted attachment")
            out.write(buffer, 0, n)
            left -= n
        }
        out.fd.sync()
    }
    if (file.contentsHash() != hash) {
        file.delete()
        error("Attachment checksum mismatch")
    }
}

// `placed` names attachments the caller already put in this library. Each is still checked against its hash.
/**
 * `lost`, given only when checking or restoring a backup, collects attachments the copy needs but lacks: the
 * documents that need them are set aside instead of failing the whole copy, and named in `left` by id and title.
 * Every other use refuses such a copy.
 */
internal fun Store.receiveArchive(input: InputStream, sync: Boolean, placed: Set<String> = emptySet(), from: String? = null,
                                  lost: MutableSet<String>? = null, left: MutableMap<String, String>? = null,
                                  /** Brings a PDF that the archive needs and this library has not whole. False when it is not to be had. */ fetch: ((String) -> Boolean)? = null): Int {
    val digest = sha()
    val stream = DataInputStream(DigestInputStream(input, digest))
    val version = stream.bytes(MAGIC.length).decodeToString()
    require(version == MAGIC || (!sync && version == PROTECTED_MAGIC)) { "Unsupported archive version" }
    val count = stream.readInt()
    require(count in 0..MAX_ITEMS) { "Invalid archive entry count" }
    val records = linkedMapOf<String, Incoming>()
    val files = linkedMapOf<String, File>()
    val referenced = hashSetOf<String>()
    val policies = linkedSetOf<String>()
    var policyBytes = 0
    var reading = true
    var interrupted = false
    var total = 0L
    var edgeCount = 0
    val spool = File.createTempFile(TEMP_PREFIX, ".tmp", root)
    try {
        // Never hold the database lock while waiting for a file provider or peer.
        RandomAccessFile(spool, "rw").use { tmp ->
            repeat(count) {
                val type = stream.readUnsignedByte()
                val id = stream.bytes(64).decodeToString()
                require(digestPattern.matches(id)) { "Invalid archive identifier" }
                when (type) {
                    POLICY -> {
                        require(!sync && version == PROTECTED_MAGIC)
                        val length = stream.readInt()
                        require(length in 1..MAX_POLICY_BYTES)
                        policyBytes += length
                        total += length
                        require(policyBytes <= MAX_POLICIES_BYTES && total <= MAX_BUNDLE)
                        val bytes = stream.bytes(length)
                        require(bytes.checksum() == id)
                        require(policies.add(bytes.decodeToString(throwOnInvalidSequence = true)))
                    }
                    BLOB -> {
                        val length = stream.readLong()
                        val offset = stream.readLong()
                        require(length in 0..MAX_BLOB && offset in 0..length && (sync || offset == 0L))
                        total += length
                        require(total <= MAX_BUNDLE && id !in files)
                        val file = if (sync) File(File(root, "partial").ensureDirectory(), id)
                            else File.createTempFile(TEMP_PREFIX, ".tmp", root)
                        files[id] = file
                        streamBlob(stream, file, id, length, offset)
                    }
                    RECORD -> {
                        val length = stream.readInt()
                        total += length
                        require(length in 1..MAX_RECORD && total <= MAX_BUNDLE && id !in records)
                        val bytes = stream.bytes(length)
                        val c = try {
                            Change.decode(bytes, id, incoming = true)
                        } catch (_: IllegalArgumentException) {
                            // A parser error can include the payload. Keep notebook content out of diagnostics.
                            throw IllegalArgumentException("Invalid revision or checksum")
                        }
                        edgeCount += c.parents.size
                        require(edgeCount <= 2 * MAX_ITEMS) { "Too many revision edges" }
                        require(!sync || !c.data.localOnly) { "Local-only revision in sync bundle" }
                        c.data.pdfHash?.let(referenced::add)
                        // Only retain a bounded name for the sync policy check.
                        // Longer names cannot equal any valid normalized policy.
                        val project = if (sync) projectKey(c.data.project).takeIf { it.length <= MAX_POLICY_BYTES } else null
                        records[id] = Incoming(tmp.filePointer, length, c.parents, c.data.id, c.data.pdfHash, project.orEmpty())
                        tmp.write(bytes)
                    }
                    else -> error("Unknown archive entry type")
                }
            }
            val checksum = digest.digest()
            require(version == MAGIC || policies.isNotEmpty())
            require(DataInputStream(input).bytes(32).contentEquals(checksum) && input.read() < 0) {
                "Corrupt archive trailer"
            }
            reading = false
            val existing = if (referenced.isEmpty() && files.isEmpty()) emptySet() else manifest(true).blobs
            require(files.keys.all { it in referenced || it in existing }) { "Unexpected attachment" }
            var missing = false
            for (hash in referenced - files.keys) if (!((hash in existing || hash in placed) && sound(hash)) && fetch?.invoke(hash) != true) { if (lost != null) lost += hash else missing = true }
            // Only after all were looked at, so that the next exchange brings every one of them.
            require(!missing) { "Missing attachment" }
            if (!lost.isNullOrEmpty()) {
                val without = records.values.filter { it.pdfHash in lost }.mapTo(HashSet()) { it.doc }
                if (left != null) for ((doc, id) in records.filterValues { it.doc in without }.entries.associate { it.value.doc to it.key }) {
                    val last = records.getValue(id)
                    tmp.seek(last.offset)
                    // One that was in Trash is not missed.
                    Change.decode(ByteArray(last.size).also(tmp::readFully), id).data.takeIf { !it.deleted }?.let { left[doc] = it.title }
                }
                records.entries.removeAll { it.value.doc in without }
            }
            // A failed SQL commit may leave an unreferenced valid blob. Export and sync
            // enumerate only journal references, never files found on disk.
            return applyBundle(records, sync, files.keys, policies, { deferred ->
                val needed = records.values.filter { it.doc !in deferred }.mapNotNullTo(hashSetOf()) { it.pdfHash }
                for ((hash, file) in files) {
                    if (hash in needed || hash in existing) install(file, hash)
                }
            }, from) { id ->
                val entry = records.getValue(id)
                tmp.seek(entry.offset)
                ByteArray(entry.size).also(tmp::readFully)
            }
        }
    } catch (e: IOException) {
        interrupted = sync && reading
        throw e
    } finally {
        spool.delete()
        if (!interrupted) files.values.forEach { it.delete() }
    }
}
