package studio.folio.tablet

import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch

/** Handwriting reaches the disk while a long import is still running. */
internal class SavesComeFirstTest : WindowWalk() {
    @Test fun aStrokeIsSavedWhileAPaperIsStillBeingReadIn() = walk {
        var ready = false; on { work({ store.save(Doc(title = "Open note")).doc }) { open(it); ready = true } }; until("a note") { ready && doc.title == "Open note" && sheet.isLaidOut }
        val hold = CountDownLatch(1); var finished = false
        try {
            on { work({ hold.await() }, long = true) { finished = true } }
            pen(listOf((0..20).map { 100f + it * 10f to 300f })); until("the stroke on the page") { doc.strokes.size == 1 }
            until("the stroke on the disk") { store.get(doc.id)!!.strokes.size == 1 }; assertFalse("the import is still running", finished)
        } finally { hold.countDown() }
        until("the import is done") { finished }
    }
}
