package folio.compute

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** v8 B4: tests that mean what they say. A lost solution is named at its step; a valid step under a stated domain is not a mistake. */
class MeaningTest {
    @Test fun xSquaredEqualsOneThenXEqualsOneLosesMinusOne() {
        val why = assertNotNull(Algebra.check(Algebra.read("x² = 1"), Algebra.read("x = 1")))
        assertTrue("−1" in why || "-1" in why, why)
    }
    @Test fun withXAtLeastZeroTheSameConclusionIsValid() {
        assertNull(Algebra.check(Algebra.read("x² = 1"), Algebra.read("x = 1"), domain = Algebra.read("x ≥ 0")))
    }
    @Test fun anUnsupportedLineIsNotAWrongStep() {
        // x³ + x = 1 is read, but Folio has no exact way to solve it: said as that, never as a mistake.
        val why = assertNotNull(Algebra.check(Algebra.read("x^3 + x = 1"), Algebra.read("x = 1")))
        assertTrue("cannot be checked" in why, why); assertTrue("loses" !in why && "adds" !in why, why)
    }
    @Test fun aStepFollowsOrIsWrongOrCannotBeTold() {
        fun step(a: String, b: String) = Algebra.step(Algebra.read(a), Algebra.read(b))
        for ((a, b) in listOf("x^3 = 8" to "x = 2", "x^3 + x = 1" to "x = 1", "x = 2" to "x^3 = 8", "x > 2" to "x = 3")) assertTrue(step(a, b) is Algebra.Step.Unsure, "$a, $b: ${step(a, b)}")
        for ((a, b) in listOf("2x + 3 = 11" to "2x = 14", "x² = 1" to "x = 1", "x = 1" to "x² = 1", "x < 2" to "x > 2", "x = 1" to "y = 1")) assertTrue(step(a, b) is Algebra.Step.Wrong, "$a, $b: ${step(a, b)}")
        // A cubic only scaled needs no solving.
        for ((a, b) in listOf("2x = 8" to "x = 4", "2x^3 = 16" to "x^3 = 8", "2x = −8" to "x = −4", "2x < 4" to "x < 2")) assertTrue(step(a, b) === Algebra.Step.Follows, "$a, $b: ${step(a, b)}")
    }
}
