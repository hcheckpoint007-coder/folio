package studio.folio.tablet

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import folio.Doc
import folio.Hand
import folio.Kind
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The sheet over the edge of the page. It may hide a part of the page for a while. It may never move, scale or rebuild it for that. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class LeafTest : WindowWalk() {
    private data class Place(val box: List<Float>, val zoom: Int, val size: Pair<Int, Int>)
    private fun Walk.place() = on { Place(sheet.visibleBox().let { listOf(it.left, it.top, it.right, it.bottom) }, sheet.zoomPercent, sheet.width to sheet.height) }
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }
    private fun Walk.note(x: Float = 70f, y: Float = 220f, size: Float = 3f): Doc { on { create(Doc(title = "Synthetic", strokes = Hand.write("spacing helps recall", x, y, size, "ask").map { it.copy(transcript = "spacing helps recall", group = "ask") })) }; until("the note") { doc.title == "Synthetic" && !textMode }; rest(); return on { doc } }
    private fun Walk.ask() = on { askSelection(doc.strokes) }
    private fun View.screen() = Rect().also { r -> val p = IntArray(2); getLocationOnScreen(p); r.set(p[0], p[1], p[0] + width, p[1] + height) }

    @Test fun thePageKeepsItsPlaceItsSizeAndItsView() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(); val before = place(); val screen = on { desk to sheet }
        ask(); until("the sheet") { leaf.open }; rest()
        assertEquals("Nothing on the page was in the way, so nothing moves", before, place()); on { assertSame("The screen was built again", screen.first, desk); assertSame(screen.second, sheet); assertTrue(leaf.beside) }
        on { evidence!!.close() }; rest(); assertEquals(before, place()); on { assertSame(screen.second, sheet); assertNull(evidence); assertNull(leaf.parent) }
    }

    @Test fun inkThatWouldBeHiddenComesOutJustFarEnoughAndGoesBack() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(x = 440f, size = 2f); val before = place()
        ask(); until("the sheet") { leaf.open }; rest()
        on { val ink = doc.strokes.extent(); val right = sheet.screenPoint(ink.right, ink.top).x; assertTrue("The ink ends at $right, under the sheet. Before ${before.box}, now ${sheet.visibleBox()}, ink $ink, sheet ${leaf.overRight}, about ${evidence?.about()}", right <= sheet.width - leaf.overRight); assertEquals(before.zoom, sheet.zoomPercent) }
        on { evidence!!.close() }; rest(); assertEquals(before.box.map { Math.round(it) }, place().box.map { Math.round(it) })
        // Whoever moves the page meanwhile keeps it where they put it.
        ask(); rest(); on { val z = sheet.zoomPercent; sheet.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)); assertEquals(z, sheet.zoomPercent) }
    }

    @Test fun nothingStandsUnderTheSheet() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(); ask(); until("the sheet") { leaf.open }; rest()
        on { val free = leaf.screen(); val h = header!!
            // The header stands above the panel, whole and where it was. Nothing in it has to make way any more.
            for (v in listOf(h.library, h.ways, h.ask, h.more)) { val s = v.screen(); assertTrue("${v.contentDescription} ends at ${s.bottom}, the panel begins at ${free.top}", s.bottom <= free.top); assertEquals(1f, v.alpha, 0f); assertEquals(0f, v.translationX, 0f) }
            assertTrue("The tray ends at ${shelf!!.screen().right}", shelf!!.screen().right <= free.left); val d = resources.displayMetrics.density; assertEquals(350f, free.width() / d, 1f); assertEquals(12f, (panelStage.screen().right - free.right) / d, 1f); assertEquals(89f, (free.top - panelStage.screen().top) / d, 1f); assertEquals(15f, (panelStage.screen().bottom - free.bottom) / d, 1f) }
        on { evidence!!.close() }; rest(); on { assertEquals(View.VISIBLE, status!!.visibility) }
    }

    @Test fun changingOnesMindGoesOnFromWhereItIs() = walk {
        assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled()); note(); ask(); until("the sheet") { leaf.open }; rest(); on { evidence!!.close() }; rest()
        val seen = ArrayList<Pair<Float, Boolean>>(); val look = ViewTreeObserver.OnPreDrawListener { true }; assertNotNull(look); var turned = false
        val watch = on { ViewTreeObserver.OnPreDrawListener { seen += leaf.progress to turned; true }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) } }
        // Watching starts in the same main-thread turn as the motion it watches, so a busy device cannot let the motion finish unseen.
        fun turn(what: String, at: (Float) -> Boolean, start: DeskFixtureActivity.() -> Unit = {}, act: DeskFixtureActivity.() -> Unit) { val done = java.util.concurrent.CountDownLatch(1); on { var l: ViewTreeObserver.OnPreDrawListener? = null; l = ViewTreeObserver.OnPreDrawListener { if (done.count > 0 && at(leaf.progress)) { done.countDown(); window.decorView.post { act() } }; true }; window.decorView.viewTreeObserver.addOnPreDrawListener(l); start() }; assertTrue(what, done.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        turn("half open", { it in .3f..1f }, { askSelection(doc.strokes) }) { evidence!!.close() }; turn("half closed", { it in .05f.. .9f }) { askSelection(doc.strokes) }; until("open again") { leaf.open && leaf.settled }; rest()
        on { window.decorView.viewTreeObserver.removeOnPreDrawListener(watch) }
        val steps = seen.map { it.first }.zipWithNext { a, b -> kotlin.math.abs(b - a) }; assertTrue("It jumped by ${steps.maxOrNull()} in one frame: ${seen.map { it.first }}", steps.max() < .5f)
        assertEquals("One sheet, and it is open", 1f, on { leaf.progress }, .001f); on { assertSame(panelStage, leaf.parent) }
    }

    @Test fun thePenWritesWhileTheSheetIsStillLeaving() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(); on { chooseMode(Mode.WRITE) }; ask(); until("the sheet") { leaf.open }; rest(); val count = on { doc.strokes.size }
        on { evidence!!.close() }
        val (x, y) = on { val s = sheet.screen(); s.right - dp(120).toFloat() to s.top + s.height() * .5f }
        contact(listOf((0..12).map { x + it * 3f to y + it * 2f })); until("the stroke") { doc.strokes.size == count + 1 && sheet.unsettled == 0 }; rest()
    }

    @Test fun aFingerTakesItAndThrowsItOut() = walk {
        note(); ask(); until("the sheet") { leaf.open }; rest(); val (x, y, side) = on { val h = leaf.head!!.screen(); Triple(h.left + h.width() * .4f, h.exactCenterY(), leaf.beside) }
        fun finger(points: List<Pair<Float, Float>>, gap: Long) { val start = SystemClock.uptimeMillis(); points.forEachIndexed { i, (a, b) -> (start + i * gap - SystemClock.uptimeMillis()).takeIf { it > 0 }?.let(SystemClock::sleep); val e = MotionEvent.obtain(start, start + i * gap, if (i == 0) MotionEvent.ACTION_DOWN else if (i == points.lastIndex) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE, a, b, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue(ins.uiAutomation.injectInputEvent(e, true)); e.recycle() } }
        val way = on { dp(60) } / 10f
        // Let go slowly near its place, it goes back there.
        finger((0..10).map { i -> if (side) x + i * way to y else x to y + i * way } + (1..4).map { if (side) x + 10 * way to y else x to y + 10 * way }, 24); rest(); assertTrue("It stays", on { leaf.open && leaf.settled && evidence != null })
        // Thrown, it leaves, although it has not come far.
        finger((0..7).map { i -> if (side) x + i * way * 3 to y else x to y + i * way * 3 }, 8); until("it is gone") { evidence == null && leaf.parent == null }
    }

    @Test fun aDraftKeepsItsLines() = walk {
        on { create(Doc(title = "Draft", kind = Kind.DRAFT, text = (1..60).joinToString("\n\n") { "Paragraph $it says that practice which is spread over several days is remembered for longer than practice on one day." })) }; until("the draft") { textMode && editor != null }; rest()
        on { editor!!.scrollTo(0, 900) }; val before = on { val l = editor!!.layout; Triple(l.lineCount, editor!!.width, editor!!.scrollY) }; val screen = on { desk }
        on { showEvidence { inspect("") } }; until("the sheet") { leaf.open }; rest()
        on { assertSame(screen, desk); assertEquals(before, Triple(editor!!.layout.lineCount, editor!!.width, editor!!.scrollY)); if (leaf.beside) assertTrue("The column ends at ${column!!.screen().right}", column!!.screen().right <= leaf.screen().left) }
        on { evidence!!.close() }; rest(); on { assertEquals(before, Triple(editor!!.layout.lineCount, editor!!.width, editor!!.scrollY)); assertEquals(0f, column!!.translationX, 0f) }
    }

    private fun Walk.openBeside() { ask(); until("the sheet") { leaf.open }; rest() }
    private fun same(a: Place, b: Place) = a.box.zip(b.box).all { (x, y) -> kotlin.math.abs(x - y) < 1f } && a.zoom == b.zoom
    private fun pen(action: Int, x: Float, y: Float, start: Long) { val e = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }), arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f; size = .1f }), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0); val ok = ins.uiAutomation.injectInputEvent(e, true); e.recycle(); assertTrue("The pen was refused", ok) }

    /** Another page of the paper, night, a turned tablet: the screen is made again around the open sheet. */
    @Test fun aScreenMadeAgainAroundTheSheetKnowsThatItIsThere() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(x = 440f, size = 2f); val own = place(); openBeside(); on { render() }; until("the new page") { sheet.isLaidOut && sheet.width > 0 }; rest()
        on { val free = leaf.screen().top; for (v in listOf<View>(header!!.library, header!!.ways, header!!.ask, header!!.more)) if (v.visibility == View.VISIBLE) assertTrue("${v.contentDescription} ends at ${v.screen().bottom}, the panel begins at $free", v.screen().bottom <= free)
            val ink = doc.strokes.extent(); val right = sheet.screenPoint(ink.right, ink.top).x; assertTrue("The ink ends at $right", right <= sheet.width - leaf.overRight) }
        on { evidence!!.close() }; rest(); assertTrue("${place()} and not $own", same(own, place()))
    }
    @Test fun thePageNeverMovesUnderThePen() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(x = 440f, size = 2f); on { chooseMode(Mode.WRITE) }; val count = on { doc.strokes.size }; openBeside(); val (x, y) = on { val s = sheet.screen(); s.left + dp(200).toFloat() to s.top + s.height() * .6f }
        // The sheet is closed while a line is drawn.
        val t = SystemClock.uptimeMillis(); pen(MotionEvent.ACTION_DOWN, x, y, t); for (i in 1..4) pen(MotionEvent.ACTION_MOVE, x + i * 12, y + i * 3, t); val during = place(); on { evidence!!.close() }
        for (i in 5..16) { SystemClock.sleep(16); pen(MotionEvent.ACTION_MOVE, x + i * 12, y + i * 3, t); assertTrue("The page moved under the line", same(during, place())) }; pen(MotionEvent.ACTION_UP, x + 17 * 12, y + 17 * 3, t)
        until("the line") { doc.strokes.size == count + 1 && sheet.unsettled == 0 }; rest(); assertTrue("It moved after the line", same(during, place()))
        val line = on { doc.strokes.last().let { s -> s.samples.first() to s.samples.last() } }; val want = on { 17 * 12f / (sheet.screenPoint(100f, 0f).x - sheet.screenPoint(0f, 0f).x) * 100f }; assertEquals("The line is as long as it was drawn", want, line.second.x - line.first.x, 6f)
        // And the first touch while the page is on its way back stops it where it is seen.
        on { undo() }; openBeside(); val shifted = place(); on { evidence!!.close() }; until("on its way back") { !same(shifted, Place(sheet.visibleBox().let { listOf(it.left, it.top, it.right, it.bottom) }, sheet.zoomPercent, sheet.width to sheet.height)) }
        val t2 = SystemClock.uptimeMillis(); pen(MotionEvent.ACTION_DOWN, x, y, t2); val held = place(); for (i in 1..10) { SystemClock.sleep(12); pen(MotionEvent.ACTION_MOVE, x + i * 6, y, t2); assertTrue("The page moved on under the pen", same(held, place())) }; pen(MotionEvent.ACTION_UP, x + 66, y, t2); rest(); assertTrue(same(held, place()))
    }
    @Test fun anotherPageIsShownWhereItBelongsWhileThisOneIsOnItsWay() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); on { create(Doc(title = "Synthetic", pages = 2, strokes = Hand.write("spacing helps recall", 440f, 220f, 2f, "ask").map { it.copy(transcript = "spacing helps recall", group = "ask") })) }; until("the note") { doc.title == "Synthetic" && !textMode }; rest()
        val one = place(); on { gotoPage(1) }; until("page two") { page == 1 }; rest(); val two = place(); on { gotoPage(0) }; until("page one") { page == 0 }; rest(); openBeside()
        on { evidence!!.close(); gotoPage(1) }; until("page two") { page == 1 }; rest(); assertTrue("${place()} and not $two", same(two, place())); on { gotoPage(0) }; until("page one") { page == 0 }; rest(); assertTrue("${place()} and not $one", same(one, place()))
        on { resetViewNow() }; rest()
    }
    private fun DeskFixtureActivity.resetViewNow() { sheet.resetView() }

    @Test fun whatStandsOnThePageKeepsOutOfTheWay() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 840 }); note(); openBeside(); on { selection(doc.strokes) }; rest()
        fun clear(what: String) = on { val free = leaf.screen().left; for (i in 0 until panel.childCount) { val v = panel.getChildAt(i); val p = v.layoutParams as android.widget.FrameLayout.LayoutParams; if (v === bar || v is InkPage || v.visibility != View.VISIBLE || p.width == -1 && p.height == -1) continue; assertTrue("$what: ${v.javaClass.simpleName} ends at ${v.screen().right}, the sheet begins at $free", v.screen().right <= free) } }
        clear("a selection"); on { clearSelection(); openFocusStrip(top = 300f) }; until("the strip") { focusStrip != null }; rest(); clear("focus writing"); on { closeFocusStrip(); minimize(false) }; rest()
    }
    /** At the width where the sheet only just lies beside the page, nothing that leads somewhere may vanish. */
    @Test fun withLittleRoomTheWayToEverythingStays() {
        fun shell(c: String) = ins.uiAutomation.executeShellCommand(c).use { java.io.FileInputStream(it.fileDescriptor).readBytes().decodeToString() }
        try { shell("wm size 1290x1200"); SystemClock.sleep(800)
            walk { assumeTrue(on { resources.configuration.screenWidthDp in 840..880 }); note(); openBeside(); on { val more = overflowAnchor!!; assertTrue("The way to everything is gone", more.isShown); assertTrue(more.screen().bottom <= leaf.screen().top); assertTrue(more.screen().left > header!!.library.screen().left) }; snap("narrow-header"); on { evidence!!.close() }; rest() }
        } finally { shell("wm size reset"); SystemClock.sleep(800) }
    }
}
