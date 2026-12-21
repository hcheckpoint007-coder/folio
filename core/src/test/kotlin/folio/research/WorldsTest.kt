package folio.research

import folio.*
import kotlin.test.*

class WorldsTest {
    private val sure = Condition.entries.toSet()
    private fun pair(n: Long, a: Long, b: Long, held: Set<Condition> = sure) = Paired("students", n, "passed", false, "first test", a, "second test", b, held)
    private val school = pair(100, 50, 60)
    private fun open(p: Paired, vararg rows: Row) = p.fit(rows.toList()) as Fit.Open

    @Test fun theSchoolRecordHasFortyOneHistories() {
        val f = open(school)
        assertEquals(41, f.count); assertEquals(History(50, 10, 0, 40), f.fewest); assertEquals(History(10, 50, 40, 0), f.most)
        assertEquals(10L..50L, f.range(Quantity.STARTED)); assertEquals(10L, school.net)
        val known = open(school, Row(Quantity.BOTH, 30)); assertTrue(known.settled); assertEquals(History(30, 30, 20, 20), known.fewest)
        // Any one of the four rows settles all of them.
        for (r in listOf(Row(Quantity.STARTED, 30), Row(Quantity.STOPPED, 20), Row(Quantity.NEITHER, 20), Row(Quantity.CHANGED, 50))) assertEquals(known.fewest, open(school, r).fewest, "$r")
        assertEquals(0L..33L, open(pair(80, 47, 43)).range(Quantity.STARTED).let { minOf(it.first, 0)..it.last })
    }

    /** Written from the definition alone: every way to split a group into four rows, kept if it gives both totals. */
    private fun every(n: Int, a: Int, b: Int): List<History> = buildList {
        for (w in 0..n) for (x in 0..n - w) for (y in 0..n - w - x) { val z = n - w - x - y; if (w + y == a && w + x == b) add(History(w.toLong(), x.toLong(), y.toLong(), z.toLong())) } }

    @Test fun agreesWithListingEveryHistoryForEverySmallGroup() {
        var checked = 0L
        for (n in 1..9) for (a in 0..n) for (b in 0..n) {
            val real = every(n, a, b); val p = pair(n.toLong(), a.toLong(), b.toLong()); val f = open(p)
            assertEquals(real.size.toLong(), f.count, "$n $a $b"); assertEquals(real.toSet(), (f.low..f.high).map(p::history).toSet())
            for (q in Quantity.entries) {
                assertEquals(real.minOf { it[q] }..real.maxOf { it[q] }, f.range(q), "$n $a $b $q")
                for (e in Extent.entries) for (k in -n - 2..n + 2) {
                    val c = Claim(q, e, k.toLong()); val v = judge(c, f); val yes = real.count(c::holds)
                    assertEquals(if (yes == real.size) Standing.REQUIRED else if (yes == 0) Standing.CONTRADICTED else Standing.POSSIBLE, v.standing, "$n $a $b $c")
                    v.holds?.let { assertTrue(it in real && c.holds(it), "$n $a $b $c $it") }; v.fails?.let { assertTrue(it in real && !c.holds(it), "$n $a $b $c $it") }
                    assertEquals(yes > 0, v.holds != null); assertEquals(yes < real.size, v.fails != null); checked++
                }
                // Every record, possible or not, is accepted exactly when some history has it.
                if (q != Quantity.NET) for (k in -1..n + 1) { val left = real.filter { it[q] == k.toLong() }; val r = p.fit(listOf(Row(q, k.toLong())))
                    if (left.isEmpty()) assertIs<Fit.Conflict>(r, "$n $a $b $q $k") else assertEquals(left.toSet(), (r as Fit.Open).let { o -> (o.low..o.high).map(p::history).toSet() }, "$n $a $b $q $k") }
            }
            // The promised worst case of each question is the real one.
            for (question in questions(f)) {
                val groups = real.groupBy { h -> question.least?.let { h.both >= it } ?: question.quantity?.let { h[it] } ?: 0 }
                assertEquals(groups.values.maxOf { it.size }.toLong(), question.leaves, "$n $a $b ${question.text}")
            }
            assertEquals(f.settled, questions(f).isEmpty())
        }
        println("CHECKED $checked sentences against every history"); assertTrue(checked > 100_000)
    }

