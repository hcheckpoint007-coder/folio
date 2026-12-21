package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.Point
import folio.Tool
import folio.Sample
import folio.Stroke
import org.junit.Assert.*
import org.junit.Test

class InkRedrawTest {
    private fun dot(i: Int) = Stroke(id="s$i", order=i.toLong(), samples=listOf(Sample(40f+i,80f)))

    @Test fun undoRemovesFromVisibleLargeAndMultiCellBuckets() {
        val index = InkIndex()
        val view = RectF(0f, 0f, 512f, 512f)
        val first = dot(1)
        index.add(first)
        for (end in listOf(380f, 100_000f)) {
            val visible = index.visible(view)
            val tail = dot(2).copy(samples=listOf(Sample(10f,80f),Sample(end,80f)))
            index.add(tail)
            assertFalse(index.removeLast(first))
            assertEquals(listOf(first,tail),visible)
            assertTrue(index.removeLast(tail))
            assertSame(visible,index.visible(view))
            assertEquals(listOf(first),visible)
            assertTrue(index.visible(RectF(340f,70f,360f,90f)).isEmpty())
            assertEquals(listOf(first),index.visible(view))
        }
        val earlier = dot(0)
        index.add(earlier)
        assertEquals(listOf(earlier,first),index.visible(view))
        assertTrue(index.removeLast(earlier))
        assertEquals(listOf(first),index.visible(view))
    }

    @Test fun replacingSameIdAfterUndoRetiresCachedBlockBeforeRedraw() {
        val strokes = MutableList(128) { dot(it) }
        val cache = DryCache()
        val root = RenderNode("Ink block test")
        val view = RectF(0f,0f,512f,512f)
        root.setPosition(0,0,512,512)
        fun record(pending: Set<String>): Int {
            val canvas = root.beginRecording()
            return try { cache.draw(canvas, strokes, false, pending, view) }
                finally { root.endRecording() }
        }
        try {
            assertEquals(128,record(emptySet()))
            val last = strokes.removeAt(127)
            cache.trim()
            strokes.add(last.copy(dx=35f))
            // A pending mark must be absent even when the visible size has recovered.
            assertEquals(64,record(setOf(last.id)))
            assertEquals(128,record(emptySet()))
        } finally {
            cache.clear()
            root.discardDisplayList()
        }
    }

    @Test fun recentOutlinesMatchUncachedInkAfterEditsAndAppearanceSwitches() {
        val cache = DryCache()
        val mark = dot(0).copy(outlines=listOf(listOf(Point(4f,8f),Point(20f,12f),Point(4f,28f))))
        val changed = mark.copy(outlines=listOf(listOf(Point(4f,8f),Point(20f,12f),Point(28f,34f))))
        val oversize = mark.copy(outlines=listOf(List(1025) { mark.outlines[0][it % 3] }))
        val expected = createBitmap(96,96)
        val actual = createBitmap(96,96)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val path = Path()
        fun check(stroke: Stroke, index: Int, night: Boolean) {
            expected.eraseColor(0)
            actual.eraseColor(0)
            trace(Canvas(expected), stroke, paint, path, night)
            cache.drawRecent(Canvas(actual), index, stroke, night)
            assertTrue("Mismatch at $index, dark=$night", expected.sameAs(actual))
        }
        check(mark, 0, false)
        check(mark, 0, true)
        check(changed, 0, false)
        check(changed.copy(dx=6f, scale=1.5f), 64, true)
        check(mark, 0, false)
        check(oversize, 1, false)
        check(dot(1), 1, true)
        check(dot(2).copy(samples=listOf(Sample(6f,2f), Sample(42f,40f))), 2, false)
        cache.clear()
        check(mark, 0, true)
    }

    @Test fun brushReuseTracksAppearanceAndEveryPresetField() {
        val brushes = PageBrush()
        val base = Preset(Tool.FOUNTAIN,0xff202622.toInt(),2.4f)
        val day = brushes.get(base,false)
        assertSame(day, brushes.get(base.copy(),false))
        val dark = brushes.get(base,true)
        assertNotSame(day,dark)
        val blue = base.copy(color=0xff104eaa.toInt())
        val tinted = brushes.get(blue,true)
        assertNotSame(dark,tinted)
        val wide = blue.copy(width=4f)
        val thicker = brushes.get(wide,true)
        assertNotSame(tinted,thicker)
        assertNotSame(thicker, brushes.get(wide.copy(tool=Tool.HIGHLIGHTER),true))
    }

