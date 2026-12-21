package folio.help

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HelpTest {
    @Test fun everyTopicAnswersTheThreeQuestionsAndSearchFindsIt() {
        for (t in Help.topics) { assertTrue(t.does.isNotBlank() && t.when_.isNotBlank() && t.changes.isNotBlank(), t.name); assertEquals(t, Help.search(t.name).first(), t.name) }
        assertEquals("Test me", Help.search("quiz").first().name)
        assertTrue(Help.search("money").any { it.name == "Never spend additional money" })
        assertTrue(Help.search("zzzz").isEmpty())
        assertEquals(Help.topics.size, Help.search("").size)
        // What works without a model says so, and nothing offline claims it can cost money.
        assertTrue(Help.topics.none { it.offline && it.mayCost })
    }
}
