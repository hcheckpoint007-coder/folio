package studio.folio.desktop

import folio.*
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.awt.Color
import java.awt.event.ActionEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.accessibility.AccessibleState
import javax.swing.*
import kotlin.math.pow
import kotlin.test.*

class AccessibilityTest {
    private fun JComponent.press(key: String) {
        val id=assertNotNull(inputMap[assertNotNull(KeyStroke.getKeyStroke(key))])
        assertNotNull(actionMap[id]).actionPerformed(ActionEvent(this,0,"test"))
    }

    @Test fun textAndFocusContrastInBothThemes() = SwingUtilities.invokeAndWait {
        fun light(c:Color):Double {
            fun linear(n:Int)=(n/255.0).let { if (it<=.04045) it/12.92 else ((it+.055)/1.055).pow(2.4) }
            return .2126*linear(c.red)+.7152*linear(c.green)+.0722*linear(c.blue)
        }
        val before=Design.dark
        try {
            for(dark in listOf(false,true)) {
                Design.dark=dark
                for(bg in listOf(Design.paper,Design.desk,Design.hover,Design.mint)) {
                    for(fg in listOf(Design.ink,Design.faint,Design.sub,Design.accent,Design.ochre)) {
                        val a=light(bg); val b=light(fg)
                        val ratio=(maxOf(a,b)+.05)/(minOf(a,b)+.05)
                        assertTrue(ratio>=4.5,"$bg / $fg = $ratio")
                    }
                }
                val panel=object:JPanel() { override fun hasFocus()=true }
                panel.setSize(100,60)
                panel.background=Design.paper
                panel.focusRing()
                val image=BufferedImage(100,60,BufferedImage.TYPE_INT_RGB)
                image.createGraphics().also { panel.paint(it); it.dispose() }
                assertEquals(Design.accent.rgb,image.getRGB(50,1))
            }
        } finally { Design.dark=before }
    }

    @Test fun keyboardMovesResizesAndActivatesTheSamePageRegion() = SwingUtilities.invokeAndWait {
        val rect=Rect(.2f,.4f,.8f,.5f)
        val e=Excerpt(sourceId="paper",hash="blob",page=0,label="A",rects=listOf(rect),quote="quoted",comment="reviewed")
        val doc=Doc(id="paper",title="Study",pdfHash="blob",pages=2,excerpts=listOf(e,e.copy(hash="stale",quote="unresolved")),
            pageText=listOf("PDF body"),strokes=listOf(Stroke(transcript="ink words")))
        val text=readablePage(doc,0)
        for (part in listOf("PDF body","ink words","quoted","reviewed")) assertContains(text,part)
        assertFalse(text.contains("unresolved"))
        var page=0
        var zoom=1.0
        var current:Rect?=null
        var applied:Rect?=null
        val canvas=JPanel()
        installPageAccess(canvas,doc,0,{page+=it},{zoom*=it},{current=it},{applied=it})
        assertEquals("Study, page 1 of 2",canvas.accessibleContext.accessibleName)
        canvas.press("SPACE")
        val start=assertNotNull(current)
        canvas.press("RIGHT")
        canvas.press("shift DOWN")
        assertTrue(current!!.left>start.left)
        assertTrue(current!!.bottom>start.bottom)
        canvas.press("N")
        assertEquals(rect,current)
        assertContains(canvas.accessibleContext.accessibleDescription,"quoted")
        canvas.press("ENTER")
        assertEquals(rect,applied)
        canvas.press("ESCAPE")
        assertNull(current)
        canvas.press("PAGE_DOWN")
        canvas.press("EQUALS")
        assertTrue(zoom>1)
        assertEquals(1,page)
    }

    @Test fun largeTypeNarrowTablePreservesHeaderAndCellPairs() {
        val doc=preview("| Name | Quantity |\n| --- | ---: |\n| Oak | 3 |\n| Pine | 2 |",emptyList(),36,180)
        val body=doc.getText(0,doc.length)
        assertContains(body,"Name   Oak\nQuantity   3")
        assertContains(body,"Name   Pine\nQuantity   2")
    }