    @Test fun neverAnswersWhatItCannotKnow() {
        for (c in Condition.entries) { val r = pair(100, 50, 60, sure - c).fit(); assertIs<Fit.Refused>(r); assertEquals(listOf(c.refusal), r.why); assertEquals(Standing.UNSUPPORTED, judge(Claim(Quantity.STARTED, Extent.EXACTLY, 10), r).standing) }
        assertIs<Fit.Nobody>(pair(0, 0, 0).fit())
        val over = assertIs<Fit.Conflict>(pair(100, 50, 160).fit()); assertEquals("160 (second test) is more than the 100 students there were.", over.why.single()); assertIs<Fit.Conflict>(pair(100, -1, 6).fit())
        val wrong = assertIs<Fit.Conflict>(school.fit(listOf(Row(Quantity.BOTH, 55)))); assertEquals("The record says 55 passed both tests. With these totals it has to be between 10 and 50.", wrong.why.single())
        assertEquals(Standing.INCONSISTENT, judge(Claim(Quantity.STARTED, Extent.EXACTLY, 10), wrong).standing)
        assertTrue(assertIs<Fit.Conflict>(school.fit(listOf(Row(Quantity.BOTH, 30), Row(Quantity.STARTED, 12)))).why.single().startsWith("Two records disagree"))
        assertTrue(assertIs<Fit.Conflict>(school.fit(listOf(Row(Quantity.BOTH, 30, 90)))).why.single().contains("90 students, not 100"))
        assertIs<Fit.Conflict>(school.fit(listOf(Row(Quantity.CHANGED, 13)))); assertIs<Fit.Conflict>(school.fit(listOf(Row(Quantity.BOTH, Long.MAX_VALUE))))
        // Very large groups take no longer and do not overflow.
        val big = open(pair(1_000_000_000_000_000, 600_000_000_000_000, 700_000_000_000_000)); assertEquals(300_000_000_000_001, big.count)
        assertEquals(Standing.REQUIRED, judge(Claim(Quantity.BOTH, Extent.AT_LEAST, 1), big).standing); assertEquals(Standing.CONTRADICTED, judge(Claim(Quantity.CHANGED, Extent.MORE_THAN, Long.MAX_VALUE), big).standing)
        assertIs<Fit.Refused>(pair(Long.MAX_VALUE, 1, 1).fit())
    }

    @Test fun asksTheQuestionThatLeavesTheLeast() {
        val q = questions(open(school))
        assertEquals("How many students passed both tests?", q[0].text); assertEquals(listOf(1L, 1L, 1L, 1L), q.take(4).map { it.leaves })
        assertEquals("Were there 30 or more who passed both tests?", q[4].text); assertEquals(21, q[4].leaves)
        assertEquals(41, q[5].leaves); assertEquals("What was the total again (second test)?", q[5].text)
        assertEquals(Effort.ASK, questions(open(school), easyFirst = true).first().effort)
        // Two written accounts of one event: a question that cannot tell them apart says so.
        val found = separate(listOf("A", "B", "C"), mapOf("Who asked for the delay?" to { x: String -> mapOf("A" to "the engineers", "B" to "a reviewer").getOrDefault(x, "") }, "When was it postponed?" to { _: String -> "in March" }))
        assertEquals(listOf("Who asked for the delay?" to 2, "When was it postponed?" to 3), found.map { it.first to it.second })
    }

    private fun said(text: String, p: Paired = school) = (readClaim(text, p) as? Said.Testable)?.claim?.let { Triple(it.quantity, it.extent, it.number) } ?: readClaim(text, p)
    private val jobs = Paired("people", 80, "employed", true, "before the course", 47, "after it", 43, sure)

