package studio.folio.tablet

import android.graphics.Bitmap
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** The library shows handwriting near enough to recognise, and never leaves any out. */
internal class PreviewTest : WindowWalk() {
    private fun ink(x: Float, y: Float, order: Long = 1, wide: Float = 60f) = Stroke(id = "i$order", order = order, width = 5f, color = 0xff000000.toInt(), samples = (0..20).map { Sample(x + it * wide / 20, y + it % 2 * 6f, it * 8L) })
    /** How much of the picture is darker than its corner paper, and how far across it reaches. */
    private fun Bitmap.dark(): Pair<Int, Float> { var n = 0; var left = width; var right = 0; for (x in 0 until width) for (y in 0 until height) { val c = getPixel(x, y); if (android.graphics.Color.red(c) < 110 && android.graphics.Color.green(c) < 110) { n++; left = minOf(left, x); right = maxOf(right, x) } }; return n to (right - left).coerceAtLeast(0) / width.toFloat() }

    @Test fun inkIsSeenOnNotesPapersAndCanvases() = walk {
        fun shown(d: Doc) = on { preview(d, 0).dark() }
        val pdf = java.io.ByteArrayOutputStream().also { o -> android.graphics.pdf.PdfDocument().let { d -> d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, 1).create())); d.writeTo(o); d.close() } }.toByteArray()
        var hash = ""; on { work({ store.putBlob(pdf.inputStream()) }) { hash = it } }; until("the paper's file") { hash.isNotEmpty() }
        assertTrue("what a reader wrote on a paper", shown(Doc(kind = Kind.PDF, pdfHash = hash, strokes = listOf(ink(300f, 200f)))).first > 20)
        val small = shown(Doc(strokes = listOf(ink(500f, 700f)))); assertTrue("a few words low on the page fill a good part of it: ${small.second}", small.first > 20 && small.second > .12f)
        val full = shown(Doc(strokes = listOf(ink(20f, 60f, 1), ink(700f, 90f, 2)))); assertTrue("both ends of a full line", full.second > .8f)
        assertTrue("ink left of and above the beginning of a canvas", shown(Doc(kind = Kind.CANVAS, strokes = listOf(ink(-900f, -700f)))).first > 20)
        assertTrue("drawings very far apart", shown(Doc(kind = Kind.CANVAS, strokes = listOf(ink(-9000f, 9000f, 1), ink(9000f, -9000f, 2)))).first > 20)
        assertEquals("nothing written", 0, shown(Doc(kind = Kind.PDF, pdfHash = hash)).first)
    }
}
