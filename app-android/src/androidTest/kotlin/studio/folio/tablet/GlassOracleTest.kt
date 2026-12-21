package studio.folio.tablet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.widget.FrameLayout
import folio.design.Glass
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** What the graphics chip draws is held against folio.design.Glass, which works the same glass out pixel by pixel, over the same made-up picture. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class GlassOracleTest : WindowWalk() {
    /** Handwriting, a fine grid with every fifth line stronger, a coloured wave and a photograph's grain. */
    private class Scene(c: Context, val dark: Boolean) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) { val d = resources.displayMetrics.density; c.drawColor(if (dark) 0xff171d29.toInt() else 0xfff9f8f4.toInt()); p.style = Paint.Style.FILL; val ink = if (dark) 0xffe6ecf9.toInt() else 0xff202b3e.toInt(); val line = if (dark) 0xff94a4bd.toInt() else 0xff58667c.toInt()
            var n = 0; var x = 0f; while (x < width) { p.color = line; p.alpha = if (n % 5 == 0) 190 else 70; c.drawRect(x, 0f, x + d, height.toFloat(), p); x += 16 * d; n++ }; n = 0; var y = 0f; while (y < height) { p.color = line; p.alpha = if (n % 5 == 0) 190 else 70; c.drawRect(0f, y, width.toFloat(), y + d, p); y += 16 * d; n++ }
            // A white paper in a dark room, a black scan on a light desk: there the glass is held back so that words on it stay legible.
            p.color = if (dark) Color.WHITE else Color.BLACK; p.alpha = 255; c.drawRect(width * .62f, 0f, width * .8f, height.toFloat(), p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = if (dark) 0xffa1c3ff.toInt() else 0xff2f64c2.toInt(); val w = android.graphics.Path(); var k = 0f; while (k < width) { val v = height * .5f + height * .3f * kotlin.math.sin(k / (40 * d)); if (k == 0f) w.moveTo(k, v) else w.lineTo(k, v); k += 2 * d }; c.drawPath(w, p); p.color = ink; p.strokeWidth = 2.4f * d; c.drawLine(0f, height * .2f, width.toFloat(), height * .8f, p) }
    }
    private class Glazed(c: Context, val scene: View, val surface: Glass.Surface, val dark: Boolean, val w: Int, val h: Int, val x: Int, val y: Int, val corner: Float?) : View(c) { val pane = Pane(this, surface).also { it.corner = corner }; var way: Tier? = null
        override fun onDraw(c: Canvas) { way = pane.draw(c, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), dark, Tier.FULL, scene, if (dark) 0xff171d29.toInt() else 0xfff9f8f4.toInt()) } }
    private fun Walk.picture(v: View): Bitmap { val b = on { Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888) }; val done = CountDownLatch(1); var ok = -1; on { val p = IntArray(2); v.getLocationInWindow(p); PixelCopy.request(window, Rect(p[0], p[1], p[0] + v.width, p[1] + v.height), b, { ok = it; done.countDown() }, Handler(Looper.getMainLooper())) }; assertTrue(done.await(5, TimeUnit.SECONDS)); assertEquals(PixelCopy.SUCCESS, ok); return b }

    @Test fun theChipDrawsWhatTheReferenceSays() = walk {
        assumeTrue("The bent glass needs Android 13", Build.VERSION.SDK_INT >= 33); val report = StringBuilder()
        for (dark in listOf(false, true)) for ((surface, size, corner) in listOf(Triple(Glass.Surface.SHELF, 326 to 64, null), Triple(Glass.Surface.HEADER, 44 to 44, null), Triple(Glass.Surface.NAVIGATION, 327 to 54, null), Triple(Glass.Surface.FIELD, 322 to 210, 29f))) {
            lateinit var scene: Scene; lateinit var glazed: Glazed; val d = on { resources.displayMetrics.density }; val w = Math.round(size.first * d); val h = Math.round(size.second * d); val x = Math.round(40 * d); val y = Math.round(40 * d)
            on { val stage = FrameLayout(this); scene = Scene(this, dark); glazed = Glazed(this, scene, surface, dark, w, h, x, y, corner); stage.addView(scene, FrameLayout.LayoutParams(w + 2 * x, h + 2 * y)); stage.addView(glazed, FrameLayout.LayoutParams(w + 2 * x, h + 2 * y)); setContentView(stage) }
            until("the glass is drawn") { glazed.way != null && glazed.width > 0 }; ins.waitForIdleSync(); android.os.SystemClock.sleep(120); assertEquals(Tier.FULL, on { glazed.way }); val seen = picture(glazed)
            val bare = on { Bitmap.createBitmap(scene.width, scene.height, Bitmap.Config.ARGB_8888).also { scene.draw(Canvas(it)) } }; val pad = x; val behind = IntArray((w + 2 * pad) * (h + 2 * pad)); bare.getPixels(behind, 0, w + 2 * pad, 0, 0, w + 2 * pad, h + 2 * pad)
            val want = Glass.draw(behind, w, h, pad, Glass.Look(surface, dark, d.toDouble(), corner?.times(d)?.toDouble())); val got = IntArray(w * h); seen.getPixels(got, 0, w, x, y, w, h)
            // The rim's own line is drawn on top of the glass and is not part of the reference, so the outermost units are left to the eye.
            val edge = 2.2 * d; val off = ArrayList<Int>(); for (j in 0 until h) for (i in 0 until w) { val p = Glass.place(i + .5 - w / 2.0, j + .5 - h / 2.0, w, h, corner?.times(d)?.toDouble()); if (p.d < edge) continue; for (s in listOf(16, 8, 0)) off += abs((want[j * w + i] ushr s and 255) - (got[j * w + i] ushr s and 255)) }
            off.sort(); val mean = off.average(); val most = off[(off.size * .99).toInt()]; report.append("$surface ${if (dark) "dark" else "light"}: mean ${"%.2f".format(mean)}, 99 of 100 within $most, worst ${off.last()} of 255\n")
            if (photos) { val both = Bitmap.createBitmap(w, h * 2 + 8, Bitmap.Config.ARGB_8888); both.eraseColor(Color.GRAY); both.setPixels(got, 0, w, 0, 0, w, h); both.setPixels(want.map { it or (0xff shl 24) }.toIntArray(), 0, w, 0, h + 8, w, h); java.io.File(ins.targetContext.filesDir, "gallery").apply { mkdirs() }.resolve("e-glass-${surface.name.lowercase()}-${if (dark) "dark" else "light"}.png").outputStream().use { both.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            assertTrue("$report", mean < 2.5 && most <= 24)
        }
        println("GLASS\n$report"); java.io.File(ins.targetContext.filesDir, "glass-oracle.txt").writeText(report.toString())
    }
}
