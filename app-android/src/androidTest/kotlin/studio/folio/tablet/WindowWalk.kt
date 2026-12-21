package studio.folio.tablet

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.research.*
import org.junit.Assert.*
import java.io.File

/** Walks through the running app: the pen goes through the window, everything else is a tap on the control a person would use. Photographs with -e gallery <any>. */
internal abstract class WindowWalk {
    protected val ins = InstrumentationRegistry.getInstrumentation()
    protected val photos = InstrumentationRegistry.getArguments().getString("gallery") != null

    protected fun walk(block: Walk.() -> Unit) {
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { Walk(it).apply { until("the page opens") { status != null && window.decorView.hasWindowFocus() }; block() } }
    }

    protected inner class Walk(val run: ActivityScenario<DeskFixtureActivity>) {
        fun <T> on(fn: DeskFixtureActivity.() -> T): T { var out: T? = null; run.onActivity { out = it.fn() }; @Suppress("UNCHECKED_CAST") return out as T }
        fun until(what: String, test: DeskFixtureActivity.() -> Boolean) {
            repeat(120) { ins.waitForIdleSync(); if (on(test)) return; SystemClock.sleep(50) }
            if (photos) snap("failed"); fail("Waited for $what. On screen: " + on { texts().joinToString(" | ").take(900) })
        }
        fun MainActivity.views(): List<View> {
            fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
            // Open sheets come last: they stand above the page, so a control there is the one a person would reach.
            return (all(window.decorView) + sheets.filter { it.isShowing }.flatMap { all(it.window!!.decorView) }).filter { it.isShown }
        }
        fun MainActivity.texts() = views().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotBlank() }
        fun sees(text: String) = until("“$text”") { texts().any { text in it } }
        /** Link: on a panel it is its own button; for a selection it waits under More, after the three first actions. */
        fun link() {
            repeat(40) { ins.waitForIdleSync(); if (on { texts().any { it == "Link" } }) return tap("Link"); if (on { views().any { it.contentDescription?.toString() == "More selection actions" } }) { tap("More selection actions"); return tap("Link") }; SystemClock.sleep(50) }
            tap("Link")
        }
        fun tap(text: String) {
            until("a control “$text”") { views().any { (it as? TextView)?.text?.toString() == text || it.contentDescription?.toString() == text } }
            on { val v = views().last { (it as? TextView)?.text?.toString() == text || it.contentDescription?.toString() == text }
                var at: View? = v; while (at != null && !at.hasOnClickListeners() && at !is CompoundButton) at = at.parent as? View
                v.parent?.requestChildFocus(v, v); requireNotNull(at) { "“$text” cannot be tapped" }.performClick() }
            ins.waitForIdleSync()
        }
        /** Pen contacts through the window, in page coordinates. */
        fun pen(lines: List<List<Pair<Float, Float>>>, pace: Long = 4) =
            contact(on { val at = IntArray(2); sheet.getLocationOnScreen(at); lines.map { line -> line.map { (x, y) -> sheet.screenPoint(x, y).let { it.x + at[0] to it.y + at[1] } } } }, pace)
        /** Pen contacts through the window, in screen coordinates. */
        fun contact(lines: List<List<Pair<Float, Float>>>, pace: Long = 4) {
            // What begins on the shelf belongs to the shelf. Say so, instead of missing a stroke later.
            on {
                val v = shelf?.takeIf { it.isShown && !textMode }
                val at = IntArray(2)
                v?.getLocationOnScreen(at)
                val on = if (v == null) emptyList() else lines.indices.filter { n -> lines[n].first().let { (x, y) -> x >= at[0] && x < at[0] + v.width && y >= at[1] && y < at[1] + v.height } }
                if (on.isNotEmpty() && lines.size > on.size) throw AssertionError("Strokes $on of ${lines.size} begin on the shelf at ${at.toList()}, ${v!!.width} by ${v.height}")
            }
            for (points in lines) {
                val start = SystemClock.uptimeMillis()
                points.forEachIndexed { i, (x, y) ->
                    val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; points.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                    val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                    val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f; size = .1f })
                    // At about the speed of a hand: live ink smooths by speed, and no hand writes a letter in 10 ms.
                    (start + i * pace - SystemClock.uptimeMillis()).takeIf { it > 0 }?.let(SystemClock::sleep)
                    val e = MotionEvent.obtain(start, maxOf(start + i * pace, SystemClock.uptimeMillis()), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                    val taken = ins.uiAutomation.injectInputEvent(e, true)
                    // A pen that is left pressed down would spoil every test after this one.
                    if (!taken) { e.action = MotionEvent.ACTION_CANCEL; ins.uiAutomation.injectInputEvent(e, true); val size = on { window.decorView.width to window.decorView.height }; fail("The screen of $size took no contact at $x, $y") }
                    e.recycle()
                }
            }
            ins.waitForIdleSync()
        }
        fun lasso(box: android.graphics.RectF) {
            on { chooseMode(Mode.LASSO) }
            // Around the words, the way a hand does it: past each corner without touching the neighbours.
            val l = box.left - 9; val t = box.top - 9; val r = box.right + 9; val d = box.bottom + 9
            fun side(x0: Float, y0: Float, x1: Float, y1: Float) = (0..9).map { i -> (x0 + (x1 - x0) * i / 10) to (y0 + (y1 - y0) * i / 10) }
            pen(listOf(side(l, t, r, t) + side(r, t, r, d) + side(r, d, l, d) + side(l, d, l, t) + (l to t)))
            until("the selection") { selectionBar != null }
        }
        fun boxOf(prefix: String) = on { doc.strokes.filter { it.id.startsWith(prefix) }.extent() }
        fun snap(name: String) {
            if (!photos) return
            ins.waitForIdleSync(); SystemClock.sleep(650)
            val image = ins.uiAutomation.takeScreenshot()
            File(ins.targetContext.filesDir, "gallery").apply { mkdirs() }.resolve("e-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }

    /** A one-page PDF of plain lines, made here so that no paper is anyone's. */
    protected fun page(words: List<String>): String {
        val body = words.mapIndexed { i, w -> "BT /F1 13 Tf 60 ${768 - 120 - i * 24} Td ($w) Tj ET\n" }.joinToString("")
        val parts = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 576 768] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>", "<< /Length ${body.length} >>\nstream\n${body}endstream")
        return buildString {
            append("%PDF-1.4\n"); val at = parts.mapIndexed { i, p -> length.also { append("${i + 1} 0 obj\n$p\nendobj\n") } }; val x = length
            append("xref\n0 6\n0000000000 65535 f \n"); at.forEach { append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
            append("trailer\n<< /Root 1 0 R /Size 6 >>\nstartxref\n$x\n%%EOF\n")
        }
    }
}
