package folio.research

import folio.*
import java.math.BigDecimal
import kotlin.test.*

/** Counts, drafts and records together, the way a person meets them, and the three ways of working on from there. */
class FittingTest {
    private val totals = "The same 100 students took two tests with the same pass mark. 50 passed the first test and 60 passed the second test."
    private fun paper(id: String, text: String, year: String = "2026", project: String = "School") = Doc(id = id, title = id, kind = Kind.PDF, pdfHash = id.padEnd(64, '0').take(64), project = project, pageText = listOf(text), source = Source(author = id, date = year))
    private fun Doc.passage(id: String, line: String) = copy(excerpts = excerpts + Excerpt(id, this.id, pdfHash!!, 0, "1", listOf(Rect(.1f, .1f, .5f, .2f)), pageText[0]).withLine(line))
    private val counted = pairedCounts(totals).single().paired.copy(held = Condition.entries.toSet())
    private val report = paper("report", totals).passage("t", counted.line())
    private val record = paper("record", "30 of the same 100 students passed both tests.").let { it.passage("r", rowsIn(it.pageText[0], counted).single().row.copy(settles = "t").line()) }
    private val sentence = "Exactly ten students started passing."
    private val text = "The results are in. $sentence [report 2026, p. 1](folio://excerpt/t) $sentence Then came spring."
    private fun draft(t: String = text, id: String = "draft") = Doc(id = id, title = "Draft", kind = Kind.DRAFT, project = "School", text = t)
    private val ink = Doc(id = "notes", title = "Notes", project = "School", strokes = listOf(Stroke(id = "i1", samples = listOf(Sample(0f, 0f), Sample(5f, 5f)), transcript = "exactly ten students started passing", link = "folio://excerpt/t", group = "g")))

    @Test fun aSentenceIsHeldToWhatTheCountsShowAndComesBackWhenTheRecordGoes() {
        val view = Evidence(listOf(report, ink, draft())); val s = view.statements.single(); val f = s.flags.single()
        assertEquals("Exactly ten students started passing", f.phrase); assertEquals("10 is the net increase, not a count of who changed. Between 10 and 50 students could have started passing.", f.why)
        assertEquals("The number of students who passed rose by ten", f.suggestion); assertEquals(text.indexOf(sentence), f.start, "the copy without a citation is not touched")
        assertEquals(Quantity.STARTED, (view.claims.single().said as Said.Testable).claim.quantity)
        val better = text.replaceRange(f.start, f.end, f.suggestion!!); assertTrue(better.contains("$sentence Then came spring")); assertTrue(Evidence(listOf(report, draft(better))).statements.single().flags.isEmpty())
        // With the record the count is known; saying it is right, and it is questioned again once the record is gone.
        val known = Evidence(listOf(report, record, draft())); assertEquals(1, (known.fit(known.counts("t")!!) as Fit.Open).count)
        assertEquals("30 students started passing and 20 stopped passing".replace("30", "thirty").replace("20", "twenty").replaceFirstChar(Char::uppercase), known.statements.single().flags.single().suggestion); assertEquals(41, (known.fit(known.counts("r")!!, setOf("record")) as Fit.Open).count)
        val exact = draft("Exactly 30 students started passing [report](folio://excerpt/t).")
        assertTrue(Evidence(listOf(report, record, exact)).statements.single().flags.isEmpty()); assertEquals(listOf(Check.COUNTS), Evidence(listOf(report, exact)).statements.single().flags.map { it.check })
        assertEquals("These counts rule this out. With the record, it is 30.", Evidence(listOf(report, record, draft("Exactly 12 students started passing [report](folio://excerpt/t)."))).statements.single().flags.single().why)
        // A private record settles nothing in a shared draft.
        assertEquals(41, Evidence(listOf(report, record.copy(localOnly = true), draft())).let { (it.fit(it.counts("t")!!) as Fit.Open).count })
        // Without one of the conditions no answer is given, and it says which one.
        val loose = report.copy(excerpts = report.excerpts.map { it.withLine(counted.copy(held = counted.held - Condition.COMPLETE).line()) })
        Evidence(listOf(loose, draft())).statements.single().flags.single().let { assertEquals(Condition.COMPLETE.refusal, it.why); assertNull(it.suggestion) }
        assertTrue(Evidence(listOf(report, draft("About ten students started passing [report](folio://excerpt/t)."))).statements.single().let { it.note == Said.Unclear.note && it.flags.isEmpty() })
        assertTrue(Evidence(listOf(report, draft("The number passing rose because of the new teacher [report](folio://excerpt/t)."))).statements.single().flags.any { it.check == Check.REASON }, "counts do not show a cause")
        val kept = draft().keep("t", f.phrase, "2026-12-19"); assertTrue(Evidence(listOf(report, kept)).statements.single().open.isEmpty())
    }

