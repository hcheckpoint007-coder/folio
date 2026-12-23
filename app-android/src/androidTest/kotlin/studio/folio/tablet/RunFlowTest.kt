package studio.folio.tablet

import android.widget.EditText
import folio.Doc
import folio.Kind
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Pause, Change instruction, Stop and Resume on a long job, page by page, with pages held in flight by the test. No model, no network. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class RunFlowTest : WindowWalk() {
    private val pages = listOf("# Chapter One\n- intro", "- more of one", "# Chapter Two\n- two a", "- two b", "# Chapter Three\n- three", "- three b", "- three c", "- three d")
    private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    /** Holds [page] when it is reached until the returned latch is let go. */
    private fun hold(page: String): Pair<CountDownLatch, CountDownLatch> { val at = CountDownLatch(1); val go = CountDownLatch(1)
        runGate = { id -> asked += id; if (id == page && go.count > 0) { at.countDown(); go.await(15, TimeUnit.SECONDS) } }; return at to go }
    @After fun clear() { runGate = null }
    private fun Walk.book() { on { create(Doc(title = "Book", kind = Kind.DRAFT, pages = 8, pageText = pages, pageIds = (1..8).map { "q$it" }, project = "Trip")) }; until("the note") { doc.title == "Book" } }
    private fun Walk.typeInto(text: String) = on { views().filterIsInstance<EditText>().last().setText(text) }

    @Test fun pauseChangeSurviveAKillResumeAndKeepOnce() = walk {
        book(); val (atThree, goThree) = hold("q3")
        on { makePresentation() }; assertTrue(atThree.await(15, TimeUnit.SECONDS)); sees("Working on page 3 of 8")
        tap("Pause"); sees("Pausing after page 3…"); goThree.countDown(); sees("Paused after 3 of 8 pages")
        on { views().first { it.contentDescription == "Edit Page 1 · Chapter One" }.performClick() }; typeInto("my diagram"); tap("Save"); sees("my diagram")

        tap("Change instruction"); typeInto("skip chapter 2, keep my diagram"); tap("Preview")
        sees("Will skip: Page 3 · Chapter Two, Page 4."); sees("Slides already made for them are dropped: Page 3 · Chapter Two."); sees("Kept as made: Page 1 · Chapter One, Page 2.")
        tap("Apply"); sees("Skipped: Page 3 · Chapter Two, Page 4")

        // Resume, then the app is killed while page 6 is in flight: only the run's file is left.
        val (atSix, goSix) = hold("q6"); tap("Resume"); assertTrue(atSix.await(15, TimeUnit.SECONDS))
        on { forgetRuns(); sheets.toList().forEach { it.dismiss() } }; goSix.countDown()
        on { unfinishedWork() }; sees("Interrupted. Check the sources, then resume.")
        val before = asked.size; Thread.sleep(400); assertEquals("nothing restarts by itself", before, asked.size)
        on { store.save(store.get(doc.id)!!.let { it.copy(pageText = it.pageText.toMutableList().also { p -> p[1] = "- more of one, revised" }) }) }
        tap("Resume"); sees("Ready to review: 6 pages made"); sees("revised"); sees("my diagram")
        assertFalse("chapter 2 was never made again", asked.count { it == "q4" } > 0)

        // A page changes during review: Keep names it and writes nothing.
        on { store.save(store.get(doc.id)!!.let { it.copy(pageText = it.pageText.toMutableList().also { p -> p[6] = "- three c, corrected" }) }) }
        tap("Keep"); sees("Page 7 changed since it was read."); assertEquals(0, on { store.list().count { it.title == "Slides · Book" } })
        tap("Read changed pages again"); sees("Ready to review: 6 pages made"); tap("Keep"); sees("Kept as a new note.")
        val slides = on { store.list().single { it.title == "Slides · Book" } }
        assertTrue(slides.text, "my diagram" in slides.text && "corrected" in slides.text && "two a" !in slides.text)
        assertTrue(on { openRuns() }.isEmpty())
    }

    /** Learn Folio is a second screen of the same app, with a library of its own. Closing it ends its own work only. */
    @Test fun closingLearnFolioLeavesTheRunBehindItAlone() = walk {
        book(); val (atThree, goThree) = hold("q3"); on { makePresentation() }; assertTrue(atThree.await(15, TimeUnit.SECONDS))
        // Opened and closed the way a person does it: from Folio, so that the screen behind it stays.
        var learn: PracticeActivity? = null
        fun closed() = learn!!.isDestroyed
        on { PracticeActivity.open(this) }
        val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        until("Learn Folio") { learn = monitor.getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<PracticeActivity>().firstOrNull(); learn?.libraryOpen == true }
        on { learn!!.finish() }; until("Learn Folio closed") { closed() }
        goThree.countDown(); sees("Ready to review: 8 pages made")
        assertEquals("the finished run is on the device", 8, on { openRuns().single().done })
        tap("Keep"); sees("Kept as a new note."); assertEquals(1, on { store.list().count { it.title == "Slides · Book" } })
    }

    @Test fun stopIsImmediateAndFinal() = walk {
        book(); val (atThree, goThree) = hold("q3")
        on { makePresentation() }; assertTrue(atThree.await(15, TimeUnit.SECONDS))
        tap("Stop"); sees("Stopped. Nothing more will be added."); goThree.countDown(); Thread.sleep(400)
        sees("Stopped. Nothing more will be added."); assertFalse(asked.contains("q4")); assertTrue(on { openRuns() }.isEmpty())
        assertEquals(0, on { store.list().count { it.title == "Slides · Book" } })
    }

    @Test fun theKeyboardPausesResumesAndStops() = walk {
        book(); val (atThree, goThree) = hold("q3")
        fun key(code: Int, ctrl: Boolean = false) = on { val meta = if (ctrl) android.view.KeyEvent.META_CTRL_ON else 0
            listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP).forEach { a -> sheets.last().dispatchKeyEvent(android.view.KeyEvent(0, 0, a, code, 0, meta)) } }
        on { makePresentation() }; assertTrue(atThree.await(15, TimeUnit.SECONDS))
        key(android.view.KeyEvent.KEYCODE_SPACE); sees("Pausing after page 3…"); goThree.countDown(); sees("Paused after 3 of 8 pages")
        key(android.view.KeyEvent.KEYCODE_SPACE); sees("Ready to review: 8 pages made")
        on { sheets.toList().forEach { it.dismiss() } }
        val (atThreeAgain, goAgain) = hold("q3"); on { makePresentation() }; assertTrue(atThreeAgain.await(15, TimeUnit.SECONDS))
        key(android.view.KeyEvent.KEYCODE_PERIOD, ctrl = true); sees("Stopped. Nothing more will be added."); goAgain.countDown()
    }
}
