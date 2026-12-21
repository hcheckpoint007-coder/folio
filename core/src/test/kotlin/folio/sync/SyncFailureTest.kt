package folio

import folio.transport.AccessDenied
import folio.transport.Endpoint
import folio.transport.Link
import folio.transport.MAC
import folio.transport.Peer
import folio.transport.SyncCoordinator
import folio.transport.SyncStatus
import folio.transport.TABLET
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A tablet in its own process, so it can lose power at any instant. */
object TabletProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val store = Store(File(args[0]))
        when (args[1]) {
            "sync" -> {
                println("READY"); System.out.flush()
                Peer(Endpoint.parse(args[2])).use { it.sync(store) }
                println("DONE"); System.out.flush()
            }
            "write" -> {
                var i = 0
                while (true) {
                    store.save(Doc(id = "${args[2]}$i", text = noise(i, 6_000),
                        strokes = List(20) { Stroke(id = "${args[2]}$i-$it", page = 0, order = it.toLong()) }))
                    println("SAVED $i"); System.out.flush()
                    i++
                }
            }
        }
        // No close and no shutdown hook, as when the battery is empty.
        Runtime.getRuntime().halt(0)
    }
}

/** The failures the sync brief names, each made to happen for real between two libraries. */
class SyncFailureTest {
    private fun fill(pair: Desk, each: Int = 30, size: Int = 20_000): Map<String, String> {
        val all = HashMap<String, String>()
        repeat(each) { i -> noise(i, size).let { all["m$i"] = it; pair.mac.save(Doc(id = "m$i", text = it)) } }
        repeat(each) { i -> noise(1_000 + i, size).let { all["t$i"] = it; pair.tab.save(Doc(id = "t$i", text = it)) } }
        return all
    }

    private fun intact(store: Store, expected: Map<String, String>) {
        assertTrue(store.sound(), "The database passes its own integrity check")
        for (doc in store.list()) assertEquals(expected[doc.id], doc.text, "A note that is present is complete")
    }

    private fun agree(pair: Desk, expected: Map<String, String>) {
        for (store in listOf(pair.mac, pair.tab)) {
            intact(store, expected)
            assertEquals(expected.keys, store.list().map { it.id }.toSet())
            assertTrue(store.conflicts().isEmpty())
        }
        assertEquals(pair.mac.inventory(), pair.tab.inventory())
        assertEquals(0, pair.tab.peerState(MAC)!!.pending)
        assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
    }

    // 1. Wi-Fi disconnects during sync, at every stage of the exchange.
    @Test fun wifiDroppingAtAnyPointLeavesBothLibrariesWholeAndTheNextExchangeFinishes() = profiles { home ->
        // How long a complete exchange of this content is, each way.
        val (totalUp, totalDown) = Desk(File(home, "measure")).use { pair ->
            fill(pair)
            Proxy({ pair.host.port }).use { net ->
                Peer(pair.through(net)).use { it.sync(pair.tab) }
                net.up.get() to net.down.get()
            }
        }
        assertTrue(totalUp > 500_000 && totalDown > 500_000, "The exchange is large enough to cut: $totalUp up, $totalDown down")
        val cuts = listOf("hello" to (true to 300L), "tablet list" to (true to 3_000L), "upload 30%" to (true to totalUp * 3 / 10),
            "upload 70%" to (true to totalUp * 7 / 10), "upload end" to (true to totalUp - 2_000),
            "download 10%" to (false to totalDown / 10), "download 60%" to (false to totalDown * 6 / 10),
            "download end" to (false to totalDown - 2_000))
        val report = StringBuilder()
        for ((n, cut) in cuts.withIndex()) {
            val (name, where) = cut
            Desk(File(home, "cut$n")).use { pair ->
                val expected = fill(pair)
                Proxy({ pair.host.port }).use { net ->
                    if (where.first) net.cutUpAt = where.second else net.cutDownAt = where.second
                    val failure = runCatching { Peer(pair.through(net)).use { it.sync(pair.tab) } }.exceptionOrNull()
                    // Nothing is half there, and nothing is counted as delivered that was not confirmed.
                    intact(pair.mac, expected); intact(pair.tab, expected)
                    assertTrue(pair.tab.list().size in setOf(30, 60) && pair.mac.list().size in setOf(30, 60), name)
                    if (failure != null) assertEquals(30, pair.tab.peerState(MAC)!!.pending, "$name: no receipt, so still waiting")
                    report.append("$name: ${if (failure == null) "completed" else "failed cleanly"}, Mac ${pair.mac.list().size} notes, tablet ${pair.tab.list().size}; ")
                    assertTrue(failure != null, "$name should have interrupted the exchange")
                    net.clear()
                    Peer(pair.through(net)).use { it.sync(pair.tab) }
                    agree(pair, expected)
                    assertEquals(60, pair.mac.revisions()); assertEquals(60, pair.tab.revisions())
                }
            }
        }
        println("WIFI CUTS (${totalUp} bytes up, ${totalDown} down): $report")
    }