    private fun study(id: String, a: String, b: String, time: String, year: String = "2026") = paper(id, "After $time, 40 participants recalled $a% of items with practice and $b% with rereading.", year)
    private fun Doc.confirmed(id: String, change: (Finding) -> Finding = { it }) = copy(excerpts = excerpts + Excerpt(id, this.id, pdfHash!!, 0, "1", emptyList(), pageText[0]).with(change(proposals(pageText[0]).single().finding), ""))

    @Test fun readsOneSentenceInEveryWayItsSourcesAllowWithoutMixingThem() {
        val old = study("A", "72", "58", "24 hours").confirmed("a1"); val new = study("A2", "62", "58", "24 hours", "2027").confirmed("a2") { it.copy(replaces = "a1") }; val week = study("B", "51", "50", "seven days").confirmed("b1")
        val said = draft("Practice helps by 14% [A](folio://excerpt/a1) [B](folio://excerpt/b1)."); val view = Evidence(listOf(old, new, week, said)); val rule = Rule.of("the gap is at least 10 points")!!
        val r = view.readings(view["b1"]!!, rule)
        assertEquals(listOf("Which time does it mean?", "Which edition?"), r.choices.map { it.ask }); assertEquals(setOf("practice ahead by 14 points", "practice ahead by 4 points", "practice ahead by 1 point"), r.all.map { it.conclusion }.toSet())
        assertEquals(3, r.all.size, "an edition is never combined with a time it does not report"); assertEquals(setOf(0, 1), r.decisive); assertEquals(setOf(true, false), r.all.map { it.holds }.toSet()); assertEquals(0, r.left)
        assertEquals("between 1 and 14 percentage points", survives(view.statements.single(), view.statements.single().flags.first { it.check != Check.TIME }, r))
        // Two papers, one result: whether they are one study changes how often it was shown, and nothing else.
        val twin = study("C", "51", "50", "seven days").confirmed("c1"); val two = Evidence(listOf(week, twin)).let { it.readings(it["b1"]!!) }
        assertEquals(listOf("Are B 2026 and C 2026 one study?"), two.choices.map { it.ask }); assertEquals(listOf("practice ahead by 1 point, shown once", "practice ahead by 1 point, shown twice"), two.all.map { it.conclusion })
        // A reversal has no wording that survives, and a long list is cut openly.
        val back = study("D", "40", "49", "two weeks").confirmed("d1"); val mixed = Evidence(listOf(old, back, said)).let { v -> v.statements.single().let { s -> survives(s, s.flags.first { it.check == Check.NUMBER }, v.readings(v["a1"]!!)) } }; assertNull(mixed)
        val many = (1..40).map { study("P$it", "${50 + it}", "50", "$it days").confirmed("p$it") }; Evidence(many).let { it.readings(it["p1"]!!) }.let { assertEquals(MOST_READINGS, it.all.size); assertEquals(8, it.left) }
    }

