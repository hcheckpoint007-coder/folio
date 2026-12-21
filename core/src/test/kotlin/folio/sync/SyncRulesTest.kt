package folio

import folio.transport.MAC
import folio.transport.Peer
import folio.transport.TABLET
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The name of the sheet a stroke lies on. */
private fun Store.sheetOf(id: String, stroke: String): String {
    val doc = get(id)!!
    return pageIds(doc)[doc.strokes.single { it.id == stroke }.page]
}

private fun settle(mac: Store, tab: Store) { mac.deliver(tab); tab.deliver(mac); mac.deliver(tab); tab.deliver(mac) }

private fun pair(run: (Store, Store) -> Unit) = profiles { home ->
    Store(File(home, "mac")).use { mac -> Store(File(home, "tab")).use { tab -> run(mac, tab) } }
}

/** The rules a notebook follows when two devices changed it apart. */
class SyncRulesTest {
    private fun shared(mac: Store, tab: Store, pages: Int = 3): Doc {
        mac.save(Doc(id = "book", title = "Book", pages = pages,
            strokes = (0 until pages).map { Stroke(id = "base$it", page = it, order = it.toLong()) }))
        mac.deliver(tab)
        return tab.get("book")!!
    }

    @Test fun pagesInsertedDuplicatedAndWrittenOnApartAllSurviveAndInkStaysOnItsSheet() = pair { mac, tab ->
        val start = shared(mac, tab)
        val names = mac.pageIds(start)
        assertEquals(names, tab.pageIds(start), "Both devices name the sheets of a shared older notebook alike")
        // Mac: a new first page, with a note on it.
        val inserted = mac.changePages(mac.get("book")!!, PageEdit.INSERT, 0, 0)
        mac.save(inserted.copy(strokes = inserted.strokes + Stroke(id = "cover", page = 0, order = 10)), mac.get("book")!!)
        // Tablet: duplicates the last page and writes on the original second page.
        val copied = tab.changePages(start, PageEdit.DUPLICATE, 2)
        tab.save(copied.copy(strokes = copied.strokes + Stroke(id = "margin", page = 1, order = 11)), start)
        settle(mac, tab)
        for (store in listOf(mac, tab)) {
            assertTrue(store.conflicts().isEmpty(), "Independent page changes merge without asking")
            val doc = store.get("book")!!
            assertEquals(5, doc.pages)
            assertEquals(5, store.pageIds(doc).toSet().size)
            assertEquals(names[1], store.sheetOf("book", "margin"), "Ink written on the second sheet is still on that sheet")
            for (i in 0..2) assertEquals(names[i], store.sheetOf("book", "base$i"))
            assertFalse(store.sheetOf("book", "cover") in names, "The cover note is on the Mac's new sheet")
            assertEquals(0, doc.strokes.single { it.id == "cover" }.page)
            // The duplicate carries a copy of the third sheet's ink under a new name.
            assertEquals(6, doc.strokes.size)
        }
        assertEquals(mac.get("book"), tab.get("book"))
    }

    @Test fun deletingASheetWhileTheOtherDeviceWritesOnItKeepsBothVersionsForThePersonToChoose() = pair { mac, tab ->
        val start = shared(mac, tab)
        mac.save(mac.changePages(mac.get("book")!!, PageEdit.DELETE, 1), mac.get("book")!!)
        tab.save(start.copy(strokes = start.strokes + Stroke(id = "late", page = 1, order = 20)), start)
        settle(mac, tab)
        for (store in listOf(mac, tab)) {
            val heads = store.conflicts().filter { it.doc.id == "book" }
            assertEquals(2, heads.size, "Neither the deletion nor the new ink wins silently")
            assertTrue(heads.any { h -> h.doc.strokes.any { it.id == "late" } && h.doc.pages == 3 }, "The ink is kept in full")
            assertTrue(heads.any { it.doc.pages == 2 })
        }
        // The person keeps the page with the ink. Both devices then agree.
        val keep = mac.conflicts().first { h -> h.doc.strokes.any { it.id == "late" } }.doc
        mac.resolve(keep)
        settle(mac, tab)
        assertTrue(mac.conflicts().isEmpty() && tab.conflicts().isEmpty())
        assertEquals(mac.get("book"), tab.get("book"))
        assertTrue(tab.get("book")!!.strokes.any { it.id == "late" })
    }

