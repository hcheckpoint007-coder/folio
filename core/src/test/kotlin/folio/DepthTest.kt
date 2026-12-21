package folio

import kotlin.test.*

class DepthTest {
    private fun line(y: Float, tall: Float = 20f, page: Int = 0, dy: Float = 0f) = Stroke(page = page, width = 0f, dy = dy, samples = listOf(Sample(50f, y), Sample(300f, y + tall)))
    private fun note(vararg s: Stroke, kind: Kind = Kind.NOTE) = Doc(title = "n", kind = kind, pages = 2, strokes = s.toList())

    @Test fun aPageIsAsLongAsItsInkAndNeverShorterThanASheet() {
        assertEquals(1024f, note().depth(0)); assertEquals(1024f, note(line(900f)).depth(0)); val long = note(line(3000f), line(100f, page = 1))
        assertTrue(long.depth(0) in 3068f..3200f, "${long.depth(0)}"); assertEquals(1024f, long.depth(1)); assertEquals(note(line(1000f, dy = 2000f)).depth(0), long.depth(0))
        assertEquals(1024f, note(line(3000f), kind = Kind.CANVAS).depth(0)); assertEquals(1024f, note(Stroke(samples = listOf(Sample(0f, Float.NaN)))).depth(0))
    }
    @Test fun printingCutsBetweenLinesAndLosesNothing() {
        val text = (0..200).map { line(40f + it * 46f, 30f) }; val d = note(*text.toTypedArray()); val s = d.sheets(0)
        assertEquals(0f, s.first().start); assertEquals(d.depth(0), s.last().endInclusive); for ((a, b) in s.zipWithNext()) assertEquals(a.endInclusive, b.start)
        for (r in s) assertTrue(r.endInclusive - r.start in 1f..1024f)
        for (l in text) { val y = l.samples[0].y; assertEquals(1, s.count { y >= it.start && y + 30f <= it.endInclusive }, "a line was cut at $y") }
        // A drawing taller than a sheet has to be cut, and is cut where the paper ends.
        assertEquals(listOf(1024f, 2048f), note(line(10f, 2500f)).sheets(0).map { it.endInclusive }.take(2)); assertEquals(1, note(line(10f)).sheets(0).size)
    }
}
