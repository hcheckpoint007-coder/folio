package folio

import folio.transport.FolderRelay
import folio.transport.Relay
import folio.transport.RelayKeys
import folio.transport.RelaySync
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SECRET = "kT2vYq8mN4xR7pLc0ZsW5eHb9uJd3fGa6iOy1AtXEVM"
private const val PIN = "482913"

/** Two libraries that share nothing but a folder. They never connect to each other. */
private class Apart(home: File, relayOf: (File) -> Relay = { FolderRelay(it) }) : AutoCloseable {
    val folder = File(home, "shared")
    val relay = relayOf(folder)
    val keys = RelayKeys.derive(SECRET, PIN)
    val mac = Store(File(home, "mac"))
    val tab = Store(File(home, "tab"))
    val fromMac = RelaySync(mac, relay, keys, "mac", "tablet")
    val fromTab = RelaySync(tab, relay, keys, "tablet", "mac")
    fun files() = folder.listFiles().orEmpty().filter { it.isFile }
    override fun close() { mac.close(); tab.close() }
}

class RelayTest {
    @Test fun twoDevicesThatNeverMeetEndUpWithTheSameNotebooks() = profiles { home ->
        Apart(home).use { d ->
            val pdf = Random(3).nextBytes(2_500_000)
            val hash = d.mac.putBlob(pdf.inputStream())
            d.mac.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash, pages = 3))
            repeat(20) { d.mac.save(Doc(id = "m$it", text = "Written on the Mac $it")) }
            repeat(20) { d.tab.save(Doc(id = "t$it", text = "Written on the tablet $it", strokes = listOf(Stroke(id = "s$it", order = 1)))) }
            assertEquals(21, d.fromMac.push()); assertEquals(20, d.fromTab.push())
            assertEquals(21, d.fromTab.pull()); assertEquals(20, d.fromMac.pull())
            assertEquals(d.mac.inventory(), d.tab.inventory())
            assertTrue(pdf.contentEquals(d.tab.blob(hash).readBytes()))
            // Both edit the same note while apart. The usual rules apply once the edits meet.
            val a = d.mac.get("m1")!!; d.mac.save(a.copy(text = a.text + "\nA line from the Mac"), a)
            val b = d.tab.get("m1")!!; d.tab.save(b.copy(strokes = listOf(Stroke(id = "ink", order = 1))), b)
            val annotated = d.tab.get("paper")!!; d.tab.save(annotated.copy(strokes = listOf(Stroke(id = "mark", order = 1, page = 2))), annotated)
            repeat(3) { d.fromMac.sync(); d.fromTab.sync() }
            assertEquals(d.mac.inventory(), d.tab.inventory())
            val merged = d.mac.get("m1")!!
            assertTrue(merged.text.endsWith("A line from the Mac") && merged.strokes.single().id == "ink")
            assertEquals(0, d.mac.conflicts().size)
            assertEquals("mark", d.mac.get("paper")!!.strokes.single().id)
            // Each has told the other how far it has read, so nothing is still owed and read batches are gone.
            assertEquals(0, d.mac.peerState("tablet")!!.pending); assertEquals(0, d.tab.peerState("mac")!!.pending)
            assertEquals(0, d.mac.peerState(RelaySync.RELAY)!!.pending)
            assertEquals(3, d.files().size, "One PDF and the two receipts remain: ${d.files().map { it.length() }}")
            assertTrue(d.mac.sound() && d.tab.sound())
        }
    }

    @Test fun theSharedFolderHoldsNothingAnyoneElseCanRead() = profiles { home ->
        Apart(home).use { d ->
            val pdf = "%PDF-1.7 a private paper ".toByteArray() + ByteArray(300_000) { 'A'.code.toByte() }
            val hash = d.mac.putBlob(pdf.inputStream())
            d.mac.save(Doc(id = "thesis-draft", title = "Confidential title", project = "Thesis", kind = Kind.PDF, pdfHash = hash, pages = 1))
            d.mac.save(Doc(id = "diary", title = "Diary", text = "A very private sentence. ".repeat(200)))
            d.fromMac.push(); d.fromTab.pull(); d.fromTab.push()
            val files = d.files()
            assertEquals(3, files.size)
            // Peer names are looked for as they would appear if leaked ("mac" in quotes): three letters on
            // their own turn up in random ciphertext about once in a few thousand runs.
            for (file in files) {
                assertTrue(Regex("[a-f0-9]{40}").matches(file.name), file.name)
                assertFalse(hash.startsWith(file.name) || file.name in hash)
                val text = String(file.readBytes(), Charsets.ISO_8859_1)
                for (word in listOf("private", "Confidential", "Thesis", "diary", "thesis-draft", "%PDF", "AAAAAAAA", "\"mac\"", "\"tablet\"", hash, d.mac.device, d.tab.device))
                    assertFalse(word in text, "${file.name} shows \"$word\"")
            }
            // Sealing the same content twice never gives the same bytes.
            val first = files.maxBy { it.length() }.readBytes()
            d.folder.listFiles()!!.forEach { it.delete() }
            Store(File(home, "again")).use { again ->
                again.importArchive(java.io.ByteArrayInputStream(java.io.ByteArrayOutputStream().also { d.mac.exportArchive(it) }.toByteArray()))
                RelaySync(again, d.relay, d.keys, "mac", "tablet").push()
            }
            val second = d.files().maxBy { it.length() }.readBytes()
            assertEquals(first.size, second.size); assertFalse(first.contentEquals(second))
            assertFalse(first.copyOfRange(20, 84).contentEquals(second.copyOfRange(20, 84)))
        }
    }

    @Test fun aBatchListedTwiceOrReadAgainAfterAStopAddsNothing() = profiles { home ->
        Apart(home, { folder -> object : Relay by FolderRelay(folder) {
            val inner = FolderRelay(folder)
            override fun list() = inner.list().let { it + it + it.reversed() }
        } }).use { d ->
            repeat(10) { d.mac.save(Doc(id = "n$it", text = "Note $it")) }
            d.fromMac.push()
            assertEquals(10, d.fromTab.pull())
            val before = d.tab.revisions()
            assertEquals(0, d.fromTab.pull())
            // The tablet stopped after its import was on disk but before it recorded how far it had read.
            d.tab.setting("relay.in", "0")
            assertEquals(0, d.fromTab.pull())
            assertEquals(before, d.tab.revisions())
            assertEquals("1", d.tab.setting("relay.in"))
            assertEquals(0, d.tab.conflicts().size)
        }
    }

    /** A drive that can fail part way through an upload, and, unlike a good one, may even show the part it kept. */
    private class Flaky(folder: File) : Relay {
        val inner = FolderRelay(folder)
        val folder = folder
        var failAfter = Long.MAX_VALUE
        var showPartial = false
        var written = 0L
        override fun list() = inner.list()
        override fun read(name: String): InputStream? = inner.read(name)
        override fun delete(name: String) = inner.delete(name)
        override fun write(name: String, body: (OutputStream) -> Unit) {
            val kept = java.io.ByteArrayOutputStream()
            try {
                inner.write(name) { out -> body(object : OutputStream() {
                    override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        val room = (failAfter - written).coerceIn(0, len.toLong()).toInt()
                        out.write(b, off, room); kept.write(b, off, room); written += room
                        if (room < len) throw IOException("The connection to the drive was lost")
                    }
                }) }
            } catch (e: IOException) {
                if (showPartial) File(folder, name).writeBytes(kept.toByteArray())
                throw e
            }
        }
    }

    @Test fun anUploadCutShortIsNeverTakenForAWholeOne() = profiles { home ->
        lateinit var drive: Flaky
        Apart(home, { Flaky(it).also { f -> drive = f } }).use { d ->
            val pdf = Random(9).nextBytes(3_000_000)
            val hash = d.mac.putBlob(pdf.inputStream())
            d.mac.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash, pages = 1))
            repeat(30) { d.mac.save(Doc(id = "n$it", text = "Note $it ".repeat(50))) }
            // The PDF upload dies at 1.5 MB. A good drive shows nothing.
            drive.failAfter = 1_500_000
            assertFailsWith<IOException> { d.fromMac.push() }
            assertEquals(0, d.files().size)
            assertEquals(0, d.fromTab.pull())
            assertEquals(31, d.mac.peerState("tablet")!!.pending)
            // The next try dies in the batch, on a drive that wrongly lists the part it kept.
            drive.showPartial = true; drive.written = 0; drive.failAfter = 3_000_100 + 4_000
            assertFailsWith<IOException> { d.fromMac.push() }
            assertEquals(2, d.files().size)
            val failure = assertFailsWith<IOException> { d.fromTab.pull() }
            assertTrue("incomplete" in failure.message!! || "not from the paired device" in failure.message!!, failure.message)
            assertNull(d.tab.get("n0")); assertNull(d.tab.setting("relay.in"))
            // The Mac tries again and this time the drive holds.
            drive.failAfter = Long.MAX_VALUE; drive.written = 0
            assertEquals(31, d.fromMac.push())
            assertEquals(31, d.fromTab.pull())
            assertEquals(d.mac.inventory(), d.tab.inventory())
            assertTrue(pdf.contentEquals(d.tab.blob(hash).readBytes()))
        }
    }

    @Test fun aChangedSwappedShortenedOrForeignFileIsRefused() = profiles { home ->
        Apart(home).use { d ->
            repeat(40) { d.mac.save(Doc(id = "a$it", text = "First batch $it " + "x".repeat(40_000))) }
            d.fromMac.push()
            val one = d.files().single()
            val good = one.readBytes()
            assertTrue(good.size > 1_100_000, "The batch spans two sealed pieces: ${good.size}")
            fun refused(why: String, bytes: ByteArray) {
                one.writeBytes(bytes)
                assertFailsWith<IOException>(why) { d.fromTab.pull() }
                assertNull(d.tab.get("a0"), why); assertNull(d.tab.setting("relay.in"), why)
            }
            refused("one bit changed", good.copyOf().also { it[good.size / 2] = (it[good.size / 2].toInt() xor 1).toByte() })
            refused("the last piece removed", good.copyOf(20 + 5 + (1 shl 20) + 16))
            refused("cut in the middle", good.copyOf(good.size - 7))
            refused("bytes added", good + ByteArray(3))
            refused("pieces in the other order", run {
                val first = 20 until 20 + 5 + (1 shl 20) + 16
                good.copyOfRange(0, 20) + good.copyOfRange(first.last + 1, good.size) + good.copyOfRange(first.first, first.last + 1)
            })
            // A second batch stored under the first one's name.
            one.writeBytes(good)
            d.mac.save(Doc(id = "b", text = "Second batch"))
            d.fromMac.push()
            val two = d.files().single { it.name != one.name }
            refused("another batch under this name", two.readBytes())
            // A device paired with a different secret can read none of it.
            one.writeBytes(good)
            Store(File(home, "stranger")).use { stranger ->
                val other = RelaySync(stranger, d.relay, RelayKeys.derive(SECRET.reversed(), PIN), "tablet", "mac")
                assertEquals(0, other.pull())
                assertEquals(0, stranger.inventory().size)
            }
            assertEquals(41, d.fromTab.pull())
            assertEquals(d.mac.inventory(), d.tab.inventory())
        }
    }

    @Test fun aBatchTheDriveLostGoesUpAgainAndALocalSyncSavesTheUpload() = profiles { home ->
        Apart(home).use { d ->
            d.mac.save(Doc(id = "one", text = "One"))
            d.fromMac.push()
            val first = d.files().single()
            d.mac.save(Doc(id = "two", text = "Two"))
            d.fromMac.push()
            assertEquals(2, d.files().size)
            // The drive loses the first batch. The tablet must not skip ahead to the second.
            assertTrue(first.delete())
            assertFailsWith<IOException> { d.fromTab.pull() }
            assertNull(d.tab.get("two"))
            d.fromMac.push()
            assertEquals(2, d.files().size)
            assertEquals(2, d.fromTab.pull())
            assertEquals("One", d.tab.get("one")!!.text)
            // What reached the tablet over the local network is not uploaded as well.
            d.mac.save(Doc(id = "three", text = "Three"))
            d.mac.confirm("tablet", d.mac.owed("tablet").ids, 0)
            assertEquals(0, d.fromMac.push())
            assertEquals(0, d.mac.peerState(RelaySync.RELAY)!!.pending)
        }
    }

    @Test fun aPaperWithoutItsPdfHoldsBackOnlyItselfAndStaysOwed() = profiles { home ->
        Apart(home).use { d ->
            fun owed() = d.mac.peerState("tablet")!!.pending to d.mac.peerState(RelaySync.RELAY)!!.pending
            val pdf = "%PDF-1.7 a synthetic paper".toByteArray()
            val hash = d.mac.putBlob(pdf.inputStream())
            d.mac.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash))
            assertTrue(d.mac.blob(hash).delete())
            // Made from the change that needs the file, so the tablet could not take it alone.
            val paper = d.mac.get("paper")!!; d.mac.save(paper.copy(kind = Kind.NOTE, pdfHash = null, text = "Now a note"), paper)
            d.mac.save(Doc(id = "note", text = "Travels anyway"))
            assertEquals(1, d.fromMac.push())
            assertEquals(1, d.fromTab.pull())
            assertEquals("Travels anyway", d.tab.get("note")!!.text); assertNull(d.tab.get("paper"))
            assertEquals(0, d.fromMac.push(), "nothing else is left to send")
            assertEquals(2 to 2, owed(), "the receipt confirms only what was in the batch")
            assertEquals(hash, d.mac.putBlob(pdf.inputStream()))
            assertEquals(2, d.fromMac.push()); assertEquals(2, d.fromTab.pull())
            assertEquals(d.mac.inventory(), d.tab.inventory())
            d.fromMac.push(); assertEquals(0 to 0, owed())
        }
    }

    @Test fun aLostBatchGoesUpAgainWithoutThePaperWhosePdfIsGone() = profiles { home ->
        Apart(home).use { d ->
            val pdf = "%PDF-1.7 a synthetic paper".toByteArray()
            val hash = d.mac.putBlob(pdf.inputStream())
            d.mac.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash)); d.mac.save(Doc(id = "one", text = "One"))
            assertEquals(2, d.fromMac.push())
            val before = d.files()
            d.mac.save(Doc(id = "two", text = "Two"))
            assertEquals(1, d.fromMac.push())
            // The drive loses the first batch and the PDF, and the Mac has lost its own copy.
            assertEquals(2, before.size); before.forEach { assertTrue(it.delete()) }
            assertTrue(d.mac.blob(hash).delete())
            d.fromMac.push()
            assertEquals(2, d.fromTab.pull(), "both batches are read in order")
            assertEquals("One", d.tab.get("one")!!.text); assertEquals("Two", d.tab.get("two")!!.text); assertNull(d.tab.get("paper"))
            d.fromMac.push()
            assertEquals(1, d.mac.peerState("tablet")!!.pending); assertEquals(1, d.mac.peerState(RelaySync.RELAY)!!.pending)
            assertEquals(hash, d.mac.putBlob(pdf.inputStream()))
            assertEquals(1, d.fromMac.push()); assertEquals(1, d.fromTab.pull())
            assertEquals(d.mac.inventory(), d.tab.inventory())
            d.fromMac.push(); assertEquals(0, d.mac.peerState("tablet")!!.pending)
        }
    }
}
