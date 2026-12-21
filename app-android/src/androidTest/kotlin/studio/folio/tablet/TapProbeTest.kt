package studio.folio.tablet

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import org.junit.Test

/** A hundred quick taps, then the screen closes as soon as the page reports it has settled. Runs on any build. */
class TapProbeTest {
    @Test fun aHundredTapsThenLeave() {
        var saved = 0
        repeat(3) { round ->
            ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { a -> a.doc = Doc(); a.page.show(a.doc, 0) }
                SystemClock.sleep(500)
                for (n in 0 until 100) scenario.onActivity { a ->
                    val x = a.page.width / 2f + (n % 10 - 5) * 44f; val y = a.page.height / 2f + (n / 10 - 5) * 44f
                    val down = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f })
                        val e = MotionEvent.obtain(down, down + if (action == MotionEvent.ACTION_UP) 6 else 0, action, 1, props, coords,
                            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                        try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
                    }
                }
                val end = SystemClock.uptimeMillis() + 8000
                var ready = false
                while (!ready && SystemClock.uptimeMillis() < end) { scenario.onActivity { ready = it.page.canChangePaper() }; if (!ready) SystemClock.sleep(10) }
                scenario.onActivity { saved += it.doc.strokes.size }
                println("TAPS round=$round saved=$saved settled=$ready")
            }
        }
        SystemClock.sleep(800)
        println("TAPS finished without a crash, saved=$saved of 300")
    }

    /** Closes the screen with no wait at all, at several moments after the pen lifts. */
    @Test fun leaveStraightAfterWriting() {
        var rounds = 0
        for (wait in listOf(0L, 0L, 5L, 10L, 16L, 25L, 40L, 60L, 100L, 200L, 320L, 330L, 340L, 360L, 400L, 0L, 8L, 30L, 325L, 335L)) {
            ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { a -> a.doc = Doc(); a.page.show(a.doc, 0) }
                SystemClock.sleep(350)
                repeat(4) { n ->
                    scenario.onActivity { a ->
                        val down = SystemClock.uptimeMillis()
                        for (step in 0..6) {
                            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                            val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 300f + step * 40f; y = 300f + n * 60f + step % 2 * 20f; pressure = .6f })
                            val action = if (step == 0) MotionEvent.ACTION_DOWN else if (step == 6) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                            val e = MotionEvent.obtain(down, down + step * 8, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                            try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
                        }
                    }
                    SystemClock.sleep(30)
                }
                SystemClock.sleep(wait)
            }
            rounds++
            println("TAPS left ${wait}ms after the lift, round $rounds")
        }
        SystemClock.sleep(800)
        println("TAPS leaving straight after writing: $rounds rounds without a crash")
    }

    /**
     * The way people leave: taps, the page hands them over, and the app goes to the background at once
     * (home, recents, screen off), then comes back. Six times in one screen. A crash ends the process.
     */
    @Test fun aHundredTapsThenHomeAndBack() {
        var saved = 0
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a -> a.doc = Doc(); a.page.show(a.doc, 0) }
            SystemClock.sleep(500)
            repeat(6) { round ->
                for (n in 0 until 100) scenario.onActivity { a ->
                    val x = a.page.width / 2f + (n % 10 - 5) * 44f; val y = a.page.height / 2f + (n / 10 - 5) * 44f + round * 6f
                    val down = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f })
                        val e = MotionEvent.obtain(down, down + if (action == MotionEvent.ACTION_UP) 6 else 0, action, 1, props, coords,
                            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                        try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
                    }
                }
                val end = SystemClock.uptimeMillis() + 8000
                var ready = false
                while (!ready && SystemClock.uptimeMillis() < end) { scenario.onActivity { ready = it.page.canChangePaper() }; if (!ready) SystemClock.sleep(10) }
                // Straight to the background, inside the half second after the hand-over, and back.
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                SystemClock.sleep(150L * round)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                SystemClock.sleep(200)
                scenario.onActivity { saved = it.doc.strokes.size }
                println("TAPS home round=$round saved=$saved settled=$ready")
            }
        }
        SystemClock.sleep(800)
        println("TAPS home and back finished without a crash, saved=$saved of 600")
    }
}
