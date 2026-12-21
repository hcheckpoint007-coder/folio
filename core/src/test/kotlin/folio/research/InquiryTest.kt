package folio.research

import folio.*
import kotlin.test.*

class InquiryTest {
    private fun paper(id: String, text: String, author: String = id, date: String = "2024", local: Boolean = false, project: String = "P") = Doc(id = id, title = "Paper $id", kind = Kind.PDF, pdfHash = id.padEnd(64, '0').take(64), project = project, pageText = listOf("Title page of $id\n", text), pages = 2, localOnly = local, source = Source(author = author, date = date))
    private val a = paper("Roe", "Sleep after learning improves recall. Forty students slept for eight hours. The room was painted blue.")
    private val b = paper("Lin", "Naps may improve recall in older adults. The authors thank the nurses.", date = "")
    private val copy = paper("Web", "Sleep after learning improves recall. This page is a news summary.")
    private val note = Doc(id = "n", title = "Lab notes", project = "P", text = "I recalled more words after sleeping, I think.")
    private val ai = Doc(id = "g", title = "Reply", project = "P", kind = Kind.DRAFT, tags = listOf("generated"), text = "Sleep always doubles recall.")
    private val secret = paper("Secret", "Sleep does not improve recall at all.", local = true); private val scan = paper("Scan", "").copy(pageText = emptyList())

    @Test fun findsTheExactPassagesAndSaysWhatItDidNotRead() {
        val r = inquire("Does sleep improve recall?", listOf(a, b, copy, note, ai, secret, scan), forPrivate = false)
        assertEquals("Sleep after learning improves recall.", r.found[0].quote); assertEquals(1, r.found[0].page); assertEquals(1, r.found[0].also.size, "a copy is one finding found twice")
        assertTrue(r.found.none { "Secret" in it.doc.id || "doubles" in it.quote || "blue" in it.quote }); assertEquals(listOf(1, 1), listOf(r.unread, r.generated))
        for (f in r.found) assertTrue(f.quote in (f.page?.let { f.doc.pageText[it] } ?: f.doc.text), "never reworded"); val nap = r.found.single { it.doc.id == "Lin" }
        assertEquals(listOf("No date is given", "The sentence itself is cautious"), nap.cautions); assertTrue(r.found.any { it.standpoint == Standpoint.NOTE })
        assertTrue(inquire("Does sleep improve recall?", listOf(secret), forPrivate = true).found.isNotEmpty())
        for (q in listOf("What is the price of copper?", "the of and", "", "???")) assertTrue(inquire(q, listOf(a, b, note), false).found.isEmpty(), q)
        val te = paper("Te", "నిద్ర తర్వాత జ్ఞాపకం మెరుగవుతుంది. గది నీలం రంగులో ఉంది."); assertEquals(1, inquire("నిద్ర జ్ఞాపకం", listOf(te), false).found.size)
        assertTrue(inquire("sleep recall", listOf(a), false, project = "Other").found.isEmpty())
    }
    @Test fun callsItADisagreementOnlyUnderTheSameStatedConditions() {
        fun study(id: String, x: Int, y: Int, time: String, n: Int) = paper(id, "After $time, $n participants recalled $x% of items with practice and $y% with rereading.")
        fun between(p: Doc, q: Doc) = contrasts(inquire("practice rereading recalled", listOf(p, q), false).found).singleOrNull()
        assertEquals(Tension.CONFLICT, between(study("A", 70, 50, "24 hours", 40), study("B", 45, 60, "24 hours", 40))?.tension)
        between(study("A", 70, 50, "24 hours", 40), study("B", 45, 60, "seven days", 40))!!.let { assertEquals(Tension.CONTEXT, it.tension); assertTrue("24 hours and seven days" in it.why, it.why) }
        assertEquals(Tension.SIZE, between(study("A", 70, 50, "24 hours", 40), study("B", 60, 50, "24 hours", 40))?.tension); assertNull(between(study("A", 70, 50, "24 hours", 40), study("B", 70, 50, "24 hours", 40)))
    }
    @Test fun whatAnAiWroteInMyNoteAndWhatIWroteOnAPaperAreNotMistaken() {
        val mixed = Doc(id = "m", title = "Mine", project = "P", text = "Sleep helps my recall.\n\n> AI · Generated\n> Sleep triples recall in everyone.\n\nGenerated ideas about sleep and recall.", strokes = listOf(Stroke(id = "1", group = "g", transcript = "AI · Generated"), Stroke(id = "2", group = "g", order = 1, transcript = "Sleep quadruples recall for all"), Stroke(id = "3", order = 2, transcript = "does sleep change recall at all")))
        val q = inquire("sleep recall", listOf(mixed, Doc(id = "own", title = "o", project = "P", text = "Generated ideas about sleep and recall are mine.")), false).found.map { it.quote }; assertTrue(q.none { "triples" in it || "quadruples" in it }, "$q"); assertTrue(q.any { "at all" in it } && q.any { "are mine" in it }, "$q")
        val marked = a.copy(strokes = listOf(Stroke(page = 1, transcript = "I doubt that sleep improves recall"))); val mine = inquire("sleep recall", listOf(marked), false).found.single { "doubt" in it.quote }
        assertEquals(Standpoint.NOTE, mine.standpoint); val (papers, text) = compose("q", listOf(Chosen(mine)), "P", false); assertTrue(papers.isEmpty() && "folio://doc/Roe" in text)
        val (none, plain) = compose("q", listOf(Chosen(inquire("sleep recall", listOf(a), false).found[0])), "P", false); assertTrue(none.isEmpty() && "folio://excerpt" !in plain, "no mark is made where the words were not located")
        fun bare(id: String, x: Int, y: Int) = paper(id, "After 24 hours, recall was $x% with practice and $y% with rereading.")
        assertTrue(contrasts(inquire("recall practice rereading", listOf(bare("A", 70, 50), bare("B", 45, 60)), false).found).none { it.tension == Tension.CONFLICT }, "nobody said who was studied")
    }
    @Test fun whatIsKeptIsWrittenTogetherOrNotAtAllAndTakenBackTogether() {
        val root = java.nio.file.Files.createTempDirectory("folio-inquiry").toFile()
        try { Store(root).use { store ->
            val hash = store.putBlob("%PDF-1.4 test".byteInputStream()); store.save(a.copy(pdfHash = hash)); store.save(note); val docs = store.list()
            val r = inquire("Does sleep improve recall?", docs, false); val (papers, text) = compose(r.question, r.found.map { Chosen(it, if (it.doc.id == "Roe") "This is what I needed." else "", if (it.printed) listOf(Rect(.1f, .1f, .5f, .2f)) else emptyList()) }, "P", false); val fresh = inquiryNote(r.question, text, "P", false)
            assertTrue(text.startsWith("This is what I needed.\n\n> “Sleep after learning improves recall.” [Roe 2024, p. 2](folio://excerpt/"), text); assertTrue("folio://doc/n" in text)
            // A paper that changed meanwhile stops all of it.
            val roe = store.get("Roe")!!; val moved = store.save(roe.copy(title = "Renamed"), roe).doc; assertFails { store.save(papers, listOf(fresh)) }; assertNull(store.get(fresh.id)); store.save(roe, moved)
            store.save(papers, listOf(fresh)); assertEquals(1, store.get("Roe")!!.excerpts.size); assertEquals(setOf(store.get("Roe")!!.excerpts[0].id, "n"), folioLinks(store.get(fresh.id)!!.text).map { it.id }.toSet())
            store.save(papers.map { (n, base) -> base to store.get(n.id)!! } + (store.get(fresh.id)!!.copy(deleted = true) to store.get(fresh.id)!!)); assertTrue(store.get("Roe")!!.excerpts.isEmpty() && store.get(fresh.id)!!.deleted)
        } } finally { root.deleteRecursively() }
    }

