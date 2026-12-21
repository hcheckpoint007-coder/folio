package folio.work

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShapesTest {
    @Test fun everyPageOnceUntitledKeptDuplicatesFlaggedNotRemoved() {
        val pages = listOf("loose thoughts", "# Limits\nepsilon", "more on limits", "# Derivatives\nslope", "more on limits", "")
        val index = Shapes.organize(pages)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), Shapes.pagesIn(index).sorted()); assertEquals(pages.size, Shapes.pagesIn(index).size)
        assertEquals(listOf("Before the first heading", "Limits", "Derivatives"), index.map { it.title })
        assertEquals(2, index.flatMap { it.pages }.single { it.page == 4 }.duplicateOf)
    }

    @Test fun theProfessionalCopyKeepsEveryWord() {
        val messy = "#Results  \n* first   point\n•second point\n\n\n\n1)  step one\nPlain   text here.  \n## Next\n"
        val clean = Shapes.professional(messy)
        assertEquals("# Results\n\n- first point\n- second point\n\n1. step one\nPlain text here.\n\n## Next\n", clean)
        assertTrue(Shapes.keepsEveryWord(messy, clean))
        assertTrue(!Shapes.keepsEveryWord(messy, clean.replace("second", "")))
    }

    @Test fun aDeckComesFromHeadingsAndSaysNothingNew() {
        val note = "# Feeder\nThree visits per minute\nMost in the morning\n# Method\n" + (1..7).joinToString("\n") { "step $it" }
        val deck = Shapes.deck(note, density = 5)
        assertEquals(listOf("Feeder", "Method", "Method (continued)"), deck.map { it.title })
        assertEquals(7, deck.drop(1).sumOf { it.points.size })
        for (p in deck.flatMap { it.points }) assertTrue(p in note, p)
        assertTrue("---" in Shapes.writeDeck(deck))
    }
}
