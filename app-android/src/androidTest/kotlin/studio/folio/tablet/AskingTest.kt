package studio.folio.tablet

import android.net.TrafficStats
import android.view.KeyEvent
import android.widget.EditText
import android.widget.TextView
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** A question written by hand is asked beside its page, and one finding is written under it, with its source, in one step. */
internal class AskingTest : WindowWalk() {
    private val words = "does retrieval practice help recall"
    private fun question(y: Float = 220f, says: String = "$words?") = Hand.write("$words?", 70f, y, 1.5f, "ask", transcript = says, group = "ask")
    private fun Walk.begin(d: Doc, also: (Store) -> Unit = {}) { var ready = false; on { work({ also(store); store.save(d).doc }) { open(it); ready = true } }; until("the note") { ready && doc.title == d.title && sheet.isLaidOut } }
    private fun Walk.press(start: String) { until("a control “$start…”") { views().any { it.contentDescription?.startsWith(start) == true && it.isEnabled } }; on { views().first { it.contentDescription?.startsWith(start) == true && it.hasOnClickListeners() }.performClick() }; ins.waitForIdleSync()
        // A passage is read again before it opens. Until then "Back" is the one of the page.
        if (start.startsWith("Use this passage")) for (i in 1..30) { if (on { evidence?.step is EvidencePanel.Step.Answer }) break; android.os.SystemClock.sleep(50) } }
    private fun Walk.type(about: String, t: String) { until(about) { views().any { it is EditText && it.tag == about } }; on { (views().first { it is EditText && it.tag == about } as EditText).setText(t) }; ins.waitForIdleSync() }
    private fun Walk.circle() { on { selection(doc.strokes.filter { it.group == "ask" }) }; press("More selection actions"); tap("Explore in my papers and notes") }
    private fun Walk.heads() = on { store.list().associate { it.id to store.headId(it.id) } }
    private fun Walk.marks() = on { store.list().sumOf { it.excerpts.size } }
    private fun Walk.settled() = until("saved") { status != null && store.get(doc.id)?.strokes?.size == doc.strokes.size }
    private val look = "Look in my papers and notes"
    /** The button waits until the writing has been read, and so does a person. */
    private fun Walk.look() { until("a question to look for") { views().any { (it as? TextView)?.text?.toString() == look && it.isEnabled } }; tap(look) }

