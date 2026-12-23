package folio.transport

import folio.Store
import folio.assistant.*
import kotlinx.serialization.json.Json
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.*
import javax.net.ssl.*

// Folio/3 adds the receipt after an import, the notice channel and page names. A Folio/2 device is
// still served, but notebooks that name their pages stay back: it could not read them.
private const val MAGIC = "Folio/3"
private const val OLDER = "Folio/2"
private const val PAIR = 1
private const val SYNC = 2
private const val ASK = 3
private const val WATCH = 4
private const val NOTICE = 1
/** The names a store keeps its paired devices under. */
const val TABLET = "tablet"
const val MAC = "mac"
/** The tablet's store name for an additional Mac. The first Mac it pairs with is [MAC]. */
fun macPeer(pin: String) = "$MAC:${pin.take(16)}"
/** Paired devices that may keep a live-update connection open at once. */
internal const val MAX_LISTENERS = 8
private const val MAX_ITEMS = 1_000_000
// Above this many unconfirmed changes the two devices compare everything they hold instead.
private const val QUICK_LIMIT = 20_000
internal const val COMPARE_ALL = "sync.compare."
/** Set while the last finished exchange left the two devices holding different changes, for example because one keeps a note to itself. */
internal const val UNLEVEL = "sync.unlevel."
/** How long the link waits before it decides the other side has gone. Shortened only by tests. */
internal object Patience {
    @Volatile var connect = 4_000
    @Volatile var read = 60_000
    @Volatile var hello = 8_000
    /** A listening device hears from the Mac every `heartbeat` ms and gives up after `watch` ms of silence. */
    @Volatile var watch = 40_000
    @Volatile var heartbeat = 15_000L
    @Volatile var whole = 180_000L
}
private val deadlines = ScheduledThreadPoolExecutor(1) { r ->
    Thread(r,"Folio transfer deadline").apply { isDaemon = true }
}.apply { removeOnCancelPolicy = true }
private inline fun <T> Socket.bounded(block: () -> T): T {
    // SO_TIMEOUT limits individual reads. Bound stalled writes and slow trickles, too.
    val watchdog = deadlines.schedule({ runCatching { close() }; Unit }, Patience.whole, TimeUnit.MILLISECONDS)
    try { return block() } finally { watchdog.cancel(false) }
}
private val alphabet = Regex("[a-zA-Z0-9_-]{43}")
private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun secret() = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
fun fingerprint(cert: X509Certificate) = encode(MessageDigest.getInstance("SHA-256").digest(cert.encoded))
private fun matches(a: String?, b: String) = a != null && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

// Only a private IPv4 endpoint is allowed. No URL handler, redirects or DNS.
class Endpoint(val host: String, val port: Int, val pin: String, val credential: String) {
    init {
        require(port in 1024..65535 && alphabet.matches(pin) && alphabet.matches(credential))
        val pieces = host.split('.')
        require(pieces.size == 4 && pieces.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it })
        require(InetAddress.getByName(host).let { it.isSiteLocalAddress || it.isLoopbackAddress })
    }
    fun encode() = listOf("folio1", host, port, pin, credential).joinToString("|")
    companion object {
        fun parse(raw: String): Endpoint {
            require(raw.length < 220)
            val pieces = raw.trim().split('|')
            require(pieces.size == 5 && pieces[0] == "folio1")
            return Endpoint(pieces[1], pieces[2].toInt(), pieces[3], pieces[4])
        }
    }
}

/**
 * One paired installation: its own credential, its own name and its own record of what it has
 * received. The id is random and says nothing about the device; the name is only a label the person
 * can change.
 */
class PairedDevice internal constructor(val id: String, val name: String, internal val credential: String, val since: Long) {
    /** The store's name for this device: deliveries and receipts are kept per device under it. */
    val peer: String get() = if (id == LEGACY_DEVICE) TABLET else "$TABLET:$id"
}