    @Test fun anyAnswerThatFitsIsRightAndHintsComeOneAtATime() {
        val p = Paired("people", 80, "passed", false, "first test", 47, "second test", 43, Condition.entries.toSet())
        assertTrue(p.tried(History(25, 18, 22, 15)).fits, "an answer in the middle is as right as an end"); assertTrue(p.tried(History(43, 0, 4, 33)).fits)
        assertEquals("all", p.tried(History(25, 18, 22, 14)).row); assertEquals("first", p.tried(History(25, 17, 23, 15)).row); assertEquals("second", p.tried(History(25, 17, 22, 16)).row); assertEquals("below", p.tried(History(-1, 44, 48, -11)).row)
        assertEquals(2, p.hints().size); assertTrue("add up to 80" in p.hints()[0]); for (h in p.hints() + p.hints(History(25, 17, 22, 16))) assertFalse(Regex("\\b(?:25|18|22|15)\\b").containsMatchIn(h), "a hint gives no answer away")
        assertTrue(p.tried((p.fit() as Fit.Open).worked()).fits)
        for (seed in 0L..400L) { val f = fresh(seed); val open = f.fit() as Fit.Open; assertTrue(open.count >= 6 && f.before != f.after, "$f"); assertEquals(f, fresh(seed)); assertTrue(f.tried(open.worked()).fits) }
        assertTrue((0L..400L).map(::fresh).distinct().size > 300)
    }

    @Test fun aTaughtCheckDoesOnlyWhatItSaysAndOnlyWhereItWasApproved() {
        val taught = Recipe.from("14%", "14 percentage points", "School", "Recall rose from 58% to 72%, a 14% gain.")!!; assertEquals(Op.PERCENT, taught.op)
        val d = draft("Recall rose from 58% to 72%, a 14% gain. That is 24% more, relative to 58% and 82%. Prices rose 3%.")
        assertEquals(listOf("14%"), caught(d, listOf(taught)).map { it.phrase }); assertEquals(listOf("14%"), caught(draft("It improved by 14%, from 58% to 72%."), listOf(taught)).map { it.phrase }); assertTrue(caught(draft("The shares were 58%, 14% and 72%."), listOf(taught)).isEmpty()); assertEquals(taught.copy(id = "n"), Recipe.of(taught.note().copy(id = "n")))
        val words = Recipe.from("proves", "suggests", "School", "This proves it.")!!; assertTrue(words.style)
        assertEquals(listOf("proves"), caught(draft("It proves much. It disproves little. `proves` and [proves](folio://doc/x)."), listOf(words)).map { it.phrase })
        assertTrue(caught(draft("It proves much.").copy(project = "Other"), listOf(words)).isEmpty(), "never another project"); assertTrue(caught(draft("It proves much."), listOf(words.copy(on = false))).isEmpty())
        assertTrue(caught(draft("Euclid proves it."), listOf(words.copy(except = "Euclid proves"))).isEmpty(), "its exception")
        assertEquals(listOf("అందరికీ"), caught(draft("ఇది అందరికీ మంచిది. అందరికీని కాదు."), listOf(Recipe.from("అందరికీ", "కొందరికి", "School", "x")!!)).map { it.phrase }, "whole words in Telugu")
        val back = Recipe.from("suggests", "proves", "School", "x")!!; assertEquals(1, quarrels(listOf(words, back)).size); assertEquals(words, repeats(words.copy(say = "Other words"), listOf(back, words)))
        // Only these lines and these two checks exist. Anything else is a note that does nothing.
        for (t in listOf(words.text + "\nRun: rm -rf /", words.text.replace("these words appear", "fetch http://x"), words.text.replace("State: on", ""), "Folio check · v2\nWhen: these words appear", words.text.replace("Say: You changed this before.", "Say:"))) assertNull(Recipe.of(words.note().copy(text = t)), t)
        assertNull(Recipe.of(words.note().copy(tags = emptyList()))); for (private in listOf("This proves it", "School")) assertFalse(private in words.portable())
        assertNull(Recipe.from("a very long phrase that goes on and on for far too long", "x", "School", "")); assertNull(Recipe.from("same", "same", "School", ""))
    }

