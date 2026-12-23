package folio.research

import folio.*
import java.math.BigDecimal
import java.nio.file.Files
import kotlin.test.*

/** The fictional recall study from the brief, and different studies the code was not written around. */
class EvidenceTest {
    private val e1 = "After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading."
    private val e2 = "At seven days, 40 participants recalled 51% with retrieval practice and 50% with rereading. The study did not test longer intervals."
    private val corrected = e1.replace("72%", "62%")
    private fun n(v: String) = BigDecimal(v)

    private fun paper(id: String, text: String, title: String = id, project: String = "Memory", tags: List<String> = emptyList(), year: String = "2026") =
        Doc(id = id, title = title, kind = Kind.PDF, pdfHash = id.padEnd(64, '0').take(64), project = project, pageText = listOf(text), tags = tags,
            source = Source(author = title, date = year))
    private fun Doc.confirm(id: String, index: Int = 0, change: (Finding) -> Finding = { it }): Doc {
        val p = proposals(pageText[0])[index]
        return copy(excerpts = excerpts + Excerpt(id, this.id, pdfHash!!, 0, "1", listOf(Rect(.1f, .1f, .5f, .2f)), p.quote).with(change(p.finding), ""))
    }
    private fun ink(id: String, text: String, link: String, order: Long) = listOf(
        Stroke(id = "$id-a", samples = listOf(Sample(0f, 0f), Sample(9f, 9f)), order = order, transcript = text, link = "folio://excerpt/$link", group = id),
        Stroke(id = "$id-b", samples = listOf(Sample(9f, 0f), Sample(0f, 9f)), order = order + 1, link = "folio://excerpt/$link", group = id))
    private fun draft(text: String, id: String = "draft") = Doc(id = id, title = "Draft", kind = Kind.DRAFT, project = "Memory", text = text)

    private val one = paper("one", e1).confirm("x1")
    private val two = paper("two", e2).confirm("x2")
    private val notes = Doc(id = "notes", title = "Notes", project = "Memory", strokes =
        ink("gap", "14 points", "x1", 1) + ink("ask", "Still true after a week?", "x1", 3) + ink("rule", "follow up if the gap is at least 10 points", "x1", 5))
    private val disputed = "Retrieval practice improves memory by 14% for at least a week in everyone."
    private val text = "# Draft\n\n$disputed [one 2026, p. 1](folio://excerpt/x1)\n\nAt seven days the gap was 1 percentage point [two 2026, p. 1](folio://excerpt/x2). Sleep matters too.\n"
    private val docs get() = listOf(one, two, notes, draft(text))

    @Test fun readsTheTwoFictionalPassages() {
        val a = proposals(e1).single().finding
        assertEquals(listOf("retrieval practice", "rereading"), listOf(a.first.label, a.second.label))
        assertEquals(listOf(n("72"), n("58")), listOf(a.first.value, a.second.value))
        assertEquals("24 hours", a.window?.words); assertEquals("40 participants", a.sample)
        assertEquals("14 percentage points", a.gap.text)
        assertEquals("24.14", plain((relative(a.first, a.second) as Outcome.Value).amount))
        val b = proposals(e2).single()
        assertEquals("seven days", b.finding.window?.words); assertEquals("1 percentage point", b.finding.gap.text)
        assertEquals("The study did not test longer intervals.", b.limits)
        assertTrue(a.window!!.compare(b.finding.window!!)!! < 0)
    }

    @Test fun readsTablesAndWrappedLinesItWasNotWrittenFor() {
        val table = proposals("Table 2. Germination, percent of seeds\nGroup   2 weeks   4 weeks\nShaded beds   31.5   64\nOpen beds   40   71.25\nSource: field log").map { it.finding }
        assertEquals(listOf("2 weeks", "4 weeks"), table.map { it.window?.words })
        assertEquals(listOf("-8.5 percentage points", "-7.25 percentage points"), table.map { it.gap.text })
        val wrapped = proposals("In the trial the spaced group scored 64.5% on\nthe final quiz, while the massed group scored 61%\nafter one month. Costs rose by 3%.").single().finding
        assertEquals("spaced group" to "massed group", wrapped.first.label to wrapped.second.label)
        assertEquals("3.5 percentage points", wrapped.gap.text); assertEquals("one month", wrapped.window?.words)
        // One number, three numbers, or none: nothing to compare, so nothing is offered.
        assertTrue(proposals("Recall was 72%. Attendance was poor. Scores were 10%, 20% and 30% by class.").isEmpty())
        // An unreadable label stays blank for the person, it is never invented.
        assertEquals("", proposals("Scores: 4% 9%").single().finding.second.label)
    }

