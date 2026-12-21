package studio.folio.tablet

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * The repair of the owner's report: Claude or Gemini chosen through OpenRouter asked for money despite a subscription. OpenRouter is its own account and is
 * said to be one; the funding message says no request reached the maker only where that is proven; payment is never the only way on; and while
 * "Never spend additional money" is on, only routes that certainly cost nothing extra are offered. Fake endpoints only; no real provider is called.
 */
class AiRoutesTest {
    private val server = MockWebServer()
    @After fun stop() = server.shutdown()
    private fun free(id: String) = AiChoice(AiProvider.ROUTER, id, false, price = folio.answer.Price("0", "0", from = "OpenRouter"))
    private fun paid(id: String) = AiChoice(AiProvider.ROUTER, id, false, price = folio.answer.Price("0.000003", "0.000015", from = "OpenRouter"))

    @Test fun onlyWhatCertainlyCostsNothingExtraIsFreeOfSpend() {
        assertEquals(RouteCost.FREE, AiRoutes.cost(free("openrouter/free"), planSignIn = true))
        assertEquals(RouteCost.SEPARATE, AiRoutes.cost(paid("anthropic/claude-sonnet-x"), planSignIn = true))
        assertEquals("a listed model without a price is not assumed free", RouteCost.SEPARATE, AiRoutes.cost(AiChoice(AiProvider.ROUTER, "google/gemini-flash-x", false), true))
        assertEquals(RouteCost.COVERED, AiRoutes.cost(AiChoice(AiProvider.CHATGPT, "gpt-x", true), planSignIn = true))
        assertEquals("a ChatGPT developer key is not a plan", RouteCost.UNKNOWN, AiRoutes.cost(AiChoice(AiProvider.CHATGPT, "gpt-x", true), planSignIn = false))
        assertEquals("included Claude credits cannot be confirmed", RouteCost.UNKNOWN, AiRoutes.cost(AiChoice(AiProvider.CLAUDE, "claude-x", true), true))
        assertEquals("a Google sign-in proves no cover", RouteCost.UNKNOWN, AiRoutes.cost(AiChoice(AiProvider.GEMINI, "gemini-x", true), true))
        assertTrue(AiRoutes.spendsNothing(RouteCost.FREE)); assertTrue(AiRoutes.spendsNothing(RouteCost.COVERED))
        assertFalse(AiRoutes.spendsNothing(RouteCost.SEPARATE)); assertFalse(AiRoutes.spendsNothing(RouteCost.UNKNOWN))
    }

    @Test fun theFundingMessageSaysOnlyWhatIsKnown() {
        assertEquals("You signed in to OpenRouter. It bills separately from your Gemini subscription. No request was sent to Gemini.", AiRoutes.funding("google/gemini-flash-x", Reached.REFUSED))
        assertEquals("You signed in to OpenRouter. It bills separately from your Claude subscription. No request was sent to Claude.", AiRoutes.funding("anthropic/claude-sonnet-x", Reached.NOT_SENT))
        assertEquals("You signed in to OpenRouter. It bills separately from your Gemini subscription. We couldn't confirm whether the request completed.", AiRoutes.funding("google/gemini-flash-x", Reached.SENT))
        val ways = AiRoutes.fundingWays("anthropic/claude-sonnet-x")
        assertEquals(listOf("Check direct Claude access", "Check included benefits", "Use an eligible free model", "Continue offline"), ways)
        assertTrue("never a purchase", ways.none { "buy" in it.lowercase() || "credit" in it.lowercase() || "pay" in it.lowercase() })
    }

    /** A real 402 from a fake OpenRouter: refused before any answer, so the request is known not to have reached the maker. */
    @Test fun aRefusalForWantOfFundsIsKnownNotToHaveReachedTheMaker() {
        server.enqueue(MockResponse().setResponseCode(402).setBody("""{"error":{"code":402,"message":"Insufficient credits"}}""")); server.start()
        // Never resolve or connect to any production host, even when a test fails.
        val local = AiHttp.http.newBuilder().callTimeout(4, java.util.concurrent.TimeUnit.SECONDS).addInterceptor { chain ->
            val r = chain.request(); chain.proceed(r.newBuilder().url(server.url(r.url.encodedPath).newBuilder().query(r.url.query).build()).build()) }.build()
        val http = AiHttp(AiProvider.ROUTER, { true }, { AiAccess("fake-token-not-a-secret", personalKey = true) }, local)
        // Only this fake server is reachable; the switch is put back whatever happens.
        val was = folio.assistant.Outside.allowed; folio.assistant.Outside.allowed = true
        val failure = try { runCatching { http.stream(paid("google/gemini-flash-x"), "Explain", "x", null) {} }.exceptionOrNull() as? AiFailure } finally { folio.assistant.Outside.allowed = was }
        assertEquals(AiIssue.BILLING, failure?.issue)
        assertEquals(Reached.REFUSED, http.reached)
        val said = AiRoutes.funding("google/gemini-flash-x", http.reached)
        assertTrue(said, said.endsWith("No request was sent to Gemini."))
        assertFalse("no token in what is said", "fake-token" in said)
        assertEquals("one request, no paid retry", 1, server.requestCount)
    }

    @Test fun benefitsAreNeverPromised() {
        for (p in AiProvider.entries) { val b = AiRoutes.benefits(p); assertFalse(p.name, "\$" in b); assertFalse(p.name, "guarantee" in b.lowercase()) }
        assertTrue("linked billing" in AiRoutes.benefits(AiProvider.CLAUDE))
        assertTrue("proves neither access nor cover" in AiRoutes.benefits(AiProvider.GEMINI))
        assertTrue("never to a Claude or Gemini subscription" in AiRoutes.benefits(AiProvider.ROUTER))
    }
}
