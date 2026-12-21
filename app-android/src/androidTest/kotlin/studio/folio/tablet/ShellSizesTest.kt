package studio.folio.tablet

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import folio.Doc
import folio.Hand
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The same header and shelf on a phone, in a small window, upright, with type twice as large and from right to left: nothing covers anything, nothing leaves the screen, every key has its room. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class ShellSizesTest : WindowWalk() {
    private fun shell(c: String) = ins.uiAutomation.executeShellCommand(c).use { java.io.FileInputStream(it.fileDescriptor).readBytes().decodeToString().trim() }
    private fun View.screen() = Rect().also { r -> val p = IntArray(2); getLocationOnScreen(p); r.set(p[0], p[1], p[0] + width, p[1] + height) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }

    private fun check(name: String) = walk {
        on { create(Doc(title = "Understanding attention", strokes = Hand.write("does it last", 60f, 130f, 3f, "a"))) }; until("the note") { doc.title == "Understanding attention" && shelf != null && pageReady }; on { minimize(false); setDock("bottom"); chooseMode(Mode.WRITE) }; rest()
        val d = on { resources.displayMetrics.density }; val whole = on { stageFrame.screen() }
        val keys = on { val h = header!!; (listOf<View>(h.library, h.ask, h.more, h.steps.undo, h.steps.redo) + all(h.ways).filter { it.isClickable } + all(shelf!!).filter { it.hasOnClickListeners() } + listOf(h.title)).filter { it.isShown && it.width > 0 }.map { (it.contentDescription ?: it.tag).toString() to it.screen() } }
        assertTrue("$name: undo is gone", keys.any { it.first == "Undo" })
        for ((n, r) in keys) { assertTrue("$name: $n at $r leaves $whole", whole.contains(r)); assertTrue("$name: $n is ${r.width() / d} by ${r.height() / d}", r.width() / d >= 43.5f && r.height() / d >= 47.5f) }
        for (i in keys.indices) for (j in i + 1 until keys.size) assertFalse("$name: ${keys[i]} and ${keys[j]} share room", Rect.intersects(Rect(keys[i].second).apply { inset(1, 1) }, keys[j].second))
        // The quick inks come up where undo may stand. Then it makes way, so that a touch on an ink is never an undo.
        if (on { !textMode && shelf?.findViewWithTag<View>("colors") != null }) {
            on { shelf!!.findViewWithTag<View>("colors").performClick() }
            until("the inks") { quickInks?.open == true }
            rest()
            on { val steps = header!!.steps; val strip = quickInks!!.screen(); assertTrue("$name: undo over the inks", !steps.isShown || !Rect.intersects(steps.screen(), strip)) }
            on { quickInks!!.leave() }
            rest()
        }
        // The first line of the page is free of the header on every screen.
        on { val ink = onStage(doc.strokes.extent()); assertTrue("$name: the ink begins at ${ink.top / d}, the header ends at ${header!!.tall / d}", ink.top >= header!!.tall - 2 * d || ink.right < header!!.ways.left) }
        snap("size-$name-write"); for (r in listOf(Room.RESEARCH, Room.EXPLORE)) { on { rooms.go(r) }; rest(); SystemClock.sleep(350); snap("size-$name-${r.name.lowercase()}") }; on { rooms.go(Room.WRITE) }; rest()
        on { quickLibrary() }; rest(); SystemClock.sleep(250); on { assertTrue("$name: the library ${drawer!!.screen()} leaves $whole", whole.contains(drawer!!.screen())) }; snap("size-$name-library"); on { drawer!!.leave() }; rest(); on { folioSettings() }; rest(); SystemClock.sleep(200); snap("size-$name-settings"); on { sheets.last().dismiss() }; rest()
    }
    private fun with(size: String?, density: Int?, scale: String? = null, test: () -> Unit) {
        val was = shell("settings get system font_scale")
        try { if (size != null) shell("wm size $size"); if (density != null) shell("wm density $density"); if (scale != null) shell("settings put system font_scale $scale"); SystemClock.sleep(1200); test() }
        finally { shell("wm size reset"); shell("wm density reset"); if (scale != null) if (was.toFloatOrNull() != null) shell("settings put system font_scale $was") else shell("settings delete system font_scale"); SystemClock.sleep(900) }
    }
    @Test fun onAPhone() = with("1080x2340", 480) { check("phone") }
    /** The shelf with every tool has undo of its own. The one of the header does not lie over it. */
    @Test fun theLargeShelfKeepsItsRoom() = with("900x1200", 240) { walk {
        on { create(Doc(title = "Large shelf", strokes = Hand.write("does it last", 60f, 130f, 3f, "a"))) }; until("the note") { doc.title == "Large shelf" && shelf != null && pageReady }; on { useComfortable(true); setDock("bottom") }; rest(); SystemClock.sleep(200)
        on { val s = header!!.steps; assertTrue("${s.screen()} lies over ${shelf!!.screen()}", !s.isShown || !Rect.intersects(s.screen(), shelf!!.screen())); assertTrue("There is no undo", all(shelf!!).any { it.tag == "Undo" && it.isShown } || s.isShown); useComfortable(false) }; rest(); assertTrue(on { header!!.steps.isShown }) } }
    @Test fun inASmallWindow() = with("900x1200", 240) { check("compact") }
    @Test fun upright() = with("1200x1920", 240) { check("upright") }
    @Test fun withVeryLargeType() = with(null, null, "2.0") { check("large") }
    /** Library at the right, Ask and Settings at the left, Write first from the right; a finger slides the lens the way it goes. */
    @Test fun fromRightToLeft() { val app = ins.targetContext.packageName; shell("cmd locale set-app-locales $app --user 0 --locales ar"); SystemClock.sleep(900); try { rightToLeft() } finally { shell("cmd locale set-app-locales $app --user 0 --locales"); SystemClock.sleep(600) } }
    private fun rightToLeft() {
        walk { assertEquals("The system did not turn round", View.LAYOUT_DIRECTION_RTL, on { window.decorView.layoutDirection }); on { val h = header!!; assertTrue(h.library.screen().left > h.more.screen().right); val w = all(h.ways).filter { it.isClickable }.map { it.screen().left }; assertEquals("Write stands first from the right", w.sortedDescending(), w) } }
        check("rtl")
    }
    @Test fun onAPhoneWithVeryLargeType() = with("1080x2340", 480, "2.0") { check("phone-large") }
}
