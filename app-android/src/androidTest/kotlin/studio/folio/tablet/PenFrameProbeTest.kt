package studio.folio.tablet

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Measures, and asserts nothing, so the same file runs on the build before and the build after:
 * time spent in the page's own touch handling, frames drawn while writing and through the move of
 * finished ink to the page, and what an open, untouched note costs.
 */
class PenFrameProbeTest {
    private fun List<Double>.at(p: Double) = if (isEmpty()) 0.0 else sorted()[((size - 1) * p).toInt()]

    @Test fun writingFramesHandlingTimeAndIdleCost() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val frames = CopyOnWriteArrayList<Double>()
            val thread = HandlerThread("frames").apply { start() }
            val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
                frames.add(m.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6)
            }
            var w = 0; var h = 0
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0); w = a.page.width; h = a.page.height
                a.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
            }
            SystemClock.sleep(1500)
            for (round in 1..3) {
                frames.clear()
                val handling = ArrayList<Double>()
                val began = SystemClock.uptimeMillis()
                // Forty short strokes, as in quick handwriting: 9 samples 8 ms apart, 40 ms between strokes.
                for (n in 0 until 40) {
                    val x0 = w * .15f + (n % 10) * w * .07f; val y0 = h * .25f + (n / 10) * h * .12f
                    val down = SystemClock.uptimeMillis()
                    for (step in 0..8) {
                        scenario.onActivity { a ->
                            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                            val coords = arrayOf(MotionEvent.PointerCoords().apply { x = x0 + step * 9f; y = y0 + (step % 3) * 14f; pressure = .3f + step * .05f })
                            val action = if (step == 0) MotionEvent.ACTION_DOWN else if (step == 8) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                            val t = System.nanoTime()
                            try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
                            handling.add((System.nanoTime() - t) / 1e6)
                        }
                        SystemClock.sleep(8)
                    }
                    SystemClock.sleep(40)
                }
                val wrote = SystemClock.uptimeMillis() - began
                // Through the pause and the move of the finished ink to the page.
                var settled = -1L
                val lifted = SystemClock.uptimeMillis()
                while (settled < 0 && SystemClock.uptimeMillis() - lifted < 6000) {
                    var ready = false
                    scenario.onActivity { ready = it.page.canChangePaper() && it.page.unsettled == 0 }
                    if (ready) settled = SystemClock.uptimeMillis() - lifted else SystemClock.sleep(8)
                }
                SystemClock.sleep(300)
                val all = frames.toList()
                var saved = 0
                scenario.onActivity { saved = it.doc.strokes.size }
                println("PERF round=$round strokes=$saved writing=${wrote}ms settledAfterLift=${settled}ms " +
                    "handling p50=%.3f p99=%.3f max=%.3f ms (n=%d) ".format(handling.at(.5), handling.at(.99), handling.max(), handling.size) +
                    "frames=%d p50=%.1f p90=%.1f p99=%.1f max=%.1f ms over16.7=%d over33=%d".format(
                        all.size, all.at(.5), all.at(.9), all.at(.99), all.maxOrNull() ?: 0.0, all.count { it > 16.7 }, all.count { it > 33.4 }))
            }
            // An open note that nobody touches.
            SystemClock.sleep(1500)
            frames.clear()
            val cpu = Process.getElapsedCpuTime()
            SystemClock.sleep(5000)
            println("PERF idle 5s: frames=${frames.size} processCpu=${Process.getElapsedCpuTime() - cpu}ms")
            scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
        }
    }
}
