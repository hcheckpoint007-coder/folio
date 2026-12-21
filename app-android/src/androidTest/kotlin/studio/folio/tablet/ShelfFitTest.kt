package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import folio.Doc
import folio.Hand
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.hypot
import kotlin.math.max

/**
 * Every instrument on the shelf is seen whole, from its point to its base. Each one is drawn twice in the same coordinates: once alone and unclipped,
 * once as the shelf lets it be seen (inside the capsule and inside its own key). A painted pixel of the first missing from the second is a clipped
 * instrument. The one in use must also stay at least 8 inside the lens of 112, so no painted point lies more than 48 from its middle.
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class ShelfFitTest : WindowWalk() {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }
    private fun Walk.note() { on { if (comfortable) useComfortable(false); setDock("bottom"); create(Doc(title = "Synthetic", strokes = Hand.write("three visits per minute", 60f, 120f, 3f, "a"))) }; until("the note") { doc.title == "Synthetic" && shelf != null }; rest() }

    /** What one instrument paints, and what of it the shelf shows. Distances in dp from the middle of its key. */
    private class Fit(val name: String, val painted: Int, val missing: Int, val farthest: Float, val top: Float, val bottom: Float)

    private fun MainActivity.measure(): List<Fit> {
        val s = shelf as ViewGroup; val d = resources.displayMetrics.density; val m = (40 * d).toInt()
        val capsule = Path().apply { addRoundRect(RectF(0f, 0f, s.width.toFloat(), s.height.toFloat()), minOf(s.width, s.height) / 2f, minOf(s.width, s.height) / 2f, Path.Direction.CW) }
        return all(s).filterIsInstance<Tip>().filter { it.plain && it.isShown }.map { t ->
            val left = t.x + ((t.parent as? View)?.takeIf { it !== s }?.x ?: 0f); val top = t.y + ((t.parent as? View)?.takeIf { it !== s }?.y ?: 0f)
            fun paint(clip: Boolean): Bitmap = Bitmap.createBitmap(s.width + 2 * m, s.height + 2 * m, Bitmap.Config.ARGB_8888).also { b ->
                val c = Canvas(b); c.translate(m.toFloat(), m.toFloat())
                if (clip) { c.clipPath(capsule); c.clipRect(left, top, left + t.width, top + t.height) }
                c.translate(left, top); t.draw(c)
            }
            val full = paint(false); val seen = paint(true)
            val cx = m + left + t.width / 2f; val cy = m + top + t.height / 2f
            var painted = 0; var missing = 0; var far = 0f; var y0 = Int.MAX_VALUE; var y1 = -1
            for (y in 0 until full.height) for (x in 0 until full.width) {
                val a = full.getPixel(x, y) ushr 24; if (a < 0x30) continue
                painted++; if ((seen.getPixel(x, y) ushr 24) < 0x10) missing++
                far = max(far, hypot(x + .5f - cx, y + .5f - cy)); if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            full.recycle(); seen.recycle()
            Fit("${t.tag}${if (t.side == "mini") " (small)" else ""}", painted, missing, far / d, (y0 - m) / d, (y1 + 1 - m) / d)
        }
    }

    /**
     * Every instrument whole, nothing lost to the shelf. Expanded, the selected one spans 6 to 114 of the 128 (108 tall) and the others 31 to 111 (80 tall),
     * to within one pixel. Collapsed, the one pen stays 46 from its middle.
     */
    private fun Walk.check(where: String, selected: String? = null) {
        val fits = on { measure() }; val px = on { 1f / resources.displayMetrics.density } + .05f
        assertTrue("$where: no instrument found", fits.isNotEmpty())
        for (f in fits) {
            assertTrue("$where: ${f.name} paints nothing", f.painted > 50)
            assertEquals("$where: ${f.name} loses ${f.missing} of ${f.painted} painted pixels to the shelf", 0, f.missing)
            if (f.name.endsWith("(small)")) { assertTrue("$where: ${f.name} reaches ${"%.1f".format(f.farthest)} from its middle; the housing allows 46", f.farthest <= 46.5f); continue }
            val (top, bottom) = if (f.name == selected) 6f to 114f else 31f to 111f
            assertEquals("$where: ${f.name} top", top, f.top, px + .5f); assertEquals("$where: ${f.name} bottom", bottom, f.bottom, px + .5f)
        }
    }

    @Test fun everyInstrumentIsSeenWholeInBothThemes() = walk {
        note()
        for (night in listOf(false, true)) for (tag in listOf("favorite0", "favorite2", "eraser")) {
            on { settings.night = night; render() }
            on { all(shelf!!).first { it.tag == tag }.performClick() }; rest()
            check("${if (night) "Midnight" else "Ivory"}, $tag in use", tag)
        }
        on { settings.night = false; render() }
    }

    @Test fun theSmallPenIsSeenWhole() = walk {
        note()
        for (night in listOf(false, true)) {
            on { settings.night = night; render(); minimize(true) }; rest()
            check("${if (night) "Midnight" else "Ivory"}, minimized")
            on { minimize(false) }; rest()
        }
        on { settings.night = false; render() }
    }
}