    @Test fun semanticButtonAndReadingOrder() = SwingUtilities.invokeAndWait {
        var calls=0
        val button=action("Open",Mark.PDF,"Open paper",active=true) { calls++ }
        assertEquals("Open paper",button.accessibleContext.accessibleName)
        assertTrue(button.accessibleContext.accessibleStateSet.contains(AccessibleState.CHECKED))
        button.press("ENTER")
        assertEquals(1,calls)
        val reader=readingPane().apply {
            styledDocument=preview("# Heading\n\n[Article](folio://doc/test)\n\n- [ ] verify",emptyList(),36)
            caretPosition=0
        }
        assertTrue(reader.stepReadingTarget(false,true))
        assertContains(reader.accessibleContext.accessibleDescription,"Heading level 1")
        assertTrue(reader.stepReadingTarget(false))
        assertEquals("folio://doc/test",reader.readingTarget(reader.selectionStart)?.value)
        assertTrue(reader.stepReadingTarget(false))
        assertEquals("task",reader.readingTarget(reader.selectionStart)?.kind)
        assertFalse(reader.stepReadingTarget(false))
        assertTrue(reader.stepReadingTarget(true))
        assertEquals("Article",reader.selectedText)
    }

    @Test fun keyboardOpensTextDocumentsAndScalesBodyWithoutChangingSource() {
        org.junit.Assume.assumeFalse(java.awt.GraphicsEnvironment.isHeadless())
        val dir=Files.createTempDirectory("folio-navigation-").toFile()
        try {
            val store=Store(dir)
            val a=Doc(id="one",text="[Other](folio://doc/two)")
            val b=Doc(id="two",text="Read me")
            val closed=java.util.concurrent.CountDownLatch(1)
            SwingUtilities.invokeAndWait {
                val desk=Desk(store,listOf(a,b),Settings()) {}
                try {
                    desk.open(a.id)
                    val first=assertNotNull(desk.editor)
                    first.source.caretPosition=4
                    first.source.press("ctrl ENTER")
                    assertEquals(b.id,desk.current)
                    val second=assertNotNull(desk.editor)
                    assertEquals(Mode.WRITE,second.mode)
                    val bar=desk.menu()
                    val view=(0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text=="View" }
                    val items=(0 until view.itemCount).mapNotNull { view.getItem(it) }
                    items.single { it.text=="Double Text Size" }.doClick(0)
                    assertEquals(36,second.source.font.size)
                    assertEquals(b.text,second.source.text)
                    items.single { it.text=="Actual Text Size" }.doClick(0)
                    assertEquals(18,second.source.font.size)
                    desk.open(a.id)
                    first.reader.styledDocument=preview(a.text,listOf(a,b),18)
                    first.reader.caretPosition=0
                    first.reader.press("TAB")
                    first.reader.press("ENTER")
                    assertEquals(b.id,desk.current)
                } finally { desk.close { closed.countDown() } }
            }
            assertTrue(closed.await(10,java.util.concurrent.TimeUnit.SECONDS))
        } finally { dir.deleteRecursively() }
    }

    @Test fun pdfSurfaceCacheReusesRastersButNeverInkOrOtherDocuments() {
        val dir=Files.createTempDirectory("folio-surfaces-").toFile()
        try {
            val first=dir.resolve("first.pdf")
            val second=dir.resolve("second.pdf")
            PDDocument().use { pdf -> repeat(4) { pdf.addPage(PDPage()) }; pdf.save(first) }
            first.copyTo(second)
            PdfSurfaces().use { surfaces ->
                val ink=paths(listOf(Stroke(samples=listOf(Sample(1f,2f),Sample(3f,5f)))))
                val initial=surfaces.read(first,0,ink)
                assertEquals(1,initial.marks.size)
                val clean=surfaces.read(first,0,emptyList())
                assertTrue(clean.marks.isEmpty())
                assertSame(initial.image,clean.image)
                for(i in 1..3) surfaces.read(first,i,emptyList())
                val evicted=surfaces.read(first,0,emptyList())
                assertNotSame(initial.image,evicted.image)
                assertNotSame(evicted.image,surfaces.read(second,0,emptyList()).image)
            }
        } finally { dir.deleteRecursively() }
    }
}
