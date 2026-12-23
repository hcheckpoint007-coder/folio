package folio

import folio.transport.*
import java.io.File
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/** A paired Mac and tablet over real pinned TLS on this machine. */
internal class Desk(home: File, port: Int = 0) : AutoCloseable {
    val cert: HeldCertificate = HeldCertificate.Builder().commonName("Folio").build()
    val context = HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext()
    val mac = Store(File(home, "mac"))
    val tab = Store(File(home, "tab"))
    val desk = Pairing({})
    val loop: InetAddress = InetAddress.getByName("127.0.0.1")
    val arrivedOnMac = CopyOnWriteArrayList<Int>()
    var host = Host(context, loop, port, desk, mac) { arrivedOnMac.add(it) }
    val endpoint: Endpoint = Peer(Endpoint("127.0.0.1", host.port, fingerprint(cert.certificate), desk.invite())).pair()
    fun restartHost(port: Int = 0) { host.close(); host = Host(context, loop, port, desk, mac) { arrivedOnMac.add(it) } }
    override fun close() { host.close(); mac.close(); tab.close() }
}

internal fun until(limit: Long = 10_000, what: String, test: () -> Boolean) = until(limit, { what }, test)
internal fun until(limit: Long = 10_000, what: () -> String = { "condition" }, test: () -> Boolean) {
    val end = System.nanoTime() + limit * 1_000_000
    while (!test()) {
        check(System.nanoTime() < end) { "Timed out waiting for ${what()}" }
        Thread.sleep(5)
    }
}

internal fun List<Long>.percentile(p: Double) = sorted()[((size - 1) * p).toInt()]

class LiveSyncTest {
    @Test fun editsTravelBothWaysWithoutAnyoneAskingAndTheStatusOnlyCountsConfirmedReceipt() = profiles { home ->
        Desk(home).use { pair ->
            val statuses = CopyOnWriteArrayList<SyncStatus>()
            val seenOnTab = ConcurrentHashMap<String, Long>()
            SyncCoordinator(pair.tab, { pair.endpoint }, status = { statuses.add(it) }, quiet = 50, longest = 400).use { sync ->
                sync.wake(urgent = true)
                until(what = { "the first exchange and the notice channel: $statuses" }) { sync.latest.link == Link.SYNCED && sync.latest.listening }
                assertEquals(1, pair.host.listening)

                // Tablet to Mac: nothing but the save itself starts the exchange.
                val up = ArrayList<Long>()
                var note = Doc(id = "shared", title = "Shared", pages = 2)
                var base: Doc? = null
                repeat(100) { i ->
                    note = note.copy(strokes = note.strokes + Stroke(id = "t$i", page = i % 2, order = i.toLong()))
                    val started = System.nanoTime()
                    if (base == null) pair.tab.save(note) else pair.tab.save(note, base!!)
                    base = note
                    until(what = "tablet stroke $i on the Mac") { pair.mac.get("shared")?.strokes?.any { it.id == "t$i" } == true }
                    up.add((System.nanoTime() - started) / 1_000_000)
                }
                until(what = "receipt from the Mac") { pair.tab.peerState(MAC)!!.pending == 0 }
                assertTrue(pair.tab.peerState(MAC)!!.confirmed > 0)

                // Mac to tablet: the Mac cannot call the tablet, so it sends a notice on the open channel.
                val down = ArrayList<Long>()
                repeat(100) { i ->
                    val current = pair.mac.get("shared")!!
                    val started = System.nanoTime()
                    pair.mac.save(current.copy(text = current.text + "Line $i from the Mac\n"), current)
                    assertTrue(pair.mac.peerState(TABLET)!!.pending >= 1, "A local save is never counted as received")
                    until(what = "Mac line $i on the tablet") { pair.tab.get("shared")?.text?.contains("Line $i from") == true }
                    down.add((System.nanoTime() - started) / 1_000_000)
                }
                until(what = "receipt from the tablet") { pair.mac.peerState(TABLET)!!.pending == 0 }
                val a = pair.mac.get("shared")!!
                assertEquals(a, pair.tab.get("shared"))
                assertEquals(100, a.strokes.size)
                assertEquals(100, a.text.lines().count { it.isNotEmpty() })
                assertTrue(pair.mac.conflicts().isEmpty() && pair.tab.conflicts().isEmpty())
                assertTrue(statuses.any { it.link == Link.SYNCING })
                // The Mac has the receipt a moment before the tablet has finished that exchange and says so.
                until(what = { "the tablet to say that all is synced: ${statuses.takeLast(3)}" }) { statuses.last().link == Link.SYNCED }
                println("LIVE SYNC tablet to Mac ms: median ${up.percentile(0.5)}, p95 ${up.percentile(0.95)}, max ${up.max()}")
                println("LIVE SYNC Mac to tablet ms: median ${down.percentile(0.5)}, p95 ${down.percentile(0.95)}, max ${down.max()}")
                seenOnTab.clear()
            }
        }
    }