    @Test fun namesGroupsByTheShapeOfTheSentenceAndLeavesUnclearOnesBlank() {
        fun names(text: String) = proposals(text).map { it.finding.first.label to it.finding.second.label }
        assertEquals(listOf("mentoring arm" to "usual-care arm"), names("Dropout was lower in the mentoring arm (12%) than in the usual-care arm (19%)."))
        assertEquals(listOf("control group" to "treatment group"), names("The control group showed a remission rate of 31.5%, while the treatment group showed 47.2%."))
        assertEquals(listOf("yoga group" to "waitlist group"), names("At 6 months, relapse occurred in 18% of the yoga group and 27% of the waitlist group."))
        assertEquals(listOf("antibiotics" to "saline"), names("Infection occurred in 3.1% of patients given antibiotics and 7.4% of those given saline."))
        assertEquals(listOf("Drug A group" to "Drug B group"), names("Nausea occurred in 18% of the Drug A group and 29% of the Drug B group."))
        assertEquals(listOf("high-dose arm" to "placebo arm"), names("In the high-dose arm, 41% of\nparticipants reported relief\ncompared with 27% in the placebo arm\nat 8 weeks."))
        assertEquals(listOf("Ride-share drivers" to "taxi drivers"), names("Ride-share drivers earned a bonus in 22% of shifts, compared with 15% for taxi drivers."))
        assertEquals(listOf("Flipped" to "Lecture"), names("Table 2. Pass rate (%)\nMethod Week 8\nFlipped 74\nLecture 66"))
        assertEquals(listOf("Urban" to "Rural"), names("Households with broadband (%)\nRegion 2020\nUrban 92\nRural 71"))
        assertEquals("64 athletes", proposals("35% of sprinters improved, compared to 22% of throwers (n = 64 athletes).").single().finding.sample)
        assertEquals(listOf("" to ""), names("It was 40% then, 55% now."), "no name is better than a wrong one")
        assertEquals(listOf("Day 1", "Day 7"), proposals("Group Day 1 Day 7\nTutoring 90% 85%\nNo tutoring 88% 70%").map { it.finding.window?.words })
        // One group changing, a range and a single value compare nothing.
        for (t in listOf("Attendance rose from 40% to 55% over the term.", "Estimates lay between 40% and 55% of sites.", "The interval was 40%–55%.", "It rose from 18% at baseline to 47% at week 12.", "Mortality was 9.5% (95% CI 6.1 to 13.0).")) assertTrue(proposals(t).isEmpty(), t)
        val f = proposals("At baseline, 45% of the intervention group and 44% of the control group were employed.").single().finding
        assertEquals("baseline", f.window?.words); assertEquals(f, one.excerpts[0].with(f).finding(), "a moment is kept as well as a length")
    }

    @Test fun timesCompareOnlyWhenTheyCan() {
        assertTrue(Window.of("a week")!!.same(Window.of("seven days")))
        assertTrue(Window.of("24 hours")!!.same(Window.of("one day")))
        assertNull(Window.of("30 days")!!.compare(Window.of("one month")!!))
        assertTrue(Window.of("for at least a week")!!.beyond)
        assertNull(Window.of("2026 and p. 12"))
    }

    @Test fun arithmeticIsExactAndRefusesWhatItCannotDo() {
        assertEquals("0.1", plain((gap(Reading("a", n("0.3"), "%"), Reading("b", n("0.2"), "%")) as Outcome.Value).amount))
        assertIs<Outcome.Missing>(gap(Reading("a", n("3"), "%"), Reading("b", n("2"), "ms")))
        assertIs<Outcome.Missing>(relative(Reading("a", n("3"), "%"), Reading("b", n("0"), "%")))
    }

