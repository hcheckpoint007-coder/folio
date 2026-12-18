package studio.folio.desktop

import folio.Doc
import folio.Sample
import folio.Stroke
import folio.Tool
import kotlin.test.*

class CursiveTest {
    private fun connectedWord(): List<Stroke> {
        val coords = listOf(0,61, 11,42, 19,17, 19,7, 14,5, 9,14, 7,31, 5,56, 4,68,
            11,48, 19,39, 26,38, 29,41, 27,58, 28,65, 34,68, 46,59,
            54,48, 55,43, 52,39, 46,40, 40,46, 39,55, 43,64, 49,68, 58,64,
            72,47, 83,23, 85,9, 81,4, 76,8, 70,25, 67,53, 69,64, 75,68, 81,65,
            94,48, 104,24, 106,9, 103,4, 98,8, 92,24, 89,48, 90,61, 94,68, 101,67,
            111,57, 119,42, 129,39, 133,45, 132,56, 126,65, 117,67, 111,61, 112,50,
            117,42, 125,39, 132,44, 141,48, 148,43)
        return listOf(Stroke(width=2.8f,samples=coords.chunked(2).mapIndexed { i,p ->
            Sample(p[0].toFloat(), p[1].toFloat(), i*15L)
        }))
    }

    @Test fun cropAndReviewProtectOriginals() {
        val strokes=connectedWord()
        val marker=strokes.first().copy(id="other",tool=Tool.HIGHLIGHTER,dx=300f)
        val image=handwritingImage(strokes+marker)
        assertTrue(image.width in 200..1600)
        val original=Doc(strokes=strokes+marker)
        val reviewed=original.transcribed(strokes,"hello")
        assertEquals(strokes.first().samples,reviewed.strokes.first().samples)
        assertEquals(marker,reviewed.strokes.last())
        assertEquals("",original.strokes.first().transcript)
        assertEquals("hello",reviewed.strokes.first().transcript)
        assertFails { reviewed.transcribed(strokes,"stale") }
        assertFails { original.copy(deleted=true).transcribed(strokes,"stale") }
    }

    @Test fun visionOnConnectedHandwriting() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val input=handwritingImage(connectedWord())
        val text=recognize(input).trim()
        val report=java.io.File("build/reports/connected.png")
        report.parentFile.mkdirs()
        javax.imageio.ImageIO.write(input,"png",report)
        assertEquals("hello",text.lowercase())
    }

    @Test fun connectedLinesRetainVisualOrderAndIgnoreHighlight() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val stroke = connectedWord().single()
        val composite = listOf(stroke.copy(dy=126f,order=1),stroke.copy(id="upper",order=2),
            stroke.copy(tool=Tool.HIGHLIGHTER,dy=60f))
        val old = recognize(handwritingImage(composite)).trim()
        val text = readHandwriting(composite)
        println("Connected English pair, exact baseline=${old.equals("hello\nhello",true)} current=${text.equals("hello\nhello",true)}")
        assertEquals("hello\nhello",text.lowercase())
    }
}