/** A pairing made before devices had ids keeps the peer name its deliveries were recorded under. */
const val LEGACY_DEVICE = "first"
private const val DEVICES_FORMAT = "folio-devices-2"

/** A label for a device: printable, one line, short. Never a way to tell devices apart. */
fun deviceName(raw: String?): String =
    raw.orEmpty().map { if (it.isISOControl() || it == '\t') ' ' else it }.joinToString("").trim().take(40).ifEmpty { "Tablet" }

/**
 * The Mac's list of paired devices. Each device has its own credential, made when it accepted an
 * invitation; any number may be paired, and one can be revoked or renamed without touching the
 * others. An invitation is single use and lasts five minutes. A record written by an earlier release
 * (one bare credential) becomes the device [LEGACY_DEVICE], so what it was owed is still known.
 */
class Pairing(
    private val save: (String?) -> Unit,
    existing: String? = null,
    private val now: () -> Long = System::nanoTime,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var pending: String? = null
    private var issued = 0L
    private val devices = decode(existing)

    @Synchronized fun invite(): String {
        issued = now()
        return secret().also { pending = it }
    }
    @Synchronized fun expire(): Boolean {
        if (pending == null || now() - issued < TimeUnit.MINUTES.toNanos(5)) return false
        pending = null
        return true
    }
    /** Accepts an invitation once. Returns the new device's credential, or null. */
    @Synchronized fun exchange(token: String, name: String? = null): String? = accept(token, name)?.credential

    @Synchronized fun accept(token: String, name: String? = null): PairedDevice? {
        if (now() - issued !in 0 until TimeUnit.MINUTES.toNanos(5) || !matches(pending, token)) return null
        // The first device keeps the name a single tablet always had, so a one-tablet setup is unchanged.
        val device = PairedDevice(if (devices.isEmpty()) LEGACY_DEVICE else newId(), deviceName(name), secret(), clock())
        devices.add(device)
        save(encode())
        pending = null
        return device
    }
    @Synchronized fun device(token: String): PairedDevice? = devices.firstOrNull { matches(it.credential, token) }
    @Synchronized fun authorized(token: String) = device(token) != null
    @Synchronized fun paired() = devices.isNotEmpty()
    @Synchronized fun devices(): List<PairedDevice> = devices.toList()
    @Synchronized fun rename(id: String, name: String): Boolean {
        val i = devices.indexOfFirst { it.id == id }
        if (i < 0) return false
        devices[i] = devices[i].let { PairedDevice(it.id, deviceName(name), it.credential, it.since) }
        save(encode())
        return true
    }
    /** Revokes one device. The others stay paired. Returns it, so its deliveries can be forgotten. */
    @Synchronized fun revoke(id: String): PairedDevice? {
        val i = devices.indexOfFirst { it.id == id }
        if (i < 0) return null
        val gone = devices.removeAt(i)
        save(if (devices.isEmpty()) null else encode())
        return gone
    }
    /** Revokes every device and any open invitation. */
    @Synchronized fun revoke() {
        save(null)
        devices.clear()
        pending = null
    }

    private fun newId(): String {
        while (true) {
            val id = secret().filter { it.isLetterOrDigit() }.take(10).lowercase()
            if (id.length == 10 && devices.none { it.id == id }) return id
        }
    }
    // One line, so it can sit where a single credential used to: "folio-devices-2;id,name,credential,since;...".
    // Names are base64url, so no separator can appear inside one.
    private fun encode() = buildString {
        append(DEVICES_FORMAT)
        for (d in devices) {
            append(';').append(d.id).append(',').append(encode(d.name.toByteArray()))
                .append(',').append(d.credential).append(',').append(d.since)
        }
    }
    private fun decode(raw: String?): MutableList<PairedDevice> {
        if (raw.isNullOrBlank()) return mutableListOf()
        // An earlier release stored the one credential on its own.
        if (alphabet.matches(raw.trim())) return mutableListOf(PairedDevice(LEGACY_DEVICE, "Tablet", raw.trim(), 0))
        val parts = raw.trim().split(';')
        require(parts.first() == DEVICES_FORMAT) { "Unknown pairing record" }
        return parts.drop(1).filter { it.isNotBlank() }.mapTo(mutableListOf()) { entry ->
            val (id, name, credential, since) = entry.split(',').also { require(it.size == 4) }
            require(alphabet.matches(credential) && Regex("[a-z0-9]{1,16}").matches(id))
            PairedDevice(id, deviceName(String(Base64.getUrlDecoder().decode(name))), credential, since.toLongOrNull() ?: 0)
        }
    }
}