    @Test fun changedPrefixAndTranscriptCannotReuseIndex() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                val base = Doc(strokes = listOf(dot(1),dot(2)))
                val page = a.page
                page.show(base,0)
                val moved = base.strokes.first().copy(dx=5000f,transcript="reviewed")
                page.show(base.copy(strokes=listOf(moved)),0)
                assertTrue(page.contentDescription.contains("reviewed"))
                var selected = listOf<Stroke>()
                page.onSelection = { selected = it }
                assertTrue(page.execute(PageAction.SELECT))
                assertTrue(selected.isEmpty())
                page.show(base,0)
                assertFalse(page.contentDescription.contains("reviewed"))
                assertTrue(page.execute(PageAction.SELECT))
                assertEquals(base.strokes,selected)
            }
        }
    }

    /** Ink under the eraser fades before the pen is lifted, the note changes only then, and the effect leaves nothing behind. */
    @Test fun touchedInkFadesAtOnceThenDissolvesAndLeavesTheOtherInkAlone() {
        val folder = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "eraser").apply { mkdirs() }
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            fun word(id: String, y: Float, color: Int) = folio.Stroke(id = id, width = 4f, color = color, samples = (0..60).map {
                folio.Sample(180f + it * 6f, y + 34f * kotlin.math.sin(it / 3f), it * 8L) })
            fun shot(name: String): Bitmap {
                lateinit var b: Bitmap
                scenario.onActivity { a -> b = createBitmap(a.page.width, a.page.height); a.page.draw(Canvas(b)) }
                java.io.File(folder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return b
            }
            scenario.onActivity { a ->
                a.doc = a.doc.copy(strokes = listOf(word("a", 130f, 0xff14213d.toInt()), word("b", 260f, 0xffb23a48.toInt()), word("keep", 400f, 0xff14213d.toInt())))
                a.page.settings.mode = Mode.ERASE; a.page.show(a.doc, 0)
            }
            SystemClock.sleep(900)
            val before = shot("0-before")
            fun dark(b: Bitmap, from: Float, to: Float): Int {
                var n = 0
                for (y in (b.height * from).toInt() until (b.height * to).toInt() step 2) for (x in 0 until b.width step 2) { val c = b.getPixel(x, y); if (android.graphics.Color.alpha(c) > 0 && android.graphics.Color.green(c) < 90) n++ }
                return n
            }
            val start = SystemClock.uptimeMillis()
            fun send(action: Int, t: Float) = scenario.onActivity { a ->
                val from = a.page.screenPoint(300f, 80f); val to = a.page.screenPoint(340f, 320f)
                val p = MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS }
                val c = MotionEvent.PointerCoords().apply { x = from.x + (to.x - from.x) * t; y = from.y + (to.y - from.y) * t; pressure = .5f }
                val e = MotionEvent.obtain(start, start + (t * 300).toLong(), action, 1, arrayOf(p), arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, 0f); for (i in 1..20) send(MotionEvent.ACTION_MOVE, i / 20f)
            val during = shot("1-during")
            scenario.onActivity { a -> assertEquals("Nothing is erased before the pen is lifted", 3, a.doc.strokes.size) }
            send(MotionEvent.ACTION_UP, 1f)
            scenario.onActivity { a -> assertEquals(listOf("keep"), a.doc.strokes.map { it.id }) }
            for (i in 2..6) { shot("$i-after"); SystemClock.sleep(20) }
            SystemClock.sleep(1200)
            val after = shot("9-end"); val still = shot("9-still")
            assertTrue("The effect has ended", after.sameAs(still))
            val ink = dark(before, 0f, 1f)
            assertTrue("$ink", ink > 200)
            assertTrue("Two of three words look faded while the pen is down: $ink, ${dark(during, 0f, 1f)}", dark(during, 0f, 1f) < ink * .6f)
            assertTrue("The third stays", dark(after, 0f, 1f) > ink * .2f)
        }
    }

    @Test fun previewDisappearsOnCancellationWithoutChangingInk() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                val page = a.page
                val x = page.width/2f
                val y = page.height/2f
                val image = createBitmap(160,80)
                fun render(): Bitmap {
                    val canvas = Canvas(image)
                    canvas.translate(40f-x,40f-y)
                    page.draw(canvas)
                    return image
                }
                val before = render().copy(Bitmap.Config.ARGB_8888,false)
                val now = SystemClock.uptimeMillis()
                fun input(action: Int, offset: Int) {
                    val props = MotionEvent.PointerProperties().apply {
                        id = 12
                        toolType = MotionEvent.TOOL_TYPE_STYLUS
                    }
                    val pt = MotionEvent.PointerCoords().apply { this.x=x+offset; this.y=y+offset/4f }
                    val e = MotionEvent.obtain(now, now+offset, action, 1, arrayOf(props), arrayOf(pt),
                        0,0,1f,1f,0,0,InputDevice.SOURCE_STYLUS,0)
                    try {
                        if (action==MotionEvent.ACTION_HOVER_MOVE) page.onHoverEvent(e)
                        else page.dispatchTouchEvent(e)
                    } finally { e.recycle() }
                }
                input(MotionEvent.ACTION_HOVER_MOVE,0)
                assertFalse(before.sameAs(render()))
                page.cancel()
                assertTrue(before.sameAs(render()))
                for (mode in listOf(Mode.RULER, Mode.LASSO, Mode.CUT, Mode.ERASE, Mode.EXCERPT)) {
                    page.settings.mode = mode
                    val idle=render().copy(Bitmap.Config.ARGB_8888,false)
                    input(MotionEvent.ACTION_DOWN,0)
                    input(MotionEvent.ACTION_MOVE,64)
                    assertFalse(mode.name,idle.sameAs(render()))
                    input(MotionEvent.ACTION_CANCEL,65)
                    assertTrue(mode.name,idle.sameAs(render()))
                    assertTrue(a.doc.strokes.isEmpty())
                }
            }
        }
    }
}
