package studio.folio.tablet

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import folio.Doc
import folio.Hand
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What stands over the page: it comes from what was pressed, can be sent back at any moment, and never keeps the pen from the page once it is leaving. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class SurfacesTest : WindowWalk() {
    private fun View.screen() = Rect().also { r -> val p = IntArray(2); getLocationOnScreen(p); r.set(p[0], p[1], p[0] + width, p[1] + height) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }
    private fun Walk.note() { on { create(Doc(title = "Synthetic", strokes = Hand.write("spacing helps recall", 70f, 150f, 3f, "ask"))) }; until("the note") { doc.title == "Synthetic" && !textMode && shelf != null }; rest() }
    private fun Walk.control(name: String) = on { all(window.decorView).last { it.contentDescription?.toString() == name && it.isShown } }
    private fun finger(x: Float, y: Float) { val t = SystemClock.uptimeMillis(); for ((a, d) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L)) { val e = MotionEvent.obtain(t, t + d, a, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue(ins.uiAutomation.injectInputEvent(e, true)); e.recycle() } }
    private fun Walk.press(v: View) { val r = on { v.screen() }; finger(r.exactCenterX(), r.exactCenterY()) }
    private fun Walk.top(): Sheet { until("a sheet") { sheets.any { it.isShowing } }; return on { sheets.last { it.isShowing } } }
    private fun Walk.inside(s: Sheet, text: String) = on { all(s.window!!.decorView).last { (it as? TextView)?.text?.toString()?.startsWith(text) == true && it.isShown } }

    @Test fun aMenuStandsAtWhatWasPressedAndThePageStaysClear() = walk {
        note(); val page = on { sheet.visibleBox() }
        for (name in listOf("Settings and more actions")) {
            val v = control(name); val a = on { v.screen() }; press(v); val s = top(); rest(); val m = on { s.window!!.decorView.screen() }; val screen = on { window.decorView.screen() }
            assertTrue("$name: the menu $m leaves the screen $screen", screen.contains(m)); assertFalse("$name: the menu $m lies over what was pressed $a", Rect.intersects(m, a))
            val gap = maxOf(m.left - a.right, a.left - m.right, m.top - a.bottom, a.top - m.bottom); assertTrue("$name: the menu $m is $gap px away from $a", gap <= on { dp(12) }); assertEquals(0f, on { s.window!!.attributes.dimAmount }, 0f)
            snap("m-" + name.lowercase().replace(' ', '-')); on { s.dismiss() }; rest(); until("it is gone") { sheets.isEmpty() }
        }
        assertEquals(page, on { sheet.visibleBox() })
    }

    @Test fun aGroupOpensWhereTheMenuStoodAndLeadsBack() = walk {
        note(); press(control("Settings and more actions")); val first = top(); rest(); val a = on { first.window!!.decorView.screen() }
        press(inside(first, "Document")); until("the group") { sheets.any { it !== first && it.isShowing } }; val second = top(); rest(); val b = on { second.window!!.decorView.screen() }; snap("m-group")
        assertEquals("It stands where the first one stood", a.right to a.top, b.right to b.top); assertNotNull(inside(second, "History and recovery"))
        press(inside(second, "‹")); until("back") { sheets.any { it !== second && it.isShowing } }; val third = top(); rest(); assertEquals(a, on { third.window!!.decorView.screen() }); assertNotNull(inside(third, "Document")); on { third.dismiss() }; rest(); until("nothing is left") { sheets.isEmpty() }
    }

    @Test fun itGoesBackFromWhereItIs() = walk {
        assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled()); note(); val seen = ArrayList<Double>(); val v = control("Settings and more actions"); /* Slowly, so that it is certainly still on its way when it is turned. */ Motion.speed = .25; try { press(v); val s = top(); var turned = -1
        on { val d = s.window!!.decorView; d.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener { override fun onPreDraw(): Boolean { seen += s.shown; if (turned < 0 && s.shown > .25) { turned = seen.lastIndex; d.post { s.dismiss() } }; return true } }) }
        until("it is gone") { sheets.isEmpty() }; assertTrue(turned >= 0); val after = seen.drop(turned); assertTrue("It had come to rest before it was turned: ${seen[turned]}", kotlin.math.abs(seen[turned] - 1) > .0005)
        assertTrue("It went on to ${after.max()} and not back: $seen", after.max() < 1.02); assertTrue("It jumped: $seen", seen.zipWithNext { a, b -> kotlin.math.abs(a - b) }.max() < .55); assertFalse("It is not shown any more the moment it is sent back", on { s.isShowing }) } finally { Motion.speed = 1.0 }
    }

    @Test fun thePageHasThePenAsSoonAsItLeaves() = walk {
        note(); on { chooseMode(Mode.WRITE) }; val count = on { doc.strokes.size }; press(control("Settings and more actions")); val s = top(); rest(); val m = on { s.window!!.decorView.screen() }; on { s.dismiss() }
        val x = m.left + m.width() * .4f; val y = m.top + m.height() * .6f; contact(listOf((0..14).map { x + it * 3f to y + it * 2f })); until("the stroke under the menu") { doc.strokes.size == count + 1 && sheet.unsettled == 0 }; rest(); assertTrue(on { sheets.isEmpty() })
    }

    @Test fun aSheetAtTheSideStandsUnderTheHeaderAndLeavesWithTheFinger() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp >= 600 }); note(); val page = on { sheet.visibleBox() }; on { metadata() }; val s = top(); rest(); val m = on { s.window!!.decorView.screen() }; val screen = on { window.decorView.screen() }; snap("m-details")
        assertEquals("It stands 12 from the edge", (screen.right - on { dp(12) }).toFloat(), m.right.toFloat(), 2f); assertTrue("The header stays free", m.top >= on { header!!.more.screen().bottom }); assertEquals(0f, on { s.window!!.attributes.dimAmount }, 0f); assertEquals(page, on { sheet.visibleBox() })
        val h = on { s.head!!.screen() }; val x = h.left + h.width() * .3f; val y = h.exactCenterY(); val t = SystemClock.uptimeMillis(); val way = on { dp(24) }
        (0..8).forEach { i -> val e = MotionEvent.obtain(t, t + i * 10, if (i == 0) MotionEvent.ACTION_DOWN else if (i == 8) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE, x + i * way, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue(ins.uiAutomation.injectInputEvent(e, true)); e.recycle() }
        until("it was thrown out") { sheets.isEmpty() }
    }

    @Test fun aQuestionWaitsForItsAnswer() = walk {
        note(); var said = 0; on { dialog("Delete the sample?", label("This is a question."), "Delete") { said++ } }; val s = top(); rest(); snap("m-question"); on { s.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick() }; until("answered once") { said == 1 && sheets.isEmpty() }
        on { dialog("Delete the sample?", label("This is a question."), "Delete") { said++ } }; val again = top(); rest(); on { again.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick() }; until("not answered") { sheets.isEmpty() }; assertEquals(1, said)
    }

    private fun windows() = android.view.inspector.WindowInspector.getGlobalWindowViews().size
    private fun Walk.alone(what: String) { rest(); until("$what: only the page's own window is left") { windows() == 1 } }

    /** Asks the system and not Folio. A window that only looks closed would still take the pen. */
    /** Whatever opens over the page, the page and its header stay where they are on the screen. */
    @Test fun nothingThatOpensMovesThePage() = walk {
        note(); fun place() = on { Triple(sheet.screen(), header!!.more.screen(), sheet.visibleBox()) }
        val was = place(); val moved = ArrayList<String>()
        fun during(name: String, open: DeskFixtureActivity.() -> Unit, close: DeskFixtureActivity.() -> Unit) { val seen = HashSet<Rect>(); val look = on { ViewTreeObserver.OnPreDrawListener { seen += sheet.screen(); true }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) } }
            on(open); SystemClock.sleep(700); rest(); if (place() != was) moved += "$name moved it to ${place().first}"; on(close); SystemClock.sleep(700); rest(); if (place() != was) moved += "after $name it stood at ${place().first}"; on { window.decorView.viewTreeObserver.removeOnPreDrawListener(look) }; if (seen.any { it != was.first }) moved += "$name moved it on the way" }
        during("Create", { creationPalette(overflowAnchor!!) }, { }); ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); rest()
        during("Home", { home() }, { librarySheet?.dismiss() }); during("the library", { library() }, { librarySheet?.dismiss() }); during("Settings", { folioSettings() }, { sheets.last().dismiss() }); during("the menu", { more() }, { sheets.last().dismiss() }); during("the library panel", { quickLibrary() }, { drawer!!.leave() })
        assertEquals(emptyList<String>(), moved)
    }
    @Test fun nothingThatWasClosedStaysBehind() = walk {
        note(); on { chooseMode(Mode.WRITE) }; alone("at first")
        for (round in 1..2) {
            on { val v = all(shelf!!).first { it is Tip && it.isSelected }; inspectNib(v, prefs.getInt("favorite", 0)) }; until("the pen settings") { inspector != null }; rest(); on { dismissInspector() }; alone("the pen settings")
            press(control("Settings and more actions")); val m = top(); rest(); on { m.dismiss() }; alone("a menu")
            press(control("Settings and more actions")); val quick = top(); on { quick.dismiss() }; alone("a menu closed at once")
            on { creationPalette(creationAnchor ?: overflowAnchor!!) }; until("Create") { windows() == 2 }; rest(); ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); alone("Create")
            on { home() }; until("Home") { librarySheet?.isShowing == true }; rest(); on { librarySheet!!.dismiss() }; alone("Home")
        }
        // Where the pen settings stood, the pen writes.
        on { val v = all(shelf!!).first { it is Tip && it.isSelected }; inspectNib(v, prefs.getInt("favorite", 0)) }; until("the pen settings") { inspector != null }; rest()
        val box = on { inspector!!.contentView.screen() }; val count = on { doc.strokes.size }; on { dismissInspector() }; val x = box.exactCenterX() - 30; val y = box.exactCenterY(); contact(listOf((0..14).map { x + it * 3f to y + it * 2f })); until("the stroke where the settings stood") { doc.strokes.size == count + 1 && sheet.unsettled == 0 }; alone("in the end")
    }
}
