package studio.folio.tablet

import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.Sample
import folio.Stroke
import org.junit.Assert.*
import org.junit.Test

class PagePerformanceTest {
    // Time just the synchronous page update in undo and redo, excluding the
    // input dispatcher, database, background saving and hardware renderer.
    @Test fun undoRedoOnDensePage() {
        val base = Doc(strokes = List(10_000) { i ->
            Stroke(id = "s$i", order = i.toLong(), samples = List(8) { j ->
                Sample(20f + (i % 100)*6 + j*.25f, 30f + (i/100)*4, j*5L)
            })
        })
        val longer = base.copy(strokes = base.strokes + Stroke(id="last", order=10_000L,
            samples=listOf(Sample(120f,120f))))
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                val page = a.page
                page.show(longer,0)
                fun change(doc: Doc): Long {
                    val start = System.nanoTime()
                    page.show(doc,0)
                    return System.nanoTime()-start
                }
                repeat(3) { change(base); change(longer) }
                val undo = LongArray(20)
                val redo = LongArray(20)
                for (i in undo.indices) {
                    undo[i] = change(base)
                    redo[i] = change(longer)
                }
                for ((action, values) in listOf("undo" to undo, "redo" to redo)) {
                    values.sort()
                    Log.i("FolioDense","$action n=20 p50_ns=${values[9]} p95_ns=${values[18]} max_ns=${values.last()}")
                }
                var chosen = listOf<Stroke>()
                page.onSelection = { chosen = it }
                assertTrue(page.execute(PageAction.SELECT))
                assertEquals("last",chosen.last().id)
                page.selected = emptySet()
                page.show(base,0)
                assertTrue(page.execute(PageAction.SELECT))
                assertTrue(chosen.isNotEmpty())
                assertFalse(chosen.any { it.id=="last" })
                page.selected = emptySet()
                page.show(a.doc,0)
            }
        }
    }
}
