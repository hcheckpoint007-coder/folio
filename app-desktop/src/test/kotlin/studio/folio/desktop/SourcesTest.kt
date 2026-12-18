package studio.folio.desktop

import folio.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.*
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.Assume.assumeTrue

class SourcesTest {
    @Test fun exportsKeepTextAndOrientation() {
        val dir = Files.createTempDirectory("folio-rotation").toFile()
        val original = File(dir,"original.pdf")
        try {
            PDDocument().use { pdf ->
                val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                for (angle in listOf(0,90,180,270)) {
                    val page = PDPage(PDRectangle(520f,740f))
                    page.cropBox = PDRectangle(30f,80f,400f,600f)
                    page.rotation = angle
                    pdf.addPage(page)
                    PDPageContentStream(pdf,page).use {
                        it.beginText()
                        it.setFont(font,12f)
                        it.newLineAtOffset(180f,350f)
                        it.showText("Retained text")
                        it.endText()
                    }
                }
                pdf.save(original)
            }
            val outline = Rect(.1f,.15f,.4f,.25f)
            val doc = Doc(id="p",kind=Kind.PDF,pages=4,pdfHash="f".repeat(64),
                excerpts=List(4) { Excerpt(sourceId="p",hash="f".repeat(64),page=it,label="${it+1}",rects=listOf(outline)) })
            val out = ByteArrayOutputStream()
            annotated(doc,original,out)
            Loader.loadPDF(out.toByteArray()).use { pdf ->
                val renderer = PDFRenderer(pdf)
                assertTrue(PDFTextStripper().getText(pdf).contains("Retained text"))
                for (i in 0 until 4) {
                    val img = renderer.renderImage(i,1f)
                    fun blue(x: Double,y: Double) = img.getRGB((img.width*x).toInt(),(img.height*y).toInt()) and 255
                    assertTrue(blue(.2,.2) < 225, "Overlay missed page $i")
                    assertTrue(blue(.8,.8) > 245)
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun offlineScan() {
        assumeTrue(File("../build/native/FolioVision").canExecute())
        val dir = Files.createTempDirectory("folio-vision").toFile()
        try {
            Store(dir).use { store ->
                store.sample()
                val doc = store.get("sample-paper")!!
                val page = loadPage(doc,1,store.blob(doc.pdfHash!!))
                System.getenv("FOLIO_TEST_EXPORT")?.let { path ->
                    File(path).outputStream().use { annotated(doc,store.blob(doc.pdfHash!!),it) }
                }
                val text = recognize(page.image!!)
                assertTrue(text.contains("longer watch",true))
                val revised = doc.copy(pageText=listOf(doc.pageText.first(),text+"\nReviewed transcription"))
                store.save(revised)
                assertEquals(1,store.search("transcription").first().page)
                assertEquals(doc.pdfHash,store.get(doc.id)!!.pdfHash)
            }
        } finally { dir.deleteRecursively() }
    }
}