    @Test fun aWrittenRuleChangesExactlyAtItsBoundary() {
        val f = one.excerpts[0].finding()!!
        val rule = Rule.of("follow up if the gap is at least 10 points")!!
        fun at(v: String) = rule.holds(f.copy(first = f.first.copy(value = n(v))))
        assertEquals(listOf(true, false, true, true), listOf(at("72"), at("67.99"), at("68"), at("68.01")))
        assertEquals("68", plain(rule.boundary(f)!!))
        assertNull(rule.holds(null))
        assertEquals(true, Rule.of("the gap is more than 20%")!!.holds(f), "a percent rule is read as relative change")
        assertNull(Rule.of("Still true after a week?")); assertNull(Rule.of("14 points")); assertNull(Rule.of("meet at least 3 people"))
    }

    @Test fun valuesLiveOnThePassageAndSurviveOtherEdits() {
        val e = one.excerpts[0].copy(comment = "Small sample.").with(one.excerpts[0].finding())
        assertEquals("Small sample.", e.observation())
        assertEquals("Values · retrieval practice = 72% · rereading = 58% · measured at 24 hours · in 40 participants", e.comment.lines()[1])
        assertEquals(one.excerpts[0].finding(), e.finding())
        assertEquals(e.finding(), e.with(e.finding(), "New words = with · marks").finding())
        val odd = e.with(Finding(Reading("a · b = c", n("1"), "%"), Reading("తెలుగు", n("2.5"), "%"), null, "", "r1"))
        assertEquals(Finding(Reading("a - b - c", n("1"), "%"), Reading("తెలుగు", n("2.5"), "%"), null, "", "r1"), odd.finding())
        assertNull(e.copy(comment = "Values · something else entirely").finding(), "a damaged line is not guessed at")
    }

    @Test fun theDisputedSentenceIsQuestionedWordByWord() {
        val view = Evidence(docs)
        val (first, second) = view.statements
        assertEquals(listOf("14%", "at least a week", "everyone"), first.flags.map { it.phrase })
        assertEquals(first.flags.map { it.phrase }, first.flags.map { text.substring(it.start, it.end) })
        assertEquals("14 percentage points", first.flags[0].suggestion); assertTrue("24.14%" in first.flags[0].why)
        assertEquals("At seven days the difference is 1 percentage point. Nothing longer is linked.", first.flags[1].why)
        assertEquals("The linked evidence covers 40 participants.", first.flags[2].why)
        assertTrue(second.flags.isEmpty()); assertFalse("Sleep" in second.text)
        // Before the second paper is linked, only the measured time can be stated.
        val alone = Evidence(listOf(one, draft(text))).statements.first().flags[1]
        assertEquals("The linked result was measured at 24 hours. Nothing longer is linked.", alone.why)
        // The relative change and the raw values are right as written.
        assertTrue(Evidence(listOf(one, draft("It rose from 58% to 72%, about 24% [x](folio://excerpt/x1)."))).statements.single().flags.isEmpty())
        // What is kept belongs to this draft and this passage: another draft is still asked, and the paper says nothing of it.
        val kept = draft(text).keep("x2", "at least a week", "2026-12-19").keep("x2", "At least a  week", "2027-01-01")
        assertEquals(mapOf(("x2" to "at least a week") to "2026-12-19"), kept.kept()); assertTrue(kept.tags.all(::ownTag))
        val both = Evidence(listOf(one, two, kept, draft(text, "other"))).statements.groupBy { it.doc.id }
        assertEquals(listOf("14%", "everyone"), both.getValue("draft").first().open.map { it.phrase }); assertEquals(3, both.getValue("other").first().open.size)
    }

    @Test fun leavingOutAPaperAndItsRepeatsTouchesOnlyWhatDependsOnIt() {
        val quoting = paper("three", "A review repeats this: $e1").confirm("x3") { it.copy(repeats = "x1") }
        val all = docs + quoting + draft("Only a review: 14 percentage points [three](folio://excerpt/x3).", "review")
        val view = Evidence(all)
        val impact = view.test(view["x1"]!!, Scenario(without = setOf("one")))
        assertEquals(mapOf("x1" to true, "x2" to false, "x3" to true), impact.trials.associate { it.evidence.id to (it.after is Outcome.Missing) })
        assertEquals(2, impact.statements.size); assertTrue(impact.statements.all { it.lost })
        assertEquals(setOf(MarkKind.NUMBER, MarkKind.RULE), impact.marks.map { it.mark.kind }.toSet())
        // An independent replication keeps the sentence supported while the missing calculation stays missing.
        val both = draft("The gap was 14 percentage points [one](folio://excerpt/x1) [again](folio://excerpt/x4).", "both")
        val replicated = Evidence(listOf(one, paper("four", e1).confirm("x4"), both))
        val left = replicated.test(replicated["x1"]!!, Scenario(without = setOf("one")))
        assertFalse(left.statements.single().lost); assertTrue(left.trials.first { it.evidence.id == "x1" }.after is Outcome.Missing)
        assertEquals("one", view.weakest(view["x1"]!!).first().first.id)
    }

