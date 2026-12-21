package studio.folio.tablet

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import folio.*
import folio.ink.*
import folio.research.*
import folio.research.Space as Board
import org.junit.Assert.*
import org.junit.Test

/** A board over notes and passages, and practice with their numbers. Nothing here asks a model. */
internal class SpaceBoardTest : WindowWalk() {
    private fun android.app.Activity.all(): List<View> { fun go(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { go(g.getChildAt(it)) } } ?: emptyList())
        return go(window.decorView) }
    private fun android.app.Activity.seen() = all().mapNotNull { (it as? TextView)?.text?.toString() ?: it.contentDescription?.toString() }
    private fun Walk.says(t: String) = until(t) { seen().any { t in it } }
    private val DeskFixtureActivity.board get() = all().filterIsInstance<SpaceBoard>().single()
    private val DeskFixtureActivity.canvas get() = all().filterIsInstance<BoardCanvas>().single()

    @Test fun cardsMoveInOneStepAndTheirSourcesStay() = walk {
        val note = Doc(title = "A question", strokes = Hand.write("why a week", 70f, 220f, 4f, "q").map { it.copy(transcript = "why a week", group = "q") }); val line = "After a week the gap was 51% against 50%."; val hash = on { store.putBlob(page(listOf(line)).toByteArray(Charsets.ISO_8859_1).inputStream()) }; val paper = Doc(title = "Sleep study", kind = Kind.PDF, pdfHash = hash, pageText = listOf(line)).let { d -> d.copy(excerpts = listOf(Excerpt(id = "x1", sourceId = d.id, hash = hash, page = 0, label = "1", rects = listOf(Rect(.1f, .1f, .8f, .2f)), quote = line))) }
        val made = newSpace("What lasts", "Inbox", false).let { d -> d.with(d.space()!!.gather("folio://stroke/${note.strokes[0].id}" to "why a week", listOf("folio://excerpt/x1" to "Sleep study, p. 1"), "It fades within a week.")) }; on { store.save(note); store.save(paper); store.save(made) }; on { open(made) }; until("the board") { onBoard && board.faces.size == 3 }; on { canvas.fit() }; SystemClock.sleep(250); snap("s1-board")
        assertTrue(on { board.faces.values.any { "51%" in it.words } && board.faces.values.any { "why a week" in it.words } }); val c = on { board.space.cards.last() }; on { board.change(board.space.move(c.id, c.x + 120, c.y + 200)) }; assertEquals(c.x + 120, on { doc.space()!![c.id]!!.x }); on { undo() }; until("it is back") { doc.space()!![c.id]!!.x == c.x }; until("the board shows it") { board.space[c.id]!!.x == c.x }
        // A finger moves a card; a touch chooses it; what it stands for is as it was.
        val (p, q) = on { val k = canvas; val s = k.at(c); val o = IntArray(2).also(k::getLocationOnScreen); (o[0] + s.first) to (o[1] + s.second) }; val t = SystemClock.uptimeMillis(); fun send(a: Int, x: Float, y: Float, n: Long) { val e = android.view.MotionEvent.obtain(t, t + n, a, x, y, 0); e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle() }
        send(0, p, q, 0); for (i in 1..10) { send(2, p + i * 12, q + i * 6, i * 16L); SystemClock.sleep(16) }; send(1, p + 120, q + 60, 180); until("moved by hand") { doc.space()!![c.id]!!.x != c.x }; assertEquals(note, on { store.get(note.id) }); assertEquals(paper, on { store.get(paper.id) }); on { board.touched(c.id, null) }; says("Change the words"); snap("s2-chosen")
        on { board.touched(null, board.space.lines[0].let { it.from to it.to }) }; says("Disconnect"); on { showBoard(false) }; says("What lasts"); until("the list") { editor != null }; assertTrue(on { editor!!.text.toString() }.contains("cited for this")); on { showBoard(true) }; until("the board again") { onBoard && board.space.cards.size == 3 }
    }
    @Test fun aLargeBoardIsDrawnInSightOnly() = walk {
        var s = Board("Many", emptyList(), emptyList()); repeat(300) { i -> s = s.copy(cards = s.cards + Board.Card("c${i + 1}", i % 20 * 310, i / 20 * 200, null, "Finding number $i, with a few more words to set in several lines.")); if (i > 0) s = s.copy(lines = s.lines + Board.Line("c$i", "c${i + 1}", "next")) }; val d = newSpace("Many", "Inbox", true).with(s); on { store.save(d) }; on { open(d) }; until("the board") { onBoard && board.faces.size == 300 }
        val times = LongArray(40); on { val k = canvas; val b = android.graphics.Bitmap.createBitmap(k.width, k.height, android.graphics.Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); for (i in times.indices) { val t = System.nanoTime(); k.draw(c); times[i] = System.nanoTime() - t }; k.fit(); k.draw(c); b.recycle() }; times.sort(); android.util.Log.i("FolioEvidence", "board 300 cards, drawn near: p50 ${times[20] / 1000} us, max ${times.last() / 1000} us"); SystemClock.sleep(200); snap("s3-many")
    }
    @Test fun practiceStartsFromTheNumbersAndSaysOnlyWhatWasShown() = walk {
        on { create(Doc(title = "Study", text = "x")) }; until("the note") { doc.title == "Study" }; val tasks = listOf(Exercise(Exercise.Skill.POINTS, listOf(72, 58), "Sleep study")); on { showEvidence { go(EvidencePanel.Step.Study(tasks, listOf("Sleep study, p. 1" to "It was 72% against 58%."), EvidencePanel.Step.Review)) } }; says("How many percentage points"); says("Nothing about your practice is kept"); snap("s4-practice")
        fun answer(t: String) { on { (all().first { it is EditText && it.tag == "practice" } as EditText).setText(t) }; tap("Check") }
        answer("24.1%"); says("Points are the plain difference"); on { all().first { (it as? TextView)?.text?.startsWith("Keep a record in") == true }.performClick() }; says("What you have shown"); answer("14"); says("Right. 72 − 58 = 14 percentage points"); says("Not yet right without help"); snap("s5-right"); assertTrue("Folio had just explained the mistake", on { store.list().record("Inbox")!!.attempts().last().let { it.right && it.help == Help.HINT } }); tap("The same with new numbers"); says("New numbers"); tap("A small hint"); says("plain difference")
        on { all().first { (it as? TextView)?.text?.startsWith("From memory") == true }.performClick() }; says("What does Sleep study"); on { (all().last { it is EditText } as EditText).setText("72 and 60") }; tap("Look"); says("Does not stand there: 60."); tap("Not yet"); tap("Forget it"); says("Nothing about your practice is kept"); assertNull(on { store.list().record("Inbox") })
    }
}
