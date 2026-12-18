package folio.services

import folio.*
import folio.assistant.*
import kotlin.test.*
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class ContextTest {
    @Test fun modelCannotAddUnreviewedLinks() {
        val input = "[x](FOLIO://doc/unseen) [verified]"
        assertFalse(editable(input))
        val note = Answer(input,Usage(),listOf("verified")).asNote(Doc(id="original"),Request("text","ask"))
        assertFalse(note.text.contains("folio://doc/unseen",ignoreCase=true))
        assertContains(note.text,"folio://doc/original")
        assertContains(note.text,"folio://excerpt/verified")
    }

    @Test fun retrievalIsExplicitAndBounded() {
        val d = Doc(project="Observation")
        val paper = Doc(id="p", project=d.project, pdfHash="0".repeat(64))
        val quote = Excerpt(sourceId=paper.id,hash=paper.pdfHash!!,page=0,label="i",
            quote="Interval duration changes the rate.",rects=listOf(Rect(.1f,.2f,.7f,.3f)))
        val source = paper.copy(excerpts=listOf(quote,quote.copy(id="invalid",page=2)))
        val list = listOf(source,source.copy(deleted=true),source.copy(localOnly=true),source.copy(project="Other"))
        assertEquals(quote,sourceChoices(d,list,"rate").single().passage)
        assertTrue(sourceChoices(d.copy(localOnly=true),list,"").isEmpty())
        assertTrue(sourceChoices(d,list,"unrelated").isEmpty())
        val m = d.copy(tags=listOf(MEMORY))
        assertEquals(listOf(m),projectNotes(d,listOf(m,m.copy(localOnly=true),m.copy(deleted=true),
            m.copy(project="other"),m.copy(tags=listOf(GENERATED,MEMORY))),MEMORY))
        val s = Stroke(samples=listOf(Sample(25f,26f)))
        val withInk = d.copy(strokes=listOf(s))
        val a = Answer("Yes",Usage(),emptyList()).asNote(d,Request("hi","question"))
        val linked = withInk.linkAnswer(setOf(s.id),a)
        assertEquals("folio://doc/${a.id}",linked.strokes.single().link)
        assertEquals(s.samples,linked.strokes.single().samples)
        assertFails { linked.linkAnswer(setOf(s.id),a) }
        assertFails { withInk.linkAnswer(setOf("unknown"),a) }
    }

    @Test fun optInAndPerNoteCooldown() {
        val gate = ReviewGate()
        assertFalse(gate.offer("n",0))
        gate.enable("n")
        assertTrue(gate.offer("n",0))
        assertFalse(gate.offer("n",59_999))
        assertFalse(gate.offer("other",60_000))
        assertTrue(gate.offer("n",60_000))
        gate.enable(null)
        assertFalse(gate.offer("n",160_000))
    }

    @Test fun noContentInRoutineProviderOutput() {
        val originalOut = System.out
        val originalErr = System.err
        val bytes = ByteArrayOutputStream()
        val sink = PrintStream(bytes)
        try {
            System.setOut(sink)
            System.setErr(sink)
            Assistant.run(Request("synthetic-private-abc","review",png="aW1hZ2UtY2FuYXJ5"),"test-only-123") {}
            assertFails { Assistant.run(Request("synthetic-private-abc","check",Provider.CLAUDE,"test",hardCostCap=true),"test-only-123") {} }
            assertFails { Assistant.parse(Provider.OPENAI,sequenceOf("data: synthetic-private-abc")) {} }
        } finally { System.setOut(originalOut); System.setErr(originalErr) }
        for (sentinel in listOf("aW1hZ2UtY2FuYXJ5","synthetic-private-abc","test-only-123"))
            assertFalse(bytes.toString().contains(sentinel))
    }

    @Test fun liveLocalVision() {
        val model = System.getenv("FOLIO_TEST_VISION_MODEL")
        assumeTrue(model != null)
        assertTrue(model in Assistant.installed())
        val image = java.io.File("../docs/qa/tablet-page.png")
        val request = Request("","Is this a graph, a face or a tree? Respond with one word.", Provider.OLLAMA,model!!,
            png=java.util.Base64.getEncoder().encodeToString(image.readBytes()),maxTokens=256)
        val output = StringBuilder()
        val answer = Assistant.run(request) { output.append(it) }
        assertContains(answer.text.lowercase(), "graph")
        assertEquals(answer.text,output.toString())
        assertTrue((answer.usage.output ?: 0) > 0)
        println("Synthetic page response, input and output tokens: ${answer.usage.input}, ${answer.usage.output}")
    }

    @Test fun liveLocalInference() {
        val model = System.getenv("FOLIO_TEST_LOCAL_MODEL")
        assumeTrue(model != null)
        assertTrue(model in Assistant.installed())
        val r = Request("Six visits in four minutes.","Reply with just the number of visits.",Provider.OLLAMA,model!!,maxTokens=256)
        val text = StringBuilder()
        val result = Assistant.run(r) { text.append(it) }
        assertEquals(result.text,text.toString())
        assertTrue(result.text.isNotBlank())
        assertTrue((result.usage.output ?: 0) > 0)
        assertFailsWith<AssistantError> { Assistant.run(r.copy(png="aW1hZ2U=")) {} }
        assertFailsWith<AssistantError> { Assistant.run(r.copy(model="folio-test-missing:nonexistent")) {} }
        val stop = Cancel()
        assertFailsWith<java.util.concurrent.CancellationException> {
            Assistant.run(r,cancellation=stop) { stop.stop() }
        }
    }
}
