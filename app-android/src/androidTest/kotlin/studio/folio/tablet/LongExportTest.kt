package studio.folio.tablet

import android.app.Activity
import android.content.Intent
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import folio.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch

/** What Android does when a picker closes. */
internal fun Activity.deliver(code: Int, uri: Uri) {
    Activity::class.java.getDeclaredMethod("onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java)
        .apply { isAccessible = true }.invoke(this, code, Activity.RESULT_OK, Intent().setData(uri))
}

/** A place in this app's own cache that is reached the way a picked file is. */
internal fun Activity.pickedFile(name: String): Pair<File, Uri> {
    val file = File(File(cacheDir, "selected").apply { mkdirs() }, name)
    return file to FileProvider.getUriForFile(this, "$packageName.selection", file)
}

/** A long PDF copy stays within its share of memory, and writing is saved while it is made. */
@RunWith(AndroidJUnit4::class)
internal class LongExportTest : WindowWalk() {
    /** Empty pages of 200 by 300 points. In a copy each takes 400 x 600 x 4 = 960,000 bytes. */
    private fun paper(pages: Int): File {
        val file = File.createTempFile("pages", ".pdf", ins.targetContext.cacheDir); val pdf = PdfDocument()
        try {
            repeat(pages) { i -> pdf.finishPage(pdf.startPage(PdfDocument.PageInfo.Builder(200, 300, i + 1).create())) }
            file.outputStream().use { pdf.writeTo(it) }
        } finally { pdf.close() }
        return file
    }

    @Test fun aRangeThatDoesNotFitIsRefusedBeforeAnythingIsWritten() {
        val file = paper(4); val source = Doc(kind = Kind.PDF, pages = 4)
        val copy = File.createTempFile("copy", ".pdf", ins.targetContext.cacheDir)
        try {
            val out = ByteArrayOutputStream()
            try { flatten(file, source, out, 1..3, room = 2_000_000); fail("Three pages do not fit") }
            catch (e: CopyTooLong) { assertEquals(1, e.first); assertEquals(2, e.fits) }
            assertEquals("Nothing was written", 0, out.size())
            copy.outputStream().use { flatten(file, source, it, 1..2, room = 2_000_000) }
            copy.openPaper().use { pdf -> assertEquals(2, pdf.pageCount) }
        } finally { file.delete(); copy.delete() }
    }

    @Test fun whatIsWrittenDuringAnExportIsSaved() = walk {
        val go = CountDownLatch(1); val begun = CountDownLatch(1)
        val (file, uri) = on { pickedFile("copy-${uid()}.pdf") }
        try {
            file.createNewFile()
            on { pendingOutput = { begun.countDown(); go.await(); it.write(1) }; deliver(EXPORT, uri) }
            until("the export runs") { begun.count == 0L }
            val stroke = Stroke(id = "during", samples = listOf(Sample(100f, 200f), Sample(180f, 220f)))
            on { edit(doc.copy(strokes = doc.strokes + stroke)) }
            until("the stroke on the disk") { store.get(doc.id)?.strokes?.any { it.id == "during" } == true }
            assertEquals("The export still waits", 1L, go.count)
            go.countDown()
            until("the export") { file.length() == 1L }
        } finally { go.countDown(); file.delete() }
    }
}
