package studio.folio.tablet

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import folio.Doc
import folio.Hand
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The agreed shelf: its size, its keys, the lens that is slid from tool to tool, and the pen that always gets through. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class ShelfTest : WindowWalk() {
    private fun View.screen() = Rect().also { r -> val p = IntArray(2); getLocationOnScreen(p); r.set(p[0], p[1], p[0] + width, p[1] + height) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }
    private fun Walk.note() { on { if (comfortable) useComfortable(false); create(Doc(title = "Synthetic", strokes = Hand.write("spacing helps recall", 60f, 120f, 3f, "a") + Hand.write("a dark line runs under the shelf", 40f, 396f, 2.6f, "b"))) }; until("the note") { doc.title == "Synthetic" && !textMode && shelf != null }; on { minimize(false); setDock("bottom"); chooseMode(Mode.WRITE) }; rest() }
    private val Walk.unit get() = on { resources.displayMetrics.density }
    private fun touch(points: List<Pair<Float, Float>>, gap: Long = 12, last: Int = MotionEvent.ACTION_UP) { val t = SystemClock.uptimeMillis(); points.forEachIndexed { i, (x, y) -> (t + i * gap - SystemClock.uptimeMillis()).takeIf { it > 0 }?.let(SystemClock::sleep); send(if (i == 0) MotionEvent.ACTION_DOWN else if (i == points.lastIndex) last else MotionEvent.ACTION_MOVE, x, y, t, t + i * gap) } }
    private var pressed: Pair<Long, Pair<Float, Float>>? = null
    /** Whatever went wrong, the finger is lifted. A finger left on the glass would make every later test be refused. */
    @org.junit.After fun lift() { pressed?.let { (t, p) -> val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, p.first, p.second, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle() }; pressed = null }
    private fun send(a: Int, x: Float, y: Float, t: Long, now: Long = SystemClock.uptimeMillis()) { pressed = if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) null else t to (x to y); val e = MotionEvent.obtain(t, now, a, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; assertTrue("refused", ins.uiAutomation.injectInputEvent(e, true)); e.recycle() }
    private fun Walk.tool(tag: Any) = on { all(shelf!!).first { it.tag == tag }.screen() }
    private fun Walk.lens() = on { (shelf as Palette).lensAt }

    @Test fun itHasTheAgreedSizeAndEveryKeyHasRoomOfItsOwn() = walk {
        note(); assumeTrue(on { resources.configuration.screenWidthDp >= 600 }); val d = unit
        for (dock in listOf("bottom", "left", "right", "top")) { on { setDock(dock) }; rest(); val r = on { shelf!!.screen() }; val keys = on { val s = shelf as ViewGroup; (0 until s.childCount).map { s.getChildAt(it) }.filter { it.hasOnClickListeners() }.map { it.screen() } }
            assertEquals("$dock long", 560f, maxOf(r.width(), r.height()) / d, 1f); assertEquals("$dock thick", 128f, minOf(r.width(), r.height()) / d, 1f); assertEquals("four tools, the ink and the grip", 6, keys.size)
            for (k in keys) { assertTrue("$dock: a key of ${k.width() / d} by ${k.height() / d}", minOf(k.width(), k.height()) / d >= 47.5f); assertTrue("$dock: $k reaches out of $r", r.contains(k)) }
            for (a in keys.indices) for (b in a + 1 until keys.size) assertFalse("$dock: two keys share ${keys[a]} and ${keys[b]}", Rect.intersects(Rect(keys[a]).apply { inset(1, 1) }, keys[b])); snap("shelf-$dock") }
        on { setDock("bottom") }; rest(); val r = on { shelf!!.screen() }; val p = on { panel.screen() }; assertEquals("98 above the edge", 98f, (p.bottom - r.exactCenterY()) / d, 1f); assertEquals(p.exactCenterX(), r.exactCenterX(), 1.5f)
        on { minimize(true) }; rest(); val m = on { shelf!!.screen() }; assertEquals(112f, m.width() / d, .7f); assertEquals("a circle", m.width(), m.height()); snap("shelf-small"); on { minimize(false) }; rest()
    }
    /** Slid from the pen to the marker and back without lifting, the lens stays under the finger, and nothing is chosen on the way. */
    @Test fun theLensFollowsTheFingerAndOnlyLettingGoChooses() = walk {
        note(); on { chooseMode(Mode.WRITE); prefs.edit().putInt("favorite", 0).apply(); settings.preset = favorite(0); penShelf() }; rest(); val pen = tool("favorite0"); val marker = tool("favorite2"); val rubber = tool("eraser"); val y = pen.exactCenterY(); val t = SystemClock.uptimeMillis(); val was = on { settings.preset }
        send(MotionEvent.ACTION_DOWN, pen.exactCenterX() + 4, y, t); for (i in 1..12) { send(MotionEvent.ACTION_MOVE, pen.exactCenterX() + 4 + (marker.exactCenterX() - pen.exactCenterX()) * i / 12f, y, t); SystemClock.sleep(10); if (i > 3) assertEquals("It keeps its distance to the finger", i / 12.0, lens(), .2) }
        snap("shelf-lens"); assertEquals("Nothing is chosen while it is slid", was, on { settings.preset }); for (i in 1..12) { send(MotionEvent.ACTION_MOVE, marker.exactCenterX() + 4 + (rubber.exactCenterX() - marker.exactCenterX()) * i / 12f, y, t); SystemClock.sleep(8) }; assertEquals(3.0, lens(), .2); assertEquals(Mode.WRITE, on { settings.mode })
        for (i in 1..12) { send(MotionEvent.ACTION_MOVE, rubber.exactCenterX() + 4 + (marker.exactCenterX() - rubber.exactCenterX()) * i / 12f, y, t); SystemClock.sleep(8) }; send(MotionEvent.ACTION_UP, marker.exactCenterX() + 4, y, t); rest(); assertEquals("The marker is chosen", 2, on { prefs.getInt("favorite", 0) }); assertEquals(1.0, lens(), .01); assertTrue("The slid lens moved no shelf", on { (shelf as Palette).settled })
        // Cancelled, it goes back to the tool that was chosen.
        touch((0..10).map { marker.exactCenterX() + it * 8f to y }, last = MotionEvent.ACTION_CANCEL); rest(); assertEquals(1.0, lens(), .01); assertEquals(Mode.WRITE, on { settings.mode })
        // A tap lets it glide there, and it passes every place on the way only once.
        val seen = ArrayList<Double>(); val look = on { android.view.ViewTreeObserver.OnPreDrawListener { seen += (shelf as Palette).lensAt; true }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) } }; touch(listOf(rubber.exactCenterX() to y, rubber.exactCenterX() to y)); rest(); on { window.decorView.viewTreeObserver.removeOnPreDrawListener(look) }; assertEquals(Mode.ERASE.name, on { if (settings.mode == Mode.CUT) Mode.ERASE.name else settings.mode.name }); assertEquals(3.0, lens(), .01)
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) { assertTrue("It travelled: $seen", seen.count { it in 1.02..2.98 } >= 3); assertTrue(seen.zipWithNext { a, b -> abs(b - a) }.max() < .8) }
    }
    /** Pulled away from its edge it is still the shelf that moves, and the grip makes it small with a tap and says what it can with a hold. */
    @Test fun pullingMovesTheShelfAndTheGripHasTwoAnswers() = walk {
        note(); val g = tool("grip"); touch(listOf(g.exactCenterX() to g.exactCenterY(), g.exactCenterX() to g.exactCenterY())); rest(); assertTrue(on { collapsed }); val c = on { shelf!!.screen() }; touch(listOf(c.exactCenterX() to c.exactCenterY(), c.exactCenterX() to c.exactCenterY())); rest(); assertFalse(on { collapsed })
        val h = tool("grip"); val t = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN, h.exactCenterX(), h.exactCenterY(), t); until("what it can do") { sheets.any { it.isShowing } }; send(MotionEvent.ACTION_UP, h.exactCenterX(), h.exactCenterY(), t); rest(); assertFalse("Held, it does not close", on { collapsed }); snap("shelf-options"); on { sheets.last().dismiss() }; rest()
        val pen = tool("favorite0"); val edge = on { panel.screen() }; touch((0..24).map { i -> pen.exactCenterX() + (edge.left + 20 - pen.exactCenterX()) * i / 24f to pen.exactCenterY() + (edge.exactCenterY() - pen.exactCenterY()) * i / 24f }); rest(); assertEquals("left", on { prefs.getString(dockKey(), "bottom") }); on { setDock("bottom") }; rest()
    }
    /** The quick inks stand where they should, change only the next stroke, and a pen beside them writes with the touch that closes them. */
    @Test fun theQuickInksLetThePenThrough() = walk {
        note(); val d = unit; val chip = tool("colors"); touch(listOf(chip.exactCenterX() to chip.exactCenterY(), chip.exactCenterX() to chip.exactCenterY())); until("the inks") { quickInks?.open == true }; rest(); snap("shelf-inks"); val s = on { quickInks!!.screen() }; val f = on { shelf!!.screen() }
        assertEquals("102 above the middle of the shelf", 102f, (f.exactCenterY() - s.exactCenterY()) / d, 1f); assertEquals(288f, s.width() / d, 1f); assertEquals(54f, s.height() / d, 1f); val drops = on { all(quickInks!!).filter { it.hasOnClickListeners() }.map { it.screen() } }; assertEquals(6, drops.size); for (k in drops) assertEquals(48f, k.width() / d, .7f)
        val before = on { doc.strokes }; touch(listOf(drops[2].exactCenterX() to drops[2].exactCenterY(), drops[2].exactCenterX() to drops[2].exactCenterY())); rest(); assertEquals(folio.design.Inks.quick[2].second, on { settings.preset.color }); assertNull(on { quickInks }); assertEquals("What is written keeps its ink", before, on { doc.strokes })
        touch(listOf(chip.exactCenterX() to chip.exactCenterY(), chip.exactCenterX() to chip.exactCenterY())); until("the inks") { quickInks?.open == true }; rest(); val n = on { doc.strokes.size }; val page = on { sheet.screen() }; contact(listOf((0..12).map { page.left + page.width() * .3f + it * 4 to page.top + page.height() * .5f + it * 2 })); until("the stroke that closed them") { doc.strokes.size == n + 1 && sheet.unsettled == 0 }; assertNull(on { quickInks }); rest(); assertEquals(folio.design.Inks.quick[2].second, on { doc.strokes.last().color })
        on { val v = panel; assertEquals("Nothing of them is left", 0, (0 until v.childCount).count { v.getChildAt(it) is InkStrip }) }
    }
    /** It comes up once, is whole at the end, and a pen that does not wait for it loses nothing. */
    @Test fun theFirstTimeItComesUpAndThePenDoesNotWait() = walk {
        note(); if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return@walk; val rest = on { shelf!!.screen() }; val n = on { doc.strokes.size }; val tops = ArrayList<Double>(); on { reveals = true; render(); window.decorView.viewTreeObserver.addOnPreDrawListener { (shelf as? Palette)?.let { tops += it.pen.second }; true } }
        val page = on { sheet.screen() }; contact(listOf((0..10).map { page.left + page.width() * .3f + it * 4 to page.top + page.height() * .45f + it * 2 })); rest(); until("the stroke") { doc.strokes.size == n + 1 }; on { assertFalse(reveals); assertEquals(rest, shelf!!.screen()) }; assertTrue("It came up: $tops", tops.size > 3 && tops.first() > tops.last() + 20); on { render() }; val again = on { (shelf as Palette).settled }; assertTrue("Made anew, it is simply there", again)
    }
    @Test fun itIsGlassByNightToo() = walk { note(); on { settings.night = true; render() }; rest(); snap("shelf-night"); assertTrue(on { (shelf as Glass).tier } != Tier.SOLID); on { prefs.edit().putString("glass", "solid").apply(); shelf!!.invalidate() }; ins.waitForIdleSync(); SystemClock.sleep(80); assertEquals(Tier.SOLID, on { (shelf as Glass).tier }); snap("shelf-solid"); on { prefs.edit().remove("glass").apply(); settings.night = false; render() }; rest() }

    /** Along the shelf each key begins where the one before it ends, as agreed: 8, 119, 229, 339, 452, 506, 554 of 560. */
    @Test fun theKeysShareTheShelfWithoutAGap() = walk {
        assumeTrue(on { resources.configuration.screenWidthDp } >= 600)
        note()
        rest()
        val d = unit
        val whole = on { shelf!!.screen() }
        val keys = on { val s = shelf as ViewGroup; (0 until s.childCount).map { s.getChildAt(it) }.filter { it.hasOnClickListeners() }.map { it.screen() } }.sortedBy { it.left }
        val edges = keys.map { (it.left - whole.left) / d } + (keys.last().right - whole.left) / d
        for ((want, got) in listOf(8f, 119f, 229f, 339f, 452f, 506f, 554f).zip(edges)) assertEquals("$edges", want, got, 1.8f)
        for ((a, b) in keys.zipWithNext()) assertTrue("$a and $b", abs(b.left - a.right) <= 2)
    }

    /** One more touch on the pen in use offers five widths, and another all its settings. Neither changes what is written. */
    @Test fun thePenInUseOffersItsWidths() = walk {
        note()
        rest()
        val d = unit
        val before = on { doc.strokes }
        val pen = tool("favorite0")
        val here = listOf(pen.exactCenterX() to pen.exactCenterY(), pen.exactCenterX() to pen.exactCenterY())
        touch(here)
        until("the widths") { quickInks?.open == true }
        rest()
        val strip = on { quickInks!!.screen() }
        val shelfAt = on { shelf!!.screen() }
        assertEquals(260f, strip.width() / d, 1f)
        assertEquals(54f, strip.height() / d, 1f)
        assertEquals(102f, (shelfAt.exactCenterY() - strip.exactCenterY()) / d, 1f)
        val drops = on { all(quickInks!!).filter { it.hasOnClickListeners() }.map { it.screen() } }
        assertEquals(5, drops.size)
        snap("shelf-widths")
        touch(listOf(drops[3].exactCenterX() to drops[3].exactCenterY(), drops[3].exactCenterX() to drops[3].exactCenterY()))
        rest()
        assertEquals(6f, on { settings.preset.width }, .01f)
        assertNull(on { quickInks })
        assertEquals("What is written keeps its width", before, on { doc.strokes })
        touch(here)
        until("the widths again") { quickInks?.open == true }
        rest()
        touch(here)
        until("all settings") { inspector?.isShowing == true }
        assertNull(on { quickInks })
        on { dismissInspector() }
    }

    /** Two quick touches on the pen open its settings. The strip that comes up in between takes neither of them. */
    @Test fun twoQuickTouchesChangeNoWidth() = walk {
        note()
        rest()
        val before = on { settings.preset }
        val pen = tool("favorite0")
        val here = listOf(pen.exactCenterX() to pen.exactCenterY(), pen.exactCenterX() to pen.exactCenterY())
        touch(here)
        touch(here)
        until("all settings") { inspector?.isShowing == true }
        assertEquals(before, on { settings.preset })
        touch(here)
        rest()
        assertTrue("The same touch closes them", on { inspector?.isShowing != true && quickInks == null })
    }

    /** At a side the points turn to the paper. Alone the pen stands upright. */
    @Test fun thePointsTurnToThePaper() = walk {
        note()
        fun turns() = on { val s = shelf as ViewGroup; (0 until s.childCount).map { s.getChildAt(it) }.filterIsInstance<Tip>().map { it.lean }.toSet() }
        for ((dock, turn) in listOf("left" to 90f, "right" to -90f, "bottom" to 0f)) {
            on { setDock(dock) }
            rest()
            assertEquals(dock, setOf(turn), turns())
            snap("shelf-at-$dock")
        }
        on { minimize(true) }
        rest()
        assertEquals(setOf(0f), turns())
        on { minimize(false) }
        rest()
    }

    /** Each of the six inks has its name on the key and on the pen, not only in the strip. */
    @Test fun theInksKeepTheirNames() = walk {
        note()
        for ((name, ink) in folio.design.Inks.quick) {
            on { useInk(ink) }
            rest()
            for (tag in listOf("colors", "favorite0")) assertTrue("$name on $tag", on { shelf!!.findViewWithTag<View>(tag).contentDescription.toString() }.contains(name))
        }
    }

    /** What someone has put in the third place stays there, whatever is written with. */
    @Test fun aPinnedToolKeepsItsPlace() = walk {
        note()
        val text = 7
        try {
            on { fourth = text; prefs.edit().putInt("favorite", 1).apply(); settings.preset = favorite(1); chooseMode(Mode.WRITE) }
            rest()
            val tags = on { val s = shelf as ViewGroup; (0 until s.childCount).map { s.getChildAt(it) }.filterIsInstance<Tip>().sortedBy { it.left }.map { it.tag.toString() } }
            assertEquals(listOf("favorite1", "favorite2", "text", "eraser"), tags)
        } finally {
            on { fourth = 6; prefs.edit().putInt("favorite", 0).apply(); settings.preset = favorite(0); chooseMode(Mode.WRITE) }
        }
    }

    /** From one side to the other the pen swings past upright. It never jumps. */
    @Test fun thePenSwingsFromSideToSide() = walk {
        assumeTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        note()
        on { setDock("left") }
        rest()
        val seen = ArrayList<Float>()
        val look = on { android.view.ViewTreeObserver.OnPreDrawListener { (shelf as ViewGroup).findViewWithTag<View>("favorite0")?.let { seen += (it as Tip).lean }; true }.also { window.decorView.viewTreeObserver.addOnPreDrawListener(it) } }
        on { setDock("right") }
        rest()
        on { window.decorView.viewTreeObserver.removeOnPreDrawListener(look); setDock("bottom") }
        rest()
        assertEquals(-90f, seen.last(), .5f)
        assertTrue("It passed upright: $seen", seen.any { it in -45f..45f })
        assertTrue("No jump: $seen", seen.zipWithNext { a, b -> abs(b - a) }.max() < 70f)
    }

    /** Made small the pen stays where the shelf stood, until someone puts it elsewhere. Thrown to an edge it keeps a little distance. */
    @Test fun smallItStaysWhereTheShelfStood() = walk {
        note()
        val d = unit
        on { prefs.edit().remove("bubble.x").remove("bubble.y").commit(); minimize(true) }
        rest()
        val p = on { panel.screen() }
        val m = on { shelf!!.screen() }
        assertEquals(p.exactCenterX(), m.exactCenterX(), 2f)
        assertEquals(98f, (p.bottom - m.exactCenterY()) / d, 1.5f)
        touch((0..14).map { m.exactCenterX() - (m.exactCenterX() - p.left) * it / 14f to m.exactCenterY() - it * 12f }, gap = 6)
        rest()
        val thrown = on { shelf!!.screen() }
        assertTrue("$thrown in $p", (thrown.left - p.left) / d >= 4f)
        on { minimize(false); prefs.edit().remove("bubble.x").remove("bubble.y").commit() }
        rest()
    }
}