    @Test fun aTrialValueMovesTheGapAndTheRuleAndNothingElse() {
        val before = docs; val view = Evidence(before)
        val impact = view.test(view["x1"]!!, Scenario(values = mapOf("x1/0" to n("62"))))
        assertEquals("4 percentage points", impact.trials.first { it.evidence.id == "x1" }.after.text)
        assertFalse(impact.trials.first { it.evidence.id == "x2" }.changed)
        assertEquals(setOf("4 points", "Your rule no longer passes"), impact.marks.map { it.note }.toSet())
        assertEquals(listOf("draft"), impact.statements.map { it.statement.doc.id })
        assertTrue(impact.untouched >= 2)
        assertEquals(before, docs); assertTrue(view.test(view["x1"]!!, Scenario()).marks.isEmpty())
    }

    @Test fun offersTheRightPassageFirst() {
        val bare = listOf(one.copy(excerpts = emptyList()), two.copy(excerpts = emptyList()), paper("else", e1, project = "Other"))
        assertEquals(listOf("one", "two"), Evidence(bare).candidates("Memory", "14 points").map { it.source.id })
        assertEquals("two", Evidence(bare).candidates("Memory", "Still true after a week?").first().source.id)
        assertEquals(listOf("two"), Evidence(listOf(one, bare[1])).candidates("Memory", like = one.excerpts[0].finding()).map { it.source.id })
    }

    @Test fun aCorrectedPaperProposesTheSmallestEditAndKeepsTheRestOpen() {
        val (older, newer) = linkVersions(one, paper("fixed", "Corrected edition. $corrected", year = "2027"))
        val twice = draft("$text\n$disputed [Another copy](folio://excerpt/x2)\n")
        val all = listOf(older, two, notes, twice, newer)
        val c = corrections(newer, all).single()
        assertEquals("62%" to "58%", c.now.first.title to c.now.second.title); assertEquals(1, c.touches.size)
        assertEquals(listOf("14%" to "4 percentage points"), c.edits(c.touches[0]).map { it.before to it.after })
        val written = accept(c, c.touches, all, emptyList(), "3")
        assertEquals(setOf("fixed", "draft"), written.map { it.first.id }.toSet())
        val next = written.first { it.first.id == "draft" }.first.text
        assertTrue("memory by 4 percentage points for at least a week in everyone. [one 2026, p. 1]" !in next)
        assertTrue("memory by 4 percentage points for at least a week in everyone. [fixed 2027, p. 3]" in next)
        assertTrue("memory by 14% for at least a week in everyone. [Another copy](folio://excerpt/x2)" in next, "the other copy is untouched")
        val after = all.map { d -> written.firstOrNull { it.first.id == d.id }?.first ?: d }
        val view = Evidence(after)
        assertEquals(listOf("at least a week", "everyone"), view.statements.first().open.map { it.phrase }, "the interpretation is still unresolved")
        assertEquals(listOf("62", "51"), view.thread(view.all.first { it.source.id == "fixed" }).map { plain(it.finding.first.value) })
        assertEquals("fixed", view.replacement(view["x1"]!!)!!.source.id)
        // The old ink still belongs to the comparison: it is told as old, and the rule is judged by the new number.
        val mark = view.marks.single { it.kind == MarkKind.NUMBER }; assertTrue(view.outdated(mark)); assertEquals("14 points", mark.text)
        val rule = view.marks.single { it.kind == MarkKind.RULE }; assertEquals(false, rule.rule!!.holds(view.current(rule.target).finding)); assertFalse(view.outdated(rule))
        val retry = view.test(view.current(view["x1"]!!), Scenario(values = mapOf("${view.current(view["x1"]!!).id}/0" to n("70"))))
        assertEquals(setOf("12 points", "Your rule now passes"), retry.marks.map { it.note }.toSet())
        assertTrue(Evidence(all).marks.none(Evidence(all)::outdated))
        assertTrue(corrections(newer.copy(), after).isEmpty())
        assertFailsWith<Outdated> { accept(c, c.touches, after, emptyList()) }
        assertFailsWith<Outdated> { accept(c, c.touches, all.map { if (it.id == "draft") it.copy(text = it.text + "!") else it }, emptyList()) }
        // The newer edition is a correction to review, never offered as if it were another study.
        assertTrue(Evidence(all).candidates("Memory", like = one.excerpts[0].finding()).none { it.source.id == "fixed" })
        // An edition dated earlier is not a correction.
        assertTrue(corrections(newer.copy(source = newer.source.copy(date = "2020")), all.map { if (it.id == "fixed") it.copy(source = it.source.copy(date = "2020")) else it }).isEmpty())
        // Nothing is offered between papers that are only alike.
        assertTrue(corrections(newer.copy(tags = emptyList()), listOf(one, two, twice, newer.copy(tags = emptyList()))).isEmpty())
    }

