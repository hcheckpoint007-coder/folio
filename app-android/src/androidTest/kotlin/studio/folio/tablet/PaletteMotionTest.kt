package studio.folio.tablet

import android.content.Intent
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.uid
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** Exercise the real editor window, always against a new fixture profile. */
class PaletteMotionTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var scenario: ActivityScenario<DeskFixtureActivity>
    private data class XY(val x: Float, val y: Float)

    private fun act(block: DeskFixtureActivity.() -> Unit) { scenario.onActivity { it.block() } }

    private fun await(label: String, check: DeskFixtureActivity.() -> Boolean) {
        repeat(120) {
            var ready = false
            act { ready = check() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $label")
    }

    private fun ready() = await("editor layout") {
        status != null && shelf?.isLaidOut == true && sheet.isLaidOut && sheet.hasWindowFocus()
    }

    private fun launch(body: () -> Unit) {
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java)
            .putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use {
            scenario = it
            ready()
            body()
        }
    }

    /** Until nothing moves any more, however long that takes here, and not for a time that was guessed. */
    private fun settle() {
        val end = SystemClock.uptimeMillis() + 8000; var still = 0
        while (still < 3 && SystemClock.uptimeMillis() < end) { SystemClock.sleep(30); ins.waitForIdleSync(); var rest = false; act { rest = !Motion.moving && (shelf as? Palette)?.settled != false }; still = if (rest) still + 1 else 0 }
        assertTrue("It never came to rest", still >= 3)
    }

    private fun position(x: Float = .5f, y: Float = .5f, target: DeskFixtureActivity.() -> View): XY {
        lateinit var point: XY
        act {
            val v = target()
            assertTrue(v.isShown && v.width > 0 && v.height > 0)
            val location = IntArray(2)
            v.getLocationOnScreen(location)
            point = XY(location[0] + x * v.width, location[1] + y * v.height)
        }
        return point
    }

    private fun control(tag: String) = position { shelf!!.findViewWithTag<View>(tag) }

    private fun inject(start: Long, action: Int, at: XY, pen: Boolean) {
        val props = MotionEvent.PointerProperties().apply {
            id = 1
            toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        }
        val point = MotionEvent.PointerCoords().apply {
            x = at.x
            y = at.y
            pressure = if (action == MotionEvent.ACTION_HOVER_MOVE) 0f else .64f
            touchMajor = 3f
        }
        val source = if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(point),
            0, 0, 1f, 1f, 1, 0, source, 0)
        try {
            val sent = ins.uiAutomation.injectInputEvent(event, true)
            // Leave no finger down for the tests that follow.
            if (!sent) { event.action = MotionEvent.ACTION_CANCEL; ins.uiAutomation.injectInputEvent(event, true) }
            assertTrue("input was refused at ${at.x}, ${at.y}", sent)
        } finally { event.recycle() }
    }

    private fun drag(from: XY, to: XY = from, pen: Boolean = false, cancel: Boolean = false,
                     beforeUp: () -> Unit = {}) {
        val start = SystemClock.uptimeMillis()
        inject(start, MotionEvent.ACTION_DOWN, from, pen)
        if (from != to) for (n in 1..6) {
            SystemClock.sleep(16)
            inject(start, MotionEvent.ACTION_MOVE,
                XY(from.x + (to.x - from.x) * n / 6, from.y + (to.y - from.y) * n / 6), pen)
        }
        beforeUp()
        inject(start, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, to, pen)
        settle()
    }

    @Test fun gripDragThenBubbleDragRestoresRailAndViewport() = launch {
        lateinit var expected: Doc
        lateinit var box: RectF
        act { assertTrue(sheet.execute(PageAction.ZOOM_IN)) }
        drag(position(.4f, .35f) { sheet }, position(.61f, .44f) { sheet }, pen = true)
        await("saved pen stroke") { doc.strokes.size == 1 && status?.contentDescription?.startsWith("Saved") == true }
        act {
            expected = doc
            box = sheet.visibleBox()
            assertTrue(shelf!!.width > shelf!!.height)
        }
        drag(control("grip"), position(.06f, .48f) { panel })
        act {
            assertEquals("left", prefs.getString(dockKey(), null))
            assertTrue(shelf!!.height > shelf!!.width)
            assertEquals(box, sheet.visibleBox())
            minimize(true)
        }
        settle()
        val old = control("expand")
        drag(old, position(.65f, .42f) { panel })
        val moved = control("expand")
        assertTrue(moved.x > old.x && moved.y < old.y)
        act {
            assertTrue(collapsed)
            assertEquals(expected, doc)
            assertEquals(box, sheet.visibleBox())
        }
        scenario.recreate()
        ready()
        val restored = control("expand")
        assertEquals(moved.x, restored.x, 2f)
        assertEquals(moved.y, restored.y, 2f)
        drag(restored)
        act {
            assertFalse(collapsed)
            assertTrue(shelf!!.height > shelf!!.width && shelf!!.left < panel.width / 4)
            assertEquals(125, sheet.zoomPercent)
            assertEquals(box.left, sheet.visibleBox().left, .01f)
            assertEquals(box.top, sheet.visibleBox().top, .01f)
            assertEquals(expected, doc)
        }
    }

    @Test fun penUpOnlyCollapsesAndRestoresBothDocks() = launch {
        act { toggleAuto() }
        for ((count, dock) in listOf("bottom", "left").withIndex()) {
            act { setDock(dock) }
            settle()
            val from = position(.43f, .39f) { sheet }
            val to = position(.62f, .51f) { sheet }
            inject(SystemClock.uptimeMillis(), MotionEvent.ACTION_HOVER_MOVE, from, true)
            act { assertFalse(collapsed) }
            drag(from, to, pen = true, cancel = true)
            act {
                assertFalse(collapsed)
                assertEquals(count, doc.strokes.size)
            }
            drag(from, to, pen = true) {
                act {
                    assertTrue(sheet.writingStroke)
                    assertFalse(collapsed)
                    assertEquals(count, doc.strokes.size)
                }
            }
            act {
                assertTrue(collapsed)
                assertEquals(count + 1, doc.strokes.size)
                assertTrue(doc.strokes.last().samples.size >= 2)
            }
            drag(control("expand"))
            act {
                assertFalse(collapsed)
                assertEquals(dock == "bottom", shelf!!.width > shelf!!.height)
                assertEquals(count + 1, doc.strokes.size)
            }
        }
    }

    @Test fun markupOffBlocksInkWithoutMinimizing() = launch {
        act { setMarkup(false) }
        act {
            assertFalse(markupOn)
            assertTrue(sheet.readOnly)
            assertFalse(shelf!!.isShown)
        }
        drag(position(.35f, .37f) { sheet }, position(.56f, .41f) { sheet }, pen = true)
        act {
            assertTrue(doc.strokes.isEmpty())
            assertFalse(collapsed)
        }
        act { setMarkup(true) }
        settle()
        act {
            assertTrue(markupOn && shelf!!.isShown)
            assertFalse(sheet.readOnly)
        }
    }

    @Test fun fingerMovesAndRotatesGuideThenPenProjectsBothEnds() = launch {
        var radius = 0f
        var reach = 0f
        var height = 0f
        lateinit var box: RectF
        act {
            chooseMode(Mode.RULER)
            val d = resources.displayMetrics.density
            height = sheet.height.toFloat()
            reach = min(352f * d, sheet.width * .42f)
            radius = min(28f * d, min(reach / 3f, height * .1f))
            box = sheet.visibleBox()
        }
        val middle = position { sheet }
        val pivot = XY(middle.x, middle.y + radius - height * .1f)
        drag(XY(middle.x, middle.y + radius), pivot)
        val r = min(reach - radius, height * .18f)
        drag(XY(pivot.x + reach - radius, pivot.y), XY(pivot.x + r, pivot.y - r))
        act {
            assertEquals(box, sheet.visibleBox())
            assertTrue(doc.strokes.isEmpty())
        }
        drag(XY(pivot.x - r, pivot.y), XY(pivot.x + r, pivot.y), pen = true)
        act {
            val line = doc.strokes.single().samples
            assertEquals(2, line.size)
            val pixels = sheet.width / box.width()
            for (sample in line) {
                val x = (sample.x - box.centerX()) * pixels
                val y = (sample.y - box.centerY()) * pixels
                assertEquals(pivot.y - middle.y - radius * sqrt(2f), x + y, 4f)
            }
            assertTrue(abs(line.first().x - line.last().x) * pixels > r * .8f)
            undo()
            assertTrue(doc.strokes.isEmpty())
        }
    }

    private class Seen(val millis: Long, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val place get() = listOf(left, top, right, bottom)
    }

    /** Records where the palette is each time the window draws. */
    private fun watch(run: () -> Unit): List<Seen> {
        val seen = mutableListOf<Seen>()
        var host: DeskFixtureActivity? = null
        val record = android.view.ViewTreeObserver.OnPreDrawListener {
            host?.shelf?.let { seen += Seen(android.view.animation.AnimationUtils.currentAnimationTimeMillis(), it.left, it.top, it.right, it.bottom) }
            true
        }
        act { host = this; window.decorView.viewTreeObserver.addOnPreDrawListener(record) }
        run()
        settle()
        act { window.decorView.viewTreeObserver.removeOnPreDrawListener(record) }
        return seen
    }
    private fun moving(seen: List<Seen>) = seen.zipWithNext().filter { (a, b) -> a.place != b.place }

    /** Every pair of states, in both directions. */
    private val journeys: List<Pair<String, DeskFixtureActivity.() -> Unit>> = listOf(
        "bottom to rail" to { setDock("left") }, "rail to circle" to { minimize(true) },
        "circle to rail" to { minimize(false) }, "rail to bottom" to { setDock("bottom") },
        "bottom to circle" to { minimize(true) }, "circle to bottom" to { minimize(false) },
        "bottom to right rail" to { setDock("right") }, "right rail to circle" to { minimize(true) },
        "circle to right rail" to { minimize(false) }, "right rail to bottom" to { setDock("bottom") })

    @Test fun everyTransitionTravelsThroughIntermediateFrames() = launch {
        settle()
        for ((name, step) in journeys) {
            lateinit var before: List<Any?>
            act { before = listOf(doc, sheet, sheet.visibleBox(), settings.preset, settings.mode) }
            val steps = moving(watch { act(step) })
            assertTrue("$name drew ${steps.size} moves", steps.size >= 6)
            val first = steps.first().first
            val last = steps.last().second
            val span = last.millis - first.millis
            assertTrue("$name took $span ms", span in 200..1150)
            // The tray closes around the pen and opens again. On the way it is never a large round shape: no thicker than at either end.
            val thick = maxOf(minOf(first.place[2] - first.place[0], first.place[3] - first.place[1]), minOf(last.place[2] - last.place[0], last.place[3] - last.place[1]))
            for ((_, at) in steps) { val thin = minOf(at.place[2] - at.place[0], at.place[3] - at.place[1]); assertTrue("$name was $thin thick, not $thick", thin <= thick * 1.32f + 3) }
            act {
                assertEquals(before, listOf(doc, sheet, sheet.visibleBox(), settings.preset, settings.mode))
                assertTrue((shelf as Palette).settled)
            }
        }
    }

    /** The pen in use is the one thing that stays itself. It goes straight to its new place, and no control is ever there twice. */
    @Test fun thePenGoesStraightAndNothingIsThereTwice() = launch {
        settle()
        for ((name, step) in journeys) {
            val path = ArrayList<Pair<Double, Double>>(); var twice = ""; lateinit var look: android.view.ViewTreeObserver.OnPreDrawListener
            act { look = android.view.ViewTreeObserver.OnPreDrawListener { (shelf as? Palette)?.let { bar -> path += bar.pen; val seen = (0 until bar.childCount).map(bar::getChildAt).filter { it.alpha > .3f && it.contentDescription != null }.groupBy { it.contentDescription.toString() }.filter { it.value.size > 1 }; if (seen.isNotEmpty()) twice = seen.keys.first() }; true }; window.decorView.viewTreeObserver.addOnPreDrawListener(look) }
            act(step); settle(); act { window.decorView.viewTreeObserver.removeOnPreDrawListener(look) }; assertEquals("$name showed a control twice", "", twice)
            for (get in listOf<(Pair<Double, Double>) -> Double>({ it.first }, { it.second })) { val way = path.map(get); val whole = way.last() - way.first(); val give = kotlin.math.abs(whole) * .025 + 1.5; var far = 0.0; for (x in way) { val d = if (whole >= 0) x - way.first() else way.first() - x; assertTrue("$name: the pen stepped back ${far - d}", d >= far - give); far = maxOf(far, d) } }
        }
    }
    /** Taken hold of halfway it is under the finger from where it is. It used to finish its move first. */
    @Test fun aMovingToolbarIsTakenFromWhereItIs() = launch {
        settle(); lateinit var before: Pair<Double, Double>; lateinit var after: Pair<Double, Double>; var home = 0.0 to 0.0; val taken = java.util.concurrent.CountDownLatch(1)
        // In the frame in which the pen is truly on its way, on a slow computer too.
        act { val start = (shelf as Palette).pen; lateinit var look: android.view.ViewTreeObserver.OnPreDrawListener; look = android.view.ViewTreeObserver.OnPreDrawListener { val bar = shelf as Palette; if (taken.count > 0 && !bar.settled && kotlin.math.hypot(bar.pen.first - start.first, bar.pen.second - start.second) > 40) { window.decorView.viewTreeObserver.removeOnPreDrawListener(look); before = bar.pen; val g = bar.findViewWithTag<View>("grip") ?: bar; val t = SystemClock.uptimeMillis(); val p = IntArray(2); g.getLocationOnScreen(p)
            // Real screen coordinates, as a finger has them. No time passes in between, so any other change of place is a jump.
            fun send(a: Int, dx: Float) { val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, p[0] + 10f + dx, p[1] + 10f, 0); e.offsetLocation(-p[0].toFloat(), -p[1].toFloat()); g.dispatchTouchEvent(e); e.recycle() }
            send(MotionEvent.ACTION_DOWN, 0f); send(MotionEvent.ACTION_MOVE, 60f); val held = bar.pen; assertEquals("It jumped when it was taken", before.first, held.first, .5); assertEquals(before.second, held.second, .5); send(MotionEvent.ACTION_MOVE, 85f); after = bar.pen; send(MotionEvent.ACTION_CANCEL, 85f); taken.countDown() }; true }; window.decorView.viewTreeObserver.addOnPreDrawListener(look); setDock("left") }
        assertTrue(taken.await(5, java.util.concurrent.TimeUnit.SECONDS)); assertEquals("It follows the finger", 25.0, after.first - before.first, 1.0); settle(); act { home = (shelf as Palette).pen; assertTrue(collapsed || shelf!!.height > shelf!!.width) }; assertTrue(home.first < before.first)
    }
    /** Turned round, it goes on a little the way it went before it comes back. Its speed is never thrown away. */
    @Test fun turnedRoundItKeepsItsSpeed() = launch {
        settle(); var wide = 0.0; act { wide = shelf!!.width.toDouble() }; val path = ArrayList<Double>(); var turn = -1; lateinit var look: android.view.ViewTreeObserver.OnPreDrawListener
        act { look = android.view.ViewTreeObserver.OnPreDrawListener { (shelf as? Palette)?.let { bar -> path += bar.drawn.width().toDouble(); if (turn < 0 && path.size > 2 && path.last() < path.first() * .7) { turn = path.size - 1; window.decorView.post { minimize(false) } } }; true }; window.decorView.viewTreeObserver.addOnPreDrawListener(look); minimize(true) }
        settle(); act { window.decorView.viewTreeObserver.removeOnPreDrawListener(look) }; assertTrue("it was turned", turn > 0 && turn + 2 < path.size); assertTrue("the next frame goes on closing: ${path.subList(turn - 1, turn + 3)}", path[turn + 1] < path[turn] + .01); assertEquals(wide, path.last(), 2.0)
    }

    @Test fun anInterruptedTransitionContinuesFromWhereItIs() = launch {
        settle()
        var home = emptyList<Int>(); act { home = shelf!!.let { listOf(it.left, it.top, it.right, it.bottom) } }
        val seen = watch {
            act { minimize(true) }
            SystemClock.sleep(90)
            act { minimize(false) }
        }
        val steps = moving(seen)
        val whole = seen.maxOf { it.right - it.left } - seen.minOf { it.right - it.left }
        assertTrue("turned back after ${steps.size} moves", steps.size >= 6 && whole > 0)
        act { assertFalse(collapsed); assertTrue(shelf!!.width > shelf!!.height) }
        // It must not jump to the circle first, nor end away from where it began.
        assertEquals(home, seen.last().place.toList())
        var circle = 0
        act { circle = shelf!!.height / 2 }
        assertTrue(seen.minOf { it.right - it.left } > circle)
    }

    @Test fun animationsTurnedOffSwitchStatesInOneFrame() {
        fun scale(value: String) {
            ins.uiAutomation.executeShellCommand("settings put global animator_duration_scale $value").close()
            SystemClock.sleep(300)
        }
        try {
            scale("0")
            launch {
                settle()
                for ((name, step) in journeys.take(6)) {
                    fun here(): List<Int> { var at = listOf<Int>(); act { shelf!!.run { at = listOf(left, top, right, bottom) } }; return at }
                    val start = here()
                    val drawn = watch { act(step) }.map { it.place }.distinct()
                    val end = here()
                    assertNotEquals(name, start, end)
                    assertTrue("$name drew $drawn", drawn.isNotEmpty() && drawn.all { it == start || it == end })
                }
            }
        } finally { scale("1") }
    }

    @Test fun pullingAToolAwayFromTheDockMovesThePaletteAndTapsStillChoose() = launch {
        settle()
        var before = 0
        act { before = settings.preset.hashCode() }
        for ((from, to) in listOf("left" to XY(.5f, .9f), "right" to XY(.5f, .9f), "bottom" to XY(.04f, .5f))) {
            act { setDock(from) }
            settle()
            // The agreed shelf has its inks behind the one in use. Pull whichever is there.
            val swatch = control(ink("color2"))
            drag(swatch, position(to.x, to.y) { panel })
            act {
                assertEquals(if (from == "bottom") "left" else "bottom", prefs.getString(dockKey(), null))
                assertEquals("pulling $from chose a color", before, settings.preset.hashCode())
                assertFalse(collapsed)
                assertTrue(doc.strokes.isEmpty())
            }
        }
        // From the ink along the rail it is pulled home again and chooses nothing.
        drag(control(ink("color0")), control("eraser"))
        act {
            assertEquals("left", prefs.getString(dockKey(), null))
            assertEquals(before, settings.preset.hashCode())
            assertNull("sliding opened no popover", inspector); assertNull(quickInks)
        }
        if (ink("color2") == "colors") {
            drag(control("colors"))
            await("the quick inks") { quickInks?.open == true }; settle()
            drag(position { quickInks!!.findViewWithTag<View>("color2") })
            act { assertNull("a choice closes them", quickInks) }
        } else drag(control("color2"))
        act { assertNotEquals(before, settings.preset.hashCode()) }
    }

    private fun ink(tag: String): String {
        var folded = false
        act { folded = shelf!!.findViewWithTag<View>(tag) == null && shelf!!.findViewWithTag<View>("colors") != null }
        return if (folded) "colors" else tag
    }

    @Test fun everyToolIsDrawnWhileItFadesIn() = launch {
        settle()
        val tools = listOf<Any>("favorite0", "favorite2", "eraser", "favorite1")
        for (dock in listOf("bottom", "left", "right")) {
            act { setDock(dock); minimize(true) }
            settle()
            val drawn = mutableMapOf<Any, Int>()
            var blank: String? = null
            lateinit var host: DeskFixtureActivity
            val record = android.view.ViewTreeObserver.OnPreDrawListener {
                val palette = host.shelf as Palette
                if (!palette.settled) for (tool in tools) {
                    val view = palette.findViewWithTag<View>(tool) ?: continue
                    if (view.alpha < .4f || view.width < 8 || view.height < 8) continue
                    val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                    view.draw(android.graphics.Canvas(image))
                    val pixels = IntArray(image.width * image.height)
                    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                    if (pixels.count { android.graphics.Color.alpha(it) > 120 } < 40) blank = "$tool on $dock at alpha ${view.alpha}"
                    drawn[tool] = (drawn[tool] ?: 0) + 1
                }
                true
            }
            act { host = this; window.decorView.viewTreeObserver.addOnPreDrawListener(record); minimize(false) }
            settle()
            act { window.decorView.viewTreeObserver.removeOnPreDrawListener(record) }
            assertNull("Blank while visible: $blank", blank)
            assertEquals("tools seen on $dock", tools.toSet(), drawn.keys)
        }
    }

    @Test fun tappingAToolBeforeItCanBeSeenDoesNothing() = launch {
        settle()
        act { setDock("left"); minimize(true) }
        settle()
        var tapped = 0
        // The moment is a few frames long, so it is looked for on every frame the toolbar draws while it arrives.
        lateinit var look: android.view.ViewTreeObserver.OnPreDrawListener
        act {
            look = android.view.ViewTreeObserver.OnPreDrawListener {
                val bar = shelf as? Palette
                if (bar != null && !bar.settled && tapped == 0) (0 until bar.childCount).map(bar::getChildAt).firstOrNull {
                    it.isEnabled && it.isClickable && it.alpha < .3f &&
                        it.alpha > 0f && (it.x + it.width / 2).toInt() in 1 until bar.width && (it.y + it.height / 2).toInt() in 1 until bar.height
                }?.let { hidden ->
                    tapped++
                    val start = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, hidden.x + hidden.width / 2f, hidden.y + hidden.height / 2f, 0)
                        try { assertTrue(bar.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                }
                true
            }
            window.decorView.viewTreeObserver.addOnPreDrawListener(look)
            minimize(false)
        }
        settle()
        // A busy machine can skip every one of those frames. Then there was nothing to tap, and it arrives again.
        for (again in 1..12) { if (tapped > 0) break; act { minimize(true) }; settle(); act { minimize(false) }; settle() }
        act { window.decorView.viewTreeObserver.removeOnPreDrawListener(look) }
        assertEquals("no tool was tapped while arriving", 1, tapped)
        settle()
        act {
            assertTrue("a menu opened", sheet.hasWindowFocus() && inspector == null)
            assertTrue(doc.strokes.isEmpty())
        }
    }

    @Test fun controlsNeverOverlapInAnyDockOrOrientation() {
        fun shell(command: String) = ins.uiAutomation.executeShellCommand(command).use { it.fileDescriptor; SystemClock.sleep(1500) }
        val tags = (0..5).map { "color$it" } + listOf("colors", "grip", "Insert", "Writing tools", "Undo", "Redo", "favorite0", "favorite1", "favorite2", "eraser", "text")
        try {
            for (size in listOf("1200x1920", "960x1200", "1920x1200")) {
                shell("wm size $size")
                launch {
                    for (dock in listOf("left", "right", "bottom", "top")) {
                        act { setDock(dock) }
                        settle()
                        act {
                            val bar = shelf as Palette
                            val found = tags.mapNotNull { tag ->
                                bar.findViewWithTag<View>(tag)?.let { tag to RectF(it.left + 1f, it.top + 1f, it.right - 1f, it.bottom - 1f) }
                            }
                            // Four tools, the ink and the grip. The larger shelf has everything.
                            val least = if (comfortable) 10 else 6
                            assertTrue("$size $dock has ${found.size} controls", found.size >= least)
                            for ((a, first) in found) {
                                assertTrue("$a leaves the palette on $size $dock", first.left >= -1 && first.top >= -1 &&
                                    first.right <= bar.width + 1 && first.bottom <= bar.height + 1)
                                for ((b, second) in found) if (a < b)
                                    assertFalse("$a covers $b on $size $dock", RectF.intersects(first, second))
                            }
                        }
                    }
                }
            }
        } finally { shell("wm size reset") }
    }
}