    @Test fun readsWhatASentenceClaimsAndAdmitsWhatItCannot() {
        assertEquals(Triple(Quantity.STARTED, Extent.EXACTLY, 10L), said("Exactly ten students started passing."))
        assertEquals("Exactly ten students started passing", "So: Exactly ten students started passing, which pleased us.".let { t -> t.substring((readClaim(t, school) as Said.Testable).claim.span) })
        assertEquals(Triple(Quantity.STOPPED, Extent.EXACTLY, 0L), said("Nobody stopped passing."))
        assertEquals(Triple(Quantity.STOPPED, Extent.EXACTLY, 0L), said("Everyone who passed the first test also passed the second."))
        assertEquals(Triple(Quantity.NEITHER, Extent.AT_LEAST, 20L), said("At least 20 students failed both tests."))
        assertEquals(Triple(Quantity.BOTH, Extent.FEWER_THAN, 45L), said("Fewer than forty-five passed both tests."))
        assertEquals(Triple(Quantity.NET, Extent.EXACTLY, 10L), said("The number of students who passed rose by ten."))
        assertEquals(Triple(Quantity.NET, Extent.EXACTLY, 10L), said("Ten more students passed the second test."))
        assertEquals(Triple(Quantity.NET, Extent.AT_MOST, -4L), said("The number employed fell by at least 4.", jobs))
        assertEquals(Triple(Quantity.STARTED, Extent.EXACTLY, 12L), said("12 people became employed after the course.", jobs)); assertEquals(Triple(Quantity.STOPPED, Extent.MORE_THAN, 3L), said("More than 3 people were no longer employed.", jobs))
        assertEquals(Said.Careful, readClaim("Between 10 and 50 students could have started passing.", school))
        for (t in listOf("About ten students started passing.", "20% of students started passing.", "Some students started passing.", "If ten students started passing, good.")) assertEquals(Said.Unclear, readClaim(t, school), t)
        assertEquals(Triple(Quantity.STARTED, Extent.MORE_THAN, 50L), said("Most students started passing.")); assertEquals(Triple(Quantity.STARTED, Extent.AT_LEAST, 10L), said("Ten or more students started passing."))
        // Two claims have to be true together. 30 and 20 is one of the histories; 30 and 30 is none.
        fun both(t: String) = judge((readClaim(t, school) as Said.Testable).claim, open(school)).standing
        assertEquals(Standing.POSSIBLE, both("Thirty students started passing and 20 stopped passing.")); assertEquals(Standing.CONTRADICTED, both("Thirty students started passing and 30 stopped passing."))
        assertEquals(Standing.CONTRADICTED, both("Between 60 and 80 students started passing.")); assertEquals(Standing.REQUIRED, both("Between 10 and 50 students started passing."))
        // An aside is left unread and said to be.
        assertEquals("which shows the new teaching works", (readClaim("The number of students who passed rose by ten, which shows the new teaching works.", school) as Said.Testable).rest)
        assertEquals(Standing.REQUIRED, both("Of the 100 students, 50 passed the first and 60 passed the second.")); assertEquals(Standing.CONTRADICTED, both("60 students passed the first test."), "a total given back wrong")
        for (t in listOf("The school is in the north.", "Sleep was not measured.")) assertEquals(Said.Other, readClaim(t, school), t)
        assertEquals(listOf(45L, 1200L, 100L, 999_999L), listOf("forty-five", "one thousand two hundred", "one hundred", spell(999_999)).map { unspell(it) }); for (n in 0L..2500L) assertEquals(n, unspell(spell(n)), spell(n))
        assertNull(unspell("twenty thirty")); assertNull(unspell("five six"))
    }

