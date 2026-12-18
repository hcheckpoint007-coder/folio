package folio.ink

import folio.*
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.*

/** Synthetic notebooks only. Recognition quality is not measured here: only where results lead. */
class InkSearchTest {
    private fun ink(id: String, page: Int, order: Long, x: Float = 100f, y: Float = 100f, transcript: String = "",
                    tool: Tool = Tool.PEN) = Stroke(id = id, page = page, order = order, tool = tool, transcript = transcript,
        samples = listOf(Sample(x, y, 0, .4f), Sample(x + 20, y + 30, 8, .6f), Sample(x + 40, y, 16, .5f)))

    private fun line(doc: Doc, text: String, vararg ids: String, recognizer: String = "mlkit:en-US:1"): RecognizedLine {
        val strokes = doc.strokes.filter { it.id in ids }
        return RecognizedLine(doc.id, "rev", strokes.first().page, strokes.map { it.id }, strokes.map { it.fingerprint() },
            recognizer, text)
    }

    private fun index(home: File) = HandwritingIndex(File(home, "derived/handwriting.sqlite"))

    @Test fun theSameWordOnThreePagesLeadsToEachPageInOrder() = profiles { home ->
        val doc = Doc(id = "seminar", pages = 3, strokes = listOf(
            ink("c", 2, 1, transcript = "Quartz veins"), ink("a", 0, 7, transcript = "quartz"),
            ink("b", 1, 3, transcript = "the QUARTZ sample"), ink("plain", 1, 4)))
        val matches = doc.inkMatches(listOf("quartz"))
        assertEquals(listOf(0, 1, 2), matches.map { it.target.page })
        assertEquals(listOf("a", "b", "c"), matches.map { it.target.anchor })
        assertTrue(matches.all { it.target.source == InkSource.REVIEWED_ANCHOR && it.target.strokes.size == 1 })
        Store(File(home, "library")).use { store ->
            store.save(doc)
            val hit = store.search("quartz").single()
            assertEquals(hit.page, hit.ink?.page, "The result names the page and the stroke that holds the text")
            assertEquals(InkSource.REVIEWED_ANCHOR, hit.ink?.source)
            assertNull(hit.offset, "Ink is never given a typed offset")
            store.save(Doc(id = "typed", text = "quartz in prose"))
            val typed = store.search("prose").single()
            assertNull(typed.ink, "Typed text keeps its offset and has no ink target")
            assertEquals(10, typed.offset)
        }
    }

    @Test fun aRecordedSelectionIsHighlightedOnlyWhileItStillDescribesTheInk() {
        val doc = Doc(id = "d", pages = 2, strokes = listOf(ink("a", 0, 1, transcript = "lemma"), ink("b", 0, 2),
            ink("c", 0, 3), ink("elsewhere", 1, 4)))
        val group = mapOf("a" to Membership("a", "lemma", listOf("a", "b", "c", "elsewhere", "gone")))
        val target = doc.inkMatches(listOf("lemma"), group).single().target
        assertEquals(InkSource.REVIEWED_GROUP, target.source)
        assertEquals(listOf("a", "b", "c"), target.strokes, "Members on another page or erased are left out")
        val corrected = doc.copy(strokes = doc.strokes.map { if (it.id == "a") it.copy(transcript = "lemmas") else it })
        val older = corrected.inkMatches(listOf("lemma"), group).single().target
        assertEquals(InkSource.REVIEWED_ANCHOR, older.source, "A transcript changed elsewhere loses the recorded group")
        assertEquals(listOf("a"), older.strokes)
    }

    @Test fun movedInkIsShownWhereItIsNowAndItsAutomaticReadingIsDropped() {
        val doc = Doc(id = "d", pages = 2, strokes = listOf(ink("x", 0, 1), ink("y", 0, 2, x = 160f)))
        val reading = line(doc, "photosynthesis", "x", "y")
        assertEquals(1, doc.inkMatches(listOf("photo"), recognized = listOf(reading)).size)
        val moved = doc.copy(strokes = doc.strokes.map { if (it.id == "x") it.copy(dx = 300f) else it })
        assertTrue(moved.current(listOf(reading)).isEmpty())
        assertTrue(moved.inkMatches(listOf("photo"), recognized = listOf(reading)).isEmpty())
        val reviewed = moved.copy(strokes = moved.strokes.map { if (it.id == "x") it.copy(transcript = "photo") else it })
        val target = reviewed.inkMatches(listOf("photo")).single().target
        val shown = reviewed.resolve(target)!!
        assertEquals(300f, shown.strokes.single().dx, "The tap reads the transform of the open revision")
        val toPage2 = reviewed.copy(strokes = reviewed.strokes.map { if (it.id == "x") it.copy(page = 1) else it })
        assertEquals(1, toPage2.resolve(target)!!.page, "A stroke moved to another page is found on its new page")
    }

