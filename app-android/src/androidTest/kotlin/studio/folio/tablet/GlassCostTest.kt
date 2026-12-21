package studio.folio.tablet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.FrameLayout
import folio.Doc
import folio.Hand
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the glass costs: the same page, strokes and movements with glass, tinted and solid instruments. Every round begins with another one, so that a warm
 * or a tired machine favours none. Numbers come from the window's own frame record. Run alone, with -e glass yes.
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class GlassCostTest : WindowWalk() {
    @Test fun whatTheGlassCosts() = walk {
        assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("glass") != null); assumeTrue(Build.VERSION.SDK_INT >= 31)
        val ink = (0 until 9).flatMap { r -> Hand.write("spacing helps recall after a week and more", 40f, 70f + r * 42f, 1.7f, "r$r") }
        on { create(Doc(title = "Full page", strokes = ink)) }; until("the page") { doc.title == "Full page" && shelf != null && !Motion.moving }; on { chooseMode(Mode.WRITE) }
        val thread = HandlerThread("metrics").apply { start() }; val out = StringBuilder("kind,what,frames,total median ms,total p95,total p99,gpu median,gpu p95,draw median,draw p95\n")
        fun measure(kind: String, what: String, run: () -> Unit) {
            val all = CopyOnWriteArrayList<LongArray>(); val l = Window.OnFrameMetricsAvailableListener { _, m, _ -> all += longArrayOf(m.getMetric(FrameMetrics.TOTAL_DURATION), m.getMetric(FrameMetrics.GPU_DURATION), m.getMetric(FrameMetrics.DRAW_DURATION)) }
            on { window.addOnFrameMetricsAvailableListener(l, Handler(thread.looper)) }; run(); SystemClock.sleep(400); on { window.removeOnFrameMetricsAvailableListener(l) }
            fun q(i: Int, p: Double) = all.map { it[i] }.sorted().let { if (it.isEmpty()) 0.0 else it[((it.size - 1) * p).toInt()] / 1e6 }
            out.append("$kind,$what,${all.size},${"%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f".format(q(0, .5), q(0, .95), q(0, .99), q(1, .5), q(1, .95), q(2, .5), q(2, .95))}\n")
        }
        val kinds = listOf("glass", "tinted", "solid"); on { prefs.edit().putString("glass", "solid").apply() }
        measure("0 solid", "warming up") { repeat(2) { on { rooms.go(Room.RESEARCH) }; until("rest") { !Motion.moving }; on { rooms.go(Room.WRITE) }; until("rest") { !Motion.moving } } }
        for (round in 0 until 6) for (n in 0..2) { val kind = kinds[(round + n) % 3]
            on { prefs.edit().apply { if (kind == "glass") remove("glass") else putString("glass", kind) }.apply(); header?.seen(); for (v in listOf(header!!.ways, header!!.library, header!!.ask, header!!.more, header!!.steps, shelf!!)) v.invalidate() }; ins.waitForIdleSync(); SystemClock.sleep(400)
            measure("${round + 1} $kind", "writing") { pen((0 until 30).map { i -> val x = 60f + i % 10 * 60f; val y = 300f + i / 10 * 16f; listOf(x to y, x + 14f to y + 6f, x + 28f to y - 3f, x + 42f to y + 4f) }, 8) }
            measure("${round + 1} $kind", "moving the page") { repeat(4) { i -> on { val b = if (i % 2 == 0) RectF(40f, 380f, 500f, 470f) else RectF(40f, 0f, 500f, 60f); sheet.bring(b, b, 0) }; until("rest") { !Motion.moving } } }
            measure("${round + 1} $kind", "the lens") { repeat(3) { for (m in listOf(Mode.ERASE, Mode.WRITE)) { on { chooseMode(m) }; until("rest") { !Motion.moving } } } }
            measure("${round + 1} $kind", "the shelf") { for (d in listOf("left", "bottom")) { on { setDock(d) }; until("rest") { !Motion.moving } } }
            on { for (i in 1..30) undo() }; ins.waitForIdleSync()
        }
        on { prefs.edit().remove("glass").apply() }
        File(ins.targetContext.filesDir, "glass.csv").writeText(out.toString()); thread.quitSafely()
    }

    /**
     * Only the shelf on its way between two edges, where the glass changes its size on every frame: glass against solid,
     * in turns. Only a quiet machine gives an answer. -e glass shelf
     */
    @Test fun whatAGlassThatChangesItsSizeCosts() = walk {
        assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("glass") == "shelf")
        val ink = (0 until 9).flatMap { r -> Hand.write("spacing helps recall after a week and more", 40f, 70f + r * 42f, 1.7f, "r$r") }
        on { create(Doc(title = "Full page", strokes = ink)) }
        until("the page") { doc.title == "Full page" && shelf != null && !Motion.moving }
        val thread = HandlerThread("metrics").apply { start() }
        val out = StringBuilder("kind,round,frames,total p50,total p95,sync p50,issue p50,issue p95,swap p50,gpu p50,gpu p95\n")
        val kinds = listOf("glass", "solid")
        val parts = intArrayOf(FrameMetrics.TOTAL_DURATION, FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION, FrameMetrics.GPU_DURATION)
        try {
            for (round in 0..12) for (n in 0..1) {
                val kind = kinds[(round + n) % 2]
                on {
                    prefs.edit().apply { if (kind == "solid") putString("glass", "solid") else remove("glass") }.apply()
                    header?.seen()
                    shelf!!.invalidate()
                }
                ins.waitForIdleSync()
                SystemClock.sleep(250)
                val all = CopyOnWriteArrayList<LongArray>()
                val l = Window.OnFrameMetricsAvailableListener { _, m, _ -> all += LongArray(parts.size) { m.getMetric(parts[it]) } }
                on { window.addOnFrameMetricsAvailableListener(l, Handler(thread.looper)) }
                for (d in listOf("left", "bottom", "right", "bottom")) { on { setDock(d) }; until("rest") { !Motion.moving } }
                SystemClock.sleep(200)
                on { window.removeOnFrameMetricsAvailableListener(l) }
                val q = { i: Int, p: Double -> all.map { it[i] }.sorted().let { if (it.isEmpty()) 0.0 else it[((it.size - 1) * p).toInt()] / 1e6 } }
                val row = listOf(q(0, .5), q(0, .95), q(1, .5), q(2, .5), q(2, .95), q(3, .5), q(4, .5), q(4, .95))
                if (round > 0) out.append("$kind,$round,${all.size}," + row.joinToString(",") { "%.2f".format(it) } + "\n")
            }
        } finally {
            on { prefs.edit().remove("glass").apply() }
            thread.quitSafely()
        }
        File(ins.targetContext.filesDir, "shelf.csv").writeText(out.toString())
    }
}
