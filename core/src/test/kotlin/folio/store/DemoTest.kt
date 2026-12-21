package folio

import folio.research.portableMarkdown
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DemoTest {
    @Test fun theDemoStudyIsCompleteResolvableAndAddedOnlyOnce() = profiles { home ->
        Store(File(home, "demo")).use { store ->
            store.save(Doc(id = "mine", title = "My own note", text = "Untouched"))
            val draft = store.demo()
            assertEquals("Attention and memory", draft.title)
            val all = store.list()
            assertEquals(setOf("Attention and memory", "Why retrieval beats rereading", "Open questions for Friday", "Testing and rereading", "My own note"),
                all.map { it.title }.toSet())
            assertEquals(setOf(Demo.COGNITION, Demo.AI, Demo.WRITING, "Inbox"), all.map { it.project }.toSet())
            // The draft's links reach real things: the quoted passage and the first stroke of the graph.
            val quote = store.get("demo-paper")!!.excerpts.single()
            assertTrue("folio://excerpt/${quote.id}" in draft.text && quote.quote in draft.text)
            val graph = store.get("demo-retrieval")!!
            assertTrue("folio://stroke/demo-graph-ink" in draft.text)
            assertTrue(graph.strokes.all { it.group == "demo-graph" } && graph.strokes.size == 5)
            assertTrue(draft.text.substringAfter("folio://stroke/demo-graph-ink").trim().length > 200, "text below the graph, so scrolling is testable")
            // Adding it again changes nothing and never touches the person's own notes.
            val before = store.inventory()
            store.demo()
            assertEquals(before, store.inventory())
            assertEquals("Untouched", store.get("mine")!!.text)
            // It exports as a readable draft with one numbered reference.
            val out = portableMarkdown(draft, store.list())
            assertTrue("Folio demo" in out.markdown && "folio://" !in out.markdown.substringBefore("```"), out.markdown)
        }
    }
}
