package studio.folio.tablet

import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Where the pen toolbar and each of its tools really are in every frame that is drawn, for all six ways between its three forms, each
 * also turned round at a quarter, half and three quarters of the way. It asserts little by itself: scripts/motion-report.py reads the trace
 * and says where something jumps, stops dead or is there twice. The same test runs on any version, so two of them can be compared.
 */
class MotionTraceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val out = ConcurrentLinkedQueue<String>()
    private var scene = "start"
    private class State(val name: String, val go: DeskFixtureActivity.() -> Unit)
    private val a = State("A") { if (collapsed) minimize(false); setDock("bottom") }; private val b = State("B") { if (collapsed) minimize(false); setDock("right") }; private val c = State("C") { minimize(true) }

    /** The tray itself, between whole pixels, where a version can say so. Older ones know whole pixels only. */
    private val drawn = Palette::class.java.methods.firstOrNull { it.name.startsWith("getDrawn") && it.parameterCount == 0 }
    private fun tray(v: View): android.graphics.RectF = (drawn?.invoke(v) as? android.graphics.RectF) ?: android.graphics.RectF(v.left + v.translationX, v.top + v.translationY, v.right + v.translationX, v.bottom + v.translationY)

    @Test fun trace() {
        val what = InstrumentationRegistry.getArguments().getString("trace") ?: return
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            fun <T> on(fn: DeskFixtureActivity.() -> T): T { var x: T? = null; run.onActivity { x = it.fn() }; @Suppress("UNCHECKED_CAST") return x as T }
            var ready = false; repeat(100) { if (!ready) { SystemClock.sleep(80); on { ready = status != null && shelf?.isLaidOut == true } } }; assertTrue(ready)
            val opened = CountDownLatch(1); on { work({ store.save(kitPage()).doc }) { open(it, 6); if (autoHide) toggleAuto(); opened.countDown() } }; assertTrue(opened.await(10, TimeUnit.SECONDS)); SystemClock.sleep(900)
            val strokes = on { doc.strokes }; val zoom = on { sheet.zoomPercent }; val thread = HandlerThread("frames").apply { start() }
            val metrics = Window.OnFrameMetricsAvailableListener { _, m, _ -> out += "metric,$scene,${m.getMetric(FrameMetrics.VSYNC_TIMESTAMP) / 1000},${m.getMetric(FrameMetrics.TOTAL_DURATION) / 1000},${m.getMetric(FrameMetrics.ANIMATION_DURATION) / 1000},${m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1000},${m.getMetric(FrameMetrics.DRAW_DURATION) / 1000},${m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) / 1000}" }
            var layouts = 0
            on { window.addOnFrameMetricsAvailableListener(metrics, Handler(thread.looper)); val v = window.decorView.viewTreeObserver; v.addOnGlobalLayoutListener { layouts++ }
                v.addOnPreDrawListener(ViewTreeObserver.OnPreDrawListener { val s = shelf as? ViewGroup; if (s != null) { val t = SystemClock.uptimeNanos() / 1000; val at = android.view.animation.AnimationUtils.currentAnimationTimeMillis(); val b = tray(s); out += "panel,$scene,$t,$at,${b.left},${b.top},${b.width()},${b.height()},$layouts"
                    for (i in 0 until s.childCount) { val k = s.getChildAt(i); if (k.visibility == View.VISIBLE && k.alpha > 0f) out += "tool,$scene,$t,${(k.tag ?: k.contentDescription ?: "child").toString().replace(',', ' ').replace('\n', ' ').take(24)},${s.left + s.translationX + k.left + k.translationX},${s.top + s.translationY + k.top + k.translationY},${k.width},${k.height},${k.alpha}" } }; true }) }
            fun rect() = on { tray(shelf!!).let { floatArrayOf(it.left, it.top, it.right, it.bottom) } }
            fun still(): FloatArray { var last = rect(); var same = 0; val end = SystemClock.uptimeMillis() + 4000; while (same < 8 && SystemClock.uptimeMillis() < end) { SystemClock.sleep(40); val now = rect(); same = if (now.zip(last).all { (x, y) -> kotlin.math.abs(x - y) < .01f }) same + 1 else 0; last = now }; return last }
            fun settle(s: State) { scene = "quiet"; on { s.go(this) }; still() }
            val ways = listOf(a to b, b to a, a to c, c to a, b to c, c to b)
            for ((from, to) in ways) {
                settle(from); val start = rect(); scene = "${from.name}${to.name}"; on { to.go(this) }; val end = still(); scene = "quiet"
                for (f in listOf(.25f, .5f, .75f)) { settle(from); scene = "${from.name}${to.name}@${(f * 100).toInt()}"; val turned = CountDownLatch(1)
                    on { val d = window.decorView.viewTreeObserver; to.go(this); d.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener { override fun onPreDraw(): Boolean { val v = shelf ?: return true; val now = floatArrayOf(v.left + v.translationX, v.top + v.translationY, v.right + v.translationX, v.bottom + v.translationY); var top = 0f; var under = 0f; for (i in 0..3) { val way = end[i] - start[i]; top += (now[i] - start[i]) * way; under += way * way }
                        if (top / under >= f) { window.decorView.viewTreeObserver.removeOnPreDrawListener(this); out += "turn,$scene,${SystemClock.uptimeNanos() / 1000}"; window.decorView.post { from.go(this@on); turned.countDown() } }; return true } }) }
                    assertTrue(turned.await(5, TimeUnit.SECONDS)); still(); scene = "quiet" }
            }
            // Six changes of mind, faster than any of them can end.
            settle(a); scene = "rapid"; repeat(6) { i -> on { (if (i % 2 == 0) c else b).go(this) }; SystemClock.sleep(90) }; still(); scene = "quiet"
            // A finger takes hold of it on its way, waits, and throws it to the other side.
            settle(a); scene = "grab"; on { b.go(this) }; SystemClock.sleep(110); val grip = on { val s = shelf as ViewGroup; val g = s.findViewWithTag<View>("grip") ?: s; val p = IntArray(2); g.getLocationOnScreen(p); p[0] + g.width / 2f to p[1] + g.height / 2f }; val t = SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float, y: Float) { val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, false); e.recycle() }
            touch(MotionEvent.ACTION_DOWN, grip.first, grip.second); out += "turn,grab,${SystemClock.uptimeNanos() / 1000}"; for (i in 1..6) { SystemClock.sleep(12); touch(MotionEvent.ACTION_MOVE, grip.first - i * 9f, grip.second) }; SystemClock.sleep(160)
            scene = "throw"; val (w, h) = on { panel.width to panel.height }; for (i in 1..9) { SystemClock.sleep(12); touch(MotionEvent.ACTION_MOVE, grip.first - 54 - i * (grip.first - 54) / 10f * .94f, grip.second + i * (h * .5f - grip.second) / 10f) }; out += "turn,throw,${SystemClock.uptimeNanos() / 1000}"; touch(MotionEvent.ACTION_UP, grip.first - 54 - 9 * (grip.first - 54) / 10f * .94f, grip.second + 9 * (h * .5f - grip.second) / 10f); still(); scene = "quiet"; settle(a)
            assertEquals("The writing is as it was", strokes, on { doc.strokes }); assertEquals(zoom, on { sheet.zoomPercent }); on { window.removeOnFrameMetricsAvailableListener(metrics) }; thread.quitSafely()
            out += "screen,${w}x$h,${on { resources.displayMetrics.density }},${on { @Suppress("DEPRECATION") windowManager.defaultDisplay.refreshRate }},$what"; File(ins.targetContext.filesDir, "trace.csv").writeText(out.joinToString("\n"))
        }
    }
}