    @Test fun theOrderAPaperNamesItsGroupsInChangesNothing() {
        val swapped = paper("swap", "After 24 hours, 40 participants recalled 58% with rereading and 72% of items with retrieval practice.").confirm("s1")
        assertEquals("-14", plain((swapped.excerpts[0].finding()!!.gap as Outcome.Value).amount))
        val page = Doc(id = "n", title = "N", project = "Memory", strokes = ink("gap", "14 points", "s1", 1) + ink("rule", "follow up if the gap is at least 10 points", "s1", 5))
        val view = Evidence(listOf(swapped, two, page)); val thread = view.thread(view["s1"]!!)
        assertEquals(listOf("retrieval practice", "retrieval practice"), thread.map { it.finding.first.label }); assertEquals(listOf("14 points", "1 point"), thread.map { (it.finding.gap as Outcome.Value).short })
        val rule = view.marks.single { it.rule != null }; assertEquals(true, rule.rule!!.holds(view.told(rule.target))); assertEquals("68", plain(rule.rule!!.boundary(view.told(rule.target))!!))
        assertEquals(setOf("4 points", "Your rule no longer passes"), view.test(view["s1"]!!, Scenario(values = mapOf("s1/0" to n("62")))).marks.map { it.note }.toSet())
        // A correction keeps the writer's words positive, and offers no number when the other group is now ahead.
        val better = draft("Retrieval was 14 points better, about 24% [x](folio://excerpt/s1).")
        fun fix(value: String): Pair<Correction, Statement> { val (a, b) = linkVersions(swapped, paper("fixed", swapped.pageText[0].replace("72%", value), year = "2027")); return corrections(b, listOf(a, b, better)).single().let { it to it.touches.single() } }
        assertEquals(listOf("14 points" to "4 points", "24%" to "7%"), fix("62%").let { (c, s) -> c.edits(s).map { it.before to it.after } })
        assertTrue(fix("50%").let { (c, s) -> c.edits(s) }.isEmpty(), "the claim itself is reversed: that is for the writer")
    }

    @Test fun aNumberAnotherSourceAlsoReportsIsLeftAlone() {
        val also = paper("also", "After 24 hours, 30 students recalled 72% of words with drawing and 60% with copying.").confirm("a1")
        val (older, newer) = linkVersions(one, paper("fixed", corrected, year = "2027"))
        val shared = draft("Both reached 72%, 14 points ahead [a](folio://excerpt/x1) [b](folio://excerpt/a1).")
        val c = corrections(newer, listOf(older, newer, also, shared)).single()
        assertEquals(listOf("14 points" to "4 points"), c.edits(c.touches.single()).map { it.before to it.after })
    }

    @Test fun aSentenceThatKeepsTheOldEditionIsStillTold() {
        val (older, newer) = linkVersions(one, paper("fixed", corrected))
        val all = listOf(older, two, draft("The gap was 14 percentage points [one](folio://excerpt/x1)."), newer)
        val c = corrections(newer, all).single()
        val after = accept(c, emptyList(), all, emptyList()).single().first
        val flag = Evidence(all.filter { it.id != "fixed" } + after).statements.single().flags.single()
        assertEquals(Check.EDITION, flag.check); assertEquals("4 percentage points", flag.suggestion)
    }