    @Test fun aFindingPointsAtItsPassageOnceAndOnlyWhereItWasLocated() {
        val f = inquire("sleep recall", listOf(a), false).found.first { it.printed }; val at = listOf(Rect(.1f, .1f, .5f, .2f))
        assertNull(f.mark(a, emptyList()), "no mark where the words were not located"); val e = f.mark(a, at)!!; assertEquals(f.quote, e.quote); assertEquals(a.pdfHash, e.hash)
        assertEquals(e, f.mark(a.copy(excerpts = listOf(e)), at), "marked already"); assertNull(f.copy(margin = true).mark(a, at), "a reader's own words are not the paper's")
    }

    @Test fun aQuotationSetOnAPageIsNotThePersonsOwnWords() {
        fun set(vararg t: String) = t.mapIndexed { i, x -> Stroke(id = "s$i", order = i.toLong(), group = "g", transcript = x, link = "folio://excerpt/e", outlines = listOf(listOf(Point(0f, 0f), Point(1f, 1f)))) }
        fun found(d: Doc) = inquire("sleep recall", listOf(d), false).found.map { it.quote }
        assertEquals(listOf("Sleep may well help my own recall a lot."), found(Doc(id = "n", strokes = set("Sleep may well help my own", "recall a lot.", "“Sleep improves recall in everyone", "after a week.”", "Roe 2024, p. 2")))); assertEquals(emptyList(), found(Doc(id = "n", strokes = set("“Sleep improves recall.”", "Sleep and recall, Roe 2024, p. 2"))))
        assertEquals(listOf("sleep = 8 h of recall"), found(Doc(id = "n", strokes = set("sleep = 8 h of recall"))), "one linked line is no finding"); assertEquals(listOf("Sleep seems to help recall here."), found(Doc(id = "n", strokes = set("Sleep seems to help recall here.", "Sleep and recall, Roe 2024, p. 2"))))
    }
}
