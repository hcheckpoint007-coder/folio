package studio.folio.desktop

import folio.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.*
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange
import org.apache.pdfbox.pdmodel.common.PDPageLabels
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName
import org.junit.Assume.assumeFalse
import java.awt.GraphicsEnvironment
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.event.InputMethodEvent
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.text.AttributedString
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.swing.SwingUtilities
import javax.swing.TransferHandler
import javax.swing.text.StyleConstants
import kotlin.test.*

class DesktopTest {
    private inline fun tempDir(block: (File) -> Unit) {
        val work = Files.createTempDirectory("folio-desktop-").toFile()
        try { block(work) } finally { work.deleteRecursively() }
    }

    @Test fun rotatedCropLabelsAndScan() = tempDir { dir ->
        val source = File(dir,"coords.pdf")
        val rotations = listOf(0,90,180,270)
        PDDocument().use { pdf ->
            val font = PDType1Font(FontName.HELVETICA)
            for (angle in rotations) {
                val page = PDPage(PDRectangle(440f,550f))
                page.cropBox = PDRectangle(23f,47f,350f,400f)
                page.rotation = angle
                pdf.addPage(page)
                PDPageContentStream(pdf,page).use { stream ->
                    fun line(x: Float, y: Float, value: String) {
                        stream.beginText()
                        stream.setFont(font,12f)
                        stream.newLineAtOffset(x+23f,y+47f)
                        stream.showText(value)
                        stream.endText()
                    }
                    line(80f,280f,"STEP")
                    line(210f,280f,"OTHER")
                }
            }
            pdf.addPage(PDPage())
            val range = PDPageLabelRange().apply { style=PDPageLabelRange.STYLE_ROMAN_LOWER }
            pdf.documentCatalog.pageLabels=PDPageLabels(pdf).apply { setLabelItem(0,range) }
            pdf.save(source)
        }
        val doc = pdfDoc(source,"0".repeat(64),"test")
        assertEquals(5,doc.pages)
        assertEquals(5,doc.pageText.size)
        assertTrue(doc.pageText[0].contains("STEP"))
        assertTrue(doc.pageText.last().isBlank())
        val initial = Rect(70f/350,96f/400,140f/350,136f/400)
        var selection = initial
        for (i in rotations.indices) {
            val page = loadPage(doc,i,source)
            assertEquals(listOf("i","ii","iii","iv")[i],page.label)
            assertEquals(if (i%2==0) 768f*400/350 else 768f*350/400,page.height,.1f)
            assertEquals("STEP",passage(source,i,selection),"rotation ${rotations[i]}")
            val match = locate(source,i,"step").single()
            assertTrue(selection.area(1f,1f).contains(match.area(1f,1f)),"match on ${rotations[i]}")
            selection = Rect(1-selection.bottom,selection.left,1-selection.top,selection.right)
        }
        assertEquals("",passage(source,4,fullPage))
        val thumbnails = pdfNavigation(source,2).second
        assertEquals(listOf("ii","iii","iv"),thumbnails.map { it.label })
        assertTrue(thumbnails.all { it.image.width<=72 && it.image.height<=92 })
    }