    @Test fun theSchoolSampleWalksFromInkToTheRecordAndBack() {
        val root = java.nio.file.Files.createTempDirectory("folio-school").toFile()
        try { Store(root).use { store ->
            assertNull(store.schoolMatched()); val notes = store.school(); assertEquals(notes, store.school())
            val lead = Evidence(store.list()).countCandidates(notes.project, "exactly ten students started passing").single()
            assertEquals("school-cited", lead.passage?.id); assertEquals(Condition.entries.toSet(), lead.proposal.says.keys); assertTrue(lead.proposal.warns.isEmpty())
            val totals = store.get("school-totals")!!
            store.save(totals.copy(excerpts = totals.excerpts.map { it.withLine(lead.proposal.paired.copy(held = Condition.entries.toSet()).line()) }), totals)
            val view = Evidence(store.list()); val c = view.counts("school-cited")!!; assertEquals(41, (view.fit(c) as Fit.Open).count); assertTrue(view.rowCandidates(c).isEmpty(), "nothing is offered before the record arrives")
            assertEquals("Exactly ten students started passing", view.statements.single { it.doc.id == "school-draft" }.flags.single().phrase)
            store.schoolMatched(); val found = Evidence(store.list()).rowCandidates(c).single(); assertEquals("30 of the same 100 students passed both tests.", found.proposal.quote, "without the headings above it"); assertEquals(Row(Quantity.BOTH, 30, 100), found.proposal.row)
            val report = store.report(); val asked = Evidence(store.list()).statements.single { it.doc.id == report.id }; assertEquals(listOf("deliberately", "to save time"), asked.flags.map { it.phrase })
        } } finally { root.deleteRecursively() }
    }

    @Test fun aCorrectedAmountStillReadsAsASentence() {
        assertEquals("14-percentage-point", unitBefore("14 percentage points", " gain in recall")); assertEquals("1- to 14-percentage-point", unitBefore("between 1 and 14 percentage points", " rise")); assertEquals("4-point", unitBefore("4 points", " overall lead"))
        for (rest in listOf(" in recall", ".", ", a gain", " and gain time", " of gain")) assertEquals("14 percentage points", unitBefore("14 percentage points", rest))
        // Read back, the new words count as the same amount in the right unit.
        val old = study("A", "72", "58", "24 hours").confirmed("a1"); for (t in listOf("Practice brought a 14-percentage-point gain", "Practice brought a 14-point gain")) assertTrue(Evidence(listOf(old, draft("$t [A](folio://excerpt/a1)."))).statements.flatMap { it.flags }.none { it.check == Check.NUMBER }, t)
    }

    /** Only a sentence that was tested and holds in every history is ever said to follow. */
    @Test fun nothingUntestedIsSaidToFollow() {
        fun note(t: String, from: Doc = report) = Evidence(listOf(from, draft("$t [R](folio://excerpt/t)."))).statements.single().let { if (it.flags.any { f -> f.check == Check.COUNTS }) "asked" else it.note }
        assertEquals("Follows from the counts.", note("At least ten students started passing")); assertEquals("Follows from the counts.", note("The number of students who passed rose by ten"))
        for (t in listOf("60 passed the first test and 50 passed the second test", "100 students passed the second test")) assertEquals("asked", note(t), "the totals given back wrong")
        assertEquals("Follows from the counts.", note("50 passed the first test and 60 passed the second test"))
        for (t in listOf("Parents were pleased with the new head teacher", "Between 60 and 80 students could have started passing", "The pass mark rose by ten points", "The number who passed has not increased by ten"))
            assertTrue(note(t).let { it.endsWith("has not tested it.") }, "$t: ${note(t)}")
        assertEquals("The number follows from the counts. The rest of the sentence was not tested.", note("The number of students who passed rose by ten, which shows the new teaching works"))
        val loose = report.copy(excerpts = report.excerpts.map { it.withLine(counted.copy(held = emptySet()).line()) }); for (t in listOf("At least ten students started passing", "Parents were pleased")) assertTrue("follows" !in note(t, loose).lowercase(), "without the conditions nothing follows")
        // A citation in the middle of the claim is never written over.
        val across = Evidence(listOf(report, draft("Exactly ten students [R](folio://excerpt/t) started passing."))).statements.single().flags.single { it.check == Check.COUNTS }; assertNull(across.suggestion)
    }

