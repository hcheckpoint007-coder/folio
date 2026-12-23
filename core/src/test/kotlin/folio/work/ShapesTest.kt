package folio.work

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    /** Numbers, tags, bold words and code are not list markers, and a copy that changed one is not offered. */
    @Test fun aCopyNeverChangesANumber() {
        val text = "Doses for the week, as given:\n3.5 mg daily\n12.30 train\n-5 °C outside\n-x² + 3\n**Bold** start\n#urgent\n1)Buy milk\n•eggs\n-bread\n```\nif x:\n    y = 1\n```\n---\nend."
        val clean = Shapes.professional(text); assertTrue(Shapes.keepsEveryWord(text, clean), clean)
        for (l in listOf("3.5 mg daily", "12.30 train", "-5 °C outside", "-x² + 3", "**Bold** start", "#urgent", "1. Buy milk", "- eggs", "- bread", "    y = 1", "---")) assertTrue(l in clean.lines(), "$l in\n$clean")
        assertFalse(Shapes.keepsEveryWord("3.5 mg", "3. 5 mg")); assertFalse(Shapes.keepsEveryWord("-5 °C", "- 5 °C")); assertFalse(Shapes.keepsEveryWord("1,000", "1 000"))
        assertEquals(listOf("-5 °C at night", "**Bold** start"), Shapes.deck("# Cold\n-5 °C at night\n---\n- **Bold** start").single().points)
    }
    @Test fun onlyADeckFolioWroteIsWrittenOver() {
        val deck = Shapes.writeDeck(Shapes.deck("# Feeder\n- Three visits\n## Next\n- " + "word ".repeat(60))); assertTrue(Shapes.isDeck(deck)); assertEquals(deck, Shapes.writeDeck(Shapes.readDeck(deck)))
        assertTrue(Shapes.isDeck(Shapes.writeDeck(listOf(Shapes.Slide("", listOf("a")), Shapes.Slide("b", emptyList())))), "a slide whose title was emptied is still a slide")
        // A person's own note with a line across it: its paragraphs are not slides, and would be lost.
        // An empty page in a deck kept by an early version has its line without the mark of a title.
        val early = Shapes.writeDeck(listOf(Shapes.Slide("One", listOf("a")))).trim() + "\n\n---\n\n" + Shapes.EMPTY + "\n"; assertTrue(Shapes.isDeck(early)); assertEquals(listOf("One", Shapes.EMPTY), Shapes.readDeck(early).map { it.title })
        assertFalse(Shapes.isDeck("# Trip\nWe leave on Friday.\n---\n# Packing\n- socks\n")); assertFalse(Shapes.isDeck(deck + "\nA thought added by hand.\n")); assertFalse(Shapes.isDeck("plain"))
    }
}
