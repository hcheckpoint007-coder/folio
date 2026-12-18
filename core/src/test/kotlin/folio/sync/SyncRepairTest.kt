package folio

import folio.transport.COMPARE_ALL
import folio.transport.MAC
import folio.transport.Peer
import folio.transport.TABLET
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Cases an independent review found: each once left the two devices unable to sync or wrongly "level". */
class SyncRepairTest {
    private fun Desk.level(tab: Store = this.tab) { repeat(2) { Peer(endpoint).use { it.sync(tab) } } }

    @Test fun aNoteImportedFromAnArchiveAndThenEditedStillSyncs() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "a", text = "One")); pair.level()
            val archive = ByteArrayOutputStream()
            Store(File(home, "elsewhere")).use { other ->
                other.save(Doc(id = "imported", text = "From an archive"))
                val d = other.get("imported")!!; other.save(d.copy(text = "From an archive, second version"), d)
                other.exportArchive(archive)
            }
            // On the tablet, then the same on the Mac.
            assertTrue(pair.tab.importArchive(ByteArrayInputStream(archive.toByteArray())) > 0)
            assertEquals(2, pair.tab.peerState(MAC)!!.pending, "What an import brings is owed to the Mac like any other change")
            val t = pair.tab.get("imported")!!; pair.tab.save(t.copy(text = "Edited on the tablet after the import"), t)
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            assertEquals("Edited on the tablet after the import", pair.mac.get("imported")!!.text)
            assertEquals(pair.mac.inventory(), pair.tab.inventory())
            assertEquals(0, pair.tab.peerState(MAC)!!.pending)
            val second = ByteArrayOutputStream()
            Store(File(home, "elsewhere-2")).use { other -> other.save(Doc(id = "for-mac", text = "Second archive")); other.exportArchive(second) }
            pair.mac.importArchive(ByteArrayInputStream(second.toByteArray()))
            val m = pair.mac.get("for-mac")!!; pair.mac.save(m.copy(text = "Edited on the Mac after the import"), m)
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            assertEquals("Edited on the Mac after the import", pair.tab.get("for-mac")!!.text)
            assertEquals(pair.mac.inventory(), pair.tab.inventory())
        }
    }

    @Test fun aChangeWhoseEarlierVersionTheOtherDeviceLostIsRepairedOnTheNextTry() = profiles { home ->
        Desk(home).use { pair ->
            val place = File(home, "tablet"); val older = File(home, "tablet-as-it-was")
            Store(place).use { tab -> pair.mac.save(Doc(id = "a", text = "One")); pair.level(tab) }
            place.copyRecursively(older)
            Store(place).use { tab ->
                val a = pair.mac.get("a")!!; pair.mac.save(a.copy(text = "Two"), a)
                pair.level(tab)
                assertEquals("Two", tab.get("a")!!.text)
            }
            // The tablet goes back to the older copy. The Mac then builds on a version the tablet no longer has.
            Store(older).use { tab ->
                assertEquals("One", tab.get("a")!!.text)
                val a = pair.mac.get("a")!!; pair.mac.save(a.copy(text = "Three"), a)
                // The first try may fail: the Mac sends "Three" without "Two". It must not fail the same way twice.
                val first = runCatching { Peer(pair.endpoint).use { it.sync(tab) } }
                if (first.isFailure) assertTrue(tab.flag(COMPARE_ALL + MAC) || pair.mac.flag(COMPARE_ALL + TABLET), "A failed exchange asks for everything to be compared")
                repeat(2) { Peer(pair.endpoint).use { it.sync(tab) } }
                assertEquals("Three", tab.get("a")!!.text)
                assertEquals(pair.mac.inventory(), tab.inventory())
                assertFalse(tab.flag(COMPARE_ALL + MAC) || pair.mac.flag(COMPARE_ALL + TABLET))
                assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
            }
        }
    }

    @Test fun savingOnBothDevicesThroughoutManyExchangesNeverCountsAChangeThatDidNotArrive() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "seed", text = "Seed")); pair.level()
            val stop = AtomicBoolean(false)
            var onTab = 0; var onMac = 0
            val writers = listOf(
                thread { while (!stop.get()) { pair.tab.save(Doc(id = "t${onTab++}", text = "Tablet")); Thread.sleep(1) } },
                thread { while (!stop.get()) { pair.mac.save(Doc(id = "m${onMac++}", text = "Mac")); Thread.sleep(1) } })
            var failed = 0
            val until = System.nanoTime() + 3_000_000_000L
            var exchanges = 0
            while (System.nanoTime() < until) { exchanges++; runCatching { Peer(pair.endpoint).use { it.sync(pair.tab) } }.onFailure { failed++ } }
            stop.set(true); writers.forEach { it.join() }
            // A change wrongly counted as delivered shows here: nothing would be pending, yet the libraries would differ.
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            val quiet = pair.tab.peerState(MAC)!!.pending == 0 && pair.mac.peerState(TABLET)!!.pending == 0
            val same = pair.mac.inventory() == pair.tab.inventory()
            println("WRITING THROUGHOUT: $exchanges exchanges, $failed failed, $onTab notes from the tablet, $onMac from the Mac; after one more exchange pending is ${if (quiet) "zero" else "not zero"} and the libraries are ${if (same) "equal" else "different"}")
            assertTrue(!quiet || same, "Nothing pending but the libraries differ")
            repeat(3) { Peer(pair.endpoint).use { it.sync(pair.tab) } }
            assertEquals(pair.mac.inventory(), pair.tab.inventory())
            assertEquals(onTab + onMac + 1, pair.mac.revisions())
            assertEquals(onTab + onMac + 1, pair.tab.revisions())
            assertEquals(0, failed, "No exchange should fail on a healthy link")
        }
    }
}
