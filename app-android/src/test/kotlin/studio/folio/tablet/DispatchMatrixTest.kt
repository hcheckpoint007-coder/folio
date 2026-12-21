package studio.folio.tablet

import folio.policy.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The gate at the lowest point, proven by what actually reaches a server. The real request class ([AiHttp]) is pointed at a fake server through an
 * interceptor that never lets a request reach a real host, and asks the gate immediately before it would send. Every combination of the conditions in
 * the brief is tried; a combination the independent rule forbids must leave the server with zero requests, and one it allows must arrive exactly once.
 */
class DispatchMatrixTest {
    private val server = MockWebServer()
    private val arrived = AtomicInteger()
    private val local = AiHttp.http.newBuilder().callTimeout(4, TimeUnit.SECONDS).retryOnConnectionFailure(false).addInterceptor { chain ->
        val r = chain.request(); chain.proceed(r.newBuilder().url(server.url(r.url.encodedPath).newBuilder().query(r.url.query).build()).build())
    }.build()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { arrived.incrementAndGet()
                return MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n") }
        }
        server.start()
    }
    @After fun stop() { server.shutdown(); folio.assistant.Outside.allowed = false }

    private data class Case(val external: Boolean, val neverSpend: Boolean, val practice: Boolean, val credential: Boolean, val paid: Boolean, val web: Boolean,
                            val unknownPrice: Boolean, val stale: Boolean, val online: Boolean, val revoked: Boolean, val changed: Boolean)

    /** What must hold for a request to leave, written apart from the gate. */
    private fun mayLeave(c: Case): Boolean {
        val costsNothing = !c.paid && !c.unknownPrice && !c.web
        return c.external && !c.practice && c.credential && c.online && !c.stale && !c.revoked && !c.changed && (!c.neverSpend || costsNothing)
    }

    private fun attempt(c: Case, moment: () -> Moment): Int {
        val before = arrived.get()
        folio.assistant.Outside.allowed = c.external
        val cost = when { c.unknownPrice -> MaxCost.UNKNOWN; c.paid -> MaxCost.PAID; else -> MaxCost.NONE }
        val o = Outbound(if (c.web) Purpose.WEB_SEARCH else Purpose.INFERENCE, "library", if (c.practice) Context.PRACTICE else Context.PRODUCTION, document = "d", selection = "s",
            revision = "r", provider = "ROUTER", model = "m", destination = "openrouter.ai", tools = if (c.web) setOf("web_search") else emptySet(), maxCost = cost,
            privacyGeneration = 1, authorizationGeneration = 1)
        val http = AiHttp(AiProvider.ROUTER, { c.online }, { AiAccess(if (c.credential) "fake-not-a-secret" else "", personalKey = true) }, local,
            stillAllowed = { Gate.decide(o, moment()).allowed })
        http.web = c.web
        runCatching { http.stream(AiChoice(AiProvider.ROUTER, "m", false, price = folio.answer.Price(if (c.paid || c.unknownPrice) "0.000001" else "0", "0")), "q", "t", null) {} }
        return arrived.get() - before
    }

    @Test fun everyCombinationSendsExactlyWhatTheRuleAllows() {
        val b = listOf(false, true); var n = 0; var sent = 0
        for (external in b) for (never in b) for (practice in b) for (cred in b) for (paid in b) for (web in b) for (unknown in b) for (stale in b) for (online in b) for (revoked in b) for (changed in b) {
            val c = Case(external, never, practice, cred, paid, web, unknown, stale, online, revoked, changed)
            val m = Moment("library", Context.PRODUCTION, aiEnabled = true, externalProviders = external, neverSpend = never, credentialValid = cred, online = online,
                privacyGeneration = 1, authorizationGeneration = if (revoked) 2 else 1, selectionNow = if (changed) "s2" else "s", revisionNow = if (stale) "r2" else "r")
            val got = attempt(c) { m }
            assertEquals("$c", if (mayLeave(c)) 1 else 0, got)
            n++; sent += got
        }
        assertEquals(2048, n); assertTrue("some do leave", sent > 0)
    }

    /** Permission or the selection changing at any moment before the last check stops the request: nothing arrives. */
    @Test fun randomInterruptionsBeforeSendingLeaveNothingAtTheServer() {
        val r = Random(7)
        repeat(400) {
            var m = Moment("library", Context.PRODUCTION, true, true, neverSpend = r.nextBoolean(), credentialValid = true, online = true, privacyGeneration = 1, authorizationGeneration = 1,
                selectionNow = "s", revisionNow = "r")
            val event = r.nextInt(7)
            val c = Case(true, m.neverSpend, false, true, paid = false, web = false, unknownPrice = false, stale = false, online = true, revoked = false, changed = false)
            // The event happens while the request is being prepared, before the check at the last moment.
            var asked = 0
            val got = attempt(c) {
                if (asked++ == 0) m = when (event) {
                    0 -> m.copy(externalProviders = false); 1 -> m.copy(authorizationGeneration = 2); 2 -> m.copy(selectionNow = "s2"); 3 -> m.copy(revisionNow = "r2")
                    4 -> m.copy(context = Context.PRACTICE); 5 -> m.copy(privacyGeneration = 2); else -> m
                }
                m
            }
            assertEquals("event $event", if (event == 6) 1 else 0, got)
        }
    }
}
