package folio.assistant

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The Mac's last shared point before the network refuses, before any connection, whatever Never spend additional money keeps back. */
class AssistantGateTest {
    @AfterTest fun off() { Outside.allowed = false }

    @Test fun neverSpendStopsEveryRouteThatMayCostBeforeConnecting() {
        Outside.allowed = true
        for ((provider, model, web) in listOf(Triple(Provider.CLAUDE, "claude-x", false), Triple(Provider.OPENAI, "gpt-x", false), Triple(Provider.ROUTER, "anthropic/claude-x", false),
                Triple(Provider.ROUTER, "openrouter/free", true))) {
            val e = assertFailsWith<AssistantError> { Assistant.run(Request("some words", "Explain", provider, model, web = web, neverSpend = true), key = "fake-not-a-secret") {} }
            assertTrue("money" in e.message.orEmpty() || "billable" in e.message.orEmpty(), "$provider $model: ${e.message}")
        }
        assertEquals(folio.policy.MaxCost.NONE, Request("w", "q", Provider.ROUTER, "openrouter/free").maxCost)
        assertEquals(folio.policy.MaxCost.INCLUDED, Request("w", "q", Provider.CHATGPT, "gpt").maxCost)
    }

    @Test fun aPrivateNoteNeverLeavesAndTheSwitchStillComesFirst() {
        Outside.allowed = false
        assertFailsWith<Outside.NotAllowed> { Assistant.run(Request("w", "q", Provider.CLAUDE, "c", neverSpend = false), key = "k") {} }
    }
}
