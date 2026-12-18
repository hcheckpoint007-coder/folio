package studio.folio.desktop

import folio.*
import kotlin.math.*
import kotlin.test.*
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import org.junit.Assume.assumeTrue
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject

/** Android fixture -> desktop renderer + text component -> independent fresh profile. */
class ExchangeTest {
    private fun verifyPage(doc: Doc, dir: File) {
        assertEquals(1001, doc.strokes.single { it.id == "ramp" }.samples.size)
        val android = ImageIO.read(File(dir,"tablet-page.png"))
        val desktop = loadPage(doc,0,null).raster(emptyList())
        ImageIO.write(desktop,"png",File(dir,"mac-page.png"))
        val stream = ByteArrayOutputStream()
        flattened(doc,null,stream)
        Loader.loadPDF(stream.toByteArray()).use { pdf ->
            val resources = pdf.getPage(0).resources
            val exported = (resources.getXObject(resources.xObjectNames.single()) as PDImageXObject).image
            for (image in listOf(desktop,exported)) {
                assertEquals(android.width,image.width)
                assertEquals(android.height,image.height)
            }
            // Include translucent yellow marks in the mask. Check separate regions
            // so a missing subscript cannot hide behind the area of the graph.
            fun ink(color: Int) = (color and 255) < 220 || (color shr 8 and 255) < 200
            val regions = listOf("Graph" to 170..765, "Fraction and highlights" to 766..1080,
                "Pressure ramp" to 1110..1439, "Dot and crossing" to 1440..1620)
            for ((name,rows) in regions) {
                var union = 0
                var both = 0
                for (y in rows) for (x in 0 until android.width) {
                    val a = ink(android.getRGB(x,y))
                    val b = ink(desktop.getRGB(x,y))
                    if (a || b) union++
                    if (a && b) both++
                }
                val score = both.toDouble()/union
                File(dir,"comparison.txt").appendText("$name mask IoU $score\n")
                assertTrue(score > .94, "$name mask IoU $score")
            }
            val row = IntArray(desktop.width)
            val result = IntArray(row.size)
            for (y in 0 until desktop.height) {
                desktop.getRGB(0,y,row.size,1,row,0,row.size)
                exported.getRGB(0,y,row.size,1,result,0,row.size)
                assertTrue(row.contentEquals(result),"Flattened PDF changed row $y")
            }
            File(dir,"comparison.txt").appendText("All ${row.size * desktop.height} Mac export pixels identical to flattened PDF image\n")
        }
    }

    @Test fun roundTrip() {
        val base = System.getenv("FOLIO_EXCHANGE")
        assumeTrue("Run scripts/exchange.sh on the isolated test AVD", base != null)
        val dir = File(base!!)
        val mac = Files.createTempDirectory("folio-cross").toFile()
        try {
            Store(mac).use { s -> File(dir,"tablet.folio").inputStream().use { s.importArchive(it) } }
            Store(mac).use { store ->
                val doc = assertNotNull(store.get("tablet-roundtrip"))
                val stroke = doc.strokes.single()
                assertTrue(stroke.outlines.isNotEmpty())
                val reference = ImageIO.read(File(dir,"tablet.png"))
                val rendered = BufferedImage(reference.width,reference.height,BufferedImage.TYPE_INT_RGB)
                val mark = paths(doc.strokes).single()
                val box = mark.shape.bounds2D
                val factor = min(3.0,2048 / (16 + max(box.width,box.height)))
                val raw = rendered.createGraphics()
                val g = quality(raw)
                raw.dispose()
                g.color = Color.WHITE
                g.fillRect(0,0,rendered.width,rendered.height)
                g.scale(factor,factor)
                g.translate(8-box.minX,8-box.minY)
                mark.paint(g,false)
                g.dispose()
                ImageIO.write(rendered,"png",File(dir,"mac.png"))
                fun mask(image: BufferedImage): Set<Int> = buildSet {
                    for (y in 0 until image.height) for (x in 0 until image.width)
                        if ((image.getRGB(x,y) shr 8 and 255) < 150) add(y*image.width + x)
                }
                val a = mask(reference)
                val b = mask(rendered)
                assertTrue(a.size > 50 && b.size > 50)
                val iou = a.intersect(b).size.toDouble()/a.union(b).size
                val w = rendered.width
                fun bounds(p: Set<Int>) = listOf(p.minOf { it%w },p.maxOf { it%w },p.minOf { it/w },p.maxOf { it/w })
                val error = bounds(a).zip(bounds(b)).maxOf { abs(it.first-it.second) }
                File(dir,"comparison.txt").writeText("Samples ${stroke.samples.size}, loops ${stroke.outlines.size}, mask IoU $iou, largest edge difference $error px\n")
                assertTrue(iou > .94, "Ink masks have IoU $iou")
                assertTrue(error <= 2)
                verifyPage(assertNotNull(store.get("tablet-figures")),dir)
                val observation = "Mac observation · preserve the denominator."
                var text = ""
                SwingUtilities.invokeAndWait {
                    val desk = Desk(store,listOf(doc),Settings()) {}
                    try {
                        val editor = Editor(desk,doc)
                        editor.mode = Mode.WRITE
                        editor.source.caretPosition = editor.source.document.length
                        editor.source.replaceSelection(observation)
                        editor.undo()
                        assertEquals(doc.text,editor.source.text)
                        editor.undo(true)
                        text = editor.source.text
                        desk.flush()
                    } finally { desk.services.close(); desk.frame.dispose() }
                }
                assertEquals(observation,text)
                store.save(doc.copy(text=text),doc)
                File(dir,"return.folio").outputStream().use { store.exportArchive(it) }
            }
        } finally { mac.deleteRecursively() }
    }
}