    @Test fun aStaleOrDeletedTargetNeverLandsOnOtherInk() {
        val doc = Doc(id = "d", strokes = listOf(ink("a", 0, 1, transcript = "ohm"), ink("b", 0, 2)))
        val target = doc.inkMatches(listOf("ohm")).single().target
        val erased = doc.copy(strokes = doc.strokes.filter { it.id != "a" })
        assertNull(erased.resolve(target), "Nothing is substituted for erased ink")
        assertNull(doc.copy(deleted = true).resolve(target))
        assertTrue(doc.copy(deleted = true).inkMatches(listOf("ohm")).isEmpty())
        val partly = InkTarget("a", listOf("a", "gone"), 0, InkSource.REVIEWED_GROUP)
        assertTrue(doc.resolve(partly)!!.partial)
    }

    @Test fun reviewedTextAlwaysWinsOverAnAutomaticGuess() {
        val doc = Doc(id = "d", strokes = listOf(ink("a", 0, 1, transcript = "cell wall"), ink("b", 0, 2, x = 160f),
            ink("c", 0, 3, y = 400f)))
        val members = mapOf("a" to Membership("a", "cell wall", listOf("a", "b")))
        val guesses = listOf(line(doc, "call wall", "b"), line(doc, "cell wail", "c"))
        val found = doc.inkMatches(listOf("wall"), members, guesses)
        assertEquals(listOf(InkSource.REVIEWED_GROUP), found.map { it.target.source },
            "A guess over a reviewed selection is hidden; a guess elsewhere must contain the word")
        assertEquals(setOf("a", "b"), doc.reviewedInk(members))
        assertEquals(1, doc.inkMatches(listOf("wail"), members, guesses).size)
    }

    @Test fun onlyUnreviewedWritingIsOfferedToTheRecognizer() {
        val doc = Doc(id = "d", pages = 2, strokes = listOf(ink("mark", 0, 1, tool = Tool.HIGHLIGHTER),
            ink("a", 0, 2, transcript = "done"), ink("b", 0, 3, x = 160f), ink("first", 1, 4), ink("second", 1, 5, y = 300f)))
        assertEquals(listOf(listOf("b")), doc.indexableLines(0, doc.reviewedInk(emptyMap())).map { l -> l.map { it.id } })
        assertEquals(listOf(listOf("first"), listOf("second")), doc.indexableLines(1, emptySet()).map { l -> l.map { it.id } })
        val dense = Doc(id = "full", strokes = List(30) { ink("s$it", 0, it.toLong(), y = 40f + it * 90f) }, pages = 1)
        assertEquals(30, dense.indexableLines(0, emptySet()).size, "A full page is read line by line, not as one blob")
    }

    @Test fun theIndexSurvivesARestartAndAnUnreadableFileIsReplaced() = profiles { home ->
        val doc = Doc(id = "d", strokes = listOf(ink("a", 0, 1), ink("b", 0, 2, y = 300f)))
        val en = line(doc, "Field notes", "a")
        val te = line(doc, "తెలుగు వాక్యం", "b", recognizer = "mlkit:te:1")
        index(home).use {
            it.update("d", "rev", en.recognizer, emptySet(), listOf(en))
            it.update("d", "rev", te.recognizer, emptySet(), listOf(te))
            it.remember("d", "a", "Field notes", listOf("a", "b"))
        }
        index(home).use {
            assertEquals(2, it.lines("d").size)
            assertEquals(setOf("d"), it.docs(listOf("field")))
            assertEquals(setOf("d"), it.docs(listOf("తెలుగు")), "Two languages are read and searched side by side")
            assertEquals("rev", it.indexedAt("d", te.recognizer))
            assertEquals(listOf("a", "b"), it.memberships("d")["a"]!!.members)
        }
        File(home, "derived/handwriting.sqlite").writeText("not a database at all, ".repeat(400))
        File(home, "derived/handwriting.sqlite-wal").delete()
        index(home).use {
            assertEquals(0, it.readings(), "Damage costs only derived data")
            it.remember("d", "a", "x", listOf("a"))
            assertEquals(1, it.memberships("d").size)
        }
    }

