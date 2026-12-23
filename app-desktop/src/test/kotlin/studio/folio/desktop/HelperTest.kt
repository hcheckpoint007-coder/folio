package studio.folio.desktop

import folio.*
import kotlinx.serialization.json.*
import org.apache.pdfbox.pdmodel.*
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.*
import java.nio.file.Files
import java.util.Base64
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
        /** The message of a refusal. */
        fun fails(op: String, build: JsonObjectBuilder.() -> Unit = {}): String = raw(op, build).also { assertFalse(it["ok"]!!.jsonPrimitive.boolean, "$op should be refused") }.toString()
        fun call(op: String, build: JsonObjectBuilder.() -> Unit = {}): JsonObject = raw(op, build).also { assertTrue(it["ok"]!!.jsonPrimitive.boolean, "$op: $it") }["r"]!!.jsonObject
        fun refused(op: String, build: JsonObjectBuilder.() -> Unit = {}): String = raw(op, build).also { assertFalse(it["ok"]!!.jsonPrimitive.boolean, "$op should be refused") }["code"]!!.jsonPrimitive.content
        fun create(title: String, text: String = "", project: String = "Inbox", local: Boolean = false) = call("create") { put("kind", "NOTE"); put("title", title); put("text", text); put("project", project); put("localOnly", local) }
        fun edit(note: JsonObject, build: JsonObjectBuilder.() -> Unit) = call("edit") { put("id", note.s("id")); put("token", note.s("token")); putJsonObject("patch", build) }
        override fun close() { out.close(); worker.join(20_000); check(!worker.isAlive); helper.close() }
    }
    private fun <T> library(profile: File = folder(), use: (Client) -> T): T = Client(profile).use(use)

    /** What is only due some seconds after opening once held every closing library, and with it the quitting app, until then. */
    @Test fun closingDoesNotWaitForWhatIsDueLater() {
        val c = Client(folder()); c.call("library"); val from = System.nanoTime(); c.close(); val took = (System.nanoTime() - from) / 1_000_000; assertTrue(took < 3_000, "closing took $took ms")
    }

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

    @Test fun researchFindsKeepsAndWritesDownAndExploreShowsWhatIsTied() {
        library(folder()) { c ->
            val a = c.create("Attention is limited", "Working memory holds about four items. It may depend on age.", "Memory"); val b = c.create("Plan", "Read [attention](folio://doc/${a.s("id")}) again.", "Memory"); val hidden = c.create("Private", "Working memory holds secrets.", "Memory", local = true)
            fun ask(q: String) = c.call("inquire") { put("id", b.s("id")); put("question", q); put("project", "Memory") }
            val r = ask("how many items does working memory hold"); val found = r["found"]!!.jsonArray.map { it.jsonObject }; assertEquals("Working memory holds about four items.", found[0].s("quote")); assertEquals("Attention is limited", found[0].s("place")); assertTrue(found.none { it.s("document") == hidden.s("id") }, "A private note does not turn up beside one that syncs")
            val bold = found[0]["bold"]!!.jsonArray.map { it.jsonArray }.map { found[0].s("quote").substring(it[0].jsonPrimitive.int, it[0].jsonPrimitive.int + it[1].jsonPrimitive.int).lowercase() }; assertTrue("memory" in bold && "items" in bold, "$bold"); assertTrue(ask("zebras")["found"]!!.jsonArray.isEmpty())
            assertTrue("Keep a passage first" in c.fails("writeDown") { put("id", b.s("id")); put("question", "how many items does working memory hold"); put("project", "Memory") })
            val made = c.call("writeDown") { put("id", b.s("id")); put("question", "how many items does working memory hold"); put("project", "Memory"); putJsonArray("chosen") { addJsonObject { put("key", found[0].s("key")); put("mine", "Four, not seven.") } } }
            val text = c.call("open") { put("id", made.s("id")) }.s("text"); assertTrue("Four, not seven." in text && "about four items" in text && "folio://doc/${a.s("id")}" in text, text)
            // A private note that says the very same does not stand in the way of the one that was kept.
            val twin = c.create("Twin", "Working memory holds about four items.", "Memory", local = true); val again = c.call("writeDown") { put("id", b.s("id")); put("question", "how many items does working memory hold"); put("project", "Memory"); putJsonArray("chosen") { addJsonObject { put("key", found[0].s("key")) } } }
            assertEquals("false", c.call("open") { put("id", again.s("id")) }["localOnly"].toString()); c.edit(c.call("open") { put("id", again.s("id")) }) { put("deleted", true) }; c.edit(c.call("open") { put("id", twin.s("id")) }) { put("deleted", true) }
            // Kept from two questions, both are written down. Private words make the note private, and never go into one that syncs.
            val plan = ask("read attention again")["found"]!!.jsonArray.map { it.jsonObject }.first { it.s("document") == b.s("id") }; val two = c.call("writeDown") { put("id", b.s("id")); put("question", "what now"); putJsonArray("chosen") { addJsonObject { put("key", found[0].s("key")); put("question", "how many items does working memory hold"); put("project", "Memory") }; addJsonObject { put("key", plan.s("key")); put("question", "read attention again"); put("project", "Memory") } } }
            c.call("open") { put("id", two.s("id")) }.let { d -> assertTrue("about four items" in d.s("text") && "attention again" in d.s("text"), d.s("text")); assertEquals("false", d["localOnly"].toString()) }
            val sub = c.call("inquire") { put("id", hidden.s("id")); put("question", "working memory holds secrets"); put("project", "Memory") }["found"]!!.jsonArray.map { it.jsonObject }.first { it.s("document") == hidden.s("id") }
            fun secrets(into: String?) : JsonObjectBuilder.() -> Unit = { put("id", b.s("id")); put("question", "working memory holds secrets"); put("project", "Memory"); into?.let { put("into", it) }; putJsonArray("chosen") { addJsonObject { put("key", sub.s("key")) } } }
            assertTrue("syncs" in c.fails("writeDown", secrets(b.s("id")))); assertFalse("secrets" in c.call("open") { put("id", b.s("id")) }.s("text")); assertEquals("true", c.call("open") { put("id", c.call("writeDown", secrets(null)).s("id")) }["localOnly"].toString())
            c.edit(c.call("open") { put("id", a.s("id")) }) { put("text", "Something else now.") }; assertTrue("changed since it was found" in c.fails("writeDown") { put("id", b.s("id")); put("question", "how many items does working memory hold"); put("project", "Memory"); putJsonArray("chosen") { addJsonObject { put("key", found[0].s("key")) } } })
            val near = c.call("around") { put("id", a.s("id")) }; assertEquals(setOf("Attention is limited", "Plan"), near["docs"]!!.jsonArray.map { it.jsonObject.s("title") }.toSet() - made.s("title") - "what now"); assertTrue(near["ties"]!!.jsonArray.any { it.jsonObject.s("from") == b.s("id") && it.jsonObject.s("why") == "LINK" })
            val was = c.call("history") { put("id", a.s("id")) }["versions"]!!.jsonArray.map { it.jsonObject }; assertEquals(0, c.call("ink") { put("id", a.s("id")); put("revision", was.last().s("revision")) }["strokes"]!!.jsonArray.size); assertTrue("no longer here" in c.fails("ink") { put("id", a.s("id")); put("revision", "nope") })
        }
    }

    @Test fun whatElseFitsIsAnsweredSettledRevisedAndTakenBack() {
        val profile = folder()
        library(profile) { c ->
            c.call("school")
            fun evidence(id: String = "school-draft") = c.call("evidence") { put("id", id) }
            fun draft() = c.call("open") { put("id", "school-draft") }.s("text")
            fun JsonObject.list(k: String) = get(k)!!.jsonArray.map { it.jsonObject }
            assertTrue(evidence().list("counts").isEmpty(), "nothing is claimed before the counts are confirmed")
            val pair = evidence("school-totals").list("pairs").single(); assertEquals(setOf("MATCHED", "MEANING", "COMPLETE"), pair["says"]!!.jsonObject.keys)
            fun typed(vararg held: String, after: String = "60"): JsonObjectBuilder.() -> Unit = { for (k in listOf("people", "what", "first", "second")) put(k, pair[k]!!); put("total", "100"); put("before", "50"); put("after", after); putJsonArray("held") { held.forEach { add(it) } } }
            assertTrue("all of them are" in c.call("outlook", typed("MATCHED")).s("text")); assertTrue("41 different histories" in c.call("outlook", typed("MATCHED", "MEANING", "COMPLETE")).s("text"))
            assertEquals("true", c.call("outlook", typed("MATCHED", "MEANING", "COMPLETE", after = "160"))["wrong"].toString())
            c.call("confirmCounts") { put("id", "school-totals"); put("page", 0); put("quote", pair["quote"]!!); put("passage", "school-cited"); typed("MATCHED", "MEANING", "COMPLETE")() }
            val counts = evidence().list("counts").single(); assertEquals("school-cited", counts.s("id")); assertEquals("Exactly ten students started passing", counts.list("statements").single().list("flags").single().s("phrase"))

            val heads = c.call("library")["items"].toString()
            fun fit(both: String? = null, vararg out: String) = c.call("fit") { put("counts", "school-cited"); both?.let { put("both", it) }; putJsonArray("without") { out.forEach { add(it) } } }
            fun rows(r: JsonObject) = r.list("rows").map { it["count"].toString() }
            assertEquals(listOf("50", "10", "0", "40"), rows(fit())); assertEquals(listOf("10", "50", "40", "0"), rows(fit("10"))); assertEquals(listOf("10", "50", "40", "0"), rows(fit("-5")), "never outside what fits")
            assertEquals("How many students passed both tests?", fit()["look"]!!.jsonObject.s("ask")); assertEquals(heads, c.call("library")["items"].toString(), "trying writes nothing")

            c.call("schoolMatched"); val found = evidence().list("counts").single().list("offered").single(); assertEquals("30", found["count"].toString())
            fun record(n: String): JsonObjectBuilder.() -> Unit = { put("id", found["source"]!!); put("page", found["page"]!!); put("quote", found["quote"]!!); put("quantity", found["quantity"]!!); put("counts", "school-cited"); put("count", n) }
            assertTrue("between 10 and 50" in c.fails("confirmRecord", record("55")), "a record that cannot be true is refused and nothing is bent to fit")
            c.call("confirmRecord", record("30")); assertEquals(listOf("30", "30", "20", "20"), rows(fit())); assertEquals(listOf("50", "10", "0", "40"), rows(fit(null, "school-matched")))
            val words = draft(); val fix = fit().list("fixes").single()
            val step = c.call("changeWords") { put("id", fix["doc"]!!); put("start", fix["start"]!!); put("phrase", fix["phrase"]!!); put("to", fix["to"]!!) }.s("step")
            assertTrue("Thirty students started passing and twenty stopped passing." in draft()); assertTrue(evidence().list("counts").single().list("statements").single().list("flags").isEmpty())
            c.call("takeBack") { put("step", step) }; assertEquals(words, draft())
            c.call("dropRecord") { put("passage", evidence().list("counts").single().list("records").single()["id"]!!) }; assertEquals("41 histories fit the same two totals", fit().s("title"))

            // The exercise never carries its answer, and any table that fits is right.
            fun practise(vararg cells: String, help: Int = 0) = c.call("practice") { put("counts", "school-cited"); put("help", help); putJsonArray("answer") { cells.forEach { add(it) } } }
            assertEquals("true", practise("27", "33", "23", "17")["fits"].toString()); assertEquals("false", practise("27", "33", "23", "18")["fits"].toString()); assertEquals(2, practise(help = 2).list2("hints").size); assertTrue("One of many" in practise(help = 3).list2("hints").last())

            // Words without numbers are asked about and never scored. A question kept from them is marked as imagined.
            c.call("report"); val asked = evidence("report-draft").list("asked").single(); assertEquals(listOf("deliberately", "to save time"), asked.list("flags").map { it.s("phrase") })
            val kept = c.call("keepQuestion") { put("id", "report-draft"); put("passage", asked["passage"]!!); put("one", "To hide it"); put("other", "The review was open"); put("ask", "What do the minutes say?"); put("ifOne", "Nothing"); put("ifOther", "The review") }
            val made = kept["changed"]!!.jsonArray.single().jsonPrimitive.content; assertTrue("**Imagined, not reported**" in c.call("open") { put("id", made) }.s("text")); c.call("takeBack") { put("step", kept["step"]!!) }
            assertTrue(c.call("library")["items"]!!.jsonArray.none { it.jsonObject.s("id") == made && it.jsonObject["deleted"]?.toString() != "true" }, "taking it back puts it in the Trash")

            // A correction becomes a check only when asked, and shared without the sentence it came from.
            fun check(more: JsonObjectBuilder.() -> Unit = {}): JsonObjectBuilder.() -> Unit = { put("id", "report-draft"); put("phrase", "suppressed"); put("to", "postponed"); put("sentence", "The board suppressed the findings."); more() }
            val seen = c.call("previewCheck", check()); assertTrue(seen.list2("hits").single().contains("suppressed")); assertFalse("board" in seen["check"]!!.jsonObject.s("portable"))
            c.call("saveCheck", check()); val mine = evidence("report-draft"); assertEquals("suppressed", mine.list("caught").single().s("phrase")); assertTrue(evidence().list("caught").isEmpty(), "only in its own project")
            c.call("saveCheck") { put("id", "report-draft"); put("recipe", mine.list("checks").single()["id"]!!); put("on", "false") }; assertTrue(evidence("report-draft").list("caught").isEmpty())
        }
    }
    @Test fun whatIsPrivateNeitherShowsNorCountsBesideANoteThatIsNot() = library { c ->
        fun JsonObject.list(k: String) = get(k)!!.jsonArray.map { it.jsonObject }
        fun evidence(id: String) = c.call("evidence") { put("id", id) }
        fun draft(title: String, text: String, local: Boolean) = c.call("create") { put("kind", "DRAFT"); put("title", title); put("text", text); put("project", "School record"); put("localOnly", local) }.s("id")
        c.call("school"); c.call("schoolMatched")
        val secret = draft("Secret", "The head suppressed the figures.", true); val open = draft("Open", "The head suppressed nothing.", false)
        fun check(shown: String, doc: String): JsonObjectBuilder.() -> Unit = { put("id", shown); put("doc", doc); put("phrase", "suppressed"); put("to", "withheld"); put("sentence", "The head suppressed the figures.") }
        assertTrue(c.call("previewCheck", check(open, open)).list2("hits").none { "Secret" in it }, "a private draft is not named beside one that is not")
        c.call("saveCheck", check(open, secret)) // Learned in the private draft while the open one is on screen.
        assertEquals("suppressed", evidence(secret).list("caught").single().s("phrase")); val beside = evidence(open)
        assertTrue(beside.list("caught").isEmpty() && beside.list("checks").isEmpty() && "head suppressed" !in beside.toString(), "nor what was learned from it")
        // A private record settles the counts for a private note only.
        val pair = evidence("school-totals").list("pairs").single(); assertEquals("school-cited", pair.s("passage"))
        c.call("confirmCounts") { put("id", "school-totals"); put("page", 0); for (k in listOf("quote", "passage", "people", "what", "first", "second")) put(k, pair[k]!!); put("total", "100"); put("before", "50"); put("after", "60"); putJsonArray("held") { add("MATCHED"); add("MEANING"); add("COMPLETE") } }
        val found = evidence("school-draft").list("counts").single().list("offered").single(); assertEquals("100", found["total"].toString())
        c.call("confirmRecord") { put("id", found["source"]!!); put("page", found["page"]!!); put("quote", found["quote"]!!); put("quantity", found["quantity"]!!); put("counts", "school-cited"); put("count", "30"); put("of", "100") }
        c.edit(c.call("open") { put("id", "school-matched") }) { put("localOnly", true) }
        val mine = draft("Mine", "Exactly 30 students started passing [C](folio://excerpt/school-cited).", true)
        fun histories(id: String) = c.call("fit") { put("id", id); put("counts", "school-cited") }.s("title")
        assertEquals("One history is left", histories(mine)); assertEquals("41 histories fit the same two totals", histories("school-draft"))
        assertEquals("Follows from the counts.", evidence(mine).list("counts").single().list("statements").single { it.s("doc") == mine }.s("note")); assertTrue(evidence("school-draft").list("counts").single().list("records").isEmpty())
    }
    /** The Mac asks, reads, changes and keeps an answer the way the tablet does, and nothing here needs a model. */
    @Test fun anAnswerIsADocumentThatCanBeReadChangedAndKept() = library { c ->
        c.call("study"); c.call("confirmValues") { put("id", "study-paper-a"); put("page", 1); put("index", 0) }
        val ask: JsonObjectBuilder.() -> Unit = { put("id", "study-draft"); put("question", "Does retrieval practice help after a week?") }
        val a = c.call("look", ask); val id = a.s("id"); fun JsonObject.parts() = getValue("sections").jsonArray.map { it.jsonObject }
        assertEquals("On this device", a.s("route")); assertTrue(a.parts().any { x -> x["blocks"]!!.jsonArray.any { it.jsonObject["part"]!!.jsonPrimitive.content == "QUOTE" } }, a.toString().take(600)); assertTrue(a.getValue("sources").jsonArray.isNotEmpty())
        val q = a.parts().first { it.s("source").startsWith(">") }.s("id")
        val mine = c.call("answerDo") { put("answer", id); put("do", "edit"); put("section", q); put("text", "My **own** words, and ${'$'}${'$'} x = \\frac{1}{2} ${'$'}${'$'}") }; val now = mine.parts().first { it.s("id") == q }; assertEquals("Your wording", now.s("why")); assertEquals(2, now.getValue("versions").jsonArray.size)
        val back = c.call("answerDo") { put("answer", id); put("do", "choose"); put("section", q); put("version", "0") }.parts().first { it.s("id") == q }; assertTrue(back.s("source").startsWith(">"))
        val words = c.call("answerKeep") { put("answer", id); putJsonArray("sections") { add(q) }; put("into", "study-draft") }; assertTrue("folio://" in words.s("text") && "*AI ·" !in words.s("text"), words.s("text")); assertTrue(words.s("tag").startsWith("folio-answer:"))
        val draft = c.call("answerKeep") { put("answer", id); putJsonArray("sections") { add(q) } }; assertTrue("folio://" in c.call("open") { put("id", draft["id"]!!) }.s("text"))
        assertEquals(id, c.call("answersOf") { put("id", "study-draft") }.getValue("items").jsonArray.single().jsonObject.s("id")); assertEquals("true", c.call("answerOpen") { put("answer", id) }["again"].toString())
        assertEquals("missing", c.refused("answerOpen") { put("answer", "0000000000") })
    }
    @Test fun aPassageLeftOutStaysOutUntilItIsBroughtBack() = library { c ->
        c.call("study"); fun look() = c.call("look") { put("id", "study-draft"); put("question", "Does retrieval practice help after a week?") }
        fun JsonObject.parts() = getValue("sections").jsonArray.map { it.jsonObject }
        val a = look(); val q = a.parts().first { it.s("source").startsWith(">") }; val n = a.getValue("sources").jsonArray.size; val less = c.call("answerDo") { put("answer", a.s("id")); put("do", "leave"); put("section", q.s("id")) }; assertEquals(1, less.getValue("left").jsonArray.size)
        val again = look(); assertTrue(again.parts().none { it.s("plain") == q.s("plain") }, again.toString().take(400)); assertTrue("left out" in again.parts().last().s("plain")); val key = again.getValue("left").jsonArray.single().jsonObject["key"]!!
        c.call("answerDo") { put("answer", again.s("id")); put("do", "back"); put("key", key) }; assertEquals(n, look().getValue("sources").jsonArray.size)
    }
    /** An answer is as private as everything it was made from, and a document that is gone counts as private. */
    @Test fun whatAnAnswerWasMadeFromDecidesWhereItMayGo() = library { c ->
        c.call("study"); fun JsonObject.parts() = getValue("sections").jsonArray.map { it.jsonObject }
        fun JsonObject.from() = getValue("sources").jsonArray.map { it.jsonObject }
        fun ask(how: String, more: JsonObjectBuilder.() -> Unit = {}): JsonObjectBuilder.() -> Unit = { put("id", "study-draft"); put("question", "Why?"); put("selection", "Retrieval practice improves memory."); put("provider", how); put("model", "openrouter/free"); more() }
        val paper = c.call("open") { put("id", "study-paper-a") }; val passage = paper["passages"]!!.jsonArray.first().jsonObject
        // Ticked passages and words of a paper are sources of their own, with their page; one's own words are not evidence.
        val a = c.call("asked", ask("MOCK") { put("selected", "study-paper-a"); put("page", "0"); putJsonArray("excerpts") { add(passage["id"]!!) } }); assertEquals(2, a.from().size, a.from().toString()); assertTrue(a.from().all { "p. " in it.s("place") && it.s("link").startsWith("folio://") && it["own"].toString() == "false" }, a.from().toString())
        assertEquals("true", c.call("asked", ask("MOCK")).from().single()["own"].toString()); val shown = c.call("sends", ask("ROUTER") { putJsonArray("excerpts") { add(passage["id"]!!) } }).s("text"); assertTrue(passage.s("quote") in shown && "[E2]" in shown, shown)
        assertEquals("long", c.refused("asked", ask("MOCK") { put("selection", "word ".repeat(7000)) })); assertEquals("missing", c.refused("sends", ask("ROUTER") { putJsonArray("excerpts") { add("nowhere") } }))
        // Another wording, or the rest, says what it sends and where to before it is sent.
        val q = a.parts().first().s("id"); val next = c.call("sends", ask("ROUTER") { put("answer", a.s("id")); put("section", q); put("how", "SIMPLER") }); assertTrue(next.s("to").startsWith("OpenRouter") && next.s("cost") == "free" && a.parts().first().s("source").take(30) in next.s("text") && passage.s("quote") !in next.s("text"), next.toString()); assertEquals("false", next["two"].toString())
        val better = c.call("asked", ask("MOCK") { put("answer", a.s("id")); put("section", q); put("how", "SIMPLER") }); assertEquals(a["whole"], better["whole"]); assertNotNull(better.parts().first { it.s("id") == q }["waiting"])
        c.edit(c.call("open") { put("id", "study-paper-a") }) { put("localOnly", true) }
        c.call("outside") { put("allowed", true) }; try {
            assertEquals("true", c.call("sends", ask("ROUTER") { putJsonArray("said") { add(a.s("id")) } })["private"].toString()); assertEquals("private", c.refused("asked", ask("ROUTER") { put("key", "x"); putJsonArray("said") { add(a.s("id")) } })); assertEquals("private", c.refused("asked", ask("ROUTER") { put("key", "x"); putJsonArray("from") { add("not-there") } }))
            assertEquals("private", c.refused("asked", ask("ROUTER") { put("key", "x"); put("answer", a.s("id")); put("section", q); put("how", "SIMPLER") }))
        } finally { c.call("outside") { put("allowed", false) } }
        val into: JsonObjectBuilder.() -> Unit = { put("answer", a.s("id")); putJsonArray("sections") { add(q) }; put("into", "study-draft") }
        assertEquals("private", c.refused("answerKeep", into)); val own = c.call("answerKeep") { put("answer", a.s("id")); putJsonArray("sections") { add(q) } }; assertEquals("true", c.call("open") { put("id", own["id"]!!) }["localOnly"].toString())
        c.edit(c.call("open") { put("id", "study-draft") }) { put("localOnly", true) }; assertEquals("false", c.call("answerKeep", into)["already"].toString()); c.call("answerDo") { put("answer", a.s("id")); put("do", "kept"); putJsonArray("sections") { add(q) }; put("doc", "study-draft") }; assertEquals("true", c.call("answerKeep", into)["already"].toString())
        // What can be corrected is exactly what is there: looking and saving again changes nothing.
        val part = a.parts().first(); val same = c.call("answerDo") { put("answer", a.s("id")); put("do", "edit"); put("section", q); put("text", part["source"]!!) }; assertEquals(better.parts().first()["versions"], same.parts().first()["versions"])
    }
    /** A figure is worked out here for every place a slider stops at. Values that are kept become a version, and the first one stays. */
    @Test fun aFigureIsTriedOutAndKeptWithoutAskingAnyone() = library { c ->
        c.call("study"); fun JsonObject.parts() = getValue("sections").jsonArray.map { it.jsonObject }
        val found = c.call("live") { put("found", "My idea\ny = ax² + bx + c\nWork by softmax(QKᵀ / √dₖ)") }["items"]!!.jsonArray.map { it.jsonObject }; assertEquals(listOf("graph", "attention"), found.map { it.s("kind") })
        val g = found[0]; val a = c.call("drawing") { put("id", "study-draft"); put("kind", "graph"); put("text", g["text"]!!); put("selection", "y = ax² + bx + c") }; val part = a.parts().single(); assertEquals("FOLIO", part.s("by")); val live = part["blocks"]!!.jsonArray.single().jsonObject["live"]!!.jsonObject; assertEquals(121, live["tracks"]!!.jsonArray[0].jsonObject["x"]!!.jsonArray.size)
        fun go(now: String?, more: JsonObjectBuilder.() -> Unit) = c.call("live") { put("kind", "graph"); put("text", live["text"]!!); now?.let { put("now", it) }; more() }
        val one = go(null) { put("name", "b"); put("value", "-2") }; assertTrue(one["says"]!!.jsonArray.map { it.jsonObject }.any { it["moved"].toString() == "true" && "x = 1" in it.s("text") }, one["says"].toString())
        val near = go(one.s("text")) { put("zoom", "in") }; assertTrue("x: -2.5 to 2.5" in near.s("text"), near.s("text")); assertEquals("figure", c.refused("live") { put("kind", "graph"); put("text", live["text"]!!); put("name", "a"); put("value", "much") })
        val kept = c.call("answerDo") { put("answer", a.s("id")); put("do", "values"); put("section", part.s("id")); put("block", "0"); put("kind", "graph"); put("text", one["text"]!!) }.parts().single(); assertEquals("Your values", kept.s("why")); assertEquals(2, kept["versions"]!!.jsonArray.size); assertTrue("b = -2" in kept.s("source")); val more = c.call("answerDo") { put("answer", a.s("id")); put("do", "figure"); put("kind", "attention"); put("text", found[1]["text"]!!) }; assertEquals(2, more.parts().size)
        val into = c.call("answerKeep") { put("answer", a.s("id")); putJsonArray("sections") { more.parts().forEach { add(it["id"]!!) } }; put("into", "study-draft") }.s("text"); assertTrue("0.731059" in into && "| x | y |" in into && "```" !in into, into)
    }
    /** What someone expects is kept in their words, and the result stays out of what Folio finds until they open it. */
    @Test fun anExpectationIsKeptAndItsResultStaysClosed() = library { c ->
        c.call("study"); val shut = c.call("holdable") { put("id", "study-draft") }["items"]!!.jsonArray.map { it.jsonObject }; val item = shut.first { it.s("link") == "folio://excerpt/study-cited" }; assertTrue(shut.none { "72%" in it.s("name") }, "A place tells nothing about what stands there")
        fun look() = c.call("look") { put("id", "study-draft"); put("question", "Does retrieval practice help after 24 hours?") }.toString()
        assertTrue("recalled 72%" in look())
        assertEquals("request", c.refused("expect") { put("id", "study-draft"); put("words", " "); putJsonArray("held") { add(item["link"]!!) } }); val d = c.call("expect") { put("id", "study-draft"); put("words", "I expect the gap to be at least 20 points."); put("mind", "a small gap"); putJsonArray("held") { add(item["link"]!!) }; putJsonArray("rests") {} }; val id = d.s("id")
        assertFalse("recalled 72%" in look(), "The closed result was found"); val before = c.call("expected") { put("id", id) }; assertEquals("I expect the gap to be at least 20 points.", before.s("words")); assertEquals("", before.s("result")); assertFalse("72%" in before.toString())
        val open = c.call("expected") { put("id", id); put("do", "open") }; assertTrue("72%" in open.s("result")); assertTrue(open.s("verdict").startsWith("Not as expected: it is 14 percentage points") && "you have not confirmed" in open.s("verdict"), open.s("verdict")); assertNull(open["changed"]); val said = c.call("expected") { put("id", id); put("text", open["text"]!!); put("do", "mind"); put("yes", true); put("why", "it is smaller") }; assertEquals("true", said["changed"].toString()); assertEquals("it is smaller", said.s("why"))
        assertFalse("recalled 72%" in look(), "Only the saved note opens it"); c.edit(c.call("open") { put("id", id) }) { put("text", said["text"]!!) }; assertTrue("recalled 72%" in look()); assertEquals("true", c.call("expected") { put("id", "study-draft") }["none"].toString())
    }
    /** What stood in the project before a paper came, and a column the person named. Neither asks a model. */
    @Test fun whatWasThoughtBeforeAndAColumnOfOnesOwn() = library { c ->
        c.call("study"); val a = c.call("look") { put("id", "study-paper-a"); put("question", "x"); put("before", true) }; assertTrue(a["sections"].toString().let { "came into this library on" in it && "not always what you believed" in it }, a["sections"].toString()); assertEquals("What did I think before this paper?", a.s("question"))
        val t = c.call("answerDo") { put("answer", a["id"]!!); put("do", "edit"); put("section", "s1"); put("text", "| Passage | When |\n|---|---|\n| Mine | now |") }; val b = c.call("answerDo") { put("answer", t["id"]!!); put("do", "column"); put("section", "s1"); put("name", "dose") }; assertTrue("Not stated" in b["sections"].toString() && "dose" in b["sections"].toString())
        c.call("boardGather") { put("id", "study-draft"); put("finding", "It fades.") }; assertTrue(c.call("library")["items"].toString().contains("2 cards: It fades."))
    }
    @Test fun wordingsAreComparedAndReasoningIsExported() = library { c ->
        c.call("study"); val r = c.call("reword") { put("old", "It helps all students, and it lasts."); put("new", "It helps most students, and it may last."); putJsonArray("takes") { add(0) } }; assertEquals("It helps most students, and it lasts.", r.s("result")); assertEquals(2, r["changes"]!!.jsonArray.size)
        val a = c.call("look") { put("id", "study-draft"); put("question", "Does retrieval practice help after 24 hours?") }; val ids: JsonObjectBuilder.() -> Unit = { put("answer", a["id"]!!); putJsonArray("sections") { a["sections"]!!.jsonArray.forEach { add(it.jsonObject["id"]!!) } } }; val room = folder(); val to = File(room, "r.zip")
        assertTrue(c.call("reasoning", ids)["leaves"]!!.jsonArray.any { "not quoted" in it.toString() }); assertEquals(0, room.list()!!.size); c.call("reasoning") { ids(); put("path", to.path) }; val inside = java.util.zip.ZipFile(to).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes().decodeToString() } }; assertEquals(setOf("explanation.md", "manifest.json"), inside.keys); assertTrue(inside.values.none { "folio://" in it || "study-" in it })
        c.edit(c.call("open") { put("id", "study-draft") }) { put("localOnly", true) }; assertEquals("private", c.refused("reasoning", ids))
    }
    /** A board is a note: each change gives new words for the editor, and nothing it points at is touched. */
    @Test fun aBoardPointsAtThingsAndMovesOnlyItself() = library { c ->
        c.call("study"); fun JsonObject.cards() = getValue("cards").jsonArray.map { it.jsonObject }
        val before = c.call("library")["items"].toString(); val b = c.call("boardGather") { put("id", "study-draft"); put("finding", "It fades within a week."); putJsonArray("passages") { add("folio://excerpt/study-cited") } }; val id = b.s("id")
        val v = c.call("board") { put("id", id) }; assertEquals(3, v.cards().size); assertEquals(setOf("asked here", "cited for this"), v["lines"]!!.jsonArray.map { it.jsonObject.s("why") }.toSet()); assertTrue(v.cards().any { "72%" in it.s("words") && it.s("state") == "HERE" }); val f = v.cards().first { it.s("state") == "OWN" }
        val moved = c.call("boardDo") { put("id", id); put("text", v["text"]!!); put("do", "move"); put("card", f["id"]!!); put("x", "-40"); put("y", "900") }; assertEquals("-40", moved.cards().first { it.s("id") == f.s("id") }["x"].toString()); assertEquals(v["text"], c.call("board") { put("id", id) }["text"], "Nothing is saved before the editor has it"); assertEquals("request", c.refused("boardDo") { put("id", id); put("do", "connect"); put("card", f["id"]!!); put("to", f["id"]!!); put("words", "x") })
        c.edit(c.call("open") { put("id", id) }) { put("text", moved["text"]!!) }; assertEquals("-40", c.call("board") { put("id", id) }.cards().first { it.s("id") == f.s("id") }["x"].toString()); assertEquals("true", c.call("board") { put("id", "study-draft") }["none"].toString()); assertEquals(1, c.call("boards") { put("id", "study-draft") }["items"]!!.jsonArray.size)
        val more = c.call("boardGather") { put("id", "study-draft"); put("board", id); put("finding", "Another thought."); putJsonArray("passages") { add("folio://excerpt/study-cited") } }; assertEquals(id, more.s("id")); assertEquals(4, c.call("board") { put("id", id) }.cards().size); assertEquals("private", c.refused("boardGather") { put("id", "study-draft"); put("board", id); put("finding", "x"); put("private", true) })
        val after = c.call("library")["items"]!!.jsonArray.filter { it.jsonObject.s("id") != id }.toString(); assertEquals(Json.parseToJsonElement(before).jsonArray.map { it.jsonObject.s("id") }.toSet(), Json.parseToJsonElement(after).jsonArray.map { it.jsonObject.s("id") }.toSet())
    }
    /** What was made from a private note reaches no board and no record that syncs, and a closed result shows in no list, search or panel. */
    @Test fun nothingPrivateOrClosedSlipsThroughASideDoor() = library { c ->
        c.call("study"); val secret = c.call("create") { put("title", "Diary of doubts"); put("kind", "NOTE"); put("project", "Memory study"); put("localOnly", true) }; val sid = secret.s("id"); val board = c.call("boardGather") { put("id", "study-draft"); put("finding", "It fades.") }.s("id")
        assertEquals("private", c.refused("boardDo") { put("id", board); put("do", "add"); put("link", "folio://doc/$sid"); put("words", "Diary of doubts"); put("x", "0"); put("y", "0") }); val a = c.call("asked") { put("id", "study-draft"); put("question", "Why?"); put("selection", "Some words."); put("provider", "MOCK"); put("model", "fixture"); putJsonArray("from") { add("study-draft"); add(sid) } }; val part = a["sections"]!!.jsonArray[0].jsonObject["id"]!!
        val onto: JsonObjectBuilder.() -> Unit = { put("id", "study-draft"); put("answer", a["id"]!!); putJsonArray("sections") { add(part) } }; assertEquals("private", c.refused("boardGather") { onto(); put("board", board) }); assertEquals("true", c.call("open") { put("id", c.call("boardGather", onto)["id"]!!) }["localOnly"].toString())
        c.call("exerciseRecord") { put("id", "study-draft"); put("do", "keep") }; val shut = c.call("exerciseRecord") { put("id", "study-draft"); put("answer", a["id"]!!); put("do", "keep") }["note"]!!; assertEquals("true", c.call("open") { put("id", shut) }["localOnly"].toString()); assertNotEquals(shut, c.call("exerciseRecord") { put("id", "study-draft") }["note"])
        val d = c.call("expect") { put("id", sid); put("words", "I expect the gap to be at least 20 points."); putJsonArray("held") { add("folio://excerpt/study-cited") }; putJsonArray("rests") {} }; assertEquals("true", d["localOnly"].toString()); fun shows(x: JsonObject) = "recalled 72%" in x.toString()
        assertFalse(shows(c.call("choices") { put("id", "study-draft"); put("q", "recalled retrieval") })); assertFalse(shows(c.call("links") { put("id", d["id"]!!) })); assertFalse(shows(c.call("reviewQueue") {})); assertFalse(shows(c.call("look") { put("id", "study-draft"); put("question", "Does retrieval practice help after 24 hours?") }))
    }
    @Test fun practiceIsCheckedHereAndRecordedOnlyWhenAsked() = library { c ->
        c.call("study"); val a = c.call("look") { put("id", "study-draft"); put("question", "Does retrieval practice help after 24 hours?") }; val x = c.call("exercises") { put("answer", a["id"]!!) }; val t = x["tasks"]!!.jsonArray.map { it.jsonObject }.first { it.s("skill") == "POINTS" }; assertTrue(x["memory"]!!.jsonArray.isNotEmpty())
        fun judge(typed: String) = c.call("exerciseJudge") { put("skill", t["skill"]!!); put("n", t["n"]!!); put("typed", typed) }
        assertEquals("true", judge("14 points")["right"].toString()); assertEquals("false", judge("24.1%")["right"].toString()); assertTrue(judge("24.1%").s("slip").isNotEmpty()); assertNull(judge("many")["right"]); assertTrue("Line 1" in c.call("exerciseJudge") { put("steps", "72 - 58 = 15") }["says"].toString()); assertNotEquals(t["n"], c.call("exerciseFresh") { put("skill", t["skill"]!!); put("n", t["n"]!!); put("seed", "7") }["n"])
        val record: (String?) -> JsonObject = { what -> c.call("exerciseRecord") { put("id", "study-draft"); what?.let { put("do", it) }; put("what", t["title"]!!); put("right", true); put("note", "72, 58 → 14") } }; record("add"); assertNull(record(null)["note"], "Nothing is kept before someone asks"); record("keep"); val r = record("add"); assertTrue("Right without help once" in r["standing"].toString(), r.toString()); val note = r["note"]!!; assertTrue("72, 58 → 14" in c.call("open") { put("id", note) }.s("text")); assertNull(record("forget")["note"]); assertEquals("[]", record(null)["standing"].toString())
    }
    @Test fun askingIsBoundedPrivateAndNeverPaidForTwice() = library { c ->
        c.call("study"); fun ask(provider: String, more: JsonObjectBuilder.() -> Unit = {}): JsonObjectBuilder.() -> Unit = { put("id", "study-draft"); put("question", "Why?"); put("selection", "Retrieval practice improves memory."); put("provider", provider); put("model", "fixture"); more() }
        val first = c.call("asked", ask("MOCK")); assertTrue(first.getValue("sections").jsonArray.isNotEmpty()); assertEquals("false", first["again"].toString()); val twice = c.call("asked", ask("MOCK")); assertEquals("true", twice["again"].toString()); assertEquals(first.s("id"), twice.s("id"))
        val sent = c.call("sends", ask("ROUTER") { put("model", "openrouter/free") }); assertEquals("free", sent.s("cost")); assertTrue("[E1] Retrieval practice improves memory." in sent.s("text")); assertFalse("study-draft" in sent.s("text"))
        assertEquals("cost not known", c.call("sends", ask("CLAUDE")).s("cost"))
        c.call("outside") { put("allowed", true) }; try {
            assertEquals("unpriced", c.refused("asked", ask("CLAUDE") { put("key", "sk-ant-none") })); c.call("aiLimits") { put("reach", "LOCAL") }; assertEquals("local", c.refused("asked", ask("CLAUDE") { put("key", "sk-ant-none") })); c.call("aiLimits") { put("reach", "BALANCED") }
            c.edit(c.call("open") { put("id", "study-draft") }) { put("localOnly", true) }; assertEquals("private", c.refused("asked", ask("ROUTER") { put("model", "openrouter/free"); put("key", "x") }))
        } finally { c.call("outside") { put("allowed", false) } }
        val l = c.call("aiLimits") { put("one", "0.10"); put("month", "2") }; assertEquals("0.1", l["one"].toString()); assertTrue(l.getValue("record").jsonArray.any { it.jsonObject.s("cost") == "Opened again, nothing sent" }); assertEquals("0", c.call("aiLimits") { put("clear", "answers") }["answers"].toString())
    }
    @Test fun aLongHandwrittenPageIsShownInFullAndPrintedOnSheets() {
        val d = Doc(title = "Long", strokes = (0..60).map { Stroke(order = it.toLong(), samples = listOf(Sample(80f, 100f + it * 60f), Sample(500f, 120f + it * 60f))) })
        assertTrue(loadPage(d, 0, null).height > 3600f); val out = java.io.ByteArrayOutputStream(); flattened(d, null, out)
        org.apache.pdfbox.Loader.loadPDF(out.toByteArray()).use { pdf -> assertEquals(d.sheets(0).size, pdf.numberOfPages); assertTrue(pdf.numberOfPages >= 4); assertEquals(768f, pdf.getPage(1).mediaBox.height, 1f) }
    }
    private fun JsonObject.list2(k: String) = get(k)!!.jsonArray.map { it.jsonPrimitive.content }

    @Test fun aCorrectedPaperIsReviewedAcceptedAndTakenBackAsOneStep() {
        val profile = folder()
        library(profile) { c ->
            c.call("study"); assertTrue("corrected paper" !in c.call("library").toString())
            fun evidence() = c.call("evidence") { put("id", "study-draft") }
            fun draft() = c.call("open") { put("id", "study-draft") }.s("text")
            assertTrue(evidence()["threads"]!!.jsonArray.isEmpty(), "nothing is claimed before values are confirmed")
            val found = c.call("evidence") { put("id", "study-paper-a") }["unconfirmed"]!!.jsonArray.single().jsonObject
            assertEquals(listOf("72%", "58%", "14 points"), listOf(found.s("first"), found.s("second"), found.s("gap")))
            c.call("confirmValues") { put("id", "study-paper-a"); put("page", 1); put("index", 0) }
            val thread = evidence()["threads"]!!.jsonArray.single().jsonObject
            assertEquals("study-cited", thread.s("id")); assertTrue(thread["columns"]!!.jsonArray.single().jsonObject["rects"]!!.jsonArray.isNotEmpty())
            assertEquals("study-paper-b", thread["proposed"]!!.jsonArray.single().jsonObject.s("source"))
            c.call("confirmValues") { put("id", "study-paper-b"); put("page", 0); put("index", thread["proposed"]!!.jsonArray.single().jsonObject["index"]!!) }
            assertEquals(2, evidence()["threads"]!!.jsonArray.single().jsonObject["columns"]!!.jsonArray.size)

            // A trial answers and leaves nothing behind.
            val heads = c.call("library")["items"].toString()
            val tried = c.call("trial") { put("id", "study-draft"); put("evidence", "study-cited"); putJsonObject("values") { put("study-cited/0", "62") } }
            assertEquals("4 points", tried["columns"]!!.jsonArray[0].jsonObject.s("gap"))
            assertEquals("Not available without Sample A 2026", c.call("trial") { put("id", "study-draft"); put("evidence", "study-cited"); putJsonArray("without") { add("study-paper-a") } }["columns"]!!.jsonArray[0].jsonObject.s("gapWords"))
            assertEquals(heads, c.call("library")["items"].toString())

            c.call("studyCorrection")
            val waiting = evidence()["corrections"]!!.jsonArray.single().jsonObject
            assertEquals("72%" to "62%", waiting["old"]!!.jsonObject.s("first") to waiting["new"]!!.jsonObject.s("first"))
            assertEquals(2, waiting["new"]!!.jsonObject["page"]!!.jsonPrimitive.int); assertTrue(waiting["new"]!!.jsonObject["rects"]!!.jsonArray.isNotEmpty(), "the new place is found in the real PDF")
            val touched = waiting["touches"]!!.jsonArray.single().jsonObject
            assertEquals("14%" to "4 percentage points", touched["edits"]!!.jsonArray.single().jsonObject.let { it.s("before") to it.s("after") })
            val before = draft()
            val done = c.call("acceptCorrection") { put("id", waiting.s("id")); putJsonArray("sentences") { addJsonObject { put("doc", "study-draft"); put("start", touched["start"]!!) } } }
            assertTrue("by 4 percentage points for at least a week in everyone. [Sample A 2027, p. 3]" in draft())
            val after = evidence(); assertTrue(after["corrections"]!!.jsonArray.isEmpty())
            val flags = after["threads"]!!.jsonArray.single().jsonObject["statements"]!!.jsonArray.single().jsonObject["flags"]!!.jsonArray.map { it.jsonObject.s("phrase") }
            assertEquals(listOf("at least a week", "everyone"), flags, "accepting the number does not settle the interpretation")
            assertTrue(c.call("history") { put("id", "study-draft") }["versions"]!!.jsonArray.map { it.jsonObject.s("text") }.let { it.any { t -> "14%" in t } && it.any { t -> "4 percentage" in t } })
            val keeping = c.call("keepWords") { put("id", "study-draft"); put("evidence", "study-cited"); put("phrase", "everyone") }
            assertTrue(c.call("open") { put("id", "study-draft") }["tags"].toString().contains("folio-kept:"), "kept with the draft"); c.call("takeBack") { put("step", keeping.s("step")) }
            // Once back, both documents are as they were and the correction waits again.
            c.call("takeBack") { put("step", done.s("step")) }
            assertEquals(before, draft()); assertEquals(1, evidence()["corrections"]!!.jsonArray.size)
            c.refused("takeBack") { put("step", done.s("step")) }
            // A second reader of the old proposal cannot apply it over newer words.
            c.call("acceptCorrection") { put("id", waiting.s("id")); putJsonArray("sentences") {} }
            c.refused("acceptCorrection") { put("id", waiting.s("id")); putJsonArray("sentences") {} }
            c.refused("changeWords") { put("id", "study-draft"); put("start", 3); put("phrase", "not there"); put("to", "x") }
        }
        Store(profile).use { assertTrue(it.conflicts().isEmpty()) }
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

    @Test fun aHighlightTakenAwayComesBackWithTheIdItsCitationsUse() = library { c ->
        val file = File(folder(), "paper.pdf"); paper(file, "Attention is a limited resource", "that memory has to share", "and this line was not chosen")
        val d = c.call("import") { put("path", file.path) }.s("id")
        fun at(vararg lines: Int) = c.call("anchor") { put("id", d); put("page", 0); putJsonArray("rects") { lines.forEach { box(it) } } }
        fun passages() = c.call("open") { put("id", d) }["passages"]!!.jsonArray.map { it.jsonObject }
        val made = c.call("excerpt") { put("id", d); at(0).forEach { (k, v) -> put(k, v) }; put("style", "Highlight"); put("claim", "Capacity") }; val id = made.s("excerpt"); val before = passages().single()
        // Moved to another line, then put back where it was.
        val moved = c.call("excerpt") { put("id", d); put("excerpt", id); at(2).forEach { (k, v) -> put(k, v) } }; assertContains(passages().single().s("quote"), "not chosen")
        val back = c.call("excerpt") { put("id", d); put("excerpt", id); put("asIn", moved.s("was")) }; assertEquals(before, passages().single())
        c.call("excerpt") { put("id", d); put("excerpt", id); put("asIn", back.s("was")) }; assertContains(passages().single().s("quote"), "not chosen")
        // Taken away and brought back, with another highlight made in between, which stays.
        val gone = c.call("excerpt") { put("id", d); put("excerpt", id); put("remove", true) }; assertTrue(passages().isEmpty())
        val other = c.call("excerpt") { put("id", d); at(1).forEach { (k, v) -> put(k, v) }; put("style", "Highlight") }.s("excerpt")
        c.call("excerpt") { put("id", d); put("excerpt", id); put("asIn", gone.s("was")) }; assertEquals(listOf(id, other), passages().map { it.s("id") }); assertEquals("Capacity", passages().first().s("claim"))
        val draft = c.create("Draft"); assertContains(c.call("citation") { put("excerpt", id); put("into", draft.s("id")) }.s("text"), "folio://excerpt/$id")
        assertEquals("refused", c.refused("excerpt") { put("id", d); put("excerpt", id); put("asIn", "never") }); assertEquals(2, passages().size)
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

    /** A note is kept on this Mac until somebody says otherwise. Going back to its words of an earlier day is not saying so. */
    @Test fun goingBackToAnEarlierVersionKeepsANotePrivate() = library { c ->
        val n = c.create("Diary", "first words"); c.edit(c.call("open") { put("id", n.s("id")) }) { put("text", "second words") }; c.edit(c.call("open") { put("id", n.s("id")) }) { put("localOnly", true) }
        val old = c.call("history") { put("id", n.s("id")) }["versions"]!!.jsonArray.map { it.jsonObject }.last(); c.call("restore") { put("id", n.s("id")); put("revision", old.s("revision")) }
        c.call("open") { put("id", n.s("id")) }.let { d -> assertEquals("first words", d.s("text")); assertEquals("true", d["localOnly"].toString()) }
        // Turned off in words, it stays off.
        c.edit(c.call("open") { put("id", n.s("id")) }) { put("localOnly", false) }; assertEquals("false", c.call("open") { put("id", n.s("id")) }["localOnly"].toString())
    }
    /** Before a file is made, the app can say what private words would be in it. */
    @Test fun aDraftSaysWhichPrivateNotesItWouldTakeAlong() = library { c ->
        c.call("study"); fun held(id: String, kind: String) = c.call("exportHolds") { put("id", id); put("kind", kind) }.let { it["own"].toString() to it["sources"]!!.jsonArray.map { t -> t.jsonPrimitive.content } }
        assertEquals("false" to emptyList(), held("study-draft", "draft")); val paper = c.call("open") { put("id", "study-paper-a") }; c.edit(paper) { put("localOnly", true) }
        assertEquals("false" to listOf(paper.s("title")), held("study-draft", "draft")); assertEquals("false" to emptyList(), held("study-draft", "markdown")); assertEquals("true", held("study-paper-a", "annotated").first)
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

    /** A daily backup keeps its PDFs in the folder beside it. Choosing its file in Import brings them too, and names what is not whole. */
    @Test fun importingABackupBringsItsPdfsAndNamesItsGaps() {
        val first = folder(); val copies = folder(); library(first) { c -> c.call("study") }
        val (copy, papers) = Store(first).use { s -> folio.Backups.write(s, copies) to s.list(true).filter { it.pdfHash != null } }; assertTrue(papers.isNotEmpty())
        val second = folder(); library(second) { c ->
            val r = c.call("import") { put("path", copy.path) }; assertTrue(r.s("records").toInt() > 0); assertNull(r["told"])
            for (p in papers) assertTrue(File(c.call("open") { put("id", p.id) }.s("pdf")).isFile, p.id)
        }
        val lost = papers.first(); assertTrue(File(copies, "blobs/${lost.pdfHash}").delete())
        library(folder()) { c -> val told = c.call("import") { put("path", copy.path) }.s("told"); for (p in papers.filter { it.pdfHash == lost.pdfHash }.take(3)) assertTrue(p.title.take(20) in told, told) }
    }

    @Test fun aNoteThatWasPrivateOnceSaysThatItStillDoesNotSync() = library(folder()) { c ->
        val a = c.create("Was private", "Words", local = true); assertNull(a["staysHere"])
        c.edit(a) { put("localOnly", false) }
        val now = c.call("open") { put("id", a.s("id")) }; assertEquals("false", now["localOnly"].toString()); assertEquals("true", now["staysHere"].toString())
        val copy = c.call("duplicate") { put("id", a.s("id")) }; assertEquals("false", copy["localOnly"].toString()); assertNull(copy["staysHere"])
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

    @Test fun pastedTextAndLinksAreCapturedIntoTheInboxWithTheirSourceOnlyWhenGiven() {
        Client(File(folder(), "library"), Memory()).use { c ->
            val preview = c.call("captureParts") { put("text", "Spacing helps.\nhttps://example.org/spacing") }
            assertEquals("Spacing helps.", preview.s("quote")); assertEquals("https://example.org/spacing", preview.s("url"))
            val saved = c.call("capture") { put("text", "Spacing helps.\nhttps://example.org/spacing"); put("observation", "Try it Friday.") }
            assertEquals("Inbox", saved.s("project")); assertEquals("Spacing helps.", saved.s("title"))
            assertTrue(saved.s("text").contains("> Spacing helps.\n\nTry it Friday."))
            val plain = c.call("capture") { put("text", "No link here") }
            assertFalse(plain.s("text").contains("Source:"))
            // Inbox items carry when they arrived, so the Inbox can be grouped by it; filed items do not.
            val filed = c.call("create") { put("title", "Elsewhere"); put("project", "Writing") }
            val items = c.call("library")["items"]!!.jsonArray.map { it.jsonObject }
            assertTrue(items.first { it.s("id") == saved.s("id") }.containsKey("added"))
            assertFalse(items.first { it.s("id") == filed.s("id") }.containsKey("added"))
            assertEquals("capture", c.refused("capture") { put("text", "   ") })
            assertEquals("capture", c.refused("captureParts") { })
        }
    }

    @Test fun scannedPagesAreReadOnlyOnRequestAndFoundWithTheirSourceNamed() {
        val profile = File(folder(), "library")
        Client(profile, Memory()).use { c ->
            // A page with no text of its own, as a scan has.
            val pdf = File(folder(), "scan.pdf")
            org.apache.pdfbox.pdmodel.PDDocument().use { d -> d.addPage(org.apache.pdfbox.pdmodel.PDPage()); d.save(pdf) }
            c.call("import") { put("path", pdf.path) }
            val queued = c.call("readingQueue") { put("recognizer", "vision-3") }["pages"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf(0), queued.map { it["page"]!!.jsonPrimitive.int })
            assertTrue(File(queued.single().s("pdf")).isFile)
            c.call("pageReading") { put("hash", queued.single().s("hash")); put("page", 0); put("recognizer", "vision-3"); put("rotation", 90); put("text", "A heading\nInterleaved practice works")
                putJsonArray("rects") { for (top in listOf(.1, .3)) addJsonObject { put("left", .1); put("top", top); put("right", .9); put("bottom", top + .05) } } }
            assertEquals(0, c.call("readingQueue") { put("recognizer", "vision-3") }["pages"]!!.jsonArray.size, "a turned page is read once")
            val withReading = c.call("search") { put("q", "interleaved"); put("recognizer", "vision-3") }["hits"]!!.jsonArray.map { it.jsonObject }
            assertEquals("machine", withReading.single().s("source"))
            assertEquals(0.3f, withReading.single()["rects"]!!.jsonArray.single().jsonObject["top"]!!.jsonPrimitive.float, "only the line with the word")
            assertTrue(c.call("search") { put("q", "interleaved") }["hits"]!!.jsonArray.isEmpty(), "reading off: machine text is not searched")
            assertTrue(File(profile, "derived/page-readings.db").isFile)
            c.call("readingsClear")
            assertEquals(0, c.call("readingsCount")["count"]!!.jsonPrimitive.int)
        }
    }

    /** A PDF whose pages hold these lines of text; `firstNumbered` prints page labels from 101 on that page. */
    private fun paperPdf(file: File, pages: List<String>, firstNumbered: Int? = null) {
        org.apache.pdfbox.pdmodel.PDDocument().use { d ->
            val font = org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA)
            for (text in pages) {
                val page = org.apache.pdfbox.pdmodel.PDPage(); d.addPage(page)
                org.apache.pdfbox.pdmodel.PDPageContentStream(d, page).use { c -> c.beginText(); c.setFont(font, 12f); c.newLineAtOffset(72f, 700f); c.showText(text); c.endText() }
            }
            if (firstNumbered != null) d.documentCatalog.pageLabels = org.apache.pdfbox.pdmodel.common.PDPageLabels(d).apply {
                setLabelItem(0, org.apache.pdfbox.pdmodel.common.PDPageLabelRange().apply { style = org.apache.pdfbox.pdmodel.common.PDPageLabelRange.STYLE_ROMAN_LOWER })
                setLabelItem(firstNumbered, org.apache.pdfbox.pdmodel.common.PDPageLabelRange().apply { style = org.apache.pdfbox.pdmodel.common.PDPageLabelRange.STYLE_DECIMAL; start = 101 })
            }
            d.save(file)
        }
    }

    @Test fun versionsAreFoundByDoiAndACitationFollowsTheQuotationToTheRevisedEdition() {
        Client(File(folder(), "library"), Memory()).use { c ->
            val quote = "Visits doubled in the hour after sunrise."
            val first = File(folder(), "original.pdf").also { paperPdf(it, listOf("Methods", quote)) }
            val second = File(folder(), "revised.pdf").also { paperPdf(it, listOf("Preface", "Methods, revised", quote), firstNumbered = 1) }
            c.call("import") { put("path", first.path) }; c.call("import") { put("path", second.path) }
            val papers = c.call("library")["items"]!!.jsonArray.map { it.jsonObject }.filter { it.s("kind") == "PDF" }
            val original = papers.first { it.s("pages") == "2" }.s("id"); val revised = papers.first { it.s("pages") == "3" }.s("id")
            assertTrue(c.call("versions") { put("id", original) }["versions"]!!.jsonArray.isEmpty(), "no identifier, no suggestion")
            c.call("linkVersion") { put("id", original); put("other", revised) }
            assertEquals("LINKED", c.call("versions") { put("id", original) }["versions"]!!.jsonArray.single().jsonObject.s("kind"))
            c.call("unlinkVersion") { put("id", original) }
            assertTrue(c.call("versions") { put("id", original) }["versions"]!!.jsonArray.isEmpty(), "unlinked again")
            for (id in listOf(original, revised)) { val token = c.call("open") { put("id", id) }.s("token")
                c.call("edit") { put("id", id); put("token", token); putJsonObject("patch") { putJsonObject("source") { put("doi", "https://doi.org/10.5555/Example.Wren") } } } }
            val found = c.call("versions") { put("id", original) }["versions"]!!.jsonArray.single().jsonObject
            assertEquals(revised, found.s("id")); assertEquals("SAME_WORK", found.s("kind"))
            val passage = c.call("excerpt") { put("id", original); put("page", 1); put("label", "2"); put("quote", quote)
                putJsonArray("rects") { addJsonObject { put("left", .1); put("top", .1); put("right", .9); put("bottom", .2) } } }.s("excerpt")
            val draft = c.call("create") { put("kind", "DRAFT"); put("title", "Draft"); put("text", "> $quote\n\n[Wren, p. 2](folio://excerpt/$passage)\n") }.s("id")
            val listed = c.call("versions") { put("id", original) }["passages"]!!.jsonArray.single().jsonObject
            assertEquals(draft, listed["citedIn"]!!.jsonArray.single().jsonObject.s("id"))
            val moved = c.call("reattach") { put("from", original); put("excerpt", passage); put("to", revised) }
            assertEquals("true", moved.s("moved")); assertEquals("102", moved.s("label"))
            val text = c.call("open") { put("id", draft) }.s("text")
            assertTrue("p. 102](folio://excerpt/${moved.s("excerpt")})" in text && passage !in text, text)
            val reworded = c.call("excerpt") { put("id", original); put("page", 0); put("quote", "A sentence in neither edition at all.")
                putJsonArray("rects") { addJsonObject { put("left", .1); put("top", .1); put("right", .9); put("bottom", .2) } } }.s("excerpt")
            assertEquals("false", c.call("reattach") { put("from", original); put("excerpt", reworded); put("to", revised) }.s("moved"))
        }
    }

    @Test fun confirmedHandwritingIsWorkedOutTriedAndFollowedBackWithoutAWrite() {
        Client(File(folder(), "library"), Memory()).use { c ->
            c.call("season"); val before = c.call("library")["items"].toString()
            fun sums(vararg tried: Pair<String, String>) = c.call("sums") { put("id", "season-notes"); putJsonObject("trying") { tried.forEach { (k, v) -> put(k, v) } } }["lines"]!!.jsonArray.map { it.jsonObject }.associateBy { it.s("title") }
            val now = sums(); assertEquals("22.5 kg", now.getValue("need").s("result")); assertEquals("0.25 kg × 90", now.getValue("need").s("filled")); assertEquals("false", now.getValue("need")["moved"].toString()); assertEquals(setOf("need", "daily", "days"), now.keys)
            now.getValue("daily").let { assertEquals("Sample G 2026" to "0.25", it.s("cite") to it.s("number")); assertNull(it["doubt"]) }
            val tried = sums("days" to "120"); assertEquals("30 kg" to "22.5 kg", tried.getValue("need").let { it.s("tried") to it.s("result") }); assertEquals("22.5 kg", sums("days" to "a lot").getValue("need").s("tried"))
            val past = c.call("past") { put("id", "season-notes"); put("line", now.getValue("need").s("id")) }; assertEquals("need = daily × days → 22.5 kg", past.s("words")); assertEquals("confirmed", past["moments"]!!.jsonArray.single().jsonObject.s("turn"))
            c.call("study"); val draft = c.call("open") { put("id", "study-draft") }.s("text"); assertEquals("written", c.call("past") { put("id", "study-draft"); put("start", draft.length / 2) }["moments"]!!.jsonArray.first().jsonObject.s("turn"))
            assertEquals("missing", c.refused("past") { put("id", "season-notes"); put("line", "nothing") }); assertTrue(c.call("library")["items"].toString().contains(before.substring(2, 60)))
        }
    }

    @Test fun aBackupIsCheckedWithoutChangingTheLibraryAndTheCheckedCopyIsNamed() {
        Client(File(folder(), "library"), Memory()).use { c ->
            c.call("create") { put("title", "Kept"); put("text", "Something to keep") }
            val name = c.call("backup")["items"]!!.jsonArray.first().jsonObject.s("name")
            val before = c.call("library")["items"]!!.jsonArray.size
            val r = c.call("checkBackup") { put("name", name) }
            assertEquals("true", r.s("ok"), r.toString()); assertTrue(r.s("summary").contains("1 document (1 note"), r.s("summary"))
            assertEquals(before, c.call("library")["items"]!!.jsonArray.size)
            assertEquals(name, c.call("backups").s("verified"))
            assertEquals("missing", c.refused("checkBackup") { put("name", "folio-none.folio") })
        }
    }

    @Test fun handwritingReadOnThisMacIsFoundAtItsInkStaysOutOfTheLibraryAndYieldsToReviewedText() {
        val profile = File(folder(), "library"); val source = File(folder(), "ink.folio")
        fun line(name: String, y: Float, page: Int = 0) = (0 until 4).map { i -> Stroke(id = "$name$i", page = page, order = (y * 10 + i).toLong(),
            samples = (0..8).map { k -> Sample(80f + i * 50 + k * 4, y + (if (k % 2 == 0) 0f else 18f), k * 8L) }) }
        Store(folder()).use { s -> s.save(Doc(id = "n", title = "Field notes", pages = 2, strokes = line("a", 100f) + line("b", 300f) + line("c", 200f, 1)))
            s.save(Doc(id = "gone", title = "Trashed", deleted = true, strokes = line("z", 100f))); source.outputStream().use { s.exportArchive(it) } }
        fun JsonObject.lines() = this["lines"]!!.jsonArray.map { it.jsonObject }
        fun JsonObject.hits() = this["hits"]!!.jsonArray.map { it.jsonObject }
        Client(profile, Memory()).use { c ->
            c.call("import") { put("path", source.path) }
            fun queue() = c.call("inkQueue") { put("ink", "v1"); put("limit", 2) }.lines()
            fun answer(lines: List<JsonObject>, text: (Int) -> String) = c.call("inkReadings") { put("ink", "v1"); putJsonArray("readings") {
                lines.forEachIndexed { i, l -> addJsonObject { put("key", l.s("key")); put("text", text(i)) } } } }
            fun find(q: String, on: Boolean = true) = c.call("search") { put("q", q); if (on) put("ink", "v1") }.hits()
            val before = c.call("open") { put("id", "n") }.s("token")
            val first = queue(); assertEquals(2, first.size)
            assertEquals("\u0089PNG", String(Base64.getDecoder().decode(first[0].s("image")).copyOf(4), Charsets.ISO_8859_1))
            answer(first) { listOf("sunrise counts", "")[it] }
            val rest = queue(); assertEquals(1, rest.size, "a line read as nothing is not asked again, and reading goes on where it stopped")
            answer(rest) { "winter feeders" }
            assertTrue(queue().isEmpty(), "Trash is never read")
            val hit = find("winter").single()
            assertEquals("ink", hit.s("source")); assertEquals("1", hit.s("page")); assertEquals("c0", hit.s("stroke"))
            assertEquals(setOf("c0", "c1", "c2", "c3"), hit["strokes"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
            assertTrue(find("winter", on = false).isEmpty(), "off: not searched")
            assertEquals(before, c.call("open") { put("id", "n") }.s("token"), "reading makes no revision")
            // A person's transcript of the same line wins, and opens all the ink it covers.
            c.call("transcripts") { put("id", "n"); put("text", "winter feeding"); putJsonArray("strokes") { for (i in 0..3) add("c$i") } }
            val reviewed = find("winter").single()
            assertFalse(reviewed.s("source", "") == "ink"); assertEquals(4, reviewed["strokes"]!!.jsonArray.size)
            assertTrue(find("feeders").isEmpty(), "the guess under reviewed ink is gone")
            assertTrue(queue().isEmpty(), "reviewed ink is not read")
            val out = File(folder(), "all.folio"); c.call("export") { put("path", out.path); put("kind", "archive") }
            assertFalse("sunrise" in out.readText(Charsets.ISO_8859_1), "readings are in no archive")
            c.call("inkClear"); assertTrue(find("sunrise").isEmpty())
        }
        // A Mac that stopped half way goes on from the lines it has.
        Client(profile, Memory()).use { c -> assertEquals(2, c.call("inkQueue") { put("ink", "v1"); put("limit", 9) }.lines().size) }
    }

    @Test fun copiesAlsoGoToAChosenFolderAfterAPreviewAndAMissingFolderIsReportedNotRecreated() {
        val drive = File(folder(), "drive").apply { mkdirs(); File(this, "mine.txt").writeText("mine") }
        val profile = File(folder(), "library")
        Client(profile, Memory()).use { c ->
            c.call("create") { put("title", "Kept"); put("text", "Something to keep"); put("localOnly", true) }
            val plan = c.call("backupPlacePlan") { put("into", drive.path) }
            assertEquals("1", plan.s("private")); assertTrue(plan.s("bytes").toLong() > 0)
            assertEquals(listOf("mine.txt"), drive.list()!!.toList(), "the preview wrote nothing there")
            assertFalse(c.call("backups").containsKey("place"))
            val place = c.call("backupPlaceSet") { put("into", drive.path) }["place"]!!.jsonObject
            assertEquals("", place.s("error")); val mine = File(place.s("folder"))
            assertEquals(1, Backups.list(mine).size)
            assertTrue(Backups.check(Backups.list(mine).single(), File(folder(), "scratch")).ok)
            // The drive goes away: the backup itself still works, the problem is named, and no folder is invented.
            val away = File(drive.parentFile, "away"); assertTrue(drive.renameTo(away))
            val missing = c.call("backup")["place"]!!.jsonObject
            assertTrue(missing.s("error").contains("not there"), missing.s("error")); assertFalse(drive.exists())
            assertTrue(away.renameTo(drive))
            assertEquals("", c.call("backup")["place"]!!.jsonObject.s("error")); assertTrue(Backups.list(mine).size >= 2)
            assertFalse(c.call("backupPlaceOff").containsKey("place")); assertTrue(Backups.list(mine).isNotEmpty(), "turning it off deletes nothing")
            c.refused("backupPlaceSet") { put("into", profile.path) }
            assertEquals("missing", c.refused("backupPlacePlan") { put("into", File(drive, "none").path) })
            assertEquals("mine", File(drive, "mine.txt").readText())
        }
    }

    @Test fun templatesMakeFreshDocumentsAndTheReviewQueueForgetsWhatWasResolved() {
        Client(File(folder(), "library"), Memory()).use { c ->
            val outline = c.call("template") { put("template", "DRAFT_OUTLINE"); put("project", "Writing") }
            assertEquals("DRAFT", outline.s("kind")); assertEquals("Writing", outline.s("project")); assertTrue(outline.s("text").contains("## Objection"))
            assertEquals("request", c.refused("template") { put("template", "SCRIPT") })
            // The review of a private paper names it, so it stays here too.
            val pdf = File(folder(), "secret.pdf").also { paper(it, "A private paper.") }
            val shut = c.call("import") { put("path", pdf.path); put("project", "Writing") }.let { d -> c.edit(d) { put("localOnly", true) } }
            val review = c.call("template") { put("template", "PAPER_REVIEW"); put("project", "Writing"); put("paper", shut.s("id")) }
            assertEquals("true", review.s("localOnly")); assertEquals("false", c.call("template") { put("template", "PAPER_REVIEW"); put("project", "Writing") }.s("localOnly"))
            c.call("create") { put("title", "Qs"); put("project", "Writing"); put("text", "- [ ] Recount March\nIs winter different?\n") }
            val items = c.call("reviewQueue") { put("project", "Writing") }["items"]!!.jsonArray.map { it.jsonObject }
            assertEquals(setOf("Recount March", "Is winter different?"), items.filter { it.s("kind") == "QUESTION" }.map { it.s("text") }.toSet())
            val left = c.call("reviewQueue") { put("project", "Writing"); putJsonArray("resolved") { add(items.first().s("key")) } }["items"]!!.jsonArray
            assertEquals(items.size - 1, left.size)
        }
    }

    @Test fun twoDevicesAreListedRenamedAndRevokedOneAtATime() {
        val profile = File(folder(), "library"); val secrets = Memory()
        val tabA = Store(folder()); val phoneB = Store(folder())
        try {
            Client(profile, secrets).use { c ->
                fun pair(name: String): folio.transport.Endpoint {
                    val ready = c.call("invite") { put("address", "127.0.0.1") }
                    return folio.transport.Peer(folio.transport.Endpoint.parse(ready.s("invitation"))).use { it.pair(name) }
                }
                val a = pair("Galaxy Tab S10")
                // A second device is added beside the first, not instead of it.
                val b = pair("Pixel 9")
                val two = c.call("sync")
                val rows = two["devices"]!!.jsonArray.map { it.jsonObject }
                assertEquals(listOf("Galaxy Tab S10", "Pixel 9"), rows.map { it.s("name") })
                assertTrue(rows.none { it.toString().contains(a.credential) || it.toString().contains(b.credential) }, "no credential leaves the helper")
                c.create("Shared note", "for both")
                folio.transport.Peer(a).use { it.sync(tabA) }
                val one = waitFor(c, "A's receipt") { st -> st["devices"]!!.jsonArray.first().jsonObject["pending"]!!.jsonPrimitive.int == 0 }
                assertTrue(one["devices"]!!.jsonArray.last().jsonObject["pending"]!!.jsonPrimitive.int > 0, "B still owed it")
                assertNotEquals("SYNCED", one.state(), "not synced while one device is still owed a change")
                val id = rows.last().s("id")
                c.call("renameDevice") { put("id", id); put("name", "Lab phone") }
                assertEquals("Lab phone", c.call("sync")["devices"]!!.jsonArray.last().jsonObject.s("name"))
                val after = c.call("revokeDevice") { put("id", id) }
                assertEquals(listOf("Galaxy Tab S10"), after["devices"]!!.jsonArray.map { it.jsonObject.s("name") })
                assertTrue(after["paired"]!!.jsonPrimitive.boolean)
                assertFailsWith<Exception> { folio.transport.Peer(b).use { it.sync(phoneB) } }
                c.create("Later", "only A")
                folio.transport.Peer(a).use { it.sync(tabA) }
                assertNotNull(tabA.list().firstOrNull { it.title == "Later" })
            }
        } finally { tabA.close(); phoneB.close() }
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

    @Test fun aRestoreNamesThePapersItHadToLeaveOut() {
        val home = folder(); val profile = File(home, "library"); val file = File(home, "paper.pdf"); paper(file, "A line in a synthetic paper")
        library(profile) { c ->
            c.create("Kept note", "Words"); c.call("import") { put("path", file.path) }; val name = c.call("backup")["items"]!!.jsonArray.single().jsonObject.s("name")
            val blob = File(home, "library Backups/blobs").listFiles()!!.single(); blob.writeBytes(blob.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
            val r = c.call("restoreBackup") { put("name", name); put("into", File(home, "restored").path) }; assertEquals(listOf("paper"), r["left"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
        Store(File(home, "restored")).use { s -> assertEquals(listOf("Kept note"), s.list().map { it.title }) }
    }

    @Test fun aLibraryWithADamagedNoteOpensAndSaysWhichPartIsLost() {
        val profile = File(folder(), "library"); val words = "XyTornWordsZz"
        val (whole, torn) = library(profile) { c -> c.create("Whole", "Kept words").s("id") to c.create("Torn", words).s("id") }
        // Other letters where the note's words stand on the disk, as a failing disk would leave them.
        val hurt = profile.walkTopDown().filter { it.isFile }.count { f ->
            val b = f.readBytes(); val t = String(b, Charsets.ISO_8859_1); if (words !in t) return@count false
            f.writeBytes(t.replace(words, words.reversed()).toByteArray(Charsets.ISO_8859_1)); true }
        assertTrue(hurt > 0, "the words stand somewhere")
        Client(profile, backupDelay = 0).use { c ->
            assertEquals("Kept words", c.call("open") { put("id", whole) }.s("text")); c.fails("open") { put("id", torn) }
            c.edit(c.call("open") { put("id", whole) }) { put("text", "Kept words and more") }; assertEquals("Another", c.create("Another", "x").s("title"))
            val until = System.nanoTime() + 60_000_000_000L; fun said() = c.events.any { "damaged in this library" in it.toString() }
            while (!said() && System.nanoTime() < until) { c.call("backups"); Thread.sleep(50) }
            assertTrue(said(), c.events.toString())
        }
        library(profile) { c -> assertEquals("Kept words and more", c.call("open") { put("id", whole) }.s("text")) }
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

    @Test fun aNoteForAnIPadIsExportedAndMergedWhenItComesBack(): Unit = library { c ->
        val n = c.create("Trip", "hotel\nflights\nfood").s("id"); val f = java.io.File(folder(), "Trip.folio.json")
        c.call("export") { put("kind", "note"); put("id", n); put("path", f.path) }
        val there = kotlinx.serialization.json.Json.parseToJsonElement(f.readText()).jsonObject; f.writeText(JsonObject(there + ("text" to JsonPrimitive("hotel\nflights\nfood and water"))).toString())
        assertEquals(n, c.call("import") { put("path", f.path) }.s("id")); assertEquals("hotel\nflights\nfood and water", c.call("open") { put("id", n) }.s("text"))
        f.writeText("{\"name\": \"not a note\"}"); assertFails { c.call("import") { put("path", f.path) } }; Unit
    }

    @Test fun aPrivateNoteIsNeverNamedInOneThatSyncsAndANoteIsNeverOverwrittenAsADeck() = library { c ->
        val words = "Tomato seedlings need potting compost and shade in April"
        val open = c.create("Garden plan", words).s("id"); val mine = c.create("Secret garden diary", "$words before the hospital visit", local = true).s("id")
        fun text(id: String) = c.call("open") { put("id", id) }.s("text")
        fun flow(name: String, id: String, vararg input: Pair<String, String>) = c.call("flow") { put("name", name); put("id", id); putJsonObject("input") { input.forEach { put(it.first, it.second) } } }
        assertContains(flow("connect", mine).toString(), "Link From This Note"); assertFalse("Secret" in flow("connect", open).toString())
        val before = text(open); flow("connect", mine, "link" to open, "step" to "link"); assertContains(text(mine), "folio://doc/$open"); assertEquals(before, text(open))
        assertContains(flow("connect", open, "link" to mine, "step" to "link").toString(), "is private and this note is not"); assertEquals(before, text(open))
        // Lines between rules are a person's own way of writing, not slides Folio made.
        val ruled = c.call("create") { put("kind", "DRAFT"); put("title", "Minutes"); put("project", "Inbox"); put("text", "# Monday\nWe met.\n---\n# Tuesday\nWe met again, and I will write to Ana.") }.s("id"); val was = text(ruled)
        val deck = flow("slides", ruled, "step" to "keep").s("open"); assertEquals(was, text(ruled)); assertTrue(deck != ruled)
        flow("slides", deck, "step" to "keep", "t.0" to "A new title"); assertContains(text(deck), "A new title")
    }

    @Test fun whatWasSentForAnswersIsCountedAndClearingKeepsTheMonth() {
        val profile = File(folder(), "library").apply { mkdirs() }; val now = System.currentTimeMillis()
        folio.answer.Purse(File(profile, "answers.purse")).apply { setLimits(1_000_000_000, 5_000_000_000); reserve("one", "Claude key", "a-model", 20_000_000); done("one", 10_000_000, 1200, 340, 900); again("Claude key", "a-model") }
        File(profile, "usage.tsv").writeText("${now + 60_000}\tCLAUDE\tother\t10\t20\n")
        library(profile) { c ->
            val rows = c.call("usage")["rows"]!!.jsonArray.map { it.jsonPrimitive.content.split("\t") }; assertEquals(listOf(listOf("other", "10", "20"), listOf("a-model", "1200", "340")), rows.map { it.drop(2) })
            c.call("usageClear"); assertTrue(c.call("usage")["rows"]!!.jsonArray.isEmpty())
        }
        assertEquals(10_000_000, folio.answer.Purse(File(profile, "answers.purse")).spent())
    }

    @Test fun everyWorkflowRunsHereAndACorrectionIsOneStep() = library { c ->
        fun JsonObject.rows() = this["rows"]!!.jsonArray.map { it.jsonObject }
        fun JsonObject.said() = rows().mapNotNull { (it["text"] ?: it["label"])?.jsonPrimitive?.content }
        val n = c.create("Print job", "# Printing\nPrint 15 copies at ₹8 each\nRoom 15\nThe feeder receives three visits per minute.\n# Costs\n2x + 3 = 11\n2x = 14").s("id")
        fun flow(name: String, vararg input: Pair<String, String>) = c.call("flow") { put("name", name); put("id", n); putJsonObject("input") { input.forEach { put(it.first, it.second) } } }
        fun text() = c.call("open") { put("id", n) }.s("text")
        c.call("left") { put("id", n); put("page", 0) }
        flow("total"); assertContains(text(), "15 × ₹8 = ₹120")
        flow("checklist", "step" to "keep"); assertContains(text(), "- [ ] Print 15 copies"); assertContains(flow("checklist", "step" to "keep").said().toString(), "nothing new to keep")
        val deck = flow("slides", "step" to "keep").s("open"); assertContains(c.call("open") { put("id", deck) }.s("text"), "Print 15 copies")
        val pick = flow("correct").rows().first { it["label"]?.jsonPrimitive?.content?.startsWith("15  ·  “Print 15") == true }; assertContains(pick.s("label"), "4 linked")
        val set = pick["set"]!!.jsonObject.map { it.key to it.value.jsonPrimitive.content }.toTypedArray()
        assertContains(flow("correct", *set, "to" to "12", "step" to "whatif").said().toString(), "only a what-if"); assertContains(text(), "₹120")
        val kept = flow("correct", *set, "to" to "12", "step" to "keep"); assertContains(kept.said().toString(), "left flagged for review")
        assertContains(text(), "12 × ₹8 = ₹96"); assertContains(text(), "- [ ] Print 12 copies"); assertContains(text(), "Room 15")
        assertContains(flow("catch").said().toString(), "still need review: Slide"); assertFalse("Two amounts differ" in flow("catch").said().toString())
        flow("undoCorrection"); assertContains(text(), "15 × ₹8 = ₹120"); assertFalse("still need" in flow("catch").said().toString())
        assertContains(flow("check").said().toString(), "?  2x = 14")
        for (f in Flows.NAMES.map { it.first } - setOf("total", "cards")) assertTrue(flow(f).rows().isNotEmpty(), f)
        assertContains(flow("teach", "step" to "try", "say" to "wrong").said().toString(), "It starts with"); assertContains(flow("find", "q" to "feeder visits").said().toString(), "three visits per minute")
        assertContains(flow("map").toString(), "Costs"); assertContains(c.call("open") { put("id", flow("exam", "step" to "keep", "minutes" to "60").s("open")) }.s("text"), "Exam plan")
        // The links are on the notes, so they are in an archive and reach the other devices.
        assertTrue(c.call("open") { put("id", n) }.toString().contains("folio-use:"))
    }
}
private fun JsonObject.s(key: String) = this[key]!!.jsonPrimitive.content
private fun JsonObject.s(key: String, missing: String) = this[key]?.jsonPrimitive?.content ?: missing
