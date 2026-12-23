package studio.folio.tablet

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The laboratory shows every piece, by day and by night and with long words, and holds time still when asked to. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class LabTest {
    private val ins = InstrumentationRegistry.getInstrumentation(); private val photos = InstrumentationRegistry.getArguments().getString("gallery") != null
    @After fun time() { ins.runOnMainSync { Motion.byHand = false; Motion.speed = 1.0 } }
    private fun <T> ActivityScenario<LabActivity>.on(f: LabActivity.() -> T): T { var out: T? = null; onActivity { out = it.f() }; @Suppress("UNCHECKED_CAST") return out as T }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun ActivityScenario<LabActivity>.key(name: String) { until("the key $name") { all(window.decorView).any { it.tag == "lab.$name" } }; on { all(window.decorView).first { it.tag == "lab.$name" }.performClick() }; ins.waitForIdleSync() }
    private fun ActivityScenario<LabActivity>.until(what: String, t: LabActivity.() -> Boolean) { repeat(120) { ins.waitForIdleSync(); if (on(t)) return; SystemClock.sleep(50) }; fail("Waited for $what") }
    private fun snap(n: String) { if (!photos) return; ins.waitForIdleSync(); SystemClock.sleep(500); val p = ins.uiAutomation.takeScreenshot(); File(ins.targetContext.filesDir, "gallery").apply { mkdirs() }.resolve("e-lab-$n.png").outputStream().use { p.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; p.recycle() }

    @Test fun everyPieceIsShownByDayAndByNightAndWithLongWords() = ActivityScenario.launch(LabActivity::class.java).use { run ->
        run.until("the bench") { all(window.decorView).any { it.tag == "lab.Page" } }; run.on { if (settings.night) { settings.night = false; render() } }
        for (g in LabActivity.GROUPS) { run.key(g); assertTrue("$g is empty", run.on { LabActivity.PIECES.count { it.group == g } } > 0); snap("day-${g.lowercase()}") }
        run.key("Long words"); run.key("Light or dark"); for (g in LabActivity.GROUPS) { run.key(g); snap("night-${g.lowercase()}") }
        run.key("Light or dark"); run.key("Page"); assertTrue("The laboratory has a library of its own", run.on { File(filesDir, "lab").isDirectory })
    }
    @Test fun timeRunsSlowlyAndStandsStill() = ActivityScenario.launch(LabActivity::class.java).use { run ->
        run.until("the page") { all(window.decorView).any { it.tag == "lab.Page" } && shelf != null && !Motion.moving }; run.key("Page"); run.on { if (collapsed) minimize(false); setDock("bottom") }; run.until("rest") { !Motion.moving }
        run.on { Motion.byHand = true; setDock("left") }; val a = run.on { (shelf as Palette).pen }; SystemClock.sleep(300); assertEquals("Nothing moves by itself", a, run.on { (shelf as Palette).pen })
        run.on { Motion.advance(1 / 60.0); Motion.advance(1 / 60.0) }; val b = run.on { (shelf as Palette).pen }; assertNotEquals("One frame after the other", a, b)
        // Read by the app's own thread 200 ms on. Asked from outside, the question first waits for an idle moment, which on a busy device can come only when
        // the movement is over; how long that took is kept in the message.
        var tenth: Boolean? = null; var readAt = 0L; val read = java.util.concurrent.CountDownLatch(1); val began = SystemClock.uptimeMillis()
        run.on { pace(.1); window.decorView.postDelayed({ tenth = Motion.moving; readAt = SystemClock.uptimeMillis() - began; read.countDown() }, 200) }
        assertTrue("read", read.await(10, java.util.concurrent.TimeUnit.SECONDS)); val outside = run.on { Motion.moving }; val askedAt = SystemClock.uptimeMillis() - began
        android.util.Log.i("FolioLab", "inside moving=$tenth at $readAt ms; outside moving=$outside at $askedAt ms"); assertTrue("At a tenth of the speed it is still on its way ($readAt ms, asked from outside $outside at $askedAt ms): " + run.on { val s = shelf as Palette; "settled=${s.settled} drawn=${s.drawn} pen=${s.pen} began=$a then=$b speed=${Motion.speed} byHand=${Motion.byHand} still=${Motion.still}" }, tenth == true); run.on { pace(1.0) }; run.until("rest") { !Motion.moving }; run.on { setDock("bottom") }; run.until("rest") { !Motion.moving }
    }
    /** Thrown against the edge it comes to rest 82 from it, and it is a circle all the way. */
    @Test fun theInspectionLensIsACircleOnEveryFrame() = ActivityScenario.launch(LabActivity::class.java).use { run ->
        run.until("the page") { all(window.decorView).any { it.tag == "lab.Page" } && shelf != null && !Motion.moving }; run.key("Page"); run.key("Lens"); run.until("the lens") { loupe?.isLaidOut == true }; val d = run.on { resources.displayMetrics.density }
        val sizes = HashSet<Pair<Int, Int>>(); run.on { val l = loupe!!; val look = android.view.ViewTreeObserver.OnPreDrawListener { sizes += (l.width * l.scaleX).toInt() to (l.height * l.scaleY).toInt(); true }; l.viewTreeObserver.addOnPreDrawListener(look); l.at.push(9000.0, 400.0); l.at.aim(panel.width - 82.0 * d, l.at.at[1]); Motion.run(l) }
        run.until("rest") { !Motion.moving }; run.on { assertEquals(panel.width - 82.0 * d, loupe!!.at.at[0], 1.0) }; assertTrue("It was $sizes", sizes.all { it.first == it.second && it.first == (160 * d).toInt() }); snap("lens"); run.key("Solid"); snap("lens-solid"); run.key("Glass"); run.key("Lens"); run.on { assertNull(loupe) }
    }
}
