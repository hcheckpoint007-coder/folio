package folio.transport

import folio.Owed
import folio.Store
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Somewhere both paired devices can reach when they are not on one network: a shared folder, or a
 * cloud drive's private app folder. It is storage, not a judge: Folio gives it only sealed files under
 * names that say nothing, and believes nothing it returns until the seal has been checked.
 *
 * Not switched on in either app. It is here, tested against a folder, for the day an owner connects a drive.
 */
interface Relay {
    /** The names stored now. A name may appear twice, and an upload still under way must not appear at all. */
    fun list(): List<String>
    /** The whole file, or null when there is none of that name. */
    fun read(name: String): InputStream?
    /** Stores a file so that it appears under `name` only once all of it is kept. */
    fun write(name: String, body: (OutputStream) -> Unit)
    fun delete(name: String)
}

private val relayName = Regex("[a-f0-9]{40}")

/** A relay in a folder: a shared disk in use, and the stand-in for a drive in tests. */
class FolderRelay(private val folder: File) : Relay {
    init { check(folder.isDirectory || folder.mkdirs()) { "Cannot create the relay folder" } }
    override fun list(): List<String> = folder.list().orEmpty().filter(relayName::matches)
    override fun read(name: String): InputStream? {
        require(relayName.matches(name))
        return File(folder, name).takeIf { it.isFile }?.inputStream()
    }
    override fun write(name: String, body: (OutputStream) -> Unit) {
        require(relayName.matches(name))
        val partial = File.createTempFile("upload-", ".part", folder)
        try {
            FileOutputStream(partial).use { out -> val buffered = out.buffered(64 * 1024); body(buffered); buffered.flush(); out.fd.sync() }
            java.nio.file.Files.move(partial.toPath(), File(folder, name).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally { partial.delete() }
    }
    override fun delete(name: String) { require(relayName.matches(name)); File(folder, name).delete() }
}

/** The keys for a relay, made from the secret the two devices agreed on when they were paired. */
class RelayKeys private constructor(private val seal: ByteArray, private val names: ByteArray) {
    companion object {
        /** `credential` and `pin` are those of the pairing. Pairing again gives new keys, and old files become unreadable noise. */
        fun derive(credential: String, pin: String): RelayKeys {
            require(credential.length >= 43) { "A relay needs a full pairing secret" }
            val root = hmac(pin.toByteArray(), credential.toByteArray()) // HKDF extract
            fun expand(label: String) = hmac(root, label.toByteArray() + 1)
            return RelayKeys(expand("folio relay 1 seal"), expand("folio relay 1 names"))
        }
        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    }
    /** A name that reveals neither what the file is nor which device wrote it. */
    internal fun name(kind: String, what: String): String =
        hmac(names, "$kind:$what".toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
    internal fun forFile(salt: ByteArray, name: String) = SecretKeySpec(hmac(seal, "file".toByteArray() + salt + name.toByteArray()), "AES")
}

private object Nowhere : OutputStream() {
    override fun write(b: Int) {}
    override fun write(b: ByteArray, off: Int, len: Int) {}
}

/** AES-256-GCM in pieces, each bound to the file's name, its position and whether it is the last. */
internal object Sealed {
    private const val PIECE = 1 shl 20
    private val magic = "FRL1".toByteArray()
    private fun cipher(mode: Int, keys: RelayKeys, salt: ByteArray, name: String, index: Int, last: Boolean): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            // Every file has its own key, so the position alone never repeats under one key.
            init(mode, keys.forFile(salt, name), GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(8, index).array()))
            updateAAD(ByteBuffer.allocate(5).putInt(index).put(if (last) 1 else 0).array())
        }

    private fun fill(source: InputStream, into: ByteArray): Int {
        var n = 0
        while (n < into.size) { val read = source.read(into, n, into.size - n); if (read < 0) break; n += read }
        return n
    }

    fun write(keys: RelayKeys, name: String, out: OutputStream, source: InputStream) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val data = DataOutputStream(out)
        data.write(magic); data.write(salt)
        var piece = ByteArray(PIECE)
        var n = fill(source, piece)
        var index = 0
        while (true) {
            val next = ByteArray(PIECE)
            val following = if (n == PIECE) fill(source, next) else 0
            val last = following == 0
            val sealed = cipher(Cipher.ENCRYPT_MODE, keys, salt, name, index, last).doFinal(piece, 0, n)
            data.writeByte(if (last) 1 else 0); data.writeInt(sealed.size); data.write(sealed)
            if (last) break
            piece = next; n = following; index++
            require(index < Int.MAX_VALUE)
        }
        data.flush()
    }

