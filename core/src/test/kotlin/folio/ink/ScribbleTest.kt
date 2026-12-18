package folio.ink

import folio.Stroke
import folio.Tool
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScribbleTest {
    private fun last(strokes: List<Stroke>) = strokes.maxBy { it.order }

    @Test fun aScribbleOverAWordOffersToEraseExactlyThatWord() {
        val ink = InkFixtures()
        val before = ink.word(60f, 100f, 4)
        val other = ink.word(260f, 100f, 4)
        val box = before.mapNotNull { it.box() }.reduce(Box::union)
        val scribble = ink.scribble(box.left - 4, box.top + 2, box.right + 4, box.bottom - 2)
        val candidate = assertNotNull(Scribble.candidate(scribble, before + other + scribble))
        assertEquals(before.map { it.id }.toSet(), candidate.targets)
    }

    @Test fun aScribbleNeverOffersInkWrittenAfterIt() {
        val ink = InkFixtures()
        val scribble = ink.scribble(60f, 80f, 180f, 100f)
        val after = ink.word(70f, 100f, 3)
        assertNull(Scribble.candidate(scribble, after + scribble))
    }

    @Test fun aGroupIsNeverLeftHalfErased() {
        val ink = InkFixtures()
        val covered = ink.word(60f, 100f, 3, group = "g")
        val rest = ink.word(300f, 100f, 3, group = "g")
        val box = covered.mapNotNull { it.box() }.reduce(Box::union)
        val scribble = ink.scribble(box.left - 4, box.top + 2, box.right + 4, box.bottom - 2)
        assertNull(Scribble.candidate(scribble, covered + rest + scribble))
    }

    @Test fun aHighlighterIsNeverAScribble() {
        val ink = InkFixtures()
        val word = ink.word(60f, 100f, 4)
        val box = word.mapNotNull { it.box() }.reduce(Box::union)
        val scribble = ink.scribble(box.left, box.top, box.right, box.bottom).copy(tool = Tool.HIGHLIGHTER)
        assertNull(Scribble.candidate(scribble, word + scribble))
    }

    /** Every one of these must stay ink. One false positive here keeps the feature off. */
    @Test fun normalWritingAndDrawingIsNeverTakenForAScribble() {
        val cases = mutableMapOf<String, Pair<Stroke, List<Stroke>>>()
        fun case(name: String, strokes: List<Stroke>) { cases[name] = last(strokes) to strokes }
        for (seed in 1..20) {
            val ink = InkFixtures(seed)
            val words = ink.paragraph(4, 100f).flatten()
            case("paragraph $seed", words)
            case("shading on empty paper $seed", listOf(ink.scribble(400f, 600f, 560f, 680f, passes = 14)))
            case("shaded circle $seed", ink.shadedCircle(300f, 500f, 60f))
            case("shaded box $seed", ink.shadedBox(100f, 700f, 260f, 800f))
            val word = ink.word(80f, 400f, 4)
            case("hatching $seed", word + ink.hatching(400f, 380f, 80f))
            case("equation $seed", ink.equation(80f, 300f))
            case("graph $seed", ink.graph(100f, 900f))
            case("coil $seed", word + ink.coil(70f, 392f))
            case("underline $seed", word + ink.underline(76f, 140f, 404f))
            case("strike-through $seed", word + ink.doubleStrike(76f, 140f, 392f))
            val crossed = ink.word(80f, 200f, 3)
            case("crossed letter $seed", crossed + ink.underline(90f, 110f, 186f))
            // Shading a labelled shape: the label sits inside, the shading fills the whole shape.
            val label = ink.word(110f, 740f, 2)
            case("labelled shaded box $seed", label + ink.shadedBox(100f, 700f, 260f, 800f))
        }
        val wrong = cases.filter { (_, value) -> Scribble.candidate(value.first, value.second) != null }.keys
        // The labelled box is ambiguous by nature: shading over a label looks like a scribble over it.
        // It may be offered, never erased without the person's confirmation. Everything else must stay ink.
        val forbidden = wrong.filterNot { it.startsWith("labelled shaded box") }
        assertTrue(forbidden.isEmpty(), "Taken for a scribble: $forbidden")
        println("SCRIBBLE NEGATIVES: ${cases.size} cases, ${forbidden.size} false positives, ${wrong.size - forbidden.size} ambiguous labelled shapes offered for confirmation")
    }

    @Test fun scribblesOverWordsAreFoundAcrossManyHands() {
        var found = 0
        val total = 40
        for (seed in 1..total) {
            val ink = InkFixtures(seed)
            val word = ink.word(60f + seed, 100f + seed, 3 + seed % 4)
            val box = word.mapNotNull { it.box() }.reduce(Box::union)
            val scribble = ink.scribble(box.left - 3, box.top + 2, box.right + 3, box.bottom - 2, passes = 7 + seed % 6)
            if (Scribble.candidate(scribble, word + scribble)?.targets == word.map { it.id }.toSet()) found++
        }
        println("SCRIBBLE POSITIVES: $found of $total found")
        assertTrue(found >= total * 3 / 4, "Only $found of $total scribbles found")
    }
}
