package studio.folio.tablet

import androidx.test.ext.junit.runners.AndroidJUnit4
import folio.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch

/** What a person asked for while the page was still being saved happens, also when an exchange ends in between. */
@RunWith(AndroidJUnit4::class)
internal class WaitingActionTest : WindowWalk() {
    @Test fun aRefreshWaitsBehindWhatWasAskedForAndStillHappens() = walk {
        val go = CountDownLatch(1); var ran = 0
        try {
            on { work({ go.await() }) {} }
            on {
                edit(doc.copy(strokes = doc.strokes + Stroke(id = "waiting", samples = listOf(Sample(100f, 200f), Sample(180f, 220f)))))
                // The change made here stands for one that came from another device: only a refresh shows it.
                saved { ran++; store.save(doc.copy(title = "From elsewhere")) }
                refresh()
            }
            assertEquals("The save is still held", 0, ran)
            go.countDown()
            until("what was asked for") { ran > 0 }
            until("the refresh after it") { doc.title == "From elsewhere" }
            assertEquals(1, ran)
        } finally { go.countDown() }
    }
}
