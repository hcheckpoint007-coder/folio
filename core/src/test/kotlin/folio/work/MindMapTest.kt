package folio.work

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MindMapTest {
    // Four pages: two sections called Results, one page with no heading, and a chapter that is then moved.
    private val pages = listOf("# Study A\n## Results\nfaster recall", "## Results\nno change", "just numbers on this page", "# Study B\nmethod")
    private val ids = listOf("pa", "pb", "pc", "pd")

    @Test fun distinctNodesEveryPageAndStableIds() {
        val m = MindMap.build("Book", pages, ids)
        val results = MindMap.all(m).filter { it.label == "Results" }
        assertEquals(2, results.map { it.id }.toSet().size)
        assertEquals(setOf(0, 1, 2, 3), MindMap.all(m).mapNotNull { it.page }.toSet())
        assertTrue(MindMap.all(m).any { it.unheaded && it.pageId == "pc" })
        // The pages are reordered: Study B moves first. Ids follow the pages, not their place or their words.
        val moved = MindMap.build("Book", listOf(pages[3]) + pages.take(3), listOf("pd") + ids.take(3))
        assertEquals(MindMap.all(m).map { it.id }.toSet(), MindMap.all(moved).map { it.id }.toSet())
        assertEquals(0, MindMap.all(moved).first { it.id == "pd#h0" }.page)
    }

    @Test fun movesRefuseDescendantsAndSurviveARebuild() {
        val m = MindMap.build("Book", pages, ids)
        assertFalse(MindMap.move(m, "pa#h0", "pa#h1"), "into its own child")
        assertFalse(MindMap.move(m, "pa#h0", "pa#h0"))
        assertTrue(MindMap.move(m, "pd#h0", "pa#h0", 0))
        assertTrue(MindMap.step(m, "pd#h0", MindMap.Way.OUT))
        assertTrue(MindMap.step(m, "pd#h0", MindMap.Way.UP))
        val e = MindMap.edits(m)
        val (again, missing) = MindMap.restore(MindMap.build("Book", pages, ids), e)
        assertEquals(MindMap.outline(m).map { it.first to it.second.id }, MindMap.outline(again).map { it.first to it.second.id })
        assertTrue(missing.isEmpty())
        val (fewer, gone) = MindMap.restore(MindMap.build("Book", pages.dropLast(1), ids.dropLast(1)), e)
        assertEquals(listOf("pd#h0"), gone); assertTrue(MindMap.find(fewer, "pd#h0") == null)
    }

    @Test fun aLongBookIsQuickAndLaidOutOnce() {
        val book = (0 until 300).map { p -> if (p % 10 == 0) "# Chapter ${p / 10 + 1}\n## Ideas" else "text $p" }
        val t = System.nanoTime(); val m = MindMap.build("Long", book); val at = MindMap.layout(m)
        assertTrue((System.nanoTime() - t) / 1_000_000 < 2000)
        assertEquals(MindMap.all(m).size, at.size); assertEquals(MindMap.all(m).size, at.map { it.node.id }.toSet().size)
        assertEquals(300, MindMap.all(m).mapNotNull { it.page }.toSet().size)
    }

    @Test fun twoBranchesThatChangedPlacesComeBackAsTheyWere() {
        val built = { MindMap.build("Book", listOf("# A\n## B\n### C"), listOf("p")) }
        for (order in listOf(listOf("p#h0", "p#h1", "p#h2"), listOf("p#h2", "p#h1", "p#h0"))) {
            val want = mapOf("p#h0" to "p#h2", "p#h1" to "p#h0", "p#h2" to "root"); val e = MindMap.Edits(order.associateWith { want.getValue(it) })
            val (m, _) = MindMap.restore(built(), e); assertEquals(want, want.keys.associateWith { MindMap.parentOf(m, it)!!.id })
        }
    }

    @Test fun aChapterAddedLaterStandsWhereThePagesPutIt() {
        fun of(vararg ids: String) = MindMap.Node("root", "Book", null, null, ids.mapTo(ArrayList()) { MindMap.Node(it, it, null, null) })
        val e = MindMap.edits(of("c", "a", "b")); val order = MindMap.restore(of("new-first", "a", "new", "b", "c"), e).first.children.map { it.id }
        assertEquals(listOf("new-first", "c", "a", "new", "b"), order)
    }
}
