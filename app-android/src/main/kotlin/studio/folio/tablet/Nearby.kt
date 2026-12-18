package studio.folio.tablet

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.net.InetSocketAddress

/**
 * Finds Folio on Macs in the same local network (`_folio._tcp.`) so sync can follow a Mac whose address
 * changed. A found service is only a place to try: the sync coordinator still requires the pinned
 * certificate and the saved credential there. Start and stop on the main thread; every callback is
 * brought to the main thread, and results are read from any thread through [addresses].
 */
internal class Nearby(context: Context, private val found: () -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val places = HashMap<String, List<InetSocketAddress>>()
    private val watchers = HashMap<String, Any>()
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null
    private var generation = 0

    /** What was found, for the sync thread. */
    @Volatile var addresses: List<InetSocketAddress> = emptyList()
        private set

    val running get() = listener != null

    fun start() {
        if (listener != null || nsd == null) return
        val token = ++generation
        val next = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = later(token) { listener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = later(token) { resolve(info) }
            override fun onServiceLost(info: NsdServiceInfo) = later(token) { forget(info.serviceName) }
        }
        listener = next
        try { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, next) }
        catch (_: RuntimeException) { listener = null }
    }

    fun stop() {
        generation++
        listener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        listener = null
        if (Build.VERSION.SDK_INT >= 34) for (name in watchers.keys.toList()) unwatch(name)
        watchers.clear()
        waiting.clear()
        resolving = false
        places.clear()
        addresses = emptyList()
    }

    private fun later(token: Int, task: () -> Unit) {
        main.post { if (token == generation && listener != null) task() }
    }

    private fun resolve(info: NsdServiceInfo) {
        val name = info.serviceName ?: return
        if (Build.VERSION.SDK_INT >= 34) watch(name, info)
        else if (waiting.none { it.serviceName == name } && waiting.size < 16) { waiting.addLast(info); resolveNext() }
    }

    private fun place(name: String, result: List<InetSocketAddress>) {
        val before = addresses
        if (result.isEmpty()) places.remove(name) else places[name] = result
        addresses = mergeNearby(places.values)
        if (addresses.any { it !in before }) found()
    }

    private fun forget(name: String) {
        if (Build.VERSION.SDK_INT >= 34) unwatch(name)
        waiting.removeAll { it.serviceName == name }
        places.remove(name)
        addresses = mergeNearby(places.values)
    }

    @RequiresApi(34)
    private fun watch(name: String, info: NsdServiceInfo) {
        if (name in watchers || watchers.size >= 16) return
        val token = generation
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = later(token) { watchers.remove(name) }
            override fun onServiceUpdated(info: NsdServiceInfo) {
                val result = nearbyAddresses(info.hostAddresses, info.port)
                later(token) { place(name, result) }
            }
            override fun onServiceLost() = later(token) { places.remove(name); addresses = mergeNearby(places.values) }
            override fun onServiceInfoCallbackUnregistered() {}
        }
        watchers[name] = callback
        try { nsd!!.registerServiceInfoCallback(info, { main.post(it) }, callback) }
        catch (_: RuntimeException) { watchers.remove(name) }
    }

    @RequiresApi(34)
    private fun unwatch(name: String) {
        val callback = watchers.remove(name) as? NsdManager.ServiceInfoCallback ?: return
        runCatching { nsd?.unregisterServiceInfoCallback(callback) }
    }

    // Before Android 14 a resolve reports once and only one may run at a time.
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || Build.VERSION.SDK_INT >= 34) return
        val info = waiting.removeFirstOrNull() ?: return
        val token = generation
        resolving = true
        val done = { task: () -> Unit -> later(token) { resolving = false; task(); resolveNext() } }
        try {
            nsd!!.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done {}
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val result = nearbyAddresses(listOf(serviceInfo.host), serviceInfo.port)
                    done { place(info.serviceName, result) }
                }
            })
        } catch (_: RuntimeException) { resolving = false }
    }

    private companion object { const val SERVICE = "_folio._tcp." }
}
