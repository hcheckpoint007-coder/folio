package folio.transport

import folio.PeerState
import folio.Store
import java.io.Closeable
import java.net.InetSocketAddress
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.random.Random

enum class Link { OFF, SAVED, WAITING, SYNCING, SYNCED, CONFLICT, PAUSED, DENIED }

/**
 * What the person is told about sync. `pending` counts changes made here that the other device has not
 * confirmed. `confirmed` is the last time it confirmed holding everything sent, never the time of a
 * local save. Times are milliseconds since 1970, 0 for never. `noPdf` is true when all that is pending
 * is held back for a PDF missing here: nothing moves until the file is back.
 */
data class SyncStatus(
    val link: Link, val pending: Int = 0, val confirmed: Long = 0, val received: Long = 0,
    val conflicts: Int = 0, val listening: Boolean = false, val older: Boolean = false,
    val attempts: Int = 0, val problem: String = "", val noPdf: Boolean = false
) {
    /** The one line shown in the toolbar. `other` is "Mac" on the tablet and "your tablet" on the Mac. */
    fun label(other: String, clock: (Long) -> String): String = when (link) {
        Link.OFF -> "Saved on this device"
        Link.DENIED -> "Pair again to sync"
        Link.PAUSED -> "Sync paused"
        Link.CONFLICT -> if (conflicts > 1) "Review conflicts" else "Review conflict"
        Link.SYNCING -> if (pending > 0) "Syncing $pending ${if (pending == 1) "change" else "changes"}" else "Syncing"
        Link.WAITING -> if (pending > 0) "$pending ${if (pending == 1) "change" else "changes"} waiting for $other" else "Waiting for $other"
        Link.SAVED -> if (noPdf) "A paper is waiting for its PDF" else "Saved on this device"
        Link.SYNCED -> if (pending == 0 && confirmed > 0) "Synced with $other at ${clock(confirmed)}" else "Saved on this device"
    }
}

/** The status a Mac shows for its paired tablet. The tablet starts every exchange, so the Mac only reports. */
fun hostStatus(store: Store, paired: Boolean, listening: Int, paused: Boolean = false): SyncStatus =
    hostStatus(store, if (paired) listOf(TABLET) else emptyList(), listening, paused)

private const val DAMAGED = "Something in a note is damaged on this device and was not sent. Everything else was. Restore a backup to get the note back whole."
private const val STUCK = "A note is damaged on this device and could not take a change from the other one. Everything else arrived. Restore a backup to get the note back whole."
private const val NO_PDF = "A paper's PDF is missing on this device. Import the PDF again to send the paper."

/**
 * The status a Mac shows across all its paired devices. Nothing is called synced until every device
 * has confirmed everything; the time shown is the oldest of their latest confirmations.
 */
fun hostStatus(store: Store, peers: List<String>, listening: Int, paused: Boolean = false): SyncStatus {
    val states = peers.mapNotNull { store.peerState(it) }
    val state = if (states.isEmpty()) null else PeerState(
        pending = states.maxOf { it.pending },
        confirmed = if (states.any { it.confirmed == 0L }) 0L else states.minOf { it.confirmed },
        received = states.maxOf { it.received })
    val conflicts = store.conflicts().mapTo(hashSetOf()) { it.doc.id }.size
    val held = state != null && state.pending > 0 && peers.all { (store.peerState(it)?.pending ?: 0) == 0 || store.onlyHeldBack(it) }
    // Held back for a PDF that is not here, or because something in this library is damaged. The person can only mend what is named.
    val noPdf = held && peers.any(store::heldForPdf)
    val link = when {
        state == null -> Link.OFF
        paused -> Link.PAUSED
        conflicts > 0 -> Link.CONFLICT
        // Neither on its way nor synced, however long the file stays away.
        held -> Link.SAVED
        state.pending > 0 -> if (listening > 0) Link.SYNCING else Link.WAITING
        state.confirmed == 0L -> Link.WAITING
        // Everything was delivered, yet some device does not hold it all. That is never called synced.
        peers.any { store.peerState(it) != null && store.flag(UNLEVEL + it) } -> Link.SAVED
        else -> Link.SYNCED
    }
    return SyncStatus(link, state?.pending ?: 0, state?.confirmed ?: 0, state?.received ?: 0, conflicts, listening > 0,
        problem = if (link != Link.SAVED) "" else if (held) (if (noPdf) NO_PDF else DAMAGED) else if (store.asideSyncChanges() > 0) STUCK else "", noPdf = link == Link.SAVED && held && noPdf)
}

/**
 * One per library on the device that starts exchanges (the tablet). It syncs shortly after a local
 * change, when asked, when the Mac says it has something new, and again after a failure with a growing
 * pause. Nothing here runs on the thread that saves or draws.
 */
