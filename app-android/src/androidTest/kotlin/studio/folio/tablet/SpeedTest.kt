package studio.folio.tablet

import android.os.SystemClock
import android.view.ViewTreeObserver
import folio.Doc
import folio.Hand
import folio.Kind
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** How long it takes until the page one opened is on the display, and until the library answers. A made-up library of 400 documents. Run alone, with -e speed yes. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class SpeedTest : WindowWalk() {
    private fun quantiles(v: List<Double>) = v.sorted().let { s -> fun q(p: Double) = s[((s.size - 1) * p).toInt()]
    "n ${s.size}, p50 ${"%.1f".format(q(.5))}, p95 ${"%.1f".format(q(.95))}, p99 ${"%.1f".format(q(.99))}, worst ${"%.1f".format(s.last())} ms" }
    @Test fun openingAndSearching() = walk {
        assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("speed") != null); val out = StringBuilder(); val words = listOf("attention", "memory", "retrieval", "grain", "annealing", "garden", "lecture", "recall", "spacing", "novelty")
        val ready = CountDownLatch(1); on { work({ for (i in 0 until 400) { val w = words[i % 10]; store.save(if (i % 4 == 0) Doc(id = "ink$i", title = "Note $i on $w", project = "P${i % 7}", strokes = Hand.write("the $w of page $i", 60f, 150f, 2f, "a$i") + Hand.write("and what it leaves out again", 60f, 230f, 2f, "b$i") + Hand.write("to be read once more", 60f, 310f, 2f, "c$i"))
            else Doc(id = "text$i", title = "Draft $i on $w", kind = Kind.DRAFT, project = "P${i % 7}", text = "# $w $i\n\n" + (0 until 12).joinToString("\n\n") { p -> "Paragraph $p says something about $w and ${words[(i + p) % 10]}, with numbers like ${i * p}." })) } }) { ready.countDown() } }; check(ready.await(180, TimeUnit.SECONDS))
        fun open(id: String): Double { val done = CountDownLatch(1); var end = 0L; var start = 0L; on { start = SystemClock.elapsedRealtimeNanos(); work({ store.get(id)!! }) { open(it) }
                window.decorView.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener { override fun onPreDraw(): Boolean { if (doc.id == id && (textMode || pageReady && sheet.isLaidOut)) { val o = window.decorView.viewTreeObserver; o.removeOnPreDrawListener(this); o.registerFrameCommitCallback { end = SystemClock.elapsedRealtimeNanos(); done.countDown() } }; return true } }) }
            check(done.await(8, TimeUnit.SECONDS)) { "$id never came" }; SystemClock.sleep(120); return (end - start) / 1e6 }
        open("ink0"); open("text1"); val ink = (1..40).map { open("ink${(it * 4) % 400}") }; val text = (1..40).map { open("text${(it * 4 + 1) % 400}") }
        out.append("open a handwritten note, request to frame on display: ${quantiles(ink)}\nopen a draft, with the screen made anew: ${quantiles(text)}\n")
        val shown = ArrayList<Double>(); val whole = ArrayList<Double>()
        for (k in 0 until 100) {
            val q = words[k % 10] + if (k % 3 == 0) " ${words[(k + 3) % 10]}" else ""; val short = (k / 10 + k) % 2 == 0; val done = CountDownLatch(1)
            on { val t = SystemClock.elapsedRealtimeNanos(); work({ if (short) store.search(q, 12) else store.search(q) }) { (if (short) shown else whole) += (SystemClock.elapsedRealtimeNanos() - t) / 1e6; done.countDown() } }
            check(done.await(8, TimeUnit.SECONDS))
        }
        // What really happens: a few strokes are saved, then something is looked for. The check for held back results is new each time.
        val after = ArrayList<Double>()
        for (k in 0 until 30) {
            val done = CountDownLatch(1)
            on {
                work({ store.save(Doc(id = "fresh", title = "Just written", strokes = Hand.write("stroke $k", 60f, 150f, 2f, "f$k"))) }) {
                    val t = SystemClock.elapsedRealtimeNanos()
                    work({ store.search(words[k % 10], 12) }) { after += (SystemClock.elapsedRealtimeNanos() - t) / 1e6; done.countDown() }
                }
            }
            check(done.await(30, TimeUnit.SECONDS))
        }
        // Research, Explore, Ask and boards all begin with the whole library. Only the note just written has changed.
        val listing = ArrayList<Double>()
        for (k in 0 until 20) {
            val done = CountDownLatch(1)
            on { work({ store.save(Doc(id = "fresh", title = "Just written", strokes = Hand.write("line $k", 60f, 150f, 2f, "g$k"))); val t = SystemClock.elapsedRealtimeNanos(); store.list(); (SystemClock.elapsedRealtimeNanos() - t) / 1e6 }) { if (k > 0) listing += it; done.countDown() } }
            check(done.await(60, TimeUnit.SECONDS))
        }
        out.append("the whole library after a change, first left out: ${quantiles(listing)}\n")
        out.append("search right after writing: ${quantiles(after)}\n")
        out.append("search in 400 documents, the 12 that are shown: ${quantiles(shown)}\n")
        out.append("search in 400 documents, up to 100: ${quantiles(whole)}\n"); File(ins.targetContext.filesDir, "speed.txt").writeText(out.toString()); println("SPEED\n$out")
    }
}
