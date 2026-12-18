package studio.folio.tablet

import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.ink.InkSource
import org.junit.Assert.*
import org.junit.Test

/** Milestone B on the real editor, in a fresh synthetic profile. Never opens a person's library. */
class InkSearchRecoveryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun word(id: String, page: Int, order: Long, y: Float, transcript: String = "") = Stroke(id = id, page = page,
        order = order, transcript = transcript, samples = listOf(Sample(200f, y, 0, .5f), Sample(260f, y + 40f, 20, .7f),
            Sample(320f, y, 40, .6f)))

    private fun withEditor(block: (ActivityScenario<DeskFixtureActivity>) -> Unit) {
        val intent = Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid().toString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            await(run) { it.status != null }
            block(run)
        }
    }

    private fun await(run: ActivityScenario<DeskFixtureActivity>, what: String = "condition", test: (DeskFixtureActivity) -> Boolean) {
        var ok = false
        for (i in 1..160) {
            run.onActivity { ok = test(it) }
            if (ok) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $what")
    }

    private fun persisted(run: ActivityScenario<DeskFixtureActivity>) =
        await(run, "save") { it.store.get(it.doc.id) == it.doc }

    @Test fun aSearchResultOpensTheReviewedInkOnEachPageAndBackReturnsToTheSearch() = withEditor { run ->
        run.onActivity { host ->
            host.edit(Doc(id = host.doc.id, title = "Seminar", pages = 3, strokes = listOf(
                word("w0", 0, 1, 700f, "quartz"), word("w1", 1, 2, 120f, "quartz vein"), word("w2", 2, 3, 400f, "quartz"),
                word("plain", 1, 4, 600f))), targetPage = 0)
        }
        persisted(run)
        run.onActivity { host ->
            val hit = host.store.search("quartz").single()
            assertEquals(InkSource.REVIEWED_ANCHOR, hit.ink?.source)
            val matches = host.inkMatches(hit.doc, "quartz")
            assertEquals(listOf(0, 1, 2), matches.map { it.target.page })
            host.openInk(hit, matches, "quartz", 0)
        }
        await(run, "highlight on page 1") { it.page == 0 && it.sheet.flash.isNotEmpty() }
        run.onActivity { host ->
            val band = host.sheet.flash.single()
            assertTrue("The band covers the stroke, not the page", band.bottom - band.top < .2f)
            assertTrue(band.top * host.pageHeight <= 700f && band.bottom * host.pageHeight >= 740f)
            assertEquals(0 to 3, host.inkPosition())
            host.stepInk(1)
        }
        await(run, "second page") { it.page == 1 && it.sheet.flash.isNotEmpty() }
        // The ink of the next match is erased after the search: nothing else may be highlighted.
        run.onActivity { host ->
            host.edit(host.doc.copy(strokes = host.doc.strokes.filter { it.id != "w2" }))
            host.stepInk(1)
        }
        await(run, "refreshed matches") { it.inkPosition()?.second == 2 }
        run.onActivity { host ->
            assertTrue(host.page in 0..1)
            assertTrue(host.backToResults())
            assertNull(host.inkPosition())
        }
        await(run, "library with the query") { it.librarySheet?.isShowing == true }
        run.onActivity { host ->
            fun fields(view: android.view.View): List<String> = when (view) {
                is android.widget.EditText -> listOf(view.text.toString())
                is android.view.ViewGroup -> (0 until view.childCount).flatMap { fields(view.getChildAt(it)) }
                else -> emptyList()
            }
            assertTrue(fields(host.librarySheet!!.window!!.decorView).contains("quartz"))
            host.librarySheet?.dismiss()
        }
    }

    @Test fun aRecordedSelectionHighlightsEveryStrokeItCovered() = withEditor { run ->
        run.onActivity { host ->
            host.edit(Doc(id = host.doc.id, strokes = listOf(word("a", 0, 1, 300f, "pressure"), word("b", 0, 2, 300f).copy(dx = 140f),
                word("c", 0, 3, 420f))))
        }
        persisted(run)
        run.onActivity { host ->
            host.handwriting.remember(host.doc.id, "a", "pressure", listOf("a", "b", "c"))
            val hit = host.store.search("pressure").single()
            val match = host.inkMatches(hit.doc, "pressure").single()
            assertEquals(InkSource.REVIEWED_GROUP, match.target.source)
            assertEquals(listOf("a", "b", "c"), match.target.strokes)
            host.openInk(hit, listOf(match), "pressure", 0)
        }
        await(run, "group highlight") { it.sheet.flash.size == 2 }
        run.onActivity { host -> host.endInkSession(); assertTrue(host.sheet.flash.isEmpty()) }
    }

    @Test fun copyingEarlierInkIsOneUndoableEditWithFreshIdsAndRefusedWhenStale() = withEditor { run ->
        val a = word("a", 0, 1, 200f)
        val b = word("b", 0, 2, 500f).copy(group = "g", scale = 1.3f)
        run.onActivity { host -> host.edit(Doc(id = host.doc.id, strokes = listOf(a, b))) }
        persisted(run)
        run.onActivity { host -> host.edit(host.doc.copy(strokes = listOf(a))) }
        persisted(run)
        lateinit var current: Doc
        run.onActivity { host ->
            current = host.doc
            val earlier = host.store.history(host.doc.id).first { r -> r.doc.strokes.any { it.id == "b" } }
            host.copyBack(host.doc, earlier.doc, Recovery(earlier, host.store.headIds(host.doc.id)), listOf(b), 0) {}
        }
        await(run, "copied ink") { it.doc.strokes.size == 2 }
        run.onActivity { host ->
            val copy = host.doc.strokes.last()
            assertNotEquals("b", copy.id)
            assertNotEquals("g", copy.group)
            assertEquals(b.samples, copy.samples)
            assertEquals(b.scale, copy.scale)
            host.undo()
            assertEquals(current, host.doc)
            host.undo(true)
            assertEquals(2, host.doc.strokes.size)
        }
        persisted(run)
        // Preview taken, then the note changes: the copy must be refused.
        run.onActivity { host ->
            val earlier = host.store.history(host.doc.id).first { r -> r.doc.strokes.any { it.id == "b" } }
            val stale = Recovery(earlier, host.store.headIds(host.doc.id))
            val previewed = host.doc
            host.edit(previewed.copy(strokes = previewed.strokes + word("late", 0, 9, 800f)))
            host.copyBack(previewed, earlier.doc, stale, listOf(b), 0) {}
        }
        SystemClock.sleep(800)
        run.onActivity { host -> assertEquals(3, host.doc.strokes.size) }
    }

    @Test fun previewsAreDrawnFromStrokesWithTheChangeMarked() = withEditor { run ->
        run.onActivity { host ->
            val gone = Stroke(id = "gone", color = Color.BLACK, width = 6f, samples = listOf(Sample(100f, 100f), Sample(300f, 100f)))
            val doc = Doc(id = "preview", strokes = listOf(gone))
            val box = RectF(0f, 0f, PAGE_WIDTH, PAGE_HEIGHT)
            val marked = host.pageImage(doc, 0, mapOf("gone" to OVERLAY_REMOVED), box, 384)
            val plain = host.pageImage(doc, 0, emptyMap(), box, 384)
            val s = 384 / PAGE_WIDTH
            // Just above the line, inside the marked box but off the ink itself.
            val x = (200f * s).toInt()
            val y = ((100f - 8f) * s).toInt()
            assertNotEquals(plain.getPixel(x, y), marked.getPixel(x, y))
            assertTrue(Color.red(marked.getPixel(x, y)) > Color.blue(marked.getPixel(x, y)))
            val empty = host.pageImage(doc, null, emptyMap(), box, 384)
            assertEquals(host.settings.paperColor(doc.kind), empty.getPixel(10, 10))
        }
    }

    @Test fun derivedHandwritingDataLivesOutsideTheLibraryAndBackups() = withEditor { run ->
        run.onActivity { host ->
            val file = LocalInk.file(host, host.store.root.name)
            assertTrue(file.path.startsWith(host.noBackupFilesDir.path))
            assertFalse(file.path.startsWith(host.store.root.path))
            host.handwriting.remember("d", "a", "x", listOf("a"))
            assertTrue(file.exists())
            assertFalse(host.inkIndexer.enabled)
            assertTrue("Off by default", host.inkIndexer.languages.isEmpty())
        }
    }
}
