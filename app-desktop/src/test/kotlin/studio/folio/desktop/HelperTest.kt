package studio.folio.desktop

import folio.*
import kotlinx.serialization.json.*
import org.apache.pdfbox.pdmodel.*
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.*
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*

/** The process behind the native Mac app, driven through its real message stream. */
class HelperTest {
    private val folders = mutableListOf<File>()
    private fun folder(): File = Files.createTempDirectory("folio-helper").toFile().also { folders += it }
    @AfterTest fun clean() { folders.forEach { it.deleteRecursively() } }

    /** Keeps a pairing in memory, so tests never touch the Keychain. */
    private class Memory : Secrets {
        @Volatile var value: String? = null
        override fun read(delete: Boolean) = value.also { if (delete) value = null }
        override fun add(value: String) { this.value = value }
    }
    // Port 0: a test never takes the port a running Folio uses.
    private class Client(profile: File, secrets: Secrets = Memory(), backupDelay: Long = 600_000L) : Closeable {
        private val toHelper = PipedOutputStream()
        private val fromHelper = PipedInputStream(1 shl 20)
        private val out = DataOutputStream(toHelper)
        private val input = DataInputStream(fromHelper)
        val events = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
        private val helper = Helper(profile, Wire(DataInputStream(PipedInputStream(toHelper, 1 shl 20)), DataOutputStream(PipedOutputStream(fromHelper))), 0, secrets, backupDelay)
        private val worker = thread { helper.serve() }
        private var last = 0L
        fun post(op: String, p: JsonObject): Long { val b = buildJsonObject { put("v", 1); put("id", ++last); put("op", op); put("p", p) }.toString().encodeToByteArray(); out.writeInt(b.size); out.write(b); out.flush(); return last }
        fun postText(make: (Long) -> String): Long { val b = make(++last).encodeToByteArray(); out.writeInt(b.size); out.write(b); out.flush(); return last }
        fun next(): JsonObject { val b = ByteArray(input.readInt()); input.readFully(b); return Json.parseToJsonElement(b.decodeToString()).jsonObject }
        fun answer(id: Long): JsonObject { while (true) { val m = next(); if ("event" in m) events += m; if (m["id"]?.jsonPrimitive?.long == id && "ok" in m) return m } }
        fun raw(op: String, build: JsonObjectBuilder.() -> Unit = {}) = answer(post(op, buildJsonObject(build)))
        fun call(op: String, build: JsonObjectBuilder.() -> Unit = {}): JsonObject = raw(op, build).also { assertTrue(it["ok"]!!.jsonPrimitive.boolean, "$op: $it") }["r"]!!.jsonObject
        fun refused(op: String, build: JsonObjectBuilder.() -> Unit = {}): String = raw(op, build).also { assertFalse(it["ok"]!!.jsonPrimitive.boolean, "$op should be refused") }["code"]!!.jsonPrimitive.content
        fun create(title: String, text: String = "", project: String = "Inbox", local: Boolean = false) = call("create") { put("kind", "NOTE"); put("title", title); put("text", text); put("project", project); put("localOnly", local) }
        fun edit(note: JsonObject, build: JsonObjectBuilder.() -> Unit) = call("edit") { put("id", note.s("id")); put("token", note.s("token")); putJsonObject("patch", build) }
        override fun close() { out.close(); worker.join(20_000); check(!worker.isAlive); helper.close() }
    }
    private fun <T> library(profile: File = folder(), use: (Client) -> T): T = Client(profile).use(use)

    @Test fun editsSurviveClosingThePipeAndReopening() {
        val profile = folder()
        val id = library(profile) { c ->
            val n = c.create("Attention")
            // Accepted work is finished even when the app goes away straight after sending it.
            c.post("edit", buildJsonObject { put("id", n.s("id")); put("token", n.s("token")); putJsonObject("patch") { put("text", "పరీక్ష and é") } })
            n.s("id")
        }
        library(profile) { c -> assertEquals("పరీక్ష and é", c.call("open") { put("id", id) }.s("text")) }
        Store(profile).use { assertTrue(it.conflicts().isEmpty()); assertEquals(1, it.list().size) }
    }

