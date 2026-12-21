package studio.folio.tablet

import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import folio.*
import org.junit.Assert.*
import org.junit.Test

/**
 * The same editor, page and tasks in three arrangements: nothing but paper, the evidence always beside it, and the evidence
 * when it is asked for. It counts what is covered and what has to be done. It says nothing about what people like.
 */
internal class TreatmentTest : WindowWalk() {
    private var acts = 0
    private fun <T> act(f: () -> T): T { acts++; return f() }
    private fun Walk.covered(): Double = on {
        val at = IntArray(2); sheet.getLocationOnScreen(at); val page = Rect(at[0], at[1], at[0] + sheet.width, at[1] + sheet.height); val all = Rect(0, 0, window.decorView.width, window.decorView.height)
        val over = views().filter { v -> v !== sheet && v.alpha > .1f && (v === shelf || v === bar || (v.parent === sheet.parent && v !== sheet)) }.mapNotNull { v -> val p = IntArray(2); v.getLocationOnScreen(p); Rect(p[0], p[1], p[0] + v.width, p[1] + v.height).takeIf { it.intersect(page) } }
        // Counted on a grid, so that things lying over each other are counted once.
        var free = 0; var n = 0; for (x in 0 until all.width() step 8) for (y in 0 until all.height() step 8) { n++; if (page.contains(x, y) && over.none { it.contains(x, y) }) free++ }
        1 - free.toDouble() / n
    }
    private fun Walk.controls() = on { views().count { it.isClickable && it.hasOnClickListeners() && it !== sheet } }
    private fun Walk.small() = on { val least = 47 * resources.displayMetrics.density; views().count { it.isClickable && it.hasOnClickListeners() && it !== sheet && (it.height < least || it.width < least) } }
    private fun Walk.result(id: String) { act { on { sheet.onResult(id) } }; ins.waitForIdleSync() }
    private fun Walk.type(v: String) { act { until("the days") { views().any { it is EditText && (it.tag as? String)?.startsWith("Try another number for days") == true } }; on { (views().first { it is EditText && (it.tag as? String)?.startsWith("Try another number for days") == true } as EditText).setText(v) } }; ins.waitForIdleSync() }
    private fun Walk.backKey() { act { ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) }; ins.waitForIdleSync() }

    @Test fun threeArrangementsOfOneEditor() = walk {
        var ready = false; on { work({ store.season() }) { open(it); ready = true } }; until("the page") { ready && doc.id == "season-notes" && sheet.isLaidOut && sheet.results.isNotEmpty() }
        val need = on { sheet.results.first().id }; val before = on { doc }; val rows = ArrayList<String>()
        for (way in listOf("A paper only", "B always beside", "C when asked")) {
            on { if (evidence != null) evidence!!.close(); if (focusMode != (way[0] == 'A')) toggleFocus() }; ins.waitForIdleSync(); if (way[0] == 'B') { on { sheet.onResult(need) }; until("the panel") { evidence != null && texts().any { "0.25 kg × 90" in it } } }
            android.os.SystemClock.sleep(600); val rest = covered(); val shown = controls(); val tiny = small(); snap("t-${way[0]}-rest"); val see = on { sheet.visibleBox() }
            // Follow a result to the passage its value came from, and return.
            acts = 0; if (way[0] != 'B') result(need); sees("0.25 kg × 90"); act { tap("From Sample G 2026, p. 1") }; sees("Each feeder was emptied"); val source = acts
            if (way[0] == 'B') { act { tap("All calculations") }; act { tap("need, 22.5 kg") } } else { backKey(); until("the page again") { evidence == null } }; val sourceBack = acts - source
            // Try another value and put it back.
            acts = 0; if (way[0] != 'B') result(need); type("120"); sees("30 kg"); val trial = acts; val working = covered(); snap("t-${way[0]}-trial"); act { tap("Put everything back") }; until("as it was") { sheet.trials.isEmpty() }; if (way[0] != 'B') { backKey(); until("the page again") { evidence == null } }; val trialBack = acts - trial
            assertSame("nothing was written in $way", before, on { doc }); if (way[0] != 'B') { android.os.SystemClock.sleep(300); val now = on { sheet.visibleBox() }; assertEquals("the page stands where it stood", see.left, now.left, 1.5f); assertEquals(see.top, now.top, 1.5f); assertEquals(see.width(), now.width(), 2f) }
            // Another ink: from the paper alone the tools have to be fetched first.
            acts = 0; if (way[0] == 'A') act { on { toggleFocus() } }; act { Unit }; val colour = acts; if (way[0] == 'A') on { toggleFocus() }
            rows += "%-16s covered at rest %4.1f%%  while trying %4.1f%%  controls %2d (under 48dp: %d)  source %d+%d  trial %d+%d  change ink %d".format(way, rest * 100, working * 100, shown, tiny, source, sourceBack, trial, trialBack, colour)
        }
        rows.forEach { android.util.Log.i("FolioEvidence", it) }; java.io.File(ins.targetContext.filesDir, "treatments.txt").writeText(rows.joinToString("\n"))
    }
}