    @Test fun deletingASheetNobodyElseTouchedMergesWithAnEditElsewhere() = pair { mac, tab ->
        val start = shared(mac, tab)
        val names = mac.pageIds(start)
        mac.save(mac.changePages(mac.get("book")!!, PageEdit.DELETE, 2), mac.get("book")!!)
        tab.save(start.copy(strokes = start.strokes + Stroke(id = "first", page = 0, order = 20)), start)
        settle(mac, tab)
        for (store in listOf(mac, tab)) {
            assertTrue(store.conflicts().isEmpty())
            val doc = store.get("book")!!
            assertEquals(2, doc.pages)
            assertEquals(names[0], store.sheetOf("book", "first"))
            assertNull(doc.strokes.firstOrNull { it.id == "base2" }, "The deleted sheet's ink went with it, as the person asked")
        }
    }

    @Test fun twoDifferentReordersAreNotGuessedAt() = pair { mac, tab ->
        val start = shared(mac, tab)
        mac.save(mac.changePages(mac.get("book")!!, PageEdit.MOVE, 2, 0), mac.get("book")!!)
        tab.save(tab.changePages(start, PageEdit.MOVE, 0, 1), start)
        settle(mac, tab)
        for (store in listOf(mac, tab)) assertEquals(2, store.conflicts().count { it.doc.id == "book" })
        assertEquals(mac.conflicts().map { it.id }.toSet(), tab.conflicts().map { it.id }.toSet())
    }

    @Test fun theSameReorderOnBothDevicesIsNotAConflict() = pair { mac, tab ->
        val start = shared(mac, tab)
        mac.save(mac.changePages(mac.get("book")!!, PageEdit.MOVE, 2, 0), mac.get("book")!!)
        tab.save(tab.changePages(start, PageEdit.MOVE, 2, 0), start)
        settle(mac, tab)
        assertTrue(mac.conflicts().isEmpty() && tab.conflicts().isEmpty())
        assertEquals(mac.get("book"), tab.get("book"))
    }

    @Test fun aNotebookWhosePagesWereNeverChangedIsStoredExactlyAsAnOlderReleaseStoresIt() = pair { mac, tab ->
        val start = shared(mac, tab)
        tab.save(start.copy(strokes = start.strokes + Stroke(id = "plain", page = 2, order = 9)), start)
        for (r in tab.history("book")) {
            val bytes = tab.payload(r.id).decodeToString()
            assertFalse("pageIds" in bytes || "reuseIds" in bytes, "An older Folio reads this revision unchanged")
        }
        // Once pages change, the names are stored. A following edit says only that it reuses them.
        val moved = tab.changePages(tab.get("book")!!, PageEdit.MOVE, 0, 2)
        val first = tab.save(moved, tab.get("book")!!)
        assertTrue("pageIds" in tab.payload(first.id).decodeToString())
        val next = tab.save(moved.copy(text = "A line"), moved)
        assertEquals(moved.pageIds, tab.get("book")!!.pageIds)
        assertTrue(tab.payload(next.id).size < 600, "A small edit does not repeat every page name")
    }

    @Test fun anOlderReceiptCannotClearANewerChange() = pair { _, tab ->
        tab.registerPeer(MAC)
        tab.save(Doc(id = "a", text = "one"))
        val listed = tab.inventory()
        tab.save(Doc(id = "b", text = "two"))
        assertEquals(2, tab.peerState(MAC)!!.pending)
        tab.confirm(MAC, listed, 0, now = 5)
        assertEquals(PeerState(pending = 1, confirmed = 5, received = 0), tab.peerState(MAC))
        tab.confirm(MAC, listed, 0, now = 6)
        assertEquals(1, tab.peerState(MAC)!!.pending, "Repeating the same receipt changes nothing")
        tab.confirm(MAC, tab.inventory(), 3, now = 7)
        assertEquals(PeerState(0, 7, 7), tab.peerState(MAC))
    }

    @Test fun aNoteKeptOnThisDeviceIsNeverQueuedForAnother() = pair { _, tab ->
        tab.registerPeer(MAC)
        tab.save(Doc(id = "mine", localOnly = true, text = "stays"))
        assertEquals(0, tab.peerState(MAC)!!.pending)
        assertFalse(tab.inventory().any { id -> tab.history("mine").any { it.id == id } })
    }

    @Test fun deliveringTheSameChangesAgainAddsNothing() = pair { mac, tab ->
        shared(mac, tab)
        val before = tab.revisions()
        val bundle = mac.bundle(sync = true)
        assertEquals(0, tab.importArchive(bundle.inputStream(), sync = true))
        assertEquals(0, tab.importArchive(bundle.inputStream(), sync = true))
        assertEquals(before, tab.revisions())
    }
}