    // 7. The tablet's receipt arrives but the Mac's last answer is lost, so the tablet asks again.
    @Test fun whenTheLastAnswerIsLostTheTabletAsksAgainAndNothingIsAppliedTwice() = profiles { home ->
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            val expected = fill(pair)
            net.loseReplyAfterDown = 300_000
            assertFails { Peer(pair.through(net)).use { it.sync(pair.tab) } }
            // Both libraries are already complete. Only the tablet does not know that the Mac knows.
            intact(pair.mac, expected); intact(pair.tab, expected)
            assertEquals(60, pair.mac.list().size); assertEquals(60, pair.tab.list().size)
            until(what = "the Mac to count the receipt") { pair.mac.peerState(TABLET)!!.pending == 0 }
            assertEquals(30, pair.tab.peerState(MAC)!!.pending, "Without the answer the tablet keeps its changes listed as waiting")
            val macRevisions = pair.mac.revisions()
            val tabRevisions = pair.tab.revisions()
            net.clear()
            repeat(3) { Peer(pair.through(net)).use { assertEquals(0, it.sync(pair.tab)) } }
            assertTrue(net.up.get() < 30_000 && net.down.get() < 30_000, "Asking again resends no notes: ${net.up.get()} up, ${net.down.get()} down for three requests")
            assertEquals(macRevisions, pair.mac.revisions()); assertEquals(tabRevisions, pair.tab.revisions())
            agree(pair, expected)
        } }
    }

    // 1a. The Mac has applied everything, the tablet stops before it hears so, and starts again from its disk.
    @Test fun aTabletThatStopsAfterTheMacAppliedStillCountsItsChangesAsWaitingWhenItOpensAgain() = profiles { home ->
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            val expected = fill(pair)
            net.loseReplyAfterDown = 300_000
            assertFails { Peer(pair.through(net)).use { it.sync(pair.tab) } }
            intact(pair.mac, expected)
            val onMac = pair.mac.revisions(); val folder = pair.tab.root
            pair.tab.close()
            Store(folder).use { tab ->
                intact(tab, expected); assertTrue(tab.sound())
                assertEquals(30, tab.peerState(MAC)!!.pending, "nothing is called delivered that was never confirmed")
                net.clear()
                assertEquals(0, Peer(pair.through(net)).use { it.sync(tab) })
                assertEquals(0, tab.peerState(MAC)!!.pending, "one more exchange settles it")
                assertEquals(onMac, pair.mac.revisions(), "and the Mac applied nothing twice")
            }
        } }
    }

    // 1b. The same, seen through the part of the app that syncs on its own.
    @Test fun afterTheNetworkReturnsSyncResumesByItselfAndTheStatusNeverClaimsMoreThanIsConfirmed() = profiles { home ->
        impatient {
            Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
                val statuses = CopyOnWriteArrayList<SyncStatus>()
                SyncCoordinator(pair.tab, { pair.through(net) }, status = { statuses.add(it) }, quiet = 40, longest = 300, retryCap = 600).use { sync ->
                    sync.wake(urgent = true)
                    until(what = { "first sync: $statuses" }) { sync.latest.link == Link.SYNCED && sync.latest.listening }
                    net.away = true; net.drop()
                    pair.tab.save(Doc(id = "offline", text = "Written without a network"))
                    until(what = { "waiting status: ${sync.latest}" }) { sync.latest.link == Link.WAITING && sync.latest.pending == 1 && !sync.latest.listening }
                    assertEquals("1 change waiting for Mac", sync.latest.label("Mac") { "9:42" })
                    assertNull(pair.mac.get("offline"))
                    assertTrue(statuses.none { it.link == Link.SYNCED && it.pending > 0 && it.label("Mac") { "" }.startsWith("Synced") })
                    net.away = false
                    // Nobody presses anything: the retry finds the Mac again.
                    until(what = { "resume: ${sync.latest}" }) { sync.latest.link == Link.SYNCED && sync.latest.pending == 0 && sync.latest.listening }
                    assertEquals("Written without a network", pair.mac.get("offline")!!.text)
                    assertEquals("Synced with Mac at 9:42", sync.latest.label("Mac") { "9:42" })
                }
            } }
        }
    }

    // 2. The Mac sleeps during a transfer, then wakes at another address.
    @Test fun aMacThatFallsAsleepMidTransferIsNoticedAndFoundAgainWhereItWakes() = profiles { home ->
        impatient {
            Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
                val expected = fill(pair, each = 20)
                val sleeper = thread(isDaemon = true) { while (net.up.get() < 150_000) Thread.sleep(1); net.asleep = true }
                val began = System.nanoTime()
                assertFails { Peer(pair.through(net)).use { it.sync(pair.tab) } }
                val waited = (System.nanoTime() - began) / 1_000_000
                sleeper.join(1_000)
                assertTrue(waited < 8_000, "A silent Mac must not hold the tablet for long: $waited ms")
                intact(pair.mac, expected); intact(pair.tab, expected)
                assertEquals(20, pair.tab.peerState(MAC)!!.pending)

                // The Mac wakes with a new address. The old one stays dead. A nearby Mac is found and proves itself.
                pair.restartHost()
                var saved = pair.through(net)
                val moved = CopyOnWriteArrayList<Endpoint>()
                SyncCoordinator(pair.tab, { saved }, nearby = { listOf(InetSocketAddress("127.0.0.1", pair.host.port)) },
                    relocated = { moved.add(it); saved = it }, quiet = 40, longest = 300, retryCap = 600).use { sync ->
                    val t0 = System.nanoTime()
                    sync.wake(urgent = true)
                    until(limit = 20_000, what = { "found again: ${sync.latest}" }) { sync.latest.link == Link.SYNCED && sync.latest.listening }
                    println("MAC WOKE ELSEWHERE reconnect and catch-up ms: ${(System.nanoTime() - t0) / 1_000_000}")
                    assertEquals(pair.host.port, moved.single().port)
                    assertEquals(pair.endpoint.pin, moved.single().pin)
                    agree(pair, expected)
                    // And the notice channel works at the new address.
                    pair.mac.save(Doc(id = "after", text = "Awake"))
                    until(what = "a Mac note after waking") { pair.tab.get("after") != null }
                }
            } }
        }
    }

    // 2b. A stranger at the Mac's old address, or anywhere nearby, is not believed.
    @Test fun aDifferentMacAtANearbyAddressIsRefusedAndReceivesNothing() = profiles { home ->
        impatient {
            Desk(File(home, "real")).use { pair -> Desk(File(home, "other")).use { stranger ->
                pair.tab.save(Doc(id = "secret", text = "For the paired Mac only"))
                val unused = java.net.ServerSocket(0).use { it.localPort }
                val dead = Endpoint("127.0.0.1", unused, pair.endpoint.pin, pair.endpoint.credential)
                val moved = CopyOnWriteArrayList<Endpoint>()
                SyncCoordinator(pair.tab, { dead }, nearby = { listOf(InetSocketAddress("127.0.0.1", stranger.host.port)) },
                    relocated = { moved.add(it) }, quiet = 40, longest = 300, retryCap = 400).use { sync ->
                    sync.wake(urgent = true)
                    until(what = { "refusal: ${sync.latest}" }) { sync.latest.link == Link.WAITING && sync.latest.attempts >= 1 }
                    assertTrue(moved.isEmpty())
                    assertTrue(stranger.mac.list().isEmpty(), "Nothing reached the other Mac")
                    assertEquals(1, pair.tab.peerState(MAC)!!.pending)
                }
            } }
        }
    }

    // 3. The tablet runs out of battery during a sync. 9. A crash while saving.
    @Test fun aTabletThatDiesMidSyncOrMidSaveOpensWholeAndCatchesUp() = profiles { home ->
        Desk(home).use { pair ->
            val expected = HashMap<String, String>()
            repeat(40) { i -> noise(5_000 + i, 4_000).let { expected["t$i"] = it; pair.tab.save(Doc(id = "t$i", text = it)) } }
            val tabletHome = pair.tab.root
            val java = File(System.getProperty("java.home"), "bin/java").absolutePath
            val cp = childClassPath(TabletProcess::class.java)
            var killedMidway = 0
            var batch = 0
            for (delay in listOf(15L, 40L, 90L, 160L, 260L, 420L)) {
                repeat(80) { i -> val id = "m$batch-$i"; noise(batch * 100 + i, 40_000).let { expected[id] = it; pair.mac.save(Doc(id = id, text = it)) } }
                if (batch == 0) pair.tab.close()
                val said = File(home, "child-sync-$batch.txt")
                val child = ProcessBuilder(java, "-cp", cp, TabletProcess::class.java.name, tabletHome.absolutePath, "sync", pair.endpoint.encode())
                    .redirectErrorStream(true).redirectOutput(said).start()
                try {
                    until(limit = 30_000, what = { "the tablet process: " + said.readText() }) { said.readText().startsWith("READY") || !child.isAlive }
                    assertTrue(said.readText().startsWith("READY"), said.readText())
                    Thread.sleep(delay)
                    child.destroyForcibly()
                    assertTrue(child.waitFor(20, TimeUnit.SECONDS))
                } finally { if (child.isAlive) child.destroyForcibly() }
                val finished = said.readText().contains("DONE")
                // Power returns: the same folder opens.
                Store(tabletHome).use { tab ->
                    intact(tab, expected)
                    val got = tab.list().count { it.id.startsWith("m$batch-") }
                    assertTrue(got == 0 || got == 80, "A batch arrives whole or not at all, not $got of 80")
                    if (!finished) killedMidway++
                    assertTrue(pair.mac.sound())
                }
                batch++
            }
            // 9. The tablet dies while saving, three times.
            for (round in 0 until 3) {
                val said = File(home, "child-write-$round.txt")
                val child = ProcessBuilder(java, "-cp", cp, TabletProcess::class.java.name, tabletHome.absolutePath, "write", "w$round-")
                    .redirectErrorStream(true).redirectOutput(said).start()
                fun saves() = said.readLines().filter { it.startsWith("SAVED ") && it.substringAfter(' ').toIntOrNull() != null }
                try {
                    until(limit = 30_000, what = { "the writer: " + said.readText().takeLast(300) }) { saves().size > 25 || !child.isAlive }
                    assertTrue(child.isAlive, said.readText().takeLast(600))
                    Thread.sleep(Random(round).nextLong(1, 15))
                    child.destroyForcibly()
                    assertTrue(child.waitFor(20, TimeUnit.SECONDS))
                } finally { if (child.isAlive) child.destroyForcibly() }
                // A line is written only after its save returned, so every complete line is a promise kept or broken.
                val acknowledged = saves().size - 1
                Store(tabletHome).use { tab ->
                    assertTrue(tab.sound())
                    for (i in 0..acknowledged) {
                        val doc = tab.get("w$round-$i") ?: error("Save $i was acknowledged and is gone")
                        assertEquals(noise(i, 6_000), doc.text)
                        assertEquals(20, doc.strokes.size)
                    }
                    for (doc in tab.list().filter { it.id.startsWith("w$round-") }) {
                        val i = doc.id.substringAfter('-').toInt()
                        assertEquals(noise(i, 6_000), doc.text, "A save is whole or absent")
                        assertEquals(20, doc.strokes.size)
                        expected[doc.id] = doc.text
                    }
                }
            }
            println("TABLET POWER LOSS: 6 syncs killed after 15 to 420 ms ($killedMidway before they finished), 3 kills while saving")
            assertTrue(killedMidway >= 2, "At least two syncs must have been interrupted for this to mean anything")
            // Back in one process: one exchange brings both libraries level.
            Store(tabletHome).use { tab ->
                Peer(pair.endpoint).use { it.sync(tab) }
                intact(tab, expected); intact(pair.mac, expected)
                assertEquals(expected.keys, tab.list().map { it.id }.toSet())
                assertEquals(expected.keys, pair.mac.list().map { it.id }.toSet())
                assertEquals(pair.mac.inventory(), tab.inventory())
                assertEquals(0, tab.peerState(MAC)!!.pending)
                assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
            }
        }
    }

    // 4. Both devices edit the same page offline.
    @Test fun inkOnTheSamePageFromBothDevicesIsAllKeptAndTheSameLineOfTextBecomesAChoice() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "page", title = "Lecture", text = "First line\nSecond line\nThird line\n"))
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            val start = pair.tab.get("page")!!
            // Ink from both, and text in different lines: no question to ask.
            pair.mac.save(start.copy(text = "First line, extended on the Mac\nSecond line\nThird line\n",
                strokes = listOf(Stroke(id = "mac-ink", page = 0, order = 1))), start)
            pair.tab.save(start.copy(text = "First line\nSecond line\nThird line, extended on the tablet\n",
                strokes = listOf(Stroke(id = "tab-ink", page = 0, order = 2))), start)
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            for (store in listOf(pair.mac, pair.tab)) {
                assertTrue(store.conflicts().isEmpty())
                val doc = store.get("page")!!
                assertEquals(setOf("mac-ink", "tab-ink"), doc.strokes.map { it.id }.toSet())
                assertEquals("First line, extended on the Mac\nSecond line\nThird line, extended on the tablet\n", doc.text)
            }
            // The same line changed twice: both versions are kept and the status says so.
            val shared = pair.tab.get("page")!!
            pair.mac.save(shared.copy(text = shared.text.replace("Second line", "Second line (Mac wording)")), shared)
            pair.tab.save(shared.copy(text = shared.text.replace("Second line", "Second line (tablet wording)")), shared)
            val statuses = CopyOnWriteArrayList<SyncStatus>()
            SyncCoordinator(pair.tab, { pair.endpoint }, status = { statuses.add(it) }, quiet = 40, longest = 300).use { sync ->
                sync.wake(urgent = true)
                until(what = { "conflict status: ${sync.latest}" }) { sync.latest.link == Link.CONFLICT }
                assertEquals("Review conflict", sync.latest.label("Mac") { "" })
                for (store in listOf(pair.mac, pair.tab)) {
                    val texts = store.conflicts().filter { it.doc.id == "page" }.map { it.doc.text }
                    assertEquals(2, texts.size)
                    assertTrue(texts.any { "(Mac wording)" in it } && texts.any { "(tablet wording)" in it }, "Neither wording is lost")
                }
                // The person chooses on the tablet. The choice reaches the Mac without another step.
                val chosen = pair.tab.conflicts().first { "(tablet wording)" in it.doc.text }.doc
                pair.tab.resolve(chosen)
                until(what = { "resolution on the Mac: ${sync.latest}" }) { pair.mac.conflicts().isEmpty() && sync.latest.link == Link.SYNCED && sync.latest.pending == 0 }
                assertEquals(pair.tab.get("page"), pair.mac.get("page"))
                assertTrue("(tablet wording)" in pair.mac.get("page")!!.text)
                // The wording that was not chosen is still in the history.
                assertTrue(pair.mac.history("page").any { "(Mac wording)" in it.doc.text })
            }
        }
    }

    // 6. One device deletes what the other edits.
    @Test fun deletingANoteWhileTheOtherDeviceEditsItLosesNeither() = profiles { home ->
        Desk(home).use { pair ->
            pair.mac.save(Doc(id = "n", text = "Shared"))
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            val start = pair.tab.get("n")!!
            pair.mac.save(start.copy(deleted = true), start)
            pair.tab.save(start.copy(text = "Shared, and continued on the tablet"), start)
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            for (store in listOf(pair.mac, pair.tab)) {
                val heads = store.conflicts().filter { it.doc.id == "n" }
                assertEquals(2, heads.size)
                assertTrue(heads.any { it.doc.deleted } && heads.any { it.doc.text.endsWith("on the tablet") })
            }
        }
    }

    // 8. A PDF upload is interrupted, resumes, and is never sent again for an annotation.
    @Test fun anInterruptedPdfResumesWhereItStoppedAndAnAnnotationSendsNoPdfBytes() = profiles { home ->
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            val pdf = Random(7).nextBytes(12_000_000)
            val hash = pair.tab.putBlob(pdf.inputStream())
            val paper = Doc(id = "paper", title = "Paper", kind = Kind.PDF, pdfHash = hash, pages = 40)
            pair.tab.save(paper)
            net.cutUpAt = 5_000_000
            assertFails { Peer(pair.through(net)).use { it.sync(pair.tab) } }
            val first = net.up.get()
            assertNull(pair.mac.get("paper"), "A paper without its whole file is not shown")
            val kept = File(pair.mac.root, "partial/$hash").length()
            assertTrue(kept in 3_000_000..5_000_000, "The Mac kept what arrived: $kept bytes")
            assertEquals(1, pair.tab.peerState(MAC)!!.pending)
            net.clear()
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            val second = net.up.get()
            assertEquals(paper, pair.mac.get("paper"))
            assertContentEquals(pdf, pair.mac.blob(hash).readBytes())
            assertTrue(second < pdf.size - kept + 200_000, "Only the rest was sent: $second bytes for ${pdf.size - kept} remaining")
            assertEquals(0, pair.tab.peerState(MAC)!!.pending)
            assertTrue(File(pair.mac.root, "partial").listFiles().orEmpty().isEmpty())

            // An annotation on the paper, and then one from the Mac.
            net.clear()
            pair.tab.save(paper.copy(strokes = listOf(Stroke(id = "mark", page = 12, order = 1)), bookmarks = listOf(12)), paper)
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            val annotationUp = net.up.get()
            val annotationDown = net.down.get()
            assertEquals(listOf(12), pair.mac.get("paper")!!.bookmarks)
            assertTrue(annotationUp < 20_000 && annotationDown < 20_000, "An annotation costs $annotationUp bytes up, $annotationDown down")
            net.clear()
            val onMac = pair.mac.get("paper")!!
            pair.mac.save(onMac.copy(strokes = onMac.strokes + Stroke(id = "reply", page = 12, order = 2)), onMac)
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            assertEquals(2, pair.tab.get("paper")!!.strokes.size)
            assertTrue(net.up.get() < 20_000 && net.down.get() < 20_000)
            println("PDF 12 MB: first attempt cut at $first bytes, Mac kept $kept, resume sent $second; annotation $annotationUp bytes up and $annotationDown down; reply ${net.up.get()} up and ${net.down.get()} down")

            // The same file attached to a second note is not sent a second time.
            net.clear()
            pair.tab.save(Doc(id = "copy", title = "Same paper", kind = Kind.PDF, pdfHash = hash, pages = 40))
            Peer(pair.through(net)).use { it.sync(pair.tab) }
            assertEquals(hash, pair.mac.get("copy")!!.pdfHash)
            assertTrue(net.up.get() < 20_000, "A file the Mac already holds is named, not sent: ${net.up.get()} bytes")
        } }
    }

    // 8b. The same in the other direction, with the tablet restarting in between.
    @Test fun aPdfFromTheMacResumesAfterTheTabletRestarts() = profiles { home ->
        Desk(home).use { pair -> Proxy({ pair.host.port }).use { net ->
            val pdf = Random(8).nextBytes(8_000_000)
            val hash = pair.mac.putBlob(pdf.inputStream())
            pair.mac.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash, pages = 3))
            net.cutDownAt = 3_000_000
            assertFails { Peer(pair.through(net)).use { it.sync(pair.tab) } }
            assertNull(pair.tab.get("paper"))
            assertTrue(pair.mac.peerState(TABLET)!!.pending >= 1, "The Mac does not count an unfinished file as received")
            val root = pair.tab.root
            pair.tab.close()
            net.clear()
            Store(root).use { tab ->
                Peer(pair.through(net)).use { it.sync(tab) }
                assertContentEquals(pdf, tab.blob(hash).readBytes())
                assertTrue(net.down.get() < 5_500_000, "The tablet asked only for the rest: ${net.down.get()} bytes")
                assertEquals(0, pair.mac.peerState(TABLET)!!.pending)
            }
        } }
    }

    // 10. Storage is full on the receiving device.
    @Test fun aFullDeviceRefusesTheSyncWholeAndTakesItOnceThereIsRoom() = profiles { home ->
        Desk(home).use { pair ->
            val expected = fill(pair, each = 15, size = 30_000)
            // The tablet has no room.
            fun tabDbLimit(pages: String) = pair.tab.locked { db -> db.runSql("PRAGMA max_page_count=$pages") }
            tabDbLimit(pair.tab.locked { db -> db.rows("PRAGMA page_count") { getInt(0) }.single() }.toString())
            val statuses = CopyOnWriteArrayList<SyncStatus>()
            SyncCoordinator(pair.tab, { pair.endpoint }, status = { statuses.add(it) }, quiet = 40, longest = 300, retryCap = 500).use { sync ->
                sync.wake(urgent = true)
                until(what = { "a failed attempt: ${sync.latest}" }) { sync.latest.link == Link.WAITING && sync.latest.attempts >= 1 }
                intact(pair.tab, expected)
                assertEquals(15, pair.tab.list().size, "Nothing was half imported")
                assertEquals(15, pair.tab.peerState(MAC)!!.pending, "And nothing is reported as synced")
                assertTrue(pair.mac.peerState(TABLET)!!.pending >= 15, "The Mac got no receipt, so it still owes the tablet its notes")
                assertTrue(statuses.none { it.link == Link.SYNCED })
                // The person frees space. The next retry completes without being asked.
                tabDbLimit("1000000")
                until(what = { "sync after space returned: ${sync.latest}" }) { sync.latest.link == Link.SYNCED && sync.latest.pending == 0 }
            }
            agree(pair, expected)
        }
        // The Mac has no room.
        Desk(File(home, "second")).use { pair ->
            val expected = fill(pair, each = 15, size = 30_000)
            fun macDbLimit(pages: String) = pair.mac.locked { db -> db.runSql("PRAGMA max_page_count=$pages") }
            macDbLimit(pair.mac.locked { db -> db.rows("PRAGMA page_count") { getInt(0) }.single() }.toString())
            assertFails { Peer(pair.endpoint).use { it.sync(pair.tab) } }
            intact(pair.mac, expected); intact(pair.tab, expected)
            assertEquals(15, pair.mac.list().size)
            assertEquals(15, pair.tab.peerState(MAC)!!.pending)
            macDbLimit("1000000")
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            agree(pair, expected)
        }
    }

    // 10b. No room for a PDF on the file system.
    @Test fun aPdfThatCannotBeStoredIsNotShownAndArrivesLater() = profiles { home ->
        Desk(home).use { pair ->
            val pdf = Random(9).nextBytes(900_000)
            val hash = pair.tab.putBlob(pdf.inputStream())
            pair.tab.save(Doc(id = "paper", kind = Kind.PDF, pdfHash = hash, pages = 2))
            val partial = File(pair.mac.root, "partial").apply { mkdirs() }
            assertTrue(partial.setWritable(false))
            try {
                assertFails { Peer(pair.endpoint).use { it.sync(pair.tab) } }
                assertNull(pair.mac.get("paper"))
                assertEquals(1, pair.tab.peerState(MAC)!!.pending)
            } finally { partial.setWritable(true) }
            Peer(pair.endpoint).use { it.sync(pair.tab) }
            assertContentEquals(pdf, pair.mac.blob(hash).readBytes())
            assertEquals(0, pair.tab.peerState(MAC)!!.pending)
        }
    }

    // Security: a revoked tablet is refused at once and is told so.
    @Test fun aRevokedTabletStopsReceivingAndIsAskedToPairAgain() = profiles { home ->
        impatient {
            Desk(home).use { pair ->
                SyncCoordinator(pair.tab, { pair.endpoint }, quiet = 40, longest = 300, retryCap = 400).use { sync ->
                    sync.wake(urgent = true)
                    until(what = { "listening: ${sync.latest}" }) { sync.latest.link == Link.SYNCED && sync.latest.listening }
                    pair.desk.revoke()
                    pair.mac.save(Doc(id = "later", text = "After the tablet was removed"))
                    until(what = { "refusal: ${sync.latest}" }) { sync.latest.link == Link.DENIED }
                    assertEquals("Pair again to sync", sync.latest.label("Mac") { "" })
                    assertEquals(0, pair.host.listening)
                    assertNull(pair.tab.get("later"))
                    assertFailsWith<AccessDenied> { Peer(pair.endpoint).use { it.sync(pair.tab) } }
                    // It does not keep knocking.
                    val attempts = sync.latest.attempts
                    pair.tab.save(Doc(id = "local", text = "Still saved on the tablet"))
                    Thread.sleep(700)
                    assertEquals(Link.DENIED, sync.latest.link)
                    assertEquals(attempts, sync.latest.attempts)
                    assertNotEquals(null, pair.tab.get("local"))
                    assertNull(pair.mac.get("local"))
                }
            }
        }
    }
}
