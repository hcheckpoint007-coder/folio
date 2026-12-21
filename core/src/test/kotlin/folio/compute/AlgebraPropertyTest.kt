package folio.compute

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The solver against what must be true, not against itself: answers are put back into the line, curves built from chosen roots must give those roots,
 * inequalities are tested at random points, and a table of cases was worked by hand.
 */
class AlgebraPropertyTest {
    private val r = Random(20261221)
    private fun e(n: Long) = Exact.of(n)
    private fun frac() = Exact.of(r.nextLong(-40, 41)) / Exact.of(r.nextLong(1, 9))
    private fun nonzero(): Long { var v = 0L; while (v == 0L) v = r.nextLong(-9, 10); return v }
    private fun inSet(set: List<Interval>, t: Exact) = set.any { i ->
        (i.low == null || (if (i.lowIn) t >= i.low else t > i.low)) && (i.high == null || (if (i.highIn) t <= i.high else t < i.high)) }

    @Test fun linearAnswersPutBackGiveBothSidesEqual() = repeat(3000) {
        val a = nonzero(); val b = r.nextLong(-20, 21); val c = r.nextLong(-50, 51)
        val line = "$a(x + $b) = $c".replace("+ -", "- ")
        val w = assertIs<Written.Equation>(Algebra.read(line), line)
        val x = assertIs<Algebra.Solution.Values>(Algebra.solve(w.left, w.right), line).x.single()
        val (l, rr) = Algebra.substitute(w, x); assertEquals(l, rr, line)
        assertEquals(e(c) / e(a) - e(b), x, line)
    }

    @Test fun curvesBuiltFromTheirRootsGiveThoseRootsAndFactorBack() = repeat(2000) {
        val r1 = frac(); val r2 = frac(); val a = Exact.of(nonzero())
        val p = Poly(listOf(a)) * (Poly.X - Poly.constant(r1)) * (Poly.X - Poly.constant(r2))
        val s = assertIs<Algebra.Solution.Values>(Algebra.solve(p, Poly.ZERO))
        assertEquals(setOf(r1, r2), s.x.toSet(), "$p"); assertEquals(r1 == r2, s.double)
        for (x in s.x) assertTrue(p.at(x).isZero)
        assertNotNull(Algebra.factor(p))
    }

    @Test fun integerPolynomialsReadBackAsWritten() = repeat(2000) {
        val p = Poly(List(r.nextInt(1, 4)) { Exact.of(r.nextLong(-12, 13)) })
        if (p.degree < 0) return@repeat
        assertEquals(p, assertIs<Written.Expression>(Algebra.read(p.written())).p, p.written())
    }

    @Test fun equivalentStepsFollowAndChangedOnesDoNot() = repeat(2000) {
        val a = nonzero(); val b = r.nextLong(-20, 21); val c = r.nextLong(-30, 31); val k = nonzero(); val d = r.nextLong(1, 15)
        val first = Algebra.read("${a}x + $b = $c".replace("+ -", "- "))
        assertNull(Algebra.check(first, Algebra.read("${a * k}x + ${b * k} = ${c * k}".replace("+ -", "- "))), "scaled by $k")
        assertNull(Algebra.check(first, Algebra.read("${a}x + ${b + d} = ${c + d}".replace("+ -", "- "))), "$d added to both sides")
        assertNotNull(Algebra.check(first, Algebra.read("${a}x + ${b + d} = $c".replace("+ -", "- "))), "$d added to one side only")
    }

    @Test fun inequalitiesHoldExactlyWhereTheySay() = repeat(1500) {
        val r1 = Exact.of(r.nextLong(-10, 11)); val r2 = Exact.of(r.nextLong(-10, 11)); val a = Exact.of(nonzero())
        val p = if (r.nextBoolean()) Poly(listOf(a)) * (Poly.X - Poly.constant(r1)) * (Poly.X - Poly.constant(r2)) else Poly(listOf(-a * r1, a))
        val op = listOf("<", "<=", ">", ">=")[r.nextInt(4)]
        val set = Algebra.interval(p, op)
        repeat(40) {
            val t = frac()
            val v = p.at(t); val truth = when (op) { "<" -> v.sign < 0; "<=" -> v.sign <= 0; ">" -> v.sign > 0; else -> v.sign >= 0 }
            assertEquals(truth, inSet(set, t), "$p $op 0 at $t: ${Algebra.describe(set)}")
        }
        for (b in listOf(r1, r2)) { val v = p.at(b); assertEquals(when (op) { "<" -> v.sign < 0; "<=" -> v.sign <= 0; ">" -> v.sign > 0; else -> v.sign >= 0 }, inSet(set, b), "boundary $b") }
    }

    /** Worked by hand. */
    @Test fun handWorkedTable() {
        fun solve(line: String) = when (val w = Algebra.read(line)) {
            is Written.Equation -> when (val s = Algebra.solve(w.left, w.right)) { is Algebra.Solution.Values -> s.x.joinToString(" or ") { "${w.unknown} = $it" }; else -> s::class.simpleName!! }
            is Written.Inequality -> Algebra.describe(Algebra.solve(w), w.unknown)
            else -> error(line)
        }
        val table = listOf(
            "x/2 + 1 = 3" to "x = 4", "-3x = 9" to "x = −3", "0.5x = 2" to "x = 4", "3/4 * x = 3" to "x = 4", "(x - 1)^2 = 0" to "x = 1",
            "x^2 = 9" to "x = −3 or x = 3", "2x^2 - 8 = 0" to "x = −2 or x = 2", "t + 1 = 3" to "t = 2", "x - x = 0" to "Every", "x - x = 1" to "None",
            "2x + 3 < 7" to "x < 2", "-2x < 4" to "x > −2", "-2x <= 4" to "x ≥ −2", "x^2 - 4 > 0" to "x < −2 or x > 2", "x^2 - 4 <= 0" to "−2 ≤ x ≤ 2",
            "(x + 1)^2 > 0" to "every x except x = −1", "(x + 1)^2 <= 0" to "x = −1", "x^2 + 1 < 0" to "no real x", "x^2 >= 0" to "every x", "3 > 2" to "every x",
        )
        for ((line, want) in table) assertEquals(want, solve(line), line)
    }

    @Test fun oneWayStepsAndTurnedComparisonsAreNamed() {
        assertTrue("loses a solution" in assertNotNull(Algebra.check(Algebra.read("x^2 = 2x"), Algebra.read("x = 2"))))
        assertTrue("adds a solution" in assertNotNull(Algebra.check(Algebra.read("x = 2"), Algebra.read("x^2 = 4"))))
        assertTrue("turns the comparison round" in assertNotNull(Algebra.check(Algebra.read("-2x < 4"), Algebra.read("x < -2"))))
        assertNull(Algebra.check(Algebra.read("-2x < 4"), Algebra.read("x > -2")))
        assertNotNull(Algebra.check(Algebra.read("x < 2"), Algebra.read("x = 2")))
    }

    @Test fun whatIsNotSupportedSaysSo() {
        assertTrue("unit" in assertFailsWith<Refused> { Algebra.read("3 cm + 2 cm") }.why)
        assertFailsWith<Refused> { Algebra.read("1/x = 2") }
        assertFailsWith<Refused> { Algebra.read("x^4 = 1") }
        assertTrue("not fractions" in assertFailsWith<Refused> { Algebra.solve(Algebra.read("x^2 - 2 < 0") as Written.Inequality) }.why)
        assertFailsWith<Refused> { Algebra.read("x < 2 < 3") }
    }
}