    @Test fun privatePapersStayOutOfSharedWork() {
        val secret = paper("secret", e2.replace("participants", "MARKER participants")).copy(localOnly = true).confirm("xs")
        val shared = Evidence(docs + secret)
        assertTrue(shared.all.none { it.id == "xs" } && shared.candidates("Memory").none { it.source.id == "secret" })
        assertTrue(shared.thread(shared["x1"]!!).none { it.id == "xs" })
        val (older, hidden) = linkVersions(one, paper("fixed", corrected).copy(localOnly = true))
        val c = corrections(hidden, listOf(older, hidden, draft(text))).single()
        assertFailsWith<Outdated> { accept(c, c.touches, listOf(older, hidden, draft(text)), emptyList()) }
    }

    @Test fun aReasonWithoutASourceIsAskedAboutAndNeverScored() {
        val journal = paper("journal", "Two interviewed engineers described the change as a way to save time.")
            .let { it.copy(excerpts = listOf(Excerpt("j", "journal", it.pdfHash!!, 0, "1", emptyList(), it.pageText[0], comment = "Speakers: engineers"))) }
        val essay = draft("The board deliberately suppressed the findings to save time, and publication was delayed [journal](folio://excerpt/j).")
        val asked = Evidence(listOf(journal, essay)).statements.single()
        assertEquals(listOf("deliberately", "to save time"), asked.flags.map { it.phrase }); assertTrue(asked.flags.all { it.check == Check.REASON && it.suggestion == null }, "no number and no verdict is invented for an argument")
        assertTrue("but not for “board”" in asked.flags[1].why, "the engineers said it, not the board")
        // The same reason, where the record gives it for the board, is not asked about again.
        val record = journal.copy(excerpts = journal.excerpts.map { it.copy(quote = "The board deliberately postponed publication to save time.") })
        assertTrue(Evidence(listOf(record, essay)).statements.isEmpty())
        assertEquals("Speakers: engineers", journal.excerpts[0].observation())
    }