    @Test fun aNewPassReplacesStaleReadingsAndADeletedNoteLeavesNothing() = profiles { home ->
        val doc = Doc(id = "d", strokes = listOf(ink("a", 0, 1), ink("b", 0, 2, y = 300f)))
        val old = line(doc, "alpha", "a")
        val kept = line(doc, "beta", "b")
        index(home).use { idx ->
            idx.update("d", "r1", old.recognizer, emptySet(), listOf(old, kept))
            val edited = doc.copy(strokes = doc.strokes.map { if (it.id == "a") it.copy(dy = 4f) else it })
            val redo = line(edited, "alpine", "a")
            idx.update("d", "r2", old.recognizer, setOf(kept.key), listOf(redo))
            assertEquals(listOf("alpine", "beta"), idx.lines("d").map { it.text }.sorted())
            assertTrue(idx.docs(listOf("alpha")).isEmpty())
            assertEquals("r2", idx.indexedAt("d", old.recognizer))
            idx.remember("d", "a", "alpine", listOf("a"))
            assertEquals(setOf("d"), idx.known())
            idx.purge("d")
            assertTrue(idx.known().isEmpty())
            assertEquals(0, idx.readings())
            assertTrue(idx.memberships("d").isEmpty())
            assertNull(idx.indexedAt("d", old.recognizer))
        }
    }

    @Test fun writingAndIndexingAtTheSameTimeNeverCorruptTheIndex() = profiles { home ->
        val doc = Doc(id = "d", strokes = List(40) { ink("s$it", 0, it.toLong(), y = 40f + 90f * it) })
        index(home).use { idx ->
            val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
            val reader = thread {
                try { repeat(200) { n -> idx.update("d", "r$n", "mlkit:en-US:1", emptySet(), listOf(line(doc, "word$n", "s${n % 40}"))) } }
                catch (t: Throwable) { failures += t }
            }
            val writer = thread {
                try { repeat(200) { n -> idx.remember("d", "s${n % 40}", "t$n", listOf("s${(n + 1) % 40}")); idx.memberships("d") } }
                catch (t: Throwable) { failures += t }
            }
            reader.join(); writer.join()
            assertTrue(failures.isEmpty(), failures.joinToString())
            assertEquals(1, idx.readings())
            assertEquals(setOf("d"), idx.docs(listOf("word199")))
        }
    }

    @Test fun theLibraryAddsLocallyReadDocumentsUnderTheSameFilters() = profiles { home ->
        Store(File(home, "library")).use { store ->
            store.save(Doc(id = "field", project = "Botany", strokes = listOf(ink("a", 0, 1))))
            store.save(Doc(id = "other", project = "Physics", strokes = listOf(ink("b", 0, 1))))
            store.save(Doc(id = "binned", project = "Botany", deleted = true))
            store.save(Doc(id = "typed", project = "Botany", text = "sepal shapes"))
            val local = setOf("field", "other", "binned")
            assertEquals(listOf("field", "other"), store.gallery(GalleryFilter("sepal", recognized = local)).entries.map { it.id }
                .filter { it != "typed" }.sorted())
            assertEquals("typed", store.gallery(GalleryFilter("sepal", recognized = local)).entries.first().id,
                "What the notes say ranks before a local guess")
            assertEquals(listOf("typed", "field"), store.gallery(GalleryFilter("project:botany sepal", recognized = local)).entries.map { it.id })
            assertTrue(store.gallery(GalleryFilter("sepal", GalleryScope.TRASH, recognized = local)).entries.isEmpty())
            assertTrue(store.gallery(GalleryFilter("", recognized = local)).entries.size == 3, "No query, no local matches added")
            assertEquals(listOf("sepal"), searchTerms("project:botany Sepal"))
        }
    }

    @Test fun readingsStayOutOfTheLibraryArchivesAndBackups() = profiles { home ->
        val secret = "zebrafinchwordmark"
        Store(File(home, "library")).use { store ->
            val doc = store.save(Doc(id = "d", strokes = listOf(ink("a", 0, 1)))).doc
            index(home).use { it.update("d", "rev", "mlkit:en-US:1", emptySet(), listOf(line(doc, secret, "a"))) }
            val archive = java.io.ByteArrayOutputStream().also { store.exportArchive(it) }.toString(Charsets.ISO_8859_1)
            assertFalse(secret in archive)
            val copy = Backups.write(store, File(home, "backups"))
            assertFalse(secret in copy.readBytes().toString(Charsets.ISO_8859_1))
            assertTrue(store.search(secret).isEmpty(), "The library index never holds an automatic reading")
            assertFalse(File(home, "library").walkTopDown().any { it.name.startsWith("handwriting") })
        }
    }
}
