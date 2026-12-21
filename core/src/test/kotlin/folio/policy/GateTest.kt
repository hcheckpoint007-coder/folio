package folio.policy

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Every combination of the conditions the brief names, against an expectation written separately from the gate (a list of what must hold, not a copy of
 * its order of checks). Then random sequences of events between making an operation and sending it.
 */
class GateTest {
    private data class Case(
        val stage: Stage, val purpose: Purpose, val practice: Boolean, val aiEnabled: Boolean, val external: Boolean, val neverSpend: Boolean,
        val credential: Boolean, val cost: MaxCost, val web: Boolean, val online: Boolean, val staleRevision: Boolean, val revoked: Boolean,
        val changedSelection: Boolean, val fallback: Boolean,
    )

    private fun op(c: Case) = Outbound(
        purpose = c.purpose, vault = "library", context = if (c.practice) Context.PRACTICE else Context.PRODUCTION, document = "d1", selection = "s1", revision = "r1",
        account = "acct", provider = "P", model = "m", destination = "api.example", tools = if (c.web) setOf("web_search") else emptySet(), maxCost = c.cost,
        privacyGeneration = 1, authorizationGeneration = 7, fallbackFrom = if (c.fallback) "m0" else null,
    )
    private fun moment(c: Case) = Moment(
        vault = "library", context = Context.PRODUCTION, aiEnabled = c.aiEnabled, externalProviders = c.external, neverSpend = c.neverSpend,
        credentialValid = c.credential, online = c.online, privacyGeneration = 1, authorizationGeneration = if (c.revoked) 8 else 7,
        selectionNow = if (c.changedSelection) "s2" else "s1", revisionNow = if (c.staleRevision) "r2" else "r1",
    )

    /** What must be true for an operation to go, said plainly and independently of the gate's code. */
    private fun expected(c: Case): Boolean {
        val fromProduction = !c.practice
        val aiAvailable = c.aiEnabled || c.purpose == Purpose.AUTHENTICATION
        val reachAllowed = !c.purpose.external || c.external
        val stillTheSame = !c.revoked && !c.staleRevision && !c.changedSelection
        if (!(fromProduction && aiAvailable && reachAllowed && stillTheSame)) return false
        if (c.stage != Stage.DISPATCH) return true
        val certainlyNoExtraCharge = (c.cost == MaxCost.NONE || c.cost == MaxCost.INCLUDED) && !c.web
        val noChargeAtAll = c.cost == MaxCost.NONE && !c.web
        val moneyOk = !c.neverSpend || certainlyNoExtraCharge
        val fallbackOk = !c.fallback || noChargeAtAll
        val credentialOk = !c.purpose.needsCredential || c.credential
        val networkOk = c.online || c.purpose == Purpose.PAIRED_INFERENCE
        return moneyOk && fallbackOk && credentialOk && networkOk
    }

    @Test fun everyCombinationMatchesTheIndependentRule() {
        var n = 0; var allowed = 0
        val b = listOf(false, true)
        for (stage in Stage.entries) for (purpose in Purpose.entries) for (practice in b) for (ai in b) for (external in b) for (never in b) for (cred in b)
            for (cost in MaxCost.entries) for (web in b) for (online in b) for (stale in b) for (revoked in b) for (changed in b) for (fallback in b) {
                val c = Case(stage, purpose, practice, ai, external, never, cred, cost, web, online, stale, revoked, changed, fallback)
                val v = Gate.decide(op(c), moment(c), stage)
                assertEquals(expected(c), v.allowed, "$c gave $v")
                n++; if (v.allowed) allowed++
            }
        assertEquals(3 * Purpose.entries.size * 4 * (1 shl 11), n)
        assertTrue(allowed in 1 until n, "both outcomes occur: $allowed of $n")
    }

    @Test fun practiceNeverGoesAnywhereWhateverElseIsTrue() {
        for (purpose in Purpose.entries) for (stage in Stage.entries) {
            val o = Outbound(purpose, "practice", Context.PRACTICE, provider = "P", destination = "x", maxCost = MaxCost.NONE, privacyGeneration = 0, authorizationGeneration = 0)
            val m = Moment("practice", Context.PRACTICE, aiEnabled = true, externalProviders = true, neverSpend = false, credentialValid = true, online = true, privacyGeneration = 0, authorizationGeneration = 0)
            assertEquals(Verdict.Deny(Reason.PRACTICE), Gate.decide(o, m, stage))
            // Even an operation that claims production is refused while the app is in practice.
            assertEquals(Verdict.Deny(Reason.PRACTICE), Gate.decide(o.copy(context = Context.PRODUCTION, vault = "library"), m.copy(vault = "library"), stage))
        }
    }

