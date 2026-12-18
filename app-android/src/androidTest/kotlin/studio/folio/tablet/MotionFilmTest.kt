package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Drives every palette transition with window input only, at the device's own animation
 * speed, while scripts/record-motion.sh records the screen. Each drawn frame is logged
 * with its time and palette position so the recording can be checked against the app.
 */
class MotionFilmTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var run: ActivityScenario<DeskFixtureActivity>
    private val log = StringBuffer("kind,uptime_ms,name,left,top,right,bottom,frame_ms\n")
    private fun act(fn: DeskFixtureActivity.() -> Unit) { run.onActivity { it.fn() } }
    private fun note(kind: String, name: String) { log.append("$kind,${SystemClock.uptimeMillis()},$name,,,,,\n") }

    private fun inject(start: Long, action: Int, x: Float, y: Float, pen: Boolean, pressure: Float = .6f) {
        val props = MotionEvent.PointerProperties().apply {
            id = 1; toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        }
        val point = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; this.pressure = pressure; touchMajor = 4f }
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(point), 0, 0,
            1f, 1f, 1, 0, if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { assertTrue(ins.uiAutomation.injectInputEvent(event, false)) } finally { event.recycle() }
    }
    private fun tap(at: Pair<Float, Float>, name: String) {
        note("input", "tap $name")
        val t = SystemClock.uptimeMillis()
        inject(t, MotionEvent.ACTION_DOWN, at.first, at.second, false)
        SystemClock.sleep(45)
        inject(t, MotionEvent.ACTION_UP, at.first, at.second, false)
    }
    private fun slide(from: Pair<Float, Float>, to: Pair<Float, Float>, steps: Int, pen: Boolean, name: String) {
        note("input", "down $name")
        val t = SystemClock.uptimeMillis()
        inject(t, MotionEvent.ACTION_DOWN, from.first, from.second, pen)
        for (n in 1..steps) {
            SystemClock.sleep(12)
            val k = n / steps.toFloat()
            val ease = k * k * (3 - 2 * k)
            inject(t, MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * ease,
                from.second + (to.second - from.second) * ease + (if (pen) 14f * kotlin.math.sin(k * 9f) else 0f), pen)
        }
        SystemClock.sleep(12)
        inject(t, MotionEvent.ACTION_UP, to.first, to.second, pen)
        note("input", "up $name")
    }
    private fun at(x: Float = .5f, y: Float = .5f, target: DeskFixtureActivity.() -> View): Pair<Float, Float> {
        var point = 0f to 0f
        act { val v = target(); val p = IntArray(2); v.getLocationOnScreen(p); point = p[0] + v.width * x to p[1] + v.height * y }
        return point
    }
    private fun write(row: Int) = slide(at(.46f, .52f + row * .03f) { sheet }, at(.62f, .53f + row * .03f) { sheet }, 22, true, "pen stroke")
    private fun hold(ms: Long = 1100) = SystemClock.sleep(ms)

    @Test fun film() {
        val mode = InstrumentationRegistry.getArguments().getString("film") ?: return
        val scene = kitPage()
        val files = ins.targetContext.filesDir
        val flag = File(files, "recording")
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java)
            .putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { scenario ->
            run = scenario
            var ready = false
            repeat(100) { if (!ready) { SystemClock.sleep(80); act { ready = status != null && shelf?.isLaidOut == true } } }
            assertTrue(ready)
            val opened = CountDownLatch(1)
            act { work({ store.save(scene).doc }) { open(it, 6); if (!autoHide) toggleAuto(); if (mode == "dark") { settings.night = true; render() }; opened.countDown() } }
            assertTrue(opened.await(10, TimeUnit.SECONDS))
            hold(900)
            var strokes = 0
            act {
                strokes = doc.strokes.size
                window.decorView.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    var last: String? = null
                    override fun onPreDraw(): Boolean {
                        val now = shelf?.run { "$left,$top,$right,$bottom" } ?: return true
                        if (now != last) log.append("frame,${SystemClock.uptimeMillis()},,$now,${android.view.animation.AnimationUtils.currentAnimationTimeMillis()}\n")
                        last = now
                        return true
                    }
                })
            }
            flag.writeText("ready")
            // The recorder acknowledges before anything moves.
            repeat(200) { if (flag.readText() == "ready") SystemClock.sleep(50) }
            hold(700)

            note("phase", "A to B by dragging the grip")
            slide(at { shelf!!.findViewWithTag("grip") }, at(.03f, .5f) { panel }, 26, false, "grip"); hold()
            note("phase", "B to C after the pen lifts")
            write(0); hold()
            note("phase", "C to B by tapping the circle")
            tap(at { shelf!!.findViewWithTag("expand") }, "circle"); hold()
            note("phase", "B to A by dragging the rail")
            slide(at { shelf!!.findViewWithTag("colors") ?: shelf!!.findViewWithTag("color4") }, at(.5f, .95f) { panel }, 26, false, "rail"); hold()
            note("phase", "A to C after the pen lifts")
            write(1); hold()
            note("phase", "C to A by tapping the circle")
            tap(at { shelf!!.findViewWithTag("expand") }, "circle"); hold()
            note("phase", "A to C from the palette menu")
            tap(at { shelf!!.findViewWithTag("grip") }, "grip"); hold(700)
            val item = minimizeItem()
            tap(item, "Minimize"); hold()
            note("phase", "C to A interrupted by writing")
            tap(at { shelf!!.findViewWithTag("expand") }, "circle"); SystemClock.sleep(110)
            write(2); hold()
            note("phase", "C to A")
            tap(at { shelf!!.findViewWithTag("expand") }, "circle"); hold()
            note("phase", "A to right dock by dragging the grip")
            slide(at { shelf!!.findViewWithTag("grip") }, at(.97f, .5f) { panel }, 26, false, "grip"); hold()
            note("phase", "end")
            act {
                assertEquals("every pen stroke was kept", strokes + 3, doc.strokes.size)
                assertEquals(100, sheet.zoomPercent)
                assertEquals("right", prefs.getString(dockKey(), null))
            }
            File(files, "motion.csv").writeText(log.toString())
            flag.writeText("done")
            hold(500)
        }
    }

    /** Finds the menu row in whichever window is on top, through accessibility like a person's reader would. */
    private fun minimizeItem(): Pair<Float, Float> {
        ins.uiAutomation.serviceInfo = ins.uiAutomation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        repeat(40) {
            for (window in ins.uiAutomation.windows) {
                val node = window.root?.findAccessibilityNodeInfosByText("Minimize")?.firstOrNull { it.text?.toString() == "Minimize" }
                if (node != null) { val r = android.graphics.Rect(); node.getBoundsInScreen(r); return r.exactCenterX() to r.exactCenterY() }
            }
            SystemClock.sleep(50)
        }
        throw AssertionError("No Minimize item")
    }
}
