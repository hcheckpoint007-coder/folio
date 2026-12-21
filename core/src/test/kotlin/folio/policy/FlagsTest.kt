package folio.policy

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FlagsTest {
    @Test fun missingDamagedAndCarriedOverValuesAreTheSafeSide() {
        for (raw in listOf(null, "true", 1, "yes", emptySet<String>())) { assertFalse(Flags.outside(raw), "$raw"); assertTrue(Flags.noSpend(raw), "$raw") }
        assertTrue(Flags.outside(true)); assertFalse(Flags.outside(false))
        assertFalse(Flags.noSpend(false)); assertTrue(Flags.noSpend(true))
    }
}
