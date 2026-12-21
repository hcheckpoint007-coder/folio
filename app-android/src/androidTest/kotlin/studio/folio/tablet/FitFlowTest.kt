package studio.folio.tablet

import android.view.View
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import folio.*
import folio.research.*
import org.junit.Assert.*
import org.junit.Test

/** Two totals, what else fits them, the record that settles it, and the same steps on a study nobody prepared. */
internal class FitFlowTest : WindowWalk() {
    private fun Walk.sample(then: String, make: DeskFixtureActivity.() -> Doc) {
        if (android.os.Bundle(androidx.test.platform.app.InstrumentationRegistry.getArguments()).getString("night") != null) on { settings.night = true }
        var ready = false; on { work({ make() }) { open(it); ready = true } }
        until("the sample") { ready && doc.id == then && (sheet.isLaidOut || doc.kind == Kind.DRAFT) }
    }
    private fun under(v: View): List<View> = listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { under(v.getChildAt(it)) } else emptyList()
    /** Types into a field of the panel, never into the page behind it. */
    private fun Walk.say(i: Int, v: String) { on { under(evidence!!.content).filterIsInstance<EditText>()[i].setText(v) }; ins.waitForIdleSync() }
    private fun Walk.press(prefix: String) { until(prefix) { views().any { it.contentDescription?.startsWith(prefix) == true } }; on { views().first { it.contentDescription?.startsWith(prefix) == true && it.hasOnClickListeners() }.performClick() }; ins.waitForIdleSync() }
    private fun Walk.row(name: String, n: String) = until("$name, $n") { views().any { it.contentDescription == "$name, $n" } }
    /** Everything the panel says, scrolled into view or not. */
    private fun Walk.panel(text: String) {
        until("“$text” in the panel") { evidence?.content?.let(::under).orEmpty().any { v -> v is TextView && text in v.text } }
    }
    private fun Walk.top() { on { (evidence!!.content.parent as android.widget.ScrollView).scrollTo(0, 0) }; ins.waitForIdleSync() }

    @Test fun twoTotalsTheirHistoriesTheRecordAndBack() = walk {
        sample("school-notes") { store.school() }; snap("f1-writing")
        val ink = on { doc.strokes.map { Triple(it.id, it.samples, it.color) } }; val letter = on { store.get("school-draft")!!.text }; val paper = on { store.get("school-totals")!!.pageText }
        lasso(boxOf("school-claim")); link(); sees("The same people, counted twice"); say(0, "exactly ten students started passing")
        press("50  ·  60  of 100"); sees("Check the counts"); panel("Say which of the three are true"); snap("f2-counts")
        for (c in listOf("The same people both times", "It meant the same both times", "Everyone was counted both times")) tap(c)
        panel("41 different histories fit these totals"); snap("f3-counts-true"); link()
        // Taking it back takes back the paper's counts and the link on the ink together.
        sees("Kept with Sample C 2026"); tap("Undo"); until("the link is gone") { doc.strokes.none { it.link != null } && store.get("school-totals")!!.excerpts.none { it.paired() != null } }
        lasso(boxOf("school-claim")); link(); say(0, "exactly ten students started passing"); press("50  ·  60  of 100"); for (c in listOf("The same people both times", "It meant the same both times", "Everyone was counted both times")) tap(c); link()
        sees("What the counts show"); panel("10 is the net increase, not a count of who changed. Between 10 and 50 students could have started passing."); snap("f4-shown")

        tap("What else fits?"); sees("41 histories fit the same two totals"); row("Passed both", "50"); row("Started passing", "10"); row("Stopped passing", "0"); row("Failed both", "40"); top(); snap("f5-fewest")
        panel("is true in this history"); tap("Most changes"); row("Passed both", "10"); row("Started passing", "50"); row("Stopped passing", "40"); row("Failed both", "0"); panel("The net change is still 10"); panel("is not true in this history"); top(); snap("f6-most")
        on { views().filterIsInstance<SeekBar>().single().let { it.requestFocus(); it.onKeyDown(android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_LEFT)) } }
        until("a key moves it") { views().none { it.contentDescription == "Stopped passing, 40" } }

