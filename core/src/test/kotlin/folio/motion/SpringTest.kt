package folio.motion

import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The movement is held against the agreed reference, written out here once more as it stands in the specification and without Folio's own code. */
class SpringTest {
    private class Reference(val k: Double, val b: Double, var x: Double = 0.0, var v: Double = 0.0, val target: Double = 1.0) { fun step(dt: Double = 1.0 / 60) { v += (target - x) * k * dt; v *= exp(-b * dt); x += v * dt; if (abs(target - x) < .015 && abs(v) < .08) { x = target; v = 0.0 } } }
    private fun unit(r: Role) = Springs(1, r).apply { jump(0.0); aim(1.0) }

    @Test fun itIsAtTheAgreedPlaceAtTheAgreedTime() {
        for ((role, want) in mapOf(Role.PANEL to listOf(.5755, .9160, 1.0026), Role.TOOLBAR to listOf(.6305, .9943, 1.0199), Role.WORKSPACE to listOf(.3660, .6797, .8930)))
            for ((i, steps) in listOf(6, 12, 21).withIndex()) { val s = unit(role); repeat(steps) { s.step(1 / 60.0) }; assertEquals(want[i], s.at[0], .0001, "$role after ${steps * 1000 / 60} ms") }
    }
    @Test fun itFollowsTheReferenceStepByStep() { for (r in Role.entries) for ((x0, v0) in listOf(0.0 to 0.0, .4 to -6.0, 1.3 to 9.0)) { val a = Reference(r.pull, r.drag, x0, v0); val s = Springs(1, r).apply { jump(x0); push(v0); aim(1.0) }; repeat(18) { n -> a.step(); s.step(1 / 60.0); if (a.x != 1.0) { assertEquals(a.x, s.at[0], 1e-9, "$r $n"); assertEquals(a.v, s.speed[0], 1e-9, "$r $n") } } } }
    /** The same moment looks the same at every rate, with frames missing too. */
    @Test fun everyScreenShowsTheSameMovement() {
        for (r in Role.entries) { val at = { hz: Double, ms: Int -> unit(r).apply { var t = 0.0; while (t + 1 / hz <= ms / 1000.0 + 1e-9) { step(1 / hz); t += 1 / hz }; if (ms / 1000.0 - t > 1e-9) step(ms / 1000.0 - t) }.at[0] }
            for (ms in listOf(30, 100, 137, 200, 350, 500)) { val want = at(60.0, ms); for (hz in listOf(90.0, 120.0, 144.0, 47.0, 31.0)) assertEquals(want, at(hz, ms), 1e-6, "$r at $hz Hz after $ms ms") } }
    }
    /** Turned round anywhere, neither the place nor the speed changes in that moment, and the next moment follows from them. */
    @Test fun aNewGoalNeverJerks() { for (r in Role.entries) for (n in 1..40) { val s = Springs(1, r).apply { jump(0.0); aim(500.0) }; repeat(n) { s.step(1 / 120.0) }; val x = s.at[0]; val v = s.speed[0]; s.aim(-100.0); assertEquals(x, s.at[0]); assertEquals(v, s.speed[0]); s.step(1e-4); assertEquals(x, s.at[0], abs(v) * 1e-4 + .4, "$r $n"); repeat(400) { s.step(1 / 120.0) }; assertEquals(-100.0, s.at[0], .05) } }
    /** What was written into it from outside is where it goes on from. */
    @Test fun itIsTakenFromWhereAHandPutIt() { val s = Springs(2, Role.TOOLBAR).apply { jump(0.0, 0.0); aim(100.0, 50.0) }; repeat(5) { s.step(1 / 60.0) }; s.at[0] = 70.0; s.speed[0] = -200.0; val y = s.at[1]; s.step(1e-6); assertEquals(70.0, s.at[0], .01); assertTrue(abs(s.at[1] - y) < .01); repeat(200) { s.step(1 / 60.0) }; assertEquals(100.0, s.at[0], .05) }
    @Test fun itPassesItsGoalOnlyAsFarAsTheReference() { for ((r, most) in mapOf(Role.PANEL to .006, Role.TOOLBAR to .04, Role.WORKSPACE to 1e-6)) { val s = unit(r); var top = 0.0; repeat(240) { s.step(1 / 120.0); top = maxOf(top, s.at[0]) }; assertTrue(top - 1 <= most, "$r passes its goal by ${top - 1}") } }
    /** About 350, 467 and 683 ms for a way of one, as the reference stops. */
    @Test fun itEndsWhenTheReferenceEnds() { for ((r, ms) in mapOf(Role.PANEL to 350, Role.TOOLBAR to 467, Role.WORKSPACE to 683)) { val s = unit(r); var n = 0; while (!s.settled(Springs.NEAR) && n < 200) { s.step(1 / 60.0); n++ }; assertEquals(ms.toDouble(), n * 1000 / 60.0, 17.0, "$r") } }
}
