package folio

import folio.transport.COMPARE_ALL
import folio.transport.Link
import folio.transport.MAC
import folio.transport.Peer
import folio.transport.SyncCoordinator
import folio.transport.SyncStatus
import folio.transport.TABLET
import folio.transport.hostStatus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    @Test fun aPaperWaitingForItsPdfIsShownAsWaitingNotAsSyncing() = profiles { home ->
        for (fromMac in listOf(true, false)) Desk(File(home, fromMac.toString())).use { pair ->
            pair.mac.save(Doc(id = "a", text = "One")); pair.level()
            val sender = if (fromMac) pair.mac else pair.tab
            val pdf = "%PDF-1.7 a synthetic paper".toByteArray()
            val hash = sender.putBlob(pdf.inputStream())
            sender.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash))
            assertTrue(sender.blob(hash).delete())
            if (fromMac) {
                fun shown() = hostStatus(pair.mac, true, listening = 1)
                assertEquals(Link.SYNCING, shown().link, "until an exchange has found the file missing")
                pair.level()
                assertEquals(Link.SAVED, shown().link); assertEquals(1, shown().pending)
                assertEquals("A paper is waiting for its PDF", shown().label("Tablet") { "9:42" })
                pair.mac.save(Doc(id = "b", text = "Two"))
                assertEquals(Link.SYNCING, shown().link, "something else is on its way")
                pair.level(); assertEquals(Link.SAVED, shown().link)
                pair.mac.putBlob(pdf.inputStream()); pair.level()
                assertEquals(Link.SYNCED, shown().link)
            } else SyncCoordinator(pair.tab, { pair.endpoint }).use { sync ->
                sync.wake(urgent = true)
                var shown = sync.latest
                until(what = { "the missing file to be shown: $shown" }) { shown = sync.latest; shown.noPdf }
                assertEquals(Link.SAVED, shown.link); assertEquals(1, shown.pending)
                assertEquals("A paper is waiting for its PDF", shown.label("Mac") { "9:42" })
            }
        }
    }

    /** Shares a note, then has `keeper` keep it to itself and `other` go on writing in it. */
    private fun keptByOne(pair: Desk, keeper: Store, other: Store) {
        pair.mac.save(Doc(id = "n", text = "Shared")); pair.level()
        val theirs = keeper.get("n")!!; keeper.save(theirs.copy(localOnly = true), theirs)
        val mine = other.get("n")!!; other.save(mine.copy(text = "Edited after"), mine)
    }

    @Test fun theMacDoesNotSaySyncedWhenTheTabletKeptItsNoteToItself() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "first", text = "One")); pair.level()
            assertEquals(Link.SYNCED, hostStatus(pair.mac, true, 0).link)
            keptByOne(pair, keeper = pair.tab, other = pair.mac)
            pair.level()
            assertEquals("Shared", pair.tab.get("n")!!.text, "the edit was not taken")
            val shown = hostStatus(pair.mac, true, 0)
            assertEquals(Link.SAVED, shown.link)
            assertEquals("Saved on this device", shown.label("Tablet") { "9:42" })
        }
    }

    @Test fun theTabletDoesNotSaySyncedWhenTheMacKeptItsNoteToItself() = profiles { home ->
        Desk(home).use { pair ->
            keptByOne(pair, keeper = pair.mac, other = pair.tab)
            val seen = java.util.concurrent.CopyOnWriteArrayList<SyncStatus>()
            SyncCoordinator(pair.tab, { pair.endpoint }, status = { seen.add(it) }).use { sync ->
                sync.wake(urgent = true)
                until(what = { "the exchange to be shown: ${sync.latest}" }) { sync.latest.let { it.link == Link.SAVED && it.pending == 0 && it.problem.isNotEmpty() } }
            }
            assertEquals("Shared", pair.mac.get("n")!!.text)
            assertTrue(seen.none { it.link == Link.SYNCED }, "$seen")
        }
    }

    @Test fun aPaperHeldBackForItsMissingPdfStaysOwedOnEitherSideUntilTheFileReturns() = profiles { home ->
        for (fromMac in listOf(true, false)) Desk(File(home, fromMac.toString())).use { pair ->
            pair.mac.save(Doc(id = "a", text = "One")); pair.level()
            val (sender, receiver, peer) = if (fromMac) Triple(pair.mac, pair.tab, TABLET) else Triple(pair.tab, pair.mac, MAC)
            val pdf = "%PDF-1.7 a synthetic paper".toByteArray()
            val hash = sender.putBlob(pdf.inputStream())
            sender.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash))
            sender.save(Doc(id = "note", text = "Travels anyway"))
            assertTrue(sender.blob(hash).delete())
            repeat(3) {
                pair.level()
                assertEquals("Travels anyway", receiver.get("note")?.text)
                assertEquals(null, receiver.get("paper"))
                assertEquals(1, sender.peerState(peer)!!.pending, "The paper was not sent, so it is not delivered (from the Mac: $fromMac)")
            }
            assertEquals(hash, sender.putBlob(pdf.inputStream()))
            pair.level()
            assertEquals(hash, receiver.get("paper")?.pdfHash)
            assertTrue(receiver.blob(hash).isFile)
            assertEquals(0, sender.peerState(peer)!!.pending)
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

    @Test fun aDamagedChangeHoldsBackOnlyItsOwnNote() = profiles { home ->
        for (fromMac in listOf(true, false)) File(home, fromMac.toString()).let { place ->
            val root = File(place, if (fromMac) "mac" else "tab"); lateinit var hurt: String
            Store(root).use { s -> s.save(Doc(id = "bad", text = "One")); s.save(Doc(id = "good", text = "Fine")); hurt = s.headId("bad")!! }
            folio.database(root).use { it.runSql("UPDATE journal SET payload=x'00' WHERE id=?", hurt) }
            Desk(place).use { pair ->
                val sender = if (fromMac) pair.mac else pair.tab; val other = if (fromMac) pair.tab else pair.mac
                pair.level(); assertEquals("Fine", other.get("good")!!.text); kotlin.test.assertNull(other.get("bad"))
                other.save(Doc(id = "back", text = "The other way")); pair.level(); assertEquals("The other way", sender.get("back")!!.text)
                if (fromMac) hostStatus(pair.mac, true, listening = 1).let { assertEquals(Link.SAVED, it.link); assertFalse(it.noPdf); assertTrue("damaged on this device" in it.problem, it.problem) }
                else SyncCoordinator(pair.tab, { pair.endpoint }).use { sync -> sync.wake(urgent = true); var shown = sync.latest
                    until(what = { "the damage to be shown: $shown" }) { shown = sync.latest; "damaged on this device" in shown.problem }; assertEquals(Link.SAVED, shown.link) }
            }
        }
    }

    @Test fun aNoteDamagedHereDoesNotStopWhatArrives() = profiles { home ->
        for (hurtMac in listOf(true, false)) File(home, hurtMac.toString()).let { place ->
            lateinit var hurt: String
            Desk(place).use { pair -> val a = pair.mac.save(Doc(id = "bad", text = "One")).doc; hurt = pair.mac.headId("bad")!!; pair.mac.save(a.copy(text = "One and two"), a); pair.level() }
            folio.database(File(place, if (hurtMac) "mac" else "tab")).use { it.runSql("UPDATE journal SET payload=x'00' WHERE id=?", hurt) }
            Desk(place).use { pair ->
                val torn = if (hurtMac) pair.mac else pair.tab; val other = if (hurtMac) pair.tab else pair.mac
                val now = other.get("bad")!!; other.save(now.copy(text = "One, two and three"), now); other.save(Doc(id = "new", text = "Another note"))
                torn.save(Doc(id = "mine", text = "From the damaged side"))
                pair.level(); assertEquals("Another note", torn.get("new")!!.text); assertEquals("From the damaged side", other.get("mine")!!.text); assertEquals("One, two and three", other.get("bad")!!.text)
                assertTrue(torn.asideSyncChanges() > 0)
                if (hurtMac) hostStatus(pair.mac, true, listening = 1).let { assertEquals(Link.SAVED, it.link, "never called synced"); assertTrue("damaged on this device" in it.problem, it.problem) }
            }
        }
    }

    @Test fun aDamagedPdfHoldsBackOnlyItsPaper() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.sample(); val paper = pair.mac.get("sample-paper")!!; pair.mac.blob(paper.pdfHash!!).writeText("Damaged")
            pair.level(); assertNotNull(pair.tab.get("sample-notes")); kotlin.test.assertNull(pair.tab.get(paper.id)); assertEquals(listOf(paper.id), pair.mac.missingFiles())
            hostStatus(pair.mac, true, listening = 1).let { assertEquals(Link.SAVED, it.link); assertTrue(it.noPdf) }
        }
    }

    @Test fun aPdfDamagedWhereItArrivesIsBroughtAgain() = profiles { home ->
        for (hurtMac in listOf(true, false)) Desk(File(home, hurtMac.toString()).apply { mkdirs() }).use { pair ->
            pair.mac.sample(); pair.level(); val torn = if (hurtMac) pair.mac else pair.tab; val other = if (hurtMac) pair.tab else pair.mac
            val paper = other.get("sample-paper")!!; torn.blob(paper.pdfHash!!).writeText("Damaged"); other.save(paper.copy(title = "Named anew"), paper); torn.save(Doc(id = "mine", text = "From here"))
            // The first exchange finds the damage. From then on the PDF is not listed as being here.
            runCatching { pair.level() }; pair.level()
            assertEquals("Named anew", torn.get("sample-paper")!!.title); assertTrue(torn.holds(paper.pdfHash!!)); assertEquals("From here", other.get("mine")!!.text)
        }
    }
}