class SyncLinkRulesTest {
    @Test fun aMergeMadeDuringAnExchangeIsCountedAsDeliveredInThatExchange() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "n", pages = 2))
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            val start = pair.tab.get("n")!!
            pair.mac.save(start.copy(text = "From the Mac"), start)
            pair.tab.save(start.copy(strokes = listOf(Stroke(id = "ink", page = 1, order = 1))), start)
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            for (store in listOf(pair.mac, pair.tab)) {
                assertTrue(store.conflicts().isEmpty())
                assertEquals("From the Mac", store.get("n")!!.text)
                assertEquals("ink", store.get("n")!!.strokes.single().id)
            }
            assertEquals(0, pair.mac.peerState(TABLET)!!.pending, "The Mac's merge travelled in the same exchange")
            assertEquals(0, pair.tab.peerState(MAC)!!.pending)
        }
    }

    @Test fun anEditCostsTheSameToSyncHoweverLargeTheLibraryIs() = profiles { home ->
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            repeat(2_000) { pair.mac.save(Doc(id = "n$it", text = "Note $it")) }
            Peer(pair.through(net)).use { assertEquals(2_000, it.sync(pair.tab)) }
            val first = net.up.get() + net.down.get()
            fun cost(change: () -> Unit): Long { net.clear(); change(); Peer(pair.through(net)).use { it.sync(pair.tab) }; return net.up.get() + net.down.get() }
            val nothing = cost { }
            val stroke = cost { val d = pair.tab.get("n7")!!; pair.tab.save(d.copy(strokes = listOf(Stroke(id = "s", order = 1))), d) }
            val line = cost { val d = pair.mac.get("n9")!!; pair.mac.save(d.copy(text = d.text + "\nMore"), d) }
            val both = cost {
                val a = pair.mac.get("n11")!!; pair.mac.save(a.copy(text = "Mac"), a)
                val b = pair.tab.get("n12")!!; pair.tab.save(b.copy(text = "Tab"), b)
            }
            println("EDIT COST with 2,000 notes: first sync $first bytes, nothing new $nothing, a stroke $stroke, a line from the Mac $line, one edit each way $both")
            assertEquals(1, pair.mac.get("n7")!!.strokes.size)
            assertTrue(pair.tab.get("n9")!!.text.endsWith("More"))
            assertEquals("Mac", pair.tab.get("n11")!!.text); assertEquals("Tab", pair.mac.get("n12")!!.text)
            assertTrue(nothing < 8_000 && stroke < 12_000 && line < 12_000 && both < 14_000, "An edit must not resend the list of every change")
            assertEquals(pair.mac.inventory(), pair.tab.inventory())
            assertEquals(0, pair.tab.peerState(MAC)!!.pending); assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
        } }
    }

    @Test fun aTabletRestoredFromAnOlderCopyIsNoticedAndBroughtLevelByComparingEverything() = profiles { home ->
        Desk(home).use { pair ->
            val place = File(home, "tablet")
            val older = File(home, "tablet-as-it-was")
            Store(place).use { tab ->
                pair.mac.save(Doc(id = "a", text = "One"))
                Peer(pair.endpoint).use { it.sync(tab) }
                tab.save(Doc(id = "b", text = "Two"))
                Peer(pair.endpoint).use { it.sync(tab) }
            }
            place.copyRecursively(older)
            Store(place).use { tab ->
                tab.save(Doc(id = "c", text = "Three, written on the tablet"))
                pair.mac.save(Doc(id = "d", text = "Four, written on the Mac"))
                Peer(pair.endpoint).use { it.sync(tab) }
                assertEquals(pair.mac.inventory(), tab.inventory())
            }
            // The tablet is put back to the older copy. The Mac believes it still holds c and d.
            Store(older).use { tab ->
                assertEquals(null, tab.get("c"))
                tab.save(Doc(id = "e", text = "Five, after the restore"))
                Peer(pair.endpoint).use { it.sync(tab) }
                assertEquals("Five, after the restore", pair.mac.get("e")!!.text)
                // Naming only what is unconfirmed could not repair this, and both sides noticed.
                assertTrue(tab.flag(folio.transport.COMPARE_ALL + MAC) && pair.mac.flag(folio.transport.COMPARE_ALL + TABLET))
                Peer(pair.endpoint).use { it.sync(tab) }
                assertEquals("Three, written on the tablet", tab.get("c")!!.text)
                assertEquals("Four, written on the Mac", tab.get("d")!!.text)
                assertEquals(pair.mac.inventory(), tab.inventory())
                assertFalse(tab.flag(folio.transport.COMPARE_ALL + MAC) || pair.mac.flag(folio.transport.COMPARE_ALL + TABLET))
            }
        }
    }

    @Test fun aPdfFileThatWentMissingIsFetchedAgain() = profiles { home ->
        Desk(home).use { pair ->
            val pdf = kotlin.random.Random(5).nextBytes(200_000)
            val hash = pair.mac.putBlob(pdf.inputStream())
            pair.mac.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash, pages = 2))
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            pair.mac.save(Doc(id = "x", text = "Later"))
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            assertTrue(pair.tab.blob(hash).delete())
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            assertTrue(pair.tab.blob(hash).isFile, "The tablet asked for the file it no longer had")
            assertEquals(pdf.size.toLong(), pair.tab.blob(hash).length())
        }
    }

    @Test fun anOlderTabletStillSyncsButNotebooksWithNamedPagesWaitAndStayCountedAsWaiting() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "plain", title = "Plain", text = "Reads anywhere"))
            pair.mac.save(Doc(id = "book", title = "Book", pages = 2))
            pair.mac.save(pair.mac.changePages(pair.mac.get("book")!!, PageEdit.MOVE, 1, 0), pair.mac.get("book")!!)
            pair.tab.save(Doc(id = "fromTab", text = "Old tablet note"))
            // The tablet speaks the previous protocol, as a release from before page names does.
            Peer(pair.endpoint).use { it.exchange(pair.tab, legacy = true) }
            assertEquals("Reads anywhere", pair.tab.get("plain")!!.text)
            assertNull(pair.tab.get("book"), "A notebook the older release cannot read is kept back, not corrupted")
            assertEquals("Old tablet note", pair.mac.get("fromTab")!!.text)
            assertTrue(pair.mac.peerState(TABLET)!!.pending >= 2, "The Mac does not pretend the notebook arrived")
            // After the tablet is updated, the notebook arrives with its page order.
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            assertEquals(pair.mac.get("book"), pair.tab.get("book"))
            assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
        }
    }

    @Test fun manySyncRequestsAtOnceEndInOneConsistentLibrary() = profiles { home ->
        Desk(home).use { pair ->
            repeat(20) { pair.mac.save(Doc(id = "m$it", text = "Mac $it")) }
            repeat(20) { pair.tab.save(Doc(id = "t$it", text = "Tab $it")) }
            val pool = Executors.newFixedThreadPool(6)
            val go = CountDownLatch(1)
            val failures = java.util.concurrent.atomic.AtomicInteger()
            val jobs = (0 until 12).map {
                pool.submit {
                    go.await()
                    try { Peer(pair.endpoint).use { p -> p.sync(pair.tab) } } catch (_: Exception) { failures.incrementAndGet() }
                }
            }
            go.countDown()
            jobs.forEach { it.get(60, TimeUnit.SECONDS) }
            pool.shutdown()
            // The Mac serves two devices at a time and turns the rest away. A refused request is retried.
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            println("DUPLICATE REQUESTS 12 at once: ${failures.get()} turned away, then one more exchange")
            assertEquals(40, pair.mac.list().size)
            assertEquals(pair.mac.list().map { it.id to it.text }.toSet(), pair.tab.list().map { it.id to it.text }.toSet())
            assertEquals(pair.mac.inventory(), pair.tab.inventory())
            assertEquals(40, pair.mac.revisions())
            assertEquals(40, pair.tab.revisions())
            assertEquals(0, pair.tab.peerState(MAC)!!.pending)
            assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
        }
    }
}