    @Test fun aCircledQuestionGetsAnAnswerUnderItInFiveMoreSteps() = walk {
        begin(Doc(title = "Asking", project = "Memory study", strokes = question())) { s -> s.study(); for (d in s.list()) if (d.excerpts.isNotEmpty()) s.save(d.copy(excerpts = emptyList()), d) }; val uid = android.os.Process.myUid(); val sent = TrafficStats.getUidTxBytes(uid); val ink = on { doc.strokes }; val page = on { doc }; val view = on { sheet.visibleBox() }; val before = heads(); val marks = marks()
        circle(); until("what was read") { views().any { it is EditText && it.text.toString() == "$words?" } }; look(); sees("papers and notes"); press("Use this passage from Sample A"); sees("With nothing of your own"); snap("q2-own")
        assertSame("nothing is written before the last step", page, on { doc }); assertEquals(before, heads())
        type("What it tells you, in your own words", "Testing myself helps after a day. A week later it is less clear, and I should look at that again before I rely on it."); tap("Write on the page"); until("the finding") { doc.strokes.size > ink.size }; settled(); snap("q3-written")
        val done = on { doc }; assertEquals("every pen stroke as it was", ink, done.strokes.take(ink.size)); val set = done.strokes.drop(ink.size); assertEquals(1, set.map { it.group }.distinct().size); assertTrue(set.last().transcript.startsWith("Sample A")); assertTrue(set.size >= 3)
        val link = set.map { it.link }.distinct().single()!!; assertTrue(link, link.startsWith("folio://excerpt/")); val id = link.substringAfterLast('/')
        fun marked() = on { store.list() }.any { d -> d.excerpts.any { it.id == id && it.rects.isNotEmpty() } }
        assertTrue(marked()); assertFalse("it covers nothing", android.graphics.RectF.intersects(ink.extent(), set.extent()))
        // One Undo takes back the finding and its highlight, from the page as from the panel, and Redo brings both.
        tap("Undo"); until("undone") { doc.strokes == ink }; until("no highlight") { !marked() }; assertEquals(marks, marks()); on { undo(true) }; until("again") { doc.strokes == done.strokes && marked() }
        on { undo() }; until("undone on the page") { doc.strokes == ink && !marked() }; ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); until("only the page") { evidence == null }; android.os.SystemClock.sleep(300); val now = on { sheet.visibleBox() }; assertEquals(view.top, now.top, 1.5f); assertEquals(view.width(), now.width(), 2f)
        assertEquals("nothing left the tablet", sent, TrafficStats.getUidTxBytes(uid))
    }

    @Test fun anAnswerNeverStandsUnderAnotherQuestion() = walk {
        begin(Doc(title = "Asking", project = "Memory study", strokes = question())) { it.study() }; circle(); until("what was read") { views().any { it is EditText && it.text.isNotBlank() } }; look(); press("Use this passage from"); tap("Back"); sees("papers and notes")
        type("Your question", "what do penguins eat"); until("the old passages are gone") { views().none { it.contentDescription?.startsWith("Use this passage") == true } }
        on { views().filterIsInstance<TextView>().first { it.text.toString() == look }.performClick(); (views().first { it is EditText } as EditText).setText("zebra stripes") }; android.os.SystemClock.sleep(900); assertTrue("an answer that came late is dropped", on { views().none { it.contentDescription?.startsWith("Use this passage") == true } && texts().none { "papers and notes" in it && it != look } })
        look(); sees("Nothing here speaks about this"); snap("q4-nothing")
        // The question itself is what it was: a word rubbed out means there is nothing to write under.
        type("Your question", words); look(); press("Use this passage from"); on { edit(doc.copy(strokes = doc.strokes.dropLast(1))) }; val n = on { doc.strokes.size }; val marks = marks(); tap("Write on the page"); android.os.SystemClock.sleep(900); assertEquals(n, on { doc.strokes.size }); assertEquals("no highlight is left behind", marks, marks())
    }

    @Test fun whatIsPrivateIsNeitherShownNorWrittenBesideWhatIsNot() = walk {
        val secret = Doc(id = "secret", title = "Secret", kind = Kind.DRAFT, project = "Memory study", localOnly = true, text = "Retrieval practice did not help recall in my own diary.")
        val open = Doc(id = "open", title = "Plain notes", kind = Kind.DRAFT, project = "Memory study", text = "Retrieval practice may help recall when it is spaced.")
        begin(Doc(id = "here", title = "Asking", project = "Memory study", strokes = question())) { it.save(secret); it.save(open) }; circle(); look(); press("Use this passage from Plain notes"); assertTrue(on { texts().none { "diary" in it } })
        // It becomes private while it is on the screen.
        var done = false; on { work({ store.save(open.copy(localOnly = true), store.get("open")!!) }) { done = true } }; until("now private") { done }; val ink = on { doc.strokes }; tap("Write on the page"); android.os.SystemClock.sleep(900); assertEquals(ink, on { doc.strokes })
        on { leaveSurface() }; on { edit(doc.copy(localOnly = true)) }; circle(); look(); sees("diary")
    }

    @Test fun aFullPageAndAPlainQuestionInCapitalsAreHandledHonestly() = walk {
        // Two pages, so this one does not grow, and the question stands at its foot.
        begin(Doc(title = "Full", project = "Memory study", pages = 2, strokes = question(PAGE_HEIGHT - 60f))) { it.study() }; val ink = on { doc.strokes }; val marks = marks(); circle(); look(); press("Use this passage from"); tap("Write on the page"); android.os.SystemClock.sleep(1200); assertEquals(ink, on { doc.strokes }); assertEquals(marks, marks())
        // A highlight that was there before the question stays when the finding goes.
        begin(Doc(title = "Marked", project = "Memory study", strokes = question())); val kept = on { store.list().flatMap { d -> d.excerpts.map { it.id } } }.toSet(); circle(); look(); press("Use this passage from Sample A"); tap("Write on the page"); until("written") { doc.strokes.size > ink.size }
        assertTrue(on { doc.strokes.last().link!! }.substringAfterLast('/') in kept); on { undo() }; until("undone") { doc.strokes.size == ink.size }; android.os.SystemClock.sleep(700); assertEquals(kept, on { store.list().flatMap { d -> d.excerpts.map { it.id } } }.toSet())
        // No transcript and no reader for joined writing: the person writes the question.
        begin(Doc(title = "Unread", project = "Memory study", strokes = question(says = ""))); circle(); type("Your question", words); look(); press("Use this passage from"); type("What it tells you, in your own words", "It helps 😀"); tap("Write on the page"); android.os.SystemClock.sleep(500); assertEquals("not set with a hole in it", ink.size, on { doc.strokes.size })
        type("What it tells you, in your own words", "జ్ఞాపకం: it helps"); tap("Write on the page"); until("written") { doc.strokes.size > ink.size }; assertTrue(on { doc.strokes[ink.size].transcript }.startsWith("జ్ఞాపకం"))
        assertEquals(ink.map { it.samples.size }, on { doc.strokes }.take(ink.size).map { it.samples.size })
    }

    private fun bare(s: Store) { s.study(); for (d in s.list()) if (d.excerpts.isNotEmpty()) s.save(d.copy(excerpts = emptyList()), d) }
    private fun Walk.write() { circle(); look(); press("Use this passage from Sample A"); val n = on { doc.strokes.size }; tap("Write on the page"); until("written") { doc.strokes.size > n }; settled() }
    private fun Walk.change(id: String, f: (Doc) -> Doc) { var done = false; on { work({ val d = store.get(id)!!; store.save(f(d), d) }) { done = true } }; until("changed") { done } }

    @Test fun onAPaperNothingIsSetOverThePrint() = walk {
        begin(Doc(title = "x")) { it.study() }; val paper = on { store.list().first { it.kind == Kind.PDF } }; val page = paper.pageText.indexOfFirst { it.length > 120 }.coerceAtLeast(0)
        // Asked in the middle of the printed text, where the old way would have written straight across it.
        change(paper.id) { it.copy(strokes = question(260f).map { s -> s.copy(page = page) }) }; var ready = false; on { work({ store.get(paper.id)!! }) { open(it, page); ready = true } }; until("the paper") { ready && doc.id == paper.id && pageReady }
        circle(); look(); press("Use this passage from"); val n = on { doc.strokes.size }; tap("Write on the page"); android.os.SystemClock.sleep(1500); val set = on { doc.strokes.drop(n) }; snap("q5-paper")
        var print: Print? = null; on { withPrint(page) { print = it } }; until("the print") { print != null }; assertFalse("there is print to avoid", print!!.clear(android.graphics.RectF(0f, 0f, PAGE_WIDTH, print!!.height)))
        assertTrue("a page with room under its text takes the finding", set.isNotEmpty()); assertTrue("not in the colour of print", set.all { it.color == folio.design.Token.ACTION.of(false) }); for (s in set) assertTrue("${s.transcript} stands on print", print!!.clear(s.bounds()))
    }

    @Test fun aChangeOfScopeStartsTheSearchAgain() = walk {
        begin(Doc(title = "Asking", project = "Memory study", strokes = question())) { it.study(); it.save(Doc(title = "Elsewhere", kind = Kind.DRAFT, project = "Other", text = "Retrieval practice may help recall elsewhere.")) }; circle(); until("read") { views().any { it is EditText && it.text.isNotBlank() } }
        on { views().filterIsInstance<TextView>().first { it.text.toString() == look }.performClick(); views().filterIsInstance<TextView>().first { it.text.toString() == "Everything here" }.performClick() }; sees("Retrieval practice may help recall elsewhere.")
        on { views().filterIsInstance<TextView>().first { it.text.toString() == "Memory study" && it.isClickable && it.parent.parent is android.widget.HorizontalScrollView }.performClick() }; sees("from 4 papers and notes"); assertTrue(on { texts().none { "recall elsewhere" in it } })
    }

    @Test fun aHighlightThatCameToMeanMoreIsKept() = walk {
        begin(Doc(id = "n1", title = "One", project = "Memory study", strokes = question()), ::bare); fun marks() = on { store.list().flatMap { it.excerpts } }
        write(); val id = on { doc.strokes.last().link!! }.substringAfterLast('/'); val paper = marks().single { it.id == id }.sourceId
        change(paper) { d -> d.copy(excerpts = d.excerpts.map { if (it.id == id) it.copy(comment = "Values I confirmed") else it }) }; on { undo() }; until("undone") { doc.strokes.size == question().size }; android.os.SystemClock.sleep(700); assertEquals("Values I confirmed", marks().single { it.id == id }.comment)
        change(paper) { d -> d.copy(excerpts = emptyList()) }
        // A note in the Trash may come back, and its link has to lead somewhere.
        write(); val again = on { doc.strokes.last().link!! }.substringAfterLast('/'); var done = false; on { work({ store.save(Doc(id = "gone", title = "Thrown away", deleted = true, text = "[x](folio://excerpt/$again)")) }) { done = true } }; until("in the Trash") { done }
        on { undo() }; until("undone") { doc.strokes.size == question().size }; android.os.SystemClock.sleep(700); assertEquals(1, marks().count { it.id == again })
    }

    @Test fun theQuestionsPageIsTheOneThatIsWrittenOn() = walk {
        begin(Doc(title = "Pages", project = "Memory study", pages = 3, strokes = question())) { it.study() }; val n = on { doc.strokes.size }; circle(); look(); press("Use this passage from"); on { gotoPage(2) }; until("another page") { page == 2 }; tap("Write on the page"); until("written") { doc.strokes.size > n }
        assertTrue(on { doc.strokes.drop(n) }.all { it.page == 0 }); until("back at the question") { page == 0 }
    }

    @Test fun closingThePanelMeansNothingIsWritten() = walk {
        begin(Doc(title = "Asking", project = "Memory study", strokes = question()), ::bare); val before = on { doc.strokes }; circle(); look(); press("Use this passage from Sample A"); val marks = marks()
        on { views().filterIsInstance<TextView>().first { it.text.toString() == "Write on the page" }.performClick(); evidence!!.close() }; android.os.SystemClock.sleep(1200); assertEquals(before, on { doc.strokes }); assertEquals(marks, marks())
    }

    @Test fun whatIsWrittenIsSeen() = walk {
        begin(Doc(title = "Low", project = "Memory study", strokes = question(900f))) { it.study() }; on { sheet.focus(android.graphics.RectF(0f, 500f, PAGE_WIDTH, 1000f)) }; write(); android.os.SystemClock.sleep(400); snap("q6-low")
        on { val box = doc.strokes.filter { it.group != "ask" }.extent(); val low = sheet.screenPoint(box.left, box.bottom).y; val top = sheet.screenPoint(box.left, box.top).y; assertTrue("$top to $low in ${sheet.height}, covered ${evidence!!.covers}", top >= 0 && low <= sheet.height - evidence!!.covers) }
    }

    @Test fun unusualPagesAndSourcesThatChangedAreHandled() = walk {
        fun paper(h: Int, back: Int, words: Int, at: Float): ByteArray = android.graphics.pdf.PdfDocument().let { d -> val p = d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(200, h, 1).create()); p.canvas.drawColor(back); p.canvas.drawText("Printed words all along this line of the page", 4f, at, android.graphics.Paint().apply { color = words; textSize = 9f }); d.finishPage(p); java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray() }
        fun open(id: String, pdf: ByteArray) { var ready = false; on { work({ val h = store.putBlob(pdf.inputStream()); store.save(Doc(id = id, title = id, kind = Kind.PDF, project = "Memory study", pdfHash = h)).doc }) { open(it); ready = true } }; until("the paper") { ready && doc.id == id && pageReady } }
        fun print(): Print { var p: Print? = null; on { withPrint(0) { p = it } }; until("the print") { p != null }; return p!! }
        open("slide", paper(150, 0xff101418.toInt(), -1, 20f)); print().let { assertTrue(it.dark); assertFalse(it.clear(android.graphics.RectF(0f, 50f, 600f, 90f))); assertTrue(it.clear(android.graphics.RectF(0f, 300f, 600f, 500f))) }
        open("strip", paper(6000, -1, 0xff000000.toInt(), 5900f)); print().let { assertFalse(it.dark); assertTrue(it.clear(android.graphics.RectF(0f, 300f, 600f, 400f))); assertFalse("nothing is known down there", it.clear(android.graphics.RectF(0f, 22_000f, 600f, 22_100f))) }
        // A source that went private takes the whole list with it, and there is a way to look again.
        val open = Doc(id = "open", title = "Plain notes", kind = Kind.DRAFT, project = "Memory study", text = "Retrieval practice may help recall when it is spaced.")
        begin(Doc(title = "Asking", project = "Memory study", strokes = question())) { it.save(open) }; circle(); look(); sees("when it is spaced"); change("open") { it.copy(localOnly = true) }; press("Use this passage from Plain notes"); until("it is gone") { texts().none { "when it is spaced" in it } }; look(); sees("Nothing here speaks about this")
    }
}
