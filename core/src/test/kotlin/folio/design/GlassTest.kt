package folio.design

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlassTest {
    private fun grid(w: Int, h: Int, pad: Int) = IntArray((w + 2 * pad) * (h + 2 * pad)) { n -> val x = n % (w + 2 * pad) - pad; val y = n / (w + 2 * pad) - pad; if (x.mod(16) == 0 || y.mod(16) == 0) 0xff58667c.toInt() else 0xfff9f8f4.toInt() }
    private fun plain(w: Int, h: Int, pad: Int, c: Int) = IntArray((w + 2 * pad) * (h + 2 * pad)) { c }

    /** A circle is a circle: the same at every quarter, and equal axes. */
    @Test fun aCircleIsRound() { val n = 96; val g = Glass.draw(plain(n, n, 20, 0xfff9f8f4.toInt()), n, n, 20, Glass.Look(Glass.Surface.TOOL, false, 2.0)); fun a(x: Int, y: Int) = g[y * n + x] ushr 24
        for (y in 0 until n) for (x in 0 until n) { assertEquals(a(x, y), a(n - 1 - x, y)); assertEquals(a(x, y), a(y, x)) }; val wide = (0 until n).count { a(it, n / 2) > 127 }; val tall = (0 until n).count { a(n / 2, it) > 127 }; assertEquals(wide, tall); assertEquals(n, wide); assertEquals(0, a(0, 0)) }
    /** The bending lives in a narrow band at the edge, ends in the middle but for the agreed small enlargement, and points inwards. */
    @Test fun onlyTheEdgeBends() { val h = 128; val w = 652; val band = h / 2.0 * Glass.DEPTH; val power = Glass.STRENGTH; var last = -1.0
        for (inside in listOf(40.0, 20.0, 16.0, 10.0, 5.0, 2.0)) { val v = -(h / 2.0 - inside); val p = Glass.place(0.0, v, w, h, null); assertEquals(inside, p.d, 1e-9); val (dx, dy) = Glass.shift(p, 0.0, v, band, power); val own = v * .023 * power; assertEquals(0.0, dx, 1e-9); val bend = own - dy; if (inside > band) assertEquals(0.0, bend, 1e-9) else { assertTrue(bend > last, "$inside: $bend after $last"); last = bend } } }
    /** Where the straight part meets the round end nothing jumps, neither the place nor the direction. */
    @Test fun theJoinIsSmooth() { val w = 652; val h = 128; val m = (w - h) / 2.0; for (v in listOf(-60.0, -45.0, 10.0, 58.0)) { val a = Glass.place(m - .001, v, w, h, null); val b = Glass.place(m + .001, v, w, h, null); assertEquals(a.d, b.d, 1e-3); assertEquals(a.nx, b.nx, 1e-3); assertEquals(a.ny, b.ny, 1e-3) } }
    /** A panel whose corners are half its height is the pill, point for point. */
    @Test fun aPanelWithFullCornersIsThePill() { for ((w, h) in listOf(327 to 54, 64 to 64)) for (y in 0 until h step 3) for (x in 0 until w step 3) { val u = x + .5 - w / 2.0; val v = y + .5 - h / 2.0; val a = Glass.place(u, v, w, h, null); val b = Glass.place(u, v, w, h, h / 2.0); assertEquals(a.d, b.d, 1e-9, "$x $y"); if (abs(u) > (w - h) / 2.0 && hypot(a.nx, a.ny) > 0) { assertEquals(a.nx, b.nx, 1e-9); assertEquals(a.ny, b.ny, 1e-9) } } }
    /** Words on the glass keep 4.5:1 over white margins, black scans, handwriting and strong photographs, in both appearances, and so does the chosen word on a lens. */
    @Test fun wordsStayLegibleWhateverPassesBeneath() {
        val beneath = listOf(0xffffff, 0x000000, 0xf9f8f4, 0x171b22, 0xa6c5ff, 0x202b3e, 0xff0000, 0x00ff00, 0x0000ff, 0xffff00, 0x00ffff, 0xff00ff, 0x808080, 0xe07020).map { it or (0xff shl 24) }
        var worst = 99.0 to ""
        for (dark in listOf(false, true)) for (s in Glass.Surface.entries) for (c in beneath) {
            if (s == Glass.Surface.INSPECTION) continue
            val g = Glass.draw(plain(80, 40, 24, c), 80, 40, 24, Glass.Look(s, dark, 1.0))[20 * 80 + 40]
            for (word in if (s.child) listOf(Token.TEXT, Token.ACTION) else listOf(Token.TEXT)) {
                val k = Tint.contrast(word.of(dark), g); if (k < worst.first) worst = k to "$s $word dark=$dark over ${Integer.toHexString(c)}"
                assertTrue(k >= 4.5, "$s $word dark=$dark over ${Integer.toHexString(c)}: $k")
            }
        }
        println("least contrast on glass: $worst")
    }
    /** Over the pages Folio draws itself the limit is never reached, so the agreed glass stays as it is. A magnifier has no limit at all. */
    @Test fun ordinaryPagesKeepTheAgreedGlass() {
        for (dark in listOf(false, true)) for (s in Glass.Surface.entries) { val look = Glass.Look(s, dark, 1.0); val page = if (dark) 0x171b22 else 0xf9f8f4
            val g = Glass.draw(plain(80, 40, 24, page or (0xff shl 24)), 80, 40, 24, look)[20 * 80 + 40]; val goal = Glass.target(dark)
            for (k in 0..2) { val p = page ushr 16 - 8 * k and 255; assertEquals(p + (goal[k] - p) * look.tint, (g ushr 16 - 8 * k and 255).toDouble(), .6, "$s dark=$dark") } }
        assertEquals(null, Glass.Look(Glass.Surface.INSPECTION, true, 1.0).bound)
    }
    /** Over one colour nothing can be bent, so what remains is the agreed tint. Checked by hand: .24 of the way from the paper to 249, 252, 255. */
    @Test fun theMiddleIsTheAgreedTint() { val g = Glass.draw(plain(326, 64, 20, 0xffa0b0c0.toInt()), 326, 64, 20, Glass.Look(Glass.Surface.SHELF, false, 1.0)); val c = g[32 * 326 + 163]; assertEquals((160 + (249 - 160) * .24).toInt().toDouble(), (c ushr 16 and 255).toDouble(), 1.0); assertEquals((176 + (252 - 176) * .24), (c ushr 8 and 255).toDouble(), 1.0); assertEquals((192 + (255 - 192) * .24), (c and 255).toDouble(), 1.0)
        val lens = Glass.Look(Glass.Surface.TOOL, false, 1.0); assertEquals(.40, lens.tint, 1e-12); assertEquals(.86 * 1.12, lens.power, 1e-12); assertEquals(.86 * 1.1, Glass.Look(Glass.Surface.SHELF, true, 1.0, press = 1.0).power, 1e-12) }
    /** With no strength the picture behind stands still; with the agreed strength its lines move at the rim and only there. */
    @Test fun theLinesBehindAreBentAtTheRim() { val w = 327; val h = 54; val pad = 24; val back = grid(w, h, pad); fun at(s: Double) = Glass.draw(back, w, h, pad, Glass.Look(Glass.Surface.DEFAULT, false, 1.0, strength = s, light = .0))
    val still = at(.0); val bent = at(Glass.STRENGTH); var rim = 0; var middle = 0
        // Around the middle column, where the agreed small enlargement moves nothing to speak of.
        for (y in 0 until h) for (x in w / 2 - 20..w / 2 + 20) if (abs((still[y * w + x] ushr 8 and 255) - (bent[y * w + x] ushr 8 and 255)) > 70) { if (minOf(y, h - 1 - y) < 8) rim++ else if (minOf(y, h - 1 - y) > 14) middle++ }; assertTrue(rim > 40, "$rim at the rim"); assertEquals(0, middle, "$rim at the rim, $middle in the middle") }
    /** The light comes from above and wanders a little with the movement. */
    @Test fun theUpperEdgeCatchesTheLight() { val n = 88; val dark = plain(n, n, 20, 0xff101216.toInt()); val g = Glass.draw(dark, n, n, 20, Glass.Look(Glass.Surface.HEADER, true, 2.0)); fun lum(x: Int, y: Int) = g[y * n + x] and 255
    assertTrue(lum(n / 2, 2) > lum(n / 2, n - 3) + 20, "${lum(n / 2, 2)} above, ${lum(n / 2, n - 3)} below"); val fast = Glass.draw(dark, n, n, 20, Glass.Look(Glass.Surface.HEADER, true, 2.0, vx = 4000.0)); assertTrue((fast[14 * n + n - 14] and 255) > (g[14 * n + n - 14] and 255)) }
}
