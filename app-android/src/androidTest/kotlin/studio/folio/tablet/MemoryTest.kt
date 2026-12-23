package studio.folio.tablet

import android.content.ComponentCallbacks2
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import folio.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** What Folio holds for looking at pages is given back when nobody looks, and comes back by itself. */
@RunWith(AndroidJUnit4::class)
internal class MemoryTest : WindowWalk() {
    /** The continuous view of a short notebook, with every page on the screen drawn. */
    private fun Walk.allPages(): PageList {
        val saved = on { store.save(Doc(title = "Synthetic", pages = 3, strokes = (0 until 3).map { p ->
            Stroke(id = "p$p", page = p, samples = listOf(Sample(100f, 200f), Sample(300f, 260f))) })).doc }
        on { open(saved) }
        until("the notebook") { doc.id == saved.id && pageReady }
        on { continuousView() }
        until("the pages") { pageList?.let { it.childCount > 0 && it.drawn >= it.childCount } == true }
        return on { pageList!! }
    }

    @Test fun theContinuousViewEndsWithTheScreenItWasOn() = walk {
        val list = allPages()
        run.recreate()
        until("the new screen") { pageReady }
        until("the old view has ended") { list.ended }
        assertEquals("Its pictures are gone", 0, list.heldBytes)
        assertNull(on { pageList })
    }

    /** Folio leaves the screen, as it does when another app opens, and Android says that nobody sees it. */
    private fun Walk.outOfSight() { run.moveToState(Lifecycle.State.CREATED); on { onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) } }

    @Test fun thePagesOfTheContinuousViewGoAndComeBackWithoutScrolling() = walk {
        val list = allPages(); assertTrue(list.heldBytes > 0)
        outOfSight()
        assertEquals(0, list.heldBytes)
        val before = on { list.drawn }
        run.moveToState(Lifecycle.State.RESUMED)
        until("the pages again") { list.drawn - before >= list.childCount }
        assertTrue(list.heldBytes > 0)
    }

    @Test fun thePiecesOfAPaperGoButItsSmallCopyStays() = walk {
        val bytes = this@MemoryTest.page(listOf("Synthetic text for this test.")).toByteArray(Charsets.ISO_8859_1)
        val paper = on { store.save(Doc(title = "Synthetic paper", kind = Kind.PDF, pdfHash = store.putBlob(bytes.inputStream()))).doc }
        on { open(paper) }
        until("the paper") { doc.id == paper.id && sheet.pdf?.let { it.heldBytes > 0 && it.hasOverview } == true }
        val tiles = on { sheet.pdf!! }
        outOfSight()
        assertEquals(0, tiles.heldBytes); assertTrue("Something to show at once", tiles.hasOverview)
        run.moveToState(Lifecycle.State.RESUMED)
        until("the pieces again") { sheet.pdf!!.heldBytes > 0 }
    }

    /** A page with enough ink for two recorded blocks and a few strokes more. */
    private fun Walk.fullPage(): Doc {
        val ink = (0 until RECENT_STROKES * 2 + 5).map { i -> val x = 60f + i % 12 * 60f; val y = 120f + i / 12 * 60f
            Stroke(id = "s$i", order = i.toLong(), samples = listOf(Sample(x, y), Sample(x + 30f, y + 20f))) }
        val full = on { store.save(Doc(title = "Synthetic", strokes = ink)).doc }
        on { open(full) }
        until("the recorded ink") { doc.id == full.id && sheet.inkBlocks > 0 }
        return on { doc }
    }

    @Test fun recordedInkGoesAndIsMadeAgainFromTheSameStrokes() = walk {
        val full = fullPage()
        outOfSight()
        assertEquals(0, on { sheet.inkBlocks }); assertEquals("No stroke is lost", full.strokes, on { doc.strokes })
        run.moveToState(Lifecycle.State.RESUMED)
        until("the ink recorded again") { sheet.inkBlocks > 0 }
        assertEquals(full.strokes, on { doc.strokes }); assertEquals(full.strokes, on { store.get(full.id)!!.strokes })
    }

    @Test fun recordedInkStaysWhileThePenIsDown() = walk {
        fullPage()
        on {
            val now = android.os.SystemClock.uptimeMillis()
            fun pen(action: Int) = android.view.MotionEvent.obtain(now, now, action, 1,
                arrayOf(android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS }),
                arrayOf(android.view.MotionEvent.PointerCoords().apply { x = sheet.width / 2f; y = sheet.height / 2f; pressure = .5f }),
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0).let { e -> sheet.dispatchTouchEvent(e); e.recycle() }
            pen(android.view.MotionEvent.ACTION_DOWN)
            try { assertTrue("The pen is down", sheet.inputActive); val had = sheet.inkBlocks; sheet.release(); assertTrue(had > 0); assertEquals(had, sheet.inkBlocks) }
            finally { pen(android.view.MotionEvent.ACTION_CANCEL) }
        }
    }

    @Test fun aPictureThatDoesNotFitIsReportedAndTheNextTaskRuns() = walk {
        for (long in listOf(false, true)) {
            var said: Exception? = null; var next = false
            on { work<Unit>({ throw OutOfMemoryError("synthetic") }, { said = it }, long) { fail("It did not finish") } }
            on { work({ 1 }, long = long) { next = true } }
            until("the next task") { next }
            assertTrue("$said", said?.cause is OutOfMemoryError)
        }
    }

    @Test fun anExportThatRunsOutOfMemoryLeavesTheExistingFileAndSaysSo() = walk {
        val (file, uri) = on { pickedFile("kept-${uid()}.pdf") }
        try {
            file.writeText("before")
            on { pendingOutput = { throw OutOfMemoryError("synthetic") }; deliver(EXPORT, uri) }
            sees("The existing file was not changed.")
            assertEquals("before", file.readText())
        } finally { file.delete() }
    }

    @Test fun comparedPagesAreCountedBySize() {
        val held = PairPictures(1_000_000)
        // Each pair takes 2 x 200 x 500 x 4 = 800,000 bytes, so there is never room for two.
        for (i in 0 until 4) { held.put("$i", createBitmap(200, 500) to createBitmap(200, 500)); assertTrue(held.size() <= 1_000_000) }
        assertNotNull(held["3"]); assertNull(held["2"])
    }
}