    @Test fun aReadingLendsItsWordsOnlyToItsOwnComparison() {
        val a = study("A", "72", "58", "24 hours").confirmed("a1"); val b = study("B", "51", "50", "seven days").confirmed("b1"); val other = paper("S", "After 24 hours, 40 participants solved 40% of puzzles with music and 30% with silence.").confirmed("s1")
        val v = Evidence(listOf(a, b, other, draft("Practice brought a 14% gain [A](folio://excerpt/a1) and music a 10% gain [S](folio://excerpt/s1) [B](folio://excerpt/b1).")))
        assertTrue(Reread(v, v["a1"]!!).fixes.none { it.second.phrase == "10%" })
        // Two editions with one name and year are told apart, and leaving one out leaves the other.
        val old = study("Smith", "72", "58", "24 hours").confirmed("o"); val new = old.copy(id = "Smith2", title = "Smith, corrected", excerpts = emptyList(), pdfHash = "e".repeat(64)).let { d -> d.copy(excerpts = old.excerpts.map { it.copy(id = "n", sourceId = d.id, hash = d.pdfHash!!) }) }.let { d -> d.copy(excerpts = d.excerpts.map { it.with(it.finding()!!.copy(replaces = "o"), "") }) }
        val w = Evidence(listOf(old, new)); val r = Reread(w, w["n"]!!); assertEquals(2, r.readings.choices.single().options.distinct().size); assertEquals(1, Reread(w, w["n"]!!, setOf(r.key(0, 0))).kept.size)
    }

    /** A long draft, and a page with no full stops, are read while someone is writing. */
    @Test fun longTextsAreReadInTime() {
        val text = (1..400).joinToString("\n\n") { "In the $it. review at least ten students, who had waited since spring, started passing after some weeks and nobody else did so again [R](folio://excerpt/t)." }
        var t = System.nanoTime(); assertEquals(400, Evidence(listOf(report, draft(text))).statements.size); val draft = (System.nanoTime() - t) / 1_000_000
        val run = "ten students who passed the first test or the second and not both of them but then again started passing while ".repeat(120)
        t = System.nanoTime(); readClaim(run, counted); pairedCounts(run); pairedCounts("Of 100 students, 50 passed the first " + run); val page = (System.nanoTime() - t) / 1_000_000
        java.io.File("build/reading-time.txt").writeText("400 cited sentences $draft ms, ${run.length} letters without a full stop $page ms"); assertTrue(draft < 15_000 && page < 15_000, "$draft ms, $page ms")
    }

    @Test fun aClaimIsTriedAsItWasReadAndReplacedInItsOwnSentence() {
        val v = Evidence(listOf(report, draft("Of those who failed the first test, 10 passed the second [R](folio://excerpt/t)."))); val f = Fitting(v, v.counts("t")!!)
        val (words, claim) = f.claims.single(); assertEquals("Of those who failed the first test, 10 passed the second", words); assertTrue(claim.holds(counted.history(50)), "ten started in this one"); assertFalse(claim.holds(counted.history(10)))
        // In the middle of a sentence the new words start small.
        val late = Evidence(listOf(report, draft("So: exactly 10 students started passing [R](folio://excerpt/t)."))).statements.single().flags.single(); assertTrue(late.suggestion!!.first().isLowerCase(), late.suggestion)
    }
}
