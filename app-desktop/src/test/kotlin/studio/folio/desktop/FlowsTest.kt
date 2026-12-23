package studio.folio.desktop

import folio.Doc
import folio.correct.Links
import folio.correct.Quantities
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the Mac's sheets say where Folio cannot tell: neither a mistake nor a tick, and no number guessed. */
class FlowsTest {
    private fun sheet(text: String, name: String, p: Map<String, String> = emptyMap()): String {
        val dir = java.nio.file.Files.createTempDirectory("flows").toFile(); val d = Doc(id = "n", text = text)
        try { return Flows(dir, { if (it == "n") d else null }, { listOf(d) }, { listOf(d) }, { null }, { emptyList() }, { _, _ -> JsonObject(emptyMap()) }).run(name, "n", p).toString() } finally { dir.deleteRecursively() }
    }

    @Test fun aStepFolioCannotCheckIsNotMarkedWrong() {
        val open = sheet("x^3 = 8\nx = 2", "check")
        assertTrue("Folio cannot tell whether this line follows" in open && "could not be checked" in open, open); assertFalse("?  x = 2" in open || "✓  x = 2" in open || "Start with the first line" in open, open)
        assertTrue("?  2x = 14" in sheet("2x + 3 = 11\n2x = 14", "check")); assertTrue("Each line follows" in sheet("2x + 3 = 11\n2x = 8", "check"))
        val lost = sheet("x^2 = 1\nx = 1", "check"); assertTrue("loses a solution" in lost, lost); assertFalse("−1" in lost, "the answer stays hidden")
    }

    @Test fun aNumberThatReadsTwoWaysIsRefusedInWords() {
        assertTrue("can be read two ways" in sheet("15 copies at €12,50 each", "total"))
        val key = Quantities.of(Links.numbers(Doc(id = "n", text = "Print 15 copies"))).single().key
        assertTrue("can be read two ways" in sheet("Print 15 copies", "correct", mapOf("key" to key, "was" to "15", "to" to "12,50", "step" to "review")))
        // In a price three places after a point may be thousands; in a plain count or measure they are not.
        fun say(text: String, was: String, to: String) = sheet(text, "correct", mapOf("key" to Quantities.of(Links.numbers(Doc(id = "n", text = text))).single().key, "was" to was, "to" to to, "step" to "review"))
        assertTrue("can be read two ways" in say("The room is €15", "15", "1.200")); assertFalse("can be read two ways" in say("The rope is 15 long", "15", "1.200"))
    }
}
