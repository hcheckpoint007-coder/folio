package studio.folio.desktop

import folio.Excerpt
import folio.Doc
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import folio.Kind
import folio.Rect
import folio.Store
import org.apache.pdfbox.pdmodel.*
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assume.assumeFalse
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import javax.swing.text.StyleConstants as S
import kotlin.test.*

class WritingTest {
    private val demo="""
        # Measuring the pause

        The rate is §r_t = \frac{n}{t}§ for a watch of length §t§.[^source]

        §§
        \sum_{i=1}^{n} \frac{x_i^2}{\sqrt{n}} \leq \alpha + \beta
        §§

        | Interval | Visits | Rate |
        | :--- | ---: | ---: |
        | First two minutes | 6 | 3.0 |
        | Entire watch | 6 | 1.5 |

        Table 1. The same visits over two windows.

        - [ ] Repeat the observation.
        - [x] Preserve the quiet interval.

        [^source]: Original field notes, page two.
    """.trimIndent().replace('§','$')

    @Test fun extensionsAndRenderedLayout() {
        val output=preview(demo,emptyList(),18)
        val text=output.getText(0,output.length)
        fun attrs(offset:Int)=output.getCharacterElement(offset).attributes
        assertEquals(3,text.indices.count { S.getIcon(attrs(it))!=null })
        val first=text.indexOf('\ufffc')
        assertEquals("r_t = \\frac{n}{t}",attrs(first).getAttribute("formula"))
        assertTrue(text.contains("\tInterval\tVisits\tRate"))
        val tabs=S.getTabSet(output.getParagraphElement(text.indexOf("Interval")).attributes)
        assertEquals(3,tabs.tabCount)
        assertTrue(S.isItalic(attrs(text.indexOf("Table 1."))))
        assertEquals(demo.indexOf("[ ]")+1,attrs(text.indexOf("☐")).getAttribute("task"))
        assertTrue(text.contains("☑"))
        assertFalse(text.contains("•   ☐"))
        val ref=output.getProperty("note-back:source") as Int
        val note=output.getProperty("note:source") as Int
        assertTrue(S.isSuperscript(attrs(ref)))
        assertEquals("note:source",attrs(ref).getAttribute("jump"))
        assertEquals("note-back:source",attrs(note).getAttribute("jump"))
        assertTrue(text.substring(note).startsWith("1.  Original field notes"))
        assertFalse(text.contains('\ue411'))
        SwingUtilities.invokeAndWait {
            val pane=readingPane().apply { styledDocument=output }
            pane.background=Design.paper
            pane.foreground=Design.ink
            pane.setSize(650,740)
            val image=BufferedImage(650,740,BufferedImage.TYPE_INT_RGB)
            val g=image.createGraphics()
            pane.printAll(g)
            g.dispose()
            val folder=File("build/reports/reader")
            folder.mkdirs()
            check(ImageIO.write(image,"png",File(folder,"reader.png")))
        }
    }

    @Test fun codeAndUnknownSyntaxAreVerbatim() {
        val code=96.toChar().toString()
        val marker=code.repeat(3)
        val input="$marker\n\$x^2$ [^id] | a | b |\n$marker\n\n$code\$z\$$code\n\n\$\\unknown{x}$"
        val doc=preview(input,emptyList(),18)
        val value=doc.getText(0,doc.length)
        assertTrue(value.contains("\$x^2$ [^id] | a | b |"))
        assertTrue(value.contains("\$z$"))
        assertTrue(value.contains("\$\\unknown{x}$"))
        assertNull(mathIcon("\\input{secret}",18,false))
        assertNull(mathIcon("x".repeat(1100),18,true))
        assertNull(mathIcon("{".repeat(120),18,false))
        assertNotNull(mathIcon("\\int_0^1 x^2 \\, dx",18,true))
    }

