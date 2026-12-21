package studio.folio.tablet

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import folio.Doc
import folio.Hand
import folio.Kind
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The header that stays, the three workspaces under it, and the way from one to the other at any moment. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class ShellTest : WindowWalk() {
    private fun View.screen() = Rect().also { r -> val p = IntArray(2); getLocationOnScreen(p); r.set(p[0], p[1], p[0] + width, p[1] + height) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }
    private fun Walk.note(): Doc {
        lateinit var home: Doc; on { if (comfortable) useComfortable(false); work({ val p = store.save(Doc(title = "Attention is a limited resource", kind = Kind.DRAFT, project = "Memory", text = "Working memory holds about four items.\n\nSee [the note](folio://doc/shell.home).")).doc; store.save(Doc(title = "Sleep and recall", kind = Kind.DRAFT, project = "Memory", text = "Recall improves after sleep. See [attention](folio://doc/${p.id}).")); store.save(Doc(id = "shell.home", text = "",  title = "Understanding attention", project = "Memory", strokes = Hand.write("what does attention choose", 60f, 150f, 3f, "a") + Hand.write("and what does it leave out", 60f, 230f, 3f, "b").map { it.copy(link = "folio://doc/${p.id}") })).doc }) { open(it) } }
        until("the note") { doc.id == "shell.home" && !textMode && shelf != null && pageReady }; on { minimize(false); setDock("bottom"); chooseMode(Mode.WRITE); home = doc }; rest(); return home
    }
    private var pressed: Pair<Long, Pair<Float, Float>>? = null
    /** Whatever went wrong, the finger is lifted. A finger left on the glass would make every later test be refused. */
    @org.junit.After fun lift() { pressed?.let { (t, p) -> val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, p.first, p.second, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle() }; pressed = null }
    private fun send(a: Int, x: Float, y: Float, t: Long) { pressed = if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) null else t to (x to y); val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue("refused", ins.uiAutomation.injectInputEvent(e, true)); e.recycle() }
    private fun tap(r: Rect) { val t = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN, r.exactCenterX(), r.exactCenterY(), t); send(MotionEvent.ACTION_UP, r.exactCenterX(), r.exactCenterY(), t) }
    private fun Walk.way(n: Int) = on { all(header!!.ways).first { it.tag == "way.${Room.entries[n].title}" }.screen() }

    @Test fun theHeaderStandsAtItsMeasures() = walk {
        note(); val d = on { resources.displayMetrics.density }; val w = on { header!!.width / d }; val o = on { header!!.screen() }; fun mid(v: View) = v.screen().let { (it.exactCenterX() - o.left) / d to (it.exactCenterY() - o.top) / d }
        val phone = w < 550; val y = if (phone) 35f else 46f
        on { val h = header!!; for ((v, x) in listOf(h.library to 34f, h.ask to w - if (phone) 87 else 89, h.more to w - 34f)) { val (cx, cy) = mid(v); assertEquals(x, cx, .7f); assertEquals(y, cy, .7f); assertEquals(48f, v.width / d, .7f); assertEquals(v.width, v.height) }
            val (nx, ny) = mid(h.ways); assertEquals(w / 2, nx, .7f); assertEquals(if (phone) 94f else 46f, ny, .7f); assertEquals(minOf(327f, w - 24), h.ways.width / d, .7f); assertEquals(54f, h.ways.height / d, .7f); assertEquals((minOf(327f, w - 24) - 10) / 3, h.ways.lensWide / d, .4f) }
        val keys = on { val h = header!!; listOf(h.library, h.ask, h.more, h.steps.undo, h.steps.redo) + all(h.ways).filter { it.isClickable } + all(shelf!!).filter { it.hasOnClickListeners() } }.filter { v -> on { v.isShown } }; val at = keys.map { on { it.screen() } }
        for (i in at.indices) { assertTrue("${on { keys[i].contentDescription }} is ${at[i].width() / d} by ${at[i].height() / d}", minOf(at[i].width(), at[i].height()) / d >= 47.5f); for (j in i + 1 until at.size) assertFalse("${on { keys[i].contentDescription }} and ${on { keys[j].contentDescription }} share room", Rect.intersects(Rect(at[i]).apply { inset(1, 1) }, at[j])) }
        snap("shell-write"); on { settings.night = true; render() }; rest(); SystemClock.sleep(200); snap("shell-write-night"); on { settings.night = false; render() }; rest()
    }
    @Test fun eachWorkspaceComesFromItsSideAndTheOldOneTakesNoTouch() = walk {
        note(); val before = on { listOf(sheet, sheet.visibleBox(), settings.preset) }; val strokes = on { doc.strokes }; val seen = ArrayList<Triple<Float, Float, Float>>()
        val look = on { android.view.ViewTreeObserver.OnPreDrawListener { rooms.stage(Room.RESEARCH)?.let { r -> seen += Triple(panel.alpha, r.alpha, panel.translationX) }; true }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) } }
        tap(way(1)); on { assertFalse("The page takes nothing from the first moment", (panel as Stage).open) }; rest(); on { window.decorView.viewTreeObserver.removeOnPreDrawListener(look); assertEquals(Room.RESEARCH, rooms.at); assertEquals(View.INVISIBLE, panel.visibility); assertEquals(1f, rooms.stage(Room.RESEARCH)!!.alpha); assertEquals(1.0, header!!.ways.lensAt, .001) }
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) { val way = seen.filter { it.second in .02f..(.98f) }; assertTrue("It travelled: ${seen.size}", way.size >= 4); for ((a, b, x) in way) { assertEquals("What leaves and what comes share one measure", 1f, a + b, .03f); assertEquals(-75 * on { resources.displayMetrics.density } * (1 - a), x, 2f) } }
        snap("shell-research"); tap(way(2)); rest(); until("the map") { all(rooms.stage(Room.EXPLORE)!!).any { it.tag == "shell.home" } }; SystemClock.sleep(150); snap("shell-explore"); tap(way(0)); rest(); on { assertEquals(Room.WRITE, rooms.at); assertEquals(before, listOf(sheet, sheet.visibleBox(), settings.preset)); assertEquals(strokes, doc.strokes); assertEquals(0f, abs(panel.translationX)); assertEquals(1f, panel.alpha) }
    }
    /** Turned round on the way it goes back from where it is; a third wish in the middle jumps nowhere. */
    @Test fun aChangeOfMindGoesOnFromWhatIsSeen() = walk {
        assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled()); note(); on { rooms.go(Room.RESEARCH); rooms.go(Room.EXPLORE); rooms.go(Room.WRITE) }; rest(); var last: List<Float>? = null; var worst = 0f
        val look = on { android.view.ViewTreeObserver.OnPreDrawListener { val now = Room.entries.flatMap { r -> listOf(rooms.seen(r), (rooms.stage(r)?.translationX ?: 0f) / (75 * resources.displayMetrics.density)) }; last?.let { l -> worst = maxOf(worst, l.zip(now).maxOf { (a, b) -> abs(a - b) }) }; last = now; true }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) } }
        for (part in listOf(.25f, .5f, .75f)) { on { rooms.go(Room.RESEARCH) }; until("part of the way") { rooms.seen(Room.RESEARCH) >= part }; on { rooms.go(Room.WRITE) }; rest(); on { assertEquals(Room.WRITE, rooms.at); assertEquals(1f, panel.alpha) } }
        on { rooms.go(Room.RESEARCH) }; until("half of the way") { rooms.seen(Room.RESEARCH) >= .4f }; on { rooms.go(Room.EXPLORE) }; rest(); on { window.decorView.viewTreeObserver.removeOnPreDrawListener(look); assertEquals(Room.EXPLORE, rooms.at); for (r in Room.entries) assertEquals(if (r == Room.EXPLORE) 1f else 0f, rooms.seen(r)); rooms.go(Room.WRITE) }; rest()
        assertTrue("The largest step between two frames was $worst", worst < .5f)
    }
    @Test fun theLensIsSlidAndLettingGoDecides() = walk {
        note(); val a = way(0); val b = way(2); val t = SystemClock.uptimeMillis(); val y = a.exactCenterY(); send(MotionEvent.ACTION_DOWN, a.exactCenterX(), y, t)
        for (i in 1..14) { send(MotionEvent.ACTION_MOVE, a.exactCenterX() + (b.exactCenterX() - a.exactCenterX()) * i / 14f, y, t); SystemClock.sleep(9); /* Android itself looks a few milliseconds ahead between two events. */ if (i > 3) assertEquals(2.0 * i / 14, on { header!!.ways.lensAt }, .17) }
        assertEquals("Nothing is opened while it is slid", Room.WRITE, on { rooms.at }); send(MotionEvent.ACTION_UP, b.exactCenterX(), y, t); rest(); assertEquals(Room.EXPLORE, on { rooms.at }); val c = way(1); val u = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN, b.exactCenterX(), y, u); for (i in 1..10) { send(MotionEvent.ACTION_MOVE, b.exactCenterX() + (c.exactCenterX() - b.exactCenterX()) * i / 10f, y, u); SystemClock.sleep(9) }; send(MotionEvent.ACTION_CANCEL, c.exactCenterX(), y, u); rest(); assertEquals("Taken away, it goes home", Room.EXPLORE, on { rooms.at }); assertEquals(2.0, on { header!!.ways.lensAt }, .001); on { rooms.go(Room.WRITE) }; rest()
    }
    /** The pen is on the page: nothing under it moves. */
    @Test fun aStrokeIsNeverMovedAway() = walk {
        note(); val p = on { sheet.screen() }; val x = p.left + p.width() * .4f; val y = p.top + p.height() * .55f; val t = SystemClock.uptimeMillis(); fun pen(a: Int, dx: Float) { val q = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }); val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x + dx; this.y = y; pressure = .6f; size = 1f }); val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, 1, q, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0); assertTrue(ins.uiAutomation.injectInputEvent(e, true)); e.recycle() }
        val n = on { doc.strokes.size }; pen(MotionEvent.ACTION_DOWN, 0f); pen(MotionEvent.ACTION_MOVE, 20f); try { assertFalse(on { rooms.go(Room.RESEARCH) }); assertEquals(Room.WRITE, on { rooms.at }) } finally { pen(MotionEvent.ACTION_MOVE, 40f); pen(MotionEvent.ACTION_UP, 40f) }; until("the stroke") { doc.strokes.size == n + 1 }; assertTrue(on { rooms.go(Room.RESEARCH) }); rest(); on { rooms.go(Room.WRITE) }; rest()
    }
    @Test fun theLibraryIsAtHandAndAPenBesideItWrites() = walk {
        note(); tap(on { header!!.library.screen() }); until("the library") { drawer?.open == true && all(drawer!!).any { it.contentDescription?.startsWith("Understanding attention") == true } }; rest(); snap("shell-library"); val d = on { resources.displayMetrics.density }; on { val r = drawer!!.screen(); val o = header!!.screen(); assertEquals(322f, r.width() / d, 1f); assertEquals(12f, (r.left - o.left) / d, 1f); assertTrue(r.height() / d <= 445.7f) }
        on { drawer!!.search.setText("sleep") }; until("what is found") { all(drawer!!).any { it.contentDescription?.startsWith("Sleep and recall") == true } && all(drawer!!).none { it.contentDescription?.startsWith("Understanding attention") == true } }
        val n = on { doc.strokes.size }; val p = on { sheet.screen() }; contact(listOf((0..12).map { p.left + p.width() * .7f + it * 4 to p.top + p.height() * .5f + it * 2 })); until("the stroke that closed it") { doc.strokes.size == n + 1 }; assertNull(on { drawer }); rest(); on { assertEquals(0, (0 until panelStage.childCount).count { panelStage.getChildAt(it) is Drawer }) }
    }
    /** What has been asked and kept is still there after writing, and after the screen was built anew. */
    @Test fun researchKeepsItsPlace() = walk {
        note(); on { research("working memory items") }; until("the passages") { rooms.at == Room.RESEARCH && rooms.inquiry.answer?.found?.isNotEmpty() == true }; rest(); on { all(rooms.stage(Room.RESEARCH)!!).first { it.contentDescription?.startsWith("Keep passage 1") == true }.performClick(); rooms.go(Room.WRITE) }; rest(); on { rooms.go(Room.RESEARCH) }; rest(); on { assertEquals(1, rooms.inquiry.kept.size); all(rooms.stage(Room.RESEARCH)!!).filterIsInstance<android.widget.EditText>().first { it.hint == "What you make of it, in your words" }.setText("Four, not seven"); settings.night = true; render() }; rest(); on { assertEquals(Room.RESEARCH, rooms.at); assertTrue(all(rooms.stage(Room.RESEARCH)!!).filterIsInstance<android.widget.EditText>().any { it.text.toString() == "Four, not seven" }) }; snap("shell-research-night")
        on { settings.night = false; render(); all(rooms.stage(Room.RESEARCH)!!).first { (it as? android.widget.TextView)?.text?.toString() == "Make a note" }.performClick() }; until("the note") { all(rooms.stage(Room.RESEARCH)!!).any { (it as? android.widget.TextView)?.text?.toString() == "Written down" } }; on { rooms.go(Room.WRITE) }; rest()
    }
    /** A card goes with the finger, its place is kept, and order comes back and can be taken back. */
    @Test fun theMapIsMovedByHand() = walk {
        note(); on { rooms.go(Room.EXPLORE) }; until("the map") { all(rooms.stage(Room.EXPLORE)!!).any { it.tag == "shell.home" } }; rest(); fun card() = on { all(rooms.stage(Room.EXPLORE)!!).first { it.tag != null && it.contentDescription?.startsWith("Attention is") == true } }
        val from = card().let { v -> on { v.screen() } }; val t = SystemClock.uptimeMillis(); val x = from.exactCenterX(); val y = from.exactCenterY()
        send(MotionEvent.ACTION_DOWN, x, y, t); for (i in 1..12) { send(MotionEvent.ACTION_MOVE, x - i * 9, y + i * 5, t); SystemClock.sleep(8) }; val held = card().let { v -> on { v.screen() } }; assertEquals("It is under the finger", from.left - 108f, held.left.toFloat(), 18f); assertEquals(from.top + 60f, held.top.toFloat(), 14f); send(MotionEvent.ACTION_UP, x - 108, y + 60, t); rest(); val put = card().let { v -> on { v.screen() } }
        on { rooms.go(Room.WRITE) }; rest(); on { render(); rooms.go(Room.EXPLORE) }; until("the map again") { all(rooms.stage(Room.EXPLORE)!!).any { it.tag == "shell.home" } }; rest(); assertEquals(put.left.toFloat(), card().let { v -> on { v.screen() } }.left.toFloat(), 2f); tap(put); rest(); snap("shell-explore-chosen"); on { all(rooms.stage(Room.EXPLORE)!!).first { it.contentDescription == "Arrange" }.performClick() }; rest(); assertNotEquals(put.left, card().let { v -> on { v.screen() } }.left)
        on { all(rooms.stage(Room.EXPLORE)!!).first { it.tag == "way.Time" }.performClick() }; rest(); SystemClock.sleep(300); snap("shell-time"); on { rooms.sight.time = false; rooms.go(Room.WRITE) }; rest()
    }
    @Test fun aDraftHasTheSameHeader() = walk { note(); on { work({ store.list().first { it.title == "Sleep and recall" } }) { open(it) } }; until("the draft") { textMode && doc.title == "Sleep and recall" }; rest(); on { assertTrue(header!!.ways.isShown); assertTrue("The first line is free of the header", editor!!.screen().top + editor!!.paddingTop >= header!!.screen().top + header!!.tall) }; snap("shell-draft") }
}