class SyncCoordinator(
    private val store: Store,
    private val endpoint: () -> Endpoint?,
    private val nearby: () -> List<InetSocketAddress> = { emptyList() },
    private val relocated: (Endpoint) -> Unit = {},
    private val incoming: (Int) -> Unit = {},
    private val status: (SyncStatus) -> Unit = {},
    private val quiet: Long = 300,
    private val longest: Long = 2_000,
    private val retryCap: Long = 300_000,
    private val connect: ((Endpoint) -> Peer)? = null,
    /** The store's name for the Mac this coordinator syncs with. One coordinator per Mac. */
    private val peer: String = MAC
) : Closeable {
    private val open: (Endpoint) -> Peer = connect ?: { Peer(it, peer) }
    private val worker = ScheduledThreadPoolExecutor(1) { Thread(it, "Folio sync").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private val lock = Any()
    private var planned: ScheduledFuture<*>? = null
    private var plannedAt = 0L
    private var firstWake = 0L
    @Volatile private var attempts = 0
    @Volatile private var started = 0L
    private var followUps = 0
    private var running = false
    private var again = false
    private var watcher: Thread? = null
    private var watching: Peer? = null
    @Volatile private var current: Peer? = null
    @Volatile private var closed = false
    @Volatile private var paused = false
    @Volatile private var denied = false
    @Volatile private var listening = false
    @Volatile private var older = false
    @Volatile private var link = Link.OFF
    @Volatile private var problem = ""
    private val subscription = store.onLocalChange { wake() }
    /** A change from another Mac has to go on to this one. What this Mac sent itself is no reason to call it. */
    private val relayed = store.onRelayed { from -> if (from != peer) wake() }

    /** The last status given to `status`. */
    @Volatile var latest = SyncStatus(Link.OFF)
        private set

    private fun publish(next: Link = link, why: String = problem) {
        link = next
        problem = why
        val state = runCatching { store.peerState(peer) }.getOrNull()
        val conflicts = runCatching { store.conflicts().mapTo(hashSetOf()) { it.doc.id }.size }.getOrDefault(0)
        // The Mac took the exchange but does not hold the same changes, for a reason it does not give. Say no more than that.
        val differs = next == Link.SYNCED && !older && runCatching { store.flag(UNLEVEL + peer) }.getOrDefault(false)
        val held = next == Link.SYNCED && conflicts == 0 && runCatching { store.onlyHeldBack(peer) }.getOrDefault(false)
        val noPdf = held && runCatching { store.heldForPdf(peer) }.getOrDefault(true)
        val shown = if (next == Link.SYNCED && conflicts > 0) Link.CONFLICT else if (differs || held) Link.SAVED else next
        latest = SyncStatus(shown, state?.pending ?: 0, state?.confirmed ?: 0, state?.received ?: 0, conflicts,
            listening, older, attempts, if (held && why.isEmpty()) (if (noPdf) NO_PDF else DAMAGED) else if (differs && why.isEmpty() && runCatching { store.asideSyncChanges() }.getOrDefault(0) > 0) STUCK else if (differs && why.isEmpty()) "The Mac and this device do not hold all the same changes." else why, noPdf)
        runCatching { status(latest) }
    }

    /** Something changed or might have: a local save, the app coming forward, the network returning, a Mac found nearby. */
    fun wake(urgent: Boolean = false) {
        if (closed) return
        val seen: Long
        synchronized(lock) {
            // A change made while an exchange is under way is picked up by one more exchange after it.
            if (running) { again = true; return }
            val now = System.nanoTime() / 1_000_000
            val existing = planned?.takeUnless { it.isDone }
            if (existing == null) firstWake = now
            // While the Mac cannot be reached, another stroke is no reason to try sooner. The network
            // returning, the Mac being found, or the person asking is: those arrive as urgent.
            if (!urgent && attempts > 0 && existing != null) { worker.execute { publish() }; return }
            val due = if (urgent) now else minOf(now + quiet, firstWake + longest)
            // A retry planned for later gives way to a fresh reason to sync. A sooner run stays.
            if (existing == null || plannedAt > due) {
                existing?.cancel(false)
                plannedAt = due
                planned = worker.schedule({ runCatching { run() } }, maxOf(0, due - now), TimeUnit.MILLISECONDS)
            }
            seen = started
        }
        // Queued behind any exchange that is due now, and dropped if one has started since: a finished
        // exchange must never be followed by a stale "saved, not yet synced".
        worker.execute {
            if (started == seen && (link == Link.SYNCED || link == Link.CONFLICT || link == Link.OFF && endpoint() != null)) publish(Link.SAVED)
        }
    }

    /** The person asked. Skips the pause after a failure. A refused pairing still needs `reauthorized`. */
    fun syncNow() { attempts = 0; wake(urgent = true) }
    fun pause() { paused = true; stopWatching(); worker.execute { publish(Link.PAUSED) } }
    fun resume() { paused = false; syncNow() }
    /** Call after a new pairing replaced a refused one, or when pairing was removed. */
    fun reauthorized() { denied = false; older = false; attempts = 0; stopWatching(); wake(urgent = true) }

    private fun retryLater() {
        attempts = minOf(attempts + 1, 30)
        val base = minOf(retryCap, 1_000L shl minOf(attempts - 1, 16))
        val delay = (base * Random.nextDouble(0.8, 1.2)).toLong()
        synchronized(lock) {
            planned?.cancel(false)
            plannedAt = System.nanoTime() / 1_000_000 + delay
            planned = worker.schedule({ runCatching { run() } }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private fun run() {
        // This run is no longer planned: a wake that arrives from here on must plan a new one.
        synchronized(lock) { running = true; planned = null; started++ }
        try { attempt() } finally {
            val more = synchronized(lock) { running = false; again.also { again = false } }
            if (more) wake()
        }
    }

    private fun attempt() {
        if (closed) return
        val saved = endpoint() ?: run { stopWatching(); return publish(Link.OFF, "") }
        if (paused) return publish(Link.PAUSED)
        if (denied) return publish(Link.DENIED)
        publish(Link.SYNCING, "")
        val places = listOf(saved) + nearby().filter { it.hostString != saved.host || it.port != saved.port }
            .mapNotNull { runCatching { Endpoint(it.hostString, it.port, saved.pin, saved.credential) }.getOrNull() }
        var failure: Exception? = null
        for (place in places) {
            if (closed || paused) return
            try {
                val unsettled = runCatching { store.flag(COMPARE_ALL + peer) }.getOrDefault(false)
                val peerLink = open(place)
                current = peerLink
                peerLink.use { it.sync(store) { n -> runCatching { incoming(n) } } }
                older = peerLink.olderHost
                // The Mac proved itself with its certificate and accepted this tablet's credential,
                // so the address it answered at is only where it is today.
                if (place !== saved) runCatching { relocated(place) }
                attempts = 0
                // An import can merge the two sides into a change of its own. Hand that over without
                // waiting for the next stroke. Bounded, so a change the Mac cannot take never spins.
                // The same when a quick exchange found the two unequal: the next one compares everything.
                // One that already compared everything is not repeated.
                // Nor is one that left only papers without their PDF.
                val owed = !older && ((runCatching { store.peerState(peer)?.pending }.getOrNull() ?: 0) > 0 && !runCatching { store.onlyHeldBack(peer) }.getOrDefault(false) ||
                    !unsettled && runCatching { store.flag(COMPARE_ALL + peer) }.getOrDefault(false))
                followUps = if (owed) followUps + 1 else 0
                if (owed && followUps <= 2) synchronized(lock) { again = true }
                publish(Link.SYNCED, if (older) "The Mac runs an older Folio. Notebooks with moved pages wait until it is updated." else "")
                if (older) retryPoll() else watch(place)
                return
            } catch (_: AccessDenied) {
                denied = true
                stopWatching()
                return publish(Link.DENIED, "The Mac no longer accepts this tablet. Pair again.")
            } catch (e: Exception) {
                failure = e
            } finally { current = null }
        }
        publish(Link.WAITING, when (failure) {
            is java.net.SocketTimeoutException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
                "The Mac is not reachable. It may be asleep, paused or on another network."
            is IllegalStateException -> "Sync was interrupted and will be tried again."
            else -> "The connection to the Mac was interrupted."
        })
        retryLater()
    }

    // An older Mac cannot say when it has something new, so ask once a minute while this app is open.
    private fun retryPoll() = synchronized(lock) {
        if (planned == null || planned!!.isDone) {
            plannedAt = System.nanoTime() / 1_000_000 + 60_000
            planned = worker.schedule({ runCatching { run() } }, 60, TimeUnit.SECONDS)
        }
    }

    private fun watch(place: Endpoint) = synchronized(lock) {
        if (closed || paused || watcher?.isAlive == true) return
        val peerLink = open(place)
        watching = peerLink
        watcher = Thread({
            var refused = false
            try {
                peerLink.watch(connected = { listening = true; worker.execute { publish() } }) { wake() }
            } catch (_: AccessDenied) { refused = true } catch (_: Exception) { /* the link ended */ }
            listening = false
            if (closed || paused || watching !== peerLink) return@Thread
            if (refused) { denied = true; worker.execute { publish(Link.DENIED, "The Mac no longer accepts this tablet. Pair again.") } }
            else { worker.execute { publish() }; wake() }
        }, "Folio notices").apply { isDaemon = true; start() }
    }

    private fun stopWatching() = synchronized(lock) {
        val peer = watching
        watching = null
        listening = false
        runCatching { peer?.close() }
    }

    override fun close() {
        closed = true
        subscription.close(); relayed.close()
        stopWatching()
        runCatching { current?.close() }
        worker.shutdownNow()
        // An exchange under way ends moments after its connection closes. Wait for it, so the caller
        // can close the library next without taking it from under an import.
        if (Thread.currentThread().name != "Folio sync") runCatching { worker.awaitTermination(5, TimeUnit.SECONDS) }
    }
}