    @Test fun aTagChangedWhileTypingIsNotAConflict() = library { c ->
        val n = c.create("Open questions", "one")
        c.call("bulk") { putJsonArray("ids") { add(n.s("id")) }; putJsonObject("patch") { put("pinned", true) }; putJsonArray("addTags") { add("reading-queue") } }
        val after = c.edit(n) { put("text", "one two") }
        assertEquals("one two", after.s("text")); assertTrue(after["pinned"]!!.jsonPrimitive.boolean); assertEquals("reading-queue", after["tags"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals(0, c.call("library")["conflicts"]!!.jsonPrimitive.int)
    }

    @Test fun twoDifferentTextsAreBothKept() = library { c ->
        val n = c.create("Shared", "base")
        c.edit(n) { put("text", "first writer") }
        c.edit(n) { put("text", "second writer") }
        val texts = c.call("conflicts")["items"]!!.jsonArray.singleOrNull()?.jsonObject?.get("versions")?.jsonArray?.map { it.jsonObject.s("text") }.orEmpty()
        assertEquals(setOf("first writer", "second writer"), texts.toSet())
        val item = c.call("conflicts")["items"]!!.jsonArray.single().jsonObject
        val heads = item["versions"]!!.jsonArray.map { it.jsonObject.s("revision") }
        val keep = item["versions"]!!.jsonArray.first { it.jsonObject.s("text") == "second writer" }.jsonObject.s("revision")
        assertEquals("second writer", c.call("resolve") { put("id", n.s("id")); put("keep", keep); putJsonArray("heads") { heads.forEach { add(it) } } }.s("text"))
        assertEquals(0, c.call("library")["conflicts"]!!.jsonPrimitive.int)
        assertTrue(c.call("history") { put("id", n.s("id")) }["versions"]!!.jsonArray.any { it.jsonObject.s("text") == "first writer" })
    }

    @Test fun aNoteLeftOpenCanStillBeSavedAfterLongWorkElsewhere() = library { c ->
        val idle = c.create("Left open", "start")
        var busy = c.create("Busy", "0")
        repeat(300) { busy = c.edit(busy) { put("text", "$it") } }
        repeat(40) { c.call("open") { put("id", busy.s("id")) } }
        assertEquals("start and more", c.edit(idle) { put("text", "start and more") }.s("text"))
        assertEquals(0, c.call("library")["conflicts"]!!.jsonPrimitive.int)
    }

    @Test fun aSaveThatMeetsAnotherVersionAnswersWithItsOwnText() = library { c ->
        repeat(6) { round ->
            val n = c.create("Shared $round", "line one")
            c.edit(n) { put("text", "line one plus") }
            // The second editor started from the same text. Both are kept, and each is shown its own.
            val mine = c.edit(n) { put("text", "line one changed") }
            assertEquals("line one changed", mine.s("text")); assertTrue(mine["conflict"]!!.jsonPrimitive.boolean)
            val again = c.edit(mine) { put("text", "line one changed twice") }
            assertEquals("line one changed twice", again.s("text"))
            // A change that does not touch the text keeps this editor on its own version too.
            val renamed = c.edit(again) { put("title", "Renamed $round") }
            assertEquals("line one changed twice", renamed.s("text"))
            // Looking at the note again keeps this editor on its own version, whichever one the list shows.
            val seenAgain = c.call("open") { put("id", n.s("id")); put("token", renamed.s("token")) }
            assertEquals("line one changed twice", seenAgain.s("text")); assertTrue(seenAgain["conflict"]!!.jsonPrimitive.boolean)
            assertEquals("line one changed twice", c.edit(seenAgain) { put("pinned", true) }.s("text"))
            val kept = c.call("conflicts")["items"]!!.jsonArray.single { it.jsonObject.s("id") == n.s("id") }.jsonObject["versions"]!!.jsonArray.map { it.jsonObject.s("text") }.toSet()
            assertEquals(setOf("line one plus", "line one changed twice"), kept)
        }
    }

    @Test fun everyRequestIsAnsweredEvenWhenStoppedAtOnce() = library { c ->
        val n = c.create("Reasoning", "Because A, B.")
        repeat(150) {
            val ask = c.post("ask", buildJsonObject { put("id", n.s("id")); put("selection", "Because A, B."); put("question", "Check"); put("provider", "MOCK"); put("model", ""); putJsonArray("evidence") { }; put("maxTokens", 64) })
            c.post("cancel", buildJsonObject { put("target", ask) })
            val end = c.answer(ask); if (!end["ok"]!!.jsonPrimitive.boolean) assertEquals("cancelled", end.s("code"))
        }
        // A save that was asked to stop is either refused before it starts or finished. Either way it is answered.
        var note = n
        repeat(60) {
            val edit = c.post("edit", buildJsonObject { put("id", note.s("id")); put("token", note.s("token")); putJsonObject("patch") { put("text", "round $it") } })
            c.post("cancel", buildJsonObject { put("target", edit) })
            val end = c.answer(edit)
            if (end["ok"]!!.jsonPrimitive.boolean) note = end["r"]!!.jsonObject else assertEquals("cancelled", end.s("code"))
            assertEquals(note.s("text"), c.call("open") { put("id", n.s("id")) }.s("text"))
        }
        assertEquals(0, c.call("library")["conflicts"]!!.jsonPrimitive.int)
    }

    @Test fun textThatCannotBeStoredIsRefusedWithTheRealReason() = library { c ->
        val n = c.create("Damaged", "fine")
        // Half of a two-part character, written the way a client could send it.
        val end = c.answer(c.postText { """{"v":1,"id":$it,"op":"edit","p":{"id":"${n.s("id")}","token":"${n.s("token")}","patch":{"text":"half \""" + """ud83d character"}}}""" })
        assertFalse(end["ok"]!!.jsonPrimitive.boolean); assertEquals("invalid", end.s("code"))
        assertEquals("fine", c.call("open") { put("id", n.s("id")) }.s("text"))
    }

    @Test fun anEditorThatKeepsTypingContinuesFromItsOwnText() = library { c ->
        val n = c.create("Running", "a")
        val first = c.edit(n) { put("text", "ab") }
        val second = c.call("edit") { put("id", n.s("id")); put("token", first.s("sent")); putJsonObject("patch") { put("text", "abc") } }
        assertEquals("abc", second.s("text")); assertEquals(0, c.call("library")["conflicts"]!!.jsonPrimitive.int)
    }

    @Test fun wrongTokensAndFieldsAreRefusedWithoutChangingAnything() = library { c ->
        val a = c.create("A", "kept"); val b = c.create("B")
        assertEquals("stale", c.refused("edit") { put("id", a.s("id")); put("token", "9999"); putJsonObject("patch") { put("text", "x") } })
        assertEquals("request", c.refused("edit") { put("id", a.s("id")); put("token", b.s("token")); putJsonObject("patch") { put("text", "x") } })
        assertEquals("kept", c.call("open") { put("id", a.s("id")) }.s("text"))
        assertEquals("missing", c.refused("open") { put("id", "nope") })
    }

    @Test fun inkPassagesAndUnknownFieldsSurviveTextEdits() {
        val profile = folder()
        val stroke = Stroke(id = "s1", samples = listOf(Sample(10f, 20f), Sample(60f, 90f)), link = "folio://doc/other", transcript = "graph")
        val doc = Doc(id = "ink", title = "Graph", kind = Kind.CANVAS, text = "x", strokes = listOf(stroke), bookmarks = listOf(0))
        Store(profile).use { it.save(doc) }
        library(profile) { c -> val n = c.call("open") { put("id", "ink") }; c.edit(n) { put("text", "changed"); put("title", "Graph 2") } }
        Store(profile).use { val d = it.get("ink")!!; assertEquals(doc.copy(text = "changed", title = "Graph 2"), d) }
    }

    private fun paper(file: File, vararg lines: String) = PDDocument().use { pdf ->
        val page = PDPage(PDRectangle(520f, 740f)); pdf.addPage(page)
        PDPageContentStream(pdf, page).use { s -> lines.forEachIndexed { i, line -> s.beginText(); s.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f); s.newLineAtOffset(60f, 660f - i * 18); s.showText(line); s.endText() } }
        pdf.save(file)
    }
    private fun JsonArrayBuilder.box(line: Int) = addJsonObject { put("left", 50 / 520f); put("right", 470 / 520f); put("top", (740 - 672 + line * 18) / 740f); put("bottom", (740 - 656 + line * 18) / 740f) }

    @Test fun aPassageOverTwoLinesQuotesBothAndLinksBackToItsPaper() = library { c ->
        val file = File(folder(), "paper.pdf"); paper(file, "Attention is a limited resource", "that memory has to share", "and this line was not chosen")
        val d = c.call("import") { put("path", file.path); put("project", "Cognitive Science") }
        val a = c.call("anchor") { put("id", d.s("id")); put("page", 0); putJsonArray("rects") { box(0); box(1) } }
        assertContains(a.s("quote"), "limited resource"); assertContains(a.s("quote"), "has to share"); assertFalse("not chosen" in a.s("quote"))
        val marked = c.call("excerpt") { put("id", d.s("id")); a.forEach { (k, v) -> put(k, v) }; put("role", "Support"); put("style", "Highlight"); put("claim", "Capacity") }
        val passage = marked["passages"]!!.jsonArray.single().jsonObject
        assertTrue(passage["resolved"]!!.jsonPrimitive.boolean)
        val draft = c.create("Draft", project = "Cognitive Science")
        val cited = c.call("citation") { put("excerpt", passage.s("id")); put("quote", true); put("into", draft.s("id")) }.s("text")
        assertContains(cited, "folio://excerpt/${passage.s("id")}")
        assertEquals(passage.s("id"), c.call("choices") { put("id", draft.s("id")); put("q", "limited") }["items"]!!.jsonArray.first().jsonObject.s("excerpt"))
        assertTrue(c.call("import") { put("path", file.path) }["existing"]!!.jsonPrimitive.boolean, "The same paper is not added twice")
    }

    @Test fun privateWritingCannotBeQuotedOrLinkedIntoASyncedNote() = library { c ->
        val file = File(folder(), "private.pdf"); paper(file, "Keep this on one machine")
        val d = c.call("import") { put("path", file.path) }
        val a = c.call("anchor") { put("id", d.s("id")); put("page", 0); putJsonArray("rects") { box(0) } }
        val p = c.call("excerpt") { put("id", d.s("id")); a.forEach { (k, v) -> put(k, v) }; put("role", "Support"); put("style", "Highlight") }["passages"]!!.jsonArray.single().jsonObject.s("id")
        c.edit(c.call("open") { put("id", d.s("id")) }) { put("localOnly", true) }
        val open = c.create("Synced"); val kept = c.create("Private", local = true)
        assertEquals("private", c.refused("citation") { put("excerpt", p); put("quote", true); put("into", open.s("id")) })
        assertEquals("private", c.refused("doclink") { put("to", d.s("id")); put("id", open.s("id")) })
        assertContains(c.call("citation") { put("excerpt", p); put("quote", true); put("into", kept.s("id")) }.s("text"), p)
    }

    @Test fun cloudRequestsForPrivateNotesStopBeforeAnyNetwork() = library { c ->
        val n = c.create("Private", "secret plan", local = true)
        val m = c.raw("ask") { put("id", n.s("id")); put("selection", "secret plan"); put("question", "Explain"); put("provider", "CLAUDE"); put("model", "claude-opus-5-5"); put("key", "not-a-key"); putJsonArray("evidence") { }; put("maxTokens", 64) }
        assertFalse(m["ok"]!!.jsonPrimitive.boolean); assertFalse("not-a-key" in m.toString())
    }

    @Test fun theOfflineDemonstrationStreamsAndCanBeStopped() = library { c ->
        val n = c.create("Reasoning", "Because A, B.")
        fun ask() = c.post("ask", buildJsonObject { put("id", n.s("id")); put("selection", "Because A, B."); put("question", "Check reasoning"); put("provider", "MOCK"); put("model", ""); putJsonArray("evidence") { }; put("maxTokens", 256) })
        val first = ask(); var parts = 0; var done: JsonObject
        while (true) { val m = c.next(); if ("part" in m) parts++; if (m["id"]?.jsonPrimitive?.long == first && "ok" in m) { done = m; break } }
        assertTrue(done["ok"]!!.jsonPrimitive.boolean, done.toString()); assertTrue(done["r"]!!.jsonObject.s("text").isNotBlank())
        val second = ask(); c.post("cancel", buildJsonObject { put("target", second) })
        val end = c.answer(second); if (!end["ok"]!!.jsonPrimitive.boolean) assertEquals("cancelled", end.s("code"))
        assertEquals("Because A, B.", c.call("open") { put("id", n.s("id")) }.s("text"))
    }

    @Test fun anArchiveRoundTripKeepsEverythingAndFailedExportsLeaveNothing() {
        val place = folder(); val archive = File(place, "all.folio"); val first = folder()
        library(first) { c ->
            c.call("sample"); c.call("export") { put("kind", "archive"); put("path", archive.path) }
            val before = archive.readBytes()
            assertFalse(c.raw("export") { put("kind", "nonsense"); put("path", archive.path) }["ok"]!!.jsonPrimitive.boolean)
            assertContentEquals(before, archive.readBytes()); assertEquals(listOf("all.folio"), place.list()!!.toList())
        }
        val second = folder(); library(second) { c -> c.call("import") { put("path", archive.path) } }
        val a = Store(first).use { s -> s.list(true).sortedBy { it.id } }; val b = Store(second).use { s -> s.list(true).sortedBy { it.id } }
        assertTrue(a.isNotEmpty()); assertEquals(a, b)
    }

    private fun JsonObject.state() = s("state")
    private fun waitFor(c: Client, what: String, test: (JsonObject) -> Boolean): JsonObject {
        val until = System.nanoTime() + 20_000_000_000L
        while (System.nanoTime() < until) { val st = c.call("sync"); if (test(st)) return st; Thread.sleep(100) }
        fail("Timed out waiting for $what: ${c.call("sync")}")
    }

    @Test fun syncStatusFollowsPairingReceiptsListeningPauseAndDisconnect() {
        val profile = File(folder(), "library"); val secrets = Memory()
        val tablet = Store(folder())
        try {
            val paired = Client(profile, secrets).use { c ->
                val off = c.call("sync")
                assertEquals("OFF", off.state()); assertEquals("Saved on this device", off.s("label")); assertEquals(0, off["port"]!!.jsonPrimitive.int)
                assertFalse(off["paired"]!!.jsonPrimitive.boolean); assertFalse(off["paused"]!!.jsonPrimitive.boolean); assertNull(off["upgradeBackup"])
                val ready = c.call("invite") { put("address", "127.0.0.1") }
                assertTrue(ready["listening"]!!.jsonPrimitive.boolean); assertTrue(ready["port"]!!.jsonPrimitive.int > 0)
                val endpoint = folio.transport.Peer(folio.transport.Endpoint.parse(ready.s("invitation"))).use { it.pair() }
                assertEquals("WAITING", c.call("sync").state())
                c.create("Seminar plan", "Read chapter two")
                val waiting = waitFor(c, "a pending change") { it["pending"]!!.jsonPrimitive.int > 0 }
                assertEquals("1 change waiting for your tablet", waiting.s("label")); assertEquals(0L, waiting["confirmed"]!!.jsonPrimitive.long)
                // The poll reports the waiting change on its own, as an event.
                waitFor(c, "a sync event") { c.events.any { e -> e["status"]!!.jsonObject["pending"]!!.jsonPrimitive.int > 0 } }
                folio.transport.Peer(endpoint).use { it.sync(tablet) }
                val synced = waitFor(c, "a receipt") { it.state() == "SYNCED" }
                assertEquals(0, synced["pending"]!!.jsonPrimitive.int); assertTrue(synced["confirmed"]!!.jsonPrimitive.long > 0)
                assertTrue(synced.s("label").startsWith("Synced with your tablet at "), synced.s("label"))
                // A tablet that holds the notice channel open is reported, and a nudge reaches it.
                val notices = java.util.concurrent.CountDownLatch(1)
                val watcher = folio.transport.Peer(endpoint)
                val watching = thread(isDaemon = true) { runCatching { watcher.watch { notices.countDown() } } }
                waitFor(c, "a listening tablet") { it["watching"]!!.jsonPrimitive.boolean }
                assertTrue(c.events.any { e -> e["status"]!!.jsonObject["watching"]?.jsonPrimitive?.boolean == true })
                c.call("nudge"); assertTrue(notices.await(10, TimeUnit.SECONDS))
                val paused = c.call("pause")
                assertEquals("PAUSED", paused.state()); assertEquals("Sync paused", paused.s("label"))
                assertFalse(paused["listening"]!!.jsonPrimitive.boolean); assertEquals(0, paused["port"]!!.jsonPrimitive.int)
                assertTrue(paused["paired"]!!.jsonPrimitive.boolean); assertTrue(File(profile, "paused").isFile)
                watcher.close(); watching.join(10_000)
                endpoint
            }
            // The pause outlasts closing the library, and resuming listens again with the same pairing.
            Client(profile, secrets).use { c ->
                val still = waitFor(c, "the restored status") { it["paired"]!!.jsonPrimitive.boolean }
                assertEquals("PAUSED", still.state()); assertFalse(still["listening"]!!.jsonPrimitive.boolean)
                val resumed = c.call("resume")
                assertTrue(resumed["listening"]!!.jsonPrimitive.boolean); assertFalse(resumed["paused"]!!.jsonPrimitive.boolean)
                assertNotEquals("PAUSED", resumed.state()); assertFalse(File(profile, "paused").exists())
                c.create("After the pause", "one more")
                waitFor(c, "a pending change") { it["pending"]!!.jsonPrimitive.int > 0 }
                val gone = c.call("revoke")
                assertFalse(gone["paired"]!!.jsonPrimitive.boolean); assertEquals("OFF", gone.state())
                assertEquals(0, gone["pending"]!!.jsonPrimitive.int); assertNull(secrets.value)
                assertFailsWith<Exception> { folio.transport.Peer(paired).use { it.sync(tablet) } }
            }
            // Revoking forgets what was waiting for that tablet.
            Store(profile).use { assertNull(it.peerState(folio.transport.TABLET)) }
        } finally { tablet.close() }
    }

    @Test fun backupsAreListedWrittenAndRestoredOnlyIntoANewFolder() {
        val home = folder(); val profile = File(home, "library")
        library(profile) { c ->
            val none = c.call("backups")
            assertEquals(File(home, "library Backups").path, none.s("folder")); assertTrue(none["items"]!!.jsonArray.isEmpty())
            assertEquals(0L, none["last"]!!.jsonPrimitive.long); assertTrue(none["due"]!!.jsonPrimitive.boolean)
            c.create("తెలుగు గమనిక", "Kept in a backup")
            val one = c.call("backup")
            val item = one["items"]!!.jsonArray.single().jsonObject
            assertTrue(one["last"]!!.jsonPrimitive.long > 0); assertFalse(one["due"]!!.jsonPrimitive.boolean)
            assertFalse(File(profile, "Backups").exists()); assertTrue(File(home, "library Backups/" + item.s("name")).isFile)
            assertEquals("refused", c.refused("restoreBackup") { put("name", item.s("name")); put("into", File(profile, "inside").path) })
            assertEquals("refused", c.refused("restoreBackup") { put("name", item.s("name")); put("into", profile.path) })
            val busy = File(home, "busy").apply { mkdirs(); File(this, "x.txt").writeText("x") }
            assertEquals("refused", c.refused("restoreBackup") { put("name", item.s("name")); put("into", busy.path) })
            assertEquals("missing", c.refused("restoreBackup") { put("name", "../library/folio.db"); put("into", File(home, "elsewhere").path) })
            val restored = c.call("restoreBackup") { put("name", item.s("name")); put("into", File(home, "restored").path) }
            assertTrue(restored["records"]!!.jsonPrimitive.int > 0)
        }
        Store(File(home, "restored")).use { s -> assertEquals(listOf("తెలుగు గమనిక"), s.list().map { it.title }) }
    }

    @Test fun anAutomaticBackupIsWrittenWhenOneIsDue() {
        val home = folder(); val profile = File(home, "library")
        Client(profile, backupDelay = 0).use { c ->
            c.create("Daily", "text")
            val until = System.nanoTime() + 20_000_000_000L
            while (Backups.list(File(home, "library Backups")).isEmpty() && System.nanoTime() < until) Thread.sleep(100)
            assertEquals(1, Backups.list(File(home, "library Backups")).size)
            assertTrue(c.call("backups")["last"]!!.jsonPrimitive.long > 0)
        }
    }

    @Test fun aSecondProcessIsTurnedAwayAndAClosedPipeEndsTheFirst() {
        val profile = folder(); val java = File(System.getProperty("java.home"), "bin/java").path
        fun start() = ProcessBuilder(java, "-Djava.awt.headless=true", "-cp", System.getProperty("java.class.path"), "studio.folio.desktop.HelperKt", "--profile", profile.path).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        fun read(p: Process): JsonObject { val i = DataInputStream(p.inputStream); val b = ByteArray(i.readInt()); i.readFully(b); return Json.parseToJsonElement(b.decodeToString()).jsonObject }
        val first = start()
        try {
            val hello = buildJsonObject { put("v", 1); put("id", 1); put("op", "hello"); putJsonObject("p") { put("version", 1) } }.toString().encodeToByteArray()
            DataOutputStream(first.outputStream).run { writeInt(hello.size); write(hello); flush() }
            assertTrue(read(first)["ok"]!!.jsonPrimitive.boolean)
            val second = start(); assertEquals("locked", read(second).s("code")); assertTrue(second.waitFor(20, TimeUnit.SECONDS)); assertEquals(3, second.exitValue())
            first.outputStream.close(); assertTrue(first.waitFor(30, TimeUnit.SECONDS)); assertEquals(0, first.exitValue())
        } finally { first.destroyForcibly() }
    }
}
private fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
