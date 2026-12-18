package studio.folio.tablet

import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PageToolsTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun editsKeepPageDataAndDuplicateGroupsIndependent() {
        val mark = Stroke(page = 1, group = uid(), transcript = "ఆలోచన", link = "folio://doc/other",
            samples = listOf(Sample(42f, 68f, 1, .6f, .8f, .4f)))
        // Page edits need the sheets' names; a saved document gets them from `Store.pageIds`.
        val note = Doc(pages = 3, bookmarks = listOf(1), pageText = listOf("a", "b", "c"),
            strokes = listOf(mark, mark.copy(id = uid())), pageIds = listOf("p0", "p1", "p2"))
        assertTrue(runCatching { note.copy(pageIds = emptyList()).changePages(PageEdit.MOVE, 1, 2) }.isFailure)
        val moved = note.changePages(PageEdit.MOVE, 1, 2)
        assertEquals(listOf("p0", "p2", "p1"), moved.pageIds)
        assertEquals(listOf(2), moved.bookmarks)
        assertEquals(listOf("a", "c", "b"), moved.pageText)
        assertEquals(mark.copy(page = 2), moved.strokes.first())
        val inserted = moved.changePages(PageEdit.INSERT, 2, 1)
        assertEquals(listOf("a", "", "c", "b"), inserted.pageText)
        assertTrue(inserted.pageIds[1] !in note.pageIds)
        assertEquals(moved, inserted.changePages(PageEdit.DELETE, 1))
        val dupe = moved.changePages(PageEdit.DUPLICATE, 2)
        assertEquals(listOf(2, 3), dupe.bookmarks)
        assertEquals(4, dupe.pageIds.toSet().size)
        val copies = dupe.strokes.filter { it.page == 3 }
        val copied = copies.first()
        assertNotEquals(mark.group, copied.group)
        assertEquals(copied.group, copies.last().group)
        assertEquals(4, dupe.strokes.map { it.id }.distinct().size)
        assertEquals(mark, copied.copy(group = mark.group, id = mark.id, page = mark.page))
        assertEquals(moved, dupe.changePages(PageEdit.DELETE, 3))
        assertTrue(runCatching { Doc().changePages(PageEdit.DELETE, 0) }.isFailure)
        assertTrue(runCatching { note.copy(kind = Kind.PDF).changePages(PageEdit.MOVE, 0, 1) }.isFailure)
    }

    @Test fun rangeCopyReopensWithOriginalInkAndChosenBackground() {
        val dot = Stroke(page = 1, color = Color.RED, width = 92f, dx = 28f, samples = listOf(Sample(356f, 512f)))
        val source = Doc(pages = 3, strokes = listOf(dot))
        val paper = PenSettings().apply { paperTone = PaperTone.DARK }
        val image = pagePreview(null, source, 1, paper)
        assertEquals(Color.RED, image.getPixel(image.width / 2, image.height / 2))
        val output = File.createTempFile("range", ".pdf", cache)
        try {
            for (range in listOf(1..1, 1..2, 0..2)) {
                output.outputStream().use { flatten(null, source, it, range, paper) }
                output.openPaper().use { pdf ->
                    assertEquals(range.count(), pdf.pageCount)
                    for (i in range) pdf.openPage(i - range.first).use { page ->
                        val preview = page.thumbnail()
                        val center = preview.getPixel(preview.width / 2, preview.height / 2)
                        assertTrue(Color.red(preview.getPixel(20, 20)) < 60)
                        assertEquals(i == 1, Color.red(center) > 240 && Color.green(center) < 10)
                    }
                }
            }
        } finally { output.delete() }
    }

    // A 240 × 360 page turned clockwise. A blue rectangle centered at
    // (60, 90) in PDF space sits at the top left quarter of the display.
    private fun rotatedPdf(): ByteArray {
        val commands = "0 0 1 rg 30 60 60 60 re f\n"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 240 360] /Rotate 90 /Resources << >> /Contents 4 0 R >>",
            "<< /Length ${commands.length} >>\nstream\n${commands}endstream"
        )
        return buildString {
            append("%PDF-1.4\n")
            val offsets = objects.mapIndexed { i, body ->
                val offset = length
                append("${i + 1} 0 obj\n$body\nendobj\n")
                offset
            }
            val start = length
            append("xref\n0 5\n0000000000 65535 f \n")
            for (offset in offsets) append("${offset.toString().padStart(10, '0')} 00000 n \n")
            append("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n$start\n%%EOF\n")
        }.toByteArray()
    }

    @Test fun rotatedOriginalUnchangedAndInkAlignedOnReopenedCopy() {
        val original = File.createTempFile("rotated", ".pdf", cache)
        val output = File.createTempFile("annotated", ".pdf", cache)
        try {
            val bytes = rotatedPdf()
            original.writeBytes(bytes)
            val source = Doc(kind = Kind.PDF, strokes = listOf(
                Stroke(color = Color.RED, width = 42f, samples = listOf(Sample(192f, 128f)))))
            output.outputStream().use { flatten(original, source, it) }
            assertArrayEquals(bytes, original.readBytes())
            output.openPaper().use { pdf ->
                pdf.openPage(0).use { page ->
                    assertEquals(360, page.width)
                    assertEquals(240, page.height)
                    val image = page.thumbnail()
                    val x = image.width / 4
                    val y = image.height / 4
                    assertTrue(Color.red(image.getPixel(x, y)) > 240)
                    assertTrue(Color.blue(image.getPixel(x, y)) < 10)
                    assertTrue(Color.blue(image.getPixel(x + 9, y)) > 240)
                    assertTrue(Color.red(image.getPixel(x + 9, y)) < 10)
                }
            }
        } finally {
            original.delete()
            output.delete()
        }
    }
}