    @Test fun citationExportAndRestore() = tempDir { dir ->
        val archive = ByteArrayOutputStream()
        val bundle = ByteArrayOutputStream()
        val original = File(dir,"origin")
        Store(original).use { store ->
            val notes = store.sample()
            val paper = store.get("sample-paper")!!
            val draft = store.get("sample-draft")!!
            val e = paper.excerpts.last()
            assertEquals(e.quote,passage(store.blob(e.hash),e.page,e.rects.single()))
            assertEquals(paper,store.list().target("folio://excerpt/${e.id}"))
            val mismatched = paper.copy(excerpts=listOf(e.copy(hash="1".repeat(64))))
            assertTrue(mismatched.attached(e.page).isEmpty())
            assertNull(listOf(mismatched).target("folio://excerpt/${e.id}"))
            assertFailsWith<IllegalArgumentException> { flattened(mismatched,store.blob(e.hash),ByteArrayOutputStream()) }
            assertEquals(paper.title to paper.source,metadata(paper.bibtex()))
            assertEquals(paper.title to paper.source,metadata(paper.csl().toString()))
            val linked = draft.copy(text=draft.text+"\n\n[Ink](folio://stroke/${notes.strokes.first().id})")
            store.save(linked,draft)
            draftBundle(linked,store.list(),store::blob,bundle)
            val flat = ByteArrayOutputStream()
            flattened(paper,store.blob(e.hash),flat)
            Loader.loadPDF(flat.toByteArray()).use { assertEquals(paper.pages,it.numberOfPages) }
            store.exportArchive(archive)
        }
        original.deleteRecursively()
        Store(File(dir,"restored")).use { store ->
            store.importArchive(archive.toByteArray().inputStream())
            val draft = store.get("sample-draft")!!
            assertEquals(2,referenced(draft.text,store.list()).size)
            val entries = linkedMapOf<String,ByteArray>()
            ZipInputStream(bundle.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val name = zip.nextEntry?.name ?: break
                    entries[name]=zip.readBytes()
                }
            }
            val body = entries.getValue("draft.md").decodeToString()
            assertFalse(body.contains("folio://"))
            assertTrue(body.contains("#page=2"))
            assertTrue(body.contains("Folio. Counting the quiet minutes. 2026"))
            assertTrue(entries.containsKey("references.bib"))
            val targets = Regex("""\]\((assets/[^)#]+)""").findAll(body).map { it.groupValues[1] }.toSet()
            assertTrue(targets.all { it in entries })
            assertTrue(targets.any { it.endsWith(".png") })
        }
    }

    @Test fun pathBoundsAndTransparency() {
        val dot = Stroke(samples=listOf(Sample(4f,3f)),width=4f,scale=2f,dx=25f,dy=3f)
        val outline = Stroke(outlines=listOf(listOf(Point(30f,30f),Point(44f,30f),Point(44f,44f),Point(30f,44f))),
            scale=1.5f,dx=3f,dy=1f,order=1,color=0x80ff0000.toInt())
        val page = loadPage(Doc(strokes=listOf(outline,dot)),0,null)
        val shape = page.marks.first().shape.bounds2D
        assertEquals(29.0,shape.x)
        assertEquals(5.0,shape.y)
        assertEquals(8.0,shape.width)
        assertEquals(48.0,page.marks.last().shape.bounds2D.x)
        val image = page.raster(emptyList(),scale=1.0)
        assertEquals(0x202622,image.getRGB(33,9) and 0xffffff)
        assertTrue((image.getRGB(56,56) shr 8 and 255) in 120..130)
        assertTrue(page.svg(fullPage).contains("opacity=\"0.501"))
    }

    @Test fun namedCanvasAndNegativeWorldCoordinates() {
        val left = Stroke(samples=listOf(Sample(-1005f,-2100f)),width=5f)
        val far = Stroke(samples=listOf(Sample(2000f,2300f)))
        val frame = Frame("Left",-1010f,-2110f,10f,20f)
        val d = Doc(kind=Kind.CANVAS,strokes=listOf(left,far),frames=listOf(frame))
        val sheet = loadPage(d,0,null)
        assertEquals(2,sheet.selected(fullPage).size)
        val focused = loadPage(d,0,null,frame)
        assertEquals("Left",focused.label)
        assertEquals(1536f,focused.height)
        assertEquals(left,focused.selected(fullPage).single().stroke)
        assertEquals(384.0,focused.marks.single().shape.bounds2D.centerX,.1)
        assertEquals(768.0,focused.marks.single().shape.bounds2D.centerY,.1)
    }

    @Test fun untrustedMarkdownIsPassive() {
        val value = """# నోటు

![img](https://invalid.example/image.jpg)

<img src='file:///private/example'>

[Link](file:///private/example)

**text**"""
        val rendered = preview(value, emptyList(),18)
        val text = rendered.getText(0,rendered.length)
        assertTrue(text.contains("నోటు"))
        assertTrue(text.contains("<img"))
        assertTrue(StyleConstants.isBold(rendered.getCharacterElement(text.indexOf("text")).attributes))
        for (i in text.indices) assertNull(StyleConstants.getIcon(rendered.getCharacterElement(i).attributes))
    }

    @Test fun inputUndoClipboardAndCloseFlush() = tempDir { dir ->
        assumeFalse(GraphicsEnvironment.isHeadless())
        val store = Store(dir)
        val d = Doc(title="Test",kind=Kind.DRAFT,text="English\n\n")
        store.save(d)
        val done = CountDownLatch(1)
        val composed = "తెలుగు"
        SwingUtilities.invokeAndWait {
            val desk = Desk(store,listOf(d),Settings()) {}
            try {
                desk.open(d.id)
                val editor = desk.editor!!
                val source = editor.source
                assertEquals("Markdown source",source.accessibleContext.accessibleName)
                source.caretPosition=source.document.length
                source.dispatchEvent(InputMethodEvent(source,InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                    AttributedString(composed).iterator,composed.length,null,null))
                assertEquals(d.text+composed,source.text)
                source.select(0,7)
                val clipboard = Clipboard("process-local")
                source.transferHandler.exportToClipboard(source,clipboard,TransferHandler.COPY)
                assertEquals("English",clipboard.getData(DataFlavor.stringFlavor))
                editor.insert("Changed")
                assertEquals("Changed\n\n"+composed,source.text)
                editor.undo()
                assertEquals(d.text+composed,source.text)
                editor.undo(true)
                assertEquals("Changed\n\n"+composed,source.text)
                source.caretPosition=source.document.length
                source.replaceSelection(" + pending")
                assertTrue(desk.status.text.contains("Saving"))
            } finally { desk.close { done.countDown() } }
        }
        assertTrue(done.await(10,TimeUnit.SECONDS))
        Store(dir).use { assertEquals("Changed\n\n$composed + pending",it.get(d.id)?.text) }
    }
}