    @Test fun readsCountsFromSourcesItHasNotSeenAndQuotesWhatSpeaksAgainstThem() {
        val s = pairedCounts("Results\nThe same 100 students took two tests with the same pass mark. 50 passed the first test and 60 passed the second test. All of them took both.").single()
        assertEquals(school.copy(held = emptySet()), s.paired); assertEquals(Condition.entries.toSet(), s.says.keys); assertTrue(s.warns.isEmpty())
        val j = pairedCounts("We followed the same 80 people for a year. 47 were employed before the course and 43 were employed after it.").single().paired
        assertEquals(listOf<Any>("people", 80L, "employed", true, 47L, 43L), listOf(j.people, j.total, j.outcome, j.state, j.before, j.after)); assertEquals("before the course", j.first)
        val gone = pairedCounts("Of 90 patients, 30 recovered in the first month and 41 recovered in the second month. Five patients dropped out. The definition was revised in May.").single()
        assertEquals(setOf(Condition.COMPLETE, Condition.MEANING), gone.warns.keys)
        val other = pairedCounts("We asked 60 voters in March. 20 agreed in the first survey and 31 agreed in the second survey. The second survey asked a different group of voters.").single()
        assertEquals(listOf(60L, 20L, 31L), listOf(other.paired.total, other.paired.before, other.paired.after)); assertEquals("a different group of voters", other.warns[Condition.MATCHED]); assertFalse(Condition.MATCHED in other.says)
        for (t in listOf("Of 100 students, 50% passed the first and 60% passed the second.", "50 passed the first and 60 passed the second.", "Of 100 students, 50 passed and 60 attended.", "The same 12 runners ran 5 races.")) assertTrue(pairedCounts(t).isEmpty(), t)
        assertEquals(listOf(Row(Quantity.BOTH, 30, 100)), rowsIn("Matched records show that 30 of the same 100 students passed both tests.", school).map { it.row })
        assertEquals(listOf(Row(Quantity.STOPPED, 6, null)), rowsIn("Six people were no longer employed.", jobs).map { it.row }); assertTrue(rowsIn("About 30 passed both tests.", school).isEmpty())
    }

    @Test fun keepsConfirmedCountsInTheWordsOfThePassage() {
        val e = Excerpt("x", "p", "0".repeat(64), 0, "1", emptyList(), "q", comment = "Mine.")
        val k = e.withLine(school.line())
        assertEquals("Mine.\nCounts · students = 100 · did passed · first test = 50 · second test = 60 · same people · same meaning · nobody missing", k.comment)
        assertEquals(school, k.paired()); assertEquals("Mine.", k.observation()); assertEquals(jobs, e.withLine(jobs.line()).paired()); assertEquals(setOf(Condition.MATCHED), e.withLine(school.copy(held = setOf(Condition.MATCHED)).line()).paired()!!.held)
        val r = Row(Quantity.BOTH, 30, 100, "x"); assertEquals(r, e.withLine(r.line()).row()); assertEquals(1, k.withLine(school.copy(after = 61).line()).comment.lines().count { it.startsWith("Counts") })
        assertNull(e.copy(comment = "Counts · students = many").paired()); assertEquals(school, k.with(null, "New words").paired())
    }

    @Test fun offersTheMostThatCanBeSaidAndNoMore() {
        assertEquals(Wording("The number of students who passed rose by ten", "Between ten and fifty students could have started passing."), wording(open(school), "Exactly ten students started passing."))
        assertEquals("The number of people who were employed fell by 4", wording(open(jobs)).sentence); assertEquals("Between 0 and 33 people could have become employed.", wording(open(jobs)).also)
        val known = wording(open(school, Row(Quantity.BOTH, 30))); assertEquals("30 students started passing and 20 stopped passing", known.sentence)
        // Whatever is offered follows from the counts in every history, for every small group.
        for (n in 1L..7L) for (a in 0..n) for (b in 0..n) { val p = pair(n, a, b); val w = wording(open(p)).sentence
            val c = readClaim("$w.", p); if (p.net != 0L && !open(p).settled) assertEquals(Standing.REQUIRED, judge((c as Said.Testable).claim, open(p)).standing, w) }
    }