    @Test fun severalDocumentsAreWrittenTogetherOrNotAtAll() {
        val root = Files.createTempDirectory("folio-evidence").toFile()
        try {
            Store(root).use { store ->
                val a = store.save(Doc(id = "a", title = "A", kind = Kind.DRAFT, text = "one")).doc
                val b = store.save(Doc(id = "b", title = "B", kind = Kind.DRAFT, text = "two")).doc
                store.save(listOf(a.copy(text = "1") to a, b.copy(text = "2") to b))
                assertEquals("1" to "2", store.get("a")!!.text to store.get("b")!!.text)
                // The second is out of date, so the first is not written either.
                assertFails { store.save(listOf(store.get("a")!!.copy(text = "x") to store.get("a")!!, b.copy(text = "y") to b)) }
                assertEquals("1" to "2", store.get("a")!!.text to store.get("b")!!.text)
                assertEquals(2, store.history("a").size)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun theSampleStudyWalksThroughFromInkToCorrection() {
        val root = Files.createTempDirectory("folio-study").toFile()
        try {
            Store(root).use { store ->
                assertNull(store.studyCorrection(), "nothing arrives before the study is there")
                val notes = store.study(); assertEquals(notes, store.study())
                val view = Evidence(store.list())
                val lead = view.candidates(notes.project, "14 points").first()
                assertEquals("study-paper-a" to 1, lead.source.id to lead.page)
                assertEquals("After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading.", lead.proposal.quote)
                assertEquals("study-cited", lead.passage?.id, "the passage the draft already cites is the one that is confirmed")
                val later = view.candidates(notes.project, "Still true after a week?").first()
                assertEquals("study-paper-b", later.source.id); assertEquals("The study did not test longer intervals.", later.proposal.limits)
                val a = store.get("study-paper-a")!!
                store.save(a.copy(excerpts = a.excerpts.map { it.with(lead.proposal.finding) }), a)
                assertEquals(listOf("14%", "at least a week", "everyone"), Evidence(store.list()).statements.single().flags.map { it.phrase })
                val fixed = store.studyCorrection()!!
                val c = corrections(fixed, store.list()).single()
                assertEquals(2, c.page); assertEquals("4 percentage points", c.now.gap.text)
                store.save(accept(c, c.touches, store.list(), listOf(Rect(0f, 0f, 1f, .1f))))
                assertTrue("by 4 percentage points for at least a week in everyone. [Sample A 2027, p. 3]" in store.get("study-draft")!!.text)
                assertTrue("14%" in store.history("study-draft").last().doc.text, "the earlier wording stays in its history")
            }
        } finally { root.deleteRecursively() }
    }

    private fun flags(text: String, vararg papers: Doc) = Evidence(papers.toList() + draft(text)).statements.flatMap { it.flags }

    @Test fun aLinkTakesOnlyItsOwnBrackets() {
        val (older, newer) = linkVersions(one, paper("fixed", corrected, year = "2027"))
        for (before in listOf("[but see ", "On the interval [0, 14) recall was ")) {
            val d = draft("${before}72% [one 2026, p. 1](folio://excerpt/x1)."); val all = listOf(older, newer, d); val c = corrections(newer, all).single()
            val next = accept(c, c.touches, all, emptyList(), "3").first { it.first.id == "draft" }.first.text
            assertEquals("${before}62% [fixed 2027, p. 3]", next.substringBefore("(folio"))
        }
        assertEquals(emptyList(), flags("[aside 72% [one](folio://excerpt/x1)", one).map { it.phrase })
        assertEquals("73%", flags("[aside 73% [one](folio://excerpt/x1)", one).single().phrase, "a number behind a bracket is looked at too")
    }

    @Test fun aShortenedWordEndsNoSentence() {
        val moved = e1.replace("72%", "62%").replace("58%", "55%")
        val (older, newer) = linkVersions(one, paper("fixed", moved, year = "2027"))
        for (joined in listOf("vs.", "approx.", "i.e.")) {
            val all = listOf(older, newer, draft("Recall was 72% $joined 58% [one](folio://excerpt/x1).")); val c = corrections(newer, all).single()
            assertEquals(listOf("72%" to "62%", "58%" to "55%"), c.edits(c.touches.single()).map { it.before to it.after }, joined)
        }
        assertEquals(2, blocks("Lee et al. found 72% [a](folio://excerpt/x1). Then 14% [b](folio://excerpt/x2).").size)
        assertEquals("See Fig. 3 for 72% [a](folio://excerpt/x1).", "First. See Fig. 3 for 72% [a](folio://excerpt/x1).".let { t -> blocks(t).single().let { t.substring(it.first) } })
        assertEquals(2, blocks("No. It was 72% [a](folio://excerpt/x1). No. It was 58% [b](folio://excerpt/x2).").size, "a short answer is a sentence")
    }

    @Test fun wordsKeptWithoutASourceStayKept() {
        val d = draft("It holds [Lee 2020, p. 3](folio://excerpt/gone)."); val asked = Evidence(listOf(one, d)).statements.single().open.single()
        assertEquals("The linked passage is no longer in this library.", asked.why)
        assertTrue(Evidence(listOf(one, d.keep(asked.evidence!!, asked.phrase, "2026-12-22"))).statements.single().open.isEmpty())
    }

    @Test fun aSourceInTheTrashIsSaid() {
        val d = draft("Recall was 72% [one 2026, p. 1](folio://excerpt/x1).")
        assertEquals("The linked passage is in the Trash.", Evidence(listOf(one.copy(deleted = true), d)).statements.single().flags.single().why)
        val held = one.copy(localOnly = true); assertTrue(Evidence(listOf(held, d)).statements.none { s -> s.flags.any { it.check == Check.SOURCE } }, "a private paper is there, only not shown")
        // An edition that took this one's place and was then thrown away does not stand in the way of the next.
        val (older, newer) = linkVersions(one, paper("fixed", corrected, year = "2027")); val all = listOf(older, newer, d); val c = corrections(newer, all).single()
        val done = accept(c, emptyList(), all, emptyList()).single().first
        assertTrue(accept(c, c.touches, listOf(older, newer, done.copy(id = "binned", deleted = true), d), emptyList()).isNotEmpty())
    }

    @Test fun numbersThatAreNoResultOrStandInAnotherSourceAreNotCalledWrong() {
        val kim = paper("kim", "Kim found 80% of words after a day.").let { it.copy(excerpts = listOf(Excerpt("k1", it.id, it.pdfHash!!, 0, "1", emptyList(), "Kim found 80% of words after a day."))) }
        for (t in listOf("Recall was 72% (95% CI 65 to 79)", "Recall was 72%, with a 95% confidence interval of 65 to 79", "Recall was 72% (confidence level 95%)", "Recall was 72% on a 7-point scale", "It was 72% on a 5-point Likert scale"))
            assertEquals(emptyList(), flags("$t [one](folio://excerpt/x1).", one).map { it.phrase }, t)
        for (t in listOf("Recall reached 40% in large-scale trials", "It was 40% of small-scale farms", "It was 40% on the scale", "There was 40% confidence in vaccines", "Recall was 40% on a 5-point Likert scale"))
            assertEquals(listOf("40%"), flags("$t [one](folio://excerpt/x1).", one).map { it.phrase }, t)
        assertEquals(emptyList(), flags("Lee found 72% [one](folio://excerpt/x1), Kim found 80% [kim](folio://excerpt/k1).", one, kim).map { it.phrase })
        assertEquals(listOf("80%"), flags("Lee found 72% and 80% [one](folio://excerpt/x1).", one, kim).map { it.phrase }, "a source that is not cited does not speak for it")
        val (older, newer) = linkVersions(one, paper("fixed", corrected, year = "2027")); val same = kim.copy(excerpts = kim.excerpts.map { it.copy(quote = "Kim found 72% of words.") })
        val all = listOf(older, newer, same, draft("Both Lee [one](folio://excerpt/x1) and Kim [kim](folio://excerpt/k1) report 72%.")); val c = corrections(newer, all).single()
        assertTrue(c.edits(c.touches.single()).isEmpty(), "it may be Kim's number")
    }

    @Test fun oneValueWrittenTwoWaysIsOneAnswer() {
        val table = corrected + " In the table, 58.0% with rereading and 62.0% with retrieval practice after 24 hours."
        val (older, newer) = linkVersions(one, paper("fixed", table, year = "2027")); val d = draft("Recall was 72% [one](folio://excerpt/x1).")
        assertEquals(listOf("62%"), corrections(newer, listOf(older, newer, d)).single().let { c -> c.edits(c.touches.single()).map { it.after } })
        val said = paper("again", e1.replace("72%", "72.0%")); val shown = said.confirm("g1")
        assertTrue(Evidence(listOf(shown)).candidates("Memory", like = shown.excerpts[0].finding()).isEmpty())
        val trimmed = shown.copy(excerpts = shown.excerpts.map { e -> e.finding()!!.let { f -> e.with(f.copy(first = f.first.copy(value = n("72"))), "") } })
        assertTrue(Evidence(listOf(trimmed)).candidates("Memory", like = trimmed.excerpts[0].finding()).isEmpty(), "it was confirmed already")
    }

    @Test fun twoEqualValuesThatPartAreLeftToTheWriter() {
        val even = paper("even", e1.replace("72%", "60%").replace("58%", "60%")).confirm("v1")
        val (older, newer) = linkVersions(even, paper("fixed", e1.replace("72%", "65%").replace("58%", "60%"), year = "2027"))
        val c = corrections(newer, listOf(older, newer, draft("Both groups recalled 60% [even](folio://excerpt/v1)."))).single()
        assertTrue(c.edits(c.touches.single()).isEmpty())
    }

    @Test fun aMonthIsLongerThanTwoWeeks() {
        fun after(id: String, time: String) = paper(id, e1.replace("After 24 hours", "After $time")).confirm("$id-x")
        val month = after("month", "one month"); val week = after("week", "one week"); val year = after("year", "one year")
        val view = Evidence(listOf(year, month, week)); assertEquals(listOf("week", "month", "year"), view.thread(view["month-x"]!!).map { it.source.id })
        assertTrue(flags("It lasts more than two weeks [month](folio://excerpt/month-x).", month).none { "Nothing longer" in it.why })
        assertTrue(flags("It lasts more than two months [month](folio://excerpt/month-x).", month).any { "Nothing longer" in it.why })
        assertFalse(Window.of("30 days")!!.same(Window.of("one month")), "close is not the same")
    }

    @Test fun numbersThatMatchDoNotVouchForTheirGroups() {
        fun note(t: String) = Evidence(listOf(one, draft("$t [one](folio://excerpt/x1)."))).statements.single().note
        assertEquals("Both numbers stand in what is linked. Check which group each one belongs to.", note("Rereading gave 72% and practice 58%"))
        assertEquals("Nothing here disagrees with what is linked.", note("Practice gave 72%"))
    }
}
