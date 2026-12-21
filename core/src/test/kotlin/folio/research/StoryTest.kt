package folio.research

import folio.*
import folio.compute.*
import java.io.File
import kotlin.test.*

/** Stories are read from versions that were really saved, in a library of their own. */
class StoryTest {
    private fun library(test: (Store) -> Unit) { val root = kotlin.io.path.createTempDirectory("story").toFile(); try { Store(File(root, "lib")).use(test) } finally { root.deleteRecursively() } }
    private fun print(id: String) = java.security.MessageDigest.getInstance("SHA-256").digest("%PDF-1.4 $id".toByteArray()).joinToString("") { "%02x".format(it) }
    private fun paper(id: String, text: String) = Doc(id = id, title = id, kind = Kind.PDF, pdfHash = print(id), project = "Memory", pageText = listOf(text), source = Source(author = id, date = "2024"),
        excerpts = proposals(text).first().let { p -> listOf(Excerpt("e-$id", id, print(id), 0, "1", listOf(Rect(.1f, .1f, .5f, .2f)), p.quote).with(p.finding, "")) })
    private val text = "After 24 hours, recall was 70% with practice and 50% with rereading (n = 40)."
    private fun Store.told(id: String, at: Int) = list().let { docs -> story(history(id), headId(id), at, docs, Evidence(docs)) { history(it) } }
    private fun Store.edit(id: String, change: (Doc) -> Doc) { Thread.sleep(3); val base = get(id)!!; save(change(base), base) }

    @Test fun aSentenceTellsWhatWasWrittenWhatItRestedOnAndWhatCameLater() = library { s ->
        s.putBlob("%PDF-1.4 Roe".byteInputStream()); s.save(paper("Roe", text)); s.save(Doc(id = "d", kind = Kind.DRAFT, project = "Memory", text = "Opening words stand first. Practice seems to help recall. Closing words."))
        s.edit("d") { it.copy(text = it.text.replace("Practice seems to help recall.", "Practice seems to help recall after a day. ")) }; s.edit("d") { it.copy(title = "Renamed") }
        s.edit("d") { it.copy(text = it.text.replace("after a day.", "after a day [Roe 2024](folio://excerpt/e-Roe).")) }; s.edit("d") { it.copy(text = "A new first line.\n" + it.text) }
        val heads = s.headId("d"); val d = s.get("d")!!; val story = s.told("d", d.text.indexOf("Practice"))!!
        assertEquals(listOf(Turn.WRITTEN, Turn.REWORDED, Turn.SOURCED), story.moments.map { it.turn }, story.moments.joinToString("\n"))
        assertEquals("Practice seems to help recall.", story.moments[0].now); assertTrue(story.moments[0].sources.isEmpty(), "it was written without a source"); assertEquals("Practice seems to help recall." to "Practice seems to help recall after a day.", story.moments[1].let { it.was to it.now })
        assertEquals("e-Roe", story.moments[2].sources.single().passage); assertEquals(text, story.moments[2].sources.single().quote.let { if (it.endsWith(".")) it else "$it." }); assertTrue(story.moments.zipWithNext().all { (a, b) -> a.at <= b.at }); assertEquals(heads, s.headId("d"), "looking saves nothing"); assertFalse(story.cut)
        assertEquals(listOf(Turn.WRITTEN), s.told("d", 0)!!.moments.map { it.turn }); for (m in story.moments) assertTrue(s.history("d").any { it.id == m.version })
        // Taking the source away is told too, and the past is not rewritten by it.
        s.edit("d") { it.copy(text = it.text.replace(" [Roe 2024](folio://excerpt/e-Roe)", "")) }; assertEquals(Turn.UNSOURCED, s.told("d", s.get("d")!!.text.indexOf("Practice"))!!.moments.last().turn)
    }

    @Test fun aSentenceThatWasSplitFromTwinsOrWrittenAnewDoesNotBorrowAPast() = library { s ->
        s.save(Doc(id = "d", kind = Kind.DRAFT, text = "Sleep helps recall. Sleep helps recall.")); s.edit("d") { it.copy(text = it.text + " Penguins walk far in winter.") }
        assertEquals(listOf(Turn.WRITTEN), s.told("d", s.get("d")!!.text.indexOf("Penguins"))!!.moments.map { it.turn }); s.edit("d") { it.copy(text = "Bees count to four. " + it.text.substringAfter("recall. ")) }
        assertEquals("Bees count to four.", s.told("d", 0)!!.moments.single().now); assertNull(story(emptyList(), null, 0, emptyList(), Evidence(emptyList())) { emptyList() })
    }

    @Test fun aNewerEditionRaisesADoubtAndLeavesTheOldBeliefAsItWas() = library { s ->
        s.putBlob("%PDF-1.4 Roe".byteInputStream()); s.save(paper("Roe", text)); s.save(Doc(id = "d", kind = Kind.DRAFT, project = "Memory", text = "Recall was 70% with practice after a day [Roe 2024](folio://excerpt/e-Roe)."))
        val before = s.told("d", 0)!!; assertEquals(emptyList(), before.doubts); Thread.sleep(3); val said = "After 24 hours, recall was 61% with practice and 50% with rereading (n = 40)."
        s.putBlob("%PDF-1.4 New".byteInputStream()); s.save(paper("New", said).let { p -> p.copy(excerpts = p.excerpts.map { e -> e.with(e.finding()!!.copy(replaces = "e-Roe"), "") }) })
        val after = s.told("d", 0)!!; assertEquals(before.moments, after.moments.take(before.moments.size)); assertEquals(Turn.EDITION, after.moments.last().turn, "${after.moments}"); assertTrue("61%" in after.moments.last().now && "70%" in after.moments.last().was); assertTrue(after.doubts.isNotEmpty(), "what stands now is told apart from what was believed"); assertEquals(before.words, after.words)
    }

    @Test fun aCalculatedLineTellsWhichValueMovedIt() = library { s ->
        fun ink(id: String, y: Float, says: String) = Stroke(id = id, order = y.toLong(), transcript = says, samples = listOf(Sample(0f, y), Sample(50f, y + 9)))
        s.save(Doc(id = "n", strokes = listOf(ink("r", 0f, ""), ink("p", 40f, ""), ink("q", 80f, "")))); fun sure(id: String, t: String) = s.edit("n") { it.confirmLine(setOf(id), t, "2026-12-19") }
        fun told() = s.list().let { docs -> story(s.history("n"), s.headId("n"), "r", docs, Evidence(docs)) { s.history(it) }!! }
        sure("r", "Cost = Price × Days"); assertTrue("Needs" in told().doubts.single()); sure("p", "Price = 12.50 USD"); sure("q", "Days = 40"); sure("q", "Days = 30")
        val story = told(); assertEquals("Cost = Price × Days → 375 USD", story.words); assertEquals(emptyList(), story.doubts); assertEquals(Turn.CONFIRMED, story.moments.first().turn)
        assertEquals("Days = 40 → 500 USD" to "Days = 30 → 375 USD", story.moments.last().let { it.was to it.now }); assertEquals(listOf(Turn.CONFIRMED, Turn.VALUE, Turn.VALUE), story.moments.map { it.turn })
    }
}