    /** Writes the content to `sink`. Throws unless every piece is genuine, in place and the last one is present. */
    fun read(keys: RelayKeys, name: String, input: InputStream, sink: OutputStream) {
        val data = DataInputStream(input.buffered(64 * 1024))
        try {
            if (!ByteArray(4).also(data::readFully).contentEquals(magic)) throw IOException("Not a Folio relay file")
            val salt = ByteArray(16).also(data::readFully)
            var index = 0
            while (true) {
                val last = when (data.readUnsignedByte()) { 0 -> false; 1 -> true; else -> throw IOException("Damaged relay file") }
                val size = data.readInt()
                if (size !in 16..PIECE + 16) throw IOException("Damaged relay file")
                val sealed = ByteArray(size).also(data::readFully)
                sink.write(cipher(Cipher.DECRYPT_MODE, keys, salt, name, index, last).doFinal(sealed))
                if (last) break
                index++
            }
            if (data.read() >= 0) throw IOException("Damaged relay file")
        } catch (e: EOFException) { throw IOException("The relay file is incomplete", e) }
        catch (e: java.security.GeneralSecurityException) { throw IOException("The relay file is not from the paired device", e) }
        sink.flush()
    }
}

/**
 * Sync through a relay. Each device uploads numbered, sealed, unchanging batches of what the other has
 * not confirmed, and reads the other's batches in order. A batch counts as read only after its import is
 * on disk. Reading one twice changes nothing. PDFs are stored once each, under a name made from their hash.
 */