    @Test fun columnsHyphensAndAnchors() {
        val dir=Files.createTempDirectory("folio-columns-").toFile()
        try {
            val source=File(dir,"two.pdf")
            PDDocument().use { pdf ->
                val page=PDPage()
                pdf.addPage(page)
                val font=PDType1Font(Standard14Fonts.FontName.HELVETICA)
                PDPageContentStream(pdf,page).use { stream ->
                    fun line(x: Float,y:Float,s:String) {
                        stream.beginText()
                        stream.setFont(font,12f)
                        stream.newLineAtOffset(x,y)
                        stream.showText(s)
                        stream.endText()
                    }
                    line(40f,710f,"Observe the micro-")
                    line(315f,710f,"Read this later.")
                    line(40f,685f,"scope carefully.")
                    line(315f,685f,"A well-known result.")
                }
                pdf.save(source)
            }
            val doc=pdfDoc(source,"0".repeat(64),"two")
            assertEquals("Observe the microscope carefully.\nRead this later.\nA well-known result.",doc.pageText.single())
            assertEquals(2,locate(source,0,"microscope").size)
            assertTrue(locate(source,0,"wellknown").isEmpty())
            val selection=anchor(source,0,Rect(.04f,.08f,.34f,.17f))
            assertEquals("Observe the micro-\nscope carefully.",selection.quote)
            assertEquals(2,selection.rects.size)
            assertTrue(selection.rects.all { it.right<.34f })
            assertTrue(selection.context.contains("Read this later."))
            val all=anchor(source,0,fullPage)
            assertEquals(4,all.rects.size)
            assertTrue(all.quote.indexOf("scope")<all.quote.indexOf("later"))
            assertEquals("a field office",folded("a ﬁeld oﬃce"))
            assertEquals("number",folded("num\u00adber"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun rotatedColumnCitationsSurviveArchiveAndSourceRemoval() {
        val dir=Files.createTempDirectory("folio-flow-").toFile()
        try {
            val old=File(dir,"original")
            val bytes=ByteArrayOutputStream()
            PDDocument().use { pdf ->
                val font=PDType1Font(Standard14Fonts.FontName.HELVETICA)
                for (angle in listOf(0,90,180,270)) {
                    val page=PDPage(PDRectangle(720f,920f))
                    page.cropBox=PDRectangle(23f,40f,600f,800f)
                    page.rotation=angle
                    pdf.addPage(page)
                    PDPageContentStream(pdf,page).use { stream ->
                        fun line(x: Float,y:Float,s:String) {
                            stream.beginText()
                            stream.setFont(font,12f)
                            stream.newLineAtOffset(x+23f,y+40f)
                            stream.showText(s)
                            stream.endText()
                        }
                        line(45f,710f,"Left column first.")
                        line(310f,710f,"Second micro-")
                        line(45f,690f,"Still on the left.")
                        line(310f,690f,"scope observation.")
                    }
                }
                pdf.save(bytes)
            }
            val archive=ByteArrayOutputStream()
            Store(old).use { store ->
                val hash=store.putBlob(bytes.toByteArray().inputStream())
                val file=store.blob(hash)
                val paper=pdfDoc(file,hash,"Observation")
                var region=Rect(.48f,.085f,.8f,.16f)
                val entries=List(4) { i ->
                    val selection=anchor(file,i,region)
                    assertEquals("Second micro-\nscope observation.",selection.quote)
                    assertEquals(2,selection.rects.size)
                    val page=loadPage(paper,i,file)
                    region=Rect(1-region.bottom,region.left,1-region.top,region.right)
                    Excerpt(sourceId=paper.id,hash=hash,page=i,label=page.label,quote=selection.quote,
                        context=selection.context,rects=selection.rects)
                }
                val completed=paper.copy(excerpts=entries)
                store.save(completed)
                store.save(Doc(kind=Kind.DRAFT,text=entries.joinToString("\n\n") { completed.citation(it) }))
                store.exportArchive(archive)
            }
            old.deleteRecursively()
            Store(File(dir,"restored")).use { store ->
                store.importArchive(archive.toByteArray().inputStream())
                val docs=store.list()
                val draft=docs.single { it.kind==Kind.DRAFT }
                val refs=reference.findAll(draft.text).toList()
                assertEquals(4,refs.size)
                refs.forEachIndexed { i,match ->
                    val d=assertNotNull(docs.target(match.groupValues[2]))
                    val e=d.attached(i).single()
                    assertEquals(e.id,match.groupValues[4])
                    val file=store.blob(e.hash)
                    val quoted=e.rects.joinToString("\n") { r -> passage(file,i,r) }
                    assertEquals(e.quote,quoted)
                    assertFalse(quoted.contains("left",true))
                    assertEquals(e.label,loadPage(d,i,file).label)
                    val hits=locate(file,i,"microscope")
                    assertEquals(2,hits.size)
                    assertTrue(hits.zip(e.rects).all { (a,b) -> b.area(1f,1f).intersects(a.area(1f,1f)) })
                }
                val bundle=ByteArrayOutputStream()
                draftBundle(draft,docs,store::blob,bundle)
                val files=mutableMapOf<String,ByteArray>()
                ZipInputStream(bundle.toByteArray().inputStream()).use { zip ->
                    while (true) {
                        val entry=zip.nextEntry ?: break
                        files[entry.name]=zip.readBytes()
                    }
                }
                assertContentEquals(bytes.toByteArray(),files.getValue("assets/1.pdf"))
                val anchors=files.getValue("anchors.json").decodeToString()
                assertTrue(anchors.contains("rectangles"))
                refs.forEach { assertTrue(anchors.contains(it.groupValues[4])) }
                for (page in 1..4) assertTrue(files.getValue("draft.md").decodeToString().contains("assets/1.pdf#page=$page"))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun taskTogglePreservesSourceAndUndo() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val dir=Files.createTempDirectory("folio-checkbox-").toFile()
        val done=CountDownLatch(1)
        try {
            val store=Store(dir)
            val original=Doc(kind=Kind.DRAFT,text=demo)
            store.save(original)
            SwingUtilities.invokeAndWait {
                val desk=Desk(store,listOf(original),Settings()) {}
                try {
                    desk.open(original.id)
                    val editor=desk.editor!!
                    editor.mode=Mode.READ
                    editor.toggleTask(demo.indexOf("[ ]")+1)
                    assertEquals(demo.replaceFirst("[ ]","[x]"),editor.source.text)
                    editor.undo()
                    assertEquals(demo,editor.source.text)
                    val insert=editor.source.componentPopupMenu.components.filterIsInstance<javax.swing.JMenu>().single()
                    editor.source.caretPosition=0
                    insert.menuComponents.filterIsInstance<javax.swing.JMenuItem>().single { it.text=="Footnote" }.doClick(0)
                    assertTrue(editor.source.text.startsWith("[^1]"))
                    assertTrue(editor.source.text.endsWith("[^1]: "))
                    editor.undo()
                    assertEquals(demo,editor.source.text)
                } finally { desk.close { done.countDown() } }
            }
            assertTrue(done.await(10,TimeUnit.SECONDS))
            Store(dir).use { assertEquals(demo,it.get(original.id)?.text) }
        } finally { dir.deleteRecursively() }
    }
}