// Chunk boundaries are independent of the archive. Import sees EOF at the zero frame.
private class FramesOut(private val out: DataOutputStream) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()))
    override fun write(b: ByteArray, off: Int, len: Int) {
        var done = 0
        while (done < len) {
            val n = minOf(len - done, 65536)
            out.writeInt(n)
            out.write(b, off + done, n)
            done += n
        }
    }
}
private class FramesIn(private val input: DataInputStream) : InputStream() {
    private var left = 0
    private var ended = false
    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single) < 0) -1 else single[0].toInt() and 255
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (ended) return -1
        if (left == 0) {
            left = input.readInt()
            require(left in 0..65536)
            if (left == 0) { ended = true; return -1 }
        }
        val n = input.read(b, off, minOf(left, len))
        if (n <= 0) throw EOFException()
        left -= n
        return n
    }
}
/** A peer can pause after receiving the digest. Never resume with a stale sharing policy. */
internal class PeerInventory(private val store: Store, legacy: Boolean = false) {
    private val epoch = store.privacyEpoch
    val ids = store.inventory(legacy)
    fun checkPolicy() = check(store.privacyEpoch == epoch) { "Privacy changed during sync. Retry." }
    fun send(out: DataOutputStream) {
        require(ids.size <= MAX_ITEMS)
        checkPolicy()
        out.writeInt(ids.size)
        ids.forEach { checkPolicy(); out.writeUTF(it) }
        checkPolicy()
        out.flush()
    }
}

private class Wire(socket: Socket) {
    val input = DataInputStream(socket.getInputStream().buffered())
    val out = DataOutputStream(socket.getOutputStream().buffered())
    // A quiescent pair exchanges two fixed-size digests instead of the entire journal index.
    fun sameInventory(snapshot: PeerInventory): Boolean {
        val mine = snapshot.ids
        require(mine.size <= MAX_ITEMS)
        val hash = MessageDigest.getInstance("SHA-256")
        mine.sorted().forEach { hash.update(it.toByteArray()); hash.update(0.toByte()) }
        val digest = hash.digest()
        snapshot.checkPolicy()
        out.write(digest)
        out.flush()
        val equal = digest.contentEquals(ByteArray(32).also(input::readFully))
        snapshot.checkPolicy()
        return equal
    }
    fun inventory(): Set<String> {
        val n = input.readInt()
        require(n in 0..MAX_ITEMS)
        return buildSet { repeat(n) { add(input.readUTF().also { require(it.length <= 96) }) } }
    }
    fun list(ids: Collection<String>) {
        require(ids.size <= MAX_ITEMS)
        out.writeInt(ids.size)
        ids.forEach(out::writeUTF)
        out.flush()
    }
    /** Sends exactly the changes in `owed` that the other device did not list itself. Returns those held back for a missing PDF. */
    fun pushOwed(store: Store, owed: folio.Owed, known: Set<String>): Set<String> {
        val frame = BufferedOutputStream(FramesOut(out), 65536)
        val held = store.exportOwed(frame, owed, known)
        frame.flush()
        out.writeInt(0)
        out.flush()
        return held
    }
    fun push(store: Store, known: Set<String>, legacy: Boolean = false): Set<String> {
        val frame = BufferedOutputStream(FramesOut(out), 65536)
        val held = if (legacy) store.exportLegacy(frame, known) else store.exportSync(frame, known)
        frame.flush()
        out.writeInt(0)
        out.flush()
        return held
    }
    fun pull(store: Store, from: String? = null): Int {
        val frame = FramesIn(input)
        val count = store.importArchive(frame, sync = true, from = from)
        require(frame.read() < 0)
        return count
    }
}

