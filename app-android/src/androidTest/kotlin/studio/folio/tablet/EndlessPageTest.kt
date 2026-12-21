package studio.folio.tablet

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** A handwritten note has no bottom: the pen keeps writing, the paper is always there, and printing cuts between lines. */
internal class EndlessPageTest : WindowWalk() {
    private fun Walk.line(y: Float) = pen(listOf((0..24).map { i -> (90f + i * 12f) to (y + if (i % 2 == 0) 0f else 14f) }))
    /** Brings a place on the page under the pen, as a finger would by scrolling. */
    private fun Walk.look(y: Float) { on { sheet.focus(android.graphics.RectF(0f, y - 200f, PAGE_WIDTH, y + 200f)) }; ins.waitForIdleSync() }

    @Test fun writingGoesOnPastTheOldEdgeAndComesBack() = walk {
        var ready = false; on { work({ store.save(Doc(title = "Long", project = "Test")).doc }) { open(it); ready = true } }; until("a blank note") { ready && sheet.isLaidOut && doc.title == "Long" }
        assertTrue("blank paper below the screen", on { sheet.paperHeight } > on { sheet.visibleBox().bottom })
        val places = (0..12).map { 300f + it * 420f } // Ends five sheets down.
        for ((i, y) in places.withIndex()) { look(y); line(y); until("line $i") { doc.strokes.size == i + 1 }; assertTrue("no room under line $i", on { sheet.paperHeight } >= y + 1400f) }
        val ink = on { doc.strokes }; ink.zip(places).forEach { (s, y) -> assertEquals("written where the pen was", y, s.samples.first().y * s.scale + s.dy, 6f) }
        assertEquals("still one page", 1, on { doc.pages }); snap("z1-far-down")
        // Undo takes back the ink, and the paper under the hand stays.
        val tall = on { sheet.paperHeight }; tap("Undo"); until("undone") { doc.strokes.size == places.size - 1 }; assertEquals(tall, on { sheet.paperHeight }, .01f); tap("Redo"); until("again") { doc.strokes.size == places.size }
        // Opened again, everything is there and can be reached.
        val id = on { doc.id }; var other = false; on { work({ store.save(Doc(title = "Other")).doc }) { open(it); other = true } }; until("another note") { other && doc.title == "Other" }
        var back = false; on { work({ store.get(id)!! }) { open(it); back = true } }; until("the long note") { back && doc.id == id }; assertEquals(ink.map { it.id }, on { doc.strokes.map { it.id } }); assertTrue(on { sheet.paperHeight } > places.last())
        // Saved as a PDF it is ordinary sheets, and every line is whole on one of them.
        val file = File(ins.targetContext.cacheDir, "long.pdf"); val value = on { doc }; file.outputStream().use { flatten(null, value, it) }
        PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf -> assertEquals(value.sheets(0).size, pdf.pageCount); assertTrue(pdf.pageCount >= 5); pdf.openPage(0).use { assertEquals(1024, it.height) } }
        file.delete()
    }

    @Test fun aNotebookThatWasDividedIntoPagesKeepsThem() = walk {
        var ready = false; on { work({ store.save(Doc(title = "Paged", pages = 3, strokes = Hand.write("page one", 80f, 200f, 1.5f, "p"))).doc }) { open(it); ready = true } }; until("the notebook") { ready && doc.title == "Paged" }
        assertEquals(PAGE_HEIGHT, on { sheet.paperHeight }, .01f); on { gotoPage(2) }; until("page three") { page == 2 }; assertEquals(PAGE_HEIGHT, on { sheet.paperHeight }, .01f)
    }
}
