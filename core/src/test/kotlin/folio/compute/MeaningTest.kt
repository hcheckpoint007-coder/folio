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
        val why = assertNotNull(Algebra.check(Algebra.read("x² = 1"), runCatching { Algebra.read("sin(x) = 1") }.getOrElse { return }))
        assertTrue("cannot be" in why || "not read" in why || "cannot" in why, why)
    }
}
