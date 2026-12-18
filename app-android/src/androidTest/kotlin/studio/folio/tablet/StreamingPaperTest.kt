package studio.folio.tablet

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import android.widget.FrameLayout
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.Kind
import folio.Sample
import folio.Store
import folio.Stroke
import folio.uid
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/** Synthetic local text updates and stylus events only. FrameMetrics measures the editor window. */
class StreamingPaperTest {
    private val pages = 120
    private val chunks = 64

    private fun makePaper(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
        val pdf=PdfDocument()
        try {
            for (n in 1..pages) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(612, 792, n).create())
                page.canvas.drawText("Local test paper · page $n", 36f, 56f, paint)
                for (row in 1..24) {
                    val y = 60f + row * 28f
                    page.canvas.drawLine(36f, y, 576f, y, paint)
                }
                pdf.finishPage(page)
            }
            pdf.writeTo(bytes)
        } finally { pdf.close() }
        return bytes.toByteArray()
    }

    private fun stylus(sheet: InkPage, start: Long, index: Int) {
        val action = when (index) {
            0 -> MotionEvent.ACTION_DOWN
            chunks - 1 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_MOVE
        }
        val pen = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val position = MotionEvent.PointerCoords().apply {
            x = sheet.width * (.38f + .22f * index / (chunks - 1))
            y = sheet.height * (.42f + .035f * sin(index * .25f))
            pressure = .65f
        }
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(pen),
            arrayOf(position), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun lastPageRetainsInkDuringLocalTextUpdates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = uid()
        val profile = "test-$id"
        val bytes = makePaper()
        val original = Store(File(context.filesDir, profile)).use { store ->
            val hash = bytes.inputStream().use { store.putBlob(it) }
            store.blob(hash).openPaper().use { assertEquals(pages, it.pageCount) }
            val mark = Stroke(page = pages - 1, samples = listOf(Sample(52f, 90f), Sample(120f, 90f, 40)))
            store.save(Doc(title = "Local streaming fixture", kind = Kind.PDF, localOnly = true,
                pdfHash = hash, pages = pages, strokes = listOf(mark))).doc
        }
        context.getSharedPreferences("folio-$profile", Context.MODE_PRIVATE).edit {
            putString("last", original.id)
            putInt("page.${original.id}", pages - 1)
            putBoolean("autoHide", false)
        }
        val intent = Intent(context, DeskFixtureActivity::class.java)
            .putExtra("fixture", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { scenario ->
            fun await(label: String, condition: (DeskFixtureActivity) -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 30_000
                do {
                    var ready = false
                    scenario.onActivity { ready = condition(it) }
                    if (ready) return
                    SystemClock.sleep(50)
                } while (SystemClock.uptimeMillis() < deadline)
                fail("Timed out waiting for $label")
            }
            await("PDF and overlay palette") {
                it.status != null && it.page == pages - 1 && it.paperReady && it.sheet.pdf != null &&
                    it.sheet.isLaidOut && it.shelf?.isLaidOut == true && it.sheet.hasWindowFocus()
            }
            val timings = mutableListOf<Long>()
            var droppedReports = 0
            val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
                val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                if (duration > 0) timings.add(duration)
                droppedReports += dropped
            }
            val finished = CountDownLatch(1)
            var failure: Throwable? = null
            var updates = 0
            lateinit var viewport: android.graphics.RectF
            scenario.onActivity { host ->
                assertEquals(original, host.doc)
                assertTrue(host.shelf is Palette && host.shelf!!.isShown && !host.collapsed)
                assertTrue(host.directAI.choices().isEmpty())
                viewport = host.sheet.visibleBox()
                val output = host.label("Local text fixture\n", 14).apply {
                    background = host.round(host.colors.surface, 10)
                    setPadding(host.dp(8), host.dp(8), host.dp(8), host.dp(8))
                }
                host.panel.addView(output, FrameLayout.LayoutParams(host.panel.width / 4, host.panel.height / 3,
                    Gravity.END or Gravity.CENTER_VERTICAL))
                host.window.addOnFrameMetricsAvailableListener(listener, host.main)
                var start = 0L
                val tick = object : Runnable {
                    override fun run() {
                        try {
                            if (updates == 0) start = SystemClock.uptimeMillis()
                            stylus(host.sheet, start, updates)
                            if (updates < chunks - 1) check(host.sheet.writingStroke)
                            output.append(" $updates")
                            updates++
                            if (updates < chunks) output.postOnAnimation(this)
                            else output.postOnAnimation { finished.countDown() }
                        } catch (error: Throwable) {
                            failure = error
                            finished.countDown()
                        }
                    }
                }
                output.postOnAnimation(tick)
            }
            try {
                assertTrue("Local text updates stalled", finished.await(30, TimeUnit.SECONDS))
                failure?.let { throw it }
                assertEquals(chunks, updates)
            } finally {
                scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
            }
            assertTrue("No window frame timings collected", timings.isNotEmpty())
            timings.sort()
            Log.i("FolioFixture", "local_text_pdf pages=$pages chunks=$updates frames=${timings.size} " +
                "p50_ns=${timings[(timings.size - 1) / 2]} p95_ns=${timings[(timings.size * 95 - 1) / 100]} " +
                "max_ns=${timings.last()} dropped_metric_reports=$droppedReports")
            await("committed ink") {
                it.doc.strokes.size == 2 && it.status?.contentDescription?.startsWith("Saved") == true
            }
            lateinit var saved: Doc
            lateinit var store: Store
            scenario.onActivity { host ->
                assertEquals(pages - 1, host.page)
                assertEquals(viewport, host.sheet.visibleBox())
                assertTrue(host.shelf!!.isShown && !host.collapsed)
                saved = host.doc
                store = host.store
                val added = saved.strokes.last()
                assertEquals(pages - 1, added.page)
                assertTrue(added.samples.size > 1)
                assertEquals(original, saved.copy(strokes = saved.strokes.dropLast(1)))
            }
            assertEquals(saved, store.get(original.id))
            assertArrayEquals(bytes, store.blob(requireNotNull(original.pdfHash)).readBytes())
        }
    }
}
