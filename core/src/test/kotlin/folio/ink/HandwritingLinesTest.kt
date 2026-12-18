package folio.ink

import folio.*
import kotlin.test.*

class HandwritingLinesTest {
    private fun word(row: Int, n: Long) = Stroke(order=n,scale=2f,dy=row*90f-400,
        samples=listOf(Sample(1f,0f),Sample(5f,25f),Sample(10f,3f)))
    @Test fun visualOrderAndLateDiacritics() {
        val first = word(0,5)
        val second = word(1,1)
        val dot = first.copy(order=7,samples=listOf(Sample(2f,-5f)))
        val marker = second.copy(tool=Tool.HIGHLIGHTER)
        assertEquals(listOf(listOf(first,dot),listOf(second)),
            HandwritingLines.split(listOf(dot,marker,second,first)))
        assertTrue(HandwritingLines.split(listOf(marker)).isEmpty())
        val original = listOf(second,first.copy(dy=-360f))
        assertEquals(listOf(original),HandwritingLines.split(original))
        assertEquals(1,HandwritingLines.split(List(10){word(it,it.toLong())}).size)
    }
    @Test fun completeMultilineCandidateOrNothing() {
        assertEquals(listOf("read\nagain","reed\nagain","read\ngain"),
            HandwritingLines.alternatives(listOf(listOf("read","reed"),listOf("again","gain"))))
        assertTrue(HandwritingLines.alternatives(listOf(listOf("read"),emptyList())).isEmpty())
    }
}
