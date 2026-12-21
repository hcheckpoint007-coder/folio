package studio.folio.tablet

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.uid
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Measures the compact controls in dp on a throwaway fixture profile. Every measured
 * value is printed with the prefix "CONTROLS " so a run can be collected from logcat.
 */
class CompactControlsTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var scenario: ActivityScenario<DeskFixtureActivity>
    private data class XY(val x: Float, val y: Float)

    private fun act(block: DeskFixtureActivity.() -> Unit) { scenario.onActivity { it.block() } }

    private fun await(label: String, check: DeskFixtureActivity.() -> Boolean) {
        repeat(160) {
            var ready = false
            act { ready = check() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $label")
    }

    private fun ready() = await("editor layout") {
        status != null && shelf?.isLaidOut == true && sheet.isLaidOut && sheet.hasWindowFocus()
    }

    private fun launch(id: String = uid(), body: () -> Unit) {
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java)
            .putExtra("fixture", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use {
            scenario = it
            ready()
            body()
        }
    }

    private fun settle(ms: Long = 450) {
        SystemClock.sleep(ms)
        ins.waitForIdleSync()
    }

    private fun settled() = await("palette at rest") { (shelf as Palette).settled }

    private fun report(name: String, value: Any) {
        val line = "CONTROLS $name $value"
        println(line)
        Log.i("FolioControls", line)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().decodeToString().trim()
        }

    private fun position(x: Float = .5f, y: Float = .5f, target: DeskFixtureActivity.() -> View): XY {
        lateinit var point: XY
        act {
            val v = target()
            assertTrue(v.isShown && v.width > 0 && v.height > 0)
            val location = IntArray(2)
            v.getLocationOnScreen(location)
            point = XY(location[0] + x * v.width, location[1] + y * v.height)
        }
        return point
    }

    private fun inject(start: Long, action: Int, at: XY) {
        val props = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val point = MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = .64f }
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(point),
            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
        try {
            val sent = ins.uiAutomation.injectInputEvent(event, true)
            if (!sent) { event.action = MotionEvent.ACTION_CANCEL; ins.uiAutomation.injectInputEvent(event, true) }
            assertTrue("input was refused at ${at.x}, ${at.y}", sent)
        } finally { event.recycle() }
    }

    private fun pen(from: XY, to: XY) {
        val start = SystemClock.uptimeMillis()
        inject(start, MotionEvent.ACTION_DOWN, from)
        for (n in 1..6) {
            SystemClock.sleep(16)
            inject(start, MotionEvent.ACTION_MOVE, XY(from.x + (to.x - from.x) * n / 6, from.y + (to.y - from.y) * n / 6))
        }
        inject(start, MotionEvent.ACTION_UP, to)
        settle()
    }

    private fun View.dp(px: Int) = px / resources.displayMetrics.density
    private fun View.size() = "%.1fx%.1fdp".format(dp(width), dp(height))

    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
    }

    /** Every actionable control under [root], in [root]'s coordinates. */
    private fun targets(root: View): List<Pair<String, RectF>> {
        val origin = IntArray(2).also(root::getLocationInWindow)
        return root.nodes().filter { it !== root && it.isShown && it.isClickable && it.isEnabled }.map { v ->
            val at = IntArray(2).also(v::getLocationInWindow)
            val name = v.contentDescription?.toString() ?: (v as? TextView)?.text?.toString()
            assertFalse("Missing name on $v", name.isNullOrBlank())
            val left = (at[0] - origin[0]).toFloat()
            val top = (at[1] - origin[1]).toFloat()
            name!! to RectF(left, top, left + v.width, top + v.height)
        }.toList()
    }

    private fun DeskFixtureActivity.checkTargets(where: String, root: View) {
        val found = targets(root)
        assertTrue("$where has controls", found.isNotEmpty())
        val least = dp(48) - 1
        for ((a, first) in found) {
            assertTrue("$a on $where is ${first.width()}x${first.height()}px", first.width() >= least && first.height() >= least)
            for ((b, second) in found) if (a != b) {
                val inset = RectF(first).apply { inset(.5f, .5f) }
                assertFalse("$a overlaps $b on $where", RectF.intersects(inset, RectF(second).apply { inset(.5f, .5f) }))
            }
        }
        report("targets $where", found.joinToString("; ") { (n, r) ->
            "%s=%.0fx%.0fdp".format(n, r.width() / resources.displayMetrics.density, r.height() / resources.displayMetrics.density)
        })
    }

    /** The view a touch at this window point reaches first, honoring elevation like the framework. */
    private fun DeskFixtureActivity.topmost(x: Int, y: Int): View? {
        fun visit(v: View): View? {
            if (v.visibility != View.VISIBLE) return null
            val r = Rect()
            if (!v.getGlobalVisibleRect(r) || !r.contains(x, y)) return null
            if (v is ViewGroup) {
                val kids = (0 until v.childCount).map { it to v.getChildAt(it) }
                    .sortedWith(compareByDescending<Pair<Int, View>> { it.second.z }.thenByDescending { it.first })
                for ((_, child) in kids) visit(child)?.let { return it }
            }
            return v
        }
        return visit(window.decorView)
    }

    private fun DeskFixtureActivity.reachesPaper(x: Int, y: Int): Boolean {
        var v: View? = topmost(x, y)
        while (v != null && v !== sheet) v = v.parent as? View
        return v === sheet
    }

    private fun DeskFixtureActivity.openQuick(tag: String = "favorite0"): View {
        dismissInspector()
        // The first tap on a resting tool chooses it. A tap on the chosen tool opens its panel.
        if (!shelf!!.findViewWithTag<View>(tag).isSelected) shelf!!.findViewWithTag<View>(tag).performClick()
        val nib = shelf!!.findViewWithTag<View>(tag)
        nib.performClick()
        // On the agreed shelf the widths come first, and one more tap shows the rest.
        if (quickInks?.open == true) nib.performClick()
        return nib
    }

    private fun DeskFixtureActivity.content(): View = requireNotNull(inspector).contentView

    private fun DeskFixtureActivity.clickNamed(prefix: String) {
        val v = content().nodes().first { it.isClickable && it.contentDescription?.startsWith(prefix) == true }
        assertTrue(v.performClick())
    }

    @Test fun quickInspectorIsCompactAndAdvancedReturns() = launch {
        act { openQuick() }
        await("quick inspector") { inspector?.isShowing == true }
        settle()
        act {
            val popup = requireNotNull(inspector)
            val view = popup.contentView
            report("inspector.quick", view.size())
            report("inspector.quick.window", "%.1fx%.1fdp".format(popup.width / resources.displayMetrics.density,
                popup.height / resources.displayMetrics.density))
            if (resources.configuration.fontScale <= 1f) {
                assertTrue("quick width ${view.size()}", popup.width <= dp(QUICK_WIDTH))
                assertTrue("quick height ${view.size()}", popup.height <= dp(216))
            }
            assertTrue("no test pad in the quick view", view.nodes().none { it is InkPage })
            assertTrue("no slider in the quick view", view.nodes().none { it is SeekBar })
            for (gone in listOf("Reset pen", "Edit pen", "Clear", "Custom color")) {
                assertTrue("$gone is not a text button", view.nodes().none { (it as? TextView)?.text == gone })
            }
            assertEquals("five width presets", 5, view.nodes().count { it.contentDescription?.startsWith("Width ") == true })
            // A pen whose width is not one of the five has none marked; choosing one marks exactly that one.
            fun marked() = view.nodes().count { it.contentDescription?.startsWith("Width ") == true && it.isSelected }
            assertTrue("never two selected widths", marked() <= 1)
            view.nodes().first { it.contentDescription?.startsWith("Width 2.0") == true }.performClick()
            assertEquals("the chosen width is marked", 1, marked())
            assertEquals("the pen takes the chosen width", 2f, settings.preset.width, 0f)
            checkTargets("inspector.quick", view)
            clickNamed("Advanced pen settings")
        }
        await("advanced inspector") { inspector?.isShowing == true && content().nodes().any { it is InkPage } }
        settle()
        act {
            val view = content()
            report("inspector.advanced", view.size())
            val sliders = view.nodes().filterIsInstance<SeekBar>().map { it.contentDescription.toString() }.toList()
            assertTrue("exact width in $sliders", "Exact width" in sliders)
            assertTrue("pressure in $sliders", "Pressure response" in sliders)
            for (label in listOf("Custom color", "Edit pen", "Reset pen")) {
                assertTrue("$label under Advanced", view.nodes().any { (it as? TextView)?.text == label })
            }
            assertTrue("test pad clear", view.nodes().any { it.contentDescription == "Clear test pad" })
            clickNamed("Back to quick pen settings")
        }
        await("quick again") { inspector?.isShowing == true && content().nodes().none { it is InkPage } }
        settle()
        act { assertTrue(requireNotNull(inspector).height <= dp(216) || resources.configuration.fontScale > 1f) }
        // A pen-down on exposed paper closes the panel and still writes, exactly once.
        var strokes = 0
        act { strokes = doc.strokes.size }
        pen(position(.7f, .42f) { sheet }, position(.8f, .47f) { sheet })
        await("one stroke") { doc.strokes.size == strokes + 1 && status?.contentDescription?.startsWith("Saved") == true }
        act { assertNull(inspector) }
    }

    @Test fun shelfRailAndBubbleMeasureInDp() = launch {
        for (dock in listOf("bottom", "top", "left", "right")) {
            act { setDock(dock) }
            settle()
            settled()
            act {
                val bar = shelf as Palette
                val cross = bar.dp(min(bar.width, bar.height))
                report("dock.$dock", "${bar.size()} cross=${"%.1f".format(cross)}dp")
                assertTrue("$dock cross-axis $cross", cross in (SHELF - 1f)..(SHELF + 1f))
                if (dock == "left" || dock == "right") assertTrue("the rail is the same shelf, turned", cross <= SHELF + 1f)
                assertTrue(bar.left >= 0 && bar.top >= 0 && bar.right <= panel.width && bar.bottom <= panel.height)
                checkTargets("dock.$dock", bar)
                // Visible artwork of a resting tool, from an offscreen draw. The eraser reaches from 25 dp to the rim that cuts it off.
                for (tag in listOf<Any>("eraser", Mode.LASSO, Mode.RULER)) {
                    val tip = bar.findViewWithTag<View>(tag) ?: continue
                    val image = Bitmap.createBitmap(tip.width, tip.height, Bitmap.Config.ARGB_8888)
                    try {
                        tip.draw(Canvas(image))
                        var x0 = tip.width; var y0 = tip.height; var x1 = -1; var y1 = -1
                        for (y in 0 until tip.height) for (x in 0 until tip.width) if (android.graphics.Color.alpha(image.getPixel(x, y)) > 40) {
                            x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y)
                        }
                        val along = tip.dp(if (dock == "left" || dock == "right") x1 - x0 + 1 else y1 - y0 + 1)
                        report("nib.$dock.$tag", "%.1fdp".format(along))
                        assertTrue("$tag art $along dp on $dock", along in (if (tag == "eraser") 78.5f..81.5f else 18f..40f))
                    } finally { image.recycle() }
                }
                minimize(true)
            }
            settle()
            settled()
            act {
                val bubble = shelf as Palette
                report("mini.$dock", bubble.size())
                assertTrue("bubble ${bubble.size()}", bubble.dp(bubble.width) in (MINI - 1f)..(MINI + 1f) && bubble.width == bubble.height)
                checkTargets("mini.$dock", bubble)
                minimize(false)
            }
            settle()
        }
    }

    /** The 8.1 geometry, recomputed here from the same panel. */
    private fun DeskFixtureActivity.comfortableSize(dock: String): Int {
        val w = panel.width
        val h = panel.height
        val hit = dp(48)
        val full = if (split == null) min(desk.height, h + dp(32)) else h
        val safeTop = header?.tall ?: dp(4)
        return when (dock) {
            "mini" -> max(hit, (min(w * .0645f, full * .103f)).roundToInt()).coerceAtMost(min(w, h))
            "left", "right" -> max(hit * 2, (w * .0776f).roundToInt()).coerceAtMost(dp(128))
            else -> min(max(hit * 2, (min(full * .175f, w * .16f)).roundToInt()), (h - safeTop - dp(8)).coerceAtLeast(hit))
        }
    }

    @Test fun comfortableRestoresOldSizesAndPersists() {
        val profile = uid()
        fun measure(comfortable: Boolean) {
            for (dock in listOf("bottom", "left")) {
                act { setDock(dock) }
                settle()
                settled()
                act {
                    val bar = shelf as Palette
                    val cross = min(bar.width, bar.height)
                    report("${if (comfortable) "comfortable" else "compact"}.$dock", bar.size())
                    if (comfortable) assertEquals("$dock", comfortableSize(dock), cross)
                    else assertEquals("$dock", dp(SHELF), cross)
                }
            }
            act { minimize(true) }
            settle()
            settled()
            act {
                val bubble = shelf as Palette
                report("${if (comfortable) "comfortable" else "compact"}.mini", bubble.size())
                assertEquals(if (comfortable) comfortableSize("mini") else dp(MINI), bubble.width)
                minimize(false)
            }
            settle()
        }
        launch(profile) {
            act { assertFalse("compact is the default", comfortable) }
            measure(false)
            act { useComfortable(true) }
            measure(true)
            scenario.recreate()
            ready()
            act { assertTrue("Comfortable persists", comfortable) }
            measure(true)
        }
        launch(profile) {
            act { assertTrue("Comfortable survives a new launch", comfortable); useComfortable(false) }
            scenario.recreate()
            ready()
            act { assertFalse(comfortable) }
            measure(false)
        }
    }

    @Test fun largeFontReflowsAndScrollsWithoutClipping() {
        val original = shell("settings get system font_scale")
        try {
            for (scale in listOf("1.3", "2.0")) {
                shell("settings put system font_scale $scale")
                SystemClock.sleep(1500)
                launch {
                    for (advanced in listOf(false, true)) {
                        act {
                            assertEquals(scale.toFloat(), resources.configuration.fontScale, .01f)
                            if (!advanced) openQuick() else clickNamed("Advanced pen settings")
                        }
                        await("inspector at $scale") { inspector?.isShowing == true }
                        settle()
                        act {
                            val scroll = content() as ScrollView
                            val inner = scroll.getChildAt(0)
                            val name = if (advanced) "advanced" else "quick"
                            report("inspector.$name.font$scale", "${scroll.size()} content=${inner.size()}")
                            assertTrue("$name fits or scrolls at $scale",
                                inner.height <= scroll.height || scroll.canScrollVertically(1))
                            for (text in inner.nodes().filterIsInstance<TextView>().filter { it.isShown }) {
                                val layout = text.layout ?: continue
                                for (line in 0 until layout.lineCount) assertEquals("'${text.text}' ellipsized at $scale",
                                    0, layout.getEllipsisCount(line))
                                assertTrue("'${text.text}' clipped at $scale", text.height >= layout.height)
                            }
                            // The last control can be scrolled into view.
                            scroll.fullScroll(View.FOCUS_DOWN)
                        }
                        settle(260)
                        act {
                            val scroll = content() as ScrollView
                            val last = scroll.getChildAt(0).nodes().last { it.isClickable && it.isShown }
                            val seen = Rect()
                            assertTrue("last control reachable at $scale", last.getLocalVisibleRect(seen) &&
                                seen.height() >= min(last.height, dp(40)))
                            checkTargets("inspector.font$scale.${if (advanced) "advanced" else "quick"}", scroll.getChildAt(0))
                        }
                    }
                    act { dismissInspector() }
                }
            }
        } finally {
            shell(if (original.isBlank() || original == "null") "settings delete system font_scale"
                else "settings put system font_scale $original")
            SystemClock.sleep(1500)
        }
    }

    @Test fun twentyOfEachDockingTransitionLeaveThePaperUncovered() = launch {
        act { setDock("bottom") }
        settle()
        val steps = listOf<Triple<String, String, DeskFixtureActivity.() -> Unit>>(
            Triple("A>B.left", "left") { setDock("left") },
            Triple("B>A", "bottom") { setDock("bottom") },
            Triple("A>B.right", "right") { setDock("right") },
            Triple("B>A", "bottom") { setDock("bottom") },
            Triple("A>C", "mini") { minimize(true) },
            Triple("C>A", "bottom") { minimize(false) },
            Triple("A>B.left", "left") { setDock("left") },
            Triple("B>C", "mini") { minimize(true) },
            Triple("C>B", "left") { minimize(false) },
            Triple("B>A", "bottom") { setDock("bottom") },
        )
        val counts = linkedMapOf<String, Int>()
        repeat(20) { round ->
            for ((name, expected, step) in steps) {
                val before = Rect()
                act { shelf!!.getGlobalVisibleRect(before); step() }
                settled()
                settle(120)
                act {
                    val header = bar
                    val bar = shelf as Palette
                    val now = Rect().also { bar.getGlobalVisibleRect(it) }
                    val cross = bar.dp(min(bar.width, bar.height))
                    when (expected) {
                        "mini" -> assertTrue("$name round $round bubble ${bar.size()}", bar.width == bar.height && cross in (MINI - 1f)..(MINI + 1f))
                        "bottom" -> assertTrue("$name round $round shelf ${bar.size()}", bar.width > bar.height && cross in (SHELF - 1f)..(SHELF + 1f))
                        else -> {
                            assertTrue("$name round $round rail ${bar.size()}", bar.height > bar.width && cross in (SHELF - 1f)..(SHELF + 1f))
                            assertEquals(expected == "left", bar.left < panel.width / 2)
                        }
                    }
                    assertTrue("$name inside the pane", bar.left >= 0 && bar.top >= 0 && bar.right <= panel.width && bar.bottom <= panel.height)
                    assertNull("$name left a popup", inspector)
                    // Paper the palette just left, and the middle of the page, reach the ink page.
                    val page = Rect().also { sheet.getGlobalVisibleRect(it) }
                    val probes = listOf(before.centerX() to before.centerY(), page.centerX() to page.centerY(),
                        before.left + dp(30) to before.centerY(), before.right - dp(30) to before.centerY())
                    for ((x, y) in probes) {
                        // Skip the palette's new place and the header, which legitimately sit over the page.
                        if (now.contains(x, y) || !page.contains(x, y)) continue
                        if (Rect().also { header.getGlobalVisibleRect(it) }.contains(x, y)) continue
                        assertTrue("$name round $round: ${topmost(x, y)} covers paper at $x,$y", reachesPaper(x, y))
                    }
                }
                counts[name] = (counts[name] ?: 0) + 1
            }
        }
        report("transitions", counts.entries.joinToString(" ") { "${it.key}=${it.value}" })
        for (name in listOf("A>B.left", "B>A", "A>B.right", "A>C", "C>A", "B>C")) assertTrue(name, counts.getValue(name) >= 20)
    }
}
