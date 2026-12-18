package folio

import folio.transport.MAC
import folio.transport.Peer
import folio.transport.TABLET
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/** Size checks. They take minutes and gigabytes, so they run only when asked: FOLIO_SCALE_TEST=1. */
class SyncScaleTest {
    @Test fun tenThousandNotes() = profiles { home ->
        assumeTrue(System.getenv("FOLIO_SCALE_TEST") == "1")
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            var t = System.nanoTime()
            fun lap(): Long { val now = System.nanoTime(); return ((now - t) / 1_000_000).also { t = now } }
            repeat(10_000) { pair.mac.save(Doc(id = "n$it", title = "Note $it", text = "Body of note $it\n" + noise(it, 400))) }
            val write = lap()
            Peer(pair.through(net)).use { assertEquals(10_000, it.sync(pair.tab)) }
            val first = lap()
            val firstBytes = net.up.get() + net.down.get()
            assertEquals(10_000, pair.tab.list().size)
            assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
            net.clear()
            Peer(pair.through(net)).use { assertEquals(0, it.sync(pair.tab)) }
            val idle = lap()
            val idleBytes = net.up.get() + net.down.get()
            net.clear()
            val note = pair.tab.get("n5000")!!
            pair.tab.save(note.copy(strokes = listOf(Stroke(id = "one", order = 1))), note)
            lap()
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            val edit = lap()
            val editBytes = net.up.get() + net.down.get()
            assertEquals(1, pair.mac.get("n5000")!!.strokes.size)
            assertEquals(0, pair.tab.peerState(MAC)!!.pending)
            println("SCALE 10,000 notes: written in $write ms; first sync $first ms, $firstBytes bytes; " +
                "nothing-new check $idle ms, $idleBytes bytes; one stroke $edit ms, $editBytes bytes")
            assertTrue(idleBytes < 20_000)
        } }
    }

    @Test fun aHundredMegabytePdf() = profiles { home ->
        assumeTrue(System.getenv("FOLIO_SCALE_TEST") == "1")
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            val file = File(home, "big.pdf")
            file.outputStream().buffered().use { out -> val r = Random(3); val b = ByteArray(1 shl 20); repeat(100) { r.nextBytes(b); out.write(b) } }
            var t = System.nanoTime()
            fun lap(): Long { val now = System.nanoTime(); return ((now - t) / 1_000_000).also { t = now } }
            val hash = file.inputStream().use { pair.tab.putBlob(it) }
            val add = lap()
            pair.tab.save(Doc(id = "big", kind = Kind.PDF, pdfHash = hash, pages = 900))
            net.cutUpAt = 60_000_000
            runCatching { Peer(pair.through(net)).use { it.sync(pair.tab) } }
            val interrupted = lap()
            val kept = File(pair.mac.root, "partial/$hash").length()
            net.clear()
            val before = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            val resume = lap()
            val after = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            assertEquals(file.length(), pair.mac.blob(hash).length())
            assertContentEquals(file.inputStream().use { java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes()) },
                pair.mac.blob(hash).inputStream().use { java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes()) })
            net.clear()
            val paper = pair.tab.get("big")!!
            pair.tab.save(paper.copy(strokes = listOf(Stroke(id = "mark", page = 450, order = 1))), paper)
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            println("SCALE 100 MB PDF: stored in $add ms; cut at 60 MB after $interrupted ms with $kept bytes kept; " +
                "resume sent ${net.up.get()} bytes... annotation ${net.up.get() + net.down.get()} bytes; resume took $resume ms; " +
                "heap in use before ${before shr 20} MB, after ${after shr 20} MB, max ${Runtime.getRuntime().maxMemory() shr 20} MB")
        } }
    }
}
