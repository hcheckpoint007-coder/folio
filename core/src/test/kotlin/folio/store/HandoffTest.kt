package folio.store

import folio.*
import folio.correct.Said
import kotlinx.serialization.json.*
import kotlin.test.*

class HandoffTest {
    private val dir = java.nio.file.Files.createTempDirectory("handoff").toFile(); private val store = Store(java.io.File(dir, "library")); private val h = Handoff(store)
    @AfterTest fun end() { store.close(); dir.deleteRecursively() }
    private fun JsonObject.with(vararg p: Pair<String, JsonElement>) = JsonObject(this + p).toString().encodeToByteArray()
    private fun file(id: String) = Json.parseToJsonElement(h.write(id).decodeToString()).jsonObject

    @Test fun workOnBothSidesIsMergedAndNothingIsWrittenOver() {
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "Trip", text = "hotel\nflights\nfood")); val f = file("n1")
        store.save(store.get("n1")!!.copy(text = "hotel booked\nflights\nfood"))
        val back = h.read(f.with("text" to JsonPrimitive("hotel\nflights\nfood and water"), "folioEdit" to JsonPrimitive("e1")))
        assertEquals("hotel booked\nflights\nfood and water", back.text); assertTrue(store.conflicts().isEmpty())
        assertEquals(listOf("e1"), file("n1")["folioGot"]!!.jsonArray.map { it.jsonPrimitive.content }, "the iPad can see its change arrived")
        assertEquals(store.headId("n1"), h.read(f.with("text" to JsonPrimitive("hotel\nflights\nfood and water"))).let { store.headId("n1") }, "the same file again changes nothing")
        // The same line changed on both sides: both versions are kept for the person to choose.
        val g = file("n1"); store.save(store.get("n1")!!.copy(text = "hotel A\nflights\nfood and water")); h.read(g.with("text" to JsonPrimitive("hotel B\nflights\nfood and water")))
        assertEquals(setOf("hotel A", "hotel B"), store.conflicts().map { it.doc.text.lines().first() }.toSet())
    }
    @Test fun aNoteWithNoKnownStartIsACopyAndABadFileIsRefused() {
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "Trip", text = "mine")); val f = JsonObject(file("n1") - "folioBase")
        val copy = h.read(f.with("text" to JsonPrimitive("theirs"))); assertNotEquals("n1", copy.id); assertEquals("mine", store.get("n1")!!.text)
        for (bad in listOf("", "[]", "{}", "{\"id\":\"../x\",\"title\":\"a\"}", "PK")) assertFailsWith<Said>(bad) { h.read(bad.encodeToByteArray()) }
        assertEquals(2, store.list().size); assertTrue(Handoff.looksLikeNote("{\"id\"".encodeToByteArray())); assertFalse(Handoff.looksLikeNote("PK\u0003\u0004".encodeToByteArray()))
    }
    @Test fun aNoteTheIPadAppWroteIsReadCorrectedAndHandedBack() {
        val file = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app-ios/FolioTests/from-ipad.json") }.first { it.exists() }
        val d = h.read(file.readBytes()); assertEquals("from-ipad", d.id); assertEquals(Kind.NOTE, d.kind); assertTrue(d.strokes.single().samples.size > 5); assertEquals(d, store.get(d.id))
        // The links the iPad made are the links used here: both the count and the price lead to the total.
        val uses = folio.correct.Links.of(d); assertEquals(2, uses.size); val q = folio.correct.Quantities.of(d.text)[0]; assertEquals(setOf(q.key, folio.correct.Quantities.of(d.text)[1].key), uses.map { it.from.key }.toSet())
        val a = folio.correct.Anchor(d.id, q.key, "15"); val plan = folio.correct.Ripple.plan(a, "12", uses); assertEquals("Total for copies: 12 × ₹8 = ₹96", plan.changes.single().newLine)
        val back = file(d.id); assertEquals(store.headId(d.id), back["folioBase"]!!.jsonPrimitive.content); assertEquals(1, back["folioGot"]!!.jsonArray.size)
        h.read(h.write(d.id)); assertEquals(1, store.list().size)
    }
    private fun text(v: String) = "text" to JsonPrimitive(v)
    private fun edit(v: String) = "folioEdit" to JsonPrimitive(v)
    private fun sent(vararg v: String) = "folioSent" to JsonArray(v.map(::JsonPrimitive))
    @Test fun anEditBackToEarlierWordsIsAnEdit() {
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "List", text = "- [ ] milk")); store.save(store.get("n1")!!.copy(text = "- [x] milk"))
        val f = file("n1"); assertEquals("- [ ] milk", h.read(f.with(text("- [ ] milk"), edit("e1"))).text); assertEquals("- [ ] milk", store.get("n1")!!.text)
        val head = store.headId("n1"); h.read(f.with(text("- [ ] milk"), edit("e1"))); assertEquals(head, store.headId("n1"), "the same file again changes nothing")
    }
    @Test fun aSecondFileFromTheSameIPadCopyFollowsTheFirst() {
        val ink = Stroke("s1", 0, samples = listOf(Sample(1f, 1f), Sample(2f, 2f))); fun strokes(vararg s: Stroke) = "strokes" to Json { encodeDefaults = true }.encodeToJsonElement(s.toList())
        store.save(Doc(id = "n1", kind = Kind.NOTE, title = "Trip", text = "hotel")); val f = file("n1")
        h.read(f.with(text("hotel\nflights"), strokes(ink), edit("e1"))); store.save(store.get("n1")!!.copy(text = "hotel booked\nflights"))
        assertEquals(1, store.get("n1")!!.strokes.size)
        // The iPad never took the note back: its second file has the line it wrote before, longer, and not the stroke, which was erased.
        val back = h.read(f.with(text("hotel\nflights on Friday"), strokes(), edit("e2"), sent("e0", "e1")))
        assertTrue(store.conflicts().isEmpty()); assertEquals("hotel booked\nflights on Friday", back.text); assertTrue(back.strokes.isEmpty(), "what was erased stays erased")
        assertEquals(listOf("e1", "e2"), file("n1")["folioGot"]!!.jsonArray.map { it.jsonPrimitive.content })
    }
    @Test fun aNoteMadeOnTheIPadGrowsHereAndACopyIsMadeOnce() {
        store.save(Doc(id = "other", kind = Kind.DRAFT, title = "Shape", text = "one")); val f = JsonObject(file("other") - "folioBase" + ("id" to JsonPrimitive("new")))
        h.read(f.with(edit("e1"))); assertEquals("one\ntwo", h.read(f.with(text("one\ntwo"), edit("e2"), sent("e1"))).text); assertEquals(2, store.list().size)
        // Nothing says what this one was made from: a copy, and the same file again opens that copy.
        val copy = h.read(f.with(text("three"), edit("e9"))); assertNotEquals("new", copy.id); assertEquals(copy.id, h.read(f.with(text("three"), edit("e9"))).id); assertEquals(3, store.list().size)
    }
    @Test fun aFileNeverMakesAPrivateNoteShareableMovesItOrTrashesIt() {
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "Private", text = "one", project = "Health", localOnly = true)); val f = file("n1")
        val open = arrayOf("localOnly" to JsonPrimitive(false), "project" to JsonPrimitive("Inbox"), "deleted" to JsonPrimitive(true))
        val merged = h.read(f.with("text" to JsonPrimitive("one, more"), *open)); assertEquals("one, more", merged.text); assertTrue(merged.localOnly); assertEquals("Health", merged.project); assertFalse(merged.deleted)
        // Made private after the file was made, or with no known start: still private.
        val copy = h.read(JsonObject(f - "folioBase").with("text" to JsonPrimitive("other"), *open)); assertNotEquals("n1", copy.id); assertTrue(copy.localOnly); assertEquals("Health", copy.project); assertFalse(copy.deleted)
        store.save(Doc(id = "n2", kind = Kind.DRAFT, title = "Open", text = "one", project = "Trip")); val g = file("n2"); store.save(store.get("n2")!!.copy(localOnly = true)); val two = h.read(g.with("text" to JsonPrimitive("two"), "folioEdit" to JsonPrimitive("p1"))); assertTrue(two.localOnly); assertEquals("two", two.text)
        assertTrue(store.conflicts().isEmpty(), "there is no second version that says it is not private")
        assertFailsWith<Said> { h.read(object : java.io.InputStream() { override fun read() = '{'.code; override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill('{'.code.toByte(), off, off + len); return len } }) }; assertFailsWith<Said> { h.read("[".repeat(200_000).encodeToByteArray()) }
    }
    /** The original is in Trash and the file does not say what it was made from: the words that came are in the library, as was said. */
    @Test fun aCopyOfANoteInTrashIsNotInTrash() {
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "Trip", text = "one")); val f = JsonObject(file("n1") - "folioBase"); store.save(store.get("n1")!!.copy(deleted = true))
        val copy = h.read(f.with("text" to JsonPrimitive("one and two"))); assertFalse(copy.deleted); assertEquals("one and two", copy.text); assertTrue(store.get("n1")!!.deleted)
    }
    /** A file says which versions it came from, so a device that has it is never taken back to an older one. */
    @Test fun aFileNamesWhatItCameFrom() {
        fun text(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
        fun past(o: JsonObject) = o["folioPast"]!!.jsonArray.map { it.jsonPrimitive.content }
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "Trip", text = "one\ntwo")); val first = file("n1"); assertEquals(emptyList(), past(first))
        store.save(store.get("n1")!!.copy(text = "one, more\ntwo")); val second = file("n1"); assertEquals(listOf(text(first, "folioBase")), past(second))
        h.read(first.with("text" to JsonPrimitive("one\ntwo, too"), "folioEdit" to JsonPrimitive("e1"))); val merged = file("n1"); assertEquals("one, more\ntwo, too", text(merged, "text"))
        assertTrue(past(merged).containsAll(listOf(text(first, "folioBase"), text(second, "folioBase")))); assertFalse(text(merged, "folioBase") in past(merged))
        repeat(320) { i -> store.save(store.get("n1")!!.copy(title = "Trip $i")) }; assertEquals(300, past(file("n1")).toSet().size)
    }
    /** What came by hand-over was first written down without the revision that holds it. It still counts as arrived. */
    @Test fun marksKeptByTheFirstVersionStillCount() {
        store.save(Doc(id = "n1", kind = Kind.DRAFT, title = "Trip", text = "one\ntwo")); val f = file("n1")
        java.io.File(store.root, "links").mkdirs(); java.io.File(store.root, "links/handoffs.json").writeText("""{"n1":["e1"]}""")
        assertEquals(listOf("e1"), file("n1")["folioGot"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("one\ntwo", h.read(f.with("text" to JsonPrimitive("older"), "folioEdit" to JsonPrimitive("e1"))).text, "it arrived before")
        val next = h.read(f.with("text" to JsonPrimitive("one\ntwo and three"), "folioEdit" to JsonPrimitive("e2"), "folioSent" to JsonArray(listOf(JsonPrimitive("e1"))))); assertEquals("n1", next.id); assertEquals("one\ntwo and three", next.text)
        assertEquals(listOf("e1", "e2"), file("n1")["folioGot"]!!.jsonArray.map { it.jsonPrimitive.content })
    }
    /** The same code runs on Android 10, whose streams and large numbers have none of these: the call would stop the app there, and no test on a computer would show it. */
    @Test fun sharedCodeUsesNoCallThatOlderAndroidLacks() {
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "core/src/main/kotlin") }.first { it.isDirectory }
        val found = main.walk().filter { it.extension == "kt" }.flatMap { f -> f.readLines().filter { Regex("\\.(readNBytes|readAllBytes|transferTo|skipNBytes)\\(|(?<!Math)\\.sqrt\\(").containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" } }.toList()
        assertEquals(emptyList(), found)
    }
}