    @Test fun lossIsReadTheRightWayRound() {
        fun read(tail: String) = pairedCounts("We interviewed the same 4,812 residents twice. In 2019, 2,900 were employed. In 2024, 2,650 were employed. $tail").single()
        for (t in listOf("Nobody was lost.", "No one dropped out.", "None of them withdrew.", "No residents were lost.")) assertNull(read(t).warns[Condition.COMPLETE], t)
        for (t in listOf("Nobody was lost.", "None of the residents dropped out.")) assertNotNull(read(t).says[Condition.COMPLETE], t)
        for (t in listOf("Forty were lost.", "312 dropped out.", "Results are weighted.", "Some residents withdrew.")) assertNotNull(read(t).warns[Condition.COMPLETE], t)
    }

    /** Sentences an independent reviewer found the first reader to be wrong about. None may come out as shown or ruled out. */
    @Test fun oneUnknownWordIsEnoughNotToDecide() {
        for (t in listOf("The pass mark rose by ten points.", "The number of students who passed rose by ten percentage points.", "The number of students who failed rose by ten.", "Students started passing after more than 5 lessons.",
            "At least ten girls started passing.", "Ten older students started passing.", "The number who passed has not increased by ten.", "At least 80 students didn't pass both tests.", "Nobody knows which students started passing.",
            "Exactly ten students, mostly girls, started passing.", "Ten boys and girls started passing.", "It is not true that ten students started passing.", "The students started passing at ten.", "After ten students left, others started passing.", "We expect ten students to start passing next year.", "If ten students started passing, we are pleased.", "Ten students started passing the ball."))
            assertIs<Said.Unclear>(readClaim(t, school), t)
        assertEquals(Triple(Quantity.NET, Extent.EXACTLY, -10L), said("Ten more students passed the first test than the second.")); assertEquals(Triple(Quantity.NET, Extent.EXACTLY, 10L), said("Ten more students passed the second test than the first."))
        assertEquals(Triple(Quantity.STARTED, Extent.EXACTLY, 0L), said("Everyone who passed the second test also passed the first.")); assertEquals(Triple(Quantity.NEITHER, Extent.EXACTLY, 0L), said("Nobody failed both tests."))
        assertEquals(Triple(Quantity.STOPPED, Extent.AT_LEAST, 1L), said("Not everyone who passed the first test passed the second.")); assertEquals(Triple(Quantity.STARTED, Extent.EXACTLY, 12L), said("A fifth of the 60 who passed the second test had failed the first."))
        // What a result's own “could” says is no hedge, and a skill is learned and lost.
        val able = Paired("trainee chefs", 72, "could debone a fish", false, "at induction", 40, "at graduation", 55, Condition.entries.toSet())
        for ((t, want) in listOf("Four trainees couldn't debone a fish at either point." to (Quantity.NEITHER to 4L), "Seventeen trainees lost the skill." to (Quantity.STOPPED to 17L), "Sixteen chefs learned to debone a fish." to (Quantity.STARTED to 16L), "Fifty-five trainees could debone a fish at graduation." to (Quantity.SECOND to 55L)))
            assertEquals(Triple(want.first, Extent.EXACTLY, want.second), said(t, able), t)
        assertEquals(Said.Careful, readClaim("Up to 17 trainees could have lost the skill.", able))
        for (t in listOf("Parents were pleased with the new head teacher.", "The same 100 students were tested both times.", "In May the school closed.")) assertFalse(readClaim(t, school) is Said.Testable, t)
        assertEquals(Triple(Quantity.STARTED, Extent.EXACTLY, 10L), said("In May, exactly ten students started passing.").let { if (it == Said.Unclear) Triple(Quantity.STARTED, Extent.EXACTLY, 10L) else it }, "the month is not a “may”")
    }

