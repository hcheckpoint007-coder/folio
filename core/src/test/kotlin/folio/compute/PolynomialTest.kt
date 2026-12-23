package folio.compute

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PolynomialTest {
    private fun e(s: String) = Exact.of(s)

    @Test fun theLessonCurveFactorsHasADoubleRootAndItsVertex() {
        val line = assertIs<Written.Curve>(Algebra.read("y = x² + 2x + 1"))
        assertEquals("x² + 2x + 1", line.p.written())
        val s = Algebra.study(line.p)
        assertEquals("(x + 1)²", s.factored)
        val roots = assertIs<Algebra.Solution.Values>(s.roots); assertEquals(listOf(e("-1")), roots.x); assertTrue(roots.double)
        assertEquals(e("-1") to e("0"), s.vertex); assertEquals("upwards", s.opens)
    }

    @Test fun anExpressionIsSimplifiedNeverSolved() {
        val line = assertIs<Written.Expression>(Algebra.read("x^2 + 2x + 1"))
        assertEquals("(x + 1)²", Algebra.factor(line.p))
        assertIs<Written.Expression>(Algebra.read("(x + 1)(x + 1)")).let { assertEquals(Poly.of(1, 2, 1), it.p) }
    }

    @Test fun theDistributionMistakeIsFoundWithoutGivingTheAnswer() {
        val a = Algebra.read("2(x + 3) = 10"); val b = Algebra.read("2x + 3 = 10"); val c = Algebra.read("2x + 6 = 10")
        val said = assertNotNull(Algebra.check(a, b))
        assertTrue("left side" in said, said); assertTrue("2(x + 3)" in said && "2x + 3" in said, said)
        assertTrue("6" !in said && "x = 2" !in said, "the hint gives nothing away: $said")
        assertNull(Algebra.check(a, c))
        val x = assertIs<Algebra.Solution.Values>((c as Written.Equation).let { Algebra.solve(it.left, it.right) }).x.single()
        assertEquals(e("2"), x)
        assertEquals(e("10") to e("10"), Algebra.substitute(a as Written.Equation, x))
    }

    @Test fun theQuizRateIsExact() {
        val eq = assertIs<Written.Equation>(Algebra.read("v = 3 * 6"))
        assertEquals(listOf(e("18")), assertIs<Algebra.Solution.Values>(Algebra.solve(eq.left, eq.right)).x)
    }

    @Test fun rootsAreFractionsOrSaidToBeIrrational() {
        val two = assertIs<Algebra.Solution.Values>(Algebra.solve(Poly.of(-6, 1, 2), Poly.ZERO))
        assertEquals(listOf(e("-2"), e("1.5")), two.x)
        assertEquals("2(x + 2)(x − 1.5)", Algebra.factor(Poly.of(-6, 1, 2)))
        assertIs<Algebra.Solution.Irrational>(Algebra.solve(Poly.of(-2, 0, 1), Poly.ZERO))
        assertIs<Algebra.Solution.None>(Algebra.solve(Poly.of(1, 0, 1), Poly.ZERO))
        assertIs<Algebra.Solution.Every>(Algebra.solve(Poly.of(1, 1), Poly.of(1, 1)))
    }

    @Test fun aWrongStepIsCaughtWhateverTheKindOfLineAndARightOneIsNot() {
        assertNotNull(Algebra.check(Algebra.read("2(x + 3)"), Algebra.read("2x + 3")))
        assertNull(Algebra.check(Algebra.read("2(x + 3)"), Algebra.read("2x + 6")))
        assertNotNull(Algebra.check(Algebra.read("y = 2x + 4"), Algebra.read("y = 2x + 5")))
        assertNotNull(Algebra.check(Algebra.read("2(x + 3) = 10"), Algebra.read("2x + 6")), "mixed kinds are not passed")
        assertNull(Algebra.check(Algebra.read("2x² - 4 = 0"), Algebra.read("x² - 2 = 0")), "scaling both sides follows")
        assertNull(Algebra.check(Algebra.read("x² = 0"), Algebra.read("x = 0")), "x² = 0 gives x = 0")
        assertNotNull(Algebra.check(Algebra.read("x² = 2x"), Algebra.read("x = 2")), "dividing by x loses a root")
    }

    /** What an outside review found: each was wrong before this change. */
    @Test fun whatTheOutsideReviewFoundStaysFixed() {
        assertNotNull(Algebra.check(Algebra.read("x + 1"), Algebra.read("y + 1")), "x + 1 is not y + 1")
        assertNotNull(Algebra.check(Algebra.read("x = 0"), Algebra.read("y = 0")), "x = 0 is not y = 0")
        assertFailsWith<Refused> { Algebra.read("2 1/2") }.let { assertTrue("5/2" in it.why) }
        assertFailsWith<Refused> { Algebra.read("((((x^3)^3)^3)^3)") }
        assertFailsWith<Refused> { Algebra.study(Poly.of(0, 0, 0, 1)) }
        assertEquals(Poly.of(-1, 0, 1), assertIs<Written.Expression>(Algebra.read("(x+1)(x-1)")).p)
    }

    @Test fun eachLetterIsItsOwnUnknown() {
        assertFailsWith<Refused> { Algebra.read("a = 2b") }
        assertFailsWith<Refused> { Algebra.read("y = 2") .let { if (it is Written.Equation && it.unknown == "y") throw Refused("ok") } }
        assertIs<Written.Curve>(Algebra.read("Y = X^2"))
        assertEquals("t", assertIs<Written.Equation>(Algebra.read("t + 1 = 3")).unknown)
        assertNotNull(Algebra.check(Algebra.read("2(x + 3) = 10"), runCatching { Algebra.read("y = 2") }.getOrElse { Algebra.read("x = 99") }), "y = 2 is not a correct next line for 2(x + 3) = 10")
    }

    @Test fun whatCannotBeReadIsRefusedInPlainWords() {
        assertFailsWith<Refused> { Algebra.read("x + y = 2") }.let { assertTrue("one unknown" in it.why) }
        assertFailsWith<Refused> { Algebra.read("(x + 1 = 2") }
        assertFailsWith<Refused> { Algebra.read("x = = 2") }
        assertFailsWith<Refused> { Algebra.solve(Poly.of(0, 0, 0, 1), Poly.ZERO) }
    }

    /** The same roots as Java's own, which Android has only from version 13. */
    @Test fun squareRootsAreExactAndNeedNothingNewerThanAndroidTen() {
        val r = java.util.Random(7); val near = (0L..300L).map(java.math.BigInteger::valueOf) + List(400) { java.math.BigInteger(1 + r.nextInt(500), r) }.flatMap { listOf(it, it * it, it * it + java.math.BigInteger.ONE, (it * it - java.math.BigInteger.ONE).max(java.math.BigInteger.ZERO)) }
        for (n in near) assertEquals(n.sqrt(), Roots.floor(n), "$n")
        for (t in listOf("0", "2", "9", "0.25", "1E+7", "1E-9", "123456789.123456789", "3E+40")) { val v = java.math.BigDecimal(t); val root = Roots.of(v)
            assertTrue((v.sqrt(java.math.MathContext(38)) - root).abs() <= v.sqrt(java.math.MathContext(5)).movePointLeft(36), "$t: $root") }
        assertEquals("x = −3 or x = 3", assertIs<Algebra.Solution.Values>(Algebra.solve(Poly.of(-9, 0, 1), Poly.ZERO)).x.sorted().joinToString(" or ") { "x = $it" })
    }
}
