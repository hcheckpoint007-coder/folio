package folio

import androidx.sqlite.SQLiteConnection
import folio.transport.Endpoint
import folio.transport.Patience
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

// Test-only access to the single live connection, for genuine SQLite errors and counts.
internal fun Store.db() = Store::class.java.getDeclaredField("db").apply { isAccessible = true }.get(this) as SQLiteConnection
// The store's connection belongs to whichever thread holds the store's lock. A sync host or coordinator
// may be using it on another thread, so tests reach it only through the same lock. Using it
// unlocked corrupts SQLite's heap and crashes the test JVM in native code.
internal fun <T> Store.locked(block: (SQLiteConnection) -> T): T = synchronized(this) { block(db()) }
internal fun Store.revisions() = locked { db -> db.rows("SELECT count(*) FROM journal") { getInt(0) }.single() }
internal fun Store.sound() = locked { db -> db.strings("PRAGMA integrity_check") == listOf("ok") }

/** Text that does not compress or repeat, so a transfer of it is as long as it looks. */
internal fun noise(seed: Int, size: Int): String {
    val random = Random(seed)
    return buildString(size) { repeat(size) { append("abcdefghijklmnopqrstuvwxyz0123456789 "[random.nextInt(37)]) } }
}

/** The network between the tablet and the Mac. It can be cut at a byte, held still, or taken away. */
internal class Proxy(private val target: () -> Int) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    /** Bytes that travelled from the tablet to the Mac, and back. */
    val up = AtomicLong()
    val down = AtomicLong()
    @Volatile var cutUpAt = Long.MAX_VALUE
    @Volatile var cutDownAt = Long.MAX_VALUE
    /** Once this much has come down, the next thing the tablet sends still arrives, and the Mac's reply to it is lost. */
    @Volatile var loseReplyAfterDown = Long.MAX_VALUE
    @Volatile private var losing = false
    /** Connected, but nothing arrives: a Mac that went to sleep. */
    @Volatile var asleep = false
    /** No network at all. */
    @Volatile var away = false
    private val open = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true, name = "Test network") {
            while (!server.isClosed) {
                val near = try { server.accept() } catch (_: Exception) { break }
                if (away) { runCatching { near.close() }; continue }
                val far = try { Socket("127.0.0.1", target()) } catch (_: Exception) { runCatching { near.close() }; continue }
                open.add(near); open.add(far)
                pump(near.getInputStream(), far.getOutputStream(), up, { cutUpAt }, near, far, upward = true)
                pump(far.getInputStream(), near.getOutputStream(), down, { cutDownAt }, near, far, upward = false)
            }
        }
    }

    private fun pump(from: InputStream, to: OutputStream, count: AtomicLong, limit: () -> Long, a: Socket, b: Socket, upward: Boolean) =
        thread(isDaemon = true, name = "Test network pump") {
            val buffer = ByteArray(2048)
            try {
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    while (asleep && !a.isClosed) Thread.sleep(10)
                    if (!upward && losing) { drop(); break }
                    val before = count.get()
                    val allowed = (limit() - before).coerceIn(0, n.toLong()).toInt()
                    count.addAndGet(allowed.toLong())
                    if (allowed > 0) { to.write(buffer, 0, allowed); to.flush() }
                    if (allowed < n) { drop(); break }
                    if (upward && down.get() > loseReplyAfterDown) losing = true
                }
            } catch (_: Exception) { /* cut */ }
            runCatching { a.close() }; runCatching { b.close() }
            open.remove(a); open.remove(b)
        }

    /** Every connection ends now, as when Wi-Fi drops. */
    fun drop() { for (s in open) runCatching { s.close() }; open.clear() }
    fun clear() {
        up.set(0); down.set(0); cutUpAt = Long.MAX_VALUE; cutDownAt = Long.MAX_VALUE; asleep = false; away = false
        loseReplyAfterDown = Long.MAX_VALUE; losing = false
    }
    override fun close() { runCatching { server.close() }; drop() }
}

internal fun Desk.through(proxy: Proxy) = Endpoint("127.0.0.1", proxy.port, endpoint.pin, endpoint.credential)

/** Runs with short waits, so a silent link is noticed in a second instead of a minute. */
internal fun <T> impatient(run: () -> T): T {
    val saved = listOf(Patience.connect, Patience.read, Patience.hello, Patience.watch)
    val beat = Patience.heartbeat
    Patience.connect = 800; Patience.read = 1_500; Patience.hello = 1_500; Patience.watch = 1_500; Patience.heartbeat = 400
    try { return run() } finally {
        Patience.connect = saved[0]; Patience.read = saved[1]; Patience.hello = saved[2]; Patience.watch = saved[3]
        Patience.heartbeat = beat
    }
}

/** The class path of a separate process that can open a library and sync, to be killed without warning. */
internal fun childClassPath(vararg extra: Class<*>): String =
    (listOf(Store::class.java, Unit::class.java, SQLiteConnection::class.java,
        androidx.sqlite.driver.bundled.BundledSQLiteDriver::class.java, kotlinx.serialization.json.Json::class.java,
        kotlinx.serialization.KSerializer::class.java) + extra)
        .map { File(it.protectionDomain.codeSource.location.toURI()) }.distinct().joinToString(File.pathSeparator)