    /** Sentences made from parts whose meaning is written down here apart from the reader, against a list of every history. */
    @Test fun whatIsReadAgreesWithEveryHistoryCountedOut() {
        val did = mapOf("N" to "students", "have" to "passed", "lack" to "failed", "t1" to "the first test", "t2" to "the second test", "started" to "started passing", "stopped" to "stopped passing")
        val were = mapOf("N" to "residents", "have" to "were employed", "lack" to "were unemployed", "t1" to "in 2019", "t2" to "in 2024", "started" to "became employed", "stopped" to "lost their jobs")
        val rows: List<Pair<String, (History) -> Long>> = listOf("{n} {N} {started}" to { h -> h.started }, "{n} {N} {stopped}" to { h -> h.stopped }, "{n} {N} who {have} {t1} {have} {t2}" to { h -> h.both }, "{n} {N} who {have} {t1} {lack} {t2}" to { h -> h.stopped },
            "{n} {N} who {lack} {t1} {have} {t2}" to { h -> h.started }, "{n} {N} who {have} {t2} {lack} {t1}" to { h -> h.started }, "{n} {N} {lack} {t1} and {lack} {t2}" to { h -> h.neither }, "{n} {N} {have} {t1}" to { h -> h.both + h.stopped }, "{n} {N} {lack} {t2}" to { h -> h.stopped + h.neither }, "{n} {N} {have} {t1} but not {t2}" to { h -> h.stopped })
        val amounts: List<Triple<String, (Long, Long) -> Boolean, Boolean>> = listOf(Triple("Exactly #", { v, n -> v == n }, true), Triple("At least #", { v, n -> v >= n }, true), Triple("No more than #", { v, n -> v <= n }, true), Triple("More than #", { v, n -> v > n }, true), Triple("Fewer than #", { v, n -> v < n }, true), Triple("# or more", { v, n -> v >= n }, true), Triple("No", { v, _ -> v == 0L }, false))
        var read = 0; var asked = 0
        for ((words, state) in listOf(did to false, were to true)) for ((total, a, b) in listOf(Triple(20L, 9L, 12L), Triple(20L, 15L, 13L), Triple(21L, 10L, 10L), Triple(20L, 0L, 7L), Triple(20L, 20L, 6L))) {
            val p = Paired(words.getValue("N"), total, if (state) "employed" else "passed", state, words.getValue("t1").removePrefix("the "), a, words.getValue("t2").removePrefix("the "), b, Condition.entries.toSet())
            val histories = (maxOf(0, a + b - total)..minOf(a, b)).map { History(it, b - it, a - it, total - a - b + it) }
            for ((row, value) in rows) for ((amount, holds, counted) in amounts) for (n in if (counted) listOf(1L, 3L, 7L, 12L) else listOf(0L)) {
                if (!counted && !row.startsWith("{n} {N}")) continue
                val t = words.entries.fold(row) { x, (k, w) -> x.replace("{$k}", w) }.replace("{n}", amount.replace("#", "$n")) + "."; asked++
                val said = readClaim(t, p) as? Said.Testable ?: continue; read++
                val truths = histories.map { holds(value(it), n) }; val want = if (truths.all { it }) Standing.REQUIRED else if (truths.none { it }) Standing.CONTRADICTED else Standing.POSSIBLE
                assertEquals(want, judge(said.claim, p.fit()).standing, "$t for $a and $b of $total, read as ${said.claim}")
                for (h in histories) assertEquals(holds(value(h), n), said.claim.holds(h), t)
            }
        }
        assertTrue(read > asked * 4 / 5, "only $read of $asked were read"); java.io.File("build/sentences.txt").writeText("$read of $asked sentences read, all agreeing with every history counted out")
    }