        panel("How many students passed both tests?"); tap("I can’t get this record"); panel("Easier to find out"); snap("f7-ask")
        on { work({ store.schoolMatched() }) { evidence!!.load() } }; until("the record is noticed") { texts().any { "Check Sample D 2026" in it } }
        tap("Check Sample D 2026"); sees("Check the record"); panel("Folio cannot check that for you"); tap("About the same 100 students, counted the same way"); panel("This leaves one history"); snap("f8-record"); tap("Use this record")
        sees("One history is left"); sees("Kept with Sample D 2026"); tap("Undo"); sees("41 histories fit the same two totals"); panel("Check Sample D 2026"); tap("Check Sample D 2026"); tap("About the same 100 students, counted the same way"); tap("Use this record"); sees("One history is left"); row("Started passing", "30"); row("Stopped passing", "20"); row("Failed both", "20"); top(); snap("f9-settled")

        panel("What wording survives?"); tap("Use it in “Letter to parents”"); until("the letter changed") { store.get("school-draft")!!.text != letter }
        assertEquals(letter.replace("Exactly ten students started passing", "Thirty students started passing and twenty stopped passing"), on { store.get("school-draft")!!.text }); sees("Changed in “Letter to parents”"); snap("f10-changed")
        tap("Undo"); until("it is back") { store.get("school-draft")!!.text == letter }
        tap("Leave out Sample D 2026"); sees("41 histories fit the same two totals"); tap("Done"); sees("What the counts show")
        tap("Stop using it"); sees("no longer settles this"); panel("Between 10 and 50 students could have started passing"); tap("Undo"); panel("From another record")
        assertEquals(ink, on { doc.strokes.map { Triple(it.id, it.samples, it.color) } }); assertEquals(paper, on { store.get("school-totals")!!.pageText })
    }

    @Test fun countsNobodyPreparedConflictsAndAnswersOfMyOwn() = walk {
        sample("w-notes") {
            fun paper(id: String, title: String, vararg lines: String) = Doc(id = id, title = title, project = "Town", kind = Kind.PDF, pages = 1, pageText = listOf(lines.joinToString("\n")), source = Source(author = title, date = "2025"),
                pdfHash = store.putBlob(page(lines.toList()).byteInputStream()))
            store.save(paper("w-paper", "Survey", "We interviewed the same 4,812 residents twice. In 2019, 2,900 were employed.", "In 2024, 2,650 were employed. Nobody was lost."))
            store.save(paper("w-wrong", "Register", "3,100 of the same 4,812 residents were employed in both years."))
            store.save(Doc(id = "w-notes", title = "Jobs", project = "Town", strokes = Hand.write("250 residents lost their jobs", 80f, 200f, 1.5f, "w-claim"))).doc
        }
        lasso(boxOf("w-claim")); link(); sees("The same people, counted twice"); say(0, "250 residents lost their jobs")
        press("2,900  ·  2,650  of 4,812"); sees("Check the counts"); for (c in listOf("The same people both times", "It meant the same both times", "Everyone was counted both times")) tap(c)
        snap("g1-counts"); link(); sees("What the counts show"); snap("g2-shown"); tap("What else fits?"); sees("histories fit the same two totals"); top(); snap("g3-large")
        val before = on { evidence!!.view.counted.single().paired }; assertEquals(listOf(4812L, 2900L, 2650L), listOf(before.total, before.before, before.after))
        say(0, "1000"); row("No longer employed", "1,000"); say(0, "99999"); row("No longer employed", "1,000")
        // A record that cannot be true with these totals is refused, and says why.
        tap("Check Register 2025"); sees("Check the record"); tap("About the same 4,812 residents, counted the same way"); until("it is refused") { views().filterIsInstance<TextView>().last { it.text.toString() == "Use this record" }.isEnabled.not() }; snap("g4-conflict"); tap("Back")

        tap("Work it out yourself"); sees("Draw up a table that fits"); snap("g5-practice")
        for ((i, v) in listOf("2400", "250", "500", "1662").withIndex()) say(i, v); tap("Check my table"); sees("fits"); say(3, "1661"); tap("Check my table"); snap("g6-checked")
        tap("Give me a hint"); tap("Give me a hint"); tap("Show one answer"); panel("One of many")
        tap("Another one, with new numbers"); sees("Draw up a table that fits"); tap("Back"); sees("What else fits")
        assertEquals("trying things kept nothing", before, on { evidence!!.view.counted.single().paired })
    }

    @Test fun aReasonNobodyRecordedAndACheckOfMyOwn() = walk {
        sample("report-draft") { store.report() }; on { openEvidence("report-e") }
        sees("What the passage says"); panel("deliberately"); panel("The linked passage gives this reason, but not for"); snap("h1-reason")
        tap("What else could explain it?"); sees("Two ways it could have happened"); for ((i, v) in listOf("The board wanted to hide the result", "The review was not finished", "What do the minutes of 4 March give as the reason?", "Nothing about a review", "That the review was still open").withIndex()) say(i, v)
        panel("The answer would tell them apart"); snap("h2-accounts"); tap("Keep as an open question")
        until("it is kept") { store.list().any { "imagined" in it.tags } }; assertTrue(on { store.list().single { "imagined" in it.tags }.text }.contains("**Imagined, not reported**"))
        sees("What the passage says")
    }

    /** One percentage sentence, every way its two sources allow, and the wording that stays true in all of them. */
    @Test fun aSentenceAboutSharesIsReadInEveryWayItsSourcesAllow() = walk {
        sample("study-draft-x") {
            val docs = store.study().let { store.list() }; val later = docs.first { it.id != "study-notes" && it.excerpts.none { e -> e.finding() != null } && it.pageText.any { "51%" in it } }
            val hit = later.pageText.withIndex().firstNotNullOf { (i, t) -> proposals(t).firstOrNull { it.finding.first.value.toPlainString().startsWith("51") || it.finding.second.value.toPlainString().startsWith("51") }?.let { i to it } }
            store.save(later.copy(excerpts = later.excerpts + Excerpt("x-late", later.id, later.pdfHash!!, hit.first, "${hit.first + 1}", listOf(folio.Rect(.1f, .1f, .5f, .2f)), hit.second.quote).with(hit.second.finding, "")), later)
            val first = docs.first { d -> d.excerpts.any { it.id == "study-cited" } }; val early = first.pageText.withIndex().firstNotNullOf { (i, t) -> proposals(t).firstOrNull()?.let { i to it } }
            store.save(first.copy(excerpts = first.excerpts.map { if (it.id == "study-cited") it.with(early.second.finding, "") else it }), first)
            store.save(Doc(id = "study-draft-x", title = "One sentence", project = first.project, kind = Kind.DRAFT, text = "Practice helps by 14% [A](folio://excerpt/study-cited) [B](folio://excerpt/x-late).")).doc
        }
        on { openEvidence("study-cited") }; sees("In your draft"); tap("Test this idea"); tap("What else fits?")
        panel("Which time does it mean?"); panel("This decides it"); panel("How many readings agree does not say which one is right"); snap("i1-readings")
        panel("What wording survives?"); val was = on { doc.text }; tap("Use it in “One sentence”"); until("the sentence changed") { doc.text != was }; assertTrue(on { doc.text }, "between 1 and 14 percentage points" in on { doc.text }); snap("i2-survives")
        tap("Undo"); until("it is back") { doc.text == was }
    }

    /** A correction made on purpose becomes a check only when asked, in this project only, and can be paused and removed. */
    @Test fun aCorrectionBecomesACheckOnlyWhenAsked() = walk {
        sample("t-draft") {
            store.study(); val first = store.list().first { d -> d.excerpts.any { it.id == "study-cited" } }; val early = first.pageText.withIndex().firstNotNullOf { (i, t) -> proposals(t).firstOrNull()?.let { i to it } }
            store.save(first.copy(excerpts = first.excerpts.map { if (it.id == "study-cited") it.with(early.second.finding, "") else it }), first)
            store.list().first { it.title == "What lasts" }.let { store.save(it.copy(deleted = true), it) }
            store.save(Doc(id = "t-draft", title = "Report", project = first.project, kind = Kind.DRAFT, text = "Practice rose to 72% against 58%, a 14% gain [A](folio://excerpt/study-cited). Elsewhere recall went from 40% to 47%, a 7% gain.")).doc
        }
        fun checks() = on { store.list().filter { !it.deleted && Recipe.of(it) != null } }
        on { openEvidence("study-cited") }; sees("In your draft"); assertFalse(on { texts().any { "Use this check again" in it } })
        tap("Change to “14-percentage-point”"); sees("Changed in “Report”"); assertTrue("nothing is learned by itself", checks().isEmpty()); tap("Use this check again")
        sees("A check in your words"); panel("“7%” in “Report”"); snap("j1-teach"); tap("Use this check"); sees("Check saved"); panel("Your own checks"); panel("7%"); snap("j2-caught")
        assertEquals(1, checks().size); assertFalse("a copy leaves my sentence out", "Practice rose" in Recipe.of(checks().single())!!.portable())
        tap("Edit check"); panel("Kept only in this check’s note"); tap("Pause it"); sees("Check paused"); until("it is quiet") { texts().none { "Your own checks" in it } }; tap("Undo"); panel("Your own checks")
        on { openEvidence("study-cited") }; assertEquals(1, checks().size)
    }

    /** Four numbers written with the pen, read beside the ink; one that cannot be read is left to the person. */
    @Test fun theExerciseTakesThePen() = walk {
        sample("school-notes") { store.school().also { val d = store.get("school-totals")!!; store.save(d.copy(excerpts = d.excerpts.map { e -> e.withLine(pairedCounts(e.quote).single().paired.copy(held = Condition.entries.toSet()).line()) }), d) } }
        on { openEvidence("school-cited") }; tap("What else fits?"); tap("Work it out yourself"); sees("Draw up a table that fits")
        fun box(i: Int) = on { under(evidence!!.content).filter { it.contentDescription?.contains("with the pen") == true }[i] }
        fun field(i: Int) = on { under(evidence!!.content).filterIsInstance<EditText>()[i].text.toString() }
        fun write(i: Int, n: String) {
            val v = box(i); val at = on { IntArray(2).also { v.getLocationOnScreen(it) } to v.height }; val ink = Hand.write(n, 0f, 0f, 1f, "n$i-$n"); val b = ink.extent(); val k = at.second * .6f / b.height()
            contact(ink.map { s -> s.samples.map { (at.first[0] + at.second * .25f + (it.x - b.left) * k) to (at.first[1] + at.second * .2f + (it.y - b.top) * k) } })
        }
        on { box(0).requestRectangleOnScreen(android.graphics.Rect(0, 0, 10, 600), true) }
        until("the exercise is at rest") { !Motion.moving }; for ((i, n) in listOf("27", "33", "23", "17").withIndex()) { write(i, n); until("$n in row $i, not ${field(i)}") { under(evidence!!.content).filterIsInstance<EditText>()[i].text.toString() == n } }
        snap("k1-pen"); tap("Check my table"); panel("fits"); say(3, "18"); tap("Check my table"); panel("There are 100 students"); snap("k2-corrected")
    }

    /** A private paper and a private check are gone from the panel the moment a note that is not private is opened. */
    @Test fun aPrivatePanelDoesNotFollowIntoASharedNote() = walk {
        sample("p-draft") {
            store.school(); val t = store.get("school-totals")!!
            store.save(t.copy(localOnly = true, excerpts = t.excerpts.map { e -> e.withLine(pairedCounts(e.quote).single().paired.copy(held = Condition.entries.toSet()).line()) }), t)
            store.save(Recipe.from("suppressed", "withheld", t.project, "The head suppressed the figures.")!!.note(local = true))
            store.save(Doc(id = "p-draft", title = "Private", project = t.project, kind = Kind.DRAFT, localOnly = true, text = "Exactly ten students started passing [C](folio://excerpt/school-cited). The head suppressed the figures.")).doc
        }
        on { openEvidence("school-cited") }; panel("What the counts show"); panel("Your own checks")
        // The same note, no longer private: what was private beside it goes at once.
        on { edit(doc.copy(localOnly = false)) }; until("nothing private is left") { evidence!!.docs.let { d -> d.isNotEmpty() && d.none { it.localOnly } } && under(evidence!!.content).filterIsInstance<TextView>().none { v -> listOf("same 100 students", "50 of 100", "Your own checks").any { it in v.text } } }
        on { edit(doc.copy(localOnly = true)) }; on { openEvidence("school-cited") }; panel("What the counts show")
        // Back on the shared letter, which cites the same passage.
        var there = false; on { work({ store.save(Doc(id = "p-open", title = "Shared", project = "School record", kind = Kind.DRAFT, text = "The head suppressed nothing. [C](folio://excerpt/school-cited)")).doc }) { open(it); there = true } }
        until("the shared note") { there && doc.id == "p-open" }; ins.waitForIdleSync()
        until("nothing private is left") { evidence?.let { e -> under(e.content).filterIsInstance<TextView>().none { v -> listOf("same 100 students", "50 of 100", "Your own checks", "suppressed").any { it in v.text } } && e.docs.none { it.localOnly } && e.docs.isNotEmpty() } ?: true }
    }
}