class SyncUpgradeTest {
    private fun rewindToFormat2(root: File) = Store(root).use { store ->
        val db = store.db()
        db.runSql("DROP TABLE delivery")
        db.runSql("DROP TABLE peers")
        db.runSql("ALTER TABLE journal DROP COLUMN paged")
        db.runSql("PRAGMA user_version=2")
    }

    @Test fun anExistingLibraryUpgradesOnceKeepsACopyAndThatCopyOpensAsItWas() = profiles { home ->
        val root = File(home, "library")
        val before = Store(root).use { store ->
            store.sample()
            store.save(Doc(id = "ink", pages = 3, strokes = listOf(Stroke(id = "s", page = 2, order = 1))))
            store.list(includeDeleted = true).sortedBy { it.id }
        }
        assertTrue(before.size >= 2)
        rewindToFormat2(root)
        val kept = File(root, "backups/before-format-3.sqlite")
        assertFalse(kept.exists())

        // First start of the new release.
        Store(root).use { store ->
            assertEquals("before-format-3.sqlite", store.upgradeBackup)
            assertEquals(before, store.list(includeDeleted = true).sortedBy { it.id })
            assertEquals(3, store.db().rows("PRAGMA user_version") { getInt(0) }.single())
            store.save(Doc(id = "after", text = "Written after the upgrade"))
        }
        assertTrue(kept.isFile)
        val size = kept.length()
        val stamp = kept.lastModified()

        // Second and third start: nothing is upgraded again and the kept copy is not touched.
        repeat(2) {
            Store(root).use { store ->
                assertNull(store.upgradeBackup)
                assertNotNull(store.get("after"))
                assertEquals(listOf("ok"), store.db().strings("PRAGMA integrity_check"))
            }
        }
        assertEquals(size, kept.length())
        assertEquals(stamp, kept.lastModified())

        // Going back: the kept copy alone, beside the same attachments, is the library as it was.
        val old = File(home, "restored").apply { mkdirs() }
        kept.copyTo(File(old, "folio.sqlite"))
        File(root, "blobs").takeIf { it.isDirectory }?.copyRecursively(File(old, "blobs"))
        Store(old).use { store ->
            assertEquals(before, store.list(includeDeleted = true).sortedBy { it.id })
            assertNull(store.get("after"), "The copy is from before the upgrade")
            assertEquals(listOf("ok"), store.db().strings("PRAGMA integrity_check"))
        }
    }