class AccessDenied : IOException("Pairing expired or revoked")

class Host(
    context: SSLContext, address: InetAddress, port: Int, private val pairing: Pairing,
    private val store: Store, private val changed: (Int) -> Unit
) : Closeable {
    @Volatile var allowLocalInference = false
    @Volatile var cloudApproval: ((Request) -> CharArray?)? = null
    @Volatile var usage: ((Request, Usage) -> Unit)? = null
    private val inference = Semaphore(1)
    private val server = (context.serverSocketFactory.createServerSocket(port, 4, address) as SSLServerSocket)
        .apply { enabledProtocols = arrayOf("TLSv1.3") }
    val port: Int get() = server.localPort
    private val active = ConcurrentHashMap.newKeySet<Socket>()
    private val pool = ThreadPoolExecutor(4, 4, 10, TimeUnit.SECONDS, SynchronousQueue(), ThreadFactory {
        Thread(it, "Folio peer").apply { isDaemon = true }
    })
    // A paired device keeps one quiet connection open. A byte on it says "there is something new":
    // the device then syncs in the usual way. Nothing about a note travels on this connection.
    private class Watcher(val socket: SSLSocket, val out: DataOutputStream, val token: String)
    private val watchers = CopyOnWriteArrayList<Watcher>()
    private val subscription = store.onLocalChange { runCatching { deadlines.execute { signal(NOTICE) } } }
    /** What one device sent has to go on to the others. The sender has it already. */
    private val relayed = store.onRelayed { from -> runCatching { deadlines.execute { signal(NOTICE, except = from) } } }
    private val heartbeat = deadlines.scheduleWithFixedDelay({ signal(0) }, Patience.heartbeat, Patience.heartbeat, TimeUnit.MILLISECONDS)
    /** How many paired devices are listening for changes right now. */
    val listening: Int get() = watchers.size
    /** Called, off the caller's thread, when a paired device starts or stops listening. */
    @Volatile var onListeners: (() -> Unit)? = null
    /** Ask listening devices to sync now, for example when the person chose "Sync now" on the Mac. */
    fun nudge() { runCatching { deadlines.execute { signal(NOTICE) } } }
    private fun told() { val f = onListeners ?: return; runCatching { deadlines.execute { runCatching { f() } } } }
    private fun drop(w: Watcher) {
        val was = watchers.remove(w)
        active.remove(w.socket); runCatching { w.socket.close() }
        if (was) told()
    }
    private fun signal(code: Int, except: String? = null) {
        for (w in watchers) {
            if (except != null && pairing.device(w.token)?.peer == except) continue
            try {
                check(pairing.authorized(w.token) && !server.isClosed)
                synchronized(w) { w.out.writeByte(code); w.out.flush() }
            } catch (_: Exception) { drop(w) }
        }
    }
    private fun watch(socket: SSLSocket, token: String, wire: Wire) {
        socket.soTimeout = 0
        val w = Watcher(socket, wire.out, token)
        // One listening connection per paired device: a newer one from the same device replaces the old.
        watchers.filter { it.token == token }.forEach(::drop)
        watchers.add(w)
        while (watchers.size > MAX_LISTENERS) drop(watchers.first())
        told()
        kotlin.concurrent.thread(isDaemon = true, name = "Folio watch") {
            // The device never writes here. Reading only notices that it has gone.
            runCatching { while (wire.input.read() >= 0) { /* ignore */ } }
            drop(w)
        }
    }
    init {
        for (d in pairing.devices()) store.registerPeer(d.peer)
        kotlin.concurrent.thread(isDaemon = true, name = "Folio listener") {
            while (!server.isClosed) {
                val socket = try { server.accept() as SSLSocket } catch (_: IOException) { break }
                if (!socket.inetAddress.isSiteLocalAddress && !socket.inetAddress.isLoopbackAddress) {
                    runCatching { socket.close() }
                    continue
                }
                active.add(socket)
                try {
                    pool.execute {
                        var kept = false
                        try { if (!server.isClosed) kept = socket.bounded { respond(socket) } }
                        catch (_: Exception) { /* No peer bytes or local content in logs. Client retries. */ }
                        finally { if (!kept) { runCatching { socket.close() }; active.remove(socket) } }
                    }
                } catch (_: RejectedExecutionException) {
                    active.remove(socket)
                    socket.close()
                }
            }
        }
    }
    /** True when the connection stays open as a notice channel. */
    private fun respond(socket: SSLSocket): Boolean {
        socket.soTimeout = Patience.hello
        // A stranger gets a few seconds to prove itself, however slowly it sends, and no longer.
        val unproven = deadlines.schedule({ runCatching { socket.close() }; Unit }, Patience.hello + 2_000L, TimeUnit.MILLISECONDS)
        try { return answer(socket, unproven) } finally { unproven.cancel(false) }
    }
    private fun answer(socket: SSLSocket, unproven: java.util.concurrent.Future<*>): Boolean {
        socket.startHandshake()
        val wire = Wire(socket)
        val input = wire.input
        val out = wire.out
        val magic = input.readUTF()
        if (magic != MAGIC && magic != OLDER) return false
        val modern = magic == MAGIC
        val command = input.readUnsignedByte()
        val token = input.readUTF()
        if (command == PAIR) {
            // A current tablet names itself; an older one sends only the invitation.
            val name = if (modern) runCatching { input.readUTF() }.getOrNull() else null
            val device = pairing.accept(token, name)
            out.writeBoolean(device != null)
            if (device != null) out.writeUTF(device.credential)
            out.flush()
            if (device != null) { store.registerPeer(device.peer); changed(0) }
            return false
        }
        // Which paired device this is decides whose deliveries and receipts this exchange touches.
        val device = pairing.device(token)
        val allowed = (command == SYNC || command == WATCH && modern ||
            command == ASK && (allowLocalInference || cloudApproval != null)) && device != null
        out.writeBoolean(allowed)
        out.flush()
        if (!allowed) return false
        unproven.cancel(false)
        if (command == WATCH) { watch(socket, token, wire); return true }
        socket.soTimeout = Patience.read
        if (command == ASK) {
            require(inference.tryAcquire())
            try {
                val n = input.readInt()
                require(n in 1..5_500_000)
                val bytes = ByteArray(n).also(input::readFully)
                val r = Json.decodeFromString(Request.serializer(), bytes.decodeToString())
                r.validate()
                require(r.provider != Provider.MOCK && !r.localOnly && r.maxTokens <= 512)
                val approval = cloudApproval
                fun permitted() = pairing.authorized(token) && !server.isClosed &&
                    if (r.provider.cloud) approval != null && approval === cloudApproval else allowLocalInference
                check(permitted())
                val cancel = Cancel()
                kotlin.concurrent.thread(isDaemon = true, name = "Folio stop") {
                    runCatching { input.read() }
                    cancel.stop()
                }
                val key = if (r.provider.cloud) approval!!(r) ?: return false else charArrayOf()
                val answer = try {
                    cancel.check()
                    check(permitted())
                    Assistant.run(r, String(key), cancel) { delta ->
                        check(permitted())
                        val text = delta.toByteArray()
                        out.writeInt(text.size)
                        out.write(text)
                        out.flush()
                    }
                } finally { key.fill('\u0000') }
                usage?.invoke(r,answer.usage)
                out.writeInt(0)
                out.writeInt(answer.usage.input ?: -1)
                out.writeInt(answer.usage.output ?: -1)
                out.flush()
            } finally { inference.release() }
            return false
        }
        val peer = requireNotNull(device).peer
        if (modern) {
            val epoch = store.privacyEpoch
            // A pairing saved just before a stop may not have been followed by this.
            if (store.peerState(peer) == null) store.registerPeer(peer)
            val (brief, before) = store.snapshot(peer)
            val state = store.peerState(peer)
            val digest = brief.digest()
            val theirDigest = ByteArray(32).also(input::readFully)
            out.write(digest); out.flush()
            if (theirDigest.contentEquals(digest)) {
                store.confirm(peer, before.ids, 0); store.heldBack(peer, emptySet())
                store.flag(COMPARE_ALL + peer, false); store.flag(UNLEVEL + peer, false)
                out.writeBoolean(true); out.flush(); changed(0); return false
            }
            // Usually each side names only what the other has not confirmed. Everything is compared after
            // a first pairing, when an exchange left the two unequal, or when a PDF has gone missing here.
            val quick = !brief.missing && before.entries.size <= QUICK_LIMIT && (state?.confirmed ?: 0) > 0 &&
                !store.flag(COMPARE_ALL + peer)
            // Until this exchange ends with the two level, the next one compares everything. An exchange
            // that fails, for instance on a change whose earlier version the other side lost, is
            // therefore never repeated in the same way.
            store.flag(COMPARE_ALL + peer, true)
            out.writeByte(if (quick) 1 else 0); out.flush()
            val fast = input.readUnsignedByte() == 1
            require(!fast || quick)
            val theirs = wire.inventory()
            if (fast) wire.list(before.ids + brief.present + brief.partial) else PeerInventory(store).send(out)
            check(store.privacyEpoch == epoch) { "Privacy changed during sync. Retry." }
            val received = wire.pull(store, peer)
            if (received != 0) changed(received)
            if (!pairing.authorized(token)) return false
            // Listed after the import, so a merge made a moment ago of the two sides travels now, and
            // before the export, so nothing saved later is counted as delivered.
            val owed = store.owed(peer)
            val sent = if (fast) owed.ids else PeerInventory(store).ids
            // A change held back for a missing PDF was not sent, so it stays owed until the file is back.
            val held = if (fast) wire.pushOwed(store, owed, theirs) else wire.push(store, theirs)
            // The device says when its import is durable, and what it then holds. Only then is a change
            // counted as received.
            check(input.readUnsignedByte() == 1)
            val theirLevel = ByteArray(36).also(input::readFully)
            val level = theirLevel.contentEquals(store.brief().level())
            val differed = store.flag(UNLEVEL + peer)
            // Before the receipt is counted, so that nothing shows "synced" in between.
            store.flag(UNLEVEL + peer, !level)
            val news = store.heldBack(peer, held)
            store.confirm(peer, sent - held, received)
            store.flag(COMPARE_ALL + peer, !level)
            out.writeBoolean(true); out.writeByte(if (level) 1 else 0); out.flush()
            if (received == 0 || differed == level || news) changed(0)
            return false
        }
        val snapshot = PeerInventory(store, legacy = true)
        val mine = snapshot.ids
        if (wire.sameInventory(snapshot)) {
            store.confirm(peer, mine, 0); store.heldBack(peer, emptySet())
            out.writeBoolean(true); out.flush(); changed(0); return false
        }
        val theirs = wire.inventory()
        snapshot.send(wire.out)
        val received = if (theirs != mine) wire.pull(store, peer) else 0
        if (received != 0) changed(received)
        if (!pairing.authorized(token)) return false
        store.heldBack(peer, if (theirs != mine) wire.push(store, theirs, legacy = true) else emptySet())
        // An older device sends no receipt, so only what it listed itself is known to be there.
        store.confirm(peer, mine intersect theirs, received)
        out.writeBoolean(true)
        out.flush()
        if (received == 0) changed(0)
        return false
    }
    override fun close() {
        heartbeat.cancel(false)
        subscription.close(); relayed.close()
        server.close()
        watchers.forEach(::drop)
        active.forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }
}
private class Pinned(private val pin: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException()
        leaf.checkValidity()
        if (!matches(pin, fingerprint(leaf))) throw CertificateException("Mac fingerprint changed")
    }
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) { throw CertificateException() }
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
}