    @Test fun withTheTimingTheAppsUseAChangeIsOnTheOtherDeviceWellInsideTwoSeconds() = profiles { home ->
        Desk(home).use { pair ->
            // The defaults: wait 300 ms for writing to pause, never more than 2 s.
            SyncCoordinator(pair.tab, { pair.endpoint }).use { sync ->
                sync.wake(urgent = true)
                until(what = { "the notice channel: ${sync.latest}" }) { sync.latest.link == Link.SYNCED && sync.latest.listening }
                pair.tab.save(Doc(id = "n", pages = 1))
                until(what = "the note on the Mac") { pair.mac.get("n") != null }
                val up = ArrayList<Long>()
                val down = ArrayList<Long>()
                repeat(25) { i ->
                    val mine = pair.tab.get("n")!!
                    var started = System.nanoTime()
                    pair.tab.save(mine.copy(strokes = mine.strokes + Stroke(id = "s$i", order = i.toLong())), mine)
                    until(what = "stroke $i on the Mac") { pair.mac.get("n")!!.strokes.any { it.id == "s$i" } }
                    up.add((System.nanoTime() - started) / 1_000_000)
                    val theirs = pair.mac.get("n")!!
                    started = System.nanoTime()
                    pair.mac.save(theirs.copy(text = theirs.text + "Line $i\n"), theirs)
                    until(what = "line $i on the tablet") { pair.tab.get("n")!!.text.contains("Line $i\n") }
                    down.add((System.nanoTime() - started) / 1_000_000)
                }
                println("LIVE SYNC app timing, tablet to Mac ms: median ${up.percentile(0.5)}, p95 ${up.percentile(0.95)}, max ${up.max()}")
                println("LIVE SYNC app timing, Mac to tablet ms: median ${down.percentile(0.5)}, p95 ${down.percentile(0.95)}, max ${down.max()}")
                assertTrue(up.percentile(0.95) < 2_000 && down.percentile(0.95) < 2_000)
                // Continuous writing is sent at least every two seconds, not only when the pen rests.
                val started = System.nanoTime()
                var seen = -1L
                var note = pair.tab.get("n")!!
                var i = 0
                while (System.nanoTime() - started < 5_000_000_000) {
                    val next = note.copy(strokes = note.strokes + Stroke(id = "c$i", order = 1_000L + i))
                    pair.tab.save(next, note); note = next; i++
                    if (seen < 0 && pair.mac.get("n")!!.strokes.any { it.id.startsWith("c") }) seen = (System.nanoTime() - started) / 1_000_000
                    Thread.sleep(100)
                }
                assertTrue(seen in 0..3_000, "Writing without a pause reached the Mac after $seen ms")
                println("LIVE SYNC continuous writing first reached the Mac after ms: $seen")
            }
        }
    }

    @Test fun aBackupOpensAsACompleteLibraryIncludingPrivateNotesAndPdfs() = profiles { home ->
        val folder = File(home, "kept")
        val original = Store(File(home, "live")).use { store ->
            store.sample()
            store.save(Doc(id = "private", title = "Only here", localOnly = true, text = "Not for sync"))
            val first = Backups.write(store, folder, keep = 2, now = 1_000_000)
            Backups.write(store, folder, keep = 2, now = 2_000_000)
            val newest = Backups.write(store, folder, keep = 2, now = 3_000_000)
            assertEquals(2, Backups.list(folder).size)
            assertTrue(!first.exists() && newest.isFile)
            store.list(includeDeleted = true).associateBy { it.id } to newest
        }
        val restored = File(home, "restored")
        assertTrue(Backups.restore(original.second, restored) > 0)
        Store(restored).use { store ->
            assertEquals(original.first, store.list(includeDeleted = true).associateBy { it.id })
            val paper = assertNotNull(store.get("sample-paper"))
            assertTrue(store.blob(paper.pdfHash!!).isFile)
            assertEquals("Not for sync", store.get("private")!!.text)
        }
    }
}
