package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.transport.Endpoint
import folio.transport.Peer
import java.io.File
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class ExchangeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = File(context.cacheDir, "exchange-${uid()}")
    private val outgoing = File(context.filesDir, "tablet.folio")
    private val returned = File(context.filesDir, "return.folio")

    // Keep the original centerline sample alongside native Ink outlines, including
    // a 10-second pressure ramp and small transformed marks below the graph.
    private fun figures(store: Store) {
        val fixture = store.sample().strokes.toMutableList()
        fun mark(name: String, width: Float, points: List<Sample>) {
            val stroke = Stroke(id = name, order = fixture.size.toLong(), samples = points,
                width = width, tool = Tool.FOUNTAIN, dx = 30f, dy = 565f, scale = .8f).withOutline()
            assertTrue(stroke.outlines.isNotEmpty())
            fixture.add(stroke)
        }
        mark("ramp", 8f, List(1001) { i ->
            Sample(80f + i * .72f, 95f + 56f * sin(i * .02f), i * 10L, .04f + i * .00095f, .42f, .2f)
        })
        mark("dot", 4f, listOf(Sample(273f, 240f, 0L, .82f)))
        mark("cross-down", 3f, listOf(Sample(300f, 230f, 0L, .6f), Sample(342f, 275f, 80L, .7f)))
        mark("cross-up", 3f, listOf(Sample(300f, 275f, 0L, .6f), Sample(342f, 230f, 80L, .7f)))
        store.save(Doc(id = "tablet-figures", strokes = fixture))
        val bitmap = Bitmap.createBitmap(1536, 2048, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xfffffefa.toInt())
        canvas.scale(2f, 2f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val path = Path()
        fixture.forEach { trace(canvas, it, paint, path) }
        File(context.filesDir, "tablet-page.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }

    private fun send(page: InkPage, t: Long, action: Int, x: Float, y: Float, ms: Long) {
        val properties = MotionEvent.PointerProperties().apply {
            id = 4
            toolType = MotionEvent.TOOL_TYPE_STYLUS
        }
        val p = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = .25f + ms * .005f
            orientation = -.7f
            setAxisValue(MotionEvent.AXIS_TILT, .42f)
        }
        val event = MotionEvent.obtain(t, t + ms, action, 1, arrayOf(properties), arrayOf(p), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        if (action == MotionEvent.ACTION_MOVE) {
            p.x += 1f
            event.addBatch(t + ms + 1, arrayOf(p), 0)
        }
        try { page.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun send() {
        lateinit var original: Doc
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                val t = SystemClock.uptimeMillis() - 500
                val x = a.page.width / 2f
                val y = a.page.height / 3f
                send(a.page, t, MotionEvent.ACTION_DOWN, x, y, 0)
                send(a.page, t, MotionEvent.ACTION_CANCEL, x, y, 20)
                assertTrue(a.doc.strokes.isEmpty())
                send(a.page, t, MotionEvent.ACTION_DOWN, x - 85, y, 0)
                send(a.page, t, MotionEvent.ACTION_MOVE, x - 45, y + 40, 40)
                send(a.page, t, MotionEvent.ACTION_MOVE, x, y - 60, 80)
                send(a.page, t, MotionEvent.ACTION_UP, x + 85, y + 60, 120)
                original = a.doc
            }
            val stroke = original.strokes.single()
            assertEquals(listOf(0L, 40L, 41L, 80L, 81L, 120L), stroke.samples.map { it.ms })
            assertNotNull(stroke.samples.first().pressure)
            assertNotNull(stroke.samples.first().tilt)
            assertNotNull(stroke.samples.first().orientation)
            assertTrue(stroke.outlines.isNotEmpty())
            Store(profile).use { it.save(original) }
            Store(profile).use { store ->
                assertEquals(original, store.get(original.id))
                figures(store)
                outgoing.outputStream().use { store.exportArchive(it) }
                File(context.filesDir, "tablet.png").outputStream().use {
                    assertTrue(original.strokes.raster().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
    }

    @Test fun receive() {
        org.junit.Assume.assumeTrue(returned.exists() && outgoing.exists())
        Store(profile).use { store ->
            outgoing.inputStream().use { store.importArchive(it) }
            val first = requireNotNull(store.get("tablet-roundtrip"))
            val figures = requireNotNull(store.get("tablet-figures"))
            returned.inputStream().use { store.importArchive(it) }
            assertEquals(figures, store.get(figures.id))
            val next = requireNotNull(store.get(first.id))
            assertTrue(next.text.contains("Mac observation · preserve the denominator."))
            assertEquals(first.strokes, next.strokes)
            assertTrue(store.conflicts().isEmpty())
            val moved = next.copy(strokes = next.strokes.map { it.copy(dx = 73f) })
            store.save(moved, next)
            store.save(next, moved)
            assertEquals(next, store.get(first.id))
        }
    }

    @Test fun sampleSelection() {
        Store(profile).use { store ->
            store.sample()
            val paper = requireNotNull(store.get("sample-paper"))
            store.blob(requireNotNull(paper.pdfHash)).openPaper().use { reader ->
                assertEquals(2, reader.pageCount)
                reader.openPage(1).use { page ->
                    val selection = page.passage(paper, Rect(.105f, .326f, .710f, .335f))
                    assertEquals(1, selection.page)
                    assertEquals(paper.pdfHash, selection.hash)
                    assertTrue(selection.rects.isNotEmpty())
                    if (android.os.Build.VERSION.SDK_INT >= 35) {
                        assertTrue(page.readText().isNotBlank())
                        val query = paper.excerpts.last().quote.split(" ").first()
                        assertTrue(page.find(query).isNotEmpty())
                    }
                }
            }
        }
    }

    @Test fun selectCutReopen() {
        val dot = Stroke(samples = listOf(Sample(36f, 44f, 0, .33f))).withOutline()
        assertTrue(dot.outlines.isNotEmpty())
        val line = Stroke(width = 3f, samples = listOf(Sample(0f, 0f), Sample(200f, 0f, 200)),
            scale = 2f, dx = 100f, dy = 50f).withOutline()
        val fence = listOf(Point(290f, 20f), Point(300f, 20f), Point(300f, 70f), Point(290f, 70f))
        assertTrue(line.intersects(fence))
        assertFalse(dot.intersects(fence))
        val wipe = listOf(Point(295f, 20f), Point(295f, 80f))
        assertTrue(line.cut(wipe, 10f, false).isEmpty())
        val pieces = line.cut(wipe, 10f, true)
        assertEquals(2, pieces.size)
        assertTrue(pieces.first().bounds().right < pieces.last().bounds().left)
        assertEquals(line.id, pieces.first().id)
        val original = Doc(strokes = listOf(dot, line))
        val cut = original.copy(strokes = listOf(dot) + pieces)
        Store(profile).use {
            it.save(original)
            it.save(cut, original)
            it.save(original, cut)
        }
        Store(profile).use {
            assertEquals(original, it.get(original.id))
            assertEquals(cut, it.history(original.id)[1].doc)
            it.save(cut, original)
            assertEquals(cut, it.get(original.id))
        }
    }

    @Test fun workspace() {
        val launch = android.content.Intent(context, DeskFixtureActivity::class.java)
            .putExtra("fixture", uid()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        fun ActivityScenario<DeskFixtureActivity>.waitForSaved() {
            repeat(200) {
                var ready = false
                onActivity { a -> ready = a.status?.contentDescription?.startsWith("Saved") == true && a.panel.height > 0 }
                if (ready) return
                SystemClock.sleep(25)
            }
            fail("Local commit or startup timed out")
        }
        lateinit var expected: Doc
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { scenario ->
            scenario.waitForSaved()
            scenario.onActivity { a ->
                val t = SystemClock.uptimeMillis() - 200
                assertTrue(a.sheet.height > a.resources.displayMetrics.heightPixels / 3)
                val x = a.sheet.width / 2f
                val y = a.sheet.height / 2f
                send(a.sheet, t, MotionEvent.ACTION_DOWN, x, y, 0)
                send(a.sheet, t, MotionEvent.ACTION_UP, x + 44, y + 30, 70)
                assertEquals(1, a.doc.strokes.size)
                a.undo()
                assertTrue(a.doc.strokes.isEmpty())
                a.undo(true)
                assertEquals(1, a.doc.strokes.size)
                a.toggleText()
                a.editor!!.setText("లెక్క\n\n# Observation\n\n`x = 6 / 4`")
                a.flush()
                expected = a.doc
            }
            scenario.waitForSaved()
        }
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { scenario ->
            scenario.waitForSaved()
            scenario.onActivity { a ->
                assertEquals(expected, a.doc)
                assertEquals(expected.text, a.editor!!.text.toString())
                a.toggleText()
                assertEquals(expected.strokes.single(), a.doc.strokes.single())
            }
        }
    }

    @Test fun pairedSync() {
        val fixture = File(context.filesDir, "fixture-invite")
        org.junit.Assume.assumeTrue(fixture.exists())
        try {
            val paired = Peer(Endpoint.parse(fixture.readText())).use { it.pair() }
            Store(profile).use { store ->
                store.save(Doc(id = "tablet-only", text = "Offline observation"))
                store.sample()
                val paper = requireNotNull(store.get("sample-paper"))
                val dissent = "A quiet interval changes the denominator"
                val stroke = Stroke(
                    id = "tablet-dissent", page = 1, tool = Tool.FOUNTAIN, width = 2.5f,
                    transcript = dissent, order = 1,
                    samples = listOf(
                        Sample(80f, 355f, 0, .3f), Sample(223f, 356f, 80, .84f),
                        Sample(456f, 354f, 180, .52f)
                    )
                ).withOutline()
                assertTrue(stroke.outlines.isNotEmpty())
                val annotated = paper.copy(strokes = paper.strokes + stroke,
                    excerpts = paper.excerpts.map { if (it.id == "sample-counter") it.copy(comment = dissent) else it })
                store.save(annotated, paper)
                Peer(paired).use { it.sync(store) }
                assertEquals("Mac paragraph", store.get("mac-only")?.text)
                val restored = requireNotNull(store.get("sample-paper"))
                assertEquals(stroke, restored.strokes.single { it.id == stroke.id })
                assertEquals(dissent, restored.excerpts.single { it.id == "sample-counter" }.comment)
                assertTrue(requireNotNull(store.get("sample-draft")).text.endsWith("A longer interval halves the rate."))
                assertTrue(store.conflicts().isEmpty())
                val model = InstrumentationRegistry.getArguments().getString("localModel")
                if (model != null) {
                    val request = folio.assistant.Request(
                        "Six visits in four minutes.", "Reply with just the number of visits.",
                        folio.assistant.Provider.OLLAMA, model, maxTokens = 256
                    )
                    val answer = Peer(paired).use { it.ask(request) {} }
                    assertTrue(answer.text.isNotBlank())
                }
            }
        } finally {
            fixture.delete()
        }
    }
}