/** The Mac runs a release from before page names. Ordinary notes still sync with it. */
class OlderHost : IOException("The Mac runs an older Folio")

/**
 * The tablet's side of a link to one Mac. `peer` is the store's name for that Mac: deliveries and
 * receipts are kept per Mac, so a tablet paired with two Macs keeps both up to date independently.
 */
class Peer(private val endpoint: Endpoint, private val peer: String = MAC) : Closeable {
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    /** Set by sync when the Mac only speaks the older protocol. */
    @Volatile var olderHost = false
        private set
    private fun <T> connect(command: Int, magic: String = MAGIC, deadline: Boolean = true, extra: String? = null, body: (Wire) -> T): T {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(Pinned(endpoint.pin)), null)
        return (context.socketFactory.createSocket() as SSLSocket).use { client ->
            socket = client
            check(!closed)
            val session = {
                client.enabledProtocols = arrayOf("TLSv1.3")
                // Whatever answers at this address has a few seconds to show it is the paired Mac.
                client.soTimeout = Patience.hello
                client.connect(InetSocketAddress(endpoint.host, endpoint.port), Patience.connect)
                client.startHandshake()
                val wire = Wire(client)
                wire.out.writeUTF(magic)
                wire.out.writeByte(command)
                wire.out.writeUTF(endpoint.credential)
                if (extra != null) wire.out.writeUTF(extra)
                wire.out.flush()
                // A release that does not know this protocol hangs up here without a word.
                val allowed = try { wire.input.readBoolean() } catch (e: IOException) {
                    if (magic == MAGIC && command != PAIR) throw OlderHost() else throw e
                }
                if (!allowed) throw AccessDenied()
                client.soTimeout = if (deadline) Patience.read else Patience.watch
                body(wire)
            }
            if (deadline) client.bounded(session) else session()
        }
    }
    /** Accepts the invitation in `endpoint.credential`, telling the Mac this device's name. */
    fun pair(name: String? = null): Endpoint {
        val accepted = { wire: Wire -> Endpoint(endpoint.host, endpoint.port, endpoint.pin, wire.input.readUTF()) }
        if (name == null) return connect(PAIR, OLDER, body = accepted)
        // A Mac from before named devices does not answer the current protocol; it pairs the older way.
        return try { connect(PAIR, MAGIC, extra = deviceName(name), body = accepted) }
        catch (e: AccessDenied) { throw e }
        catch (_: IOException) { connect(PAIR, OLDER, body = accepted) }
    }
    fun ask(request: Request, emit: (String) -> Unit): Answer = connect(ASK, OLDER) { wire ->
        request.validate()
        require(request.provider != Provider.MOCK && !request.localOnly && request.maxTokens <= 512)
        val payload = Json.encodeToString(Request.serializer(), request).toByteArray()
        wire.out.writeInt(payload.size)
        wire.out.write(payload)
        wire.out.flush()
        val result = StringBuilder()
        while (true) {
            val n = wire.input.readInt()
            if (n == 0) break
            require(n in 1..256000)
            val chunk = ByteArray(n).also(wire.input::readFully).decodeToString()
            require(result.length + chunk.length <= 64000)
            result.append(chunk)
            if (request.evidence.isEmpty()) emit(chunk)
        }
        fun number() = wire.input.readInt().takeIf { it >= 0 }
        val text = result.toString()
        val citations = verify(text, request.evidence)
        if (request.evidence.isNotEmpty()) emit(text)
        Answer(text, Usage(number(), number()), citations)
    }
    fun sync(store: Store, onIncoming: (Int) -> Unit = {}): Int {
        if (store.peerState(peer) == null) store.registerPeer(peer)
        if (!olderHost) try { return exchange(store, false, onIncoming) } catch (_: OlderHost) { /* try its protocol */ }
        // Only a completed older exchange proves the Mac is older and not merely unreachable.
        return exchange(store, true, onIncoming).also { olderHost = true }
    }

    internal fun exchange(store: Store, legacy: Boolean, onIncoming: (Int) -> Unit = {}): Int =
        connect(SYNC, if (legacy) OLDER else MAGIC) { wire -> if (legacy) older(wire, store, onIncoming) else current(wire, store, onIncoming) }

    private fun current(wire: Wire, store: Store, onIncoming: (Int) -> Unit): Int {
        val epoch = store.privacyEpoch
        val (brief, before) = store.snapshot(peer)
        val state = store.peerState(peer)
        val digest = brief.digest()
        wire.out.write(digest); wire.out.flush()
        val theirDigest = ByteArray(32).also(wire.input::readFully)
        if (theirDigest.contentEquals(digest)) {
            check(wire.input.readBoolean())
            store.confirm(peer, before.ids, 0); store.heldBack(peer, emptySet())
            store.flag(COMPARE_ALL + peer, false); store.flag(UNLEVEL + peer, false)
            return 0
        }
        val offered = wire.input.readUnsignedByte() == 1
        val fast = offered && !brief.missing && before.entries.size <= QUICK_LIMIT && (state?.confirmed ?: 0) > 0 &&
            !store.flag(COMPARE_ALL + peer)
        // Cleared only when this exchange ends with the two level. See the same line on the Mac's side.
        store.flag(COMPARE_ALL + peer, true)
        wire.out.writeByte(if (fast) 1 else 0)
        val all = if (fast) null else PeerInventory(store)
        if (all != null) all.send(wire.out) else wire.list(before.ids + brief.present + brief.partial)
        val theirs = wire.inventory()
        check(store.privacyEpoch == epoch) { "Privacy changed during sync. Retry." }
        val held = if (fast) wire.pushOwed(store, before, theirs) else wire.push(store, theirs)
        val n = wire.pull(store, peer)
        // The import above is durable. Say so, and what this device now holds, so the Mac can count its
        // changes as received and both can tell whether they are level.
        wire.out.writeByte(1); wire.out.write(store.brief().level()); wire.out.flush()
        if (n != 0) onIncoming(n)
        // The Mac imports before it answers, so this answer is its receipt for what was pushed.
        check(wire.input.readBoolean())
        val level = wire.input.readUnsignedByte() == 1
        store.flag(UNLEVEL + peer, !level)
        store.heldBack(peer, held)
        store.confirm(peer, (all?.ids ?: before.ids) - held, n)
        store.flag(COMPARE_ALL + peer, !level)
        return n
    }

    private fun older(wire: Wire, store: Store, onIncoming: (Int) -> Unit): Int {
        val snapshot = PeerInventory(store, true)
        val mine = snapshot.ids
        if (wire.sameInventory(snapshot)) {
            check(wire.input.readBoolean())
            store.confirm(peer, mine, 0); store.heldBack(peer, emptySet())
            return 0
        }
        snapshot.send(wire.out)
        val theirs = wire.inventory()
        var n = 0
        if (theirs != mine) {
            store.heldBack(peer, wire.push(store, theirs, true))
            n = wire.pull(store, peer)
            if (n != 0) onIncoming(n)
        }
        check(wire.input.readBoolean())
        store.confirm(peer, mine intersect theirs, n)
        return n
    }

    /** Stays connected and calls `notice` whenever the Mac has something new. Returns when the link ends. */
    fun watch(connected: () -> Unit = {}, notice: () -> Unit) {
        connect(WATCH, deadline = false) { wire ->
            connected()
            while (true) {
                val code = wire.input.read()
                if (code < 0) throw EOFException()
                if (code == NOTICE) notice()
            }
        }
    }
    override fun close() { closed = true; socket?.close() }
}