    /** Neither device has met the other since before the upgrade, and each has work the other has not seen from both sides of it. */
    @Test fun twoDevicesThatUpgradeApartWhileOfflineLoseNothingAndAgreeOnEverySheet() = profiles { home ->
        val macRoot = File(home, "mac"); val tabRoot = File(home, "tab")
        Store(macRoot).use { mac -> Store(tabRoot).use { tab ->
            mac.save(Doc(id = "book", title = "Book", pages = 3, strokes = (0..2).map { Stroke(id = "base$it", page = it, order = it.toLong()) }))
            mac.deliver(tab)
            // Apart, still on the old release.
            val m = mac.get("book")!!; mac.save(m.copy(strokes = m.strokes + Stroke(id = "macOld", page = 2, order = 10)), m)
            mac.save(Doc(id = "macNote", text = "Mac, before"))
            val t = tab.get("book")!!; tab.save(t.copy(strokes = t.strokes + Stroke(id = "tabOld", page = 1, order = 11)), t)
            tab.save(Doc(id = "tabNote", text = "Tablet, before"))
        } }
        rewindToFormat2(macRoot); rewindToFormat2(tabRoot)
        Store(macRoot).use { mac -> Store(tabRoot).use { tab ->
            for (store in listOf(mac, tab)) assertEquals("before-format-3.sqlite", store.upgradeBackup)
            val names = mac.pageIds(mac.get("book")!!)
            assertEquals(3, names.toSet().size)
            assertEquals(names, tab.pageIds(tab.get("book")!!), "Each device names the old sheets by itself, and alike")
            // Apart, on the new release: the Mac moves the second sheet to the front, the tablet writes on it.
            mac.save(mac.changePages(mac.get("book")!!, PageEdit.MOVE, 1, 0))
            val t = tab.get("book")!!; tab.save(t.copy(strokes = t.strokes + Stroke(id = "tabNew", page = 1, order = 12)), t)
            settle(mac, tab)
            val revisions = listOf(mac.revisions(), tab.revisions())
            for (store in listOf(mac, tab)) {
                assertTrue(store.conflicts().isEmpty(), "Independent edits merge without asking")
                val book = store.get("book")!!
                assertEquals(3, book.pages)
                assertEquals(listOf(names[1], names[0], names[2]), store.pageIds(book))
                assertEquals(setOf("base0", "base1", "base2", "macOld", "tabOld", "tabNew"), book.strokes.map { it.id }.toSet())
                assertEquals(6, book.strokes.size, "Nothing arrives twice")
                for ((stroke, sheet) in mapOf("base0" to 0, "base1" to 1, "base2" to 2, "macOld" to 2, "tabOld" to 1, "tabNew" to 1))
                    assertEquals(names[sheet], store.sheetOf("book", stroke), stroke)
                assertEquals("Mac, before", store.get("macNote")!!.text)
                assertEquals("Tablet, before", store.get("tabNote")!!.text)
                assertTrue(store.sound())
            }
            assertEquals(mac.get("book"), tab.get("book"))
            assertEquals(mac.inventory(), tab.inventory())
            settle(mac, tab)
            assertEquals(revisions, listOf(mac.revisions(), tab.revisions()), "Syncing again changes nothing")
        } }
    }
}