    @Test fun aPrivateOrDeletedNoteStopsEverythingThatCarriesIt() {
        val o = Outbound(Purpose.INFERENCE, "library", Context.PRODUCTION, document = "d", provider = "P", destination = "x", maxCost = MaxCost.NONE, privacyGeneration = 0, authorizationGeneration = 0)
        val m = Moment("library", Context.PRODUCTION, true, true, true, true, true, 0, 0)
        assertTrue(Gate.decide(o, m).allowed)
        assertEquals(Verdict.Deny(Reason.PRIVATE), Gate.decide(o, m.copy(documentPrivate = true)))
        assertEquals(Verdict.Deny(Reason.GONE), Gate.decide(o, m.copy(documentPresent = false)))
        assertEquals(Verdict.Deny(Reason.PRIVATE), Gate.decide(o, m.copy(privacyGeneration = 1), Stage.APPLY))
        assertEquals(Verdict.Deny(Reason.VAULT), Gate.decide(o, m.copy(vault = "other")))
    }

    /**
     * Random lives of one operation: made, then any number of events, then sent, then its answer taken, then applied. Whatever happened in between that
     * withdraws permission or changes the selection stops it at the next check; nothing else does.
     */
    @Test fun randomEventsBetweenMakingAndSendingAreAlwaysNoticed() {
        val r = Random(20261221)
        repeat(20_000) {
            var m = Moment("library", Context.PRODUCTION, aiEnabled = true, externalProviders = true, neverSpend = r.nextBoolean(), credentialValid = true, online = true,
                privacyGeneration = 3, authorizationGeneration = 9, selectionNow = "s", revisionNow = "r")
            val cost = MaxCost.entries[r.nextInt(4)]
            val o = Outbound(Purpose.INFERENCE, "library", Context.PRODUCTION, document = "d", selection = "s", revision = "r", provider = "P", destination = "x",
                maxCost = cost, privacyGeneration = m.privacyGeneration, authorizationGeneration = m.authorizationGeneration)
            var withdrawn = false; var mayCost = m.neverSpend && (cost == MaxCost.PAID || cost == MaxCost.UNKNOWN)
            val stages = Stage.entries.toMutableList()
            for (stage in stages) {
                repeat(r.nextInt(4)) {
                    when (r.nextInt(8)) {
                        0 -> { m = m.copy(externalProviders = false); withdrawn = true }
                        1 -> { m = m.copy(authorizationGeneration = m.authorizationGeneration + 1); withdrawn = true }
                        2 -> { m = m.copy(selectionNow = "s'"); withdrawn = true }
                        3 -> { m = m.copy(revisionNow = "r'"); withdrawn = true }
                        4 -> { m = m.copy(privacyGeneration = m.privacyGeneration + 1); withdrawn = true }
                        5 -> { m = m.copy(context = Context.PRACTICE); withdrawn = true }
                        6 -> { if (stage == Stage.DISPATCH) { m = m.copy(neverSpend = true); mayCost = cost == MaxCost.PAID || cost == MaxCost.UNKNOWN } }
                        else -> {}
                    }
                }
                val v = Gate.decide(o, m, stage)
                val blockedByMoney = stage == Stage.DISPATCH && mayCost
                assertEquals(!withdrawn && !blockedByMoney, v.allowed, "stage $stage, $m, $o -> $v")
                if (!v.allowed) break
            }
        }
    }

    @Test fun aChargedToolMakesAFreeModelPaid() {
        val o = Outbound(Purpose.WEB_SEARCH, "library", Context.PRODUCTION, provider = "ROUTER", model = "openrouter/free", destination = "openrouter.ai", tools = setOf("web_search"),
            maxCost = MaxCost.NONE, privacyGeneration = 0, authorizationGeneration = 0)
        assertEquals(MaxCost.PAID, Gate.effectiveCost(o))
        assertFalse(Gate.decide(o, Moment("library", Context.PRODUCTION, true, true, true, true, true, 0, 0)).allowed)
    }
}