class RelaySync(private val store: Store, private val relay: Relay, private val keys: RelayKeys,
                private val me: String, private val other: String) {
    private val work = File(store.root, "relay")
    private fun number(name: String) = store.setting(name)?.toLongOrNull() ?: 0L
    private fun batch(device: String, n: Long) = keys.name("batch", "$device:$n")
    private fun temp(): File { check(work.isDirectory || work.mkdirs()); return File.createTempFile("relay-", ".tmp", work) }
    private fun listed(n: Long) = File(work, "sent-$n")

    init {
        // A copy left half written by a stop is of no use to anyone.
        work.listFiles { f -> f.name.startsWith("relay-") && f.name.endsWith(".tmp") }?.forEach { it.delete() }
        // Registered before anything arrives, so what the other device sends is never queued to go back to it.
        if (store.peerState(RELAY) == null) store.registerPeer(RELAY)
        if (store.peerState(other) == null) store.registerPeer(other)
    }

    // This device's own note that the upload finished is believed, not the listing: a drive
    // that shows a file cut short must not leave the other device waiting on it for ever.
    private fun uploaded(hash: String, listing: Set<String>): Boolean =
        keys.name("pdf", hash).let { it in listing && File(work, "pdf-$it").isFile }

    /** The changes whose PDF is neither here nor on the relay, and those made from them, which the other device could not take without them. */
    private fun heldBack(entries: List<kotlin.Pair<String, String?>>, listing: Set<String>): Set<String> {
        val gone = entries.mapNotNullTo(HashSet()) { it.second }.filterTo(HashSet()) { !store.blob(it).isFile && !uploaded(it, listing) }
        if (gone.isEmpty()) return emptySet()
        val held = HashSet<String>()
        // Oldest first, so what a change was made from has been looked at before it.
        for ((id, pdf) in entries) if (pdf in gone || store.parentsOf(id).any { it in held }) held.add(id)
        return held
    }

    private fun upload(n: Long, entries: List<kotlin.Pair<String, String?>>, epoch: Long, listing: Set<String>) {
        val pdfs = entries.mapNotNull { it.second }.distinct()
        for (hash in pdfs) {
            if (uploaded(hash, listing)) continue
            val name = keys.name("pdf", hash)
            relay.write(name) { out -> store.blob(hash).inputStream().use { Sealed.write(keys, name, out, it) } }
            File(work, "pdf-$name").writeText("")
        }
        val name = batch(me, n)
        val plain = temp()
        try {
            DataOutputStream(plain.outputStream().buffered(64 * 1024)).use { out ->
                out.writeInt(pdfs.size)
                pdfs.forEach(out::writeBytes)
                // This way has nothing that keeps a change owed, so one that is held back stops it.
                check(store.exportOwed(out, Owed(entries, epoch), pdfs.toHashSet()).isEmpty()) { "Revision checksum mismatch" }
            }
            relay.write(name) { out -> plain.inputStream().use { Sealed.write(keys, name, out, it) } }
        } finally { plain.delete() }
    }

    private fun whole(name: String): Boolean = try {
        relay.read(name)?.use { Sealed.read(keys, name, it, Nowhere); true } ?: false
    } catch (_: IOException) { false }

    /** Uploads what the other device has not confirmed. Returns how many changes went up. */
    @Synchronized fun push(): Int {
        val listing = relay.list().toHashSet()
        receipts(listing)
        val pending = store.owed(RELAY)
        // What the other device confirmed over the local network needs no upload.
        val direct = store.owed(other)
        if (pending.epoch != direct.epoch) throw IOException("Privacy changed during sync. Retry.")
        check(work.isDirectory || work.mkdirs())
        // A paper whose PDF is missing holds back only itself. It stays owed until the file is back.
        val held = heldBack(direct.entries, listing)
        // A batch the other device has not read and the relay no longer lists goes up again under its
        // own number, so the sequence the other device follows has no gap.
        for (n in number("relay.read") + 1..number("relay.out")) {
            if (!listed(n).isFile) continue
            val ids = listed(n).readLines().filter { it.isNotBlank() }.toHashSet()
            val without = ids.filter { it in held }
            if (batch(me, n) in listing && without.isEmpty()) continue
            // What can no longer go up in this batch goes in a later one. A listed batch is written again too: its PDF is
            // gone, and it may build on what an earlier one has just lost. The record shrinks before the new batch goes up,
            // so a receipt never confirms what was left out, even if the first version had been read. Taking the old one
            // away first means that a stop half way is finished by the next push.
            if (without.isNotEmpty()) {
                relay.delete(batch(me, n))
                store.owe(RELAY, without)
                ids.removeAll(without.toSet())
                listed(n).writeText(ids.joinToString("\n"))
            }
            upload(n, direct.entries.filter { it.first in ids }, direct.epoch, listing)
        }
        val entries = direct.entries.filter { it.first in pending.ids && it.first !in held }
        if (entries.isEmpty()) { store.confirm(RELAY, pending.ids - held, 0); return 0 }
        var n = number("relay.out") + 1
        // A whole batch whose record was lost stays as it is: the other device may have read it.
        // One cut short, which only a careless drive would list, is written again.
        while (batch(me, n) in listing && whole(batch(me, n))) n++
        upload(n, entries, direct.epoch, listing)
        listed(n).writeText(entries.joinToString("\n") { it.first })
        store.setting("relay.out", n.toString())
        store.confirm(RELAY, pending.ids - held, 0)
        return entries.size
    }

    /** Imports the other device's batches in order. Returns how many changes were new. */
    @Synchronized fun pull(): Int {
        val listing = relay.list().toHashSet()
        receipts(listing)
        var next = number("relay.in") + 1
        var imported = 0
        if (batch(other, next) !in listing && (1..64L).any { batch(other, next + it) in listing })
            throw IOException("The relay is missing an earlier batch. Sync with the other device directly once.")
        while (batch(other, next) in listing) {
            val name = batch(other, next)
            val plain = temp()
            try {
                val source = relay.read(name) ?: break
                source.use { input -> plain.outputStream().buffered(64 * 1024).use { Sealed.read(keys, name, input, it) } }
                DataInputStream(plain.inputStream().buffered(64 * 1024)).use { data ->
                    val count = data.readInt()
                    if (count !in 0..100_000) throw IOException("Damaged relay batch")
                    val placed = HashSet<String>()
                    repeat(count) { val hash = String(ByteArray(64).also(data::readFully)); fetch(hash); placed.add(hash) }
                    imported += store.importRelay(data, placed)
                }
            } finally { plain.delete() }
            // Only now, with the import on disk, is the batch behind us.
            store.setting("relay.in", next.toString())
            val receipt = keys.name("receipt", me)
            relay.write(receipt) { out -> Sealed.write(keys, receipt, out, ByteBuffer.allocate(8).putLong(next).array().inputStream()) }
            next++
        }
        return imported
    }

    fun sync(): Int = pull().also { push() }

    private fun fetch(hash: String) {
        val target = store.blob(hash)
        if (target.isFile) return
        val name = keys.name("pdf", hash)
        val file = temp()
        try {
            val source = relay.read(name) ?: throw IOException("A PDF has not reached the relay yet")
            val digest = MessageDigest.getInstance("SHA-256")
            source.use { input -> java.security.DigestOutputStream(file.outputStream().buffered(64 * 1024), digest).use { Sealed.read(keys, name, input, it) } }
            if (digest.digest().joinToString("") { "%02x".format(it) } != hash) throw IOException("A PDF does not match its record")
            // Stored the way every other PDF is: written through to the disk, then its folder, before the receipt.
            check(file.inputStream().use { store.putBlob(it) } == hash)
        } finally { file.delete() }
    }

    // The other device says how far it has read. Those changes are confirmed, and their batches removed.
    private fun receipts(listing: Set<String>) {
        val name = keys.name("receipt", other)
        if (name !in listing) return
        val read = try {
            val bytes = java.io.ByteArrayOutputStream()
            (relay.read(name) ?: return).use { Sealed.read(keys, name, it, bytes) }
            ByteBuffer.wrap(bytes.toByteArray()).long
        } catch (_: IOException) { return }
        val done = number("relay.read")
        if (read <= done || read > number("relay.out") + 1_000) return
        for (n in done + 1..read) {
            val ids = listed(n).takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }.orEmpty()
            if (ids.isNotEmpty() && store.peerState(other) != null) store.confirm(other, ids.toHashSet(), 0)
            runCatching { relay.delete(batch(me, n)) }
            listed(n).delete()
        }
        store.setting("relay.read", read.toString())
    }

    companion object { const val RELAY = "relay" }
}
