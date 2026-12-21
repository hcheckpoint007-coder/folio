package studio.folio.desktop

import folio.Store
import folio.transport.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.Closeable
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.time.LocalTime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Where the pairing secret is kept. The Keychain in the app; tests pass one that stays in memory. */
internal interface Secrets { fun read(delete: Boolean = false): String?; fun add(value: String) }

/**
 * Tablet pairing for the native app, on the same protocol and port as the Swing app.
 * It keeps its credential under its own Keychain service, so a preview library never
 * reads or revokes the pairing of the installed Folio. Nothing listens until the
 * person creates an invitation or this library was paired before. A pause stops listening
 * without forgetting the tablet, and is remembered next to the `paired` marker.
 */
internal class LocalLink(
    private val store: Store, private val port: Int = PORT,
    secrets: Secrets? = null, private val changed: (Int) -> Unit
) : Closeable {
    private val io = Executors.newSingleThreadScheduledExecutor { Thread(it, "Folio pairing").apply { isDaemon = true } }
    private val vault: Secrets = secrets ?: Vault(store.device, "studio.folio.mac.preview.pair").let { v -> object : Secrets {
        override fun read(delete: Boolean) = v.read(delete)
        override fun add(value: String) = v.add(value)
    } }
    private val marker = File(store.root, "paired")
    private val pausedMarker = File(store.root, "paused")
    private var identity: HeldCertificate? = null
    private var pairing: Pairing? = null
    private var host: Host? = null
    @Volatile var status = "Off. Nothing is shared."
        private set
    @Volatile var invitation: String? = null
        private set
    /** Paired, also while paused: the tablet is remembered until the person disconnects it. */
    val paired @Synchronized get() = pairing?.paired() ?: marker.isFile
    val listening @Synchronized get() = host != null
    val paused get() = pausedMarker.isFile
    /** Paired devices holding the notice channel open right now. */
    val watchers @Synchronized get() = host?.listening ?: 0
    /** The port the link listens on, or 0 while it does not. */
    val boundPort @Synchronized get() = host?.port ?: 0

    init {
        if (marker.isFile) io.execute {
            if (paused) status = "Paused. The tablet will not sync until you resume."
            else runCatching { start(restore = true) }.onFailure { status = "Could not start. Check that port $port is free." }
            changed(0)
        }
    }

    @Synchronized private fun start(restore: Boolean = false) {
        if (host != null) return
        val saved = if (marker.exists()) vault.read() else null
        if (restore && saved == null) { status = "Pairing is unavailable. Disconnect and connect again."; return }
        val cert = identity ?: if (saved != null) HeldCertificate.decode(saved.substringAfter('\n'))
            else HeldCertificate.Builder().commonName("Folio").duration(3650, TimeUnit.DAYS).build()
        identity = cert
        val pair = pairing ?: Pairing({ token ->
            if (token == null) { vault.read(delete = true); marker.delete() }
            else {
                vault.add(token + "\n" + cert.certificatePem() + cert.privateKeyPkcs8Pem())
                try { marker.writeText("Folio 1") } catch (e: Exception) { vault.read(delete = true); throw e }
            }
        }, saved?.substringBefore('\n'))
        pairing = pair
        val ssl = HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext()
        host = Host(ssl, InetAddress.getByName("0.0.0.0"), port, pair, store) { changes ->
            invitation = null
            status = if (store.deferredSyncChanges() > 0) "Connected. Some private edits stayed on the tablet."
                else "Tablet connected at " + LocalTime.now().withNano(0).withSecond(0)
            changed(changes)
        }.also { h -> h.onListeners = { changed(0) } }
        status = if (pair.paired()) "Paired. Waiting for the tablet." else "Ready to pair"
    }

    @Synchronized fun invite(address: String) {
        // Creating an invitation is a clear request to listen again.
        pausedMarker.delete()
        try { start() } catch (_: java.net.BindException) { throw Refused("Another app is using port $port. Quit the other Folio and try again.") }
        val p = pairing!!
        // Another device can be added at any time: each gets its own credential.
        val value = try { Endpoint(address, host!!.port, fingerprint(identity!!.certificate), p.invite()).encode() }
            catch (_: Exception) { stop(); throw Refused("Enter this Mac's local IPv4 address.") }
        invitation = value
        status = "Invitation ready. It works once and expires in five minutes."
        io.schedule({ synchronized(this) {
            if (p === pairing && p.expire()) {
                // Keep listening for devices that are already paired.
                if (!p.paired()) stop()
                invitation = null; status = "The invitation expired. Create another to pair."
            }
        }; changed(0) }, 5, TimeUnit.MINUTES)
    }

    /** Stops listening and remembers that choice. The tablet stays paired. */
    @Synchronized fun pause() {
        if (!paired) throw Refused("There is no tablet to pause.")
        pausedMarker.writeText("Folio 1")
        stop(); invitation = null
        status = "Paused. The tablet will not sync until you resume."
    }
    @Synchronized fun resume() {
        pausedMarker.delete()
        if (!paired) return
        try { start(restore = pairing == null) } catch (_: java.net.BindException) {
            status = "Could not start. Check that port $port is free."
            throw Refused("Another app is using port $port. Quit the other Folio and try again.")
        }
    }
    /** Asks a listening tablet to sync now. Nothing happens when none is listening. */
    @Synchronized fun nudge() { host?.nudge() }

    /** The paired devices, oldest first. Empty before the pairing has been read. */
    @Synchronized fun devices(): List<PairedDevice> = pairing?.devices().orEmpty()
    /** The store names whose deliveries make up this Mac's sync status. */
    @Synchronized fun peers(): List<String> = pairing?.devices()?.map { it.peer } ?: if (marker.isFile) listOf(TABLET) else emptyList()

    /** Revokes one device. The others stay paired and keep syncing. */
    @Synchronized fun revoke(id: String) {
        val p = pairing ?: throw Refused("Start sharing first.")
        val gone = p.revoke(id) ?: throw Refused("That device is no longer paired.")
        // What was waiting for it would otherwise be counted as waiting for ever.
        store.forgetPeer(gone.peer)
        host?.nudge()
        if (!p.paired()) revoke() else status = "${gone.name} can no longer connect. Other devices stay paired."
    }
    @Synchronized fun rename(id: String, name: String) {
        val p = pairing ?: throw Refused("Start sharing first.")
        if (!p.rename(id, name)) throw Refused("That device is no longer paired.")
    }

    @Synchronized fun revoke() {
        stop()
        val peers = peers()
        if (pairing != null) pairing?.revoke() else if (marker.exists()) { vault.read(delete = true); marker.delete() }
        pairing = null; identity = null; invitation = null
        pausedMarker.delete()
        // What was waiting for these devices would otherwise be counted as waiting for ever.
        for (peer in peers + TABLET) store.forgetPeer(peer)
        status = "Off. No device can connect."
    }
    private fun stop() { host?.let { it.onListeners = null; it.close() }; host = null }
    fun addresses(): List<String> = NetworkInterface.getNetworkInterfaces().toList().sortedBy { it.name != "en0" }
        .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { it.hostAddress }

    /** Runs `task` every `seconds` on the pairing thread until closed. */
    fun every(seconds: Long, task: () -> Unit) {
        io.scheduleWithFixedDelay({ runCatching(task) }, seconds, seconds, TimeUnit.SECONDS)
    }

    @Synchronized override fun close() { io.shutdownNow(); stop() }
    companion object { const val PORT = 48528 }
}
