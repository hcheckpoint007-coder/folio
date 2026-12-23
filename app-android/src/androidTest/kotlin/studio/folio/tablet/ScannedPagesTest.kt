package studio.folio.tablet

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/** Scanned pages read by the real recognizer inside the app, on generated pictures. No network, never a person's library. */
class ScannedPagesTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val sentence = "Retrieval practice strengthens memory"

    private fun words(text: String, x: Float, y: Float, size: Float = 40f): (Canvas) -> Unit =
        { it.drawText(text, x, y, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = size }) }

    /** A PDF whose pages hold only a picture, as a scanner makes it: 1240 by 1754 dots on an A4 page. */
    private fun scan(vararg pages: List<(Canvas) -> Unit>): InputStream {
        val pdf = PdfDocument(); val images = ArrayList<Bitmap>()
        pages.forEachIndexed { i, marks ->
            val image = createBitmap(1240, 1754).also { it.eraseColor(Color.WHITE); val c = Canvas(it); marks.forEach { m -> m(c) }; images += it }
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
            page.canvas.drawBitmap(image, null, android.graphics.Rect(0, 0, 595, 842), Paint(Paint.FILTER_BITMAP_FLAG)); pdf.finishPage(page)
        }
        return ByteArrayOutputStream().also { pdf.writeTo(it); pdf.close(); images.forEach(Bitmap::recycle) }.toByteArray().inputStream()
    }

    private fun withEditor(block: (ActivityScenario<DeskFixtureActivity>) -> Unit) = ActivityScenario.launch<DeskFixtureActivity>(
        Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { run ->
        await(run, "the editor") { it.status != null }
        try { block(run) } finally { run.onActivity { it.scans.forget() } }
    }
    private fun await(run: ActivityScenario<DeskFixtureActivity>, what: String, seconds: Int = 60, test: (DeskFixtureActivity) -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1000
        var ok = false; var state = ""
        while (!ok && SystemClock.uptimeMillis() < end) { run.onActivity { ok = test(it); state = it.scans.state }; if (!ok) SystemClock.sleep(50) }
        assertTrue("Timed out waiting for $what; reader: $state", ok)
    }
    private fun read(vararg marks: (Canvas) -> Unit): PageWords {
        val file = File(context.cacheDir, "scan-${uid()}.pdf")
        try {
            scan(marks.toList()).use { i -> file.outputStream().use { i.copyTo(it) } }
            val image = ScannedPage.picture(file, 0)
            return ScannedPage.client(context).use { ScannedPage.read(it, image) }.also { image.recycle() }
        } finally { file.delete() }
    }

    @Test fun aPrintedPageIsReadAndEachLineKnowsItsPlace() {
        val (text, place) = read(words(sentence, 100f, 200f)).lines.single()
        assertEquals(sentence, text)
        assertEquals(100f / 1240, place.left, .02f)
        assertTrue("$place", place.top in .08f.. .12f && place.bottom in .10f.. .135f)
    }

    @Test fun smallPrintAndTwoColumnsStayReadableAndInOrder() {
        // 8 point print on A4 is about 17 dots high here.
        val left = listOf("The first column starts", "here and ends with this"); val right = listOf("The second column is", "read after the first one")
        val found = read(*(left.mapIndexed { i, s -> words(s, 120f, 300f + i * 24, 18f) } + right.mapIndexed { i, s -> words(s, 720f, 300f + i * 24, 18f) }).toTypedArray()).lines.map { it.first }
        assertEquals(left + right, found)
    }

    @Test fun aBlankPageHasNoWords() = assertTrue(read().lines.isEmpty())

    @Test fun readingIsOffUntilAskedForThenSearchOpensTheScannedPageAtTheWords() = withEditor { run ->
        run.onActivity { a ->
            assertFalse("Off by default", a.scans.enabled)
            val file = ScanReader.file(a, a.store.root.name)
            assertTrue(file.path.startsWith(a.noBackupFilesDir.path)); assertFalse(file.path.startsWith(a.store.root.path))
            val hash = a.store.putBlob(scan(emptyList(), listOf(words(sentence, 100f, 900f)), emptyList()))
            a.store.save(Doc(id = "scan", title = "Chapter four", kind = Kind.PDF, pdfHash = hash, pages = 3, pageText = listOf("", "", "Typed words of its own")))
            a.scans.start()
        }
        SystemClock.sleep(4000)
        run.onActivity { a -> assertEquals("Nothing is read while it is off", 0, a.scans.readings.count()); a.scans.turn(true) }
        await(run, "two pages read") { it.scans.readings.count() == 2 && it.scans.state == "Up to date" }
        run.onActivity { a ->
            val doc = a.store.get("scan")!!
            assertEquals("The document is not changed", listOf("", "", "Typed words of its own"), doc.pageText)
            assertEquals(setOf("scan"), a.scans.documents(searchTerms("retrieval memory")))
            assertTrue(a.scans.documents(searchTerms("retrieval elephants")).isEmpty())
            val entry = a.store.gallery(GalleryFilter("retrieval", recognized = a.scans.documents(searchTerms("retrieval")))).entries.single()
            assertEquals("scan", entry.id)
            val hit = a.scans.matches(doc, "retrieval").single()
            assertEquals(1, hit.page)
            a.open(doc, hit.page) { a.showScanned(hit) }
        }
        await(run, "the line marked on page 2") { it.doc.id == "scan" && it.page == 1 && it.sheet.flash.isNotEmpty() }
        run.onActivity { a ->
            val r = a.sheet.flash.single()
            assertTrue("$r", r.top in .48f.. .52f && r.bottom in .505f.. .535f)
            a.scans.forget()
        }
        await(run, "everything forgotten") { it.scans.readings.count() == 0 && !it.scans.enabled }
    }

    /** Stands in for the recognizer and says when it is closed. */
    private class Reader : (File, Int) -> PageWords, AutoCloseable {
        val read = AtomicInteger(); val closed = AtomicInteger(); val early = AtomicInteger()
        @Volatile private var busy = false
        override fun invoke(file: File, page: Int): PageWords { busy = true; read.incrementAndGet(); busy = false; return PageWords(emptyList()) }
        override fun close() { if (busy) early.incrementAndGet(); closed.incrementAndGet() }
    }

    @Test fun theRecognizerIsClosedAfterEachRunAndNotBetweenPages() = withEditor { run ->
        val reader = Reader(); lateinit var scans: ScanReader
        fun paper(a: DeskFixtureActivity, id: String, pages: Int) {
            val hash = a.store.putBlob(scan(*Array(pages) { emptyList<(Canvas) -> Unit>() }))
            a.store.save(Doc(id = id, title = id, kind = Kind.PDF, pdfHash = hash, pages = pages, pageText = List(pages) { "" }))
        }
        run.onActivity { a ->
            paper(a, "first", 3)
            // Settings of its own, so that the reader of the app stays off and leaves these pages alone.
            val own = a.getSharedPreferences("scan-${uid()}", android.content.Context.MODE_PRIVATE)
            scans = ScanReader(a.applicationContext, a.store, ScanReader.readings(a, a.store.root.name), own, reader)
            scans.turn(true)
        }
        await(run, "the first run") { reader.closed.get() == 1 }
        assertEquals("Three pages, one recognizer", 3, reader.read.get())
        run.onActivity { a -> paper(a, "second", 2); scans.start() }
        await(run, "the second run") { reader.closed.get() == 2 }
        assertEquals(5, reader.read.get()); assertEquals("Closed while it read", 0, reader.early.get())
    }

    @Test fun aReaderThatWasClosedReadsAgain() {
        val file = File(context.cacheDir, "scan-${uid()}.pdf"); var made = 0
        val reader = PageReader { made++; ScannedPage.client(context) }
        try {
            scan(listOf(words(sentence, 100f, 200f))).use { i -> file.outputStream().use { i.copyTo(it) } }
            repeat(2) { assertEquals(sentence, reader(file, 0).lines.single().first) }
            assertEquals(1, made); reader.close()
            assertEquals(sentence, reader(file, 0).lines.single().first); assertEquals(2, made)
        } finally { reader.close(); file.delete() }
    }

    @Test fun aPageThatCannotBeReadIsNotRememberedAsEmptyAndDoesNotHoldUpTheRest() = withEditor { run ->
        run.onActivity { a ->
            val good = a.store.putBlob(scan(listOf(words(sentence, 100f, 200f)))); val bad = a.store.putBlob("not a pdf".byteInputStream())
            a.store.save(Doc(id = "good", title = "Good", kind = Kind.PDF, pdfHash = good, pages = 1, pageText = listOf("")))
            a.store.save(Doc(id = "bad", title = "Bad", kind = Kind.PDF, pdfHash = bad, pages = 1, pageText = listOf("")))
            a.scans.turn(true)
        }
        await(run, "the rest read") { it.scans.state == "1 page could not be read yet" }
        run.onActivity { a -> assertEquals(1, a.scans.readings.count()); assertEquals(setOf("good"), a.scans.documents(listOf("retrieval"))) }
    }
}