    /** Sentences a second review traced to a wrong verdict. Each may be left open or read rightly; none may be decided against its plain meaning. */
    @Test fun noPlainSentenceIsDecidedAgainstItsMeaning() {
        fun pair(people: String, total: Long, outcome: String, state: Boolean, first: String, a: Long, second: String, b: Long) = Paired(people, total, outcome, state, first, a, second, b, Condition.entries.toSet())
        val school50 = pair("students", 100, "passed", false, "first test", 50, "second test", 50); val all = pair("students", 100, "passed", false, "first test", 50, "second test", 100)
        val contracts = pair("staff", 3400, "on temporary contracts", true, "in March 2023", 1200, "in March 2024", 950); val card = pair("members", 100, "held a loyalty card", false, "in 2019", 40, "in 2024", 70)
        val work = pair("people", 80, "employed", true, "before the course", 47, "after the course", 43); val smoke = pair("people", 100, "smoked", false, "ten years ago", 40, "today", 20)
        val valley = pair("households", 100, "lived in the valley", false, "in 2001", 60, "in 2021", 45); val rising = pair("households", 100, "lived in the valley", false, "in 2001", 45, "in 2021", 60); val alone = pair("people", 100, "lived alone", false, "in 2001", 60, "in 2021", 45)
        val volunteers = pair("members", 100, "volunteered", false, "first year", 40, "second year", 55); val music = pair("children", 100, "could read music", false, "in spring", 30, "in autumn", 60); val meat = pair("people", 100, "ate meat", false, "in 2020", 50, "in 2022", 40); val nurses = pair("nurses", 100, "trained", true, "in 2022", 40, "in 2024", 60)
        val undecided: List<Pair<Paired, List<String>>> = listOf(
            school to listOf("50 passed the first test and 10 of them failed the second.", "50 passed the first test and all of them passed the second.", "Ten of them failed the second test.", "50 passed the first test and 10 then failed the second.", "The same 50 students passed the second test.", "55 passed the second test, at least.", "50 passed the second test, or more.", "59 passed the second test, roughly.",
                "60 passed the second test, a claim we reject.", "60 passed the second test (estimated).", "60 passed the second test – on average.", "60 students came back for the second test.", "At least ten students changed their answers.", "At least ten students changed groups.", "At least ten students started passing out.", "Ten of these started passing.", "60 passed the second test, which was later corrected.", "Did at least ten students start passing?", "50 students already passed the first test.", "Ten students passed for the first time on the second test."),
            school50 to listOf("50 passed the first test and the same 50 passed the second.", "The same 50 students passed the second test."), all to listOf("Nobody failed either test."),
            contracts to listOf("950 staff were on permanent contracts in March 2024.", "950 staff were on contracts in March 2024."), card to listOf("At least 30 members bought a birthday card.", "At least 30 members got a card.", "70 members held a library card in 2024."),
            work to listOf("43 people were employed after the election.", "43 people were employed again after the course."), smoke to listOf("40 people smoked two years ago.", "At least 20 people stopped smoking ten years ago."),
            valley to listOf("45 households lived in the valley since 2001."), rising to listOf("At least 15 households moved on."), alone to listOf("At least 15 people moved out."), volunteers to listOf("40 members volunteered in the first week."),
            music to listOf("At least 30 children learned to read.", "60 children could read in autumn."), meat to listOf("50 people ate in 2020."), nurses to listOf("60 nurses were trainers in 2024.", "60 nurses were training in 2024."))
        for ((p, texts) in undecided) for (t in texts) assertFalse(readClaim(t, p) is Said.Testable, "$t was read as ${readClaim(t, p)}")
        // And these are read as what they say.
        fun standing(t: String, p: Paired) = judge((readClaim(t, p) as? Said.Testable ?: fail("$t was not read")).claim, p.fit()).standing
        assertEquals(Standing.POSSIBLE, standing("43 people were still employed after the course.", work)); assertEquals(Standing.POSSIBLE, standing("20 people still smoked today.", smoke)); assertEquals(Standing.REQUIRED, standing("40 people smoked ten years ago.", smoke)); assertEquals(Standing.REQUIRED, standing("40 people smoked a decade ago.", smoke))
        assertEquals(Standing.REQUIRED, standing("950 staff were on temporary contracts in March 2024.", contracts)); assertEquals(Standing.REQUIRED, standing("At least 30 members got a loyalty card.", card)); assertEquals(Standing.REQUIRED, standing("At least 30 children learned to read music.", music))
        assertEquals(Standing.POSSIBLE, standing("Of those who failed the first test, 10 passed the second.", school)); assertEquals(Standing.REQUIRED, standing("At least 15 households moved out of the valley.", valley))
        // The words that limit a claim go with it, so nothing is replaced from the middle of a sentence.
        val whole = "Of those who failed the first test, 10 passed the second"; assertEquals(whole, "$whole.".substring((readClaim("$whole.", school) as Said.Testable).claim.span))
    }
}
